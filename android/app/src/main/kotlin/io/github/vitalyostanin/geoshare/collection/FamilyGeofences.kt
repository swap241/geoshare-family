package io.github.vitalyostanin.geoshare.collection

import kotlin.math.max

/** Fixed Firestore document IDs enforcing the maximum of 5 named family zones. */
val GEOFENCE_SLOT_IDS: List<String> = listOf("zone_1", "zone_2", "zone_3", "zone_4", "zone_5")

/** Quick-pick zone names shown in the geofence editor. */
val GEOFENCE_PRESETS: List<String> = listOf("Home", "School", "Office", "Gym", "Grandparents")

const val GEOFENCE_MIN_RADIUS_METERS = 100.0
const val GEOFENCE_MAX_RADIUS_METERS = 2_000.0
const val GEOFENCE_DEFAULT_RADIUS_METERS = 150.0
const val GEOFENCE_MIN_HYSTERESIS_METERS = 30.0
const val GEOFENCE_HYSTERESIS_FRACTION = 0.15
const val GEOFENCE_COOLDOWN_MS = 180_000L
const val GEOFENCE_MAX_NAME_LENGTH = 60

private const val MAX_LATITUDE = 90.0
private const val MAX_LONGITUDE = 180.0

/** Wire event type for family geofence transitions in `alerts` and `activityLog`. */
enum class GeofenceEventType(val wireName: String) {
    ENTER("geofence_enter"),
    EXIT("geofence_exit"),
}

/** Named circular family geofence stored under `groups/{groupId}/geofences/zone_1..zone_5`. */
data class NamedGeofence(
    val id: String,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val radiusMetres: Double,
    val enabled: Boolean,
    val updatedBy: String = "",
    val updatedAtMs: Long = 0L,
) {
    val center: GeoPoint get() = GeoPoint(latitude, longitude)
}

/** Immutable persisted state for hysteresis and per-(zone, event) cooldown enforcement. */
data class GeofenceDetectorState(
    val insideZoneIds: Set<String> = emptySet(),
    val lastEventMsByKey: Map<String, Long> = emptyMap(),
)

/** Emitted transition ready to be written to `alerts` and `activityLog`. */
data class GeofenceTransition(
    val zone: NamedGeofence,
    val eventType: GeofenceEventType,
    val detectedAtMs: Long,
    val distanceMeters: Double,
)

/** Returns great-circle distance in metres between [a] and [b]. */
fun haversineDistanceMeters(a: GeoPoint, b: GeoPoint): Double =
    haversineMetres(a.latitude, a.longitude, b.latitude, b.longitude)

/** Clamps a geofence radius to `100..2000` m, falling back to `150` m for non-finite values. */
fun clampRadius(meters: Double): Double {
    if (!meters.isFinite()) {
        return GEOFENCE_DEFAULT_RADIUS_METERS
    }

    return meters.coerceIn(GEOFENCE_MIN_RADIUS_METERS, GEOFENCE_MAX_RADIUS_METERS)
}

/** Exit boundary radius adding `max(30 m, 15% of radius)` hysteresis to prevent boundary flap. */
fun geofenceExitRadiusMeters(radiusMeters: Double): Double {
    val clamped = clampRadius(radiusMeters)

    return clamped + max(GEOFENCE_MIN_HYSTERESIS_METERS, clamped * GEOFENCE_HYSTERESIS_FRACTION)
}

/** First unused slot in `zone_1..zone_5`, or null when all 5 slots are occupied. */
fun nextAvailableZoneSlot(existingIds: Collection<String>): String? =
    GEOFENCE_SLOT_IDS.firstOrNull { it !in existingIds }

/** True when [zoneId] is one of the 5 allowed fixed slot identifiers. */
fun isValidZoneSlotId(zoneId: String): Boolean = zoneId in GEOFENCE_SLOT_IDS

/** Returns a trimmed valid zone name, or null when blank. */
fun sanitizeZoneName(raw: String): String? =
    raw.trim().takeIf { it.isNotEmpty() }?.take(GEOFENCE_MAX_NAME_LENGTH)

/** True when [point] holds finite coordinates inside valid globe bounds. */
fun isValidGeoPoint(point: GeoPoint): Boolean =
    point.latitude.isFinite() &&
        point.latitude in -MAX_LATITUDE..MAX_LATITUDE &&
        point.longitude.isFinite() &&
        point.longitude in -MAX_LONGITUDE..MAX_LONGITUDE

/**
 * Evaluates distance-based enter/exit transitions with hysteresis and per-(zoneId, eventType)
 * cooldowns. While [ghostMode] is [GhostMode.PAUSED], emits nothing and freezes state so no
 * arrival/departure message can leak the device's location.
 */
fun evaluateGeofenceTransitions(
    location: GeoPoint,
    zones: List<NamedGeofence>,
    state: GeofenceDetectorState,
    nowMs: Long,
    ghostMode: GhostMode,
    cooldownMs: Long = GEOFENCE_COOLDOWN_MS,
): Pair<List<GeofenceTransition>, GeofenceDetectorState> {
    if (ghostMode == GhostMode.PAUSED || !isValidGeoPoint(location)) {
        return emptyList<GeofenceTransition>() to state
    }

    val enabledZones = zones.filter { it.enabled && isValidZoneSlotId(it.id) }
    val enabledIds = enabledZones.map { it.id }.toSet()
    val nextInside = state.insideZoneIds.filter { it in enabledIds }.toMutableSet()
    val nextCooldowns = state.lastEventMsByKey.toMutableMap()
    val emitted = mutableListOf<GeofenceTransition>()

    for (zone in enabledZones) {
        if (!isValidGeoPoint(zone.center)) {
            continue
        }

        val radius = clampRadius(zone.radiusMetres)
        val exitRadius = geofenceExitRadiusMeters(radius)
        val distance = haversineDistanceMeters(location, zone.center)
        val wasInside = zone.id in nextInside
        val eventType = transitionEvent(wasInside, distance, radius, exitRadius) ?: continue

        if (eventType == GeofenceEventType.ENTER) {
            nextInside.add(zone.id)
        } else {
            nextInside.remove(zone.id)
        }

        val key = cooldownKey(zone.id, eventType)
        if (cooldownReady(nextCooldowns[key], nowMs, cooldownMs)) {
            nextCooldowns[key] = nowMs
            emitted += GeofenceTransition(zone, eventType, nowMs, distance)
        }
    }

    val nextState =
        GeofenceDetectorState(
            insideZoneIds = nextInside.toSet(),
            lastEventMsByKey = nextCooldowns.toMap(),
        )

    return emitted.toList() to nextState
}

/**
 * Evaluates a single native OS geofence crossing (`GeofencingClient` wake-up) under the same
 * pause suppression and persisted per-(zoneId, eventType) cooldown rules.
 */
fun evaluateOsGeofenceCrossing(
    zone: NamedGeofence,
    eventType: GeofenceEventType,
    state: GeofenceDetectorState,
    nowMs: Long,
    ghostMode: GhostMode,
    cooldownMs: Long = GEOFENCE_COOLDOWN_MS,
): Pair<GeofenceTransition?, GeofenceDetectorState> {
    if (ghostMode == GhostMode.PAUSED || !zone.enabled || !isValidZoneSlotId(zone.id)) {
        return null to state
    }

    val wasInside = zone.id in state.insideZoneIds
    if (eventType == GeofenceEventType.ENTER && wasInside) {
        return null to state
    }
    if (eventType == GeofenceEventType.EXIT && !wasInside) {
        return null to state
    }

    val nextInside =
        if (eventType == GeofenceEventType.ENTER) {
            state.insideZoneIds + zone.id
        } else {
            state.insideZoneIds - zone.id
        }
    val key = cooldownKey(zone.id, eventType)
    val shouldEmit = cooldownReady(state.lastEventMsByKey[key], nowMs, cooldownMs)
    val nextCooldowns =
        if (shouldEmit) {
            state.lastEventMsByKey + (key to nowMs)
        } else {
            state.lastEventMsByKey
        }
    val transition =
        if (shouldEmit) {
            GeofenceTransition(zone, eventType, nowMs, clampRadius(zone.radiusMetres))
        } else {
            null
        }

    return transition to GeofenceDetectorState(nextInside, nextCooldowns)
}

/** Marks zones containing [location] as already inside without emitting arrival alerts. */
fun seedInsideZones(
    location: GeoPoint,
    zones: List<NamedGeofence>,
    state: GeofenceDetectorState,
): GeofenceDetectorState {
    if (!isValidGeoPoint(location)) {
        return state
    }

    val seeded =
        zones
            .filter { zone ->
                zone.enabled &&
                    isValidZoneSlotId(zone.id) &&
                    isValidGeoPoint(zone.center) &&
                    haversineDistanceMeters(location, zone.center) <= clampRadius(zone.radiusMetres)
            }
            .map { it.id }
            .toSet()

    return state.copy(insideZoneIds = state.insideZoneIds + seeded)
}

private fun transitionEvent(
    wasInside: Boolean,
    distance: Double,
    enterRadius: Double,
    exitRadius: Double,
): GeofenceEventType? = when {
    !wasInside && distance <= enterRadius -> GeofenceEventType.ENTER
    wasInside && distance >= exitRadius -> GeofenceEventType.EXIT
    else -> null
}

private fun cooldownKey(zoneId: String, eventType: GeofenceEventType): String =
    "$zoneId:${eventType.wireName}"

private fun cooldownReady(lastMs: Long?, nowMs: Long, cooldownMs: Long): Boolean =
    lastMs == null || nowMs - lastMs >= cooldownMs

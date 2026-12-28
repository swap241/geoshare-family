package io.github.vitalyostanin.geoshare.collection

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sign

/** Cell edge length for deterministic neighborhood blurring, in metres. */
const val NEIGHBORHOOD_CELL_METERS = 1_000.0

/** Maximum duration of a timed location pause (2 hours). */
const val MAX_PAUSE_MILLIS = 2L * 60L * 60L * 1_000L

/** Unplugged battery level below which a single low-battery alert fires. */
const val LOW_BATTERY_TRIGGER_PERCENT = 12

/** Battery level above which the low-battery alert resets (hysteresis). */
const val LOW_BATTERY_RESET_PERCENT = 20

/** Bounded number of seen alert document IDs kept for reconnect deduplication. */
const val DEFAULT_MAX_SEEN_ALERTS = 100

private const val METERS_PER_DEGREE_LAT = 111_320.0
private const val MIN_COS_LAT = 0.01
private const val MAX_LATITUDE = 90.0
private const val MAX_LONGITUDE = 180.0

/** Privacy sharing mode stored on each device's position document. */
enum class GhostMode(val wireName: String) {
    EXACT("exact"),
    NEIGHBORHOOD("neighborhood"),
    PAUSED("paused"),
    ;

    companion object {
        fun fromWireName(raw: String?): GhostMode =
            entries.firstOrNull { it.wireName == raw } ?: EXACT
    }
}

/** Allowlisted alert event types in `groups/{groupId}/alerts`. */
enum class AlertType(val wireName: String) {
    SOS_TRIGGERED("sos_triggered"),
    SOS_RESOLVED("sos_resolved"),
    LOW_BATTERY("low_battery"),
    GEOFENCE_ENTER("geofence_enter"),
    GEOFENCE_EXIT("geofence_exit"),
    SIREN("siren"),
    ;

    companion object {
        fun fromWireName(raw: String?): AlertType? =
            entries.firstOrNull { it.wireName == raw }
    }
}

/** Plain latitude/longitude pair with no Android or Firebase dependency. */
data class GeoPoint(val latitude: Double, val longitude: Double)

/** Outcome of applying [GhostMode] before writing a position to Firestore. */
data class GhostModeResult(
    val effectiveMode: GhostMode,
    val coordinates: GeoPoint?,
    val accuracyMetres: Double?,
    val effectivePausedUntilMs: Long?,
    val autoResumed: Boolean,
)

/** Outcome of evaluating unplugged low-battery hysteresis. */
data class LowBatteryEvaluation(val shouldAlert: Boolean, val nextAlreadyAlerted: Boolean)

/** Parsed alert document passed through deduplication and notification dispatch. */
data class IncomingAlert(
    val id: String,
    val type: AlertType,
    val actorUid: String,
    val createdAtMs: Long,
    val message: String? = null,
    val status: String? = null,
    val batteryPercent: Int? = null,
    val zoneId: String? = null,
    val zoneName: String? = null,
    val targetUid: String? = null,
    val targetDeviceId: String? = null,
)

/**
 * Snaps [lat]/[lng] to a deterministic grid cell center (~[cellMeters] wide).
 *
 * Longitude step uses cos(quantizedLat), never raw [lat], so subtle movement
 * across latitude cannot leak the unblurred coordinate via step width.
 * Matches Firestore Rules `latOnNeighborhoodGrid` on the latitude axis;
 * longitude cosine snapping is enforced client-side because Rules lack `math.cos`.
 */
fun quantizeToNeighborhoodGrid(
    lat: Double,
    lng: Double,
    cellMeters: Double = NEIGHBORHOOD_CELL_METERS,
): GeoPoint {
    require(lat.isFinite() && lat in -MAX_LATITUDE..MAX_LATITUDE) { "Invalid latitude: $lat" }
    require(lng.isFinite() && lng in -MAX_LONGITUDE..MAX_LONGITUDE) { "Invalid longitude: $lng" }
    require(cellMeters.isFinite() && cellMeters > 0.0) { "Invalid cellMeters: $cellMeters" }

    val latStep = cellMeters / METERS_PER_DEGREE_LAT
    val maxLatIndex = floor(MAX_LATITUDE / latStep)
    val latIndex = roundHalfAwayFromZero(lat / latStep).coerceIn(-maxLatIndex, maxLatIndex)
    val quantizedLat = normalizeNegativeZero(latIndex * latStep)

    val cosLat = max(cos(Math.toRadians(quantizedLat)), MIN_COS_LAT)
    val lngStep = cellMeters / (METERS_PER_DEGREE_LAT * cosLat)
    val maxLngIndex = floor(MAX_LONGITUDE / lngStep)
    val lngIndex = roundHalfAwayFromZero(lng / lngStep).coerceIn(-maxLngIndex, maxLngIndex)
    val quantizedLng = normalizeNegativeZero(lngIndex * lngStep)

    return GeoPoint(quantizedLat, quantizedLng)
}

/**
 * Applies [mode] before any Firestore write.
 *
 * When [mode] is [GhostMode.PAUSED] and [pausedUntilMs] has expired (or is missing),
 * automatically reverts to [GhostMode.EXACT] with [GhostModeResult.autoResumed] set.
 */
fun applyGhostMode(
    location: GeoPoint?,
    mode: GhostMode,
    pausedUntilMs: Long?,
    nowMs: Long,
    accuracyMetres: Double? = null,
    cellMeters: Double = NEIGHBORHOOD_CELL_METERS,
): GhostModeResult = when (mode) {
    GhostMode.PAUSED -> {
        if (pausedUntilMs != null && nowMs < pausedUntilMs) {
            GhostModeResult(
                effectiveMode = GhostMode.PAUSED,
                coordinates = null,
                accuracyMetres = null,
                effectivePausedUntilMs = pausedUntilMs,
                autoResumed = false,
            )
        } else {
            GhostModeResult(
                effectiveMode = GhostMode.EXACT,
                coordinates = location,
                accuracyMetres = accuracyMetres,
                effectivePausedUntilMs = null,
                autoResumed = true,
            )
        }
    }

    GhostMode.NEIGHBORHOOD -> {
        val snapped =
            location?.let { quantizeToNeighborhoodGrid(it.latitude, it.longitude, cellMeters) }
        val safeAccuracy = accuracyMetres?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val blurredAccuracy = snapped?.let { max(safeAccuracy, cellMeters) }

        GhostModeResult(
            effectiveMode = GhostMode.NEIGHBORHOOD,
            coordinates = snapped,
            accuracyMetres = blurredAccuracy,
            effectivePausedUntilMs = null,
            autoResumed = false,
        )
    }

    GhostMode.EXACT -> GhostModeResult(
        effectiveMode = GhostMode.EXACT,
        coordinates = location,
        accuracyMetres = accuracyMetres,
        effectivePausedUntilMs = null,
        autoResumed = false,
    )
}

/**
 * Evaluates unplugged low-battery transition with hysteresis:
 * fires once below 12% unplugged, resets while charging or above 20%.
 */
fun evaluateLowBatteryTransition(
    batteryPct: Int,
    isCharging: Boolean,
    alreadyAlerted: Boolean,
): LowBatteryEvaluation {
    if (batteryPct !in 0..100) {
        return LowBatteryEvaluation(shouldAlert = false, nextAlreadyAlerted = alreadyAlerted)
    }

    if (isCharging || batteryPct > LOW_BATTERY_RESET_PERCENT) {
        return LowBatteryEvaluation(shouldAlert = false, nextAlreadyAlerted = false)
    }

    if (!alreadyAlerted && batteryPct < LOW_BATTERY_TRIGGER_PERCENT) {
        return LowBatteryEvaluation(shouldAlert = true, nextAlreadyAlerted = true)
    }

    return LowBatteryEvaluation(shouldAlert = false, nextAlreadyAlerted = alreadyAlerted)
}

/**
 * Returns whether [alert] should notify the device signed in as [currentUid]
 * (with optional [currentDeviceId] so targeted sirens alert only that device).
 *
 * Self-authored alerts are suppressed except targeted sirens aimed at this device.
 */
fun shouldNotifyAlert(
    alert: IncomingAlert,
    currentUid: String,
    currentDeviceId: String? = null,
): Boolean = when {
    alert.type == AlertType.SIREN ->
        alert.targetUid == currentUid &&
            (currentDeviceId == null ||
                alert.targetDeviceId == null ||
                alert.targetDeviceId == currentDeviceId)

    alert.actorUid == currentUid -> false

    else -> true
}

/**
 * Immutable reconnect deduplicator holding a server-clock watermark and a
 * bounded FIFO set of seen alert document IDs.
 */
data class AlertDedupTracker(
    val watermarkMs: Long = 0L,
    val seenIds: List<String> = emptyList(),
    val maxSeenIds: Int = DEFAULT_MAX_SEEN_ALERTS,
    val initialized: Boolean = false,
) {
    init {
        require(maxSeenIds > 0) { "maxSeenIds must be positive, got $maxSeenIds" }
    }

    /** True only when [id] has not been seen and [createdAtMs] is not behind [watermarkMs]. */
    fun isNew(id: String, createdAtMs: Long): Boolean =
        id.isNotBlank() && createdAtMs >= watermarkMs && id !in seenIds

    /** Returns a fresh tracker recording [id] and advancing [watermarkMs] monotonically. */
    fun record(id: String, createdAtMs: Long): AlertDedupTracker {
        if (id.isBlank()) {
            return this
        }

        val updatedSeen = (seenIds.filterNot { it == id } + id).takeLast(maxSeenIds)
        val updatedWatermark = max(watermarkMs, createdAtMs.coerceAtLeast(0L))

        return copy(
            watermarkMs = updatedWatermark,
            seenIds = updatedSeen,
            initialized = true,
        )
    }

    /**
     * Seeds initial state from the first server snapshot so fresh installs
     * never replay historical alerts regardless of local device clock skew.
     */
    fun seedFromInitialSnapshot(alerts: Collection<IncomingAlert>): AlertDedupTracker {
        val sorted =
            alerts.sortedWith(compareBy<IncomingAlert> { it.createdAtMs }.thenBy { it.id })
        val newestMs = sorted.maxOfOrNull { it.createdAtMs } ?: 0L
        val seededIds =
            sorted.map { it.id }.filter { it.isNotBlank() }.distinct().takeLast(maxSeenIds)

        return copy(
            watermarkMs = max(watermarkMs, newestMs),
            seenIds = seededIds,
            initialized = true,
        )
    }

    /**
     * Filters unseen alerts in chronological order and returns both the new
     * alerts and the updated tracker state.
     */
    fun filterAndRecordNew(
        alerts: Collection<IncomingAlert>,
    ): Pair<List<IncomingAlert>, AlertDedupTracker> {
        val sorted =
            alerts.sortedWith(compareBy<IncomingAlert> { it.createdAtMs }.thenBy { it.id })
        var next = this
        val fresh = mutableListOf<IncomingAlert>()

        for (alert in sorted) {
            if (next.isNew(alert.id, alert.createdAtMs)) {
                fresh += alert
                next = next.record(alert.id, alert.createdAtMs)
            }
        }

        return fresh to next
    }
}

private fun roundHalfAwayFromZero(value: Double): Double =
    sign(value) * floor(abs(value) + 0.5)

private fun normalizeNegativeZero(value: Double): Double =
    if (value == 0.0) 0.0 else value

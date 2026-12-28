package io.github.vitalyostanin.geoshare.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofenceStatusCodes
import com.google.android.gms.location.GeofencingClient
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import io.github.vitalyostanin.geoshare.collection.ActivityEventType
import io.github.vitalyostanin.geoshare.collection.Fix
import io.github.vitalyostanin.geoshare.collection.GEOFENCE_SLOT_IDS
import io.github.vitalyostanin.geoshare.collection.GeoPoint
import io.github.vitalyostanin.geoshare.collection.GeofenceEventType
import io.github.vitalyostanin.geoshare.collection.GeofenceTransition
import io.github.vitalyostanin.geoshare.collection.NamedGeofence
import io.github.vitalyostanin.geoshare.collection.clampRadius
import io.github.vitalyostanin.geoshare.collection.clipActivitySummary
import io.github.vitalyostanin.geoshare.collection.evaluateGeofenceTransitions
import io.github.vitalyostanin.geoshare.collection.evaluateOsGeofenceCrossing
import io.github.vitalyostanin.geoshare.collection.isValidGeoPoint
import io.github.vitalyostanin.geoshare.collection.isValidZoneSlotId
import io.github.vitalyostanin.geoshare.collection.sanitizeZoneName
import io.github.vitalyostanin.geoshare.log.AppLog
import io.github.vitalyostanin.geoshare.map.logFailure
import io.github.vitalyostanin.geoshare.map.runCatchingFailure
import io.github.vitalyostanin.geoshare.project.GroupConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import java.time.Duration

private const val TAG = "geoshare.geofences"

/**
 * Separate broadcast action and PendingIntent requestCode from `GeofenceSource.kt`
 * (`GEOFENCE_CROSSING`, requestCode 0, id `"last-written-position"`) so the 5 family
 * alert zones (`zone_1`..`zone_5`) never interfere with Geoshare's idle-battery fence.
 */
private const val FAMILY_CROSSINGS_ACTION =
    "io.github.vitalyostanin.geoshare.FAMILY_GEOFENCE_CROSSING"
private const val FAMILY_PENDING_INTENT_REQUEST_CODE = 1
private val FAMILY_RESPONSIVENESS: Duration = Duration.ofMinutes(1)

/** Streams `groups/{groupId}/geofences` for `zone_1`..`zone_5`, ignoring malformed docs. */
fun familyGeofences(connection: GroupConnection): Flow<List<NamedGeofence>> =
    geofencesOf(connection)
        .liveSnapshots()
        .map { snapshot ->
            snapshot.documents.mapNotNull(::parseNamedGeofence).sortedBy { it.id }
        }
        .comingBack("geofences", forgetting = { emptyList() })

/** Creates or updates a single named geofence (`zone_1`..`zone_5`) and appends an audit entry. */
suspend fun saveGeofence(
    zoneId: String,
    rawName: String,
    latitude: Double,
    longitude: Double,
    radiusMetres: Double,
    enabled: Boolean,
    actorUid: String,
    isNew: Boolean,
    connection: GroupConnection,
) {
    require(isValidZoneSlotId(zoneId)) { "Invalid geofence slot: $zoneId" }
    val name = requireNotNull(sanitizeZoneName(rawName)) { "Zone name cannot be blank" }
    require(isValidGeoPoint(GeoPoint(latitude, longitude))) { "Invalid zone coordinates" }
    val radius = clampRadius(radiusMetres)
    val verb = if (isNew) "added" else "updated"

    val store = connection.store
    val batch = store.batch()
    val zoneDoc = geofencesOf(connection).document(zoneId)
    val logDoc = activityLogOf(connection).document()

    batch.set(
        zoneDoc,
        mapOf(
            GeofenceField.NAME to name,
            GeofenceField.LATITUDE to latitude,
            GeofenceField.LONGITUDE to longitude,
            GeofenceField.RADIUS_METRES to radius,
            GeofenceField.ENABLED to enabled,
            GeofenceField.UPDATED_BY to actorUid,
            GeofenceField.UPDATED_AT to FieldValue.serverTimestamp(),
        ),
    )
    batch.set(
        logDoc,
        mapOf(
            ActivityLogField.EVENT_TYPE to ActivityEventType.GEOFENCE_UPDATED.wireName,
            ActivityLogField.ACTOR_UID to actorUid,
            ActivityLogField.CREATED_AT to FieldValue.serverTimestamp(),
            ActivityLogField.SUMMARY to clipActivitySummary(
                "${verb.replaceFirstChar { it.uppercase() }} zone $name (${radius.toInt()} m)",
            ),
            ActivityLogField.METADATA to mapOf(
                AlertField.ZONE_ID to zoneId,
                AlertField.ZONE_NAME to name,
            ),
        ),
    )
    batch.commit().await()
}

/** Deletes a saved geofence slot and records the change in `activityLog`. */
suspend fun deleteGeofence(
    zoneId: String,
    zoneName: String,
    actorUid: String,
    connection: GroupConnection,
) {
    require(isValidZoneSlotId(zoneId)) { "Invalid geofence slot: $zoneId" }
    val safeName = sanitizeZoneName(zoneName) ?: zoneId
    val batch = connection.store.batch()
    val logDoc = activityLogOf(connection).document()

    batch.delete(geofencesOf(connection).document(zoneId))
    batch.set(
        logDoc,
        mapOf(
            ActivityLogField.EVENT_TYPE to ActivityEventType.GEOFENCE_UPDATED.wireName,
            ActivityLogField.ACTOR_UID to actorUid,
            ActivityLogField.CREATED_AT to FieldValue.serverTimestamp(),
            ActivityLogField.SUMMARY to clipActivitySummary("Deleted zone $safeName"),
            ActivityLogField.METADATA to mapOf(
                AlertField.ZONE_ID to zoneId,
                AlertField.ZONE_NAME to safeName,
            ),
        ),
    )
    batch.commit().await()
}

/**
 * Monitors `zone_1`..`zone_5` via native Play Services `GeofencingClient` (when available) AND
 * evaluates polled/accepted fixes with hysteresis + persisted 180s cooldowns.
 *
 * Writes `geofence_enter`/`geofence_exit` docs to `alerts` and `activityLog` atomically.
 * Suppresses all transitions while Ghost Mode is `paused`.
 */
class FamilyGeofenceMonitor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val stateStore: GeofenceStateStore = GeofenceStateStore(context),
    private val ghostModeSetting: GhostModeSetting = GhostModeSetting(context),
) {
    private val mutex = Mutex()
    private val zonesByGroup = mutableMapOf<String, Pair<GroupLink, List<NamedGeofence>>>()
    private var receiverRegistered = false
    private var delivery: PendingIntent? = null
    private var client: GeofencingClient? = null

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val event = GeofencingEvent.fromIntent(intent) ?: return
                if (event.hasError()) {
                    val reason = GeofenceStatusCodes.getStatusCodeString(event.errorCode)
                    AppLog.w(TAG, "family geofence error: $reason")

                    return
                }

                val eventType = osEventTypeOf(event.geofenceTransition) ?: return
                val triggered = event.triggeringGeofences.orEmpty().mapNotNull { it.requestId }
                if (triggered.isEmpty()) {
                    return
                }

                scope.launch { handleOsCrossings(triggered, eventType) }
            }
        }

    /** Subscribes to one group's named zones and keeps OS geofences synced until cancelled. */
    suspend fun watch(link: GroupLink) {
        val projectId = link.connection.projectId
        try {
            familyGeofences(link.connection).collect { zones ->
                mutex.withLock {
                    zonesByGroup[projectId] = link to zones
                }
                syncOsGeofences()
            }
        } finally {
            mutex.withLock {
                zonesByGroup.remove(projectId)
            }
            syncOsGeofences()
        }
    }

    /** Evaluates an accepted fix against every linked group's named zones. */
    suspend fun onFix(fix: Fix) {
        val nowMs = System.currentTimeMillis()
        val ghostMode = ghostModeSetting.effectiveMode(nowMs)
        val point = GeoPoint(fix.latitude, fix.longitude)
        val snapshot = mutex.withLock { zonesByGroup.toMap() }

        for ((projectId, entry) in snapshot) {
            val (link, zones) = entry
            if (zones.isEmpty()) {
                continue
            }

            val transitions =
                mutex.withLock {
                    val current = stateStore.load(projectId)
                    val (emitted, next) =
                        evaluateGeofenceTransitions(point, zones, current, nowMs, ghostMode)
                    if (next != current) {
                        stateStore.save(projectId, next)
                    }
                    emitted
                }

            transitions.forEach { writeTransition(link, it, source = "fix") }
        }
    }

    /** Stops the broadcast receiver and removes only `zone_1`..`zone_5` OS geofences. */
    fun stop() {
        client?.removeGeofences(GEOFENCE_SLOT_IDS)
        if (receiverRegistered) {
            receiverRegistered = false
            runCatching { context.unregisterReceiver(receiver) }
        }
        delivery?.cancel()
        delivery = null
    }

    private suspend fun handleOsCrossings(zoneIds: List<String>, eventType: GeofenceEventType) {
        val nowMs = System.currentTimeMillis()
        val ghostMode = ghostModeSetting.effectiveMode(nowMs)
        val snapshot = mutex.withLock { zonesByGroup.toMap() }

        for ((projectId, entry) in snapshot) {
            val (link, zones) = entry
            val byId = zones.associateBy { it.id }

            for (zoneId in zoneIds) {
                val zone = byId[zoneId] ?: continue
                val transition =
                    mutex.withLock {
                        val current = stateStore.load(projectId)
                        val (emitted, next) =
                            evaluateOsGeofenceCrossing(zone, eventType, current, nowMs, ghostMode)
                        if (next != current) {
                            stateStore.save(projectId, next)
                        }
                        emitted
                    } ?: continue

                writeTransition(link, transition, source = "os_geofence")
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun syncOsGeofences() {
        if (!playServicesPresent(context)) {
            return
        }

        val activeZones =
            mutex.withLock {
                zonesByGroup.values
                    .flatMap { it.second }
                    .filter { it.enabled && isValidZoneSlotId(it.id) && isValidGeoPoint(it.center) }
                    .distinctBy { it.id }
            }

        val geoClient = client ?: LocationServices.getGeofencingClient(context).also { client = it }
        val activeIds = activeZones.map { it.id }.toSet()
        val staleIds = GEOFENCE_SLOT_IDS.filter { it !in activeIds }
        if (staleIds.isNotEmpty()) {
            geoClient.removeGeofences(staleIds)
        }
        if (activeZones.isEmpty()) {
            return
        }

        val intent = ensureDeliveryIntent()
        val request = buildGeofencingRequest(activeZones)
        geoClient
            .addGeofences(request, intent)
            .addOnSuccessListener {
                AppLog.i(TAG, "registered ${activeZones.size} family geofence(s) with OS")
            }
            .addOnFailureListener { error ->
                AppLog.w(TAG, "could not register family geofences with OS", error)
            }
    }

    private fun ensureDeliveryIntent(): PendingIntent {
        if (!receiverRegistered) {
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(FAMILY_CROSSINGS_ACTION),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            receiverRegistered = true
        }

        return delivery ?: PendingIntent.getBroadcast(
            context,
            FAMILY_PENDING_INTENT_REQUEST_CODE,
            Intent(FAMILY_CROSSINGS_ACTION).setPackage(context.packageName),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        ).also { delivery = it }
    }

    private suspend fun writeTransition(
        link: GroupLink,
        transition: GeofenceTransition,
        source: String,
    ) {
        val zone = transition.zone
        val eventName = transition.eventType.wireName
        val verb = if (transition.eventType == GeofenceEventType.ENTER) "Entered" else "Left"
        val alertDoc = alertsOf(link.connection).document()
        val logDoc = activityLogOf(link.connection).document()
        val batch = link.connection.store.batch()

        // Coordinates intentionally omitted from geofence alerts to avoid leaking raw points.
        batch.set(
            alertDoc,
            mapOf(
                AlertField.TYPE to eventName,
                AlertField.ACTOR_UID to link.memberId,
                AlertField.CREATED_AT to FieldValue.serverTimestamp(),
                AlertField.ZONE_ID to zone.id,
                AlertField.ZONE_NAME to zone.name,
                AlertField.MESSAGE to "$verb ${zone.name}",
            ),
        )
        batch.set(
            logDoc,
            mapOf(
                ActivityLogField.EVENT_TYPE to eventName,
                ActivityLogField.ACTOR_UID to link.memberId,
                ActivityLogField.CREATED_AT to FieldValue.serverTimestamp(),
                ActivityLogField.SUMMARY to clipActivitySummary("$verb ${zone.name}"),
                ActivityLogField.METADATA to mapOf(
                    AlertField.ZONE_ID to zone.id,
                    AlertField.ZONE_NAME to zone.name,
                    "alertId" to alertDoc.id,
                    "note" to source,
                ),
            ),
        )

        runCatchingFailure { batch.commit().await() }
            .onSuccess {
                AppLog.i(TAG, "recorded $eventName for ${zone.id} via $source")
            }
            .onFailure { error ->
                logFailure(TAG, "could not write $eventName for ${zone.id}", error)
            }
    }
}

internal fun parseNamedGeofence(doc: DocumentSnapshot): NamedGeofence? {
    if (!isValidZoneSlotId(doc.id)) {
        return null
    }
    val name = sanitizeZoneName(doc.getString(GeofenceField.NAME).orEmpty()) ?: return null
    val lat = (doc.get(GeofenceField.LATITUDE) as? Number)?.toDouble() ?: return null
    val lng = (doc.get(GeofenceField.LONGITUDE) as? Number)?.toDouble() ?: return null
    if (!isValidGeoPoint(GeoPoint(lat, lng))) {
        return null
    }
    val radius = (doc.get(GeofenceField.RADIUS_METRES) as? Number)?.toDouble() ?: return null
    val enabled = doc.getBoolean(GeofenceField.ENABLED) ?: true
    val updatedBy = doc.getString(GeofenceField.UPDATED_BY).orEmpty()
    val updatedAt = (doc.get(GeofenceField.UPDATED_AT) as? Timestamp)?.toInstant()?.toEpochMilli()

    return NamedGeofence(
        id = doc.id,
        name = name,
        latitude = lat,
        longitude = lng,
        radiusMetres = clampRadius(radius),
        enabled = enabled,
        updatedBy = updatedBy,
        updatedAtMs = updatedAt ?: 0L,
    )
}

private fun osEventTypeOf(transition: Int): GeofenceEventType? = when (transition) {
    Geofence.GEOFENCE_TRANSITION_ENTER -> GeofenceEventType.ENTER
    Geofence.GEOFENCE_TRANSITION_EXIT -> GeofenceEventType.EXIT
    else -> null
}

private fun buildGeofencingRequest(zones: List<NamedGeofence>): GeofencingRequest {
    val fences =
        zones.map { zone ->
            Geofence.Builder()
                .setRequestId(zone.id)
                .setCircularRegion(
                    zone.latitude,
                    zone.longitude,
                    clampRadius(zone.radiusMetres).toFloat(),
                )
                .setExpirationDuration(Geofence.NEVER_EXPIRE)
                .setNotificationResponsiveness(FAMILY_RESPONSIVENESS.toMillis().toInt())
                .setTransitionTypes(
                    Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT,
                )
                .build()
        }

    return GeofencingRequest.Builder()
        // Initial trigger disabled (0) so creating a zone around home never fires a false arrival.
        .setInitialTrigger(0)
        .addGeofences(fences)
        .build()
}

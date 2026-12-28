package io.github.vitalyostanin.geoshare.service

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.Query
import io.github.vitalyostanin.geoshare.collection.ACTIVITY_LOG_LIMIT
import io.github.vitalyostanin.geoshare.collection.ActivityEventType
import io.github.vitalyostanin.geoshare.collection.ActivityLogEntry
import io.github.vitalyostanin.geoshare.log.AppLog
import io.github.vitalyostanin.geoshare.project.GroupConnection
import kotlinx.coroutines.tasks.await

private const val TAG = "geoshare.activity"

/**
 * Fetches the newest [ACTIVITY_LOG_LIMIT] entries from `groups/{groupId}/activityLog` using a
 * one-shot bounded query (Spark-safe: zero idle listener reads between manual refreshes).
 */
suspend fun fetchActivityLog(connection: GroupConnection): List<ActivityLogEntry> {
    val snapshot =
        activityLogOf(connection)
            .orderBy(ActivityLogField.CREATED_AT, Query.Direction.DESCENDING)
            .limit(ACTIVITY_LOG_LIMIT)
            .get()
            .await()

    return snapshot.documents.mapNotNull(::parseActivityLogEntry)
}

internal fun parseActivityLogEntry(doc: DocumentSnapshot): ActivityLogEntry? = try {
    parseActivityFields(doc)
} catch (error: RuntimeException) {
    AppLog.w(TAG, "ignoring malformed activity log entry ${doc.id}", error)
    null
}

private fun parseActivityFields(doc: DocumentSnapshot): ActivityLogEntry? {
    val type = ActivityEventType.fromWireName(doc.getString(ActivityLogField.EVENT_TYPE))
        ?: return null
    val actorUid = doc.getString(ActivityLogField.ACTOR_UID) ?: return null
    val createdAt = doc.get(ActivityLogField.CREATED_AT) as? Timestamp ?: return null
    val metadata = doc.get(ActivityLogField.METADATA) as? Map<*, *>

    return ActivityLogEntry(
        id = doc.id,
        eventType = type,
        actorUid = actorUid,
        createdAtMs = createdAt.toInstant().toEpochMilli(),
        summary = doc.getString(ActivityLogField.SUMMARY),
        fromMode = metadata?.get("fromMode") as? String,
        toMode = metadata?.get("toMode") as? String,
        batteryPercent = (metadata?.get("batteryPercent") as? Number)?.toInt(),
        zoneId = metadata?.get("zoneId") as? String,
        zoneName = metadata?.get("zoneName") as? String,
        targetUid = metadata?.get("targetUid") as? String,
        targetDeviceId = metadata?.get("targetDeviceId") as? String,
        note = metadata?.get("note") as? String,
    )
}

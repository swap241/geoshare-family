package io.github.vitalyostanin.geoshare.service

import android.content.Context
import io.github.vitalyostanin.geoshare.collection.AlertDedupTracker
import io.github.vitalyostanin.geoshare.collection.DEFAULT_MAX_SEEN_ALERTS
import io.github.vitalyostanin.geoshare.log.AppLog
import org.json.JSONArray
import org.json.JSONException

private const val TAG = "geoshare.alerts"
private const val PREFS_FILE = "alert_dedup"
private const val KEY_WATERMARK = "watermarkMs"
private const val KEY_SEEN_IDS = "seenIds"
private const val KEY_INITIALIZED = "initialized"

/**
 * Persists per-group alert deduplication state across restarts so reconnects
 * never replay historical notifications.
 */
class AlertDedupStore(context: Context) {
    private val store = context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)

    fun load(projectId: String): AlertDedupTracker {
        val initialized = store.readBoolean("$KEY_INITIALIZED.$projectId", false)
        val watermark = store.readLong("$KEY_WATERMARK.$projectId", 0L).coerceAtLeast(0L)
        val rawIds = store.readString("$KEY_SEEN_IDS.$projectId", null)
        val seenIds = decodeSeenIds(rawIds)

        return AlertDedupTracker(
            watermarkMs = watermark,
            seenIds = seenIds,
            maxSeenIds = DEFAULT_MAX_SEEN_ALERTS,
            initialized = initialized,
        )
    }

    fun save(projectId: String, tracker: AlertDedupTracker) {
        val encoded = JSONArray(tracker.seenIds).toString()

        store.edit()
            .putBoolean("$KEY_INITIALIZED.$projectId", tracker.initialized)
            .putLong("$KEY_WATERMARK.$projectId", tracker.watermarkMs)
            .putString("$KEY_SEEN_IDS.$projectId", encoded)
            .apply()
    }
}

private fun decodeSeenIds(raw: String?): List<String> {
    if (raw.isNullOrBlank()) {
        return emptyList()
    }

    return try {
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            array.optString(index).takeIf { it.isNotBlank() }
        }
    } catch (error: JSONException) {
        AppLog.w(TAG, "corrupt alert dedup state; resetting seen IDs", error)
        emptyList()
    }
}

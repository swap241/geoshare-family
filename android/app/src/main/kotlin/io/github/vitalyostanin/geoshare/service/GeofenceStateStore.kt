package io.github.vitalyostanin.geoshare.service

import android.content.Context
import io.github.vitalyostanin.geoshare.collection.GeofenceDetectorState
import io.github.vitalyostanin.geoshare.log.AppLog
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val TAG = "geoshare.geofences"
private const val PREFS_FILE = "family_geofence_state"
private const val KEY_INSIDE = "inside"
private const val KEY_COOLDOWNS = "cooldowns"

/**
 * Persists per-group hysteresis inside-zone flags and `(zoneId, eventType)` cooldown timestamps
 * across service restarts so boundary jitter cannot re-fire after process death.
 */
class GeofenceStateStore(context: Context) {
    private val store = context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)

    fun load(projectId: String): GeofenceDetectorState {
        val inside = decodeStringSet(store.readString("$KEY_INSIDE.$projectId", null))
        val cooldowns = decodeCooldowns(store.readString("$KEY_COOLDOWNS.$projectId", null))

        return GeofenceDetectorState(insideZoneIds = inside, lastEventMsByKey = cooldowns)
    }

    fun save(projectId: String, state: GeofenceDetectorState) {
        val insideJson = JSONArray(state.insideZoneIds.toList()).toString()
        val cooldownJson = JSONObject()
        state.lastEventMsByKey.forEach { (key, value) -> cooldownJson.put(key, value) }

        store.edit()
            .putString("$KEY_INSIDE.$projectId", insideJson)
            .putString("$KEY_COOLDOWNS.$projectId", cooldownJson.toString())
            .apply()
    }
}

private fun decodeStringSet(raw: String?): Set<String> {
    if (raw.isNullOrBlank()) {
        return emptySet()
    }

    return try {
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            array.optString(index).takeIf { it.isNotBlank() }
        }.toSet()
    } catch (error: JSONException) {
        AppLog.w(TAG, "corrupt geofence inside state; resetting", error)
        emptySet()
    }
}

private fun decodeCooldowns(raw: String?): Map<String, Long> {
    if (raw.isNullOrBlank()) {
        return emptyMap()
    }

    return try {
        val obj = JSONObject(raw)
        buildMap {
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = obj.optLong(key, -1L)
                if (key.isNotBlank() && value >= 0L) {
                    put(key, value)
                }
            }
        }
    } catch (error: JSONException) {
        AppLog.w(TAG, "corrupt geofence cooldown state; resetting", error)
        emptyMap()
    }
}

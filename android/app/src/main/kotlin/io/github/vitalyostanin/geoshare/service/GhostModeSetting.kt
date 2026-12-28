package io.github.vitalyostanin.geoshare.service

import android.content.Context
import io.github.vitalyostanin.geoshare.collection.GhostMode
import io.github.vitalyostanin.geoshare.collection.applyGhostMode

private const val PREFS_FILE = "ghost_mode"
private const val KEY_MODE = "mode"
private const val KEY_PAUSED_UNTIL_MS = "pausedUntilMs"

/**
 * Reads persisted Ghost Mode preference so geofence alerts stay suppressed while paused.
 * Defaults to [GhostMode.EXACT] until WP2's privacy toggle persists another mode.
 */
class GhostModeSetting(context: Context) {
    private val store = context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)

    fun effectiveMode(nowMs: Long = System.currentTimeMillis()): GhostMode {
        val raw = store.readString(KEY_MODE, GhostMode.EXACT.wireName)
        val parsed = GhostMode.fromWireName(raw)
        val pausedUntil = store.readLong(KEY_PAUSED_UNTIL_MS, 0L).takeIf { it > 0L }

        return applyGhostMode(
            location = null,
            mode = parsed,
            pausedUntilMs = pausedUntil,
            nowMs = nowMs,
        ).effectiveMode
    }
}

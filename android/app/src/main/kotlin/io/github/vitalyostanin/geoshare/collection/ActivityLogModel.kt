package io.github.vitalyostanin.geoshare.collection

/** Maximum activity entries fetched per query (Spark-safe bound). */
const val ACTIVITY_LOG_LIMIT = 100L

/** Maximum summary length permitted by `firestore.rules`. */
const val ACTIVITY_SUMMARY_MAX_LENGTH = 160

/** Filter chips shown on the transparent family Activity Log screen. */
enum class ActivityCategory {
    ALL,
    PRIVACY,
    ZONES,
    SAFETY,
    BATTERY,
}

/** Allowlisted `eventType` values in `groups/{groupId}/activityLog`. */
enum class ActivityEventType(val wireName: String, val category: ActivityCategory) {
    PRIVACY_CHANGED("privacy_changed", ActivityCategory.PRIVACY),
    SOS_TRIGGERED("sos_triggered", ActivityCategory.SAFETY),
    SOS_RESOLVED("sos_resolved", ActivityCategory.SAFETY),
    LOW_BATTERY("low_battery", ActivityCategory.BATTERY),
    GEOFENCE_ENTER("geofence_enter", ActivityCategory.ZONES),
    GEOFENCE_EXIT("geofence_exit", ActivityCategory.ZONES),
    SIREN_CALLED("siren_called", ActivityCategory.SAFETY),
    GEOFENCE_UPDATED("geofence_updated", ActivityCategory.ZONES),
    MEMBER_JOINED("member_joined", ActivityCategory.PRIVACY),
    MEMBER_REMOVED("member_removed", ActivityCategory.PRIVACY),
    ;

    companion object {
        fun fromWireName(raw: String?): ActivityEventType? =
            entries.firstOrNull { it.wireName == raw }
    }
}

/** One append-only family audit entry read from `groups/{groupId}/activityLog`. */
data class ActivityLogEntry(
    val id: String,
    val eventType: ActivityEventType,
    val actorUid: String,
    val createdAtMs: Long,
    val summary: String? = null,
    val fromMode: String? = null,
    val toMode: String? = null,
    val batteryPercent: Int? = null,
    val zoneId: String? = null,
    val zoneName: String? = null,
    val targetUid: String? = null,
    val targetDeviceId: String? = null,
    val note: String? = null,
)

/** Filters entries by [category] while preserving descending chronological order. */
fun filterActivityEntries(
    entries: List<ActivityLogEntry>,
    category: ActivityCategory,
): List<ActivityLogEntry> =
    if (category == ActivityCategory.ALL) {
        entries
    } else {
        entries.filter { it.eventType.category == category }
    }

/** Clips an activity summary to the exact `firestore.rules` limit. */
fun clipActivitySummary(text: String): String = text.trim().take(ACTIVITY_SUMMARY_MAX_LENGTH)

/** Builds a readable line for [entry] using resolved [actorName] and optional [targetName]. */
fun describeActivityEntry(
    entry: ActivityLogEntry,
    actorName: String,
    targetName: String? = null,
): String {
    val zone = entry.zoneName?.takeIf { it.isNotBlank() } ?: entry.zoneId ?: "zone"

    return when (entry.eventType) {
        ActivityEventType.PRIVACY_CHANGED ->
            "$actorName switched to ${friendlyGhostMode(entry.toMode)}"

        ActivityEventType.SOS_TRIGGERED ->
            "$actorName triggered SOS"

        ActivityEventType.SOS_RESOLVED ->
            "$actorName marked SOS safe"

        ActivityEventType.LOW_BATTERY ->
            entry.batteryPercent
                ?.let { "$actorName's battery dropped to $it% (unplugged)" }
                ?: "$actorName's battery dropped below 12% (unplugged)"

        ActivityEventType.GEOFENCE_ENTER ->
            "$actorName entered $zone"

        ActivityEventType.GEOFENCE_EXIT ->
            "$actorName left $zone"

        ActivityEventType.SIREN_CALLED -> {
            val who = targetName?.takeIf { it.isNotBlank() } ?: "a family phone"
            "$actorName rang $who"
        }

        ActivityEventType.GEOFENCE_UPDATED ->
            entry.summary?.takeIf { it.isNotBlank() } ?: "$actorName updated zone $zone"

        ActivityEventType.MEMBER_JOINED ->
            "$actorName joined the group"

        ActivityEventType.MEMBER_REMOVED ->
            "$actorName removed ${targetName ?: "a member"}"
    }
}

private fun friendlyGhostMode(raw: String?): String = when (GhostMode.fromWireName(raw)) {
    GhostMode.EXACT -> "Exact location"
    GhostMode.NEIGHBORHOOD -> "Neighborhood (~1 km)"
    GhostMode.PAUSED -> "Paused"
}

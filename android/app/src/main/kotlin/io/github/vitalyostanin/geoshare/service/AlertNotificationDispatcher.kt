package io.github.vitalyostanin.geoshare.service

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import io.github.vitalyostanin.geoshare.R
import io.github.vitalyostanin.geoshare.collection.AlertDedupTracker
import io.github.vitalyostanin.geoshare.collection.AlertType
import io.github.vitalyostanin.geoshare.collection.IncomingAlert
import io.github.vitalyostanin.geoshare.collection.shouldNotifyAlert
import io.github.vitalyostanin.geoshare.log.AppLog
import io.github.vitalyostanin.geoshare.map.runCatchingFailure
import io.github.vitalyostanin.geoshare.permission.devicePermissions
import io.github.vitalyostanin.geoshare.project.GroupConnection
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val TAG = "geoshare.alerts"

/** Maximum number of recent alerts held by the foreground listener (Spark-safe). */
const val ALERT_QUERY_LIMIT = 25L

/** High-priority alarm channel used for `sos_triggered` (DND bypass where granted). */
const val FAMILY_SAFETY_ALARM_CHANNEL_ID = "family_safety_alarm"

/** Alert channel for low-battery, geofence, SOS-resolved, and targeted siren notices. */
const val FAMILY_ALERTS_CHANNEL_ID = "family_alerts"

private const val ALERT_NOTIFICATION_BASE_ID = 1_000
private const val ALERT_NOTIFICATION_MASK = 0x0FFF_FFFF
private val ACTOR_NAME_WAIT: Duration = Duration.ofSeconds(3)
private val SOS_VIBRATION_PATTERN = longArrayOf(0L, 600L, 250L, 600L, 250L, 800L)

/**
 * Listens to `groups/{groupId}/alerts` inside the existing foreground service
 * and dispatches local notifications with reconnect deduplication (zero Cloud Functions).
 */
class AlertNotificationDispatcher(
    private val context: Context,
    private val dedupStore: AlertDedupStore = AlertDedupStore(context),
) {
    /**
     * Subscribes to the bounded latest [ALERT_QUERY_LIMIT] alerts for [connection].
     * Retries on errors with Geoshare's standard backoff ([comingBack]).
     */
    suspend fun listen(memberId: String, deviceId: String, connection: GroupConnection) {
        val projectId = connection.projectId
        var tracker = dedupStore.load(projectId)

        alertsOf(connection)
            .orderBy(AlertField.CREATED_AT, Query.Direction.DESCENDING)
            .limit(ALERT_QUERY_LIMIT)
            .liveSnapshots()
            .comingBack("alerts")
            .collect { snapshot ->
                tracker =
                    handleSnapshot(snapshot, memberId, deviceId, projectId, connection, tracker)
            }
    }

    private suspend fun handleSnapshot(
        snapshot: QuerySnapshot,
        memberId: String,
        deviceId: String,
        projectId: String,
        connection: GroupConnection,
        current: AlertDedupTracker,
    ): AlertDedupTracker {
        val parsed = snapshot.documents.mapNotNull(::parseIncomingAlert)

        if (!current.initialized) {
            val seeded = current.seedFromInitialSnapshot(parsed)
            dedupStore.save(projectId, seeded)
            AppLog.i(TAG, "seeded alert dedup baseline for $projectId (${parsed.size} docs)")

            return seeded
        }

        val (fresh, _) = current.filterAndRecordNew(parsed)
        var tracker = current

        // Persist per alert AFTER notifyAlert so cancellation mid-loop prefers
        // a rare replay over silently dropping an unseen SOS alert.
        for (alert in fresh) {
            if (shouldNotifyAlert(alert, memberId, deviceId)) {
                notifyAlert(alert, connection)
            }

            tracker = tracker.record(alert.id, alert.createdAtMs)
            dedupStore.save(projectId, tracker)
        }

        return tracker
    }

    private suspend fun notifyAlert(alert: IncomingAlert, connection: GroupConnection) {
        if (!devicePermissions(context).notificationsGranted) {
            AppLog.w(TAG, "skipping ${alert.type.wireName} notification: permission not granted")

            return
        }

        val manager = context.getSystemService<NotificationManager>() ?: return
        val words = context.inAppLanguage()
        createAlertChannels(words)

        val actorName = resolveActorName(words, alert.actorUid, connection)
        val groupName = groupNameForNotice(words, connection)
        val (title, body) = formatAlertText(words, alert, actorName, groupName)
        val isAlarm = alert.type == AlertType.SOS_TRIGGERED
        val notification = buildAlertNotification(words, alert, title, body, isAlarm)

        try {
            manager.notify(connection.projectId, alertNotificationId(alert.id), notification)
        } catch (error: SecurityException) {
            AppLog.w(TAG, "notification refused for ${alert.type.wireName}", error)
        }
    }

    private suspend fun resolveActorName(
        words: Context,
        actorUid: String,
        connection: GroupConnection,
    ): String = withTimeoutOrNull(ACTOR_NAME_WAIT.toMillis()) {
        runCatchingFailure {
            memberDisplayName(actorUid, connection)
        }.onFailure { error ->
            AppLog.w(TAG, "could not load sender name for $actorUid", error)
        }.getOrNull()
    } ?: unnamedMember(words, actorUid)
}

/** Deterministic positive notification ID offset above Geoshare's fixed IDs (1..6). */
internal fun alertNotificationId(alertId: String): Int =
    ALERT_NOTIFICATION_BASE_ID + (alertId.hashCode() and ALERT_NOTIFICATION_MASK)

/**
 * Parses a Firestore alert snapshot into [IncomingAlert] without throwing on
 * unexpected field types (which would otherwise cancel sibling GroupLinks jobs).
 */
internal fun parseIncomingAlert(doc: DocumentSnapshot): IncomingAlert? = try {
    parseAlertFields(doc)
} catch (error: RuntimeException) {
    AppLog.w(TAG, "ignoring malformed alert ${doc.id}", error)
    null
}

private fun parseAlertFields(doc: DocumentSnapshot): IncomingAlert? {
    val type = AlertType.fromWireName(doc.get(AlertField.TYPE) as? String) ?: run {
        AppLog.w(TAG, "ignoring alert ${doc.id}: unknown type")

        return null
    }
    val actorUid = doc.get(AlertField.ACTOR_UID) as? String ?: run {
        AppLog.w(TAG, "ignoring alert ${doc.id}: missing actorUid")

        return null
    }
    val createdAt = doc.get(AlertField.CREATED_AT) as? Timestamp ?: run {
        if (!doc.metadata.hasPendingWrites()) {
            AppLog.w(TAG, "ignoring alert ${doc.id}: missing createdAt")
        }

        return null
    }
    val battery = (doc.get(AlertField.BATTERY_PERCENT) as? Number)?.toInt()

    return IncomingAlert(
        id = doc.id,
        type = type,
        actorUid = actorUid,
        createdAtMs = createdAt.toInstant().toEpochMilli(),
        message = doc.get(AlertField.MESSAGE) as? String,
        status = doc.get(AlertField.STATUS) as? String,
        batteryPercent = battery,
        zoneId = doc.get(AlertField.ZONE_ID) as? String,
        zoneName = doc.get(AlertField.ZONE_NAME) as? String,
        targetUid = doc.get(AlertField.TARGET_UID) as? String,
        targetDeviceId = doc.get(AlertField.TARGET_DEVICE_ID) as? String,
    )
}

private fun buildAlertNotification(
    words: Context,
    alert: IncomingAlert,
    title: String,
    body: String,
    isAlarm: Boolean,
) = NotificationCompat
    .Builder(
        words,
        if (isAlarm) FAMILY_SAFETY_ALARM_CHANNEL_ID else FAMILY_ALERTS_CHANNEL_ID,
    )
    .setSmallIcon(R.drawable.ic_notification)
    .setContentTitle(title)
    .setContentText(body)
    .setStyle(NotificationCompat.BigTextStyle().bigText(body))
    .setContentIntent(openAppIntent(words))
    .setAutoCancel(true)
    .setWhen(alert.createdAtMs)
    .setShowWhen(true)
    .setPriority(
        if (isAlarm) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_HIGH,
    )
    .setCategory(
        if (isAlarm) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_STATUS,
    )
    .setVisibility(
        if (isAlarm) {
            NotificationCompat.VISIBILITY_PUBLIC
        } else {
            NotificationCompat.VISIBILITY_PRIVATE
        },
    )
    .build()

private fun formatAlertText(
    words: Context,
    alert: IncomingAlert,
    actorName: String,
    groupName: String?,
): Pair<String, String> {
    val (baseTitle, body) = alertTitleAndBody(words, alert, actorName)
    val title =
        if (groupName == null) {
            baseTitle
        } else {
            words.getString(R.string.alert_in_group_suffix, baseTitle, groupName)
        }

    return title to body
}

private fun alertTitleAndBody(
    words: Context,
    alert: IncomingAlert,
    actorName: String,
): Pair<String, String> = when (alert.type) {
    AlertType.SOS_TRIGGERED -> {
        val text = alert.message?.takeIf { it.isNotBlank() }
            ?: words.getString(R.string.alert_sos_text_default)
        words.getString(R.string.alert_sos_title, actorName) to text
    }

    AlertType.SOS_RESOLVED ->
        words.getString(R.string.alert_sos_resolved_title, actorName) to
            words.getString(R.string.alert_sos_resolved_text, actorName)

    AlertType.LOW_BATTERY ->
        words.getString(R.string.alert_low_battery_title, actorName) to
            words.getString(R.string.alert_low_battery_text, alert.batteryPercent ?: 0)

    AlertType.GEOFENCE_ENTER ->
        geofenceTitleAndBody(words, R.string.alert_geofence_enter_title, alert, actorName)

    AlertType.GEOFENCE_EXIT ->
        geofenceTitleAndBody(words, R.string.alert_geofence_exit_title, alert, actorName)

    AlertType.SIREN ->
        words.getString(R.string.alert_siren_title, actorName) to
            words.getString(R.string.alert_siren_text)
}

private fun geofenceTitleAndBody(
    words: Context,
    titleRes: Int,
    alert: IncomingAlert,
    actorName: String,
): Pair<String, String> {
    val zone =
        alert.zoneName?.takeIf { it.isNotBlank() }
            ?: words.getString(R.string.alert_geofence_fallback_zone)
    val pattern = if (DateFormat.is24HourFormat(words)) "HH:mm" else "h:mm a"
    val locales = words.resources.configuration.locales
    val locale = if (locales.isEmpty) Locale.getDefault() else locales[0]
    val timeText =
        Instant.ofEpochMilli(alert.createdAtMs)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern(pattern, locale))

    return words.getString(titleRes, actorName) to
        words.getString(R.string.alert_geofence_text, zone, timeText)
}

private fun createAlertChannels(context: Context) {
    val alarmSound =
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
    val alarmAttributes =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

    ensureChannel(
        context,
        FAMILY_SAFETY_ALARM_CHANNEL_ID,
        R.string.alert_alarm_channel_name,
        NotificationManager.IMPORTANCE_HIGH,
        R.string.alert_alarm_channel_description,
    ) {
        enableVibration(true)
        vibrationPattern = SOS_VIBRATION_PATTERN
        setBypassDnd(true)
        setSound(alarmSound, alarmAttributes)
    }

    ensureChannel(
        context,
        FAMILY_ALERTS_CHANNEL_ID,
        R.string.alert_general_channel_name,
        NotificationManager.IMPORTANCE_HIGH,
        R.string.alert_general_channel_description,
    ) {
        enableVibration(true)
    }
}

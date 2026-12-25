package sk.simondev.tabula.reminders

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.core.app.NotificationCompat
import sk.simondev.tabula.MainActivity
import sk.simondev.tabula.R
import sk.simondev.tabula.core.model.uuidString
import sk.simondev.tabula.core.reminders.ReminderCategory
import sk.simondev.tabula.core.reminders.ReminderSource
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.l10n.l10n
import sk.simondev.tabula.logic.intents.AlarmSecondaryAction
import sk.simondev.tabula.logic.reminders.AlarmSpec
import sk.simondev.tabula.logic.reminders.ItemLink
import sk.simondev.tabula.logic.reminders.NotificationInterruption
import sk.simondev.tabula.logic.reminders.NotificationRequestSpec
import sk.simondev.tabula.logic.reminders.PendingNotificationInfo
import sk.simondev.tabula.logic.reminders.ReminderUserInfo
import sk.simondev.tabula.logic.routing.ItemLinkURL
import sk.simondev.tabula.logic.theme.DesignTokens
import java.time.Instant
import java.util.UUID

/** The app's notifications as Android shows them: one channel per tier, the buttons, and the ringing alarm. No decisions here. */
object ReminderNotifications {
    const val standardChannel = "reminders.standard"
    const val priorityChannel = "reminders.priority"
    const val alarmChannel = "reminders.alarm"
    const val liveChannel = "live"

    private val Context.notifications get() = getSystemService(NotificationManager::class.java)

    /** Creates the channels, and renames them after a language change. */
    fun createChannels(context: Context) = context.notifications.createNotificationChannels(listOf(
        NotificationChannel(standardChannel, context.l10n("settings.reminders.standard.title"), NotificationManager.IMPORTANCE_DEFAULT),
        NotificationChannel(priorityChannel, context.l10n("settings.reminders.timesensitive.title"), NotificationManager.IMPORTANCE_HIGH),
        NotificationChannel(alarmChannel, context.l10n("settings.reminders.alarm.title"), NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 500, 500, 500)
        },
        NotificationChannel(liveChannel, context.l10n("settings.liveActivities.title"), NotificationManager.IMPORTANCE_DEFAULT),
    ))

    /** The intent of a tap: the item's deep link, or just the app. */
    fun openIntent(context: Context, link: ItemLink?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
        if (link != null) intent.setAction(Intent.ACTION_VIEW).data = Uri.parse(ItemLinkURL.url(link))
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    fun post(context: Context, request: NotificationRequestSpec) {
        val userInfo = Bundle().apply { request.userInfo.forEach { (key, value) -> putString(key, value) } }
        val lines = listOfNotNull(request.subtitle, request.body)
        val channel = if (request.interruption == NotificationInterruption.timeSensitive) priorityChannel else standardChannel
        val builder = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification).setColor(DesignTokens.ink.light.argb)
            .setContentTitle(request.title).setContentText(lines.joinToString(" · "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setWhen(request.fireDate.toEpochMilli()).setShowWhen(true)
            .setContentIntent(openIntent(context, request.userInfo[ReminderUserInfo.source]?.let(ReminderSource::parse)?.let(ItemLink::of)))
            .setAutoCancel(true).addExtras(userInfo)
        for (action in ReminderCategory.entries.firstOrNull { it.rawValue == request.categoryID }?.actions.orEmpty()) {
            builder.addAction(0, context.l10n(action.l10nKey), broadcast(context, ReminderReceiver.respond, "${request.id}/${action.rawValue}") {
                putExtra(ReminderReceiver.extraRequest, TabulaJSON.encodeToString(request)).putExtra(ReminderReceiver.extraAction, action.rawValue)
            })
        }
        notify(context, request.id, builder.build())
    }

    // Loud alarms

    /** Rings on the alarm volume until it is answered, over the lock screen. */
    fun ring(context: Context, alarm: AlarmSpec) {
        val screen = PendingIntent.getActivity(
            context, 0, Intent(context, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = alarmBuilder(context, alarm, alarmChannel).setContentTitle(alarm.title)
            .setCategory(NotificationCompat.CATEGORY_ALARM).setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC).setOngoing(true)
            .setContentIntent(screen).setFullScreenIntent(screen, true).setDeleteIntent(alarmIntent(context, ReminderReceiver.stopAlarm, alarm))
        for ((key, action) in alarmButtons(alarm)) builder.addAction(0, context.l10n(key), alarmIntent(context, action, alarm))
        notify(context, alarmTag(alarm.id), builder.build().apply { flags = flags or Notification.FLAG_INSISTENT })
    }

    /** The answers an alarm offers, as catalog key and broadcast action: Done or Snooze, then Stop. */
    fun alarmButtons(alarm: AlarmSpec): List<Pair<String, String>> = listOfNotNull(
        when (AlarmSecondaryAction.make(alarm.sourceRawValue, alarm.snoozeSeconds != null)) {
            is AlarmSecondaryAction.MarkDone -> "alarm.button.done" to ReminderReceiver.completeAlarm
            AlarmSecondaryAction.Snooze -> "alarm.button.snooze" to ReminderReceiver.snoozeAlarm
            AlarmSecondaryAction.None -> null
        },
        "alarm.button.stop" to ReminderReceiver.stopAlarm,
    )

    /** Snoozed: counts down silently, with Stop. */
    fun postSnoozed(context: Context, alarm: AlarmSpec, again: Instant) = notify(
        context, alarmTag(alarm.id),
        alarmBuilder(context, alarm, liveChannel).setContentTitle(alarm.snoozedTitle).setSilent(true).setOngoing(true)
            .setWhen(again.toEpochMilli()).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
            .setContentIntent(openIntent(context, itemLink(alarm)))
            .addAction(0, context.l10n("alarm.button.stop"), alarmIntent(context, ReminderReceiver.stopAlarm, alarm)).build(),
    )

    /** Nobody answered, or the phone was off: what the alarm said stays readable. */
    fun postMissed(context: Context, alarm: AlarmSpec) = notify(
        context, alarmTag(alarm.id),
        alarmBuilder(context, alarm, priorityChannel).setContentTitle(alarm.title).setWhen(alarm.fireDate.toEpochMilli()).setShowWhen(true)
            .setContentIntent(openIntent(context, itemLink(alarm))).setAutoCancel(true).build(),
    )

    fun cancelAlarm(context: Context, id: UUID) = context.notifications.cancel(alarmTag(id), 1)

    private fun itemLink(alarm: AlarmSpec) = ReminderSource.parse(alarm.sourceRawValue)?.let(ItemLink::of)
    private fun alarmTag(id: UUID) = "alarm.${id.uuidString}"

    private fun alarmBuilder(context: Context, alarm: AlarmSpec, channel: String) = NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_notification).setColor(DesignTokens.ink.light.argb).setContentText(alarm.subtitle)
        .addExtras(Bundle().apply { putString(ReminderUserInfo.source, alarm.sourceRawValue) })

    fun alarmIntent(context: Context, action: String, alarm: AlarmSpec): PendingIntent =
        broadcast(context, action, alarm.id.uuidString) { putExtra(ReminderReceiver.extraSource, alarm.sourceRawValue) }

    // Shown notifications

    fun delivered(context: Context): List<PendingNotificationInfo> = context.notifications.activeNotifications.mapNotNull { shown ->
        val extras = shown.notification.extras
        val source = extras.getString(ReminderUserInfo.source) ?: return@mapNotNull null
        PendingNotificationInfo(shown.tag ?: return@mapNotNull null, userInfo = mapOf(ReminderUserInfo.source to source))
    }

    fun removeDelivered(context: Context, ids: List<String>) = ids.forEach { context.notifications.cancel(it, 1) }

    fun notify(context: Context, tag: String, notification: Notification) {
        createChannels(context)   // nothing is shown without its channel, and this may be the first code of the process
        context.notifications.notify(tag, 1, notification)
        Log.i("Tabula", "posted $tag")
    }

    /** [id] keeps the intents of different items apart (extras do not count). */
    fun broadcast(context: Context, action: String, id: String, extras: Intent.() -> Unit = {}): PendingIntent = PendingIntent.getBroadcast(
        context, 0,
        // The user waits for the answer: not behind other apps' background broadcasts.
        Intent(context, ReminderReceiver::class.java).setAction(action).setData(Uri.fromParts("tabula", id, null))
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND).apply(extras),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

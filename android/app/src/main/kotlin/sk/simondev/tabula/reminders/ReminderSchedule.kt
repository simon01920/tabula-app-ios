package sk.simondev.tabula.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import sk.simondev.tabula.MainActivity
import sk.simondev.tabula.core.model.uuidString
import sk.simondev.tabula.core.reminders.ReminderSource
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.environment.devicePreferences
import sk.simondev.tabula.logic.reminders.AlarmSpec
import sk.simondev.tabula.logic.reminders.NotificationRequestSpec
import sk.simondev.tabula.logic.reminders.ReminderUserInfo
import sk.simondev.tabula.logic.reminders.ScheduledAlarmInfo
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** What happens to a request whose time has come, by how late the phone delivers it (it was off, or its clock was moved). */
enum class DeliveryTiming {
    onTime,
    /** Still true, but too late to ring: an alarm becomes a notification. */
    late,
    /** "Due today" must not appear tomorrow. */
    stale;

    companion object {
        val ringing: Duration = Duration.ofMinutes(10)
        val grace: Duration = Duration.ofHours(1)

        /** [isLesson]: "Starts at 13:40" is worth nothing once the lesson runs. */
        fun of(fireDate: Instant, now: Instant, zone: ZoneId, isLesson: Boolean = false): DeliveryTiming = when {
            now <= fireDate + ringing -> onTime
            isLesson -> stale
            now <= fireDate + grace || fireDate.atZone(zone).toLocalDate() == now.atZone(zone).toLocalDate() -> late
            else -> stale
        }
    }
}

/** What the system alarm of [kind] sends. */
internal fun Context.deliverIntent(kind: String): PendingIntent = PendingIntent.getBroadcast(
    this, 0,
    // In the foreground queue: behind other apps' background broadcasts a reminder came 10 s late.
    Intent(this, ReminderReceiver::class.java).setAction(ReminderReceiver.deliver).setData(Uri.fromParts("tabula-due", kind, null))
        .addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
)

/** A loud alarm of ours: scheduled, ringing or snoozed. [wakeDate]: when it rings (again), or when it started ringing. */
data class PendingAlarm(val spec: AlarmSpec, val state: ScheduledAlarmInfo.State, val wakeDate: Instant) : JSONEncodable {
    override fun toJSON() = jsonObject("spec" to spec, "state" to state, "wakeDate" to wakeDate)

    companion object : JSONDecodable<PendingAlarm> {
        override fun fromJSON(json: JSONValue) = PendingAlarm(
            json.need("spec", AlarmSpec), json.need("state", Decode.enumeration<ScheduledAlarmInfo.State>()), json.need("wakeDate", Decode.instant),
        )
    }
}

/**
 * The pending reminders and loud alarms. iOS keeps them for an app; Android only wakes us, forgets every alarm on reboot, update and force stop, and
 * cannot list them. So the requests are kept here, and two system alarms are armed: for the next notification and for the next loud alarm. Everything
 * works without loading the timetable, so a reminder also arrives when the process was gone.
 */
class ReminderSchedule(private val context: Context) {
    private val preferences = context.devicePreferences
    private val alarmManager = context.getSystemService(AlarmManager::class.java)
    private val requests = load(notificationPrefix, NotificationRequestSpec).associateByTo(LinkedHashMap()) { it.id }
    private val loud = load(alarmPrefix, PendingAlarm).associateByTo(LinkedHashMap()) { it.spec.id }
    private val ringingFlow = MutableStateFlow(ringingNow())

    /** The alarms that ring now (the alarm screen shows the first and closes when there is none). */
    val ringing: StateFlow<List<AlarmSpec>> = ringingFlow

    val notifications: List<NotificationRequestSpec> @Synchronized get() = requests.values.toList()
    val alarms: List<PendingAlarm> @Synchronized get() = loud.values.toList()

    /** Exact while the system allows it (Android 12: the user can take the permission away), else as close as Android gets. */
    val isExact: Boolean get() = alarmManager.canScheduleExactAlarms()

    @Synchronized
    fun add(request: NotificationRequestSpec, now: Instant = Instant.now()) {
        // "Couldn't mark as done" is an answer to a tap: no detour through an alarm.
        if (request.fireDate <= now.plusSeconds(2)) return ReminderNotifications.post(context, request)
        requests[request.id] = request
        save(notificationPrefix + request.id, request)
        arm()
    }

    @Synchronized
    fun removeNotifications(ids: Collection<String>) {
        ids.forEach { requests -= it }
        preferences.edit { ids.forEach { remove(notificationPrefix + it) } }
        arm()
    }

    @Synchronized
    fun add(alarm: AlarmSpec) = put(PendingAlarm(alarm, ScheduledAlarmInfo.State.scheduled, alarm.fireDate))

    /** Stops, un-snoozes or unschedules an alarm. */
    @Synchronized
    fun removeAlarm(id: UUID) {
        if (loud.remove(id) == null) return
        preferences.edit { remove(alarmPrefix + id.uuidString) }
        ReminderNotifications.cancelAlarm(context, id)
        ringingFlow.value = ringingNow()
        arm()
    }

    @Synchronized
    fun snooze(id: UUID, now: Instant = Instant.now()) {
        val alarm = loud[id] ?: return
        val again = now.plusSeconds(alarm.spec.snoozeSeconds ?: return)
        put(PendingAlarm(alarm.spec, ScheduledAlarmInfo.State.countdown, again))
        ReminderNotifications.postSnoozed(context, alarm.spec, again)
    }

    private fun put(alarm: PendingAlarm) {
        loud[alarm.spec.id] = alarm
        save(alarmPrefix + alarm.spec.id.uuidString, alarm)
        ringingFlow.value = ringingNow()
        arm()
    }

    /** Delivers everything whose time has come and arms the next wake-up. Safe to call at any time. */
    @Synchronized
    fun deliverDue(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()) {
        val due = requests.values.filter { it.fireDate <= now }.sortedBy { it.fireDate }
        for (request in due) {
            val isLesson = request.userInfo[ReminderUserInfo.source]?.let(ReminderSource::parse) is ReminderSource.Lesson
            if (DeliveryTiming.of(request.fireDate, now, zone, isLesson) != DeliveryTiming.stale) ReminderNotifications.post(context, request)
        }
        val dueAlarms = loud.values.filter { silentDate(it) <= now }.sortedBy { it.wakeDate }
        for (alarm in dueAlarms) {
            val timing = if (alarm.state == ScheduledAlarmInfo.State.alerting) DeliveryTiming.late else DeliveryTiming.of(alarm.wakeDate, now, zone, ReminderSource.parse(alarm.spec.sourceRawValue) is ReminderSource.Lesson)
            if (timing == DeliveryTiming.onTime) {
                put(alarm.copy(state = ScheduledAlarmInfo.State.alerting, wakeDate = now))
                ReminderNotifications.ring(context, alarm.spec)
            } else {
                removeAlarm(alarm.spec.id)
                if (timing == DeliveryTiming.late) ReminderNotifications.postMissed(context, alarm.spec)
            }
        }
        removeNotifications(due.map { it.id })   // also arms
    }

    /** When something has to happen with an alarm: ring, or, while it rings, give up after [DeliveryTiming.ringing]. */
    private fun silentDate(alarm: PendingAlarm) =
        if (alarm.state == ScheduledAlarmInfo.State.alerting) alarm.wakeDate + DeliveryTiming.ringing else alarm.wakeDate

    private fun ringingNow() = loud.values.filter { it.state == ScheduledAlarmInfo.State.alerting }.map { it.spec }

    /** Sets the two system alarms. Cheap and repeatable: at process start, and after every change. */
    @Synchronized
    fun arm() {
        val (ringing, waiting) = loud.values.partition { it.state == ScheduledAlarmInfo.State.alerting }
        val quiet = (requests.values.map { it.fireDate } + ringing.map(::silentDate)).minOrNull()
        val next = waiting.minOfOrNull { it.wakeDate }
        val exact = isExact
        val quietIntent = context.deliverIntent("notifications")
        when {
            quiet == null -> alarmManager.cancel(quietIntent)
            exact -> alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, quiet.toEpochMilli(), quietIntent)
            else -> alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, quiet.toEpochMilli(), quietIntent)
        }
        val loudIntent = context.deliverIntent("alarms")
        when {
            next == null -> alarmManager.cancel(loudIntent)
            exact -> alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(next.toEpochMilli(), openAppIntent()), loudIntent)
            else -> alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toEpochMilli(), loudIntent)
        }
    }

    private fun openAppIntent() = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    // `apply`, not `commit`: a plan of 64 is one write, and Android finishes it before it ends a receiver or stops the activity.
    private fun save(key: String, value: JSONEncodable) = preferences.edit { putString(key, TabulaJSON.encodeToString(value)) }

    private fun <T : Any> load(prefix: String, type: JSONDecodable<T>): List<T> = preferences.all.filterKeys { it.startsWith(prefix) }.mapNotNull { (key, text) ->
        try {
            TabulaJSON.decode(type, (text as String).toByteArray())
        } catch (error: DecodingError) {
            Log.w("Tabula", "unreadable $key", error)   // the next re-plan schedules it again
            preferences.edit { remove(key) }
            null
        }
    }

    private companion object {
        const val notificationPrefix = "reminder."
        const val alarmPrefix = "alarm."
    }
}

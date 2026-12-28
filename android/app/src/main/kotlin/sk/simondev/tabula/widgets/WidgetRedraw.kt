package sk.simondev.tabula.widgets

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import sk.simondev.tabula.TabulaApplication
import sk.simondev.tabula.environment.devicePreferences
import sk.simondev.tabula.logic.widgets.*
import sk.simondev.tabula.reminders.async
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * Android has no widget timelines, so the app redraws: at the planner's next boundary (a widget must not show a lesson that ended) and, while a
 * countdown or a lesson's progress is on screen, every minute. The alarm does not wake the phone; one that is due arrives when the screen goes on.
 */
object WidgetRedraw {
    /** The alarm comes this much earlier (ms) and waits: starting the process takes seconds, in which a countdown would run below zero. */
    const val lead = 3000L

    /** Changes with every redraw. A running Glance session composes again only when something it reads changes. */
    val revision = MutableStateFlow(0)

    /** Draws every placed widget and the running live updates, and arms the next redraw. */
    suspend fun now(context: Context) {
        revision.value++
        for (widget in TabulaWidget.all) widget.updateAll(context)
        (context.applicationContext as TabulaApplication).services.liveActivities.draw()
        rearm(context)
    }

    /** [arm] with the snapshot file read off the main thread. */
    suspend fun rearm(context: Context) {
        val now = Instant.now()
        arm(context, now, withContext(Dispatchers.IO) { placedDates(context, now) })
    }

    fun arm(context: Context, now: Instant = Instant.now(), placed: List<Instant> = placedDates(context, now)) {
        val dates = placed + listOfNotNull((context.applicationContext as TabulaApplication).services.liveActivities.nextDraw(now))
        val alarms = context.getSystemService(AlarmManager::class.java)
        val next = dates.minOrNull()
        val intent = PendingIntent.getBroadcast(
            context, 0, Intent(context, WidgetRedrawReceiver::class.java).putExtra("at", (next ?: now).toEpochMilli()).addFlags(Intent.FLAG_RECEIVER_FOREGROUND), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val at = (next ?: now).toEpochMilli() - lead
        when {
            next == null -> alarms.cancel(intent)
            alarms.canScheduleExactAlarms() -> alarms.setExact(AlarmManager.RTC, at, intent)
            else -> alarms.setWindow(AlarmManager.RTC, at, Duration.ofMinutes(10).toMillis(), intent)
        }
        Log.d("Tabula", "next redraw $next")
    }

    /** The next redraw of each placed widget. */
    private fun placedDates(context: Context, now: Instant): List<Instant> {
        val placed = TabulaWidget.all.flatMap { widget -> widget.placedIds(context).map { widget to it } }
        if (placed.isEmpty()) return emptyList()
        val snapshot = WidgetSnapshotStore.read(context.filesDir)
        return placed.map { (widget, id) -> widget.nextDate(snapshot?.selecting(WidgetChoices.timetableID(context, id)), now, ZoneId.systemDefault()) }
    }
}

/** When to draw again: the plan's next entry or its reload date, or the next full minute (of the countdown) while [ticks]. Never sooner than 1 s. */
internal fun nextRedraw(now: Instant, entries: List<Instant>, reloadDate: Instant, countdownTo: Instant?): Instant {
    val boundary = entries.firstOrNull { it > now } ?: reloadDate
    return maxOf(now.plusSeconds(1), if (countdownTo == null) boundary else minOf(boundary, nextMinute(now, countdownTo)))
}

/** The next instant at which the minutes left until [target] change: a whole number of minutes before it. */
internal fun nextMinute(now: Instant, target: Instant): Instant = target.minus(Duration.ofMinutes(Duration.between(now, target).minusNanos(1).toMinutes()))

class WidgetRedrawReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = async {
        delay((intent.getLongExtra("at", 0) - System.currentTimeMillis()).coerceIn(0, WidgetRedraw.lead))
        WidgetRedraw.now(context)
    }
}

/** Which timetable a placed *Now & Next* or *Today* widget shows (null = the active one). */
object WidgetChoices {
    private fun key(appWidgetId: Int) = "widget.timetable.$appWidgetId"
    fun timetableID(context: Context, appWidgetId: Int): String? = context.devicePreferences.getString(key(appWidgetId), null)
    fun save(context: Context, appWidgetId: Int, timetableID: String?) = context.devicePreferences.edit().putString(key(appWidgetId), timetableID).apply()
    fun remove(context: Context, appWidgetIds: IntArray) =
        context.devicePreferences.edit().apply { appWidgetIds.forEach { remove(key(it)) } }.apply()
}

package sk.simondev.tabula.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import sk.simondev.tabula.TabulaApplication
import sk.simondev.tabula.core.model.parseUUID
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.logic.intents.IntentAction
import sk.simondev.tabula.logic.reminders.DeliveredNotification
import sk.simondev.tabula.logic.reminders.NotificationRequestSpec
import sk.simondev.tabula.logic.reminders.NotificationResponseAction

private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

/** Runs [work] and keeps the process alive until it is done. */
fun BroadcastReceiver.async(work: suspend () -> Unit) {
    val pending = goAsync()
    receiverScope.launch { try { work() } finally { pending.finish() } }
}

/** Everything that happens to reminders outside the app's screens. Works while the process was gone; never opens the app. Not exported. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as TabulaApplication
        val id = intent.data?.schemeSpecificPart
        when (intent.action) {
            deliver -> {
                app.silence.update()   // first: a reminder that waited for the lesson's end must ring
                app.schedule.deliverDue()
            }
            respond -> {
                val request = TabulaJSON.decode(NotificationRequestSpec, intent.getStringExtra(extraRequest)!!.toByteArray())
                ReminderNotifications.removeDelivered(context, listOf(request.id))   // iOS takes an answered notification away by itself
                async { app.services.reminders.handle(NotificationResponseAction.Custom(intent.getStringExtra(extraAction)!!), DeliveredNotification(request)) }
            }
            stopAlarm -> parseUUID(id!!)?.let(app.schedule::removeAlarm)
            snoozeAlarm -> parseUUID(id!!)?.let { app.schedule.snooze(it) }
            completeAlarm -> {
                // Silent at once, whatever happens to the item.
                parseUUID(id!!)?.let(app.schedule::removeAlarm)
                IntentAction.ofAlarm(intent.getStringExtra(extraSource).orEmpty())?.let { action -> async { app.services.intents.perform(action) } }
            }
            completeTask -> IntentAction.ofTask(id)?.let { action -> async { app.services.intents.perform(action) } }
        }
    }

    companion object {
        const val deliver = "sk.simondev.tabula.DELIVER"
        const val respond = "sk.simondev.tabula.RESPOND"
        const val stopAlarm = "sk.simondev.tabula.STOP_ALARM"
        const val snoozeAlarm = "sk.simondev.tabula.SNOOZE_ALARM"
        const val completeAlarm = "sk.simondev.tabula.COMPLETE_ALARM"
        /** The checkbox of the Homework widget. */
        const val completeTask = "sk.simondev.tabula.COMPLETE_TASK"
        const val extraRequest = "request"
        const val extraAction = "action"
        const val extraSource = "source"
    }
}

/**
 * Reboot, app update, clock, time zone, language, and exact alarms allowed again: Android dropped our alarms, or the plan's times and texts changed.
 * What is pending is armed first (needs no timetable), then everything is planned anew.
 */
class SystemEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in actions) return
        val app = context.applicationContext as TabulaApplication
        app.silence.update()
        app.schedule.deliverDue()
        async { app.services.refreshAll() }
    }

    private companion object {
        val actions = setOf(
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_LOCALE_CHANGED, android.app.AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )
    }
}

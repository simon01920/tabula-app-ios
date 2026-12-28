package sk.simondev.tabula.debug

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.reminders.ReminderHealthStatus
import sk.simondev.tabula.reminders.ReminderSystemState
import sk.simondev.tabula.reminders.ReplanReason
import sk.simondev.tabula.reminders.rememberReminderHealth
import sk.simondev.tabula.settings.startSafely

// What the re-plan coordinator and the live updates did last, the health rows, and buttons for trying them on a device.
// Developer-facing: never shipped, not translated.

@Composable
fun ReminderDebugSection() {
    val model = appModel
    val context = LocalContext.current
    val reminders = LocalServices.current.reminders
    val health = rememberReminderHealth()
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        ReminderSystemState.markNotificationsAsked(context)
        message = "notifications: " + if (it) "granted" else "denied"
        health.refresh()
    }
    Section("Reminders — coordinator") {
        Probe("Clients", if (model.environment.let { it.seed == null || it.launchOptions.liveReminders }) "live (notifications, alarms)" else "in-memory fakes (seed mode)")
        Probe("Last run", reminders.lastRun)
        reminders.lastResult?.let { result ->
            val report = result.report
            Probe("Plan", "${result.plan.notifications.size} notifications, ${result.plan.alarms.size} alarms, ${result.plan.dropped.size} dropped, saturated: ${result.plan.isSaturated}")
            Probe(
                "Applied", "+${report.notificationsAdded} −${report.notificationsRemoved} =${report.notificationsUnchanged} notifications; " +
                    "+${report.alarmsScheduled} −${report.alarmsCancelled} =${report.alarmsUnchanged} alarms; stale snoozes −${report.staleSnoozesRemoved}",
            )
            val failures = report.notificationFailures + report.alarmFailures
            if (failures.isNotEmpty() || report.alarmLimitReached) {
                Probe("Failures", failures.joinToString("; ") + if (report.alarmLimitReached) " · alarm limit reached" else "", isError = true)
            }
            Probe("Alarm authorization", "${result.alarmAuthorization}")
            Probe("Next re-plan", "${result.plan.nextReplanDate}")
            result.notices.forEach { Probe("Notice", model.renderer.string(it)) }
            result.plan.notifications.firstOrNull()?.let { Probe("Next notification", "${it.fireDate} · ${it.effectiveTier} · ${model.renderer.string(it.content.title)}") }
        }
        Probe("Background refresh request", reminders.lastBackgroundRequest ?: "–")
        Probe("Learned alarm limit", reminders.engine.state.learnedAlarmLimit?.let { "${it.count} (since ${it.learnedAt})" } ?: "none")
        ButtonRow("Re-plan now", { scope.launch { reminders.replanNow(ReplanReason.environment) } })
    }
    Section("Reminders — health check") {
        health.items.forEach { item ->
            key(item.kind) { Probe(l10n(item.titleKey), "${item.status}: ${model.renderer.string(item.detail)}", isError = item.status == ReminderHealthStatus.problem) }
        }
        ButtonRow("Refresh health check", { health.refresh() })
        ButtonRow("Request notification permission", {
            if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) else message = "notifications: no prompt before Android 13"
        })
        ButtonRow("Request alarm permission", {
            val page = ReminderSystemState.alarmSettings(context)
            if (page == null) message = "alarms: authorized" else context.startSafely(page)
        })
        ButtonRow("Send test notification (5 s, lock the phone)", { scope.launch { message = "test notification (5 s): ${reminders.sendTestNotification()}" } })
        ButtonRow("Schedule test alarm (60 s)", { scope.launch { message = "test alarm (60 s): ${reminders.sendTestAlarm()}" } })
        message?.let { Probe("Result", it) }
    }
}

@Composable
fun LiveActivityDebugSection() {
    val liveActivities = LocalServices.current.liveActivities
    val scope = rememberCoroutineScope()
    Section("Live Activities") {
        val lastRun = liveActivities.lastRun   // read first: the rows below change with a run
        Probe("System enabled", "${liveActivities.systemEnabled}")
        Probe("Last run", lastRun)
        Probe("Next evaluation", liveActivities.nextEvaluation?.toString() ?: "–")
        Probe("Activity running", "${liveActivities.hasRunningActivity}")
        ButtonRow("Run the Live Activity planner now", { scope.launch { liveActivities.refresh() } })
    }
}

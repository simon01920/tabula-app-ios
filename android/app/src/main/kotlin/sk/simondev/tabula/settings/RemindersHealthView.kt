package sk.simondev.tabula.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.reminders.*
import sk.simondev.tabula.logic.settings.ReminderHealthTriage
import sk.simondev.tabula.reminders.*

// Settings → Reminders → Test reminders & troubleshoot. The summary counts ONLY user-fixable problems; app-side limits never turn
// it into a warning. "Checks": one row per user-facing check, status shown by symbol shape + colour. "Technical details"
// (collapsed): scheduled reminders, limits, silent mode, stopped or locked app.

@Composable
fun RemindersHealthView() {
    val model = appModel
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val health = rememberReminderHealth()
    val delivery = reminderDelivery
    var showsExplainer by remember { mutableStateOf(false) }
    var testMessage by remember { mutableStateOf<String?>(null) }
    var isTesting by remember { mutableStateOf(false) }
    var showsTechnical by remember { mutableStateOf(false) }
    val items = health.items
    val technical = ReminderHealthTriage.technical(items)

    fun perform(action: ReminderHealthAction, item: ReminderHealthItem) {
        when (action) {
            ReminderHealthAction.requestNotifications -> showsExplainer = true
            ReminderHealthAction.requestAlarms -> ReminderSystemState.alarmSettings(context)?.let(context::startSafely)
            ReminderHealthAction.openNotificationSettings -> context.openNotificationSettings()
            ReminderHealthAction.openAppSettings -> when (item.kind) {
                // Do Not Disturb is overridden per notification channel.
                ReminderHealthItem.Kind.focus -> context.openNotificationSettings()
                ReminderHealthItem.Kind.alarms, ReminderHealthItem.Kind.notifications -> context.startSafely(ReminderSystemState.alarmSettings(context) ?: context.appDetails())
                else -> context.startSafely(context.appDetails())
            }
        }
    }

    fun run(test: suspend () -> String) {
        isTesting = true
        testMessage = null
        scope.launch {
            testMessage = test()
            isTesting = false
        }
    }

    NavigationPage(l10n("settings.reminder-health.title")) {
        Refreshable({ health.refresh() }) {
            Form {
                Section {
                    val status = ReminderHealthTriage.summaryStatus(items)
                    Label(
                        icon = { HealthStatusIcon(status) },
                        modifier = Modifier.heightIn(min = 44.dp).semantics(mergeDescendants = true) {}, style = LabelStyle.Adaptive,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(l10n(ReminderHealthPresentation.summaryKey(status)), font = Font.headline)
                            Text(l10n("health.summary.footer"), font = Font.subheadline, color = Color.secondary)
                        }
                    }
                }
                Section(header = l10n("health.checks.title")) {
                    for (item in ReminderHealthTriage.checks(items)) HealthRow(item, ReminderHealthTriage.fallbackAction(item)) { perform(it, item) }
                }
                if (technical.isNotEmpty()) Section {
                    DisclosureGroup(showsTechnical, { showsTechnical = it }, { Text(l10n("health.technical.title")) }) {
                        for (item in technical) HealthRow(item, ReminderHealthTriage.fallbackAction(item)) { perform(it, item) }
                    }
                }
                Section(header = l10n("health.tests.title"), footer = l10n("health.tests.footer")) {
                    ButtonRow(l10n("health.test.notification"), {
                        run { model.renderer.string(ReminderHealthPresentation.testNotificationKey(delivery!!.sendTestNotification())) }
                    }, icon = "bell.badge", enabled = delivery != null && !isTesting)
                    if (health.input.alarmAuthorization == AlarmAuthorization.authorized) {
                        ButtonRow(l10n("health.test.alarm"), {
                            run { model.renderer.string(ReminderHealthPresentation.testAlarmKey(delivery!!.sendTestAlarm())) }
                        }, icon = "alarm", enabled = delivery != null && !isTesting)
                    }
                    testMessage?.let { Text(it, font = Font.subheadline, color = Color.secondary) }
                }
            }
        }
    }
    ReminderPermissionSheetHost(showsExplainer) { showsExplainer = false }
}

@Composable
private fun HealthRow(item: ReminderHealthItem, action: ReminderHealthAction?, perform: (ReminderHealthAction) -> Unit) {
    val model = appModel
    Column(Modifier.padding(vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
        Label(icon = { HealthStatusIcon(item.status) }, modifier = Modifier.semantics(mergeDescendants = true) {}, style = LabelStyle.Adaptive) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(l10n(item.titleKey), font = Font.headline)
                Text(model.renderer.string(item.detail), font = Font.subheadline, color = Color.secondary)
            }
        }
        if (action != null) {
            Button({ perform(action) }, style = ButtonStyle.Bordered) {
                Box(Modifier.heightIn(min = 44.dp), Alignment.Center) { Text(l10n(action.titleKey)) }
            }
        }
    }
}

private fun Context.appDetails() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))

private fun Context.openNotificationSettings() =
    startSafely(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))

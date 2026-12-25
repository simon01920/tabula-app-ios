package sk.simondev.tabula.reminders

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.appshell.ClosesForDeepLink
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.reminders.NotificationAuthorization
import sk.simondev.tabula.settings.startSafely

// Pre-explainer for the notification permission (route `reminders.permission`). Shown in context: the first time a reminder
// rule is switched on, from the health check while the permission is "not determined", and once after the user saves a task
// or exam that would get a reminder (presented by the shell). Closing it without allowing is remembered per install. Never at
// launch. "Allow notifications" is the only place that triggers the system prompt; if it was already refused, the sheet
// offers the system settings instead. Android 12 has no prompt, so nothing opens this there.

@Composable
fun ReminderPermissionSheet() {
    val model = appModel
    val context = LocalContext.current
    val dismiss = LocalDismiss.current
    val delivery = reminderDelivery
    val health = rememberReminderHealth()
    val isDenied = health.input.notifications.authorization == NotificationAuthorization.denied
    var isRequesting by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        isRequesting = false
        dismiss()
    }
    // Every entry point: closing while the permission is still not determined records the decline.
    DisposableEffect(Unit) { onDispose { delivery?.permissionExplainerClosed() } }

    NavigationStack {
        NavigationPage(l10n("reminders.permission.title")) {
            Form {
                Section { Label(l10n("reminders.permission.why"), "bell.badge", Modifier.heightIn(min = 44.dp)) }
                Section(
                    header = l10n("reminders.permission.delivered.title"),
                    footer = l10n(if (isDenied) "reminders.permission.denied" else "reminders.permission.footer"),
                ) {
                    Point("reminders.permission.point.due", "checklist")
                    Point("reminders.permission.point.exams", "pencil.and.list.clipboard")
                    Point("reminders.permission.point.control", "slider.horizontal.3")
                }
                Section(background = Color.Transparent) {
                    Button(
                        l10n(if (isDenied) "health.action.openSettings" else "reminders.permission.allow"),
                        {
                            if (isDenied) {
                                context.startSafely(
                                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                                )
                                dismiss()
                            } else if (Build.VERSION.SDK_INT >= 33 && model.environment.seed == null) {
                                isRequesting = true
                                ReminderSystemState.markNotificationsAsked(model)
                                request.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                dismiss()
                            }
                        },
                        Modifier.fillMaxWidth(), style = ButtonStyle.BorderedProminent, size = ControlSize.Large, enabled = !isRequesting,
                    )
                    TapRow({ dismiss() }, insets = PaddingValues(0.dp)) {
                        Text(l10n("reminders.permission.notNow"), Modifier.fillMaxWidth(), color = Color.ink, align = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
private fun Point(key: String, symbol: String) = Label(l10n(key), symbol, Modifier.heightIn(min = 44.dp))

/** `.reminderPermissionSheet(isPresented:)`: the pre-explainer as a sheet of this screen (closed for a notification deep link). */
@Composable
fun ReminderPermissionSheetHost(isPresented: Boolean, onDismiss: () -> Unit) {
    Sheet(isPresented, onDismiss) { ReminderPermissionSheet() }
    ClosesForDeepLink(onDismiss)
}

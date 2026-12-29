package sk.simondev.tabula.settings

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.launch
import sk.simondev.tabula.TabulaApplication
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.reminders.ReplanReason

// Settings → Reminders → Quiet During Lessons (route `settings.quiet`, STUDENT_TOOLS.md §2): the switch (the planner moves reminders to the
// lesson's end) and, instead of the iPhone's Focus steps, "Silence This Phone": Do Not Disturb by a rule of our own (`PhoneSilence`).

@Composable
fun SettingsQuietView() {
    val model = appModel
    NavigationPage(l10n("settings.quiet.title")) {
        Form {
            Section(footer = l10n("settings.quiet.footer")) {
                Toggle(l10n("settings.quiet.toggle"), model.settings.quietDuringLessons == true, { on ->
                    model.apply(DatabaseMutation.settings { it.copy(quietDuringLessons = if (on) true else null) })
                }, Modifier.heightIn(min = 44.dp), enabled = !model.isReadOnly)
            }
            PhoneSilenceSection()
        }
    }
}

/** The switch shows what the user wants; what is missing for it stands below with the way to the system page that grants it. */
@Composable
private fun PhoneSilenceSection() {
    val context = LocalContext.current
    val silence = (context.applicationContext as TabulaApplication).silence
    val reminders = LocalServices.current.reminders
    val scope = rememberCoroutineScope()
    val isLive = appModel.environment.seed == null   // screenshots never touch the phone
    var isWanted by remember { mutableStateOf(isLive && silence.isWanted) }
    var hasAccess by remember { mutableStateOf(!isLive || silence.hasAccess) }
    var isExact by remember { mutableStateOf(!isLive || silence.isExact) }
    fun read() {
        if (!isLive) return
        silence.update()   // the rule may have been deleted, or the access granted, in the system settings
        isWanted = silence.isWanted
        hasAccess = silence.hasAccess
        isExact = silence.isExact
    }
    LifecycleResumeEffect(Unit) {
        read()
        onPauseOrDispose {}
    }
    Section(header = l10n("settings.quiet.phone.header"), footer = l10n("settings.quiet.phone.footer")) {
        Toggle(l10n("settings.quiet.phone.toggle"), isWanted, { on ->
            if (isLive) {
                silence.setWanted(on)
                read()
                if (on) scope.launch { reminders.replanNow(ReplanReason.permission) }
            } else isWanted = on
        }, Modifier.heightIn(min = 44.dp))
        if (isWanted && !hasAccess) {
            Label(l10n("settings.quiet.phone.access"), AppSymbol.warning)
            ButtonRow(l10n("settings.quiet.phone.access.button"), {
                // The list of apps: the page of one app is no public API.
                context.startSafely(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            })
        } else if (isWanted && !isExact) {
            Label(l10n("settings.quiet.phone.exact"), AppSymbol.warning)
            ButtonRow(l10n("settings.quiet.phone.exact.button"), {
                context.startSafely(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, "package:${context.packageName}".toUri()))
            })
        }
    }
}

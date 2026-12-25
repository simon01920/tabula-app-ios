package sk.simondev.tabula.settings

import android.content.Intent
import android.app.NotificationManager
import android.provider.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import androidx.lifecycle.compose.LifecycleResumeEffect
import sk.simondev.tabula.core.entitlements.ProFeature
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.state.AppModel

// Settings → Live updates: switches for the current-lesson and the exam-day ongoing notification, "Start automatically", and a
// link to the system settings when Tabula's notifications are off. The choices are device-local, not part of the synced data.

/** `LiveActivityPreferences`: what the user chose. The live-update engine reads it from here. */
data class LiveActivityPreferences(
    val lessonEnabled: Boolean = true,
    val examEnabled: Boolean = true,
    /** Off by default: every scheduled start alerts the user. */
    val autoStart: Boolean = false,
) {
    fun save(model: AppModel) {
        model.environment.preferences.edit {
            putBoolean(lessonKey, lessonEnabled)
            putBoolean(examKey, examEnabled)
            putBoolean(autoKey, autoStart)
        }
        saves++
    }

    companion object {
        private const val lessonKey = "tabula.liveActivity.lesson"
        private const val examKey = "tabula.liveActivity.exam"
        private const val autoKey = "tabula.liveActivity.auto"

        /** Preferences are not observable: screens that show them (the Settings root) redraw after a [save]. */
        private var saves by mutableIntStateOf(0)

        fun load(model: AppModel): LiveActivityPreferences {
            saves
            return model.environment.preferences.let {
                LiveActivityPreferences(it.getBoolean(lessonKey, true), it.getBoolean(examKey, true), it.getBoolean(autoKey, false))
            }
        }
    }
}

@Composable
fun SettingsLiveActivitiesView() {
    val model = appModel
    val context = LocalContext.current
    var preferences by remember { mutableStateOf(LiveActivityPreferences.load(model)) }
    var systemEnabled by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        systemEnabled = model.environment.seed != null || context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        onPauseOrDispose {}
    }
    val entitled = model.entitlements.isAllowed(ProFeature.liveActivity)

    fun change(new: LiveActivityPreferences) {
        preferences = new
        new.save(model)
    }

    NavigationPage(l10n("settings.liveActivities.title")) {
        Form {
            if (!systemEnabled) Section {
                Label(l10n("settings.liveActivities.disabled"), "exclamationmark.triangle")
                ButtonRow(l10n("health.action.openSettings"), {
                    context.startSafely(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                })
            }
            Section(footer = l10n(if (entitled) "settings.liveActivities.footer" else "widget.pro.title")) {
                Toggle(l10n("settings.liveActivities.lesson"), preferences.lessonEnabled, { change(preferences.copy(lessonEnabled = it)) },
                    icon = "book.closed", enabled = entitled)
                Toggle(l10n("settings.liveActivities.exam"), preferences.examEnabled, { change(preferences.copy(examEnabled = it)) },
                    icon = "graduationcap", enabled = entitled)
            }
            Section(footer = l10n("settings.liveActivities.autoStart.footer")) {
                Toggle(l10n("settings.liveActivities.autoStart"), preferences.autoStart, { change(preferences.copy(autoStart = it)) },
                    icon = "clock.badge.checkmark", enabled = entitled && (preferences.lessonEnabled || preferences.examEnabled))
            }
        }
    }
}

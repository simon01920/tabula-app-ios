package sk.simondev.tabula.reminders

import android.Manifest
import android.app.ActivityManager
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import androidx.lifecycle.compose.LifecycleResumeEffect
import sk.simondev.tabula.environment.devicePreferences
import sk.simondev.tabula.core.reminders.ReminderPlan
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.reminders.*
import sk.simondev.tabula.state.AppModel

/**
 * What the reminder screens need from the engine behind [ReminderCoordinator]. The screens read the system themselves; only
 * sending, the plan and the channel names come from here. Until the coordinator implements it, the test buttons are hidden.
 */
interface ReminderDelivery {
    /** All pending requests of the app. */
    val pendingCount: Int
    val lastPlan: ReminderPlan?
    /** The notification channels reminders are posted on. */
    val channelIds: List<String>
    /** The high-importance channel behind the Priority tier. */
    val priorityChannelId: String
    suspend fun sendTestNotification(): NotificationAddOutcome
    suspend fun sendTestAlarm(): AlarmScheduleOutcome
    /** The pre-explainer closed; without a permission the root offer is not repeated. */
    fun permissionExplainerClosed()
}

val reminderDelivery: ReminderDelivery?
    @Composable @ReadOnlyComposable get() = (LocalServices.current.reminders as Any) as? ReminderDelivery

/** Permissions and device state as the system reports them. */
object ReminderSystemState {
    private const val askedKey = "tabula.reminders.notificationsAsked"

    /** Kept out of Android's backup: a new phone has not asked yet. */
    fun markNotificationsAsked(context: Context) = context.devicePreferences.edit { putBoolean(askedKey, true) }

    fun notificationAuthorization(context: Context, model: AppModel): NotificationAuthorization {
        if (model.environment.seed != null) return NotificationAuthorization.authorized
        val manager = context.getSystemService(NotificationManager::class.java)
        // Android 12 has no runtime permission: notifications are on until switched off.
        val granted = Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return when {
            granted && manager.areNotificationsEnabled() -> NotificationAuthorization.authorized
            !granted && !context.devicePreferences.getBoolean(askedKey, false) -> NotificationAuthorization.notDetermined
            else -> NotificationAuthorization.denied
        }
    }

    /** Exact alarms and, from Android 14, the full-screen alarm: both are needed for a loud alarm to ring over the lock screen. */
    fun alarmAuthorization(context: Context): AlarmAuthorization =
        if (alarmSettings(context) == null) AlarmAuthorization.authorized else AlarmAuthorization.denied

    /** The system page that grants what loud alarms still lack; null when nothing is missing. */
    fun alarmSettings(context: Context): Intent? {
        val action = when {
            !context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms() -> Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM
            Build.VERSION.SDK_INT >= 34 && !context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent() ->
                Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT
            else -> return null
        }
        return Intent(action, Uri.fromParts("package", context.packageName, null))
    }

    fun read(context: Context, model: AppModel, delivery: ReminderDelivery?): ReminderHealthInput {
        val database = model.database
        // Seed runs (screenshots) show the state of the iOS pictures and never ask the system.
        if (model.environment.seed != null) {
            return ReminderHealthInput(
                NotificationSettingsSnapshot(NotificationAuthorization.authorized, NotificationSettingState.enabled),
                AlarmAuthorization.authorized, DeviceReminderState(false, BackgroundRefreshState.available), 0, lastPlan = null,
                database = database,
            )
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        var authorization = notificationAuthorization(context, model)
        // A reminder channel switched off blocks reminders like the app switch does.
        val blocked = delivery?.channelIds.orEmpty().any { manager.getNotificationChannel(it)?.importance == NotificationManager.IMPORTANCE_NONE }
        if (blocked && authorization == NotificationAuthorization.authorized) authorization = NotificationAuthorization.denied
        val priority = delivery?.priorityChannelId?.let(manager::getNotificationChannel)
        return ReminderHealthInput(
            NotificationSettingsSnapshot(
                authorization,
                if (priority == null || priority.importance >= NotificationManager.IMPORTANCE_HIGH) NotificationSettingState.enabled
                else NotificationSettingState.disabled,
            ),
            alarmAuthorization(context),
            DeviceReminderState(
                context.getSystemService(PowerManager::class.java).isPowerSaveMode,
                if (context.getSystemService(ActivityManager::class.java).isBackgroundRestricted) BackgroundRefreshState.denied
                else BackgroundRefreshState.available,
                context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms(),
            ),
            delivery?.pendingCount ?: 0, lastPlan = delivery?.lastPlan, database = database,
        )
    }

    /** True when the system prompt has not been shown yet, so the pre-explainer should come first (never on Android 12). */
    fun shouldExplainNotificationPermission(context: Context, model: AppModel): Boolean =
        notificationAuthorization(context, model) == NotificationAuthorization.notDetermined
}

/** The health rows, read again when a screen comes back to the front (permission dialog, system settings) and on data changes. */
class ReminderHealth(val input: ReminderHealthInput, val refresh: () -> Unit) {
    val items = ReminderHealthCheck.evaluate(input)
}

@Composable
fun rememberReminderHealth(): ReminderHealth {
    val model = appModel
    val context = LocalContext.current
    val delivery = reminderDelivery
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        tick++
        onPauseOrDispose {}
    }
    val input = remember(tick, model.database) { ReminderSystemState.read(context, model, delivery) }
    return ReminderHealth(input) { tick++ }
}

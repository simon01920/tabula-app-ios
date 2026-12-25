package sk.simondev.tabula.reminders

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sk.simondev.tabula.logic.reminders.*

/** The real [NotificationCenterClient]: [ReminderSchedule] keeps the pending requests, Android the shown ones. */
class LiveNotificationCenterClient(
    private val context: Context, private val schedule: ReminderSchedule, private val authorization: () -> NotificationAuthorization,
) : NotificationCenterClient {
    override suspend fun pendingRequests() = schedule.notifications.map { PendingNotificationInfo(it.id, it.fireDate, it.userInfo) }

    override suspend fun add(request: NotificationRequestSpec): NotificationAddOutcome = withContext(Dispatchers.IO) {
        schedule.add(request)
        NotificationAddOutcome.Added
    }

    override suspend fun removePending(ids: List<String>) = withContext(Dispatchers.IO) { schedule.removeNotifications(ids) }
    override suspend fun deliveredNotifications() = ReminderNotifications.delivered(context)
    override suspend fun removeDelivered(ids: List<String>) = ReminderNotifications.removeDelivered(context, ids)
    override suspend fun settings() = NotificationSettingsSnapshot(authorization())
    /** The prompt belongs to an activity: `ReminderPermissionSheet` shows it. */
    override suspend fun requestAuthorization() = authorization()
    /** Nothing to register: a notification carries its buttons. */
    override suspend fun registerCategories(categories: List<NotificationCategorySpec>) {}
}

/** The real [AlarmClient]: `AlarmManager.setAlarmClock` and a notification that rings. */
class LiveAlarmClient(private val schedule: ReminderSchedule, private val authorizationState: () -> AlarmAuthorization) : AlarmClient {
    override suspend fun authorization() = authorizationState()
    /** Granted on system pages the UI opens (`ReminderSystemState.alarmSettings`). */
    override suspend fun requestAuthorization() = authorizationState()
    override suspend fun scheduledAlarms() = schedule.alarms.map { ScheduledAlarmInfo(it.spec.id, it.state) }

    override suspend fun schedule(alarm: AlarmSpec): AlarmScheduleOutcome {
        if (authorizationState() != AlarmAuthorization.authorized) return AlarmScheduleOutcome.NotAuthorized
        withContext(Dispatchers.IO) { schedule.add(alarm) }
        return AlarmScheduleOutcome.Scheduled
    }

    override suspend fun cancel(id: java.util.UUID) = withContext(Dispatchers.IO) { schedule.removeAlarm(id) }
    /** Android reports a granted permission to `SystemEventReceiver`; a revoked one shows when the app comes back to the front. */
    override fun authorizationUpdates() = kotlinx.coroutines.flow.emptyFlow<AlarmAuthorization>()
}

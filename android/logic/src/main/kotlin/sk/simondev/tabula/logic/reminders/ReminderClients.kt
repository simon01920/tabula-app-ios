package sk.simondev.tabula.logic.reminders

// The states the settings and the health check read from the system. (The client interfaces and request types of ReminderClients.swift
// belong here too; they come with the rest of the Reminders folder.)

enum class NotificationAuthorization {
    notDetermined, denied, authorized, provisional, ephemeral, unknown;

    /** True when the system delivers our notifications in some form. */
    val allowsDelivery: Boolean get() = this == authorized || this == provisional || this == ephemeral
}

enum class NotificationSettingState { enabled, disabled, notSupported, unknown }

/** The parts of the notification settings the health check needs. */
data class NotificationSettingsSnapshot(
    val authorization: NotificationAuthorization,
    val timeSensitive: NotificationSettingState = NotificationSettingState.unknown,
    val alert: NotificationSettingState = NotificationSettingState.unknown,
    val sound: NotificationSettingState = NotificationSettingState.unknown,
)

/** Result of adding one request. */
sealed interface NotificationAddOutcome {
    data object Added : NotificationAddOutcome
    data class Failed(val detail: String) : NotificationAddOutcome
}

enum class AlarmAuthorization { notDetermined, denied, authorized, unavailable }

/** Result of scheduling one alarm. */
sealed interface AlarmScheduleOutcome {
    data object Scheduled : AlarmScheduleOutcome
    /** The system's alarm limit is reached. */
    data object LimitReached : AlarmScheduleOutcome
    /** Denied or not determined: the adapter never triggers a prompt. */
    data object NotAuthorized : AlarmScheduleOutcome
    data class Failed(val detail: String) : AlarmScheduleOutcome
}

enum class BackgroundRefreshState { available, denied, restricted, unknown }

/** Values the health check reads from the device. */
data class DeviceReminderState(val isLowPowerModeEnabled: Boolean, val backgroundRefresh: BackgroundRefreshState)

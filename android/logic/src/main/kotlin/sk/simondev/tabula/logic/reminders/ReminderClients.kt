package sk.simondev.tabula.logic.reminders

import kotlinx.coroutines.flow.Flow
import sk.simondev.tabula.core.model.uuidString
import sk.simondev.tabula.core.support.*
import java.time.Instant
import java.util.UUID

// The seams between the reminder adapter and the operating system.
//
// The planner (core `ReminderPlanner`) decides WHAT and WHEN. The adapter only applies its plan through two thin clients:
//   - `NotificationCenterClient`: in the app, exact alarms that post notifications; `InMemoryNotificationCenterClient` in tests and with
//     `-TabulaSeed`.
//   - `AlarmClient`: in the app, `AlarmManager.setAlarmClock` with a full-screen alarm notification; `InMemoryAlarmClient` elsewhere.
//
// Android keeps no readable list of an app's scheduled alarms and loses them on reboot. The real clients therefore store their requests
// (all specs have a JSON form) and arm them again after a reboot, an app update, a clock or a time-zone change.

/** How a notification may interrupt; each value is a notification channel of its own. */
enum class NotificationInterruption {
    /** Standard delivery. */
    active,
    /** High importance: heads-up, and through Do Not Disturb when the user lets the channel override it. */
    timeSensitive,
}

/** Everything needed to schedule and post one notification. */
data class NotificationRequestSpec(
    /** Request identifier (`rem.…` from the planner, `snooze.rem.…` for snoozes, `tabula.test.…` for the test). */
    val id: String,
    val title: String,
    val subtitle: String?,
    val body: String,
    val interruption: NotificationInterruption,
    /** Groups an item's reminders. */
    val threadID: String,
    /** `ReminderCategory.rawValue`; empty = no actions. */
    val categoryID: String,
    /** See [ReminderUserInfo]. */
    val userInfo: Map<String, String>,
    /** When to deliver (absolute). A time-zone change plans again: the same IDs get another [fireDate]. */
    val fireDate: Instant,
) : JSONEncodable {
    /** The reminder's target raw value (iOS filters a Focus by it). */
    val filterCriteria: String? get() = userInfo[ReminderUserInfo.target]

    override fun toJSON() = jsonObject(
        "id" to id, "title" to title, "subtitle" to subtitle, "body" to body, "interruption" to interruption, "threadID" to threadID,
        "categoryID" to categoryID, "userInfo" to userInfo, "fireDate" to fireDate,
    )

    companion object : JSONDecodable<NotificationRequestSpec> {
        override fun fromJSON(json: JSONValue) = NotificationRequestSpec(
            json.need("id", Decode.string), json.need("title", Decode.string), json.opt("subtitle", Decode.string),
            json.need("body", Decode.string), json.need("interruption", Decode.enumeration<NotificationInterruption>()),
            json.need("threadID", Decode.string), json.need("categoryID", Decode.string), json.need("userInfo", Decode.map(Decode.string)),
            json.need("fireDate", Decode.instant),
        )
    }
}

/** One pending or delivered request as the system reports it. */
data class PendingNotificationInfo(val id: String, val nextTriggerDate: Instant? = null, val userInfo: Map<String, String> = emptyMap())

/** The notification permission. Android 12 has no prompt: there it is [authorized] or [denied]. */
enum class NotificationAuthorization {
    notDetermined, denied, authorized,
    /** Only on iOS. */
    provisional, ephemeral,
    unknown;

    /** True when the system delivers our notifications in some form. */
    val allowsDelivery: Boolean get() = this == authorized || this == provisional || this == ephemeral
}

/** One notification setting of the system (a channel's, for Time Sensitive). */
enum class NotificationSettingState { enabled, disabled, notSupported, unknown }

/** The parts of the notification settings the health check needs. */
data class NotificationSettingsSnapshot(
    val authorization: NotificationAuthorization,
    val timeSensitive: NotificationSettingState = NotificationSettingState.unknown,
    val alert: NotificationSettingState = NotificationSettingState.unknown,
    val sound: NotificationSettingState = NotificationSettingState.unknown,
)

/** One notification action button. It runs in the background and never opens the app. */
data class NotificationActionSpec(
    /** `ReminderAction.rawValue`. */
    val id: String,
    /** Localised button title. */
    val title: String,
    val symbolName: String,
)

/** The buttons of one category of notifications. */
data class NotificationCategorySpec(val id: String, val actions: List<NotificationActionSpec>)

/** Result of adding one request. */
sealed interface NotificationAddOutcome {
    data object Added : NotificationAddOutcome
    data class Failed(val message: String) : NotificationAddOutcome
}

/** The notifications as the adapter sees them. */
interface NotificationCenterClient {
    /** All pending requests of the app (planner, snooze, test and foreign ids alike). */
    suspend fun pendingRequests(): List<PendingNotificationInfo>
    /** Schedules one request (replaces a pending request with the same id). */
    suspend fun add(request: NotificationRequestSpec): NotificationAddOutcome
    /** Removes pending requests by id (unknown ids are ignored). */
    suspend fun removePending(ids: List<String>)
    /** Notifications currently shown (`nextTriggerDate` unused). */
    suspend fun deliveredNotifications(): List<PendingNotificationInfo>
    suspend fun removeDelivered(ids: List<String>)
    suspend fun settings(): NotificationSettingsSnapshot
    /** Shows the system prompt (only from explicit UI, never at launch). Returns the resulting authorization. */
    suspend fun requestAuthorization(): NotificationAuthorization
    /** Registers all categories at once (replaces the previous set). */
    suspend fun registerCategories(categories: List<NotificationCategorySpec>)
}

/** Whether loud alarms may ring: exact alarms and notifications allowed; [unavailable] where the device has no way to do it. */
enum class AlarmAuthorization { notDetermined, denied, authorized, unavailable }

/** Everything needed to schedule one loud alarm. */
data class AlarmSpec(
    /** `PlannedAlarm.alarmID` (deterministic from the reminder key). */
    val id: UUID,
    /** The planner's `ReminderID.rawValue`. */
    val reminderID: String,
    /** When to ring (absolute). */
    val fireDate: Instant,
    val title: String,
    /** Secondary line. */
    val subtitle: String?,
    /** Title while snoozed. */
    val snoozedTitle: String,
    /** `ReminderSource.rawValue`. */
    val sourceRawValue: String,
    /** Snooze length; null = no Snooze button. */
    val snoozeSeconds: Long?,
) : JSONEncodable {
    override fun toJSON() = jsonObject(
        "id" to id.uuidString, "reminderID" to reminderID, "fireDate" to fireDate, "title" to title, "subtitle" to subtitle,
        "snoozedTitle" to snoozedTitle, "sourceRawValue" to sourceRawValue, "snoozeSeconds" to snoozeSeconds,
    )

    companion object : JSONDecodable<AlarmSpec> {
        override fun fromJSON(json: JSONValue) = AlarmSpec(
            json.need("id", uuidDecoder), json.need("reminderID", Decode.string), json.need("fireDate", Decode.instant),
            json.need("title", Decode.string), json.opt("subtitle", Decode.string), json.need("snoozedTitle", Decode.string),
            json.need("sourceRawValue", Decode.string), json.opt("snoozeSeconds", Decode.long),
        )
    }
}

/** One loud alarm as the alarm client reports it. */
data class ScheduledAlarmInfo(val id: UUID, val state: State = State.scheduled) {
    enum class State {
        scheduled,
        /** Ringing. */
        alerting,
        /** Snoozed. */
        countdown,
        unknown,
    }

    /** Ringing or snoozed: in progress, and must not be cancelled by a re-plan unless its item is no longer open. */
    val isInProgress: Boolean get() = state != State.scheduled
}

/** Result of scheduling one alarm. */
sealed interface AlarmScheduleOutcome {
    data object Scheduled : AlarmScheduleOutcome
    /** The system refuses more alarms (Android: 500 per app). */
    data object LimitReached : AlarmScheduleOutcome
    /** Not authorised (denied or not determined: the adapter never triggers a prompt). */
    data object NotAuthorized : AlarmScheduleOutcome
    data class Failed(val message: String) : AlarmScheduleOutcome
}

/** Loud alarms as the adapter sees them. */
interface AlarmClient {
    /** Current authorization (no prompt). */
    suspend fun authorization(): AlarmAuthorization
    /** Asks the user (only when they pick a Loud-alarm rule). Returns the resulting state. */
    suspend fun requestAuthorization(): AlarmAuthorization
    /** Every alarm of this app (planner and test alarms alike, in every state), or null when the list cannot be read. */
    suspend fun scheduledAlarms(): List<ScheduledAlarmInfo>?
    /** Schedules one alarm. Never prompts: returns [AlarmScheduleOutcome.NotAuthorized] unless authorised. */
    suspend fun schedule(alarm: AlarmSpec): AlarmScheduleOutcome
    /** Cancels one alarm (unknown ids are ignored). */
    suspend fun cancel(id: UUID)
    /** The authorization now and after every change (settings toggles while the app runs). */
    fun authorizationUpdates(): Flow<AlarmAuthorization>
}

/** Whether the app may work in the background (`isBackgroundRestricted`, battery optimisation). */
enum class BackgroundRefreshState { available, denied, restricted, unknown }

/** Values the health check reads from the device. */
data class DeviceReminderState(
    val isLowPowerModeEnabled: Boolean,
    val backgroundRefresh: BackgroundRefreshState,
    /** False when Android may deliver reminders some minutes late (exact alarms are not allowed). */
    val isExact: Boolean = true,
)

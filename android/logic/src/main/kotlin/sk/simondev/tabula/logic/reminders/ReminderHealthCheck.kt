package sk.simondev.tabula.logic.reminders

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.ReminderL10n
import sk.simondev.tabula.core.reminders.ReminderPlan
import sk.simondev.tabula.core.support.LocalizedArgument
import sk.simondev.tabula.core.support.LocalizedText

// The Reminders health check: a pure derivation from permission states, device state and the last applied plan. Every row carries catalog keys
// and an optional action, so the screen only lays it out. The catalog has Android wording for the rows that name Apple features.

enum class ReminderHealthStatus { ok, info, warning, problem }

/** A button the row offers. */
enum class ReminderHealthAction(/** Catalog key of the button title. */ val titleKey: String) {
    /** Only while not determined; the screen shows its pre-explainer first. */
    requestNotifications("health.action.allowNotifications"),
    openNotificationSettings("health.action.openSettings"),
    /** Only while not determined. */
    requestAlarms("health.action.allowAlarms"),
    /** The app's page in the system settings (alarms, background use). */
    openAppSettings("health.action.openSettings"),
}

data class ReminderHealthItem(
    val kind: Kind, val status: ReminderHealthStatus,
    /** Rendered with `LocalizedTextRenderer`. */
    val detail: LocalizedText,
    val action: ReminderHealthAction? = null,
) {
    /** In display order. */
    enum class Kind {
        /** Permission (problem when denied, warning when not asked while reminders exist). */
        notifications,
        /** Only when a rule asks for Time Sensitive (warning when the channel is off). */
        timeSensitive,
        /** Only when a Loud-alarm rule is enabled (problem when denied, warning when not asked yet). */
        alarms,
        /** Do Not Disturb hint. */
        focus,
        silentMode,
        lowPower,
        /** Warning when denied (restricted = info: the user cannot change it). */
        backgroundRefresh,
        /** Pending count against the 64 cap. */
        pending,
        /** Reminders that did not fit (planner notice). */
        saturation,
        /** Loud alarms delivered as notifications (planner notice). */
        alarmOverflow,
        /** With loud alarms: a force-stopped or locked-away app rings silently or not at all. */
        hiddenApp,
    }

    constructor(kind: Kind, status: ReminderHealthStatus, detailKey: String, action: ReminderHealthAction? = null) :
        this(kind, status, LocalizedText(detailKey), action)

    val titleKey: String get() = "health.$kind.title"
    val detailKey: String get() = detail.key
}

/** Everything the health check reads. */
data class ReminderHealthInput(
    val notifications: NotificationSettingsSnapshot,
    val alarmAuthorization: AlarmAuthorization,
    val device: DeviceReminderState,
    /** All pending requests of the app (planner + snoozes + others). */
    val pendingCount: Int,
    val pendingCap: Int = 64,
    /** The last applied plan (null before the first run). */
    val lastPlan: ReminderPlan?,
    val usage: ReminderHealthCheck.Usage,
)

object ReminderHealthCheck {
    /** Which tiers the user's enabled rules and item overrides ask for. */
    data class Usage(
        /** There is anything to remind about (enabled rules exist). */
        val hasReminders: Boolean = false,
        /** Some enabled rule or item override asks for Time Sensitive (and the policy allows it). */
        val usesTimeSensitive: Boolean = false,
        /** Some enabled rule asks for a loud alarm and loud alarms are on in settings. */
        val usesLoudAlarms: Boolean = false,
    )

    /** Catalog keys used by the rows. */
    val allKeys: List<String>
        get() = (
            ReminderHealthItem.Kind.entries.map { "health.$it.title" } + listOf(
                "health.notifications.authorized", "health.notifications.denied", "health.notifications.notDetermined",
                "health.timeSensitive.enabled", "health.timeSensitive.disabled", "health.timeSensitive.notSupported", "health.alarms.authorized",
                "health.alarms.denied", "health.alarms.notDetermined", "health.alarms.unavailable", "health.focus.detail",
                "health.silentMode.detail", "health.lowPower.on", "health.lowPower.off", "health.backgroundRefresh.available",
                "health.backgroundRefresh.denied", "health.backgroundRefresh.restricted", "health.pending.detail", "health.hiddenApp.detail",
                ReminderL10n.noticeSaturated, ReminderL10n.noticeAlarmLimit,
            ) + ReminderHealthAction.entries.map { it.titleKey }
            ).distinct().sorted()

    /** The rows for [input]. */
    fun evaluate(input: ReminderHealthInput): List<ReminderHealthItem> = listOfNotNull(
        notificationsRow(input),
        if (input.usage.usesTimeSensitive) timeSensitiveRow(input.notifications.timeSensitive) else null,
        if (input.usage.usesLoudAlarms) alarmsRow(input.alarmAuthorization) else null,
        ReminderHealthItem(ReminderHealthItem.Kind.focus, ReminderHealthStatus.info, "health.focus.detail"),
        ReminderHealthItem(ReminderHealthItem.Kind.silentMode, ReminderHealthStatus.info, "health.silentMode.detail"),
        if (input.device.isLowPowerModeEnabled) {
            ReminderHealthItem(ReminderHealthItem.Kind.lowPower, ReminderHealthStatus.warning, "health.lowPower.on")
        } else {
            ReminderHealthItem(ReminderHealthItem.Kind.lowPower, ReminderHealthStatus.ok, "health.lowPower.off")
        },
        backgroundRefreshRow(input.device.backgroundRefresh),
        ReminderHealthItem(ReminderHealthItem.Kind.pending, ReminderHealthStatus.info, LocalizedText(
            "health.pending.detail", listOf(LocalizedArgument.Integer(input.pendingCount), LocalizedArgument.Integer(input.pendingCap)),
        )),
        input.lastPlan?.saturationNotice?.let { ReminderHealthItem(ReminderHealthItem.Kind.saturation, ReminderHealthStatus.warning, it) },
        input.lastPlan?.alarmOverflowNotice?.let { ReminderHealthItem(ReminderHealthItem.Kind.alarmOverflow, ReminderHealthStatus.warning, it) },
        if (input.usage.usesLoudAlarms) {
            ReminderHealthItem(ReminderHealthItem.Kind.hiddenApp, ReminderHealthStatus.info, "health.hiddenApp.detail")
        } else {
            null
        },
    )

    /** The worst status among [items] (`ok` when empty). */
    fun overall(items: List<ReminderHealthItem>): ReminderHealthStatus = items.maxOfOrNull { it.status } ?: ReminderHealthStatus.ok

    private fun notificationsRow(input: ReminderHealthInput): ReminderHealthItem {
        val kind = ReminderHealthItem.Kind.notifications
        return when (input.notifications.authorization) {
            NotificationAuthorization.authorized -> ReminderHealthItem(kind, ReminderHealthStatus.ok, "health.notifications.authorized")
            NotificationAuthorization.denied -> ReminderHealthItem(
                kind, ReminderHealthStatus.problem, "health.notifications.denied", ReminderHealthAction.openNotificationSettings,
            )
            NotificationAuthorization.notDetermined, NotificationAuthorization.unknown -> ReminderHealthItem(
                kind, if (input.usage.hasReminders) ReminderHealthStatus.warning else ReminderHealthStatus.info,
                "health.notifications.notDetermined", ReminderHealthAction.requestNotifications,
            )
        }
    }

    private fun timeSensitiveRow(state: NotificationSettingState): ReminderHealthItem {
        val kind = ReminderHealthItem.Kind.timeSensitive
        return when (state) {
            NotificationSettingState.enabled -> ReminderHealthItem(kind, ReminderHealthStatus.ok, "health.timeSensitive.enabled")
            NotificationSettingState.disabled -> ReminderHealthItem(
                kind, ReminderHealthStatus.warning, "health.timeSensitive.disabled", ReminderHealthAction.openNotificationSettings,
            )
            NotificationSettingState.notSupported, NotificationSettingState.unknown ->
                ReminderHealthItem(kind, ReminderHealthStatus.warning, "health.timeSensitive.notSupported")
        }
    }

    private fun alarmsRow(authorization: AlarmAuthorization): ReminderHealthItem {
        val kind = ReminderHealthItem.Kind.alarms
        return when (authorization) {
            AlarmAuthorization.authorized -> ReminderHealthItem(kind, ReminderHealthStatus.ok, "health.alarms.authorized")
            AlarmAuthorization.denied ->
                ReminderHealthItem(kind, ReminderHealthStatus.problem, "health.alarms.denied", ReminderHealthAction.openAppSettings)
            AlarmAuthorization.notDetermined ->
                ReminderHealthItem(kind, ReminderHealthStatus.warning, "health.alarms.notDetermined", ReminderHealthAction.requestAlarms)
            AlarmAuthorization.unavailable -> ReminderHealthItem(kind, ReminderHealthStatus.warning, "health.alarms.unavailable")
        }
    }

    private fun backgroundRefreshRow(state: BackgroundRefreshState): ReminderHealthItem {
        val kind = ReminderHealthItem.Kind.backgroundRefresh
        return when (state) {
            BackgroundRefreshState.available, BackgroundRefreshState.unknown ->
                ReminderHealthItem(kind, ReminderHealthStatus.ok, "health.backgroundRefresh.available")
            BackgroundRefreshState.denied ->
                ReminderHealthItem(kind, ReminderHealthStatus.warning, "health.backgroundRefresh.denied", ReminderHealthAction.openAppSettings)
            // No warning when restricted: the user cannot change it.
            BackgroundRefreshState.restricted -> ReminderHealthItem(kind, ReminderHealthStatus.info, "health.backgroundRefresh.restricted")
        }
    }

    /** The usage flags of [database]. */
    fun usage(database: TabulaDatabase?): Usage {
        if (database == null) return Usage()
        val rules = database.reminderRules.filter { !it.isDeleted && it.isEnabled }
        val overrides = (database.tasks.filter { !it.isDeleted && !it.isCompleted }.map { it.reminderOverride } +
            database.exams.filter { !it.isDeleted && !it.isCompleted }.map { it.reminderOverride })
            .mapNotNull { override -> override?.takeIf { it.isEnabled }?.tier?.effective }
        val settings = database.settings
        val alarmRules = rules.filter { it.origin == RuleOrigin.user || settings.alarmPolicy.allowsPresetRules }.map { it.tier.effective }
        return Usage(
            hasReminders = rules.isNotEmpty(),
            usesTimeSensitive = settings.timeSensitivePolicy.isEnabled &&
                (rules.map { it.tier.effective } + overrides).any { it != DeliveryTier.standard },
            usesLoudAlarms = settings.alarmPolicy.isEnabled && DeliveryTier.alarm in alarmRules + overrides,
        )
    }
}

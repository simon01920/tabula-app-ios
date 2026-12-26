package sk.simondev.tabula.logic.reminders

import sk.simondev.tabula.core.model.DeliveryTier
import sk.simondev.tabula.core.model.RuleOrigin
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.reminders.ReminderL10n
import sk.simondev.tabula.core.reminders.ReminderPlan
import sk.simondev.tabula.core.support.LocalizedArgument
import sk.simondev.tabula.core.support.LocalizedText

// The Reminders health check: derived from permission states, device state and the last applied plan. Rows, in display order:
//   notifications     permission (problem when denied / not asked while reminders exist, warning when Android may be late)
//   timeSensitive     only when a rule asks for it (warning when the system setting is off / unsupported)
//   alarms            only when a loud-alarm rule is enabled (problem when denied, warning when not asked yet)
//   focus, silentMode info
//   lowPower          warning when on
//   backgroundRefresh warning when denied (restricted = info: the user cannot change it)
//   pending           info: pending count against the cap
//   saturation        warning: reminders that did not fit
//   alarmOverflow     warning: loud alarms delivered as notifications
//   hiddenApp         info, with loud alarms

enum class ReminderHealthStatus { ok, info, warning, problem }

/** A button the row offers. */
enum class ReminderHealthAction(/** Catalog key of the button title. */ val titleKey: String) {
    /** Only while not determined; the pre-explainer is shown first. */
    requestNotifications("health.action.allowNotifications"),
    openNotificationSettings("health.action.openSettings"),
    /** Only while not determined. */
    requestAlarms("health.action.allowAlarms"),
    /** Alarms, exact reminders, background activity. */
    openAppSettings("health.action.openSettings"),
}

data class ReminderHealthItem(
    val kind: Kind,
    val status: ReminderHealthStatus,
    val detail: LocalizedText,
    val action: ReminderHealthAction? = null,
) {
    enum class Kind {
        notifications, timeSensitive, alarms, focus, silentMode, lowPower, backgroundRefresh, pending, saturation, alarmOverflow, hiddenApp
    }

    val titleKey: String get() = "health.$kind.title"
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
) {
    constructor(
        notifications: NotificationSettingsSnapshot, alarmAuthorization: AlarmAuthorization, device: DeviceReminderState, pendingCount: Int,
        pendingCap: Int = 64, lastPlan: ReminderPlan?, database: TabulaDatabase?,
    ) : this(notifications, alarmAuthorization, device, pendingCount, pendingCap, lastPlan, ReminderHealthCheck.usage(database))
}

object ReminderHealthCheck {
    /** Which tiers the user's enabled rules and item overrides ask for. [any]: enabled rules exist. */
    data class Usage(val any: Boolean = false, val timeSensitive: Boolean = false, val loudAlarms: Boolean = false)

    /** Catalog keys used by the rows. */
    val allKeys: List<String> = ReminderHealthItem.Kind.entries.map { "health.$it.title" } + ReminderHealthAction.entries.map { it.titleKey } +
        listOf("authorized", "late", "denied", "notDetermined", "provisional").map { "health.notifications.$it" } +
        listOf("enabled", "disabled", "notSupported").map { "health.timeSensitive.$it" } +
        listOf("authorized", "denied", "notDetermined", "unavailable").map { "health.alarms.$it" } +
        listOf("available", "denied", "restricted").map { "health.backgroundRefresh.$it" } +
        listOf(
            "health.focus.detail", "health.silentMode.detail", "health.lowPower.on", "health.lowPower.off", "health.pending.detail",
            "health.hiddenApp.detail", ReminderL10n.noticeSaturated, ReminderL10n.noticeAlarmLimit,
        )

    /** The rows for [input]. */
    fun evaluate(input: ReminderHealthInput): List<ReminderHealthItem> {
        fun row(kind: ReminderHealthItem.Kind, status: ReminderHealthStatus, detail: String, action: ReminderHealthAction? = null) =
            ReminderHealthItem(kind, status, LocalizedText("health.$kind.$detail"), action)
        val isLowPower = input.device.isLowPowerModeEnabled
        val usesAlarms = input.usage.loudAlarms
        return listOfNotNull(
            when (input.notifications.authorization) {
                NotificationAuthorization.authorized, NotificationAuthorization.ephemeral ->
                    if (input.device.isExact) row(ReminderHealthItem.Kind.notifications, ReminderHealthStatus.ok, "authorized")
                    else row(ReminderHealthItem.Kind.notifications, ReminderHealthStatus.warning, "late", ReminderHealthAction.openAppSettings)
                NotificationAuthorization.provisional -> row(
                    ReminderHealthItem.Kind.notifications, ReminderHealthStatus.warning, "provisional",
                    ReminderHealthAction.openNotificationSettings,
                )
                NotificationAuthorization.denied -> row(
                    ReminderHealthItem.Kind.notifications, ReminderHealthStatus.problem, "denied", ReminderHealthAction.openNotificationSettings,
                )
                NotificationAuthorization.notDetermined, NotificationAuthorization.unknown -> row(
                    ReminderHealthItem.Kind.notifications, if (input.usage.any) ReminderHealthStatus.warning else ReminderHealthStatus.info,
                    "notDetermined", ReminderHealthAction.requestNotifications,
                )
            },
            if (!input.usage.timeSensitive) null else when (input.notifications.timeSensitive) {
                NotificationSettingState.enabled -> row(ReminderHealthItem.Kind.timeSensitive, ReminderHealthStatus.ok, "enabled")
                NotificationSettingState.disabled -> row(
                    ReminderHealthItem.Kind.timeSensitive, ReminderHealthStatus.warning, "disabled", ReminderHealthAction.openNotificationSettings,
                )
                NotificationSettingState.notSupported, NotificationSettingState.unknown ->
                    row(ReminderHealthItem.Kind.timeSensitive, ReminderHealthStatus.warning, "notSupported")
            },
            if (!usesAlarms) null else when (input.alarmAuthorization) {
                AlarmAuthorization.authorized -> row(ReminderHealthItem.Kind.alarms, ReminderHealthStatus.ok, "authorized")
                AlarmAuthorization.denied ->
                    row(ReminderHealthItem.Kind.alarms, ReminderHealthStatus.problem, "denied", ReminderHealthAction.openAppSettings)
                AlarmAuthorization.notDetermined ->
                    row(ReminderHealthItem.Kind.alarms, ReminderHealthStatus.warning, "notDetermined", ReminderHealthAction.requestAlarms)
                AlarmAuthorization.unavailable -> row(ReminderHealthItem.Kind.alarms, ReminderHealthStatus.warning, "unavailable")
            },
            row(ReminderHealthItem.Kind.focus, ReminderHealthStatus.info, "detail"),
            row(ReminderHealthItem.Kind.silentMode, ReminderHealthStatus.info, "detail"),
            row(
                ReminderHealthItem.Kind.lowPower, if (isLowPower) ReminderHealthStatus.warning else ReminderHealthStatus.ok,
                if (isLowPower) "on" else "off",
            ),
            when (input.device.backgroundRefresh) {
                BackgroundRefreshState.available, BackgroundRefreshState.unknown ->
                    row(ReminderHealthItem.Kind.backgroundRefresh, ReminderHealthStatus.ok, "available")
                BackgroundRefreshState.denied ->
                    row(ReminderHealthItem.Kind.backgroundRefresh, ReminderHealthStatus.warning, "denied", ReminderHealthAction.openAppSettings)
                BackgroundRefreshState.restricted -> row(ReminderHealthItem.Kind.backgroundRefresh, ReminderHealthStatus.info, "restricted")
            },
            ReminderHealthItem(
                ReminderHealthItem.Kind.pending, ReminderHealthStatus.info,
                LocalizedText("health.pending.detail", listOf(LocalizedArgument.Integer(input.pendingCount), LocalizedArgument.Integer(input.pendingCap))),
            ),
            input.lastPlan?.saturationNotice?.let { ReminderHealthItem(ReminderHealthItem.Kind.saturation, ReminderHealthStatus.warning, it) },
            input.lastPlan?.alarmOverflowNotice?.let { ReminderHealthItem(ReminderHealthItem.Kind.alarmOverflow, ReminderHealthStatus.warning, it) },
            if (usesAlarms) row(ReminderHealthItem.Kind.hiddenApp, ReminderHealthStatus.info, "detail") else null,
        )
    }

    /** The worst status among [items] (`ok` when empty). */
    fun overall(items: List<ReminderHealthItem>): ReminderHealthStatus = items.maxOfOrNull { it.status } ?: ReminderHealthStatus.ok

    fun usage(database: TabulaDatabase?): Usage {
        if (database == null) return Usage()
        val rules = database.reminderRules.filter { !it.isDeleted && it.isEnabled }
        val overrides = database.tasks.filter { !it.isDeleted && !it.isCompleted }.map { it.reminderOverride } +
            database.exams.filter { !it.isDeleted && !it.isCompleted }.map { it.reminderOverride }
        val overrideTiers = overrides.filter { it?.isEnabled == true }.mapNotNull { it?.tier?.effective }
        val settings = database.settings
        val userAlarm = DeliveryTier.alarm in overrideTiers || rules.any {
            it.tier.effective == DeliveryTier.alarm && (it.origin == RuleOrigin.user || settings.alarmPolicy.allowsPresetRules)
        }
        val tiers = rules.map { it.tier.effective } + overrideTiers
        return Usage(
            rules.isNotEmpty(), settings.timeSensitivePolicy.isEnabled && (DeliveryTier.timeSensitive in tiers || DeliveryTier.alarm in tiers),
            settings.alarmPolicy.isEnabled && userAlarm,
        )
    }
}

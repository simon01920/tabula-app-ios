package sk.simondev.tabula.logic.reminders.ui

import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.ProfilePreset
import sk.simondev.tabula.core.support.LocalizedArgument
import sk.simondev.tabula.core.support.LocalizedText
import sk.simondev.tabula.logic.editors.EditorEntities
import sk.simondev.tabula.logic.reminders.AlarmScheduleOutcome
import sk.simondev.tabula.logic.reminders.NotificationAddOutcome
import sk.simondev.tabula.logic.reminders.ReminderHealthCheck
import sk.simondev.tabula.logic.reminders.ReminderHealthStatus

// Logic behind the reminder settings, the rule editor and the per-item override section. The screens only lay out what these types decide.

/** The two kinds of offset the editor can create. Offsets of a newer app version have none (shown, not editable). */
enum class ReminderOffsetKind {
    minutesBefore, daysBefore;

    val titleKey: String get() = "reminders.offsetKind.$name"
}

private fun number(value: Int) = LocalizedArgument.Integer(value)

object ReminderOffsetEditing {
    // Allowed ranges of the steppers.
    val minutesRange = 0..7 * 24 * 60
    val daysRange = 0..60
    /** Default clock time of a "days before" offset. */
    val defaultEvening: LocalTime = LocalTime.of(18, 0)!!
    val defaultMorning: LocalTime = LocalTime.of(7, 0)!!

    /** Quick-add presets, in menu order. */
    val presets: List<ReminderOffset> = listOf(
        ReminderOffset.MinutesBefore(15), ReminderOffset.MinutesBefore(60), ReminderOffset.DaysBefore(0, defaultMorning),
        ReminderOffset.DaysBefore(1, defaultEvening), ReminderOffset.DaysBefore(3, defaultEvening), ReminderOffset.DaysBefore(7, defaultEvening),
    )

    /** Presets not yet in [excluding] (adding the same offset twice would plan duplicates). */
    fun availablePresets(excluding: List<ReminderOffset>): List<ReminderOffset> = presets - excluding.toSet()

    /** The kind of [offset], null for an offset kind from a newer version. */
    fun kind(offset: ReminderOffset): ReminderOffsetKind? = when (offset) {
        is ReminderOffset.MinutesBefore -> ReminderOffsetKind.minutesBefore
        is ReminderOffset.DaysBefore -> ReminderOffsetKind.daysBefore
        is ReminderOffset.Unknown -> null
    }

    /** [offset] converted to [kind]; the same kind and unknown offsets are returned unchanged. */
    fun converting(offset: ReminderOffset, kind: ReminderOffsetKind): ReminderOffset = when {
        offset is ReminderOffset.Unknown || kind(offset) == kind -> offset
        kind == ReminderOffsetKind.daysBefore -> ReminderOffset.DaysBefore(1, defaultEvening)
        else -> ReminderOffset.MinutesBefore(30)
    }

    /** The text of an offset: one catalog format per shape, so plural forms and word order stay translatable. */
    fun text(offset: ReminderOffset): LocalizedText = when (offset) {
        is ReminderOffset.MinutesBefore -> when {
            offset.minutes <= 0 -> LocalizedText("reminders.offset.atDue")
            offset.minutes % 60 == 0 -> LocalizedText("reminders.offset.hoursBefore", listOf(number(offset.minutes / 60)))
            else -> LocalizedText("reminders.offset.minutesBefore", listOf(number(offset.minutes)))
        }
        is ReminderOffset.DaysBefore ->
            if (offset.days <= 0) LocalizedText("reminders.offset.sameDay", listOf(LocalizedArgument.Time(offset.at)))
            else LocalizedText("reminders.offset.daysBefore", listOf(number(offset.days), LocalizedArgument.Time(offset.at)))
        is ReminderOffset.Unknown -> LocalizedText("reminders.offset.unsupported")
    }

    /** Adds [offset] unless it is already there. */
    fun adding(offset: ReminderOffset, to: List<ReminderOffset>): List<ReminderOffset> = if (offset in to) to else to + offset

    /** Catalog keys that [text] can produce. */
    val textKeys = listOf(
        "reminders.offset.atDue", "reminders.offset.hoursBefore", "reminders.offset.minutesBefore", "reminders.offset.sameDay",
        "reminders.offset.daysBefore", "reminders.offset.unsupported",
    )
}

/** The follow-up choices of a menu. Rules never use [inherit]; items overriding a rule do. */
enum class FollowUpMenuKind {
    inherit, none, afterMinutes, nextMorning,
    /** A follow-up kind from a newer app version: shown only while it is the current value. */
    unsupported;

    val titleKey: String get() = "reminders.followUp.kind.$name"
}

object FollowUpEditing {
    /** Delays offered for "after N minutes". */
    val minuteOptions = listOf(30, 60, 120, 180, 240, 360)
    const val defaultMinutes = 120
    val defaultMorning: LocalTime = ReminderOffsetEditing.defaultMorning

    fun kind(followUp: FollowUp?): FollowUpMenuKind = when (followUp) {
        null -> FollowUpMenuKind.none
        is FollowUp.AfterMinutes -> FollowUpMenuKind.afterMinutes
        is FollowUp.NextMorning -> FollowUpMenuKind.nextMorning
        is FollowUp.Unknown -> FollowUpMenuKind.unsupported
    }

    fun kind(override: FollowUpOverride): FollowUpMenuKind =
        if (override == FollowUpOverride.Inherit) FollowUpMenuKind.inherit else kind(followUp(override))

    /** The choices to offer given the current one. */
    fun options(forOverride: Boolean, current: FollowUpMenuKind): List<FollowUpMenuKind> = FollowUpMenuKind.entries.filter {
        when (it) {
            FollowUpMenuKind.inherit -> forOverride
            FollowUpMenuKind.unsupported -> current == it
            else -> true
        }
    }

    /** The rule's follow-up after choosing [kind]; the payload is kept when the kind does not change. */
    fun followUp(choosing: FollowUpMenuKind, current: FollowUp?): FollowUp? = when (choosing) {
        FollowUpMenuKind.inherit, FollowUpMenuKind.none -> null
        FollowUpMenuKind.afterMinutes -> current as? FollowUp.AfterMinutes ?: FollowUp.AfterMinutes(defaultMinutes)
        FollowUpMenuKind.nextMorning -> current as? FollowUp.NextMorning ?: FollowUp.NextMorning(defaultMorning)
        FollowUpMenuKind.unsupported -> current
    }

    /** The override's follow-up after choosing [choosing]. */
    fun override(choosing: FollowUpMenuKind, current: FollowUpOverride): FollowUpOverride = when (choosing) {
        FollowUpMenuKind.inherit -> FollowUpOverride.Inherit
        FollowUpMenuKind.unsupported -> current
        else -> followUp(choosing, followUp(current))?.let { FollowUpOverride.Custom(it) } ?: FollowUpOverride.None
    }

    /** The custom follow-up of an override (null for inherit / none). */
    fun followUp(override: FollowUpOverride): FollowUp? = (override as? FollowUpOverride.Custom)?.followUp

    /** Delay options including the stored value (a value from a sync or an older preset stays selectable). */
    fun minuteOptions(including: Int?): List<Int> = (minuteOptions + listOfNotNull(including)).distinct().sorted()

    /** The text of an `AfterMinutes` delay. */
    fun delayText(minutes: Int): LocalizedText =
        if (minutes >= 60 && minutes % 60 == 0) LocalizedText("reminders.followUp.afterHours", listOf(number(minutes / 60)))
        else LocalizedText("reminders.followUp.afterMinutes", listOf(number(minutes)))

    val textKeys = listOf("reminders.followUp.afterMinutes", "reminders.followUp.afterHours")
}

object ReminderTierInfo {
    /** Tiers a user can pick, quietest first. An unknown stored tier counts as Standard. */
    val choices: List<DeliveryTier> = listOf(DeliveryTier.standard, DeliveryTier.timeSensitive, DeliveryTier.alarm)

    private fun name(tier: DeliveryTier): String = tier.effective.rawValue.lowercase()
    fun titleKey(tier: DeliveryTier): String = "settings.reminders.${name(tier)}.title"
    fun detailKey(tier: DeliveryTier): String = "settings.reminders.${name(tier)}.detail"

    fun symbolName(tier: DeliveryTier): String = when (tier.effective) {
        DeliveryTier.timeSensitive -> "bell.badge"
        DeliveryTier.alarm -> "alarm"
        else -> "bell"
    }

    /** Time Sensitive: when it is actually used. */
    fun timeSensitivePolicyText(policy: TimeSensitivePolicy): LocalizedText =
        if (policy.isEnabled) LocalizedText("reminders.tier.timeSensitive.policy", listOf(number(policy.maxLeadMinutes)))
        else LocalizedText("reminders.tier.timeSensitive.off")

    /** Lead minutes offered by the Time Sensitive stepper. */
    val leadRange = 5..240
    const val leadStep = 5
}

object ReminderRuleDefaults {
    /** The kinds the settings list can switch on. */
    val targets: List<ReminderTarget> = listOf(
        ReminderTarget.homework, ReminderTarget.assignment, ReminderTarget.exam, ReminderTarget.lesson, ReminderTarget.packTonight,
        ReminderTarget.todo,
    )

    /**
     * The rule created when the user first switches [target] on: the profile preset's rule when it has one, else a sensible default. It is
     * enabled and becomes user-made with the first edit ([ReminderRuleEditing.touched]).
     */
    fun rule(target: ReminderTarget, profile: UserProfile, id: EntityID<ReminderRule>): ReminderRule {
        ProfilePreset.of(profile).reminderRules.firstOrNull { it.target == target }
            ?.let { return it.makeRule(id, EditorEntities.placeholderMeta, isEnabled = true) }
        val evening = ReminderOffsetEditing.defaultEvening
        val offsets = when (target) {
            ReminderTarget.lesson -> listOf(ReminderOffset.MinutesBefore(10))
            ReminderTarget.packTonight -> listOf(ReminderOffset.DaysBefore(1, LocalTime.of(20, 0)!!))
            ReminderTarget.exam -> listOf(ReminderOffset.DaysBefore(3, evening), ReminderOffset.DaysBefore(1, evening))
            else -> listOf(ReminderOffset.DaysBefore(1, evening))
        }
        return ReminderRule(
            id = id, meta = EditorEntities.placeholderMeta, target = target, offsets = offsets, tier = DeliveryTier.standard, isEnabled = true,
            origin = RuleOrigin.preset,
        )
    }

    /** The live rule of [target] (the first by ID when sync produced several). */
    fun rule(target: ReminderTarget, rules: List<ReminderRule>): ReminderRule? = rules.filter { !it.isDeleted && it.target == target }.minByOrNull { it.id }
}

object ReminderRuleEditing {
    /** [rule] marked user-made: the planner only lets user rules ring (DOMAIN_MODEL §3.11). */
    fun touched(rule: ReminderRule): ReminderRule = rule.copy(origin = RuleOrigin.user)

    /** Quiet hours offered for a new window (22:00–07:00). */
    val defaultQuietHours = QuietHours(LocalTime.of(22, 0)!!, LocalTime.of(7, 0)!!)

    /** True when an enabled rule would plan nothing. */
    fun isIncomplete(rule: ReminderRule): Boolean = rule.isEnabled && rule.offsets.all { ReminderOffsetEditing.kind(it) == null }
}

object ReminderRuleSummary {
    /**
     * The lines of a list row: the offsets (the single offset's text, or "N reminders") and the tier when it is not Standard. Empty for
     * disabled rules (the row says "Off" itself).
     */
    fun lines(rule: ReminderRule): List<LocalizedText> {
        if (!rule.isEnabled) return emptyList()
        val known = rule.offsets.filter { ReminderOffsetEditing.kind(it) != null }
        val offsets = when (known.size) {
            0 -> LocalizedText("reminders.summary.incomplete")
            1 -> ReminderOffsetEditing.text(known[0])
            else -> LocalizedText("reminders.summary.multiple", listOf(number(known.size)))
        }
        val tier = if (rule.tier.effective == DeliveryTier.standard) null else LocalizedText(ReminderTierInfo.titleKey(rule.tier))
        return listOfNotNull(offsets, tier)
    }

    val textKeys = listOf("reminders.summary.multiple", "reminders.summary.incomplete")
}

/** Which kinds the settings list shows. */
object ReminderKindList {
    /**
     * All kinds; "pack tonight" only while the bring list is an enabled lesson field of the active timetable (a disabled field is hidden
     * everywhere), or while such a rule is already switched on.
     */
    fun visibleTargets(bringListVisible: Boolean, rules: List<ReminderRule>): List<ReminderTarget> = ReminderRuleDefaults.targets.filter { target ->
        target != ReminderTarget.packTonight || bringListVisible || rules.any { !it.isDeleted && it.target == target && it.isEnabled }
    }

    /** Catalog key of a kind's name; "lesson" follows the profile's terminology (lesson / class). */
    fun titleKey(target: ReminderTarget, terminology: ProfilePreset.Terminology): String =
        "onboarding.reminders.target." + if (target == ReminderTarget.lesson) terminology.name else target.rawValue
}

object ReminderHealthPresentation {
    /** Spoken/visible word of a status, so that colour is never the only carrier. */
    fun statusKey(status: ReminderHealthStatus): String = "health.status.$status"

    /** Symbol of a status (distinct shapes, not only colours). */
    fun symbolName(status: ReminderHealthStatus): String = when (status) {
        ReminderHealthStatus.ok -> "checkmark.circle.fill"
        ReminderHealthStatus.info -> "info.circle"
        ReminderHealthStatus.warning -> "exclamationmark.triangle.fill"
        ReminderHealthStatus.problem -> "xmark.octagon.fill"
    }

    /** Overall summary key of the health screen's top row (worst status of the rows). */
    fun summaryKey(status: ReminderHealthStatus): String =
        "health.summary." + if (status == ReminderHealthStatus.info) ReminderHealthStatus.ok else status

    // Outcome messages of the test buttons.

    fun testNotificationKey(outcome: NotificationAddOutcome): String =
        if (outcome == NotificationAddOutcome.Added) "health.test.notification.sent" else "health.test.notification.failed"

    fun testAlarmKey(outcome: AlarmScheduleOutcome): String = "health.test.alarm." + when (outcome) {
        AlarmScheduleOutcome.Scheduled -> "sent"
        AlarmScheduleOutcome.LimitReached -> "limit"
        AlarmScheduleOutcome.NotAuthorized -> "notAuthorized"
        is AlarmScheduleOutcome.Failed -> "failed"
    }

    val keys = ReminderHealthStatus.entries.flatMap { listOf(statusKey(it), summaryKey(it)) }.distinct() + listOf(
        "health.test.notification.sent", "health.test.notification.failed", "health.test.alarm.sent", "health.test.alarm.limit",
        "health.test.alarm.notAuthorized", "health.test.alarm.failed",
    )
}

object ReminderUIKeys {
    /** Every key the reminder screens build at runtime. */
    val allKeys: List<String>
        get() = (
            ReminderOffsetKind.entries.map { it.titleKey } + FollowUpMenuKind.entries.map { it.titleKey } + ReminderOffsetEditing.textKeys +
                FollowUpEditing.textKeys + ReminderRuleSummary.textKeys + ReminderHealthPresentation.keys +
                ReminderTierInfo.choices.flatMap { listOf(ReminderTierInfo.titleKey(it), ReminderTierInfo.detailKey(it)) } +
                listOf("reminders.tier.timeSensitive.policy", "reminders.tier.timeSensitive.off") + ReminderHealthCheck.allKeys
            ).distinct().sorted()
}

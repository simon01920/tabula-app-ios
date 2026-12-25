package sk.simondev.tabula.logic.reminders

import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.ProfilePreset
import sk.simondev.tabula.core.support.LocalizedArgument
import sk.simondev.tabula.core.support.LocalizedText
import sk.simondev.tabula.logic.editors.EditorEntities

// Pure logic behind the reminder settings, the rule editor and the per-item override section.

/** The two kinds of offset the editor can create. Offsets of a newer app version have none (shown, not editable). */
enum class ReminderOffsetKind {
    minutesBefore, daysBefore;

    val titleKey: String get() = "reminders.offsetKind.$name"
}

object ReminderOffsetEditing {
    /** Allowed ranges of the steppers. */
    val minutesRange = 0..7 * 24 * 60
    val daysRange = 0..60
    /** Default clock times of a "days before" offset. */
    val defaultEvening: LocalTime = LocalTime.of(18, 0)!!
    val defaultMorning: LocalTime = LocalTime.of(7, 0)!!

    /** Quick-add presets, in menu order. */
    val presets = listOf(
        ReminderOffset.MinutesBefore(15), ReminderOffset.MinutesBefore(60), ReminderOffset.DaysBefore(0, at = defaultMorning),
        ReminderOffset.DaysBefore(1, at = defaultEvening), ReminderOffset.DaysBefore(3, at = defaultEvening),
        ReminderOffset.DaysBefore(7, at = defaultEvening),
    )

    /** Presets not yet in [excluding] (adding the same offset twice would plan duplicates). */
    fun availablePresets(excluding: List<ReminderOffset>): List<ReminderOffset> = presets - excluding.toSet()

    /** The kind of [of], null for an offset kind from a newer version. */
    fun kind(of: ReminderOffset): ReminderOffsetKind? = when (of) {
        is ReminderOffset.MinutesBefore -> ReminderOffsetKind.minutesBefore
        is ReminderOffset.DaysBefore -> ReminderOffsetKind.daysBefore
        is ReminderOffset.Unknown -> null
    }

    /** [offset] converted to [to]; offsets of that kind already and unknown ones are returned unchanged. */
    fun converting(offset: ReminderOffset, to: ReminderOffsetKind): ReminderOffset = when {
        offset is ReminderOffset.MinutesBefore && to == ReminderOffsetKind.daysBefore -> ReminderOffset.DaysBefore(1, at = defaultEvening)
        offset is ReminderOffset.DaysBefore && to == ReminderOffsetKind.minutesBefore -> ReminderOffset.MinutesBefore(30)
        else -> offset
    }

    /** The text of an offset: one catalog text per shape, so plural forms and word order stay translatable. */
    fun text(offset: ReminderOffset): LocalizedText = when (offset) {
        is ReminderOffset.MinutesBefore -> when {
            offset.minutes <= 0 -> LocalizedText("reminders.offset.atDue")
            offset.minutes % 60 == 0 -> LocalizedText("reminders.offset.hoursBefore", listOf(LocalizedArgument.Integer(offset.minutes / 60)))
            else -> LocalizedText("reminders.offset.minutesBefore", listOf(LocalizedArgument.Integer(offset.minutes)))
        }
        is ReminderOffset.DaysBefore ->
            if (offset.days <= 0) LocalizedText("reminders.offset.sameDay", listOf(LocalizedArgument.Time(offset.at)))
            else LocalizedText("reminders.offset.daysBefore", listOf(LocalizedArgument.Integer(offset.days), LocalizedArgument.Time(offset.at)))
        is ReminderOffset.Unknown -> LocalizedText("reminders.offset.unsupported")
    }

    /** Adds [offset] unless it is already there. */
    fun adding(offset: ReminderOffset, to: List<ReminderOffset>): List<ReminderOffset> = if (offset in to) to else to + offset

    /** Catalog keys that [text] can produce. */
    internal val textKeys =
        listOf("atDue", "hoursBefore", "minutesBefore", "sameDay", "daysBefore", "unsupported").map { "reminders.offset.$it" }
}

/** The follow-up choices of a menu. Rules never use `inherit`; items overriding a rule do. */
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
    val defaultMorning = ReminderOffsetEditing.defaultMorning

    fun kind(of: FollowUp?): FollowUpMenuKind = when (of) {
        null -> FollowUpMenuKind.none
        is FollowUp.AfterMinutes -> FollowUpMenuKind.afterMinutes
        is FollowUp.NextMorning -> FollowUpMenuKind.nextMorning
        is FollowUp.Unknown -> FollowUpMenuKind.unsupported
    }

    fun kind(of: FollowUpOverride): FollowUpMenuKind = when (of) {
        FollowUpOverride.Inherit -> FollowUpMenuKind.inherit
        FollowUpOverride.None -> FollowUpMenuKind.none
        is FollowUpOverride.Custom -> kind(of.followUp)
    }

    /** The choices to offer given the current one. */
    fun options(forOverride: Boolean, current: FollowUpMenuKind): List<FollowUpMenuKind> = FollowUpMenuKind.entries.filter {
        when (it) {
            FollowUpMenuKind.inherit -> forOverride
            FollowUpMenuKind.unsupported -> current == it
            else -> true
        }
    }

    /** The rule's follow-up after choosing [choosing]; the payload is kept when the kind does not change. */
    fun followUp(choosing: FollowUpMenuKind, current: FollowUp?): FollowUp? = when (choosing) {
        FollowUpMenuKind.inherit, FollowUpMenuKind.none -> null
        FollowUpMenuKind.afterMinutes -> current as? FollowUp.AfterMinutes ?: FollowUp.AfterMinutes(defaultMinutes)
        FollowUpMenuKind.nextMorning -> current as? FollowUp.NextMorning ?: FollowUp.NextMorning(at = defaultMorning)
        FollowUpMenuKind.unsupported -> current
    }

    /** The override's follow-up after choosing [choosing]. */
    fun override(choosing: FollowUpMenuKind, current: FollowUpOverride): FollowUpOverride = when (choosing) {
        FollowUpMenuKind.inherit -> FollowUpOverride.Inherit
        FollowUpMenuKind.none -> FollowUpOverride.None
        FollowUpMenuKind.unsupported -> current
        else -> FollowUpOverride.Custom(followUp(choosing, followUp(current))!!)
    }

    /** The custom follow-up of an override (null for inherit / none). */
    fun followUp(of: FollowUpOverride): FollowUp? = (of as? FollowUpOverride.Custom)?.followUp

    /** Delay options including the stored value (a value from a sync or an older preset stays selectable). */
    fun minuteOptions(including: Int?): List<Int> = (minuteOptions + listOfNotNull(including)).distinct().sorted()

    /** `AfterMinutes` delay text. */
    fun delayText(minutes: Int): LocalizedText =
        if (minutes >= 60 && minutes % 60 == 0) LocalizedText("reminders.followUp.afterHours", listOf(LocalizedArgument.Integer(minutes / 60)))
        else LocalizedText("reminders.followUp.afterMinutes", listOf(LocalizedArgument.Integer(minutes)))

    internal val textKeys = listOf("reminders.followUp.afterMinutes", "reminders.followUp.afterHours")
}

/** The three delivery tiers: catalog keys for title and honest explanation. */
object ReminderTierInfo {
    /** Tiers a user can pick, quietest first. */
    val choices = listOf(DeliveryTier.standard, DeliveryTier.timeSensitive, DeliveryTier.alarm)

    /** A tier the picker can show; an unknown value is planned as Standard. */
    fun displayed(tier: DeliveryTier): DeliveryTier = tier.effective

    fun titleKey(tier: DeliveryTier): String = "settings.reminders.${name(tier)}.title"
    fun detailKey(tier: DeliveryTier): String = "settings.reminders.${name(tier)}.detail"

    private fun name(tier: DeliveryTier) = when (tier.effective) {
        DeliveryTier.timeSensitive -> "timesensitive"
        DeliveryTier.alarm -> "alarm"
        else -> "standard"
    }

    fun symbolName(tier: DeliveryTier): String = when (tier.effective) {
        DeliveryTier.timeSensitive -> "bell.badge"
        DeliveryTier.alarm -> "alarm"
        else -> "bell"
    }

    /** When Time Sensitive is actually used, or that the policy is switched off. */
    fun timeSensitivePolicyText(policy: TimeSensitivePolicy): LocalizedText =
        if (policy.isEnabled) LocalizedText("reminders.tier.timeSensitive.policy", listOf(LocalizedArgument.Integer(policy.maxLeadMinutes)))
        else LocalizedText("reminders.tier.timeSensitive.off")

    /** Lead minutes offered by the Time Sensitive stepper. */
    val leadRange = 5..240
    const val leadStep = 5
}

object ReminderRuleDefaults {
    /** The kinds the settings list can switch on. */
    val targets = listOf(
        ReminderTarget.homework, ReminderTarget.assignment, ReminderTarget.exam, ReminderTarget.lesson, ReminderTarget.packTonight,
        ReminderTarget.todo,
    )

    /**
     * The rule created when the user first switches [target] on: the profile preset's rule when it has one, else a sensible default. The first
     * edit makes it user-made ([ReminderRuleEditing.touched]).
     */
    fun rule(target: ReminderTarget, profile: UserProfile, id: EntityID<ReminderRule>): ReminderRule {
        val preset = ProfilePreset.of(profile).reminderRules.firstOrNull { it.target == target }
        if (preset != null) return preset.makeRule(id, EditorEntities.placeholderMeta, isEnabled = true)
        val evening = ReminderOffsetEditing.defaultEvening
        val offsets = when (target) {
            ReminderTarget.lesson -> listOf(ReminderOffset.MinutesBefore(10))
            ReminderTarget.packTonight -> listOf(ReminderOffset.DaysBefore(1, at = LocalTime.of(20, 0)!!))
            ReminderTarget.exam -> listOf(ReminderOffset.DaysBefore(3, at = evening), ReminderOffset.DaysBefore(1, at = evening))
            else -> listOf(ReminderOffset.DaysBefore(1, at = evening))
        }
        return ReminderRule(id, EditorEntities.placeholderMeta, target, offsets, origin = RuleOrigin.preset)
    }

    /** The live rule of [target] (the first by ID when sync produced several). */
    fun rule(target: ReminderTarget, rules: List<ReminderRule>): ReminderRule? =
        rules.filter { !it.isDeleted && it.target == target }.minByOrNull { it.id }
}

object ReminderRuleEditing {
    /** [rule] marked user-made: the planner only lets user rules ring. */
    fun touched(rule: ReminderRule): ReminderRule = rule.copy(origin = RuleOrigin.user)

    /** Quiet hours offered for a new window (22:00–07:00). */
    val defaultQuietHours = QuietHours(start = LocalTime.of(22, 0)!!, end = LocalTime.of(7, 0)!!)

    /** True when an enabled rule would plan nothing. */
    fun isIncomplete(rule: ReminderRule): Boolean = rule.isEnabled && rule.offsets.all { ReminderOffsetEditing.kind(it) == null }
}

object ReminderRuleSummary {
    /**
     * The lines of a list row: the offsets (the single offset's text, or "N reminders") and the tier when it is not Standard. Disabled rules
     * give an empty list (the row says "Off" itself).
     */
    fun lines(rule: ReminderRule): List<LocalizedText> {
        if (!rule.isEnabled) return emptyList()
        val known = rule.offsets.filter { ReminderOffsetEditing.kind(it) != null }
        return listOfNotNull(
            when (known.size) {
                0 -> LocalizedText("reminders.summary.incomplete")
                1 -> ReminderOffsetEditing.text(known[0])
                else -> LocalizedText("reminders.summary.multiple", listOf(LocalizedArgument.Integer(known.size)))
            },
            if (rule.tier.effective == DeliveryTier.standard) null else LocalizedText(ReminderTierInfo.titleKey(rule.tier)),
        )
    }

    internal val textKeys = listOf("reminders.summary.multiple", "reminders.summary.incomplete")
}

/** Which kinds the settings list shows. */
object ReminderKindList {
    /**
     * All kinds; "pack tonight" only while the bring list is an enabled lesson field of the active timetable, or while such a rule is already
     * switched on.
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
        "health.summary." + (if (status == ReminderHealthStatus.info) ReminderHealthStatus.ok else status)

    /** Outcome messages of the test buttons. */
    fun testNotificationKey(outcome: NotificationAddOutcome): String =
        "health.test.notification." + if (outcome is NotificationAddOutcome.Added) "sent" else "failed"

    fun testAlarmKey(outcome: AlarmScheduleOutcome): String = "health.test.alarm." + when (outcome) {
        AlarmScheduleOutcome.Scheduled -> "sent"
        AlarmScheduleOutcome.LimitReached -> "limit"
        AlarmScheduleOutcome.NotAuthorized -> "notAuthorized"
        is AlarmScheduleOutcome.Failed -> "failed"
    }

    internal val keys = ReminderHealthStatus.entries.flatMap { listOf(statusKey(it), summaryKey(it)) } +
        listOf(
            "health.test.notification.sent", "health.test.notification.failed", "health.test.alarm.sent", "health.test.alarm.limit",
            "health.test.alarm.notAuthorized", "health.test.alarm.failed",
        )
}

object ReminderUIKeys {
    /** Every key the reminder screens build at runtime. */
    val allKeys: List<String>
        get() = ReminderOffsetKind.entries.map { it.titleKey } + FollowUpMenuKind.entries.map { it.titleKey } + ReminderOffsetEditing.textKeys +
            FollowUpEditing.textKeys + ReminderRuleSummary.textKeys + ReminderHealthPresentation.keys +
            ReminderTierInfo.choices.flatMap { listOf(ReminderTierInfo.titleKey(it), ReminderTierInfo.detailKey(it)) } +
            listOf("reminders.tier.timeSensitive.policy", "reminders.tier.timeSensitive.off") + ReminderHealthCheck.allKeys
}

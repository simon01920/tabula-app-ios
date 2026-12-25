package sk.simondev.tabula.core.presets

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*

/** How a new timetable defines lesson times. */
sealed interface TimeStructureChoice {
    /** A bell schedule generated from a template. */
    data class BellSchedule(val template: BellScheduleTemplate) : TimeStructureChoice
    /** Free-form times with a default lesson length. */
    data class FreeForm(val defaultDurationMinutes: Int) : TimeStructureChoice
}

/** The per-profile defaults of PRODUCT.md "Profile presets". Everything is changeable later. */
data class ProfilePreset(
    val profile: UserProfile,
    /** Suggested time structure; null = "Ask" (no recommendation). */
    val timeStructure: TimeStructureChoice?,
    /** Optional fields switched on. */
    val visibleFields: Set<LessonField>,
    val rotationPrompt: RotationPrompt,
    /** View the first timetable opens in. */
    val defaultView: TimetableViewKind,
    val examProminence: ExamProminence,
    val terminology: Terminology,
    /** Weekdays enabled by default. */
    val enabledDays: Set<Weekday>,
    /** Default reminder rules (never the alarm tier). */
    val reminderRules: List<ReminderRulePreset>,
) {
    /** How insistently onboarding asks about rotations. */
    enum class RotationPrompt {
        /** One simple question ("Does your schedule change between weeks?"). */
        light,
        /** The full rotation question. */
        standard,
        /** Full question plus semester date range and odd/even weeks. */
        extended,
        /** "Other": ask without a recommendation. */
        ask,
    }

    /** How prominent exams are in the UI. */
    enum class ExamProminence {
        simple,
        prominent,
        /** Prominent, plus the exam-period view (universities). */
        prominentWithExamPeriod,
    }

    /** What lessons are called in onboarding and titles. */
    enum class Terminology {
        /** "Lesson". */
        lesson,
        /** "Class/Lecture". */
        classLecture;

        val l10nKey: String get() = "terminology.$name"
    }

    /** Catalog key of the terminology. */
    val terminologyKey: String get() = terminology.l10nKey

    companion object {
        /** The preset for [profile]; unknown profiles use `other`. */
        fun of(profile: UserProfile): ProfilePreset = when (profile.effective) {
            UserProfile.elementary -> elementary
            UserProfile.secondary -> secondary
            UserProfile.university -> university
            else -> other
        }

        private fun before(days: Int, hour: Int) = ReminderOffset.DaysBefore(days, LocalTime.of(hour, 0)!!)
        private val atSeven = FollowUp.NextMorning(LocalTime.of(7, 0)!!)

        /** Elementary: bell schedule 45 min · Room, Teacher, Bring · light rotation prompt · big tiles · simple exams. */
        val elementary = ProfilePreset(
            profile = UserProfile.elementary,
            timeStructure = TimeStructureChoice.BellSchedule(BellScheduleTemplate.elementary),
            visibleFields = setOf(LessonField.room, LessonField.teacher, LessonField.bringList),
            rotationPrompt = RotationPrompt.light,
            defaultView = TimetableViewKind.tiles,
            examProminence = ExamProminence.simple,
            terminology = Terminology.lesson,
            enabledDays = Weekday.workweek,
            reminderRules = listOf(
                ReminderRulePreset(ReminderTarget.homework, listOf(before(1, 17)), followUp = atSeven),
                ReminderRulePreset(ReminderTarget.packTonight, listOf(before(1, 19))),
                ReminderRulePreset(ReminderTarget.exam, listOf(before(1, 17))),
                ReminderRulePreset(ReminderTarget.lesson, listOf(ReminderOffset.MinutesBefore(5)), isEnabled = false),
            ),
        )

        /** Secondary: bell schedule 45 min · Room, Teacher, Notes · rotation prompt · grid · prominent exams. */
        val secondary = ProfilePreset(
            profile = UserProfile.secondary,
            timeStructure = TimeStructureChoice.BellSchedule(BellScheduleTemplate.secondary),
            visibleFields = setOf(LessonField.room, LessonField.teacher, LessonField.notes),
            rotationPrompt = RotationPrompt.standard,
            defaultView = TimetableViewKind.grid,
            examProminence = ExamProminence.prominent,
            terminology = Terminology.lesson,
            enabledDays = Weekday.workweek,
            reminderRules = listOf(
                ReminderRulePreset(ReminderTarget.homework, listOf(before(1, 17)), followUp = atSeven),
                ReminderRulePreset(ReminderTarget.exam, listOf(before(3, 17), before(1, 17))),
                ReminderRulePreset(
                    ReminderTarget.lesson, listOf(ReminderOffset.MinutesBefore(5)), tier = DeliveryTier.timeSensitive, isEnabled = false,
                ),
                ReminderRulePreset(ReminderTarget.packTonight, listOf(before(1, 20)), isEnabled = false),
            ),
        )

        /**
         * University: free-form 90 min · Building, Room, Teacher, Type, Notes · extended rotation prompt · week time-blocks · prominent
         * exams + exam period · "Class/Lecture".
         */
        val university = ProfilePreset(
            profile = UserProfile.university,
            timeStructure = TimeStructureChoice.FreeForm(defaultDurationMinutes = 90),
            visibleFields = setOf(LessonField.building, LessonField.room, LessonField.teacher, LessonField.lessonType, LessonField.notes),
            rotationPrompt = RotationPrompt.extended,
            defaultView = TimetableViewKind.timeBlocks,
            examProminence = ExamProminence.prominentWithExamPeriod,
            terminology = Terminology.classLecture,
            enabledDays = Weekday.workweek,
            reminderRules = listOf(
                ReminderRulePreset(ReminderTarget.assignment, listOf(before(3, 18), before(1, 18)), followUp = FollowUp.AfterMinutes(120)),
                ReminderRulePreset(ReminderTarget.homework, listOf(before(1, 18))),
                ReminderRulePreset(ReminderTarget.exam, listOf(before(7, 18), before(3, 18), before(1, 18))),
                // Off by default: 15-min lesson reminders for ~15 lessons a week would eat the notification budget.
                ReminderRulePreset(
                    ReminderTarget.lesson, listOf(ReminderOffset.MinutesBefore(15)), tier = DeliveryTier.timeSensitive, isEnabled = false,
                ),
            ),
        )

        /** Other: ask about time structure · Room, Teacher · ask about rotation · grid · simple exams. */
        val other = ProfilePreset(
            profile = UserProfile.other,
            timeStructure = null,
            visibleFields = setOf(LessonField.room, LessonField.teacher),
            rotationPrompt = RotationPrompt.ask,
            defaultView = TimetableViewKind.grid,
            examProminence = ExamProminence.simple,
            terminology = Terminology.lesson,
            enabledDays = Weekday.workweek,
            reminderRules = listOf(
                ReminderRulePreset(ReminderTarget.homework, listOf(before(1, 18))),
                ReminderRulePreset(ReminderTarget.exam, listOf(before(1, 18))),
            ),
        )
    }
}

/** A default reminder rule of a profile preset. Presets must never request loud alarms. */
data class ReminderRulePreset(
    val target: ReminderTarget,
    val offsets: List<ReminderOffset>,
    val followUp: FollowUp? = null,
    val tier: DeliveryTier = DeliveryTier.standard,
    /** Whether the rule starts enabled. */
    val isEnabled: Boolean = true,
) {
    init {
        require(tier != DeliveryTier.alarm) { "Preset reminder rules must never use the alarm tier" }
    }

    /** Materialises the rule (`origin == preset`). */
    fun makeRule(id: EntityID<ReminderRule>, meta: EntityMeta, isEnabled: Boolean? = null) = ReminderRule(
        id = id, meta = meta, target = target, offsets = offsets, followUp = followUp, tier = tier,
        isEnabled = isEnabled ?: this.isEnabled, origin = RuleOrigin.preset,
    )
}

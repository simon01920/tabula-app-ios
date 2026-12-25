package sk.simondev.tabula.logic.onboarding

import sk.simondev.tabula.core.calendar.ISOWeek
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.*
import sk.simondev.tabula.core.schedule.WeekParity
import sk.simondev.tabula.core.support.IDGenerator
import sk.simondev.tabula.core.support.LocalizedText
import java.time.Instant

/** The steps of the flow, in order. */
enum class OnboardingStep {
    /** Welcome + "Choose your school type" (+ the app-language row). */
    schoolType,
    /** "How do you want to start?": set up my timetable, or just look around (sample data). */
    start,
    /** "Your week": school days, how the timetable repeats, optional term dates. */
    week,
    /** "Lesson times": fixed lesson periods or individual start and end times. */
    times;

    /** 0-based position. */
    val index: Int get() = ordinal
    /** The following step, null after the last. */
    val next: OnboardingStep? get() = entries.getOrNull(ordinal + 1)
    /** The preceding step, null before the first. */
    val previous: OnboardingStep? get() = entries.getOrNull(ordinal - 1)
    /** The navigation path that shows this step: every step after the root up to and including this one. */
    val path: List<OnboardingStep> get() = entries.subList(1, ordinal + 1)

    companion object {
        /** Number of steps. */
        val count: Int get() = entries.size
    }
}

/** The answer to "How does your timetable repeat?". Term dates are a separate, optional answer. */
enum class RotationChoice {
    /** Same every week. */
    none,
    /** Week A / Week B: a 2-week cycle, anchored by "Which week is this week?" or by calendar odd/even weeks. */
    alternatingWeeks,
    /** Day A / Day B: a 2-day cycle that advances on school days. */
    alternatingDays,
    /** A cycle of `customCycleLength` weeks (3…6). */
    customCycle;

    companion object {
        /** The choices shown for a preset's prompt level: elementary gets the short list. */
        fun available(prompt: ProfilePreset.RotationPrompt): List<RotationChoice> =
            if (prompt == ProfilePreset.RotationPrompt.light) entries - customCycle else entries
    }
}

/** How lesson times are defined. */
enum class TimeStructureKind {
    /** "Fixed lesson periods": a bell schedule, the same lesson times each day. */
    bellSchedule,
    /** "Individual start and end times": free-form lessons with a default length. */
    freeForm,
}

/** How the app starts. */
enum class StartChoice {
    /** "Set up my timetable": an empty timetable from the answers. */
    blank,
    /** "Just look around": the profile's sample timetable, removable later (`SampleContent`). */
    sample,
}

/** Why the term dates cannot be used. */
enum class TermIssue {
    endBeforeStart,
    /** Longer than `OnboardingDraft.maxTermDays`. */
    tooLong,
}

/** User-visible names the UI resolves from the catalog (core never invents text). */
data class OnboardingNames(val timetable: String, val bellSchedule: String, val term: String)

/**
 * Everything the user has answered so far, with the defaults a profile preset pre-fills. Fields to show and the reminder rules are not asked:
 * both come from the profile preset. Change plain answers with `copy`, the profile with [selecting].
 */
data class OnboardingDraft(
    /** The date the term suggestion and the rotation anchors are based on. */
    val today: LocalDate,
    /** Null until chosen (the school-type step cannot be left without one). */
    val profile: UserProfile? = null,
    val start: StartChoice = StartChoice.blank,
    /** School days (at least one is required). */
    val enabledDays: Set<Weekday> = Weekday.workweek,
    val rotation: RotationChoice = RotationChoice.none,
    /** Alternating weeks / custom cycle: the cycle week of the current week (1-based; 1 = Week A). */
    val currentCycleWeek: Int = 1,
    /**
     * Alternating weeks only: follow calendar (ISO) odd/even weeks instead of counting from this week. The current week keeps the cycle week
     * chosen in [currentCycleWeek]; the parity mapping follows from it.
     */
    val followsCalendarParity: Boolean = false,
    /** Alternating days: the cycle day (1 = Day A) of [dayCycleAnchorDate]. */
    val currentCycleDay: Int = 1,
    /** Length of the custom cycle (3…6 weeks). */
    val customCycleLength: Int = 3,
    val termEnabled: Boolean = false,
    val termStart: LocalDate = today,
    val termEnd: LocalDate = today.adding(days = 120),
    val timeKind: TimeStructureKind = TimeStructureKind.bellSchedule,
    /** Start of the first lesson (minutes since midnight). */
    val firstStartMinutes: Int = 8 * 60,
    val lessonMinutes: Int = 45,
    /** Break after most lessons. */
    val shortBreakMinutes: Int = 10,
    /** Break after the 2nd lesson. */
    val longBreakMinutes: Int = 20,
    val lessonCount: Int = 8,
    /** Default lesson length of "Individual start and end times". */
    val freeFormMinutes: Int = 90,
    /**
     * The absence choice made right after the school type; null = not touched (the school type's defaults apply and stay replaceable). Reset
     * when the school type changes.
     */
    val absences: AbsenceSettings? = null,
) {
    /** The absence settings the step shows: the choice, else the school type's defaults. */
    val shownAbsences: AbsenceSettings get() = absences ?: AbsenceSettings.defaults(profile ?: UserProfile.secondary)

    /**
     * Chooses [profile] and pre-fills every answer from its preset. Choosing the profile that is already selected keeps the user's edits.
     */
    fun selecting(profile: UserProfile): OnboardingDraft =
        if (profile == this.profile) this else copy(profile = profile, absences = null).withPreset(ProfilePreset.of(profile))

    private fun withPreset(preset: ProfilePreset): OnboardingDraft = copy(
        enabledDays = preset.enabledDays, rotation = RotationChoice.none, currentCycleWeek = 1, followsCalendarParity = false, currentCycleDay = 1,
        customCycleLength = customCycleLengths.first, termEnabled = preset.rotationPrompt == ProfilePreset.RotationPrompt.extended,
    ).withTimes(preset)

    /** Resets the lesson-time answers to the profile's suggestion ("I'll do this later"). */
    fun withPresetTimes(): OnboardingDraft = withTimes(preset)

    private fun withTimes(preset: ProfilePreset): OnboardingDraft {
        val structure = preset.timeStructure
        val template = (structure as? TimeStructureChoice.BellSchedule)?.template ?: fallbackTemplate
        val short = template.breakMinutes.firstOrNull() ?: 10
        return copy(
            timeKind = if (structure is TimeStructureChoice.FreeForm) TimeStructureKind.freeForm else TimeStructureKind.bellSchedule,
            freeFormMinutes = when (structure) {
                is TimeStructureChoice.BellSchedule -> template.lessonMinutes
                is TimeStructureChoice.FreeForm -> structure.defaultDurationMinutes
                null -> 90
            },
            firstStartMinutes = template.firstStart.minuteOfDay, lessonMinutes = template.lessonMinutes, shortBreakMinutes = short,
            longBreakMinutes = template.breakMinutes.getOrNull(1) ?: short, lessonCount = template.count,
        )
    }

    // Derived

    /** The preset of the chosen profile (secondary's before one is chosen). */
    val preset: ProfilePreset get() = ProfilePreset.of(profile ?: UserProfile.secondary)
    /** Rotation choices offered for the profile. */
    val availableRotations: List<RotationChoice> get() = RotationChoice.available(preset.rotationPrompt)
    /** Fields shown on lesson summaries: derived from the profile, editable later in the timetable settings. */
    val visibleFields: Set<LessonField> get() = preset.visibleFields

    /** Turns a school day on or off. */
    fun with(day: Weekday, enabled: Boolean): OnboardingDraft = copy(enabledDays = if (enabled) enabledDays + day else enabledDays - day)

    /** The cycle weeks "Which week is this week?" offers: 2 for alternating weeks, the custom length otherwise. */
    val cycleWeekCount: Int get() = if (rotation == RotationChoice.customCycle) customCycleLength.coerceIn(customCycleLengths) else 2

    /** [currentCycleWeek] within 1…[cycleWeekCount] (a shorter custom cycle may leave it out of range). */
    val effectiveCycleWeek: Int get() = currentCycleWeek.coerceIn(1, cycleWeekCount)

    /** The ISO week of the current rotation week (shown next to "Follow calendar odd/even weeks"). */
    fun currentISOWeek(firstWeekday: Weekday): ISOWeek = WeekParity.representativeISOWeek(today, firstWeekday)

    /** With calendar parity: true when Week A falls on odd calendar weeks. */
    fun weekAIsOdd(firstWeekday: Weekday): Boolean = (currentISOWeek(firstWeekday).week % 2 == 1) == (effectiveCycleWeek == 1)

    /** The school day the "Alternating days" anchor refers to: today, or the next school day. */
    val dayCycleAnchorDate: LocalDate get() = firstSchoolDay(today, enabledDays)

    /** The bell schedule the answers describe. */
    val bellTemplate: BellScheduleTemplate
        get() = BellScheduleTemplate(
            LocalTime.of(firstStartMinutes) ?: LocalTime.of(8, 0)!!, lessonMinutes,
            listOf(shortBreakMinutes, longBreakMinutes, shortBreakMinutes), lessonCount,
        )

    /** Start/end of every lesson of the preview (fewer than [lessonCount] when the day would run past midnight). */
    val bellPreview: List<BellScheduleTemplate.LessonTime> get() = bellTemplate.lessonTimes()

    /** The time structure answer. */
    val timeStructure: TimeStructureChoice
        get() = if (timeKind == TimeStructureKind.bellSchedule) TimeStructureChoice.BellSchedule(bellTemplate)
        else TimeStructureChoice.FreeForm(freeFormMinutes)

    /** The term problem, null when the term is off or valid. */
    val termIssue: TermIssue?
        get() = when {
            !termEnabled -> null
            termEnd < termStart -> TermIssue.endBeforeStart
            termStart.days(to = termEnd) + 1 > maxTermDays -> TermIssue.tooLong
            else -> null
        }

    /** Whether the step's answers are complete and valid, so the primary button may be offered. */
    fun canAdvance(from: OnboardingStep): Boolean = when (from) {
        OnboardingStep.schoolType, OnboardingStep.start -> profile != null
        OnboardingStep.week -> enabledDays.isNotEmpty() && termIssue == null
        OnboardingStep.times ->
            if (timeKind == TimeStructureKind.bellSchedule) bellPreview.isNotEmpty() else freeFormMinutes in freeFormMinutesRange
    }

    /**
     * Whether the flow may finish now: the steps up to and including [from] are valid, and the later ones keep their (always valid) defaults.
     * "Just look around" finishes from `start`; "I'll do this later" from `times`.
     */
    fun canFinish(from: OnboardingStep): Boolean =
        OnboardingStep.entries.all { (it > from && it <= OnboardingStep.start) || canAdvance(it) }

    // Output

    /**
     * The rotation scheme of the answers, counted in rotation weeks that start on [firstWeekday] (the new timetable's `rotationWeekStart`).
     * - Alternating weeks: this week is [currentCycleWeek], or with calendar parity a cycle whose `offset` makes this week that one.
     * - Custom cycle: this week is the chosen week.
     * - Alternating days: [dayCycleAnchorDate] is Day [currentCycleDay]; the cycle advances on the school days.
     */
    fun rotationScheme(firstWeekday: Weekday): RotationScheme = when (rotation) {
        RotationChoice.none -> RotationScheme.None
        RotationChoice.alternatingWeeks, RotationChoice.customCycle -> {
            val anchor = if (rotation == RotationChoice.alternatingWeeks && followsCalendarParity) {
                val week = currentISOWeek(firstWeekday)
                val offset = (0..1).first { WeekParity.cycleWeek(week, ISOWeekParityPolicy.strict, it, length = 2) == effectiveCycleWeek }
                WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.strict, offset)
            } else {
                WeekCycleAnchor.ReferenceWeek(today, effectiveCycleWeek)
            }
            RotationScheme.WeekCycle(WeekCycle(cycleWeekCount, anchor))
        }
        RotationChoice.alternatingDays -> {
            val days = enabledDays.ifEmpty { preset.enabledDays }
            RotationScheme.DayCycle(DayCycle(2, firstSchoolDay(today, days), currentCycleDay.coerceIn(1, 2), days))
        }
    }

    /** The answers for [OnboardingBuilder]. Every preset reminder rule is created with the preset's own enabled flag. */
    fun answers(names: OnboardingNames, localeFirstWeekday: Weekday) = OnboardingAnswers(
        profile = profile ?: UserProfile.secondary, timetableName = names.timetable, bellScheduleName = names.bellSchedule,
        rotation = rotationScheme(localeFirstWeekday), timeStructure = timeStructure, visibleFields = visibleFields,
        enabledDays = enabledDays.ifEmpty { null },
        term = if (termEnabled && termIssue == null) OnboardingAnswers.TermAnswer(names.term, LocalDateRange(termStart, termEnd)) else null,
        localeFirstWeekday = localeFirstWeekday,
    )

    /**
     * The first database, plus [SampleData] when "Just look around" is chosen. [localize] turns the sample's catalog keys into the user's
     * language.
     */
    fun makeDatabase(
        names: OnboardingNames, localeFirstWeekday: Weekday, localize: (LocalizedText) -> String, ids: IDGenerator, clock: TimestampClock,
        now: Instant,
    ): TabulaDatabase {
        val answers = answers(names, localeFirstWeekday)
        val built = OnboardingBuilder.makeInitialDatabase(answers, ids, clock, now)
        val database = if (absences == null) built else built.copy(settings = built.settings.withAbsenceSettings(absences))
        if (start != StartChoice.sample) return database
        return SampleData.make(
            answers.profile, database.timetables.first(), database.bellSchedules.firstOrNull(), today = today, localize = localize, ids = ids,
            clock = clock, now = now,
        ).merged(database)
    }

    companion object {
        // Limits (steppers and validation)

        /** Lengths offered for "Custom cycle" (2 weeks is "Alternating weeks"). */
        val customCycleLengths = 3..WeekCycle.validLengths.last
        val lessonMinutesRange = 20..120
        val freeFormMinutesRange = 15..240
        val lessonCountRange = 1..14
        val breakMinutesRange = 0..60
        /** Longest term/semester accepted (days). */
        const val maxTermDays = 400

        /** A draft with the secondary-school defaults (the usual fallback) and, when [profile] is given, its preset. */
        fun new(today: LocalDate, profile: UserProfile? = null): OnboardingDraft =
            OnboardingDraft(today).withPreset(ProfilePreset.of(UserProfile.secondary)).let { if (profile == null) it else it.selecting(profile) }

        /** The template used when the preset has no bell schedule of its own. */
        internal val fallbackTemplate: BellScheduleTemplate
            get() = (OnboardingBuilder.fallbackTimeStructure as? TimeStructureChoice.BellSchedule)?.template ?: BellScheduleTemplate.secondary

        /** The school days in display order for a week starting on [firstWeekday] (the chips of "Your week"). */
        fun orderedWeekdays(firstWeekday: Weekday): List<Weekday> = Weekday.week(startingAt = firstWeekday)

        /** [onOrAfter] or the next date whose weekday is in [days] ([onOrAfter] when [days] is empty). */
        internal fun firstSchoolDay(onOrAfter: LocalDate, days: Set<Weekday>): LocalDate =
            (0 until 7).map(onOrAfter::adding).firstOrNull { it.weekday in days } ?: onOrAfter
    }
}

package sk.simondev.tabula.logic.editors

import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.BellScheduleTemplate
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.compareByText

private val timeOrder: Comparator<Period> = compareBy({ it.start }, { it.end }, { it.id })

/**
 * Edit state of the bell schedule editor. The default ("Regular") applies to every day without its own schedule; a weekday variant applies to
 * the weekdays assigned to it; a schedule with no weekday (e.g. "Shortened") is used for single dates through "Change for this day".
 * - A variant created as a copy keeps the SAME period IDs as its source: lessons reference period IDs, so the resolver finds them directly.
 * - A period that a lesson refers to cannot be removed (the validator rejects dangling period references).
 * - Overlapping periods are a warning; a period ending at or before its start is an error and blocks saving.
 */
data class BellSetDraft(
    val timetableID: EntityID<Timetable>,
    val defaultEntry: Entry,
    val variants: List<Entry>,
    /** IDs of variant schedules that existed and were removed in the editor. */
    val removedVariantIDs: List<EntityID<BellSchedule>> = emptyList(),
) {
    /** One schedule being edited. */
    data class Entry(
        val id: EntityID<BellSchedule>,
        val name: String,
        val periods: List<Period>,
        /** Weekdays that use this schedule (empty for the default schedule and for an occasional one used only by day changes). */
        val weekdays: Set<Weekday>,
        val isNew: Boolean,
    )

    /** A problem in one period. */
    enum class PeriodIssue {
        /** Ends at or before its start (blocks saving). */
        endBeforeStart,
        /** Overlaps another period of the same schedule (warning). */
        overlaps,
    }

    /** All entries, default first. */
    val entries: List<Entry> get() = listOf(defaultEntry) + variants

    fun entry(id: EntityID<BellSchedule>): Entry? = entries.firstOrNull { it.id == id }

    // Editing

    /** Renames a schedule. */
    fun renaming(entryID: EntityID<BellSchedule>, to: String): BellSetDraft = updating(entryID) { copy(name = to) }

    /** Adds a schedule without weekdays as a copy of [copying]. */
    fun addingSchedule(copying: EntityID<BellSchedule>, name: String, id: EntityID<BellSchedule>): BellSetDraft =
        addingVariant(copying, emptySet(), name, id)

    /** Adds a period behind the last one of [to] (45 min, 5 min gap), or a lesson at 08:00 into an empty schedule. */
    fun addingPeriod(to: EntityID<BellSchedule>, id: EntityID<Period>): BellSetDraft = updating(to) {
        val start = periods.maxOfOrNull { it.end }?.adding(5) ?: SlotDraft.defaultStart
        copy(periods = periods + Period(id, null, start, start.adding(45) ?: start))
    }

    /** Removes the period [periodID] unless it is in [locked] (used by lessons). */
    fun removingPeriod(periodID: EntityID<Period>, from: EntityID<BellSchedule>, locked: Set<EntityID<Period>>): BellSetDraft =
        if (periodID in locked) this else updating(from) { copy(periods = periods.filter { it.id != periodID }) }

    fun sortingByTime(entryID: EntityID<BellSchedule>): BellSetDraft = updating(entryID) { copy(periods = periods.sortedWith(timeOrder)) }

    /** Replaces one period. */
    fun withPeriod(period: Period, entryID: EntityID<BellSchedule>): BellSetDraft =
        updating(entryID) { copy(periods = periods.map { if (it.id == period.id) period else it }) }

    /** Adds a variant for [weekdays] as a copy of [copying] (same period IDs). The weekdays are taken away from other variants. */
    fun addingVariant(copying: EntityID<BellSchedule>, weekdays: Set<Weekday>, name: String, id: EntityID<BellSchedule>): BellSetDraft {
        val source = entry(copying) ?: defaultEntry
        return copy(variants = variants + Entry(id, name, source.periods, emptySet(), isNew = true)).assigning(weekdays, id)
    }

    /** Assigns [weekdays] to a variant exclusively. */
    fun assigning(weekdays: Set<Weekday>, to: EntityID<BellSchedule>): BellSetDraft =
        copy(variants = variants.map { it.copy(weekdays = if (it.id == to) weekdays else it.weekdays - weekdays) })

    /** Removes a variant (its weekdays use the default schedule again). */
    fun removingVariant(entryID: EntityID<BellSchedule>): BellSetDraft {
        val entry = variants.firstOrNull { it.id == entryID } ?: return this
        return copy(variants = variants - entry, removedVariantIDs = if (entry.isNew) removedVariantIDs else removedVariantIDs + entryID)
    }

    /** Weekdays that no variant uses yet. */
    fun freeWeekdays(enabledDays: Set<Weekday>): List<Weekday> =
        Weekday.entries.filter { day -> day in enabledDays && variants.none { day in it.weekdays } }

    private fun updating(entryID: EntityID<BellSchedule>, edit: Entry.() -> Entry): BellSetDraft =
        if (defaultEntry.id == entryID) copy(defaultEntry = defaultEntry.edit())
        else copy(variants = variants.map { if (it.id == entryID) it.edit() else it })

    // Checks

    /** True when some schedule has a blank name (the schedule picker would show an empty choice). */
    val hasBlankName: Boolean get() = entries.any { EditorText.trimmedOrNil(it.name) == null }

    /** True when any period ends at or before its start, or a schedule has no name. */
    val hasBlockingIssues: Boolean get() = hasBlankName || entries.any { PeriodIssue.endBeforeStart in issues(it).values }

    /** True when the default schedule has no lesson period (a bell-schedule timetable needs at least one). */
    val defaultHasNoLessons: Boolean get() = defaultEntry.periods.none { it.kind == PeriodKind.lesson }

    /** True when any schedule has overlapping periods (warning only). */
    val hasOverlaps: Boolean get() = entries.any { PeriodIssue.overlaps in issues(it).values }

    // Result

    /** The time structure to store. Every schedule is kept; only the ones with weekdays appear in the per-weekday map. */
    val timeStructure: TimeStructure
        get() = TimeStructure.BellSchedule(defaultEntry.id, variants.flatMap { entry -> entry.weekdays.map { it to entry.id } }.toMap())

    /** Mutations that store the edited schedules and update [timetable]. */
    fun mutations(timetable: Timetable): List<DatabaseMutation> = entries.map {
        DatabaseMutation.upsert(
            BellSchedule(
                it.id, EditorEntities.placeholderMeta, timetableID, EditorText.trimmedOrNil(it.name) ?: it.name, it.periods.sortedWith(timeOrder),
            ),
        )
    } + DatabaseMutation.upsert(timetable.copy(timeStructure = timeStructure)) + removedVariantIDs.map { DatabaseMutation.delete(it) }

    /**
     * Replaces the periods of [entryID] with the ones [with] describes. Lesson periods keep their IDs and labels in order (lessons keep their
     * period numbers); new ones get IDs from [newID]. Remaining periods are removed unless [inUse] contains them.
     */
    fun regenerating(
        entryID: EntityID<BellSchedule>, with: BellRegeneration, inUse: Set<EntityID<Period>>, newID: () -> EntityID<Period>,
    ): BellSetDraft = updating(entryID) {
        val sorted = periods.sortedWith(timeOrder)
        val lessons = sorted.filter { it.kind == PeriodKind.lesson }
        val placed = with.template.lessonTimes().mapIndexed { index, time ->
            val reused = lessons.getOrNull(index)
            Period(reused?.id ?: newID(), reused?.label, time.start, time.end)
        }
        copy(periods = placed + sorted.filter { period -> period.id in inUse && placed.none { it.id == period.id } })
    }

    /** One row of the period list. */
    data class Row(
        val period: Period,
        /** 1-based number among the lesson periods; null for breaks and lunch. */
        val ordinal: Int?,
        /** Minutes between this period's end and the next period's start, when positive (shown as "10 min break"). */
        val gapAfterMinutes: Int?,
    )

    companion object {
        /** Loads the schedules of [timetable] (without a bell schedule the default entry is new and empty). */
        fun of(timetable: Timetable, schedules: List<BellSchedule>, defaultScheduleName: String, newID: () -> EntityID<BellSchedule>): BellSetDraft {
            val live = schedules.filter { !it.isDeleted && it.timetableID == timetable.id }
            fun entry(schedule: BellSchedule, weekdays: Set<Weekday> = emptySet()) =
                Entry(schedule.id, schedule.name, schedule.periods, weekdays, isNew = false)
            val structure = timetable.timeStructure as? TimeStructure.BellSchedule
            val variants = structure?.perWeekday.orEmpty().filterValues { it != structure?.defaultID }.entries.groupBy({ it.value }, { it.key })
                .toSortedMap().mapNotNull { (id, days) -> live.firstOrNull { it.id == id }?.let { entry(it, days.toSet()) } }
                .sortedBy { it.weekdays.min() }
            // Schedules without a weekday (used by day changes), by name.
            val occasional = if (structure == null) emptyList()
            else live.filter { it.id != structure.defaultID && it.id !in structure.perWeekday.values }
                .sortedWith(compareByText<BellSchedule> { it.name }.thenBy { it.id }).map { entry(it) }
            val default = live.firstOrNull { it.id == structure?.defaultID }?.let { entry(it) }
            return BellSetDraft(
                timetable.id, default ?: Entry(newID(), defaultScheduleName, emptyList(), emptySet(), isNew = true), variants + occasional,
            )
        }

        /** Issues per period of [of]. */
        fun issues(of: Entry): Map<EntityID<Period>, PeriodIssue> {
            val (valid, invalid) = of.periods.partition { it.end > it.start }
            val overlapping = valid.filterIndexed { index, a ->
                valid.withIndex().any { (other, b) -> other != index && a.start < b.end && b.start < a.end }
            }
            return overlapping.associate { it.id to PeriodIssue.overlaps } + invalid.associate { it.id to PeriodIssue.endBeforeStart }
        }

        /** IDs of periods referenced by live lessons of the timetable (these cannot be removed). */
        fun lockedPeriods(lessons: List<Lesson>, timetableID: EntityID<Timetable>): Set<EntityID<Period>> =
            periodUsage(lessons, emptyList(), timetableID).keys

        /** The periods of [of] in time order with their numbers and the computed breaks between them. */
        fun rows(of: Entry): List<Row> {
            val sorted = of.periods.sortedWith(timeOrder)
            var lessonNumber = 0
            return sorted.mapIndexed { index, period ->
                val gap = sorted.getOrNull(index + 1)?.let { it.start.minuteOfDay - period.end.minuteOfDay }
                Row(period, if (period.kind == PeriodKind.lesson) ++lessonNumber else null, gap?.takeIf { it > 0 })
            }
        }

        /**
         * How many live lessons of the timetable start in each period: recurring lessons plus extra or moved lessons of day changes. A period in
         * use cannot be deleted.
         */
        fun periodUsage(
            lessons: List<Lesson>, overrides: List<ScheduleOverride>, timetableID: EntityID<Timetable>,
        ): Map<EntityID<Period>, Int> {
            val slots = lessons.filter { !it.isDeleted && it.timetableID == timetableID }.map { it.slot } +
                overrides.filter { !it.isDeleted && it.timetableID == timetableID }.mapNotNull {
                    when (val change = it.change) {
                        is OverrideChange.AddLesson -> change.lesson.slot
                        is OverrideChange.ModifyLesson -> change.patch.slot
                        else -> null
                    }
                }
            return slots.filterIsInstance<LessonSlot.Period>().groupingBy { it.periodID }.eachCount()
        }

        /** How many live day changes of the timetable use each bell schedule. A schedule in use cannot be deleted. */
        fun scheduleUsage(overrides: List<ScheduleOverride>, timetableID: EntityID<Timetable>): Map<EntityID<BellSchedule>, Int> =
            overrides.filter { !it.isDeleted && it.timetableID == timetableID }
                .mapNotNull { (it.change as? OverrideChange.UseBellSchedule)?.bellScheduleID }.groupingBy { it }.eachCount()
    }
}

/** The "Regenerate from lesson length" form: the onboarding generator with values read from an existing schedule. */
data class BellRegeneration(
    val firstStart: LocalTime,
    val lessonMinutes: Int,
    /** Break after every lesson except the second. */
    val shortBreakMinutes: Int,
    /** Break after the second lesson (the long break of most schools). */
    val longBreakMinutes: Int,
    val lessonCount: Int,
) {
    /** The generator input (same break pattern as onboarding: short, long, then short). */
    val template: BellScheduleTemplate
        get() = BellScheduleTemplate(firstStart, lessonMinutes, listOf(shortBreakMinutes, longBreakMinutes, shortBreakMinutes), lessonCount)

    /** The generated lesson times (fewer than [lessonCount] when the day would run past midnight). */
    val preview: List<BellScheduleTemplate.LessonTime> get() = template.lessonTimes()

    companion object {
        val lessonMinutesRange = 20..120
        val breakMinutesRange = 0..60
        val lessonCountRange = 1..14

        /** Values read from [entry]: first start, first lesson's length, the gaps after lessons 1 and 2, the count. */
        fun of(entry: BellSetDraft.Entry): BellRegeneration {
            val lessons = lessons(entry)
            fun gap(after: Int): Int? = lessons.getOrNull(after + 1)?.let { it.start.minuteOfDay - lessons[after].end.minuteOfDay }
            val short = gap(0) ?: 10
            return BellRegeneration(
                lessons.firstOrNull()?.start ?: SlotDraft.defaultStart, (lessons.firstOrNull()?.durationMinutes ?: 45).coerceIn(lessonMinutesRange),
                short.coerceIn(breakMinutesRange), (gap(1) ?: short).coerceIn(breakMinutesRange),
                (if (lessons.isEmpty()) 6 else lessons.size).coerceIn(lessonCountRange),
            )
        }

        /** The smallest lesson count that still places every lesson period in use (counted in time order in [of]). */
        fun minimumCount(of: BellSetDraft.Entry, inUse: Set<EntityID<Period>>): Int =
            maxOf(lessonCountRange.first, lessons(of).indexOfLast { it.id in inUse } + 1)

        private fun lessons(entry: BellSetDraft.Entry) = entry.periods.filter { it.kind == PeriodKind.lesson }.sortedWith(timeOrder)
    }
}

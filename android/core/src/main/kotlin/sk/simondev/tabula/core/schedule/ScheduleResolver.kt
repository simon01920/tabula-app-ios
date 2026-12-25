package sk.simondev.tabula.core.schedule

import java.time.Duration
import java.time.Instant
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*

class ScheduleResolver(
    val timetable: Timetable, subjects: List<Subject>, bellSchedules: List<BellSchedule>, lessons: List<Lesson>, terms: List<Term>,
    breaks: List<CalendarBreak>, overrides: List<ScheduleOverride>, val context: CalendarContext,
) {
    val subjectsByID: Map<EntityID<Subject>, Subject> = byID(subjects) { it.id }
    val schedulesByID: Map<EntityID<BellSchedule>, BellScheduleIndex> =
        byID(bellSchedules.filter { it.timetableID == timetable.id }) { it.id }.mapValues { BellScheduleIndex(it.value) }
    /** Live lessons of the timetable in ID order. */
    val lessons: List<Lesson> = lessons.filter { !it.isDeleted && it.timetableID == timetable.id }.sortedBy { it.id }
    val lessonsByDayKey: Map<DayKey, List<Lesson>> = this.lessons.groupBy { it.occurrence.day }
    val termsByID: Map<EntityID<Term>, Term> = byID(terms) { it.id }
    val ownTerms: List<Term> = termsByID.values.filter { it.timetableID == timetable.id && !it.range.isEmpty }
        .sortedWith(compareBy({ it.range.start }, { it.range.end }, { it.id }))
    val breaks: List<CalendarBreak> =
        breaks.filter { !it.isDeleted && (it.timetableID == null || it.timetableID == timetable.id) && !it.range.isEmpty }
            .sortedWith(compareBy({ it.range.start }, { it.range.end }, { it.id }))
    val overridesByDate: Map<LocalDate, List<ScheduleOverride>> =
        overrides.filter { !it.isDeleted && it.timetableID == timetable.id }.sortedWith(overridePrecedence).groupBy { it.date }
    val rotation = RotationResolver(timetable, this.breaks.map { it.range })

    // Public queries

    fun day(date: LocalDate, options: ResolutionOptions = ResolutionOptions.actual): DaySchedule = resolution(date, options).schedule

    fun days(range: LocalDateRange, options: ResolutionOptions = ResolutionOptions.actual): List<DaySchedule> =
        range.days.map { day(it, options) }.toList()

    fun occurrences(
        interval: DateInterval, includeCancelled: Boolean = false, options: ResolutionOptions = ResolutionOptions.actual,
    ): List<ResolvedLesson> =
        LocalDateRange(context.localDate(interval.start), context.localDate(interval.end)).days.flatMap { day(it, options).entries }
            .filter { (includeCancelled || it.status != ResolvedLesson.Status.cancelled) && intersects(it, interval) }
            .sortedWith(instantOrder).toList()

    fun nextSchoolDay(after: LocalDate, horizonDays: Int = 31, options: ResolutionOptions = ResolutionOptions.actual): DaySchedule? =
        (1..horizonDays).asSequence().map { day(after.adding(days = it), options) }.firstOrNull { it.isSchoolDay }

    fun nowAndNext(at: Instant, horizonDays: Int = 31): NowNext {
        val today = context.localDate(at)
        val schedule = day(today)
        fun active(schedule: DaySchedule) =
            schedule.entries.filter { it.status != ResolvedLesson.Status.cancelled }.sortedWith(instantOrder)
        val active = active(schedule)
        // Of several running lessons: the latest start, then the earliest end, then the lowest ID.
        val current = active.filter { it.start <= at && at < it.end }
            .maxWithOrNull(compareBy(ResolvedLesson::start).thenByDescending { it.end }.thenByDescending { it.id })
        val next = active.firstOrNull { it.start > at } ?: (1..horizonDays).asSequence()
            .firstNotNullOfOrNull { offset -> active(day(today.adding(days = offset))).firstOrNull { it.start > at } }
        val state = when {
            current != null -> NowNext.State.InLesson
            active.isEmpty() -> schedule.activeBreakID?.let(NowNext.State::InBreak) ?: NowNext.State.NoLessonsToday
            at < active[0].start -> NowNext.State.BeforeFirstLesson
            at >= active.maxOf { it.end } -> NowNext.State.AfterLastLesson
            else -> NowNext.State.BetweenLessons
        }
        return NowNext(at, current, current?.let { seconds(at, it.end) }, next, next?.let { seconds(at, it.start) }, state)
    }

    // Day resolution

    fun resolution(date: LocalDate, options: ResolutionOptions = ResolutionOptions.actual): DayResolution =
        DayResolver(date, options).run()

    /** One date's resolution: collects entries, changes, conflicts and warnings. */
    private inner class DayResolver(val date: LocalDate, val options: ResolutionOptions) {
        val warnings = ArrayList<ResolutionWarning>()
        val conflicts = ArrayList<Conflict>()
        val entries = ArrayList<ResolvedLesson>()
        val changes = ArrayList<OccurrenceChanges>()
        val clock by lazy(LazyThreadSafetyMode.NONE) { DayClock(context, date) }
        val overrides = if (options.appliesOverrides) classifiedOverrides(date, warnings) else DayOverrides()

        fun run(): DayResolution {
            val weekday = date.weekday
            val activeBreak = breaks.firstOrNull { date in it.range }

            // Rotation and day key.
            val naturalCycleWeek = rotation.cycleWeek(date)
            val naturalDayKey = if (weekday in timetable.enabledDays) rotation.dayKey(date) else null
            var dayKey = if (options.appliesBreaks && activeBreak != null) null else naturalDayKey
            var cycleWeek = naturalCycleWeek
            val follow = overrides.followDay
            val followed = follow?.change as? OverrideChange.FollowDay
            if (follow != null && followed != null) {
                dayKey = followed.day
                val scheme = timetable.rotation
                if (followed.cycleWeek != null && scheme is RotationScheme.WeekCycle && followed.cycleWeek in 1..maxOf(1, scheme.cycle.length)) {
                    cycleWeek = followed.cycleWeek
                }
                if ((followed.day is DayKey.CycleDay) != (scheme is RotationScheme.DayCycle)) {
                    warnings += ResolutionWarning(ResolutionWarning.Kind.followDayKindMismatch, date, overrideID = follow.id)
                }
            }

            // Bell schedules.
            val defaultIndex = (timetable.timeStructure as? TimeStructure.BellSchedule)?.let { schedulesByID[it.defaultID] }
            val naturalScheduleID = timetable.timeStructure.bellScheduleID(weekday)
            val naturalIndex = naturalScheduleID?.let { schedulesByID[it] }
            var effectiveIndex = naturalIndex
            var bellOverrideID: EntityID<ScheduleOverride>? = null
            overrides.bellSchedule?.let { use ->
                val scheduleID = (use.change as OverrideChange.UseBellSchedule).bellScheduleID
                val index = schedulesByID[scheduleID]
                if (index != null) {
                    effectiveIndex = index
                    bellOverrideID = use.id
                } else {
                    warnings += ResolutionWarning(
                        ResolutionWarning.Kind.missingBellSchedule, date, overrideID = use.id, bellScheduleID = scheduleID,
                    )
                }
            }
            if (naturalScheduleID != null && naturalIndex == null && bellOverrideID == null && (dayKey != null || overrides.adds.isNotEmpty())) {
                warnings += ResolutionWarning(ResolutionWarning.Kind.missingBellSchedule, date, bellScheduleID = naturalScheduleID)
            }
            val followedIndex = (followed?.day as? DayKey.Weekday)
                ?.let { timetable.timeStructure.bellScheduleID(it.weekday) }?.let { schedulesByID[it] }
            val placer = Placer(effectiveIndex, bellOverrideID, listOfNotNull(defaultIndex, naturalIndex, followedIndex).distinctBy { it.id })

            // Regular lessons.
            val occurring = HashSet<EntityID<Lesson>>()
            for (lesson in dayKey?.let { lessonsByDayKey[it] }.orEmpty()) {
                if (!occurs(lesson, cycleWeek)) continue
                // An unknown validity (newer app version) hides the lesson everywhere, also in template views.
                if (!lesson.validity.isKnown || (options.appliesValidity && !isValid(lesson.validity, date))) continue
                occurring += lesson.id
                addRegular(lesson, placer, naturalIndex)
            }

            // Lesson overrides whose target does not occur on this date.
            for ((lessonID, ops) in overrides.lessonOps.toSortedMap()) {
                if (lessonID in occurring) continue
                for (op in ops.sortedBy { it.id }) {
                    warnings += ResolutionWarning(
                        ResolutionWarning.Kind.overrideTargetNotScheduled, date, lessonID = lessonID, overrideID = op.id,
                    )
                }
            }

            for (override in overrides.adds) addOneOff(override, (override.change as OverrideChange.AddLesson).lesson, placer)

            entries.sortWith(wallClockOrder)
            conflicts += ConflictDetector.overlaps(entries, date)
            conflicts.sortWith(conflictOrder)
            changes.sortBy { it.occurrenceID }

            val schedule = DaySchedule(
                date, timetable.id, dayKey, cycleWeek, rotation.label(dayKey, cycleWeek),
                isSchoolDay = dayKey != null && overrides.cancelDays.isEmpty(), activeBreakID = activeBreak?.id,
                cancellingOverrideID = overrides.cancelDays.lastOrNull()?.id, bellScheduleID = effectiveIndex?.id,
                termID = ownTerms.firstOrNull { date in it.range }?.id, entries = entries, conflicts = conflicts,
            )
            return DayResolution(schedule, naturalDayKey, naturalCycleWeek, follow?.id, bellOverrideID, changes, warnings)
        }

        private fun addRegular(lesson: Lesson, placer: Placer, naturalIndex: BellScheduleIndex?) {
            val occurrenceID = OccurrenceID.lesson(lesson.id, on = date)
            var patch = LessonPatch()
            var cancelledByLessonOverride = false
            val applied = ArrayList<EntityID<ScheduleOverride>>()
            for (op in overrides.lessonOps[lesson.id].orEmpty()) {
                val change = op.change
                if (change is OverrideChange.CancelLesson) cancelledByLessonOverride = true
                if (change is OverrideChange.ModifyLesson) {
                    cancelledByLessonOverride = false
                    patch = patch.merging(change.patch)
                }
                applied += op.id
            }
            val isCancelled = overrides.cancelDays.isNotEmpty() || cancelledByLessonOverride
            applied += overrides.cancelDays.map { it.id }
            overrides.followDay?.let { applied += it.id }
            val target = Target(occurrenceID, lesson.id, null, isCancelled)

            val baseSubject = subjectsByID[lesson.subjectID] ?: return missingSubject(target, lesson.subjectID)
            var subject = baseSubject
            val substituteID = patch.subjectID
            if (substituteID != null && substituteID != baseSubject.id) {
                subjectsByID[substituteID]?.let { subject = it } ?: missingSubject(target, substituteID)
            }

            val slot = patch.slot ?: lesson.slot
            val placement = placer.place(slot, target) ?: return
            if (slot is LessonSlot.Period) placer.bellOverrideID?.let { applied += it }

            val baseline = (SlotPlacement.place(lesson.slot, naturalIndex, placer.ordinalSources) as? Placement.Placed)?.slot
            val fields = EffectiveFields.of(lesson, subject, patch)
            val reasons = listOfNotNull(
                ModificationReason.timeChanged.takeIf {
                    baseline?.startTime != placement.startTime || baseline.endTime != placement.endTime
                },
                ModificationReason.subjectChanged.takeIf { subject.id != baseSubject.id },
            ) + EffectiveFields.of(lesson, baseSubject).differences(fields)
            if (reasons.isNotEmpty()) changes += OccurrenceChanges.of(occurrenceID, reasons)
            val status = when {
                isCancelled -> ResolvedLesson.Status.cancelled
                reasons.isEmpty() -> ResolvedLesson.Status.scheduled
                else -> ResolvedLesson.Status.modified
            }
            addEntry(occurrenceID, ResolvedLesson.Source.Lesson(lesson.id), subject, placement, fields, status, applied)
        }

        private fun addOneOff(override: ScheduleOverride, oneOff: OneOffLesson, placer: Placer) {
            val target = Target(OccurrenceID.oneOff(override.id), null, override.id, isCancelled = false)
            val subject = subjectsByID[oneOff.subjectID] ?: return missingSubject(target, oneOff.subjectID)
            val placement = placer.place(oneOff.slot, target) ?: return
            addEntry(
                target.occurrenceID, ResolvedLesson.Source.OneOff(override.id), subject, placement, EffectiveFields.of(oneOff, subject),
                ResolvedLesson.Status.added,
                listOfNotNull(override.id, placer.bellOverrideID.takeIf { oneOff.slot is LessonSlot.Period }),
            )
        }

        private fun addEntry(
            id: OccurrenceID, source: ResolvedLesson.Source, subject: Subject, placement: PlacedSlot, fields: EffectiveFields,
            status: ResolvedLesson.Status, applied: List<EntityID<ScheduleOverride>>,
        ) {
            entries += ResolvedLesson(
                id, source, timetable.id, date, SubjectSummary(subject), placement.startTime, placement.endTime,
                clock.instant(placement.startTime), clock.instant(placement.endTime), placement.periodID, placement.periodLabel,
                placement.periodNumber, placement.periodSpan, fields.room, fields.building, fields.teacher, fields.lessonType, fields.notes,
                fields.bringList, status, applied.distinct().sorted(),
            )
        }

        private fun missingSubject(target: Target, subjectID: EntityID<Subject>) {
            warnings += target.warning(ResolutionWarning.Kind.missingSubject).copy(subjectID = subjectID)
            conflict(Conflict.Kind.missingSubject, target)
        }

        private fun conflict(kind: Conflict.Kind, target: Target) {
            if (!target.isCancelled) conflicts += Conflict.of(kind, date, listOf(target.occurrenceID))
        }

        /** The occurrence that a warning or conflict is about. */
        private inner class Target(
            val occurrenceID: OccurrenceID, val lessonID: EntityID<Lesson>?, val overrideID: EntityID<ScheduleOverride>?,
            val isCancelled: Boolean,
        ) {
            fun warning(kind: ResolutionWarning.Kind, periodID: EntityID<Period>? = null) =
                ResolutionWarning(kind, date, occurrenceID, lessonID, overrideID, periodID = periodID)
        }

        private inner class Placer(
            val index: BellScheduleIndex?, val bellOverrideID: EntityID<ScheduleOverride>?, val ordinalSources: List<BellScheduleIndex>,
        ) {
            /** The placed slot; null when it cannot be placed. Reports failures and adjustments. */
            fun place(slot: LessonSlot, target: Target): PlacedSlot? {
                val periodID = (slot as? LessonSlot.Period)?.periodID
                when (val placement = SlotPlacement.place(slot, index, ordinalSources)) {
                    is Placement.Failed -> {
                        val isTime = placement.failure == SlotFailure.invalidTimeRange
                        warnings += target.warning(
                            if (isTime) ResolutionWarning.Kind.invalidTimeRange else ResolutionWarning.Kind.periodNotInSchedule, periodID,
                        )
                        conflict(if (isTime) Conflict.Kind.invalidTimeRange else Conflict.Kind.periodNotInSchedule, target)
                        return null
                    }
                    is Placement.Placed -> {
                        if (placement.slot.mappedByOrdinal) {
                            warnings += target.warning(ResolutionWarning.Kind.periodMappedByOrdinal, periodID)
                        }
                        if (placement.slot.truncatedFromSpan != null) {
                            warnings += target.warning(ResolutionWarning.Kind.spanExceedsSchedule, periodID)
                            conflict(Conflict.Kind.spanExceedsSchedule, target)
                        }
                        return placement.slot
                    }
                }
            }
        }
    }

    // Helpers

    /** The overrides of one date by effect; of several "follow day" or "use schedule" the last one wins. */
    internal class DayOverrides {
        var followDay: ScheduleOverride? = null
        var bellSchedule: ScheduleOverride? = null
        val cancelDays = ArrayList<ScheduleOverride>()
        val lessonOps = HashMap<EntityID<Lesson>, MutableList<ScheduleOverride>>()
        val adds = ArrayList<ScheduleOverride>()
    }

    internal fun classifiedOverrides(date: LocalDate, warnings: MutableList<ResolutionWarning>): DayOverrides {
        val result = DayOverrides()
        val supersededFollow = ArrayList<ScheduleOverride>()
        val supersededBell = ArrayList<ScheduleOverride>()
        for (override in overridesByDate[date].orEmpty()) { // already in precedence order
            when (val change = override.change) {
                is OverrideChange.FollowDay -> { result.followDay?.let { supersededFollow += it }; result.followDay = override }
                is OverrideChange.UseBellSchedule -> { result.bellSchedule?.let { supersededBell += it }; result.bellSchedule = override }
                is OverrideChange.CancelDay -> result.cancelDays += override
                is OverrideChange.CancelLesson -> result.lessonOps.getOrPut(change.lessonID) { ArrayList() } += override
                is OverrideChange.ModifyLesson -> result.lessonOps.getOrPut(change.lessonID) { ArrayList() } += override
                is OverrideChange.AddLesson -> result.adds += override
                is OverrideChange.Unknown ->
                    warnings += ResolutionWarning(ResolutionWarning.Kind.unknownOverride, date, overrideID = override.id)
            }
        }
        fun superseded(losers: List<ScheduleOverride>, winner: ScheduleOverride?) = losers.mapTo(warnings) {
            ResolutionWarning(ResolutionWarning.Kind.supersededOverride, date, overrideID = it.id, supersededByID = winner?.id)
        }
        superseded(supersededFollow, result.followDay)
        superseded(supersededBell, result.bellSchedule)
        result.adds.sortBy { it.id }
        return result
    }

    fun occurs(lesson: Lesson, inCycleWeek: Int?): Boolean {
        val weeks = lesson.occurrence.cycleWeeks
        return weeks == null || timetable.rotation !is RotationScheme.WeekCycle || inCycleWeek == null || inCycleWeek in weeks
    }

    fun isValid(validity: LessonValidity, on: LocalDate): Boolean = when (validity) {
        LessonValidity.Always -> true
        is LessonValidity.Unknown -> false
        is LessonValidity.Range -> on in validity.range
        is LessonValidity.Terms -> validity.termIDs.any { termsByID[it]?.range?.contains(on) == true }
    }

    companion object {
        /** Null when the timetable is missing or deleted. */
        fun of(database: TabulaDatabase, timetableID: EntityID<Timetable>, context: CalendarContext): ScheduleResolver? {
            val timetable = database.timetables.firstOrNull { it.id == timetableID && !it.isDeleted } ?: return null
            return ScheduleResolver(
                timetable, database.subjects, database.bellSchedules, database.lessons, database.terms, database.breaks, database.overrides,
                context,
            )
        }

        /** One resolver per live timetable, in display order. */
        fun all(database: TabulaDatabase, context: CalendarContext): List<ScheduleResolver> =
            database.timetables.filter { !it.isDeleted }.sortedWith(compareBy(Timetable::sortIndex, Timetable::id))
                .mapNotNull { of(database, it.id, context) }

        /** Live entities by ID; the first of invalid duplicates wins. */
        private fun <E : SyncEntity, K> byID(items: List<E>, key: (E) -> K): Map<K, E> =
            HashMap<K, E>().apply { for (item in items) if (!item.isDeleted) putIfAbsent(key(item), item) }

        private fun seconds(from: Instant, to: Instant): Double = Duration.between(from, to).toMillis() / 1000.0

        internal val overridePrecedence: Comparator<ScheduleOverride> = compareBy({ it.meta.updatedAt }, { it.id })

        internal fun intersects(entry: ResolvedLesson, interval: DateInterval): Boolean {
            val lower = interval.start
            val upper = interval.end
            if (entry.start == entry.end) return lower <= entry.start && (entry.start < upper || lower == upper)
            if (lower == upper) return entry.start <= lower && lower < entry.end
            return entry.start < upper && entry.end > lower
        }

        val wallClockOrder: Comparator<ResolvedLesson> = compareBy({ it.startTime }, { it.endTime }, { it.id })
        val instantOrder: Comparator<ResolvedLesson> = compareBy({ it.start }, { it.end }, { it.id })
        internal val conflictOrder: Comparator<Conflict> =
            compareBy(Conflict::kind).thenComparing { a, b -> lexicographic(a.occurrenceIDs, b.occurrenceIDs) }
    }
}

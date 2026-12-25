package sk.simondev.tabula.core.schedule

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*

data class GridLayout(
    val weekStart: LocalDate? = null,
    val cycleWeek: Int? = null,
    val cycleLabel: String? = null,
    val referenceBellScheduleID: EntityID<BellSchedule>? = null,
    val rows: List<Row>,
    val columns: List<Column>,
    val cells: List<Cell>,
    val emptySlots: List<Slot>,
    val unplaced: List<ResolvedLesson>,
) {
    data class Row(
        val index: Int,
        val kind: PeriodKind,
        val periodID: EntityID<Period>? = null,
        val label: String? = null,
        val lessonNumber: Int? = null,
        val start: LocalTime,
        val end: LocalTime,
    ) {
        val isLessonRow: Boolean get() = kind == PeriodKind.lesson
    }

    data class Column(
        val index: Int,
        val date: LocalDate,
        val dayKey: DayKey?,
        val cycleWeek: Int?,
        val cycleLabel: String?,
        val isSchoolDay: Boolean,
        val activeBreakID: EntityID<CalendarBreak>?,
        val cancellingOverrideID: EntityID<ScheduleOverride>?,
        val bellScheduleID: EntityID<BellSchedule>?,
    ) {
        val weekday: Weekday get() = date.weekday
    }

    data class Cell(val column: Int, val row: Int, val rowSpan: Int, val entry: ResolvedLesson, val isInConflict: Boolean)

    data class Slot(val column: Int, val row: Int)

    data class Lane(val lane: Int, val count: Int)

    val cellLanes: Map<OccurrenceID, Lane>
        get() = cells.groupBy { it.column }.values.flatMap { column ->
            column.zip(TimeBlockLayout.overlapLanes(column.map { it.row to it.row + it.rowSpan })) { cell, lane -> cell.entry.id to lane }
        }.toMap()

    companion object {
        fun week(
            containing: LocalDate, resolver: ScheduleResolver, options: ResolutionOptions = ResolutionOptions.actual,
            weekdays: Set<Weekday>? = null, includeBreakRows: Boolean = true,
        ): GridLayout {
            val start = resolver.context.startOfWeek(containing)
            val shown = weekdays ?: resolver.timetable.enabledDays
            val days = resolver.context.week(containing).filter { it.weekday in shown }.map { resolver.day(it, options) }
            // The week's label is the cycle week of its middle day: when the display week start differs from the
            // timetable's `rotationWeekStart`, an edge column may belong to a neighbouring cycle week (each column
            // carries its own `cycleWeek`).
            val cycleWeek = resolver.rotation.cycleWeek(start.adding(days = 3))
            return make(days, resolver, includeBreakRows)
                .copy(weekStart = start, cycleWeek = cycleWeek, cycleLabel = cycleWeek?.let(resolver.rotation::labelForCycleWeek))
        }

        /** One column per day of a day cycle, starting with its day 1; null for other rotations. */
        fun dayCycle(
            startingOnOrAfter: LocalDate, resolver: ScheduleResolver, options: ResolutionOptions = ResolutionOptions.regular,
            includeBreakRows: Boolean = true,
        ): GridLayout? {
            val cycle = (resolver.timetable.rotation as? RotationScheme.DayCycle)?.cycle ?: return null
            if (cycle.length < 1) return null
            val first = resolver.rotation.firstDate(withCycleDay = 1, onOrAfter = startingOnOrAfter) ?: return null
            val dates = (0 until 800).asSequence().map(first::adding).filter { resolver.rotation.cycleDay(it) != null }.take(cycle.length)
            return make(dates.map { resolver.day(it, options) }.toList(), resolver, includeBreakRows)
        }

        /** The week to show first: the next one once this week's school days are over. */
        fun displayWeekStart(today: LocalDate, resolver: ScheduleResolver): LocalDate {
            val lastEnabled = resolver.context.week(today).lastOrNull { it.weekday in resolver.timetable.enabledDays }
            val start = resolver.context.startOfWeek(today)
            return if (lastEnabled != null && today > lastEnabled) start.adding(days = 7) else start
        }

        fun make(days: List<DaySchedule>, resolver: ScheduleResolver, includeBreakRows: Boolean = true): GridLayout {
            val reference = (resolver.timetable.timeStructure as? TimeStructure.BellSchedule)?.let { resolver.schedulesByID[it.defaultID] }
            val columns = days.mapIndexed { index, day ->
                Column(
                    index, day.date, day.dayKey, day.cycleWeek, day.cycleLabel, day.isSchoolDay, day.activeBreakID, day.cancellingOverrideID,
                    day.bellScheduleID,
                )
            }

            val rows = ArrayList<Row>()
            val rowByPosition = HashMap<Int, Int>()
            if (reference != null) {
                reference.periods.forEachIndexed { position, period ->
                    if (!includeBreakRows && period.kind != PeriodKind.lesson) return@forEachIndexed
                    rowByPosition[position] = rows.size
                    rows += Row(rows.size, period.kind, period.id, period.label, reference.lessonNumber(position), period.start, period.end)
                }
            } else {
                days.flatMap { day -> day.entries.map { it.startTime to it.endTime } }.distinct()
                    .sortedWith(compareBy({ it.first }, { it.second }))
                    .mapIndexedTo(rows) { index, (start, end) -> Row(index, PeriodKind.lesson, lessonNumber = index + 1, start = start, end = end) }
            }

            val cells = ArrayList<Cell>()
            val unplaced = ArrayList<ResolvedLesson>()
            days.forEachIndexed { column, day ->
                val conflicted = day.conflicts.flatMap { it.occurrenceIDs }.toSet()
                val dayIndex = day.bellScheduleID?.let { resolver.schedulesByID[it] }
                for (entry in day.entries) {
                    val span = if (reference != null) {
                        rowSpan(entry, reference, dayIndex, rowByPosition)
                    } else {
                        rows.first { it.start == entry.startTime && it.end == entry.endTime }.index.let { it..it }
                    }
                    if (span == null) unplaced += entry
                    else cells += Cell(column, span.first, span.last - span.first + 1, entry, entry.id in conflicted)
                }
            }
            cells.sortWith(
                compareBy(Cell::column, Cell::row, Cell::rowSpan).thenComparing { a, b -> ScheduleResolver.wallClockOrder.compare(a.entry, b.entry) },
            )

            val emptySlots = columns.filter { it.isSchoolDay }.flatMap { column ->
                val covered = cells.filter { it.column == column.index }.flatMap { it.row until it.row + it.rowSpan }.toSet()
                rows.filter { it.isLessonRow && it.index !in covered }.map { Slot(column.index, it.index) }
            }
            return GridLayout(
                referenceBellScheduleID = reference?.id, rows = rows, columns = columns, cells = cells, emptySlots = emptySlots,
                unplaced = unplaced,
            )
        }

        // Placement helpers

        private fun rowSpan(
            entry: ResolvedLesson, reference: BellScheduleIndex, dayIndex: BellScheduleIndex?, rowByPosition: Map<Int, Int>,
        ): IntRange? {
            val periodID = entry.periodID
            val positions = if (periodID != null) {
                val first = referencePosition(periodID, reference, dayIndex) ?: return null
                val following = reference.lessonPositions.filter { it > first }.take(maxOf(1, entry.periodSpan ?: 1) - 1)
                first..(following.lastOrNull() ?: first)
            } else {
                // Time-slotted: lesson periods of the day's schedule (else the reference) that overlap the occurrence.
                val source = dayIndex ?: reference
                val mapped = source.lessonPositions.map { source.periods[it] }
                    .filter { it.start < entry.endTime && entry.startTime < it.end }
                    .mapNotNull { referencePosition(it.id, reference, source) }
                if (mapped.isEmpty()) return null
                mapped.min()..mapped.max()
            }
            // With break rows hidden, a break position maps to the nearest lesson row inside the span.
            val shown = positions.mapNotNull { rowByPosition[it] }
            return if (shown.isEmpty()) null else shown.first()..shown.last()
        }

        private fun referencePosition(periodID: EntityID<Period>, reference: BellScheduleIndex, dayIndex: BellScheduleIndex?): Int? {
            reference.positionByID[periodID]?.let { return it }
            val (kind, ordinal) = dayIndex?.ordinal(periodID) ?: return null
            return reference.position(ordinal, kind)
        }
    }
}

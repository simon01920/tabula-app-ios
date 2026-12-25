package sk.simondev.tabula.core.schedule

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*

data class TimeBlockLayout(
    val startMinute: Int,
    val endMinute: Int,
    val columns: List<Column>,
    val blocks: List<Block>,
    val hourMarks: List<HourMark>,
    val outOfBounds: List<ResolvedLesson>,
) {
    sealed interface Bounds {
        data class Automatic(val snapMinutes: Int, val fallbackStart: LocalTime, val fallbackEnd: LocalTime) : Bounds
        data class Fixed(val start: LocalTime, val end: LocalTime) : Bounds

        companion object {
            val standard = Automatic(snapMinutes = 60, fallbackStart = LocalTime.of(8, 0)!!, fallbackEnd = LocalTime.of(16, 0)!!)
        }
    }

    data class Column(
        val index: Int,
        val date: LocalDate,
        val dayKey: DayKey?,
        val cycleLabel: String?,
        val isSchoolDay: Boolean,
        val activeBreakID: EntityID<CalendarBreak>?,
    )

    data class Block(
        val column: Int,
        val entry: ResolvedLesson,
        /** 0…1 of the shown time range, like [height]. */
        val top: Double,
        val height: Double,
        val lane: Int,
        val laneCount: Int,
        val isClippedAtStart: Boolean,
        val isClippedAtEnd: Boolean,
        val isInConflict: Boolean,
    )

    data class HourMark(val minuteOfDay: Int, val position: Double)

    fun position(ofMinute: Int): Double = (ofMinute - startMinute).toDouble() / (endMinute - startMinute)
    fun position(of: LocalTime): Double = position(of.minuteOfDay)

    companion object {
        fun week(
            containing: LocalDate, resolver: ScheduleResolver, options: ResolutionOptions = ResolutionOptions.actual,
            weekdays: Set<Weekday>? = null, bounds: Bounds = Bounds.standard, includeCancelled: Boolean = true,
        ): TimeBlockLayout {
            val shown = weekdays ?: resolver.timetable.enabledDays
            val days = resolver.context.week(containing).filter { it.weekday in shown }.map { resolver.day(it, options) }
            return make(days, bounds, includeCancelled)
        }

        fun make(days: List<DaySchedule>, bounds: Bounds = Bounds.standard, includeCancelled: Boolean = true): TimeBlockLayout {
            val shownByDay = days.map { day -> day.entries.filter { includeCancelled || it.status != ResolvedLesson.Status.cancelled } }
            val all = shownByDay.flatten()
            var lower: Int
            var upper: Int
            when (bounds) {
                is Bounds.Automatic -> {
                    lower = (all.minOfOrNull { it.startTime } ?: bounds.fallbackStart).minuteOfDay
                    upper = (all.maxOfOrNull { it.endTime } ?: bounds.fallbackEnd).minuteOfDay
                    val snap = bounds.snapMinutes
                    if (snap > 0) {
                        lower = lower / snap * snap
                        upper = minOf(LocalTime.minutesPerDay, (upper + snap - 1) / snap * snap)
                    }
                }
                is Bounds.Fixed -> {
                    lower = bounds.start.minuteOfDay
                    upper = bounds.end.minuteOfDay
                }
            }
            if (upper <= lower) upper = minOf(LocalTime.minutesPerDay, lower + 60)
            if (upper <= lower) lower = upper - 60 // lower was 23:xx
            val span = (upper - lower).toDouble()

            val blocks = ArrayList<Block>()
            val outOfBounds = ArrayList<ResolvedLesson>()
            shownByDay.forEachIndexed { column, entries ->
                val conflicted = days[column].conflicts.flatMap { it.occurrenceIDs }.toSet()
                val (inside, outside) = entries.partition { it.startTime.minuteOfDay < upper && it.endTime.minuteOfDay > lower }
                outOfBounds += outside
                for ((entry, lane) in lanes(inside.sortedWith(ScheduleResolver.wallClockOrder))) {
                    val start = maxOf(entry.startTime.minuteOfDay, lower)
                    val end = minOf(entry.endTime.minuteOfDay, upper)
                    blocks += Block(
                        column, entry, (start - lower) / span, (end - start) / span, lane.lane, lane.count,
                        isClippedAtStart = entry.startTime.minuteOfDay < lower, isClippedAtEnd = entry.endTime.minuteOfDay > upper,
                        isInConflict = entry.id in conflicted,
                    )
                }
            }
            return TimeBlockLayout(
                lower, upper,
                days.mapIndexed { index, day -> Column(index, day.date, day.dayKey, day.cycleLabel, day.isSchoolDay, day.activeBreakID) },
                blocks, ((lower + 59) / 60 * 60..upper step 60).map { HourMark(it, (it - lower) / span) }, outOfBounds,
            )
        }

        /** Side-by-side lanes of [entries], which are in wall-clock order. */
        fun lanes(entries: List<ResolvedLesson>): List<Pair<ResolvedLesson, GridLayout.Lane>> =
            entries.zip(overlapLanes(entries.map { it.startTime.minuteOfDay to it.endTime.minuteOfDay }))

        /** The first free lane for each (start, end), and how many lanes its overlapping group needs. Input ordered by start. */
        fun overlapLanes(intervals: List<Pair<Int, Int>>): List<GridLayout.Lane> {
            val result = ArrayList<GridLayout.Lane>()
            val group = ArrayList<Int>()
            val laneEnds = ArrayList<Int>()
            var groupEnd = Int.MIN_VALUE
            fun flush() {
                group.mapTo(result) { GridLayout.Lane(it, maxOf(1, laneEnds.size)) }
                group.clear()
                laneEnds.clear()
            }
            for ((start, end) in intervals) {
                if (group.isNotEmpty() && start >= groupEnd) flush()
                val free = laneEnds.indexOfFirst { it <= start }
                if (free >= 0) laneEnds[free] = end else laneEnds += end
                group += if (free >= 0) free else laneEnds.lastIndex
                groupEnd = if (group.size == 1) end else maxOf(groupEnd, end)
            }
            flush()
            return result
        }
    }
}

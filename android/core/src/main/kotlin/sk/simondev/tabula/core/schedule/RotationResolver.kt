package sk.simondev.tabula.core.schedule

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.DayCycle
import sk.simondev.tabula.core.model.DayKey
import sk.simondev.tabula.core.model.RotationScheme
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.model.WeekCycle
import sk.simondev.tabula.core.model.WeekCycleAnchor

class RotationResolver(val scheme: RotationScheme, val firstWeekday: Weekday, breaks: List<LocalDateRange> = emptyList()) {
    /** The breaks that pause the day cycle, ascending and disjoint; empty for other schemes. */
    val pausingRanges: List<LocalDateRange> =
        if ((scheme as? RotationScheme.DayCycle)?.cycle?.skipsBreaks == true) merged(breaks) else emptyList()

    constructor(timetable: Timetable, breaks: List<LocalDateRange> = emptyList()) :
        this(timetable.rotation, timetable.rotationWeekStart, breaks)

    private val weekCycle: WeekCycle? get() = (scheme as? RotationScheme.WeekCycle)?.cycle
    private val dayCycle: DayCycle? get() = (scheme as? RotationScheme.DayCycle)?.cycle

    // Week cycles

    fun cycleWeek(on: LocalDate): Int? {
        val cycle = weekCycle ?: return null
        val length = maxOf(1, cycle.length)
        return when (val anchor = cycle.anchor) {
            is WeekCycleAnchor.IsoWeekParity ->
                WeekParity.cycleWeek(WeekParity.representativeISOWeek(on, firstWeekday), anchor.policy, anchor.offset, length)
            is WeekCycleAnchor.ReferenceWeek -> {
                val weeks = startOfWeek(anchor.date).days(startOfWeek(on)) / 7
                // Persisted values are reduced first, so hostile ones (`Int.MIN_VALUE`) cannot overflow the sum.
                Math.floorMod(Math.floorMod(anchor.cycleWeek, length) - 1 + weeks, length) + 1
            }
        }
    }

    fun startOfWeek(containing: LocalDate): LocalDate =
        containing.adding(days = -Math.floorMod(containing.weekday.rawValue - firstWeekday.rawValue, 7))

    fun startOfWeek(withCycleWeek: Int, onOrAfter: LocalDate): LocalDate? {
        val length = maxOf(1, (weekCycle ?: return null).length)
        if (withCycleWeek !in 1..length) return null
        val first = startOfWeek(onOrAfter)
        // Every cycle week appears within length + 1 consecutive weeks, even across a strict W53 → W01 repeat.
        // Bounded for hostile lengths (validation reports lengths outside 2…6).
        return (0..2 * minOf(length, 1_000) + 2).asSequence().map { first.adding(days = 7 * it) }.firstOrNull { cycleWeek(it) == withCycleWeek }
    }

    fun labelForCycleWeek(cycleWeek: Int): String? = weekCycle?.labels?.getOrNull(cycleWeek - 1)

    // Day cycles

    fun advancesCycle(on: LocalDate): Boolean {
        val cycle = dayCycle ?: return false
        return cycle.length >= 1 && on.weekday in cycle.schoolDays && !isPaused(on)
    }

    fun cycleDay(on: LocalDate): Int? {
        val cycle = dayCycle ?: return null
        if (!advancesCycle(on)) return null
        val steps = if (on >= cycle.anchorDate) countedDays(cycle.anchorDate, on) - 1
        else -countedDays(on, cycle.anchorDate.adding(days = -1))
        // `anchorIndex` is persisted data: reduce it first so that a hostile value cannot overflow the sum.
        return Math.floorMod(Math.floorMod(cycle.anchorIndex, cycle.length) - 1 + steps, cycle.length) + 1
    }

    fun labelForCycleDay(cycleDay: Int): String? = dayCycle?.labels?.getOrNull(cycleDay - 1)

    /** School days in the inclusive range that advance the cycle. */
    fun countedDays(from: LocalDate, through: LocalDate): Int {
        val cycle = dayCycle ?: return 0
        if (from > through) return 0
        var count = weekdayCount(from, through, cycle.schoolDays)
        for (range in pausingRanges) {
            if (range.start > through) break // ascending: nothing later can intersect
            val lower = maxOf(range.start, from)
            val upper = minOf(range.end, through)
            if (lower <= upper) count -= weekdayCount(lower, upper, cycle.schoolDays)
        }
        return count
    }

    fun firstDate(withCycleDay: Int, onOrAfter: LocalDate, searchDays: Int = 400): LocalDate? {
        if (dayCycle == null) return null
        return (0 until searchDays).asSequence().map(onOrAfter::adding).firstOrNull { cycleDay(it) == withCycleDay }
    }

    fun dayKey(on: LocalDate): DayKey? = when (scheme) {
        RotationScheme.None, is RotationScheme.WeekCycle -> DayKey.Weekday(on.weekday)
        is RotationScheme.DayCycle -> cycleDay(on)?.let(DayKey::CycleDay)
    }

    fun label(dayKey: DayKey?, cycleWeek: Int?): String? = when (scheme) {
        RotationScheme.None -> null
        is RotationScheme.WeekCycle -> cycleWeek?.let(::labelForCycleWeek)
        is RotationScheme.DayCycle -> (dayKey as? DayKey.CycleDay)?.let { labelForCycleDay(it.index) }
    }

    private fun isPaused(date: LocalDate): Boolean = pausingRanges.binarySearch { range ->
        if (date < range.start) 1 else if (date > range.end) -1 else 0
    } >= 0

    companion object {
        internal fun weekdayCount(from: LocalDate, through: LocalDate, days: Set<Weekday>): Int {
            val total = from.days(through) + 1
            if (total <= 0) return 0
            // The remainder starts on the same weekday as `from`.
            return total / 7 * days.size + (0 until total % 7).count { from.weekday.adding(it) in days }
        }

        /** Ascending, without empty, overlapping or touching ranges. */
        internal fun merged(ranges: List<LocalDateRange>): List<LocalDateRange> {
            val result = ArrayList<LocalDateRange>()
            for (range in ranges.filter { !it.isEmpty }.sortedWith(compareBy(LocalDateRange::start, LocalDateRange::end))) {
                val last = result.lastOrNull()
                if (last != null && range.start.daysSinceEpoch <= last.end.daysSinceEpoch + 1) {
                    result[result.lastIndex] = last.copy(end = maxOf(last.end, range.end))
                } else {
                    result += range
                }
            }
            return result
        }
    }
}

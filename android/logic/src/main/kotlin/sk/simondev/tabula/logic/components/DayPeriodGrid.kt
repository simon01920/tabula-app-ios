package sk.simondev.tabula.logic.components

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.ResolvedLesson
import sk.simondev.tabula.core.schedule.GridLayout

// The Grid as days × periods (`GridLayoutStyle.daysAsRows`, the Slovak aSc layout). The periods × days layout (`GridLayout` as is,
// `GridMode.choose` with a column count) stays the second option.

/** Width and height maths of the days × periods grid, in dp. */
object DayPeriodMetrics {
    /** Narrowest period column at the default text size: above the tap target, and 7 periods share a 375 dp phone without scrolling. */
    const val minimumPeriodColumnWidth = 46.0
    /** Below this many visible period columns the grid is not worth scrolling: the list is used. */
    const val minimumVisiblePeriodColumns = 3

    /** The list at accessibility text sizes or when too few period columns fit next to the day column (more periods scroll). */
    fun choose(
        isAccessibilitySize: Boolean, availableWidth: Double, dayColumnWidth: Double, minimumWidth: Double = minimumPeriodColumnWidth,
    ): GridMode =
        if (!isAccessibilitySize && (availableWidth - dayColumnWidth) / minimumWidth >= minimumVisiblePeriodColumns) GridMode.grid else GridMode.list

    data class PeriodColumns(val width: Double, val scrolls: Boolean)

    /**
     * Width of each of [count] period columns: they share the width when each gets at least [minimumWidth] (always when [fitAll], e.g. the
     * export page); otherwise they keep [minimumWidth] and scroll horizontally.
     */
    fun periodColumnWidth(
        count: Int, availableWidth: Double, dayColumnWidth: Double, minimumWidth: Double = minimumPeriodColumnWidth, fitAll: Boolean = false,
    ): PeriodColumns {
        val share = (availableWidth - dayColumnWidth) / maxOf(1, count)
        return if (fitAll || share >= minimumWidth) PeriodColumns(maxOf(1.0, share), false) else PeriodColumns(minimumWidth, true)
    }

    /**
     * Height of each of [count] day rows: they share [available], at least [minimum] (the grid then scrolls vertically) and at most
     * [maximum] (a short week should not get half-screen cells).
     */
    fun dayRowHeight(count: Int, available: Double, minimum: Double, maximum: Double): Double =
        if (count <= 0) minimum else minOf(maxOf(minimum, available / count), maxOf(minimum, maximum))
}

/**
 * Rows are the layout's columns (dates), columns are its lesson rows (periods). Break rows are dropped: the header's start times show the
 * gaps, and a double period across a break simply spans two adjacent columns. Free-form timetables keep [GridLayout]'s rows: one column per
 * distinct start–end pair of the week, in time order.
 */
data class DayPeriodGrid(
    /** Period columns, leading to trailing: the layout's lesson rows. */
    val periods: List<GridLayout.Row>,
    /** Day rows, top to bottom. */
    val days: List<GridLayout.Column>,
    /** Lessons, in the layout's order (day, then period). */
    val cells: List<Cell>,
    /** Free periods, by day then period. */
    val free: List<Free>,
    /** Lessons that match no period column (outside the bell schedule, or only on a break), by date and time. */
    val unplaced: List<ResolvedLesson>,
) {
    /** A lesson placed in day row [day] from period column [period] over [span] columns. */
    data class Cell(val day: Int, val period: Int, val span: Int, val cell: GridLayout.Cell)

    /** A free period of a school day (tap → quick add). [row]: the [GridLayout] row index. */
    data class Free(val day: Int, val period: Int, val row: Int)

    /** True when period column [period] is running at [minuteOfDay] and [today] is one of the shown days. */
    fun isCurrent(period: Int, today: LocalDate, minuteOfDay: Int): Boolean {
        val row = periods.getOrNull(period) ?: return false
        return days.any { it.date == today } && minuteOfDay in row.start.minuteOfDay until row.end.minuteOfDay
    }

    companion object {
        fun of(layout: GridLayout): DayPeriodGrid {
            val periods = layout.rows.filter { it.isLessonRow }
            val periodOfRow = periods.withIndex().associate { (period, row) -> row.index to period }
            val unplaced = layout.unplaced.toMutableList()
            val cells = layout.cells.mapNotNull { cell ->
                val covered = (cell.row until cell.row + cell.rowSpan).mapNotNull(periodOfRow::get)
                if (covered.isEmpty()) {
                    unplaced += cell.entry
                    null
                } else {
                    Cell(cell.column, covered.first(), covered.last() - covered.first() + 1, cell)
                }
            }
            val free = layout.emptySlots.mapNotNull { slot ->
                val period = periodOfRow[slot.row] ?: return@mapNotNull null
                val row = layout.rows[slot.row]
                // Free-form columns overlap (8:00–9:30 and 9:00–10:30): a slot whose start time a lesson of that day is running at is not
                // free (Monday 9:00 during an 8:00–9:30 lecture).
                val isBusy = row.periodID == null && layout.cells.any {
                    it.column == slot.column && it.entry.startTime <= row.start && row.start < it.entry.endTime
                }
                if (isBusy) null else Free(slot.column, period, slot.row)
            }
            return DayPeriodGrid(periods, layout.columns, cells, free, unplaced.sortedWith(compareBy({ it.date }, { it.startTime })))
        }
    }
}

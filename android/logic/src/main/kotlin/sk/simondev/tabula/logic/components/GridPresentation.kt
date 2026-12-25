package sk.simondev.tabula.logic.components

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.GridLayout
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.core.schedule.TimeBlockLayout
import sk.simondev.tabula.logic.editors.EditorText
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.formatting.TimetableFormatter

// Presentation decisions of the periods × days grid and the week time-block view. Lengths are in dp (points on iOS).

/** Grid or list. */
enum class GridMode {
    grid, list;

    companion object {
        /** Narrowest day column the grid is drawn with (one minimum tap target); below it the list is used. */
        const val minimumColumnWidth = 44.0

        /** The list at accessibility text sizes or when [columnCount] columns do not fit into [availableWidth] next to the period column. */
        fun choose(isAccessibilitySize: Boolean, columnCount: Int, availableWidth: Double, periodColumnWidth: Double): GridMode = when {
            isAccessibilitySize -> list
            columnCount <= 0 -> grid
            else -> if ((availableWidth - periodColumnWidth) / columnCount >= minimumColumnWidth) grid else list
        }
    }
}

/** One row of the list fallback for one day. */
sealed interface GridListItem {
    val id: String

    /** An occurrence starting in [row]. */
    data class Lesson(val cell: GridLayout.Cell, val row: GridLayout.Row) : GridListItem {
        override val id get() = "lesson:${cell.entry.id.rawValue}"
    }
    /** A free lesson period (tap → quick add). */
    data class Free(val column: Int, val row: GridLayout.Row) : GridListItem {
        override val id get() = "free:$column:${row.index}"
    }
    /** A break or lunch period. */
    data class BreakRow(val row: GridLayout.Row) : GridListItem {
        override val id get() = "break:${row.index}"
    }
}

/** One day of the list fallback. */
data class GridListSection(val column: GridLayout.Column, val items: List<GridListItem>)

/** Builds view data from a [GridLayout]. */
object GridPresentation {
    /**
     * The list fallback: per column, rows top to bottom; a spanning cell appears once (at its first row); break rows are kept only between
     * two items of the day, several in a row collapse into one (lunch wins).
     */
    fun listSections(layout: GridLayout): List<GridListSection> = layout.columns.map { column ->
        val cells = layout.cells.filter { it.column == column.index }
        val free = layout.emptySlots.filter { it.column == column.index }.mapTo(HashSet()) { it.row }
        val items = mutableListOf<GridListItem>()
        var pendingBreak: GridLayout.Row? = null
        for (row in layout.rows) {
            val starting = cells.filter { it.row == row.index }
            if (!row.isLessonRow && starting.isEmpty()) {
                if (items.isNotEmpty() && (pendingBreak == null || row.kind == PeriodKind.lunch)) pendingBreak = row
                continue
            }
            val rowItems = when {
                starting.isNotEmpty() -> starting.map { GridListItem.Lesson(it, row) }
                row.index in free -> listOf(GridListItem.Free(column.index, row))
                else -> continue
            }
            pendingBreak?.let { items += GridListItem.BreakRow(it) }
            pendingBreak = null
            items += rowItems
        }
        GridListSection(column, items)
    }

    /** Occurrences of [column] that match no grid row (free-form times outside the bell schedule). */
    fun unplaced(layout: GridLayout, column: GridLayout.Column): List<ResolvedLesson> = layout.unplaced.filter { it.date == column.date }

    /** The text of a grid cell: the short name when the subject has one, else the full name. */
    fun cellTitle(subject: SubjectSummary): String = EditorText.trimmedOrNil(subject.shortName) ?: subject.name

    /** The emoji of a subject, if it has one (symbols are drawn by the view). */
    fun emoji(subject: SubjectSummary): String? = EditorText.trimmedOrNil((subject.symbol as? SubjectSymbol.Emoji)?.value)

    /** The period column label of a row: the user label, else the lesson number; null for unlabelled breaks. */
    fun rowLabel(row: GridLayout.Row): String? = EditorText.trimmedOrNil(row.label) ?: row.lessonNumber?.toString()

    /** TalkBack sentence of a grid/list cell with its column context: "Tuesday, 13 October: Matematika, period 2, …". */
    fun cellAccessibilityLabel(
        cell: GridLayout.Cell, reasons: List<ModificationReason>, visibility: FieldVisibility, badges: LessonBadges? = null,
        renderer: LocalizedTextRenderer,
    ): String {
        val lesson = LessonAccessibilityLabel.make(cell.entry, visibility, reasons, badges, renderer)
        val text = renderer.format("timetable.a11y.cell", fullDate(cell.entry.date, renderer), lesson)
        return if (cell.isInConflict) renderer.joined(listOf(text, renderer.string("timetable.a11y.conflict"))) else text
    }

    /**
     * TalkBack sentence of a free slot: "Tuesday, 13 October, period 3, 9:50 to 10:35, free". Free-form slots (no real period number) read
     * "Tuesday, 13 October, 9:00 to 10:30, free".
     */
    fun freeSlotAccessibilityLabel(column: GridLayout.Column, row: GridLayout.Row, renderer: LocalizedTextRenderer): String {
        val number = row.lessonNumber
        val label = EditorText.trimmedOrNil(row.label)
        return renderer.joined(
            listOfNotNull(
                fullDate(column.date, renderer),
                when {
                    row.periodID != null && number != null -> renderer.format("a11y.lesson.period", number)
                    label != null -> renderer.format("a11y.lesson.periodLabel", label)
                    else -> null
                },
                renderer.format("a11y.lesson.time", renderer.formatter.time(row.start), renderer.formatter.time(row.end)),
                renderer.string("timetable.a11y.free"),
            ),
        )
    }

    /** The current-time line of a time-block layout. */
    data class NowMarkerPosition(val column: Int, /** Fraction of the layout's height. */ val position: Double)

    /** Null when today is not shown or the time is outside the visible range. */
    fun nowMarker(layout: TimeBlockLayout, today: LocalDate, minuteOfDay: Int): NowMarkerPosition? {
        val column = layout.columns.firstOrNull { it.date == today } ?: return null
        if (minuteOfDay !in layout.startMinute..layout.endMinute) return null
        return NowMarkerPosition(column.index, layout.position(ofMinute = minuteOfDay))
    }

    private fun fullDate(date: LocalDate, renderer: LocalizedTextRenderer) =
        renderer.formatter.date(date, TimetableFormatter.DateStyle.full)
}

/**
 * Minimum tap target. Proportional views (time blocks) keep their drawn size and only widen the hit area, so proportions are not
 * distorted.
 */
object TapTarget {
    const val minimum = 44.0

    /** [overhang]: how far the hit area extends beyond the drawn length on each side. */
    data class HitArea(val length: Double, val overhang: Double)

    fun hitArea(drawn: Double): HitArea = maxOf(drawn, minimum).let { HitArea(it, (it - drawn) / 2) }
}

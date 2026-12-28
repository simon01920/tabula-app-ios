package sk.simondev.tabula.timetable

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.model.FieldVisibility
import sk.simondev.tabula.core.model.PeriodKind
import sk.simondev.tabula.core.model.ResolvedLesson
import sk.simondev.tabula.core.schedule.GridLayout
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.*
import sk.simondev.tabula.logic.theme.LessonTileStyle
import sk.simondev.tabula.timetable.export.ExportAwareScroll
import sk.simondev.tabula.timetable.export.LocalIsExportRendering
import sk.simondev.tabula.timetable.shared.*

/** Periods as rows, days as columns; breaks are thin bands. */
@Composable
fun GridWeekView(content: GridContent) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val layout = content.layout
    val safe = LocalSafeArea.current
    val width = maxWidth - 16.dp - safe.start - safe.end
    val gutter = scaledMetric(46.dp, FontRole.Caption)
    if (GridMode.choose(AdaptiveLayout.isStacked, layout.columns.size, width.value.toDouble(), gutter.value.toDouble()) == GridMode.list) return@BoxWithConstraints GridListView(content)
    val column = maxOf(1.dp, (width - gutter) / maxOf(1, layout.columns.size))
    Column(Modifier.padding(start = 8.dp + safe.start, end = 8.dp + safe.end)) {
        WeekColumnHeaders(layout.columns.map { it.date }, content.strip, gutter, column)
        Divider()
        BoxWithConstraints(Modifier.weight(1f)) {
            val available = maxHeight - if (LocalIsExportRendering.current) 0.dp else safe.bottom
            val heights = rowHeights(content, available)
            val tops = heights.runningFold(0.dp) { y, h -> y + h }
            ExportAwareScroll {
                Box(Modifier.padding(vertical = 8.dp).size(width, tops.last()).semantics { isTraversalGroup = true }) {
                    Gutter(content, tops, heights, gutter, width)
                    Holidays(content, gutter, column, tops.last())
                    Cells(content, tops, heights, gutter, column)
                }
                UnplacedSection(content)
            }
        }
    }
}

/** Weekday headers over the columns of the week views. */
@Composable
internal fun WeekColumnHeaders(dates: List<sk.simondev.tabula.core.calendar.LocalDate>, strip: WeekStripModel, gutter: Dp, column: Dp) = Row(verticalAlignment = Alignment.CenterVertically) {
    Spacer(Modifier.width(gutter))
    dates.forEach { date -> Box(Modifier.width(column), Alignment.Center) { strip.days.firstOrNull { it.date == date }?.let { DayColumnHeader(it) } } }
}

/** Break rows have a fixed height, lesson rows share the rest: at least their minimum, at most twice that. */
@Composable
private fun rowHeights(content: GridContent, available: Dp): List<Dp> {
    val rows = content.layout.rows
    val minimum = scaledMetric(if (content.isCompact) 50.dp else 64.dp, FontRole.Caption)
    val pause = scaledMetric(12.dp, FontRole.Caption2); val lunch = scaledMetric(22.dp, FontRole.Caption2)
    fun fixed(row: GridLayout.Row) = if (row.kind == PeriodKind.lunch) lunch else pause
    val lessons = rows.count { it.isLessonRow }
    val breaks = rows.filter { !it.isLessonRow }.fold(0.dp) { sum, row -> sum + fixed(row) }
    val share = if (lessons > 0) (available - 16.dp - breaks) / lessons else minimum
    val lesson = share.coerceIn(minimum, minimum * 2)
    return rows.map { if (it.isLessonRow) lesson else fixed(it) }
}

/** Bands of the breaks and the period labels. The cells say both, so TalkBack skips them. */
@Composable
private fun Gutter(content: GridContent, tops: List<Dp>, heights: List<Dp>, gutter: Dp, width: Dp) = Box(Modifier.clearAndSetSemantics {}) {
    val layout = content.layout
    layout.rows.forEach { row ->
        if (!row.isLessonRow) Box(Modifier.offset(y = tops[row.index]).size(width, heights[row.index]).background(Color.secondary.copy(alpha = if (row.kind == PeriodKind.lunch) .084f else .048f)))
        Column(Modifier.offset(y = tops[row.index]).size(gutter, heights[row.index]), Arrangement.spacedBy(1.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            if (row.isLessonRow) {
                val current = layout.columns.any { it.date == content.today } && content.nowMinute in row.start.minuteOfDay until row.end.minuteOfDay
                GridPresentation.rowLabel(row)?.let { PeriodLabel(it, Font.callout.bold(), current) }
                TimeText(row.start, color = Color.primary)
                if (!content.isCompact) TimeText(row.end)
            } else if (row.kind == PeriodKind.lunch) Icon("fork.knife", font = Font.caption2, color = Color.secondary)
        }
    }
}

/** The day header reads "holiday". */
@Composable
private fun Holidays(content: GridContent, gutter: Dp, column: Dp, height: Dp) = content.layout.columns.filter { it.activeBreakID != null }.forEach { day ->
    Column(
        Modifier.offset(gutter + column * day.index + 2.dp).size(column - 4.dp, height).clearAndSetSemantics {}
            .background(Color.secondary.copy(alpha = .06f), ContinuousShape(10.dp)).padding(4.dp),
        Arrangement.spacedBy(8.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Icon("beach.umbrella", font = Font.title3, color = Color.secondary)
        breakName(day.activeBreakID)?.let { Text(it, font = Font.caption2.semibold(), color = Color.secondary, align = TextAlign.Center, maxLines = 4, minScale = .7f) }
    }
}

@Composable
private fun Cells(content: GridContent, tops: List<Dp>, heights: List<Dp>, gutter: Dp, column: Dp) {
    val model = appModel
    val layout = content.layout
    val work = LocalLessonWork.current
    // Column by column: Monday's periods first.
    fun order(day: Int, row: Int) = day * 1_000f + row
    val addHint = l10n("timetable.a11y.addHint"); val openHint = l10n("timetable.a11y.openHint"); val inProgress = l10n("today.a11y.inProgress")
    layout.emptySlots.forEach { slot ->
        QuietFreeSlot(
            GridPresentation.freeSlotAccessibilityLabel(layout.columns[slot.column], layout.rows[slot.row], model.renderer), addHint, order(slot.column, slot.row),
            Modifier.offset(gutter + column * slot.column + 2.dp, tops[slot.row] + 2.dp).size(column - 4.dp, heights[slot.row] - 4.dp),
        ) { content.add(slot.column, slot.row) }
    }
    val lanes = layout.cellLanes
    layout.cells.forEach { cell ->
        val lesson = cell.entry
        // Split class: each lane gets an equal share of the column's width.
        val lane = lanes[lesson.id] ?: GridLayout.Lane(0, 1)
        val width = column / lane.count
        val height = tops[minOf(cell.row + cell.rowSpan, heights.size)] - tops[cell.row]
        val current = content.isCurrent(lesson)
        val badges = work.badges(lesson.id)
        Box(
            Modifier.offset(gutter + column * cell.column + width * lane.lane + 2.dp, tops[cell.row] + 2.dp).size(width - 4.dp, height - 4.dp).plainButton(
                GridPresentation.cellAccessibilityLabel(cell, content.reasons(lesson), content.visibility, badges, model.renderer), openHint,
                if (current) inProgress else null, order(cell.column, cell.row) + lane.lane * .01f,
            ) { content.onOpen(lesson) },
        ) { GridCellView(cell, content.reasons(lesson), content.visibility, badges, current) }
    }
}

/** One lesson in the periods × days grid: emoji, short name, room, and the badge in the corner. */
@Composable
fun GridCellView(cell: GridLayout.Cell, reasons: List<ModificationReason>, visibility: FieldVisibility, badges: LessonBadges?, isCurrent: Boolean) {
    val lesson = cell.entry
    val cancelled = lesson.status == ResolvedLesson.Status.cancelled
    val badge = LessonCellBadge.make(lesson.status, reasons, badges)
    val room = VisibleLessonFields.of(lesson, visibility).room
    val dim = if (cancelled) .4f else 1f
    CellSurface(LessonTileStyle.of(lesson.subject.color), dim, isCurrent, cell.isInConflict) {
        val lines = @Composable { withEmoji: Boolean ->
            Column(verticalArrangement = Arrangement.spacedBy(1.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                CellTitle(lesson.subject, cancelled, withEmoji)
                if (room != null) Text(room, font = Font.caption2, maxLines = 1, minScale = .6f, strikethrough = cancelled)
            }
        }
        // The badge's row is kept free below the text, so it never covers the room.
        ViewThatFits(
            Orientation.Vertical, { lines(true) }, { lines(false) },
            modifier = Modifier.fillMaxSize().alpha(dim).padding(start = 2.dp, end = 2.dp, top = 3.dp, bottom = if (badge == null) 3.dp else scaledMetric(19.dp, FontRole.Caption2)),
        )
        if (badge != null) CellBadgeView(badge, Modifier.align(Alignment.BottomEnd))
    }
}

package sk.simondev.tabula.timetable

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.GridLayout
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.*
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.logic.theme.LessonTileStyle
import sk.simondev.tabula.timetable.export.ExportAwareScroll
import sk.simondev.tabula.timetable.export.LocalIsExportRendering
import sk.simondev.tabula.timetable.shared.*

/** What every week view shows and does. */
class GridContent(
    val layout: GridLayout, val strip: WeekStripModel, val timetable: Timetable, val reasons: Map<OccurrenceID, List<ModificationReason>>,
    val today: LocalDate, val nowMinute: Int, val onOpen: (ResolvedLesson) -> Unit, val onAdd: (QuickAddTarget) -> Unit,
) {
    val visibility: FieldVisibility get() = timetable.fieldVisibility
    val isCompact: Boolean get() = timetable.density.effective == Density.compact
    fun reasons(lesson: ResolvedLesson) = reasons[lesson.id].orEmpty()
    fun isCurrent(lesson: ResolvedLesson) = NowLinePresentation.isCurrent(lesson, today, nowMinute)
    fun add(column: Int, row: Int) { QuickAddTarget.make(layout, column, row, timetable)?.let(onAdd) }
}

/** Forces a grid layout (a screenshot route); null = the setting. */
val LocalGridLayoutOverride = compositionLocalOf<GridLayoutStyle?> { null }

/** The week as a grid: days as rows (the Slovak default) or periods as rows, by the setting. */
@Composable
fun TimetableGridView(content: GridContent) {
    if ((LocalGridLayoutOverride.current ?: appModel.settings.effectiveGridLayout) == GridLayoutStyle.periodsAsRows) GridWeekView(content)
    else DayPeriodGridView(content)
}

/** The name of a holiday, null when it has none. */
@Composable
internal fun breakName(id: EntityID<CalendarBreak>?): String? = appModel.database?.breaks?.firstOrNull { it.id == id }?.name?.trim()?.ifEmpty { null }

/** Lessons whose period no longer exists, listed below the grid. */
@Composable
internal fun UnplacedSection(content: GridContent) {
    if (content.layout.unplaced.isEmpty()) return
    val hint = l10n("timetable.a11y.openHint"); val inProgress = l10n("today.a11y.inProgress")
    Column(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.spacedBy(8.dp)) {
        Text(l10n("timetable.unplaced.header"), Modifier.semantics { heading() }, Font.footnote.semibold(), Color.secondary)
        content.layout.unplaced.forEach { lesson ->
            val reasons = content.reasons(lesson); val current = content.isCurrent(lesson)
            Box(Modifier.plainButton(lessonRowLabel(lesson, reasons, content.visibility), hint, if (current) inProgress else null) { content.onOpen(lesson) }) {
                LessonRowView(lesson, reasons, content.visibility, isCurrent = current)
            }
        }
    }
}

/** Days as rows, periods as columns. All periods share the width when they fit, else they scroll sideways. */
@Composable
fun DayPeriodGridView(content: GridContent) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val side = 8.dp
    val dayColumn = scaledMetric(40.dp, FontRole.Subheadline)
    val minimumPeriod = scaledMetric(DayPeriodMetrics.minimumPeriodColumnWidth.dp, FontRole.Caption)
    val safe = LocalSafeArea.current
    val width = maxWidth - side * 2 - safe.start - safe.end
    val mode = DayPeriodMetrics.choose(AdaptiveLayout.isStacked, width.value.toDouble(), dayColumn.value.toDouble(), minimumPeriod.value.toDouble())
    if (mode == GridMode.list) return@BoxWithConstraints GridListView(content)

    val grid = remember(content.layout) { DayPeriodGrid.of(content.layout) }
    val columns = DayPeriodMetrics.periodColumnWidth(grid.periods.size, width.value.toDouble(), dayColumn.value.toDouble(), minimumPeriod.value.toDouble(), LocalIsExportRendering.current)
    val header = scaledMetric(38.dp, FontRole.Callout)
    val compactRow = scaledMetric(50.dp, FontRole.Caption)
    val normalRow = if (content.isCompact) compactRow else scaledMetric(64.dp, FontRole.Caption)
    val available = maxHeight - (if (LocalIsExportRendering.current) 0.dp else safe.bottom) - header - 1.dp - 16.dp
    // Rows grow at most to 1.5 times their normal height: a 4-day week should not get half-screen cells.
    val row = DayPeriodMetrics.dayRowHeight(grid.days.size, available.value.toDouble(), compactRow.value.toDouble(), normalRow.value * 1.5).dp
    val period = columns.width.dp
    Column(Modifier.padding(start = side + safe.start, end = side + safe.end)) {
        if (!columns.scrolls) {
            Row { Spacer(Modifier.width(dayColumn)); PeriodHeader(content, grid, period, header) }
            HeaderRule(dayColumn + period * grid.periods.size)
        }
        ExportAwareScroll {
            Row(Modifier.padding(vertical = 8.dp)) {
                // Every cell and free period names its day, a holiday row reads the day's sentence.
                Column(Modifier.width(dayColumn).clearAndSetSemantics {}) {
                    if (columns.scrolls) Spacer(Modifier.height(header + 1.dp))
                    grid.days.forEach { day -> GridDayLabel(day.date, content.strip.days.firstOrNull { it.date == day.date }, Modifier.height(row)) }
                }
                if (columns.scrolls) Column(Modifier.horizontalScroll(rememberScrollState())) {
                    PeriodHeader(content, grid, period, header)
                    HeaderRule(period * grid.periods.size)
                    Table(content, grid, period, row)
                } else Table(content, grid, period, row)
            }
            UnplacedSection(content)
        }
    }
}

@Composable
private fun HeaderRule(width: Dp) = Box(Modifier.size(width, 1.dp).background(Color.secondary.copy(alpha = .18f)))

/** Number and start time of each period (free-form times: start and end). The cells say both, so TalkBack skips it. */
@Composable
private fun PeriodHeader(content: GridContent, grid: DayPeriodGrid, period: Dp, height: Dp) = Row(Modifier.clearAndSetSemantics {}) {
    val formatter = appModel.formatter
    grid.periods.forEachIndexed { index, row ->
        val current = grid.isCurrent(index, content.today, content.nowMinute)
        val label = if (row.periodID != null) GridPresentation.rowLabel(row) else null
        Column(Modifier.size(period, height), Arrangement.spacedBy(1.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            if (label != null) { PeriodLabel(label, Font.callout.bold(), current); TimeText(row.start, Modifier.padding(horizontal = 1.5.dp)) }
            else { PeriodLabel(formatter.time(row.start), Font.caption.bold(), current); TimeText(row.end, Modifier.padding(horizontal = 1.5.dp)) }
        }
    }
}

/** A period's label; the current one on the highlighter. */
@Composable
internal fun PeriodLabel(text: String, font: TextStyle, current: Boolean) = Text(
    text, if (current) Modifier.background(Color.highlighter, HighlighterStroke).padding(horizontal = 5.dp) else Modifier,
    font.monospacedDigit(), if (current) Color.onHighlighter else Color.primary, maxLines = 1, minScale = .6f,
)

@Composable
internal fun TimeText(time: LocalTime, modifier: Modifier = Modifier, color: Color = Color.secondary) =
    Text(appModel.formatter.time(time), modifier, font = Font.caption2.monospacedDigit(), color = color, maxLines = 1, minScale = .6f)

@Composable
private fun Table(content: GridContent, grid: DayPeriodGrid, period: Dp, row: Dp) = Box(
    Modifier.size(period * grid.periods.size, row * grid.days.size).semantics { isTraversalGroup = true },
) {
    val model = appModel
    val work = LocalLessonWork.current
    // Row by row, left to right.
    fun order(day: Int, column: Int) = day * 1_000f + column
    grid.days.filter { it.activeBreakID != null }.forEach { day ->
        val label = content.strip.days.firstOrNull { it.date == day.date }?.let { WeekStripModel.accessibilityLabel(it, model.renderer) }
            ?: model.formatter.date(day.date, TimetableFormatter.DateStyle.full)
        Row(
            Modifier.offset(2.dp, row * day.index + 2.dp).size(period * grid.periods.size - 4.dp, row - 4.dp)
                .clearAndSetSemantics { contentDescription = label; traversalIndex = order(day.index, -1) }
                .background(Color.secondary.copy(alpha = .06f), ContinuousShape(8.dp)).padding(horizontal = 10.dp),
            Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
        ) {
            Icon("beach.umbrella", color = Color.secondary)
            breakName(day.activeBreakID)?.let { Text(it, font = Font.caption.semibold(), color = Color.secondary, maxLines = 2, minScale = .7f) }
        }
    }
    val addHint = l10n("timetable.a11y.addHint"); val openHint = l10n("timetable.a11y.openHint"); val inProgress = l10n("today.a11y.inProgress")
    grid.free.forEach { free ->
        QuietFreeSlot(
            GridPresentation.freeSlotAccessibilityLabel(content.layout.columns[free.day], content.layout.rows[free.row], model.renderer), addHint, order(free.day, free.period),
            Modifier.offset(period * free.period + 2.dp, row * free.day + 2.dp).size(period - 4.dp, row - 4.dp), filled = true,
        ) { content.add(free.day, free.row) }
    }
    val lanes = content.layout.cellLanes
    grid.cells.forEach { item ->
        val lesson = item.cell.entry
        // Split class (two lessons in one period): each lane gets an equal share of the row's height.
        val lane = lanes[lesson.id] ?: GridLayout.Lane(0, 1)
        val height = row / lane.count
        val current = content.isCurrent(lesson)
        val badges = work.badges(lesson.id)
        Box(
            Modifier.offset(period * item.period + 2.dp, row * item.day + height * lane.lane + 2.dp).size(period * item.span - 4.dp, height - 4.dp).plainButton(
                GridPresentation.cellAccessibilityLabel(item.cell, content.reasons(lesson), content.visibility, badges, model.renderer), openHint,
                if (current) inProgress else null, order(item.day, item.period) + lane.lane * .01f,
            ) { content.onOpen(lesson) },
        ) { DayPeriodCellView(item.cell, content.reasons(lesson), content.visibility, badges, current) }
    }
}

/** Weekday and date at the start of a row; today on an ink tint. */
@Composable
fun GridDayLabel(date: LocalDate, day: WeekStripDay?, modifier: Modifier = Modifier) {
    val formatter = appModel.formatter
    val isToday = day?.isToday == true
    val color = if (isToday) Color.ink else Color.primary
    Column(
        modifier.fillMaxWidth().padding(2.dp).background(if (isToday) Color.ink.copy(alpha = .12f) else Color.Transparent, ContinuousShape(10.dp)),
        Arrangement.spacedBy(1.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Text(formatter.weekdayName(date.weekday, TimetableFormatter.WeekdayWidth.abbreviated).uppercase(formatter.locale), font = Font.subheadline.bold(), color = color, maxLines = 1, minScale = .6f)
        Text(date.day.toString(), font = Font.caption2.monospacedDigit(), color = if (isToday) Color.ink else Color.secondary, maxLines = 1)
        if (day?.hasChanges == true) Icon("exclamationmark.circle", font = Font.caption2.semibold(), color = Color.secondary, scale = .79f)
    }
}

/** One lesson in the days × periods grid: emoji and short name, below them the badge and the room side by side. */
@Composable
fun DayPeriodCellView(cell: GridLayout.Cell, reasons: List<ModificationReason>, visibility: FieldVisibility, badges: LessonBadges?, isCurrent: Boolean) {
    val lesson = cell.entry
    val cancelled = lesson.status == ResolvedLesson.Status.cancelled
    val style = LessonTileStyle.of(lesson.subject.color)
    val badge = LessonCellBadge.make(lesson.status, reasons, badges)
    val room = VisibleLessonFields.of(lesson, visibility).room
    // A cancelled lesson steps back; its badge stays at full strength.
    val dim = if (cancelled) .4f else 1f
    // As tall as a badge in every cell, so the names line up along a row.
    val badgeRow = scaledMetric(19.dp, FontRole.Caption2)
    val inset = if (isCurrent) 6.dp else 4.dp   // clear of the highlighter outline
    CellSurface(style, dim, isCurrent, cell.isInConflict) {
        Column(Modifier.fillMaxSize().padding(start = inset, end = inset, top = 3.dp, bottom = if (isCurrent) 3.dp else 1.dp)) {
            ViewThatFits(
                Orientation.Vertical,
                { CellTitle(lesson.subject, cancelled, withEmoji = true) }, { CellTitle(lesson.subject, cancelled, withEmoji = false) },
                modifier = Modifier.weight(1f).fillMaxSize().alpha(dim),
            )
            val bottom = @Composable { badgeWidth: Dp, fixedRoom: Boolean ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (badge != null) Box(Modifier.width(badgeWidth)) { CellBadgeView(badge, Modifier.offset(x = (-3).dp)) }
                    if (room != null) Text(
                        room, Modifier.weight(1f).alpha(dim), Font.caption2, align = TextAlign.End, maxLines = 1, minScale = if (fixedRoom) 1f else .6f, strikethrough = cancelled,
                    )
                }
            }
            // When the room and the badge with its count do not both fit, the badge drops the count first.
            ViewThatFits(
                Orientation.Horizontal, { bottom(badgeRow * 1.8f, true) }, { bottom(badgeRow + 2.dp, false) },
                modifier = Modifier.fillMaxWidth().height(badgeRow),
            )
        }
    }
}

/** The coloured rounded rectangle of a cell with its outline, the "now" marker and the conflict mark. */
@Composable
internal fun CellSurface(style: LessonTileStyle, dim: Float, isCurrent: Boolean, isInConflict: Boolean, content: @Composable BoxScope.() -> Unit) = Box(Modifier.fillMaxSize()) {
    val traits = LocalTraits.current
    val shape = ContinuousShape(8.dp)
    Box(
        Modifier.matchParentSize().alpha(dim).background(Color(style.background), shape)
            .then(if (style.needsOutline(traits.isDark) || traits.increasedContrast) Modifier.border(1.dp, Color.secondary.copy(alpha = .36f), shape) else Modifier),
    )
    Styled(color = Color(style.foreground)) { content() }
    if (isCurrent) HighlighterOutline(8.dp)
    if (isInConflict) ConflictCornerIcon()
}

@Composable
internal fun CellTitle(subject: SubjectSummary, cancelled: Boolean, withEmoji: Boolean) = Column(verticalArrangement = Arrangement.spacedBy(1.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    if (withEmoji) GridPresentation.emoji(subject)?.let { Text(it, font = Font.caption, maxLines = 1) }
    CellName(GridPresentation.cellTitle(subject), cancelled)
}

/** Up to two lines; the text shrinks (to 60 %) before a word is broken. */
@Composable
private fun CellName(name: String, cancelled: Boolean) = BoxWithConstraints(contentAlignment = Alignment.Center) {
    val font = Font.caption.bold()
    val measurer = rememberTextMeasurer()
    val widest = remember(name, font) { name.split(' ').maxOf { measurer.measure(it, font, softWrap = false).size.width } }
    val scale = if (widest <= constraints.maxWidth) 1f else constraints.maxWidth * .99f / widest
    if (scale < .6f) Text(name, font = font, align = TextAlign.Center, maxLines = 2, minScale = .6f, strikethrough = cancelled)
    else Text(name, font = font.copy(fontSize = font.fontSize * scale), align = TextAlign.Center, maxLines = 2, strikethrough = cancelled)
}

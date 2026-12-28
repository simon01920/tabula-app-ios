package sk.simondev.tabula.timetable

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.core.schedule.TimeBlockLayout
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.*
import sk.simondev.tabula.logic.export.ExportPageFit
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.logic.theme.LessonTileStyle
import sk.simondev.tabula.timetable.export.ExportAwareScroll
import sk.simondev.tabula.timetable.export.LocalExportAvailableHeight
import sk.simondev.tabula.timetable.export.LocalIsExportRendering
import sk.simondev.tabula.timetable.shared.*

/** What the proportional views show and do. */
class BlockContent(
    val layout: TimeBlockLayout, val timetable: Timetable, val reasons: Map<OccurrenceID, List<ModificationReason>>,
    val today: LocalDate, val nowMinute: Int, val onOpen: (ResolvedLesson) -> Unit,
)

private val canvasPadding = 12.dp

/** The week with lessons as tall as they are long; [fallback] when the columns or overlapping lessons get too narrow. */
@Composable
fun TimeBlockWeekView(content: BlockContent, strip: WeekStripModel, fallback: @Composable () -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val layout = content.layout
    val safe = LocalSafeArea.current
    val width = maxWidth - 16.dp - safe.start - safe.end
    val gutter = scaledMetric(46.dp, FontRole.Caption2)
    val fit = TimeBlockFit.choose(layout.columns.size, layout.blocks.maxOfOrNull { it.laneCount } ?: 1, width.value.toDouble(), gutter.value.toDouble())
    if (!LocalIsExportRendering.current && fit == TimeBlockFit.fallback) return@BoxWithConstraints fallback()
    val column = maxOf(1.dp, (width - gutter) / maxOf(1, layout.columns.size))
    Column(Modifier.padding(start = 8.dp + safe.start, end = 8.dp + safe.end)) {
        WeekColumnHeaders(layout.columns.map { it.date }, strip, gutter, column)
        Divider()
        ExportAwareScroll { TimeBlockCanvas(content, width, gutter, detailed = false) }
    }
}

/** One day with lessons as tall as they are long. */
@Composable
fun TimeBlockDayView(content: BlockContent) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val safe = LocalSafeArea.current
    val width = maxWidth - 32.dp - safe.start - safe.end
    ExportAwareScroll(Modifier.padding(start = 16.dp + safe.start, end = 16.dp + safe.end)) {
        TimeBlockCanvas(content, width, scaledMetric(52.dp, FontRole.Caption2), detailed = true)
    }
}

@Composable
private fun TimeBlockCanvas(content: BlockContent, width: Dp, gutter: Dp, detailed: Boolean) {
    val model = appModel
    val layout = content.layout
    val work = LocalLessonWork.current
    val visible = layout.endMinute - layout.startMinute
    val screenHour = scaledMetric(if (content.timetable.density.effective == Density.compact) 54.dp else 72.dp, FontRole.Caption) * if (detailed) 1.3f else 1f
    val hour = LocalExportAvailableHeight.current?.let { ExportPageFit.hourHeight((it - canvasPadding * 2).value.toDouble(), visible, screenHour.value.toDouble()).dp } ?: screenHour
    val height = hour * (visible / 60f)
    val column = maxOf(1.dp, (width - gutter) / maxOf(1, layout.columns.size))
    val minimumBlock = scaledMetric(24.dp, FontRole.Caption)
    val labelHeight = scaledMetric(16.dp, FontRole.Caption2)
    val marker = GridPresentation.nowMarker(layout, content.today, content.nowMinute)
    val hidden = NowLinePresentation.hiddenHourMarks(
        layout.hourMarks.map { it.minuteOfDay }, if (marker == null) null else content.nowMinute,
        NowLinePresentation.clearanceMinutes(labelHeight.value.toDouble(), hour.value.toDouble()),
    )
    val hint = l10n("timetable.a11y.openHint"); val inProgress = l10n("today.a11y.inProgress")
    Box(Modifier.padding(vertical = canvasPadding).size(width, height).semantics { isTraversalGroup = true }) {
        Box(Modifier.clearAndSetSemantics {}) {
            layout.hourMarks.forEach { mark ->
                val y = height * mark.position.toFloat()
                Box(Modifier.offset(gutter, y).size(width - gutter, .5.dp).background(Color.secondary.copy(alpha = .15f)))
                val time = LocalTime.of(mark.minuteOfDay)
                if (time != null && mark.minuteOfDay !in hidden) Text(
                    model.formatter.time(time), Modifier.offset(y = y - 7.dp).width(gutter - 4.dp), Font.caption2.monospacedDigit(), Color.secondary, TextAlign.End, 1, minScale = .6f,
                )
            }
            layout.columns.filter { it.activeBreakID != null }.forEach { day ->
                Box(Modifier.offset(gutter + column * day.index + 2.dp).size(column - 4.dp, height).background(Color.secondary.copy(alpha = .06f), ContinuousShape(10.dp)), Alignment.Center) {
                    Icon("beach.umbrella", font = Font.title3, color = Color.secondary)
                }
            }
            // Behind the blocks, so the line never strikes through a card's text.
            if (marker != null) NowLine(gutter, gutter + column * marker.column, column, height * marker.position.toFloat())
        }
        layout.blocks.forEach { block ->
            val lesson = block.entry
            val lane = column / maxOf(1, block.laneCount)
            val blockHeight = maxOf(minimumBlock, height * block.height.toFloat())
            // A short block keeps its proportional drawing; only the touch area grows to 44 dp.
            val hit = TapTarget.hitArea((blockHeight - 2.dp).value.toDouble())
            val current = NowLinePresentation.isCurrent(lesson, content.today, content.nowMinute)
            val badges = work.badges(lesson.id)
            val reasons = content.reasons[lesson.id].orEmpty()
            val sentence = LessonAccessibilityLabel.make(lesson, content.timetable.fieldVisibility, reasons, badges, model.renderer)
            val label = if (detailed) sentence else model.renderer.format("timetable.a11y.cell", model.formatter.date(lesson.date, TimetableFormatter.DateStyle.full), sentence)
            Box(
                Modifier.offset(gutter + column * block.column + lane * block.lane + 1.5.dp, height * block.top.toFloat() + 1.dp - hit.overhang.dp).size(lane - 3.dp, hit.length.dp)
                    .plainButton(label, hint, if (current) inProgress else null, block.column * 10_000f + lesson.startTime.minuteOfDay) { content.onOpen(lesson) },
                Alignment.Center,
            ) {
                Box(Modifier.size(lane - 3.dp, blockHeight - 2.dp)) { TimeBlockView(lesson, reasons, content.timetable.fieldVisibility, detailed, blockHeight, badges, current) }
            }
        }
        // The time and the dot stay visible on a card too. The current block's value says "in progress".
        if (marker != null) NowTime(content.nowMinute, gutter, gutter + column * marker.column, height * marker.position.toFloat(), labelHeight)
    }
}

@Composable
private fun NowLine(gutter: Dp, x: Dp, width: Dp, y: Dp) {
    if (x > gutter) Box(Modifier.offset(gutter, y - .5.dp).size(x - gutter, 1.dp).background(Color.correction.copy(alpha = .5f)))
    // A halo sets the line off where it crosses an hour line.
    Box(Modifier.offset(x, y - 2.dp).size(width, 4.dp).background(Color.systemBackground))
    Box(Modifier.offset(x, y - 1.dp).size(width, 2.dp).background(Color.correction))
}

@Composable
private fun NowTime(minute: Int, gutter: Dp, x: Dp, y: Dp, height: Dp) = Box(Modifier.clearAndSetSemantics {}) {
    val dot = scaledMetric(9.dp, FontRole.Caption2)
    Box(Modifier.offset(x - dot / 2, y - dot / 2).size(dot).background(Color.correction, CapsuleShape).border(1.5.dp, Color.systemBackground, CapsuleShape))
    Box(Modifier.offset(y = y - height / 2).width(gutter - 2.dp).heightIn(min = height).background(Color.correction, CapsuleShape).padding(horizontal = 4.dp), Alignment.Center) {
        Text(LocalTime.of(minute)?.let(appModel.formatter::time).orEmpty(), font = Font.caption2.bold().monospacedDigit(), color = Color.onCorrection, maxLines = 1, minScale = .7f)
    }
}

/** One lesson of the proportional views; what it shows depends on its [height]. */
@Composable
fun TimeBlockView(lesson: ResolvedLesson, reasons: List<ModificationReason>, visibility: FieldVisibility, detailed: Boolean, height: Dp, badges: LessonBadges?, isCurrent: Boolean) = Box(Modifier.fillMaxSize().clipToBounds()) {
    val traits = LocalTraits.current
    val style = LessonTileStyle.of(lesson.subject.color)
    val cancelled = lesson.status == ResolvedLesson.Status.cancelled
    val fields = VisibleLessonFields.of(lesson, visibility)
    val status = LessonStatusBadgeModel.make(lesson.status, reasons)
    val shape = ContinuousShape(6.dp)
    Box(
        Modifier.matchParentSize().alpha(if (cancelled) .4f else 1f).background(Color(style.background), shape)
            .then(if (style.needsOutline(traits.isDark) || traits.increasedContrast) Modifier.border(1.dp, Color.secondary.copy(alpha = .36f), shape) else Modifier)
            .padding(if (detailed) 6.dp else 4.dp),
    ) {
        Styled(color = Color(style.foreground)) {
            if (detailed) DayCard(lesson, fields, cancelled, height, badges, status != null) else WeekBlock(lesson, fields, cancelled, height)
        }
    }
    if (isCurrent) HighlighterOutline(6.dp)
    if (detailed) { if (status != null) LessonStatusBadge(status, Modifier.align(Alignment.TopEnd).padding(4.dp)) }
    else if (height >= 30.dp) LessonCellBadge.make(lesson.status, reasons, badges)?.let { CellBadgeView(it, Modifier.align(Alignment.BottomEnd)) }
}

/** Day view: name; time and room; teacher and chips when they fit. */
@Composable
private fun DayCard(lesson: ResolvedLesson, fields: VisibleLessonFields, cancelled: Boolean, height: Dp, badges: LessonBadges?, hasStatus: Boolean) =
    Column(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).padding(end = if (hasStatus) 24.dp else 0.dp), Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            SubjectSymbolText(lesson.subject, Font.subheadline)
            Text(lesson.subject.name, font = Font.subheadline.semibold(), maxLines = if (height >= 72.dp) 2 else 1, minScale = .8f, strikethrough = cancelled, hyphenates = true)
        }
        if (height >= 40.dp) {
            val range = appModel.formatter.timeRange(lesson.startTime, lesson.endTime)
            val time = @Composable { Text(range, font = Font.subheadline.semibold().monospacedDigit(), maxLines = 1, strikethrough = cancelled) }
            val room = fields.room
            if (room == null) time() else ViewThatFits(
                Orientation.Horizontal,
                { Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { time(); TitleAndIconLabel(room, LessonFieldLine.Room(room).symbolName, font = Font.subheadline, maxLines = 1) } },
                time,
            )
        }
        val teacher = fields.teacher
        if (height >= 64.dp && teacher != null) TitleAndIconLabel(teacher, LessonFieldLine.Teacher(teacher).symbolName, font = Font.footnote, maxLines = 1)
        if (height >= 88.dp && badges != null) LessonWorkBadgeRow(badges)
    }

/** Week view: short name, start time, room. */
@Composable
private fun WeekBlock(lesson: ResolvedLesson, fields: VisibleLessonFields, cancelled: Boolean, height: Dp) =
    Column(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true), Arrangement.spacedBy(1.dp)) {
        Text(GridPresentation.cellTitle(lesson.subject), font = Font.caption.bold(), maxLines = 1, minScale = .6f, strikethrough = cancelled)
        if (height >= 40.dp) Text(appModel.formatter.time(lesson.startTime), font = Font.caption2.semibold().monospacedDigit(), maxLines = 1, minScale = .6f)
        val room = fields.room
        if (height >= 56.dp && room != null) Text(room, font = Font.caption2, maxLines = 1, minScale = .6f)
    }

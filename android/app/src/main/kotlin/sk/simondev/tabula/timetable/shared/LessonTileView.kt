package sk.simondev.tabula.timetable.shared

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.LessonAccessibilityLabel
import sk.simondev.tabula.logic.components.LessonFieldLine
import sk.simondev.tabula.logic.components.LessonFieldLines
import sk.simondev.tabula.logic.components.LessonStatusBadgeModel
import sk.simondev.tabula.logic.components.TodayItem
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.logic.theme.LessonTileStyle

/** [large]: the big vertical tiles (elementary default), with larger type and padding. */
enum class LessonTileSize { regular, large }

/** The TalkBack value of a lesson in time ("in progress", "finished"). */
@Composable
fun timingValue(timing: TodayItem.Timing?): String? = when (timing) {
    TodayItem.Timing.current -> l10n("today.a11y.inProgress")
    TodayItem.Timing.past -> l10n("today.a11y.finished")
    else -> null
}

/** One lesson as a tile in the subject's colour. */
@Composable
fun LessonTileView(
    lesson: ResolvedLesson, reasons: List<ModificationReason>, visibility: FieldVisibility, onOpen: () -> Unit,
    timing: TodayItem.Timing = TodayItem.Timing.upcoming, size: LessonTileSize = LessonTileSize.regular, density: Density = Density.comfortable,
) {
    val model = appModel
    val traits = LocalTraits.current
    // Past lessons step back with a faded fill; the text keeps its contrast.
    val base = LessonTileStyle.of(lesson.subject.color)
    val style = if (timing == TodayItem.Timing.past) base.past(traits.isDark) else base
    val badges = LocalLessonWork.current.badges(lesson.id)
    val foreground = Color(style.foreground)
    val cancelled = lesson.status == ResolvedLesson.Status.cancelled
    val compact = density.effective == Density.compact
    val large = size == LessonTileSize.large
    val shape = ContinuousShape(18.dp)
    val bodyFont = if (large) Font.body else Font.subheadline
    val now = timing == TodayItem.Timing.current
    Box(
        Modifier.fillMaxWidth()
            .plainButton(LessonAccessibilityLabel.make(lesson, visibility, reasons, badges, model.renderer), l10n("timetable.a11y.openHint"), timingValue(timing), onClick = onOpen)
            .background(Color(style.background), shape)
            .then(if (!now && (style.needsOutline(traits.isDark) || traits.increasedContrast)) Modifier.border(1.dp, Color.secondary.copy(alpha = .36f), shape) else Modifier),
    ) {
        Styled(color = foreground) {
            Column(Modifier.fillMaxWidth().padding(scaledMetric(14.dp) * if (large) 1.25f else 1f), Arrangement.spacedBy(if (compact) 4.dp else 6.dp)) {
                val name = @Composable { m: Modifier -> Text(lesson.subject.name, m, if (large) Font.title2.semibold() else Font.headline, strikethrough = cancelled, hyphenates = true) }
                if (AdaptiveLayout.isStacked) {
                    // Symbol, period number and "NOW" on their own row; the name below gets the full width.
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SubjectSymbolText(lesson.subject, Font.system(minOf(scaledMetric(20.dp, FontRole.Title3), 31.dp)))
                        lesson.periodNumber?.let { PeriodNumberBadge(it, foreground) }
                        if (now) NowMarker(size = NowMarkerSize.Small)
                    }
                    name(Modifier)
                } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SubjectSymbolText(lesson.subject, if (large) Font.title2 else Font.title3, Modifier.alignByBaseline())
                    name(Modifier.weight(1f).alignByBaseline())
                    if (now) NowMarker(Modifier.alignByBaseline(), NowMarkerSize.Small)
                    lesson.periodNumber?.let { PeriodNumberBadge(it, foreground, Modifier.alignByBaseline()) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppSymbol.time, font = bodyFont, scale = .64f)
                    Text(model.formatter.timeRange(lesson.startTime, lesson.endTime), font = bodyFont.timeStyle(), strikethrough = cancelled)
                }
                LessonFieldLinesView(
                    LessonFieldLines.make(lesson, visibility, if (compact) setOf(LessonField.room, LessonField.building, LessonField.teacher) else null), bodyFont,
                )
                LessonStatusBadgeModel.make(lesson.status, reasons)?.let { LessonStatusBadge(it, Modifier.padding(top = 2.dp)) }
                if (badges != null) LessonWorkBadgeRow(badges, Modifier.padding(top = 2.dp))
            }
        }
        if (now) HighlighterOutline(18.dp)
    }
}

/** The badge of a changed, cancelled or added lesson: icon and word in an outlined capsule. */
@Composable
fun LessonStatusBadge(model: LessonStatusBadgeModel, modifier: Modifier = Modifier, inList: Boolean = false) = LabelChip(
    l10n(model.titleKey), model.symbolName, modifier, inList,
    when (model.kind) {
        LessonStatusBadgeModel.Kind.modified -> Color.orange
        LessonStatusBadgeModel.Kind.cancelled -> Color.correction
        LessonStatusBadgeModel.Kind.added -> Color.green
    },
)

@Composable
fun SubjectBadge(subject: SubjectSummary, modifier: Modifier = Modifier, size: Dp = 32.dp) =
    SubjectBadge(subject.color, subject.symbol, subject.name, subject.shortName, modifier, size)

/** The subject's emoji or symbol, nothing without one. Decorative. */
@Composable
fun SubjectSymbolText(subject: SubjectSummary, font: TextStyle, modifier: Modifier = Modifier) {
    when (val symbol = subject.symbol) {
        is SubjectSymbol.Emoji -> Text(symbol.value, modifier, font, maxLines = 1)
        is SubjectSymbol.SystemImage -> Icon(symbol.value, modifier, font)
        null -> {}
    }
}

@Composable
fun PeriodNumberBadge(number: Int, foreground: Color, modifier: Modifier = Modifier) =
    Text(number.toString(), modifier.border(1.5.dp, foreground, CapsuleShape).padding(horizontal = 8.dp, vertical = 2.dp), Font.subheadline.timeStyle().bold(), foreground, maxLines = 1)

/** Room, building, teacher … as icon + text, one line each. Children of the caller's column. */
@Composable
fun LessonFieldLinesView(lines: List<LessonFieldLine>, font: TextStyle = Font.subheadline, quietIcons: Boolean = false, inList: Boolean = false) = lines.forEach { line ->
    TitleAndIconLabel(
        line.text(appModel.renderer), line.symbolName, font = font, iconColor = if (quietIcons) Color.secondary else LocalContentColor.current,
        maxLines = if (line.field == LessonField.notes) 3 else 2, inList = inList,
    )
}

/** One lesson as a list row (the grid as a list, unplaced lessons). Its button carries the TalkBack sentence ([lessonRowLabel]). */
@Composable
fun LessonRowView(
    lesson: ResolvedLesson, reasons: List<ModificationReason>, visibility: FieldVisibility, isInConflict: Boolean = false, isCurrent: Boolean = false,
) {
    val badges = LocalLessonWork.current.badges(lesson.id)
    val cancelled = lesson.status == ResolvedLesson.Status.cancelled
    AdaptiveStack(Modifier.clearAndSetSemantics {}.fillMaxWidth().padding(vertical = 4.dp).alpha(if (cancelled) .6f else 1f), Alignment.Top, spacing = 12.dp) {
        SubjectBadge(lesson.subject, size = 40.dp)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (isCurrent) NowMarker(size = NowMarkerSize.Small)
            Text(lesson.subject.name, font = TypeScale.rowTitle, strikethrough = cancelled, hyphenates = true)
            Text(appModel.formatter.timeRange(lesson.startTime, lesson.endTime), font = Font.subheadline.timeStyle())
            LessonFieldLinesView(LessonFieldLines.make(lesson, visibility), quietIcons = true, inList = true)
            LessonStatusBadgeModel.make(lesson.status, reasons)?.let { LessonStatusBadge(it, inList = true) }
            if (badges != null) LessonWorkBadgeRow(badges, inList = true)
            if (isInConflict) Label(l10n("timetable.conflict.badge"), AppSymbol.warning, font = Font.caption.semibold(), color = Color.secondary)
        }
    }
}

/** The TalkBack sentence of a [LessonRowView]. */
@Composable
fun lessonRowLabel(lesson: ResolvedLesson, reasons: List<ModificationReason>, visibility: FieldVisibility): String =
    LessonAccessibilityLabel.make(lesson, visibility, reasons, LocalLessonWork.current.badges(lesson.id), appModel.renderer)

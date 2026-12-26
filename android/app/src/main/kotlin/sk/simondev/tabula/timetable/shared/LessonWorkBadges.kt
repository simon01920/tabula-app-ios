package sk.simondev.tabula.timetable.shared

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.AbsencePresentation
import sk.simondev.tabula.logic.components.LessonBadges
import sk.simondev.tabula.logic.components.LessonWorkIndex

/** Tasks, exams and absences of the lessons shown (`\.lessonWork`). */
val LocalLessonWork = compositionLocalOf { LessonWorkIndex.empty }

/** "Absent", "2 tasks", "Exam" as chips, in one line or below each other. The lesson's TalkBack sentence says the same. */
@Composable
fun LessonWorkBadgeRow(badges: LessonBadges, modifier: Modifier = Modifier, inList: Boolean = false) {
    val renderer = appModel.renderer
    val chips = @Composable {
        badges.absentText(renderer)?.let { LabelChip(it, LessonBadges.absentSymbol, inList = inList) }
        badges.tasksText(renderer)?.let { LabelChip(it, LessonBadges.taskSymbol, inList = inList) }
        badges.examText(renderer)?.let { LabelChip(it, LessonBadges.examSymbol, inList = inList) }
    }
    ViewThatFits(
        Orientation.Horizontal,
        { Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { chips() } },
        { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { chips() } },
        modifier = modifier.clearAndSetSemantics {},
    )
}

/**
 * `Label` with an explicit `.labelStyle(.titleAndIcon)`: a smaller icon in a narrower column than the automatic style of list rows; iOS
 * keeps the wide gap of a list ([inList]).
 */
@Composable
fun TitleAndIconLabel(
    title: String, symbol: String, modifier: Modifier = Modifier, font: TextStyle = LocalFont.current, iconColor: Color = LocalContentColor.current, maxLines: Int = Int.MAX_VALUE, inList: Boolean = false,
) {
    val size = with(LocalDensity.current) { font.fontSize.toDp() }
    // The symbol makes the line slightly taller than text alone.
    Row(modifier.heightIn(min = if (AdaptiveLayout.isStacked) 0.dp else size * 1.26f), Arrangement.spacedBy(if (inList) 16.dp else 7.5.dp), Alignment.CenterVertically) {
        Box(Modifier.widthIn(min = size * 1.1f), Alignment.Center) { Icon(symbol, font = font, color = iconColor, scale = mediumScale) }
        Text(title, Modifier.weight(1f, fill = false), font, maxLines = maxLines)
    }
}

/** A [TitleAndIconLabel] in a capsule that is legible on every subject colour. */
@Composable
fun LabelChip(title: String, symbol: String, modifier: Modifier = Modifier, inList: Boolean = false, outline: Color = Color.Transparent) = Box(
    modifier.background(materialFill(), CapsuleShape).border(1.5.dp, outline, CapsuleShape).padding(horizontal = 8.dp, vertical = 3.dp),
) { Styled(color = Color.primary) { TitleAndIconLabel(title, symbol, font = Font.caption.semibold(), inList = inList) } }

object LessonWorkSupport {
    /** The index for every occurrence on [dates] in the timetable of [resolver] (whole days, as the matching rule needs). */
    fun index(dates: List<LocalDate>, resolver: ScheduleResolver, database: TabulaDatabase?): LessonWorkIndex {
        if (database == null) return LessonWorkIndex.empty
        val absent = AbsencePresentation.markedOccurrences(database, resolver.timetable.id)
        if (database.tasks.isEmpty() && database.exams.isEmpty() && absent.isEmpty()) return LessonWorkIndex.empty
        return LessonWorkIndex.make(dates.distinct().flatMap { resolver.day(it).entries }, database.tasks, database.exams, absent)
    }
}

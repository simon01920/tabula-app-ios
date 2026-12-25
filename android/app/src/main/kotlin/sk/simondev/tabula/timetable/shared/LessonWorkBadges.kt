package sk.simondev.tabula.timetable.shared

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.design.Chip
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.AbsencePresentation
import sk.simondev.tabula.logic.components.LessonBadges
import sk.simondev.tabula.logic.components.LessonWorkIndex

/** Tasks, exams and absences of the lessons shown (`\.lessonWork`). */
val LocalLessonWork = compositionLocalOf { LessonWorkIndex.empty }

/** "Absent", "2 tasks", "Exam" as chips, in one line or below each other. The lesson's TalkBack sentence says the same. */
@Composable
fun LessonWorkBadgeRow(badges: LessonBadges, modifier: Modifier = Modifier) {
    val renderer = appModel.renderer
    val chips = @Composable {
        badges.absentText(renderer)?.let { Chip(it, icon = LessonBadges.absentSymbol, fill = materialFill()) }
        badges.tasksText(renderer)?.let { Chip(it, icon = LessonBadges.taskSymbol, fill = materialFill()) }
        badges.examText(renderer)?.let { Chip(it, icon = LessonBadges.examSymbol, fill = materialFill()) }
    }
    ViewThatFits(
        Orientation.Horizontal,
        { Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { chips() } },
        { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { chips() } },
        modifier = modifier.clearAndSetSemantics {},
    )
}

object LessonWorkSupport {
    /** The index for every occurrence on [dates] in the timetable of [resolver] (whole days, as the matching rule needs). */
    fun index(dates: List<LocalDate>, resolver: ScheduleResolver, database: TabulaDatabase?): LessonWorkIndex {
        if (database == null) return LessonWorkIndex.empty
        val absent = AbsencePresentation.markedOccurrences(database, resolver.timetable.id)
        if (database.tasks.isEmpty() && database.exams.isEmpty() && absent.isEmpty()) return LessonWorkIndex.empty
        return LessonWorkIndex.make(dates.distinct().flatMap { resolver.day(it).entries }, database.tasks, database.exams, absent)
    }
}

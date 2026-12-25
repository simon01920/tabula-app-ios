package sk.simondev.tabula.today

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.appshell.ClosesForDeepLink
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.design.*
import sk.simondev.tabula.editors.NoTimetableView
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.environment.appNavigation
import sk.simondev.tabula.exams.ExamBadge
import sk.simondev.tabula.exams.ExamDetailSheet
import sk.simondev.tabula.logic.components.*
import sk.simondev.tabula.logic.exams.ExamFacts
import sk.simondev.tabula.logic.exams.ExamRow
import sk.simondev.tabula.logic.exams.ExamTexts
import sk.simondev.tabula.logic.tasks.TaskRowModel
import sk.simondev.tabula.logic.tasks.TaskSection
import sk.simondev.tabula.logic.tasks.TaskSegment
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.tasks.TaskDetailView
import sk.simondev.tabula.tasks.TaskRowView
import sk.simondev.tabula.tasks.TaskSupport
import sk.simondev.tabula.tasks.TaskUndoToast
import sk.simondev.tabula.timetable.LessonDetailTarget
import sk.simondev.tabula.timetable.LessonDetailView
import sk.simondev.tabula.timetable.shared.*
import java.time.Instant

private sealed interface TodaySheet {
    data class Lesson(val target: LessonDetailTarget) : TodaySheet
    data class Task(val id: EntityID<TaskItem>) : TodaySheet
    data class Exam(val id: EntityID<sk.simondev.tabula.core.model.Exam>) : TodaySheet
}

/** What is happening now, what is due today, the rest of the day, the next exam. [fixedNow]: the debug state routes. */
@Composable
fun TodayRootView(fixedNow: Instant? = null) {
    val model = appModel
    val navigation = appNavigation
    var sheet by remember { mutableStateOf<TodaySheet?>(null) }
    var undoTaskID by remember { mutableStateOf<EntityID<TaskItem>?>(null) }
    val minute by everyMinute()
    val now = fixedNow ?: minute

    ReadableWidth {
        NavigationStack {
            Box(Modifier.fillMaxSize()) {
                val timetable = model.activeTimetable
                val resolver = timetable?.let { model.resolver(it.id) }
                val database = model.database
                if (timetable == null || resolver == null || database == null) NavigationPage(l10n("shell.tab.today"), TitleMode.Large) {
                    NoTimetableView("today.empty.noTimetable.title", "today.empty.noTimetable.message")
                } else {
                    val state = remember(now, resolver, database) { TodayState.make(now, resolver, database) }
                    val work = remember(now, model.calendarContext, database) { TodayWork.make(database, model.calendarContext.local(from = now), model.calendarContext) }
                    val index = remember(state, resolver, database) {
                        LessonWorkSupport.index(listOfNotNull(state.date, state.upcomingDay?.date, state.header.next?.date), resolver, database)
                    }
                    CompositionLocalProvider(LocalLessonWork provides index) {
                        NavigationPage(l10n("shell.tab.today"), TitleMode.Large, TodayHeroText(model.renderer, timetable.fieldVisibility).subtitle(state)) {
                            TodayContent(
                                state, work, timetable, now, hasLessons(database, timetable),
                                TodayActions(
                                    openLesson = { sheet = TodaySheet.Lesson(LessonDetailTarget(it)) },
                                    openTask = { sheet = TodaySheet.Task(it) },
                                    completeTask = { if (TaskSupport.complete(it, now, model)) undoTaskID = it },
                                    openExam = { sheet = TodaySheet.Exam(it) },
                                    showOverdue = { navigation.showTasks(TaskSegment.overdue) },
                                ),
                            )
                        }
                    }
                }
                TaskUndoToast(undoTaskID) { undoTaskID = null }
            }
        }
    }
    Sheet(sheet, { sheet = null }) {
        when (it) {
            is TodaySheet.Lesson -> LessonDetailView(it.target)
            is TodaySheet.Task -> TaskDetailView(it.id)
            is TodaySheet.Exam -> ExamDetailSheet(it.id)
        }
    }
    ClosesForDeepLink { sheet = null }
}

private fun hasLessons(database: TabulaDatabase, timetable: Timetable): Boolean =
    database.lessons.any { !it.isDeleted && it.timetableID == timetable.id } ||
        database.overrides.any { !it.isDeleted && it.timetableID == timetable.id && it.change is OverrideChange.AddLesson }

private class TodayActions(
    val openLesson: (ResolvedLesson) -> Unit,
    val openTask: (EntityID<TaskItem>) -> Unit,
    val completeTask: (EntityID<TaskItem>) -> Unit,
    val openExam: (EntityID<Exam>) -> Unit,
    val showOverdue: () -> Unit,
)

@Composable
private fun TodayContent(state: TodayState, work: TodayWork, timetable: Timetable, now: Instant, hasLessons: Boolean, actions: TodayActions) {
    val model = appModel
    var showsEarlier by remember { mutableStateOf(false) }
    val visibility = timetable.fieldVisibility
    val hint = l10n("timetable.a11y.openHint")
    if (!hasLessons && !work.showsTasks && work.nextExam == null) {
        return ContentUnavailableView(l10n("today.empty.noLessons.title"), "square.grid.3x3", description = l10n("today.empty.noLessons.message"))
    }
    val row = @Composable { item: TodayItem -> if (item is TodayItem.Lesson) TodayLessonRow(item, visibility, hint) { actions.openLesson(item.lesson) } }
    Form {
        if (hasLessons) Section {
            // The hero's lesson is left out of the rows below, so the hero itself opens it (the current one, else the one it announces).
            val lesson = (state.header as? TodayState.Header.Current)?.lesson ?: state.header.next
            if (lesson == null) TodayHeroView(state, now, visibility)
            else TapRow({ actions.openLesson(lesson) }, Modifier.semantics(mergeDescendants = true) { onClick(hint) { actions.openLesson(lesson); true } }) { TodayHeroView(state, now, visibility) }
        }
        if (work.showsTasks) DueTodaySection(work, now, actions)
        val remaining = state.remainingItems
        val earlier = state.earlierItems
        if (remaining.isNotEmpty() || earlier.isNotEmpty()) Section(header = if (remaining.isEmpty()) null else l10n("today.section.restOfToday")) {
            remaining.forEach { row(it) }
            if (earlier.isNotEmpty()) DisclosureGroup(showsEarlier, { showsEarlier = it }, { Text(l10n("today.section.earlier")) }) { earlier.forEach { row(it) } }
        }
        val day = state.upcomingDay
        if (day != null && state.upcomingItems.isNotEmpty()) Section(
            header = if (day.date == state.date.adding(days = 1)) l10n("today.section.tomorrow") else model.formatter.contextualDate(day.date, state.date),
        ) { state.upcomingItems.forEach { row(it) } }
        work.nextExam?.let { exam -> Section(header = l10n("today.section.nextExam")) { TodayExamRow(exam) { actions.openExam(exam.id) } } }
    }
}

/** Tasks due today and the way to the overdue ones. */
@Composable
private fun DueTodaySection(work: TodayWork, now: Instant, actions: TodayActions) {
    val model = appModel
    val local = model.calendarContext.local(from = now)
    val subjects = model.database?.subjects.orEmpty().filter { !it.isDeleted }.associateBy { it.id }
    // An overdue row alone is not "due today".
    Section(header = if (work.dueToday.isEmpty()) null else l10n("today.section.dueToday")) {
        work.dueToday.forEach { task ->
            val row = TaskRowModel.of(task, subjects, local)
            SwipeActions(leading = listOf(SwipeAction(l10n("tasks.action.complete"), AppSymbol.completed.rawValue, Color.ink) { actions.completeTask(row.id) })) {
                TaskRowView(row, { actions.openTask(row.id) }, { actions.completeTask(row.id) }, section = TaskSection.today)
            }
        }
        if (work.overdueCount > 0) {
            val hint = l10n("today.tasks.overdue.hint")
            TapRow(actions.showOverdue, Modifier.semantics(mergeDescendants = true) { onClick(hint) { actions.showOverdue(); true } }) {
                Row(Modifier.heightIn(min = 44.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Label(TodayHeroText(model.renderer, FieldVisibility.all).overdue(work.overdueCount), AppSymbol.overdue, Modifier.weight(1f), color = Color.correction)
                    Icon("chevron.forward", font = Font.footnote.semibold(), color = Color.secondary)
                }
            }
        }
    }
}

/** Time, badge, name, room of one lesson. */
@Composable
private fun TodayLessonRow(item: TodayItem.Lesson, visibility: FieldVisibility, hint: String, onOpen: () -> Unit) {
    val model = appModel
    val lesson = item.lesson
    val badges = LocalLessonWork.current.badges(lesson.id)
    val stacked = AdaptiveLayout.isStacked
    val cancelled = lesson.status == ResolvedLesson.Status.cancelled
    val label = LessonAccessibilityLabel.make(lesson, visibility, item.reasons, badges, model.renderer)
    TapRow(onOpen, Modifier.clearAndSetSemantics { contentDescription = label; role = Role.Button; onClick(hint) { onOpen(); true } }) {
        AdaptiveStack(Modifier.heightIn(min = 44.dp).alpha(if (cancelled) .6f else 1f), Alignment.Top, spacing = 12.dp) {
            Text(model.formatter.time(lesson.startTime), if (stacked) Modifier else Modifier.widthIn(min = scaledMetric(48.dp)), TypeScale.detail.timeStyle(), maxLines = 1)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!stacked) SubjectBadge(lesson.subject, size = 28.dp)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(lesson.subject.name, font = TypeScale.detail, strikethrough = cancelled)
                    LessonFieldLinesView(LessonFieldLines.make(lesson, visibility, setOf(LessonField.room, LessonField.building)), quietIcons = true, inList = true)
                    LessonStatusBadgeModel.make(lesson.status, item.reasons)?.let { LessonStatusBadge(it, inList = true) }
                    if (badges != null) LessonWorkBadgeRow(badges, inList = true)
                }
            }
        }
    }
}

@Composable
private fun TodayExamRow(row: ExamRow, onOpen: () -> Unit) {
    val model = appModel
    val visibility = model.database?.let { ExamFacts.visibility(row.exam, it) } ?: FieldVisibility.all
    val label = ExamTexts(model.renderer).accessibilityLabel(row, ExamFacts.of(row.exam, visibility))
    TapRow(onOpen, Modifier.clearAndSetSemantics { contentDescription = label; role = Role.Button; onClick { onOpen(); true } }) {
        AdaptiveStack(Modifier.heightIn(min = 44.dp), spacing = 12.dp) {
            ExamBadge(row.subject, size = 32.dp)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(row.exam.title, font = TypeScale.rowTitle)
                Text(TodayHeroText(model.renderer, FieldVisibility.all).examWhen(row), font = Font.subheadline.monospacedDigit())
            }
        }
    }
}

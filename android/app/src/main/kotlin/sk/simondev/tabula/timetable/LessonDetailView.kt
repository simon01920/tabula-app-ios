package sk.simondev.tabula.timetable

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.absences.LessonAbsenceSection
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.*
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.completeTask
import sk.simondev.tabula.logic.tasks.TaskEdits
import sk.simondev.tabula.logic.tasks.TaskRowModel
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.tasks.TaskDetailView
import sk.simondev.tabula.tasks.TaskRowView
import sk.simondev.tabula.timetable.shared.*

/** One occurrence of a lesson. */
data class LessonDetailTarget(val timetableID: EntityID<Timetable>, val occurrenceID: OccurrenceID, val date: LocalDate) {
    constructor(lesson: ResolvedLesson) : this(lesson.timetableID, lesson.id, lesson.date)
    /** The occurrence of a recurring lesson. */
    constructor(timetableID: EntityID<Timetable>, lessonID: EntityID<Lesson>, date: LocalDate) : this(timetableID, OccurrenceID.lesson(lessonID, date), date)

    companion object
}

/** Set when the detail is shown in the column beside the grid: the tab root presents its sheets, so a resize never closes them. */
class LessonInspector(val close: () -> Unit, val present: (EditorPresentation) -> Unit, val openTask: (EntityID<TaskItem>) -> Unit)

/** Everything about one lesson on one date: when, absence, fields, tasks, what changed, "change for this day". */
@Composable
fun LessonDetailView(target: LessonDetailTarget, inspector: LessonInspector? = null) {
    val model = appModel
    var editor by remember { mutableStateOf<EditorPresentation?>(null) }
    var openTask by remember { mutableStateOf<EntityID<TaskItem>?>(null) }
    val present = { presentation: EditorPresentation? -> if (inspector != null && presentation != null) inspector.present(presentation) else editor = presentation }
    val showTask = { id: EntityID<TaskItem> -> if (inspector != null) inspector.openTask(id) else openTask = id }

    val database = model.database
    val resolver = model.resolver(target.timetableID)
    val detail = remember(database, resolver, target, model.formatter) {
        if (database == null || resolver == null) null else LessonDetailModel.make(target.occurrenceID, target.date, resolver, database, model.formatter)
    }
    // The whole day is indexed, as the matching rule needs.
    val work = remember(database, resolver, target) { resolver?.let { LessonWorkSupport.index(listOf(target.date), it, database)[target.occurrenceID] } ?: LessonWork() }
    val lessonEditor = detail?.lessonID?.let { EditorPresentation.make(EditorContext.RouteID.lesson, EditorContext(target.timetableID, EditorContext.Target.Lesson(it))) }

    NavigationStack {
        NavigationPage(
            l10n("timetable.detail.title"),
            leading = { SheetCloseButton(inspector?.close ?: LocalDismiss.current) },
            trailing = { ToolbarButton(null, l10n("timetable.detail.edit"), { present(lessonEditor) }, enabled = lessonEditor != null) },
        ) {
            if (detail == null || resolver == null) return@NavigationPage ContentUnavailableView(l10n("timetable.detail.missing"), "questionmark.square.dashed")
            Form {
                HeaderSection(detail, resolver.timetable, work)
                WhenSection(detail, resolver.timetable)
                LessonAbsenceSection(detail.lesson)
                if (detail.fields.isNotEmpty()) Section {
                    detail.fields.forEach { line ->
                        LabeledContent(l10n("timetable.detail.field.${line.field.rawValue}"), icon = line.symbolName) {
                            Text(line.text(model.renderer), color = Color.secondary, align = if (AdaptiveLayout.isStacked) TextAlign.Start else TextAlign.End)
                        }
                    }
                }
                TasksSection(target, detail, work, showTask, present)
                if (detail.changes.isNotEmpty()) Section(header = l10n("timetable.detail.changes")) { detail.changes.forEach { ChangeRow(it) } }
                ActionsSection(target, detail, present)
            }
        }
        // Next to the page, so it closes with it.
        Sheet(openTask, { openTask = null }) { TaskDetailView(it) }
    }
    EditorSheet(editor) { editor = null }
}

@Composable
private fun HeaderSection(detail: LessonDetailModel, timetable: Timetable, work: LessonWork) = Section {
    val lesson = detail.lesson
    val badges = work.badges
    val label = LessonAccessibilityLabel.make(lesson, timetable.fieldVisibility, detail.reasons, badges, appModel.renderer)
    Row(
        Modifier.clearAndSetSemantics { contentDescription = label }.fillMaxWidth().padding(vertical = 4.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        SubjectBadge(lesson.subject, size = 52.dp)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(lesson.subject.name, font = Font.title2.semibold(), strikethrough = lesson.status == ResolvedLesson.Status.cancelled)
            LessonStatusBadgeModel.make(lesson.status, detail.reasons)?.let { LessonStatusBadge(it, inList = true) }
            if (badges != null) LessonWorkBadgeRow(badges, inList = true)
        }
    }
}

@Composable
private fun WhenSection(detail: LessonDetailModel, timetable: Timetable) = Section {
    val model = appModel
    val lesson = detail.lesson
    Label(model.formatter.contextualDate(lesson.date, model.today), "calendar")
    TimeRow(detail)
    val number = lesson.periodNumber
    val label = lesson.periodLabel
    if (number != null) Label(model.renderer.format("timetable.detail.period", number), "number")
    else if (!label.isNullOrBlank()) Label(label, "number")
    if (detail.cycleWeeks.isNotEmpty()) {
        val rotation = model.resolver(timetable.id)?.rotation
        val weeks = detail.cycleWeeks.mapNotNull { CycleLabel.week(it, timetable.rotation, rotation?.labelForCycleWeek(it))?.text(model.renderer) }
        Label(model.renderer.format("timetable.detail.weeks", model.formatter.list(weeks)), "repeat")
    }
}

/** The time; a changed one in the change colour with the usual time struck through below it. */
@Composable
private fun TimeRow(detail: LessonDetailModel) {
    val model = appModel
    val range = model.formatter.timeRange(detail.lesson.startTime, detail.lesson.endTime)
    val usual = detail.changes.firstOrNull { it.reason == ModificationReason.timeChanged }?.usualValue
        ?: return Label(range, "clock", font = Font.body.monospacedDigit())
    val sentence = model.renderer.format("timetable.detail.timeChanged.a11y", range, usual)
    Label({ Icon(AppSymbol.timeChanged, color = Color.changed) }, Modifier.clearAndSetSemantics { contentDescription = sentence }) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(range, font = Font.body.monospacedDigit().semibold(), color = Color.changed)
            Text(usual, font = Font.subheadline.monospacedDigit(), color = Color.secondary, strikethrough = true)
        }
    }
}

/** This occurrence's tasks (open, then completed) and "Add homework". */
@Composable
private fun TasksSection(
    target: LessonDetailTarget, detail: LessonDetailModel, work: LessonWork, showTask: (EntityID<TaskItem>) -> Unit, present: (EditorPresentation?) -> Unit,
) = Section(header = l10n("timetable.detail.tasks")) {
    val model = appModel
    val tasks = model.database?.tasks.orEmpty().filter { !it.isDeleted }.associateBy { it.id }
    val subjects = model.database?.subjects.orEmpty().filter { !it.isDeleted }.associateBy { it.id }
    val now = model.calendarContext.local(from = model.now)
    (work.openTaskIDs + work.completedTaskIDs).mapNotNull(tasks::get).forEach { task ->
        TaskRowView(TaskRowModel.of(task, subjects, now), { showTask(task.id) }, {
            model.apply(if (task.isCompleted) DatabaseMutation.upsert(TaskEdits.reopened(task)) else DatabaseMutation.completeTask(task.id, at = model.now))
        })
    }
    val add = EditorPresentation.make(EditorContext.RouteID.newTask, EditorContext(target.timetableID, EditorContext.Target.NewTask(TaskPrefill(detail.lesson))))
    ButtonRow(l10n("timetable.detail.addHomework"), { present(add) }, Modifier.heightIn(min = 74.dp), "plus.circle.fill", add != null)
}

@Composable
private fun ChangeRow(change: LessonChangeLine) =
    // The same symbol as the grid badge and Today.
    Label({ Icon(AppSymbol.change(listOf(change.reason)), color = Color.ink) }, Modifier.semantics(mergeDescendants = true) {}) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(l10n(change.reason.l10nKey), font = Font.body.semibold())
            change.usualValue?.let { Text(appModel.renderer.format("timetable.detail.usually", it), font = Font.subheadline, color = Color.secondary) }
        }
    }

@Composable
private fun ActionsSection(target: LessonDetailTarget, detail: LessonDetailModel, present: (EditorPresentation?) -> Unit) {
    val change = EditorPresentation.make(
        EditorContext.RouteID.dayChange, EditorContext(target.timetableID, EditorContext.Target.DayChange(target.date, target.occurrenceID, detail.lessonID)),
    )
    Section(footer = if (detail.lessonID == null) l10n("timetable.detail.oneOffFooter") else null) {
        ButtonRow(l10n("timetable.detail.changeDay"), { present(change) }, icon = "calendar.badge.exclamationmark", enabled = change != null)
    }
}

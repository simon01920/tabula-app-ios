package sk.simondev.tabula.exams

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.study.StudyPlanOptions
import sk.simondev.tabula.core.study.StudySession
import sk.simondev.tabula.design.*
import sk.simondev.tabula.editors.ApplyResultSection
import sk.simondev.tabula.editors.TimeRow
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.exams.StudyPlanDraft
import sk.simondev.tabula.logic.exams.StudySessions
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.completeTask
import sk.simondev.tabula.logic.state.setStudyPlan
import sk.simondev.tabula.logic.tasks.TaskEdits
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.state.ApplyOrigin
import sk.simondev.tabula.state.ApplyResult
import sk.simondev.tabula.tasks.TaskCompletionControl

// Revision: the section of an upcoming exam's detail and the "Plan Revision" sheet with its live preview. Sessions are tasks,
// so ticking one goes through the normal completion mutation (reminders follow). Logic: `StudyPlanDraft` / `StudySessions`.

/** The stored sessions with their tick, and "Plan Revision" / "Change Plan". */
@Composable
fun RevisionSection(exam: Exam, plan: () -> Unit) {
    val model = appModel
    val database = model.database ?: return
    val rows = StudySessions.rows(exam.id, database, model.calendarContext.local(model.now), model.renderer)
    if (exam.date <= model.today && rows.isEmpty()) return

    fun toggle(id: EntityID<TaskItem>?) {
        if (model.isReadOnly) return
        val task = model.database?.tasks?.firstOrNull { it.id == id && !it.isDeleted } ?: return
        model.apply(if (task.isCompleted) DatabaseMutation.upsert(TaskEdits.reopened(task)) else DatabaseMutation.completeTask(task.id, at = model.now))
    }
    Section(header = l10n("exams.revision.title"), footer = if (rows.isEmpty()) l10n("exams.revision.empty") else null) {
        for (row in rows) key(row.id) {
            Row(
                Modifier.fillMaxWidth().clearAndSetSemantics {
                    contentDescription = row.accessibilityLabel
                    role = Role.Button
                    onClick { toggle(row.taskID); true }
                },
                Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
            ) {
                Disabled(model.isReadOnly) { TaskCompletionControl(row.isCompleted, { toggle(row.taskID) }) }
                StudySessionText(row, Modifier.weight(1f))
            }
        }
        ButtonRow(
            l10n(if (rows.any { !it.isCompleted }) "exams.revision.change" else "exams.revision.plan"), plan, Modifier.heightIn(min = 44.dp),
            icon = AppSymbol.study.rawValue, enabled = !model.isReadOnly && exam.date > model.today,
        )
    }
}

/** Topic, then date and time range. Overdue has its icon, not only the colour. */
@Composable
private fun StudySessionText(row: StudySessions.Row, modifier: Modifier = Modifier) =
    Column(modifier.fillMaxWidth().heightIn(min = 44.dp), Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
        Text(row.title, color = if (row.isCompleted) Color.secondary else Color.primary, strikethrough = row.isCompleted)
        val color = if (row.isOverdue) Color.correction else Color.secondary
        Styled(Font.subheadline, color) {
            Label(icon = { Icon((if (row.isOverdue) AppSymbol.overdue else AppSymbol.time).rawValue, color = color) }) {
                // Two texts, so a large size wraps between them.
                AdaptiveStack(spacing = 8.dp) {
                    Text(row.dateText)
                    Text(row.timeText, font = Font.subheadline.monospacedDigit())
                }
            }
        }
    }

/** "Plan Revision": options, live preview (swipe removes a session) and "Add N Sessions". */
@Composable
fun StudyPlanSheet(examID: EntityID<Exam>) {
    val model = appModel
    val dismiss = LocalDismiss.current
    val exam = model.database?.exams?.firstOrNull { it.id == examID && !it.isDeleted }
    // Built once (the free time is resolved there).
    val initial = remember(model.database == null) {
        val database = model.database
        if (database == null || exam == null) null
        else StudyPlanDraft.of(exam, database, ScheduleResolver.all(database, model.calendarContext), model.calendarContext.local(model.now))
    }
    var edited by remember { mutableStateOf<StudyPlanDraft?>(null) }
    // Sessions swiped away; a changed option starts over.
    var removed by remember { mutableStateOf(emptySet<StudySession>()) }
    var failure by remember { mutableStateOf<ApplyResult?>(null) }
    var added by remember { mutableStateOf(false) }
    val draft = edited ?: initial
    val plan = remember(draft) { draft?.plan }
    val preview = if (plan == null) emptyList() else plan.sessions.zip(StudySessions.rows(plan, model.renderer)).filter { it.first !in removed }

    fun add() {
        // A second tap while the sheet closes would replace the plan again.
        if (added) return
        val result = model.apply(DatabaseMutation.setStudyPlan(examID, preview.map { it.first }), ApplyOrigin.userSave)
        if (result is ApplyResult.Applied) { added = true; dismiss() } else failure = result
    }
    NavigationStack {
        NavigationPage(
            l10n(if (draft?.replacesPlan == true) "exams.revision.change" else "exams.revision.plan"),
            leading = { ToolbarButton(null, l10n("editor.common.cancel"), dismiss) },
            bottomBar = if (draft == null) null else ({
                Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Button(::add, Modifier.fillMaxWidth().heightIn(min = 50.dp), ButtonStyle.BorderedProminent, enabled = preview.isNotEmpty() && !model.isReadOnly) {
                        Text(model.renderer.format("exams.revision.add", preview.size))
                    }
                }
            }),
        ) {
            when {
                draft != null && plan != null -> Form {
                    failure?.let { ApplyResultSection(it) }
                    Options(draft) { edited = draft.copy(options = it); removed = emptySet() }
                    Section(header = l10n("exams.revision.preview"), footer = l10n("exams.revision.footer")) {
                        if (plan.sessions.isEmpty()) Text(l10n("exams.revision.noTime"), color = Color.secondary)
                        val remove = l10n("exams.revision.remove")
                        for ((session, row) in preview) key(session) {
                            SwipeActions(
                                trailing = listOf(SwipeAction(remove, AppSymbol.delete.rawValue, Color.red) { removed = removed + session }),
                                trailingFullSwipe = true, padded = true,
                            ) { StudySessionText(row, Modifier.clearAndSetSemantics { contentDescription = row.accessibilityLabel }) }
                        }
                        // Said plainly: some requested sessions found no place.
                        if (plan.unplacedCount > 0 && plan.sessions.isNotEmpty()) {
                            Label(model.renderer.format("exams.revision.unplaced", plan.unplacedCount), AppSymbol.warning, font = Font.footnote)
                        }
                    }
                }
                exam == null -> ContentUnavailableView(l10n("exams.detail.missing"), "graduationcap")
                else -> Box(Modifier.fillMaxSize(), Alignment.Center) { ProgressView() }
            }
        }
    }
}

@Composable
private fun Options(draft: StudyPlanDraft, change: (StudyPlanOptions) -> Unit) {
    val renderer = appModel.renderer
    val options = draft.options
    Section {
        val sessions = renderer.format("exams.revision.sessions", options.sessionCount)
        Stepper(
            { change(options.copy(sessionCount = options.sessionCount - 1)) }, { change(options.copy(sessionCount = options.sessionCount + 1)) },
            canDecrement = options.sessionCount > StudyPlanOptions.sessionCounts.first, canIncrement = options.sessionCount < StudyPlanOptions.sessionCounts.last,
            valueText = sessions,
        ) { Text(sessions) }
        val lengths = StudyPlanOptions.minuteChoices.associateWith { renderer.format("exams.revision.minutes", it) }
        MenuPicker(l10n("exams.revision.length"), StudyPlanOptions.minuteChoices, options.minutes, { change(options.copy(minutes = it)) }) { lengths.getValue(it) }
    }
    Section(header = l10n("exams.revision.when")) {
        Toggle(l10n("exams.revision.freePeriods"), options.usesFreePeriods, { change(options.copy(usesFreePeriods = it)) })
        Toggle(l10n("exams.revision.afterSchool"), options.usesAfterSchool, { change(options.copy(usesAfterSchool = it)) })
        Toggle(l10n("exams.revision.daysOff"), options.usesDaysOff, { change(options.copy(usesDaysOff = it)) })
        TimeRow(l10n("exams.revision.latestEnd"), options.latestEnd, { change(options.copy(latestEnd = it)) })
    }
}

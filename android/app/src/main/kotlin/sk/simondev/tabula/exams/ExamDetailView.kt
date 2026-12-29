package sk.simondev.tabula.exams

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.appshell.ClosesForDeepLink
import sk.simondev.tabula.appshell.LocalLayoutWidth
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.grades.GradeEditorTarget
import sk.simondev.tabula.logic.exams.*
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.tasks.DetailPane

// Read-only exam detail: countdown, subject, type, date, time, room / building (per the timetable's field visibility; empty =
// absent), topics, notes, mark done / not done and Edit. Used pushed from the Exams tab and as the notification deep-link sheet
// (`ExamDetailSheet`). Topics have no per-topic done state, so they are a plain bulleted list.

/** The sheet form of the detail (deep link / route): its own stack and a close button. */
@Composable
fun ExamDetailSheet(examID: EntityID<Exam>) {
    NavigationStack { ExamDetailContent(examID) }
}

/** [pane] and [present]: set by the Exams tab, which then presents the editor, plan and grade sheets; null in the deep-link sheet. */
@Composable
fun ExamDetailContent(examID: EntityID<Exam>, pane: DetailPane? = null, present: ((ExamsSheet) -> Unit)? = null) {
    val model = appModel
    val dismiss = LocalDismiss.current
    var sheet by remember { mutableStateOf<ExamsSheet?>(null) }
    val show: (ExamsSheet) -> Unit = present ?: { sheet = it }
    val editing = sheet is ExamsSheet.Exam
    val exam = model.database?.exams?.firstOrNull { it.id == examID && !it.isDeleted }
    // Deleted from the editor: leave the detail (pop / dismiss) instead of showing an empty page.
    var existed by remember { mutableStateOf(exam != null) }
    LaunchedEffect(exam == null, editing) {
        if (exam != null) existed = true
        else if (existed && !editing) { if (pane != null) pane.close() else dismiss() }
    }

    NavigationPage(
        l10n("exams.detail.title"),
        leading = if (pane == null) ({ SheetCloseButton(dismiss) }) else null,
        hidesBack = pane != null && LocalLayoutWidth.current.showsSplit,
        trailing = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                ToolbarButton(null, l10n("exams.action.edit"), { if (pane != null) pane.edit() else show(ExamsSheet.Exam(ExamEditorTarget.Existing(examID))) }, enabled = exam != null)
                if (exam != null && !exam.isCompleted && !ExamActions.completion(exam, model).isPrimaryButton) {
                    val toHistory = l10n("exams.action.moveToHistory")
                    ToolbarMenu("archivebox", l10n("exams.action.more")) {
                        MenuItem(toHistory, "checkmark.circle.fill") { ExamActions.markDone(exam.id, model) }
                    }
                }
            }
        },
    ) {
        if (exam == null) ContentUnavailableView(l10n("exams.detail.missing"), "graduationcap")
        else Detail(exam, show)
    }
    Sheet(sheet, { sheet = null }) { ExamsSheetView(it) }
    ClosesForDeepLink { sheet = null }
}

@Composable
private fun Detail(exam: Exam, show: (ExamsSheet) -> Unit) {
    val model = appModel
    val database = model.database
    val texts = ExamTexts(model.renderer)
    val facts = ExamFacts.of(exam, database?.let { ExamFacts.visibility(exam, it) } ?: FieldVisibility.all)
    val subject = database?.subjects?.firstOrNull { it.id == exam.subjectID && !it.isDeleted }?.let(::SubjectSummary)
    val row = ExamRow(exam, subject, model.today)
    Form {
        Section {
            val spoken = texts.accessibilityLabel(row, facts)
            Box(Modifier.clearAndSetSemantics { contentDescription = spoken }) {
                AdaptiveStack(horizontalAlignment = Alignment.Top, spacing = 12.dp) {
                    ExamBadge(subject, size = 44.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(exam.title, font = Font.title2.semibold())
                        val tint = if (exam.isCompleted) Color.secondary else row.urgency.tint
                        Label(icon = { Icon(if (exam.isCompleted) "checkmark.circle.fill" else row.urgency.symbolName, color = tint) }) {
                            Text(if (exam.isCompleted) l10n("exams.status.done") else texts.`when`(row.`when`), font = Font.headline)
                        }
                    }
                }
            }
        }
        Section {
            LabeledContent(l10n("exams.detail.date"), model.formatter.contextualDate(exam.date, model.today))
            texts.time(exam)?.let { LabeledContent(l10n("exams.detail.time"), it) }
            LabeledContent(l10n("exams.detail.kind"), texts.kind(exam.kind))
            subject?.let { LabeledContent(l10n("exams.detail.subject"), it.name) }
            facts.room?.let { LabeledContent(l10n("exams.detail.room"), it) }
            facts.building?.let { LabeledContent(l10n("exams.detail.building"), it) }
        }
        if (facts.topics.isNotEmpty()) Section(header = l10n("exams.detail.topics")) {
            for (topic in facts.topics) Label(icon = { Icon("circle.fill", size = 6.dp, color = Color.secondary) }) { Text(topic) }
        }
        facts.notes?.let { notes -> Section(header = l10n("exams.detail.notes")) { Text(notes) } }
        if (!exam.isCompleted && exam.date >= model.today) RevisionSection(exam) { show(ExamsSheet.Plan(exam.id)) }
        if (exam.isCompleted || exam.date < model.today) Section {
            ButtonRow(
                l10n("grades.add"), { show(ExamsSheet.Grade(GradeEditorTarget.New(exam = exam.id))) }, Modifier.heightIn(min = 44.dp),
                icon = AppSymbol.grade.rawValue, enabled = !model.isReadOnly,
            )
        }
        // "I've Taken This Exam" only from the exam date on; before that "Move to History" is in the toolbar menu.
        if (exam.isCompleted) Section {
            ButtonRow(l10n("exams.action.markNotDone"), { ExamActions.reopen(exam.id, model) }, Modifier.heightIn(min = 44.dp), centered = true)
        } else if (ExamActions.completion(exam, model).isPrimaryButton) Section {
            ButtonRow(l10n("exams.action.takenIt"), { ExamActions.markDone(exam.id, model) }, Modifier.heightIn(min = 44.dp), centered = true)
        }
    }
}

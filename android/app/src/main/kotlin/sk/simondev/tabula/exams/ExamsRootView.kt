package sk.simondev.tabula.exams

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.appshell.ClosesForDeepLink
import sk.simondev.tabula.appshell.LocalLayoutWidth
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.GradePeriod
import sk.simondev.tabula.design.*
import sk.simondev.tabula.editors.SubjectEditorView
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.grades.GradeEditorTarget
import sk.simondev.tabula.grades.GradeEditorView
import sk.simondev.tabula.grades.GradeSubjectView
import sk.simondev.tabula.grades.GradesLinkRow
import sk.simondev.tabula.grades.GradesView
import sk.simondev.tabula.logic.exams.*
import sk.simondev.tabula.tasks.DetailPane

// The Exams tab: Upcoming (the next exam as a big countdown card, then exam periods and weeks) and History (past or completed
// exams, with "mark done"), an empty state, and "+" for the editor. Tapping an exam pushes the detail; the same detail is the
// notification deep-link sheet (`exams.detail`).

/** The two views of the tab. */
enum class ExamSegment { upcoming, history;
    val titleKey: String get() = "exams.segment.$name"
}

/** What the editor sheet opens. */
sealed interface ExamEditorTarget {
    data object New : ExamEditorTarget
    data class Existing(val id: EntityID<Exam>) : ExamEditorTarget
}

/** What the tab pushes (in the split layout: the detail column's stack). */
sealed interface ExamsPage {
    data class Exam(val id: EntityID<sk.simondev.tabula.core.model.Exam>) : ExamsPage
    data object Grades : ExamsPage
    data class GradeSubject(val subject: EntityID<Subject>, val period: GradePeriod) : ExamsPage
}

/** The tab's sheets. */
sealed interface ExamsSheet {
    data class Exam(val target: ExamEditorTarget) : ExamsSheet
    data class Grade(val target: GradeEditorTarget) : ExamsSheet
    data class Plan(val id: EntityID<sk.simondev.tabula.core.model.Exam>) : ExamsSheet
    /** The subject editor (credits on the grade subject page). */
    data class Subject(val id: EntityID<sk.simondev.tabula.core.model.Subject>) : ExamsSheet
}

@Composable
fun ExamsSheetView(sheet: ExamsSheet) = when (sheet) {
    is ExamsSheet.Exam -> ExamEditorView(sheet.target)
    is ExamsSheet.Grade -> GradeEditorView(sheet.target)
    is ExamsSheet.Plan -> StudyPlanSheet(sheet.id)
    is ExamsSheet.Subject -> SubjectEditorView(sheet.id)
}

/** [initialPath]: pages to open on appearing (screenshot routes). */
@Composable
fun ExamsRootView(initialSegment: ExamSegment = ExamSegment.upcoming, initialPath: List<ExamsPage> = emptyList()) {
    val model = appModel
    val splits = LocalLayoutWidth.current.showsSplit
    var chosenSegment by remember { mutableStateOf<ExamSegment?>(null) }
    var sheet by remember { mutableStateOf<ExamsSheet?>(null) }
    // The pushed pages. In the split layout the same path is the detail column's stack, so a resize keeps the open page.
    var path by remember { mutableStateOf(initialPath) }
    val segment = chosenSegment ?: initialSegment
    val list = model.database?.let { ExamListModel.make(it, model.today, model.calendarContext) }
    val present: (ExamsSheet) -> Unit = { sheet = it }
    // Replaces the detail column when side by side, else pushes.
    val open: (ExamsPage) -> Unit = { path = if (splits) listOf(it) else path + it }
    val destination: @Composable (ExamsPage) -> Unit = { page ->
        when (page) {
            is ExamsPage.Exam -> ExamDetailContent(page.id, DetailPane(close = { path = emptyList() }, edit = { sheet = ExamsSheet.Exam(ExamEditorTarget.Existing(page.id)) }), present)
            // In the split view's detail column Grades replaces the placeholder: no Back to an empty page.
            ExamsPage.Grades -> GradesView(present, { subject, period -> path = path + ExamsPage.GradeSubject(subject, period) }, hidesBack = splits)
            is ExamsPage.GradeSubject -> GradeSubjectView(page.subject, page.period, present)
        }
    }

    val page: @Composable () -> Unit = {
        NavigationPage(
            l10n("exams.title"), TitleMode.Large,
            trailing = { ToolbarButton("plus", l10n("exams.add"), { sheet = ExamsSheet.Exam(ExamEditorTarget.New) }) },
        ) {
            // Always a list: "Grades" is the first row, also without exams.
            Form {
                Section {
                    GradesLinkRow(
                        { open(ExamsPage.Grades) },
                        if (splits && path.firstOrNull() == ExamsPage.Grades) Modifier.listRowBackground(Color.systemGray5) else Modifier,
                    )
                }
                if (list != null && !list.isEmpty) {
                    SegmentSection(segment) { chosenSegment = it }
                    val selected = if (splits) (path.lastOrNull() as? ExamsPage.Exam)?.id else null
                    if (segment == ExamSegment.upcoming) Upcoming(list, selected) { open(ExamsPage.Exam(it)) }
                    else History(list, selected) { open(ExamsPage.Exam(it)) }
                } else {
                    Section(background = Color.Transparent) {
                        EmptyRow("exams.empty.title", "graduationcap", "exams.empty.detail")
                        Box(Modifier.fillMaxWidth().padding(bottom = 16.dp), Alignment.Center) {
                            Button({ sheet = ExamsSheet.Exam(ExamEditorTarget.New) }, style = ButtonStyle.BorderedProminent) {
                                Box(Modifier.heightIn(min = 44.dp), Alignment.Center) { Text(l10n("exams.add")) }
                            }
                        }
                    }
                }
            }
        }
    }

    if (splits) {
        SplitView({ NavigationStack { page() } }, {
            // Another row of the list replaces the column's stack.
            key(path.firstOrNull()) {
                NavigationStack(path, { path = it }, destination) { ContentUnavailableView(l10n("exams.split.placeholder"), "graduationcap") }
            }
        })
    } else {
        NavigationStack(path, { path = it }, destination) { page() }
    }
    Sheet(sheet, { sheet = null }) { ExamsSheetView(it) }
    ClosesForDeepLink { sheet = null }
}

@Composable
private fun SegmentSection(segment: ExamSegment, choose: (ExamSegment) -> Unit) {
    val titles = ExamSegment.entries.associateWith { l10n(it.titleKey) }
    if (AdaptiveLayout.isStacked) {
        // At accessibility sizes the two choices are full-width rows, which wrap any translation.
        Section(header = l10n("exams.segment.label")) {
            for (option in ExamSegment.entries) CheckRow(segment == option, { choose(option) }) { Text(titles.getValue(option)) }
        }
    } else {
        Section(background = Color.Transparent) {
            SegmentedPicker(ExamSegment.entries, segment, choose, Modifier.listRowInsets(PaddingValues(vertical = 4.dp))) { titles.getValue(it) }
        }
    }
}

@Composable
private fun Upcoming(list: ExamListModel, selected: EntityID<Exam>?, open: (EntityID<Exam>) -> Unit) {
    val texts = ExamTexts(appModel.renderer)
    val next = list.next
    if (next == null) {
        Section(background = Color.Transparent) { EmptyRow("exams.empty.upcoming.title", "graduationcap", "exams.empty.upcoming.detail") }
        return
    }
    Section(header = l10n("exams.next.title"), background = Color.Transparent) {
        SwipeActions(trailing = listOf(doneAction(next))) {
            // The whole card is the control, with the chevron inside it. The page colour under it hides the swipe row's card fill.
            TapRow({ open(next.id) }, insets = PaddingValues(0.dp)) {
                Box(Modifier.background(Surface.page).padding(vertical = 4.dp)) { ExamFeaturedCard(next, facts(next.exam), texts) }
            }
        }
    }
    for (period in list.periods) key(period.id) {
        Section(headerContent = { ExamPeriodHeader(period, texts) }) {
            for (row in period.rows) key(row.id) { UpcomingRow(row, texts, selected, open) }
        }
    }
    for (week in list.weeks) key(week.weekStart) {
        Section(header = texts.weekTitle(week.label)) {
            for (row in week.rows) key(row.id) { UpcomingRow(row, texts, selected, open) }
        }
    }
}

@Composable
private fun UpcomingRow(row: ExamRow, texts: ExamTexts, selected: EntityID<Exam>?, open: (EntityID<Exam>) -> Unit) {
    SwipeActions(if (row.id == selected) Modifier.listRowBackground(Color.systemGray5) else Modifier, trailing = listOf(doneAction(row))) {
        NavigationRow({ open(row.id) }) { ExamRowView(row, facts(row.exam), texts) }
    }
}

@Composable
private fun History(list: ExamListModel, selected: EntityID<Exam>?, open: (EntityID<Exam>) -> Unit) {
    val model = appModel
    val texts = ExamTexts(model.renderer)
    if (list.history.isEmpty()) {
        Section(background = Color.Transparent) { EmptyRow("exams.empty.history.title", "clock.arrow.circlepath", "exams.empty.history.detail") }
        return
    }
    Section {
        for (row in list.history) key(row.id) {
            val action = if (!row.exam.isCompleted) doneAction(row)
            else SwipeAction(l10n("exams.action.markNotDone"), "arrow.uturn.backward", Color.secondary) { ExamActions.reopen(row.id, model) }
            SwipeActions(if (row.id == selected) Modifier.listRowBackground(Color.systemGray5) else Modifier, trailing = listOf(action)) {
                NavigationRow({ open(row.id) }) { ExamRowView(row, facts(row.exam), texts) }
            }
        }
    }
}

@Composable
private fun doneAction(row: ExamRow): SwipeAction {
    val model = appModel
    return SwipeAction(l10n(ExamActions.completion(row.exam, model).l10nKey), "checkmark.circle.fill", Color.ink) { ExamActions.markDone(row.id, model) }
}

@Composable
private fun facts(exam: Exam): ExamFacts =
    ExamFacts.of(exam, appModel.database?.let { ExamFacts.visibility(exam, it) } ?: FieldVisibility.all)

/** `ContentUnavailableView` as a list row (the design one fills a page and scrolls itself). */
@Composable
private fun EmptyRow(titleKey: String, icon: String, detailKey: String) =
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Icon(icon, font = Font.largeTitle, scale = 1.4f, color = Color.secondary)
        Spacer(Modifier.height(16.dp))
        Text(l10n(titleKey), font = Font.title2.bold(), align = TextAlign.Center)
        Text(l10n(detailKey), Modifier.padding(top = 6.dp), Font.subheadline, Color.secondary, TextAlign.Center)
    }

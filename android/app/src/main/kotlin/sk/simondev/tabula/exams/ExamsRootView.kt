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
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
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

/** [initialSelection]: an exam to open on appearing (route `exams.selected`). */
@Composable
fun ExamsRootView(initialSegment: ExamSegment = ExamSegment.upcoming, initialSelection: EntityID<Exam>? = null) {
    val model = appModel
    val splits = LocalLayoutWidth.current.showsSplit
    var chosenSegment by remember { mutableStateOf<ExamSegment?>(null) }
    var editor by remember { mutableStateOf<ExamEditorTarget?>(null) }
    // The open exam: pushed when narrow, in the detail column when wide, so a resize keeps it.
    var openID by remember { mutableStateOf(initialSelection) }
    val segment = chosenSegment ?: initialSegment
    val list = model.database?.let { ExamListModel.make(it, model.today, model.calendarContext) }
    val detail: @Composable (EntityID<Exam>) -> Unit = { id ->
        ExamDetailContent(id, DetailPane(close = { openID = null }, edit = { editor = ExamEditorTarget.Existing(id) }))
    }

    val page: @Composable () -> Unit = {
        NavigationPage(
            l10n("exams.title"), TitleMode.Large,
            trailing = { ToolbarButton("plus", l10n("exams.add"), { editor = ExamEditorTarget.New }) },
        ) {
            if (list == null || list.isEmpty) {
                ContentUnavailableView(l10n("exams.empty.title"), "graduationcap", description = l10n("exams.empty.detail")) {
                    Button({ editor = ExamEditorTarget.New }, style = ButtonStyle.BorderedProminent) {
                        Box(Modifier.heightIn(min = 44.dp), Alignment.Center) { Text(l10n("exams.add")) }
                    }
                }
            } else {
                Form {
                    SegmentSection(segment) { chosenSegment = it }
                    val selected = if (splits) openID else null
                    if (segment == ExamSegment.upcoming) Upcoming(list, selected) { openID = it }
                    else History(list, selected) { openID = it }
                }
            }
        }
    }

    if (splits) {
        SplitView({ NavigationStack { page() } }, {
            val id = openID
            NavigationStack {
                if (id != null) key(id) { detail(id) }
                else ContentUnavailableView(l10n("exams.split.placeholder"), "graduationcap")
            }
        })
    } else {
        NavigationStack {
            page()
            NavigationDestination(openID, { openID = null }) { detail(it) }
        }
    }
    Sheet(editor, { editor = null }) { ExamEditorView(it) }
    ClosesForDeepLink { editor = null }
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

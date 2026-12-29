package sk.simondev.tabula.exams

import androidx.compose.runtime.Composable
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.environment.appNavigation
import sk.simondev.tabula.logic.exams.ExamListModel
import sk.simondev.tabula.logic.exams.StudySessions
import sk.simondev.tabula.logic.reminders.ItemLink
import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.routing.RoutePlacement
import sk.simondev.tabula.routing.RouteProvider
import sk.simondev.tabula.state.AppModel

// Launch routes of the Exams feature, ids as in `ExamsRoutes.swift`. `exams.detail` is also the notification deep-link target.

object ExamsRoutes : RouteProvider {
    private fun tab(id: String, view: @Composable () -> Unit) = AppRoute(id, RoutePlacement.TabRoot(AppTab.exams), view)
    private fun sheet(id: String, view: @Composable () -> Unit) = AppRoute(id, RoutePlacement.Sheet(AppTab.exams), view)

    override val routes = listOf(
        tab("exams") { ExamsRootView() },
        tab("exams.history") { ExamsRootView(initialSegment = ExamSegment.history) },
        sheet("exams.detail") { ExamDetailRouteView() },
        sheet("exams.editor") { ExamEditorView(sampleExam(appModel)?.let { ExamEditorTarget.Existing(it) } ?: ExamEditorTarget.New) },
        sheet("exams.editor-new") { ExamEditorView(ExamEditorTarget.New) },
        tab("exams.selected") { ExamsRootView(initialPath = listOfNotNull(sampleExam(appModel)?.let { ExamsPage.Exam(it) })) },
        sheet("exams.plan-revision") { plannedExam(appModel)?.let { StudyPlanSheet(it) } ?: EmptyExamRoute() },
    )
}

/** Seed data for the launch routes: the next upcoming exam, else the first exam of any kind. */
private fun sampleExam(model: AppModel) = model.database?.let { database ->
    val list = ExamListModel.make(database, model.today, model.calendarContext)
    list.next?.id ?: list.history.firstOrNull()?.id
}

/** The first upcoming exam with a revision plan (`exams.detail`, `exams.plan-revision`), else [sampleExam]. */
private fun plannedExam(model: AppModel) = model.database?.let { database ->
    database.exams.filter { !it.isDeleted && !it.isCompleted && it.date > model.today }.sortedWith(compareBy({ it.date }, { it.id }))
        .firstOrNull { StudySessions.tasks(it.id, database).isNotEmpty() }?.id
} ?: sampleExam(model)

/** The deep-linked exam, else a sample exam from the seed (screenshots), else an empty state. */
@Composable
private fun ExamDetailRouteView() {
    val id = (appNavigation.presentedItem as? ItemLink.Exam)?.id ?: plannedExam(appModel)
    if (id != null) ExamDetailSheet(id) else EmptyExamRoute()
}

@Composable
private fun EmptyExamRoute() {
    val dismiss = LocalDismiss.current
    NavigationStack {
        NavigationPage("", leading = { SheetCloseButton(dismiss) }) {
            ContentUnavailableView(l10n("exams.empty.title"), "graduationcap", description = l10n("exams.empty.detail"))
        }
    }
}

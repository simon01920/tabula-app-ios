package sk.simondev.tabula.grades

import androidx.compose.runtime.Composable
import sk.simondev.tabula.editors.SubjectEditorView
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.exams.ExamsPage
import sk.simondev.tabula.exams.ExamsRootView
import sk.simondev.tabula.logic.grades.GradesModel
import sk.simondev.tabula.logic.grades.SubjectGradesModel
import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.routing.RoutePlacement
import sk.simondev.tabula.routing.RouteProvider
import sk.simondev.tabula.state.AppModel

// Launch routes of the grades, ids as in `GradesRoutes.swift`. The seeds `secondary` and `university` have grades.

object GradesRoutes : RouteProvider {
    override val routes = listOf(
        AppRoute("grades", RoutePlacement.TabRoot(AppTab.exams)) { ExamsRootView(initialPath = listOf(ExamsPage.Grades)) },
        AppRoute("grades.subject", RoutePlacement.TabRoot(AppTab.exams)) { GradeSubjectRouteView() },
        AppRoute("grades.editor", RoutePlacement.Sheet(AppTab.exams)) { GradeEditorRouteView() },
        AppRoute("grades.subject-editor", RoutePlacement.Sheet(AppTab.exams)) { SubjectEditorView(sample(appModel)?.first?.subject) },
    )
}

/** The subject of the active timetable with the most grades in the shown period (the first of them), with its newest grade. */
private fun sample(model: AppModel): Pair<ExamsPage.GradeSubject, SubjectGradesModel>? {
    val database = model.database ?: return null
    val timetable = model.activeTimetable ?: return null
    val grades = GradesModel.make(database, timetable.id, model.today, model.renderer)
    return grades.rows.mapNotNull { row -> database.subjects.firstOrNull { it.id == row.subject.id } }
        .map { ExamsPage.GradeSubject(it.id, grades.period) to SubjectGradesModel.make(database, it, grades.period, model.today, model.renderer) }
        .maxByOrNull { it.second.rows.size }
}

@Composable
private fun GradeSubjectRouteView() =
    ExamsRootView(initialPath = listOfNotNull(ExamsPage.Grades, sample(appModel)?.first))

@Composable
private fun GradeEditorRouteView() {
    val grade = sample(appModel)?.second?.rows?.firstOrNull()
    GradeEditorView(if (grade != null) GradeEditorTarget.Existing(grade.id) else GradeEditorTarget.New())
}

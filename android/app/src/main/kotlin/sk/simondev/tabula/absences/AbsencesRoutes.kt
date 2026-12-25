package sk.simondev.tabula.absences

import androidx.compose.runtime.Composable
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.schedule.AbsenceCounter
import sk.simondev.tabula.core.schedule.AbsenceGroup
import sk.simondev.tabula.design.ContentUnavailableView
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.design.l10n
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.AbsencePresentation
import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.routing.RoutePlacement
import sk.simondev.tabula.routing.RouteProvider

/** Settings › Absences itself is `settings.absences` (SettingsRoutes). Use these with the `university` seed: its sample has missed lessons. */
object AbsencesRoutes : RouteProvider {
    override val routes = listOf(
        AppRoute("absences.summary", RoutePlacement.TabRoot(AppTab.settings)) { SampleCourse { group, id -> NavigationStack { AbsenceGroupView(group, id) } } },
        AppRoute("absences.add-missed", RoutePlacement.Sheet(AppTab.settings)) { SampleCourse { group, id -> AddMissedLessonSheet(group, id) } },
    )
}

/** The most urgent course of the active timetable. */
@Composable
private fun SampleCourse(content: @Composable (AbsenceGroup, EntityID<Timetable>) -> Unit) {
    val model = appModel
    val database = model.database
    val timetable = model.activeTimetable
    val group = if (database == null || timetable == null) null else AbsencePresentation.sortedByUrgency(
        AbsenceCounter.summary(timetable.id, database, model.today, model.calendarContext).groups, AbsencePresentation.subjectsByID(database.subjects), model.formatter.locale,
    ).firstOrNull()?.group
    if (group != null && timetable != null) content(group, timetable.id) else ContentUnavailableView(l10n("timetable.route.nothingToShow"), "tray")
}

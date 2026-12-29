package sk.simondev.tabula.routing

import android.util.Log
import sk.simondev.tabula.BuildConfig
import sk.simondev.tabula.absences.AbsencesRoutes
import sk.simondev.tabula.debug.debugRoutes
import sk.simondev.tabula.debug.debugScreens
import sk.simondev.tabula.editors.EditorRoutes
import sk.simondev.tabula.exams.ExamsRoutes
import sk.simondev.tabula.grades.GradesRoutes
import sk.simondev.tabula.imports.ImportRoutes
import sk.simondev.tabula.logic.routing.RouteTable
import sk.simondev.tabula.onboarding.OnboardingRoutes
import sk.simondev.tabula.settings.SettingsRoutes
import sk.simondev.tabula.sharing.SharingRoutes
import sk.simondev.tabula.tasks.TasksRoutes
import sk.simondev.tabula.timetable.TimetableRoutes
import sk.simondev.tabula.today.TodayRoutes

object RouteRegistry {
    private val providers: List<RouteProvider> = listOf(
        OnboardingRoutes, TodayRoutes, TimetableRoutes, EditorRoutes, TasksRoutes, ExamsRoutes, SettingsRoutes, SharingRoutes, ImportRoutes, AbsencesRoutes, GradesRoutes,
    )

    /** All routes in registration order (the first registration of an id wins). */
    val routes: List<AppRoute> by lazy { providers.flatMap { it.routes } + debugRoutes + debugScreens.map { (id, view) -> AppRoute(id, RoutePlacement.Standalone, view) } }

    /** The route with [id], e.g. a deep link's `tasks.detail`; null while no feature registered it. */
    fun route(id: String): AppRoute? = routes.firstOrNull { it.id == id }

    /** Resolves the launch extra `TabulaScreen`. */
    fun resolve(requested: String?): LaunchRoute {
        // A normal start needs no route, so it does not pay for the table; tests and debug starts check it.
        if (requested == null && !BuildConfig.DEBUG) return LaunchRoute(null, RouteTable.Resolution.None)
        val table = RouteTable(routes.map { it.id })
        check(table.problems.isEmpty()) { "route registry: ${table.problems}" }
        val resolution = table.resolve(requested)
        if (resolution is RouteTable.Resolution.Unknown) Log.w("Tabula", RouteTable.summary(resolution))
        return LaunchRoute((resolution as? RouteTable.Resolution.Matched)?.let { routes[it.position] }, resolution)
    }
}

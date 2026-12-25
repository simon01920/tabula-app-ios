package sk.simondev.tabula.timetable

import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.routing.RoutePlacement
import sk.simondev.tabula.routing.RouteProvider

object TimetableRoutes : RouteProvider {
    private val tab = RoutePlacement.TabRoot(AppTab.timetable)
    override val routes = listOf(
        AppRoute("timetable", tab) { TimetableRootView() },
    )
}

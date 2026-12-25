package sk.simondev.tabula.sharing

import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.routing.RoutePlacement
import sk.simondev.tabula.routing.RouteProvider

object SharingRoutes : RouteProvider {
    override val routes = listOf(
        AppRoute("share.sheet", RoutePlacement.Sheet(AppTab.timetable)) { ShareTimetableRoute() },
        AppRoute("share.import", RoutePlacement.Sheet(AppTab.settings)) { ShareImportView() },
        AppRoute("share.import-preview", RoutePlacement.Sheet(AppTab.settings)) { ShareImportPreviewRoute() },
    )
}

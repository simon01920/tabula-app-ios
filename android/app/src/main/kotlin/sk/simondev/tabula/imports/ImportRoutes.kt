package sk.simondev.tabula.imports

import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.routing.RoutePlacement
import sk.simondev.tabula.routing.RouteProvider

/** The later stages on a fixture (`import.processing`, `import.review…`, `import.edit`) are in the debug builds' `debugRoutes`. */
object ImportRoutes : RouteProvider {
    override val routes = listOf(
        AppRoute("import.capture", RoutePlacement.Sheet(AppTab.timetable)) { PhotoImportView() },
        AppRoute("import.calendar-link", RoutePlacement.Sheet(AppTab.timetable)) { PhotoImportView(enteringLink = true) },
    )
}

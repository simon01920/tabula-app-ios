package sk.simondev.tabula.routing

import androidx.compose.runtime.Composable
import sk.simondev.tabula.design.Detent
import sk.simondev.tabula.logic.routing.RouteTable

/** The tabs of the app shell, in order. */
enum class AppTab { today, timetable, tasks, exams, settings }

/** Where a route's view appears. */
sealed interface RoutePlacement {
    /** As the root of [tab] (the tab is selected; other tabs keep their normal roots). */
    data class TabRoot(val tab: AppTab) : RoutePlacement
    /** As a sheet over the normal root of [over] (editors). */
    data class Sheet(val over: AppTab, val detents: List<Detent> = listOf(Detent.Large)) : RoutePlacement
    /** In place of the onboarding root (shown even if onboarding was completed: screenshots of single steps). */
    data object Onboarding : RoutePlacement
    /** Instead of the whole shell (debug screens). */
    data object Standalone : RoutePlacement
}

/** One launchable screen. [id]: lowercase words joined by "." or "-", prefixed with the feature, e.g. `timetable.week`. */
class AppRoute(val id: String, val placement: RoutePlacement, val view: @Composable () -> Unit) {
    /** `.presentationDetents` of the screen when it is shown as a sheet. */
    val detents: List<Detent> get() = (placement as? RoutePlacement.Sheet)?.detents ?: listOf(Detent.Large)
}

/** A feature's routes. Each feature folder owns exactly one provider file (`TodayRoutes.kt`). */
interface RouteProvider { val routes: List<AppRoute> }

/** The resolved launch route. */
class LaunchRoute(val route: AppRoute?, val resolution: RouteTable.Resolution)

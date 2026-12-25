package sk.simondev.tabula.today

import sk.simondev.tabula.logic.samples.SampleScenarios.TodayMomentClocks
import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.routing.RoutePlacement
import sk.simondev.tabula.routing.RouteProvider

object TodayRoutes : RouteProvider {
    private val tab = RoutePlacement.TabRoot(AppTab.today)
    override val routes = listOf(
        AppRoute("today", tab) { TodayRootView() },
        AppRoute("today.before-school", tab) { TodayRootView(TodayMomentClocks.beforeSchool) },
        AppRoute("today.break", tab) { TodayRootView(TodayMomentClocks.breakTime) },
        AppRoute("today.after-school", tab) { TodayRootView(TodayMomentClocks.afterSchool) },
        AppRoute("today.holiday", tab) { TodayRootView(TodayMomentClocks.holiday) },
    )
}

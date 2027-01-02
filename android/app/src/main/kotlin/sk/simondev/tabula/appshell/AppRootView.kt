package sk.simondev.tabula.appshell

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import sk.simondev.tabula.design.Detent
import sk.simondev.tabula.design.LocalSafeArea
import sk.simondev.tabula.design.LocalTraits
import sk.simondev.tabula.design.Sheet
import sk.simondev.tabula.design.TabItem
import sk.simondev.tabula.design.TabView
import sk.simondev.tabula.design.l10n
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.environment.appNavigation
import sk.simondev.tabula.exams.ExamsRootView
import sk.simondev.tabula.logic.launch.LaunchHold
import sk.simondev.tabula.logic.state.ShellPhase
import sk.simondev.tabula.onboarding.OnboardingRootView
import sk.simondev.tabula.onboarding.SampleDataBanner
import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.routing.LaunchRoute
import sk.simondev.tabula.routing.RoutePlacement
import sk.simondev.tabula.schoolsync.MuchSmallerAnswerAlert
import sk.simondev.tabula.settings.SettingsRootView
import sk.simondev.tabula.sync.FirstSyncAlert
import sk.simondev.tabula.tasks.RescuedTaskEditor
import sk.simondev.tabula.tasks.TasksRootView
import sk.simondev.tabula.timetable.TimetableRootView
import sk.simondev.tabula.today.TodayRootView

/** Launch screen, store banners and problems, onboarding or the tabs. */
@Composable
fun AppRootView(launchRoute: LaunchRoute) {
    val model = appModel
    val reduceMotion = LocalTraits.current.reduceMotion
    val route = launchRoute.route
    if (route?.placement == RoutePlacement.Standalone) return route.view()

    // The launch mark's hold (its swipe) has passed; a fast load must not show the mark for one frame.
    var held by remember { mutableStateOf(false) }
    // The mark was actually on screen: a store loaded before the first frame never shows it.
    var appeared by remember { mutableStateOf(false) }
    val showsLaunch = LaunchHold.showsLaunch(model.isLoading, appeared, held)
    Box(Modifier.fillMaxSize()) {
        if (!model.isLoading) Column(Modifier.fillMaxSize()) {
            // A banner takes the status bar's space over and pushes the app down.
            val safe = LocalSafeArea.current
            var bannerHeight by remember { mutableIntStateOf(0) }
            Column(Modifier.onSizeChanged { bannerHeight = it.height }) {
                model.banners.firstOrNull()?.let { StoreBannerView(it, model::dismissBanner) }
                if (model.phase == ShellPhase.Main && !showsLaunch) SampleDataBanner()
            }
            CompositionLocalProvider(LocalSafeArea provides if (bannerHeight > 0) safe.copy(top = 0.dp) else safe) {
                Box(Modifier.weight(1f)) { PhaseContent(route) }
            }
        }
        // Cross-fades into the app; a cut with Reduce Motion.
        val alpha by animateFloatAsState(if (showsLaunch) 1f else 0f, tween(LaunchHold.fadeDuration(reduceMotion)?.inWholeMilliseconds?.toInt() ?: 0))
        if (showsLaunch || appeared && alpha > 0f) Box(Modifier.alpha(alpha)) {
            LaunchedEffect(Unit) { appeared = true }
            LaunchView(onSwipeFinished = { held = true })
        }
        if (model.phase == ShellPhase.Main) RescuedTaskEditor()
        LocalServices.current.cloudSync?.let { FirstSyncAlert(it) }
        LocalServices.current.calendarLinks.let { links ->
            val pending by links.pending.collectAsStateWithLifecycle()
            MuchSmallerAnswerAlert(l10n("calendarLink.suspicious.title"), pending != null, links::dismissPending) { links.applyPending() }
        }
        LocalServices.current.edupage.let { edupage ->
            val pending by edupage.pending.collectAsStateWithLifecycle()
            MuchSmallerAnswerAlert(l10n("edupage.suspicious.title"), pending != null, edupage::dismissPending) { edupage.applyPending() }
        }
        LocalServices.current.mais.let { mais ->
            val pending by mais.pending.collectAsStateWithLifecycle()
            MuchSmallerAnswerAlert(l10n("mais.suspicious.title"), pending != null, mais::dismissPending) { mais.applyPending() }
        }
        LocalServices.current.ais.let { ais ->
            val pending by ais.pending.collectAsStateWithLifecycle()
            MuchSmallerAnswerAlert(l10n("ais.suspicious.title"), pending != null, ais::dismissPending) { ais.applyPending() }
        }
        LocalServices.current.bakalari.let { bakalari ->
            val pending by bakalari.pending.collectAsStateWithLifecycle()
            MuchSmallerAnswerAlert(l10n("bakalari.suspicious.title"), pending != null, bakalari::dismissPending) { bakalari.applyPending() }
        }
    }
}

@Composable
private fun PhaseContent(route: AppRoute?) {
    when (val phase = appModel.phase) {
        ShellPhase.Loading -> {}
        is ShellPhase.Blocked -> StoreProblemView(phase.problem)
        ShellPhase.Onboarding -> if (route?.placement == RoutePlacement.Onboarding) route.view() else OnboardingRootView()
        ShellPhase.Main -> if (route?.placement == RoutePlacement.Onboarding) route.view() else MainTabView(route)
    }
}

/** Today · Timetable · Tasks · Exams · Settings. The selected tab lives in `AppNavigation`, so a notification tap can switch it. */
@Composable
private fun MainTabView(launchRoute: AppRoute?) {
    val navigation = appNavigation
    val placement = launchRoute?.placement
    val initial = when (placement) {
        is RoutePlacement.TabRoot -> placement.tab
        is RoutePlacement.Sheet -> placement.over
        else -> AppTab.today
    }
    @Composable
    fun Root(tab: AppTab, normal: @Composable () -> Unit) = ReadsLayoutWidth {
        if (placement is RoutePlacement.TabRoot && placement.tab == tab) launchRoute.view() else normal()
    }
    TabView(
        listOf(
            TabItem(l10n("shell.tab.today"), "sun.max.fill") { Root(AppTab.today) { TodayRootView() } },
            TabItem(l10n("shell.tab.timetable"), "calendar") { Root(AppTab.timetable) { TimetableRootView() } },
            TabItem(l10n("shell.tab.tasks"), "checklist") {
                val request = navigation.taskSegmentRequest
                // Today's overdue row asked for a segment; every request rebuilds the tab on it.
                if (request != null) key(request.id) { ReadsLayoutWidth { TasksRootView(initialSegment = request.segment) } }
                else Root(AppTab.tasks) { TasksRootView() }
            },
            TabItem(l10n("shell.tab.exams"), "graduationcap.fill") { Root(AppTab.exams) { ExamsRootView() } },
            TabItem(l10n("shell.tab.settings"), "gearshape.fill") { Root(AppTab.settings) { SettingsRootView() } },
        ),
        selection = (navigation.selectedTab ?: initial).ordinal,
        onSelect = { navigation.selectedTab = AppTab.entries[it] },
    )
    var launchSheet by remember { mutableStateOf(launchRoute.takeIf { placement is RoutePlacement.Sheet }) }
    ClosesForDeepLink { launchSheet = null }
    Sheet(launchSheet, { launchSheet = null }, launchRoute?.detents ?: listOf(Detent.Large)) { it.view() }
    RootPresenter()
}

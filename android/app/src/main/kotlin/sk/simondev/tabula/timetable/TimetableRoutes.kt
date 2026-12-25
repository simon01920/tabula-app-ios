package sk.simondev.tabula.timetable

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import sk.simondev.tabula.core.model.GridLayoutStyle
import sk.simondev.tabula.core.model.ResolvedLesson
import sk.simondev.tabula.core.model.TimetableViewKind
import sk.simondev.tabula.core.schedule.GridLayout
import sk.simondev.tabula.design.ContentUnavailableView
import sk.simondev.tabula.design.l10n
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.QuickAddTarget
import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.routing.RoutePlacement
import sk.simondev.tabula.routing.RouteProvider
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.timetable.export.ExportSheet
import sk.simondev.tabula.timetable.export.exportDetents

object TimetableRoutes : RouteProvider {
    private val tab = RoutePlacement.TabRoot(AppTab.timetable)
    private val sheet = RoutePlacement.Sheet(AppTab.timetable)
    override val routes = listOf(
        AppRoute("timetable", tab) { TimetableRootView() },
        AppRoute("timetable.grid", tab) { TimetableRootView(TimetableViewKind.grid) },
        AppRoute("timetable.week", tab) { TimetableRootView(TimetableViewKind.timeBlocks) },
        AppRoute("timetable.day", tab) { TimetableRootView(TimetableViewKind.day) },
        AppRoute("timetable.tiles", tab) { TimetableRootView(TimetableViewKind.tiles) },
        AppRoute("timetable.grid-next-week", tab) { TimetableRootView(TimetableViewKind.grid, weekOffset = 1) },
        AppRoute("timetable.grid-legend", tab) { TimetableRootView(TimetableViewKind.grid, forcesLegendTip = true) },
        AppRoute("timetable.grid-periods", tab) {
            CompositionLocalProvider(LocalGridLayoutOverride provides GridLayoutStyle.periodsAsRows) { TimetableRootView(TimetableViewKind.grid) }
        },
        AppRoute("timetable.lesson-detail", sheet) { LessonDetailRoute(LessonDetailTarget.sample(appModel)) },
        AppRoute("timetable.lesson-absent", sheet) { LessonDetailRoute(LessonDetailTarget.absentSample(appModel)) },
        AppRoute("timetable.grid-selected", tab) { TimetableRootView(TimetableViewKind.grid, opensSampleLesson = true) },
        AppRoute("timetable.quick-add", RoutePlacement.Sheet(AppTab.timetable, quickAddDetents)) { QuickAddRoute() },
        AppRoute("export.sheet", RoutePlacement.Sheet(AppTab.timetable, exportDetents)) { ExportSheet() },
    )
}

@Composable
private fun LessonDetailRoute(target: LessonDetailTarget?) = if (target != null) LessonDetailView(target) else NothingToShow()

/** A changed lesson of the shown week, else the first lesson. */
fun LessonDetailTarget.Companion.sample(model: AppModel): LessonDetailTarget? {
    val resolver = model.activeTimetable?.let { model.resolver(it.id) } ?: return null
    val start = GridLayout.displayWeekStart(model.today, resolver)
    val entries = (0 until 7).flatMap { resolver.day(start.adding(days = it)).entries }
    return (entries.firstOrNull { it.status == ResolvedLesson.Status.modified } ?: entries.firstOrNull { it.status != ResolvedLesson.Status.scheduled }
        ?: resolver.day(model.today).entries.firstOrNull() ?: entries.firstOrNull())?.let(::LessonDetailTarget)
}

/** The latest marked absence of the active timetable. */
fun LessonDetailTarget.Companion.absentSample(model: AppModel): LessonDetailTarget? {
    val timetable = model.activeTimetable ?: return null
    val record = model.database?.absences?.filter { !it.isDeleted && it.timetableID == timetable.id && it.date <= model.today }
        ?.maxWithOrNull(compareBy({ it.date }, { it.lessonID })) ?: return null
    return LessonDetailTarget(timetable.id, record.lessonID, record.date)
}

@Composable
private fun QuickAddRoute() {
    val model = appModel
    val timetable = model.activeTimetable
    val resolver = timetable?.let { model.resolver(it.id) } ?: return NothingToShow()
    val layout = GridLayout.week(containing = GridLayout.displayWeekStart(model.today, resolver), resolver)
    val target = layout.emptySlots.firstNotNullOfOrNull { QuickAddTarget.make(layout, it.column, it.row, timetable) }
    if (target != null) QuickAddSheet(target) else NothingToShow()
}

@Composable
private fun NothingToShow() = ContentUnavailableView(l10n("timetable.route.nothingToShow"), "tray")

package sk.simondev.tabula.timetable

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import sk.simondev.tabula.appshell.ClosesForDeepLink
import sk.simondev.tabula.appshell.LocalLayoutContainerWidth
import sk.simondev.tabula.appshell.LocalLayoutWidth
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.GridLayout
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.schedule.TimeBlockLayout
import sk.simondev.tabula.design.*
import sk.simondev.tabula.editors.NoTimetableView
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.imports.PhotoImportView
import sk.simondev.tabula.logic.components.*
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.RouteRegistry
import sk.simondev.tabula.sharing.ShareTimetableSheet
import sk.simondev.tabula.tasks.TaskDetailView
import sk.simondev.tabula.timetable.export.ExportSheet
import sk.simondev.tabula.timetable.export.exportDetents
import sk.simondev.tabula.timetable.shared.*
import java.time.Instant
import kotlin.math.abs

private const val legendSeenKey = "timetable.changeLegend.closed"

/**
 * The Timetable tab: the shown week in the chosen view, its toolbar and everything it opens. The parameters are for screenshot routes:
 * the view until the user picks one, a week after the current one, the symbol legend with a fixed clock, an open lesson.
 */
@Composable
fun TimetableRootView(initialView: TimetableViewKind? = null, weekOffset: Int = 0, forcesLegendTip: Boolean = false, opensSampleLesson: Boolean = false) {
    val model = appModel
    val showsInspector = LocalLayoutWidth.current.fitsSidePanel(LocalLayoutContainerWidth.current.value.toDouble())
    var selection by remember { mutableStateOf<TimetableSelection?>(null) }
    val sessionViews = remember { mutableStateMapOf<EntityID<Timetable>, TimetableViewKind>() }
    // The lesson detail: a sheet, or the column beside the grid on wide screens.
    var detail by remember { mutableStateOf<LessonDetailTarget?>(null) }
    var inspected by remember { mutableStateOf<LessonDetailTarget?>(null) }
    // Opened from the column but shown here, so a resize never closes it or its editor.
    var inspectedTask by remember { mutableStateOf<EntityID<TaskItem>?>(null) }
    var quickAdd by remember { mutableStateOf<QuickAddTarget?>(null) }
    var editor by remember { mutableStateOf<EditorPresentation?>(null) }
    var management by remember { mutableStateOf<AppRoute?>(null) }
    var sharing by remember { mutableStateOf<EntityID<Timetable>?>(null) }
    var showsExport by remember { mutableStateOf(false) }
    var importingPhoto by remember { mutableStateOf(false) }

    fun open(target: LessonDetailTarget) { if (showsInspector) inspected = target else detail = target }

    val timetable = model.activeTimetable
    val resolver = timetable?.let { model.resolver(it.id) }
    val now by everyMinute()

    val page = @Composable {
        NavigationStack {
            if (timetable == null || resolver == null) return@NavigationStack NavigationPage(l10n("shell.tab.timetable")) {
                NoTimetableView("timetable.empty.noTimetable", "timetable.empty.noTimetable.message")
            }
            val current = selection ?: TimetableSelection.initial(model.today, resolver).let { if (weekOffset == 0) it else it.shifted(byWeeks = weekOffset, resolver) }
            val kind = TimetableViewChoice.resolve(sessionViews[timetable.id] ?: initialView ?: timetable.defaultView)
            val dayBased = TimetableViewChoice.isDayBased(kind)
            fun addLesson() {
                // Prefilled with a free period of the shown day or week, or without one when the week has none.
                val preferred = if (dayBased) current.selectedDate else if (model.today in current.weekStart..current.weekStart.adding(days = 6)) model.today else current.weekStart
                val slot = AddLessonSlot.pick(GridLayout.week(containing = current.weekStart, resolver), preferred, timetable)
                editor = slot?.let { EditorPresentation.make(EditorContext.RouteID.lesson, EditorContext(timetable.id, EditorContext.Target.NewLesson(it))) }
                if (editor == null) management = RouteRegistry.route("editor.lesson-new")
            }
            NavigationPage(
                title(timetable), subtitle = subtitle(timetable, resolver, current), leadingTitle = true,
                // At accessibility sizes the week views are a grouped list.
                background = if (AdaptiveLayout.isStacked && !dayBased) Surface.page else Color.systemBackground,
                titleMenu = if (model.timetables.size < 2) null else { {
                    model.timetables.forEach { other ->
                        MenuItem(other.name, checked = other.id == timetable.id) { selection = null; model.apply(DatabaseMutation.settings { it.copy(activeTimetableID = other.id) }) }
                    }
                } },
                trailing = {
                    // Day views at accessibility sizes page by day in the content; everywhere else the toolbar pages by week.
                    if (!(dayBased && AdaptiveLayout.isStacked)) ToolbarGroup {
                        ToolbarItem("chevron.backward", l10n("timetable.week.previous"), { selection = current.shifted(byWeeks = -1, resolver) })
                        ToolbarItem("chevron.forward", l10n("timetable.week.next"), { selection = current.shifted(byWeeks = 1, resolver) })
                    }
                    ToolbarMenu("slider.horizontal.3", l10n("timetable.options")) {
                        OptionsMenu(timetable, resolver, current, kind, onSelect = { selection = it }, onView = {
                            // Also kept for the session, for a read-only store.
                            sessionViews[timetable.id] = it
                            if (timetable.defaultView != it) model.apply(DatabaseMutation.upsert(timetable.copy(defaultView = it)))
                        }, actions = OptionActions(
                            addLesson = ::addLesson, manage = { management = RouteRegistry.route(it) },
                            changeDay = { editor = changeDay(timetable, current.selectedDate) },
                            share = { sharing = timetable.id }, export = { showsExport = true }, importPhoto = { importingPhoto = true },
                        ))
                    }
                },
            ) {
                Column(Modifier.fillMaxSize().padding(top = LocalSafeArea.current.top)) {
                    CompositionLocalProvider(LocalSafeArea provides LocalSafeArea.current.copy(top = 0.dp)) {
                        val hasLessons = model.database?.lessons?.any { it.timetableID == timetable.id && !it.isDeleted } != false
                        if (!hasLessons) EmptyTimetableBanner(::addLesson)
                        TimetableContent(
                            timetable, resolver, now, kind, current, { selection = it }, forcesLegendTip || !model.isClockFixed, forcesLegendTip,
                            onOpen = { open(LessonDetailTarget(it)) }, onAdd = { quickAdd = it },
                        )
                    }
                }
            }
        }
    }
    val shown = inspected
    if (showsInspector && shown != null) SplitView(
        side = { key(shown) { LessonDetailView(shown, LessonInspector({ inspected = null }, { editor = it }, { inspectedTask = it })) } },
        main = page, sideAtEnd = true,
    ) else page()

    // A resize moves an open lesson between the column and the sheet. An open sheet is never closed: an editor on top may hold unsaved changes.
    LaunchedEffect(showsInspector) {
        if (showsInspector) { if (detail != null && inspected == null) inspected = detail }
        else inspected?.let { inspected = null; if (detail == null) detail = it }
    }
    if (opensSampleLesson) LaunchedEffect(Unit) { LessonDetailTarget.sample(model)?.let(::open) }

    Sheet(detail, { detail = null }) { LessonDetailView(it) }
    Sheet(inspectedTask, { inspectedTask = null }) { TaskDetailView(it) }
    Sheet(quickAdd, { quickAdd = null }, quickAddDetents) { QuickAddSheet(it) }
    EditorSheet(editor) { editor = null }
    RouteSheet(management) { management = null }
    Sheet(sharing, { sharing = null }) { ShareTimetableSheet(it) }
    Sheet(showsExport, { showsExport = false }, exportDetents) { ExportSheet() }
    Sheet(importingPhoto, { importingPhoto = false }) { PhotoImportView() }
    ClosesForDeepLink {
        showsExport = false; importingPhoto = false; detail = null; inspectedTask = null; quickAdd = null; management = null; sharing = null
    }
}

@Composable
private fun title(timetable: Timetable): String {
    val emoji = timetable.emoji?.trim()?.ifEmpty { null } ?: return timetable.name
    return appModel.renderer.format("timetable.title.withEmoji", emoji, timetable.name)
}

/** "12 Oct – 16 Oct · Odd week". */
@Composable
private fun subtitle(timetable: Timetable, resolver: ScheduleResolver, selection: TimetableSelection): String {
    val model = appModel
    val days = TimetableSelection.shownDays(selection.weekStart, resolver)
    val week = resolver.rotation.cycleWeek(on = selection.weekStart.adding(days = 3))
    fun text(date: LocalDate) = model.formatter.date(date, TimetableFormatter.DateStyle.dayMonth)
    return TimetableSubtitle.text(
        text(days.firstOrNull() ?: selection.weekStart), text(days.lastOrNull() ?: selection.weekStart.adding(days = 6)),
        CycleLabel.week(week, timetable.rotation, week?.let(resolver.rotation::labelForCycleWeek)), model.renderer,
    )
}

private fun changeDay(timetable: Timetable, date: LocalDate) =
    EditorPresentation.make(EditorContext.RouteID.dayChange, EditorContext(timetable.id, EditorContext.Target.DayChange(date, null, null)))

private class OptionActions(
    val addLesson: () -> Unit, val manage: (route: String) -> Unit, val changeDay: () -> Unit, val share: () -> Unit, val export: () -> Unit, val importPhoto: () -> Unit,
)

/** "View Options": today, the four views, editing, density, jump to a week, sharing. */
@Composable
private fun MenuScope.OptionsMenu(
    timetable: Timetable, resolver: ScheduleResolver, current: TimetableSelection, kind: TimetableViewKind,
    onSelect: (TimetableSelection) -> Unit, onView: (TimetableViewKind) -> Unit, actions: OptionActions,
) {
    val model = appModel
    val dayBased = TimetableViewChoice.isDayBased(kind)
    val showsToday = current.weekStart != resolver.context.startOfWeek(model.today) || dayBased && current.selectedDate != model.today
    fun available(route: String) = RouteRegistry.route(route) != null
    if (showsToday) MenuItem(l10n("timetable.week.today"), AppSymbol.date.rawValue, hint = l10n(if (dayBased) "timetable.a11y.todayHint.day" else "timetable.a11y.todayHint.week")) { onSelect(TimetableSelection.initial(model.today, resolver)) }
    MenuSection(first = !showsToday) {
        TimetableViewChoice.offered.forEach { option ->
            MenuItem(l10n(TimetableViewChoice.nameKey(option)), TimetableViewChoice.symbolName(option), checked = option == kind) { onView(option) }
        }
    }
    MenuSection {
        MenuItem(l10n("timetable.options.editTimetable"), "pencil", available("editor.timetable")) { actions.manage("editor.timetable") }
        MenuItem(l10n("timetable.options.addLesson"), "plus", available(EditorContext.RouteID.lesson)) { actions.addLesson() }
        if (dayBased) MenuItem(l10n("timetable.options.changeDay"), "calendar.badge.exclamationmark", available(EditorContext.RouteID.dayChange)) { actions.changeDay() }
    }
    MenuSection {
        val density = timetable.density.effective
        val names = mapOf(Density.comfortable to l10n("timetable.density.comfortable"), Density.compact to l10n("timetable.density.compact"))
        Submenu(l10n("timetable.options.density"), "rectangle.compress.vertical", names[density]) {
            names.forEach { (option, name) -> MenuItem(name, checked = option == density) { if (option != timetable.density) model.apply(DatabaseMutation.upsert(timetable.copy(density = option))) } }
        }
        (timetable.rotation as? RotationScheme.WeekCycle)?.let { rotation ->
            Submenu(l10n("timetable.options.showWeek"), "calendar") {
                for (week in 1..rotation.cycle.length.coerceIn(1, 6)) {
                    MenuItem(CycleLabel.week(week, timetable.rotation, resolver.rotation.labelForCycleWeek(week))?.text(model.renderer).orEmpty()) {
                        TimetableSelection.week(withCycleWeek = week, onOrAfter = model.today, model.today, resolver)?.let(onSelect)
                    }
                }
            }
        }
        MenuItem(l10n("editor.subjects.title"), "books.vertical", available("editor.subjects")) { actions.manage("editor.subjects") }
    }
    MenuSection {
        MenuItem(l10n("share.menu.share"), "square.and.arrow.up") { actions.share() }
        MenuItem(l10n("export.menu"), "arrow.up.doc") { actions.export() }
        MenuItem(l10n("import.menu.photo"), "doc.viewfinder", !model.isReadOnly) { actions.importPhoto() }
    }
}

/** A timetable without lessons: what to do first, above the empty grid. */
@Composable
private fun EmptyTimetableBanner(onAdd: () -> Unit) = Column(
    Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().background(if (LocalTraits.current.isDark) Surface.card else Surface.page, ContinuousShape(16.dp)).padding(16.dp),
    Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally,
) {
    Text(l10n("timetable.empty.noLessons.title"), font = Font.headline, align = TextAlign.Center)
    Text(l10n("timetable.empty.noLessons.detail"), font = Font.subheadline, color = Color.secondary, align = TextAlign.Center)
    Button(
        l10n("timetable.options.addLesson"), onAdd, icon = AppSymbol.add.rawValue, style = ButtonStyle.BorderedProminent, size = ControlSize.Large,
        enabled = RouteRegistry.route(EditorContext.RouteID.lesson) != null,
    )
}

/** Legend, day strip or pager, and the view itself. A sideways swipe goes to the next week, in day views to the next day. */
@Composable
private fun TimetableContent(
    timetable: Timetable, resolver: ScheduleResolver, now: Instant, kind: TimetableViewKind, selection: TimetableSelection, onSelect: (TimetableSelection) -> Unit,
    showsLegendTip: Boolean, forcesLegendTip: Boolean, onOpen: (ResolvedLesson) -> Unit, onAdd: (QuickAddTarget) -> Unit,
) {
    val model = appModel
    val today = resolver.context.localDate(of = now)
    val nowMinute = resolver.context.local(from = now).time.minuteOfDay
    // Every shown date is resolved once; strip, badges, layouts and reasons share it.
    val week = remember(selection, resolver) { ResolvedWeek(selection, resolver) }
    val strip = remember(week, today) { week.strip(today) }
    val work = remember(week, model.database) { week.lessonWork(model.database) }
    val dayBased = TimetableViewChoice.isDayBased(kind)
    val stacked = AdaptiveLayout.isStacked
    val preferences = model.environment.preferences
    var legendClosed by remember { mutableStateOf(preferences.getBoolean(legendSeenKey, false)) }

    /** Next or previous shown day, across weeks. */
    fun shiftDay(step: Int) {
        val shown = resolver.timetable.enabledDays
        (1..7).map { selection.selectedDate.adding(days = it * step) }.firstOrNull { shown.isEmpty() || it.weekday in shown }?.let { onSelect(selection.selecting(it, resolver)) }
    }
    val safe = LocalSafeArea.current
    CompositionLocalProvider(LocalLessonWork provides work) {
        Column(Modifier.fillMaxSize().pagesSideways { step -> if (dayBased) shiftDay(step) else onSelect(selection.shifted(byWeeks = step, resolver)) }) {
            Column(Modifier.padding(start = safe.start, end = safe.end)) {
                if (showsLegendTip && (forcesLegendTip || !legendClosed) && strip.days.any { it.hasChanges }) {
                    ChangeLegendTip({ legendClosed = true; preferences.edit { putBoolean(legendSeenKey, true) } }, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                }
                if (dayBased) {
                    if (stacked) DayPagerHeader(selection.selectedDate, { shiftDay(-1) }, { shiftDay(1) }, Modifier.padding(horizontal = 12.dp)) { onSelect(selection.selecting(it, resolver)) }
                    else WeekDayStrip(strip, Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) { onSelect(selection.selecting(it, resolver)) }
                    Divider()
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                val grid = @Composable {
                    val layout = remember(week) { week.gridLayout() }
                    val reasons = remember(week) { week.reasons(layout.columns.map { it.date }) }
                    TimetableGridView(GridContent(layout, strip, timetable, reasons, today, nowMinute, onOpen, onAdd))
                }
                when {
                    kind == TimetableViewKind.timeBlocks && !stacked -> {
                        val layout = remember(week) { week.timeBlockWeekLayout() }
                        val reasons = remember(week) { week.reasons(layout.columns.map { it.date }) }
                        TimeBlockWeekView(BlockContent(layout, timetable, reasons, today, nowMinute, onOpen), strip, grid)
                    }
                    dayBased -> {
                        val resolution = week.resolution(selection.selectedDate)
                        val day = resolution.schedule
                        if (day.entries.isEmpty()) DayEmptyView(day)
                        else if (kind == TimetableViewKind.tiles || stacked) {
                            val bell = model.database?.bellSchedules?.firstOrNull { it.id == day.bellScheduleID && !it.isDeleted }
                            val items = remember(resolution, bell, now) { TodayState.timeline(day.entries, resolution, bell, now) }
                            // Keyed by the day: a new day starts at its top.
                            val scroll = key(day.date) { rememberScrollState() }
                            ScrollsToTop { scroll.animateScrollTo(0) }
                            Column(
                                Modifier.fillMaxSize().verticalScroll(scroll)
                                    .padding(start = 16.dp + safe.start, end = 16.dp + safe.end, top = 12.dp, bottom = 12.dp + safe.bottom + 24.dp),
                                Arrangement.spacedBy(10.dp),
                            ) { TimelineItemsView(items, timetable.fieldVisibility, onOpen, if (kind == TimetableViewKind.tiles) LessonTileSize.large else LessonTileSize.regular, timetable.density) }
                        } else TimeBlockDayView(
                            BlockContent(remember(day) { TimeBlockLayout.make(listOf(day)) }, timetable, week.reasons(listOf(day.date)), today, nowMinute, onOpen),
                        )
                    }
                    // The week view at accessibility sizes too: the grid then shows a list.
                    else -> grid()
                }
            }
        }
    }
}

/** Calls [onPage] with 1 (finger to the left) or -1 after a clearly sideways swipe that no scroll view took; the tile under it is not tapped. */
@Composable
private fun Modifier.pagesSideways(onPage: (Int) -> Unit): Modifier {
    val page by rememberUpdatedState(onPage)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var claimed = false
            while (true) {
                // The final pass comes after the children, so a scroll that started has consumed the change already.
                val change = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                val moved = change.position - down.position
                // (The tile under the finger consumes the touch down itself; that is not a scroll.)
                if (!claimed && change.isConsumed && change.previousPressed) return@awaitEachGesture
                if (!claimed && abs(moved.x) > 40.dp.toPx() && abs(moved.x) > abs(moved.y) * 2) claimed = true
                if (claimed) change.consume()
                if (!change.pressed) {
                    if (claimed && abs(moved.x) > 80.dp.toPx() && abs(moved.x) > abs(moved.y) * 2) page(if (moved.x < 0) 1 else -1)
                    return@awaitEachGesture
                }
            }
        }
    }
}

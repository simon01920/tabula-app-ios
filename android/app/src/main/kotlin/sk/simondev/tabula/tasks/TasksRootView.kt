package sk.simondev.tabula.tasks

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import sk.simondev.tabula.appshell.ClosesForDeepLink
import sk.simondev.tabula.appshell.LocalLayoutWidth
import sk.simondev.tabula.core.calendar.LocalDateTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.tasks.*
import sk.simondev.tabula.logic.theme.AppSymbol
import java.util.UUID

// The Tasks tab: ONE grouped list. Sections: Overdue, Today, Tomorrow, This week, Later, No date, each with its count in the
// header; completed tasks sit behind a "Show N completed tasks" button at the end (also a switch in the filter menu). The toolbar
// has a filter/sort menu and "+", which opens the quick-entry sheet. The routes `tasks.upcoming|overdue|completed` map a
// `TaskSegment` to a scroll anchor. Completing a task shows "Marked as done · Undo" for a few seconds.

/** What the Tasks tab presents as a sheet. */
private sealed interface TasksSheet {
    data class Detail(val id: EntityID<TaskItem>) : TasksSheet
    data class New(val id: EntityID<TaskItem>) : TasksSheet
    /** The editor of the task in the split view's detail column (presented here so a resize never closes it). */
    data class Edit(val id: EntityID<TaskItem>) : TasksSheet
}

/** [initialSegment]: where to scroll on appearing; [initialSelection]: a task to open on appearing (route `tasks.selected`). */
@Composable
fun TasksRootView(initialSegment: TaskSegment? = null, initialSelection: EntityID<TaskItem>? = null) {
    val model = appModel
    val view = LocalView.current
    val splits = LocalLayoutWidth.current.showsSplit
    var selectedTaskID by remember { mutableStateOf<EntityID<TaskItem>?>(null) }
    var subjectFilter by remember { mutableStateOf<EntityID<Subject>?>(null) }
    var kindFilter by remember { mutableStateOf<TaskKind?>(null) }
    var sort by remember { mutableStateOf(TaskSort.due) }
    // null = not chosen by the user yet, so the route decides.
    var chosenShowCompleted by remember { mutableStateOf<Boolean?>(null) }
    var sheet by remember { mutableStateOf<TasksSheet?>(null) }
    var pendingDelete by remember { mutableStateOf<EntityID<TaskItem>?>(null) }
    var undoTaskID by remember { mutableStateOf<EntityID<TaskItem>?>(null) }
    var didScroll by remember { mutableStateOf(false) }
    var minuteTick by remember { mutableIntStateOf(0) }
    val showCompleted = chosenShowCompleted ?: (initialSegment == TaskSegment.completed)

    fun open(id: EntityID<TaskItem>) { if (splits) selectedTaskID = id else sheet = TasksSheet.Detail(id) }

    LaunchedEffect(Unit) { initialSelection?.let(::open) }
    // Overdue-by-time and "today" change while the app is open (not in screenshot mode).
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            if (!model.isClockFixed) minuteTick++
        }
    }
    // Width changes: the open task moves between the detail column and the sheet. An open editor is never closed here.
    LaunchedEffect(splits) {
        if (splits) (sheet as? TasksSheet.Detail)?.let { selectedTaskID = it.id }
        else selectedTaskID?.let { selectedTaskID = null; if (sheet == null) sheet = TasksSheet.Detail(it) }
    }

    val tasks = model.database?.tasks.orEmpty().filter { !it.isDeleted }
    val subjects = model.database?.subjects.orEmpty().filter { !it.isDeleted }.asReversed().associateBy { it.id }
    val now = minuteTick.let { model.calendarContext.local(from = model.now) }

    fun toggle(row: TaskRowModel) {
        if (row.isCompleted) {
            tasks.firstOrNull { it.id == row.id }?.let {
                model.apply(DatabaseMutation.upsert(TaskEdits.reopened(it)))
                TaskSupport.announce("tasks.action.reopen", model, view)
            }
        } else if (TaskSupport.complete(row.id, model.now, model)) {
            undoTaskID = row.id
        }
    }

    val optionsMenu: @Composable () -> Unit = {
        val options = TaskListModel.filterSubjects(tasks, model.database?.subjects.orEmpty(), model.timetables.map { it.id }, model.formatter.locale)
        val isFiltered = subjectFilter != null || kindFilter != null
        val sortTitles = TaskSort.entries.associateWith { l10n(it.titleKey) }
        val allSubjects = l10n("tasks.filter.all")
        val allKinds = l10n("tasks.filter.type.all")
        val kindTitles = TaskQuickEntry.kinds.mapNotNull { kind -> TaskL10nKeys.kind(kind)?.let { kind to l10n(it) } }
        val showTitle = l10n("tasks.filter.showCompleted")
        ToolbarMenu(if (isFiltered) "line.3.horizontal.decrease.circle.fill" else "line.3.horizontal.decrease.circle", l10n("tasks.options")) {
            for (option in TaskSort.entries) MenuItem(sortTitles.getValue(option), checked = sort == option) { sort = option }
            MenuDivider()
            MenuItem(allSubjects, checked = subjectFilter == null) { subjectFilter = null }
            for (subject in options) MenuItem(subject.name, checked = subjectFilter == subject.id) { subjectFilter = subject.id }
            MenuDivider()
            MenuItem(allKinds, checked = kindFilter == null) { kindFilter = null }
            for ((kind, title) in kindTitles) MenuItem(title, checked = kindFilter == kind) { kindFilter = kind }
            MenuDivider()
            MenuItem(showTitle, checked = showCompleted) { chosenShowCompleted = !showCompleted }
        }
    }

    val list: @Composable () -> Unit = {
        NavigationPage(
            l10n("tasks.title"), TitleMode.Large, leading = optionsMenu,
            trailing = { ToolbarButton(AppSymbol.add.rawValue, l10n("tasks.add"), { sheet = TasksSheet.New(EntityID(UUID.randomUUID())) }) },
        ) {
            val lastDay = TaskListModel.lastDayOfWeek(now.date, model.calendarContext)
            val groups = TaskListModel.sections(tasks, now, lastDay, subjectFilter, kindFilter, sort)
            val completed = TaskListModel.completedTasks(tasks, now, subjectFilter, kindFilter)
            val isEmpty = groups.isEmpty() && !(showCompleted && completed.isNotEmpty())
            val state = rememberLazyListState()
            // Once: scroll to the section the route or link asked for.
            LaunchedEffect(tasks.isEmpty()) {
                if (didScroll || initialSegment == null || tasks.isEmpty()) return@LaunchedEffect
                didScroll = true
                val anchor = TaskListModel.anchor(initialSegment, groups) ?: return@LaunchedEffect
                // Items: the page title, then per group a header and one per task. As on iOS the anchor section's first ROW goes
                // to the top, its header under the bar.
                val before = groups.takeWhile { anchor != TaskListAnchor.Section(it.section) }
                val header = if (before.size < groups.size) 1 else 0
                state.scrollToItem(1 + (if (isEmpty) 1 else 0) + before.sumOf { it.tasks.size + 1 } + header)
            }
            val selected = selectedTaskID
            val row: @Composable (TaskItem, TaskSection?) -> Unit = { task, section ->
                val shown = TaskRowModel.of(task, subjects, now)
                val complete = l10n(if (shown.isCompleted) "tasks.action.reopen" else "tasks.action.complete")
                SwipeActions(
                    if (selected == task.id) Modifier.listRowBackground(Color.systemGray5) else Modifier,
                    leading = listOf(SwipeAction(complete, (if (shown.isCompleted) AppSymbol.notCompleted else AppSymbol.completed).rawValue, Color.ink) { toggle(shown) }),
                    trailing = listOf(SwipeAction(l10n("tasks.action.delete"), AppSymbol.delete.rawValue, Color.red) { pendingDelete = task.id }),
                ) {
                    TaskRowView(shown, onOpen = { open(task.id) }, onToggle = { toggle(shown) }, section = section)
                }
            }
            Box(Modifier.fillMaxSize()) {
                GroupedList(state = state) {
                    if (isEmpty) section(key = "empty", background = Color.Transparent) {
                        when {
                            tasks.isEmpty() -> EmptyRow("tasks.empty.title", AppSymbol.task, "tasks.empty.detail")
                            subjectFilter != null || kindFilter != null -> EmptyRow("tasks.empty.filtered.title", AppSymbol.task, "tasks.empty.filtered.detail")
                            else -> EmptyRow("tasks.empty.allDone.title", AppSymbol.completed, "tasks.empty.allDone.detail")
                        }
                    }
                    for (group in groups) {
                        rows(group.tasks, { it.id }, headerContent = { TaskSectionHeader(group.section, group.tasks.size) }) { row(it, group.section) }
                    }
                    if (completed.isNotEmpty()) section(
                        key = "completed",
                        headerContent = if (showCompleted) ({ Text(l10n("tasks.section.completed"), font = Font.subheadline.semibold()) }) else null,
                    ) {
                        if (showCompleted) for (task in completed) key(task.id) { row(task, null) }
                        val title = if (showCompleted) l10n("tasks.completed.hide") else l10n("tasks.completed.show", completed.size)
                        ButtonRow(title, { chosenShowCompleted = !showCompleted }, centered = true)
                    }
                }
                TaskUndoToast(undoTaskID) { undoTaskID = null }
            }
        }
    }

    if (splits) {
        SplitView({ NavigationStack { list() } }, {
            val id = selectedTaskID
            if (id != null) key(id) { TaskDetailView(id, DetailPane(close = { selectedTaskID = null }, edit = { sheet = TasksSheet.Edit(id) })) }
            else ContentUnavailableView(l10n("tasks.split.placeholder"), AppSymbol.task.rawValue)
        })
    } else NavigationStack { list() }

    Sheet(sheet, { sheet = null }) { shown ->
        when (shown) {
            is TasksSheet.Detail -> TaskDetailView(shown.id)
            is TasksSheet.New -> TaskQuickEntrySheet(shown.id)
            is TasksSheet.Edit -> TaskEditorView(TaskEditorMode.Edit(shown.id))
        }
    }
    ClosesForDeepLink { sheet = null }
    TaskDeleteDialog(pendingDelete?.let { id -> tasks.firstOrNull { it.id == id } }, { pendingDelete = null }) {
        model.apply(DatabaseMutation.delete(it.id))
    }
}

/** "Delete task?" with the task's title; shown while [task] is not null. */
@Composable
fun TaskDeleteDialog(task: TaskItem?, onDismiss: () -> Unit, onDelete: (TaskItem) -> Unit) {
    if (task == null) return
    ConfirmationDialog(
        l10n("tasks.delete.title"), true, onDismiss, l10n("tasks.delete.message", task.title),
        listOf(
            AlertAction(l10n("tasks.delete.confirm"), AlertAction.Role.Destructive) { onDelete(task) },
            AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
        ),
    )
}

/** `ContentUnavailableView` as a list row (the design one fills a page and scrolls itself). */
@Composable
private fun EmptyRow(titleKey: String, symbol: AppSymbol, detailKey: String) =
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Icon(symbol, font = Font.largeTitle, scale = 1.4f, color = Color.secondary)
        Spacer(Modifier.height(16.dp))
        Text(l10n(titleKey), font = Font.title2.bold(), align = TextAlign.Center)
        Text(l10n(detailKey), Modifier.padding(top = 6.dp), Font.subheadline, Color.secondary, TextAlign.Center)
    }

/** The next lesson of [subjectID] from the subject's timetable (null: no subject, no resolver or no lesson). */
fun TaskSupport.nextLesson(subjectID: EntityID<Subject>?, model: sk.simondev.tabula.state.AppModel): NextLesson? {
    val subject = model.database?.subjects?.firstOrNull { it.id == subjectID && !it.isDeleted } ?: return null
    val resolver = model.resolver(subject.timetableID) ?: return null
    return NextLessonResolver.find(subject.id, resolver, model.now)
}

/** The subject of the lesson that is on now, else of the next one, in the active timetable (the quick-entry default). */
fun TaskSupport.currentOrNextSubject(model: sk.simondev.tabula.state.AppModel): EntityID<Subject>? {
    val timetable = model.activeTimetable ?: return null
    val nowNext = model.resolver(timetable.id)?.nowAndNext(model.now) ?: return null
    return (nowNext.current ?: nowNext.next)?.subject?.id
}

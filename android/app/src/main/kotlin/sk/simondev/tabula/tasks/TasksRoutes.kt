package sk.simondev.tabula.tasks

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.TaskItem
import sk.simondev.tabula.core.model.TaskKind
import sk.simondev.tabula.design.*
import sk.simondev.tabula.editors.EditorUnavailableView
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.environment.appNavigation
import sk.simondev.tabula.logic.components.EditorContext
import sk.simondev.tabula.logic.reminders.ItemLink
import sk.simondev.tabula.logic.tasks.TaskListModel
import sk.simondev.tabula.logic.tasks.TaskSegment
import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.routing.RoutePlacement
import sk.simondev.tabula.routing.RouteProvider
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.timetable.shared.LocalEditorContext
import java.util.UUID

// Launch routes of the Tasks feature, ids as in `TasksRoutes.swift`. `tasks.detail` is also the notification deep-link target;
// `tasks.editor-new` is opened by the lesson detail with an `EditorContext(NewTask)` that prefills subject, due and link.

object TasksRoutes : RouteProvider {
    private fun tab(id: String, view: @Composable () -> Unit) = AppRoute(id, RoutePlacement.TabRoot(AppTab.tasks), view)
    private fun sheet(id: String, view: @Composable () -> Unit) = AppRoute(id, RoutePlacement.Sheet(AppTab.tasks), view)

    override val routes = listOf(
        tab("tasks") { TasksRootView() },
        tab("tasks.upcoming") { TasksRootView(initialSegment = TaskSegment.upcoming) },
        tab("tasks.overdue") { TasksRootView(initialSegment = TaskSegment.overdue) },
        tab("tasks.completed") { TasksRootView(initialSegment = TaskSegment.completed) },
        // iOS raises its medium sheet to full height for the keyboard, which the focused title opens at once.
        sheet("tasks.quick-add") { TaskQuickEntrySheet(remember { newID() }) },
        sheet("tasks.editor") { TaskEditorRouteView() },
        sheet("tasks.editor-new") { TaskEditorNewRouteView() },
        sheet("tasks.detail") { TaskDetailRouteView() },
        tab("tasks.selected") { TasksRootView(initialSelection = sampleTask(appModel)?.id) },
    )
}

private fun newID(): EntityID<TaskItem> = EntityID(UUID.randomUUID())

/** Seed data for the routes opened without ids: the first open task by due date, else any task. */
private fun sampleTask(model: AppModel): TaskItem? {
    val tasks = model.database?.tasks.orEmpty().filter { !it.isDeleted }
    val now = model.calendarContext.local(from = model.now)
    return listOf(TaskSegment.today, TaskSegment.overdue, TaskSegment.upcoming)
        .firstNotNullOfOrNull { TaskListModel.tasks(it, tasks, now).firstOrNull() } ?: tasks.firstOrNull()
}

/** `tasks.detail`: the deep-linked task, else a sample task from the seed. */
@Composable
private fun TaskDetailRouteView() {
    val id = (appNavigation.presentedItem as? ItemLink.Task)?.id ?: sampleTask(appModel)?.id
    if (id != null) TaskDetailView(id)
    else ContentUnavailableView(l10n("tasks.detail.missing"), "tray")
}

@Composable
private fun TaskEditorRouteView() {
    val task = sampleTask(appModel)
    if (task != null) TaskEditorView(TaskEditorMode.Edit(task.id)) else EditorUnavailableView(l10n("tasks.editor.unavailable"))
}

@Composable
private fun TaskEditorNewRouteView() {
    val id = remember { newID() }
    val context = LocalEditorContext.current
    val target = context?.target as? EditorContext.Target.NewTask
    // Without a lesson: "Add homework" from the system (`ItemLink.NewTask`: tile, launcher shortcut).
    TaskEditorView(TaskEditorMode.New(id), target?.prefill, context?.timetableID?.takeIf { target != null }, newKind = TaskKind.homework)
}

package sk.simondev.tabula.tasks

import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.SubjectSummary
import sk.simondev.tabula.core.model.TaskItem
import sk.simondev.tabula.core.model.TaskPriority
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.completeTask
import sk.simondev.tabula.logic.tasks.TaskDueDescription
import sk.simondev.tabula.logic.tasks.TaskEdits
import sk.simondev.tabula.logic.tasks.TaskRowModel
import sk.simondev.tabula.logic.tasks.TaskSection
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.state.ApplyResult
import sk.simondev.tabula.timetable.shared.LabelChip
import sk.simondev.tabula.timetable.shared.SubjectBadge
import sk.simondev.tabula.timetable.shared.materialFill
import sk.simondev.tabula.timetable.shared.mediumScale
import java.time.Instant

/** The round completion button of a task: an outline, or a filled circle with a checkmark. */
@Composable
fun TaskCompletionControl(isCompleted: Boolean, action: () -> Unit, modifier: Modifier = Modifier) {
    val diameter = scaledMetric(28.dp)
    val label = l10n(if (isCompleted) "tasks.action.reopen" else "tasks.action.complete")
    val haptics = rememberHaptics()
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Box(
        modifier.defaultMinSize(44.dp, 44.dp).clickable(source, null, role = Role.Button) { haptics.impact(); action() }
            .semantics { contentDescription = label }.alpha(if (pressed) .5f else 1f),
        Alignment.Center,
    ) {
        if (isCompleted) Box(Modifier.size(diameter).background(Color.ink, CapsuleShape), Alignment.Center) {
            Icon("checkmark", font = Font.system(diameter * .45f).bold(), color = Color.onInk)
        } else Box(Modifier.size(diameter).border(2.dp, Color.secondary, CapsuleShape))
    }
}

/** "High" or "Urgent" with its symbol; nothing for the other priorities. */
@Composable
fun TaskPriorityBadge(row: TaskRowModel, modifier: Modifier = Modifier) {
    val key = row.priorityBadgeKey ?: return
    LabelChip(l10n(key), row.prioritySymbolName, modifier, inList = true, outline = if (row.priority == TaskPriority.urgent) Color.ink else Color.secondary)
}

@Composable
private fun TaskSubjectLine(subject: SubjectSummary?, text: String) = Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
    if (subject != null) SubjectBadge(subject, size = minOf(scaledMetric(20.dp, FontRole.Subheadline), 28.dp))
    Text(text, font = Font.subheadline, color = Color.secondary)
}

/** Title, subject, due date and the small indicators of a task. */
@Composable
fun TaskRowText(row: TaskRowModel, modifier: Modifier = Modifier, section: TaskSection? = null) {
    val model = appModel
    Column(modifier, Arrangement.spacedBy(4.dp)) {
        Text(row.title, font = Font.body, color = if (row.isCompleted) Color.secondary else Color.primary, strikethrough = row.isCompleted)
        row.subtitle(model.renderer)?.let { TaskSubjectLine(row.subject, it) }
        when (val line = row.dueLine(section)) {
            is TaskDueDescription.Line.Full -> Label(
                line.due.text(model.renderer), if (row.isOverdue) AppSymbol.overdue else AppSymbol.date,
                font = Font.subheadline, color = if (row.isOverdue) Color.correction else Color.secondary,
            )
            is TaskDueDescription.Line.TimeOnly -> Label(model.formatter.time(line.time, from = line.from), AppSymbol.time, font = Font.subheadline, color = Color.secondary)
            null -> {}
        }
        if (row.showsPriorityBadge || row.subtasksTotal > 0 || row.attachmentCount > 0 || row.repeats) Styled(Font.caption, Color.secondary) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                TaskPriorityBadge(row)
                if (row.subtasksTotal > 0) Label(model.renderer.format("tasks.row.subtasks", row.subtasksDone, row.subtasksTotal), AppSymbol.subtasks)
                if (row.attachmentCount > 0) Icon(AppSymbol.attachment, scale = mediumScale)
                if (row.repeats) Icon(AppSymbol.repeats, scale = mediumScale)
            }
        }
    }
}

/**
 * One task in a list: the completion control and the text, which opens the task. TalkBack reads one sentence; opening is its double tap,
 * completing (or reopening) a custom action. Direct child of a `Section`.
 */
@Composable
fun TaskRowView(row: TaskRowModel, onOpen: () -> Unit, onToggle: () -> Unit, modifier: Modifier = Modifier, section: TaskSection? = null, onLongClick: (() -> Unit)? = null) {
    val label = row.accessibilityLabel(appModel.renderer)
    val toggle = l10n(if (row.isCompleted) "tasks.action.reopen" else "tasks.action.complete")
    TapRow(
        onOpen,
        modifier.clearAndSetSemantics {
            contentDescription = label; role = Role.Button; onClick { onOpen(); true }
            customActions = listOf(CustomAccessibilityAction(toggle) { onToggle(); true })
        },
        onLongClick = onLongClick,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TaskCompletionControl(row.isCompleted, onToggle)
            TaskRowText(row, Modifier.weight(1f).padding(vertical = 10.dp), section)
        }
    }
}

@Composable
fun TaskSectionHeader(section: TaskSection, count: Int) {
    val isOverdue = section == TaskSection.overdue
    val title = l10n(section.titleKey)
    val value = appModel.renderer.format("tasks.section.count", count)
    Styled(Font.subheadline.semibold(), if (isOverdue) Color.correction else Color.secondary) {
        Row(
            Modifier.clearAndSetSemantics { contentDescription = title; stateDescription = value; heading() },
            Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
        ) {
            if (isOverdue) Icon(AppSymbol.overdue)
            Text(title)
            Text(count.toString())
        }
    }
}

/**
 * `.taskUndoToast($id)`: "Task completed · Undo" above the tab bar for 8 seconds after a completion (until dismissed with TalkBack).
 * Put it in a `Box` over the page.
 */
@Composable
fun BoxScope.TaskUndoToast(undoTaskID: EntityID<TaskItem>?, onClear: () -> Unit) {
    val model = appModel
    val view = LocalView.current
    val reduce = LocalTraits.current.reduceMotion
    LaunchedEffect(undoTaskID) {
        if (undoTaskID == null || view.context.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled) return@LaunchedEffect
        delay(8_000)
        onClear()
    }
    AnimatedVisibility(
        undoTaskID != null, Modifier.align(Alignment.BottomCenter).padding(bottom = LocalSafeArea.current.bottom),
        enter = if (reduce) EnterTransition.None else slideInVertically { it } + fadeIn(), exit = if (reduce) ExitTransition.None else slideOutVertically { it } + fadeOut(),
    ) {
        Row(
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp).widthIn(max = 672.dp).fillMaxWidth().background(materialFill(), ContinuousShape(16.dp)).padding(start = 16.dp, end = 8.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            Text(l10n("tasks.toast.completed"), Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, Font.subheadline)
            Button({
                model.database?.tasks?.firstOrNull { it.id == undoTaskID && !it.isDeleted }?.let {
                    model.apply(DatabaseMutation.upsert(TaskEdits.reopened(it)))
                    TaskSupport.announce("tasks.action.reopen", model, view)
                }
                onClear()
            }, Modifier.defaultMinSize(44.dp, 44.dp)) { Text(l10n("tasks.toast.undo"), font = Font.body.semibold()) }
        }
    }
}

object TaskSupport {
    /** Says a catalog text through TalkBack. */
    @Suppress("DEPRECATION")   // the only way to announce an event that changes nothing under the focus
    fun announce(key: String, model: AppModel, view: View) = view.announceForAccessibility(model.renderer.string(key))

    /** Completes [id]; true when it was applied: then show the undo toast (which announces itself). */
    fun complete(id: EntityID<TaskItem>, at: Instant, model: AppModel): Boolean =
        model.apply(DatabaseMutation.completeTask(id, at)) is ApplyResult.Applied
}

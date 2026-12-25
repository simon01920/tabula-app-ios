package sk.simondev.tabula.logic.reminders

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Exam as ExamEntity
import sk.simondev.tabula.core.model.OccurrenceID
import sk.simondev.tabula.core.model.TaskItem
import sk.simondev.tabula.core.reminders.ReminderAction
import sk.simondev.tabula.core.reminders.ReminderSource
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.completeExam
import sk.simondev.tabula.logic.state.completeTask
import java.time.Instant

/** The item a notification or a deep link points to. */
sealed interface ItemLink {
    data class Task(val id: EntityID<TaskItem>) : ItemLink
    data class Exam(val id: EntityID<ExamEntity>) : ItemLink
    data class Lesson(val id: OccurrenceID) : ItemLink
    data class PackTonight(val date: LocalDate) : ItemLink
    /** The Today tab (widget taps; never produced by a notification). */
    data object Today : ItemLink
    /** The Tasks tab with the editor for a new task ("Add homework" shortcut; never produced by a notification). */
    data object NewTask : ItemLink

    companion object {
        fun of(source: ReminderSource): ItemLink = when (source) {
            is ReminderSource.Task -> Task(source.id)
            is ReminderSource.Exam -> Exam(source.id)
            is ReminderSource.Lesson -> Lesson(source.occurrenceID)
            is ReminderSource.PackTonight -> PackTonight(source.date)
        }
    }
}

/** Which button the user pressed. */
sealed interface NotificationResponseAction {
    /** The notification itself was tapped. */
    data object Open : NotificationResponseAction
    data object Dismiss : NotificationResponseAction
    /** One of our [ReminderAction]s (or an unknown identifier). */
    data class Custom(val identifier: String) : NotificationResponseAction
}

/** What the app should do. */
sealed interface ReminderResponseCommand {
    /** Complete the task/exam, which triggers a re-plan. */
    data class MarkDone(val source: ReminderSource) : ReminderResponseCommand
    /** Add the snooze request. */
    data class Snooze(val delivered: DeliveredNotification, val action: ReminderAction) : ReminderResponseCommand
    /** Open the item; null = just open the app. */
    data class Open(val link: ItemLink?) : ReminderResponseCommand
    data object None : ReminderResponseCommand
}

object ReminderResponseInterpreter {
    fun command(action: NotificationResponseAction, delivered: DeliveredNotification): ReminderResponseCommand {
        val source = delivered.source
        val open = ReminderResponseCommand.Open(source?.let(ItemLink::of))
        return when (action) {
            NotificationResponseAction.Open -> open
            NotificationResponseAction.Dismiss -> ReminderResponseCommand.None
            is NotificationResponseAction.Custom -> when (val reminder = ReminderAction.entries.firstOrNull { it.rawValue == action.identifier }) {
                null -> open
                ReminderAction.markDone ->
                    if (source?.isCompletable == true) ReminderResponseCommand.MarkDone(source) else ReminderResponseCommand.None
                ReminderAction.snoozeOneHour, ReminderAction.snoozeTomorrow -> ReminderResponseCommand.Snooze(delivered, reminder)
            }
        }
    }

    /** The mutation for `MarkDone` (completed at [now]; a repeating task gets its successor). */
    fun mutation(source: ReminderSource, now: Instant): DatabaseMutation? = when (source) {
        is ReminderSource.Task -> DatabaseMutation.completeTask(source.id, now)
        is ReminderSource.Exam -> DatabaseMutation.completeExam(source.id, now)
        is ReminderSource.Lesson, is ReminderSource.PackTonight -> null
    }
}

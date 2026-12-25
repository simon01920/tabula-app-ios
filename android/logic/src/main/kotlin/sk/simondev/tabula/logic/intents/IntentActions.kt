package sk.simondev.tabula.logic.intents

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Exam
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.model.TaskItem
import sk.simondev.tabula.core.reminders.ReminderSource
import sk.simondev.tabula.logic.formatting.CatalogLookup
import sk.simondev.tabula.logic.formatting.TextFormats
import sk.simondev.tabula.logic.reminders.ReminderResponseInterpreter
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.widgets.NowNextDisplay
import sk.simondev.tabula.logic.widgets.NowNextPresenter
import sk.simondev.tabula.logic.widgets.WidgetSnapshot
import sk.simondev.tabula.logic.widgets.WidgetTimelinePlanner
import java.time.Instant
import java.time.ZoneId

/**
 * What a button outside the app asks for: a widget checkbox or a loud alarm's "Done". It runs in the app's process through `AppModel.apply`,
 * exactly like the notification action "Mark done".
 */
sealed interface IntentAction {
    data class CompleteTask(val id: EntityID<TaskItem>) : IntentAction
    data class CompleteExam(val id: EntityID<Exam>) : IntentAction

    /** The reminder source of the item (the notification action's vocabulary). */
    val source: ReminderSource
        get() = when (this) {
            is CompleteTask -> ReminderSource.Task(id)
            is CompleteExam -> ReminderSource.Exam(id)
        }

    companion object {
        /** From an intent extra; null when it is not a UUID. */
        fun ofTask(id: String?): IntentAction? = id?.let { EntityID.parse<TaskItem>(it) }?.let(::CompleteTask)

        /** From an intent extra; null when it is not a UUID. */
        fun ofExam(id: String?): IntentAction? = id?.let { EntityID.parse<Exam>(it) }?.let(::CompleteExam)

        /** What the "Done" button of a loud alarm completes; null when that alarm has no Done ([AlarmSecondaryAction]). */
        fun ofAlarm(sourceRawValue: String): IntentAction? =
            (AlarmSecondaryAction.make(sourceRawValue, snoozeAvailable = false) as? AlarmSecondaryAction.MarkDone)?.action
    }
}

/** What happened (logged on the debug screen; the buttons never show errors for these). */
enum class IntentActionOutcome {
    /** The item is completed now (and a repeating task has its successor). */
    completed,
    /** It was already completed: nothing changed. */
    alreadyDone,
    /** Unknown or deleted item, or a malformed id: nothing changed. */
    notFound,
    /** The store is not loaded / read-only: nothing changed. */
    unavailable,
    /** `AppModel.apply` refused or failed: nothing changed. */
    failed,
}

/** The decision for one action against the current database. */
sealed interface IntentActionDecision {
    /** Apply this mutation (the same value the notification action applies). */
    data class Apply(val mutation: DatabaseMutation) : IntentActionDecision
    /** Do nothing and report this outcome. */
    data class Skip(val outcome: IntentActionOutcome) : IntentActionDecision
}

object IntentActionPlanner {
    /**
     * What to do for [action] on [database] at [now] (null = not loaded). A completed, deleted or unknown item is a no-op, decided BEFORE anything is
     * applied, so a second tap (stale widget, alarm and widget both used) can never create a second successor.
     */
    fun decide(action: IntentAction, database: TabulaDatabase?, now: Instant): IntentActionDecision {
        if (database == null) return IntentActionDecision.Skip(IntentActionOutcome.unavailable)
        val isCompleted = when (action) {
            is IntentAction.CompleteTask -> database.tasks.firstOrNull { it.id == action.id && !it.isDeleted }?.isCompleted
            is IntentAction.CompleteExam -> database.exams.firstOrNull { it.id == action.id && !it.isDeleted }?.isCompleted
        }
        return when (isCompleted) {
            null -> IntentActionDecision.Skip(IntentActionOutcome.notFound)
            true -> IntentActionDecision.Skip(IntentActionOutcome.alreadyDone)
            false -> IntentActionDecision.Apply(ReminderResponseInterpreter.mutation(action.source, now)!!)
        }
    }
}

/** The second button of a loud alarm, next to Stop. */
sealed interface AlarmSecondaryAction {
    /** Stop only. */
    data object None : AlarmSecondaryAction
    data object Snooze : AlarmSecondaryAction
    /** "Done": completes this item. */
    data class MarkDone(val action: IntentAction) : AlarmSecondaryAction

    companion object {
        /** The button policy in force, for `ReminderRenderSignature.alarmButtons`: when it changes, every scheduled alarm is scheduled again once. */
        const val policyID = "done-tasks-exams.v1"

        /**
         * Done for task and exam alarms; Snooze for lessons, "pack tonight" and the test alarm (an empty [sourceRawValue]) when the alarm has a
         * snooze length.
         */
        fun make(sourceRawValue: String, snoozeAvailable: Boolean): AlarmSecondaryAction = when (val source = ReminderSource.parse(sourceRawValue)) {
            is ReminderSource.Task -> MarkDone(IntentAction.CompleteTask(source.id))
            is ReminderSource.Exam -> MarkDone(IntentAction.CompleteExam(source.id))
            else -> if (snoozeAvailable) Snooze else None
        }
    }
}

/**
 * The answer of the "What's next?" shortcut: the same now/next state as the Today header and the Now & Next widget. The sentence is the widget's
 * TalkBack sentence ("Now, Maths, 8:00 to 8:45, room 12, ends at 8:45, Next, …").
 */
object WhatsNextAnswer {
    /** The display at [now]; its `accessibilityLabel` is the answer. */
    fun display(snapshot: WidgetSnapshot?, now: Instant, deviceTimeZone: ZoneId, lookup: CatalogLookup, formats: TextFormats): NowNextDisplay {
        val plan = WidgetTimelinePlanner.plan(snapshot, now, deviceTimeZone)
        val context = plan.context ?: CalendarContext(deviceTimeZone, Weekday.monday)
        return NowNextPresenter(NowNextPresenter.renderer(snapshot, context, lookup, formats), context).display(plan.entries[0])
    }
}

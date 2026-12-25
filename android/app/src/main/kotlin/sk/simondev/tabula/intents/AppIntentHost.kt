package sk.simondev.tabula.intents

import android.util.Log
import sk.simondev.tabula.environment.IcuTextFormats
import sk.simondev.tabula.logic.intents.IntentAction
import sk.simondev.tabula.logic.intents.IntentActionDecision
import sk.simondev.tabula.logic.intents.IntentActionOutcome
import sk.simondev.tabula.logic.intents.IntentActionPlanner
import sk.simondev.tabula.logic.intents.WhatsNextAnswer
import sk.simondev.tabula.reminders.ReminderCoordinator
import sk.simondev.tabula.reminders.ReplanReason
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.state.ApplyResult
import sk.simondev.tabula.widgets.LiveActivityController
import sk.simondev.tabula.widgets.WidgetSnapshotWriter

/** What buttons outside the app do: the widget's checkbox, a loud alarm's "Done", the "What's Next?" shortcut. */
class AppIntentHost(
    private val model: AppModel, private val reminders: ReminderCoordinator, private val widgets: WidgetSnapshotWriter,
    private val liveActivities: LiveActivityController,
) {
    /** The same sequence as a notification's "Mark as Done"; a completed, deleted or unknown item is a no-op, never a second successor. */
    suspend fun perform(action: IntentAction): IntentActionOutcome {
        model.load()
        val outcome = when (val decision = IntentActionPlanner.decide(action, model.database, model.now)) {
            is IntentActionDecision.Skip -> decision.outcome
            is IntentActionDecision.Apply -> when (model.apply(decision.mutation)) {
                is ApplyResult.Applied -> IntentActionOutcome.completed
                ApplyResult.ReadOnly -> IntentActionOutcome.unavailable
                is ApplyResult.Rejected, is ApplyResult.Failed -> IntentActionOutcome.failed
            }
        }
        if (outcome == IntentActionOutcome.completed) {
            model.flush()   // first: the process may be gone any moment
            reminders.engine.removeDelivered(action.source)
            reminders.replanNow(ReplanReason.intentAction)
            liveActivities.refreshNow()
        }
        widgets.flushAndWait()
        Log.i("Tabula", "${action.source.rawValue}: $outcome")
        return outcome
    }

    /** The Now & Next widget's spoken sentence for this moment. */
    suspend fun whatsNextAnswer(): String {
        model.load()
        val environment = model.environment
        return WhatsNextAnswer.display(widgets.source.current(), model.now, environment.deviceTimeZone(), environment.catalogLookup, IcuTextFormats)
            .accessibilityLabel
    }
}

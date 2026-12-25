package sk.simondev.tabula.onboarding

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.logic.onboarding.*
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.state.ApplyOrigin
import sk.simondev.tabula.state.ApplyResult

/** The state of the onboarding: the answers and the pushed steps. All decisions are in [OnboardingDraft]. */
class OnboardingFlow(today: LocalDate, step: OnboardingStep, prefill: (OnboardingDraft) -> OnboardingDraft, private val localStore: OnboardingLocalStore) {
    // Starts with the school type chosen before a change of the app language, which can restart the app.
    var draft by mutableStateOf(prefill(OnboardingDraft.new(today, localStore.loadPendingProfile())))
    /** The pushed steps; the school type is the root. */
    var path by mutableStateOf(step.path)
    /** The result was refused (alert). */
    var failureShown by mutableStateOf(false)

    /** Pushes the step after [step] when its answers are valid. */
    fun advance(step: OnboardingStep) {
        if (draft.canAdvance(step)) step.next?.let { path = it.path }
    }

    fun rememberProgressForLanguageChange() = localStore.savePendingProfile(draft.profile)

    /** "I'll do this later": the suggested lesson times, then finish. */
    fun finishWithSuggestedTimes(model: AppModel, samples: SampleContentController) {
        draft = draft.withPresetTimes()
        finish(OnboardingStep.times, model, samples)
    }

    /** "Just look around": the profile's sample timetable, then finish (the banner offers to remove it). */
    fun lookAround(model: AppModel, samples: SampleContentController) {
        draft = draft.copy(start = StartChoice.sample)
        finish(OnboardingStep.start, model, samples)
    }

    /** Writes the result: replaces an empty database, otherwise adds to the stored one. */
    fun finish(step: OnboardingStep, model: AppModel, samples: SampleContentController) {
        if (!draft.canFinish(step)) return
        if (step != OnboardingStep.start) draft = draft.copy(start = StartChoice.blank)
        val renderer = model.renderer
        val names = OnboardingNames(renderer.string("onboarding.default.timetableName"), renderer.string("onboarding.default.bellScheduleName"), renderer.string("onboarding.default.termName"))
        val mutation = draft.finishMutation(model.database, names, model.calendarContext.firstWeekday, renderer::string, model.now)
        val isSample = draft.start == StartChoice.sample
        // A user save may offer the notification explainer; the sample's homework is not the user's, so looking around never does.
        if (model.apply(mutation, if (isSample) ApplyOrigin.other else ApplyOrigin.userSave) !is ApplyResult.Applied) {
            failureShown = true
            return
        }
        localStore.savePendingProfile(null)
        val database = model.database
        val id = database?.settings?.activeTimetableID
        samples.remember(if (isSample && database != null && id != null) SampleContent.record(id, database) else null)
    }
}

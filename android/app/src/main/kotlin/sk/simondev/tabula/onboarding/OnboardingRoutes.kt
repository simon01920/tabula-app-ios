package sk.simondev.tabula.onboarding

import androidx.compose.runtime.LaunchedEffect
import sk.simondev.tabula.core.model.LessonType
import sk.simondev.tabula.core.model.UserProfile
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.logic.onboarding.OnboardingDraft
import sk.simondev.tabula.logic.onboarding.OnboardingStep
import sk.simondev.tabula.logic.onboarding.RotationChoice
import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.routing.RoutePlacement
import sk.simondev.tabula.routing.RouteProvider
import sk.simondev.tabula.today.TodayRootView

/** Shown even when onboarding was completed (screenshots with any seed). A step route opens that step with sensible answers. */
object OnboardingRoutes : RouteProvider {
    override val routes = listOf(
        step("onboarding", OnboardingStep.schoolType) { it },   // as on first launch: nothing selected
        step("onboarding.school-type", OnboardingStep.schoolType) { it.selecting(UserProfile.secondary) },
        step("onboarding.school-type-university", OnboardingStep.schoolType) { draft ->
            draft.selecting(UserProfile.university).let { it.copy(absences = it.shownAbsences.withTypeAllowance(3, LessonType.lecture)) }
        },
        step("onboarding.start", OnboardingStep.start) { it.selecting(UserProfile.secondary) },
        step("onboarding.week", OnboardingStep.week) { it.selecting(UserProfile.secondary).copy(rotation = RotationChoice.alternatingWeeks, followsCalendarParity = true, termEnabled = true) },
        step("onboarding.week-days", OnboardingStep.week) { it.selecting(UserProfile.elementary).copy(rotation = RotationChoice.alternatingDays) },
        step("onboarding.times", OnboardingStep.times) { it.selecting(UserProfile.secondary) },
        step("onboarding.times-individual", OnboardingStep.times) { it.selecting(UserProfile.university) },
        AppRoute("onboarding.sample-banner", RoutePlacement.TabRoot(AppTab.today)) {
            val samples = LocalServices.current.sampleContent
            TodayRootView()
            LaunchedEffect(Unit) { samples.markActiveTimetableAsSample() }
        },
    )

    private fun step(id: String, step: OnboardingStep, prefill: (OnboardingDraft) -> OnboardingDraft) = AppRoute(id, RoutePlacement.Onboarding) { OnboardingRootView(step, prefill) }
}

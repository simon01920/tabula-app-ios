package sk.simondev.tabula.onboarding

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import sk.simondev.tabula.absences.AbsenceAllowanceRows
import sk.simondev.tabula.core.model.AbsenceSettings
import sk.simondev.tabula.core.model.UserProfile
import sk.simondev.tabula.design.*

/**
 * The optional absence choice below the school types. University: on by default, with the allowances; everyone else: one switch.
 * Untouched, the defaults of the school type apply; any change is stored as the user's own when onboarding finishes.
 */
@Composable
internal fun OnboardingAbsenceCard(flow: OnboardingFlow) {
    val settings = flow.draft.shownAbsences
    fun update(edit: (AbsenceSettings) -> AbsenceSettings) { flow.draft = flow.draft.copy(absences = edit(flow.draft.shownAbsences)) }
    OnboardingCard {
        OnboardingSectionHeader(l10n("onboarding.absences.header"))
        if (flow.draft.profile?.effective != UserProfile.university) Toggle(l10n("settings.absences.enabled"), settings.isEnabled, { on -> update { it.copy(isEnabled = on) } }, TallRow)
        else if (settings.isEnabled) {
            Text(l10n("onboarding.absences.on"))
            AbsenceAllowanceRows(settings, ::update)
            OnboardingTextButton(l10n("onboarding.absences.dontTrack"), { update { it.copy(isEnabled = false) } })
        } else {
            Text(l10n("onboarding.absences.off"))
            OnboardingTextButton(l10n("onboarding.absences.track"), { update { it.copy(isEnabled = true) } })
        }
        Text(l10n("absences.allowance.note"), font = Font.footnote, color = Color.secondary)
    }
}

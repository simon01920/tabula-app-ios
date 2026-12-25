package sk.simondev.tabula.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.design.*
import sk.simondev.tabula.editors.DateRow
import sk.simondev.tabula.editors.WeekdayChips
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.logic.onboarding.*

/** "Your week": school days, how the timetable repeats (with an explicit anchor per pattern) and optional term dates. */
@Composable
internal fun WeekStep(flow: OnboardingFlow) {
    val draft = flow.draft
    val firstWeekday = appModel.calendarContext.firstWeekday
    StepScaffold(
        OnboardingStep.week, l10n("onboarding.week.title"), l10n("onboarding.week.subtitle"), l10n("onboarding.action.continue"),
        draft.canAdvance(OnboardingStep.week), { flow.advance(OnboardingStep.week) },
    ) {
        OnboardingSectionHeader(l10n("onboarding.week.days.title"))
        OnboardingCard {
            WeekdayChips(OnboardingDraft.orderedWeekdays(firstWeekday), { it in draft.enabledDays }) { day, on -> flow.draft = flow.draft.with(day, on) }
            if (draft.enabledDays.isEmpty()) OnboardingErrorLine(l10n("onboarding.week.days.empty"))
        }
        OnboardingSectionHeader(l10n("onboarding.week.repeat.title"))
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            draft.availableRotations.forEach { choice ->
                val key = "onboarding.week.repeat.$choice"
                OnboardingChoiceRow(l10n(key), if (choice == RotationChoice.none) null else l10n("$key.detail"), choice.icon, draft.rotation == choice) { flow.draft = flow.draft.copy(rotation = choice) }
            }
        }
        when (draft.rotation) {
            RotationChoice.alternatingWeeks -> AlternatingWeeksCard(flow)
            RotationChoice.alternatingDays -> AlternatingDaysCard(flow)
            RotationChoice.customCycle -> CustomCycleCard(flow)
            RotationChoice.none -> {}
        }
        TermCard(flow)
    }
}

private val RotationChoice.icon: String
    get() = when (this) {
        RotationChoice.none -> "calendar"
        RotationChoice.alternatingWeeks -> "arrow.left.arrow.right"
        RotationChoice.alternatingDays -> "arrow.triangle.2.circlepath"
        RotationChoice.customCycle -> "repeat"
    }

@Composable
private fun AlternatingWeeksCard(flow: OnboardingFlow) = OnboardingCard {
    val draft = flow.draft
    val renderer = appModel.renderer
    val firstWeekday = appModel.calendarContext.firstWeekday
    val question = l10n("onboarding.week.anchor.week")
    val names = listOf(l10n("onboarding.week.weekA"), l10n("onboarding.week.weekB"))
    Text(question, font = Font.headline)
    AdaptiveSegmentedPicker(question, listOf(1, 2), draft.effectiveCycleWeek, { flow.draft = flow.draft.copy(currentCycleWeek = it) }, TallRow) { names[it - 1] }
    Toggle(l10n("onboarding.week.parity.toggle"), draft.followsCalendarParity, { flow.draft = flow.draft.copy(followsCalendarParity = it) }, TallRow)
    // With calendar parity: which parity week A has, and this week's number.
    val footer = if (!draft.followsCalendarParity) l10n("onboarding.week.anchor.week.footer")
    else renderer.format(if (draft.weekAIsOdd(firstWeekday)) "onboarding.week.parity.oddA" else "onboarding.week.parity.evenA", draft.currentISOWeek(firstWeekday).week)
    Text(footer, font = Font.footnote, color = Color.secondary)
}

@Composable
private fun AlternatingDaysCard(flow: OnboardingFlow) = OnboardingCard {
    val draft = flow.draft
    val anchor = draft.dayCycleAnchorDate
    val question = if (anchor == draft.today) l10n("onboarding.week.anchor.day.today")
    else appModel.renderer.format("onboarding.week.anchor.day.date", appModel.formatter.date(anchor, TimetableFormatter.DateStyle.weekdayDayMonth))
    val names = listOf(l10n("onboarding.week.dayA"), l10n("onboarding.week.dayB"))
    Text(question, font = Font.headline)
    AdaptiveSegmentedPicker(question, listOf(1, 2), draft.currentCycleDay, { flow.draft = flow.draft.copy(currentCycleDay = it) }, TallRow) { names[it - 1] }
    Text(l10n("onboarding.week.anchor.day.footer"), font = Font.footnote, color = Color.secondary)
}

@Composable
private fun CustomCycleCard(flow: OnboardingFlow) = OnboardingCard {
    val draft = flow.draft
    val renderer = appModel.renderer
    OnboardingStepper(
        l10n("onboarding.rotation.cycleLength"), draft.customCycleLength, { flow.draft = flow.draft.copy(customCycleLength = it) }, OnboardingDraft.customCycleLengths,
        renderer.format("onboarding.rotation.cycleLength.value", draft.customCycleLength),
    )
    MenuPicker(l10n("onboarding.week.anchor.week"), (1..draft.cycleWeekCount).toList(), draft.effectiveCycleWeek, { flow.draft = flow.draft.copy(currentCycleWeek = it) }, TallRow) {
        renderer.format("timetable.cycle.numberedWeek", it)
    }
}

@Composable
private fun TermCard(flow: OnboardingFlow) = OnboardingCard {
    val draft = flow.draft
    Toggle(draft.termEnabled, { flow.draft = flow.draft.copy(termEnabled = it) }, TallRow) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(l10n("onboarding.term.title"))
            Text(l10n("onboarding.term.footer"), font = Font.footnote, color = Color.secondary)
        }
    }
    if (draft.termEnabled) {
        DateRow(l10n("onboarding.term.start"), draft.termStart, { flow.draft = flow.draft.copy(termStart = it) }, modifier = TallRow)
        DateRow(l10n("onboarding.term.end"), draft.termEnd, { flow.draft = flow.draft.copy(termEnd = it) }, modifier = TallRow)
        draft.termIssue?.let { OnboardingErrorLine(l10n("onboarding.term.error.$it")) }
    }
}

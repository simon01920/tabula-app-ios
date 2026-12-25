package sk.simondev.tabula.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.design.*
import sk.simondev.tabula.editors.TimeRow
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.formatting.DynamicL10nKeys
import sk.simondev.tabula.logic.onboarding.*

/** "Lesson times": fixed periods (generator with a live preview) or individual times (default length). "I'll Do This Later" takes the suggestion. */
@Composable
internal fun TimesStep(flow: OnboardingFlow) {
    val model = appModel
    val samples = LocalServices.current.sampleContent
    val draft = flow.draft
    fun choose(kind: TimeStructureKind) { flow.draft = flow.draft.copy(timeKind = kind) }
    StepScaffold(
        OnboardingStep.times, draft.term("onboarding.time.title"), l10n("onboarding.time.subtitle"), l10n("onboarding.action.start"),
        draft.canFinish(OnboardingStep.times), { flow.finish(OnboardingStep.times, model, samples) },
    ) {
        val fixed = draft.timeKind == TimeStructureKind.bellSchedule
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OnboardingChoiceRow(l10n("onboarding.time.kind.fixed"), l10n("onboarding.time.kind.fixed.detail"), "bell", fixed) { choose(TimeStructureKind.bellSchedule) }
            OnboardingChoiceRow(l10n("onboarding.time.kind.individual"), l10n("onboarding.time.kind.individual.detail"), "clock", !fixed) { choose(TimeStructureKind.freeForm) }
        }
        if (fixed) {
            BellEditor(flow)
            Preview(draft)
        } else OnboardingCard {
            OnboardingMinutesField(draft.term("onboarding.time.length"), draft.freeFormMinutes, { flow.draft = flow.draft.copy(freeFormMinutes = it) }, OnboardingDraft.freeFormMinutesRange)
        }
        val detail = l10n("onboarding.time.later.detail")
        Column(Modifier.padding(horizontal = 4.dp), Arrangement.spacedBy(4.dp)) {
            OnboardingTextButton(l10n("onboarding.time.later"), { flow.finishWithSuggestedTimes(model, samples) }, hint = detail)
            Text(detail, Modifier.clearAndSetSemantics {}, Font.footnote, Color.secondary)
        }
    }
}

@Composable
private fun BellEditor(flow: OnboardingFlow) = OnboardingCard {
    val draft = flow.draft
    val breaks = OnboardingDraft.breakMinutesRange
    TimeRow(draft.term("onboarding.time.firstStart"), LocalTime.of(draft.firstStartMinutes) ?: LocalTime.midnight, { flow.draft = flow.draft.copy(firstStartMinutes = it.minuteOfDay) }, TallRow)
    OnboardingMinutesField(draft.term("onboarding.time.length"), draft.lessonMinutes, { flow.draft = flow.draft.copy(lessonMinutes = it) }, OnboardingDraft.lessonMinutesRange)
    OnboardingStepper(draft.term("onboarding.time.count"), draft.lessonCount, { flow.draft = flow.draft.copy(lessonCount = it) }, OnboardingDraft.lessonCountRange, appModel.formatter.number(draft.lessonCount))
    OnboardingMinutesField(l10n("onboarding.time.shortBreak"), draft.shortBreakMinutes, { flow.draft = flow.draft.copy(shortBreakMinutes = it) }, breaks)
    OnboardingMinutesField(draft.term("onboarding.time.longBreak"), draft.longBreakMinutes, { flow.draft = flow.draft.copy(longBreakMinutes = it) }, breaks)
}

@Composable
private fun Preview(draft: OnboardingDraft) = OnboardingCard {
    val renderer = appModel.renderer
    val formatter = appModel.formatter
    val times = draft.bellPreview
    Text(l10n("onboarding.time.preview.title"), Modifier.semantics { heading() }, Font.headline)
    if (times.isEmpty()) OnboardingErrorLine(l10n("onboarding.time.error.empty"))
    times.forEachIndexed { index, slot ->
        val range = formatter.timeRange(slot.start, slot.end)
        val spoken = renderer.format(DynamicL10nKeys.term("onboarding.time.preview.row", draft.preset.terminology), index + 1, range)
        Row(Modifier.clearAndSetSemantics { contentDescription = spoken }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Box(Modifier.background(Color.fill, CapsuleShape).defaultMinSize(32.dp, 32.dp), Alignment.Center) { Text(formatter.number(index + 1), font = Font.subheadline.semibold().monospacedDigit()) }
            Text(range, font = Font.body.monospacedDigit())
        }
    }
    if (times.isNotEmpty() && times.size < draft.lessonCount) Text(l10n("onboarding.time.preview.truncated"), font = Font.footnote, color = Color.secondary)
}

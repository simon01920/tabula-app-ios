package sk.simondev.tabula.onboarding

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.formatting.DynamicL10nKeys
import sk.simondev.tabula.logic.onboarding.OnboardingDraft
import sk.simondev.tabula.logic.onboarding.OnboardingStep
import sk.simondev.tabula.logic.theme.AppSymbol

/** [base] in the wording of the chosen school type ("lesson" / "class or lecture"). */
@Composable
internal fun OnboardingDraft.term(base: String): String = l10n(DynamicL10nKeys.term(base, preset.terminology))

/** One step: a scrolling column with a large title and an introduction, and one full-width primary button at the bottom. */
@Composable
internal fun StepScaffold(
    step: OnboardingStep, title: String, subtitle: String? = null, actionTitle: String, actionEnabled: Boolean, action: () -> Unit, content: @Composable () -> Unit,
) = NavigationPage(
    appModel.renderer.format("onboarding.progress", step.index + 1, OnboardingStep.count), leadingTitle = true,
    bottomBar = {
        Button(action, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), ButtonStyle.BorderedProminent, ControlSize.Large, actionEnabled) {
            Box(Modifier.fillMaxWidth().heightIn(min = 44.dp), Alignment.Center) { Text(actionTitle, align = TextAlign.Center) }
        }
    },
) {
    ScrollView(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp), spacing = 20.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.semantics { heading() }, Font.largeTitle.bold())
            if (subtitle != null) Text(subtitle)
        }
        content()
    }
}

/** A grouped card for related controls. */
@Composable
internal fun OnboardingCard(content: @Composable () -> Unit) = Column(Modifier.fillMaxWidth().cardSurface().padding(16.dp), Arrangement.spacedBy(12.dp)) { content() }

@Composable
internal fun OnboardingSectionHeader(title: String) = Text(title, Modifier.semantics { heading() }, Font.title3.bold())

/** A large row of a single choice: the selection is a checkmark and an outline, never colour alone. */
@Composable
internal fun OnboardingChoiceRow(title: String, detail: String?, icon: String, selected: Boolean, onSelect: () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 44.dp).cardSurface().then(if (selected) Modifier.border(2.dp, Color.ink, ContinuousShape(Surface.cornerRadius)) else Modifier)
        .selectable(selected, null, null, role = Role.RadioButton, onClick = onSelect).padding(14.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    AdaptiveStack(Modifier.weight(1f), spacing = 12.dp) {
        ScaledIcon(icon, base = 28.dp, maximum = 40.dp, relativeTo = FontRole.Title2, color = Color.ink)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, font = TypeScale.rowTitle)
            if (detail != null) Text(detail, font = Font.subheadline, color = Color.pencil)
        }
    }
    ScaledIconFrame(23.5.dp, 36.dp) { ScaledIcon(if (selected) AppSymbol.completed else AppSymbol.notCompleted, base = 20.dp, maximum = 31.dp, color = if (selected) Color.ink else Color.secondary) }
}

/** Whole minutes with a stepper and direct entry (45 → 90 is common). The stored value always stays in [range]. */
@Composable
internal fun OnboardingMinutesField(title: String, value: Int, onChange: (Int) -> Unit, range: IntRange, step: Int = 5) {
    val model = appModel
    var typed by remember { mutableStateOf<String?>(null) }   // while the field has the focus
    val spoken = model.renderer.format("onboarding.minutes", value)
    fun set(next: Int) { typed = null; onChange(next.coerceIn(range)) }
    AdaptiveStack(Modifier.fillMaxWidth().heightIn(min = 44.dp), spacing = 12.dp) {
        Text(title, Modifier.expands())
        // At accessibility sizes the field and the stepper get a line each.
        AdaptiveStack(spacing = 8.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                BoxedTextField(
                    typed ?: value.toString(), { text -> typed = text.filter(Char::isDigit).take(4); typed?.toIntOrNull()?.let { onChange(it.coerceIn(range)) } }, title,
                    Modifier.width(scaledMetric(44.dp) + 16.dp).onFocusChanged { if (!it.hasFocus) typed = null }.semantics { stateDescription = spoken },
                    KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                )
                Text(l10n("onboarding.unit.minutes"), Modifier.clearAndSetSemantics {}, color = Color.secondary)
            }
            StepperButtons({ set(value - step) }, { set(value + step) }, value > range.first, value < range.last, spoken)
        }
    }
}

/** A stepper over a small count with its value next to the label. */
@Composable
internal fun OnboardingStepper(title: String, value: Int, onChange: (Int) -> Unit, range: IntRange, valueText: String) =
    Stepper({ onChange(value - 1) }, { onChange(value + 1) }, TallRow, value > range.first, value < range.last, valueText) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.weight(1f).alignByBaseline())
            Text(valueText, Modifier.alignByBaseline(), Font.body.monospacedDigit())
        }
    }

/** A red warning icon and plain text: readable on any background. */
@Composable
internal fun OnboardingErrorLine(text: String) = Label(text, AppSymbol.warning, font = Font.subheadline, iconColor = Color.correction)

/** A borderless text action on the page, with a 44dp target across the whole width. */
@Composable
internal fun OnboardingTextButton(title: String, onClick: () -> Unit, icon: String? = null, font: androidx.compose.ui.text.TextStyle = Font.body, hint: String? = null) = Box(
    Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(null, null, role = Role.Button, onClickLabel = hint, onClick = onClick), Alignment.CenterStart,
) { if (icon == null) Text(title, font = font, color = Color.ink) else Label(title, icon, font = font, color = Color.ink) }

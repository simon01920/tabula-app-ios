package sk.simondev.tabula.design

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.logic.editors.ValidationSeverity
import sk.simondev.tabula.logic.theme.AppSymbol

/**
 * SwiftUI `TextField`. [prompt] is the grey hint, [label] the TalkBack name. [wraps] = `axis: .vertical`; with
 * [keepsLineBreaks] false a typed line break becomes a space. Keyboard types: [KeyboardOptions]. [isSecure] = `SecureField`, [autofill] =
 * `.textContentType`: what the password manager may offer here.
 */
@Composable
fun TextField(
    text: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, prompt: String = "",
    font: TextStyle = LocalFont.current, align: TextAlign = TextAlign.Start, wraps: Boolean = false, keepsLineBreaks: Boolean = false,
    minLines: Int = 1, enabled: Boolean = LocalEnabled.current, focus: FocusRequester? = null,
    keyboard: KeyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = if (keepsLineBreaks) ImeAction.Default else ImeAction.Done),
    onSubmit: (() -> Unit)? = null, isSecure: Boolean = false, autofill: ContentType? = null,
) {
    // The field keeps its own cursor; a change from outside puts it at the end.
    var value by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    if (value.text != text) value = TextFieldValue(text, TextRange(text.length))
    val color = if (enabled) LocalContentColor.current else Color.tertiary
    BasicTextField(
        value,
        { next ->
            val clean = if (keepsLineBreaks) next else next.copy(text = next.text.replace('\n', ' '))
            val changed = clean.text != value.text
            value = clean
            if (changed) onChange(clean.text)
        },
        modifier.then(if (focus != null) Modifier.focusRequester(focus) else Modifier).semantics { contentDescription = label; if (autofill != null) contentType = autofill },
        enabled = enabled, textStyle = font.copy(color = color, textAlign = align), keyboardOptions = keyboard,
        keyboardActions = KeyboardActions(onAny = { if (onSubmit != null) onSubmit() else defaultKeyboardAction(keyboard.imeAction) }),
        singleLine = !wraps, minLines = minLines, visualTransformation = if (isSecure) PasswordVisualTransformation() else VisualTransformation.None, cursorBrush = SolidColor(Color.ink),
        decorationBox = { field ->
            Box(contentAlignment = if (align == TextAlign.End) Alignment.TopEnd else Alignment.TopStart) {
                if (value.text.isEmpty() && prompt.isNotEmpty()) Text(prompt, font = font, color = Color.tertiary, align = align, maxLines = if (wraps) Int.MAX_VALUE else 1)
                field()
            }
        },
    )
}

/** `LabeledTextField`: visible label, right-aligned input, stacked at accessibility sizes. Never a placeholder. */
@Composable
fun LabeledTextField(title: String, text: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, keepsLineBreaks: Boolean = false, keyboard: KeyboardOptions? = null) {
    val options = keyboard ?: KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = if (keepsLineBreaks) ImeAction.Default else ImeAction.Done)
    val field: @Composable (TextAlign) -> Unit = { TextField(text, onChange, title, Modifier.fillMaxWidth(), align = it, wraps = true, keepsLineBreaks = keepsLineBreaks, keyboard = options) }
    if (AdaptiveLayout.isStacked) Column(modifier) { Text(title); field(TextAlign.Start) }
    else Row(modifier, Arrangement.spacedBy(8.dp)) { Text(title); Box(Modifier.weight(1f)) { field(TextAlign.End) } }
}

/** `\.editorErrorsVisible`: false until the user edits the draft; gates errors, never hints. */
val LocalEditorErrorsVisible = compositionLocalOf { true }

/** One inline validation message: [ValidationSeverity.hint] = what is missing, error = a wrong value. */
@Composable
fun ValidationMessage(text: String, severity: ValidationSeverity = ValidationSeverity.error, modifier: Modifier = Modifier) {
    if (severity == ValidationSeverity.error && !LocalEditorErrorsVisible.current) return
    Label(text, if (severity == ValidationSeverity.error) AppSymbol.warning else AppSymbol.info, modifier, Font.footnote, if (severity == ValidationSeverity.error) Color.correction else Color.pencil)
}

/** `EditorTitleField`: the title of an editor in title3, with the hint under it while it is empty. */
@Composable
fun EditorTitleField(prompt: String, text: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, singleLine: Boolean = true, missingHint: String? = null, focus: FocusRequester? = null, onSubmit: (() -> Unit)? = null) =
    Column(modifier.fillMaxWidth().padding(vertical = 2.dp), Arrangement.spacedBy(6.dp)) {
        TextField(text, onChange, prompt, Modifier.fillMaxWidth(), prompt, Font.title3, wraps = true, keepsLineBreaks = !singleLine, focus = focus, onSubmit = onSubmit)
        if (missingHint != null && text.isBlank()) ValidationMessage(missingHint, ValidationSeverity.hint)
    }

/** `EditorHintField`: a short input under the title with its hint as placeholder. */
@Composable
fun EditorHintField(prompt: String, label: String, text: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) =
    Box(modifier.fillMaxWidth().heightIn(min = 44.dp), Alignment.CenterStart) { TextField(text, onChange, label, Modifier.fillMaxWidth(), prompt, wraps = true) }

/** `.searchable`: a rounded field with a magnifying glass and a clear button. Put it in a [Section] or a page's bottom bar. */
@Composable
fun SearchField(text: String, onChange: (String) -> Unit, prompt: String, modifier: Modifier = Modifier) =
    Row(modifier.fillMaxWidth().heightIn(min = 44.dp).background(Color.fill, CapsuleShape).padding(start = 12.dp, end = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Icon("magnifyingglass", font = Font.system(16.dp), color = Color.secondary)
        TextField(text, onChange, prompt, Modifier.weight(1f), prompt, keyboard = KeyboardOptions(imeAction = ImeAction.Search))
        if (text.isNotEmpty()) Icon("xmark.circle.fill", Modifier.clickable { onChange("") }.padding(12.dp), Font.system(14.dp), Color.tertiary, l10n("system.clear"))
    }

/** The filled number field next to a stepper in onboarding (`.background(.quaternary)`). */
@Composable
fun BoxedTextField(text: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, keyboard: KeyboardOptions = KeyboardOptions.Default, align: TextAlign = TextAlign.End) =
    Box(modifier.heightIn(min = 44.dp).background(Color.fill, ContinuousShape(8.dp)).padding(horizontal = 8.dp, vertical = 10.dp), Alignment.CenterEnd) {
        TextField(text, onChange, label, Modifier.fillMaxWidth(), align = align, keyboard = keyboard)
    }

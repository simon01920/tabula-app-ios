package sk.simondev.tabula.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// region Buttons

enum class ButtonStyle { Borderless, Plain, Bordered, BorderedProminent }
enum class ControlSize { Regular, Large }

/**
 * SwiftUI `Button`. `Borderless` (default) = tinted text, `Plain` = the label as it is. The label's colour is set for
 * prominent buttons (`onInkLabel()`). For a whole-row button use [ButtonRow] or [TapRow].
 */
@Composable
fun Button(
    onClick: () -> Unit, modifier: Modifier = Modifier, style: ButtonStyle = ButtonStyle.Borderless, size: ControlSize = ControlSize.Regular,
    enabled: Boolean = LocalEnabled.current, destructive: Boolean = false, tint: Color = Color.Unspecified, label: @Composable () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val color = if (destructive) Color.red else tint.takeOrElse { Color.ink }
    // Not iOS's white on near-white: an outline and a label everybody can read (4.5:1 on every background).
    val isOutlined = style == ButtonStyle.BorderedProminent && !enabled
    val content = when (style) {
        ButtonStyle.Plain -> LocalContentColor.current
        ButtonStyle.BorderedProminent -> if (!enabled) Color.pencil else if (destructive) Color.White else Color.onInk
        else -> if (enabled) color else Color.tertiary
    }
    val fill = when (style) {
        ButtonStyle.Bordered -> if (enabled) color.copy(alpha = .15f) else Color.fill
        ButtonStyle.BorderedProminent -> if (enabled) color else Color.Transparent
        else -> Color.Transparent
    }
    val framed = style == ButtonStyle.Bordered || style == ButtonStyle.BorderedProminent
    val large = size == ControlSize.Large
    val inner = if (framed) Modifier.clip(CapsuleShape).background(fill).then(if (isOutlined) Modifier.border(1.dp, Color.pencil.copy(alpha = .45f), CapsuleShape) else Modifier).padding(horizontal = if (large) 20.dp else 12.dp, vertical = if (large) 14.dp else 7.dp) else Modifier
    Box(
        modifier.clickable(source, null, enabled, role = Role.Button, onClick = onClick).alpha(if (pressed) (if (framed) .75f else .35f) else if (!enabled && style == ButtonStyle.Plain) .4f else 1f).then(inner),
        Alignment.Center, propagateMinConstraints = framed,
    ) {
        Box(contentAlignment = Alignment.Center) { CompositionLocalProvider(LocalContentColor provides content, LocalEnabled provides enabled, LocalInRow provides false, content = label) }
    }
}

@Composable
fun Button(
    title: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: String? = null, style: ButtonStyle = ButtonStyle.Borderless,
    size: ControlSize = ControlSize.Regular, enabled: Boolean = LocalEnabled.current, destructive: Boolean = false, font: TextStyle = LocalFont.current,
) = Button(onClick, modifier, style, size, enabled, destructive) { if (icon == null) Text(title, font = font, align = TextAlign.Center) else Label(title, icon, font = font) }

/** An icon button without glass inside content (`Button { } label: { Image }.buttonStyle(.borderless)`): 44dp target. */
@Composable
fun IconButton(icon: String, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = LocalEnabled.current, color: Color = Color.ink, font: TextStyle = LocalFont.current, hint: String? = null) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Box(
        modifier.size(44.dp).clickable(source, null, enabled, hint, role = Role.Button, onClick = onClick).semantics { contentDescription = label }.alpha(if (pressed) .35f else 1f),
        Alignment.Center,
    ) { Icon(icon, font = font, color = if (enabled) color else Color.tertiary) }
}

// endregion
// region Toggle, stepper, segments

/** `Toggle(isOn:) { label }`. */
@Composable
fun Toggle(title: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, icon: String? = null, enabled: Boolean = LocalEnabled.current) =
    Toggle(checked, onChange, modifier, enabled) { if (icon == null) Text(title) else Label(title, icon) }

@Composable
fun Toggle(checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = LocalEnabled.current, label: @Composable () -> Unit) {
    val haptics = rememberHaptics()
    SpreadRow(
        modifier.toggleable(checked, null, null, enabled, Role.Switch) { haptics.impact(); onChange(it) },
        { CompositionLocalProvider(LocalContentColor provides if (enabled) LocalContentColor.current else Color.tertiary, content = label) },
        // The switch hangs 2dp over the row inset, as on iOS.
        { Box(Modifier.offset(x = 2.dp).overhangs()) { Switch(checked, enabled) } },
    )
}

/** The switch alone, without semantics (`labelsHidden()` toggles add them with `Modifier.toggleable`). */
@Composable
fun Switch(checked: Boolean, enabled: Boolean = true) {
    val x by animateFloatAsState(if (checked) 1f else 0f, spring(.8f, 700f))
    val off = if (LocalTraits.current.isDark) Color(0xFF5B5B5F) else Color(0xFFC5C5C7)
    val track by animateColorAsState(if (checked) Color.ink else off)
    Box(Modifier.size(63.dp, 28.dp).alpha(if (enabled) 1f else .5f).background(track, CapsuleShape)) {
        Box(Modifier.offset { androidx.compose.ui.unit.IntOffset((2.dp.toPx() + 22.dp.toPx() * x).roundToInt(), 2.dp.roundToPx()) }.size(37.dp, 24.dp).background(Color.White, CapsuleShape))
    }
}

/** `Stepper`: − and + on one capsule. [label] shows title and value; TalkBack reads [valueText] and can adjust it. */
@Composable
fun Stepper(
    onDecrement: () -> Unit, onIncrement: () -> Unit, modifier: Modifier = Modifier, canDecrement: Boolean = true, canIncrement: Boolean = true,
    valueText: String = "", label: @Composable () -> Unit,
) = SpreadRow(modifier, label) { Box(Modifier.overhangs()) { StepperButtons(onDecrement, onIncrement, canDecrement, canIncrement, valueText) } }

@Composable
fun StepperButtons(onDecrement: () -> Unit, onIncrement: () -> Unit, canDecrement: Boolean = true, canIncrement: Boolean = true, valueText: String = "") {
    val enabled = LocalEnabled.current
    val less = l10n("system.decrease"); val more = l10n("system.increase")
    Row(Modifier.size(93.dp, 32.dp).background(Color.fill, CapsuleShape), verticalAlignment = Alignment.CenterVertically) {
        StepButton("minus", less, valueText, enabled && canDecrement, onDecrement, Modifier.weight(1f))
        Box(Modifier.size(1.dp, 24.dp).background(Color.tertiary))
        StepButton("plus", more, valueText, enabled && canIncrement, onIncrement, Modifier.weight(1f))
    }
}

@Composable
private fun StepButton(icon: String, label: String, value: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val action by rememberUpdatedState(onClick)
    val can by rememberUpdatedState(enabled)
    val haptics = rememberHaptics()
    var down by remember { mutableStateOf(false) }
    Box(
        modifier.requiredHeight(44.dp).pointerInput(Unit) {
            // Holding repeats faster and faster.
            detectTapGestures(onPress = {
                if (!can) return@detectTapGestures
                down = true; haptics.selection(); action()
                if (withTimeoutOrNull(450) { tryAwaitRelease() } == null) {
                    var wait = 220L
                    while (can && withTimeoutOrNull(wait) { tryAwaitRelease() } == null) { haptics.selection(); action(); wait = maxOf(50, wait - 20) }
                }
                down = false
            })
        }.semantics {
            contentDescription = label; stateDescription = value
            if (!enabled) disabled()
            this[androidx.compose.ui.semantics.SemanticsActions.OnClick] = androidx.compose.ui.semantics.AccessibilityAction(label) { if (enabled) onClick(); enabled }
            this[androidx.compose.ui.semantics.SemanticsProperties.Role] = Role.Button
        },
        Alignment.Center,
    ) { Icon(icon, font = Font.system(15.dp), color = if (!enabled) Color.tertiary else if (down) Color.secondary else Color.primary) }
}

/** `ValueStepper`: a stepper whose value is shown next to the title. */
@Composable
fun ValueStepper(title: String, value: Int, onChange: (Int) -> Unit, range: IntRange, modifier: Modifier = Modifier, valueText: String = value.toString()) =
    Stepper({ onChange(value - 1) }, { onChange(value + 1) }, modifier, value > range.first, value < range.last, valueText) {
        SpreadRow(Modifier, { Text(title) }) { Text(valueText, color = Color.secondary) }
    }

/** `Picker(.segmented)`. Never scales with the text size; use [AdaptiveSegmentedPicker] for translated words. */
@Composable
fun <T> SegmentedPicker(options: List<T>, selection: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = LocalEnabled.current, title: (T) -> String) {
    val index = options.indexOf(selection)
    val position by animateFloatAsState(index.coerceAtLeast(0).toFloat(), spring(.85f, 600f))
    val haptics = rememberHaptics()
    val dark = LocalTraits.current.isDark
    Layout(
        {
            Box(
                Modifier.alpha(if (index < 0) 0f else 1f).dropShadow(CapsuleShape, Shadow(radius = 6.dp, color = Color.Black, offset = androidx.compose.ui.unit.DpOffset(0.dp, 2.dp), alpha = if (dark) 0f else .03f))
                    .background(if (dark) Color(0xFF6C6C71) else Color.White, CapsuleShape),
            )
            options.forEach { o ->
                Box(
                    Modifier.selectable(o == selection, null, null, enabled, Role.Tab) { if (o != selection) haptics.selection(); onSelect(o) }.padding(horizontal = 6.dp).wrapContentHeight(),
                    Alignment.Center,
                ) { Text(title(o), font = Font.system(13.dp).let { if (o == selection) it.semibold() else it.medium() }.copy(letterSpacing = androidx.compose.ui.unit.TextUnit(-.03f, androidx.compose.ui.unit.TextUnitType.Em)), color = if (enabled) Color.primary else Color.tertiary, maxLines = 1, minScale = .8f) }
            }
        },
        modifier.fillMaxWidth().wrapContentHeight().height(32.dp).background(Color.fill, CapsuleShape).selectableGroup(),
    ) { measurables, constraints ->
        val gap = 2.dp.roundToPx(); val w = (constraints.maxWidth - 2f * gap) / options.size.coerceAtLeast(1)
        val knob = measurables[0].measure(Constraints.fixed(w.roundToInt(), constraints.maxHeight - 2 * gap))
        val items = measurables.drop(1).map { it.measure(Constraints.fixed(w.roundToInt(), constraints.maxHeight)) }
        layout(constraints.maxWidth, constraints.maxHeight, mapOf(TextLeading to 0)) {
            knob.place(gap + (w * position).roundToInt(), gap)
            items.forEachIndexed { i, p -> p.place(gap + (w * i).roundToInt(), 0) }
        }
    }
}

/** `.adaptiveSegmentedPicker()`: segments, or a menu at accessibility sizes. */
@Composable
fun <T> AdaptiveSegmentedPicker(label: String, options: List<T>, selection: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier, title: (T) -> String) {
    if (AdaptiveLayout.isStacked) MenuPicker(label, options, selection, onSelect, modifier, title = title)
    else SegmentedPicker(options, selection, onSelect, modifier.semantics { contentDescription = label }, title = title)
}
// endregion
// region Pickers

/** `Picker(.menu)` in a form row: label left, tinted value with up/down chevrons right. [icon]: symbol before an option. */
@Composable
fun <T> MenuPicker(
    label: String, options: List<T>, selection: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = LocalEnabled.current,
    labelIcon: String? = null, showsLabel: Boolean = true, optionIcon: ((T) -> String?)? = null, title: (T) -> String,
) {
    val value: @Composable () -> Unit = {
        PickerMenu(options, selection, onSelect, Modifier.semantics { contentDescription = "$label, ${title(selection)}" }, enabled, optionIcon, title)
    }
    if (!showsLabel) Box(modifier) { value() }
    else LabeledContent({ if (labelIcon == null) Text(label) else Label(label, labelIcon) }, modifier, value)
}

/** The value part of a menu picker, e.g. alone in a row (`labelsHidden()`). */
@Composable
fun <T> PickerMenu(options: List<T>, selection: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = LocalEnabled.current, optionIcon: ((T) -> String?)? = null, title: (T) -> String) =
    Menu({ options.forEach { o -> MenuItem(title(o), optionIcon?.invoke(o), checked = o == selection) { onSelect(o) } } }, modifier, enabled) {
        MenuValue(title(selection), enabled)
    }

/** Tinted text with the up/down chevrons (the look of a menu picker's value). */
@Composable
fun MenuValue(text: String, enabled: Boolean = LocalEnabled.current) {
    val color = if (enabled) Color.ink else Color.tertiary
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f, fill = false), color = color, align = if (AdaptiveLayout.isStacked) TextAlign.Start else TextAlign.End)
        Icon("chevron.up.chevron.down", color = color, scale = .84f)
    }
}

/** `Picker(.inline)`: one row per option with a checkmark. Use as content of a [Section]. */
@Composable
fun <T> InlinePicker(options: List<T>, selection: T, onSelect: (T) -> Unit, enabled: Boolean = LocalEnabled.current, optionIcon: ((T) -> String?)? = null, title: (T) -> String) =
    options.forEach { o -> CheckRow(o == selection, { onSelect(o) }, enabled = enabled) { val i = optionIcon?.invoke(o); if (i == null) Text(title(o)) else Label(title(o), i) } }

/** A row with a trailing checkmark when [checked]. */
@Composable
fun CheckRow(checked: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = LocalEnabled.current, content: @Composable () -> Unit) =
    TapRow(onClick, modifier.semantics { this[androidx.compose.ui.semantics.SemanticsProperties.Selected] = checked }, enabled, Role.RadioButton) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { content() }
            Box(Modifier.padding(start = 12.dp).width(scaledMetric(18.dp)), Alignment.Center) { if (checked) Icon("checkmark", color = Color.ink) }
        }
    }

/** `Picker(.navigationLink)`: value in grey with a chevron, options on a pushed page. */
@Composable
fun <T> LinkPicker(label: String, options: List<T>, selection: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = LocalEnabled.current, title: (T) -> String) =
    NavigationLink({
        val navigator = LocalNavigator.current
        NavigationPage(label) { GroupedList { rows(options, { options.indexOf(it) }) { o -> CheckRow(o == selection, { onSelect(o); navigator?.pop() }) { Text(title(o)) } } } }
    }, modifier, enabled) { LabeledContent(label, title(selection)) }

/** `.longValuePicker()`: a menu, or a pushed list at accessibility sizes. */
@Composable
fun <T> LongValuePicker(label: String, options: List<T>, selection: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier, title: (T) -> String) =
    if (AdaptiveLayout.isStacked) LinkPicker(label, options, selection, onSelect, modifier, title = title) else MenuPicker(label, options, selection, onSelect, modifier, title = title)
// endregion
// region Progress, chips

/** `ProgressView(value:)`: a thin bar. */
@Composable
fun ProgressBar(progress: Float, modifier: Modifier = Modifier, color: Color = Color.ink, label: String? = null) {
    val p = progress.coerceIn(0f, 1f)
    val track = Color.fill.copy(alpha = if (LocalTraits.current.isDark) .32f else .18f)
    Box(modifier.fillMaxWidth().height(4.dp).clip(CapsuleShape).semantics { progressBarRangeInfo = ProgressBarRangeInfo(p, 0f..1f); if (label != null) contentDescription = label }.drawBehind {
        drawRect(track)
        drawLine(color, Offset(size.height / 2, size.height / 2), Offset(maxOf(size.height / 2, size.width * p - size.height / 2), size.height / 2), size.height, StrokeCap.Round)
    })
}

/** `ProgressView()`: the spinner; with [label] under it when given. */
@Composable
fun ProgressView(modifier: Modifier = Modifier, label: String? = null, size: ControlSize = ControlSize.Regular) {
    val turn by rememberInfiniteTransition().animateFloat(0f, 8f, infiniteRepeatable(tween(800, easing = LinearEasing)))
    val color = Color.secondary
    Column(modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }, Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        Box(Modifier.size(if (size == ControlSize.Large) 37.dp else 20.dp).drawBehind {
            val r = this.size.minDimension / 2; val step = turn.toInt()
            repeat(8) { i ->
                val a = Math.toRadians(i * 45.0 - 90); val x = cos(a).toFloat(); val y = sin(a).toFloat()
                drawLine(color.copy(alpha = color.alpha * (1f - ((step - i + 8) % 8) / 8f * .8f)), center + Offset(x, y) * (r * .52f), center + Offset(x, y) * (r * .9f), r * .2f, StrokeCap.Round)
            }
        })
        if (label != null) Text(label, color = Color.secondary, align = TextAlign.Center)
    }
}

/** A text (and icon) in a capsule. */
@Composable
fun Chip(text: String, modifier: Modifier = Modifier, icon: String? = null, font: TextStyle = Font.caption.semibold(), color: Color = Color.primary, fill: Color = Color.fill, onClick: (() -> Unit)? = null) =
    Box(modifier.then(if (onClick != null) Modifier.heightIn(min = 44.dp).clickable(null, null, role = Role.Button, onClick = onClick) else Modifier), Alignment.Center) {
        Box(Modifier.background(fill, CapsuleShape).padding(horizontal = 8.dp, vertical = 3.dp)) {
            CompositionLocalProvider(LocalInRow provides false) { if (icon == null) Text(text, font = font, color = color) else Label(text, icon, font = font, color = color) }
        }
    }

/** A card with an icon, text and optional close button or actions (tips, notices). */
@Composable
fun Banner(title: String?, message: String?, modifier: Modifier = Modifier, icon: String? = null, iconColor: Color = Color.ink, onClose: (() -> Unit)? = null, actions: (@Composable () -> Unit)? = null) =
    Row(modifier.fillMaxWidth().background(Surface.card, ContinuousShape(20.dp)).padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = if (onClose == null) 16.dp else 4.dp), Arrangement.spacedBy(12.dp)) {
        if (icon != null) Icon(icon, font = Font.title2, color = iconColor)
        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
            if (title != null) Text(title, font = Font.headline)
            if (message != null) Text(message, font = Font.subheadline, color = Color.secondary)
            actions?.invoke()
        }
        if (onClose != null) IconButton("xmark", l10n("system.close"), onClose, Modifier.offset(y = (-10).dp), color = Color.secondary, font = Font.system(12.dp))
    }

/** The panel of `.popoverTip` / `TipView`; show it in a [Popover] or in content. */
@Composable
fun TipContent(title: String, message: String?, icon: String? = null, onClose: (() -> Unit)? = null) =
    Box(Modifier.width(300.dp)) { Styled { Banner(title, message, Modifier.background(Color.Transparent), icon, onClose = onClose) } }
// endregion

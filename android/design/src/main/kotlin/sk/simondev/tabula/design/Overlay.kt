package sk.simondev.tabula.design

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.glass.ContinuousRoundedCornerShape
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

// Sheets, alerts, menus and popovers are layers in the app's own window: glass can refract what is behind them,
// gestures hand over between a list and its sheet, and screenshots show everything.

private class Layer {
    var content by mutableStateOf<@Composable () -> Unit>({})
    var locals: CompositionLocalContext? by mutableStateOf(null)
    var isClosing by mutableStateOf(false)
}
private class Host(val haze: HazeState) { val layers = mutableStateListOf<Layer>() }
private val LocalHost = staticCompositionLocalOf<Host> { error("TabulaTheme is missing") }

@Composable
internal fun OverlayHost(content: @Composable () -> Unit) {
    val haze = rememberHazeState()
    val host = remember { Host(haze) }
    val safe = windowSafeArea()
    CompositionLocalProvider(LocalHost provides host, LocalSafeArea provides safe) {
        Box(Modifier.fillMaxSize()) {
            val active = host.layers.lastOrNull { !it.isClosing }
            val covered = active != null
            Box(Modifier.fillMaxSize().hazeSource(haze, 0f).then(if (covered) Modifier.clearAndSetSemantics {} else Modifier)) {
                CompositionLocalProvider(LocalIsActive provides !covered, content = content)
            }
            host.layers.forEachIndexed { i, layer ->
                key(layer) {
                    val top = layer == active
                    Box(Modifier.fillMaxSize().hazeSource(haze, i + 1f).then(if (layer.isClosing) swallowsInput else Modifier).then(if (top) Modifier else Modifier.clearAndSetSemantics {})) {
                        layer.locals?.let { CompositionLocalProvider(it) { CompositionLocalProvider(LocalIsActive provides top, LocalNavigator provides null, LocalPageDepth provides 0, LocalReadableInset provides 0.dp) { layer.content() } } }
                    }
                }
            }
        }
    }
}

/** A second tap on Save while its sheet slides away must not save twice. */
private val swallowsInput = Modifier.pointerInput(Unit) {
    awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } }
}

/** Shows [content] above everything while it is composed; it sees the CompositionLocals of the caller. [isClosing]: only its closing animation still runs. */
@Composable
internal fun Overlay(isClosing: Boolean, content: @Composable () -> Unit) {
    val host = LocalHost.current
    val layer = remember { Layer() }
    val locals = currentCompositionLocalContext
    SideEffect { layer.content = content; layer.locals = locals; layer.isClosing = isClosing }
    DisposableEffect(host) { host.layers += layer; onDispose { host.layers -= layer } }
}

/** The environment of a new page or layer: no page or row of the presenting screen. */
@Composable
internal fun Fresh(elevated: Boolean = true, safe: SafeArea, content: @Composable () -> Unit) {
    val traits = LocalTraits.current
    CompositionLocalProvider(LocalTraits provides traits.copy(isElevated = elevated)) {
        CompositionLocalProvider(
            LocalPageScroll provides null, LocalInRow provides false, LocalSafeArea provides safe,
            LocalFont provides Font.body, LocalContentColor provides Color.primary, LocalEnabled provides true, LocalGlassSource provides null, content = content,
        )
    }
}

private val appear = spring<Float>(dampingRatio = 1f, stiffness = 300f)
private fun blocksTouches() = Modifier.pointerInput(Unit) { detectTapGestures {} }

// region Sheets

enum class Detent { Medium, Large }

/** `@Environment(\.dismiss)`: closes the sheet or cover this is in, or pops the pushed page. */
val LocalDismiss = compositionLocalOf<() -> Unit> { {} }

private class SheetLock { var locked by mutableStateOf(false); var onAttempt: () -> Unit = {} }
private val LocalSheetLock = compositionLocalOf<SheetLock?> { null }

/** `.interactiveDismissDisabled(_:)` from inside a sheet. Android back then runs [onAttempt] (e.g. asks to discard). */
@Composable
fun InteractiveDismissDisabled(disabled: Boolean, onAttempt: () -> Unit = {}) {
    val lock = LocalSheetLock.current ?: return
    SideEffect { lock.locked = disabled; lock.onAttempt = onAttempt }
    DisposableEffect(lock) { onDispose { lock.locked = false } }
}

/**
 * `.sheet(isPresented:)` with `.presentationDetents`. [onDismiss] must set the state to false. [dismissDisabled] =
 * `.interactiveDismissDisabled`: swipe and back do not close it; Android back then calls [onDismissAttempt].
 */
@Composable
fun Sheet(
    isPresented: Boolean, onDismiss: () -> Unit, detents: List<Detent> = listOf(Detent.Large),
    showsGrabber: Boolean = detents.size > 1, dismissDisabled: Boolean = false, onDismissAttempt: () -> Unit = {},
    background: Color = Color.Unspecified, content: @Composable () -> Unit,
) = Sheet(if (isPresented) Unit else null, onDismiss, detents, showsGrabber, dismissDisabled, onDismissAttempt, background) { content() }

/** `.sheet(item:)`. */
@Composable
fun <T : Any> Sheet(
    item: T?, onDismiss: () -> Unit, detents: List<Detent> = listOf(Detent.Large),
    showsGrabber: Boolean = detents.size > 1, dismissDisabled: Boolean = false, onDismissAttempt: () -> Unit = {},
    background: Color = Color.Unspecified, content: @Composable (T) -> Unit,
) {
    var shown by remember { mutableStateOf<T?>(null) }
    // 0 = fully open, 1 = gone.
    val hidden = remember { Animatable(1f) }
    if (item != null) shown = item
    val reduce = LocalTraits.current.reduceMotion
    LaunchedEffect(item != null) {
        if (item != null) hidden.animateTo(0f, appear)
        else if (shown != null) { if (reduce) hidden.snapTo(1f) else hidden.animateTo(1f, appear); shown = null }
    }
    val current = shown ?: return
    Overlay(isClosing = item == null) {
        val scope = rememberCoroutineScope()
        val close by rememberUpdatedState(onDismiss)
        val safe = windowSafeArea()
        val lock = remember { SheetLock() }
        val fixed by rememberUpdatedState(dismissDisabled)
        val blocked by remember { derivedStateOf { fixed || lock.locked } }
        PredictiveBackHandler(LocalIsActive.current) { events ->
            try {
                events.collect { if (!blocked) hidden.snapTo(it.progress * .15f) }
                if (!blocked) close() else if (lock.locked) lock.onAttempt() else onDismissAttempt()
            } catch (e: CancellationException) { scope.launch { hidden.animateTo(0f, appear) }; throw e }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val density = LocalDensity.current
            val height = with(density) { maxHeight.toPx() }
            val largeTop = with(density) { maxOf(safe.top, 24.dp).toPx() }
            val mediumTop = height * .472f
            val wide = maxWidth >= 600.dp
            // y of the sheet's top edge at rest.
            val anchors = detents.sorted().map { if (it == Detent.Medium) mediumTop else largeTop }
            val top = remember { Animatable(anchors.first()) }
            LaunchedEffect(height, largeTop) { top.snapTo(anchors.minBy { abs(it - top.value) }) }
            fun release(velocity: Float) {
                val projected = top.value + velocity * .18f
                val lowest = anchors.max()
                scope.launch {
                    if (projected > lowest + (height - lowest) * .4f && !blocked) {
                        // Carry the finger's position over into the closing animation.
                        hidden.snapTo(((top.value - lowest) / (height - lowest)).coerceIn(0f, 1f)); top.snapTo(lowest); close()
                    } else top.animateTo(anchors.minBy { abs(it - projected) }, spring(.86f, 320f), velocity)
                }
            }
            fun drag(delta: Float) {
                val lowest = anchors.max(); val highest = anchors.min()
                val resisted = if (top.value + delta < highest || blocked && top.value + delta > lowest) delta * .2f else delta
                scope.launch { top.snapTo(top.value + resisted) }
            }
            val nested = remember(anchors) {
                object : NestedScrollConnection {
                    // A list first opens the sheet to its largest size, then scrolls.
                    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                        if (source != NestedScrollSource.UserInput || available.y >= 0 || top.value <= anchors.min()) return Offset.Zero
                        val used = maxOf(available.y, anchors.min() - top.value); drag(used); return Offset(0f, used)
                    }
                    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                        if (source != NestedScrollSource.UserInput || available.y <= 0) return Offset.Zero
                        drag(available.y); return available
                    }
                    override suspend fun onPreFling(available: Velocity): Velocity {
                        if (anchors.any { abs(it - top.value) < 1f }) return Velocity.Zero
                        release(available.y); return available
                    }
                }
            }
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - hidden.value }.background(Color.Black.copy(alpha = if (LocalTraits.current.isDark) .48f else .2f))
                .pointerInput(Unit) { detectTapGestures { if (!blocked) close() } })
            Fresh(safe = if (wide) SafeArea(20.dp) else SafeArea(20.dp, safe.bottom, safe.start, safe.end)) {
                val open = ((mediumTop - top.value) / (mediumTop - largeTop)).coerceIn(0f, 1f).let { if (Detent.Medium in detents) it else 1f }
                val margin = if (wide) 0.dp else lerp(8.dp, 0.dp, open)
                val radius = lerp(35.dp, 38.dp, open); val bottomRadius = if (wide) 38.dp else lerp(48.dp, 0.dp, open)
                val page = if (background != Color.Unspecified) background else Surface.page
                val title = l10n("system.sheet")
                Column(
                    Modifier.align(if (wide) Alignment.TopCenter else Alignment.TopStart)
                        .layoutSheet { top.value.roundToInt() }
                        .graphicsLayer { translationY = hidden.value * (height - top.value) }
                        .padding(start = margin, end = margin, bottom = if (wide) maxOf(24.dp, safe.bottom) else margin)
                        .widthIn(max = 580.dp).fillMaxSize()
                        .clip(ContinuousRoundedCornerShape(radius, radius, bottomRadius, bottomRadius)).background(page)
                        .nestedScroll(nested)
                        .draggable(rememberDraggableState { drag(it) }, Orientation.Vertical, onDragStopped = { release(it) })
                        .semantics { paneTitle = title; if (!blocked) dismiss { close(); true } }
                        .then(blocksTouches()),
                ) {
                    Box(Modifier.fillMaxSize()) {
                        CompositionLocalProvider(LocalDismiss provides { close() }, LocalSheetLock provides lock) { content(current) }
                        if (showsGrabber) Box(Modifier.align(Alignment.TopCenter).padding(top = 5.5.dp).size(58.dp, 4.dp).background(Color.tertiary, CapsuleShape))
                    }
                }
            }
        }
    }
}

/** What the system bars and the camera cutout cover of the window, whatever the presenting page already took. */
@Composable
private fun windowSafeArea(): SafeArea = WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues().let {
    SafeArea(it.calculateTopPadding(), it.calculateBottomPadding(), it.calculateLeftPadding(LayoutDirection.Ltr), it.calculateRightPadding(LayoutDirection.Ltr))
}

/** Places the sheet at [top] and gives it the rest of the height. */
private fun Modifier.layoutSheet(top: () -> Int) = layout { m, c ->
    val y = top()
    val p = m.measure(c.copy(minWidth = 0, minHeight = 0, maxHeight = (c.maxHeight - y).coerceAtLeast(0)))
    layout(p.width, c.maxHeight) { p.place(0, y) }
}

/** `.fullScreenCover`. Its page brings its own way out; Android back calls [onDismiss]. */
@Composable
fun FullScreenCover(isPresented: Boolean, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val hidden = remember { Animatable(1f) }
    var composed by remember { mutableStateOf(false) }
    if (isPresented) composed = true
    LaunchedEffect(isPresented) { hidden.animateTo(if (isPresented) 0f else 1f, appear); if (!isPresented) composed = false }
    if (!composed) return
    Overlay(!isPresented) {
        OnBack { onDismiss() }
        Fresh(elevated = false, safe = windowSafeArea()) {
            Box(Modifier.fillMaxSize().graphicsLayer { translationY = hidden.value * size.height }.background(Surface.page).then(blocksTouches())) { CompositionLocalProvider(LocalDismiss provides onDismiss, content = content) }
        }
    }
}

// endregion
// region Alerts

class AlertAction(val title: String, val role: Role = Role.Default, val enabled: Boolean = true, val onClick: () -> Unit = {}) {
    enum class Role { Default, Cancel, Destructive }
}

/** `.alert(title, isPresented:) { actions } message: { }`. [fields]: text fields under the message. */
@Composable
fun Alert(
    title: String, isPresented: Boolean, onDismiss: () -> Unit, message: String? = null, actions: List<AlertAction> = emptyList(),
    fields: (@Composable () -> Unit)? = null,
) = Dialog(isPresented, onDismiss, title, message, actions.ifEmpty { listOf(AlertAction(l10n("system.ok"))) }, fields, stacked = false)

/** `.confirmationDialog(title, titleVisibility: .visible) { actions } message: { }`; a Cancel button is added when missing. */
@Composable
fun ConfirmationDialog(title: String, isPresented: Boolean, onDismiss: () -> Unit, message: String? = null, actions: List<AlertAction>) {
    val all = if (actions.any { it.role == AlertAction.Role.Cancel }) actions else actions + AlertAction(l10n("system.cancel"), AlertAction.Role.Cancel)
    Dialog(isPresented, onDismiss, title, message, all, null, stacked = true)
}

@Composable
private fun Dialog(isPresented: Boolean, onDismiss: () -> Unit, title: String, message: String?, actions: List<AlertAction>, fields: (@Composable () -> Unit)?, stacked: Boolean) {
    val shown = remember { Animatable(0f) }
    var composed by remember { mutableStateOf(false) }
    if (isPresented) composed = true
    LaunchedEffect(isPresented) { shown.animateTo(if (isPresented) 1f else 0f, spring(1f, 600f)); if (!isPresented) composed = false }
    if (!composed) return
    val haze = LocalHost.current.haze
    Overlay(!isPresented) {
        val cancel = actions.firstOrNull { it.role == AlertAction.Role.Cancel }
        fun run(action: AlertAction) { onDismiss(); action.onClick() }
        OnBack { if (cancel != null) run(cancel) else if (actions.size == 1) run(actions[0]) }
        Fresh(safe = SafeArea()) {
            CompositionLocalProvider(LocalGlassSource provides haze) {
                Box(
                    Modifier.fillMaxSize().alpha(shown.value).background(Color.Black.copy(alpha = if (LocalTraits.current.isDark) .48f else .2f))
                        .pointerInput(stacked) { detectTapGestures { if (stacked && cancel != null) run(cancel) } }.imePadding().padding(24.dp),
                    if (stacked) Alignment.BottomCenter else Alignment.Center,
                ) {
                    Column(
                        Modifier.graphicsLayer { val s = 1.12f - .12f * shown.value; if (!stacked) { scaleX = s; scaleY = s } else translationY = (1 - shown.value) * 60.dp.toPx() }
                            .then(if (stacked) Modifier.padding(bottom = 10.dp) else Modifier)
                            .widthIn(max = if (AdaptiveLayout.isStacked) 380.dp else if (stacked) 340.dp else 300.dp).fillMaxWidth()
                            .glass(ContinuousShape(34.dp), if (LocalTraits.current.isDark) Color(0xE62C2C2E) else Color(0xE6FAFAFC)).then(blocksTouches()).semantics { paneTitle = title }
                            .padding(14.dp),
                    ) {
                        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 18.dp), Arrangement.spacedBy(6.dp)) {
                            Text(title, Modifier.semantics { heading() }, Font.headline)
                            if (message != null) Text(message, font = Font.subheadline, color = Color.secondary)
                            if (fields != null) {
                                // The first field has the cursor from the start, as in an iOS alert: else typing goes to the field behind it.
                                val focus = remember { FocusRequester() }
                                LaunchedEffect(Unit) { focus.requestFocus() }
                                Column(Modifier.padding(top = 8.dp).focusRequester(focus).focusGroup(), Arrangement.spacedBy(8.dp)) { fields() }
                            }
                        }
                        // shortcut: a long title is told by its letters (half the alert holds about two lines of 12), measure the text when other fonts come.
                        val isRow = !stacked && actions.size == 2 && !AdaptiveLayout.isStacked && actions.none { it.title.length > 24 }
                        val buttons: @Composable (Modifier) -> Unit = { m ->
                            // Side by side: Cancel left. Stacked: Cancel last.
                            val sorted = if (isRow) actions.sortedBy { it.role != AlertAction.Role.Cancel } else actions.sortedBy { it.role == AlertAction.Role.Cancel }
                            sorted.forEach { DialogButton(it, m, prominent = !stacked && it.role == AlertAction.Role.Default && (actions.size == 1 || cancel != null && actions.count { a -> a.role == AlertAction.Role.Default } == 1)) { run(it) } }
                        }
                        if (isRow) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons(Modifier.weight(1f)) }
                        else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { buttons(Modifier.fillMaxWidth()) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DialogButton(action: AlertAction, modifier: Modifier, prominent: Boolean, onClick: () -> Unit) {
    val text = when {
        !action.enabled -> Color.tertiary
        prominent -> Color.onInk
        action.role == AlertAction.Role.Destructive -> Color.red
        else -> Color.primary
    }
    Box(
        modifier.heightIn(min = 48.dp).clip(CapsuleShape).background(if (prominent && action.enabled) Color.ink else Color.fill)
            .clickable(enabled = action.enabled, role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        Alignment.Center,
    ) { Text(action.title, font = Font.body.medium(), color = text, align = TextAlign.Center) }
}

// endregion
// region Menus and popovers

/** A glass panel next to [anchor]; used by [Menu], context menus and the pickers. */
@Composable
internal fun AnchoredPanel(
    isPresented: Boolean, anchor: () -> Rect, onDismiss: () -> Unit, width: androidx.compose.ui.unit.Dp? = 250.dp, content: @Composable () -> Unit,
) {
    val shown = remember { Animatable(0f) }
    var composed by remember { mutableStateOf(false) }
    if (isPresented) composed = true
    val reduce = LocalTraits.current.reduceMotion
    LaunchedEffect(isPresented) { shown.animateTo(if (isPresented) 1f else 0f, if (isPresented) spring(.78f, 420f) else spring(1f, 900f)); if (!isPresented) composed = false }
    if (!composed) return
    val haze = LocalHost.current.haze
    Overlay(!isPresented) {
        OnBack { onDismiss() }
        val safe = windowSafeArea()
        val ime = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
        var origin by remember { mutableStateOf(TransformOrigin(.5f, 0f)) }
        Fresh(safe = SafeArea()) {
            CompositionLocalProvider(LocalGlassSource provides haze) {
                val close = l10n("system.close")
                Box(Modifier.fillMaxSize().semantics { contentDescription = close; dismiss { onDismiss(); true } }.pointerInput(Unit) { detectTapGestures { onDismiss() } })
                Layout({
                    Column(
                        Modifier.graphicsLayer {
                            transformOrigin = origin
                            val s = if (reduce) 1f else .4f + .6f * shown.value
                            scaleX = s; scaleY = s; alpha = shown.value.coerceIn(0f, 1f)
                        }.glass(ContinuousShape(30.dp), if (LocalTraits.current.isDark) Color(0xD92C2C2E) else Color(0xD9FAFAFC)).then(blocksTouches()),
                    ) { content() }
                }) { measurables, constraints ->
                    val edge = 12.dp.roundToPx(); val gap = 6.dp.roundToPx()
                    val top = safe.top.roundToPx() + gap; val bottom = constraints.maxHeight - maxOf(safe.bottom, ime).roundToPx() - gap
                    val a = anchor()
                    val below = bottom - a.bottom.roundToInt() - gap; val above = a.top.roundToInt() - top - gap
                    val maxWidth = constraints.maxWidth - 2 * edge
                    val w = width?.let { minOf(it.roundToPx(), maxWidth) }
                    val p = measurables[0].measure(Constraints(w ?: 0, w ?: maxWidth, 0, bottom - top))
                    // Below if it fits, else on the roomier side; a panel that fits on neither side covers the anchor.
                    val y = when {
                        p.height <= below -> a.bottom.roundToInt() + gap
                        p.height <= above -> a.top.roundToInt() - gap - p.height
                        else -> (bottom - p.height).coerceAtLeast(top)
                    }
                    val x = (if (a.center.x > constraints.maxWidth / 2f) a.right.roundToInt() - p.width else a.left.roundToInt()).coerceIn(edge, maxOf(edge, constraints.maxWidth - edge - p.width))
                    val next = TransformOrigin(((a.center.x - x) / p.width.coerceAtLeast(1)).coerceIn(0f, 1f), if (y >= a.bottom) 0f else 1f)
                    layout(constraints.maxWidth, constraints.maxHeight) { if (origin != next) origin = next; p.place(x, y) }
                }
            }
        }
    }
}

class MenuScope internal constructor(internal val close: () -> Unit)

/** `Menu { items } label: { label }`. The label gets the tap; it shows the pressed state by fading. [state]: whether it is open, for a row that opens it for TalkBack. */
@Composable
fun Menu(
    items: @Composable MenuScope.() -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, state: MutableState<Boolean> = remember { mutableStateOf(false) },
    label: @Composable () -> Unit,
) {
    var open by state
    val anchor = remember { arrayOf(Rect.Zero) }
    val fade by animateFloatAsState(if (open) .4f else 1f)
    Box(
        modifier.onGloballyPositioned { anchor[0] = it.boundsInRoot() }.clickable(null, null, enabled, role = Role.DropdownList) { open = true }.alpha(fade),
        Alignment.Center,
    ) { label() }
    AnchoredPanel(open, { anchor[0] }, { open = false }) { MenuItems(MenuScope { open = false }, items) }
}

@Composable
internal fun MenuItems(scope: MenuScope, items: @Composable MenuScope.() -> Unit) =
    Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 10.dp)) { scope.items() }

/** `Button` in a menu. [checked]: null = no check column; otherwise a checkmark before the title. */
@Composable
fun MenuScope.MenuItem(
    title: String, icon: String? = null, enabled: Boolean = true, destructive: Boolean = false, checked: Boolean? = null,
    subtitle: String? = null, keepsOpen: Boolean = false, hint: String? = null, onClick: () -> Unit,
) {
    val color = if (!enabled) Color.tertiary else if (destructive) Color.red else Color.primary
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClickLabel = hint, role = Role.Button) { if (!keepsOpen) close(); onClick() }.heightIn(min = 44.dp)
            .then(if (checked != null) Modifier.semantics { selected = checked } else Modifier).padding(horizontal = 20.dp, vertical = 9.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        if (checked != null) Box(Modifier.size(16.dp, 20.dp), Alignment.Center) { if (checked) Icon("checkmark", font = Font.system(15.dp), color = color) }
        if (icon != null) Box(Modifier.size(24.dp), Alignment.Center) { Icon(icon, font = Font.system(16.5.dp), color = color) }
        Column { Text(title, color = color); if (subtitle != null) Text(subtitle, font = Font.footnote, color = Color.secondary) }
    }
}

/** `Section(header) { … }` in a menu; draws the divider before the group unless it is the first ([first]). */
@Composable
fun MenuScope.MenuSection(header: String? = null, first: Boolean = false, content: @Composable MenuScope.() -> Unit) {
    if (!first) MenuDivider()
    if (header != null) Text(header, Modifier.padding(horizontal = 20.dp, vertical = 6.dp).semantics { heading() }, Font.footnote, Color.secondary)
    content()
}

@Composable
fun MenuDivider() = Box(Modifier.padding(horizontal = 20.dp, vertical = 8.dp).fillMaxWidth().height(1.dp).background(Color.separator))

/** A nested `Menu` or `.menu` picker inside a menu: opens in place. [value]: the current choice under the title. */
@Composable
fun MenuScope.Submenu(title: String, icon: String? = null, value: String? = null, enabled: Boolean = true, items: @Composable MenuScope.() -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { MenuItem(title, icon, enabled, subtitle = value, keepsOpen = true) { open = !open } }
        Icon(if (open) "chevron.down" else "chevron.forward", Modifier.padding(end = 20.dp), Font.system(12.dp), Color.secondary)
    }
    if (open) { items() }
}

/** `.contextMenu { items }`: long press on [content]. [content] calls `openMenu` from its long click (`TapRow(onLongClick = openMenu)`). */
@Composable
fun ContextMenu(items: @Composable MenuScope.() -> Unit, modifier: Modifier = Modifier, content: @Composable (openMenu: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val lifted = LocalRowIsLifted.current
    LaunchedEffect(lifted) { if (lifted) open = false }
    val anchor = remember { arrayOf(Rect.Zero) }
    val haptics = rememberHaptics()
    Box(modifier.onGloballyPositioned { anchor[0] = it.boundsInRoot() }) { content { haptics.impact(); open = true } }
    AnchoredPanel(open, { anchor[0] }, { open = false }) { MenuItems(MenuScope { open = false }, items) }
}

/** `.popover` / `.popoverTip`: free [panel] next to [content]. */
@Composable
fun Popover(isPresented: Boolean, onDismiss: () -> Unit, panel: @Composable () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val anchor = remember { arrayOf(Rect.Zero) }
    Box(modifier.onGloballyPositioned { anchor[0] = it.boundsInRoot() }) { content() }
    AnchoredPanel(isPresented, { anchor[0] }, onDismiss, width = null, content = panel)
}
// endregion

/** Menu items in a panel of your own (a [Popover]), 250dp wide as a menu. */
@Composable
fun MenuPanel(close: () -> Unit, items: @Composable MenuScope.() -> Unit) = Box(Modifier.widthIn(max = 250.dp)) { MenuItems(MenuScope(close), items) }

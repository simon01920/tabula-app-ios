package sk.simondev.tabula.design

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException

/** `LabeledContent(label) { value }`: label left, grey value right; stacked at accessibility sizes. */
@Composable
fun LabeledContent(label: String, value: String, modifier: Modifier = Modifier, icon: String? = null) =
    LabeledContent(label, modifier, icon) { Text(value, color = Color.secondary, align = if (AdaptiveLayout.isStacked) TextAlign.Start else TextAlign.End) }

@Composable
fun LabeledContent(label: String, modifier: Modifier = Modifier, icon: String? = null, content: @Composable () -> Unit) =
    LabeledContent({ if (icon == null) Text(label) else Label(label, icon) }, modifier, content)

@Composable
fun LabeledContent(label: @Composable () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    if (AdaptiveLayout.isStacked) Column(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, Arrangement.spacedBy(2.dp)) { label(); content() }
    else SpreadRow(modifier.semantics(mergeDescendants = true) {}, label, content)
}

/** Label left, control right. The control keeps its width up to 60 % when both are long. */
@Composable
internal fun SpreadRow(modifier: Modifier = Modifier, label: @Composable () -> Unit, control: @Composable () -> Unit) =
    Layout({ Box { label() }; Box { control() } }, modifier) { (l, c), constraints ->
        if (!constraints.hasBoundedWidth) {   // asked for the natural width by an outer row
            val a = l.measure(constraints); val b = c.measure(constraints)
            return@Layout layout(a.width + 8.dp.roundToPx() + b.width, maxOf(a.height, b.height)) { a.place(0, 0); b.place(a.width + 8.dp.roundToPx(), 0) }
        }
        val width = constraints.maxWidth; val gap = 8.dp.roundToPx()
        val wants = l.maxIntrinsicWidth(constraints.maxHeight)
        val room = maxOf(width - wants - gap, (width * .6f).roundToInt())
        val right = c.measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = room))
        val left = l.measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = (width - right.width - gap).coerceAtLeast(0)))
        val height = maxOf(left.height, right.height, constraints.minHeight)
        layout(width, height) { left.place(0, (height - left.height) / 2); right.place(width - right.width, (height - right.height) / 2) }
    }

/** The grey ">" at the end of a row. */
@Composable
fun DisclosureChevron(modifier: Modifier = Modifier, color: Color = Color.tertiary) =
    Icon("chevron.forward", modifier, Font.body, color, scale = .78f)

/** `NavigationLink { destination } label: { label }`. Needs a [NavigationStack] around it. */
@Composable
fun NavigationLink(destination: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = LocalEnabled.current, label: @Composable () -> Unit) {
    val navigator = LocalNavigator.current
    val page = navigator?.rememberPage(destination)
    NavigationRow({ if (page != null) navigator.push(page) }, modifier, enabled, label = label)
}

/** A row with a chevron that runs [onClick] (`Button` styled as a link, `NavigationLink(value:)`). */
@Composable
fun NavigationRow(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = LocalEnabled.current, onLongClick: (() -> Unit)? = null, label: @Composable () -> Unit) =
    TapRow(onClick, modifier, enabled, onLongClick = onLongClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { label() }
            DisclosureChevron(Modifier.padding(start = 12.dp, end = 2.dp))
        }
    }

/** `Button` as a whole row: tinted text, or red with [destructive]. */
@Composable
fun ButtonRow(
    title: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: String? = null, enabled: Boolean = LocalEnabled.current,
    destructive: Boolean = false, centered: Boolean = false, font: TextStyle = LocalFont.current,
) {
    val color = if (!enabled) Color.tertiary else if (destructive) Color.red else Color.ink
    TapRow(onClick, modifier, enabled) {
        Box(contentAlignment = if (centered) Alignment.Center else Alignment.CenterStart) {
            if (icon == null) Text(title, font = font, color = color) else Label(title, icon, font = font, color = color)
        }
    }
}

/** `DisclosureGroup`. Direct child of a [Section]; [content] rows follow while it is open. */
@Composable
fun DisclosureGroup(expanded: Boolean, onExpandedChange: (Boolean) -> Unit, label: @Composable () -> Unit, content: @Composable () -> Unit) {
    val turn by animateFloatAsState(if (expanded) 90f else 0f, spring(stiffness = Spring.StiffnessMediumLow))
    TapRow({ onExpandedChange(!expanded) }, Modifier.semantics { if (expanded) collapse { onExpandedChange(false); true } else expand { onExpandedChange(true); true } }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { label() }
            Icon("chevron.forward", Modifier.padding(start = 12.dp).rotate(turn), Font.body, Color.primary, scale = .74f)
        }
    }
    if (expanded) content()
}

/** The one row whose swipe buttons are open; scrolling, or opening another row, closes it. */
internal var openSwipeRow by mutableStateOf<Any?>(null)

/** One button of [SwipeActions]; also a TalkBack action and usable for a context menu. */
data class SwipeAction(val title: String, val icon: String?, val color: Color, val onClick: () -> Unit)

/**
 * `.swipeActions(edge:allowsFullSwipe:)`. Direct child of a [Section]; the content is the whole row (use [TapRow] or
 * [NavigationRow], or set [padded] for plain content).
 */
@Composable
fun SwipeActions(
    modifier: Modifier = Modifier,
    leading: List<SwipeAction> = emptyList(),
    trailing: List<SwipeAction> = emptyList(),
    leadingFullSwipe: Boolean = true,
    trailingFullSwipe: Boolean = false,
    padded: Boolean = false,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val x = remember { Animatable(0f) }
    var width by remember { mutableIntStateOf(1) }
    val step = with(density) { 74.dp.toPx() }
    val haptics = rememberHaptics()
    val me = remember { Any() }
    fun settle(to: Float) { if (to != 0f) openSwipeRow = me else if (openSwipeRow === me) openSwipeRow = null; scope.launch { x.animateTo(to, spring(dampingRatio = .85f, stiffness = Spring.StiffnessMediumLow)) } }
    val all = leading + trailing
    LaunchedEffect(openSwipeRow) { if (openSwipeRow !== me && x.value != 0f) settle(0f) }
    val drag = rememberDraggableState { delta ->
        val limitLeft = if (trailing.isEmpty()) 0f else -width.toFloat()
        val limitRight = if (leading.isEmpty()) 0f else width.toFloat()
        val before = abs(x.value) > width * .6f
        val next = (x.value + delta).coerceIn(limitLeft, limitRight)
        val full = if (next > 0) leadingFullSwipe else trailingFullSwipe
        val open = step * (if (next > 0) leading.size else trailing.size)
        // Past the buttons the row resists, unless a full swipe is allowed.
        val shown = if (!full && abs(next) > open) (open + (abs(next) - open) * .3f) * (if (next > 0) 1 else -1) else next
        scope.launch { x.snapTo(shown) }
        if (full && before != abs(shown) > width * .6f) haptics.impact()
    }
    Box(
        modifier.listRowInsets().fillMaxWidth().onSizeChanged { width = it.width }
            .semantics { customActions = all.map { a -> CustomAccessibilityAction(a.title) { a.onClick(); true } } }
            .draggable(drag, Orientation.Horizontal, onDragStopped = { velocity ->
                val side = if (x.value > 0) leading else trailing
                val full = if (x.value > 0) leadingFullSwipe else trailingFullSwipe
                val sign = if (x.value > 0) 1 else -1
                when {
                    full && side.isNotEmpty() && abs(x.value) > width * .6f -> { side.first().onClick(); settle(0f) }
                    side.isNotEmpty() && abs(x.value + velocity * .15f) > step * .5f && (x.value + velocity * .15f) * sign > 0 -> settle(sign * step * side.size)
                    else -> settle(0f)
                }
            }),
    ) {
        if (x.value != 0f) Box(Modifier.matchParentSize().background(Surface.page)) {
            val side = if (x.value > 0) leading else trailing
            // The first action is the outermost one, as on iOS.
            Row(
                Modifier.matchParentSize().padding(horizontal = 6.dp).wrapContentWidth(if (x.value > 0) Alignment.Start else Alignment.End),
                Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
            ) {
                (if (x.value > 0) side else side.reversed()).forEach { a ->
                    val stretch = abs(x.value) > width * .6f && a == side.first()
                    Box(
                        Modifier.width(with(density) { if (stretch) (abs(x.value) - step * (side.size - 1)).toDp() - 6.dp else 66.dp }).heightIn(min = 44.dp)
                            .background(a.color, CapsuleShape).clickable(role = Role.Button) { a.onClick(); settle(0f) }.padding(horizontal = 4.dp, vertical = 6.dp),
                        Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            if (a.icon != null) Icon(a.icon, font = Font.system(15.dp), color = Color.White)
                            Text(a.title, font = Font.system(if (a.icon == null) 15.dp else 11.dp).medium(), color = Color.White, align = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 2, minScale = .7f)
                        }
                    }
                }
            }
        }
        Box(
            Modifier.offset { IntOffset(x.value.roundToInt(), 0) }.fillMaxWidth()
                .background(Surface.card, if (x.value != 0f) ContinuousShape(20.dp) else androidx.compose.ui.graphics.RectangleShape)
                .then(if (padded) Modifier.heightIn(min = 52.dp).padding(RowInsets) else Modifier),
        ) {
            content()
            if (openSwipeRow === me) Box(Modifier.matchParentSize().clickable(null, null) { settle(0f) })
        }
    }
}

/** True in a row that is being dragged ([ReorderableRows] with `lifts`). */
val LocalRowIsLifted = compositionLocalOf { false }

/**
 * A long press and then a move, seen before the row's own gestures (`Initial`): they get the long press too (it opens the context menu), and
 * nothing of the move.
 */
private suspend fun PointerInputScope.detectLift(onStart: () -> Unit, onDrag: (Float) -> Unit, onEnd: () -> Unit, onCancel: () -> Unit) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false, PointerEventPass.Initial)
    /** The finger's next position, null when it is up. */
    suspend fun AwaitPointerEventScope.next() = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id && it.pressed }
    val slop = viewConfiguration.touchSlop
    val leftEarly = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
        while (true) { val change = next(); if (change == null || (change.position - down.position).getDistance() > slop) break }
        true
    }
    if (leftEarly != null) return@awaitEachGesture
    var last: Float? = null
    try {
        while (true) {
            val change = next() ?: break
            val y = change.position.y
            if (last == null) { if (abs(y - down.position.y) <= slop) continue; onStart(); last = down.position.y }
            change.consume()
            onDrag(y - last)
            last = y
        }
    } catch (error: CancellationException) {
        if (last != null) onCancel()
        throw error
    }
    if (last != null) onEnd()
}

/**
 * `ForEach(items) { … }.onMove(…).onDelete(…)` in a [Section]. While [editing], rows get a red delete button (if
 * [onDelete]) and a drag handle. [onMove]: the row at `from` ends up at index `to` of the new order.
 *
 * [lifts]: the row can also be pulled out of the list after a long press, as in every iOS list with `onMove`; a [ContextMenu] in it closes
 * then. Such a row brings its own insets and its own TalkBack actions for moving.
 */
@Composable
fun <T> ReorderableRows(
    items: List<T>, key: (T) -> Any, editing: Boolean, onMove: (from: Int, to: Int) -> Unit,
    onDelete: ((Int) -> Unit)? = null, lifts: Boolean = false, row: @Composable (T) -> Unit,
) {
    var dragged by remember { mutableStateOf<Any?>(null) }
    var shift by remember { mutableFloatStateOf(0f) }
    val heights = remember { mutableMapOf<Any, Int>() }
    val current by rememberUpdatedState(items)
    val move by rememberUpdatedState(onMove)
    val haptics = rememberHaptics()
    val up = l10n("system.moveUp"); val down = l10n("system.moveDown"); val remove = l10n("system.delete")
    /** Index the dragged row would land on. */
    fun target(from: Int): Int {
        var to = from; var rest = shift
        while (to < current.lastIndex && rest > (heights[key(current[to + 1])] ?: 0) / 2f) { rest -= heights[key(current[to + 1])] ?: 0; to++ }
        while (to > 0 && -rest > (heights[key(current[to - 1])] ?: 0) / 2f) { rest += heights[key(current[to - 1])] ?: 0; to-- }
        return to
    }
    fun lift(id: Any) { dragged = id; shift = 0f; haptics.impact() }
    fun drop(id: Any) { val f = current.indexOfFirst { key(it) == id }; val t = target(f); dragged = null; shift = 0f; if (f != t) move(f, t) }
    val from = items.indexOfFirst { key(it) == dragged }
    val to = if (from >= 0) target(from) else -1
    items.forEachIndexed { index, item ->
        val id = key(item)
        key(id) {
            val own = heights[dragged] ?: 0
            val aside = if (from < 0 || index == from) 0f else if (index in (from + 1)..to) -own.toFloat() else if (index in to until from) own.toFloat() else 0f
            val slide by animateFloatAsState(aside, if (from < 0) spring(stiffness = Spring.StiffnessHigh) else spring(stiffness = Spring.StiffnessMediumLow))
            Box(
                Modifier.listRowInsets().fillMaxWidth().zIndex(if (id == dragged) 1f else 0f).onSizeChanged { heights[id] = it.height }
                    // Outside the moving layer, so positions do not move with the row.
                    .then(if (lifts) Modifier.pointerInput(id) { detectLift({ lift(id) }, { shift += it }, { drop(id) }) { dragged = null; shift = 0f } } else Modifier)
                    .graphicsLayer { translationY = if (id == dragged) shift else if (from >= 0) slide else 0f }
                    .background(if (id == dragged) Surface.nestedCard else Color.Transparent)
                    .semantics {
                        if (editing && !lifts) customActions = listOfNotNull(
                            if (index > 0) CustomAccessibilityAction(up) { move(index, index - 1); true } else null,
                            if (index < items.lastIndex) CustomAccessibilityAction(down) { move(index, index + 1); true } else null,
                        )
                    },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AnimatedVisibility(editing && onDelete != null) {
                        Icon("minus.circle.fill", Modifier.padding(start = 16.dp).clickable(role = Role.Button) { onDelete?.invoke(index) }.padding(10.dp), color = Color.red, label = remove)
                    }
                    Box(Modifier.weight(1f)) {
                        if (lifts) CompositionLocalProvider(LocalRowIsLifted provides (id == dragged)) { row(item) }
                        else Box(Modifier.heightIn(min = 52.dp).padding(RowInsets), Alignment.CenterStart) { row(item) }
                    }
                    AnimatedVisibility(editing) {
                        Box(
                            Modifier.size(44.dp).pointerInput(id) {
                                detectDragGestures(
                                    onDragStart = { lift(id) },
                                    onDragEnd = { drop(id) },
                                    onDragCancel = { dragged = null; shift = 0f },
                                ) { change, amount -> change.consume(); shift += amount.y }
                            },
                            Alignment.Center,
                        ) { Icon("line.3.horizontal", color = Color.tertiary) }
                    }
                }
            }
        }
    }
}

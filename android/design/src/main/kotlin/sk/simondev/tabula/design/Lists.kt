package sk.simondev.tabula.design

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Set by [NavigationPage] for the scrolling content in it. */
internal class PageScroll(val largeTitle: (@Composable () -> Unit)?) {
    /** How far the content is scrolled, in px. */
    val offset = mutableIntStateOf(0)
}
internal val LocalPageScroll = compositionLocalOf<PageScroll?> { null }

/** Space that bars, the camera cutout and [ReadableWidth] keep free at the edges; scrolling content pads itself with it. */
data class SafeArea(val top: Dp = 0.dp, val bottom: Dp = 0.dp, val start: Dp = 0.dp, val end: Dp = 0.dp)
val LocalSafeArea = compositionLocalOf { SafeArea() }

/** Trims the space above the first section under a title, as iOS does. */
private fun Modifier.trimsFirstSection(largeTitle: Boolean) = layout { measurable, constraints ->
    val p = measurable.measure(constraints)
    val header = p[FirstSectionTrim]
    // Unspecified: not a section (e.g. free content), nothing to trim.
    val trim = if (header == AlignmentLine.Unspecified) 0 else if (header > 0) header else if (largeTitle) 35.dp.roundToPx() else 0
    layout(p.width, (p.height - trim).coerceAtLeast(0)) { p.place(0, -trim) }
}

/** Tapping the selected tab again scrolls its visible root page up. */
@Composable
private fun ScrollsToTop(scroll: suspend () -> Unit) {
    val taps = LocalTabReselect.current
    val active = LocalIsActive.current
    val seen = remember { intArrayOf(taps) }
    LaunchedEffect(taps) { if (seen[0] != taps) { seen[0] = taps; if (active) scroll() } }
}

/** SwiftUI `ScrollView` as the content of a page: free content, the large title scrolls with it. */
@Composable
fun ScrollView(
    modifier: Modifier = Modifier,
    state: ScrollState = rememberScrollState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    spacing: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    val page = LocalPageScroll.current
    val safe = listArea()
    ScrollsToTop { state.animateScrollTo(0) }
    if (page != null) LaunchedEffect(page, state) { snapshotFlow { state.value }.collect { page.offset.intValue = it; openSwipeRow = null } }
    Column(modifier.fillMaxSize().verticalScroll(state).padding(safe.start, safe.top, safe.end, safe.bottom)) {
        page?.largeTitle?.invoke()
        Column(Modifier.fillMaxWidth().padding(contentPadding), Arrangement.spacedBy(spacing)) { content() }
    }
}

/** SwiftUI `Form` (and short `List`s): a scrolling column of [Section]s, all composed at once. */
@Composable
fun Form(modifier: Modifier = Modifier, state: ScrollState = rememberScrollState(), content: @Composable () -> Unit) {
    val largeTitle = LocalPageScroll.current?.largeTitle != null
    ScrollView(modifier, state) {
        FirstTrimColumn(largeTitle, content)
        Spacer(Modifier.height(24.dp))
    }
}

/** A column that trims its first non-empty child. */
@Composable
private fun FirstTrimColumn(largeTitle: Boolean, content: @Composable () -> Unit) =
    Layout(content, Modifier.fillMaxWidth()) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minHeight = 0)) }
        val first = placeables.firstOrNull { it.height > 0 }
        val header = first?.get(FirstSectionTrim) ?: AlignmentLine.Unspecified
        val trim = if (header == AlignmentLine.Unspecified) 0 else if (header > 0) header else if (largeTitle) 35.dp.roundToPx() else 0
        layout(constraints.maxWidth, (placeables.sumOf { it.height } - trim).coerceAtLeast(0)) {
            var y = -trim
            placeables.forEach { it.place(0, y); y += it.height }
        }
    }

/** SwiftUI `List` (`.insetGrouped`) for content that can be long. [ListScope.section] composes a section as one piece;
 *  [ListScope.rows] composes the rows of one section lazily. */
@Composable
fun GroupedList(modifier: Modifier = Modifier, state: LazyListState = rememberLazyListState(), content: ListScope.() -> Unit) {
    val page = LocalPageScroll.current
    val safe = listArea()
    ScrollsToTop { state.animateScrollToItem(0) }
    if (page != null) LaunchedEffect(page, state) {
        snapshotFlow { if (state.firstVisibleItemIndex == 0) state.firstVisibleItemScrollOffset else 100_000 }.collect { page.offset.intValue = it; openSwipeRow = null }
    }
    LazyColumn(modifier.fillMaxSize(), state, PaddingValues(safe.start, safe.top, safe.end, safe.bottom + 24.dp)) {
        item(key = "page.title") { Box { page?.largeTitle?.invoke() } }
        ListScope(this, page?.largeTitle != null).content()
    }
}

/** Keys go to the lazy list as text: Compose saves them in a `Bundle`, and an `EntityID` there crashes the app when the row leaves the screen. */
class ListScope internal constructor(private val lazy: LazyListScope, private val largeTitle: Boolean) {
    private var count = 0
    private fun trim(): Modifier = if (count++ == 0) Modifier.trimsFirstSection(largeTitle) else Modifier

    /** One [Section]: [content] is composable, every child is a row. */
    fun section(
        header: String? = null, footer: String? = null, key: Any? = null,
        headerContent: (@Composable () -> Unit)? = header?.let { { Text(it) } },
        footerContent: (@Composable () -> Unit)? = footer?.let { { Text(it) } },
        background: Color = Color.Unspecified,
        content: @Composable () -> Unit,
    ) {
        val trim = trim()
        lazy.item(key?.toString()) { Section(modifier = trim, headerContent = headerContent, footerContent = footerContent, background = background, content = content) }
    }

    /** One section whose rows are composed only when visible (`ForEach` over a long list). */
    fun <T> rows(
        items: List<T>, key: (T) -> Any, header: String? = null, footer: String? = null,
        headerContent: (@Composable () -> Unit)? = header?.let { { Text(it) } },
        footerContent: (@Composable () -> Unit)? = footer?.let { { Text(it) } },
        row: @Composable LazyItemScope.(T) -> Unit,
    ) {
        if (items.isEmpty()) return
        val trim = trim()
        lazy.item("header." + key(items.first())) {
            Box(trim) { Section(headerContent = headerContent) {}; }
        }
        lazy.items(items.size, { key(items[it]).toString() }) { i ->
            Box(Modifier.animateItem()) { CardRows(first = i == 0, last = i == items.lastIndex) { row(items[i]) } }
        }
        if (footerContent != null) lazy.item("footer." + key(items.first())) {
            // The next section starts closer after a footer, see Section.
            Box(Modifier.layout { m, c -> val p = m.measure(c); layout(p.width, p.height - 2.8.dp.roundToPx()) { p.place(0, 7.7.dp.roundToPx()) } }) { SectionFooter(footerContent) }
        }
    }

    /** Content outside any card (a banner, a full-width button). */
    fun item(key: Any? = null, content: @Composable () -> Unit) { count++; lazy.item(key?.toString()) { content() } }
}

/** `.disabled(_:)` on a container. */
@Composable
fun Disabled(disabled: Boolean, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalEnabled provides (LocalEnabled.current && !disabled), content = content)

/** `LazyVGrid(columns: [GridItem(.adaptive(minimum:))])` for a few items: as many equal columns as fit. */
@Composable
fun AdaptiveGrid(minimum: Dp, modifier: Modifier = Modifier, spacing: Dp = 8.dp, content: @Composable () -> Unit) =
    Layout(content, modifier.fillMaxWidth()) { measurables, constraints ->
        val gap = spacing.roundToPx()
        val columns = ((constraints.maxWidth + gap) / (minimum.roundToPx() + gap)).coerceAtLeast(1)
        val width = (constraints.maxWidth - gap * (columns - 1)) / columns
        val rows = measurables.map { it.measure(Constraints(width, width)) }.chunked(columns)
        val heights = rows.map { row -> row.maxOf { it.height } }
        layout(constraints.maxWidth, heights.sum() + gap * (rows.size - 1).coerceAtLeast(0)) {
            var y = 0
            rows.forEachIndexed { r, row -> row.forEachIndexed { c, p -> p.place(c * (width + gap), y) }; y += heights[r] + gap }
        }
    }

/** `Divider()`. */
@Composable
fun Divider(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(1.dp).background(Color.separator))

/** `.refreshable { }` around a [Form] or [GroupedList]: pull down past the top. */
@Composable
fun Refreshable(onRefresh: suspend () -> Unit, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val pull = remember { Animatable(0f) }
    var running by remember { mutableStateOf(false) }
    val refresh by rememberUpdatedState(onRefresh)
    val trigger = with(LocalDensity.current) { 90.dp.toPx() }
    fun start() {
        if (running) return
        running = true; haptics.impact()
        scope.launch { try { pull.animateTo(trigger * .6f); refresh() } finally { running = false; pull.animateTo(0f) } }
    }
    val nested = remember(trigger) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (running || available.y >= 0 || pull.value <= 0f) return Offset.Zero
                val used = maxOf(available.y, -pull.value)
                scope.launch { pull.snapTo(pull.value + used) }
                return Offset(0f, used)
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (running || available.y <= 0 || source != NestedScrollSource.UserInput) return Offset.Zero
                scope.launch { pull.snapTo((pull.value + available.y * .5f).coerceAtMost(trigger * 1.4f)) }
                return available
            }
            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!running) { if (pull.value >= trigger) start() else if (pull.value > 0f) pull.animateTo(0f) }
                return Velocity.Zero
            }
        }
    }
    val label = l10n("system.refresh")
    Box(Modifier.fillMaxSize().nestedScroll(nested).semantics { customActions = listOf(CustomAccessibilityAction(label) { start(); true }) }) {
        Box(Modifier.fillMaxSize().graphicsLayer { translationY = pull.value }) { content() }
        if (pull.value > 0f) Box(
            Modifier.align(Alignment.TopCenter).padding(top = LocalSafeArea.current.top)
                .graphicsLayer { translationY = pull.value - 40.dp.toPx(); alpha = (pull.value / trigger * 1.7f).coerceAtMost(1f) },
        ) { ProgressView() }
    }
}

/** Extra free space beside the rows of the lists inside; toolbars ignore it. */
internal val LocalReadableInset = compositionLocalOf { 0.dp }

/** `readableWidth()`: rows in one centred column of at most 672 dp on wide screens; the page still scrolls over its full width. */
@Composable
fun ReadableWidth(content: @Composable () -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val phone = maxWidth < 600.dp || maxHeight < 480.dp
    val inset = if (phone || AdaptiveLayout.isStacked) 0.dp else ((maxWidth - 672.dp) / 2).coerceAtLeast(0.dp)
    CompositionLocalProvider(LocalReadableInset provides inset, content = content)
}

@Composable
private fun listArea(): SafeArea = LocalSafeArea.current.let { val w = LocalReadableInset.current; it.copy(start = maxOf(it.start, w), end = maxOf(it.end, w)) }

/** `NavigationSplitView` / `.inspector` once the screen decided to split: two pages side by side, [side] has a fixed width. */
@Composable
fun SplitView(side: @Composable () -> Unit, main: @Composable () -> Unit, sideWidth: Dp = 360.dp, sideAtEnd: Boolean = false) = Row(Modifier.fillMaxSize()) {
    val panel: @Composable () -> Unit = { Box(Modifier.width(sideWidth).fillMaxHeight()) { side() } }
    val line: @Composable () -> Unit = { Box(Modifier.width(1.dp).fillMaxHeight().background(Color.separator)) }
    if (!sideAtEnd) { panel(); line() }
    Box(Modifier.weight(1f).fillMaxHeight()) { main() }
    if (sideAtEnd) { line(); panel() }
}

/** `ContentUnavailableView`. Centred in the free space; [actions] are the buttons under the text. */
@Composable
fun ContentUnavailableView(
    title: String, icon: String, modifier: Modifier = Modifier, description: String? = null,
    actions: (@Composable () -> Unit)? = null,
) {
    val safe = listArea()
    Column(
        modifier.fillMaxSize().padding(safe.start, safe.top, safe.end, safe.bottom).verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 16.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Icon(icon, font = Font.largeTitle, scale = 1.4f, color = Color.secondary)
        Spacer(Modifier.height(16.dp))
        Text(title, font = Font.title2.bold(), align = TextAlign.Center)
        if (description != null) Text(description, Modifier.padding(top = 6.dp), Font.subheadline, Color.secondary, TextAlign.Center)
        if (actions != null) Column(Modifier.padding(top = 20.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) { actions() }
    }
}

internal fun Modifier.longClickable(source: MutableInteractionSource, enabled: Boolean, role: Role?, onClick: () -> Unit, onLongClick: () -> Unit) =
    combinedClickable(source, PressHighlight, enabled, role = role, onLongClick = onLongClick, onClick = onClick)

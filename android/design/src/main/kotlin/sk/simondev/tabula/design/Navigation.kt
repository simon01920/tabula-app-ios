package sk.simondev.tabula.design

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.CompositionLocalContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.DisposableEffect

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** False for pages, tabs and layers that stay composed behind the visible one; [OnBack] listens only while it is true. */
val LocalIsActive = compositionLocalOf { true }

/** Android back for the visible screen only. Use this instead of `BackHandler`. */
@Composable
fun OnBack(enabled: Boolean = true, onBack: () -> Unit) = BackHandler(enabled && LocalIsActive.current, onBack)

/** Keeps [content] composed (its state survives) but takes it out of layout, drawing and TalkBack while hidden. */
internal fun Modifier.present(visible: Boolean) = if (visible) this else layout { m, c -> val p = m.measure(c); layout(p.width, p.height) {} }

// region Stack

class NavigationEntry internal constructor(content: @Composable () -> Unit) {
    internal var content by mutableStateOf(content)
    internal var locals: CompositionLocalContext? = null
    internal val shown = Animatable(0f)
}

/** The path of a [NavigationStack]. */
class Navigator internal constructor(private val scope: CoroutineScope, internal val isAnimated: Boolean) {
    private val animated get() = isAnimated
    internal val pages = mutableStateListOf<NavigationEntry>()
    /** The top page hides its back button: the edge drag and the back gesture stay off too. */
    internal var isBackBlocked by mutableStateOf(false)
    val depth: Int get() = pages.size

    fun push(content: @Composable () -> Unit) = push(NavigationEntry(content))

    internal fun push(entry: NavigationEntry, animated: Boolean = this.animated) {
        if (entry in pages) return
        pages += entry
        scope.launch { if (animated) entry.shown.animateTo(1f, pageSpring) else entry.shown.snapTo(1f) }
    }

    fun pop() { pages.lastOrNull()?.let(::pop) }

    internal fun pop(entry: NavigationEntry) {
        scope.launch {
            if (animated) entry.shown.animateTo(0f, pageSpring) else entry.shown.snapTo(0f)
            pages -= entry
        }
    }

    fun popToRoot() {
        while (pages.size > 1) pages.removeAt(pages.lastIndex - 1)
        pop()
    }

    /** An entry whose content follows the calling composition, as a SwiftUI destination does. */
    @Composable
    internal fun rememberPage(content: @Composable () -> Unit): NavigationEntry {
        val entry = remember { NavigationEntry(content) }
        val locals = currentCompositionLocalContext
        SideEffect { entry.content = content; entry.locals = locals }
        return entry
    }
}

private val pageSpring = spring<Float>(dampingRatio = 1f, stiffness = 260f, visibilityThreshold = .0005f)
internal val LocalNavigator = compositionLocalOf<Navigator?> { null }
internal val LocalPageDepth = compositionLocalOf { 0 }

@Composable
fun rememberNavigator(): Navigator {
    val scope = rememberCoroutineScope()
    val animated = !LocalTraits.current.reduceMotion
    return remember(animated) { Navigator(scope, animated) }
}

/**
 * `NavigationStack(path:)`: the pushed pages follow [path]; going back reports the shorter path. The pages of the first
 * [path] are there at once, later ones slide in.
 */
@Composable
fun <T : Any> NavigationStack(path: List<T>, onPathChange: (List<T>) -> Unit, destination: @Composable (T) -> Unit, root: @Composable () -> Unit) {
    val navigator = rememberNavigator()
    val entries = remember { mutableListOf<NavigationEntry>() }
    val show by rememberUpdatedState(destination)
    val current by rememberUpdatedState(path)
    val change by rememberUpdatedState(onPathChange)
    val first = remember { booleanArrayOf(true) }
    LaunchedEffect(path) {
        while (entries.size > path.size) entries.removeAt(entries.lastIndex).let { if (it in navigator.pages) navigator.pop(it) }
        for (index in entries.size until path.size) {
            val item = path[index]
            NavigationEntry { show(item) }.also { entries += it; navigator.push(it, animated = !first[0] && navigator.isAnimated) }
        }
        first[0] = false
    }
    LaunchedEffect(navigator) {
        snapshotFlow { navigator.pages.toList() }.collect { pages ->
            val kept = entries.count { it in pages }
            if (kept < entries.size) { while (entries.size > kept) entries.removeAt(entries.lastIndex); change(current.take(kept)) }
        }
    }
    NavigationStack(navigator, root)
}

/** SwiftUI `NavigationStack`: push and pop slide sideways, back by the arrow, the left edge or Android's back gesture. */
@Composable
fun NavigationStack(navigator: Navigator = rememberNavigator(), root: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val active = LocalIsActive.current
    val pages = navigator.pages
    val safe = LocalSafeArea.current
    var width by remember { mutableIntStateOf(1) }
    val dim = if (LocalTraits.current.isDark) .4f else .1f
    // Tapping the selected tab again goes back to its root.
    val taps = LocalTabReselect.current
    val seen = remember { intArrayOf(taps) }
    LaunchedEffect(taps) { if (seen[0] != taps) { seen[0] = taps; if (active && !navigator.isBackBlocked) navigator.popToRoot() } }

    PredictiveBackHandler(active && pages.isNotEmpty() && !navigator.isBackBlocked) { events ->
        val top = pages.lastOrNull() ?: return@PredictiveBackHandler
        try {
            events.collect { top.shown.snapTo(1f - it.progress * .9f) }
            navigator.pop(top)
        } catch (e: CancellationException) {
            scope.launch { top.shown.animateTo(1f, pageSpring) }
            throw e
        }
    }
    CompositionLocalProvider(LocalNavigator provides navigator) {
        Box(Modifier.fillMaxSize().onSizeChanged { width = it.width }) {
            for (index in -1..pages.lastIndex) key(if (index < 0) "root" else pages[index]) {
                val entry = pages.getOrNull(index)
                val above = pages.getOrNull(index + 1)
                val visible by remember(above) { derivedStateOf { above == null || above.shown.value < 1f } }
                Box(
                    Modifier.fillMaxSize().present(visible)
                        .graphicsLayer {
                            translationX = (1f - (entry?.shown?.value ?: 1f)) * size.width - (above?.shown?.value ?: 0f) * size.width * .3f
                        }
                        .drawWithContent { drawContent(); val a = above?.shown?.value ?: 0f; if (a > 0) drawRect(Color.Black.copy(alpha = dim * a)) },
                ) {
                    val page: @Composable () -> Unit = {
                        CompositionLocalProvider(LocalIsActive provides (active && above == null), LocalPageDepth provides index + 1, LocalNavigator provides navigator) {
                            // Not what the pushing row had around it.
                            if (entry == null) root() else CompositionLocalProvider(LocalDismiss provides { navigator.pop(entry) }) { Fresh(LocalTraits.current.isElevated, safe, entry.content) }
                        }
                    }
                    entry?.locals?.let { CompositionLocalProvider(it, page) } ?: page()
                }
            }
            // The left edge drags the page away (devices with a navigation bar; with gestures Android sends back events).
            val top = pages.lastOrNull()
            if (top != null && !navigator.isBackBlocked) Box(
                Modifier.fillMaxHeight().width(20.dp).draggable(
                    rememberDraggableState { d -> scope.launch { top.shown.snapTo((top.shown.value - d / width).coerceIn(0f, 1f)) } }, Orientation.Horizontal,
                    onDragStopped = { v -> if (v > 800 || top.shown.value < .5f) navigator.pop(top) else scope.launch { top.shown.animateTo(1f, pageSpring) } },
                ),
            )
        }
    }
}

/** `.navigationDestination(isPresented:)` / `(item:)`: pushes [content] while [item] is not null. */
@Composable
fun <T : Any> NavigationDestination(item: T?, onDismiss: () -> Unit, content: @Composable (T) -> Unit) {
    val navigator = LocalNavigator.current ?: return
    var last by remember { mutableStateOf(item) }
    if (item != null) last = item
    val entry = navigator.rememberPage { last?.let { content(it) } }
    LaunchedEffect(item != null) {
        if (item != null) navigator.push(entry) else if (entry in navigator.pages) navigator.pop(entry)
    }
    // The user went back: tell the owner of the state.
    val pushed = entry in navigator.pages
    val was = remember { booleanArrayOf(false) }
    LaunchedEffect(pushed) { if (was[0] && !pushed) onDismiss(); was[0] = pushed }
}

// endregion
// region Page

enum class TitleMode { Large, Inline }

/**
 * The view with `.navigationTitle`, `.toolbar` and `.navigationBarTitleDisplayMode`. [content] is a [Form],
 * [GroupedList], [ScrollView] or free content that respects [LocalSafeArea].
 * [subtitle] = `.navigationSubtitle`. [titleContent] replaces the inline title. [leadingTitle]: title at the left edge.
 * [bottomBar] = `.safeAreaInset(edge: .bottom)`. A back button appears on pushed pages unless [hidesBack].
 */
@Composable
fun NavigationPage(
    title: String,
    mode: TitleMode = TitleMode.Inline,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    titleContent: (@Composable () -> Unit)? = null,
    leadingTitle: Boolean = false,
    titleMenu: (@Composable MenuScope.() -> Unit)? = null,
    background: Color = Surface.page,
    bottomBar: (@Composable () -> Unit)? = null,
    hidesBack: Boolean = false,
    content: @Composable () -> Unit,
) {
    val haze = rememberHazeState()
    val density = LocalDensity.current
    // The keyboard lifts the page's content and bottom bar; the tab bar stays under it.
    val keyboard = WindowInsets.ime.getBottom(density) > 0
    val outer = LocalSafeArea.current.let { if (keyboard) it.copy(bottom = 0.dp) else it }
    val navigator = LocalNavigator.current
    var bottomHeight by remember { mutableIntStateOf(0) }
    val largeTitle: (@Composable () -> Unit)? = if (mode == TitleMode.Large) { { LargeTitle(title, subtitle) } } else null
    val scroll = remember(title, subtitle, mode) { PageScroll(largeTitle) }
    val barHeight = 54.dp
    val hasBack = LocalPageDepth.current > 0 && !hidesBack && navigator != null
    if (hidesBack && LocalIsActive.current && LocalPageDepth.current > 0 && navigator != null) DisposableEffect(navigator) { navigator.isBackBlocked = true; onDispose { navigator.isBackBlocked = false } }
    val safe = SafeArea(outer.top + barHeight, if (bottomBar == null) outer.bottom else with(density) { bottomHeight.toDp() }, outer.start, outer.end)

    Box(Modifier.fillMaxSize().background(background).imePadding()) {
        Box(Modifier.fillMaxSize().hazeSource(haze).background(background)) {
            CompositionLocalProvider(LocalSafeArea provides safe, LocalPageScroll provides scroll, content = content)
        }
        CompositionLocalProvider(LocalGlassSource provides haze) {
            val threshold = with(density) { if (mode == TitleMode.Large) 40.dp.roundToPx() else 4.dp.roundToPx() }
            val collapsed by remember(scroll, threshold) { derivedStateOf { scroll.offset.intValue > threshold } }
            val bar by animateFloatAsState(if (collapsed) 1f else 0f, spring(stiffness = 700f))
            if (bar > 0f) Box(Modifier.fillMaxWidth().height(safe.top).alpha(bar).barMaterial(background)) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(1.dp).background(Color.separator))
            }
            CompositionLocalProvider(LocalGlassOnBar provides collapsed) { ToolbarLayout(
                Modifier.padding(start = outer.start, top = outer.top, end = outer.end).height(44.dp).fillMaxWidth(), leadingTitle,
                leading = {
                    if (hasBack) ToolbarButton("chevron.backward", l10n("system.back"), { navigator!!.pop() }, color = Color.primary)
                    leading?.invoke()
                },
                title = {
                    val alpha = if (mode == TitleMode.Large) bar else 1f
                    if (alpha > 0f) Box(Modifier.alpha(alpha)) {
                        titleContent?.invoke() ?: InlineTitle(title, if (mode == TitleMode.Large) null else subtitle, leadingTitle, titleMenu)
                    }
                },
                trailing = { trailing?.invoke() },
            ) }
            if (bottomBar != null) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { bottomHeight = it.height }) {
                Column(Modifier.fillMaxWidth().barMaterial(Color.bar).padding(start = outer.start, end = outer.end)) { CompositionLocalProvider(LocalOnBottomBar provides true, content = bottomBar); Box(Modifier.height(outer.bottom)) }
            }
        }
    }
}

@Composable
private fun LargeTitle(title: String, subtitle: String?) = Column(
    Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = if (subtitle == null) 2.6.dp else 5.dp, bottom = if (subtitle == null) 9.dp else 10.dp),
) {
    Text(title, Modifier.semantics { heading() }, Font.largeTitle.bold())
    if (subtitle != null) Text(subtitle, font = Font.caption, color = Color.secondary)
}

/** The bar's text grows with the text size setting only a little, as on iOS (17 to 21 pt). */
@Composable @ReadOnlyComposable
private fun barFont(size: Dp) = Font.system(size * LocalTraits.current.typeSize.scale.coerceIn(1f, 1.22f))

@Composable
private fun InlineTitle(title: String, subtitle: String?, leading: Boolean, menu: (@Composable MenuScope.() -> Unit)?) {
    val body: @Composable () -> Unit = {
        Column(horizontalAlignment = if (leading) Alignment.Start else Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f, fill = false).semantics { heading() }, barFont(if (leading && subtitle != null) 15.dp else 17.dp).semibold(), maxLines = 1)
                if (menu != null) Icon("chevron.down", Modifier.padding(start = 5.dp), Font.system(11.dp), Color.secondary)
            }
            if (subtitle != null) Text(subtitle, font = Font.system(12.dp), color = Color.secondary, maxLines = 1)
        }
    }
    if (menu == null) body() else Menu(menu) { body() }
}

@Composable
private fun ToolbarLayout(modifier: Modifier, leadingTitle: Boolean, leading: @Composable () -> Unit, title: @Composable () -> Unit, trailing: @Composable () -> Unit) = Layout(
    {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { leading() }
        Box { title() }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { trailing() }
    },
    modifier,
) { (l, t, r), constraints ->
    val edge = 20.dp.roundToPx(); val gap = 12.dp.roundToPx()
    val width = constraints.maxWidth
    val free = constraints.copy(minWidth = 0, minHeight = 0)
    val right = r.measure(free)
    val left = l.measure(free)
    val from = if (left.width > 0) edge + left.width + gap else edge
    val until = if (right.width > 0) width - edge - right.width - gap else width - edge
    val middle = t.measure(free.copy(maxWidth = (until - from).coerceAtLeast(0)))
    layout(width, constraints.maxHeight) {
        fun y(h: Int) = (constraints.maxHeight - h) / 2
        left.place(edge, y(left.height)); right.place(width - edge - right.width, y(right.height))
        middle.place(if (leadingTitle) from else ((width - middle.width) / 2).coerceIn(from, maxOf(from, until - middle.width)), y(middle.height))
    }
}

/** A glass capsule around several toolbar items (`ToolbarItemGroup`); items inside use [ToolbarItem]. */
@Composable
fun ToolbarGroup(modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    Row(modifier.height(44.dp).glass(), Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) { content() }

/** One item inside a [ToolbarGroup]: an icon (with [label] for TalkBack) or, without [icon], the text itself. */
@Composable
fun ToolbarItem(icon: String?, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = LocalEnabled.current, bold: Boolean = false, color: Color = Color.ink, spoken: String = label) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Box(
        modifier.height(44.dp).widthIn(min = 43.dp)
            .clickable(source, null, enabled, role = Role.Button, onClick = onClick)
            .then(if (icon != null || spoken != label) Modifier.semantics { contentDescription = spoken } else Modifier)
            .alpha(if (pressed) .4f else 1f).padding(horizontal = if (icon != null) 0.dp else 12.dp),
        Alignment.Center,
    ) { ToolbarLabel(icon, label, enabled, bold, color) }
}

@Composable
private fun ToolbarLabel(icon: String?, label: String, enabled: Boolean, bold: Boolean, color: Color) {
    val tint = if (enabled) color else Color.secondary.copy(alpha = .42f)
    if (icon != null) Icon(icon, font = barFont(17.dp), color = tint)
    else Text(label, font = barFont(17.dp).let { if (bold) it.semibold() else it.medium() }, color = tint, maxLines = 1)
}

/** [spoken]: another TalkBack text. A toolbar button on its own glass: `ToolbarButton("plus", l10n("a11y"), …)` or `ToolbarButton(null, "Save", …, bold = true)`. */
@Composable
fun ToolbarButton(icon: String?, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = LocalEnabled.current, bold: Boolean = false, color: Color = Color.ink, spoken: String = label) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && !LocalTraits.current.reduceMotion) 1.08f else 1f, spring(.6f, 600f))
    Box(
        modifier.graphicsLayer { scaleX = scale; scaleY = scale }.then(if (icon != null) Modifier.size(44.dp) else Modifier.height(44.dp).widthIn(min = 44.dp)).glass()
            .clickable(source, null, enabled, role = Role.Button, onClick = onClick)
            .then(if (icon != null || spoken != label) Modifier.semantics { contentDescription = spoken } else Modifier)
            .padding(horizontal = if (icon != null) 0.dp else 16.dp),
        Alignment.Center,
    ) { ToolbarLabel(icon, label, enabled, bold, color) }
}

/** A `Menu` as a toolbar button on its own glass. */
@Composable
fun ToolbarMenu(icon: String, label: String, enabled: Boolean = true, items: @Composable MenuScope.() -> Unit) =
    Menu(items, Modifier.size(44.dp).glass().semantics { contentDescription = label }, enabled) { ToolbarLabel(icon, label, enabled, false, Color.ink) }

/** `SheetCloseButton`: the system × of a sheet. */
@Composable
fun SheetCloseButton(onClick: () -> Unit) = ToolbarButton("xmark", l10n("system.close"), onClick)

// endregion
// region Tabs

/** Counts taps on the already selected tab. */
internal val LocalTabReselect = compositionLocalOf { 0 }
private val LocalTabBarHidden = compositionLocalOf<MutableState<Boolean>?> { null }

/** `.toolbar(.hidden, for: .tabBar)` while [hidden]. */
@Composable
fun HidesTabBar(hidden: Boolean) {
    val state = LocalTabBarHidden.current ?: return
    if (hidden) DisposableEffect(state) { state.value = true; onDispose { state.value = false } }
}

class TabItem(val title: String, val icon: String, val content: @Composable () -> Unit)

/**
 * `TabView` with `.tabViewStyle(.sidebarAdaptable)`: a floating glass bar; on wide screens (see ADAPTIVE_LAYOUT.md) a
 * bar at the top that opens as a sidebar. Visited tabs keep their state.
 */
@Composable
fun TabView(tabs: List<TabItem>, selection: Int, onSelect: (Int) -> Unit) {
    val visited = remember { mutableStateListOf<Int>() }
    if (selection !in visited) visited += selection
    val reselected = remember { mutableStateMapOf<Int, Int>() }
    val barHidden = remember { mutableStateOf(false) }
    val select: (Int) -> Unit = { if (it == selection) reselected[it] = (reselected[it] ?: 0) + 1 else onSelect(it) }
    val haze = rememberHazeState()
    val active = LocalIsActive.current
    val safe = LocalSafeArea.current
    val nav = WindowInsets.systemBars.asPaddingValues().calculateBottomPadding()
    // iOS puts the bar 21pt above the edge, over the home indicator; a three-button bar needs its own room.
    val margin = if (nav > 30.dp) nav + 8.dp else 21.dp
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().background(Surface.page)) {
        val wide = maxWidth >= 600.dp && maxHeight >= 480.dp
        var sidebar by remember { mutableStateOf(false) }
        val side by animateFloatAsState(if (wide && sidebar) 1f else 0f, spring(1f, 300f))
        val inner = if (wide) safe.copy(top = safe.top + 54.dp * (1f - side)) else if (barHidden.value) safe else safe.copy(bottom = margin + 62.dp + 8.dp)
        Box(Modifier.fillMaxSize().padding(start = 320.dp * side).hazeSource(haze)) {
            for (i in visited.sorted()) key(i) {
                Box(Modifier.fillMaxSize().present(i == selection)) {
                    CompositionLocalProvider(LocalSafeArea provides inner, LocalIsActive provides (active && i == selection), LocalTabReselect provides (reselected[i] ?: 0), LocalTabBarHidden provides barHidden) { tabs[i].content() }
                }
            }
        }
        CompositionLocalProvider(LocalGlassSource provides haze) {
            if (barHidden.value) Unit
            else if (!wide) TabBar(tabs, selection, select, Modifier.align(Alignment.BottomCenter).padding(start = 20.dp, end = 20.dp, bottom = margin))
            else {
                if (side > 0f) Sidebar(tabs, selection, select, Modifier.graphicsLayer { translationX = -(1f - side) * size.width }.padding(start = 10.dp, top = safe.top + 8.dp, bottom = 10.dp).width(300.dp).fillMaxHeight())
                if (side < 1f) Row(
                    Modifier.align(Alignment.TopCenter).padding(top = safe.top + 4.dp).alpha(1f - side).height(44.dp).glass().padding(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEachIndexed { i, tab ->
                        Box(
                            Modifier.fillMaxHeight().background(if (i == selection) selectedTabFill() else Color.Transparent, CapsuleShape).tab(tab.title, i == selection) { select(i) }.padding(horizontal = 16.dp),
                            Alignment.Center,
                        ) { Text(tab.title, font = Font.system(15.dp).medium(), color = if (i == selection) Color.ink else Color.primary, maxLines = 1) }
                    }
                }
                Box(Modifier.padding(start = 20.dp, top = safe.top + 4.dp)) { ToolbarButton("sidebar.left", l10n("system.sidebar"), { sidebar = !sidebar }) }
            }
        }
    }
}

@Composable
private fun selectedTabFill() = if (LocalTraits.current.isDark) Color.Black.copy(alpha = .4f) else Color.Black.copy(alpha = .075f)

private fun Modifier.tab(title: String, selected: Boolean, onClick: () -> Unit) = this then
    Modifier.semantics { this.selected = selected }.clickable(null, null, role = Role.Tab, onClickLabel = title, onClick = onClick)

@Composable
private fun TabBar(tabs: List<TabItem>, selection: Int, onSelect: (Int) -> Unit, modifier: Modifier) {
    val position by animateFloatAsState(selection.toFloat(), spring(.8f, 500f))
    val pill = 84.dp
    Layout(
        {
            Box(Modifier.background(selectedTabFill(), CapsuleShape))
            tabs.forEachIndexed { i, tab ->
                val color = if (i == selection) Color.ink else Color.primary.copy(alpha = .94f)
                Column(Modifier.tab(tab.title, i == selection) { onSelect(i) }, Arrangement.Top, Alignment.CenterHorizontally) {
                    Box(Modifier.padding(top = 7.dp).height(26.dp), Alignment.Center) { Icon(tab.icon, font = Font.system(18.6.dp), color = color) }
                    Text(tab.title, Modifier.padding(top = 2.5.dp), Font.system(10.dp).semibold().copy(letterSpacing = .025.em), color, maxLines = 1, minScale = .7f)
                }
            }
        },
        modifier.widthIn(max = 420.dp).fillMaxWidth().height(62.dp).glass(),
    ) { measurables, constraints ->
        val inset = 4.dp.roundToPx(); val side = 5.2.dp.roundToPx(); val w = minOf(pill.roundToPx(), (constraints.maxWidth - 2 * side) / tabs.size + 14.dp.roundToPx()); val h = constraints.maxHeight - 2 * inset
        val pitch = (constraints.maxWidth - 2f * side - w) / (tabs.size - 1).coerceAtLeast(1)
        // Neighbouring pills overlap, the touch areas do not.
        val touch = minOf(w, pitch.toInt())
        val background = measurables[0].measure(androidx.compose.ui.unit.Constraints.fixed(w, h))
        val items = measurables.drop(1).map { it.measure(androidx.compose.ui.unit.Constraints.fixed(touch, h)) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            background.place(side + (pitch * position).roundToInt(), inset)
            items.forEachIndexed { i, p -> p.place(side + (pitch * i).roundToInt() + (w - touch) / 2, inset) }
        }
    }
}

@Composable
private fun Sidebar(tabs: List<TabItem>, selection: Int, onSelect: (Int) -> Unit, modifier: Modifier) =
    Column(modifier.glass(ContinuousShape(30.dp)).padding(horizontal = 12.dp).padding(top = 62.dp)) {
        tabs.forEachIndexed { i, tab ->
            Box(
                Modifier.fillMaxWidth().height(48.dp).background(if (i == selection) selectedTabFill() else Color.Transparent, ContinuousShape(14.dp)).tab(tab.title, i == selection) { onSelect(i) }.padding(horizontal = 14.dp),
                Alignment.CenterStart,
            ) { CompositionLocalProvider(LocalInRow provides true) { Label(tab.title, tab.icon, iconColor = Color.ink, color = if (i == selection) Color.ink else Color.primary, maxLines = 1) } }
        }
    }
// endregion

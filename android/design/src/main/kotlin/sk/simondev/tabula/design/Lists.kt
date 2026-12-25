package sk.simondev.tabula.design

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Set by [NavigationPage] for the scrolling content in it. */
internal class PageScroll(val largeTitle: (@Composable () -> Unit)?) {
    /** How far the content is scrolled, in px. */
    val offset = mutableIntStateOf(0)
}
internal val LocalPageScroll = compositionLocalOf<PageScroll?> { null }

/** Space that bars cover at the edges of the screen; scrolling content pads itself with it. */
data class SafeArea(val top: Dp = 0.dp, val bottom: Dp = 0.dp)
val LocalSafeArea = compositionLocalOf { SafeArea() }

/** Trims the space above the first section under a title, as iOS does. */
private fun Modifier.trimsFirstSection(largeTitle: Boolean) = layout { measurable, constraints ->
    val p = measurable.measure(constraints)
    val header = p[FirstSectionTrim]
    // Unspecified: not a section (e.g. free content), nothing to trim.
    val trim = if (header == AlignmentLine.Unspecified) 0 else if (header > 0) header else if (largeTitle) 35.dp.roundToPx() else 0
    layout(p.width, (p.height - trim).coerceAtLeast(0)) { p.place(0, -trim) }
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
    val safe = LocalSafeArea.current
    if (page != null) LaunchedEffect(page, state) { snapshotFlow { state.value }.collect { page.offset.intValue = it; openSwipeRow = null } }
    Column(modifier.fillMaxSize().verticalScroll(state).padding(top = safe.top, bottom = safe.bottom)) {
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
    androidx.compose.ui.layout.Layout(content, Modifier.fillMaxWidth()) { measurables, constraints ->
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
    val safe = LocalSafeArea.current
    if (page != null) LaunchedEffect(page, state) {
        snapshotFlow { if (state.firstVisibleItemIndex == 0) state.firstVisibleItemScrollOffset else 100_000 }.collect { page.offset.intValue = it; openSwipeRow = null }
    }
    LazyColumn(modifier.fillMaxSize(), state, PaddingValues(top = safe.top, bottom = safe.bottom + 24.dp)) {
        item(key = "page.title") { Box { page?.largeTitle?.invoke() } }
        ListScope(this, page?.largeTitle != null).content()
    }
}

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
        lazy.item(key) { Section(modifier = trim, headerContent = headerContent, footerContent = footerContent, background = background, content = content) }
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
        lazy.items(items.size, { key(items[it]) }) { i ->
            Box(Modifier.animateItem()) { CardRows(first = i == 0, last = i == items.lastIndex) { row(items[i]) } }
        }
        if (footerContent != null) lazy.item("footer." + key(items.first())) {
            // The next section starts closer after a footer, see Section.
            Box(Modifier.layout { m, c -> val p = m.measure(c); layout(p.width, p.height - 3.7.dp.roundToPx()) { p.place(0, 10.dp.roundToPx()) } }) { SectionFooter(footerContent) }
        }
    }

    /** Content outside any card (a banner, a full-width button). */
    fun item(key: Any? = null, content: @Composable () -> Unit) { count++; lazy.item(key) { content() } }
}

/** `ContentUnavailableView`. Centred in the free space; [actions] are the buttons under the text. */
@Composable
fun ContentUnavailableView(
    title: String, icon: String, modifier: Modifier = Modifier, description: String? = null,
    actions: (@Composable () -> Unit)? = null,
) {
    val safe = LocalSafeArea.current
    Column(
        modifier.fillMaxSize().padding(top = safe.top, bottom = safe.bottom).verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 16.dp),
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

package sk.simondev.tabula.design

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Indication
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.HorizontalAlignmentLine
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ParentDataModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.chrisbanes.haze.glass.ContinuousRoundedCornerShape
import kotlinx.coroutines.launch

/** Reports at most one text line of height, so icons and switches do not make a row taller than its text does. */
@Composable
internal fun Modifier.overhangs(): Modifier {
    val font = LocalFont.current
    return layout { m, c -> val p = m.measure(c.copy(minHeight = 0)); val h = minOf(p.height, (font.fontSize.toPx() * font.lineHeight.value).toInt()); layout(p.width, h) { p.place(0, (h - p.height) / 2) } }
}

/** True for the content of a list row ([Label] and the pickers look different there). */
internal val LocalInRow = staticCompositionLocalOf { false }

internal val RowInsets = PaddingValues(horizontal = 20.dp, vertical = 15.dp)
internal val CardShape = ContinuousShape(26.dp)
internal val CardMargin = 20.dp

private data class RowData(val insets: PaddingValues? = null, val background: Color = Color.Unspecified, val separator: Boolean = true)

private data class RowDataElement(val change: (RowData) -> RowData, val key: Any?) : ModifierNodeElement<RowDataNode>() {
    override fun create() = RowDataNode(change)
    override fun update(node: RowDataNode) { node.change = change }
    override fun equals(other: Any?) = other is RowDataElement && other.key == key
    override fun hashCode() = key.hashCode()
}
private class RowDataNode(var change: (RowData) -> RowData) : Modifier.Node(), ParentDataModifierNode {
    override fun Density.modifyParentData(parentData: Any?) = change(parentData as? RowData ?: RowData())
}

/** `.listRowInsets(…)` on a direct child of a [Section]. */
fun Modifier.listRowInsets(insets: PaddingValues = PaddingValues(0.dp)) = this then RowDataElement({ it.copy(insets = insets) }, insets)
/** `.listRowBackground(…)` on a direct child of a [Section]. */
fun Modifier.listRowBackground(color: Color) = this then RowDataElement({ it.copy(background = color) }, color)
/** `.listRowSeparator(.hidden)` on a direct child of a [Section]. */
fun Modifier.listRowSeparatorHidden() = this then RowDataElement({ it.copy(separator = false) }, "separator")

/** How much space above a section disappears when it is the first one under a title or bar. */
internal val FirstSectionTrim = HorizontalAlignmentLine(::minOf)

/**
 * SwiftUI `Section` in an inset grouped list. Every direct child of [content] is one row: it gets the row insets, a
 * separator that starts at its text, and a place on the white card.
 * [background]: `.listRowBackground` for all rows; `Color.Transparent` = no card.
 */
@Composable
fun Section(
    header: String? = null,
    footer: String? = null,
    modifier: Modifier = Modifier,
    headerContent: (@Composable () -> Unit)? = header?.let { { Text(it) } },
    footerContent: (@Composable () -> Unit)? = footer?.let { { Text(it) } },
    background: Color = Color.Unspecified,
    content: @Composable () -> Unit,
) {
    val hasHeader = headerContent != null
    val hasFooter = footerContent != null
    Layout(
        content = {
            Box(Modifier.semantics { heading() }) { if (headerContent != null) SectionHeader(headerContent) }
            CardRows(background = background, content = content)
            Box { if (footerContent != null) SectionFooter(footerContent) }
        },
        modifier = modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        // Measured on the iOS screenshots: 35 between cards, 27 above and 10 below a header, 7.7 above a footer.
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val (head, card, foot) = measurables.map { it.measure(if (it === measurables[1]) constraints.copy(minHeight = 0) else loose) }
        val top = (if (hasHeader) 26.7f else 35f).dp.roundToPx()
        val cardTop = top + if (hasHeader) head.height + 10.dp.roundToPx() else 0
        val footTop = cardTop + card.height + if (hasFooter) 7.7.dp.roundToPx() else 0
        val height = (footTop + foot.height - if (hasFooter) 10.5.dp.roundToPx() else 0).coerceAtLeast(0)
        layout(constraints.maxWidth, height, mapOf(FirstSectionTrim to (if (hasHeader) 18f else 0f).dp.roundToPx())) {
            head.place(0, top); card.place(0, cardTop); foot.place(0, footTop)
        }
    }
}

@Composable
internal fun SectionHeader(content: @Composable () -> Unit) =
    Box(Modifier.fillMaxWidth().padding(horizontal = CardMargin * 2)) {
        CompositionLocalProvider(LocalInRow provides false) { Styled(Font.headline, Color.secondary, content) }
    }

@Composable
internal fun SectionFooter(content: @Composable () -> Unit) =
    Box(Modifier.fillMaxWidth().padding(horizontal = CardMargin * 2)) {
        CompositionLocalProvider(LocalInRow provides false, LocalKeepsLastWords provides false) { Styled(Font.footnote.copy(lineHeight = (16f / 13).em), Color.secondary, content) }   // tighter than other footnotes
    }

private class RowLines { var tops = IntArray(0); var bottoms = IntArray(0); var starts = IntArray(0); var data = emptyList<RowData>() }

/** The card with its rows. [first]/[last]: whether this piece holds the card's top/bottom edge (lazy lists split a card). */
@Composable
internal fun CardRows(first: Boolean = true, last: Boolean = true, background: Color = Color.Unspecified, content: @Composable () -> Unit) {
    val fill = background.takeOrElse { Surface.card }
    val line = Color.separator
    var lines by remember { mutableStateOf(RowLines()) }
    val shape = remember(first, last) {
        val top = if (first) 26.dp else 0.dp; val bottom = if (last) 26.dp else 0.dp
        ContinuousRoundedCornerShape(androidx.compose.foundation.shape.CornerSize(top), androidx.compose.foundation.shape.CornerSize(top), androidx.compose.foundation.shape.CornerSize(bottom), androidx.compose.foundation.shape.CornerSize(bottom))
    }
    CompositionLocalProvider(LocalInRow provides true) {
        Layout(
            content,
            Modifier.padding(horizontal = CardMargin).fillMaxWidth()
                .then(if (fill == Color.Transparent) Modifier else Modifier.clip(shape))
                .then(if (first && last && !LocalTraits.current.reduceMotion) Modifier.animateContentSize() else Modifier)
                .drawWithContent { drawRows(lines, fill, line, last) },
        ) { measurables, constraints ->
            val width = constraints.maxWidth
            val defaultInsets = if (fill == Color.Transparent) PaddingValues(0.dp) else RowInsets
            val data = measurables.map { it.parentData as? RowData ?: RowData() }
            val insets = data.map { it.insets ?: defaultInsets }
            val placeables = measurables.mapIndexed { i, m ->
                val h = (insets[i].calculateLeftPadding(LayoutDirection.Ltr) + insets[i].calculateRightPadding(LayoutDirection.Ltr)).roundToPx()
                m.measure(Constraints(0, (width - h).coerceAtLeast(0)))
            }
            val next = RowLines().apply { tops = IntArray(placeables.size); bottoms = IntArray(placeables.size); starts = IntArray(placeables.size); this.data = data }
            val xs = IntArray(placeables.size); val ys = IntArray(placeables.size)
            var y = 0
            placeables.forEachIndexed { i, p ->
                val left = insets[i].calculateLeftPadding(LayoutDirection.Ltr).roundToPx()
                val padded = p.height + (insets[i].calculateTopPadding() + insets[i].calculateBottomPadding()).roundToPx()
                val height = if (p.height == 0) 0 else if (fill == Color.Transparent) padded else maxOf(padded, 52.dp.roundToPx())
                val label = p[LabelTitleLeading]; val text = p[TextLeading]
                next.tops[i] = y; next.bottoms[i] = y + height
                next.starts[i] = left + if (label != AlignmentLine.Unspecified) label else if (text != AlignmentLine.Unspecified) text else if (left == 0) 20.dp.roundToPx() else 0
                xs[i] = left; ys[i] = y + insets[i].calculateTopPadding().roundToPx() + (height - padded) / 2
                y += height
            }
            if (!lines.sameAs(next)) lines = next
            layout(width, y) { placeables.forEachIndexed { i, p -> p.place(xs[i], ys[i]) } }
        }
    }
}

private fun RowLines.sameAs(o: RowLines) = tops.contentEquals(o.tops) && bottoms.contentEquals(o.bottoms) && starts.contentEquals(o.starts) && data == o.data

private fun ContentDrawScope.drawRows(rows: RowLines, fill: Color, line: Color, last: Boolean) {
    if (fill != Color.Transparent) drawRect(fill)
    rows.data.forEachIndexed { i, d ->
        if (d.background.alpha > 0 && d.background != Color.Unspecified) drawRect(d.background, Offset(0f, rows.tops[i].toFloat()), Size(size.width, (rows.bottoms[i] - rows.tops[i]).toFloat()))
    }
    drawContent()
    if (fill == Color.Transparent) return
    val visible = rows.data.indices.filter { rows.bottoms[it] > rows.tops[it] }
    val stroke = 1.dp.toPx()
    for (i in if (last) visible.dropLast(1) else visible) if (rows.data[i].separator) {
        val x = rows.starts[i].toFloat()
        drawRect(line, Offset(x, rows.bottoms[i] - stroke), Size(size.width - x - 20.dp.toPx(), stroke))
    }
}

/** `.frame(minHeight: 44)` on the content of a row: for plain rows, and for the tappable ones ([TapRow], [ButtonRow], [NavigationRow]). */
val TallRow = Modifier.heightIn(min = 44.dp)
val TallTapRow = Modifier.heightIn(min = 74.dp)

/** iOS row highlight while a finger is on it. */
internal object PressHighlight : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = HighlightNode(interactionSource)
    override fun hashCode() = 1
    override fun equals(other: Any?) = other === this
}
private class HighlightNode(private val source: InteractionSource) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    private var pressed = 0
    override fun onAttach() {
        coroutineScope.launch {
            source.interactions.collect {
                when (it) { is PressInteraction.Press -> pressed++; is PressInteraction.Release, is PressInteraction.Cancel -> pressed-- }
                invalidateDraw()
            }
        }
    }
    override fun ContentDrawScope.draw() {
        if (pressed > 0) drawRect((if (currentValueOf(LocalTraits).isDark) Color.White else Color.Black).copy(alpha = .12f))
        drawContent()
    }
}

/** A row that reacts to a tap over its whole area. Direct child of a [Section]. */
@Composable
fun TapRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = LocalEnabled.current,
    role: Role? = Role.Button,
    insets: PaddingValues = RowInsets,
    onLongClick: (() -> Unit)? = null,
    /** What a tap does, read by TalkBack. */
    hint: String? = null,
    content: @Composable () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val click = if (onLongClick == null) Modifier.clickable(source, PressHighlight as Indication, enabled, hint, role, onClick)
        else Modifier.longClickable(source, enabled, role, onClick, onLongClick)
    Box(
        modifier.listRowInsets().fillMaxWidth().then(click).heightIn(min = 52.dp).padding(insets),
        Alignment.CenterStart, propagateMinConstraints = true,
    ) {
        CompositionLocalProvider(LocalEnabled provides enabled, LocalContentColor provides if (enabled) LocalContentColor.current else Color.tertiary, content = content)
    }
}

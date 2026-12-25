package sk.simondev.tabula.timetable.shared

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.design.*
import sk.simondev.tabula.logic.components.LessonCellBadge
import sk.simondev.tabula.logic.theme.AppSymbol

/** The current lesson: a yellow line inside a black one, visible on every subject colour. Put it over the tile. */
@Composable
fun BoxScope.HighlighterOutline(cornerRadius: Dp) {
    Box(Modifier.matchParentSize().border(4.5.dp, Color.onHighlighter, ContinuousShape(cornerRadius)))
    Box(Modifier.matchParentSize().padding(1.5.dp).border(3.dp, Color.highlighter, ContinuousShape(cornerRadius - 1.5.dp)))
}

/** The one badge of a grid cell or week block: a symbol (and the number of tasks when it fits) on a small capsule. Decorative. */
@Composable
fun CellBadgeView(badge: LessonCellBadge, modifier: Modifier = Modifier) {
    val font = Font.system(scaledMetric(10.dp, FontRole.Caption2), FontWeight.Bold)
    val symbol = @Composable { Icon(badge.symbolName, font = font, color = if (badge == LessonCellBadge.Cancelled) Color.correction else Color.primary) }
    Box(modifier.clearAndSetSemantics {}.padding(1.5.dp).background(Surface.card, CapsuleShape).padding(horizontal = 3.dp, vertical = 2.5.dp)) {
        if (badge is LessonCellBadge.Tasks) ViewThatFits(
            Orientation.Horizontal,
            {
                Row(horizontalArrangement = Arrangement.spacedBy(1.dp), verticalAlignment = Alignment.CenterVertically) {
                    symbol()
                    Text(badge.count.toString(), font = font.monospacedDigit(), color = Color.primary, maxLines = 1)
                }
            },
            symbol,
        ) else symbol()
    }
}

/** Overlapping lessons. */
@Composable
fun ConflictCornerIcon(modifier: Modifier = Modifier) = Box(modifier.padding(1.dp).background(materialFill(), CapsuleShape).padding(3.dp)) {
    Icon("exclamationmark.triangle.fill", font = Font.system(9.dp, FontWeight.Bold), color = Color.primary)
}

/** `.regularMaterial` as a small fill: legible on every subject colour. */
@Composable
fun materialFill(): Color = if (LocalTraits.current.isDark) Color(0xF02C2C2E) else Color(0xF0F6F6F6)

/** A free period: quiet, shows a dashed outline and "+" only while pressed. */
@Composable
fun QuietFreeSlot(label: String, hint: String, order: Float, modifier: Modifier = Modifier, filled: Boolean = false, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val line = Color.secondary
    Box(
        modifier
            .clearAndSetSemantics { contentDescription = label; role = Role.Button; traversalIndex = order; onClick(hint) { onClick(); true } }
            .clickable(source, null, onClick = onClick)
            .background(if (filled) Color.fill else Color.Transparent, ContinuousShape(8.dp))
            .drawBehind {
                val w = 1.5.dp.toPx()
                if (pressed) drawRoundRect(
                    line, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(8.dp.toPx()),
                    Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))),
                )
            },
        Alignment.Center,
    ) { if (pressed) Icon("plus", font = Font.caption.semibold(), color = line) }
}

/** When, where, who first. */
private val legendRows = listOf(
    AppSymbol.timeChanged to ModificationReason.timeChanged.l10nKey,
    AppSymbol.roomChanged to ModificationReason.roomChanged.l10nKey,
    AppSymbol.substitute to ModificationReason.teacherChanged.l10nKey,
    AppSymbol.changed to "lesson.status.modified",
    AppSymbol.extraLesson to "lesson.status.added",
    AppSymbol.cancelled to "lesson.status.cancelled",
    AppSymbol.task to "timetable.legend.tasks",
    AppSymbol.exam to "lesson.badge.exam",
)

/** What the symbols in the cells mean; shown above a week with changes until it is closed once. */
@Composable
fun ChangeLegendTip(onClose: () -> Unit, modifier: Modifier = Modifier) = Column(
    modifier.fillMaxWidth().background(if (LocalTraits.current.isDark) Surface.card else Surface.page, ContinuousShape(26.dp))
        .padding(start = 14.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
    Arrangement.spacedBy(8.dp),
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(l10n("timetable.legend.title"), Modifier.weight(1f).semantics { heading() }, Font.headline)
        IconButton("xmark", l10n("timetable.legend.close"), onClose, color = Color.secondary, font = Font.footnote.semibold())
    }
    legendRows.forEach { (symbol, key) ->
        TitleAndIconLabel(l10n(key), symbol.rawValue, font = Font.subheadline, iconColor = if (symbol == AppSymbol.cancelled) Color.correction else Color.primary)
    }
}

package sk.simondev.tabula.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.logic.theme.AppSymbol

/** The switch point of the adaptive layouts (one place, so every screen stacks at the same size). */
object AdaptiveLayout {
    val isStacked: Boolean @Composable @ReadOnlyComposable get() = LocalTraits.current.typeSize.isAccessibilitySize
}

/** [expands]: takes the free width while the stack is a row (`.frame(maxWidth: .infinity)`, `Spacer()`). */
class AdaptiveScope internal constructor(private val row: RowScope?) {
    fun Modifier.expands(): Modifier = row?.run { weight(1f) } ?: this
}

/** A row that becomes a leading-aligned column (icon above text) at accessibility text sizes. */
@Composable
fun AdaptiveStack(
    modifier: Modifier = Modifier,
    horizontalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    stackedAlignment: Alignment.Horizontal = Alignment.Start,
    spacing: Dp = 8.dp,
    content: @Composable AdaptiveScope.() -> Unit,
) {
    if (AdaptiveLayout.isStacked) Column(modifier, Arrangement.spacedBy(spacing), stackedAlignment) { AdaptiveScope(null).content() }
    else Row(modifier, Arrangement.spacedBy(spacing), horizontalAlignment) { AdaptiveScope(this).content() }
}

/** A decorative symbol that scales with the text size up to [maximum]. */
@Composable
fun ScaledIcon(
    name: String, modifier: Modifier = Modifier, base: Dp = 28.dp, maximum: Dp = 44.dp,
    relativeTo: FontRole = FontRole.Title3, color: Color = Color.Unspecified,
) = Icon(name, modifier, color = color, size = minOf(scaledMetric(base, relativeTo), maximum))

@Composable
fun ScaledIcon(
    symbol: AppSymbol, modifier: Modifier = Modifier, base: Dp = 28.dp, maximum: Dp = 44.dp,
    relativeTo: FontRole = FontRole.Title3, color: Color = Color.Unspecified,
) = ScaledIcon(symbol.rawValue, modifier, base, maximum, relativeTo, color)

/** `.scaledIconFrame(base:maximum:)`: a frame for an emoji tile or badge that grows with the text up to [maximum]. */
@Composable
fun ScaledIconFrame(base: Dp, maximum: Dp, modifier: Modifier = Modifier, relativeTo: FontRole = FontRole.Title3, content: @Composable () -> Unit) =
    Box(modifier.size(minOf(scaledMetric(base, relativeTo), maximum)).wrapContentSize(unbounded = true), Alignment.Center) { content() }

package sk.simondev.tabula.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.logic.theme.DesignTokens

/** `cardSurface()`: the card colour with a continuous rounded shape. */
@Composable
fun Modifier.cardSurface(cornerRadius: Dp = Surface.cornerRadius): Modifier = background(Surface.card, ContinuousShape(cornerRadius))

/** "Pro" on a Pro-only option. Not a button: it explains why the option is unavailable. */
@Composable
fun ProBadge(modifier: Modifier = Modifier, label: String = l10n("settings.appearance.palette.pro")) =
    Box(modifier.background(Color.ink.copy(alpha = DesignTokens.proBadgeFillAlpha / 255f), CapsuleShape).border(1.dp, Color.ink.copy(alpha = .35f), CapsuleShape).padding(horizontal = 7.dp, vertical = 2.dp)) {
        Text(label, font = Font.caption.semibold(), color = Color.ink, maxLines = 1)
    }

/** `Color.gradient`: slightly lighter at the top. */
val Color.gradient: Brush get() = Brush.verticalGradient(0f to lerp(this, Color.White, .22f), .78f to this)

/** `SettingsIconTile`: a white symbol on a coloured rounded square. Decorative. */
@Composable
fun SettingsIconTile(symbol: String, color: Color, modifier: Modifier = Modifier) =
    Box(modifier.size(29.dp).background(color.gradient, ContinuousShape(7.dp)), Alignment.Center) { Icon(symbol, font = Font.system(14.6.dp), color = Color.White) }

/** `SettingsRowLabel`: title with a [SettingsIconTile]. */
@Composable
fun SettingsRowLabel(title: String, symbol: String, color: Color, modifier: Modifier = Modifier) =
    Label({ SettingsIconTile(symbol, color) }, modifier, LabelStyle.Adaptive) { Text(title) }

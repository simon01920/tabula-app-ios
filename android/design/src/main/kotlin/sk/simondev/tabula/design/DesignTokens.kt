package sk.simondev.tabula.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.logic.theme.ColorToken
import sk.simondev.tabula.logic.theme.DesignTokens

/** The token in the current appearance. */
val ColorToken.color: Color
    @Composable @ReadOnlyComposable
    get() = LocalTraits.current.let { Color(resolved(it.isDark, it.increasedContrast)) }

/** Whether we have a drawing for an SF Symbol name (a synced subject may carry any name). */
fun AppSymbol.Companion.exists(name: String): Boolean = name in iconTable

/** The drawable of an SF Symbol name, for widgets and notifications. */
fun AppSymbol.Companion.drawable(name: String): Int? = iconTable[name]

/** The Compose colour of a stored `ColorValue`. */
fun Color(value: ColorValue): Color = Color(value.argb)

/** iOS grouped backgrounds. In dark mode they step up one level inside a sheet, as on iOS. */
object Surface {
    val page: Color @Composable @ReadOnlyComposable get() = level(0)
    val card: Color @Composable @ReadOnlyComposable get() = level(1)
    val nestedCard: Color @Composable @ReadOnlyComposable get() = level(2)
    val cornerRadius = 16.dp

    @Composable @ReadOnlyComposable
    private fun level(n: Int): Color = LocalTraits.current.let {
        if (it.isDark) darkLevels[n + if (it.isElevated) 1 else 0] else if (n == 1) Color.White else Color(0xFFF2F2F7)
    }
    private val darkLevels = listOf(Color.Black, Color(0xFF1C1C1E), Color(0xFF2C2C2E), Color(0xFF3A3A3C))
}

@Composable @ReadOnlyComposable
private fun pick(light: Long, dark: Long): Color = Color(if (LocalTraits.current.isDark) dark else light)

@Composable @ReadOnlyComposable
private fun label(alpha: Float, contrast: Float): Color = LocalTraits.current.let {
    (if (it.isDark) Color(0xFFEBEBF5) else Color(0xFF3C3C43)).copy(alpha = if (it.increasedContrast) contrast else alpha)
}

// Named like SwiftUI's colours, so `.foregroundStyle(.secondary)` becomes `color = Color.secondary`.
val Color.Companion.ink: Color @Composable @ReadOnlyComposable get() = DesignTokens.ink.color
val Color.Companion.onInk: Color @Composable @ReadOnlyComposable get() = DesignTokens.onInk.color
val Color.Companion.correction: Color @Composable @ReadOnlyComposable get() = DesignTokens.correction.color
val Color.Companion.onCorrection: Color @Composable @ReadOnlyComposable get() = DesignTokens.onCorrection.color
val Color.Companion.changed: Color @Composable @ReadOnlyComposable get() = DesignTokens.changed.color
val Color.Companion.highlighter: Color @Composable @ReadOnlyComposable get() = DesignTokens.highlighter.color
val Color.Companion.onHighlighter: Color @Composable @ReadOnlyComposable get() = DesignTokens.onHighlighter.color
val Color.Companion.pencil: Color @Composable @ReadOnlyComposable get() = DesignTokens.pencil.color

val Color.Companion.primary: Color @Composable @ReadOnlyComposable get() = if (LocalTraits.current.isDark) White else Black
val Color.Companion.secondary: Color @Composable @ReadOnlyComposable get() = label(.6f, .8f)
val Color.Companion.tertiary: Color @Composable @ReadOnlyComposable get() = label(.3f, .55f)
val Color.Companion.quaternary: Color @Composable @ReadOnlyComposable get() = label(.18f, .4f)
/** `Color(uiColor: .systemBackground)`: white, black, or the raised dark grey in a sheet. */
val Color.Companion.systemBackground: Color
    @Composable @ReadOnlyComposable get() = LocalTraits.current.let { if (!it.isDark) White else if (it.isElevated) Color(0xFF1C1C1E) else Black }
val Color.Companion.separator: Color
    @Composable @ReadOnlyComposable get() = LocalTraits.current.let {
        val alpha = if (it.increasedContrast) .3f else if (it.isDark) .125f else .09f
        (if (it.isDark) White else Black).copy(alpha = alpha)
    }
/** `.tertiarySystemFill`: segmented control, stepper, date field; `.quaternary` as a fill in the Swift code. */
val Color.Companion.fill: Color @Composable @ReadOnlyComposable get() = pick(0x1F767680, 0x3D767680)
/** A quiet label on [fill] that stays readable (4.5:1 and more on bars, cards and pages): the disabled prominent button. Darker than [pencil]. */
val Color.Companion.onFill: Color @Composable @ReadOnlyComposable get() = pick(0xFF5F5F63, 0xFFA1A1A6)
val Color.Companion.quaternaryFill: Color @Composable @ReadOnlyComposable get() = pick(0x14747480, 0x2E767680)
val Color.Companion.systemGray: Color get() = Color(0xFF8E8E93)
/** `.bar`: banners and bottom bars. */
val Color.Companion.bar: Color @Composable @ReadOnlyComposable get() = pick(0xFFF9F9FC, 0xFF121212)
val Color.Companion.systemGray5: Color @Composable @ReadOnlyComposable get() = pick(0xFFE5E5EA, 0xFF2C2C2E)
val Color.Companion.systemGray6: Color @Composable @ReadOnlyComposable get() = pick(0xFFF2F2F7, 0xFF1C1C1E)

// iOS 26 system colours (light values read from the Settings row tiles).
val Color.Companion.red: Color @Composable @ReadOnlyComposable get() = pick(0xFFFF383C, 0xFFFF4245)
val Color.Companion.orange: Color @Composable @ReadOnlyComposable get() = pick(0xFFFF8D28, 0xFFFF9230)
val Color.Companion.yellow: Color @Composable @ReadOnlyComposable get() = pick(0xFFFFCC00, 0xFFFFD600)
val Color.Companion.green: Color @Composable @ReadOnlyComposable get() = pick(0xFF34C759, 0xFF30D158)
val Color.Companion.mint: Color @Composable @ReadOnlyComposable get() = pick(0xFF00C8B3, 0xFF00DAC3)
val Color.Companion.teal: Color @Composable @ReadOnlyComposable get() = pick(0xFF00C3D0, 0xFF00D2E0)
val Color.Companion.cyan: Color @Composable @ReadOnlyComposable get() = pick(0xFF00C0E8, 0xFF3CD3FE)
val Color.Companion.blue: Color @Composable @ReadOnlyComposable get() = pick(0xFF0088FF, 0xFF0091FF)
val Color.Companion.indigo: Color @Composable @ReadOnlyComposable get() = pick(0xFF6155F5, 0xFF6D7CFF)
val Color.Companion.purple: Color @Composable @ReadOnlyComposable get() = pick(0xFFCB30E0, 0xFFDB34F2)
val Color.Companion.pink: Color @Composable @ReadOnlyComposable get() = pick(0xFFFF2D55, 0xFFFF375F)
val Color.Companion.brown: Color @Composable @ReadOnlyComposable get() = pick(0xFFAC7F5E, 0xFFB78A66)
val Color.Companion.gray: Color @Composable @ReadOnlyComposable get() = pick(0xFF8E8E93, 0xFF8E8E93)

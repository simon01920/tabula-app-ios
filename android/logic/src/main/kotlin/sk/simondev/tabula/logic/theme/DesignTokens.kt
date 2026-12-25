package sk.simondev.tabula.logic.theme

import sk.simondev.tabula.core.theme.ColorValue

/** One colour token in the four appearance variants. */
data class ColorToken(
    val light: ColorValue,
    val dark: ColorValue,
    val lightIncreasedContrast: ColorValue = light,
    val darkIncreasedContrast: ColorValue = dark,
) {
    fun resolved(isDark: Boolean, increasedContrast: Boolean): ColorValue = when {
        isDark -> if (increasedContrast) darkIncreasedContrast else dark
        else -> if (increasedContrast) lightIncreasedContrast else light
    }

    /** One appearance of the token. */
    data class Variant(val isDark: Boolean, val increasedContrast: Boolean, val color: ColorValue)

    /** All four variants with their appearance (for exhaustive contrast tests). */
    val variants: List<Variant>
        get() = listOf(false, true).flatMap { contrast -> listOf(false, true).map { Variant(it, contrast, resolved(it, contrast)) } }
}

/** The "Exercise book" identity. One meaning per colour; never redefine them per screen (roles: DesignTokens.swift). */
object DesignTokens {
    private fun hex(s: String) = requireNotNull(ColorValue.of(s))

    val ink = ColorToken(hex("#2541B2"), hex("#8EA2FF"), hex("#1A2F85"), hex("#B4C2FF"))
    val onInk = ColorToken(ColorValue.white, ColorValue.black)
    val correction = ColorToken(hex("#C62828"), hex("#FF6961"), hex("#A11B1B"), hex("#FF8F88"))
    val onCorrection = ColorToken(ColorValue.white, ColorValue.black)
    val changed = ColorToken(hex("#B35C00"), hex("#FFB340"))
    val highlighter = ColorToken(hex("#FFE04A"), hex("#FFE04A"))
    val onHighlighter = ColorToken(ColorValue.black, ColorValue.black)
    val pencil = ColorToken(hex("#6C6C70"), hex("#A1A1A6"), hex("#48484A"), hex("#C7C7CC"))

    /** Alpha of the ink tint behind the ProBadge word. */
    const val proBadgeFillAlpha = 31

    object Minimum {
        const val text = 4.5
        const val largeText = 3.0
        const val nonText = 3.0
    }

    /** The surfaces the tokens are drawn on; only the contrast tests use them. */
    object Reference {
        val lightCard = ColorValue.white
        val lightGroupedPage = hex("#F2F2F7")
        val darkPage = ColorValue.black
        val darkCard = hex("#1C1C1E")
        val darkNestedCard = hex("#2C2C2E")
        val lightSecondaryLabel = ColorValue(60, 60, 67, 153)
        val darkSecondaryLabel = ColorValue(235, 235, 245, 153)
        val lightTertiaryLabel = ColorValue(60, 60, 67, 77)
        val lightSurfaces = listOf(lightCard, lightGroupedPage)
        val darkSurfaces = listOf(darkPage, darkCard, darkNestedCard)
        fun surfaces(isDark: Boolean) = if (isDark) darkSurfaces else lightSurfaces
    }
}

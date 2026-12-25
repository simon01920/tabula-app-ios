package sk.simondev.tabula.logic.theme

import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.core.theme.contrastRatio
import sk.simondev.tabula.core.theme.preferredTextColor

/**
 * Colours of one subject-coloured surface: the user's colour stays, text on it is black or white (≥ 4.5:1), and a tile
 * that is almost the page colour gets a hairline outline.
 */
data class LessonTileStyle(
    val background: ColorValue,
    val foreground: ColorValue,
    val textContrast: Double,
    val needsOutlineInLight: Boolean,
    val needsOutlineInDark: Boolean,
) {
    fun needsOutline(isDark: Boolean) = if (isDark) needsOutlineInDark else needsOutlineInLight

    /** A past lesson: only the fill steps back towards the page, and the text colour is chosen again on it. */
    fun past(isDark: Boolean) = of(mix(background, page(isDark), pastFillFade))

    companion object {
        val lightPageBackground = ColorValue.white
        val darkPageBackground = ColorValue.black
        const val outlineThreshold = 1.5
        const val pastFillFade = 0.5
        const val nonTextMinimumRatio = 3.0

        private fun page(isDark: Boolean) = if (isDark) darkPageBackground else lightPageBackground

        fun of(color: ColorValue): LessonTileStyle {
            val opaque = color.composited(over = lightPageBackground)
            val text = opaque.preferredTextColor
            return LessonTileStyle(
                opaque, text, text.contrastRatio(opaque),
                opaque.contrastRatio(lightPageBackground) < outlineThreshold,
                opaque.contrastRatio(darkPageBackground) < outlineThreshold,
            )
        }

        /** The subject colour drawn directly on the page (a progress bar), moved to black or white until it is visible. */
        fun contrastSafeAccent(color: ColorValue, isDark: Boolean, minimumRatio: Double = nonTextMinimumRatio): ColorValue {
            val page = page(isDark)
            val opaque = color.composited(over = page)
            return (0..20).map { mix(opaque, if (isDark) ColorValue.white else ColorValue.black, it / 20.0) }
                .let { steps -> steps.firstOrNull { it.contrastRatio(page) >= minimumRatio } ?: steps.last() }
        }

        /** [fraction] of the way from [from] to [to], per sRGB channel. */
        fun mix(from: ColorValue, to: ColorValue, fraction: Double): ColorValue {
            fun channel(a: Int, b: Int) = Math.round(a + (b - a) * fraction).toInt()
            return ColorValue(channel(from.red, to.red), channel(from.green, to.green), channel(from.blue, to.blue))
        }
    }
}

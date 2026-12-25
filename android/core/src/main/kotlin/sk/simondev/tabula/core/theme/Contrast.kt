package sk.simondev.tabula.core.theme

import kotlin.math.pow

/** WCAG 2.x contrast math for choosing legible text on user-chosen colours (sRGB transfer function, threshold 0.04045). */
object Contrast {
    /** Text size classes of WCAG 2.x success criterion 1.4.3. */
    enum class TextSize(val minimumAARatio: Double) {
        /** Body text. */
        normal(4.5),
        /** ≥ 18 pt regular or ≥ 14 pt bold. */
        large(3.0),
    }

    /** Relative luminance (0 = black … 1 = white), alpha ignored. */
    fun relativeLuminance(color: ColorValue): Double {
        fun linear(channel: Int): Double {
            val c = channel / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(color.red) + 0.7152 * linear(color.green) + 0.0722 * linear(color.blue)
    }

    /** Contrast ratio (1…21). A translucent [foreground] is composited over [background], which is treated as opaque. */
    fun ratio(foreground: ColorValue, background: ColorValue): Double {
        val opaque = background.copy(alpha = 255)
        val a = relativeLuminance(foreground.composited(opaque))
        val b = relativeLuminance(opaque)
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }

    fun meetsAA(foreground: ColorValue, background: ColorValue, size: TextSize = TextSize.normal): Boolean =
        ratio(foreground, background) >= size.minimumAARatio

    /** Black or white, whichever contrasts more with [background] (ties → black); at least ≈ 4.58:1 on opaque colours. */
    fun preferredTextColor(on: ColorValue): ColorValue =
        if (ratio(ColorValue.black, on) >= ratio(ColorValue.white, on)) ColorValue.black else ColorValue.white
}

val ColorValue.relativeLuminance: Double get() = Contrast.relativeLuminance(this)

fun ColorValue.contrastRatio(with: ColorValue): Double = Contrast.ratio(this, with)

/** Black or white text colour for this background. */
val ColorValue.preferredTextColor: ColorValue get() = Contrast.preferredTextColor(this)

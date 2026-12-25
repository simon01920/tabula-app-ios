package sk.simondev.tabula.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font as ResourceFont
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em

/** The iOS text styles: point size at each Dynamic Type step (xS, S, M, L, xL, xxL, xxxL, AX1 … AX5) and the distance between the lines of a paragraph at L.
 * One line is only as high as the font (1.193 x size): SwiftUI adds the rest of the leading between lines, not around them. */
enum class FontRole(val lineHeight: Float, val weight: FontWeight, vararg val sizes: Int) {
    LargeTitle(41f, FontWeight.Normal, 31, 32, 33, 34, 36, 38, 40, 44, 48, 52, 56, 60),
    Title(34f, FontWeight.Normal, 25, 26, 27, 28, 30, 32, 34, 38, 43, 48, 53, 58),
    Title2(28f, FontWeight.Normal, 19, 20, 21, 22, 24, 26, 28, 34, 39, 44, 50, 56),
    Title3(25f, FontWeight.Normal, 17, 18, 19, 20, 22, 24, 26, 31, 37, 43, 49, 55),
    Headline(22f, FontWeight.SemiBold, 14, 15, 16, 17, 19, 21, 23, 28, 33, 40, 47, 53),
    Body(22f, FontWeight.Normal, 14, 15, 16, 17, 19, 21, 23, 28, 33, 40, 47, 53),
    Callout(21f, FontWeight.Normal, 13, 14, 15, 16, 18, 20, 22, 26, 32, 38, 44, 51),
    Subheadline(20f, FontWeight.Normal, 12, 13, 14, 15, 17, 19, 21, 25, 30, 36, 42, 49),
    Footnote(18f, FontWeight.Normal, 12, 12, 12, 13, 15, 17, 19, 23, 27, 33, 38, 44),
    Caption(16f, FontWeight.Normal, 11, 11, 11, 12, 14, 16, 18, 22, 26, 32, 37, 43),
    Caption2(13f, FontWeight.Normal, 11, 11, 11, 11, 13, 15, 17, 20, 24, 29, 34, 40);

    /** Point size when body text is [scale] times its default (Android's font size setting). */
    fun size(scale: Float): Float {
        val body = Body.sizes
        val target = 17 * scale
        val i = body.indexOfLast { it <= target }.coerceIn(0, body.size - 2)
        val t = ((target - body[i]) / (body[i + 1] - body[i])).coerceIn(0f, 1f)
        return sizes[i] + (sizes[i + 1] - sizes[i]) * t
    }
}

/** The user's text size. Android scales body text by [scale]; every style then follows the iOS table for that body size. */
data class DynamicTypeSize(val scale: Float) {
    /** iOS AX1 and larger: layouts stack. */
    val isAccessibilitySize: Boolean get() = scale >= 1.5f
}

internal val LocalFontTable = staticCompositionLocalOf<FontTable> { error("TabulaTheme is missing") }

internal class FontTable(private val density: Density, private val typeSize: DynamicTypeSize) {
    private val styles = FontRole.entries.map { role ->
        val size = role.size(typeSize.scale)
        make(size, size * 1.2f + role.lineHeight - role.sizes[3] * 1.2f, role.weight)   // the leading stays, only the type grows
    }
    operator fun get(role: FontRole) = styles[role.ordinal]

    /** The line height is relative (em): Android 14+ scales large sp values less, which would stretch the lines.
     *  Sizes are given in dp converted back to sp, so Android's own scaling is not applied a second time. */
    fun make(size: Float, lineHeight: Float, weight: FontWeight) = with(density) {
        TextStyle(
            fontSize = size.dp.toSp(), lineHeight = (lineHeight / size).em, fontWeight = weight,
            fontFamily = inter(size), letterSpacing = tracking(size).em,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
        )
    }
}

/** Letter spacing that gives Inter the widths of SF Pro, fitted on the iOS screenshots (em at a point size). */
private fun tracking(size: Float): Float {
    val points = listOf(10f to 0f, 12f to 0f, 13f to -.020f, 15f to -.025f, 17f to -.028f, 20f to -.030f, 22f to -.024f, 28f to -.016f, 34f to -.006f)
    val i = points.indexOfLast { it.first <= size }
    if (i < 0) return 0f
    if (i == points.lastIndex) return points[i].second
    val (a, b) = points[i] to points[i + 1]
    return a.second + (b.second - a.second) * (size - a.first) / (b.first - a.first)
}

private val interFamilies = arrayOfNulls<FontFamily>(33)

/** Inter with the optical size of the text, as SF switches between its Text and Display cuts. */
@OptIn(ExperimentalTextApi::class)
private fun inter(size: Float): FontFamily {
    val optical = size.toInt().coerceIn(14, 32)
    return interFamilies[optical] ?: FontFamily(
        listOf(400, 500, 600, 700, 800).map {
            ResourceFont(R.font.inter, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it), FontVariation.Setting("opsz", optical.toFloat())))
        },
    ).also { interFamilies[optical] = it }
}

private val roundedFamily = FontFamily(
    ResourceFont(R.font.rounded_regular, FontWeight.Normal), ResourceFont(R.font.rounded_semibold, FontWeight.SemiBold), ResourceFont(R.font.rounded_bold, FontWeight.Bold),
)
private val monoFamily = FontFamily(ResourceFont(R.font.mono_regular, FontWeight.Normal), ResourceFont(R.font.mono_semibold, FontWeight.SemiBold))

/** SwiftUI's `Font`: `Font.body`, `Font.headline.bold()`, `Font.title3.countdownStyle()`. */
object Font {
    val largeTitle: TextStyle @Composable @ReadOnlyComposable get() = LocalFontTable.current[FontRole.LargeTitle]
    val title: TextStyle @Composable @ReadOnlyComposable get() = LocalFontTable.current[FontRole.Title]
    val title2: TextStyle @Composable @ReadOnlyComposable get() = LocalFontTable.current[FontRole.Title2]
    val title3: TextStyle @Composable @ReadOnlyComposable get() = LocalFontTable.current[FontRole.Title3]
    val headline: TextStyle @Composable @ReadOnlyComposable get() = LocalFontTable.current[FontRole.Headline]
    val body: TextStyle @Composable @ReadOnlyComposable get() = LocalFontTable.current[FontRole.Body]
    val callout: TextStyle @Composable @ReadOnlyComposable get() = LocalFontTable.current[FontRole.Callout]
    val subheadline: TextStyle @Composable @ReadOnlyComposable get() = LocalFontTable.current[FontRole.Subheadline]
    val footnote: TextStyle @Composable @ReadOnlyComposable get() = LocalFontTable.current[FontRole.Footnote]
    val caption: TextStyle @Composable @ReadOnlyComposable get() = LocalFontTable.current[FontRole.Caption]
    val caption2: TextStyle @Composable @ReadOnlyComposable get() = LocalFontTable.current[FontRole.Caption2]

    /** `.system(size:weight:)`: a fixed size that does not follow the text size setting. */
    @Composable @ReadOnlyComposable
    fun system(size: Dp, weight: FontWeight = FontWeight.Normal): TextStyle =
        LocalFontTable.current.make(size.value, size.value * 1.2f, weight)
}

/** The documented type scale (Typography.swift). */
object TypeScale {
    val currentLesson: TextStyle @Composable @ReadOnlyComposable get() = Font.title2.semibold()
    val rowTitle: TextStyle @Composable @ReadOnlyComposable get() = Font.headline
    val detail: TextStyle @Composable @ReadOnlyComposable get() = Font.body
    val metadata: TextStyle @Composable @ReadOnlyComposable get() = Font.footnote
}

fun TextStyle.weight(weight: FontWeight) = copy(fontWeight = weight)
fun TextStyle.regular() = weight(FontWeight.Normal)
fun TextStyle.medium() = weight(FontWeight.Medium)
fun TextStyle.semibold() = weight(FontWeight.SemiBold)
fun TextStyle.bold() = weight(FontWeight.Bold)
fun TextStyle.heavy() = weight(FontWeight.ExtraBold)
fun TextStyle.monospacedDigit() = copy(fontFeatureSettings = "tnum")
/** `design: .rounded`. Its digits all have one width. */
fun TextStyle.rounded() = copy(fontFamily = roundedFamily, letterSpacing = (-.01f).em)
fun TextStyle.monospaced() = copy(fontFamily = monoFamily, letterSpacing = 0.em)
/** Times and time ranges ("8:55 – 9:40"). */
fun TextStyle.timeStyle() = rounded()
/** Countdowns, period numbers and other numbers that lead a line. */
fun TextStyle.countdownStyle() = rounded().semibold()

/** `@ScaledMetric(relativeTo:)`: [base] at the default text size, growing with [relativeTo]. */
@Composable @ReadOnlyComposable
fun scaledMetric(base: Dp, relativeTo: FontRole = FontRole.Body): Dp =
    base * (relativeTo.size(LocalTraits.current.typeSize.scale) / relativeTo.sizes[3])

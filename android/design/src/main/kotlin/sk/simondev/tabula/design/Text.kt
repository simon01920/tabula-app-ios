package sk.simondev.tabula.design

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.VerticalAlignmentLine
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.logic.theme.keepingLastWords

/** Where a row's separator starts: at the title of a [Label], else at the first text (iOS does the same). */
internal val LabelTitleLeading = VerticalAlignmentLine(::minOf)
internal val TextLeading = VerticalAlignmentLine(::minOf)

/** False in section footers: iOS breaks them line by line. */
internal val LocalKeepsLastWords = staticCompositionLocalOf { true }
/** False inside badges: their letters are a picture, a separator does not start at them. */
internal val LocalMarksText = staticCompositionLocalOf { true }

/**
 * True on a PDF page: the letters stay the font's plain ones. Tabular digits and the raised colon of "8:00" are other glyphs, which a PDF reader
 * copies and searches as signs without a meaning.
 */
val LocalPlainGlyphs = staticCompositionLocalOf { false }

internal fun Modifier.marksLeading(line: VerticalAlignmentLine) = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height, mapOf(line to 0)) { placeable.place(0, 0) }
}

/**
 * SwiftUI `Text(verbatim:)`; for a catalog key pass `l10n("key")`. Font and colour come from the parent when not given.
 * [minScale] is `minimumScaleFactor`. [hyphenates]: for names in narrow places, see [DividedText].
 */
@Composable
fun Text(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    font: TextStyle = LocalFont.current,
    color: Color = Color.Unspecified,
    align: TextAlign = TextAlign.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    strikethrough: Boolean = false,
    minScale: Float = 1f,
    overflow: TextOverflow = TextOverflow.Ellipsis,
    hyphenates: Boolean = false,
) {
    if (hyphenates && maxLines > 1) return DividedText(text, modifier, font, color, align, maxLines, strikethrough, minScale, overflow)
    PlainText(text, modifier, font, color, align, maxLines, strikethrough, minScale, overflow)
}

/**
 * A word wider than the text is divided with a hyphen ("Mathe-matics"), as SwiftUI does; it shrinks (to [minScale]) only when the lines are not enough.
 * A word that Android cannot divide (a code, a language without patterns) shrinks until it fits.
 */
@Composable
private fun DividedText(
    text: AnnotatedString, modifier: Modifier, font: TextStyle, color: Color, align: TextAlign, maxLines: Int, strikethrough: Boolean, minScale: Float,
    overflow: TextOverflow,
) = BoxWithConstraints(modifier, propagateMinConstraints = true) {
    val width = constraints.maxWidth
    val measurer = rememberTextMeasurer()
    val locale = LocaleList(l10nContext.resources.configuration.locales.toLanguageTags())
    val fitted = remember(text, font, width, locale) {
        fun layout(text: AnnotatedString, style: TextStyle) = measurer.measure(text, style, constraints = Constraints(maxWidth = width))
        fun ends(style: TextStyle) = layout(text, style).run { List(lineCount) { getLineEnd(it) } }
        fun scales(first: Float, step: Float) = generateSequence(first) { it - step }.takeWhile { it > minScale }.plus(minScale)
        val words = text.text.split(' ', '\n').map(::AnnotatedString)
        fun breaksWord(style: TextStyle) = words.any { layout(it, style).lineCount > 1 }
        if (!breaksWord(font)) return@remember font
        // Compose does not count the hyphen: a line that is too wide by it would lose it.
        fun fitsWithHyphens(style: TextStyle) = ends(style).let { ends ->
            (listOf(0) + ends).zip(ends).all { (start, end) -> measurer.measure(text.text.substring(start, end).trimEnd() + "-", style, softWrap = false).size.width <= width }
        }
        // The same line ends as without hyphens: Android broke the word anywhere.
        scales(1f, .05f).map { font.copy(fontSize = font.fontSize * it, hyphens = Hyphens.Auto, localeList = locale) }
            .firstOrNull { ends(it) != ends(it.copy(hyphens = Hyphens.None)) && fitsWithHyphens(it) }?.let { return@remember it }
        val widest = words.maxOf { measurer.measure(it, font, softWrap = false).size.width }
        scales(width * .99f / widest, .01f).map { font.copy(fontSize = font.fontSize * it) }.firstOrNull { !breaksWord(it) } ?: font
    }
    val fits = remember(fitted, text, constraints) {
        measurer.measure(text, fitted, constraints = Constraints(maxWidth = width)).let { it.lineCount <= maxLines && it.size.height <= constraints.maxHeight }
    }
    PlainText(text, Modifier, fitted, color, align, maxLines, strikethrough, if (fits) 1f else minOf(1f, minScale * font.fontSize.value / fitted.fontSize.value), overflow)
}

@Composable
private fun PlainText(
    text: AnnotatedString, modifier: Modifier, font: TextStyle, color: Color, align: TextAlign, maxLines: Int, strikethrough: Boolean, minScale: Float,
    overflow: TextOverflow,
) {
    BasicText(
        text, if (LocalMarksText.current) modifier.marksLeading(TextLeading) else modifier,
        style = font.copy(
            color = color.takeOrElse { LocalContentColor.current }, textAlign = align,
            textDecoration = if (strikethrough) TextDecoration.LineThrough else null,
            fontFeatureSettings = if (LocalPlainGlyphs.current) "-calt" else font.fontFeatureSettings,
        ),
        maxLines = maxLines, overflow = overflow, softWrap = maxLines > 1,
        autoSize = if (minScale < 1f) TextAutoSize.StepBased(font.fontSize * minScale, font.fontSize, font.fontSize * .04f) else null,
    )
}

@Composable
fun Text(
    text: String,
    modifier: Modifier = Modifier,
    font: TextStyle = LocalFont.current,
    color: Color = Color.Unspecified,
    align: TextAlign = TextAlign.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    strikethrough: Boolean = false,
    minScale: Float = 1f,
    overflow: TextOverflow = TextOverflow.Ellipsis,
    hyphenates: Boolean = false,
) = Text(AnnotatedString(if (maxLines > 1 && LocalKeepsLastWords.current && !AdaptiveLayout.isStacked) keepingLastWords(text) else text), modifier, font, color, align, maxLines, strikethrough, minScale, overflow, hyphenates)

/** `.font(…)` and `.foregroundStyle(…)` on a container. */
@Composable
fun Styled(font: TextStyle = LocalFont.current, color: Color = LocalContentColor.current, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalFont provides font, LocalContentColor provides color, content = content)

/**
 * `Image(systemName:)`: [name] is the SF Symbol name. The size follows [font] like a symbol next to text; give [size] for
 * `.resizable().scaledToFit().frame(…)`. [label] is the TalkBack text; null = decorative.
 */
@Composable
fun Icon(
    name: String,
    modifier: Modifier = Modifier,
    font: TextStyle = LocalFont.current,
    color: Color = Color.Unspecified,
    label: String? = null,
    size: Dp? = null,
    scale: Float = 1f,
) {
    val painter = painterResource(iconTable[name] ?: R.drawable.ic_questionmark_square_dashed)
    val natural = with(LocalDensity.current) { painter.intrinsicSize.width.toDp() to painter.intrinsicSize.height.toDp() }
    // The drawings are made for 17pt text.
    val factor = with(LocalDensity.current) { font.fontSize.toDp().value } / 17f * scale
    Image(
        painter, label,
        if (size != null) modifier.size(size) else modifier.size(natural.first * factor, natural.second * factor),
        contentScale = ContentScale.Fit, colorFilter = ColorFilter.tint(color.takeOrElse { LocalContentColor.current }),
    )
}

@Composable
fun Icon(
    symbol: AppSymbol,
    modifier: Modifier = Modifier,
    font: TextStyle = LocalFont.current,
    color: Color = Color.Unspecified,
    label: String? = null,
    size: Dp? = null,
    scale: Float = 1f,
) = Icon(symbol.rawValue, modifier, font, color, label, size, scale)

/** `.labelStyle(…)`. [Adaptive]: the icon goes above the title at accessibility sizes. */
enum class LabelStyle { TitleAndIcon, Adaptive }

/**
 * SwiftUI `Label`. In a list the icon sits in a fixed column and takes the tint while the title keeps the text colour,
 * as on iOS; [color] colours both.
 */
@Composable
fun Label(
    title: String,
    icon: String,
    modifier: Modifier = Modifier,
    font: TextStyle = LocalFont.current,
    color: Color = Color.Unspecified,
    iconColor: Color = Color.Unspecified,
    style: LabelStyle = LabelStyle.TitleAndIcon,
    maxLines: Int = Int.MAX_VALUE,
) {
    val tint = if (iconColor.isSpecified) iconColor else if (color.isSpecified) color
        else if (LocalInRow.current && LocalContentColor.current == Color.primary) Color.ink else LocalContentColor.current
    Styled(font, color.takeOrElse { LocalContentColor.current }) {
        val scale = if (LocalInRow.current) 1f else .84f   // the drawings have the size of list icons
        Label(icon = { Icon(icon, color = tint, scale = scale) }, modifier = modifier, style = style) { Text(title, maxLines = maxLines) }
    }
}

@Composable
fun Label(
    title: String,
    symbol: AppSymbol,
    modifier: Modifier = Modifier,
    font: TextStyle = LocalFont.current,
    color: Color = Color.Unspecified,
    iconColor: Color = Color.Unspecified,
    style: LabelStyle = LabelStyle.TitleAndIcon,
    maxLines: Int = Int.MAX_VALUE,
) = Label(title, symbol.rawValue, modifier, font, color, iconColor, style, maxLines)

/** `Label { title } icon: { icon }`. */
@Composable
fun Label(
    icon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    style: LabelStyle = LabelStyle.TitleAndIcon,
    title: @Composable () -> Unit,
) {
    if (style == LabelStyle.Adaptive && LocalTraits.current.typeSize.isAccessibilitySize) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) { icon(); Box(Modifier.marksLeading(LabelTitleLeading)) { title() } }
        return
    }
    val inRow = LocalInRow.current
    Row(modifier, Arrangement.spacedBy(if (inRow) 16.dp else 8.dp), Alignment.CenterVertically) {
        // Icons are centred on one column; wide ones hang over it on both sides, so every title starts at the same x.
        Box(if (inRow) Modifier.width(minOf(scaledMetric(24.dp), 48.dp)).overhangs().wrapContentWidth(unbounded = true) else Modifier, Alignment.Center) { icon() }
        Box(Modifier.marksLeading(LabelTitleLeading)) { title() }
    }
}

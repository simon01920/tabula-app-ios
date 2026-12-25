package sk.simondev.tabula.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.model.SubjectSymbol
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.logic.theme.LessonTileStyle

/** A rounded square in the subject colour with its emoji or symbol, else its short name or initial. Decorative. */
@Composable
fun SubjectBadge(color: ColorValue, symbol: SubjectSymbol?, name: String, shortName: String?, modifier: Modifier = Modifier, size: Dp = 32.dp) {
    val style = LessonTileStyle.of(color)
    val shape = ContinuousShape(size * .28f)
    Box(
        modifier.clearAndSetSemantics {}.size(size).background(Color(style.background), shape)
            .then(if (style.needsOutline(LocalTraits.current.isDark)) Modifier.border(1.dp, Color.secondary.copy(alpha = .3f), shape) else Modifier),
        Alignment.Center,
    ) {
        CompositionLocalProvider(LocalMarksText provides false) {
            when (symbol) {
                is SubjectSymbol.Emoji -> Text(symbol.value, font = Font.system(size * .55f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Visible)
                is SubjectSymbol.SystemImage -> Icon(symbol.value, font = Font.system(size * .5f), color = Color(style.foreground))
                null -> Text(subjectFallbackLabel(name, shortName), Modifier.padding(2.dp), Font.system(size * .38f).bold(), Color(style.foreground), maxLines = 1, minScale = .5f)
            }
        }
    }
}

/** Short name, else the first character of the name. */
fun subjectFallbackLabel(name: String, shortName: String?): String {
    shortName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    if (name.isEmpty()) return ""
    val characters = java.text.BreakIterator.getCharacterInstance().apply { setText(name) }
    return name.substring(0, characters.next())
}

/** `LessonStatusBadge`: icon + word in an outlined capsule; readable on any tile colour. */
@Composable
fun LessonStatusBadge(title: String, symbol: String, tint: Color, modifier: Modifier = Modifier) =
    Chip(title, modifier.border(1.5.dp, tint, CapsuleShape), symbol, fill = if (LocalTraits.current.isDark) Color(0xF02C2C2E) else Color(0xF0F6F6F6))

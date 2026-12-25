package sk.simondev.tabula.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em

enum class NowMarkerSize { Small, Regular }

/** The highlighter "Now" marker: the one bold element of the identity. The word carries the meaning, not the yellow. */
@Composable
fun NowMarker(modifier: Modifier = Modifier, size: NowMarkerSize = NowMarkerSize.Regular, label: String = l10n("now.marker")) {
    val small = size == NowMarkerSize.Small
    Box(
        modifier.clearAndSetSemantics { contentDescription = label }.background(Color.highlighter, HighlighterStroke)
            .padding(horizontal = if (small) 6.dp else 9.dp, vertical = if (small) 1.dp else 3.dp),
    ) {
        Text(label.uppercase(l10nContext.resources.configuration.locales[0]), font = (if (small) Font.caption else Font.subheadline).heavy().copy(letterSpacing = .035.em), color = Color.onHighlighter, maxLines = 1)
    }
}

/** One pass of a chisel-tip marker: softly rounded, slightly slanted ends and a faint wave along the edges. */
object HighlighterStroke : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val w = size.width; val h = size.height
        val slant = minOf(h * .25f, w * .08f); val wave = h * .06f; val cap = minOf(h * .45f, w * .2f)
        return Outline.Generic(Path().apply {
            moveTo(slant + cap * .3f, wave)
            cubicTo(w * .35f, -wave, w * .65f, wave * 2, w - cap * .3f, 0f)
            cubicTo(w + cap * .2f, h * .2f, w - slant + cap * .2f, h - h * .15f, w - slant, h - wave)
            cubicTo(w * .65f, h + wave, w * .35f, h - wave * 2, cap * .3f, h)
            cubicTo(-cap * .2f, h - h * .2f, slant - cap * .2f, h * .15f, slant + cap * .3f, wave)
            close()
        })
    }
}

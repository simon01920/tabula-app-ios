package sk.simondev.tabula.appshell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import sk.simondev.tabula.design.Color
import sk.simondev.tabula.design.ContinuousShape
import sk.simondev.tabula.logic.theme.DesignTokens
import sk.simondev.tabula.design.Font
import sk.simondev.tabula.design.LocalTraits
import sk.simondev.tabula.design.Text
import sk.simondev.tabula.design.bold
import sk.simondev.tabula.design.highlighter
import sk.simondev.tabula.design.ink
import sk.simondev.tabula.design.l10n
import sk.simondev.tabula.design.systemBackground
import sk.simondev.tabula.logic.launch.LaunchHold

/** The icon's mark and the name while the store loads. The system splash (`drawable/launch_mark`) shows the same mark at the same place. */
@Composable
fun LaunchView(onSwipeFinished: () -> Unit = {}) {
    val reduceMotion = LocalTraits.current.reduceMotion
    LaunchedEffect(Unit) { delay(LaunchHold.holdDuration(reduceMotion)); onSwipeFinished() }
    val loading = l10n("shell.loading")
    Column(
        Modifier.fillMaxSize().background(Color.systemBackground).clearAndSetSemantics { contentDescription = loading },
        Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        LaunchMark(animated = !reduceMotion)
        Text(l10n("launch.wordmark"), font = Font.title.bold(), color = Color.ink)
    }
}

/** Opacities of the three lessons, now → later. */
private val fade = listOf(1f, .66f, .36f)

/** 96 dp; all lengths below are those of the 1024-unit icon. */
@Composable
private fun LaunchMark(animated: Boolean) {
    val swipe = remember { Animatable(if (animated) .01f else 1f) }
    val tiles = remember { fade.map { Animatable(it) } }
    if (animated) LaunchedEffect(Unit) {
        launch { swipe.animateTo(1f, tween(300, easing = CubicBezierEasing(0f, 0f, .58f, 1f))) }
        // One lesson after the other lights up.
        var lit = 0
        while (true) {
            tiles.mapIndexed { i, tile -> launch { tile.animateTo(if (i == lit) 1f else fade[2], tween(350, 150)) } }.joinAll()
            lit = (lit + 1) % 3
        }
    }
    val highlighter = Color.highlighter
    Box(Modifier.size(96.dp).background(Color(DesignTokens.ink.light), ContinuousShape(96.dp * .2237f))) {
        Canvas(Modifier.fillMaxSize()) {
            val s = size.width / 1024
            val radius = CornerRadius(32 * s)
            tiles.forEachIndexed { i, tile -> drawRoundRect(Color.White, Offset(394 * s, (402 + 148 * i) * s), Size(236 * s, 118 * s), radius, alpha = tile.value) }
            // The chisel-cut highlighter: a rounded rectangle, sheared and tilted, swiping in from its leading edge.
            val w = 620 * s; val h = 170 * s
            withTransform({
                translate(520 * s - w / 2, 287 * s - h / 2)
                rotate(-3f, Offset(w / 2, h / 2))
                scale(swipe.value, 1f, Offset(0f, h / 2))
                val shear = -28f / 106
                transform(Matrix().apply { values[Matrix.SkewX] = shear; values[Matrix.TranslateX] = -shear * h / 2 })
            }) { drawRoundRect(highlighter, size = Size(w, h), cornerRadius = radius) }
        }
    }
}

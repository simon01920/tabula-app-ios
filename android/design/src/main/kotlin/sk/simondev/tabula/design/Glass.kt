package sk.simondev.tabula.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.glass.ContinuousRoundedCornerShape
import dev.chrisbanes.haze.glass.GlassStyle
import dev.chrisbanes.haze.glass.OpticalSizeValue
import dev.chrisbanes.haze.glass.hazeGlass

/** What glass refracts: the content of the page, of the tab or of the whole window, set by the containers. */
val LocalGlassSource = compositionLocalOf<HazeState?> { null }

/** Glass on a bar that already covers scrolled content: denser, so no sharp letters shine through. */
/** Inside `NavigationPage(bottomBar = …)`. */
internal val LocalOnBottomBar = compositionLocalOf { false }
internal val LocalGlassOnBar = compositionLocalOf { false }

/** `RoundedRectangle(cornerRadius:style: .continuous)`. */
fun ContinuousShape(radius: Dp) = ContinuousRoundedCornerShape(radius)
/** `Capsule()`. */
val CapsuleShape = ContinuousRoundedCornerShape(50)

/**
 * Liquid Glass (`.glassEffect(.regular, in:)`) over [LocalGlassSource]. Without a source, or with increased contrast
 * (Android has no Reduce Transparency switch), it is a solid surface with an outline.
 */
@Composable
fun Modifier.glass(shape: ContinuousRoundedCornerShape = CapsuleShape, tint: Color = Color.Unspecified): Modifier {
    val traits = LocalTraits.current
    val source = LocalGlassSource.current
    val shadowed = dropShadow(shape, Shadow(radius = 11.dp, color = Color.Black, offset = DpOffset(0.dp, 4.dp), alpha = if (traits.isDark) .16f else .05f))
    if (source == null || traits.increasedContrast) {
        val solid = if (tint != Color.Unspecified) tint else if (traits.isDark) Color(0xFF2C2C2E) else Color.White
        return shadowed.background(solid, shape).border(if (traits.increasedContrast) 1.5.dp else .5.dp, Color.tertiary, shape)
    }
    val dense = LocalGlassOnBar.current
    val style = remember(traits.isDark, shape, tint, dense) {
        GlassStyle.regular.then {
            shape(shape)
            backgroundColor(if (traits.isDark) Color(0xFF1C1C1E) else Color.White)
            tint(if (tint != Color.Unspecified) tint else if (traits.isDark) Color(if (dense) 0xE03A3A3E else 0xA63A3A3E) else Color(if (dense) 0xE0FCFCFF else 0x80FCFCFF))
            edgeOutline(if (traits.isDark) Color.White.copy(alpha = .14f) else Color.Black.copy(alpha = .22f), .5.dp, .45f)
            optics { copy(blurRadius = OpticalSizeValue.Fixed(5.dp)) }
        }
    }
    return shadowed.hazeGlass(HazeInput.Backdrop(source), style)
}

/** The blurred material behind a bar when content scrolls under it. */
@Composable
internal fun Modifier.barMaterial(page: Color): Modifier {
    val source = LocalGlassSource.current
    if (source == null || LocalTraits.current.increasedContrast) return background(page)
    val style = remember(page) {
        HazeBlurStyle { blurRadius(12.dp); noiseFactor(0f); backgroundColor(page); colorEffects(listOf(HazeColorEffect.tint(page.copy(alpha = .8f)))) }
    }
    return hazeBlur(HazeInput.Sources(source), style)
}

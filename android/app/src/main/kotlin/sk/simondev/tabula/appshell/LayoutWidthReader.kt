package sk.simondev.tabula.appshell

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.design.AdaptiveLayout
import sk.simondev.tabula.design.LocalSafeArea
import sk.simondev.tabula.logic.components.LayoutWidth

/** The width class of the enclosing tab (`compact` elsewhere, e.g. in sheets). */
val LocalLayoutWidth = compositionLocalOf { LayoutWidth.compact }
/** The measured width behind it, without the space the camera cutout takes at the sides. */
val LocalLayoutContainerWidth = compositionLocalOf { 0.dp }

/** `.readsLayoutWidth()`: measures itself and tells its content how much room there is. */
@Composable
fun ReadsLayoutWidth(content: @Composable () -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val safe = LocalSafeArea.current
    val width: Dp = maxWidth - safe.start - safe.end
    // Android's window size classes: 600 dp wide and 480 dp high count as regular, so a landscape phone stays compact.
    val layout = LayoutWidth.of(width.value.toDouble(), maxWidth >= 600.dp, maxHeight >= 480.dp, AdaptiveLayout.isStacked)
    CompositionLocalProvider(LocalLayoutWidth provides layout, LocalLayoutContainerWidth provides width, content = content)
}

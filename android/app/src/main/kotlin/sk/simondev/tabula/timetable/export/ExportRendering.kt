package sk.simondev.tabula.timetable.export

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import sk.simondev.tabula.design.LocalSafeArea

/** True while a timetable view is drawn on an export page. */
val LocalIsExportRendering = compositionLocalOf { false }
/** On an export page: the height [ExportAwareScroll] has for its content (null on screen). */
val LocalExportAvailableHeight = compositionLocalOf<Dp?> { null }

/** A vertical scroll view whose content ends above the tab bar; on an export page plain content that may read the height left. */
@Composable
fun ExportAwareScroll(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    if (LocalIsExportRendering.current) BoxWithConstraints(modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalExportAvailableHeight provides maxHeight) { Column(content = content) }
    } else Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = LocalSafeArea.current.bottom), content = content)
}

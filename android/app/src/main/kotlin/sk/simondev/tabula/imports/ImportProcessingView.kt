package sk.simondev.tabula.imports

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.design.*

/** The steps of the import, in order. */
enum class ImportStep {
    reading, finding, understanding;

    val titleKey: String get() = "import.step.$name"
}

/**
 * The picture the import reads and three real steps, each done / running / waiting as the pipeline reaches it: no timer, no fake waiting. Cancel
 * belongs to `PhotoImportView`.
 */
@Composable
fun ImportProcessingView(image: Bitmap?, step: ImportStep) = ScrollView(contentPadding = PaddingValues(20.dp, 24.dp), spacing = 28.dp) {
    if (image != null) {
        val shape = ContinuousShape(12.dp)
        Box(Modifier.shadow(12.dp, shape, ambientColor = Color.Black.copy(alpha = .3f), spotColor = Color.Black.copy(alpha = .3f)).clip(shape).background(Surface.page).border(1.dp, Color.separator, shape).fillMaxWidth(), Alignment.Center) {
            Image(image.asImageBitmap(), l10n("import.image.a11y"), Modifier.heightIn(max = 260.dp))
        }
    }
    Column(
        // `.background.secondary`: the page's grey in light, one step up in dark.
        Modifier.fillMaxWidth().background(if (LocalTraits.current.isDark) Surface.card else Surface.page, ContinuousShape(16.dp)).padding(20.dp),
        Arrangement.spacedBy(18.dp),
    ) { for (item in ImportStep.entries) StepRow(item, step) }
    Label(l10n("import.processing.footer"), "lock.iphone", font = Font.footnote, color = Color.secondary)
}

@Composable
private fun StepRow(item: ImportStep, current: ImportStep) {
    val state = l10n(if (item < current) "import.step.done" else if (item == current) "import.step.running" else "import.step.waiting")
    Row(
        Modifier.semantics(mergeDescendants = true) {
            stateDescription = state
            if (item == current) liveRegion = LiveRegionMode.Polite
        },
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Box(Modifier.size(28.dp).clearAndSetSemantics {}, Alignment.Center) {
            when {
                item < current -> Icon("checkmark.circle.fill", font = Font.title3, color = Color.ink)
                item == current -> ProgressView()
                else -> Icon("circle", font = Font.title3, color = Color.tertiary)
            }
        }
        Text(l10n(item.titleKey), font = if (item == current) Font.body.semibold() else Font.body, color = if (item > current) Color.secondary else Color.primary)
    }
}

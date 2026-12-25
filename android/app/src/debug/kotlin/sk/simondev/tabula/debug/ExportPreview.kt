package sk.simondev.tabula.debug

import android.graphics.Bitmap
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.logic.export.ExportView
import sk.simondev.tabula.timetable.export.ExportPrintJob
import java.io.File

/**
 * Route `export.preview`: the current week as the grid, drawn by the real export path and shown as the picture an export would hold. Every kind of
 * page is also written to `files/export-preview` in the app's external folder.
 */
@Composable
internal fun ExportPreviewRoute() {
    val services = LocalServices.current
    val model = services.model
    val activity = LocalActivity.current
    val timetable = model.activeTimetable
    val resolver = timetable?.let { model.resolver(it.id) }
    var image by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(timetable?.id, resolver != null) {
        if (timetable == null || resolver == null || activity == null) return@LaunchedEffect
        val week = resolver.context.startOfWeek(model.today)
        fun job(view: ExportView, vararg days: Int) = ExportPrintJob(activity, services, timetable, resolver, view, days.map { week.adding(days = it) })
        image = job(ExportView.grid, 0).bitmap()
        val folder = File(activity.getExternalFilesDir(null), "export-preview").apply { mkdirs() }
        for (view in ExportView.entries) {
            job(view, 0, 7).writePDF(File(folder, "$view.pdf"))
            job(view, 0).writePNG(File(folder, "$view.png"))
        }
    }
    val shown = image
    if (shown != null) ScrollView(contentPadding = PaddingValues(8.dp)) { Image(shown.asImageBitmap(), null, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth) }
    else ContentUnavailableView(l10n("timetable.route.nothingToShow"), "tray")
}

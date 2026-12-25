package sk.simondev.tabula.imports

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.timetable.shared.plainButton
import java.io.File

/**
 * Google's document scanner (perspective-corrected pages; it asks for the camera itself), or null on a device without Play services. The returned
 * function opens it; [onScan] gets the first page (a timetable is one page), [onFailure] is called when it cannot start.
 */
@Composable
fun rememberDocumentScanner(onScan: (Uri) -> Unit, onFailure: () -> Unit): (() -> Unit)? {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) GmsDocumentScanningResult.fromActivityResultIntent(result.data)?.pages?.firstOrNull()?.let { onScan(it.imageUri) }
    }
    val isSupported = remember { GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS }
    if (!isSupported || activity == null) return null
    return {
        val options = GmsDocumentScannerOptions.Builder().setPageLimit(1).setGalleryImportAllowed(false)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG).setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_BASE).build()
        GmsDocumentScanning.getClient(options).getStartScanIntent(activity)
            .addOnSuccessListener(activity) { launcher.launch(IntentSenderRequest.Builder(it).build()) }
            .addOnFailureListener(activity) { onFailure() }
    }
}

/** "Which page has the timetable?" for a multi-page PDF: a grid of page previews, each rendered when its cell appears. */
@Composable
fun ImportPDFPagePicker(pdf: File, pageCount: Int, onPick: (Int) -> Unit) {
    val renderer = appModel.renderer
    val safe = LocalSafeArea.current
    LazyVerticalGrid(
        GridCells.Adaptive(140.dp), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(safe.start + 16.dp, safe.top + 16.dp, safe.end + 16.dp, safe.bottom + 16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items((0 until pageCount).toList()) { index ->
            val label = renderer.format("import.pdf.page", index + 1)
            Column(Modifier.plainButton(label, null) { onPick(index) }, Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
                PDFPagePreview(pdf, index)
                Text(label, font = Font.footnote, color = Color.secondary)
            }
        }
    }
}

/** One page preview: a spinner until rendered, then the page, or a page symbol when it cannot be drawn (it stays selectable). */
@Composable
private fun PDFPagePreview(pdf: File, index: Int) {
    var image by remember { mutableStateOf<Bitmap?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(pdf, index) {
        image = ImportImageLoader.render(pdf, index, longSide = 600)
        failed = image == null
    }
    val shape = ContinuousShape(6.dp)
    val frame = Modifier.clip(shape).background(Color.White).border(1.dp, Color.separator, shape)
    val page = image
    if (page != null) Image(page.asImageBitmap(), null, frame.heightIn(max = 200.dp), contentScale = ContentScale.Fit)
    else Box(frame.size(140.dp, 190.dp), Alignment.Center) {
        if (failed) Icon("doc", font = Font.largeTitle, color = Color.Gray) else ProgressView()
    }
}

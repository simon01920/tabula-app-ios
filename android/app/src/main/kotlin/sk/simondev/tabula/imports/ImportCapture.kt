package sk.simondev.tabula.imports

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.core.content.FileProvider
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.timetable.shared.plainButton
import java.io.File

/** The one photo of the camera app, deleted once read. */
internal fun cameraPhoto(context: Context) = File(context.cacheDir, "camera/timetable.jpg")

/**
 * Opens the phone's own camera app; null on a device without one. [onPhoto] gets the picture: read it, then delete it. [onDenied]: no camera
 * permission. [onFailure]: the camera app did not start.
 */
@Composable
fun rememberCamera(onPhoto: (File) -> Unit, onDenied: () -> Unit, onFailure: () -> Unit): (() -> Unit)? {
    val context = LocalContext.current
    val photo = cameraPhoto(context)
    var isOpen by remember { mutableStateOf(false) }   // a quick second tap must not open the camera twice
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        isOpen = false
        if (taken) onPhoto(photo) else photo.delete()
    }
    // The camera app needs no permission of ours, but Android refuses to start it for an app that declares CAMERA (for QR codes) without having it.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) {
            isOpen = false
            return@rememberLauncherForActivityResult onDenied()
        }
        photo.delete()
        photo.parentFile?.mkdirs()
        try {
            camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", photo))
        } catch (_: ActivityNotFoundException) {
            isOpen = false
            onFailure()
        }
    }
    val hasCameraApp = remember { Intent(MediaStore.ACTION_IMAGE_CAPTURE).resolveActivity(context.packageManager) != null }
    return if (hasCameraApp) ({ if (!isOpen) { isOpen = true; permission.launch(Manifest.permission.CAMERA) } }) else null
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

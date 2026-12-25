package sk.simondev.tabula.sharing

import android.graphics.Bitmap
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutionException

object QRScanning {
    internal fun scanner(): BarcodeScanner = BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build())

    /** The texts of the QR codes in [image] (empty when there is none). */
    suspend fun payloads(image: Bitmap): List<String> = withContext(Dispatchers.Default) {
        scanner().use { scanner ->
            try {
                Tasks.await(scanner.process(InputImage.fromBitmap(image, 0))).mapNotNull { it.rawValue }
            } catch (_: ExecutionException) {
                emptyList()
            }
        }
    }
}

/** The live camera; the permission is granted. [onPayload] gets the text of the QR code in view, [onUnavailable] fires when the camera cannot run. */
@Composable
fun QRScannerView(onPayload: (String) -> Unit, onUnavailable: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val payload by rememberUpdatedState(onPayload)
    val unavailable by rememberUpdatedState(onUnavailable)
    var request by remember { mutableStateOf<SurfaceRequest?>(null) }
    LaunchedEffect(owner) {
        val executor = context.mainExecutor
        val scanner = QRScanning.scanner()
        val preview = Preview.Builder().build().apply { setSurfaceProvider(executor) { request = it } }
        // A long inline link is a dense code (177 modules a side): the default 640 × 480 cannot show it.
        val resolution = ResolutionSelector.Builder()
            .setResolutionStrategy(ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
        val analysis = ImageAnalysis.Builder().setResolutionSelector(resolution).build().apply {
            setAnalyzer(executor) { frame -> read(frame, scanner) { payload(it) } }
        }
        var provider: ProcessCameraProvider? = null
        try {
            provider = ProcessCameraProvider.awaitInstance(context)
            val selector = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
            provider.bindToLifecycle(owner, selector, preview, analysis)
            awaitCancellation()
        } catch (error: Exception) { // no camera, or it is in use or disabled
            if (error is kotlinx.coroutines.CancellationException) throw error
            unavailable()
        } finally {
            provider?.unbind(preview, analysis)
            scanner.close()
        }
    }
    Box(modifier.fillMaxSize().background(Color.Black)) { request?.let { CameraXViewfinder(it, Modifier.fillMaxSize()) } }
}

@OptIn(ExperimentalGetImage::class)
private fun read(frame: ImageProxy, scanner: BarcodeScanner, onPayload: (String) -> Unit) {
    val image = frame.image ?: return frame.close()
    scanner.process(InputImage.fromMediaImage(image, frame.imageInfo.rotationDegrees))
        .addOnSuccessListener { codes -> codes.firstNotNullOfOrNull { it.rawValue }?.let(onPayload) }
        .addOnCompleteListener { frame.close() }
}

package sk.simondev.tabula.imports

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

/** A picked PDF: damaged (or no PDF), password-protected, or its page count. */
sealed interface PDFInspection {
    data object Unreadable : PDFInspection
    data object Locked : PDFInspection
    data class Pages(val count: Int) : PDFInspection
}

/** Every source of the import ends as one upright, opaque picture of at most [maxPixels] on the long side. */
object ImportImageLoader {
    /** Text recognition reads table text well at this size; larger photos only cost memory and time. */
    const val maxPixels = 3000

    /** The picture behind [uri], decoded straight to at most [maxPixels] (never the full-size bitmap), upright, on white; null when it is no image. */
    suspend fun image(resolver: ContentResolver, uri: Uri): Bitmap? = decode { ImageDecoder.createSource(resolver, uri) }

    internal suspend fun decode(source: () -> ImageDecoder.Source): Bitmap? = withContext(Dispatchers.IO) {
        try {
            // The decoder applies the photo's orientation.
            val bitmap = ImageDecoder.decodeBitmap(source()) { decoder, info, _ ->
                val factor = minOf(1.0, maxPixels.toDouble() / maxOf(info.size.width, info.size.height))
                decoder.setTargetSize(maxOf(1, (info.size.width * factor).roundToInt()), maxOf(1, (info.size.height * factor).roundToInt()))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            if (bitmap.hasAlpha()) onWhite(bitmap.width, bitmap.height).also { android.graphics.Canvas(it).drawBitmap(bitmap, 0f, 0f, null) } else bitmap
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) { // the grant to read the file is gone
            null
        }
    }

    /** Copies the picked file next to the other temporary files (a provider's stream cannot be searched, a PDF needs that); null when unreadable. */
    suspend fun copyPicked(context: Context, uri: Uri): File? = withContext(Dispatchers.IO) {
        val file = File.createTempFile("import-", ".pdf", context.cacheDir)
        try {
            checkNotNull(context.contentResolver.openInputStream(uri)).use { input -> file.outputStream().use(input::copyTo) }
            file
        } catch (_: Exception) { // providers throw all kinds
            file.delete()
            null
        }
    }

    suspend fun inspect(pdf: File): PDFInspection = withContext(Dispatchers.IO) {
        try {
            open(pdf).use { if (it.pageCount > 0) PDFInspection.Pages(it.pageCount) else PDFInspection.Unreadable }
        } catch (_: SecurityException) {
            PDFInspection.Locked
        } catch (_: IOException) {
            PDFInspection.Unreadable
        }
    }

    /** Page [index] of [pdf] on white, [longSide] pixels on its long side; null when it cannot be drawn. */
    suspend fun render(pdf: File, index: Int, longSide: Int = maxPixels): Bitmap? = withContext(Dispatchers.IO) {
        try {
            open(pdf).use { document ->
                document.openPage(index).use { page ->
                    val factor = longSide.toFloat() / maxOf(page.width, page.height)
                    val bitmap = onWhite(maxOf(1, (page.width * factor).roundToInt()), maxOf(1, (page.height * factor).roundToInt()))
                    page.render(bitmap, null, Matrix().apply { setScale(factor, factor) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
            }
        } catch (_: SecurityException) {
            null
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) { // no such page
            null
        }
    }

    private fun open(pdf: File): PdfRenderer {
        val descriptor = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            return PdfRenderer(descriptor)
        } catch (error: Exception) {
            descriptor.close()
            throw error
        }
    }

    private fun onWhite(width: Int, height: Int) = createBitmap(width, height).apply { eraseColor(Color.WHITE) }
}

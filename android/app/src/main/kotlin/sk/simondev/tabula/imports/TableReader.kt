package sk.simondev.tabula.imports

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.core.graphics.scale
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.imports.*
import sk.simondev.tabula.logic.imports.OCRReading
import sk.simondev.tabula.logic.imports.OCRWord
import java.util.concurrent.ExecutionException
import kotlin.math.roundToInt

/**
 * The text recognition of the photo import (Swift `VisionTableReader`): one upright picture in, one [RecognizedTable] out.
 *   1. ML Kit with the Latin model shipped in the app (nothing leaves the device) → words and lines, once over the page and once per quarter
 *      ([OCRTiles]: small codes need the zoom).
 *   2. [CellRegions] finds the cell around every line in the pixels.
 */
object TableReader {
    class NothingFound : Exception()

    /** Reads [image]. Throws [NothingFound] when there is no text. */
    suspend fun read(image: Bitmap): RecognizedTable = withContext(Dispatchers.Default) {
        val readings = readings(image)
        val lines = OCRTiles.merge(readings.first().second.recognizedLines(), readings.drop(1).map { (area, reading) -> area to reading.recognizedLines() })
        if (lines.isEmpty()) throw NothingFound()
        val table = RecognizedTable(pageWidth = image.width.toDouble(), pageHeight = image.height.toDouble(), lines = lines)
        ensureActive()
        pixels(image)?.let { CellRegions.attach(table, it) } ?: table
    }

    /** What the recogniser sees in the whole page (first) and in each quarter. */
    internal suspend fun readings(image: Bitmap): List<Pair<NormalizedRect, OCRReading>> = withContext(Dispatchers.Default) {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).use { recognizer ->
            fun words(bitmap: Bitmap): OCRReading {
                val text = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)))
                val lines = text.textBlocks.flatMap { it.lines }.map { line ->
                    line.elements.mapNotNull { element -> element.boundingBox?.let { OCRWord(element.text, normalised(it, bitmap), element.confidence.toDouble()) } }
                }
                return OCRReading(bitmap.width, bitmap.height, lines)
            }
            val page = NormalizedRect(0.0, 0.0, 1.0, 1.0)
            val quarters = OCRTiles.quarters.mapNotNull { area ->
                ensureActive()
                val x = (area.x * image.width).toInt()
                val y = (area.y * image.height).toInt()
                val width = minOf((area.width * image.width).roundToInt(), image.width - x)
                val height = minOf((area.height * image.height).roundToInt(), image.height - y)
                // A quarter that cannot be read is no reason to lose the page.
                try {
                    area to words(Bitmap.createBitmap(image, x, y, width, height))
                } catch (_: ExecutionException) {
                    null
                } catch (_: IllegalArgumentException) { // too small to read
                    null
                }
            }
            listOf(page to words(image)) + quarters
        }
    }

    private fun normalised(box: Rect, bitmap: Bitmap) = NormalizedRect(
        box.left.toDouble() / bitmap.width, box.top.toDouble() / bitmap.height, box.width().toDouble() / bitmap.width, box.height().toDouble() / bitmap.height,
    )

    /** The picture at [CellRegions.workingSide] as RGB bytes. */
    internal fun pixels(image: Bitmap): ImportPixels? {
        val factor = minOf(1.0, CellRegions.workingSide.toDouble() / maxOf(image.width, image.height))
        val width = (image.width * factor).roundToInt()
        val height = (image.height * factor).roundToInt()
        if (width < 3 || height < 3) return null
        val argb = IntArray(width * height)
        image.scale(width, height).getPixels(argb, 0, width, 0, 0, width, height)
        val rgb = ByteArray(argb.size * 3)
        for ((index, pixel) in argb.withIndex()) {
            rgb[index * 3] = (pixel shr 16).toByte()
            rgb[index * 3 + 1] = (pixel shr 8).toByte()
            rgb[index * 3 + 2] = pixel.toByte()
        }
        return ImportPixels.of(width, height, rgb)
    }
}

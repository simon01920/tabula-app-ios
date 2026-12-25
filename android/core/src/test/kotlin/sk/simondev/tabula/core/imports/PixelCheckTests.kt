package sk.simondev.tabula.core.imports

import java.io.File
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import sk.simondev.tabula.core.Golden
import sk.simondev.tabula.core.support.TabulaJSON

/**
 * Compares cell finding on the real pictures with Swift. The pixels are too large to commit:
 * `py -3 scripts/import-images.py --ppm <dir>`, `run.sh cells <dir>`, then `TABULA_PPM=<dir> bash android/gw :core:test`.
 */
@EnabledIfEnvironmentVariable(named = "TABULA_PPM", matches = ".+")
class PixelCheckTests {
    @Test fun cellsOfRealPicturesEqualSwift() {
        val pictures = File(System.getenv("TABULA_PPM")).listFiles { file -> file.extension == "ppm" }!!.sorted()
        assertTrue(pictures.isNotEmpty())
        for (file in pictures) {
            val name = file.nameWithoutExtension
            val table = TabulaJSON.decode(RecognizedTable, File(Golden.fixtures, "import-images/ocr/$name.json").readBytes())
            val pixels = ppm(file.readBytes())
            val start = System.nanoTime()
            val attached = CellRegions.attach(table, pixels)
            println("PIXELS $name ${pixels.width}x${pixels.height} ${(System.nanoTime() - start) / 1_000_000} ms")
            val language = name.split('-').firstOrNull { it.length == 2 }
            val candidate = TimetableImportParser.parse(attached, ImportParserOptions(language = language))
            Golden.assertLines(File(file.parentFile, "$name.cells.txt").readText().split("\n"), Golden.cells(attached).plus(Golden.candidate(candidate)).joinToString("\n").split("\n"), name)
        }
    }

    /** P6: three numbers, one whitespace byte, then the pixels. */
    private fun ppm(data: ByteArray): ImportPixels {
        var index = 2
        val fields = List(3) {
            while (data[index] <= 32) index++
            var value = 0
            while (data[index] > 32) value = value * 10 + (data[index++] - 48)
            value
        }
        return ImportPixels.of(fields[0], fields[1], data.copyOfRange(index + 1, data.size))!!
    }
}

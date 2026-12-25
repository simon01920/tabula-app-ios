package sk.simondev.tabula.core.imports

import java.io.File
import java.text.Normalizer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Golden
import sk.simondev.tabula.core.support.Decode
import sk.simondev.tabula.core.support.TabulaJSON

class ImportGoldenTests {
    @Test fun ocrFixturesParseAsInSwift() {
        val golden = Golden.sections("import.json")
        assertEquals(21, golden.size)
        for ((name, expected) in golden) {
            val table = TabulaJSON.decode(RecognizedTable, File(Golden.fixtures, "import-images/ocr/$name.json").readBytes())
            val language = name.split('-').firstOrNull { it.length == 2 }
            Golden.assertLines(expected, Golden.candidate(TimetableImportParser.parse(table, ImportParserOptions(language = language))), name)
        }
    }

    /** Random tables; `TABULA_FUZZ=<file>` runs a longer list made with `run.sh fuzz`. */
    @Test fun randomTablesParseAsInSwift() {
        val cases = System.getenv("TABULA_FUZZ")?.let { TabulaJSON.decode(Decode.map(Decode.list(Decode.string)), File(it).readBytes()) }
            ?: Golden.sections("import-fuzz.json")
        assertTrue(cases.size >= 120)
        val failures = ArrayList<String>()
        for ((name, lines) in cases) {
            val table = TabulaJSON.decode(RecognizedTable, lines[0].toByteArray())
            val known = if (name.toInt() % 3 == 0) listOf("Matematika", "Fyzika", "Anglický jazyk") else emptyList()
            val actual = Golden.candidate(TimetableImportParser.parse(table, ImportParserOptions(knownSubjects = known)))
            val expected = lines.drop(1).map { Normalizer.normalize(it, Normalizer.Form.NFC) } // equal to Swift
            if (actual != expected) failures += "$name\n  want ${(expected - actual.toSet()).take(3)}\n  got  ${(actual - expected.toSet()).take(3)}"
        }
        assertEquals("", failures.take(12).joinToString("\n"), "${failures.size} of ${cases.size} differ")
    }
}

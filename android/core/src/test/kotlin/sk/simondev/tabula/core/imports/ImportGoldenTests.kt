package sk.simondev.tabula.core.imports

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Golden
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
}

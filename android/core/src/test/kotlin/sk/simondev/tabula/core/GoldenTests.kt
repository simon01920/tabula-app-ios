package sk.simondev.tabula.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.model.TabulaDatabase
import java.io.File

/** `android/golden/` is the output of the real Swift engine: our bytes must equal it. */
class GoldenTests {
    private val files = File(System.getProperty("tabula.repo"), "android/golden").listFiles()!!.sorted()

    @Test fun databasesReencodeToTheSameBytes() {
        val databases = files.filter { it.name.endsWith(".database.json") }
        assertEquals(true, databases.isNotEmpty())
        for (file in databases) {
            val expected = file.readText().trimEnd('\n')
            assertEquals(expected, String(TabulaDatabase.decode(file.readBytes()).encoded()), file.name)
        }
    }
}

package sk.simondev.tabula.core

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.model.isValid
import sk.simondev.tabula.core.sync.BackupArchive

/** `android/golden/` is the output of the real Swift engine: our bytes must equal it. */
class GoldenTests {
    private val files = RepositoryFile.file("android/golden").listFiles()!!.sorted()

    @Test fun databasesReencodeToTheSameBytes() {
        val databases = files.filter { it.name.endsWith(".database.json") }
        expect(databases.isNotEmpty())
        for (file in databases) {
            val database = TabulaDatabase.decode(file.readBytes())
            String(database.encoded()) shouldBe file.readText().trimEnd('\n')
            expect(database.isValid, file.name)
        }
    }

    /** Pretty printing, manifest and checksum of a Swift backup file, byte for byte. */
    @Test fun backupsAreRebuiltByteForByte() {
        val backups = files.filter { it.name.endsWith(".tabulabackup") }
        expect(backups.isNotEmpty())
        for (file in backups) {
            val archive = BackupArchive.decode(file.readBytes())
            val rebuilt = BackupArchive.make(from = archive.database(), createdAt = archive.manifest.createdAt)
            assertArrayEquals(file.readBytes(), rebuilt.encoded(), file.name)
        }
    }
}

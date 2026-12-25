package sk.simondev.tabula.core.sync

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.json
import sk.simondev.tabula.core.Fixture.roundTrip
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.SyncFixture.at

class TabulaSHA256Tests {
    @Test fun nistVectors() {
        for ((message, digest) in listOf(
            "" to "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "abc" to "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq" to "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            "a".repeat(1_000_000) to "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0",
        )) TabulaSHA256.hexDigest(message.toByteArray()) shouldBe digest
    }
}

class BackupArchiveTests {
    private fun archive(db: TabulaDatabase = Fixture.fullDatabase()) = BackupArchive.make(from = db, createdAt = Fixture.now)

    @Test fun roundTripWithManifest() {
        val base = Fixture.fullDatabase()
        val db = base.copy(exams = base.exams.with(0) { MutationStamper.delete(this, HybridLogicalClock(1u), Fixture.now) })
        val data = archive(db).encoded()
        String(data.copyOf(14)) shouldBe "TABULA-BACKUP\n"
        val decoded = BackupArchive.decode(data)
        decoded shouldBe archive(db)
        expect(decoded.manifest.schemaVersion == 1 && decoded.manifest.createdAt == Fixture.now)
        decoded.manifest.sha256 shouldBe TabulaSHA256.hexDigest(decoded.databaseData.bytes)
        decoded.manifest.entityCounts["exam"] shouldBe db.exams.size - 1
        decoded.manifest.entityCounts["lesson"] shouldBe db.lessons.size
        decoded.manifest.entityCounts["settings"] shouldBe 1
        decoded.database() shouldBe db.canonicalized()
    }

    @Test fun checksumMismatchIsRejected() {
        val data = archive().encoded()
        val tampered = data.copyOf()
        val index = tampered.size - 40
        tampered[index] = if (tampered[index] == 'a'.code.toByte()) 'b'.code.toByte() else 'a'.code.toByte()
        val error = expectThrows<BackupArchiveError.ChecksumMismatch> { BackupArchive.decode(tampered) }
        expect(error.expected != error.actual)
        expectThrows<BackupArchiveError> { BackupArchive.decode(data.copyOf(data.size - 10)) }
        for (bad in listOf("hello\n{}\n{}", "", "TABULA-BACKUP", "TABULA-BACKUP\n{}")) {
            expectThrows<BackupArchiveError.NotABackup>(bad) { BackupArchive.decode(bad.toByteArray()) }
        }
        expectThrows<BackupArchiveError.MalformedManifest> { BackupArchive.decode("TABULA-BACKUP\n{bad}\n{}".toByteArray()) }
    }

    @Test fun truncatedDatabaseIsAByteCountMismatch() {
        val data = archive().encoded()
        val error = expectThrows<BackupArchiveError.ByteCountMismatch> { BackupArchive.decode(data.copyOf(data.size - 3)) }
        error.expected shouldBe error.actual + 3
    }

    @Test fun newerDatabaseInArchiveNeedsAnUpdate() {
        val decoded = BackupArchive.decode(archive(Fixture.fullDatabase().copy(schemaVersion = 2)).encoded())
        expectThrows<BackupArchiveError.NewerSchema> { decoded.database() }.version shouldBe 2
    }

    @Test fun exportFromRepository() {
        InMemoryRepository(Fixture.fullDatabase()).exportBackup(createdAt = Fixture.now).database() shouldBe Fixture.fullDatabase().canonicalized()
    }

    /** "Replace" restores exactly the backup's content and still wins after syncing; "merge" keeps newer data. */
    @Test fun restoreModes() {
        val device = HybridLogicalClock(1u)
        val backup = Fixture.fullDatabase()
        // Since the backup: a lesson edited, a task deleted, a new exam added.
        val newExam = Exam(SyncFixture.id(500), Fixture.meta(), title = "New", date = date("2026-12-01"))
        val current = backup.copy(
            lessons = backup.lessons.with(0) { MutationStamper.stamp(this, copy(room = "Changed later"), device, at(10)) },
            tasks = backup.tasks.with(1) { MutationStamper.delete(this, device, at(20)) },
            exams = backup.exams + MutationStamper.stamp(null, newExam, device, at(30)),
        )
        fun lesson(db: TabulaDatabase) = db.lessons.first { it.id == backup.lessons[0].id }
        fun task(db: TabulaDatabase) = db.tasks.first { it.id == backup.tasks[1].id }
        fun exam(db: TabulaDatabase) = db.exams.first { it.id == newExam.id }

        val merged = BackupRestore.apply(backup, to = current, BackupRestore.Mode.merge, device, at(40))
        expect(lesson(merged).room == "Changed later" && task(merged).isDeleted && !exam(merged).isDeleted)
        val replaced = BackupRestore.apply(backup, to = current, BackupRestore.Mode.replace, device, at(50))
        // Another device still has the pre-restore state: after syncing, the restore wins everywhere.
        for (db in listOf(replaced, SyncMerge.merge(local = current, remote = replaced))) {
            expect(lesson(db).room == backup.lessons[0].room && !task(db).isDeleted && exam(db).isDeleted)
            db.exams.filter { !it.isDeleted }.map { it.title }.sorted() shouldBe backup.exams.map { it.title }.sorted()
        }
        // Whether to sync is a device choice.
        val syncOff = current.copy(settings = current.settings.copy(syncEnabled = false))
        BackupRestore.apply(backup, to = syncOff, BackupRestore.Mode.replace, device, at(60)).settings.syncEnabled shouldBe false
    }
}

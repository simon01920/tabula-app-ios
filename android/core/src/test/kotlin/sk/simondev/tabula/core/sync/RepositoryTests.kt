package sk.simondev.tabula.core.sync

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.json
import sk.simondev.tabula.core.Fixture.roundTrip
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import java.io.IOException

private fun bytes(text: String) = Data(text.toByteArray())
private fun edited(title: String) = Fixture.fullDatabase().let { it.copy(tasks = it.tasks.with(0) { copy(title = title) }) }
private fun data(db: TabulaDatabase) = Data(db.encoded())

class InMemoryRepositoryTests {
    @Test fun notFoundThenRoundTrip() {
        val repository = InMemoryRepository()
        expectThrows<RepositoryError.NotFound> { repository.load() }
        val db = Fixture.fullDatabase().let { it.copy(tasks = it.tasks.reversed()) }
        repository.save(db)
        repository.load() shouldBe db.canonicalized()
        repository.saveCount shouldBe 1
    }

    @Test fun rejectsOtherSchemaVersions() {
        val repository = InMemoryRepository(Fixture.fullDatabase())
        expectThrows<RepositoryError.UnsupportedSchemaVersion> { repository.save(Fixture.fullDatabase().copy(schemaVersion = 2)) }.version shouldBe 2
        repository.load() shouldBe Fixture.fullDatabase().canonicalized()
    }
}

class FileRepositoryTests {
    private fun SyncTempDirectory.repository() = FileRepository(directory)

    @Test fun emptyDirectoryIsNotFound() = SyncTempDirectory().use { dir ->
        expectThrows<RepositoryError.NotFound> { FileRepository(dir.file("missing/nested")).load() }
        Unit
    }

    @Test fun saveLoadRoundTripAndBackupRotation() = SyncTempDirectory().use { dir ->
        val repository = dir.repository()
        repository.save(edited("first"))
        dir.read("tabula.json") shouldBe data(edited("first"))
        expect(!dir.exists("tabula.backup.json"), "no backup before there is a previous good file")
        repository.save(edited("second"))
        dir.read("tabula.json") shouldBe data(edited("second"))
        dir.read("tabula.backup.json") shouldBe data(edited("first"))
        expect(!dir.exists(".tabula.json.tmp") && !dir.exists(".tabula.backup.json.tmp"))
        val fresh = dir.repository()
        fresh.load() shouldBe edited("second").canonicalized()
        fresh.lastLoadReport shouldBe LoadReport(LoadReport.Source.primary, 1)
        expect(!fresh.isReadOnly)
    }

    @Test fun unknownFieldsSurviveTheRepository() = SyncTempDirectory().use { dir ->
        var tree: JSONValue = Fixture.fullDatabase().toJSON()
        tree = SyncJSONPatch.set(tree, listOf("lessons", 0, "futureField"), JSONValue.Text("keep me"))
        tree = SyncJSONPatch.set(tree, listOf("diary"), jsonOf(emptyList<Int>()))
        dir.write(TabulaJSON.encode(tree), "tabula.json")
        val repository = dir.repository()
        val db = repository.load()
        repository.save(db.copy(settings = db.settings.copy(syncEnabled = false)))
        val saved = TabulaJSON.parse(dir.read("tabula.json")!!.bytes)
        SyncJSONPatch.get(saved, listOf("lessons", 0, "futureField")) shouldBe JSONValue.Text("keep me")
        saved["diary"] shouldBe jsonOf(emptyList<Int>())
        saved["settings"]?.get("syncEnabled") shouldBe JSONValue.Bool(false)
    }

    /**
     * A crash at each step of a save leaves the previous state loadable. Steps: write temp (write 1), copy the good file to the backup temp
     * (write 2), rename backup (replace 1), rename temp (replace 2).
     */
    @Test fun interruptedSaveKeepsPreviousState() {
        for ((crashOnReplace, crashOnWrite) in listOf(null to 1, null to 2, 1 to null, 2 to null)) SyncTempDirectory().use { dir ->
            val before = edited("before")
            val after = edited("after")
            dir.repository().save(edited("older"))
            dir.repository().save(before)
            val crashing = FileRepository(dir.directory, fileSystem = SyncCrashingFileSystem(crashOnReplace, crashOnWrite))
            crashing.load()
            expectThrows<RepositoryError.WriteFailed> { crashing.save(after) }
            // "Next launch".
            val relaunched = dir.repository()
            relaunched.load() shouldBe before.canonicalized()
            relaunched.lastLoadReport?.source shouldBe LoadReport.Source.primary
            expect(!dir.exists(".tabula.json.tmp") && !dir.exists(".tabula.backup.json.tmp"))
            relaunched.save(after)
            dir.repository().load() shouldBe after.canonicalized()
        }
    }

    @Test fun leftoverTemporaryFileIsReportedAndDiscarded() = SyncTempDirectory().use { dir ->
        dir.repository().save(edited("good"))
        dir.write("{\"half".toByteArray(), ".tabula.json.tmp")
        val repository = dir.repository()
        repository.load() shouldBe edited("good").canonicalized()
        repository.lastLoadReport?.events shouldBe listOf(RecoveryEvent.DiscardedIncompleteWrite(".tabula.json.tmp"))
        expect(!dir.exists(".tabula.json.tmp"))
    }

    @Test fun crashDuringTheVeryFirstSaveMeansNotFound() = SyncTempDirectory().use { dir ->
        expectThrows<RepositoryError> { FileRepository(dir.directory, fileSystem = SyncCrashingFileSystem(crashOnReplace = 1)).save(Fixture.fullDatabase()) }
        expectThrows<RepositoryError.NotFound> { dir.repository().load() }
        Unit
    }

    @Test fun corruptPrimaryRecoversFromBackup() {
        for ((content, reason) in listOf(
            "garbage" to CorruptionReason.InvalidJSON::class, "" to CorruptionReason.Empty::class,
            "{\"schemaVersion\":1,\"settings\":" to CorruptionReason.InvalidJSON::class, "[1,2,3]" to CorruptionReason.InvalidJSON::class,
            "{\"settings\":{}}" to CorruptionReason.MissingSchemaVersion::class,
            "{\"schemaVersion\":1,\"settings\":{\"profile\":\"x\"}}" to CorruptionReason.DecodingFailed::class,
        )) SyncTempDirectory().use { dir ->
            dir.repository().save(edited("older"))
            dir.repository().save(edited("good")) // backup = "older"
            dir.write(content.toByteArray(), "tabula.json")
            val repository = dir.repository()
            val loaded = repository.load()
            loaded shouldBe edited("older").canonicalized()
            val report = repository.lastLoadReport!!
            report.source shouldBe LoadReport.Source.backup
            (report.events.first() as RecoveryEvent.RestoredFromBackup).primaryProblem::class shouldBe reason
            expect(RecoveryEvent.QuarantinedCorruptFile("tabula.corrupt.json") in report.events)
            dir.read("tabula.corrupt.json") shouldBe bytes(content)
            // The backup was written back as the database: the next launch is clean.
            val next = dir.repository()
            next.load() shouldBe loaded
            next.lastLoadReport?.events shouldBe emptyList()
        }
    }

    @Test fun missingPrimaryWithBackupRecovers() = SyncTempDirectory().use { dir ->
        dir.repository().save(edited("one"))
        dir.repository().save(edited("two"))
        dir.file("tabula.json").delete()
        val repository = dir.repository()
        repository.load() shouldBe edited("one").canonicalized()
        repository.lastLoadReport?.events shouldBe listOf(RecoveryEvent.RestoredFromBackup(CorruptionReason.Missing))
    }

    @Test fun bothCorruptIsATypedErrorAndTouchesNothing() = SyncTempDirectory().use { dir ->
        dir.write("nope".toByteArray(), "tabula.json")
        dir.write(ByteArray(0), "tabula.backup.json")
        val error = expectThrows<RepositoryError.Unrecoverable> { dir.repository().load() }
        expect(error.primary is CorruptionReason.InvalidJSON && error.backup == CorruptionReason.Empty)
        dir.read("tabula.json") shouldBe bytes("nope")
        dir.read("tabula.backup.json") shouldBe bytes("")
        dir.file("tabula.backup.json").delete()
        expectThrows<RepositoryError.Unrecoverable> { dir.repository().load() }.backup shouldBe CorruptionReason.Missing
    }

    /** Saving over a corrupt file without loading first keeps it for diagnostics and never rotates it into the backup. */
    @Test fun saveOverCorruptPrimaryKeepsBackup() = SyncTempDirectory().use { dir ->
        dir.repository().save(edited("a"))
        dir.repository().save(edited("b")) // backup = a
        dir.write("broken".toByteArray(), "tabula.json")
        dir.repository().save(edited("c"))
        dir.read("tabula.backup.json") shouldBe data(edited("a"))
        dir.read("tabula.corrupt.json") shouldBe bytes("broken")
        dir.repository().load() shouldBe edited("c").canonicalized()
    }

    @Test fun newerSchemaOpensReadOnlyAndIsNeverOverwritten() = SyncTempDirectory().use { dir ->
        val newer = Fixture.fullDatabase().copy(schemaVersion = 2)
        dir.write(newer.encoded(), "tabula.json")
        val repository = dir.repository()
        val loaded = repository.load()
        expect(loaded.schemaVersion == 2 && loaded.tasks.size == newer.tasks.size && repository.isReadOnly)
        repository.lastLoadReport shouldBe LoadReport(LoadReport.Source.primary, 2, isReadOnly = true)
        // Saving is refused, also without loading first.
        for (target in listOf(repository, dir.repository())) {
            expectThrows<RepositoryError.ReadOnly> { target.save(Fixture.fullDatabase()) }.fileSchemaVersion shouldBe 2
            dir.read("tabula.json") shouldBe data(newer)
        }
        expect(!dir.exists("tabula.backup.json"))
    }

    @Test fun newerUnreadableSchemaIsATypedError() = SyncTempDirectory().use { dir ->
        var tree: JSONValue = Fixture.fullDatabase().copy(schemaVersion = 3).toJSON()
        tree = SyncJSONPatch.set(tree, listOf("settings", "syncEnabled"), JSONValue.Text("sometimes")) // a type changed
        dir.write(TabulaJSON.encode(tree), "tabula.json")
        val repository = dir.repository()
        expectThrows<RepositoryError.NewerSchemaUnreadable> { repository.load() }.fileSchemaVersion shouldBe 3
        expect(repository.isReadOnly)
        dir.read("tabula.json") shouldBe Data(TabulaJSON.encode(tree))
    }

    @Test fun saveRejectsNonCurrentSchemaVersion() = SyncTempDirectory().use { dir ->
        expectThrows<RepositoryError.UnsupportedSchemaVersion> { dir.repository().save(Fixture.fullDatabase().copy(schemaVersion = 0)) }.version shouldBe 0
    }

    @Test fun readErrorsAreNotMistakenForAMissingFile() = SyncTempDirectory().use { dir ->
        val failing = object : RepositoryFileSystem by DiskFileSystem() {
            override fun contents(of: java.io.File): ByteArray = throw IOException("disk error")
        }
        val error = expectThrows<RepositoryError.Unrecoverable> { FileRepository(dir.directory, fileSystem = failing).load() }
        expect(error.primary is CorruptionReason.Unreadable)
    }

    // Migrations

    /** Renames a member of an object. */
    private fun rename(tree: JSONValue, from: String, to: String): JSONValue =
        JSONValue.Object((tree as JSONValue.Object).members.mapKeys { if (it.key == from) to else it.key })

    /** A fake "version 0" schema: tasks were called `homework`, `syncEnabled` was `iCloud`. */
    private val fakeChain = MigrationChain(
        1, listOf(SchemaMigration(0) { SyncJSONPatch.set(rename(it, "homework", "tasks"), listOf("settings"), rename(it["settings"]!!, "iCloud", "syncEnabled")) }),
    )

    private fun versionZero(db: TabulaDatabase): JSONValue = db.copy(schemaVersion = 0).toJSON()
        .let { SyncJSONPatch.set(rename(it, "tasks", "homework"), listOf("settings"), rename(it["settings"]!!, "syncEnabled", "iCloud")) }

    @Test fun migrationChainUpgradesOlderFiles() {
        val db = Fixture.fullDatabase().let { it.copy(settings = it.settings.copy(syncEnabled = false)) }
        val v0 = TabulaJSON.encode(versionZero(db))
        SyncTempDirectory().use { dir ->
            dir.write(v0, "tabula.json")
            val repository = FileRepository(dir.directory, migrations = fakeChain)
            repository.load() shouldBe db.canonicalized()
            repository.lastLoadReport shouldBe LoadReport(LoadReport.Source.primary, 0, migrated = true)
            dir.read("tabula.premigration-v0.json") shouldBe Data(v0)
            repository.save(repository.load())
            dir.read("tabula.json") shouldBe data(db)
        }
        // The standard chain cannot read version 0 and has no backup to fall back to.
        SyncTempDirectory().use { dir ->
            dir.write(v0, "tabula.json")
            val error = expectThrows<RepositoryError.Unrecoverable> { dir.repository().load() }
            (error.primary as CorruptionReason.MigrationFailed).fromVersion shouldBe 0
            error.backup shouldBe CorruptionReason.Missing
        }
    }

    @Test fun migrationChainMechanics() {
        val v1 = Fixture.fullDatabase().toJSON()
        fun version(n: Int) = SyncJSONPatch.set(v1, listOf("schemaVersion"), jsonOf(n))
        MigrationChain.standard.migrate(v1) shouldBe v1 // version 1 is the identity
        expect(MigrationChain.standard.canMigrate(from = 1) && !MigrationChain.standard.canMigrate(from = 0))
        expect(fakeChain.canMigrate(from = 0) && !fakeChain.canMigrate(from = 2))
        expectThrows<MigrationError.NoMigration> { MigrationChain.standard.migrate(version(0)) }.fromVersion shouldBe 0
        expectThrows<MigrationError.NewerThanTarget> { MigrationChain.standard.migrate(version(2)) }.version shouldBe 2
        expectThrows<MigrationError.MissingSchemaVersion> { MigrationChain.standard.migrate(jsonOf(emptyList<Int>())) }
        expectThrows<MigrationError.StepFailed> { MigrationChain(1, listOf(SchemaMigration(0) { JSONValue.Null })).migrate(version(0)) }
        val migrated = fakeChain.migrate(versionZero(Fixture.fullDatabase()))
        MigrationChain.schemaVersion(migrated) shouldBe 1
        migrated.decoded(TabulaDatabase) shouldBe Fixture.fullDatabase().canonicalized()
    }
}

class PreFreezeSyncTests {
    /** Two copies of one task ID in one replica (invalid data) are folded with the merge join: array order never decides. */
    @Test fun duplicateIDsAreFoldedIndependentlyOfArrayOrder() {
        val clock = HybridLogicalClock(0xAu)
        val older = SyncFixture.task(SyncFixture.taskID(1), "Old", clock)
        val newer = MutationStamper.stamp(older, older.copy(title = "New", notes = "only on the newer copy"), clock, SyncFixture.at(1_000))
        val other = SyncFixture.task(SyncFixture.taskID(2), "Other", clock, 2_000)
        fun database(vararg tasks: TaskItem) = TabulaDatabase(settings = AppSettings.untouchedDefaults, tasks = tasks.toList())
        val oldFirst = database(older, newer)
        val newFirst = database(newer, older)
        val remote = database(other)
        val merged = SyncMerge.merge(oldFirst, remote)
        for (result in listOf(SyncMerge.merge(newFirst, remote), SyncMerge.merge(remote, oldFirst), SyncMerge.merge(remote, newFirst))) {
            String(result.encoded()) shouldBe String(merged.encoded())
        }
        merged.tasks.map { it.id } shouldBe listOf(SyncFixture.taskID(1), SyncFixture.taskID(2))
        expect(merged.tasks[0].title == "New" && merged.tasks[0].notes == "only on the newer copy")
        expect(merged.validate().none { it.code == ValidationIssue.Code.duplicateID })
        SyncMerge.merge(oldFirst, newFirst).tasks shouldBe listOf(merged.tasks[0])
    }

    @Test fun replaceItemSyncsTheDirectoryAndNeverThrowsForIt() = SyncTempDirectory().use { dir ->
        val fs = DiskFileSystem()
        fs.write("old".toByteArray(), dir.file("tabula.json"))
        fs.write("new".toByteArray(), dir.file("tabula.json.tmp"))
        fs.replaceItem(dir.file("tabula.json"), dir.file("tabula.json.tmp"))
        dir.read("tabula.json") shouldBe bytes("new")
        expect(!dir.exists("tabula.json.tmp"))
        // Windows cannot open a directory, Linux/Android can.
        DiskFileSystem.syncDirectory(dir.file("tabula.json")) shouldBe !System.getProperty("os.name").startsWith("Windows")
        DiskFileSystem.syncDirectory(dir.file("missing/x.json")) shouldBe false
        expectThrows<IOException> { fs.replaceItem(dir.file("tabula.json"), dir.file("does-not-exist.tmp")) }
        dir.read("tabula.json") shouldBe bytes("new")
    }
}

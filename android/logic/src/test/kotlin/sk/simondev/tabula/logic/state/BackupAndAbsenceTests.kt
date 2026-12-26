package sk.simondev.tabula.logic.state

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.share.ShareExport
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.*
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.share.ShareExport
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.core.theme.*
import sk.simondev.tabula.logic.sharing.importShared
import sk.simondev.tabula.logic.*
import sk.simondev.tabula.logic.attachments.*
import sk.simondev.tabula.logic.components.*
import sk.simondev.tabula.logic.editors.*
import sk.simondev.tabula.logic.exams.*
import sk.simondev.tabula.logic.formatting.*
import sk.simondev.tabula.logic.launch.*
import sk.simondev.tabula.logic.onboarding.*
import sk.simondev.tabula.logic.reminders.*
import sk.simondev.tabula.logic.routing.*
import sk.simondev.tabula.logic.samples.*
import sk.simondev.tabula.logic.settings.*
import sk.simondev.tabula.logic.sharing.importShared
import sk.simondev.tabula.logic.state.*
import sk.simondev.tabula.logic.tasks.*
import sk.simondev.tabula.logic.theme.*
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

class BackupTests {
    private val now = Instant.ofEpochSecond(1_793_000_000)
    private val blank = SampleScenarios.blank()
    private val sample = listOf(
        "20261101T080000Z-pre-restore.tabulabackup", "20261101T080000Z-pre-restore-2.tabulabackup", "20261101T080000Z-pre-restore-10.tabulabackup",
        "20261102T080000Z-pre-restore.tabulabackup", "20261103T080000Z-pre-restore.tabulabackup", "20261030T080000Z-pre-import.tabulabackup",
        "20261029T080000Z-pre-import.tabulabackup", "20261028T080000Z-pre-import.tabulabackup", "20261101T080000Z-pre-migration-group.tabulabackup",
        ".20261104T080000Z-pre-restore.tabulabackup.tmp", "20261101T080000Z-pre-restore-copy.tabulabackup", "notes.txt", "garbage-pre-restore.tabulabackup",
    )

    private fun prunable(label: String, keep: Int, at: String, protecting: String = "x", age: Duration = BackupFolder.minimumAge) =
        BackupFolder.prunable(sample, label, keep, protecting, Instant.parse(at), age).toSet()
    private fun days(count: Long) = Duration.ofDays(count)
    private fun write(folder: File, label: String, createdAt: Instant, at: Instant = createdAt) =
        BackupFolder.write(BackupArchive.make(from = blank, createdAt = createdAt), label, folder, at)

    @Test fun oldCopiesBeyondTheNewestAreDeletedAndNeverTheProtectedName() {
        val later = "2027-01-15T08:00:00Z"
        // Newest first: 03, 02, 01-10, 01-2, 01 → keep 3 → delete 01-2 and 01.
        prunable("pre-restore", 3, later) shouldBe setOf(sample[1], sample[0])
        // The protected (oldest) name stays and counts as kept.
        prunable("pre-restore", 3, later, protecting = sample[0]) shouldBe setOf(sample[2], sample[1])
        prunable("pre-import", 2, later) shouldBe setOf(sample[7])
        prunable("pre-migration", 1, later) shouldBe emptySet() // a prefix of another label
        prunable("pre-import", 0, later).size shouldBe 2 // keep < 1 still keeps one
    }

    @Test fun copiesYoungerThan30DaysAreKeptEvenBeyondTheNewest() {
        val soon = "2026-11-15T08:00:00Z"
        prunable("pre-restore", 1, soon) shouldBe emptySet()
        prunable("pre-import", 1, soon) shouldBe emptySet()
        // Exactly 30 days after 11-02 08:00: 11-02 is not older than 30 days yet.
        prunable("pre-restore", 1, "2026-12-02T08:00:00Z") shouldBe setOf(sample[2], sample[1], sample[0])
        prunable("pre-import", 1, soon, age = days(17)) shouldBe setOf(sample[7])
        BackupFolder.minimumAge shouldBe days(30)
    }

    @Test fun thePreRestoreCopySurvivesABurstOfRestoresAndIsPrunedAfter30Days(): Unit = withTempDirectory { base ->
        val folder = File(base, "Backups").apply { mkdirs() }
        File(folder, "notes.txt").writeText("keep me")
        val written = List(8) { minute ->
            write(folder, "pre-restore", now.plusSeconds(minute * 60L)).also {
                BackupFolder.entries(folder).size shouldBe minute + 1 // nothing is 30 days old yet
            }
        }
        val others = List(2) { write(folder, "pre-import", now.plusSeconds(it * 60L)).name } + "notes.txt"
        folder.list()!!.toSet() shouldBe (written.map { it.name } + others).toSet()
        val next = write(folder, "pre-restore", now + days(31))
        folder.list()!!.toSet() shouldBe (written.takeLast(BackupFolder.keepPerLabel - 1).map { it.name } + next.name + others).toSet()
    }

    @Test fun aCopyStampedEarlierIsStillProtectedAndTheWriteTimeComesFromNow(): Unit = withTempDirectory { folder ->
        val written = List(6) { write(folder, "pre-restore", now.plusSeconds(it * 60L)).name }
        // The clock moved back: the new copy is stamped earlier than every other one but is kept.
        val early = write(folder, "pre-restore", now.minusSeconds(3_600), at = now + days(31))
        folder.list()!!.toSet() shouldBe (written.takeLast(4) + early.name).toSet()
        BackupImport.read { early.inputStream() }.database shouldBe blank.canonicalized()
    }

    @Test fun sameSecondCopiesArePrunedByCounterOnceOldEnough(): Unit = withTempDirectory { folder ->
        val names = List(BackupFolder.keepPerLabel + 2) { write(folder, "pre-import", now).name }
        folder.list()!!.toSet() shouldBe names.toSet()
        val late = write(folder, "pre-import", now + days(31)).name
        folder.list()!!.toSet() shouldBe (names.takeLast(BackupFolder.keepPerLabel - 1) + late).toSet()
    }

    @Test fun importRoundTripAndPlainProblems() {
        val data = SampleScenarios.secondary().database
        val bytes = BackupArchive.make(from = data, createdAt = now).encoded()
        val backup = BackupImport.read(bytes)
        backup.manifest.createdAt shouldBe now
        backup.database shouldBe data.canonicalized()
        fun problem(data: ByteArray) = expectThrows<BackupImportError> { BackupImport.read(data) }.problem
        problem("hello".toByteArray()) shouldBe BackupImportProblem.notABackup
        problem(bytes.copyOf().also { it[it.size - 2] = (it[it.size - 2].toInt() xor 1).toByte() }) shouldBe BackupImportProblem.damaged
        problem(bytes.copyOf(bytes.size - 10)) shouldBe BackupImportProblem.damaged
        problem(String(bytes).replace("\"formatVersion\":1", "\"formatVersion\":9").toByteArray()) shouldBe BackupImportProblem.newerVersion
        expectThrows<BackupImportError> { BackupImport.read { File("/nonexistent/x.tabulabackup").inputStream() } }.problem shouldBe
            BackupImportProblem.unreadableFile
        expectThrows<BackupImportError> { BackupImport.read { null } }.problem shouldBe BackupImportProblem.unreadableFile
    }

    @Test fun folderNeverOverwritesAndListsNewestFirst(): Unit = withTempDirectory { base ->
        val folder = File(base, "Backups")
        val files = listOf(now, now, now.plusSeconds(60)).map { write(folder, "pre-restore", it) }
        files.toSet().size shouldBe 3
        val entries = BackupFolder.entries(folder)
        entries.map { it.file }.toSet() shouldBe files.toSet()
        entries.first() shouldBe BackupFolder.Entry(files[2], now.plusSeconds(60))
        BackupImport.read { files[0].inputStream() }.database shouldBe blank.canonicalized()
    }

    @Test fun restoreMutationReplacesAndMerges() {
        val current = SampleScenarios.secondary().database
        val backup = SampleScenarios.university()
        fun live(database: TabulaDatabase) = database.timetables.filter { !it.isDeleted }.map { it.id }.toSet()
        val store = Store(current, 0xB4C, now)
        live(store.apply(DatabaseMutation.restore(backup, BackupRestore.Mode.replace))) shouldBe live(backup)
        expect(store.clock.last >= backup.latestTimestamp)
        live(Store(current, 0xB4C, now).apply(DatabaseMutation.restore(backup, BackupRestore.Mode.merge))) shouldBe live(current) + live(backup)
    }

    @Test fun restoreNeverSwitchesSync() {
        val store = Store(SampleScenarios.secondary().database, 0x5C, now)
        val current = store.apply(DatabaseMutation.settings { it.copy(syncEnabled = false) })
        store.now = now.plusSeconds(10)
        val backup = store.apply(DatabaseMutation.settings { it.copy(syncEnabled = true) }) // turned back on later (newer field clock)
        for (mode in BackupRestore.Mode.entries) {
            expect(!Store(current, 0x5C, now.plusSeconds(20)).apply(DatabaseMutation.restore(backup, mode)).settings.syncEnabled, mode)
        }
    }
}

/** Marking absences; lesson and subject deletion keep the records, timetable deletion tombstones them. */
class AbsenceMutationTests {
    private val tt: EntityID<Timetable> = newID()
    private val math: EntityID<Subject> = newID()
    private val seminar: EntityID<Lesson> = newID()
    private val monday = date("2026-10-05")
    private val afterSeminar = instant(monday, "12:00")
    private val start: TabulaDatabase = run {
        val meta = EntityMeta.created(at = HLCTimestamp(1_759_000_000_000, 0u, 1uL))
        TabulaDatabase(
            settings = AppSettings.untouchedDefaults.copy(profile = UserProfile.university, activeTimetableID = tt),
            timetables = listOf(
                Timetable(tt, meta, "Uni", timeStructure = TimeStructure.FreeForm(90)),
                Timetable(newID(), meta, "Other", timeStructure = TimeStructure.FreeForm(45), sortIndex = 1),
            ),
            subjects = listOf(Subject(math, meta, tt, "Math", color = ColorValue(40, 90, 160))),
            lessons = listOf(
                Lesson(
                    seminar, meta, tt, math, LessonOccurrenceRule(DayKey.Weekday(Weekday.monday)), LessonSlot.Time(time("08:00"), time("09:30")),
                    lessonType = LessonType.seminar,
                ),
            ),
        )
    }

    private fun apply(mutation: DatabaseMutation, to: TabulaDatabase, now: Instant = afterSeminar) = Store(to, 0xAB, now).apply(mutation)
    private fun marked(database: TabulaDatabase = start) = apply(DatabaseMutation.markAbsence(seminar, monday, sampleContext), database)

    @Test fun replacingOnImportRemovesTheAbsences() {
        val marked = marked()
        val payload = ShareExport.makePayload(marked, tt, includeTasks = false).payload
        val replaced = apply(DatabaseMutation.importShared(payload, replacing = tt), marked)
        expect(replaced.absences.size == 1 && replaced.absences.all { it.isDeleted })
    }
    private fun summary(database: TabulaDatabase) = AbsenceCounter.summary(tt, database, monday, sampleContext)

    @Test fun markClearAndToggle() {
        val marked = marked()
        expect(marked.absences.size == 1 && summary(marked).total == 1 && marked.absences[0].meta.createdAt > HLCTimestamp.zero)
        marked(marked) shouldBe marked // idempotent
        val toggle = DatabaseMutation.toggleAbsence(seminar, monday, sampleContext)
        val cleared = apply(toggle, marked)
        expect(cleared.absences.single().isDeleted && summary(cleared).total == 0)
        apply(DatabaseMutation.clearAbsence(seminar, monday), cleared) shouldBe cleared
        val restored = apply(toggle, cleared)
        expect(restored.absences.size == 1 && summary(restored).total == 1)
    }

    @Test fun futureOccurrencesAreRejected() {
        val early = instant(monday, "07:30")
        expectThrows<MutationError.AbsenceRejected> { apply(DatabaseMutation.markAbsence(seminar, monday, sampleContext), start, early) }.reason shouldBe
            AbsenceRecorder.Reason.notStarted
        expectThrows<MutationError.AbsenceRejected> {
            apply(DatabaseMutation.toggleAbsence(seminar, monday.adding(days = 1), sampleContext), start, early + Duration.ofDays(7))
        }.reason shouldBe AbsenceRecorder.Reason.notScheduled
    }

    @Test fun lessonAndSubjectDeletionKeepRecords() {
        val marked = marked()
        for (mutation in listOf(TimetableManagement.deleteLessonMutation(seminar, marked), TimetableManagement.deleteSubjectMutation(math, marked))) {
            val after = apply(mutation, marked)
            after.absences shouldBe marked.absences
            summary(after).groups.first { it.group == AbsenceGroup.of(math, LessonType.seminar) }.count shouldBe 1
        }
    }

    @Test fun timetableDeletionTombstonesItsRecords() {
        val marked = marked()
        TimetableManagement.impact(tt, marked).absences shouldBe 1
        val deleted = apply(TimetableManagement.deleteMutation(tt, marked)!!, marked)
        expect(deleted.absences.single().isDeleted)
        expect(deleted.validate().none { it.severity == ValidationIssue.Severity.error })
    }

    /** Device A deleted the timetable before it saw device B's mark: applying the sync tombstones the orphan once. */
    @Test fun syncCleansUpRecordsOfADeletedTimetable() {
        val remote = apply(DatabaseMutation.delete(tt), start, afterSeminar)
        val merged = apply(DatabaseMutation.mergeRemote(remote), marked())
        expect(merged.timetables.first { it.id == tt }.isDeleted && merged.absences.single().isDeleted)
        expect(AbsenceCounter.orphanedRecordIDs(merged).isEmpty())
        apply(DatabaseMutation.mergeRemote(remote), merged) shouldBe merged
    }

    @Test fun removingTheSampleTimetableRemovesItsAbsences() {
        val record = SampleContent.record(tt, start)
        val marked = marked()
        SampleContent.impact(record, marked).addedByUser shouldBe 1 // the user's own record
        expect(apply(SampleContent.removalMutation(record, marked)!!, marked).absences.single().isDeleted)
    }

    /** Share import "Replace" deletes the replaced timetable, so its absences go with it. */
    @Test fun replacingOnImportRemovesTheAbsences() {
        val marked = marked()
        val payload = ShareExport.makePayload(marked, tt, includeTasks = false).payload
        expect(apply(DatabaseMutation.importShared(payload, replacing = tt), marked).absences.single().isDeleted)
    }
}

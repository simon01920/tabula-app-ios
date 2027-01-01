package sk.simondev.tabula.logic.schoolsync

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.SubjectCredits
import sk.simondev.tabula.core.schedule.credits
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.sync.BackupRestore
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.logic.editors.TimetableManagement
import sk.simondev.tabula.logic.newID
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.restore

/**
 * SCHOOL_SYNC §2 "Into your own timetable" with the app's real steps: deleting the timetable the connection goes into
 * (`TimetableManagement.deleteMutation`), connecting again into another one, an undo of the deletion, a backup and a second phone. Names and codes are
 * invented.
 */
class OwnTimetableConnectionTests {
    private val a = EntityID.parse<Timetable>("00000000-0000-4000-8000-00000000000A")!!
    private val b = EntityID.parse<Timetable>("00000000-0000-4000-8000-00000000000B")!!
    private val algebra = EntityID.parse<Subject>("00000000-0000-4000-8000-0000000000A1")!!
    private val today = date("2027-01-10")
    private val scope = "truni|c1|student"

    private val meta = EntityMeta.created(at = HLCTimestamp(1_759_000_000_000, 0u, 1u))
    private val database = TabulaDatabase(
        settings = AppSettings(meta = EntityMeta.untouchedSingleton, profile = UserProfile.university, activeTimetableID = a),
        timetables = listOf(
            Timetable(a, meta, "Môj rozvrh", timeStructure = TimeStructure.FreeForm(90)), Timetable(b, meta, "Nový rozvrh", timeStructure = TimeStructure.FreeForm(90), sortIndex = 1),
        ),
        subjects = listOf(Subject(algebra, meta, a, "Algebra (KX/ALG1)", color = ColorValue(red = 40, green = 90, blue = 160))),
    )

    private val snapshot = SchoolSnapshot(
        "mais", scope, "MAIS", listOf(SchoolSubject("code:KX/ALG1", "Algebra 1"), SchoolSubject("code:KX/FYZ", "Fyzika")),
        grades = SchoolPart(
            listOf(
                SchoolGrade("code:KX/ALG1|term:5001|final", "code:KX/ALG1", "B", 150, 500, date("2027-01-05")),
                SchoolGrade("code:KX/FYZ|term:5001|final", "code:KX/FYZ", "A", 100, 400, date("2027-01-06")),
            ),
            LocalDateRange(date("2027-01-05"), date("2027-01-06")),
        ),
        tasks = SchoolPart(listOf(SchoolTask("t1", "code:KX/FYZ", "Protokol", TaskKind.homework, date("2027-01-15"))), LocalDateRange(today, date("2027-03-01"))),
        exams = SchoolPart(listOf(SchoolExam("e1", "code:KX/ALG1", "Algebra 1", ExamKind.final, date("2027-01-20"))), LocalDateRange(today, date("2029-01-09"))),
    )
    private val removal = SchoolSnapshot("mais", scope, "MAIS", grades = SchoolPart(emptyList()), tasks = SchoolPart(emptyList()), exams = SchoolPart(emptyList()))

    private fun sync(previous: SchoolSnapshot?, into: EntityID<Timetable>, db: TabulaDatabase, current: SchoolSnapshot = snapshot) =
        apply(DatabaseMutation.applySchoolSyncInto(into, previous, current, confirmed = true, today = today), db)

    private fun plan(into: EntityID<Timetable>, db: TabulaDatabase) = SchoolSyncPlanner.planInto(into, snapshot, snapshot, db, confirmed = true, today = today)
    private fun connected(db: TabulaDatabase) = SchoolSyncPlanner.connectedTimetable(snapshot, snapshot, db)

    private fun <E> id(kind: String, external: String): EntityID<E> = SchoolSyncPlanner.id(kind, external, "mais", scope)
    private fun TabulaDatabase.exam() = exams.first { it.id == id<Exam>("exam", "e1") }
    private fun TabulaDatabase.task() = tasks.first { it.id == id<TaskItem>("task", "t1") }

    private class Moved(val beforeDelete: TabulaDatabase, val afterDelete: TabulaDatabase, val inB: TabulaDatabase)

    /**
     * Connected into A, the student added topics, notes and a reminder to the exam and notes to the homework, then A is deleted (both left without a
     * timetable) and the connection is made again into B.
     */
    private fun connectedDeletedAndMovedToB(previous: SchoolSnapshot?): Moved {
        val synced = sync(null, a, database)
        val db = synced.copy(
            exams = synced.exams.map { it.copy(topics = listOf("Vektory"), notes = "Miestnosť 12", reminderOverride = ReminderOverride(isEnabled = false)) },
            tasks = synced.tasks.map { it.copy(notes = "Nezabudnúť grafy") },
        )
        val afterDelete = apply(TimetableManagement.deleteMutation(a, db)!!, db)
        afterDelete.exam().let { listOf(it.isDeleted, it.timetableID, it.subjectID) } shouldBe listOf(false, null, null)
        afterDelete.task().let { listOf(it.isDeleted, it.timetableID) } shouldBe listOf(false, null)
        return Moved(db, afterDelete, sync(previous, b, afterDelete))
    }

    // A. Exams and tasks of a deleted timetable

    /**
     * The exam and the homework that lost their timetable join B with a live subject there, and keep everything the student added; the grades (deleted
     * with A) are made again in B. As a new connection and as a refresh.
     */
    @Test fun examsAndTasksOfADeletedTimetableAreTakenOver() {
        for (previous in listOf(null, snapshot)) {
            val inB = connectedDeletedAndMovedToB(previous).inB
            val live = inB.subjects.filter { !it.isDeleted && it.timetableID == b }.mapTo(HashSet<EntityID<Subject>?>()) { it.id }
            val exam = inB.exam()
            expect(!exam.isDeleted && exam.timetableID == b && exam.subjectID in live)
            exam.copy(topics = listOf("Vektory"), notes = "Miestnosť 12", reminderOverride = ReminderOverride(isEnabled = false)) shouldBe exam
            val task = inB.task()
            expect(!task.isDeleted && task.timetableID == b && task.subjectID in live)
            task.notes shouldBe "Nezabudnúť grafy"
            val grades = inB.grades.filter { !it.isDeleted }
            grades.size shouldBe 2
            expect(grades.all { it.timetableID == b && it.subjectID in live })
            // Settled: the next refresh writes nothing.
            plan(b, inB).isEmpty shouldBe true
        }
    }

    /** A homework of the student's own without a timetable is not taken over (only this connection's derived IDs are). */
    @Test fun anOwnItemWithoutATimetableStaysAlone() {
        val own = TaskItem(newID(), meta, "Kúpiť zošit")
        sync(null, b, database.copy(tasks = listOf(own))).tasks.first { it.id == own.id } shouldBe own
    }

    // C. Not stuck in connectedElsewhere

    /**
     * An undo of A's deletion after the connection moved to B brings A's rows back (the grades, subjects and exam with them). B refuses a refresh, the
     * lookup names A, a refresh there works, and a removal from B clears everything.
     */
    @Test fun anUndoOfTheDeletionAfterMovingToB() {
        val moved = connectedDeletedAndMovedToB(snapshot)
        // What an undo of the deletion does: every row the deletion changed gets its earlier version back.
        fun <E : SyncEntity> restored(rows: (TabulaDatabase) -> List<E>): List<E> {
            val before = rows(moved.beforeDelete).associateBy { it.id }
            val deleted = rows(moved.afterDelete).associateBy { it.id }
            return rows(moved.inB).map { row -> before[row.id]?.takeIf { deleted[row.id] != it } ?: row }
        }
        val undone = moved.inB.copy(
            timetables = restored { it.timetables }, subjects = restored { it.subjects }, grades = restored { it.grades }, tasks = restored { it.tasks }, exams = restored { it.exams },
        )
        expect(undone.timetables.none { it.isDeleted })
        failsWith(SchoolSyncError.ConnectedElsewhere) { plan(b, undone) }
        connected(undone) shouldBe a
        // Keep syncing in A: the subject the sync made in B for Algebra (A's own Algebra was deleted then) is used no more and goes.
        val inA = sync(snapshot, a, undone)
        inA.subjects.filter { !it.isDeleted && it.timetableID == b } shouldBe emptyList()
        plan(a, inA).isEmpty shouldBe true
        // Or remove it, asked from B: the grades go in A; the exam and the homework the student added to stay (touched items).
        val removed = sync(snapshot, b, undone, removal)
        expect(removed.grades.all { it.isDeleted })
        expect(!removed.exam().isDeleted && removed.exam().topics == listOf("Vektory") && !removed.task().isDeleted)
        removed.subjects.first { it.id == algebra }.isDeleted shouldBe false
        removed.subjects.filter { !it.isDeleted && it.timetableID == b } shouldBe emptyList()
    }

    /**
     * A backup from before the deletion (both timetables, the connection in A) replaces the database: the stored target B refuses, the lookup names A.
     */
    @Test fun aBackupWithBothTimetables() {
        val moved = connectedDeletedAndMovedToB(snapshot)
        val restored = apply(DatabaseMutation.restore(moved.beforeDelete, BackupRestore.Mode.replace), moved.inB)
        restored.timetables.count { !it.isDeleted } shouldBe 2
        failsWith(SchoolSyncError.ConnectedElsewhere) { plan(b, restored) }
        connected(restored) shouldBe a
        plan(a, restored).isEmpty shouldBe true
    }

    /**
     * A second phone still points at A: A is deleted there too (synced), the lookup names B, and a refresh into B with that phone's snapshot writes
     * nothing.
     */
    @Test fun aSecondPhoneStillPointingAtA() {
        val inB = connectedDeletedAndMovedToB(null).inB
        failsWith(SchoolSyncError.TimetableDeleted) { plan(a, inB) }
        connected(inB) shouldBe b
        plan(b, inB).isEmpty shouldBe true
    }

    /** Sign Out with Delete removes a subject the sync made only for its credits; connecting again brings it back, with them (Swift: `CreditsConnectionTests`). */
    @Test fun creditsOnlySubjectComesBackOnConnectingAgain() {
        val current = snapshot.copy(subjects = snapshot.subjects + SchoolSubject("code:KX/ONL", "Len kredity", credits = SubjectCredits(300)))
        fun TabulaDatabase.made() = subjects.first { it.id == id<Subject>("subject", "code:KX/ONL") }
        val connected = sync(null, a, database, current)
        connected.made().credits shouldBe SubjectCredits(300)
        val deleted = sync(current, a, connected, removal)
        deleted.made().isDeleted shouldBe true
        val again = apply(DatabaseMutation.applySchoolSyncInto(a, null, current, isConnecting = true, confirmed = true, today = today), deleted).made()
        again.isDeleted to again.credits shouldBe (false to SubjectCredits(300))
    }
}

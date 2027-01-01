import Foundation
import Testing
import TimetableCore
@testable import TimetableUI

/// SCHOOL_SYNC §2 "Into your own timetable" with the app's real steps: deleting the timetable the connection goes into
/// (`TimetableManagement.deleteMutation`), connecting again into another one, an undo of the deletion, a backup and a second
/// phone. Names and codes are invented.
@Suite("Own timetable connection across timetables")
struct OwnTimetableConnectionTests {
    static let a = Timetable.ID(UUID(uuidString: "00000000-0000-4000-8000-00000000000A")!)
    static let b = Timetable.ID(UUID(uuidString: "00000000-0000-4000-8000-00000000000B")!)
    static let algebra = Subject.ID(UUID(uuidString: "00000000-0000-4000-8000-0000000000A1")!)
    static let today = LocalDate("2027-01-10")!
    static let now = Date(timeIntervalSince1970: 1_799_000_000)

    static var database: TabulaDatabase {
        let meta = EntityMeta.created(at: HLCTimestamp(physicalMillis: 1_798_000_000_000, logical: 0, node: 1))
        return TabulaDatabase(
            settings: AppSettings(meta: .untouchedSingleton, profile: .university, activeTimetableID: a),
            timetables: [Timetable(id: a, meta: meta, name: "Môj rozvrh", timeStructure: .freeForm(defaultDurationMinutes: 90)),
                         Timetable(id: b, meta: meta, name: "Nový rozvrh", timeStructure: .freeForm(defaultDurationMinutes: 90), sortIndex: 1)],
            subjects: [Subject(id: algebra, meta: meta, timetableID: a, name: "Algebra (KX/ALG1)", color: ColorValue(red: 40, green: 90, blue: 160))])
    }

    static let snapshot = SchoolSnapshot(
        source: "mais", scope: "truni|c1|student", name: "MAIS",
        subjects: [SchoolSubject(externalID: "code:KX/ALG1", name: "Algebra 1"), SchoolSubject(externalID: "code:KX/FYZ", name: "Fyzika")],
        grades: SchoolPart(items: [SchoolGrade(externalID: "code:KX/ALG1|term:5001|final", subjectID: "code:KX/ALG1", title: "B",
                                               valueHundredths: 150, weightHundredths: 500, date: LocalDate("2027-01-05")!),
                                   SchoolGrade(externalID: "code:KX/FYZ|term:5001|final", subjectID: "code:KX/FYZ", title: "A",
                                               valueHundredths: 100, weightHundredths: 400, date: LocalDate("2027-01-06")!)],
                           range: LocalDateRange(start: LocalDate("2027-01-05")!, end: LocalDate("2027-01-06")!)),
        tasks: SchoolPart(items: [SchoolTask(externalID: "t1", subjectID: "code:KX/FYZ", title: "Protokol", kind: .homework,
                                             due: LocalDate("2027-01-15")!)],
                          range: LocalDateRange(start: today, end: LocalDate("2027-03-01")!)),
        exams: SchoolPart(items: [SchoolExam(externalID: "e1", subjectID: "code:KX/ALG1", title: "Algebra 1", kind: .final,
                                             date: LocalDate("2027-01-20")!)],
                          range: LocalDateRange(start: today, end: LocalDate("2029-01-09")!)))

    static let removal = SchoolSnapshot(source: "mais", scope: "truni|c1|student", name: "MAIS", subjects: [],
                                        grades: SchoolPart(items: []), tasks: SchoolPart(items: []), exams: SchoolPart(items: []))

    static func apply(_ mutation: DatabaseMutation, to database: TabulaDatabase) throws -> TabulaDatabase {
        var clock = HybridLogicalClock(node: 0x5D)
        clock.receive(database.latestTimestamp, now: now)
        let result = try mutation.apply(to: database, clock: &clock, now: now)
        let verdict = MutationValidation.verdict(for: mutation, before: database.validate(), after: result.validate())
        guard case .accepted = verdict else { Issue.record("rejected: \(verdict)"); return result }
        return result
    }

    static func sync(_ previous: SchoolSnapshot?, _ current: SchoolSnapshot = snapshot, into own: Timetable.ID,
                     in database: TabulaDatabase) throws -> TabulaDatabase {
        try apply(.applySchoolSync(previous: previous, current: current, into: own, confirmed: true, today: today), to: database)
    }

    static func plan(_ previous: SchoolSnapshot?, _ current: SchoolSnapshot = snapshot, into own: Timetable.ID,
                     in database: TabulaDatabase) throws -> SchoolSyncPlan {
        try SchoolSyncPlanner.plan(previous: previous, current: current, database: database, into: own, confirmed: true, today: today)
    }

    static func id<E>(_ kind: String, _ external: String) -> EntityID<E> {
        SchoolSyncPlanner.id(kind, external, source: "mais", scope: "truni|c1|student")
    }

    /// Connected into A, the student added topics, notes and a reminder to the exam and notes to the homework, then A is
    /// deleted (both left without a timetable) and the connection is made again into B.
    static func connectedDeletedAndMovedToB(previous: SchoolSnapshot?) throws -> (beforeDelete: TabulaDatabase, afterDelete: TabulaDatabase, inB: TabulaDatabase) {
        var db = try sync(nil, into: a, in: database)
        let exam = try #require(db.exams.firstIndex { $0.id == id("exam", "e1") })
        db.exams[exam].topics = ["Vektory"]
        db.exams[exam].notes = "Miestnosť 12"
        db.exams[exam].reminderOverride = ReminderOverride(isEnabled: false)
        let task = try #require(db.tasks.firstIndex { $0.id == id("task", "t1") })
        db.tasks[task].notes = "Nezabudnúť grafy"
        let delete = try #require(TimetableManagement.deleteMutation(a, in: db))
        let afterDelete = try apply(delete, to: db)
        #expect(afterDelete.exams.first { $0.id == id("exam", "e1") }.map { !$0.isDeleted && $0.timetableID == nil && $0.subjectID == nil } == true)
        #expect(afterDelete.tasks.first { $0.id == id("task", "t1") }.map { !$0.isDeleted && $0.timetableID == nil } == true)
        let inB = try sync(previous, into: b, in: afterDelete)
        return (db, afterDelete, inB)
    }

    // MARK: A. Exams and tasks of a deleted timetable

    /// The exam and the homework that lost their timetable join B with a live subject there, and keep everything the student
    /// added; the grades (deleted with A) are made again in B. As a new connection and as a refresh.
    @Test(arguments: [false, true]) func examsAndTasksOfADeletedTimetableAreTakenOver(asRefresh: Bool) throws {
        let (_, _, inB) = try Self.connectedDeletedAndMovedToB(previous: asRefresh ? Self.snapshot : nil)
        let live = Set(inB.subjects.filter { !$0.isDeleted && $0.timetableID == Self.b }.map(\.id))
        let exam = try #require(inB.exams.first { $0.id == Self.id("exam", "e1") })
        #expect(!exam.isDeleted && exam.timetableID == Self.b && exam.subjectID.map(live.contains) == true)
        #expect(exam.topics == ["Vektory"] && exam.notes == "Miestnosť 12" && exam.reminderOverride == ReminderOverride(isEnabled: false))
        let task = try #require(inB.tasks.first { $0.id == Self.id("task", "t1") })
        #expect(!task.isDeleted && task.timetableID == Self.b && task.subjectID.map(live.contains) == true)
        #expect(task.notes == "Nezabudnúť grafy")
        let grades = inB.grades.filter { !$0.isDeleted }
        #expect(grades.count == 2 && grades.allSatisfy { $0.timetableID == Self.b && live.contains($0.subjectID) })
        // Settled: the next refresh writes nothing.
        #expect(try Self.plan(Self.snapshot, into: Self.b, in: inB).isEmpty)
    }

    /// A homework of the student's own without a timetable is not taken over (only this connection's derived IDs are).
    @Test func anOwnItemWithoutATimetableStaysAlone() throws {
        var db = Self.database
        let own = TaskItem(id: TaskItem.ID(UUID()), meta: EntityMeta.created(at: HLCTimestamp(physicalMillis: 1_798_000_000_000, logical: 0, node: 1)),
                           title: "Kúpiť zošit")
        db.tasks.append(own)
        let after = try Self.sync(nil, into: Self.b, in: db)
        #expect(after.tasks.first { $0.id == own.id } == own)
    }

    // MARK: C. Not stuck in connectedElsewhere

    /// An undo of A's deletion after the connection moved to B brings A's rows back (the grades, subjects and exam with them).
    /// B refuses a refresh, the lookup names A, a refresh there works, and a removal from B clears everything.
    @Test func anUndoOfTheDeletionAfterMovingToB() throws {
        let (before, afterDelete, inB) = try Self.connectedDeletedAndMovedToB(previous: Self.snapshot)
        // What an undo of the deletion does: every row the deletion changed gets its earlier version back.
        var undone = inB
        func restore<E: SyncEntity>(_ path: WritableKeyPath<TabulaDatabase, [E]>) {
            let deleted = Dictionary(afterDelete[keyPath: path].map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
            for row in before[keyPath: path] where deleted[row.id] != row {
                if let index = undone[keyPath: path].firstIndex(where: { $0.id == row.id }) { undone[keyPath: path][index] = row }
            }
        }
        restore(\.timetables); restore(\.subjects); restore(\.grades); restore(\.tasks); restore(\.exams)
        #expect(undone.timetables.allSatisfy { !$0.isDeleted })
        #expect(throws: SchoolSyncError.connectedElsewhere) { try Self.plan(Self.snapshot, into: Self.b, in: undone) }
        #expect(SchoolSyncPlanner.connectedTimetable(previous: Self.snapshot, current: Self.snapshot, database: undone) == Self.a)
        // Keep syncing in A: the subject the sync made in B for Algebra (A's own Algebra was deleted then) is used no more and goes.
        let inA = try Self.sync(Self.snapshot, into: Self.a, in: undone)
        #expect(inA.subjects.filter { !$0.isDeleted && $0.timetableID == Self.b }.isEmpty)
        #expect(try Self.plan(Self.snapshot, into: Self.a, in: inA).isEmpty)
        // Or remove it, asked from B: the grades go in A; the exam and the homework the student added to stay (touched items).
        let removed = try Self.sync(Self.snapshot, Self.removal, into: Self.b, in: undone)
        #expect(removed.grades.allSatisfy { $0.isDeleted })
        #expect(removed.exams.first { $0.id == Self.id("exam", "e1") }.map { !$0.isDeleted && $0.topics == ["Vektory"] } == true)
        #expect(removed.tasks.first { $0.id == Self.id("task", "t1") }.map { !$0.isDeleted } == true)
        #expect(removed.subjects.first { $0.id == Self.algebra }.map { !$0.isDeleted } == true)
        #expect(removed.subjects.filter { !$0.isDeleted && $0.timetableID == Self.b }.isEmpty)
    }

    /// A backup from before the deletion (both timetables, the connection in A) replaces the database: the stored target B
    /// refuses, the lookup names A.
    @Test func aBackupWithBothTimetables() throws {
        let (before, _, inB) = try Self.connectedDeletedAndMovedToB(previous: Self.snapshot)
        let restored = try Self.apply(.restore(before, mode: .replace), to: inB)
        #expect(restored.timetables.filter { !$0.isDeleted }.count == 2)
        #expect(throws: SchoolSyncError.connectedElsewhere) { try Self.plan(Self.snapshot, into: Self.b, in: restored) }
        #expect(SchoolSyncPlanner.connectedTimetable(previous: Self.snapshot, current: Self.snapshot, database: restored) == Self.a)
        #expect(try Self.plan(Self.snapshot, into: Self.a, in: restored).isEmpty)
    }

    /// A second phone still points at A: A is deleted there too (synced), the lookup names B, and a refresh into B with that
    /// phone's snapshot writes nothing.
    @Test func aSecondPhoneStillPointingAtA() throws {
        let (_, _, inB) = try Self.connectedDeletedAndMovedToB(previous: nil)
        #expect(throws: SchoolSyncError.timetableDeleted) { try Self.plan(Self.snapshot, into: Self.a, in: inB) }
        let target = try #require(SchoolSyncPlanner.connectedTimetable(previous: Self.snapshot, current: Self.snapshot, database: inB))
        #expect(target == Self.b)
        #expect(try Self.plan(Self.snapshot, into: target, in: inB).isEmpty)
    }
}

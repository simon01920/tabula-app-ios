import Foundation
import Testing
import TimetableCore
@testable import TimetableUI

/// `DatabaseMutation.markAbsence` / `clearAbsence` / `toggleAbsence` and the timetable-management deletions
/// (ABSENCES.md: lesson and subject deletion keep records, timetable deletion tombstones them).
@Suite("Absence mutations")
struct AbsenceMutationTests {
    private static func id<T>(_ n: Int) -> EntityID<T> {
        EntityID(UUID(uuidString: String(format: "000000AB-0000-4000-8000-%012X", n))!)
    }

    private static let context = CalendarContext(timeZone: TimeZone(identifier: "Europe/Bratislava")!, firstWeekday: .monday)
    private static let tt: Timetable.ID = id(1), other: Timetable.ID = id(2)
    private static let math: Subject.ID = id(10)
    private static let seminar: Lesson.ID = id(20)
    private static let monday = LocalDate("2026-10-05")!
    /// Monday 2026-10-05 12:00 in Bratislava (after the 08:00 seminar).
    private static let afterSeminar = context.date(monday, LocalTime("12:00")!)

    private static func database() -> TabulaDatabase {
        let meta = EntityMeta.created(at: HLCTimestamp(physicalMillis: 1_759_000_000_000, logical: 0, node: 1))
        return TabulaDatabase(
            settings: AppSettings(meta: .untouchedSingleton, profile: .university, activeTimetableID: tt),
            timetables: [Timetable(id: tt, meta: meta, name: "Uni", timeStructure: .freeForm(defaultDurationMinutes: 90)),
                         Timetable(id: other, meta: meta, name: "Other", timeStructure: .freeForm(defaultDurationMinutes: 45),
                                   sortIndex: 1)],
            subjects: [Subject(id: math, meta: meta, timetableID: tt, name: "Math", color: ColorValue(red: 40, green: 90, blue: 160))],
            lessons: [Lesson(id: seminar, meta: meta, timetableID: tt, subjectID: math, occurrence: .every(.monday),
                             slot: .time(start: LocalTime("08:00")!, end: LocalTime("09:30")!), lessonType: .seminar)])
    }

    private func apply(_ mutation: DatabaseMutation, to database: TabulaDatabase,
                       now: Date = AbsenceMutationTests.afterSeminar) throws(MutationError) -> TabulaDatabase {
        var clock = HybridLogicalClock(node: 0xAB)
        clock.receive(database.latestTimestamp, now: now)
        return try mutation.apply(to: database, clock: &clock, now: now)
    }

    private func total(_ db: TabulaDatabase) -> Int {
        AbsenceCounter.summary(of: Self.tt, in: db, today: Self.monday, context: Self.context).total
    }

    @Test func markClearAndToggle() throws {
        let start = Self.database()
        let marked = try apply(.markAbsence(lessonID: Self.seminar, date: Self.monday, context: Self.context), to: start)
        #expect(marked.absences.count == 1 && total(marked) == 1)
        #expect(marked.absences[0].meta.createdAt > .zero)   // stamped like every mutation
        let again = try apply(.markAbsence(lessonID: Self.seminar, date: Self.monday, context: Self.context), to: marked)
        #expect(again == marked)   // idempotent
        let cleared = try apply(.toggleAbsence(lessonID: Self.seminar, date: Self.monday, context: Self.context), to: marked)
        #expect(cleared.absences.count == 1 && cleared.absences[0].isDeleted && total(cleared) == 0)
        #expect(try apply(.clearAbsence(lessonID: Self.seminar, date: Self.monday), to: cleared) == cleared)
        let restored = try apply(.toggleAbsence(lessonID: Self.seminar, date: Self.monday, context: Self.context), to: cleared)
        #expect(restored.absences.count == 1 && total(restored) == 1)
    }

    @Test func futureOccurrencesAreRejected() {
        let early = Self.context.date(Self.monday, LocalTime("07:30")!)
        #expect(throws: MutationError.absenceRejected(.notStarted)) {
            try apply(.markAbsence(lessonID: Self.seminar, date: Self.monday, context: Self.context), to: Self.database(), now: early)
        }
        #expect(throws: MutationError.absenceRejected(.notScheduled)) {
            try apply(.toggleAbsence(lessonID: Self.seminar, date: Self.monday.adding(days: 1), context: Self.context),
                      to: Self.database(), now: early.addingTimeInterval(7 * 86_400))
        }
    }

    @Test func lessonAndSubjectDeletionKeepRecords() throws {
        let marked = try apply(.markAbsence(lessonID: Self.seminar, date: Self.monday, context: Self.context), to: Self.database())
        let noLesson = try apply(TimetableManagement.deleteLessonMutation(Self.seminar, in: marked), to: marked)
        #expect(noLesson.absences == marked.absences && total(noLesson) == 1)
        let noSubject = try apply(TimetableManagement.deleteSubjectMutation(Self.math, in: marked), to: marked)
        #expect(noSubject.absences == marked.absences && total(noSubject) == 1)
        let group = AbsenceGroup(subjectID: Self.math, lessonType: .seminar)
        #expect(AbsenceCounter.summary(of: Self.tt, in: noSubject, today: Self.monday, context: Self.context)
            .count(for: group)?.count == 1)
    }

    @Test func timetableDeletionTombstonesItsRecords() throws {
        let marked = try apply(.markAbsence(lessonID: Self.seminar, date: Self.monday, context: Self.context), to: Self.database())
        #expect(TimetableManagement.impact(of: Self.tt, in: marked).absences == 1)
        let deleted = try apply(try #require(TimetableManagement.deleteMutation(Self.tt, in: marked)), to: marked)
        #expect(deleted.absences.count == 1 && deleted.absences.allSatisfy(\.isDeleted))
        #expect(!deleted.validate().contains { $0.severity == .error })
    }

    /// Device A deleted the timetable before it saw device B's mark: applying the sync tombstones the orphan once.
    @Test func syncCleansUpRecordsOfADeletedTimetable() throws {
        let marked = try apply(.markAbsence(lessonID: Self.seminar, date: Self.monday, context: Self.context), to: Self.database())
        var remote = Self.database()
        var clockA = HybridLogicalClock(node: 0xA)
        clockA.receive(marked.latestTimestamp, now: Self.afterSeminar)
        remote.timetables[0] = try MutationStamper.delete(remote.timetables[0], clock: &clockA, now: Self.afterSeminar)
        let merged = try apply(.mergeRemote(remote), to: marked)
        #expect(merged.timetables[0].isDeleted && merged.absences.count == 1 && merged.absences[0].isDeleted)
        #expect(AbsenceCounter.orphanedRecordIDs(in: merged).isEmpty)
        let again = try apply(.mergeRemote(remote), to: merged)
        #expect(again == merged)   // nothing left to clean: no further writes
    }

    @Test func removingTheSampleTimetableRemovesItsAbsences() throws {
        let start = Self.database()
        let record = SampleContent.record(for: Self.tt, in: start)
        let marked = try apply(.markAbsence(lessonID: Self.seminar, date: Self.monday, context: Self.context), to: start)
        #expect(SampleContent.impact(of: record, in: marked).addedByUser == 1)   // the user's own record
        let removed = try apply(try #require(SampleContent.removalMutation(record, in: marked)), to: marked)
        #expect(removed.absences.count == 1 && removed.absences[0].isDeleted)
    }

    /// Share import "Replace" deletes the replaced timetable through `deleteMutation`, so its absences go with it; the
    /// confirmation counts them with `TimetableManagement.impact(of:in:).absences`.
    @Test func replacingOnImportRemovesTheAbsences() throws {
        let marked = try apply(.markAbsence(lessonID: Self.seminar, date: Self.monday, context: Self.context), to: Self.database())
        let payload = try ShareExport.makePayload(from: marked, timetableID: Self.tt, includeTasks: false).payload
        let replaced = try apply(.importShared(payload, replacing: Self.tt), to: marked)
        #expect(replaced.absences.allSatisfy(\.isDeleted) && replaced.absences.count == 1)
    }
}

import Foundation
import Testing
@testable import TimetableCore

/// §4.1: a chosen result with exams and no lessons goes into the student's active timetable.
extension ICSSingleEventsTests {
    @Test func examsGoIntoAnExistingTimetable() throws {
        // The student's timetable: Fyzika and Matematika, one exam already added by hand.
        let lessons = try T.run(T.calendar([
            Self.event("Fyzika", "UID:1\nDTSTART:20270104T080000\nDTEND:20270104T093000\nRRULE:FREQ=WEEKLY;COUNT=4"),
            Self.event("Matematika", "UID:2\nDTSTART:20270105T080000\nDTEND:20270105T093000\nRRULE:FREQ=WEEKLY;COUNT=4"),
        ].joined(separator: "\n")), languages: ["sk"])
        var ids = SequentialIDGenerator(namespace: 0xE3), clock = TestClock()
        let imported = try ShareImport.materialize(lessons.payload, ids: &ids, clock: &clock, now: Fixture.now)
        let database = try imported.inserted(into: TabulaDatabase(settings: AppSettings(meta: Fixture.meta())))
        let timetable = imported.timetable.id
        let subject = { (name: String) in database.subjects.first { $0.name == name }?.id }

        let file = try T.run(T.calendar([
            Self.event("Zápočet z fyziky", "UID:1\nDTSTART:20270201T100000\nDTEND:20270201T120000"),
            Self.event("Skúška z matematiky", "UID:2\nDTSTART:20270203T090000\nDTEND:20270203T110000"),
            Self.event("Skúška z chémie", "UID:3\nDTSTART;VALUE=DATE:20270205"),
        ].joined(separator: "\n")), languages: ["sk"])
        let shared = try file.payload(choices: file.suggestedChoices).exams
        #expect(shared.count == 3 && shared.allSatisfy { $0.subject == nil })

        let first = ICSImportResult.exams(shared, into: timetable, of: database, ids: &ids, clock: &clock, now: Fixture.now)
        #expect(first.skipped == 0 && first.exams.map(\.title) == ["Zápočet z fyziky", "Skúška z matematiky", "Skúška z chémie"])
        #expect(first.exams.map(\.subjectID) == [subject("Fyzika"), subject("Matematika"), nil])
        #expect(first.exams.allSatisfy { $0.timetableID == timetable } && first.exams.map(\.kind) == [.test, .final, .final])
        #expect(first.exams[1].start == LocalTime("09:00") && first.exams[2].start == nil)

        // The same file again: nothing new, all counted.
        var after = database
        after.exams += first.exams
        let second = ICSImportResult.exams(shared, into: timetable, of: after, ids: &ids, clock: &clock, now: Fixture.now)
        #expect(second.exams.isEmpty && second.skipped == 3)
        // The student typed one of them in another case: still the same exam.
        var typed = after
        typed.exams[typed.exams.count - 1].title = typed.exams[typed.exams.count - 1].title.uppercased()
        #expect(ICSImportResult.exams(shared, into: timetable, of: typed, ids: &ids, clock: &clock, now: Fixture.now).skipped == 3)
        // Twice in one go: once.
        let doubled = ICSImportResult.exams(shared + shared, into: timetable, of: database, ids: &ids, clock: &clock, now: Fixture.now)
        #expect(doubled.exams.count == 3 && doubled.skipped == 3)
        // Another timetable's exams do not count, nor its subjects.
        let other = Timetable.ID(UUID())
        let elsewhere = ICSImportResult.exams(shared, into: other, of: after, ids: &ids, clock: &clock, now: Fixture.now)
        #expect(elsewhere.skipped == 0 && elsewhere.exams.allSatisfy { $0.subjectID == nil })
    }
}

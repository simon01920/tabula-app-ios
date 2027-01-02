import Foundation
import Testing
@testable import TimetableCore

/// Review F1: a file with only exam days (all-day) is no "noLessons" error.
extension ICSSingleEventsTests {
    @Test func aFileWithOnlyExamDays() throws {
        let result = try T.run(T.calendar([
            Self.event("Skúška", "UID:1\nDTSTART;VALUE=DATE:20270201"),
            Self.event("Zápočet", "UID:2\nDTSTART;VALUE=DATE:20270203"),
            Self.event("Rector's Day", "UID:3\nDTSTART;VALUE=DATE:20270204"),
        ].joined(separator: "\n")), languages: ["sk"])
        #expect(result.occurrences.isEmpty && result.payload.lessons.isEmpty && result.notices == [.allDay(1)])
        #expect(Self.lines(result.singles) == ["2027-02-01 all-day Skúška - exam/final", "2027-02-03 all-day Zápočet - exam/test"])
        let payload = try result.payload(choices: result.suggestedChoices)
        #expect(payload.lessons.isEmpty && payload.exams.map(\.date) == [Fixture.date("2027-02-01"), Fixture.date("2027-02-03")])
        #expect(payload.timetable.timeStructure == .freeForm(defaultDurationMinutes: 45))
        #expect(throws: ICSImportError.noLessons) { try result.payload(choices: [.leaveOut, .leaveOut]) }
        #expect(result.draft(choices: [.leaveOut, .exam]).exams.count == 1)
        // Without an exam day it stays an error.
        #expect(throws: ICSImportError.noLessons) { try T.run(T.calendar(Self.event("Rector's Day", "UID:1\nDTSTART;VALUE=DATE:20270201"))) }
    }
}

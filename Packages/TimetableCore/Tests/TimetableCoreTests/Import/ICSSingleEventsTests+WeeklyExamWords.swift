import Foundation
import Testing
@testable import TimetableCore

/// Review F2: a weekly course whose name has an exam word is listed, but suggested as a lesson (its slot has over 2 dates).
extension ICSSingleEventsTests {
    @Test func aWeeklyCourseWithAnExamWordStaysALesson() throws {
        let weekly = T.calendar([
            Self.event("Test Driven Development", "UID:1\nDTSTART:20270104T080000\nDTEND:20270104T093000\nRRULE:FREQ=WEEKLY;COUNT=13"),
            Self.event("Clinical Examination", "UID:2\nDTSTART:20270105T080000\nDTEND:20270105T093000\nRRULE:FREQ=WEEKLY;COUNT=13"),
            Self.event("Kvíz", "UID:3\nDTSTART:20270106T150000\nDTEND:20270106T160000\nRRULE:FREQ=WEEKLY;COUNT=13"),
        ].joined(separator: "\n"))
        let result = try T.checked(weekly, languages: ["sk"])
        #expect(result.singles.count == 39 && result.singles.allSatisfy { $0.suggestion == .lesson && $0.examKind != nil })
        // The default result is today's import.
        #expect(try result.payload(choices: result.suggestedChoices) == result.payload)

        // Twice in its slot is still an exam.
        let twice = try T.checked(T.calendar(
            Self.event("Midterm", "UID:1\nDTSTART:20270301T120000\nDTEND:20270301T130000\nRRULE:FREQ=WEEKLY;COUNT=2")))
        #expect(twice.suggestedChoices == [.exam, .exam])
        let thrice = try T.checked(T.calendar(
            Self.event("Midterm", "UID:1\nDTSTART:20270301T120000\nDTEND:20270301T130000\nRRULE:FREQ=WEEKLY;COUNT=3")))
        #expect(thrice.suggestedChoices == [.lesson, .lesson, .lesson])
        // Three separate one-off events at one slot: each happens once, so each is an exam.
        let separate = try T.checked(T.calendar(["01", "08", "15"].map {
            Self.event("Midterm", "UID:\($0)\nDTSTART:202703\($0)T120000\nDTEND:202703\($0)T130000")
        }.joined(separator: "\n")))
        #expect(separate.suggestedChoices == [.exam, .exam, .exam])
    }
}

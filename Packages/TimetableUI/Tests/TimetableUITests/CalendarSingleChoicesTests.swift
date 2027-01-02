import Foundation
import Testing
import TimetableCore
@testable import TimetableUI

@Suite("Calendar import: one-time events section")
struct CalendarSingleChoicesTests {
    private static func calendar(_ events: [String]) -> Data {
        Data((["BEGIN:VCALENDAR", "VERSION:2.0"] + events + ["END:VCALENDAR"]).joined(separator: "\r\n").utf8)
    }

    private static func event(_ summary: String, _ start: String, _ end: String, extra: String = "") -> String {
        "BEGIN:VEVENT\r\nUID:\(summary)\(start)\r\nSUMMARY:\(summary)\r\nDTSTART\(start)\r\n" + (end.isEmpty ? "" : "DTEND\(end)\r\n")
            + (extra.isEmpty ? "" : extra + "\r\n") + "END:VEVENT"
    }

    private static func result(_ data: Data) throws -> ICSImportResult {
        try ICSImport.result(from: data, timeZone: TimeZone(identifier: "Europe/Bratislava")!, today: LocalDate("2026-12-28")!,
                             languages: ["sk"], name: "Rozvrh", breakName: "Bez vyučovania")
    }

    /// The route fixture's shape: weekly lessons, two exams, a "zápočet", a one-off lecture, an exam day.
    private static let semester = calendar([
        event("Matematika", ":20270104T080000", ":20270104T093000", extra: "RRULE:FREQ=WEEKLY;COUNT=12"),
        event("Fyzika", ":20270105T100000", ":20270105T113000", extra: "RRULE:FREQ=WEEKLY;COUNT=12"),
        event("Matematika – skúška", ":20270201T090000", ":20270201T110000"),
        event("Fyzika skúška", ":20270203T090000", ":20270203T110000"),
        event("Zápočet z fyziky", ":20270122T100000", ":20270122T113000"),
        event("Beseda o robotike", ":20270114T140000", ":20270114T153000"),
        event("Skúška z chémie", ";VALUE=DATE:20270205", ""),
    ])

    @Test func suggestionsAreChosenAndChangeable() throws {
        let result = try Self.result(Self.semester)
        var model = CalendarSingleChoices(events: result.singles)
        #expect(result.singles.map(\.subject) == ["Beseda o robotike", "Zápočet z fyziky", "Matematika – skúška", "Fyzika skúška",
                                                  "Skúška z chémie"])
        #expect(model.choices == [.lesson, .exam, .exam, .exam, .exam] && model.hiddenCount == 0 && model.commonChoice == nil)
        #expect(model.count(of: .exam) == 4 && model.count(of: .lesson) == 1)

        model.choose(.lesson, at: 4)   // a day without a time is no lesson
        #expect(model.choices[4] == .exam)
        model.choose(.leaveOut, at: 1)
        #expect(model.choices[1] == .leaveOut)
        model.choose(.exam, at: 99)    // out of range: nothing
        #expect(model.choices.count == 5)

        let payload = try result.payload(choices: model.choices)
        #expect(payload.exams.map(\.title) == ["Matematika – skúška", "Fyzika skúška", "Skúška z chémie"])
        #expect(payload.exams.map { $0.subject.map { payload.subjects[$0].name } } == ["Matematika", "Fyzika", nil])
        #expect(payload.lessons.count == 3)   // the two weekly lessons and the one-off lecture
    }

    @Test func bulkChoiceSkipsWhatAnEventCannotBe() throws {
        var model = CalendarSingleChoices(events: try Self.result(Self.semester).singles)
        model.chooseAll(.lesson)
        #expect(model.choices == [.lesson, .lesson, .lesson, .lesson, .exam] && model.commonChoice == nil)
        model.chooseAll(.leaveOut)
        #expect(model.commonChoice == .leaveOut && model.count(of: .leaveOut) == 5)
        model.chooseAll(.exam)
        #expect(model.commonChoice == .exam)
    }

    @Test func adjustableStepsThroughTheOfferedChoices() throws {
        var model = CalendarSingleChoices(events: try Self.result(Self.semester).singles)
        model.step(at: 0, by: 1)        // lesson → leave out
        #expect(model.choices[0] == .leaveOut)
        model.step(at: 0, by: 1)        // stays at the end
        #expect(model.choices[0] == .leaveOut)
        model.step(at: 0, by: -2)       // → exam
        #expect(model.choices[0] == .exam)
        model.step(at: 4, by: 1)        // the exam day: exam → leave out, never a lesson
        #expect(model.choices[4] == .leaveOut)
        model.step(at: 4, by: -1)
        #expect(model.choices[4] == .exam)
    }

    @Test func manyEventsShowALimitFirst() throws {
        let events = (0..<1000).map { index -> String in
            let day = LocalDate("2027-01-04")!.adding(days: index / 2).isoString.replacingOccurrences(of: "-", with: "")
            return Self.event("Skúška", ":\(day)T\(index % 2 == 0 ? "08" : "10")0000", ":\(day)T\(index % 2 == 0 ? "08" : "10")3000")
        }
        let result = try Self.result(Self.calendar(events))
        var model = CalendarSingleChoices(events: result.singles)
        #expect(model.visibleIndices == 0..<CalendarSingleChoices.visibleLimit && model.hiddenCount == 980)
        model.showAll()
        #expect(model.visibleIndices == 0..<1000 && model.hiddenCount == 0)
        model.chooseAll(.leaveOut)
        #expect(model.commonChoice == .leaveOut)
        #expect(throws: ICSImportError.noLessons) { try result.payload(choices: model.choices) }
        model.chooseAll(.exam)
        #expect(try result.payload(choices: model.choices).exams.count == 1000)
    }

    @Test func noSinglesNoSection() throws {
        let result = try Self.result(Self.calendar([Self.event("Matematika", ":20270104T080000", ":20270104T093000",
                                                               extra: "RRULE:FREQ=WEEKLY;COUNT=12")]))
        let model = CalendarSingleChoices(events: result.singles)
        #expect(model.events.isEmpty && model.visibleIndices.isEmpty && model.hiddenCount == 0)
        #expect(try result.payload(choices: model.choices) == result.payload)
    }
}

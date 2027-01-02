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
        #expect(model.choices == [.lesson, .exam, .exam, .exam, .exam] && model.hiddenCount == 0 && model.groups == [.exam, .lesson])
        #expect(model.commonChoice(suggested: .exam) == .exam && model.commonChoice(suggested: .lesson) == .lesson)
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

    @Test func bulkChoiceStaysInItsGroupAndSkipsWhatAnEventCannotBe() throws {
        var model = CalendarSingleChoices(events: try Self.result(Self.semester).singles)
        model.chooseAll(.lesson, suggested: .exam)
        #expect(model.choices == [.lesson, .lesson, .lesson, .lesson, .exam] && model.commonChoice(suggested: .exam) == nil)
        model.chooseAll(.leaveOut, suggested: .exam)
        #expect(model.commonChoice(suggested: .exam) == .leaveOut && model.choices[0] == .lesson)   // the lecture is not touched
        model.chooseAll(.exam, suggested: .lesson)
        #expect(model.choices == [.exam, .leaveOut, .leaveOut, .leaveOut, .leaveOut])
    }

    /// Review F2: a weekly course named like an exam is listed as lessons; "all exams" does not reach it.
    @Test func aWeeklyCourseWithAnExamWordIsNotInTheExamGroup() throws {
        let result = try Self.result(Self.calendar([
            Self.event("Kvíz", ":20270106T150000", ":20270106T160000", extra: "RRULE:FREQ=WEEKLY;COUNT=13"),
            Self.event("Skúška z chémie", ";VALUE=DATE:20270205", ""),
        ]))
        var model = CalendarSingleChoices(events: result.singles)
        #expect(model.count(of: .lesson) == 13 && model.count(of: .exam) == 1 && model.groups == [.exam, .lesson])
        model.chooseAll(.leaveOut, suggested: .exam)
        #expect(model.count(of: .lesson) == 13 && model.count(of: .leaveOut) == 1)
        #expect(try result.payload(choices: model.choices) == result.payload)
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
        #expect(model.groups == [.exam])   // each event happens once: suggested as exams
        model.chooseAll(.leaveOut, suggested: .exam)
        #expect(model.commonChoice(suggested: .exam) == .leaveOut)
        #expect(throws: ICSImportError.noLessons) { try result.payload(choices: model.choices) }
        model.chooseAll(.exam, suggested: .exam)
        #expect(try result.payload(choices: model.choices).exams.count == 1000)
    }

    @Test func noSinglesNoSection() throws {
        let result = try Self.result(Self.calendar([Self.event("Matematika", ":20270104T080000", ":20270104T093000",
                                                               extra: "RRULE:FREQ=WEEKLY;COUNT=12")]))
        let model = CalendarSingleChoices(events: result.singles)
        #expect(model.events.isEmpty && model.visibleIndices.isEmpty && model.hiddenCount == 0)
        #expect(try result.payload(choices: model.choices) == result.payload)
    }

    @Test func examsWithoutLessonsGoIntoTheActiveTimetable() {
        let active = Timetable.ID(UUID())
        #expect(CalendarImportDestination(lessonCount: 0, examCount: 3, activeTimetable: active) == .examsInto(active))
        #expect(CalendarImportDestination(lessonCount: 0, examCount: 3, activeTimetable: nil) == .newTimetable)   // no timetable yet
        #expect(CalendarImportDestination(lessonCount: 5, examCount: 3, activeTimetable: active) == .newTimetable)
        #expect(CalendarImportDestination(lessonCount: 0, examCount: 0, activeTimetable: active) == .newTimetable)
    }

    @Test func addCalendarExamsChangesOnlyTheExams() throws {
        let before = SampleScenarios.secondary().database
        let timetable = try #require(before.settings.activeTimetableID)
        let subject = try #require(before.subjects.first { $0.timetableID == timetable && !$0.isDeleted })
        let shared = [ShareExam(title: subject.name + " test", kind: .test, date: LocalDate("2027-02-01")!, start: LocalTime("08:00")),
                      ShareExam(title: "Nothing like a subject", date: LocalDate("2027-02-02")!)]
        var clock = HybridLogicalClock(node: 0xE4)
        clock.receive(before.latestTimestamp, now: Date(timeIntervalSince1970: 1_800_000_000))
        let after = try DatabaseMutation.addCalendarExams(shared, to: timetable).apply(to: before, clock: &clock, now: Date(timeIntervalSince1970: 1_800_000_000))
        let added = after.exams.filter { !before.exams.map(\.id).contains($0.id) }
        #expect(added.map(\.title) == [subject.name + " test", "Nothing like a subject"])
        #expect(added.map(\.subjectID) == [subject.id, nil] && added.allSatisfy { $0.timetableID == timetable })
        var rest = after
        rest.exams = before.exams
        #expect(rest == before)   // nothing else of the database changed
        // Again: already there, nothing added.
        let again = try DatabaseMutation.addCalendarExams(shared, to: timetable).apply(to: after, clock: &clock, now: Date(timeIntervalSince1970: 1_800_000_001))
        #expect(again.exams.count == after.exams.count)
        // A missing timetable is refused.
        let missing = Timetable.ID(UUID())
        #expect(throws: MutationError.notFound(.timetable, missing.uuid)) {
            try DatabaseMutation.addCalendarExams(shared, to: missing).apply(to: before, clock: &clock, now: Date(timeIntervalSince1970: 1_800_000_002))
        }
    }
}

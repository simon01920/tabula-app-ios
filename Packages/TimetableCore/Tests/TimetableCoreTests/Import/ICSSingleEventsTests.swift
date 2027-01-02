import Foundation
import Testing
@testable import TimetableCore

/// STUDENT_TOOLS §4.1: one-time events of a calendar import, their suggestions and the student's choice per event.
@Suite("Calendar import: one-time events")
struct ICSSingleEventsTests {
    typealias T = ICSImportTests

    static func event(_ summary: String, _ lines: String) -> String { T.event(lines, summary: summary) }

    /// Weekly lessons, a one-off talk, two exams by name, one by category in a weekly slot, an exam day, a holiday.
    static let semester = T.calendar([
        event("Math", "UID:1\nLOCATION:A1\nDTSTART:20270104T080000\nDTEND:20270104T093000\nRRULE:FREQ=WEEKLY;COUNT=10"),
        event("Physics (Lecture)", "UID:2\nDTSTART:20270106T100000\nDTEND:20270106T113000\nRRULE:FREQ=WEEKLY;COUNT=10"),
        event("Robotics talk", "UID:3\nDTSTART:20270115T140000\nDTEND:20270115T153000"),
        event("Math exam", "UID:4\nLOCATION:Aula\nDTSTART:20270222T090000\nDTEND:20270222T110000"),
        event("Math", "UID:5\nCATEGORIES:Exam\nLOCATION:A1\nDTSTART:20270315T080000\nDTEND:20270315T093000"),
        event("Skúška z fyziky", "UID:6\nDTSTART;VALUE=DATE:20270224\nDTEND;VALUE=DATE:20270225"),
        event("Rector's Day", "UID:7\nDTSTART;VALUE=DATE:20270113"),
    ].joined(separator: "\n"))

    static func lines(_ singles: [ICSSingleEvent]) -> [String] {
        singles.map { single in
            let time = single.start.map { "\($0)-\(single.end!)" } ?? "all-day"
            return "\(single.date) \(time) \(single.subject) \(single.room ?? "-") \(single.suggestion.rawValue)"
                + (single.examKind.map { "/" + $0.rawValue } ?? "")
        }
    }

    /// Resolved lessons of `payload` must be the file's occurrences without the events that are no longer lessons.
    static func checkInvariant(_ result: ICSImportResult, _ choices: [ICSSingleChoice], context: CalendarContext = T.bratislava) throws {
        let removed = Set(zip(result.singles, choices).compactMap { $1 == .lesson ? nil : $0.occurrence })
        let payload = try result.payload(choices: choices)
        #expect(try T.lines(T.resolved(payload, context: context)) == T.lines(result.occurrences.filter { !removed.contains($0) }))
        #expect(payload.exams.count == choices.enumerated().filter { $1 == .exam && result.singles[$0].choices.contains(.exam) }.count)
    }

    /// Lesson for every timed event, nothing for the all-day ones: today's import.
    static func allLessons(_ result: ICSImportResult) -> [ICSSingleChoice] {
        result.singles.map { $0.start == nil ? .leaveOut : .lesson }
    }

    // MARK: Classification

    @Test func singlesAreApartFromTheWeeklyLessons() throws {
        let result = try T.checked(Self.semester)
        #expect(Self.lines(result.singles) == [
            "2027-01-15 14:00-15:30 Robotics talk - lesson",
            "2027-02-22 09:00-11:00 Math exam Aula exam/final",
            "2027-02-24 all-day Skúška z fyziky - exam/final",
            "2027-03-15 08:00-09:30 Math A1 exam/final",   // an exam by category, once, at the weekly lesson's slot
        ])
        #expect(result.notices == [.allDay(1)])   // the exam day is offered, not counted
        #expect(result.singles.map(\.choices) == [ICSSingleChoice.allCases, ICSSingleChoice.allCases, [.exam, .leaveOut], ICSSingleChoice.allCases])
    }

    @Test func aWeeklySeriesThatSaysExamIsListedDateByDate() throws {
        let result = try T.checked(T.calendar([
            Self.event("Quiz", "UID:1\nDTSTART:20270108T120000\nDTEND:20270108T123000\nRRULE:FREQ=WEEKLY;COUNT=3"),
            Self.event("Math", "UID:2\nDTSTART:20270104T080000\nDTEND:20270104T093000\nRRULE:FREQ=WEEKLY;COUNT=3"),
        ].joined(separator: "\n")))
        #expect(Self.lines(result.singles) == ["2027-01-08 12:00-12:30 Quiz - lesson/quiz", "2027-01-15 12:00-12:30 Quiz - lesson/quiz",
                                               "2027-01-22 12:00-12:30 Quiz - lesson/quiz"])
    }

    @Test func aFileWithoutSinglesHasNone() throws {
        let result = try T.checked(T.calendar(Self.event("Math", "UID:1\nDTSTART:20270104T080000\nDTEND:20270104T093000\nRRULE:FREQ=WEEKLY;COUNT=5")))
        #expect(result.singles.isEmpty && result.notices.isEmpty)
        #expect(try result.payload(choices: []) == result.payload)
    }

    // MARK: Suggestion words

    @Test func examWordsInTheAppsLanguages() {
        let cases: [(String, ExamKind?)] = [
            ("Skúška z matematiky", .final), ("Zápočet – Fyzika", .test), ("Písomka", .test), ("Priebežný test 2", .test),   // sk
            ("Zkouška", .final), ("zápočet", .test), ("Písemka", .test),                                                     // cs
            ("Final exam", .final), ("Midterm", .midterm), ("Quiz 3", .quiz), ("Examination", .final),                     // en
            ("Prüfung Analysis", .final), ("Klausur", .written), ("Klassenarbeit", .test),                                  // de
            ("Egzamin", .final), ("Kolokwium", .test), ("Sprawdzian", .test), ("Kartkówka", .quiz), ("Zaliczenie", .test),  // pl
            ("Vizsga", .final), ("Zárthelyi dolgozat", .test),                                                              // hu
            ("Іспит", .final), ("Екзамен з фізики", .final), ("Залік", .test), ("Контрольна робота", .test),                // uk
            ("Испит", .final), ("Kolokvijum", .oral), ("Контролни", .test),                                                 // sr
            ("Partiel", .midterm), ("Examen", .final), ("Colocviu", .oral), ("期末試験", .final), ("数学考试", .final),      // fr ro ja zh
            ("小テスト", .quiz), ("期中考试", .midterm),
            ("Lineárna algebra", nil), ("Software Testing", nil), ("Examples", nil), ("Zápočtová práca", nil), ("", nil),
        ]
        for (text, kind) in cases { #expect(ICSSchoolText.suggestedExamKind(text) == kind, "\(text)") }
    }

    /// The calendar link files exams by itself with its own list; the preview's extra words do not change it.
    @Test func theLinkRuleKeepsItsList() {
        for text in ["Zápočet", "Klausur", "Іспит", "期末試験", "Sprawdzian"] {
            #expect(ICSSchoolText.examKind(text) == nil)
            #expect(ICSEventInfo.standard(ICSEventText(summary: text), languages: ["sk"])?.exam == nil)
        }
    }

    // MARK: Equality with the import as it was

    /// FNV-1a of the canonical payloads of 120 generated calendars, recorded with the import before one-time events existed.
    static let recordedDigest: UInt64 = 15_377_332_762_844_454_117

    @Test func allSingleLessonsIsTodaysImportByteForByte() throws {
        var rng = TestRNG(seed: 20261228)
        var today: UInt64 = 0xCBF2_9CE4_8422_2325, chosen = today
        func mix(_ digest: inout UInt64, _ bytes: [UInt8]) { for byte in bytes { digest = (digest ^ UInt64(byte)) &* 0x100_0000_01B3 } }
        var withSingles = 0
        for _ in 0..<120 {
            let sample = ICSGenerator.make(&rng)
            guard let result = try? T.run(sample.data, context: sample.context) else { continue }
            withSingles += result.singles.isEmpty ? 0 : 1
            mix(&today, try ShareCodec.canonicalJSON(result.payload))
            mix(&chosen, try ShareCodec.canonicalJSON(result.payload(choices: Self.allLessons(result))))
        }
        #expect(today == Self.recordedDigest && chosen == Self.recordedDigest, "digest \(today) / \(chosen)")
        #expect(withSingles > 10)
        for data in [Self.semester] {
            let result = try T.run(data)
            #expect(try ShareCodec.canonicalJSON(result.payload(choices: Self.allLessons(result))) == ShareCodec.canonicalJSON(result.payload))
        }
    }

    @Test func randomChoicesKeepTheInvariant() throws {
        var rng = TestRNG(seed: 4_1), budget = FailureBudget(limit: 3)
        for round in 0..<60 {
            let sample = ICSGenerator.make(&rng)
            guard let result = try? T.run(sample.data, context: sample.context), !result.singles.isEmpty else { continue }
            let choices = result.singles.map { _ in ICSSingleChoice.allCases.randomElement(using: &rng)! }
            do {
                try Self.checkInvariant(result, choices, context: sample.context)
            } catch ICSImportError.noLessons {
                #expect(!choices.contains(.exam))
            } catch {
                guard budget.record("round \(round): \(error)") else { return }
            }
        }
    }

    // MARK: Exams

    @Test func examsGetTheirFields() throws {
        let result = try T.run(Self.semester)
        var choices = result.suggestedChoices
        try #require(choices.count == 4)
        #expect(choices == [.lesson, .exam, .exam, .exam])
        try Self.checkInvariant(result, choices)
        let payload = try result.payload(choices: choices)
        let math = try #require(payload.subjects.firstIndex { $0.name == "Math" })
        #expect(payload.includesTasks && payload.tasks.isEmpty)
        #expect(payload.exams == [
            ShareExam(title: "Math exam", kind: .final, subject: math, date: Fixture.date("2027-02-22"), start: LocalTime("09:00"), end: LocalTime("11:00"),
                      room: "Aula"),
            ShareExam(title: "Skúška z fyziky", kind: .final, subject: nil, date: Fixture.date("2027-02-24")),
            ShareExam(title: "Math", kind: .final, subject: math, date: Fixture.date("2027-03-15"), start: LocalTime("08:00"), end: LocalTime("09:30"),
                      room: "A1"),
        ])
        // Through the real share import: exams of the new timetable, the talk a lesson on its one date.
        var ids = SequentialIDGenerator(namespace: 0xE1), clock = TestClock()
        let imported = try ShareImport.materialize(payload, ids: &ids, clock: &clock, now: Fixture.now)
        #expect(imported.exams.map(\.timetableID) == Array(repeating: imported.timetable.id, count: 3))
        #expect(imported.exams[0].subjectID == imported.subjects[math].id && imported.exams[1].start == nil)
        #expect(try T.lines(T.resolved(payload)).contains("2027-01-15 14:00-15:30 Robotics talk - -"))
    }

    @Test func aChosenExamWithoutAnExamWordIsWritten() throws {
        let result = try T.run(Self.semester)
        var choices = result.suggestedChoices
        try #require(choices.count == 4)
        choices[0] = .exam
        let payload = try result.payload(choices: choices)
        #expect(payload.exams.first == ShareExam(title: "Robotics talk", kind: .written, date: Fixture.date("2027-01-15"),
                                                 start: LocalTime("14:00"), end: LocalTime("15:30")))
    }

    @Test func leaveOutAddsNothing() throws {
        let result = try T.run(Self.semester)
        let choices = Array(repeating: ICSSingleChoice.leaveOut, count: result.singles.count)
        try Self.checkInvariant(result, choices)
        let payload = try result.payload(choices: choices)
        #expect(payload.exams.isEmpty && !payload.includesTasks && payload.subjects.map(\.name) == ["Math", "Physics"])
        // A day without a time cannot be a lesson: as left out.
        var lesson = choices
        try #require(lesson.count == 4)
        lesson[2] = .lesson
        #expect(try result.payload(choices: lesson) == payload)
    }

    @Test func onlyExamsGiveATimetableWithoutLessons() throws {
        let result = try T.run(T.calendar([
            Self.event("Skúška: Matematika", "UID:1\nDTSTART:20270120T080000\nDTEND:20270120T100000"),
            Self.event("Zápočet Fyzika", "UID:2\nDTSTART:20270122T080000\nDTEND:20270122T100000"),
        ].joined(separator: "\n")), languages: ["sk"])
        #expect(result.suggestedChoices == [.exam, .exam])
        let payload = try result.payload(choices: result.suggestedChoices)
        #expect(payload.lessons.isEmpty && payload.subjects.isEmpty && payload.breaks.isEmpty && payload.exams.map(\.kind) == [.final, .test])
        #expect(payload.timetable.name == result.payload.timetable.name && payload.timetable.timeStructure == result.payload.timetable.timeStructure)
        var ids = SequentialIDGenerator(namespace: 0xE2), clock = TestClock()
        #expect(try ShareImport.materialize(payload, ids: &ids, clock: &clock, now: Fixture.now).exams.count == 2)
        #expect(throws: ICSImportError.noLessons) { try result.payload(choices: [.leaveOut, .leaveOut]) }
    }

    // MARK: Subjects

    @Test func examSubjectsAreMatchedByWholeWords() throws {
        let weekly = { (name: String, day: String) in
            Self.event(name, "UID:\(name)\nDTSTART:2027010\(day)T080000\nDTEND:2027010\(day)T093000\nRRULE:FREQ=WEEKLY;COUNT=4")
        }
        let exam = { (summary: String, day: String) in Self.event(summary, "UID:x\(day)\nDTSTART:202702\(day)T120000\nDTEND:202702\(day)T130000") }
        let result = try T.run(T.calendar([
            weekly("Lineárna algebra", "4"), weekly("Lineárna algebra a geometria", "5"), weekly("Fyzika", "6"),
            exam("Lineárna algebra a geometria - skúška", "10"), exam("LINEARNA ALGEBRA – písomka", "11"), exam("Skúška", "12"),
            exam("Chémia skúška", "15"), exam("Fyzikálna chémia test", "16"), exam("Biológia", "17"), exam("Biológia skúška", "18"),
        ].joined(separator: "\n")), languages: ["sk"])
        var choices = result.suggestedChoices
        try #require(choices == [.exam, .exam, .exam, .exam, .exam, .lesson, .exam])
        choices[5] = .leaveOut   // "Biológia" (a single lesson) left out: the exam after it finds no subject
        let payload = try result.payload(choices: choices)
        let names = payload.exams.map { $0.subject.map { payload.subjects[$0].name } ?? "-" }
        #expect(names == ["Lineárna algebra a geometria", "Lineárna algebra", "-", "-", "-", "-"])
        #expect(payload.subjects.map(\.name) == ["Lineárna algebra", "Lineárna algebra a geometria", "Fyzika"])
    }

    // MARK: Time

    @Test func timeZonesAndDaylightSaving() throws {
        let result = try T.checked(T.calendar([
            Self.event("Math", "UID:1\nDTSTART:20270301T080000\nDTEND:20270301T093000\nRRULE:FREQ=WEEKLY;COUNT=6"),
            Self.event("Exam A", "UID:2\nDTSTART;TZID=America/New_York:20270310T090000\nDTEND;TZID=America/New_York:20270310T110000"),
            Self.event("Exam B", "UID:3\nDTSTART;TZID=America/New_York:20270320T090000\nDTEND;TZID=America/New_York:20270320T110000"),
            Self.event("Exam C", "UID:4\nDTSTART:20270328T013000Z\nDTEND:20270328T033000Z"),
        ].joined(separator: "\n")))
        // New York is on summer time from 14 March, Bratislava from 28 March at 02:00 (01:00 UTC).
        #expect(Self.lines(result.singles) == ["2027-03-10 15:00-17:00 Exam A - exam/final", "2027-03-20 14:00-16:00 Exam B - exam/final",
                                               "2027-03-28 03:30-05:30 Exam C - exam/final"])
        #expect(result.notices == [.convertedTimeZone("America/New_York")])
        try Self.checkInvariant(result, result.suggestedChoices)
        let tokyo = CalendarContext(timeZone: Fixture.zone("Asia/Tokyo"), firstWeekday: .monday)
        let shifted = try T.run(T.calendar(Self.event("Exam", "UID:1\nDTSTART:20270310T200000Z\nDTEND:20270310T210000Z")), context: tokyo)
        #expect(Self.lines(shifted.singles) == ["2027-03-11 05:00-06:00 Exam - exam/final"])   // the next day in Tokyo
    }

    @Test func overMidnightIsLeftOutAndCounted() throws {
        let result = try T.checked(T.calendar([
            Self.event("Exam", "UID:1\nDTSTART:20270210T233000\nDTEND:20270211T003000"),
            Self.event("Exam", "UID:2\nDTSTART:20270212T220000\nDTEND:20270212T235900"),
            Self.event("Exam", "UID:3\nDTSTART:20270213T230000\nDTEND:20270214T000000"),
        ].joined(separator: "\n")))
        #expect(Self.lines(result.singles) == ["2027-02-12 22:00-23:59 Exam - exam/final"])
        #expect(result.notices == [.overMidnight(2)])
    }

    @Test func allDayEvents() throws {
        let result = try T.checked(T.calendar([
            Self.event("Math", "UID:0\nDTSTART:20270104T080000\nDTEND:20270104T093000"),
            Self.event("Exam", "UID:1\nDTSTART;VALUE=DATE:20270201"),                                        // offered
            Self.event("Zápočet", "UID:2\nDTSTART;VALUE=DATE:20270202\nDURATION:P1D"),                       // offered
            Self.event("Exam week", "UID:3\nDTSTART;VALUE=DATE:20270208\nDTEND;VALUE=DATE:20270213"),        // several days
            Self.event("Exam", "UID:4\nDTSTART;VALUE=DATE:20270301\nRRULE:FREQ=WEEKLY;COUNT=3"),           // repeats
            Self.event("Dean's day", "UID:5\nDTSTART;VALUE=DATE:20270302"),                                  // no exam word
            Self.event("Exam", "UID:6\nDTSTART;VALUE=DATE:20300101"),                                        // outside the period: counted
            Self.event("Exam", "UID:7\nSTATUS:CANCELLED\nDTSTART;VALUE=DATE:20270203"),                      // cancelled
        ].joined(separator: "\n")), languages: ["sk"])
        #expect(Self.lines(result.singles) == ["2027-01-04 08:00-09:30 Math - lesson", "2027-02-01 all-day Exam - exam/final",
                                               "2027-02-02 all-day Zápočet - exam/test"])
        #expect(result.notices == [.allDay(4)])
        let payload = try result.payload(choices: [.lesson, .exam, .exam])
        #expect(payload.exams.map { "\($0.date) \($0.start.map { "\($0)" } ?? "-") \($0.kind.rawValue)" } == ["2027-02-01 - final", "2027-02-02 - test"])
    }

    @Test func duplicatesAreOneEvent() throws {
        let result = try T.checked(T.calendar([
            Self.event("Math", "UID:1\nDTSTART:20270104T080000\nDTEND:20270104T093000\nRRULE:FREQ=WEEKLY;COUNT=4"),
            Self.event("Exam", "UID:2\nDTSTART:20270201T080000\nDTEND:20270201T100000"),
            Self.event("Exam", "UID:3\nDTSTART:20270201T080000\nDTEND:20270201T100000"),
            Self.event("Talk", "UID:4\nDTSTART:20270202T080000\nDTEND:20270202T100000"),
            Self.event("Talk", "UID:5\nDTSTART:20270202T080000\nDTEND:20270202T100000"),
            Self.event("Exam", "UID:6\nDTSTART;VALUE=DATE:20270203"),
            Self.event("Exam", "UID:7\nDTSTART;VALUE=DATE:20270203"),
            // The same lesson once more, marked as an exam: the one date is offered as an exam.
            Self.event("Math", "UID:8\nCATEGORIES:Exam\nDTSTART:20270111T080000\nDTEND:20270111T093000"),
        ].joined(separator: "\n")))
        #expect(Self.lines(result.singles) == ["2027-01-11 08:00-09:30 Math - exam/final", "2027-02-01 08:00-10:00 Exam - exam/final",
                                               "2027-02-02 08:00-10:00 Talk - lesson", "2027-02-03 all-day Exam - exam/final"])
        try Self.checkInvariant(result, result.suggestedChoices)
    }

    // MARK: Size

    @Test func aThousandEvents() throws {
        var exams: [String] = [], talks: [String] = []
        for index in 0...1000 {
            let day = LocalDate("2027-01-04")!.adding(days: index / 2).isoString.replacingOccurrences(of: "-", with: "")
            let hour = index % 2 == 0 ? "08" : "10"
            exams.append(Self.event("Exam", "UID:e\(index)\nDTSTART:\(day)T\(hour)0000\nDTEND:\(day)T\(hour)3000"))
            talks.append(Self.event("Talk", "UID:t\(index)\nLOCATION:R\(index)\nDTSTART:\(day)T\(hour)0000\nDTEND:\(day)T\(hour)3000"))
        }
        // 1,001 exams: one over the share format's limit, so the student leaves one out.
        let examFile = try T.run(T.calendar(exams.joined(separator: "\n")))
        // Each event happens once: suggested as exams, though their slots have many dates.
        #expect(examFile.singles.count == 1001 && examFile.suggestedChoices.allSatisfy { $0 == .exam })
        #expect(throws: ICSImportError.tooLarge) { try examFile.payload(choices: Array(repeating: .exam, count: 1001)) }
        let payload = try examFile.payload(choices: Array(repeating: .exam, count: 1000) + [.leaveOut])
        #expect(payload.exams.count == 1000 && payload.lessons.isEmpty)
        #expect(try examFile.payload(choices: Self.allLessons(examFile)) == examFile.payload)

        let talkFile = try T.run(T.calendar(talks.dropLast().joined(separator: "\n")))
        #expect(talkFile.singles.count == 1000 && talkFile.suggestedChoices.allSatisfy { $0 == .lesson })
        #expect(try talkFile.payload(choices: talkFile.suggestedChoices) == talkFile.payload)
        #expect(try talkFile.payload(choices: Array(repeating: .exam, count: 1000)).exams.count == 1000)
    }
}

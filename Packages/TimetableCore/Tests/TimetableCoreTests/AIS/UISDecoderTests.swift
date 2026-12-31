import Foundation
import Testing
@testable import TimetableCore

/// UIS answers, hand-written in the shapes ais-mobile (STU, periodic) and mendelu-is-extension (MENDELU, dated) show; anonymised.
@Suite("UIS decoders")
struct UISDecoderTests {
    static let answer = AiS2DecoderTests.answer
    static func refusal<T>(_ run: () throws -> T) -> [String]? { AISRequestTests.refusal(run) }
    static let oddWeek = Fixture.date("2026-09-21")

    static let periodic = """
    {"modificationDate":"20260915","periodicLessons":[
     {"courseId":"390001","courseCode":"I-PRG1","courseName":"Programovanie 1","dayOfWeek":"1","startTime":"08:00","endTime":"09:50",
      "room":"BC300","roomStructured":{"name":"BC300","id":"11"},"teachers":[{"fullName":"Ing. U. Jeden, PhD.","shortName":"U. Jeden","id":"1"}],
      "typeName":"Prednáška","isSeminar":"false","week":"","periodicity":1,"note":"","campus":"Mlynská dolina","isDefaultCampus":"true","facultyCode":"FIIT"},
     {"courseId":"390001","courseCode":"I-PRG1","courseName":"Programovanie 1","dayOfWeek":"3","startTime":"10:00","endTime":"11:50",
      "room":"PU1","roomStructured":{"name":"PU1","id":"12"},"teachers":[],"typeName":"Cvičenie","isSeminar":"true","week":"Párny týždeň",
      "periodicity":2,"note":"","campus":"Mlynská dolina","isDefaultCampus":"true","facultyCode":"FIIT"},
     {"courseId":"390002","courseCode":"I-MAT1","courseName":"Matematika 1","dayOfWeek":4,"startTime":"12:00","endTime":"13:50","room":"",
      "roomStructured":{"name":"T-12","id":"13"},"teachers":[{"fullName":"","shortName":"K. Druhý","id":"2"}],"typeName":"","isSeminar":"true",
      "week":"","note":"Len nepárny týždeň","campus":"Trnava","isDefaultCampus":"false","facultyCode":"FIIT"}
    ],"blockLessons":[],"daysOff":[]}
    """

    static func block(_ id: String, _ date: String, _ course: String, _ start: String, _ end: String, room: String, extra: String = "") -> String {
        """
        {"id":"\(id)","date":"\(date)","startTime":"\(start)","endTime":"\(end)","courseId":"\(course)","courseCode":"C\(course)",
         "courseName":"Predmet \(course)","room":"\(room)","roomStructured":{"name":"\(room)","id":"5"},"teachers":[],"campus":"Mlynská dolina",
         "isDefaultCampus":"true","facultyCode":"FIIT","isSeminar":"false","isConsultation":"false","studyId":"123456","periodId":"999"\(extra)}
        """
    }

    @Test func periodicLessonsKeepDaysTimesRoomsCampusTypesAndOddEvenWeeks() throws {
        #expect(throws: AISError.weekParityNeeded) { try UIS.decodeTimetable(Self.answer(Self.periodic)) }
        let read = try UIS.decodeTimetable(Self.answer(Self.periodic), oddWeek: Self.oddWeek)
        #expect(read.subjects == [SchoolSubject(externalID: "390002", name: "Matematika 1", shortName: "I-MAT1"),
                                  SchoolSubject(externalID: "390001", name: "Programovanie 1", shortName: "I-PRG1")])
        let table = read.part
        #expect(table.weekCycle == SchoolWeekCycle(length: 2, labels: nil, anchorDate: Self.oddWeek, anchorWeek: 1))
        let lessons = table.lessons
        #expect(lessons.map(\.weekday) == [.monday, .wednesday, .thursday])
        #expect(lessons.map(\.cycleWeeks) == [nil, [2], [1]])
        #expect(lessons.map(\.lessonType) == [.lecture, .tutorial, .seminar])
        #expect(lessons.map(\.room) == ["BC300", "PU1", "T-12"])
        #expect(lessons.map(\.building) == [nil, nil, "Trnava"])
        #expect(lessons.map(\.teacher) == ["Ing. U. Jeden, PhD.", nil, "K. Druhý"])
        #expect(lessons[0].start == LocalTime("08:00") && lessons[0].end == LocalTime("09:50") && lessons[0].validity == nil)
    }

    @Test func blockLessonsInTheWeeklyAnswerAreLessonsOnTheirOneDate() throws {
        let json = #"{"periodicLessons":[],"blockLessons":["# + Self.block("1", "20261218", "7", "08:00", "12:00", room: "Aula") + "]}"
        let lesson = try #require(try UIS.decodeTimetable(Self.answer(json)).part.lessons.first)
        #expect(lesson.weekday == .friday && lesson.validity == LocalDateRange(day: Fixture.date("2026-12-18")) && lesson.room == "Aula")
        // A day that contradicts the date is refused.
        let wrong = #"{"periodicLessons":[],"blockLessons":["# + Self.block("1", "20261218", "7", "08:00", "12:00", room: "A", extra: #","dayOfWeek":"1""#) + "]}"
        #expect(Self.refusal { try UIS.decodeTimetable(Self.answer(wrong)) } == ["blockLessons[].dayOfWeek"])
    }

    @Test func unknownWeekCodesPeriodicityAndFieldsAreRefused() {
        func fields(_ extra: String) -> [String]? {
            Self.refusal { try UIS.decodeTimetable(Self.answer(#"{"periodicLessons":[{"courseId":"1","courseName":"X","dayOfWeek":"1","startTime":"08:00","endTime":"09:00""#
                + extra + "}]}"), oddWeek: Self.oddWeek) }
        }
        #expect(fields("") == nil)
        #expect(fields(#","week":"S""#) == ["periodicLessons[].week"])
        #expect(fields(#","week":"1.-7. týždeň""#) == ["periodicLessons[].week"])
        #expect(fields(#","periodicity":2"#) == ["periodicLessons[].periodicity"])
        #expect(fields(#","periodicity":"3","week":"sudý""#) == ["periodicLessons[].periodicity"])
        #expect(fields(#","periodicity":2,"week":"lichý týden""#) == nil)
        #expect(fields(#","teacher":"A""#) == ["periodicLessons[].teacher"])
        #expect(fields(#","teachers":[{"fullName":"A","email":"x"}]"#) == ["periodicLessons[].teachers[].email"])
        #expect(fields(#","roomStructured":"BC300""#) == ["periodicLessons[].roomStructured"])
        #expect(fields(#","isSeminar":"yes""#) == ["periodicLessons[].isSeminar"])
        #expect(fields(#","dayOfWeek":"8""#) == ["periodicLessons[].dayOfWeek"])
        // A note that only mentions a parity word is no parity (the word for "week" must follow).
        #expect(fields(#","note":"párny počet študentov""#) == nil)
        #expect(Self.refusal { try UIS.decodeTimetable(Self.answer(#"{"blockLessons":[]}"#)) } == ["(root).periodicLessons"])
        #expect(Self.refusal { try UIS.decodeTimetable(Self.answer(#"{"periodicLessons":[],"exams":[]}"#)) } == ["(root).exams"])
    }

    @Test func pagesInsteadOfJSONAreNoLessonsADeadSessionOrUnknown() throws {
        let none = AISAnswer(status: 200, body: Data("<html><p>Zadaným kritériím nevyhovuje žádná rozvrhová akce.</p></html>".utf8))
        #expect(try UIS.decodeTimetable(none).part.lessons.isEmpty)
        let range = LocalDateRange(start: Fixture.date("2026-12-14"), end: Fixture.date("2026-12-20"))
        let empty = SchoolTimetable(periods: [], days: Weekday.workweek, lessons: [])
        #expect(try UIS.decodeDated(AISAnswer(status: 200, body: Data("No class match the selected criteria".utf8)), range: range, base: empty).part
            == SchoolPart(items: [], range: range))
        #expect(Self.refusal { try UIS.decodeTimetable(AISAnswer(status: 200, body: Data("<html>Rozvrh</html>".utf8))) } == ["(page)"])
        #expect(throws: AISError.sessionExpired) {
            try UIS.decodeTimetable(AISAnswer(status: 200, body: Data("<form action=\"/system/login.pl\" method=\"post\">".utf8)))
        }
        #expect(throws: AISError.sessionExpired) { try UIS.decodeTimetable(AISAnswer(status: 403, body: Data("<form>".utf8))) }
        #expect(throws: AISError.sessionExpired) {
            try UIS.decodeTimetable(AISAnswer(status: 302, headers: ["Location": "/auth/system/login.pl"]))
        }
    }

    @Test func datedLessonsBecomeChangesAgainstTheWeeklyBase() throws {
        let base = try UIS.decodeTimetable(Self.answer(Self.periodic), oddWeek: Self.oddWeek).part
        let monday = try #require(base.lessons.first { $0.weekday == .monday })
        let range = LocalDateRange(start: Fixture.date("2026-12-14"), end: Fixture.date("2026-12-20"))
        let mat = #"{"id":"3","date":"20261217","startTime":"12:00","endTime":"13:50","courseId":"390002","courseName":"Matematika 1","room":"T-12","#
            + #""teachers":[{"shortName":"K. Druhý"}],"campus":"Trnava","isDefaultCampus":"false","isSeminar":"true"}"#
        let json = """
        {"modificationDate":"20260919","periodicLessons":[],"blockLessons":[
         \(Self.block("1", "20261214", "390001", "08:00", "09:50", room: "BC301", extra: #","teachers":[{"fullName":"Ing. U. Jeden, PhD."}]"#)),
         \(Self.block("2", "20261216", "390001", "10:00", "11:50", room: "PU1")),
         \(mat),
         \(Self.block("4", "20261218", "390003", "14:00", "15:00", room: "B-1", extra: #","isConsultation":"true""#))
        ],"daysOff":["20261219",{"date":"18.12.2026","name":"Dekanské voľno"}]}
        """
        let read = try UIS.decodeDated(Self.answer(json), range: range, base: base)
        #expect(read.part.range == range)
        #expect(read.part.items == [
            // Same lesson, other room.
            SchoolChange(externalID: "modify|2026-12-14|" + monday.externalID, date: Fixture.date("2026-12-14"), kind: .modify,
                         lessonID: monday.externalID, room: "BC301"),
            // An even-week lesson in an odd week is extra.
            SchoolChange(externalID: "add|2026-12-16|390001|10:00|11:50#1", date: Fixture.date("2026-12-16"), kind: .add, subjectID: "390001",
                         start: LocalTime("10:00"), end: LocalTime("11:50"), room: "PU1"),
            SchoolChange(externalID: "add|2026-12-18|390003|14:00|15:00#1", date: Fixture.date("2026-12-18"), kind: .add, subjectID: "390003",
                         start: LocalTime("14:00"), end: LocalTime("15:00"), room: "B-1"),
            SchoolChange(externalID: "dayOff|2026-12-18", date: Fixture.date("2026-12-18"), kind: .cancelDay, note: "Dekanské voľno"),
            SchoolChange(externalID: "dayOff|2026-12-19", date: Fixture.date("2026-12-19"), kind: .cancelDay),
        ])
        #expect(read.subjects.map(\.externalID) == ["390001", "390003"])
        let outside = #"{"periodicLessons":[],"blockLessons":["# + Self.block("1", "20270104", "1", "08:00", "09:00", room: "A") + "]}"
        #expect(Self.refusal { try UIS.decodeDated(Self.answer(outside), range: range, base: base) } == ["blockLessons[].date"])
        #expect(Self.refusal { try UIS.decodeDated(Self.answer(#"{"periodicLessons":[],"daysOff":[{"day":"x"}]}"#), range: range, base: base) }
            == ["daysOff[].date", "daysOff[].day"])
        #expect(Self.refusal { try UIS.decodeDated(Self.answer(#"{"periodicLessons":[],"daysOff":[7]}"#), range: range, base: base) } == ["daysOff[]"])
    }

    @Test func theStudentNumberComesFromTheTimetableLink() throws {
        let page = #"<a href="/auth/katalog/rozvrhy_view.pl?rozvrh_student=91984;zobraz=1;lang=sk">Rozvrh</a><a href="?rozvrh_student=91984">"#
        #expect(try UIS.studentID(inPage: page) == "91984")
        #expect(Self.refusal { try UIS.studentID(inPage: "<html></html>") } == ["rozvrh_student"])
        #expect(Self.refusal { try UIS.studentID(inPage: "rozvrh_student=1 rozvrh_student=2") } == ["rozvrh_student"])
        #expect(Self.refusal { try UIS.studentID(inPage: "rozvrh_student=x") } == ["rozvrh_student"])
    }
}

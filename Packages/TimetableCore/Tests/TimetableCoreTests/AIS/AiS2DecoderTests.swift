import Foundation
import Testing
@testable import TimetableCore

/// AiS2 answers, hand-written in the shapes ais-euba and ais2-exam-watcher show (anonymised: no real people or IDs).
@Suite("AiS2 decoders")
struct AiS2DecoderTests {
    static let sheet = AiS2Sheet(id: "5002", studyID: "101", year: "2026/2027", name: nil)
    static let today = Fixture.date("2026-12-01")
    static func answer(_ json: String) -> AISAnswer { AISAnswer(status: 200, headers: ["Content-Type": "application/json"], body: Data(json.utf8)) }
    static func refusal<T>(_ run: () throws -> T) -> [String]? { AISRequestTests.refusal(run) }

    static let timetable = """
    {"data":[
     {"den":1,"casOd":"08:00","casDo":"09:30","predmetNazov":"Matematická analýza","predmetSkratka":"1-MAT-110","typ":"RSP",
      "miestnostNazov":"A","budovaKod":"F1","vyucujuci":["doc. A. Učiteľ","Mgr. B. Asistent"],"pravidelnost":"TYZ",
      "datumOd":"22.09.2026","datumDo":"19.12.2026"},
     {"den":"Streda","casOd":"09:15 - 10:45 (90min)","casDo":"10:45","predmetNazov":"Matematická analýza","predmetSkratka":"1-MAT-110",
      "typ":"RSC","miestnosti":["M-II",null],"ucitel":"Mgr. B. Asistent"},
     {"dayOfWeek":"5","od":"13:10","do":"16:20","nazov":"Blokový seminár","skratka":"1-SEM-01","typRozsahu":"S",
      "datumOd":"2026-10-16","datumDo":"2026-10-16"}
    ]}
    """

    @Test func timetableBecomesFreeFormLessonsWithTheirOwnTimesDatesTypesAndRooms() throws {
        let read = try AiS2.decodeTimetable(Self.answer(Self.timetable))
        #expect(read.subjects.map(\.externalID) == ["1-SEM-01", "1-MAT-110"])
        #expect(read.subjects.last == SchoolSubject(externalID: "1-MAT-110", name: "Matematická analýza", shortName: "1-MAT-110"))
        let table = read.part
        #expect(table.periods.isEmpty && table.weekCycle == nil && table.days == Weekday.workweek)
        #expect(table.lessons.map(\.weekday) == [.monday, .wednesday, .friday])
        let lecture = table.lessons[0]
        #expect(lecture.start == LocalTime("08:00") && lecture.end == LocalTime("09:30") && lecture.lessonType == .lecture)
        #expect(lecture.room == "A" && lecture.building == "F1" && lecture.teacher == "doc. A. Učiteľ, Mgr. B. Asistent")
        #expect(lecture.validity == LocalDateRange(start: Fixture.date("2026-09-22"), end: Fixture.date("2026-12-19")))
        #expect(lecture.cycleWeeks == nil && lecture.periodID == nil)
        let exercise = table.lessons[1]
        #expect(exercise.start == LocalTime("09:15") && exercise.lessonType == .tutorial && exercise.room == "M-II")
        #expect(exercise.teacher == "Mgr. B. Asistent" && exercise.validity == nil)
        let block = table.lessons[2]
        #expect(block.validity == LocalDateRange(day: Fixture.date("2026-10-16")) && block.lessonType == .seminar)
        #expect(Set(table.lessons.map(\.externalID)).count == 3)
    }

    @Test func oddAndEvenWeeksNeedTheUsersOddWeek() throws {
        let json = """
        [{"den":2,"casOd":"10:00","casDo":"11:30","predmetNazov":"Fyzika","pravidelnost":"nepárny týždeň"},
         {"den":2,"casOd":"10:00","casDo":"11:30","predmetNazov":"Chémia","pravidelnost":"Párny týždeň"}]
        """
        #expect(throws: AISError.weekParityNeeded) { try AiS2.decodeTimetable(Self.answer(json)) }
        let read = try AiS2.decodeTimetable(Self.answer(json), weeks: .oddWeek(containing: Fixture.date("2026-09-23"), term: nil))
        #expect(read.part.weekCycle == SchoolWeekCycle(length: 2, labels: nil, anchorDate: Fixture.date("2026-09-23"), anchorWeek: 1))
        #expect(read.part.lessons.map(\.cycleWeeks) == [[2], [1]])
        #expect(read.part.lessons.map(\.subjectID) == ["Chémia", "Fyzika"])
    }

    @Test func unknownFieldsCodesAndFormsAreRefusedByNameNeverByValue() {
        func fields(_ lesson: String) -> [String]? {
            Self.refusal { try AiS2.decodeTimetable(Self.answer("[" + lesson + "]")) }
        }
        let ok = #""den":1,"casOd":"08:00","casDo":"09:00","predmetNazov":"X""#
        #expect(fields("{" + ok + "}") == nil)
        #expect(fields("{" + ok + #","pravidelnost":"PAR"}"#) == ["data[].pravidelnost"])
        #expect(fields("{" + ok + #","typ":"RSL"}"#) == ["data[].typ"])
        #expect(fields("{" + ok + #","poznamka":"Ján Novák, 0901 123 456"}"#) == nil)
        #expect(fields("{" + ok + #","ján novák":1}"#) == nil)
        #expect(fields(#"{"den":0,"casOd":"08:00","casDo":"09:00","predmetNazov":"X"}"#) == ["data[].den"])
        #expect(fields(#"{"den":true,"casOd":"08:00","casDo":"09:00","predmetNazov":"X"}"#) == ["data[].den"])
        #expect(fields(#"{"den":1,"casOd":"10:00","casDo":"09:00","predmetNazov":"X"}"#) == ["data[].casDo"])
        #expect(fields(#"{"den":1,"casOd":"8 hod","casDo":"09:00","predmetNazov":"X"}"#) == ["data[].casOd"])
        #expect(fields(#"{"den":1,"casOd":"08:00","casDo":"09:00"}"#) == ["data[].predmetNazov"])
        #expect(fields("{" + ok + #","datumOd":"22.09.2026"}"#) == ["data[].datumOd"])
        #expect(fields("{" + ok + #","datumOd":"19.12.2026","datumDo":"22.09.2026"}"#) == ["data[].datumOd"])
        #expect(fields("{" + ok + #","datumOd":1758492000000,"datumDo":1758492000000}"#) == ["data[].datumOd"])
        // Block teaching on a date that is not the lesson's day (2026-10-16 is a Friday).
        #expect(fields("{" + ok + #","datumOd":"16.10.2026","datumDo":"16.10.2026"}"#) == ["data[].den"])
        #expect(fields("{" + ok + #","vyucujuci":[{"meno":"A"}]}"#) == ["data[].vyucujuci[]"])
        #expect(fields("{" + ok + #","miestnosti":"A"}"#) == ["data[].miestnosti"])
        #expect(Self.refusal { try AiS2.decodeTimetable(Self.answer(#"{"data":[],"meta":1}"#)) } == ["(root).meta"])
        #expect(Self.refusal { try AiS2.decodeTimetable(Self.answer(#""rozvrh""#)) } != nil)
        #expect(Self.refusal { try AiS2.decodeTimetable(Self.answer(#"{"data":{}}"#)) } == ["(root)", "(root).data"])
        #expect(Self.refusal { try AiS2.decodeTimetable(Self.answer("[1]")) } == ["data[]"])
    }

    @Test func damagedAndHostileAnswersNeverCrash() {
        let deep = String(repeating: "[", count: 5000) + String(repeating: "]", count: 5000)
        for body in ["", "   ", "{", "[{\"den\":1,", deep, "null", "\u{0}\u{1}", "{\"data\":[{\"den\":1e999}]}"] {
            #expect(throws: AISError.self) { try AiS2.decodeTimetable(AISAnswer(status: 200, body: Data(body.utf8))) }
        }
        // Control characters and long texts are cleaned, not stored as sent.
        let long = String(repeating: "x", count: 5000)
        let read = try? AiS2.decodeTimetable(Self.answer(#"[{"den":1,"casOd":"08:00","casDo":"09:00","predmetNazov":"A\u0000\n\tB","miestnostNazov":""#
            + long + "\"}]"))
        #expect(read?.subjects.first?.name == "A B")
        #expect(read?.part.lessons.first?.room?.count == 300)
    }

    @Test func studiesGiveTheNewestSheetAndRefuseUnsafeIDs() throws {
        let json = """
        {"data":[{"id":101,"name":"Informatika","zapisneListy":[{"id":5001,"akRok":"2025/2026"},{"id":"5002","akRok":"2026/2027","name":"2. rok"}]},
                 {"id":"102","program":"Matematika","zapisneListy":[]}]}
        """
        let studies = try AiS2.decodeStudies(Self.answer(json)).part
        #expect(studies.map(\.id) == ["101", "102"] && studies.map(\.name) == ["Informatika", "Matematika"])
        #expect(AiS2.latestSheets(in: studies) == [AiS2Sheet(id: "5002", studyID: "101", year: "2026/2027", name: "2. rok")])
        let two = try AiS2.decodeStudies(Self.answer(#"[{"id":1,"zapisneListy":[{"id":7,"akRok":"2026/2027"}]},{"id":2,"zapisneListy":[{"id":8,"akRok":"2026/2027"}]}]"#)).part
        #expect(AiS2.latestSheets(in: two).map(\.id) == ["7", "8"])
        #expect(AiS2.latestSheets(in: []).isEmpty)
        #expect(Self.refusal { try AiS2.decodeStudies(Self.answer(#"[{"id":1,"zapisneListy":[{"id":"../../rozvrh-odhlasit/9"}]}]"#)) }
            == ["data[].zapisneListy[].id"])
        #expect(try AiS2.decodeStudies(Self.answer(#"[{"id":1,"zapisneListy":[{"id":7,"poradie":"A"}]}]"#)).unknownFields == ["data[].zapisneListy[].poradie"])
        #expect(Self.refusal { try AiS2.decodeStudies(Self.answer(#"[{"zapisneListy":[]}]"#)) } == ["data[].id"])
    }

    @Test func letterGradesWeighByCredits() throws {
        let json = """
        {"znamky":[
         {"predmetSkratka":"1-MAT-110","predmetNazov":"Matematická analýza","kredit":6,"kodSemesterSK":"Z","hodnotenieKod":"A","hodnotenieDatum":"20.01.2027"},
         {"skratka":"1-INF-120","nazov":"Programovanie","kredity":"2,5","semester":"Z","znamka":"fx","hodnotenieDatum":"2027-01-21"},
         {"predmetSkratka":"1-TV-1","predmetNazov":"Telesná výchova","kredit":0,"hodnotenieKod":"B","hodnotenieDatum":"20.01.2027"},
         {"predmetSkratka":"1-ANG-1","predmetNazov":"Angličtina","kredit":3,"hodnotenieKod":null,"popisSposobUkoncenia":"Skúška","rozsah":"0P+2C"}
        ]}
        """
        let read = try AiS2.decodeGrades(Self.answer(json), sheet: Self.sheet)
        #expect(read.subjects.count == 4 && read.leftOut == 1)
        #expect(read.part.range == LocalDateRange(start: Fixture.date("2026-10-01"), end: Fixture.date("2027-09-30")))
        #expect(read.part.items == [
            SchoolGrade(externalID: "1-INF-120|Z|2026", subjectID: "1-INF-120", title: "FX", valueHundredths: 400, weightHundredths: 250,
                        date: Fixture.date("2027-01-21")),
            SchoolGrade(externalID: "1-MAT-110|Z|2026", subjectID: "1-MAT-110", title: "A", valueHundredths: 100, weightHundredths: 600,
                        date: Fixture.date("2027-01-20")),
        ])
        #expect(AISLetterGrade.allCases.map(\.valueHundredths) == [100, 150, 200, 250, 300, 400])
        #expect(AISLetterGrade(text: " Fx ") == .fx && AISLetterGrade(text: "F") == nil && AISLetterGrade(text: "1") == nil)
        let base = #""predmetSkratka":"X","kredit":5,"hodnotenieDatum":"20.01.2027""#
        #expect(Self.refusal { try AiS2.decodeGrades(Self.answer("[{" + base + #","hodnotenieKod":"P"}]"#), sheet: Self.sheet) } == ["znamky[].hodnotenieKod"])
        #expect(Self.refusal { try AiS2.decodeGrades(Self.answer(#"[{"predmetSkratka":"X","kredit":5,"hodnotenieKod":"A"}]"#), sheet: Self.sheet) }
            == ["znamky[].hodnotenieDatum"])
        #expect(Self.refusal { try AiS2.decodeGrades(Self.answer(#"[{"predmetSkratka":"X","hodnotenieKod":"A","hodnotenieDatum":"1.2.2027"}]"#), sheet: Self.sheet) }
            == ["znamky[].kredit"])
        #expect(Self.refusal { try AiS2.decodeGrades(Self.answer("[{" + base + #","hodnotenieKod":"A","kredit":-1}]"#), sheet: Self.sheet) } != nil)
    }

    @Test func examsAreOnlyTheTermsTheStudentIsRegisteredFor() throws {
        // ais2-exam-watcher's v2 shape, and ais-euba's spellings.
        let json = """
        [{"id":9001,"idPredmetZl":77,"predmetSkratka":"L-S-VL-019","predmetNazov":"Histológia 2","datumSk":"15.12.2026","datumEn":"2026-12-15",
          "cas":"8:00","datumPrihlasDoSk":"14.12.2026, 08.00","terminNaplneny":false,"mozeSaPrihlasit":false,"datumPrihlasenia":"01.12.2026"},
         {"id":9002,"predmetSkratka":"L-S-VL-019","datumEn":"2026-12-16","cas":"8:00","terminNaplneny":true,"mozeSaPrihlasit":false,
          "datumPrihlasenia":null},
         {"terminId":"T-5","skratka":"1-MAT-110","nazovPredmetu":"Matematická analýza","datum":"20.01.2027","casOd":"09:00","miestnost":"A",
          "jePrihlaseny":"true","kapacita":40,"pocetPrihlasenych":12}]
        """
        let read = try AiS2.decodeExams(Self.answer(json), today: Self.today)
        #expect(read.part.items == [
            SchoolExam(externalID: "9001", subjectID: "L-S-VL-019", title: "Histológia 2", kind: .final, date: Fixture.date("2026-12-15"), notes: "08:00"),
            SchoolExam(externalID: "T-5", subjectID: "1-MAT-110", title: "Matematická analýza", kind: .final, date: Fixture.date("2027-01-20"),
                       notes: "09:00 · A"),
        ])
        #expect(read.subjects.map(\.externalID) == ["L-S-VL-019", "1-MAT-110"])
        #expect(Self.refusal { try AiS2.decodeExams(Self.answer(#"[{"id":1,"predmetSkratka":"X","datumEn":"2026-12-15"}]"#), today: Self.today) } == ["[].datumPrihlasenia"])
        #expect(Self.refusal { try AiS2.decodeExams(Self.answer(#"[{"id":1,"predmetSkratka":"X","datumEn":"15/12/2026","prihlaseny":true}]"#), today: Self.today) }
            == ["[].datumEn"])
        #expect(Self.refusal { try AiS2.decodeExams(Self.answer(#"{"data":[]}"#), today: Self.today) } == ["(root)"])
    }

    @Test func datesAndTimesAcceptTheFormsTheClientsShow() {
        let day = Fixture.date("2026-12-07")
        for text in ["20261207", "2026-12-07", "2026-12-07T08:00:00", "7.12.2026", "07.12.2026", "7. 12. 2026", "07.12.2026, 08.00", "7.12.2026 08:00"] {
            #expect(AISDates.date(text) == day, "\(text)")
        }
        for text in ["", "2026-12-7", "32.12.2026", "7.12.26", "7.12.20261", "1999-01-01", "2026-02-30", "20261307", "7-12-2026", "x7.12.2026"] {
            #expect(AISDates.date(text) == nil, "\(text)")
        }
        #expect(AISDates.time("9:15") == LocalTime("09:15") && AISDates.time("09:15 - 10:45 (90min)") == LocalTime("09:15"))
        #expect(AISDates.time("od 13:05") == LocalTime("13:05"))
        for text in ["", "915", "25:00", "123:45", "9:5", "9:155"] { #expect(AISDates.time(text) == nil, "\(text)") }
    }
}

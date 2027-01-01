import Foundation
import Testing
@testable import TimetableCore

/// Second review round of feature/ais (2026-12-31), after the reviewer's probes.
@Suite("AIS review fixes, round 2")
struct AISReviewFix2Tests {
    typealias Planner = SchoolSyncPlannerTests
    static let upjs = AISUniversity.named("upjs")!
    static let answer = AiS2DecoderTests.answer
    static func refusal<T>(_ run: () throws -> T) -> [String]? { AISRequestTests.refusal(run) }
    static func sheet(_ year: String, id: String = "1") -> AiS2Sheet { AiS2Sheet(id: id, studyID: "101", year: year, name: nil) }
    static func person() throws -> AISPerson { try AISPerson(university: upjs, id: "101", stored: nil) }

    func plan(_ previous: SchoolSnapshot, _ current: SchoolSnapshot) throws -> SchoolSyncPlan {
        var clock = TestClock()
        let db = try Planner.sync(nil, previous, into: Planner.empty, clock: &clock)
        return try SchoolSyncPlanner.plan(previous: previous, current: current, database: db, timetableID: Planner.timetableID(current))
    }

    @Test func h1ASeptemberResitOfTheOldSheetSurvivesTheNewEmptyYear() throws {
        let old = try AiS2.decodeGrades(Self.answer(#"[{"predmetSkratka":"A","kredit":5,"hodnotenieKod":"E","hodnotenieDatum":"05.09.2026"},"#
            + #"{"predmetSkratka":"B","kredit":5,"hodnotenieKod":"C","hodnotenieDatum":"31.08.2026"}]"#), sheet: Self.sheet("2025/2026"))
        let new = try AiS2.decodeGrades(Self.answer("[]"), sheet: Self.sheet("2026/2027", id: "2"))
        #expect(new.part.range == LocalDateRange(start: Fixture.date("2026-10-01"), end: Fixture.date("2027-09-30")))
        let p = try plan(AISSnapshot.make(person: Self.person(), name: "U", grades: old).snapshot,
                         AISSnapshot.make(person: Self.person(), name: "U", grades: new).snapshot)
        #expect(p.deletedGrades.isEmpty)
    }

    @Test func h1ARepeatedSubjectKeepsLastYearsGrade() throws {
        let old = try AiS2.decodeGrades(Self.answer(#"[{"predmetSkratka":"A","kredit":5,"kodSemesterSK":"Z","hodnotenieKod":"FX","hodnotenieDatum":"20.01.2026"}]"#),
                                        sheet: Self.sheet("2025/2026"))
        let new = try AiS2.decodeGrades(Self.answer(#"[{"predmetSkratka":"A","kredit":5,"kodSemesterSK":"Z","hodnotenieKod":"A","hodnotenieDatum":"20.01.2027"}]"#),
                                        sheet: Self.sheet("2026/2027", id: "2"))
        #expect(old.part.items.map(\.externalID) == ["A|Z|2025"] && new.part.items.map(\.externalID) == ["A|Z|2026"])
        let p = try plan(AISSnapshot.make(person: Self.person(), name: "U", grades: old).snapshot,
                         AISSnapshot.make(person: Self.person(), name: "U", grades: new).snapshot)
        #expect(p.deletedGrades.isEmpty && p.grades.map(\.title) == ["A"] && p.counts[.grades]?.added == 1 && p.counts[.grades]?.changed == 0)
    }

    @Test func lowAnExamAiS2DropsOnItsOwnDayStays() throws {
        let before = try AiS2.decodeExams(Self.answer(#"[{"id":1,"predmetSkratka":"A","datumEn":"2026-12-01","datumPrihlasenia":"x"}]"#),
                                          today: Fixture.date("2026-11-20"))
        let now = try AiS2.decodeExams(Self.answer("[]"), today: Fixture.date("2026-12-01"))
        #expect(now.part.range?.start == Fixture.date("2026-12-02"))
        let p = try plan(AISSnapshot.make(person: Self.person(), name: "U", exams: before).snapshot,
                         AISSnapshot.make(person: Self.person(), name: "U", exams: now).snapshot)
        #expect(p.deletedExams.isEmpty)
    }

    @Test func m1UnknownItemKeysAreIgnoredRefusedOrUncertainByMeaning() throws {
        let ok = #""den":1,"casOd":"08:00","casDo":"09:00","predmetNazov":"X""#
        func ais2(_ key: String, _ value: String = #""Z""#) -> String {
            do {
                let read = try AiS2.decodeTimetable(Self.answer("[{" + ok + ",\"\(key)\":\(value)}]"))
                if read.uncertainFields == ["data[].\(key)"] { return "uncertain" }
                if read.unknownFields == ["data[].\(key)"] && read.part.lessons.count == 1 { return "ignored" }
                return "?"
            } catch { return "refused" }
        }
        let expected: [String: String] = [
            "stav": "uncertain", "odpada": "refused", "presunuta": "refused", "zmenena": "ignored", "nahradna": "refused", "skupina": "uncertain",
            "kruzok": "uncertain", "zapisany": "uncertain", "platnostOd": "uncertain", "aktivna": "uncertain", "storno": "refused",
            "isVirtual": "ignored", "oddelenie": "ignored", "eventId": "ignored", "evenement": "ignored", "suplovanie": "refused",
            "odhlaseny": "refused", "cyklus": "refused", "frekvencia": "ignored", "frequency": "refused", "pravidelnost2": "refused",
        ]
        for (key, kind) in expected { #expect(ais2(key) == kind, "\(key)") }
        // An empty value says nothing, whatever the name.
        for value in ["null", "false", "0", "0.0", #""""#, #"" ""#, "[]"] { #expect(ais2("zrusena", value) == "ignored", "\(value)") }
        #expect(ais2("zrusena", "true") == "refused" && ais2("zrusena", "1") == "refused" && ais2("skupina", "[1]") == "uncertain")
        let uisBase = #""courseId":"1","courseName":"X","dayOfWeek":"1","startTime":"08:00","endTime":"09:00""#
        func uis(_ key: String) -> String {
            do {
                let read = try UIS.decodeTimetable(Self.answer(#"{"periodicLessons":[{"# + uisBase + ",\"\(key)\":\"x\"}]}"))
                return read.uncertainFields.isEmpty ? "ignored" : "uncertain"
            } catch { return "refused" }
        }
        for (key, kind) in ["datumOd": "uncertain", "validFrom": "uncertain", "pravidelnost": "refused", "isRegistered": "uncertain",
                            "zapsan": "uncertain", "group": "uncertain", "frequency": "refused", "color": "ignored"] {
            #expect(uis(key) == kind, "\(key)")
        }
        #expect(Self.refusal { try AiS2.decodeExams(Self.answer(#"[{"id":1,"predmetSkratka":"A","datumEn":"2026-12-15","datumPrihlasenia":"x","odhlaseny":true}]"#),
                                                    today: Fixture.date("2026-12-01")) } == ["[].odhlaseny"])
        // Root keys are still refused, and the snapshot carries the uncertain names (never values).
        #expect(Self.refusal { try AiS2.decodeTimetable(Self.answer(#"{"data":[],"skupina":null}"#)) } == ["(root).skupina"])
        let read = try AiS2.decodeTimetable(Self.answer("[{" + ok + #","skupina":"CANARYVALUE"}]"#))
        let result = AISSnapshot.make(person: try Self.person(), name: "U", timetable: read)
        #expect(result.uncertainFields == ["data[].skupina"] && result.unknownFields.isEmpty)
        #expect(!"\(result.uncertainFields)".contains("CANARY"))
    }

    @Test func m6ThousandsOfDaysOffStayCheap() throws {
        let range = LocalDateRange(start: Fixture.date("2026-01-01"), end: Fixture.date("2026-12-31"))
        let base = SchoolTimetable(periods: [], days: Weekday.workweek, lessons: [])
        let wide = #"{"from":"1.1.2000","to":"31.12.2100"}"#
        var started = Date()
        let many = Array(repeating: wide, count: 20_000).joined(separator: ",")
        #expect(Self.refusal { try UIS.decodeDated(Self.answer(#"{"blockLessons":[],"daysOff":["# + many + "]}"), range: range, base: base) }
            == ["(root).daysOff"])
        #expect(Date().timeIntervalSince(started) < 10)
        started = Date()
        let limit = Array(repeating: wide, count: UIS.maxDaysOff).joined(separator: ",")
        let read = try UIS.decodeDated(Self.answer(#"{"blockLessons":[],"daysOff":["# + limit + "]}"), range: range, base: base)
        #expect(read.part.items.count == 365 && Date().timeIntervalSince(started) < 10)
    }

    @Test func lowTheSnapshotResultPrintsNoPerson() throws {
        let result = AISSnapshot.make(person: try AISPerson(university: Self.upjs, id: "CANARY42", stored: nil), name: "U")
        var printed = "", dumped = ""
        print(result, to: &printed)
        dump(result, to: &dumped)
        for text in [printed, dumped, String(describing: result), String(reflecting: result), "\([result])", result.snapshot.scope] {
            #expect(!text.contains("CANARY"), "\(text)")
        }
        #expect(result.snapshot.scope == Self.upjs.scope(person: "CANARY42"))   // a hash, not the person
    }

    @Test func lowWithoutATermTheOddEvenLessonsAreTheTerm() throws {
        func answer(_ start: String) -> AISAnswer {
            Self.answer(#"{"periodicLessons":[{"courseId":"1","courseName":"X","dayOfWeek":"1","startTime":"\#(start)","endTime":"09:50","week":"sudý"}]}"#)
        }
        let weeks = AISWeekAnchor.oddWeek(containing: Fixture.date("2026-09-21"), term: nil)
        let first = try UIS.decodeTimetable(answer("08:00"), weeks: weeks)
        let term = try #require(first.weekTerm)
        #expect(term.hasPrefix("lessons:"))
        #expect(try UIS.decodeTimetable(answer("08:00"), weeks: .oddWeek(containing: Fixture.date("2026-09-21"), term: term)).weekTerm == term)
        #expect(throws: AISError.weekParityNeeded) {
            try UIS.decodeTimetable(answer("08:30"), weeks: .oddWeek(containing: Fixture.date("2026-09-21"), term: term))
        }
    }
}

/// Review follow-up 2027-01-01: numbers given as text are read as `SchoolNumber` reads them (the Kotlin twin), not by
/// `Double(_:)`, which takes "0x10", "nan" and "inf".
@Suite("AIS numbers as text")
struct AISNumberTextTests {
    @Test func hexadecimalAndNonNumbersAreNoNumbers() throws {
        var report = AISReport()
        let item = try #require(AISObject(.object(["a": .string("0x10"), "b": .string("1,5"), "c": .string("nan"), "d": .string("inf")]),
                                          path: "item", known: ["a", "b", "c", "d"], report: &report))
        #expect(item.number("a", report: &report) == nil && item.number("c", report: &report) == nil && item.number("d", report: &report) == nil)
        #expect(item.number("b", report: &report) == 1.5)
    }
}

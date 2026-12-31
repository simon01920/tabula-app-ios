import Foundation
import Testing
@testable import TimetableCore

/// Fixes from the independent review of feature/ais (2026-12-31): H1, M1–M6 and the low findings, one test each.
@Suite("AIS review fixes")
struct AISReviewFixTests {
    typealias Planner = SchoolSyncPlannerTests
    static let upjs = AISUniversity.named("upjs")!
    static let stuba = AISUniversity.named("stuba")!
    static let answer = AiS2DecoderTests.answer
    static func refusal<T>(_ run: () throws -> T) -> [String]? { AISRequestTests.refusal(run) }

    static func sheet(_ year: String) -> AiS2Sheet { AiS2Sheet(id: "1", studyID: "101", year: year, name: nil) }

    // MARK: H1 an empty new year or a list without past exams deletes nothing

    @Test func h1ANewEmptyAcademicYearKeepsLastYearsGrades() throws {
        let person = try AISPerson(university: Self.upjs, id: "101", stored: nil)
        let last = try AiS2.decodeGrades(Self.answer(#"[{"predmetSkratka":"A","kredit":5,"hodnotenieKod":"B","hodnotenieDatum":"20.01.2026"},"#
            + #"{"predmetSkratka":"B","kredit":5,"hodnotenieKod":"C","hodnotenieDatum":"10.06.2026"}]"#), sheet: Self.sheet("2025/2026"))
        let previous = AISSnapshot.make(person: person, name: "U", grades: last).snapshot
        var clock = TestClock()
        let db = try Planner.sync(nil, previous, into: Planner.empty, clock: &clock)
        let empty = try AiS2.decodeGrades(Self.answer("[]"), sheet: Self.sheet("2026/2027"))
        let current = AISSnapshot.make(person: person, name: "U", grades: empty).snapshot
        let plan = try SchoolSyncPlanner.plan(previous: previous, current: current, database: db, timetableID: Planner.timetableID(current))
        #expect(plan.deletedGrades.isEmpty)
        // Control: the same year read again without one grade does delete it.
        let again = try AiS2.decodeGrades(Self.answer(#"[{"predmetSkratka":"A","kredit":5,"hodnotenieKod":"B","hodnotenieDatum":"20.01.2026"}]"#),
                                          sheet: Self.sheet("2025/2026"))
        let shorter = AISSnapshot.make(person: person, name: "U", grades: again).snapshot
        #expect(try SchoolSyncPlanner.plan(previous: previous, current: shorter, database: db, timetableID: Planner.timetableID(shorter))
            .deletedGrades.count == 1)
        #expect(Self.refusal { try AiS2.decodeGrades(Self.answer("[]"), sheet: Self.sheet("aktuálny")) } == ["data[].zapisneListy[].akRok"])
        #expect(Self.sheet("2026/27").academicYear == LocalDateRange(start: Fixture.date("2026-09-01"), end: Fixture.date("2027-08-31")))
        #expect(Self.sheet("2026/2028").academicYear == nil)
    }

    @Test func h1PastExamsStayWhenTheListNoLongerShowsThem() throws {
        let person = try AISPerson(university: Self.upjs, id: "101", stored: nil)
        let json = #"[{"id":1,"predmetSkratka":"A","datumEn":"2026-11-20","datumPrihlasenia":"x"},"#
            + #"{"id":2,"predmetSkratka":"A","datumEn":"2026-12-15","datumPrihlasenia":"x"}]"#
        let before = try AiS2.decodeExams(Self.answer(json), today: Fixture.date("2026-11-01"))
        let previous = AISSnapshot.make(person: person, name: "U", exams: before).snapshot
        var clock = TestClock()
        let db = try Planner.sync(nil, previous, into: Planner.empty, clock: &clock)
        let now = try AiS2.decodeExams(Self.answer("[]"), today: Fixture.date("2026-12-01"))
        let current = AISSnapshot.make(person: person, name: "U", exams: now).snapshot
        let plan = try SchoolSyncPlanner.plan(previous: previous, current: current, database: db, timetableID: Planner.timetableID(current))
        // The past exam stays; the future one the student left is removed.
        #expect(plan.deletedExams == [SchoolSyncPlanner.id("exam", "2", source: "ais2", scope: current.scope)])
    }

    // MARK: M1 unknown keys inside items are ignored unless they may change when a lesson happens

    @Test func m1UnknownItemKeysAreCollectedRiskyOnesAndRootKeysRefused() throws {
        let ok = #""den":1,"casOd":"08:00","casDo":"09:00","predmetNazov":"X""#
        let read = try AiS2.decodeTimetable(Self.answer("[{" + ok + #","poznamka":"x","idAkcie":7,"ján":1}]"#))
        #expect(read.unknownFields == ["data[].?", "data[].idAkcie", "data[].poznamka"])
        for risky in ["parnyTyzden", "tyzdne", "zrusena", "cancelled", "weekNumber", "parita", "oddWeeks", "evenWeeks", "Týždeň"] {
            #expect(Self.refusal { try AiS2.decodeTimetable(Self.answer("[{" + ok + ",\"\(risky)\":true}]")) } != nil, "\(risky)")
        }
        #expect(Self.refusal { try AiS2.decodeTimetable(Self.answer(#"{"data":[],"extra":1}"#)) } == ["(root).extra"])
        let uis = #"{"periodicLessons":[{"courseId":"1","courseName":"X","dayOfWeek":"1","startTime":"08:00","endTime":"09:00","isCancelled":"true"}]}"#
        #expect(Self.refusal { try UIS.decodeTimetable(Self.answer(uis)) } == ["periodicLessons[].isCancelled"])
        // The snapshot carries every read's ignored names for the report.
        let person = try AISPerson(university: Self.upjs, id: "1", stored: nil)
        #expect(AISSnapshot.make(person: person, name: "U", timetable: read).unknownFields == read.unknownFields)
    }

    // MARK: M2 nothing secret in descriptions, debug output or mirrors

    @Test func m2LogsNeverShowCookiesTokensHeadersOrStudentNumbers() throws {
        let session = AiS2Session(cookie: "CANARYCOOKIE", aisAuth: "CANARYTOKEN")
        let request = try AiS2.studiesRequest(Self.upjs, session: session)
        let uis = try UIS.timetableRequest(Self.stuba, student: "987654321", cookie: "CANARYUIS")
        let answer = AISAnswer(status: 200, headers: ["AISAuth": "CANARYTOKEN2", "Set-Cookie": "JSESSIONID=CANARYCOOKIE"], body: Data("CANARYBODY".utf8))
        let person = try AISPerson(university: Self.stuba, id: "987654321", stored: nil)
        let values: [Any] = [session, request, uis, answer, person, [session], Optional(request) as Any]
        for value in values {
            var printed = "", dumped = ""
            print(value, to: &printed)
            dump(value, to: &dumped)
            for text in [printed, dumped, String(describing: value), String(reflecting: value), "\(value)"] {
                for canary in ["CANARY", "987654321"] { #expect(!text.contains(canary), "\(text)") }
            }
        }
        #expect(String(describing: request) == "AISRequest(studies, GET ais2.upjs.sk)")
    }

    // MARK: M3 a refresh never reads another student's data into a connection

    @Test func m3TheRefreshsOwnProofReadMustBeTheStoredPerson() throws {
        let studies = try AiS2.decodeStudies(Self.answer(#"[{"id":202,"zapisneListy":[{"id":9,"akRok":"2026/2027"}]}]"#)).part
        let sheet = try #require(AiS2.latestSheets(in: studies).first)
        #expect(try AiS2.person(of: sheet, at: Self.upjs, stored: nil).id == "202")
        #expect(try AiS2.person(of: sheet, at: Self.upjs, stored: "202").id == "202")
        #expect(throws: AISError.wrongPerson) { try AiS2.person(of: sheet, at: Self.upjs, stored: "101") }
        #expect(throws: AISError.notAllowed) { try AiS2.person(of: sheet, at: Self.stuba, stored: nil) }
        let page = #"<a href="/auth/katalog/rozvrhy_view.pl?rozvrh_student=55555;zobraz=1">"#
        #expect(try UIS.person(inPage: page, at: Self.stuba, stored: "55555").id == "55555")
        #expect(throws: AISError.wrongPerson) { try UIS.person(inPage: page, at: Self.stuba, stored: "44444") }
        #expect(AISError.wrongPerson.l10nKey == "ais.error.wrongPerson")
        // The snapshot's scope comes from the checked person only.
        let person = try UIS.person(inPage: page, at: Self.stuba, stored: nil)
        #expect(AISSnapshot.make(person: person, name: "S").snapshot.scope == "is.stuba.sk|person:55555")
    }

    // MARK: M4 the odd week is asked again for a new term; calendar weeks across a 53-week year

    @Test func m4ANewTermAsksAgainAndCalendarWeeksReanchorEachYear() throws {
        let winter = #"[{"den":2,"casOd":"10:00","casDo":"11:30","predmetNazov":"F","pravidelnost":"nepárny týždeň","datumOd":"22.09.2026","datumDo":"19.12.2026"}]"#
        let first = try AiS2.decodeTimetable(Self.answer(winter), weeks: .oddWeek(containing: Fixture.date("2026-09-22"), term: nil))
        #expect(first.weekTerm == "2026-09-22")
        #expect(throws: Never.self) {
            try AiS2.decodeTimetable(Self.answer(winter), weeks: .oddWeek(containing: Fixture.date("2026-09-22"), term: "2026-09-22"))
        }
        let summer = winter.replacingOccurrences(of: "22.09.2026", with: "16.02.2027").replacingOccurrences(of: "19.12.2026", with: "15.05.2027")
        #expect(throws: AISError.weekParityNeeded) {
            try AiS2.decodeTimetable(Self.answer(summer), weeks: .oddWeek(containing: Fixture.date("2026-09-22"), term: first.weekTerm))
        }
        // A timetable without odd/even weeks has no term to keep.
        #expect(try AiS2.decodeTimetable(Self.answer(#"[{"den":1,"casOd":"08:00","casDo":"09:00","predmetNazov":"X"}]"#)).weekTerm == nil)
        // UIS: the term is the lessons' periodId.
        let uis = #"{"periodicLessons":[{"courseId":"1","courseName":"X","dayOfWeek":"1","startTime":"08:00","endTime":"09:00","week":"sudý","periodId":"900"}]}"#
        #expect(try UIS.decodeTimetable(Self.answer(uis), weeks: .oddWeek(containing: Fixture.date("2026-09-21"), term: nil)).weekTerm == "900")
        #expect(throws: AISError.weekParityNeeded) {
            try UIS.decodeTimetable(Self.answer(uis), weeks: .oddWeek(containing: Fixture.date("2026-09-21"), term: "899"))
        }
        // Calendar weeks: ISO 2026 has 53 weeks, so W53 (28 Dec) and W01 2027 (4 Jan) are both odd.
        let december = try #require(try AiS2.decodeTimetable(Self.answer(winter), weeks: .calendarWeeks(today: Fixture.date("2026-12-21"))).part.weekCycle)
        #expect(ISOWeek.weeksInYear(2026) == 53)
        #expect(AISLessons.cycleWeek(of: Fixture.date("2026-12-21"), in: december) == 2)  // W52 even
        #expect(AISLessons.cycleWeek(of: Fixture.date("2026-12-28"), in: december) == 1)  // W53 odd
        #expect(AISLessons.cycleWeek(of: Fixture.date("2026-10-06"), in: december) == 1)  // W41 odd
        // Known limit until the next refresh: the December anchor counts on and calls W01 even …
        #expect(AISLessons.cycleWeek(of: Fixture.date("2027-01-04"), in: december) == 2)
        // … the first refresh in 2027 re-anchors on W01 2027.
        let january = try #require(try AiS2.decodeTimetable(Self.answer(winter), weeks: .calendarWeeks(today: Fixture.date("2027-01-05"))).part.weekCycle)
        #expect(AISLessons.cycleWeek(of: Fixture.date("2027-01-04"), in: january) == 1)
        #expect(AISLessons.cycleWeek(of: Fixture.date("2027-01-11"), in: january) == 2)
    }

    // MARK: M5 dates with a zone are converted, never cut off

    @Test func m5ZonedDatesAreConvertedInBratislava() {
        let cases: [(String, String?)] = [
            ("2026-12-07T23:30:00Z", "2026-12-08"), ("2026-12-07T22:59:59Z", "2026-12-07"), ("2026-12-07T23:00:00Z", "2026-12-08"),
            ("2026-06-30T22:30:00Z", "2026-07-01"), ("2026-06-30T21:59:00Z", "2026-06-30"), ("2026-12-07T23:30:00+01:00", "2026-12-07"),
            ("2026-12-07T01:00:00.123-0500", "2026-12-07"), ("2026-12-07T20:00:00-05:00", "2026-12-08"), ("2026-12-07T10:00:00", "2026-12-07"),
            ("2026-12-07 10:00", "2026-12-07"), ("2026-12-07T00:30+02:00", "2026-12-06"),
            ("2026-12-07x", nil), ("2026-12-07T25:00:00Z", nil), ("2026-12-07T10:00:00Q", nil), ("2026-12-07T10:00:00+1", nil),
            ("2026-12-07T10", nil), ("2026-12-07T10:00:00.Z", nil),
        ]
        for (text, expected) in cases { #expect(AISDates.date(text) == expected.map { Fixture.date($0) }, "\(text)") }
    }

    // MARK: M6 and Low 1 dated reads

    @Test func m6DaysOffAreClampedAndLow1ADatedAnswerNeedsItsLessonsList() throws {
        let range = LocalDateRange(start: Fixture.date("2026-12-14"), end: Fixture.date("2026-12-20"))
        let base = SchoolTimetable(periods: [], days: Weekday.workweek, lessons: [])
        let wide = #"{"blockLessons":[],"daysOff":[{"from":"1.1.2000","to":"31.12.2100","name":"x"},{"from":"10.12.2026","to":"15.12.2026"},"#
            + #"{"date":"1.1.2027"},"25.12.2026"]}"#
        let read = try UIS.decodeDated(Self.answer(wide), range: range, base: base)
        #expect(read.part.items.map(\.date) == range.days.map { $0 })
        #expect(Set(read.part.items.map(\.kind)) == [.cancelDay])
        #expect(Self.refusal { try UIS.decodeDated(Self.answer("{}"), range: range, base: base) } == ["(root).blockLessons"])
        #expect(Self.refusal { try UIS.decodeDated(Self.answer(#"{"blockLessons":null,"daysOff":[]}"#), range: range, base: base) }
            == ["(root).blockLessons"])
    }

    // MARK: Low 2–5, 9

    @Test func low2NullPeriodicLessonsAreRefused() {
        #expect(Self.refusal { try UIS.decodeTimetable(Self.answer(#"{"periodicLessons":null}"#)) } == ["(root).periodicLessons"])
    }

    @Test func low3OnlyTheExactHostPasses() {
        func kind(_ address: String) -> AISRequest.Kind? {
            guard let url = URL(string: address) else { return nil }
            return try? AISAllowList.check(.get, url, university: Self.upjs)
        }
        #expect(kind("https://ais2.upjs.sk/ais/rest/apps/rozvrh/data?lng=SK") == .timetable)
        for address in ["https://ais2%2Eupjs%2Esk/ais/rest/apps/rozvrh/data?lng=SK", "https://ais2.upjs.sk:/ais/rest/apps/rozvrh/data?lng=SK",
                        "https://ais2.upj\u{0455}.sk/ais/rest/apps/rozvrh/data?lng=SK", "https://xn--ais2-upj-.sk/ais/rest/apps/rozvrh/data?lng=SK",
                        "https://AIS2.UPJS.SK/ais/rest/apps/rozvrh/data?lng=SK", "https://ais2.upjs.sk./ais/rest/apps/rozvrh/data?lng=SK",
                        "https://ais2.upjs.sk:443/ais/rest/apps/rozvrh/data?lng=SK"] {
            #expect(kind(address) == nil, "\(address)")
        }
    }

    @Test func low4ManyDatedLessonsAgainstALargeBaseStayFast() throws {
        let base = try UIS.decodeTimetable(Self.answer(#"{"periodicLessons":["# + (0..<400).map { index in
            #"{"courseId":"\#(index)","courseName":"C","dayOfWeek":"\#(index % 5 + 1)","startTime":"08:00","endTime":"09:00"}"#
        }.joined(separator: ",") + "]}")).part
        let range = LocalDateRange(start: Fixture.date("2026-12-14"), end: Fixture.date("2026-12-18"))
        let dated = (0..<4000).map { index in
            #"{"date":"202612\#(14 + index % 5)","courseId":"\#(index % 800)","courseName":"C","startTime":"08:00","endTime":"09:00"}"#
        }.joined(separator: ",")
        let started = Date()
        let read = try UIS.decodeDated(Self.answer(#"{"blockLessons":["# + dated + "]}"), range: range, base: base)
        #expect(Date().timeIntervalSince(started) < 10)
        #expect(read.part.items.allSatisfy { $0.kind == .add })
    }

    @Test func low5DatedReadsArePacedAndABackwardsClockNeverBlocks() {
        var pacing = AISPacing()
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        pacing.didStart(.datedTimetable, at: start)
        pacing.didFinish()
        #expect(pacing.nextAllowed(.datedTimetable, now: start.addingTimeInterval(60)) == start.addingTimeInterval(900))
        #expect(pacing.nextAllowed(.timetable, now: start.addingTimeInterval(60)) == start.addingTimeInterval(60))
        // The clock goes back a day: the reads recorded "in the future" limit nothing.
        let earlier = start.addingTimeInterval(-86_400)
        #expect(pacing.nextAllowed(.datedTimetable, now: earlier) == earlier)
        #expect(pacing.nextAllowed(.grades, now: earlier) == earlier)
        pacing.didStart(.grades, at: earlier)
        #expect(pacing.sent == [earlier])
    }

    @Test func low9LeftOutReachesTheSnapshotResult() throws {
        let person = try AISPerson(university: Self.upjs, id: "101", stored: nil)
        let grades = try AiS2.decodeGrades(Self.answer(#"[{"predmetSkratka":"TV","kredit":0,"hodnotenieKod":"A","hodnotenieDatum":"20.01.2027"}]"#),
                                           sheet: Self.sheet("2026/2027"))
        let result = AISSnapshot.make(person: person, name: "U", grades: grades)
        #expect(result.leftOut == [.grades: 1])
        #expect(AISSnapshot.make(person: person, name: "U").leftOut.isEmpty)
    }
}

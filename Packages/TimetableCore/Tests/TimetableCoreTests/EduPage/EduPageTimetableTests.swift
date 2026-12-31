import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC §3: school input, requests, the published/private decision, the base timetable, dated changes and week A.
/// Fixtures in Tests/Fixtures/edupage are cut down from public answers and anonymised (invented school, class, teacher, room and
/// subject names and IDs).
@Suite("EduPage timetable")
struct EduPageTimetableTests {
    static func fixture(_ name: String) throws -> Data {
        try Data(contentsOf: RepositoryFile.url("Packages/TimetableCore/Tests/Fixtures/edupage/\(name).json"))
    }

    static let school = try! EduPageSchool(input: "school-a")
    static let today = Fixture.date("2026-12-14")
    static let context = CalendarContext(timeZone: Fixture.zone("Europe/Bratislava"), firstWeekday: .monday)

    static func json(_ object: Any) -> Data { try! JSONSerialization.data(withJSONObject: object) }

    /// A base answer from tables.
    static func base(_ tables: [String: [[String: Any]]]) -> Data {
        json(["r": ["dbiAccessorRes": ["tables": tables.map { ["id": $0.key, "data_rows": $0.value] }]]])
    }

    static var periods: [[String: Any]] { [
        ["id": "1", "period": "1", "name": "1.", "starttime": "8:00", "endtime": "8:45"],
        ["id": "2", "period": "2", "name": "2.", "starttime": "08:55", "endtime": "09:40"],
        ["id": "3", "period": "3", "name": "3.", "starttime": "09:50", "endtime": "10:35"],
    ] }

    // MARK: School input

    @Test func schoolInput() throws {
        for input in ["school-a", " School-A ", "school-a.edupage.org", "https://school-a.edupage.org/timetable/?x=1",
                      "SCHOOL-A.EDUPAGE.ORG.", "school-a.edupage.org:443/login", "http://user@school-a.edupage.org"] {
            #expect(try EduPageSchool(input: input).subdomain == "school-a", "\(input)")
        }
        for input in ["", "www", "portal.edupage.org", "login", "help", "school a", "school.example.com", "a.b.edupage.org",
                      "school_a", "škola", String(repeating: "a", count: 64), "https://evil.org/school-a.edupage.org",
                      "school-a.edupage.org.evil.org"] {
            #expect(throws: EduPageError.invalidSchool, "\(input)") { try EduPageSchool(input: input) }
        }
        #expect(Self.school.host == "school-a.edupage.org")
        // Before every request and for redirects: https, exactly this host, no user, port or fragment.
        for good in ["https://school-a.edupage.org/timetable/", "https://SCHOOL-A.edupage.org/x?y=1"] {
            #expect(Self.school.owns(URL(string: good)!), "\(good)")
        }
        for bad in ["http://school-a.edupage.org/", "https://school-a.edupage.org.evil.example/", "https://evil.example/#.edupage.org",
                    "https://user@school-a.edupage.org/", "https://school-a.edupage.org:8443/", "https://school-a.edupage.org/#x",
                    "https://school-b.edupage.org/", "https://xn--school-a-9ta.edupage.org/"] {
            #expect(!Self.school.owns(URL(string: bad)!), "\(bad)")
        }
        #expect(throws: EduPageError.invalidSchool) { try EduPageSchool(input: "ѕchool-a") } // Cyrillic look-alike
    }

    // MARK: Requests

    @Test func requestsCarryNoNetworkingAndEscapeEverything() throws {
        #expect(EduPageRequest.timetablePage.path == "/timetable/" && EduPageRequest.timetablePage.method == .get)
        let list = EduPageRequest.timetableList(year: 2026)
        #expect(list.path == "/timetable/server/ttviewer.js?__func=getTTViewerData" && list.method == .post)
        #expect(String(decoding: list.body!, as: UTF8.self) == #"{"__args":[null,2026],"__gsh":"00000000"}"#)
        #expect(String(decoding: EduPageRequest.timetable(number: "28\"0").body!, as: UTF8.self) == #"{"__args":[null,"28\"0"],"__gsh":"00000000"}"#)
        let dated = EduPageRequest.dated(year: 2026, from: Fixture.date("2026-12-14"), to: Fixture.date("2026-12-20"), classID: "-25")
        let body = try JSONSerialization.jsonObject(with: dated.body!) as! [String: Any]
        let args = body["__args"] as! [Any]
        #expect(args[0] is NSNull)
        let params = args[1] as! [String: Any]
        #expect(params["datefrom"] as? String == "2026-12-14" && params["id"] as? String == "-25" && params["table"] as? String == "classes")
        let login = EduPageRequest.mobileLogin(school: Self.school, name: "pupil@x.sk", password: EduPageSecret("p&ss=wörd+"))
        #expect(login.path == "/login/mauth")
        let form = String(decoding: login.body!, as: UTF8.self)
        #expect(form.hasPrefix("m=pupil%40x.sk&h=p%26ss%3Dw%C3%B6rd%2B&edupage=school-a&fromEdupage=school-a&"))
        #expect(form.contains("mobileLogin=1") && form.contains("version=2020.0.18"))
        #expect(login.headers["Content-Type"]?.hasPrefix("application/x-www-form-urlencoded") == true)
        let web = EduPageRequest.webLogin(school: Self.school, name: "a\nb", password: EduPageSecret("x\"y"), token: EduPageSecret("t"))
        #expect(web.path == "/login/?cmd=MainLogin&akcia=login")
        let rpc = String(decoding: web.body!, as: UTF8.self).removingPercentEncoding!
        #expect(rpc.contains(#"rpcparams={"username":"a\nb","password":"x\"y","userToken":"t""#))
        #expect(EduPageRequest.switchChild(studentID: "12&3").path == "/login/switchchild?studentid=12%263")
        #expect(EduPageRequest.grades(halfYear: "P2").path == "/znamky/?barNoSkin=1&nadobdobie=P2")
        #expect(EduPageRequest.homework(from: Self.today, to: Self.today.adding(days: 13)).path == "/exam/?datefrom=2026-12-14&dateto=2026-12-27")
        #expect(EduPageRequest.twoFactorComplete(secret: EduPageSecret("s")).path.hasSuffix("akcia=login"))
        // A request prints without body or query (the password, IDs and dates stay out of logs).
        #expect("\(login)" == "POST /login/mauth" && String(reflecting: login) == "POST /login/mauth")
        #expect("\(EduPageRequest.switchChild(studentID: "CANARY-1"))".contains("CANARY") == false)
        #expect("\(Mirror(reflecting: login).children.map(\.value))".contains("ss") == false)
        #expect(list.url(for: Self.school).absoluteString == "https://school-a.edupage.org/timetable/server/ttviewer.js?__func=getTTViewerData")
        #expect(EduPageTimetableList.schoolYear(of: Fixture.date("2027-01-10")) == 2026)
        #expect(EduPageTimetableList.schoolYear(of: Fixture.date("2026-08-20")) == 2026)
    }

    // MARK: Published, private, nothing

    @Test func publishedPrivateOrNothing() throws {
        let published = try EduPageTimetableList(answer: Self.fixture("school-a-list"))
        guard case .published(let entry) = published.availability(today: Self.today) else { Issue.record("not published"); return }
        #expect(entry.number == "280" && published.datedAllowed)
        #expect(try EduPageTimetableList(answer: Self.fixture("private-list")).availability(today: Self.today) == .signInRequired)
        #expect(try EduPageTimetableList(answer: Self.fixture("hidden-list")).availability(today: Self.today) == .nothingPublished)
        let university = try EduPageTimetableList(answer: Self.fixture("university-list"))
        #expect(!university.datedAllowed)
        if case .published(let entry) = university.availability(today: Self.today) { #expect(entry.number == "25") } else { Issue.record("uni") }
        // Without a visible default: the latest started, else the next one.
        func list(_ rows: [[String: Any]], defaultNumber: String = "") throws -> EduPageTimetableList {
            try EduPageTimetableList(answer: Self.json(["r": ["regular": ["default_num": defaultNumber, "timetables": rows]]]))
        }
        let rows: [[String: Any]] = [["tt_num": 1, "datefrom": "2026-09-01", "hidden": false], ["tt_num": "2", "datefrom": "2026-12-01", "hidden": "0"],
                                     ["tt_num": "3", "datefrom": "2027-02-01", "hidden": false], ["tt_num": "4", "datefrom": "2026-12-10", "hidden": true]]
        #expect(try list(rows, defaultNumber: "4").availability(today: Self.today).number == "2")
        #expect(try list(rows).availability(today: Fixture.date("2026-01-01")).number == "1")
        #expect(try list(Array(rows.suffix(2))).availability(today: Self.today).number == "3")
        #expect(throws: EduPageError.unreadable) { try EduPageTimetableList(answer: Data("<html>login</html>".utf8)) }
    }

    // MARK: Base timetable (fixture)

    @Test func schoolFixtureClassGroupsAndPeriods() throws {
        let base = try EduPageBase(answer: Self.fixture("school-a-tt"))
        #expect(base.classes.map(\.name) == ["1.A", "1.B"])
        // Period key "0" is named "1" at this school: key and label differ.
        #expect(base.periods.first?.key == "0" && base.periods.first?.label == "1")
        #expect(base.periods.count == 10)
        let divisions = base.divisions(ofClass: "c1")
        #expect(divisions.map { $0.groups.map(\.name) } == [["1.skupina", "2.skupina"], ["1.sk-etv", "2.sk-etv"], ["etv", "nbv1", "nbv2"],
                                                            ["ch 1", "ch 2", "d"], ["etv1", "etv2"]])
        let first = Set(divisions.compactMap { $0.groups.first?.id })
        let second = Set(divisions.compactMap { $0.groups.dropFirst().first?.id })
        let (a, leftOut) = try base.snapshot(school: Self.school, selection: .init(classID: "c1", groupIDs: first), today: Self.today)
        let (b, _) = try base.snapshot(school: Self.school, selection: .init(classID: "c1", groupIDs: second), today: Self.today)
        let (none, _) = try base.snapshot(school: Self.school, selection: .init(classID: "c1"), today: Self.today)
        #expect(leftOut == EduPageBase.LeftOut())
        #expect(a.timetable?.lessons.count == 31 && none.timetable?.lessons.count == 18)
        #expect(a.timetable?.lessons != b.timetable?.lessons) // groups of the same division
        #expect(a.timetable?.weekCycle == nil && a.timetable?.days == Weekday.workweek)
        #expect(a.timetable?.lessons.contains { $0.span == 3 } == true && a.timetable?.lessons.contains { $0.span == 2 } == true)
        #expect(a.scope == "school-a|class:c1" && a.source == "edupage" && a.name == "1.A")
        // A lesson for both classes is in both.
        let otherGroups = Set(base.divisions(ofClass: "c2").compactMap { $0.groups.first?.id })
        let (other, _) = try base.snapshot(school: Self.school, selection: .init(classID: "c2", groupIDs: otherGroups), today: Self.today)
        let shared = Set(a.timetable!.lessons.map(\.externalID)).intersection(other.timetable!.lessons.map(\.externalID))
        #expect(!shared.isEmpty)
        #expect(throws: EduPageError.classNotFound) { try base.snapshot(school: Self.school, selection: .init(classID: "zz"), today: Self.today) }
        #expect(a.subjects.allSatisfy { $0.name.hasPrefix("Subject ") })
    }

    @Test func universityStudyGroup() throws {
        let base = try EduPageBase(answer: Self.fixture("university-tt"))
        let group = try #require(base.classes.first)
        #expect(base.weeks.count == 5) // five named weeks, every card in all of them: no cycle
        let division = try #require(base.divisions(ofClass: group.id).first)
        let (snapshot, leftOut) = try base.snapshot(school: Self.school, selection: .init(classID: group.id, groupIDs: [division.groups[0].id]),
                                                   today: Self.today)
        #expect(snapshot.timetable?.weekCycle == nil && leftOut.unsupportedWeeks == 0)
        #expect(snapshot.timetable?.lessons.count == 11)
        #expect(snapshot.timetable?.periods.first?.label == "8:25")
        #expect(!base.needsWeekCycle(classID: group.id, groupIDs: [], term: nil))
    }

    /// Fixture → snapshot → plan → database: the timetable shows the base week and the dated changes.
    @Test func endToEndIntoTheDatabase() throws {
        let base = try EduPageBase(answer: Self.fixture("school-a-tt"))
        let dated = try EduPageDated(answer: Self.fixture("school-a-cur"))
        let chosen = Set(base.divisions(ofClass: "c1").compactMap { $0.groups.first?.id })
        let selection = EduPageBase.Selection(classID: "c1", groupIDs: chosen)
        #expect(base.detectWeek([dated], selection: selection) == .notNeeded)
        let (snapshot, _) = try base.snapshot(school: Self.school, selection: selection, today: Self.today)
        let range = LocalDateRange(start: Self.today, end: Self.today.adding(days: 13))
        let (current, unreadable) = base.addingChanges([dated], to: snapshot, selection: selection, range: range)
        let changes = current.changes!.items
        #expect(unreadable == 0)
        #expect(changes.filter { $0.kind == .modify }.count == 7 && changes.filter { $0.kind == .cancel }.count == 3)
        // Tuesday: the school ends early, so the last three lessons are cancelled.
        #expect(changes.filter { $0.kind == .cancel }.allSatisfy { $0.date == Fixture.date("2026-12-15") })
        // The next week has no items at all (not published): no change there.
        #expect(changes.allSatisfy { $0.date <= Fixture.date("2026-12-18") })
        var clock = TestClock()
        let id = SchoolSyncPlanner.timetableID(source: current.source, scope: current.scope)
        let plan = try SchoolSyncPlanner.plan(previous: nil, current: current, database: SchoolSyncPlannerTests.empty, timetableID: id)
        let db = try SchoolSyncPlannerTests.apply(plan, to: SchoolSyncPlannerTests.empty, clock: &clock)
        #expect(db.validate().filter { $0.severity == .error }.isEmpty)
        let resolver = try #require(ScheduleResolver(database: db, timetableID: id, context: Self.context))
        let tuesday = resolver.day(Fixture.date("2026-12-15")).entries
        #expect(tuesday.filter { $0.status == .cancelled }.count == 3)
        // The resolved Monday equals the dated Monday of the user's groups.
        let names = base.groupNames(classID: "c1", chosen: chosen).users
        let mondayItems = dated.items.filter { $0.date == Self.today && $0.kind == .lesson && $0.groupNames.contains { names.contains($0) } }
        let resolved = resolver.day(Self.today).entries.filter { $0.status != .cancelled }
        #expect(resolved.count == mondayItems.count)
        #expect(Set(resolved.map(\.startTime)) == Set(mondayItems.compactMap(\.start)))
        // Applying the same answer again changes nothing.
        #expect(try SchoolSyncPlanner.plan(previous: current, current: current, database: db, timetableID: id).isEmpty)
    }

    // MARK: Masks, cycles, terms (hand-written)

    static func smallBase(weeks: [String], cards: [[String: Any]], lessons: [[String: Any]]? = nil, terms: Int = 1) -> Data {
        base([
            "periods": periods,
            "days": (0..<5).map { ["id": String($0), "name": "D\($0)"] },
            "weeks": weeks.enumerated().map { ["id": String($0.offset), "name": "Week " + $0.element, "short": $0.element] },
            "terms": (0..<terms).map { ["id": String($0), "name": "Term \($0 + 1)"] },
            "classes": [["id": 7, "name": "2.B"]],
            "groups": [["id": "*1", "name": "Whole", "classid": 7, "entireclass": true]],
            "subjects": [["id": "m", "name": "Maths", "short": "M"], ["id": "p", "name": "Physics"]],
            "teachers": [["id": "t", "short": "TT"]],
            "classrooms": [["id": "r", "name": "Lab", "short": "L"]],
            "lessons": lessons ?? [["id": "L1", "subjectid": "m", "classids": [7], "teacherids": ["t"], "durationperiods": 1, "terms": "1"],
                                   ["id": "L2", "subjectid": "p", "classids": ["7"], "durationperiods": "9", "terms": "01"]],
            "cards": cards,
        ])
    }

    @Test func masksOfOtherLengthsAndWeekCycles() throws {
        let cards: [[String: Any]] = [
            ["id": "a", "lessonid": "L1", "period": "1", "days": "0100000", "weeks": "10", "classroomids": ["r"]], // 7-day mask, week A
            ["id": "b", "lessonid": "L1", "period": "2", "days": "01", "weeks": "011"], // longer mask than weeks: B only
            ["id": "c", "lessonid": "L1", "period": "1", "days": "1", "weeks": ""], // empty: every week
            ["id": "d", "lessonid": "L1", "period": "3", "days": "00100", "weeks": "11"], // all weeks
            ["id": "e", "lessonid": "L1", "period": "1", "days": "00000", "weeks": "1"], // no day: unplaced
            ["id": "f", "lessonid": "L1", "period": "9", "days": "00010", "weeks": "1"], // unknown period: unplaced
            ["id": "g", "lessonid": "L1", "period": "1", "days": "00010", "weeks": "00"], // no week: unplaced
            ["id": "h", "lessonid": "L2", "period": "2", "days": "10100", "weeks": "11"], // two days, span 9 cut to 2
            ["id": "j", "lessonid": "L2", "period": "3", "days": "00001", "weeks": "1"], // shorter mask: missing weeks are off (A only)
            ["id": "i", "lessonid": "missing", "period": "1", "days": "1"],
        ]
        let base = try EduPageBase(answer: Self.smallBase(weeks: ["A", "B"], cards: cards))
        #expect(base.periods.map(\.start.isoString) == ["08:00", "08:55", "09:50"])
        #expect(base.needsWeekCycle(classID: "7", groupIDs: [], term: nil))
        let anchor = EduPageBase.WeekAnchor(date: Fixture.date("2027-01-13"), week: 2)
        let (snapshot, leftOut) = try base.snapshot(school: Self.school, selection: .init(classID: "7", weekAnchor: anchor), today: Self.today)
        let lessons = try #require(snapshot.timetable?.lessons)
        #expect(leftOut.unplaced == 3)
        #expect(lessons.map(\.externalID) == ["a", "b", "c", "d", "h|1", "h|3", "j"])
        #expect(lessons.map(\.cycleWeeks) == [[1], [2], nil, nil, nil, nil, [1]])
        #expect(lessons[0].weekday == .tuesday && lessons[0].room == "Lab" && lessons[0].teacher == "TT")
        #expect(lessons[4].span == 2 && lessons[4].weekday == .monday && lessons[5].weekday == .wednesday)
        #expect(snapshot.timetable?.weekCycle == SchoolWeekCycle(length: 2, labels: ["A", "B"], anchorDate: Fixture.date("2027-01-11"), anchorWeek: 2))
        // Seven weeks cannot be a cycle: lessons in only some weeks are left out, every-week ones stay.
        let long = try EduPageBase(answer: Self.smallBase(weeks: ["1", "2", "3", "4", "5", "6", "7"], cards: [
            ["id": "a", "lessonid": "L1", "period": "1", "days": "1", "weeks": "1000000"],
            ["id": "b", "lessonid": "L1", "period": "2", "days": "1", "weeks": "1111111"]]))
        let (longSnapshot, longLeft) = try long.snapshot(school: Self.school, selection: .init(classID: "7"), today: Self.today)
        #expect(longLeft.unsupportedWeeks == 1 && longSnapshot.timetable?.lessons.map(\.externalID) == ["b"])
        #expect(longSnapshot.timetable?.weekCycle == nil)
    }

    @Test func termsFilterLessons() throws {
        let cards: [[String: Any]] = [["id": "a", "lessonid": "L1", "period": "1", "days": "1"], ["id": "b", "lessonid": "L2", "period": "2", "days": "1"]]
        let base = try EduPageBase(answer: Self.smallBase(weeks: ["A"], cards: cards, terms: 2))
        func ids(_ term: Int?) throws -> [String] {
            try base.snapshot(school: Self.school, selection: .init(classID: "7", term: term), today: Self.today).0.timetable!.lessons.map(\.externalID)
        }
        #expect(try ids(0) == ["a"])
        #expect(try ids(1) == ["b"])
        #expect(try ids(nil) == ["a", "b"])
    }

    // MARK: Week A

    static func dated(_ items: [[String: Any]]) throws -> EduPageDated { try EduPageDated(answer: json(["r": ["ttitems": items]])) }

    static func item(_ date: String, _ period: String, _ subject: String, type: String = "card", extra: [String: Any] = [:]) -> [String: Any] {
        ["type": type, "date": date, "uniperiod": period, "subjectid": subject, "classids": ["7"], "groupnames": [""], "teacherids": ["t"]]
            .merging(extra) { $1 }
    }

    @Test func weekADetection() throws {
        let cards: [[String: Any]] = [["id": "a", "lessonid": "L1", "period": "1", "days": "1", "weeks": "10"],
                                      ["id": "b", "lessonid": "L2", "period": "1", "days": "1", "weeks": "01"]]
        let base = try EduPageBase(answer: Self.smallBase(weeks: ["A", "B"], cards: cards))
        let selection = EduPageBase.Selection(classID: "7")
        // Monday 2027-01-11 has Physics (week B), the next Monday Maths (week A): consistent.
        let both = try Self.dated([Self.item("2027-01-11", "1", "p"), Self.item("2027-01-18", "1", "m")])
        #expect(base.detectWeek([both], selection: selection) == .found(.init(date: Fixture.date("2027-01-11"), week: 2)))
        // The same subject both weeks contradicts the cycle; nothing dated says nothing.
        let contradiction = try Self.dated([Self.item("2027-01-11", "1", "p"), Self.item("2027-01-18", "1", "p")])
        #expect(base.detectWeek([contradiction], selection: selection) == .unclear)
        #expect(base.detectWeek([try Self.dated([])], selection: selection) == .unclear)
        let flat = try EduPageBase(answer: Self.smallBase(weeks: ["A"], cards: [["id": "a", "lessonid": "L1", "period": "1", "days": "1"]]))
        #expect(flat.detectWeek([both], selection: selection) == .notNeeded)
    }

    // MARK: Changes (hand-written)

    @Test func changesCancelledVersusNotPublishedAndEvents() throws {
        let cards: [[String: Any]] = [["id": "a", "lessonid": "L1", "period": "1", "days": "11000"],
                                      ["id": "b", "lessonid": "L2", "period": "2", "days": "11000"]]
        let base = try EduPageBase(answer: Self.smallBase(weeks: ["A"], cards: cards))
        let selection = EduPageBase.Selection(classID: "7")
        let (snapshot, _) = try base.snapshot(school: Self.school, selection: selection, today: Self.today)
        let range = LocalDateRange(start: Fixture.date("2027-01-11"), end: Fixture.date("2027-01-24"))
        let dated = try Self.dated([
            // Monday 11th: Maths normal; Physics missing → cancelled; an extra lesson in period 3.
            Self.item("2027-01-11", "1", "m"), Self.item("2027-01-11", "3", "p"),
            // Tuesday 12th: a substitute teacher (unknown ID: not touched), room changed; Maths in period 2 instead of Physics.
            Self.item("2027-01-12", "1", "m", extra: ["teacherids": ["-43"], "classroomids": ["r"], "changed": true]),
            Self.item("2027-01-12", "2", "m", extra: ["teacherids": []]),
            // Monday 18th: only a whole-day event → the day is cancelled.
            ["type": "event", "date": "2027-01-18", "uniperiod": "ad", "allday": 1, "name": "Ski trip", "classids": []],
            // Tuesday 19th: an event over period 2 only, and no lessons → that lesson is cancelled.
            ["type": "event", "date": "2027-01-19", "starttime": "08:50", "endtime": "09:45", "name": "Talk", "classids": ["7"], "groupnames": [""]],
            // Another class, another group: ignored. Wednesday has no lessons at all.
            Self.item("2027-01-13", "1", "m", extra: ["classids": ["8"]]),
            Self.item("2027-01-11", "2", "p", extra: ["groupnames": ["Group X"]]),
            // Not placeable: unknown period and subject.
            Self.item("2027-01-11", "x", "m"), Self.item("2027-01-11", "1", "zz"),
        ])
        let (current, unreadable) = base.addingChanges([dated], to: snapshot, selection: selection, range: range)
        let changes = current.changes!.items.map { "\($0.date) \($0.kind.rawValue) \($0.lessonID ?? "-") \($0.subjectID ?? "") \($0.teacher ?? "") \($0.note ?? "")" }
        #expect(unreadable == 2)
        #expect(changes == [
            "2027-01-11 cancel b|1   ",
            "2027-01-11 add - p TT ",
            "2027-01-12 modify a|2   ",
            "2027-01-12 modify b|2 m  ",
            "2027-01-18 cancelDay -   Ski trip",
            "2027-01-19 cancel b|2   ",
        ])
        // The substitute's name is unknown: no teacher change is made up; the room change is kept.
        #expect(current.changes?.items[2].teacher == nil && current.changes?.items[2].room == "Lab")
        #expect(current.changes?.range == range)
    }

    /// S15: pupils, names and other fields EduPage sends are never kept; only what `SchoolSnapshot` names is.
    @Test func onlyWhatTheSnapshotNamesIsKept() throws {
        let answer = Self.base([
            "periods": Self.periods,
            "classes": [["id": "7", "name": "2.B", "teacherid": "CANARY-teacher-id", "customfields": [["field": "x", "value": "CANARY-field"]]]],
            "students": [["id": "CANARY-student-id", "firstname": "CANARY-first", "lastname": "CANARY-last", "classid": "7"]],
            "subjects": [["id": "m", "name": "Maths"]],
            "teachers": [["id": "t", "short": "TT", "firstname": "CANARY-teacher-name"]],
            "lessons": [["id": "L1", "subjectid": "m", "classids": ["7"], "teacherids": ["t"], "studentids": ["CANARY-student-id"]]],
            "cards": [["id": "a", "lessonid": "L1", "period": "1", "days": "1"]],
        ])
        let base = try EduPageBase(answer: answer)
        let (snapshot, _) = try base.snapshot(school: Self.school, selection: .init(classID: "7"), today: Self.today)
        let encoded = String(decoding: try TabulaJSON.makeEncoder().encode(snapshot), as: UTF8.self)
        #expect(!encoded.contains("CANARY") && encoded.contains("TT"))
        #expect(!"\(base)".contains("CANARY"))
    }

    // MARK: Hostile data

    @Test func damagedAndHostileAnswers() throws {
        for bad in [Data(), Data("null".utf8), Data("[]".utf8), Data("{\"r\":5}".utf8), Data("<html>".utf8), Data("eqz:!!!".utf8),
                    Data((String(repeating: "[", count: 200) + String(repeating: "]", count: 200)).utf8)] {
            #expect(throws: EduPageError.unreadable) { try EduPageBase(answer: bad) }
            #expect(throws: EduPageError.unreadable) { try EduPageDated(answer: bad) }
        }
        #expect(throws: EduPageError.tooLarge) { try EduPageBase(answer: Data(count: EduPageJSON.maxBytes + 1)) }
        // Wrong types everywhere: numbers for IDs, text for numbers, objects where lists belong. Nothing traps.
        let weird = Self.base([
            "periods": [["period": 1, "starttime": 800, "endtime": "x"], ["period": "2", "starttime": "09:00", "endtime": "08:00"],
                        ["period": "3", "starttime": "10:00", "endtime": "10:45"], ["period": "4", "starttime": "10:30", "endtime": "11:15"]],
            "classes": [["id": 1, "name": ["x"], "short": "1.A"], ["name": "no id"]],
            "lessons": [["id": "L", "subjectid": "s", "classids": 1, "groupids": "x", "durationperiods": -5, "terms": 1]],
            "cards": [["id": "k", "lessonid": "L", "period": 3, "days": 10000, "weeks": ["1"]]],
            "subjects": [["id": "s", "name": "S\u{202E}evil\u{0000}"]],
        ])
        let base = try EduPageBase(answer: weird)
        #expect(base.periods.map(\.key) == ["3"]) // bad times dropped, overlapping period 4 dropped
        #expect(base.classes.map(\.name) == ["1.A"])
        let (snapshot, _) = try base.snapshot(school: Self.school, selection: .init(classID: "1"), today: Self.today)
        #expect(snapshot.timetable?.lessons.map(\.span) == [1])
        #expect(snapshot.subjects.first?.name == "Sevil")
        // eqz: answers decode.
        let list = Data(("eqz:" + Data(#"{"r":{"regular":{"timetables":[]},"asklogin":true}}"#.utf8).base64EncodedString()).utf8)
        #expect(try EduPageTimetableList(answer: list).availability(today: Self.today) == .signInRequired)
    }
}

extension EduPageTimetableList.Availability {
    var number: String? { if case .published(let entry) = self { return entry.number }; return nil }
}

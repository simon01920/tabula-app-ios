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

    /// The `pick`-th group of every division of a class, as a selection stores it.
    static func groups(_ base: EduPageBase, _ classID: String, pick: Int) -> [String: String] {
        Dictionary(uniqueKeysWithValues: base.divisionKeys(ofClass: classID).compactMap { entry in
            entry.division.groups.indices.contains(pick) ? (entry.key, entry.division.groups[pick].name) : nil
        })
    }

    /// Point 4: groups are stored per division; equal names in two divisions do not mix; a group that is gone is asked again.
    @Test func groupsArePerDivisionAndAGoneGroupAsksAgain() throws {
        func version(groupName: String) -> Data {
            Self.base([
                "periods": Self.periods,
                "classes": [["id": "7", "name": "2.B"]],
                "groups": [["id": "a1", "name": "Group 1", "classid": "7"], ["id": "a2", "name": "Group 2", "classid": "7"],
                           ["id": "b1", "name": groupName, "classid": "7"], ["id": "b2", "name": "Group 2", "classid": "7"]],
                "divisions": [["id": "A", "classid": "7", "groupids": ["a1", "a2"]], ["id": "B", "classid": "7", "groupids": ["b1", "b2"]]],
                "subjects": [["id": "m", "name": "Maths"], ["id": "e", "name": "English"]],
                "lessons": [["id": "L1", "subjectid": "m", "classids": ["7"], "groupids": ["a1"]], ["id": "L2", "subjectid": "e", "classids": ["7"], "groupids": ["b2"]]],
                "cards": [["id": "x", "lessonid": "L1", "period": "1", "days": "1"], ["id": "y", "lessonid": "L2", "period": "2", "days": "1"]],
            ])
        }
        let base = try EduPageBase(answer: version(groupName: "Group 1"))
        #expect(base.divisionKeys(ofClass: "7").map(\.key) == ["Group 1|Group 2#Maths", "Group 1|Group 2#English"])
        // Group 1 in the first division, Group 2 in the second: Maths (a1) and English (b2), not a2 or b1.
        let selection = EduPageBase.Selection(className: "2.B", groups: ["Group 1|Group 2#Maths": "Group 1", "Group 1|Group 2#English": "Group 2"])
        let lessons = try base.snapshot(school: Self.school, selection: selection, today: Self.today).0.timetable!.lessons
        #expect(lessons.map(\.subjectID).sorted() == ["English", "Maths"])
        let renamed = try EduPageBase(answer: version(groupName: "Group 3"))
        #expect(throws: EduPageError.groupsChanged) { try renamed.snapshot(school: Self.school, selection: selection, today: Self.today) }
        #expect(throws: EduPageError.groupsChanged) { try renamed.check(selection) }
    }

    /// Two divisions with the same group names, swapped in the next answer: the user keeps their own groups (the key names the
    /// division's subjects, not its place). Twins with the same subjects too cannot be told apart: they are taken by order (a swap
    /// would mix them, documented), never asked again for good; the same choice in both is safe from a swap.
    @Test func swappedDivisionsWithTheSameNamesKeepTheGroups() throws {
        func version(swapped: Bool, secondSubject: String = "e") -> Data {
            let divisions: [[String: Any]] = [["id": "A", "classid": "7", "groupids": ["a1", "a2"]], ["id": "B", "classid": "7", "groupids": ["b1", "b2"]]]
            return Self.base([
                "periods": Self.periods,
                "classes": [["id": "7", "name": "2.B"]],
                "groups": [["id": "a1", "name": "Group 1", "classid": "7"], ["id": "a2", "name": "Group 2", "classid": "7"],
                           ["id": "b1", "name": "Group 1", "classid": "7"], ["id": "b2", "name": "Group 2", "classid": "7"]],
                "divisions": swapped ? divisions.reversed() : divisions,
                "subjects": [["id": "m", "name": "Maths"], ["id": "e", "name": "English"]],
                "lessons": [["id": "L1", "subjectid": "m", "classids": ["7"], "groupids": ["a1"]],
                            ["id": "L2", "subjectid": secondSubject, "classids": ["7"], "groupids": ["b2"]]],
                "cards": [["id": "x", "lessonid": "L1", "period": "1", "days": "1"], ["id": "y", "lessonid": "L2", "period": "2", "days": "1"]],
            ])
        }
        let first = try EduPageBase(answer: version(swapped: false))
        let keys = first.divisionKeys(ofClass: "7").map(\.key)
        // Group 1 in the Maths division (a1), Group 2 in the English one (b2).
        let selection = EduPageBase.Selection(className: "2.B", groups: [keys[0]: "Group 1", keys[1]: "Group 2"])
        for swapped in [false, true] {
            let lessons = try EduPageBase(answer: version(swapped: swapped)).snapshot(school: Self.school, selection: selection, today: Self.today).0
            #expect(lessons.timetable!.lessons.map(\.subjectID).sorted() == ["English", "Maths"], "swapped \(swapped)")
        }
        let twins = try EduPageBase(answer: version(swapped: false, secondSubject: "m"))
        let twinKeys = twins.divisionKeys(ofClass: "7").map(\.key)
        #expect(Set(twinKeys).count == 2)
        let differs = EduPageBase.Selection(className: "2.B", groups: [twinKeys[0]: "Group 1", twinKeys[1]: "Group 2"])
        // Never asked again for good: twins are taken by order ("#2"), a choice that differs between them included.
        #expect(try twins.snapshot(school: Self.school, selection: differs, today: Self.today).0.timetable?.lessons.count == 2)
        let same = EduPageBase.Selection(className: "2.B", groups: [twinKeys[0]: "Group 1", twinKeys[1]: "Group 1"])
        let swappedTwins = try EduPageBase(answer: version(swapped: true, secondSubject: "m"))
        #expect(try twins.snapshot(school: Self.school, selection: same, today: Self.today).0
            == swappedTwins.snapshot(school: Self.school, selection: same, today: Self.today).0)
    }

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
        let first = Self.groups(base, "c1", pick: 0), second = Self.groups(base, "c1", pick: 1)
        let (a, leftOut) = try base.snapshot(school: Self.school, selection: .init(className: "1.A", groups: first), today: Self.today)
        let (b, _) = try base.snapshot(school: Self.school, selection: .init(className: "1.A", groups: second), today: Self.today)
        let (none, _) = try base.snapshot(school: Self.school, selection: .init(className: "1.A"), today: Self.today)
        #expect(leftOut == EduPageBase.LeftOut())
        #expect(a.timetable?.lessons.count == 31 && none.timetable?.lessons.count == 18)
        #expect(a.timetable?.lessons != b.timetable?.lessons) // groups of the same division
        #expect(a.timetable?.weekCycle == nil && a.timetable?.days == Weekday.workweek)
        #expect(a.timetable?.lessons.contains { $0.span == 3 } == true && a.timetable?.lessons.contains { $0.span == 2 } == true)
        #expect(a.scope == "school-a|class:1.A" && a.source == "edupage" && a.name == "1.A")
        // Keys come from content (subject name, groups, day, period, weeks), never from EduPage's numbers.
        #expect(a.timetable!.lessons.allSatisfy { $0.externalID.hasPrefix($0.subjectID + "|") })
        #expect(Set(a.timetable!.lessons.map(\.externalID)).count == a.timetable!.lessons.count)
        #expect(a.subjects.map(\.externalID) == a.subjects.map(\.name))
        // A lesson for both classes is in both.
        let (other, _) = try base.snapshot(school: Self.school, selection: .init(className: "1.B", groups: Self.groups(base, "c2", pick: 0)),
                                           today: Self.today)
        let shared = Set(a.timetable!.lessons.map(\.externalID)).intersection(other.timetable!.lessons.map(\.externalID))
        #expect(!shared.isEmpty)
        #expect(throws: EduPageError.classNotFound) { try base.snapshot(school: Self.school, selection: .init(className: "zz"), today: Self.today) }
        #expect(a.subjects.allSatisfy { $0.name.hasPrefix("Subject ") })
    }

    @Test func universityStudyGroup() throws {
        let base = try EduPageBase(answer: Self.fixture("university-tt"))
        let group = try #require(base.classes.first)
        #expect(base.weeks.count == 5) // five named weeks, every card in all of them: no cycle
        let division = try #require(base.divisions(ofClass: group.id).first)
        let (snapshot, leftOut) = try base.snapshot(school: Self.school, selection: .init(className: group.name, groups: Self.groups(base, group.id, pick: 0)),
                                                   today: Self.today)
        #expect(snapshot.timetable?.weekCycle == nil && leftOut.unsupportedWeeks == 0)
        #expect(snapshot.timetable?.lessons.count == 11)
        #expect(snapshot.timetable?.periods.first?.label == "8:25")
        #expect(!base.needsWeekCycle(.init(className: group.name), today: Self.today))
    }

    /// Fixture → snapshot → plan → database: the timetable shows the base week and the dated changes.
    @Test func endToEndIntoTheDatabase() throws {
        let base = try EduPageBase(answer: Self.fixture("school-a-tt"))
        let dated = try EduPageDated(answer: Self.fixture("school-a-cur"))
        let selection = EduPageBase.Selection(className: "1.A", groups: Self.groups(base, "c1", pick: 0))
        #expect(base.detectWeek([dated], selection: selection, today: Self.today) == .notNeeded)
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
        let names = base.groupNames(try base.resolve(selection))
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
        #expect(base.needsWeekCycle(.init(className: "2.B"), today: Self.today))
        let anchor = EduPageBase.WeekAnchor(date: Fixture.date("2027-01-13"), week: 2)
        let (snapshot, leftOut) = try base.snapshot(school: Self.school, selection: .init(className: "2.B", weekAnchor: anchor), today: Self.today)
        let lessons = try #require(snapshot.timetable?.lessons)
        #expect(leftOut.unplaced == 3)
        // Subject, groups, day, period, weeks: the same lessons get the same keys in every timetable version.
        #expect(lessons.map(\.externalID) == ["Maths||1|1|*", "Maths||2|1|1", "Maths||2|2|2", "Maths||3|3|*", "Physics||1|2|*",
                                              "Physics||3|2|*", "Physics||5|3|1"])
        #expect(lessons.map(\.cycleWeeks) == [nil, [1], [2], nil, nil, nil, [1]])
        #expect(lessons[1].weekday == .tuesday && lessons[1].room == "Lab" && lessons[1].teacher == "TT")
        #expect(lessons[4].span == 2 && lessons[4].weekday == .monday && lessons[5].weekday == .wednesday)
        #expect(snapshot.timetable?.weekCycle == SchoolWeekCycle(length: 2, labels: ["A", "B"], anchorDate: Fixture.date("2027-01-11"), anchorWeek: 2))
        // Seven weeks cannot be a cycle: lessons in only some weeks are left out, every-week ones stay.
        let long = try EduPageBase(answer: Self.smallBase(weeks: ["1", "2", "3", "4", "5", "6", "7"], cards: [
            ["id": "a", "lessonid": "L1", "period": "1", "days": "1", "weeks": "1000000"],
            ["id": "b", "lessonid": "L1", "period": "2", "days": "1", "weeks": "1111111"]]))
        let (longSnapshot, longLeft) = try long.snapshot(school: Self.school, selection: .init(className: "2.B"), today: Self.today)
        #expect(longLeft.unsupportedWeeks == 1 && longSnapshot.timetable?.lessons.map(\.externalID) == ["Maths||1|2|*"])
        #expect(longSnapshot.timetable?.weekCycle == nil)
    }

    @Test func termsFilterLessons() throws {
        let cards: [[String: Any]] = [["id": "a", "lessonid": "L1", "period": "1", "days": "1"], ["id": "b", "lessonid": "L2", "period": "2", "days": "1"]]
        let base = try EduPageBase(answer: Self.smallBase(weeks: ["A"], cards: cards, terms: 2))
        func ids(_ term: Int?, today: LocalDate = Self.today) throws -> [String] {
            try base.snapshot(school: Self.school, selection: .init(className: "2.B", term: term), today: today).0.timetable!.lessons.map(\.externalID)
        }
        #expect(try ids(0) == ["Maths||1|1|*"])
        #expect(try ids(1) == ["Physics||1|2|*"])
        // Without a pick the half-year follows the date.
        #expect(try ids(nil) == ["Maths||1|1|*"])
        #expect(try ids(nil, today: Fixture.date("2027-03-01")) == ["Physics||1|2|*"])
    }

    /// B1: EduPage numbers classes, groups, lessons and cards anew in a new timetable version. The same timetable with every
    /// number changed gives the same snapshot, so a refresh changes nothing and the user's notes stay on their lessons.
    @Test func renumberedVersionGivesTheSameSnapshot() throws {
        func version(_ p: String) -> Data {
            Self.base([
                "periods": Self.periods,
                "classes": [["id": p + "7", "name": "2.B"], ["id": p + "8", "name": "2.C"]],
                "groups": [["id": p + "g0", "name": "Whole", "classid": p + "7", "entireclass": true],
                           ["id": p + "g1", "name": "Group 1", "classid": p + "7"], ["id": p + "g2", "name": "Group 2", "classid": p + "7"]],
                "divisions": [["id": p + "d", "classid": p + "7", "groupids": [p + "g1", p + "g2"]]],
                "subjects": [["id": p + "m", "name": "Maths"], ["id": p + "p", "name": "Physics"]],
                "lessons": [["id": p + "L1", "subjectid": p + "m", "classids": [p + "7"], "groupids": [p + "g1"]],
                            ["id": p + "L2", "subjectid": p + "p", "classids": [p + "7", p + "8"]]],
                "cards": [["id": p + "a", "lessonid": p + "L1", "period": "1", "days": "1"], ["id": p + "b", "lessonid": p + "L2", "period": "2", "days": "1"],
                          ["id": p + "c", "lessonid": p + "L2", "period": "2", "days": "01"]],
            ])
        }
        let selection = EduPageBase.Selection(className: "2.B", groups: ["Group 1|Group 2": "Group 1"])
        let old = try EduPageBase(answer: version("*")).snapshot(school: Self.school, selection: selection, today: Self.today).0
        let new = try EduPageBase(answer: version("-9")).snapshot(school: Self.school, selection: selection, today: Self.today).0
        #expect(old == new && old.timetable?.lessons.count == 3)
        var clock = TestClock()
        let id = SchoolSyncPlanner.timetableID(source: old.source, scope: old.scope)
        var db = try SchoolSyncPlannerTests.sync(nil, old, into: SchoolSyncPlannerTests.empty, clock: &clock)
        db.lessons[0].notes = "bring compass"
        #expect(try SchoolSyncPlanner.plan(previous: old, current: new, database: db, timetableID: id).isEmpty)
    }

    /// H2: a large school (8000 cards) is read in reasonable time (divisions are found once per read, not per card).
    @Test func largeTimetableIsFast() throws {
        let groups: [[String: Any]] = (0..<40).map { ["id": "g\($0)", "name": "Group \($0 % 2)", "classid": "c\($0 / 2)"] }
        let base = Self.base([
            "periods": Self.periods,
            "classes": (0..<20).map { ["id": "c\($0)", "name": "Class \($0)"] },
            "groups": groups,
            "divisions": (0..<20).map { ["id": "d\($0)", "classid": "c\($0)", "groupids": ["g\($0 * 2)", "g\($0 * 2 + 1)"]] },
            "subjects": (0..<30).map { ["id": "s\($0)", "name": "Subject \($0)"] },
            "lessons": (0..<4000).map { ["id": "l\($0)", "subjectid": "s\($0 % 30)", "classids": ["c\($0 % 20)"], "groupids": ["g\($0 % 40)"]] },
            "cards": (0..<8000).map { ["id": "k\($0)", "lessonid": "l\($0 % 4000)", "period": String($0 % 3 + 1), "days": "1"] },
        ])
        let start = Date()
        let decoded = try EduPageBase(answer: base)
        let (snapshot, _) = try decoded.snapshot(school: Self.school, selection: .init(className: "Class 0", groups: ["Group 0|Group 1": "Group 0"]), today: Self.today)
        #expect(snapshot.timetable?.lessons.isEmpty == false)
        #expect(Date().timeIntervalSince(start) < 10)
    }

    /// A hostile answer: 20 000 cards of one lesson with 20 000 group IDs and a 20 000-position term mask, 20 000 weeks, 5 000
    /// divisions with the same names. Work is linear in the answer, not in cards × lesson size.
    @Test func hostileAnswerIsLinear() throws {
        let count = 20_000
        let base = Self.base([
            "periods": Self.periods,
            "weeks": (0..<count).map { ["id": "w\($0)", "name": "W\($0)"] },
            "terms": [["id": "0", "name": "T1"], ["id": "1", "name": "T2"]],
            "classes": [["id": "7", "name": "2.B"]],
            "groups": [["id": "a", "name": "A", "classid": "7"], ["id": "b", "name": "B", "classid": "7"]],
            "divisions": (0..<5_000).map { ["id": "d\($0)", "classid": "7", "groupids": ["a", "b"]] },
            "subjects": [["id": "m", "name": "Maths"]],
            "teachers": [["id": "t", "short": "TT"]],
            "lessons": [["id": "L", "subjectid": "m", "classids": ["7"], "groupids": (0..<count).map { "x\($0)" }, "teacherids": Array(repeating: "t", count: count),
                         "terms": String(repeating: "1", count: count)]],
            "cards": (0..<count).map { ["id": "k\($0)", "lessonid": "L", "period": "1", "days": "1", "weeks": "1"] },
        ])
        let start = Date()
        let decoded = try EduPageBase(answer: base)
        _ = try decoded.snapshot(school: Self.school, selection: .init(className: "2.B", term: 0), today: Self.today)
        #expect(Date().timeIntervalSince(start) < 10) // 0.7 s here; the quadratic version took 150 s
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
        let selection = EduPageBase.Selection(className: "2.B")
        // Monday 2027-01-11 has Physics (week B), the next Monday Maths (week A): consistent.
        let both = try Self.dated([Self.item("2027-01-11", "1", "p"), Self.item("2027-01-18", "1", "m")])
        #expect(base.detectWeek([both], selection: selection, today: Self.today) == .found(.init(date: Fixture.date("2027-01-11"), week: 2)))
        // The same subject both weeks contradicts the cycle; nothing dated says nothing.
        let contradiction = try Self.dated([Self.item("2027-01-11", "1", "p"), Self.item("2027-01-18", "1", "p")])
        #expect(base.detectWeek([contradiction], selection: selection, today: Self.today) == .unclear)
        #expect(base.detectWeek([try Self.dated([])], selection: selection, today: Self.today) == .unclear)
        let flat = try EduPageBase(answer: Self.smallBase(weeks: ["A"], cards: [["id": "a", "lessonid": "L1", "period": "1", "days": "1"]]))
        #expect(flat.detectWeek([both], selection: selection, today: Self.today) == .notNeeded)
    }

    /// 2026 has 53 ISO weeks: a school that goes by the printed week number has week A in W53 and again in W01. Counting on
    /// contradicts that, the week number explains it, so the cycle switches to odd/even calendar weeks.
    @Test func weekCycleAcrossTheISOWeek53() throws {
        let cards: [[String: Any]] = [["id": "a", "lessonid": "L1", "period": "1", "days": "1", "weeks": "10"],
                                      ["id": "b", "lessonid": "L2", "period": "1", "days": "1", "weeks": "01"]]
        let base = try EduPageBase(answer: Self.smallBase(weeks: ["A", "B"], cards: cards))
        // Connecting across the year boundary: the weeks fit the printed week number only, so the cycle goes by it.
        var selection = EduPageBase.Selection(className: "2.B")
        let dated = try Self.dated([Self.item("2026-12-21", "1", "p"), Self.item("2026-12-28", "1", "m"), Self.item("2027-01-04", "1", "m")])
        let found = base.detectWeek([dated], selection: selection, today: Self.today)
        #expect(found == .found(.init(date: Fixture.date("2026-12-21"), week: 2, isoWeekParityOffset: 0)))
        selection = base.refreshed(selection, dated: [dated], today: Self.today)
        let (snapshot, _) = try base.snapshot(school: Self.school, selection: selection, today: Self.today)
        #expect(snapshot.timetable?.weekCycle?.anchor == .isoWeekParity(policy: .strict, offset: 0))
        var clock = TestClock()
        let id = SchoolSyncPlanner.timetableID(source: snapshot.source, scope: snapshot.scope)
        let plan = try SchoolSyncPlanner.plan(previous: nil, current: snapshot, database: SchoolSyncPlannerTests.empty, timetableID: id)
        let db = try SchoolSyncPlannerTests.apply(plan, to: SchoolSyncPlannerTests.empty, clock: &clock)
        let resolver = try #require(ScheduleResolver(database: db, timetableID: id, context: Self.context))
        func subject(_ date: String) -> [String] { resolver.day(Fixture.date(date)).entries.map(\.subject.name) }
        #expect(subject("2026-12-21") == ["Physics"] && subject("2026-12-28") == ["Maths"] && subject("2027-01-04") == ["Maths"])
        #expect(subject("2027-01-11") == ["Physics"])
        // Weeks that fit neither: the selection is kept as it was.
        let none = try Self.dated([Self.item("2027-01-11", "1", "p"), Self.item("2027-01-18", "1", "p")])
        #expect(base.refreshed(selection, dated: [none], today: Self.today) == selection)
    }

    /// Point 6: a school counting weeks on (reference week) restarts its A/B after W53. The refresh finds the school one week
    /// off: the cycle stays, the lessons move from today on (`weekShift`), and no past week changes.
    @Test func aCorrectedWeekMovesOnlyTheFuture() throws {
        let cards: [[String: Any]] = [["id": "a", "lessonid": "L1", "period": "1", "days": "1", "weeks": "10"],
                                      ["id": "b", "lessonid": "L2", "period": "1", "days": "1", "weeks": "01"]]
        let base = try EduPageBase(answer: Self.smallBase(weeks: ["A", "B"], cards: cards))
        let connected = EduPageBase.Selection(className: "2.B", weekAnchor: .init(date: Fixture.date("2026-12-07"), week: 1))
        let first = try base.snapshot(school: Self.school, selection: connected, today: Fixture.date("2026-12-07")).0
        var clock = TestClock()
        let id = SchoolSyncPlanner.timetableID(source: first.source, scope: first.scope)
        var db = try SchoolSyncPlannerTests.sync(nil, first, into: SchoolSyncPlannerTests.empty, clock: &clock)
        func shown(_ db: TabulaDatabase, _ dates: [String]) throws -> [String] {
            let resolver = try #require(ScheduleResolver(database: db, timetableID: id, context: Self.context))
            return dates.map { "\($0) " + resolver.day(Fixture.date($0)).entries.map(\.subject.name).joined(separator: ",") }
        }
        let past = ["2026-12-07", "2026-12-14", "2026-12-21", "2026-12-28"]
        let before = try shown(db, past)
        #expect(before == ["2026-12-07 Maths", "2026-12-14 Physics", "2026-12-21 Maths", "2026-12-28 Physics"])
        // After New Year the school says 4 and 11 January are weeks B and A: counting on would make them A and B.
        let today = Fixture.date("2027-01-04")
        let dated = try Self.dated([Self.item("2027-01-04", "1", "p"), Self.item("2027-01-11", "1", "m")])
        let corrected = base.refreshed(connected, dated: [dated], today: today)
        #expect(corrected.weekAnchor == connected.weekAnchor && corrected.weekShift == 1)
        let second = try base.snapshot(school: Self.school, selection: corrected, today: today).0
        #expect(second.timetable?.weekCycle == first.timetable?.weekCycle?.withLabels(["B", "A"]))
        let plan = try SchoolSyncPlanner.plan(previous: first, current: second, database: db, timetableID: id, confirmed: true, today: today)
        db = try SchoolSyncPlannerTests.apply(plan, to: db, clock: &clock)
        #expect(try shown(db, past) == before)
        #expect(try shown(db, ["2027-01-04", "2027-01-11", "2027-01-18"]) == ["2027-01-04 Physics", "2027-01-11 Maths", "2027-01-18 Physics"])
    }

    /// The sign of `weekShift` over the real calendar, in a three-week cycle (with two weeks +1 and −1 are the same): counting on
    /// from 7 December 2026 (A) makes 4 January B, the school restarts with A in W01 after the 53-week 2026. The shift (2) puts
    /// A on 4 January, B on 11 and C on 18 January, labels follow, and the past stays.
    @Test func weekShiftSignInAThreeWeekCycleAcrossNewYear() throws {
        let cards: [[String: Any]] = [["id": "a", "lessonid": "L1", "period": "1", "days": "1", "weeks": "100"],
                                      ["id": "b", "lessonid": "L2", "period": "1", "days": "1", "weeks": "010"]]
        let base = try EduPageBase(answer: Self.smallBase(weeks: ["A", "B", "C"], cards: cards))
        let connected = EduPageBase.Selection(className: "2.B", weekAnchor: .init(date: Fixture.date("2026-12-07"), week: 1))
        let first = try base.snapshot(school: Self.school, selection: connected, today: Fixture.date("2026-12-07")).0
        var clock = TestClock()
        let id = SchoolSyncPlanner.timetableID(source: first.source, scope: first.scope)
        var db = try SchoolSyncPlannerTests.sync(nil, first, into: SchoolSyncPlannerTests.empty, clock: &clock)
        func shown(_ dates: [String]) throws -> [String] {
            let resolver = try #require(ScheduleResolver(database: db, timetableID: id, context: Self.context))
            return dates.map { "\($0) " + resolver.day(Fixture.date($0)).entries.map(\.subject.name).joined(separator: ",") }
        }
        let past = ["2026-12-07", "2026-12-14", "2026-12-21", "2026-12-28"]
        let before = try shown(past)
        #expect(before == ["2026-12-07 Maths", "2026-12-14 Physics", "2026-12-21 ", "2026-12-28 Maths"])
        let today = Fixture.date("2027-01-04")
        let dated = try Self.dated([Self.item("2027-01-04", "1", "m"), Self.item("2027-01-11", "1", "p")])
        let corrected = base.refreshed(connected, dated: [dated], today: today)
        #expect(corrected.weekShift == 2)
        let second = try base.snapshot(school: Self.school, selection: corrected, today: today).0
        #expect(second.timetable?.weekCycle?.labels == ["C", "A", "B"])
        let plan = try SchoolSyncPlanner.plan(previous: first, current: second, database: db, timetableID: id, confirmed: true, today: today)
        db = try SchoolSyncPlannerTests.apply(plan, to: db, clock: &clock)
        #expect(try shown(past) == before)
        #expect(try shown(["2027-01-04", "2027-01-11", "2027-01-18", "2027-01-25"])
            == ["2027-01-04 Maths", "2027-01-11 Physics", "2027-01-18 ", "2027-01-25 Maths"])
    }

    /// A stored selection with any number (a damaged file): shift and offset are taken modulo the cycle, nothing traps.
    @Test func storedShiftAndOffsetNeverTrap() throws {
        let cards: [[String: Any]] = [["id": "a", "lessonid": "L1", "period": "1", "days": "1", "weeks": "100"],
                                      ["id": "b", "lessonid": "L2", "period": "1", "days": "1", "weeks": "010"]]
        let base = try EduPageBase(answer: Self.smallBase(weeks: ["A", "B", "C"], cards: cards))
        func snapshot(shift: Int, offset: Int) throws -> SchoolSnapshot {
            var selection = EduPageBase.Selection(className: "2.B", weekAnchor: .init(date: Self.today, week: .min, isoWeekParityOffset: offset))
            selection.weekShift = shift
            return try base.snapshot(school: Self.school, selection: selection, today: Self.today).0
        }
        // Int.max and Int.min are both 1 modulo 3.
        let plain = try snapshot(shift: 1, offset: 1)
        #expect(try snapshot(shift: .max, offset: .max) == plain && snapshot(shift: .min, offset: .min) == plain)
        #expect(plain.timetable?.weekCycle?.isoWeekParityOffset == 1)
    }

    // MARK: Changes (hand-written)

    @Test func changesCancelledVersusNotPublishedAndEvents() throws {
        let cards: [[String: Any]] = [["id": "a", "lessonid": "L1", "period": "1", "days": "11000"],
                                      ["id": "b", "lessonid": "L2", "period": "2", "days": "11000"]]
        let base = try EduPageBase(answer: Self.smallBase(weeks: ["A"], cards: cards))
        let selection = EduPageBase.Selection(className: "2.B")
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
            "2027-01-11 cancel Physics||1|2|*   ",
            "2027-01-11 add - Physics TT ",
            "2027-01-12 modify Maths||2|1|*   ",
            "2027-01-12 modify Physics||2|2|* Maths  ",
            "2027-01-18 cancelDay -   Ski trip",
            "2027-01-19 cancel Physics||2|2|*   ",
        ])
        // The substitute's name is unknown: no teacher change is made up; the room change is kept.
        #expect(current.changes?.items[2].teacher == nil && current.changes?.items[2].room == "Lab")
        #expect(current.changes?.range == range)
        // Only the days with items count as read: Wednesday 13th (nothing for this class) keeps whatever it had.
        #expect(current.changes?.dates == Set(["2027-01-11", "2027-01-12", "2027-01-18", "2027-01-19"].map(Fixture.date)))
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
        let (snapshot, _) = try base.snapshot(school: Self.school, selection: .init(className: "2.B"), today: Self.today)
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
        let (snapshot, _) = try base.snapshot(school: Self.school, selection: .init(className: "1.A"), today: Self.today)
        #expect(snapshot.timetable?.lessons.map(\.span) == [1])
        #expect(snapshot.subjects.first?.name == "Sevil")
        // eqz: answers decode.
        let list = Data(("eqz:" + Data(#"{"r":{"regular":{"timetables":[]},"asklogin":true}}"#.utf8).base64EncodedString()).utf8)
        #expect(try EduPageTimetableList(answer: list).availability(today: Self.today) == .signInRequired)
    }
}

extension SchoolWeekCycle {
    func withLabels(_ labels: [String]?) -> SchoolWeekCycle { var copy = self; copy.labels = labels; return copy }
}

extension EduPageTimetableList.Availability {
    var number: String? { if case .published(let entry) = self { return entry.number }; return nil }
}

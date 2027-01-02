import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC_OPTIVUM §1–§4: the plan's address and requests, the class list in three layouts, a class page, groups, the
/// snapshot, class numbers that move between plan versions, and the planner round trip. Fixtures: an invented class 2A of an
/// invented "Liceum Przykładowe" (Tests/Fixtures/optivum); Monday 11 January 2027 is today.
@Suite("Optivum plan")
struct OptivumTests {
    static let today = Fixture.date("2027-01-11")
    static let school = try! OptivumSchool(address: "https://plan.example/plan/")
    static let context = CalendarContext(timeZone: Fixture.zone("Europe/Warsaw"), firstWeekday: .monday)
    static let pupil = OptivumTimetable.Selection(className: "2A", groups: ["j.angielski": "1/2", "informatyka": "1/2", "wf": "1/2", "religia": "r",
                                                                            "etyka": "", "j.niemiecki": "", "wf dz.": ""])
    /// Every divided subject answered with "none".
    static let noGroups = OptivumTimetable.Selection(className: "2A", groups: Dictionary(uniqueKeysWithValues: pupil.groups.keys.map { ($0, "") }))

    static func text(_ name: String) throws -> String { try RepositoryFile.text("Packages/TimetableCore/Tests/Fixtures/optivum/\(name)") }
    static func data(_ name: String) throws -> Data { Data(try text(name).utf8) }
    static func page(_ text: String? = nil) throws -> OptivumClassPage { try OptivumClassPage(answer: Data((try text ?? Self.text("o3.html")).utf8)) }
    static func timetable(_ text: String? = nil) throws -> OptivumTimetable { try OptivumTimetable(page: page(text)) }

    // MARK: Address and requests

    @Test func addressFolderAndOwns() throws {
        let cases = [
            ("https://plan.example/plan/", "plan.example/plan/"), ("plan.example/plan", "plan.example/plan/"),
            ("https://Plan.Example/plan/index.html", "plan.example/plan/"), ("https://plan.example/plan/lista.html", "plan.example/plan/"),
            ("https://plan.example/plan/plany/o6.html", "plan.example/plan/"), ("https://plan.example:8443/", "plan.example:8443/"),
            ("https://plan.example:443/eplan/INDEX.HTM", "plan.example/eplan/"), ("  plan.example  ", "plan.example/"),
            ("https://plan.example/plan/plany/o6.html/", "plan.example/plan/"), ("https://plan.example", "plan.example/"),
            // A folder called `plany` is the school's own unless a class, teacher or room page sits in it.
            ("https://plan.example/plany/", "plan.example/plany/"), ("https://plan.example/plany/index.html", "plan.example/plany/"),
            ("https://plan.example/plany/plany/o1.html", "plan.example/plany/"), ("https://plan.example/plany/plany/", "plan.example/plany/plany/"),
        ]
        for (input, key) in cases {
            let school = try OptivumSchool(address: input)
            let stored = try Fixture.roundTrip(school)
            #expect(school.key == key && stored == school, "\(input)")
        }
        #expect(throws: OptivumError.notSecure) { try OptivumSchool(address: "http://plan.example/plan/") }
        for bad in ["", "plan", "ftp://plan.example/", "https://u:p@plan.example/", "https://localhost/", "https://192.168.0.2/plan/",
                    "https://10.1.1.1/", "https://[::1]/", "https://plan.local/", "https://plan.example/../x/", "https://plan.example/a%2fb/",
                    "https://plan.example/a b/", "https://pląn.example/", "javascript:alert(1)", "https://plan.example:0/",
                    "https://xn--pln-5na.example/", "https://plan.example:99999999999999999999/", "https://home.arpa/", "https://plan.localdomain/"] {
            #expect(throws: OptivumError.self, "\(bad)") { try OptivumSchool(address: bad) }
        }
        for good in ["https://plan.example/plan/lista.html", "https://PLAN.example/plan/plany/o1.html", "https://plan.example:443/plan/x?y"] {
            #expect(Self.school.owns(URL(string: good)!), "\(good)")
        }
        for bad in ["http://plan.example/plan/lista.html", "https://plan.example/other/", "https://plan.example.evil.example/plan/",
                    "https://plan.example:8443/plan/", "https://u@plan.example/plan/", "https://plan.example/plan/#x",
                    "https://plan.example/plan/../admin", "https://plan.example/plan/%2e%2e/admin", "https://plan.example/plan/a%2Fb",
                    "https://plan.example/plan/a%5Cb", "https://plan.example/plan/./x", "https://plan.example/"] {
            #expect(!Self.school.owns(URL(string: bad)!), "\(bad)")
        }
        // A stored plan address is checked again when read.
        #expect(try Fixture.roundTrip(Self.school) == Self.school)
        for stored in [#"{"host":"localhost","path":"/"}"#, #"{"host":"plan.example","path":"/../"}"#, #"{"host":"plan.example","port":70000,"path":"/"}"#,
                       #"{"host":"Plan.example","path":"/"}"#, #"{"host":"xn--pln-5na.example","path":"/"}"#, #"{"host":"plan.example","path":"/plan"}"#, #"{"host":"plan.example","path":"/plan/index.html"}"#] {
            #expect(throws: DecodingError.self, "\(stored)") { try JSONDecoder().decode(OptivumSchool.self, from: Data(stored.utf8)) }
        }
    }

    @Test func requestsAreGETsInsideThePlanFolder() throws {
        #expect(OptivumRequest.index(Self.school).url.absoluteString == "https://plan.example/plan/index.html")
        #expect(OptivumRequest.list(Self.school).url.absoluteString == "https://plan.example/plan/lista.html")
        let page = try OptivumRequest.classPage(Self.school, .init(name: "2A", number: 3))
        #expect(page.url.absoluteString == "https://plan.example/plan/plany/o3.html" && "\(page)" == "GET plan.example/plan/plany/o3.html")
        #expect(page.headers == ["Accept": "text/html"])
        for request in [OptivumRequest.index(Self.school), .list(Self.school), page] { #expect(Self.school.owns(request.url)) }
        for number in [0, -1, 100_000, Int.max] {
            #expect(throws: OptivumError.classNotFound, "\(number)") { try OptivumRequest.classPage(Self.school, .init(name: "2A", number: number)) }
        }
        // A stored entry is range-checked when read.
        #expect(try Fixture.roundTrip(OptivumClassList.Entry(name: "2A", number: 3)).number == 3)
        for stored in [#"{"name":"2A","number":0}"#, #"{"name":"","number":3}"#, #"{"name":"2A","number":123456}"#] {
            #expect(throws: DecodingError.self, "\(stored)") { try JSONDecoder().decode(OptivumClassList.Entry.self, from: Data(stored.utf8)) }
        }
    }

    @Test func statusAndRedirects() throws {
        let list = OptivumRequest.list(Self.school)
        #expect(list.outcome(status: 200, location: nil) == .answer)
        #expect(list.outcome(status: 301, location: "/plan/lista.html?v=2") == .redirect(URL(string: "https://plan.example/plan/lista.html?v=2")!))
        #expect(list.outcome(status: 302, location: "plany/o1.html") == .redirect(URL(string: "https://plan.example/plan/plany/o1.html")!))
        #expect(list.outcome(status: 302, location: "/") == .failure(.moved))
        #expect(list.outcome(status: 302, location: "https://other.example/plan/lista.html") == .failure(.moved))
        #expect(list.outcome(status: 302, location: "http://plan.example/plan/lista.html") == .failure(.moved))
        #expect(list.outcome(status: 302, location: "/plan/../admin/") == .failure(.moved))
        #expect(list.outcome(status: 302, location: nil) == .failure(.unreadable))
        #expect(list.outcome(status: 403, location: nil) == .failure(.refused))
        #expect(list.outcome(status: 404, location: nil) == .failure(.notPublished))
        #expect(list.outcome(status: 429, location: nil) == .failure(.unreachable))
        #expect(list.outcome(status: 503, location: nil) == .failure(.unreachable))
        #expect(list.outcome(status: 418, location: nil) == .failure(.unreadable))
        // The transport's limit, and the only way to a second request.
        #expect(list.maxBytes == OptivumHTML.maxBytes)
        #expect(list.following(URL(string: "https://plan.example/plan/plany/o1.html")!)?.url.lastPathComponent == "o1.html")
        #expect(list.following(URL(string: "https://plan.example/admin/")!) == nil)
        // A plan at the host root: only its own pages, not anywhere on the school's website.
        let root = OptivumRequest.list(try OptivumSchool(address: "plan.example"))
        for page in ["/lista.html?v=2", "/index.html", "/plany/o3.html", "plany/n2.html"] {
            #expect(root.following(URL(string: page, relativeTo: root.url)!.absoluteURL) != nil, "\(page)")
            guard case .redirect = root.outcome(status: 302, location: page) else { Issue.record("\(page)"); continue }
        }
        for page in ["/", "/admin/", "/login.php", "/plany/", "/plany/x1.html", "/plan/lista.html"] {
            #expect(root.outcome(status: 302, location: page) == .failure(.moved), "\(page)")
            #expect(root.following(URL(string: page, relativeTo: root.url)!.absoluteURL) == nil, "\(page)")
        }
    }

    // MARK: Class list

    @Test func classListInThreeLayouts() throws {
        let expected = [("1A", 1), ("1B", 2), ("2A", 3), ("2B", 4), ("3A/B 3TA/TB", 5)].map { OptivumClassList.Entry(name: $0.0, number: $0.1) }
        for name in ["lista.html", "lista-expandable.html", "lista-form.html"] {
            let list = try OptivumClassList(answer: Self.data(name))
            #expect(list.classes == expected, "\(name)")
            #expect(try list.entry(named: "2A").number == 3, "\(name)")
        }
        // A frameset start page names the list but lists no class; a school homepage is not Optivum.
        #expect(throws: OptivumError.notPublished) { try OptivumClassList(answer: Self.data("index.html")) }
        #expect(throws: OptivumError.notOptivum) { try OptivumClassList(answer: Self.data("not-optivum.html")) }
        #expect(throws: OptivumError.notOptivum) { try OptivumClassPage(answer: Self.data("not-optivum.html")) }
        #expect(throws: OptivumError.notOptivum) { try OptivumClassList(answer: Data("<html><body>Not Found</body></html>".utf8)) }
    }

    /// Only `plany/[ons][0-9]{1,5}.html` is a page: no link of a list can send a request anywhere else.
    @Test func pathSteeringIsRefused() throws {
        let hrefs = ["../plany/o1.html", "plany/../o1.html", "plany/..%2fo1.html", "plany%2Fo1.html", "plany/o1.html?x=1", "plany/o1.html#a",
                     "/plany/o1.html", "./plany/o1.html", "https://evil.example/plany/o1.html", "//evil.example/plany/o1.html",
                     "plany/o123456.html", "plany/o01.html", "plany/o0.html", "plany/o.html", "plany/x1.html", "plany/o1.htm", "PLANY/O1.HTML",
                     "plany/o1.html/..", "plany/o-1.html", "plany/o1a.html", "plany/o１.html", "javascript:go('plany/o1.html')", " plany/o1.html",
                     "plany\\o1.html", "plany/o1.html\u{0000}"]
        let items = hrefs.enumerated().map { "<li><a href=\"\($0.element)\">K\($0.offset)</a></li>" }.joined()
        let page = "<html><head><meta name=\"description\" content=\"Lista … Plan lekcji Optivum firmy VULCAN\"></head><body><ul>" + items
            + "<li><a href=\"plany/o7.html\">OK</a></li><li><a href=\"plany/n2.html\">Teacher</a></li><li><a href=\"plany/s3.html\">Room</a></li></ul></body></html>"
        #expect(try OptivumClassList(answer: Data(page.utf8)).classes == [.init(name: "OK", number: 7)])
        #expect(OptivumClassList.page("plany/n12.html")! == ("n", 12) && OptivumClassList.page("plany/s99999.html")! == ("s", 99_999))
        // A character reference is read like a browser would, and the path is built from the number alone.
        let entity = page.replacingOccurrences(of: "plany/o7.html", with: "plany&#47;o8.html")
        #expect(try OptivumClassList(answer: Data(entity.utf8)).classes == [.init(name: "OK", number: 8)])
    }

    // MARK: Class page

    @Test func classPageCellsAndDates() throws {
        let page = try Self.page()
        #expect(page.className == "2A" && page.days == [.monday, .tuesday, .wednesday, .thursday, .friday] && page.unreadable == 0)
        #expect(page.rows.map(\.label) == ["0", "1", "2", "3", "4", "5", "6", "7"])
        #expect(page.rows[0].start == Fixture.time("07:10") && page.rows[7].end == Fixture.time("14:25"))
        #expect(page.validFrom == Fixture.date("2027-01-11") && page.validityText == "11 stycznia 2027 r." && page.generated == Fixture.date("2027-01-08"))
        func cell(_ day: Weekday, _ row: Int) -> OptivumClassPage.Cell? { page.cells.first { $0.weekday == day && $0.row == row } }
        typealias L = OptivumClassPage.Lesson
        #expect(cell(.monday, 1)?.lessons == [L(subject: "matematyka", teacher: "Qa", room: "101")])
        #expect(cell(.monday, 0) == nil)
        // Two groups in one cell, with the groups written after the subject inside its span.
        #expect(cell(.wednesday, 2)?.lessons == [L(subject: "j.angielski", group: "1/2", teacher: "Zu", room: "201"),
                                                 L(subject: "j.niemiecki", group: "2/2", teacher: "Wq", room: "202")])
        // A group across classes without a teacher or room; a group mark outside the span with a "#" code; a plain-text cell.
        #expect(cell(.thursday, 2)?.lessons == [L(subject: "wf dz.", group: "#w07", code: "#w07")])
        #expect(cell(.wednesday, 5)?.lessons == [L(subject: "etyka", group: "2/4", code: "#e01", room: "B12")])
        #expect(cell(.tuesday, 7)?.lessons == [L(subject: "religia", group: "r", code: "#religia-2", room: "11")])
        #expect(cell(.wednesday, 4)?.lessons == [L(subject: "koło matematyczne")])
        // Teacher and room as <span>; a character reference; a cell without "</td>" ends at the next one.
        #expect(cell(.thursday, 5)?.lessons == [L(subject: "edukacja dla bezpieczeństwa", teacher: "Jk", room: "111")])
        #expect(cell(.tuesday, 3)?.lessons.map(\.subject) == ["chemia"] && cell(.wednesday, 3)?.lessons.map(\.subject) == ["geografia"])
        // A merged cell over two periods; the row below has one cell less and the days stay right.
        #expect(cell(.friday, 1)?.span == 2 && cell(.friday, 2) == nil && cell(.thursday, 2) != nil)
        #expect(OptivumClassPage.splitGroup("tech.sieci-2/2") == ("tech.sieci", "2/2"))
        #expect(OptivumClassPage.splitGroup("e-learning") == ("e-learning", nil) && OptivumClassPage.splitGroup("-1/2") == ("-1/2", nil))
        for (text, date) in [("1.02.2027 r.", "2027-02-01"), ("5.01.2004", "2004-01-05"), ("21 grudnia 2026 r.", "2026-12-21"),
                             ("1 września 2026 zaktualizowany", "2026-09-01"), ("3 PAŹDZIERNIKA 2026", "2026-10-03")] {
            #expect(OptivumClassPage.date(text) == Fixture.date(date), "\(text)")
        }
        for text in ["", "31.02.2027", "wkrótce", "14.12.26", "14 grudzień 2026"] { #expect(OptivumClassPage.date(text) == nil, "\(text)") }
    }

    @Test func groupsAndWeeklyLessons() throws {
        let timetable = try Self.timetable()
        #expect(timetable.divisions.map(\.key) == ["etyka", "informatyka", "j.angielski", "j.niemiecki", "religia", "wf", "wf dz."])
        #expect(timetable.divisions.first { $0.key == "wf" }?.groups == ["1/2", "2/2"])
        #expect(timetable.divisions.first { $0.key == "wf dz." }?.groups == ["#w07"])
        let (snapshot, leftOut) = try timetable.snapshot(school: Self.school, selection: Self.pupil)
        #expect(snapshot.source == "optivum" && snapshot.scope == "plan.example/plan/|class:2A" && snapshot.name == "2A")
        let table = try #require(snapshot.timetable)
        #expect(table.periods.map(\.externalID) == ["0", "1", "2", "3", "4", "5", "6", "7"] && table.days.count == 5 && table.weekCycle == nil)
        let ids = Set(table.lessons.map(\.externalID))
        // Unmarked lessons always; a marked one only in the chosen group; subjects without a choice are out.
        #expect(ids.contains("matematyka||1|1") && ids.contains("j.angielski|1/2|3|2") && ids.contains("religia|r|2|7"))
        #expect(!ids.contains { $0.hasPrefix("j.niemiecki") || $0.hasPrefix("etyka") || $0.hasPrefix("wf dz.") || $0.hasPrefix("wf|2/2") })
        #expect(table.lessons.filter { $0.subjectID == "j.angielski" }.count == 2 && table.lessons.count == 22)
        let physics = try #require(table.lessons.first { $0.externalID == "fizyka||5|1" })
        #expect(physics.periodID == "1" && physics.span == 2 && physics.teacher == "Qa" && physics.room == "104" && physics.groups == nil)
        #expect(table.lessons.first { $0.subjectID == "religia" }?.groups == "r")
        #expect(table.lessons.allSatisfy { $0.periodID != nil && $0.start == nil && $0.validity == nil })
        // Two whole-class lessons in one period (possibly alternating weeks): both kept, counted for the preview.
        #expect(leftOut.sharedPeriod == 2 && leftOut.unplaced == 0 && ids.contains("plastyka||5|3") && ids.contains("muzyka||5|3"))
        #expect(snapshot.subjects.map(\.externalID) == snapshot.subjects.map(\.name) && snapshot.subjects.count == Set(table.lessons.map(\.subjectID)).count)
        // Nothing chosen: only whole-class lessons. A group or subject that is gone: ask again. Another class's page: look it up again.
        #expect(try timetable.snapshot(school: Self.school, selection: Self.noGroups).0.timetable?.lessons.allSatisfy { $0.groups == nil } == true)
        for groups in [["j.angielski": "3/2"], ["łacina": "1/2"], ["matematyka": "1/2"]] {
            #expect(throws: OptivumError.groupsChanged, "\(groups)") {
                try timetable.snapshot(school: Self.school, selection: .init(className: "2A", groups: Self.noGroups.groups.merging(groups) { $1 }))
            }
        }
        // A divided subject without an answer is a question, even when nothing is chosen at all.
        var unasked = Self.pupil
        unasked.groups["etyka"] = nil
        for selection in [unasked, .init(className: "2A")] {
            #expect(throws: OptivumError.groupsChanged) { try timetable.snapshot(school: Self.school, selection: selection) }
        }
        #expect(throws: OptivumError.classNotFound) { try timetable.snapshot(school: Self.school, selection: .init(className: "2B")) }
        // A stored selection is range-checked when read.
        #expect(try Fixture.roundTrip(Self.pupil) == Self.pupil)
        #expect(throws: DecodingError.self) { try JSONDecoder().decode(OptivumTimetable.Selection.self, from: Data(#"{"className":""}"#.utf8)) }
    }

    @Test func rowsWithoutBellTimesKeepTheirOwnTimes() throws {
        // Period 3 has no number and overlaps period 2: its lessons keep their times; a row without times is left out, counted.
        let text = try Self.text("o3.html").replacingOccurrences(of: "<td class=\"nr\">3</td>\n<td class=\"g\"> 9:50-10:35</td>",
                                                                  with: "<td class=\"nr\"></td>\n<td class=\"g\"> 9:30-10:35</td>")
            .replacingOccurrences(of: "<td class=\"g\">11:40-12:25</td>", with: "<td class=\"g\">wkrótce</td>")
        let (snapshot, leftOut) = try Self.timetable(text).snapshot(school: Self.school, selection: Self.pupil)
        let table = try #require(snapshot.timetable)
        #expect(table.periods.map(\.externalID) == ["0", "1", "2", "4", "6", "7"])
        let geography = try #require(table.lessons.first { $0.subjectID == "geografia" })
        #expect(geography.periodID == nil && geography.start == Fixture.time("09:30") && geography.end == Fixture.time("10:35"))
        #expect(leftOut.unplaced == 3 && !table.lessons.contains { $0.subjectID == "historia" })
    }

    // MARK: Class numbers move

    /// A new plan version puts a new class before 2A: 2A moves from o3 to o4. The class is found by name, its page gives the
    /// same IDs, and the note the student wrote stays. A name that is gone or listed twice asks, and nothing is written.
    @Test func movedClassNumbersKeepIDsAndNotes() throws {
        let before = try OptivumClassList(answer: Self.data("lista.html")).entry(named: "2A")
        let after = try OptivumClassList(answer: Self.data("lista-moved.html")).entry(named: "2A")
        #expect(before.number == 3 && after.number == 4)
        #expect(try OptivumRequest.classPage(Self.school, after).url.lastPathComponent == "o4.html")
        let first = try Self.timetable().snapshot(school: Self.school, selection: Self.pupil).0
        let id = SchoolSyncPlanner.timetableID(source: first.source, scope: first.scope)
        var clock = TestClock()
        var db = try SchoolSyncPlannerTests.apply(try SchoolSyncPlanner.plan(previous: nil, current: first, database: SchoolSyncPlannerTests.empty,
                                                                          timetableID: id, today: Self.today), to: SchoolSyncPlannerTests.empty, clock: &clock)
        let mathID: Lesson.ID = SchoolSyncPlanner.id("lesson", "matematyka||1|1", source: first.source, scope: first.scope)
        let noted = try #require(db.lessons.firstIndex { $0.id == mathID })
        db.lessons[noted].notes = "zeszyt w kratkę"
        // The same page, now served as o4.
        let second = try Self.timetable().snapshot(school: Self.school, selection: Self.pupil).0
        #expect(second == first)
        let stored = first.keepingUnread(from: nil)
        #expect(try SchoolSyncPlanner.plan(previous: stored, current: second, database: db, timetableID: id, today: Self.today.adding(days: 7)).isEmpty)
        #expect(db.lessons.first { $0.id == mathID }?.notes == "zeszyt w kratkę")
        // 2A gone from the list, or two classes called 2A: a question for the user, never another class.
        let list = try Self.text("lista.html")
        let gone = list.replacingOccurrences(of: "<li><a href=\"plany/o3.html\" target=\"plan\">2A</a></li>", with: "")
        let twice = list.replacingOccurrences(of: ">2B<", with: ">2A<")
        for text in [gone, twice] {
            #expect(throws: OptivumError.classNotFound) { try OptivumClassList(answer: Data(text.utf8)).entry(named: "2A") }
        }
        #expect(throws: OptivumError.classNotFound) { try OptivumClassList(answer: Self.data("lista.html")).entry(named: "2a") }
        // Names compare with whitespace collapsed, on the list and on the page.
        #expect(try OptivumClassList(answer: Self.data("lista.html")).entry(named: " 3A/B  3TA/TB ").number == 5)
        #expect(try Self.timetable().snapshot(school: Self.school, selection: .init(className: " 2A ", groups: Self.pupil.groups)).0.scope
                    == "plan.example/plan/|class:2A")
        // The same entry twice (a list and a form on one page) is one class.
        let doubled = list.replacingOccurrences(of: "</ul>", with: "<li><a href=\"plany/o3.html\">2A</a></li></ul>")
        #expect(try OptivumClassList(answer: Data(doubled.utf8)).entry(named: "2A").number == 3)
    }

    /// A `#` code is a group the pupil chooses; it is not in the ID, so a new plan version with another code asks once and keeps
    /// the lesson (and its note).
    @Test func codeGroupsAreChosenButNotInIDs() throws {
        var pupil = Self.pupil
        pupil.groups["wf dz."] = "#w07"
        let first = try Self.timetable().snapshot(school: Self.school, selection: pupil).0
        let lesson = try #require(first.timetable?.lessons.first { $0.subjectID == "wf dz." })
        #expect(lesson.externalID == "wf dz.|#|4|2" && lesson.groups == "#w07")
        let next = try Self.timetable(Self.text("o3.html").replacingOccurrences(of: "#w07", with: "#w09"))
        #expect(throws: OptivumError.groupsChanged) { try next.snapshot(school: Self.school, selection: pupil) }
        pupil.groups["wf dz."] = "#w09"
        let second = try next.snapshot(school: Self.school, selection: pupil).0
        #expect(second.timetable?.lessons.map(\.externalID) == first.timetable?.lessons.map(\.externalID))
        #expect(second.timetable?.lessons.first { $0.subjectID == "wf dz." }?.groups == "#w09")
    }

    /// A subject that was whole-class and is split in a new plan version asks: its lessons are never silently dropped.
    @Test func aSubjectSplitLaterAsks() throws {
        let split = try Self.text("o3.html").replacingOccurrences(of: "<span class=\"p\">historia</span>", with: "<span class=\"p\">historia-1/2</span>")
        #expect(throws: OptivumError.groupsChanged) { try Self.timetable(split).snapshot(school: Self.school, selection: Self.pupil) }
        var answered = Self.pupil
        answered.groups["historia"] = "1/2"
        #expect(try Self.timetable(split).snapshot(school: Self.school, selection: answered).0.timetable?.lessons.contains { $0.externalID == "historia|1/2|1|5" } == true)
    }

    /// Same-slot twins are counted in page order: a new room does not swap their IDs. A two-period lesson that meets another
    /// in its second period is a shared period too.
    @Test func twinsKeepIDsAndSecondPeriodsAreShared() throws {
        let math = "<span class=\"p\">matematyka</span> <a href=\"n2.html\" class=\"n\">Qa</a> <a href=\"s1.html\" class=\"s\">"
        let twins = try Self.text("o3.html").replacingOccurrences(of: "<td class=\"l\">" + math + "101</a></td>\n<td class=\"l\"><span class=\"p\">fizyka</span>",
                                                                   with: "<td class=\"l\">" + math + "101</a><br>" + math + "204</a></td>\n<td class=\"l\"><span class=\"p\">fizyka</span>")
        func rooms(_ text: String) throws -> [String: String?] {
            let lessons = try Self.timetable(text).snapshot(school: Self.school, selection: Self.pupil).0.timetable?.lessons ?? []
            return Dictionary(uniqueKeysWithValues: lessons.filter { $0.externalID.hasPrefix("matematyka||1|1") }.map { ($0.externalID, $0.room) })
        }
        #expect(try rooms(twins) == ["matematyka||1|1": "101", "matematyka||1|1|1": "204"])
        #expect(try rooms(twins.replacingOccurrences(of: "101</a><br>", with: "305</a><br>")) == ["matematyka||1|1": "305", "matematyka||1|1|1": "204"])
        var page = try Self.page()
        page.cells.append(.init(weekday: .friday, row: 2, span: 1, lessons: [.init(subject: "muzyka")]))
        #expect(try OptivumTimetable(page: page).snapshot(school: Self.school, selection: Self.pupil).1.sharedPeriod == 4)
    }

    // MARK: Planner

    @Test func plannerRoundTripAcrossSummerTime() throws {
        let first = try Self.timetable().snapshot(school: Self.school, selection: Self.pupil).0
        let id = SchoolSyncPlanner.timetableID(source: first.source, scope: first.scope)
        var clock = TestClock()
        let connect = try SchoolSyncPlanner.plan(previous: nil, current: first, database: SchoolSyncPlannerTests.empty, timetableID: id, today: Self.today)
        var db = try SchoolSyncPlannerTests.apply(connect, to: SchoolSyncPlannerTests.empty, clock: &clock)
        #expect(db.validate().filter { $0.severity == .error }.isEmpty)
        var resolver = try #require(ScheduleResolver(database: db, timetableID: id, context: Self.context))
        func names(_ date: String) -> [String] { resolver.day(Fixture.date(date)).entries.map { "\($0.startTime) \($0.subject.name)" } }
        #expect(names("2027-01-11") == ["08:00 matematyka", "08:55 matematyka", "09:50 j.polski", "10:45 j.angielski", "11:40 historia", "12:45 wf"])
        #expect(names("2027-01-15").sorted() == ["08:00 fizyka", "09:50 muzyka", "09:50 plastyka", "11:40 chemia"])
        #expect(resolver.day(Fixture.date("2027-01-15")).entries.first.map { ($0.startTime, $0.endTime) }! == (Fixture.time("08:00"), Fixture.time("09:40")))
        // Summer time starts on Sunday 28 March 2027 in Poland: 8:00 stays 8:00 local (7:00 UTC before, 6:00 UTC after).
        #expect(resolver.day(Fixture.date("2027-03-22")).entries.first?.start == Fixture.utc("2027-03-22", "07:00"))
        #expect(resolver.day(Fixture.date("2027-03-29")).entries.first?.start == Fixture.utc("2027-03-29", "06:00"))
        let mathID: Lesson.ID = SchoolSyncPlanner.id("lesson", "matematyka||1|1", source: first.source, scope: first.scope)
        let noted = try #require(db.lessons.firstIndex { $0.id == mathID })
        db.lessons[noted].notes = "zeszyt w kratkę"
        // A week later the school moves Monday's first lesson to room 204.
        let later = Self.today.adding(days: 7)
        let moved = try Self.text("o3.html").replacingOccurrences(
            of: "<td class=\"l\"><span class=\"p\">matematyka</span> <a href=\"n2.html\" class=\"n\">Qa</a> <a href=\"s1.html\" class=\"s\">101</a></td>\n<td class=\"l\"><span class=\"p\">fizyka</span>",
            with: "<td class=\"l\"><span class=\"p\">matematyka</span> <a href=\"n2.html\" class=\"n\">Qa</a> <a href=\"s1.html\" class=\"s\">204</a></td>\n<td class=\"l\"><span class=\"p\">fizyka</span>")
        let second = try Self.timetable(moved).snapshot(school: Self.school, selection: Self.pupil).0
        let previous = first.keepingUnread(from: nil)
        db = try SchoolSyncPlannerTests.apply(try SchoolSyncPlanner.plan(previous: previous, current: second, database: db, timetableID: id, today: later),
                                              to: db, clock: &clock)
        #expect(db.validate().filter { $0.severity == .error }.isEmpty)
        let math = try #require(db.lessons.first { $0.id == mathID })
        #expect(math.room == "204" && math.notes == "zeszyt w kratkę" && !math.isDeleted)
        resolver = try #require(ScheduleResolver(database: db, timetableID: id, context: Self.context))
        #expect(resolver.day(Fixture.date("2027-01-25")).entries.first?.room == "204")
        // The same answer again changes nothing.
        let stored = second.keepingUnread(from: previous)
        #expect(try SchoolSyncPlanner.plan(previous: stored, current: second, database: db, timetableID: id, today: later).isEmpty)
        // A page with only Monday left is refused until the user confirms; nothing is deleted.
        var thin = try Self.page(moved)
        thin.cells.removeAll { $0.weekday != .monday }
        // (Groups of the lost days are gone too: with the pupil's choice the core already asks again.)
        #expect(throws: OptivumError.groupsChanged) { try OptivumTimetable(page: thin).snapshot(school: Self.school, selection: Self.pupil) }
        let mondayGroups = OptivumTimetable.Selection(className: "2A", groups: ["j.angielski": "1/2", "wf": "1/2", "j.niemiecki": ""])
        let thinSnapshot = try OptivumTimetable(page: thin).snapshot(school: Self.school, selection: mondayGroups).0
        #expect(throws: SchoolSyncError.suspiciousAnswer) {
            try SchoolSyncPlanner.plan(previous: stored, current: thinSnapshot, database: db, timetableID: id, today: later)
        }
    }

    /// Every message the core can give has an English value and all 12 translations in the catalog (needs_review until a native
    /// speaker checks them).
    @Test func messagesAreInTheCatalog() throws {
        let catalog = try #require(try JSONSerialization.jsonObject(with: Data(RepositoryFile.text("Resources/Localizable.xcstrings").utf8)) as? [String: Any])
        let strings = try #require(catalog["strings"] as? [String: Any])
        let keys = OptivumError.allCases.map(\.l10nKey) + OptivumNotice.allCases.map(\.l10nKey)
        #expect(Set(keys).count == keys.count)
        for key in keys {
            let entry = strings[key] as? [String: Any]
            let languages = (entry?["localizations"] as? [String: Any])?.keys.sorted() ?? []
            #expect(languages == ["cs", "de", "en", "fr", "hu", "ja", "pl", "ro", "sk", "sr", "sr-Latn", "uk", "zh-Hans"], "\(key)")
        }
    }
}

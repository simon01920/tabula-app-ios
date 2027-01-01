// DEBUG (screenshot routes, seed runs, tests): a made-up EduPage school for the screenshot routes and seed runs (`-TabulaSeed`), with no network: every answer is
// built here in EduPage's shapes (SCHOOL_SYNC §3, §4). No real school, person or address (the repository is public).
#if DEBUG
import Foundation
import TimetableCore


/// Answers like a school on EduPage. `mode` picks the case a screen shows.
public struct EduPageFixtureWire: EduPageWire {
    public enum Mode: Sendable {
        case published
        /// The dated view says nothing: the week question.
        case noDatedWeeks
        case privateSchool
        case nothingPublished
        case notFound
        case offline
        case wrongPassword
        case captcha
        case secondFactor
        case twoAccounts
        /// The school has its own website (www.demo-school.example); EduPage's home page redirects there, the timetable is on
        /// demo-school.edupage.org as usual.
        case ownSite
        /// A website (www.demo-group.example) that links two EduPage schools which both redirect to it: the user chooses.
        case ownSiteTwo
        /// A website without any EduPage link.
        case ownSiteNone
    }

    /// The made-up websites of those modes. `unconfirmedSite` (any mode): its page links the school, whose EduPage home page
    /// does not redirect back, so the name is offered as not confirmed.
    public static let ownSite = "www.demo-school.example", groupSite = "www.demo-group.example", plainSite = "www.demo-none.example",
                      unconfirmedSite = "www.demo-site.example"

    public var mode: Mode
    public var delay: Duration

    public init(mode: Mode = .published, delay: Duration = .milliseconds(150)) {
        self.mode = mode
        self.delay = delay
    }
    public static let school = "demo-school"

    public func send(_ request: EduPageWireRequest, maxBytes: Int) async throws -> EduPageAnswer {
        if delay > .zero { try await Task.sleep(for: delay) }   // a visible spinner, as on a real connection
        if mode == .offline { throw URLError(.notConnectedToInternet) }
        let parts = URLComponents(url: request.url, resolvingAgainstBaseURL: false)
        let path = (parts?.percentEncodedPath ?? "") + (parts?.percentEncodedQuery.map { "?" + $0 } ?? "")
        let host = request.url.host?.lowercased() ?? ""
        guard host.hasSuffix(".edupage.org") else {
            // A school's own website: its home page, with or without links to EduPage.
            let links = switch mode {
            case .ownSiteTwo: #"<a href="https://demo-school.edupage.org/timetable/">A</a> <a href="//demo-college.edupage.org">B</a> <img src="https://cloud-1.edupage.org/x.png"> <a href="https://www.edupage.org">EduPage</a>"#
            case .ownSiteNone: #"<p>Welcome</p>"#
            default: #"<a href="https://demo-school.edupage.org/">EduPage</a>"#
            }
            return EduPageAnswer(status: 200, body: Data(("<html><body>" + links + "</body></html>").utf8))
        }
        let name = String(host.dropLast(".edupage.org".count))
        func ok(_ object: Any) -> EduPageAnswer {
            EduPageAnswer(status: 200, body: (try? JSONSerialization.data(withJSONObject: object)) ?? Data())
        }
        switch true {
        case path == "/" || path.isEmpty:
            // EduPage's home page: a school with its own website redirects there; nothing of ours depends on it.
            switch mode {
            case .ownSite where name == Self.school: return EduPageAnswer(status: 302, location: "https://" + Self.ownSite + "/")
            case .ownSiteTwo where name == Self.school || name == "demo-college": return EduPageAnswer(status: 302, location: "https://" + Self.groupSite + "/")
            default: return EduPageAnswer(status: 404)
            }
        case path == "/timetable/":
            if mode == .notFound { return EduPageAnswer(status: 404) }   // EduPage has wildcard DNS: an unknown name answers 404
            return EduPageAnswer(status: 200, cookies: ["PHPSESSID": EduPageSecret("fixture")], body: Data("<html></html>".utf8))
        case path.contains("getTTViewerData"):
            switch mode {
            case .privateSchool: return ok(["r": ["current": ["allow": false], "regular": ["timetables": []], "asklogin": true]])
            case .nothingPublished: return ok(["r": ["regular": ["timetables": []]]])
            default:
                return ok(["r": ["current": ["allow": true], "regular": ["default_num": "1", "timetables": [
                    ["tt_num": "1", "year": 2026, "text": "2026/2027", "datefrom": "2026-09-01", "hidden": false],
                ]]]])
            }
        case path.contains("regularttGetData"): return ok(Self.timetable)
        case path.contains("curentttGetData"): return ok(["r": ["ttitems": mode == .noDatedWeeks ? [] : Self.dated(request.body)]])
        case path == "/login/mauth":
            switch mode {
            case .wrongPassword: return ok(["users": []])
            case .captcha: return ok(["captcha": true])
            case .twoAccounts:
                return ok(["users": [Self.user("Student1", school: Self.school, first: "Alex"), Self.user("Student2", school: "demo-college", first: "Alex")]])
            default: return ok(["users": [Self.user("Student1", school: Self.school, first: "Alex", twoFactor: mode == .secondFactor)]])
            }
        case path.contains("akcia=getToken"): return ok(["token": "fixture"])
        case path.contains("akcia=login"): return ok(["status": "OK", "need2fa": mode == .secondFactor ? "1" : "0"])
        case path == "/login/twofactor":
            return EduPageAnswer(status: 200, body: Data(#"<script>var props = {"deviceNames":["iPhone"],"email":"a***@example.org"};</script>"#.utf8))
        case path.contains("checkIfConfirmed"): return ok(["status": "wait"])
        case path.contains("sendEmail"): return ok(["status": "OK"])
        case path.hasPrefix("/znamky/"):
            let page = #"znamkyStudentViewer({"predmety":{"s1":{"p_meno":"Mathematics"}},"vsetkyUdalosti":{"edupage":{"e1":{"p_typ_udalosti":"1","p_meno":"Test","p_vaha":"20"}}},"vsetkyZnamky":[{"znamkaid":"g1","data":"1","datum":"2026-12-02","predmetid":"s1","udalostid":"e1"}]})"#
            // The first half-year has the grade, the second none yet.
            return EduPageAnswer(status: 200, body: Data((path.hasSuffix("P1") ? page : #"znamkyStudentViewer({"vsetkyZnamky":[]})"#).utf8))
        case path.hasPrefix("/exam/"):
            let page = #"homeworklist({"homeworks":[{"homeworkid":"h1","typ":"hw","name":"Exercise 4","predmet_meno":"Mathematics","dateto":"2027-01-08"},{"homeworkid":"t1","typ":"test","name":"Chapter 3","predmet_meno":"Physics","dateto":"2027-01-12"}]})"#
            return EduPageAnswer(status: 200, body: Data(page.utf8))
        default:
            return EduPageAnswer(status: 404)
        }
    }

    static func user(_ id: String, school: String, first: String, twoFactor: Bool = false) -> [String: Any] {
        ["userid": id, "edupage": school, "esid": "fixture-" + id, "typ": "Student", "firstname": first, "lastname": "Example",
         "need2fa": twoFactor ? "1" : "0"]
    }

    static let subjects = ["Mathematics", "English", "Physics", "Biology", "History", "Physical Education", "Chemistry", "Geography", "Art"]

    /// Class "1.A" has two divisions (Group 1/2, English/German) and one lesson that alternates between week A and B.
    static var cards: [(id: String, lesson: String, subject: Int, groups: [String], day: Int, period: Int, weeks: String)] {
        var cards: [(String, String, Int, [String], Int, Int, String)] = []
        for day in 0..<5 {
            for period in 1...6 where !(day == 4 && period > 4) {
                let index = (day * 6 + period) % subjects.count
                if period == 5 && day < 2 {
                    cards.append(("k\(day)\(period)a", "L\(day)\(period)a", 1, ["g3"], day, period, ""))
                    cards.append(("k\(day)\(period)b", "L\(day)\(period)b", 1, ["g4"], day, period, ""))
                } else if period == 6 && day == 2 {
                    cards.append(("k\(day)\(period)a", "L\(day)\(period)a", 6, ["g1"], day, period, ""))
                    cards.append(("k\(day)\(period)b", "L\(day)\(period)b", 6, ["g2"], day, period, ""))
                } else if period == 6 && day == 3 {
                    cards.append(("k\(day)\(period)a", "L\(day)\(period)a", 2, [], day, period, "10"))
                    cards.append(("k\(day)\(period)b", "L\(day)\(period)b", 3, [], day, period, "01"))
                } else {
                    cards.append(("k\(day)\(period)", "L\(day)\(period)", index, [], day, period, ""))
                }
            }
        }
        return cards.map { (id: $0.0, lesson: $0.1, subject: $0.2, groups: $0.3, day: $0.4, period: $0.5, weeks: $0.6) }
    }

    static var timetable: [String: Any] {
        let times = [("08:00", "08:45"), ("08:55", "09:40"), ("09:55", "10:40"), ("10:50", "11:35"), ("11:45", "12:30"), ("12:40", "13:25")]
        let classes = ["1.A", "1.B", "2.A", "2.B", "3.A", "4.A"].enumerated().map { ["id": "c\($0.offset + 1)", "name": $0.element] }
        let tables: [[String: Any]] = [
            ["id": "periods", "data_rows": times.enumerated().map { ["period": "\($0.offset + 1)", "name": "\($0.offset + 1)", "starttime": $0.element.0,
                                                                     "endtime": $0.element.1] }],
            ["id": "days", "data_rows": ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday"].enumerated().map { ["id": "\($0.offset)", "name": $0.element] }],
            ["id": "weeks", "data_rows": [["id": "0", "name": "Week A", "short": "A"], ["id": "1", "name": "Week B", "short": "B"]]],
            ["id": "classes", "data_rows": classes],
            ["id": "subjects", "data_rows": subjects.enumerated().map { ["id": "s\($0.offset)", "name": $0.element] }],
            ["id": "teachers", "data_rows": ["AB", "CD", "EF", "GH"].enumerated().map { ["id": "t\($0.offset)", "short": $0.element] }],
            ["id": "classrooms", "data_rows": (1...6).map { ["id": "r\($0)", "name": "Room \($0)"] }],
            ["id": "groups", "data_rows": [["id": "g0", "name": "Whole class", "classid": "c1", "entireclass": true],
                                          ["id": "g1", "name": "Group 1", "classid": "c1"], ["id": "g2", "name": "Group 2", "classid": "c1"],
                                          ["id": "g3", "name": "English", "classid": "c1"], ["id": "g4", "name": "German", "classid": "c1"]]],
            ["id": "divisions", "data_rows": [["id": "d0", "classid": "c1", "groupids": ["g0"]], ["id": "d1", "classid": "c1", "groupids": ["g1", "g2"]],
                                             ["id": "d2", "classid": "c1", "groupids": ["g3", "g4"]]]],
            ["id": "lessons", "data_rows": cards.map { card in
                ["id": card.lesson, "subjectid": "s\(card.subject)", "classids": ["c1"], "groupids": card.groups.isEmpty ? ["g0"] : card.groups,
                 "teacherids": ["t\(card.subject % 4)"]] as [String: Any]
            }],
            ["id": "cards", "data_rows": cards.map { card in
                ["id": card.id, "lessonid": card.lesson, "period": "\(card.period)", "classroomids": ["r\(card.period)"], "weeks": card.weeks,
                 "days": String((0..<5).map { $0 == card.day ? "1" : "0" })] as [String: Any]
            }],
        ]
        return ["r": ["dbiAccessorRes": ["tables": tables]]]
    }

    /// The dated week the request asks for: every lesson of 1.A, week A in even weeks from 4 January 2027 back, and one room
    /// change on Tuesdays.
    static func dated(_ body: Data?) -> [[String: Any]] {
        guard let body, let root = try? JSONSerialization.jsonObject(with: body) as? [String: Any], let args = root["__args"] as? [Any],
              args.count > 1, let query = args[1] as? [String: Any], let from = (query["datefrom"] as? String).flatMap(LocalDate.init),
              let to = (query["dateto"] as? String).flatMap(LocalDate.init) else { return [] }
        let anchor = LocalDate("2027-01-04")!
        let groupNames = ["g1": "Group 1", "g2": "Group 2", "g3": "English", "g4": "German"]
        var items: [[String: Any]] = []
        var date = from
        while date <= to {
            let day = date.weekday.rawValue - 1
            let days = anchor.days(to: date)
            let weekIndex = ((days >= 0 ? days / 7 : (days - 6) / 7) % 2 + 2) % 2
            for card in cards where card.day == day && (card.weeks.isEmpty || Array(card.weeks)[weekIndex] == "1") {
                var item: [String: Any] = ["type": "card", "date": date.isoString, "uniperiod": "\(card.period)", "subjectid": "s\(card.subject)",
                                           "classids": ["c1"], "groupnames": card.groups.compactMap { groupNames[$0] },
                                           "classroomids": ["r\(card.period)"], "teacherids": ["t\(card.subject % 4)"]]
                if day == 1 && card.period == 2 { item["classroomids"] = ["r6"]; item["changed"] = true }
                items.append(item)
            }
            date = date.adding(days: 1)
        }
        return items
    }
}
#endif

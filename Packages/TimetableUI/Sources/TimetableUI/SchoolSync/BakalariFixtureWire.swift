// DEBUG (screenshot routes, seed runs, tests): a made-up Bakaláři finder and school with no network. Every answer is built here in
// Bakaláři's shapes (SCHOOL_SYNC_BAKALARI §1), with the invented names of the core fixtures (Tests/Fixtures/bakalari): no real
// school, town list, person or address (the repository is public).
#if DEBUG
import Foundation
import TimetableCore

/// Answers like the finder and one school's public timetable. `mode` picks the case a screen shows.
public struct BakalariFixtureWire: BakalariWire {
    public enum Mode: Sendable {
        case published
        /// This week and next week are not published: the week question.
        case noDatedWeeks
        /// The school answers with its sign-in page.
        case signIn
        /// No public class timetable (404).
        case notPublished
        /// The permanent week has no lesson (holidays).
        case empty
        case offline
    }

    public static let town = "Vzorov"
    public static let schoolName = "Gymnázium Vzorové, Vzorov, Ukázková 12"
    public static let address = "https://bakalari.gymnazium-vzorove.example/"
    public static let classes = [("ZA", "1.A"), ("ZB", "2.A"), ("ZC", "2.B"), ("ZD", "10.A")]

    public var mode: Mode
    public var today: LocalDate
    public var delay: Duration

    public init(mode: Mode = .published, today: LocalDate, delay: Duration = .milliseconds(150)) {
        self.mode = mode
        self.today = today
        self.delay = delay
    }

    public func send(_ request: BakalariRequest) async throws -> BakalariAnswer {
        if delay > .zero { try await Task.sleep(for: delay) }   // a visible spinner, as on a real connection
        if mode == .offline { throw URLError(.notConnectedToInternet) }
        let path = request.url.path
        if request.school == nil {
            if path.hasSuffix("/municipality") {
                return json([["name": "", "schoolCount": 2], ["name": Self.town, "schoolCount": 3], ["name": "Dolní Vzorovice", "schoolCount": 1],
                             ["name": "Ukázkov n. Vltavou", "schoolCount": 1], ["name": "Příkladná Lhota", "schoolCount": 2]])
            }
            return json(["name": Self.town, "schools": [
                ["id": "ZZVZOR0001", "name": Self.schoolName, "schoolUrl": Self.address],
                ["id": "ZZVZOR0002", "name": "Základní škola Vzorov, Příkladová 3", "schoolUrl": "https://zs-vzorov.example:4443/bakaweb/"],
                ["id": "ZZVZOR0003", "name": "Střední odborná škola Vzorov", "schoolUrl": "http://sos-vzorov.example/"],
            ]])
        }
        switch mode {
        case .signIn: return BakalariAnswer(status: 200, body: Data(#"<form><input type="password" name="pwd"></form>"#.utf8))
        case .notPublished: return BakalariAnswer(status: 404)
        default: break
        }
        let parts = path.split(separator: "/")
        guard parts.count >= 5, let kind = BakalariWeekKind(rawValue: String(parts[parts.count - 3])) else {
            return page(selected: nil, week: nil)   // the class list
        }
        let id = String(parts[parts.count - 1])
        guard Self.classes.contains(where: { $0.0 == id }) else { return BakalariAnswer(status: 404) }
        if kind != .permanent && mode == .noDatedWeeks { return BakalariAnswer(status: 404) }
        return page(selected: id, week: week(kind))
    }

    private func json(_ object: Any) -> BakalariAnswer {
        BakalariAnswer(status: 200, body: (try? JSONSerialization.data(withJSONObject: object)) ?? Data())
    }

    private func page(selected: String?, week: [String: Any]?) -> BakalariAnswer {
        let options = Self.classes.map { id, name in "<option value=\"\(id)\"\(id == selected ? " selected" : "")>\(name)</option>" }.joined()
        let radios = BakalariWeekKind.allCases.map { "<input type=\"radio\" name=\"options\" value=\"\($0.rawValue)\">" }.joined()
        let data = week.flatMap { try? JSONSerialization.data(withJSONObject: $0) }.map { String(decoding: $0, as: UTF8.self) }
        let html = "<html><body><select id=\"selectedClass\"><option></option>\(options)</select>\(radios)"
            + (data.map { "<script>const timetableData = \($0);</script>" } ?? "") + "</body></html>"
        return BakalariAnswer(status: 200, body: Data(html.utf8))
    }

    static let periods = [("1", "8:00", "8:45"), ("2", "8:55", "9:40"), ("3", "10:00", "10:45"), ("4", "10:55", "11:40"),
                          ("5", "11:50", "12:35"), ("6", "12:45", "13:30")]

    /// (subject, abbreviation, teacher, room, groups, cycle weeks) per period, Monday to Friday.
    typealias Lesson = (subject: String, short: String, teacher: String, room: String, groups: String, cycles: [String])
    static func lesson(_ subject: String, _ short: String, _ teacher: String, _ room: String, groups: String = "", cycles: [String] = []) -> Lesson {
        (subject, short, teacher, room, groups, cycles)
    }

    static let week: [[[Lesson]]] = [
        [[lesson("Matematika", "M", "Mgr. Jana Vzorová", "12")], [lesson("Český jazyk", "Čj", "Mgr. Petr Ukázka", "12")],
         [lesson("Anglický jazyk", "Aj", "Mgr. Eva Příkladná", "21", groups: "A1"), lesson("Anglický jazyk", "Aj", "Mgr. Karel Vzorek", "22", groups: "A2")],
         [lesson("Dějepis", "D", "Mgr. Petr Ukázka", "14")], [lesson("Tělesná výchova", "Tv", "Mgr. Karel Vzorek", "TV")], []],
        [[lesson("Fyzika", "F", "RNDr. Josef Ukázal", "Lab")], [lesson("Matematika", "M", "Mgr. Jana Vzorová", "12")],
         [lesson("Biologie", "Bi", "Mgr. Eva Příkladná", "Lab")], [lesson("Český jazyk", "Čj", "Mgr. Petr Ukázka", "12")],
         [lesson("Fyzika", "F", "RNDr. Josef Ukázal", "Lab", cycles: ["L"]), lesson("Chemie", "Ch", "RNDr. Josef Ukázal", "Lab", cycles: ["S"])], []],
        [[lesson("Anglický jazyk", "Aj", "Mgr. Eva Příkladná", "21", groups: "A1"), lesson("Anglický jazyk", "Aj", "Mgr. Karel Vzorek", "22", groups: "A2")],
         [lesson("Zeměpis", "Z", "Mgr. Karel Vzorek", "14")], [lesson("Matematika", "M", "Mgr. Jana Vzorová", "12")],
         [lesson("Informatika", "Inf", "Ing. Lucie Vzorná", "PC")], [], []],
        [[lesson("Český jazyk", "Čj", "Mgr. Petr Ukázka", "12")], [lesson("Chemie", "Ch", "RNDr. Josef Ukázal", "Lab")],
         [lesson("Dějepis", "D", "Mgr. Petr Ukázka", "14")], [lesson("Matematika", "M", "Mgr. Jana Vzorová", "12")],
         [lesson("Tělesná výchova", "Tv", "Mgr. Karel Vzorek", "TV")], [lesson("Tělesná výchova", "Tv", "Mgr. Karel Vzorek", "TV")]],
        [[lesson("Biologie", "Bi", "Mgr. Eva Příkladná", "Lab")], [lesson("Anglický jazyk", "Aj", "Mgr. Eva Příkladná", "21", groups: "A1"),
          lesson("Anglický jazyk", "Aj", "Mgr. Karel Vzorek", "22", groups: "A2")],
         [lesson("Matematika", "M", "Mgr. Jana Vzorová", "12")], [lesson("Zeměpis", "Z", "Mgr. Karel Vzorek", "14")], [], []],
    ]

    /// One week as `timetableData`: this week (cycle week "L") with a cancelled and a substituted lesson, next week ("S") plain.
    func week(_ kind: BakalariWeekKind) -> [String: Any] {
        let monday = today.adding(days: 1 - today.weekday.rawValue).adding(days: kind == .next ? 7 : 0)
        let cycle = kind == .next ? "S" : "L"
        let abbrevs = ["po", "út", "st", "čt", "pá"]
        let days: [[String: Any]] = (0..<5).map { index in
            let date = monday.adding(days: index)
            let slots: [[String: Any]] = Self.periods.indices.map { period in
                let lessons = mode == .empty ? [] : Self.week[index][period]
                let atoms: [[String: Any]] = lessons.compactMap { lesson in
                    if kind != .permanent, !lesson.cycles.isEmpty, !lesson.cycles.contains(cycle) { return nil }
                    var atom: [String: Any] = ["Type": "atom", "SubjectText": lesson.subject, "SubjectAbbrev": lesson.short,
                                               "TeacherFullname": lesson.teacher, "Room": lesson.room, "GroupsNames": lesson.groups,
                                               "CycleAbbreviations": kind == .permanent ? lesson.cycles : [],
                                               "Begin": Self.periods[period].1 + ":00", "End": Self.periods[period].2 + ":00",
                                               "HasChanged": false, "InfoChangeCode": 2]
                    if kind == .actual, index == 2, period == 2 { atom["Type"] = "removed"; atom["HasChanged"] = true; atom["InfoChangeCode"] = 0 }
                    if kind == .actual, index == 3, period == 0 { atom["TeacherFullname"] = "Mgr. Karel Vzorek"; atom["HasChanged"] = true; atom["InfoChangeCode"] = 1 }
                    return atom
                }
                return ["Atoms": atoms]
            }
            return ["DayAbbrev": abbrevs[index], "Date": kind == .permanent ? "" : "\(date.day).\(date.month).", "DayOff": false,
                    "DayOffName": "", "Hours": slots]
        }
        let hours = Self.periods.map { ["Caption": $0.0, "BeginTime": $0.1, "EndTime": $0.2] }
        return ["Hours": hours, "Days": days]
    }
}
#endif

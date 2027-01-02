// DEBUG (screenshot routes, seed runs, tests): an invented ПС-Розклад server with no network. Every answer is built here in the
// export's shapes (SCHOOL_SYNC_ROZKLAD §1), with the invented names of the core fixtures (Tests/Fixtures/rozklad: "Прикладний
// університет", host `dekanat.example`): no real university, group, person or address (the repository is public).
#if DEBUG
import Foundation
import TimetableCore

/// Answers like one university's public export. `mode` picks the case a screen shows.
public struct RozkladFixtureWire: RozkladWire {
    public enum Mode: Sendable {
        case published
        /// No public export at this address (404).
        case notPublished
        /// The server lists the group under another name now.
        case renamed
        /// "Nothing found" for the lessons (holidays).
        case empty
        case offline
    }

    public static let universityName = "Прикладний університет"
    public static let address = "dekanat.example"
    public static let groupID = "-1021"
    public static let groupName = "КН-21"
    public static let renamedName = "КН-21 (ПІ)"
    /// Departments and their groups: a few named ones and a long generated list, so the search has something to do.
    static let departments: [(String, [(String, String)])] = [
        ("Факультет прикладних наук", [("-1021", "КН-21"), ("-1022", "КН-22"), ("-1111", "ПМ-11"), ("-1112", "ПМ-12")]),
        ("Економічний факультет", (1...40).map { ("-3\(100 + $0)", "ЕК-\(10 + $0 / 10)\($0 % 10)") }),
        ("Заочна форма навчання", [("-2021", "КН-21з"), ("-2022", "КН-22з")]),
    ]

    public var mode: Mode
    public var delay: Duration

    public init(mode: Mode = .published, delay: Duration = .milliseconds(150)) {
        self.mode = mode
        self.delay = delay
    }

    public func send(_ request: RozkladRequest) async throws -> RozkladReply {
        if delay > .zero { try await Task.sleep(for: delay) }   // a visible spinner, as on a real connection
        if mode == .offline { throw URLError(.notConnectedToInternet) }
        if mode == .notPublished { return RozkladReply(status: 404) }
        guard let range = request.range, let id = request.groupID else {
            return json(["departments": Self.departments.map { name, groups in
                ["name": name, "objects": groups.map { ["name": $0.1, "ID": $0.0] }]
            }, "code": "0"])
        }
        if mode == .empty { return json(["error": ["error_message": "За даним запитом нічого не знайдено", "errorcode": "-4"], "code": "-4"]) }
        let name = Self.departments.flatMap(\.1).first { $0.0 == id }?.1 ?? Self.groupName
        return json(["roz_items": lessons(range, object: mode == .renamed ? Self.renamedName : name), "code": "0"])
    }

    private func json(_ content: [String: Any]) -> RozkladReply {
        RozkladReply(status: 200, body: (try? JSONSerialization.data(withJSONObject: ["psrozklad_export": content])) ?? Data())
    }

    static let pairs = [("1", "08:30-09:50"), ("2", "10:00-11:20"), ("3", "11:40-13:00"), ("4", "13:30-14:50")]

    /// (pair, subject, kind, teacher, room, subgroup) per weekday, Monday to Friday.
    static let week: [[(Int, String, String, String, String, String)]] = [
        [(0, "Вища математика", "Л", "Зразкова Олена Петрівна", "ауд. 101", ""), (1, "Програмування", "Лаб", "Прикладенко Іван Васильович", "лаб. 7", "підгр. 1"),
         (1, "Програмування", "Лаб", "Тестовий Віктор Миколайович", "лаб. 8", "підгр. 2"), (2, "Дискретна математика", "Пр", "Зразкова Олена Петрівна", "ауд. 101", "")],
        [(0, "Фізика", "Л", "Тестовий Віктор Миколайович", "ауд. 204", ""), (1, "Англійська мова", "ПрС", "Прикладенко Іван Васильович", "ауд. 12", "підгр. 1"),
         (1, "Англійська мова", "ПрС", "Зразкова Олена Петрівна", "ауд. 14", "підгр. 2")],
        [(0, "Вища математика", "Пр", "Зразкова Олена Петрівна", "ауд. 101", ""), (2, "Філософія", "Сем", "Тестовий Віктор Миколайович", "ауд. 305", "Збірна група КН-21, КН-22")],
        [(1, "Програмування", "Л", "Прикладенко Іван Васильович", "ауд. 110", ""), (2, "Фізика", "Лаб", "Тестовий Віктор Миколайович", "лаб. 3", "")],
        [(0, "Дискретна математика", "Л", "Зразкова Олена Петрівна", "ауд. 101", ""), (3, "Кураторська година", "", "Зразкова Олена Петрівна", "", "")],
    ]

    /// Every school day in `range`: the week above; on each Monday one lesson without a time that takes the pair's time of that
    /// day, on each Friday the curator hour without a time and without a timed pair (left out), the first Wednesday's
    /// philosophy cancelled.
    func lessons(_ range: LocalDateRange, object: String) -> [[String: String]] {
        var rows: [[String: String]] = []
        var day = range.start
        var cancelled = false
        while day <= range.end {
            let index = day.weekday.rawValue - 1
            if index < 5 {
                for (number, (pair, subject, kind, teacher, room, group)) in Self.week[index].enumerated() {
                    let noTime = (index == 0 && number == 1) || (index == 4 && pair == 3)
                    let cancel = index == 2 && subject == "Філософія" && !cancelled
                    if cancel { cancelled = true }
                    rows.append(["object": object, "date": Self.text(day), "lesson_number": Self.pairs[pair].0,
                                 "lesson_time": noTime ? "00:00-00:00" : Self.pairs[pair].1, "half": "", "teacher": teacher, "teachers_add": "",
                                 "room": room, "group": group, "title": subject, "type": kind,
                                 "replacement": cancel ? "Увага! Заняття відмінено!" : "", "reservation": "",
                                 "link": subject == "Філософія" ? "https://meet.example/j/0000" : ""])   // invented: shows the Online Lesson row
                }
            }
            day = day.adding(days: 1)
        }
        return rows
    }

    /// "dd.mm.yyyy", as the export writes dates.
    static func text(_ day: LocalDate) -> String {
        (day.day < 10 ? "0" : "") + "\(day.day)." + (day.month < 10 ? "0" : "") + "\(day.month).\(day.year)"
    }
}
#endif

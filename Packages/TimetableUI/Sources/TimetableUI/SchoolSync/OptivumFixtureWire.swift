// DEBUG (screenshot routes, seed runs, tests): an invented Optivum plan with no network. Every page is built here in the shapes
// Optivum exports (SCHOOL_SYNC_OPTIVUM §1), with the invented names of the core fixtures ("Liceum Przykładowe", host
// `plan.example`): no real school, class, person or address (the repository is public).
#if DEBUG
import Foundation
import TimetableCore

/// Answers like one school's plan folder. `mode` picks the case a screen shows.
public struct OptivumFixtureWire: OptivumWire {
    public enum Mode: Sendable {
        case published
        /// The address is a website, not an Optivum plan.
        case notOptivum
        /// The next plan version splits "historia" into groups (a question on refresh).
        case newlyDivided
        case offline
    }

    public static let address = "https://plan.example/plan/"
    public static let className = "2A"
    static let classes = ["1A", "1B", "2A", "2B", "3A", "3B", "4A 4TA"]

    public var mode: Mode
    public var delay: Duration

    public init(mode: Mode = .published, delay: Duration = .milliseconds(150)) {
        self.mode = mode
        self.delay = delay
    }

    public func send(_ request: OptivumRequest) async throws -> OptivumReply {
        if delay > .zero { try await Task.sleep(for: delay) }   // a visible spinner, as on a real connection
        if mode == .offline { throw URLError(.notConnectedToInternet) }
        let page = request.url.lastPathComponent
        if mode == .notOptivum { return Self.html("<html><head><title>Liceum Przykładowe</title></head><body><p>Plan lekcji</p></body></html>") }
        if page == "lista.html" {
            let links = Self.classes.enumerated().map { "<li><a href=\"plany/o\($0.offset + 1).html\" target=\"plan\">\($0.element)</a></li>" }
            return Self.html(Self.head("Lista oddziałów") + "<body><h4>Oddziały</h4><ul>" + links.joined()
                             + "</ul><h4>Nauczyciele</h4><ul><li><a href=\"plany/n1.html\">A.Nowak (AN)</a></li></ul></body></html>")
        }
        guard page.hasPrefix("o"), let number = Int(page.dropFirst().dropLast(5)), Self.classes.indices.contains(number - 1) else {
            return OptivumReply(status: 404)
        }
        return Self.html(classPage(Self.classes[number - 1]))
    }

    static func head(_ title: String) -> String {
        "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=utf-8\"><title>\(title)</title>"
            + "<meta name=\"description\" content=\"Plan lekcji utworzony za pomocą programu Plan lekcji Optivum firmy VULCAN\"></head>"
    }

    static func html(_ text: String) -> OptivumReply { OptivumReply(status: 200, body: Data(text.utf8)) }

    static let times = ["8:00- 8:45", "8:55- 9:40", "9:50-10:35", "10:45-11:30", "11:40-12:25", "12:45-13:30", "13:40-14:25"]

    /// Per day (Monday to Friday) and period: the cell's lessons as (subject with mark, teacher, room); a divided English and PE,
    /// religion beside ethics (a period two of the pupil's lessons share), a group across classes and a two-period lesson.
    var week: [[[(String, String, String)]]] {
        let history = mode == .newlyDivided ? "historia-1/2" : "historia"
        return [
            [[("matematyka", "MK", "12")], [("matematyka", "MK", "12")], [("j.polski", "AN", "21")],
             [("j.angielski-1/2", "JW", "31"), ("j.angielski-2/2", "TS", "32")], [(history, "PL", "14")], [("wf-1/2", "KR", "sg"), ("wf-2/2", "BZ", "sg2")]],
            [[("fizyka", "EW", "lab1")], [("chemia", "EW", "lab2")], [("biologia", "AD", "lab3")], [("j.polski", "AN", "21")],
             [("religia-r", "XK", "8"), ("etyka", "MM", "9")]],
            [[("j.niemiecki", "HS", "33")], [("matematyka", "MK", "12")], [("geografia", "OP", "15")], [("informatyka", "RZ", "s1")],
             [("informatyka", "RZ", "s1")], [("godz. wych.", "MK", "12")]],
            [[("j.angielski-1/2", "JW", "31"), ("j.angielski-2/2", "TS", "32")], [("j.polski", "AN", "21")], [(history, "PL", "14")],
             [("#w07", "KR", "sg")], [("matematyka", "MK", "12")]],
            [[("fizyka", "EW", "lab1")], [("wos", "PL", "14")], [("j.polski", "AN", "21")], [("plastyka", "AD", "20")], [("edb", "OP", "15")]],
        ]
    }

    func classPage(_ name: String) -> String {
        let days = ["Poniedziałek", "Wtorek", "Środa", "Czwartek", "Piątek"]
        var rows = "<tr><th>Nr</th><th>Godz</th>" + days.map { "<th>\($0)</th>" }.joined() + "</tr>"
        for (index, time) in Self.times.enumerated() {
            rows += "<tr><td class=\"nr\">\(index + 1)</td><td class=\"g\">\(time)</td>"
            for day in week {
                let lessons = index < day.count ? day[index] : []
                rows += "<td class=\"l\">" + (lessons.isEmpty ? "&nbsp;" : lessons.map { subject, teacher, room in
                    // A "#" code follows its subject; a letter mark ("-r") is written after the subject's span.
                    let part = subject.hasPrefix("#") ? "<span class=\"p\">wf dz.</span><span class=\"p\">\(subject)</span>"
                        : subject.hasSuffix("-r") ? "<span class=\"p\">\(subject.dropLast(2))</span>-r" : "<span class=\"p\">\(subject)</span>"
                    return "<span style=\"font-size:85%\">" + part + " <a href=\"n1.html\" class=\"n\">\(teacher)</a> <a href=\"s1.html\" class=\"s\">\(room)</a></span>"
                }.joined(separator: "<br>")) + "</td>"
            }
            rows += "</tr>"
        }
        return Self.head("Plan lekcji oddziału - \(name)") + "<body><span class=\"tytulnapis\">\(name)</span><table class=\"tabela\">" + rows
            + "</table><table><tr><td>Obowiązuje od: 11.01.2027 r.</td></tr><tr><td>wygenerowano 8.01.2027 za pomocą programu Plan lekcji Optivum</td></tr></table></body></html>"
    }
}
#endif

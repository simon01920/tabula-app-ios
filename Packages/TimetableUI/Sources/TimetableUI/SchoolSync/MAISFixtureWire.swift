// DEBUG (screenshot routes, seed runs, tests): a made-up MAIS university with no network. Every answer is built here in the
// shapes of SCHOOL_SYNC_MAIS §1 and §2 (the portal's pickers, the iCal export, the signed-in pages). No real university, person
// or address (the repository is public): the host ends in `.example`, the student is invented.
#if DEBUG
import Foundation
import TimetableCore

public struct MAISFixtureWire: EduPageWire {
    public enum Mode: Sendable {
        case normal
        /// Every student page answers with the sign-in page.
        case sessionEnded
        case offline
        /// The portal answers the timetable address with 404.
        case noTimetable
        /// The signed-in home page shows no name (a changed page).
        case noName
    }

    static let host = "https://mais.demo-univerzita.example/"
    /// Timetable without sign-in and grades with sign-in.
    public static let university = MAISUniversity(id: "demo", name: "Univerzita Vzorová v Demove", portal: URL(string: host + "maisportal/"),
                                                  hasPublicTimetable: true, student: URL(string: host + "student/"))
    /// Grades with sign-in only (a university without a public timetable).
    public static let signInOnly = MAISUniversity(id: "demo-b", name: "Vysoká škola Príkladová", portal: nil, hasPublicTimetable: false,
                                                  student: URL(string: host + "student/"))
    public static let owner = "Alex Vzorový"
    public static let session = "fixture-session"
    /// The cookie the made-up sign-in page leaves (the web view's store hands it over like this).
    public static let cookie = MAISSignInPolicy.Cookie(name: "JSESSIONID", value: session, domain: "mais.demo-univerzita.example",
                                                       path: "/student", isSecure: true)

    public var mode: Mode
    public var today: LocalDate
    public var delay: Duration

    public init(mode: Mode = .normal, today: LocalDate, delay: Duration = .milliseconds(120)) {
        self.mode = mode
        self.today = today
        self.delay = delay
    }

    public func send(_ request: EduPageWireRequest, maxBytes: Int) async throws -> EduPageAnswer {
        if delay > .zero { try await Task.sleep(for: delay) }
        if mode == .offline { throw URLError(.notConnectedToInternet) }
        let parts = URLComponents(url: request.url, resolvingAgainstBaseURL: false)
        let path = parts?.percentEncodedPath ?? "", query = parts?.percentEncodedQuery
        let form = Dictionary(grouping: (request.body.map { String(decoding: $0, as: UTF8.self) } ?? "").split(separator: "&").map { pair in
            let item = pair.split(separator: "=", maxSplits: 1).map { String($0).replacingOccurrences(of: "+", with: " ").removingPercentEncoding ?? "" }
            return (item[0], item.count > 1 ? item[1] : "")
        }, by: \.0).mapValues { $0.map(\.1) }
        func ok(_ text: String, cookie: Bool = false) -> EduPageAnswer {
            EduPageAnswer(status: 200, cookies: cookie ? ["JSESSIONID": EduPageSecret("fixture-portal")] : [:], body: Data(text.utf8))
        }
        if path.hasPrefix("/maisportal/") {
            if mode == .noTimetable { return EduPageAnswer(status: 404) }
            switch (request.method, path) {
            case ("GET", "/maisportal/rozvrhy.mais"): return ok(Self.portalPage([:]), cookie: true)
            case ("POST", "/maisportal/rozvrhy.mais"):
                if form["akcia"] == ["vytlac_kalendar"] { return EduPageAnswer(status: 302, location: "report.htm") }
                return ok(Self.portalPage(form))
            case ("GET", "/maisportal/report.htm"): return ok(timetableCalendar)
            default: return EduPageAnswer(status: 404)
            }
        }
        guard path.hasPrefix("/student/"), request.headers["Cookie"]?.contains("JSESSIONID=" + Self.session) == true, mode != .sessionEnded else {
            return EduPageAnswer(status: 302, location: "/student/login.mais")
        }
        switch (request.method, String(path.dropFirst("/student/".count)), query) {
        case ("GET", "home.mais", _): return ok(mode == .noName ? "<html><body><h1>Vitajte v MAIS</h1></body></html>" : Self.layout("<h1>Vitajte v MAIS</h1>"))
        case ("GET", "mojeStudium.mais", "smi=101"): return EduPageAnswer(status: 302, location: "/student/mojePredmetyStudia.mais")
        case ("GET", "mojePredmetyStudia.mais", nil): return ok(winter)
        case ("POST", "mojePredmetyStudia.mais", nil) where form["oarksId"] == ["5002"]: return ok(summer)
        case ("POST", "hodnoteniePredmetuStudia.mais", nil): return ok(detail(form["id"]?.first ?? ""))
        case ("GET", "termin/mojeTerminy.mais", "smi=202"): return ok(Self.examsPage)
        case ("POST", "tlacKalendar.mais", nil): return ok(examCalendar)
        default: return EduPageAnswer(status: 404)
        }
    }

    // MARK: Portal

    static func select(_ field: String, _ options: [(String, String)], selected: String?, multiple: Bool = false) -> String {
        let list = options.map { "<option value=\"\($0.0)\"\($0.0 == selected ? " selected" : "")>\($0.1)</option>" }.joined()
        return "<tr><td><select id=\"\(field)\" name=\"\(field)\"\(multiple ? " multiple=\"multiple\"" : "")>"
            + (multiple ? "" : "<option value=\"\">&nbsp;</option>") + list + "</select></td></tr>"
    }

    /// The timetable page for the values the form posted: each picker's options appear once the one before it has a value.
    static func portalPage(_ form: [String: [String]]) -> String {
        func value(_ field: String) -> String? { form[field]?.first.flatMap { $0.isEmpty ? nil : $0 } }
        let faculty = value("zvolenaFakultaId")
        let term = value("zvoleneObdobieId") ?? (faculty == nil ? nil : "105")
        let programme = faculty == nil ? nil : value("zvolenyStudijnyProgramStudiaId")
        let year = programme == nil ? nil : value("zvolenyRokStudiaPoradie")
        return """
            <html><head><title>MAIS</title></head><body><h1>Rozvrhy</h1>
            <form id="mainForm" name="mainForm" action="rozvrhy.mais" method="post"><input id="akcia" name="akcia" type="hidden" value=""/>
            <table><tr><td><input name="searchRadio" type="radio" value="S" checked="checked"/><input name="typRadio" type="radio" value="typ_tyzdenny" checked="checked"/></td></tr>
            \(select("zvolenaFakultaId", [("1", "Fakulta prírodných vied (FPV)"), ("2", "Filozofická fakulta (FF)")], selected: faculty))
            \(select("zvoleneObdobieId", faculty == nil ? [] : [("105", "ZS 2026/2027"), ("106", "LS 2026/2027")], selected: term))
            \(select("zvolenyStudijnyProgramStudiaId", faculty == nil ? [] : [("777", "Aplikovaná informatika (Bc.)"), ("778", "Matematika (Bc.)")],
                     selected: programme))
            \(select("zvolenyRokStudiaPoradie", programme == nil ? [] : [("PRVY", "Prvý"), ("DRUHY", "Druhý")], selected: year))
            \(select("zvoleneSkupinyRozvrhovychJednotiekIds", year == nil ? [] : [("9001", "1AI1 (1AI1)"), ("9002", "1AI2 (1AI2)")], selected: nil,
                     multiple: true))
            </table></form></body></html>
            """
    }

    private func stamp(_ date: LocalDate, _ time: String) -> String { date.isoString.replacingOccurrences(of: "-", with: "") + "T" + time }

    /// Weekly lessons from three weeks ago to ten weeks ahead; the exercise in two groups ("1. skupina", "2. skupina").
    var timetableCalendar: String {
        let monday = today.adding(days: -((today.daysSinceEpoch + 3) % 7) - 21)
        let until = monday.adding(days: 13 * 7)
        let days = ["MO", "TU", "WE", "TH", "FR"]
        let lessons: [(String, Int, String, String, String, String)] = [
            ("Programovanie 1 (KI/PRG1/24) - Prednáška", 0, "080000", "093000", "Mgr. Peter Príklad", "Hlavná 1\\, Aula (A1)"),
            ("Programovanie 1 (KI/PRG1/24) - Cvičenie", 1, "100000", "113000", "1. skupina", "Hlavná 1\\, Učebňa (B12)"),
            ("Programovanie 1 (KI/PRG1/24) - Cvičenie", 1, "120000", "133000", "2. skupina", "Hlavná 1\\, Učebňa (B12)"),
            ("Algebra 1 (KM/ALG1/24) - Prednáška", 2, "090000", "103000", "doc. Eva Vzorná", "Hlavná 1\\, Aula (A1)"),
            ("Algebra 1 (KM/ALG1/24) - Seminár", 3, "130000", "143000", "", "Hlavná 1\\, Seminárna (C3)"),
            ("Dejiny vedy (KF/DEJ/24) - Seminár", 4, "100000", "113000", "", "Nová 5\\, Miestnosť (N105)"),
        ]
        let events = lessons.enumerated().map { index, lesson in
            let day = monday.adding(days: lesson.1)
            return "BEGIN:VEVENT\r\nUID:demo-\(index)\r\nSUMMARY:\(lesson.0)\r\nDESCRIPTION:\(lesson.4)\r\nCATEGORIES:Rozvrh\r\nLOCATION:\(lesson.5)\r\n"
                + "DTSTART:\(stamp(day, lesson.2))\r\nDTEND:\(stamp(day, lesson.3))\r\n"
                + "RRULE:FREQ=WEEKLY;WKST=MO;UNTIL=\(stamp(until.adding(days: lesson.1), lesson.3));BYDAY=\(days[lesson.1])\r\nEND:VEVENT\r\n"
        }
        return "BEGIN:VCALENDAR\r\nPRODID://Demo//sk\r\nVERSION:2.0\r\nX-WR-TIMEZONE:Europe/Bratislava\r\n" + events.joined() + "END:VCALENDAR\r\n"
    }

    // MARK: Signed in

    static func layout(_ body: String) -> String {
        """
        <html><head><title>MAIS</title></head><body>
        <div id="top"><span id="loggedIn">Prihlásený: <strong>Bc. \(owner)</strong> (Študent)</span></div>
        <ul id="menu"><li><a href="/student/mojeStudium.mais?smi=101">Moje štúdium</a></li>
        <li><a href="/student/termin/mojeTerminy.mais?smi=202">Moje termíny</a></li></ul>
        <div id="content">\(body)</div></body></html>
        """
    }

    static func row(_ subject: String, credits: String, ch: String, id: Int, icon: String = "zap") -> String {
        """
        <tr><td><table><tr><td><img src="/student/img/icon-pr_stud_\(icon).gif"></td><td>\(subject)</td></tr></table></td>
        <td>P</td><td></td><td>A</td><td>\(credits)</td><td>skúška</td><td></td><td></td><td>\(ch)</td>
        <td><input type="button" value="Hodnotenie" onclick="ukazHodnotenie(\(id)); return false;"></td></tr>
        """
    }

    static func grades(term: String, rows: [String]) -> String {
        layout("""
            <h2>Obdobie: 1. rok 2026/2027 \(term == "5001" ? "ZS" : "LS")</h2>
            <form id="obdobieForm" name="obdobieForm" action="/student/mojePredmetyStudia.mais" method="post">
            <select id="volbaObdobia" name="oarksId"><option value="5001"\(term == "5001" ? " selected" : "")>ZS</option>
            <option value="5002"\(term == "5002" ? " selected" : "")>LS</option></select></form>
            <table class="basic_grid"><tr><th>Predmet</th><th>Typ</th><th>Profilový predmet</th><th>Záv.</th><th>Kr.</th><th>Ukončenie</th>
            <th>PH</th><th>ZH</th><th>CH</th><th></th></tr>
            \(rows.joined(separator: "\n"))</table>
            """)
    }

    var winter: String {
        Self.grades(term: "5001", rows: [
            Self.row("(KI) Programovanie 1 (KI/PRG1/24)", credits: "6", ch: "A (1.0)", id: 801, icon: "abs"),
            Self.row("(KM) Algebra 1 (KM/ALG1/24)", credits: "5", ch: "B (1.5)", id: 802, icon: "abs"),
            Self.row("(KF) Dejiny vedy (KF/DEJ/24)", credits: "3", ch: "", id: 803),
            Self.row("(KT) Telesná výchova 1 (KT/TV1/24)", credits: "1", ch: "", id: 804, icon: "abs"),
        ])
    }

    var summer: String { Self.grades(term: "5002", rows: []) }

    private func printed(_ date: LocalDate) -> String {
        String(format: "%02d. %02d. %04d", date.day, date.month, date.year)
    }

    func detail(_ id: String) -> String {
        let partials = id == "801" ? "<tr><td>1</td><td>Priebežný test</td><td>A</td><td>\(printed(today.adding(days: -40)))</td><td></td><td></td></tr>" : ""
        let letter = id == "801" ? "A" : "B"
        return Self.layout("""
            <h3>Priebežné hodnotenie</h3>
            <table class="basic_grid"><tr><th>P.č.</th><th>Názov</th><th>Hodn.</th><th>Dátum</th><th>Udelil</th><th>Poznámka</th></tr>\(partials)</table>
            <h3>Záverečné hodnotenie</h3>
            <table class="basic_grid"><tr><th>P.č.</th><th>Názov</th><th>Hodn.</th><th>Typ termínu</th><th>Dátum</th><th>Udelil</th><th>Poznámka</th></tr>
            <tr><td>1</td><td>Skúška</td><td>\(letter)</td><td>Riadny</td><td>\(printed(today.adding(days: -5)))</td><td></td><td></td></tr></table>
            """)
    }

    static let examsPage = layout("""
        <table class="basic_grid"><tr><th colspan="2">Typ termínu</th><th>Dátum a čas</th><th>Miestnosť</th><th>Por. prihl.</th><th>Hodnotenie</th><th>Pozn.</th></tr></table>
        <form id="tlacForm" action="/student/tlacKalendar.mais" method="post"><input type="button" value="Export do iCal"></form>
        """)

    var examCalendar: String {
        func event(_ uid: Int, _ summary: String, _ day: Int, _ time: String, _ category: String) -> String {
            "BEGIN:VEVENT\r\nDTSTAMP:20270101T090000Z\r\nDTSTART:\(stamp(today.adding(days: day), time))\r\nDURATION:PT90M\r\nSUMMARY:\(summary)\r\n"
                + "UID:\(uid)\r\nCATEGORIES:\(category)\r\nLOCATION:Hlavná 1\\, Aula (A1)\r\nEND:VEVENT\r\n"
        }
        return "BEGIN:VCALENDAR\r\nPRODID://Demo//MAIS//SK\r\nVERSION:2.0\r\nX-WR-TIMEZONE:Europe/Bratislava\r\n"
            + event(1, "Dejiny vedy (KF/DEJ/24)", 10, "083000", "Termín hodnotenia")
            + event(2, "Algebra 2 (KM/ALG2/24)", 17, "100000", "Písomka") + "END:VCALENDAR\r\n"
    }
}
#endif

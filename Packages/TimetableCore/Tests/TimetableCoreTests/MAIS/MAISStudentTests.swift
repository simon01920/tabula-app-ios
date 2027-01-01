import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC_MAIS §2: the signed-in refresh on pages shaped like real ones seen on 2027-01-01. Every name, code, ID and
/// number here is invented.
@Suite("MAIS signed in")
struct MAISStudentTests {
    static let trnava = MAISUniversity.all.first { $0.id == "truni" }!
    static let base = "https://student.truni.sk/student/"
    static let owner = "Jana Vzorová"
    static let today = Fixture.date("2027-01-10")

    /// Links with an empty address are on many real pages: no menu link, and no crash.
    @Test func emptyLinksAreNoMenu() throws {
        let links = #"<a href="">x</a><a href="?">y</a><a href="?smi=5">z</a><a>w</a>"#
        #expect(try MAISStudentReader.menuValue(try #require(HTML.tokens(Data((links + #"<a href="/student/mojeStudium.mais?smi=12">m</a>"#).utf8))), page: .studies) == "12")
        #expect(try MAISStudentReader.menuValue(try #require(HTML.tokens(Data(links.utf8))), page: .studies) == nil)
    }

    // MARK: Pages

    static func layout(_ body: String, name: String = "Bc. Jana Vzorová") -> Data {
        Data("""
            <!DOCTYPE html><html><head><title>MAIS - Vzorová</title></head><body>
            <div id="top"><span id="loggedIn">Prihlásený: <strong>\(name)</strong> (Študent)</span> <span id="obdobie_aktual">2026/2027 ZS</span></div>
            <ul id="menu"><li><a href="/student/mojeStudium.mais?smi=101">Moje štúdium</a></li>
            <li><a href="/student/termin/mojeTerminy.mais?smi=202&amp;x=1">Moje termíny</a></li>
            <li><a href="/student/termin/prihlasenie.mais?smi=203">Prihlásenie na termíny</a></li>
            <li><a href="/student/logout.mais">Odhlásiť</a></li></ul>
            <div id="content">\(body)</div><a href="?site_preference=mobile">Mobilná verzia</a></body></html>
            """.utf8)
    }

    static let home = layout("<h1>Vitajte v MAIS</h1>")

    static func row(_ subject: String, credits: String, ch: String, id: Int?, icon: String = "zap") -> String {
        """
        <tr><td><table><tr><td><img src="/student/img/icon-pr_stud_\(icon).gif" title="x"></td><td>\(subject)</td></tr></table></td>
        <td>P</td><td></td><td>A</td><td>\(credits)</td><td>skúška</td><td></td><td title="Neprospel"></td><td title="Neprospel">\(ch)</td>
        <td>\(id.map { "<input type=\"button\" class=\"button\" value=\"Hodnotenie\" onclick=\"ukazHodnotenie(\($0)); return false;\">" } ?? "")</td></tr>
        """
    }

    static let twoTerms = [("5001", "ZS"), ("5002", "LS")]

    static func grades(term: String, rows: [String], options: [(String, String)] = twoTerms) -> Data {
        let list = options.map { "<option value=\"\($0.0)\"\($0.0 == term ? " selected=\"selected\"" : "")>\($0.1)</option>" }.joined()
        return layout("""
            <h2>Obdobie: 1. rok 2026/2027 \(term == "5001" ? "ZS" : "LS")</h2>
            <p>Vážený študijný priemer: 1,50 · Kredity (zapísané / získané): 30 / 12</p>
            <form id="obdobieForm" name="obdobieForm" action="/student/mojePredmetyStudia.mais;jsessionid=CANARY-session-1" method="post">
            <select id="volbaObdobia" name="oarksId" onchange="this.form.submit()">
            \(list)
            </select></form>
            <table class="basic_grid"><thead><tr><th>Predmet</th><th>Typ</th><th>Profilový predmet</th><th title="Záväznosť">Záv.</th>
            <th title="Kredity">Kr.</th><th>Ukončenie</th><th title="Priebežné">PH</th><th title="Záverečné">ZH</th><th title="Celkové hodnotenie">CH</th><th></th></tr></thead>
            <tr><td colspan="10">Povinné predmety</td></tr>
            \(rows.joined(separator: "\n"))
            </table>
            """)
    }

    static let winter = grades(term: "5001", rows: [
        row("(KX) Algebra 1 (KX/ALG1/21)", credits: "6", ch: "B (1.5)", id: 9001, icon: "abs"),
        row("(KX) Fyzika 1 (KX/FYZ1/21)", credits: "5", ch: "FX (4)", id: 9002),
        row("(KY) Dejiny vedy (KY/DEJ/22)", credits: "3", ch: "", id: 9003),
        row("(KZ) Telesná výchova 1 (KZ/TV1/21)", credits: "1", ch: "", id: 9004, icon: "abs"),
        row("(KZ) Seminár (KZ/SEM/21)", credits: "2", ch: "Z", id: 9005, icon: "abs"),
    ])
    static let summer = grades(term: "5002", rows: [row("(KX) Algebra 2 (KX/ALG2/21)", credits: "6", ch: "A (1.0)", id: 9101, icon: "abs")])

    static func detail(partials: [String] = [], finals: [String]) -> Data {
        layout("""
            <table class="basic_grid info"><tr><td>Predmet</td><td>Algebra 1</td></tr></table>
            <h3>Priebežné hodnotenie</h3>
            <table class="basic_grid"><tr><th>P.č.</th><th>Názov</th><th>Hodn.</th><th>Dátum</th><th>Udelil</th><th>Poznámka</th></tr>\(partials.joined())</table>
            <h3>Záverečné hodnotenie</h3>
            <table class="basic_grid"><tr><th>P.č.</th><th>Názov</th><th>Hodn.</th><th>Typ termínu</th><th>Dátum</th><th>Udelil</th><th>Poznámka</th></tr>\(finals.joined())</table>
            <h3>Maximálne možné hodnotenie</h3><table class="legend_grid"><tr><td>A</td><td>1</td></tr></table>
            """)
    }

    static let details: [String: Data] = [
        "9001": detail(partials: ["<tr><td>1</td><td>Priebežný test</td><td>A</td><td>12. 11. 2026</td><td>Učiteľ Prvý</td><td></td></tr>",
                                  "<tr><td>2</td><td>Projekt</td><td>18 b</td><td>03. 12. 2026</td><td>Učiteľ Prvý</td><td></td></tr>"],
                       finals: ["<tr><td>1</td><td>Skúška</td><td>FX</td><td>Riadny</td><td>15. 12. 2026</td><td>Učiteľ Prvý</td><td></td></tr>",
                                "<tr><td>2</td><td>Skúška</td><td>B</td><td>1. opravný</td><td>08. 01. 2027</td><td>Učiteľ Prvý</td><td></td></tr>"]),
        "9002": detail(finals: ["<tr><td>1</td><td>Skúška</td><td>FX</td><td>Riadny</td><td>00. 00. 0000</td><td></td><td></td></tr>"]),
        "9101": Data("<div>A</div>".utf8),
    ]

    static let examsPage = layout("""
        <form action="/student/termin/mojeTerminy.mais"><input type="radio" name="filter" value="AKTUALNE" checked> <input type="radio" name="filter" value="VSETKY"></form>
        <table class="basic_grid"><tr><th colspan="2">Typ termínu</th><th>Dátum a čas</th><th>Miestnosť</th><th>Por. prihl.</th><th>Hodnotenie</th><th>Pozn.</th></tr>
        <tr><td colspan="10">Algebra 1</td></tr><tr><td><img src="icon-pr_stud_term_prihl_stud.gif"></td><td>Skúška</td><td>20.01.2027 08:30</td><td>A-101</td><td>3</td><td></td><td>
        <input type="button" value="Odhlásiť" onclick="odhlas(777001)"></td></tr></table>
        <form id="tlacForm" action="/student/tlacKalendar.mais" method="post"><input type="button" value="Export do iCal"></form>
        """)

    static func calendar(_ events: [String]) -> Data {
        Data(("BEGIN:VCALENDAR\r\nPRODID://ITernal s.r.o.//MAIS//SK\r\nVERSION:2.0\r\nX-WR-TIMEZONE:Europe/Bratislava\r\n"
            + events.joined() + "END:VCALENDAR\r\n").utf8)
    }

    static func event(_ uid: Int, _ summary: String, _ start: String, category: String, location: String = "Hlavná 1, Budova A (A-101)") -> String {
        "BEGIN:VEVENT\r\nDTSTAMP:20270101T090000Z\r\nDTSTART:\(start)\r\nDURATION:PT90M\r\nSUMMARY:\(summary)\r\nUID:\(uid)\r\n"
            + "CATEGORIES:\(category)\r\nLOCATION:\(location)\r\nEND:VEVENT\r\n"
    }

    static let exams = calendar([
        event(778001, "Algebra 1 (KX/ALG1/21)", "20270120T083000", category: "Termín hodnotenia"),
        event(778002, "Fyzika 1 (KX/FYZ1/21)", "20270127T100000", category: "Písomka"),
    ])

    /// A server that answers like MAIS, and the requests it got ("GET path?query" / "POST path a=1").
    struct Server {
        var pages: [String: MAISResponse] = [:]
        var log: [String] = []

        static func ok(_ path: String, _ body: Data) -> MAISResponse {
            MAISResponse(status: 200, url: URL(string: base + path)!, body: body)
        }

        static var standard: Server {
            var server = Server()
            server.pages["GET home.mais?site_preference=normal&lang=sk"] = ok("home.mais", home)
            server.pages["GET mojeStudium.mais?smi=101"] = MAISResponse(status: 302, url: URL(string: base + "mojeStudium.mais?smi=101")!,
                                                                        location: "/student/mojePredmetyStudia.mais", body: Data())
            server.pages["GET mojePredmetyStudia.mais"] = ok("mojePredmetyStudia.mais", winter)
            server.pages["POST mojePredmetyStudia.mais oarksId=5002"] = ok("mojePredmetyStudia.mais", summer)
            for (id, page) in details { server.pages["POST hodnoteniePredmetuStudia.mais id=\(id)"] = ok("hodnoteniePredmetuStudia.mais", page) }
            server.pages["GET termin/mojeTerminy.mais?smi=202"] = ok("termin/mojeTerminy.mais", examsPage)
            server.pages["POST tlacKalendar.mais "] = ok("tlacKalendar.mais", exams)
            return server
        }

        mutating func answer(_ request: MAISRequest) -> MAISResponse {
            let path = String(request.url.path.dropFirst("/student/".count)) + (request.url.query.map { "?" + $0 } ?? "")
            let key = "\(request.method) \(path)" + (request.method == "POST" ? " " + request.form.map { "\($0.name)=\($0.value)" }.joined(separator: "&") : "")
            log.append(key)
            return pages[key] ?? MAISResponse(status: 404, url: request.url, body: Data())
        }
    }

    static func run(_ server: inout Server, previous: SchoolSnapshot? = nil, owner: String = owner) throws(MAISError) -> MAISStudentResult {
        var flow = MAISStudentFlow(university: trnava, owner: owner, previous: previous, today: today)
        var request = try flow.start()
        for _ in 0..<60 {
            switch try flow.read(server.answer(request)) {
            case .send(let next): request = next
            case .done(let result): return result
            }
        }
        throw .pageChanged
    }

    // MARK: Refresh

    @Test func aRefreshReadsGradesOfBothTermsAndTheSignedUpExams() throws {
        var server = Server.standard
        let result = try Self.run(&server)
        #expect(server.log == [
            "GET home.mais?site_preference=normal&lang=sk", "GET mojeStudium.mais?smi=101", "GET mojePredmetyStudia.mais",
            "POST mojePredmetyStudia.mais oarksId=5002", "POST hodnoteniePredmetuStudia.mais id=9001",
            "POST hodnoteniePredmetuStudia.mais id=9002", "POST hodnoteniePredmetuStudia.mais id=9101",
            "GET termin/mojeTerminy.mais?smi=202", "POST tlacKalendar.mais ",
        ])
        #expect(result.grades.map { "\($0.externalID) \($0.title) \($0.valueHundredths) \($0.weightHundredths) \($0.date)" } == [
            // The retake that gave the B dates the final grade; the partial in points is left out.
            "code:KX/ALG1/21|term:5001|final B 150 600 2027-01-08",
            "code:KX/ALG1/21|term:5001|partial|1 A · Priebežný test 100 1 2026-11-12",
            // "00. 00. 0000" is no date: the day it was first seen.
            "code:KX/FYZ1/21|term:5001|final FX 400 500 2027-01-10",
            // A detail without grade tables: the grade still counts, first seen today.
            "code:KX/ALG2/21|term:5002|final A 100 600 2027-01-10",
        ])
        // Dejiny: not graded (the empty cell's title "Neprospel" is no result). Telesná výchova (passed, no letter), Seminár ("Z").
        #expect(result.withoutLetter == 2 && result.leftOut == 1)
        #expect(result.texts.map(\.key) == ["mais.notice.leftOut", "mais.notice.withoutLetter"])
        #expect(result.subjects.map(\.externalID) == ["code:KX/ALG1/21", "code:KX/FYZ1/21", "code:KY/DEJ/22", "code:KZ/TV1/21", "code:KZ/SEM/21",
                                                      "code:KX/ALG2/21"])
        #expect(result.subjects.first?.name == "Algebra 1")
        // Exams: every event is a signed-up date, kind from CATEGORIES, 90 minutes from DURATION, place from LOCATION.
        #expect(result.exams.map { "\($0.subjectID ?? "-") \($0.date) \($0.kind.rawValue) \($0.title) \($0.notes ?? "")" } == [
            "code:KX/ALG1/21 2027-01-20 final Algebra 1 08:30–10:00 · A-101 · Hlavná 1",
            "code:KX/FYZ1/21 2027-01-27 test Fyzika 1 10:00–11:30 · A-101 · Hlavná 1",
        ])
        let snapshot = result.snapshot(scope: "truni|connection-1|student", name: "MAIS")
        #expect(snapshot.timetable == nil && snapshot.exams?.range == LocalDateRange(start: Self.today, end: Fixture.date("2029-01-09")))
        #expect(snapshot.grades?.range == LocalDateRange(start: Fixture.date("2026-11-12"), end: Fixture.date("2027-01-10")))
    }

    @Test func anUnchangedGradeIsNotAskedForAgain() throws {
        var first = Server.standard
        let previous = try Self.run(&first).snapshot(scope: "s", name: "MAIS")
        var second = Server.standard
        let again = try Self.run(&second, previous: previous)
        #expect(!second.log.contains { $0.contains("hodnotenie") })
        #expect(again.grades == previous.grades?.items)

        // Fyzika's FX became a C: only its detail is asked for.
        var changed = Server.standard
        changed.pages["GET mojePredmetyStudia.mais"] = Server.ok("mojePredmetyStudia.mais", String(decoding: Self.winter, as: UTF8.self)
            .replacingOccurrences(of: "FX (4)", with: "C (2.0)").data(using: .utf8)!)
        changed.pages["POST hodnoteniePredmetuStudia.mais id=9002"] = Server.ok("x", Self.detail(finals: [
            "<tr><td>2</td><td>Skúška</td><td>C</td><td>1. opravný</td><td>09. 01. 2027</td><td></td><td></td></tr>"]))
        let later = try Self.run(&changed, previous: previous)
        #expect(changed.log.filter { $0.contains("hodnotenie") } == ["POST hodnoteniePredmetuStudia.mais id=9002"])
        #expect(later.grades.map { "\($0.externalID) \($0.title) \($0.date)" }.contains("code:KX/FYZ1/21|term:5001|final C 2027-01-09"))
        // Algebra 1 kept its date and its partial grade from `previous`.
        #expect(later.grades.filter { $0.subjectID == "code:KX/ALG1/21" } == previous.grades?.items.filter { $0.subjectID == "code:KX/ALG1/21" })
    }

    @Test func otherTermsAndYearsAreNeverDeleted() throws {
        var server = Server.standard
        let current = try Self.run(&server).snapshot(scope: "s", name: "MAIS")
        let lastYear = SchoolGrade(externalID: "code:KX/UVOD/20|term:4001|final", subjectID: "code:KX/UVOD/20", title: "A", valueHundredths: 100,
                                   weightHundredths: 300, date: Fixture.date("2026-06-20"))
        var previous = SchoolSnapshot(source: "mais", scope: "s", name: "MAIS", subjects: [SchoolSubject(externalID: "code:KX/UVOD/20", name: "Úvod")],
                                      grades: SchoolPart(items: [lastYear], range: LocalDateRange(start: lastYear.date, end: lastYear.date)))
        previous.exams = SchoolPart(items: [SchoolExam(externalID: "old", subjectID: "code:KX/UVOD/20", title: "Úvod", kind: .final,
                                                       date: Fixture.date("2026-06-15"))], range: nil)
        let stored = current.keepingUnread(from: previous)
        #expect(stored.grades?.items.contains(lastYear) == true && stored.exams?.items.contains { $0.externalID == "old" } == true)
        #expect(stored.subjects.contains { $0.externalID == "code:KX/UVOD/20" })
    }

    @Test func gradesAndExamsShareTheSubjectInTheDatabase() throws {
        var server = Server.standard
        let snapshot = try Self.run(&server).snapshot(scope: "truni|c1|student", name: "MAIS")
        let database = try CalendarLinkTests.sync(nil, snapshot, into: SchoolSyncPlannerTests.empty, today: "2027-01-10")
        let algebra = try #require(database.subjects.first { $0.name == "Algebra 1" })
        #expect(database.grades.filter { $0.subjectID == algebra.id }.count == 2)
        #expect(database.exams.filter { $0.subjectID == algebra.id }.count == 1)
        #expect(database.lessons.isEmpty)
    }

    @Test func anEmptyCalendarIsNoExamsOnlyOnTheOwnersPage() throws {
        var server = Server.standard
        server.pages["POST tlacKalendar.mais "] = Server.ok("tlacKalendar.mais", Self.calendar([]))
        let result = try Self.run(&server)
        #expect(result.exams.isEmpty && result.examsPart.items.isEmpty && result.snapshot(scope: "s", name: "M").exams != nil)

        var other = Server.standard
        other.pages["GET termin/mojeTerminy.mais?smi=202"] = Server.ok("termin/mojeTerminy.mais", Self.layout("", name: "Peter Iný"))
        #expect(throws: MAISError.notYourData) { try Self.run(&other) }
        #expect(!other.log.contains { $0.contains("tlacKalendar") })
    }

    /// More new grades than details per run: the rest wait (no grade with a wrong date), a notice says so, and the next run
    /// asks for them because `previous` does not have them yet.
    @Test func gradesOverTheDetailCapWaitForTheNextRun() throws {
        let count = MAISStudentFlow.maxDetails + 2
        var server = Server.standard
        server.pages["GET mojePredmetyStudia.mais"] = Server.ok("mojePredmetyStudia.mais", Self.grades(term: "5001", rows: (1...count).map {
            Self.row("(K) Predmet \($0) (K/P\($0))", credits: "3", ch: "C (2.0)", id: 8000 + $0)
        }))
        server.pages["POST mojePredmetyStudia.mais oarksId=5002"] = Server.ok("mojePredmetyStudia.mais", Self.grades(term: "5002", rows: []))
        for n in 1...count {
            server.pages["POST hodnoteniePredmetuStudia.mais id=\(8000 + n)"] = Server.ok("x", Self.detail(finals: [
                "<tr><td>1</td><td>Skúška</td><td>C</td><td>Riadny</td><td>05. 01. 2027</td><td></td><td></td></tr>"]))
        }
        let first = try Self.run(&server)
        #expect(server.log.filter { $0.contains("hodnotenie") }.count == MAISStudentFlow.maxDetails)
        #expect(first.waiting == 2 && first.texts.map(\.key).contains("mais.notice.waiting"))
        #expect(first.grades.count == MAISStudentFlow.maxDetails && first.grades.allSatisfy { $0.date == Fixture.date("2027-01-05") })
        var again = server
        again.log = []
        let second = try Self.run(&again, previous: first.snapshot(scope: "s", name: "M"))
        #expect(again.log.filter { $0.contains("hodnotenie") } == ["POST hodnoteniePredmetuStudia.mais id=\(8000 + count - 1)",
                                                                   "POST hodnoteniePredmetuStudia.mais id=\(8000 + count)"])
        #expect(second.waiting == 0 && second.grades.count == count)
    }

    // MARK: Failures

    @Test func everyFailureIsAClearError() throws {
        func failing(_ key: String, _ response: (URL) -> MAISResponse) throws -> MAISError? {
            var server = Server.standard
            let url = server.pages[key]!.url
            server.pages[key] = response(url)
            do {
                _ = try Self.run(&server)
                return nil
            } catch {
                return error
            }
        }
        let login = Data("<form action=\"/student/login/authenticate.mais\" method=\"post\"><input name=\"j_password\" type=\"password\"></form>".utf8)
        for key in Server.standard.pages.keys {
            #expect(try failing(key) { MAISResponse(status: 200, url: $0, body: login) } == .sessionExpired, "\(key)")
            #expect(try failing(key) { MAISResponse(status: 302, url: $0, location: "/student/login.mais", body: Data()) } == .sessionExpired, "\(key)")
            #expect(try failing(key) { MAISResponse(status: 503, url: $0, body: Data()) } == .maintenance, "\(key)")
            // A 500 on a grade detail page only delays that grade (aBrokenDetailPageOnlyDelaysItsGrade).
            #expect(try failing(key) { MAISResponse(status: 500, url: $0, body: Data()) } == (key.contains("hodnotenie") ? nil : .unavailable), "\(key)")
            #expect(try failing(key) { _ in MAISResponse(status: 200, url: URL(string: "https://evil.example/student/home.mais")!, body: Self.home) }
                    == .notAllowed, "\(key)")
        }
        let maintenance = Data("<html><body><h1>Prebieha údržba systému MAIS</h1></body></html>".utf8)
        #expect(try failing("GET home.mais?site_preference=normal&lang=sk") { MAISResponse(status: 200, url: $0, body: maintenance) } == .maintenance)
        #expect(try failing("GET home.mais?site_preference=normal&lang=sk") { MAISResponse(status: 200, url: $0, body: Data("<p>Iné</p>".utf8)) } == .pageChanged)
        #expect(try failing("GET home.mais?site_preference=normal&lang=sk") { MAISResponse(status: 200, url: $0, body: Self.layout("", name: "Peter Iný")) } == .notYourData)
        #expect(try failing("GET mojePredmetyStudia.mais") { MAISResponse(status: 200, url: $0, body: Self.layout("", name: "Jana Vzorová")) } == .pageChanged)
        #expect(try failing("GET mojePredmetyStudia.mais") { MAISResponse(status: 200, url: $0, body: Self.layout("", name: "Janka Vzorová")) } == .notYourData)
        #expect(try failing("GET mojeStudium.mais?smi=101") { MAISResponse(status: 302, url: $0, location: "https://evil.example/", body: Data()) } == .notAllowed)
        #expect(try failing("GET mojeStudium.mais?smi=101") { MAISResponse(status: 302, url: $0, location: "termin/prihlasenie.mais", body: Data()) } == .notAllowed)
        // The server ignoring the term switch (the same term again) stops instead of reading it twice.
        #expect(try failing("POST mojePredmetyStudia.mais oarksId=5002") { MAISResponse(status: 200, url: $0, body: Self.winter) } == .pageChanged)
        #expect(try failing("POST hodnoteniePredmetuStudia.mais id=9001") { MAISResponse(status: 200, url: $0, body: Self.layout("", name: "Peter Iný")) } == .notYourData)
        #expect(try failing("GET termin/mojeTerminy.mais?smi=202") { MAISResponse(status: 200, url: $0, body: Self.layout("<p>Moje termíny</p>")) } == .pageChanged)
        #expect(try failing("POST tlacKalendar.mais ") { MAISResponse(status: 200, url: $0, body: Self.home) } == .notACalendar)
        #expect(try failing("POST tlacKalendar.mais ") { MAISResponse(status: 200, url: $0, body: Data()) } == .emptyAnswer)
        #expect(throws: MAISError.notYourData) { var server = Server.standard; _ = try Self.run(&server, owner: "Jana") }
        #expect(throws: MAISError.notSupportedYet) {
            var flow = MAISStudentFlow(university: MAISUniversity.all.first { $0.id == "aos" }!, owner: Self.owner, previous: nil, today: Self.today)
            _ = try flow.start()
        }
        // A menu without the pages is a changed page, never an empty answer.
        #expect(try failing("GET home.mais?site_preference=normal&lang=sk") {
            MAISResponse(status: 200, url: $0, body: Data(String(decoding: Self.home, as: UTF8.self).replacingOccurrences(of: "smi=101", with: "x=1").utf8))
        } == .pageChanged)
    }

    // MARK: Allow list

    /// The state after a whole run: everything the pages offered is known, and still only the listed requests pass.
    @Test func onlyTheListedRequestsPass() throws {
        var flow = MAISStudentFlow(university: Self.trnava, owner: Self.owner, previous: nil, today: Self.today)
        var server = Server.standard
        var request = try flow.start()
        var sent: [MAISRequest] = [request]
        while case .send(let next) = try flow.read(server.answer(request)) {
            request = next
            sent.append(next)
        }
        let access = flow.access
        for request in sent { try access.check(request) }
        func get(_ path: String) -> MAISRequest { MAISRequest(method: "GET", url: URL(string: path.hasPrefix("http") ? path : Self.base + path)!) }
        func post(_ path: String, _ fields: [(String, String)]) -> MAISRequest {
            MAISRequest(method: "POST", url: URL(string: Self.base + path)!, form: fields.map { MAISFormField(name: $0.0, value: $0.1) })
        }
        let refused: [MAISRequest] = [
            // Signing up or off an exam, whatever the address looks like.
            get("termin/prihlasenie.mais?smi=203"), post("termin/mojeTerminy.mais", [("akcia", "prihlas"), ("terminId", "777001")]),
            post("termin/mojeTerminy.mais", [("akcia", "odhlas"), ("terminId", "777001")]), get("termin/odhlasenie.mais"),
            post("termin/prihlasNaTermin.mais", [("terminId", "777001"), ("predmetId", "1")]),
            post("hodnoteniePredmetuStudia.mais", [("id", "9001"), ("terminId", "777001")]),
            post("tlacKalendar.mais", [("akcia", "prihlas")]), post("tlacKalendar.mais", [("predmetId", "1")]),
            get("termin/mojeTerminy.mais?smi=202&akcia=odhlas"), get("termin/mojeTerminy.mais?smi=202&terminId=1"),
            // Values that did not come from the pages.
            post("hodnoteniePredmetuStudia.mais", [("id", "9003")]), post("hodnoteniePredmetuStudia.mais", [("id", "12345")]),
            post("hodnoteniePredmetuStudia.mais", [("id", "9001"), ("id", "9002")]), post("hodnoteniePredmetuStudia.mais", [("id", "9001x")]),
            post("mojePredmetyStudia.mais", [("oarksId", "4999")]), post("mojePredmetyStudia.mais", [("oarksId", "5002"), ("akcia", "zmaz")]),
            get("mojeStudium.mais?smi=102"), get("termin/mojeTerminy.mais?smi=203"), get("termin/mojeTerminy.mais"),
            get("home.mais?site_preference=normal&lang=en"), get("mojePredmetyStudia.mais?smi=101"),
            // Other methods, pages, hosts and shapes.
            MAISRequest(method: "GET", url: URL(string: Self.base + "hodnoteniePredmetuStudia.mais")!), get("tlacKalendar.mais"),
            MAISRequest(method: "DELETE", url: URL(string: Self.base + "home.mais")!), get("logout.mais"), get("zapis/zapisPredmetov.mais"),
            get("http://student.truni.sk/student/home.mais"), get("https://evil.example/student/home.mais"),
            get("https://student.truni.sk.evil.example/student/home.mais"), get("https://student.truni.sk:8443/student/home.mais"),
            get("https://user@student.truni.sk/student/home.mais"), get("home.mais;jsessionid=1"), get("termin/../home.mais"),
            get("%68ome.mais"), get("home.mais#x"), get("https://student.truni.sk/pedagog/home.mais"),
            post("tlacKalendar.mais", [("x", "")]), post("tlacKalendar.mais?akcia=1", []),
        ]
        for request in refused {
            #expect(throws: MAISError.notAllowed, "\(request.method) \(request.url.absoluteString) \(request.form)") { try access.check(request) }
        }
        // Before the pages were read nothing but the first page passes.
        let fresh = MAISStudentAccess(university: Self.trnava)
        #expect(throws: MAISError.notAllowed) { try fresh.check(get("mojeStudium.mais?smi=101")) }
        #expect(throws: MAISError.notAllowed) { try fresh.check(post("hodnoteniePredmetuStudia.mais", [("id", "9001")])) }
        try fresh.check(get("home.mais?site_preference=normal&lang=sk"))
    }

    // MARK: Readers

    @Test func theOwnerIsTheNameInTheSignedInBar() throws {
        #expect(MAISStudentReader.owner(fromPage: Self.home) == "Bc. Jana Vzorová")
        #expect(MAISStudentReader.owner(fromPage: Data("<p><strong>Jana Vzorová</strong></p>".utf8)) == nil)
        for (shown, owner, expected) in [("Bc. Jana Vzorová", "Jana Vzorová", true), ("Vzorová Jana", "jana vzorova", true),
                                         ("J&aacute;na Vzorov&aacute;", "Jána Vzorová", true), ("Jana Vzorová", "Jana", false),
                                         ("Jana Vzorovánová", "Jana Vzorová", false), ("Peter Iný", "Jana Vzorová", false),
                                         ("Jana Mária Vzorová", "Jana Vzorová", false), ("Mgr. Jana Vzorová", "Bc. Jana Vzorová", true),
                                         ("Bc. Jana", "Bc. Jana", false)] {
            let page = Self.layout("", name: shown)
            #expect(((try? MAISStudentReader.ownersPage(page, owner: owner)) != nil) == expected, "\(shown) / \(owner)")
        }
        // The name elsewhere on the page (title, content, attributes) does not count.
        let elsewhere = Data("<title>Jana Vzorová</title><span id=\"loggedIn\"><strong>Peter Iný</strong></span><p>Jana Vzorová</p>".utf8)
        #expect(throws: MAISError.notYourData) { try MAISStudentReader.ownersPage(elsewhere, owner: Self.owner) }
    }

    @Test func subjectCellsAndValues() throws {
        #expect(MAISStudentReader.subject("(KX) Algebra 1 (KX/ALG1/21)") == SchoolSubject(externalID: "code:KX/ALG1/21", name: "Algebra 1"))
        #expect(MAISStudentReader.subject("Matematika (pre informatikov) (KX/M/21)")?.name == "Matematika (pre informatikov)")
        #expect(MAISStudentReader.subject("(KX) Bez kódu")?.externalID == "name:bez kodu")
        #expect(MAISStudentReader.subject("  ") == nil && MAISStudentReader.subject("(KX)") == nil)
        #expect(MAISStudentReader.detailID("ukazHodnotenie(9001); return false;") == "9001")
        #expect(MAISStudentReader.detailID("ukazHodnotenie(90x)") == nil && MAISStudentReader.detailID("odhlas(9001)") == nil)
        #expect(MAISStudentReader.gradeValue("B (1.5)") == 150 && MAISStudentReader.gradeValue("Fx") == 400)
        #expect(MAISStudentReader.gradeValue("F") == nil && MAISStudentReader.gradeValue("1") == nil && MAISStudentReader.gradeValue("") == nil)
        #expect(MAISStudentReader.date("00. 00. 0000") == nil && MAISStudentReader.date("08. 01. 2027") == Fixture.date("2027-01-08"))
        // Credits beyond any count are cut (weight at its maximum); "nan" and empty credits weigh 1.
        let page = Self.grades(term: "5001", rows: ["1e300", "nan", "", "0"].enumerated().map {
            Self.row("(K) P\($0.offset) (K/P\($0.offset))", credits: $0.element, ch: "A (1.0)", id: nil)
        })
        let rows = try MAISStudentReader.gradesPage(page, owner: Self.owner).rows
        let result = MAISStudentReader.result(rows: rows, details: [:], previous: [], today: Self.today)
        #expect(result.grades.map(\.weightHundredths) == [10_000, 100, 100, 1])
        // A table without the known headers (another language, a changed page) is not read.
        let english = String(decoding: Self.winter, as: UTF8.self).replacingOccurrences(of: ">Predmet<", with: ">Subject<")
        #expect(throws: MAISError.pageChanged) { try MAISStudentReader.gradesPage(Data(english.utf8), owner: Self.owner) }
    }

    // MARK: Review 2027-01-02

    /// Terms the run did not read keep their grades: the picker lists four terms, oldest or newest first; the current one and the
    /// two most recent others are read, and a grade of the fourth term (inside the span of dates read) stays.
    @Test(arguments: [false, true]) func termsNotReadKeepTheirGrades(newestFirst: Bool) throws {
        var options = [("4001", "2025/2026 ZS"), ("4002", "2025/2026 LS"), ("5001", "2026/2027 ZS"), ("5002", "2026/2027 LS")]
        if newestFirst { options.reverse() }
        var server = Server.standard
        server.pages["GET mojePredmetyStudia.mais"] = Server.ok("mojePredmetyStudia.mais", Self.grades(term: "5001", rows: [
            Self.row("(KX) Algebra 1 (KX/ALG1/21)", credits: "6", ch: "B (1.5)", id: 9001)], options: options))
        server.pages["POST mojePredmetyStudia.mais oarksId=5002"] = Server.ok("mojePredmetyStudia.mais", Self.grades(term: "5002", rows: [], options: options))
        server.pages["POST mojePredmetyStudia.mais oarksId=4002"] = Server.ok("mojePredmetyStudia.mais", Self.grades(term: "4002", rows: [
            Self.row("(KX) Úvod 2 (KX/UV2/20)", credits: "3", ch: "A (1.0)", id: 9201)], options: options))
        server.pages["POST hodnoteniePredmetuStudia.mais id=9201"] = Server.ok("x", Self.detail(finals: [
            "<tr><td>1</td><td>Skúška</td><td>A</td><td>Riadny</td><td>10. 06. 2026</td><td></td><td></td></tr>"]))
        let old = SchoolGrade(externalID: "code:KX/UV1/20|term:4001|final", subjectID: "code:KX/UV1/20", title: "C", valueHundredths: 200,
                              weightHundredths: 300, date: Fixture.date("2026-09-01"))
        let previous = SchoolSnapshot(source: "mais", scope: "s", name: "M", subjects: [SchoolSubject(externalID: "code:KX/UV1/20", name: "Úvod 1")],
                                      grades: SchoolPart(items: [old], range: LocalDateRange(start: old.date, end: old.date)))
        let result = try Self.run(&server, previous: previous)
        #expect(server.log.filter { $0.hasPrefix("POST mojePredmetyStudia") } == ["POST mojePredmetyStudia.mais oarksId=5002",
                                                                                 "POST mojePredmetyStudia.mais oarksId=4002"])
        let snapshot = result.snapshot(scope: "s", name: "M")
        #expect(snapshot.grades?.range?.contains(old.date) == true)
        #expect(snapshot.grades?.items.contains(old) == true && snapshot.subjects.contains { $0.externalID == "code:KX/UV1/20" })
    }

    /// An export with an event that cannot be read adds and updates what it could read but removes nothing.
    @Test func anExportWithUnreadableEventsRemovesNothing() throws {
        let mixed = Self.calendar([Self.event(778001, "Algebra 1 (KX/ALG1/21)", "20270120T083000", category: "Termín hodnotenia"),
                                   Self.event(778003, "", "20270125T083000", category: "Termín hodnotenia")])
        var server = Server.standard
        server.pages["POST tlacKalendar.mais "] = Server.ok("tlacKalendar.mais", mixed)
        let result = try Self.run(&server)
        #expect(result.exams.map(\.subjectID) == ["code:KX/ALG1/21"] && result.leftOut >= 1)
        #expect(result.examsPart.dates == [])
        var broken = Server.standard
        broken.pages["POST tlacKalendar.mais "] = Server.ok("tlacKalendar.mais", Self.calendar([Self.event(778003, "", "20270125T083000", category: "x")]))
        let none = try Self.run(&broken)
        #expect(none.exams.isEmpty && none.examsPart.dates == [])
        // A clean export is complete.
        var clean = Server.standard
        #expect(try Self.run(&clean).examsPart.dates == nil)
    }

    /// One broken detail page does not stop the refresh: that grade waits; a dead session still ends the run.
    @Test func aBrokenDetailPageOnlyDelaysItsGrade() throws {
        var server = Server.standard
        server.pages["POST hodnoteniePredmetuStudia.mais id=9002"] = MAISResponse(status: 500, url: URL(string: Self.base + "hodnoteniePredmetuStudia.mais")!, body: Data())
        let result = try Self.run(&server)
        #expect(result.waiting == 1 && !result.grades.contains { $0.subjectID == "code:KX/FYZ1/21" })
        #expect(result.grades.contains { $0.subjectID == "code:KX/ALG1/21" })
        var dead = Server.standard
        dead.pages["POST hodnoteniePredmetuStudia.mais id=9002"] = MAISResponse(status: 403, url: URL(string: Self.base + "hodnoteniePredmetuStudia.mais")!, body: Data())
        #expect(throws: MAISError.sessionExpired) { try Self.run(&dead) }
    }

    /// 30,000 rows with as many known grades are read in linear time: 0.4 s for 15,000 here, the quadratic version took 73 s for
    /// 15,000 (about 300 s for 30,000). The limit only catches that, with room for a small busy CI machine.
    @Test func manyRowsAreReadInLinearTime() throws {
        let rows = (0..<30_000).map { n in
            MAISGradeRow(term: "5001", subject: SchoolSubject(externalID: "code:K/\(n)", name: "P\(n)"), credits: 300, letter: "B", value: 150,
                         withoutLetter: false, detailID: nil)
        }
        let previous = rows.map { SchoolGrade(externalID: $0.finalID, subjectID: $0.subject.externalID, title: "B", valueHundredths: 150, date: Self.today) }
        let start = Date()
        let result = MAISStudentReader.result(rows: rows, details: [:], previous: previous, today: Self.today)
        #expect(result.grades.count == 30_000 && result.subjects.count == 30_000)
        #expect(Date().timeIntervalSince(start) < 150)
    }

    /// Canary: the owner's name, page IDs and the session ID never show in the flow's description, mirror or dump.
    @Test func secretsStayOutOfTheFlow() throws {
        var flow = MAISStudentFlow(university: Self.trnava, owner: Self.owner, previous: nil, today: Self.today)
        var server = Server.standard
        var request = try flow.start()
        for _ in 0..<5 {
            guard case .send(let next) = try flow.read(server.answer(request)) else { break }
            request = next
        }
        var dumped = ""
        dump(flow, to: &dumped)
        var access = ""
        dump(flow.access, to: &access)
        for text in [String(describing: flow), String(reflecting: flow), dumped, String(describing: request), access,
                     String(describing: flow.access), String(reflecting: flow.access)] {
            for canary in ["Vzorov", "CANARY", "9001", "5002", "smi", "101"] { #expect(!text.contains(canary), "\(text)") }
        }
    }
}

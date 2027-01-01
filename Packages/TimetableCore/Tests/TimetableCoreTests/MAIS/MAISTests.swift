import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC_MAIS: the public timetable flow, the export reader, the signed-in readers. Pages are cut down from the public
/// portals of 2026-12-31 and anonymised (IDs, groups and names changed); signed-in pages are written by hand.
@Suite("MAIS")
struct MAISTests {
    static let unipo = MAISUniversity.all.first { $0.id == "unipo" }!
    static let portal = URL(string: "https://student.unipo.sk/maisportal/rozvrhy.mais")!
    static let today = Fixture.date("2026-12-31")

    // MARK: Pages

    static func select(_ step: MAISStep, _ options: [(String, String)], selected: String? = nil, multiple: Bool = false,
                       blank: Bool = true) -> String {
        let id = step == .term ? "zvoleneObdobie" : step.field
        let list = options.map { "<option value=\"\($0.0)\" \($0.0 == selected ? "selected" : "")>\($0.1)</option>" }.joined(separator: "\n")
        return """
            <tr><td><label for="\(id)">x</label></td>
            <td><select id="\(id)" name="\(step.field)" onchange="this.form.akcia.value=&#39;\(step.action ?? "")&#39;; this.form.submit();"\(multiple ? " multiple=\"multiple\"" : "")>
            \(blank ? "<option value=\"\">&nbsp;</option>" : "")\(list)</select>\(multiple ? "<input type=\"hidden\" name=\"_\(step.field)\" value=\"1\"/>" : "")</td></tr>
            """
    }

    /// The timetable page; options per picker as the server fills them after each step.
    static func page(faculties: [(String, String)] = [("3", "Fakulta A (FA)"), ("1", "Filozofická fakulta (FF)")], faculty: String? = nil,
                     terms: [(String, String)] = [], term: String? = nil, programmes: [(String, String)] = [], programme: String? = nil,
                     year: String? = nil, groups: [(String, String)] = []) -> Data {
        Data("""
            <!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.0 Strict//EN"><html><head><title>MAIS - Modulárny Akademický Informačný Systém</title>
            <script type="text/javascript"><!-- var root = '/maisportal/'; if (a < b) { document.write("<form>"); } //--></script></head>
            <body><div id="content"><h1>Rozvrhy</h1>
            <form id="mainForm" name="mainForm" action="rozvrhy.mais;jsessionid=0000AAAA" method="post">
             <input id="akcia" name="akcia" type="hidden" value=""/>
             <input id="reportFormat" name="reportFormat" type="hidden" value=""/>
             <table class="filterTable">
              <tr><td colspan="2"><input id="search_student" name="searchRadio" type="radio" value="S" checked="checked"/>
               <input id="search_miestnost" name="searchRadio" type="radio" value="M"/></td></tr>
              <tr><td></td><td><input name="typRadio" type="radio" value="typ_tyzdenny" checked="checked"/>
               <input name="typRadio" type="radio" value="typ_kalendarny"/></td></tr>
            \(select(.faculty, faculties, selected: faculty))
            \(select(.term, terms, selected: term, blank: false))
            \(select(.programme, programmes, selected: programme))
            \(select(.year, [("PRVY", "Prvý"), ("DRUHY", "Druhý")], selected: year))
            \(select(.groups, groups, multiple: true, blank: false))
              <tr><td><select id="zvoleneDetasovanePracovisko" name="zvoleneDetasovanePracoviskoId"><option value="">&nbsp;</option></select></td></tr>
              <tr><td><input id="odosli" name="odosli" type="button" class="button next" value="Odošli">
               <input id="buttonPrintCalendar" name="buttonPrintKalendar" type="button" value="Export do iCal" /></td></tr>
             </table>
            </form></div><div id="footer"><p>Verzia: 26.1215.1 &copy; ITernal, s.r.o.</p></div></body></html>
            """.utf8)
    }

    static func ok(_ body: Data, url: URL = portal) -> MAISResponse { MAISResponse(status: 200, url: url, body: body) }

    static func fields(_ request: MAISRequest) -> [String: [String]] {
        Dictionary(grouping: request.form, by: \.name).mapValues { $0.map(\.value) }
    }

    // MARK: Flow

    @Test func theFlowWalksTheServersPickersAndExports() throws {
        var flow = MAISTimetableFlow(university: Self.unipo)
        let first = try flow.start()
        #expect(first.method == "GET" && first.url == Self.portal)

        guard case .ask(.faculty, let faculties, let selected) = try flow.read(Self.ok(Self.page())) else { Issue.record("faculty"); return }
        #expect(faculties.map(\.value) == ["3", "1"] && faculties[1].label == "Filozofická fakulta (FF)" && selected.isEmpty)
        let facultyPost = try flow.choose(["1"])
        #expect(facultyPost.method == "POST" && facultyPost.url == Self.portal)
        #expect(Self.fields(facultyPost)["akcia"] == ["zmen_fakultu"] && Self.fields(facultyPost)["zvolenaFakultaId"] == ["1"])
        #expect(Self.fields(facultyPost)["searchRadio"] == ["S"] && Self.fields(facultyPost)["odosli"] == nil)
        #expect(facultyPost.headers["Content-Type"]?.hasPrefix("application/x-www-form-urlencoded") == true)
        #expect(String(decoding: facultyPost.body!, as: UTF8.self).contains("akcia=zmen_fakultu"))

        let terms = [("105", "ZS 2026/2027"), ("106", "LS 2026/2027")]
        guard case .ask(.term, let offered, let current) = try flow.read(Self.ok(Self.page(faculty: "1", terms: terms, term: "105")))
        else { Issue.record("term"); return }
        #expect(offered.count == 2 && current == ["105"])
        // The page has the term selected and the programmes listed: choosing it posts once more, then programmes are asked.
        let termPost = try flow.choose(["105"])
        #expect(Self.fields(termPost)["akcia"] == ["zmen_obdobie"])
        let programmes = [("777", "Program X (Bc.)"), ("778", "Program Y (Mgr.)")]
        guard case .ask(.programme, _, _) = try flow.read(Self.ok(Self.page(faculty: "1", terms: terms, term: "105", programmes: programmes)))
        else { Issue.record("programme"); return }
        _ = try flow.choose(["777"])
        guard case .ask(.year, _, _) = try flow.read(Self.ok(Self.page(faculty: "1", terms: terms, term: "105", programmes: programmes,
                                                                        programme: "777"))) else { Issue.record("year"); return }
        _ = try flow.choose(["PRVY"])
        let groups = [("9001", "1 AAA (1 AAA)"), ("9002", "1 BBB (1 BBB)")]
        guard case .ask(.groups, let groupOptions, _) = try flow.read(Self.ok(Self.page(faculty: "1", terms: terms, term: "105",
                                                                                     programmes: programmes, programme: "777", year: "PRVY",
                                                                                     groups: groups))) else { Issue.record("groups"); return }
        #expect(groupOptions.count == 2)
        let export = try flow.choose(["9001", "9002"])
        let values = Self.fields(export)
        #expect(values["akcia"] == ["vytlac_kalendar"] && values["typRadio"] == ["typ_tyzdenny"] && values["searchRadio"] == ["S"])
        #expect(values["zvolenaFakultaId"] == ["1"] && values["zvoleneObdobieId"] == ["105"] && values["zvolenyStudijnyProgramStudiaId"] == ["777"])
        #expect(values["zvolenyRokStudiaPoradie"] == ["PRVY"] && values["zvoleneSkupinyRozvrhovychJednotiekIds"] == ["9001", "9002"])
        #expect(values["_zvoleneSkupinyRozvrhovychJednotiekIds"] == ["1"])

        // 302 to report.htm, then the calendar with the same session.
        guard case .send(let report) = try flow.read(MAISResponse(status: 302, url: Self.portal, location: "report.htm", body: Data()))
        else { Issue.record("report"); return }
        #expect(report.method == "GET" && report.url.absoluteString == "https://student.unipo.sk/maisportal/report.htm")
        guard case .calendar(let data) = try flow.read(Self.ok(Self.unipoExport, url: report.url)) else { Issue.record("calendar"); return }
        #expect(data == Self.unipoExport)
        #expect(flow.choice == MAISChoice(faculty: "1", term: "105", programme: "777", year: "PRVY", groups: ["9001", "9002"]))
    }

    @Test func aSavedChoiceRefreshesWithoutAskingAndStopsWhenAValueIsGone() throws {
        let saved = MAISChoice(faculty: "1", term: "105", programme: "777", year: "PRVY", groups: [])
        var flow = MAISTimetableFlow(university: Self.unipo, choice: saved)
        guard case .send(let post) = try flow.read(Self.ok(Self.page())), Self.fields(post)["zvolenaFakultaId"] == ["1"] else {
            Issue.record("faculty post"); return
        }
        // A new term: the saved term ID is no longer offered.
        #expect(throws: MAISError.choiceGone) { try flow.read(Self.ok(Self.page(faculty: "1", terms: [("200", "ZS 2027/2028")], term: "200"))) }
        #expect(flow.step == .term)

        // One faculty only (AOS): chosen without asking.
        var single = MAISTimetableFlow(university: Self.unipo)
        guard case .send(let auto) = try single.read(Self.ok(Self.page(faculties: [("1", "Akadémia (A)")]))) else { Issue.record("auto"); return }
        #expect(Self.fields(auto)["zvolenaFakultaId"] == ["1"])
        // The server ignores the post and shows the same page again: stop, do not post forever.
        #expect(throws: MAISError.pageChanged) { try single.read(Self.ok(Self.page(faculties: [("1", "Akadémia (A)")]))) }
    }

    @Test func pagesWithoutTheTimetableAndChangedPagesAreTold() throws {
        var flow = MAISTimetableFlow(university: Self.unipo)
        #expect(throws: MAISError.noTimetable) { try flow.read(MAISResponse(status: 404, url: Self.portal, body: Data("Not Found".utf8))) }
        // Trnava and DTI: the timetable address answers with the home page.
        let home = URL(string: "https://student.unipo.sk/maisportal/home.mais;jsessionid=X")!
        #expect(throws: MAISError.noTimetable) { try flow.read(Self.ok(Data("<html><p>Vitajte v MAIS</p></html>".utf8), url: home)) }
        #expect(throws: MAISError.emptyAnswer) { try flow.read(Self.ok(Data())) }
        // A home page at the timetable address (no redirect) is no timetable either.
        #expect(throws: MAISError.noTimetable) { try flow.read(Self.ok(Data("<html><form id=\"loginForm\"><input name=j_username></form></html>".utf8))) }
        #expect(throws: MAISError.unavailable) { try flow.read(MAISResponse(status: 503, url: Self.portal, body: Data("x".utf8))) }
        let renamed = String(decoding: Self.page(), as: UTF8.self).replacingOccurrences(of: "zvolenyRokStudiaPoradie", with: "rocnik")
        #expect(throws: MAISError.pageChanged) { try flow.read(Self.ok(Data(renamed.utf8))) }
        #expect(throws: MAISError.notAllowed) { try flow.read(Self.ok(Self.page(), url: URL(string: "https://evil.example/rozvrhy.mais")!)) }
        #expect(throws: MAISError.notAllowed) { try flow.read(Self.ok(Self.page(), url: URL(string: "http://student.unipo.sk/maisportal/rozvrhy.mais")!)) }
        var trnava = MAISTimetableFlow(university: MAISUniversity.all.first { $0.id == "truni" }!)
        #expect(throws: MAISError.noTimetable) { try trnava.start() }
        // Choosing something that was not offered.
        _ = try flow.read(Self.ok(Self.page()))
        #expect(throws: MAISError.notAllowed) { try flow.choose(["99"]) }
        #expect(throws: MAISError.notAllowed) { try flow.choose(["1", "3"]) }
    }

    @Test func theExportAnswerMustBeACalendarFromThePortal() throws {
        var flow = MAISTimetableFlow(university: Self.unipo, choice: MAISChoice(faculty: "1", term: "105", programme: "777", year: "PRVY", groups: []))
        let ready = Self.page(faculty: "1", terms: [("105", "ZS")], term: "105", programmes: [("777", "P")], programme: "777", year: "PRVY")
        guard case .send = try flow.read(Self.ok(ready)) else { Issue.record("export"); return }
        #expect(throws: MAISError.notAllowed) { try flow.read(MAISResponse(status: 302, url: Self.portal, location: "https://evil.example/x.ics", body: Data())) }
        #expect(throws: MAISError.notACalendar) { try flow.read(Self.ok(Self.page())) }
        #expect(throws: MAISError.emptyAnswer) { try flow.read(Self.ok(Data())) }
    }

    @Test func requestBodiesAreFormEncoded() {
        let request = MAISRequest(method: "POST", url: Self.portal, form: [MAISFormField(name: "a b", value: "Š&=+/x")])
        #expect(String(decoding: request.body!, as: UTF8.self) == "a+b=%C5%A0%26%3D%2B%2Fx")
        #expect(MAISRequest(method: "GET", url: Self.portal).body == nil)
    }

    // MARK: HTML reader

    @Test func theHTMLReaderIsLenientAndBounded() throws {
        let html = Data("""
            <FORM action=x method=POST><!-- <select name=hidden> --><INPUT name=a value='1'><input name="b" type=checkbox checked>
            <input name=c type=checkbox><input type=submit name=s value=go><form name=inner><select name=s1 multiple>
            <option value=1 selected>One &amp; &#x161;&Scaron;&bogus; &#0;<option>Two</option><optgroup label=g><option value="3" selected>Three
            </select><select name=s2><option value="">&nbsp;<option value=z>Z</select><textarea name=t><input name=fake></textarea>
            <table><tr><th colspan=2>Head<td>X<tr><td>1<br>2<td><table><tr><td>inner</table><td>after
            """.utf8)
        let tokens = try #require(HTML.tokens(html))
        let form = try #require(HTML.forms(tokens).first)
        #expect(form.method == "post")
        #expect(form.select("hidden") == nil && form.controls.contains { $0.name == "fake" } == false)
        let s1 = try #require(form.select("s1"))
        #expect(s1.isMultiple && s1.options.map(\.value) == ["1", "Two", "3"] && s1.options[0].label == "One & šŠ&bogus; \u{FFFD}")
        #expect(form.submission().map { "\($0.name)=\($0.value)" } == ["a=1", "b=on", "s1=1", "s1=3", "s2="])
        #expect(form.submission(["s2": ["z"], "new": ["n"]]).map(\.name) == ["a", "b", "s1", "s1", "s2", "new"])
        let tables = try #require(HTML.tables(tokens))
        #expect(tables.contains([["inner"]]))
        #expect(tables.contains([["Head", "", "X"], ["1 2", "", "after"]]))

        // Hostile: unclosed comment, script, quotes and tags; deep nesting; a huge attribute.
        for hostile in ["<!-- never closed <form>", "<script>while(1){} <form>", "<input value=\"never closed", "<<<<>>>></></ >",
                        String(repeating: "<table><tr><td>", count: 20_000), "<a " + String(repeating: "x=1 ", count: 100_000) + ">",
                        String(repeating: "&amp;", count: 100_000)] {
            #expect(HTML.tokens(Data(hostile.utf8)) != nil)
        }
        #expect(HTML.tokens(Data(count: HTML.maxBytes + 1)) == nil)
    }

    // MARK: Exports

    /// UNIPO shape, anonymised: groups in DESCRIPTION, a teacher, a holiday cut out by EXDATE.
    static let unipoExport = Data("""
        BEGIN:VCALENDAR\r
        PRODID://Univerzita//sk\r
        VERSION:2.0\r
        X-WR-TIMEZONE:Europe/Bratislava\r
        X-WR-CALNAME:Kalendár študijných udalostí ZS 2026/2027\r
        BEGIN:VEVENT\r
        UID:1798723141730-1\r
        SUMMARY:Jazykové kompetencie 1 (1XX/KJK1/22) - Seminár\r
        DESCRIPTION:2. skupina\r
        CATEGORIES:Rozvrh\r
        LOCATION:Ulica 1\\, 101 Xx (101 Xx)\r
        DTSTART:20260921T080000\r
        DTEND:20260921T094000\r
        RRULE:FREQ=WEEKLY;WKST=MO;UNTIL=20261214T094000;BYDAY=MO\r
        END:VEVENT\r
        BEGIN:VEVENT\r
        UID:1798723141762-1\r
        SUMMARY:Úvod do štúdií (1XX/KUS/22) - Seminár\r
        DESCRIPTION:1. skupina\r
        LOCATION:Ulica 1\\, 102 Xx (102 Xx)\r
        DTSTART:20260922T104000\r
        DTEND:20260922T112500\r
        RRULE:FREQ=WEEKLY;WKST=TU;UNTIL=20261215T112500;BYDAY=TU\r
        END:VEVENT\r
        BEGIN:VEVENT\r
        UID:1798723141778-1\r
        SUMMARY:Informačné technológie 1 (9XX/IT1/22) - Cvičenie laboratórne\r
        DESCRIPTION:Ing. Jana Vzorová\\, PhD.\r
        LOCATION:Ulica 15\\, E1 PC (E1 PC)\r
        DTSTART:20260922T155500\r
        DTEND:20260922T173000\r
        RRULE:FREQ=WEEKLY;WKST=TU;UNTIL=20270511T173000;BYDAY=TU\r
        EXDATE:20261222T155500,20261229T155500,20270105T155500\r
        END:VEVENT\r
        BEGIN:VEVENT\r
        UID:1798723141790-1\r
        SUMMARY:Psychológia (BXX D 11 PP 4)\\, Psychológia (BYY D 11 PP 4) - Prednáška\r
        LOCATION:Neuvedená 0\\, Centrum: Polygón (MVC-1)\r
        DTSTART:20260917T110000\r
        DTEND:20260917T123500\r
        RRULE:FREQ=WEEKLY;WKST=TH;UNTIL=20261126T123500;BYDAY=TH\r
        EXDATE:20260924T110000,20261008T110000,20261022T110000,20261105T110000,20261119T110000\r
        END:VEVENT\r
        END:VCALENDAR\r

        """.utf8)

    /// AOS shape, anonymised: single dates, groups and topic in SUMMARY, letter types, a test.
    static func aosExport(uid: String) -> Data {
        func event(_ n: Int, _ summary: String, _ day: String, _ from: String, _ to: String, room: String) -> String {
            "BEGIN:VEVENT\r\nDTSTART:\(day)T\(from)00\r\nDTEND:\(day)T\(to)00\r\nUID:\(uid)-\(n)\r\nSUMMARY:\(summary)\r\nCATEGORIES:Rozvrh\r\n"
                + "LOCATION:\(room)\r\nRRULE:FREQ=WEEKLY;WKST=TH;UNTIL=\(day)T\(to)00;BYDAY=TH\r\nEND:VEVENT\r\n"
        }
        let body = [
            event(1, "Taktika\\, 6/1\\,2 G11cX\\, G11aX\\, G11bX - C", "20270107", "0800", "1115", room: "R101"),
            event(2, "Taktika\\, 6/3 G11cX\\, G11aX\\, G11bX - C", "20270114", "0800", "1115", room: "R101"),
            event(3, "Taktika\\, 6/4 G11aX - C", "20270121", "0800", "1115", room: "R101"),
            event(4, "Telesná výchova I\\, 1/14 G14aY - C", "20270114", "1130", "1300", room: "Telocvičňa X"),
            event(5, "Anglický jazyk I\\, Priebežný test 2 G11cX\\, G11aX - P", "20270115", "0945", "1115", room: "R102"),
            // The chosen group after character 100 of the title.
            event(6, "Taktika\\, 6/5 " + (20..<50).map { "G\($0)aX" }.joined(separator: "\\, ") + "\\, G11aX - C", "20270128", "0800", "1115", room: "R101"),
            event(7, "Riadna dovolenka G11aX\\, G14aY - PZ", "20270129", "0800", "1500", room: "R101"),
            event(8, "Matematika I\\, Príprava na test G11aX - C", "20270113", "0800", "0930", room: "R103"),
            // No " - type" (MAIS always sends one): the groups still decide.
            event(9, "Strelba G11bX\\, G11cX", "20270112", "0800", "0930", room: "R104"),
        ].joined()
        return Data(("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nX-WR-TIMEZONE:Europe/Bratislava\r\n" + body + "END:VCALENDAR\r\n").utf8)
    }

    @Test func mAISTitlesPlacesAndGroupsAreRead() throws {
        let calendar = try MAISCalendar.read(Self.unipoExport)
        #expect(calendar.groups == ["1. skupina", "2. skupina"])
        let choice = MAISChoice(faculty: "1", term: "105", programme: "777", year: "PRVY", groups: [], fileGroups: ["2. skupina"])
        #expect(MAISCalendar.groups(calendar, choice: choice) == MAISGroupLevels(studyGroups: [], subgroups: ["1. skupina", "2. skupina"]))
        let result = try MAISCalendar.snapshot(calendar, university: Self.unipo, choice: choice, connection: "C-1", name: "Program X, 1.",
                                               today: Self.today)
        let snapshot = result.snapshot
        #expect(snapshot.source == "mais" && snapshot.scope == "unipo|C-1|term:105")
        #expect(snapshot.subjects.map { "\($0.externalID) \($0.name)" } == [
            "code:9XX/IT1/22 Informačné technológie 1", "code:1XX/KJK1/22 Jazykové kompetencie 1", "code:BXX D 11 PP 4 Psychológia",
        ])
        let lessons = snapshot.timetable!.lessons
        let it = lessons.filter { $0.subjectID == "code:9XX/IT1/22" }
        #expect(it.count == 2 && it.allSatisfy { $0.lessonType == .lab && $0.room == "E1 PC" && $0.building == "Ulica 15" })
        #expect(it.first?.teacher == "Ing. Jana Vzorová, PhD.")
        let psychology = try #require(lessons.first { $0.subjectID == "code:BXX D 11 PP 4" })
        #expect(psychology.lessonType == .lecture && psychology.room == "MVC-1" && psychology.building == nil)
        #expect(psychology.cycleWeeks != nil && snapshot.timetable?.weekCycle != nil)
        #expect(result.otherGroups == 1)
    }

    @Test func aOSGroupsTopicsAndTestsAreRead() throws {
        let calendar = try MAISCalendar.read(Self.aosExport(uid: "1798723144509"))
        let choice = MAISChoice(faculty: "1", term: "2086016", programme: "2142913", year: "PRVY", groups: [], fileGroups: ["G11aX"])
        let levels = MAISCalendar.groups(calendar, choice: choice)
        #expect(levels.subgroups.isEmpty && levels.studyGroups.count == 34 && levels.studyGroups.contains("G49aX") && levels.studyGroups.contains("G11bX"))
        let aos = MAISUniversity.all.first { $0.id == "aos" }!
        let result = try MAISCalendar.snapshot(calendar, university: aos, choice: choice, connection: "C-2", name: "A", today: Self.today)
        let snapshot = result.snapshot
        // Topics differ every week, the lesson is the same: one weekly run; the leave is no lesson; another group's "Strelba" is out.
        #expect(Set(snapshot.timetable!.lessons.map { "\($0.subjectID) \($0.lessonType?.rawValue ?? "-") \($0.validity!.start)…\($0.validity!.end)" }) == [
            "name:taktika tutorial 2027-01-07…2027-01-28", "name:matematika i tutorial 2027-01-13…2027-01-13",
        ])
        #expect(result.otherGroups == 2)
        #expect(snapshot.exams?.items.map { "\($0.date) \($0.kind.rawValue) \($0.title) \($0.subjectID ?? "")" } == [
            "2027-01-15 test Priebežný test 2 name:anglicky jazyk i",
        ])
        #expect(MAISCalendar.describe(ICSEventText(summary: "Dejiny, poznámka bez skupiny - P"))?.groups == [])
        func read(_ summary: String) -> String {
            guard let info = MAISCalendar.describe(ICSEventText(summary: summary)) else { return "nil" }
            return "\(info.subject) | \(info.lessonType?.rawValue ?? "-") | \(info.groups.joined(separator: ",")) | \(info.exam?.rawValue ?? "-")"
        }
        #expect(read("Konzultácie a samoštúdium G11aX - C") == "Konzultácie a samoštúdium | tutorial | G11aX | -")
        #expect(read("Riadna dovolenka G11cX, G14aY - PZ") == "Riadna dovolenka | - | G11cX,G14aY | -")
        #expect(read("Telesná výchova I-IX (opakovaný predmet) G14bY, G23Z - C") == "Telesná výchova I-IX (opakovaný predmet) | tutorial | G14bY,G23Z | -")
        #expect(read("Zamestnanie, Týždeň vedy G14bY, G23Z - Proj") == "Zamestnanie | - | G14bY,G23Z | -")
        #expect(read("Anglický jazyk I, Vstupný test G11cX - C") == "Anglický jazyk I | tutorial | G11cX | test")
        #expect(read("Diskrétna matematika (2619611) - Cvičenie numerické") == "Diskrétna matematika | tutorial |  | -")
        #expect(read("Fyzika - Úvod") == "Fyzika - Úvod | - |  | -")
        #expect(read("Základy služby PZ (Z6 ) - Odborná prax") == "Základy služby PZ | - |  | -")
        #expect(read("Ruský jazyk 1 (AJXb) (9XX/RJ1/22) - Seminár") == "Ruský jazyk 1 | seminar |  | -")
        #expect(read("Matematika (pre informatikov) (123) - Prednáška") == "Matematika (pre informatikov) | lecture |  | -")
        #expect(read("Matematika I (123) - Príprava na test") == "Matematika I | - |  | -")
        #expect(read("Strelba G11bX, G11cX") == "Strelba | - | G11bX,G11cX | -")
        // shortcut: in the AOS shape a subject name with a comma keeps only its first part ("Matematika, štatistika" → "Matematika");
        // upgrade when a real export shows such a name.
        #expect(read("Matematika, štatistika G - P") == "Matematika | lecture |  | -")
        #expect(MAISCalendar.isLeave(ICSEventInfo(subject: "Riadna dovolenka")) && !MAISCalendar.isLeave(ICSEventInfo(subject: "Dovolenka a regenerácia")))
        #expect(read("  ") == "nil")
    }

    /// Property: the same export twice, with new UIDs (MAIS makes them from the time) and the events in another order, is the
    /// same snapshot, and applying it again changes nothing.
    @Test func theSameExportTwiceChangesNothing() throws {
        let aos = MAISUniversity.all.first { $0.id == "aos" }!
        let choice = MAISChoice(faculty: "1", term: "2", programme: "3", year: "PRVY", groups: [], fileGroups: ["G11aX"])
        var random = TestRNG(seed: 0xA05)
        for round in 0..<10 {
            func shuffled(_ data: Data) -> Data {
                let text = String(decoding: data, as: UTF8.self)
                let parts = text.components(separatedBy: "BEGIN:VEVENT\r\n")
                let events = parts.dropFirst().map { $0.replacingOccurrences(of: "END:VCALENDAR\r\n", with: "") }.shuffled(using: &random)
                return Data((parts[0] + events.map { "BEGIN:VEVENT\r\n" + $0 }.joined() + "END:VCALENDAR\r\n").utf8)
            }
            let one = try MAISCalendar.snapshot(MAISCalendar.read(Self.aosExport(uid: "1798\(round)")), university: aos, choice: choice, connection: "C-3",
                                                name: "A", today: Self.today).snapshot
            let two = try MAISCalendar.snapshot(MAISCalendar.read(shuffled(Self.aosExport(uid: "2798\(round)"))), university: aos,
                                                choice: choice, connection: "C-3", name: "A", today: Self.today).snapshot
            #expect(one == two)
            let (database, _) = try ICSSchoolCalendarTests.apply(one, previous: nil, to: SchoolSyncPlannerTests.empty)
            let (_, again) = try ICSSchoolCalendarTests.apply(two, previous: one, to: database)
            #expect(again.isEmpty)
        }
    }

    @Test func emptyDamagedAndWrongExportsAreTold() {
        #expect(throws: MAISError.emptyTimetable) {
            try MAISCalendar.read(Data("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nX-WR-CALNAME:Kalendár\r\nEND:VCALENDAR\r\n".utf8))
        }
        #expect(throws: MAISError.notACalendar) { try MAISCalendar.read(Self.page()) }
        #expect(throws: MAISError.emptyAnswer) { try MAISCalendar.read(Data()) }
        #expect(throws: MAISError.damaged) { try MAISCalendar.read(Data("\u{FEFF}  BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\n".utf8)) }
        #expect(MAISCalendar.isCalendar(Data("\u{FEFF}\r\n begin:vcalendar".utf8)))
    }

    // MARK: Signed in

    static let trnava = MAISUniversity.all.first { $0.id == "truni" }!

    @Test func onlyListedPagesAreRequested() throws {
        let access = MAISStudentAccess(university: Self.trnava)
        let home = try access.request(.home)
        #expect(home.method == "GET" && home.url.absoluteString == "https://student.truni.sk/student/home.mais")
        #expect(throws: MAISError.notSupportedYet) { try access.request(.grades) }
        #expect(Self.trnava.signInPage?.absoluteString == "https://student.truni.sk/student/login.mais")
        for refused in ["https://student.truni.sk/student/terminy.mais?akcia=prihlas&id=1", "https://student.truni.sk/student/odhlas.mais",
                        "https://student.truni.sk/student/home.mais?smi=0", "http://student.truni.sk/student/home.mais",
                        "https://evil.example/student/home.mais", "https://student.truni.sk/student/../pedagog/home.mais",
                        "https://student.truni.sk/student/home.mais;jsessionid=1", "https://student.truni.sk:8443/student/home.mais",
                        "https://user@student.truni.sk/student/home.mais", "https://student.truni.sk/student/logout"] {
            #expect(!access.allows(URL(string: refused)!), "\(refused)")
        }
        #expect(throws: MAISError.notAllowed) {
            try access.check(MAISRequest(method: "POST", url: home.url, form: [MAISFormField(name: "akcia", value: "prihlas")]))
        }
        #expect(throws: MAISError.notSupportedYet) { try MAISStudentAccess(university: MAISUniversity.all.first { $0.id == "aos" }!).request(.home) }
    }

    @Test func aDeadSessionIsSeen() throws {
        let access = MAISStudentAccess(university: Self.trnava)
        let home = URL(string: "https://student.truni.sk/student/home.mais")!
        let login = Data("<form id=\"loginForm\" action=\"/student/login/authenticate.mais\" method=\"post\"><input name=\"j_password\" type=\"password\"></form>".utf8)
        #expect(throws: MAISError.sessionExpired) { try access.check(MAISResponse(status: 200, url: home, body: login)) }
        #expect(throws: MAISError.sessionExpired) {
            try access.check(MAISResponse(status: 200, url: URL(string: "https://student.truni.sk/student/login.mais")!, body: Data()))
        }
        #expect(throws: MAISError.sessionExpired) { try access.check(MAISResponse(status: 302, url: home, location: "/student/login.mais", body: Data())) }
        #expect(throws: MAISError.sessionExpired) { try access.check(MAISResponse(status: 403, url: home, body: Data())) }
        #expect(throws: MAISError.notAllowed) { try access.check(MAISResponse(status: 200, url: URL(string: "https://evil.example/")!, body: Data())) }
        try access.check(MAISResponse(status: 200, url: home, body: Data("<h1>Vitajte</h1>".utf8)))
    }

    @Test func gradesAreReadByHeaderNamesWithTheLetterRule() throws {
        let slovak = Data("""
            <div class="user">Prihlásený: <b>Jana Vzorová</b> (Študent)</div><table class="grid"><tr><td>Menu</td></tr></table>
            <table class="grid"><thead><tr><th>Kód predmetu</th><th>Názov predmetu</th><th>Kredity</th><th>Hodnotenie</th><th>Dátum hodnotenia</th></tr></thead>
            <tr><td>KX/ALG1</td><td>Algebra 1</td><td>6</td><td>B (veľmi dobre)</td><td>20.01.2027</td></tr>
            <tr><td>KX/FYZ</td><td>Fyzika</td><td>5,5</td><td>FX</td><td>21. 1. 2027 10:00</td></tr>
            <tr><td>KX/TV</td><td>Telesná výchova</td><td>1</td><td>absolvoval</td><td>22.01.2027</td></tr>
            <tr><td>KX/DEJ</td><td>Dejiny</td><td>3</td><td></td><td></td></tr>
            <tr><th>Kód predmetu</th><th>Názov predmetu</th><th>Kredity</th><th>Hodnotenie</th><th>Dátum hodnotenia</th></tr>
            <tr><td>KX/CHE</td><td>Chémia</td><td>0</td><td>a</td><td>2027-01-25</td></tr>
            </table>
            """.utf8)
        let result = try MAISStudentReader.grades(fromPage: slovak, owner: "Jana Vzorová")
        #expect(result.grades.map { "\($0.subjectID) \($0.title) \($0.valueHundredths) \($0.weightHundredths) \($0.date)" } == [
            "code:KX/ALG1 B 150 600 2027-01-20", "code:KX/FYZ FX 400 550 2027-01-21", "code:KX/CHE A 100 1 2027-01-25",
        ])
        #expect(result.leftOut == 1 && result.texts.map(\.key) == ["mais.notice.leftOut"])
        #expect(result.subjects.map(\.name) == ["Algebra 1", "Chémia", "Fyzika"])

        let english = Data("<p>Student: Jana Vzorova</p><table><tr><td>Course</td><td>Grade</td><td>Date</td><td>Credits</td></tr><tr><td>Algebra</td><td>E</td><td>1.2.2027</td><td></td></tr></table>".utf8)
        #expect(try MAISStudentReader.grades(fromPage: english, owner: "jana vzorová").grades.map { "\($0.subjectID) \($0.valueHundredths) \($0.weightHundredths)" }
                == ["name:algebra 300 100"])
        #expect(throws: MAISError.notSupportedYet) { try MAISStudentReader.grades(fromPage: Data("<p>Jana Vzorová</p><table><tr><td>Predmet</td></tr></table>".utf8), owner: "Jana Vzorová") }
        // Nobody named, or somebody else: refused before any row is read.
        #expect(throws: MAISError.notYourData) { try MAISStudentReader.grades(fromPage: english, owner: "Peter Iný") }
        #expect(throws: MAISError.notYourData) { try MAISStudentReader.grades(fromPage: english, owner: "Jana") }
        #expect(throws: MAISError.notYourData) { try MAISStudentReader.grades(fromPage: Data("<table title=\"Jana Vzorová\"><tr><td>Course</td><td>Grade</td></tr></table>".utf8), owner: "Jana Vzorová") }
        #expect(throws: MAISError.notYourData) { try MAISStudentReader.grades(fromPage: english, owner: " ") }
        #expect(result.gradesPart?.range == LocalDateRange(start: Fixture.date("2027-01-20"), end: Fixture.date("2027-01-25")))
        #expect(MAISStudentResult(subjects: [], grades: [], exams: [], leftOut: 0).gradesPart == nil)
        #expect(MAISStudentReader.gradeValue("Fx") == 400 && MAISStudentReader.gradeValue("F") == nil && MAISStudentReader.gradeValue("1") == nil)
    }

    /// Credits beyond any count ("1e300") are cut to 1000 (the weight to its maximum), never a crash; "nan", "inf" and "-inf" are
    /// no numbers, so the weight is the default one, as for empty credits (the Kotlin twin reads them the same way).
    @Test func hugeAndNonNumberCreditsNeverCrash() throws {
        let rows = ["1e300", "nan", "inf", "-inf", ""].enumerated().map {
            "<tr><td>KX/P\($0.offset)</td><td>Predmet \($0.offset)</td><td>\($0.element)</td><td>A</td><td>20.01.2027</td></tr>"
        }
        let page = Data(("<div>Prihlásený: <b>Jana Vzorová</b></div><table><tr><th>Kód predmetu</th><th>Názov predmetu</th><th>Kredity</th>"
            + "<th>Hodnotenie</th><th>Dátum hodnotenia</th></tr>" + rows.joined() + "</table>").utf8)
        let result = try MAISStudentReader.grades(fromPage: page, owner: "Jana Vzorová")
        #expect(result.grades.map { "\($0.subjectID) \($0.weightHundredths)" }
                == ["code:KX/P0 10000", "code:KX/P1 100", "code:KX/P2 100", "code:KX/P3 100", "code:KX/P4 100"])
        #expect(result.leftOut == 0)
    }

    @Test func examDatesAreReadByHeaderNames() throws {
        let page = Data("""
            <h2>Termíny: Jana Vzorová</h2><table><tr><th>Predmet</th><th>Typ termínu</th><th>Dátum a čas</th><th>Miestnosť</th><th>Akcia</th></tr>
            <tr><td>Algebra 1</td><td>Riadny termín skúšky</td><td>27.01.2027 08:30</td><td>A-101</td><td><a href="terminy.mais?akcia=prihlas">Prihlás</a></td></tr>
            <tr><td>Fyzika</td><td>Písomka</td><td>neurčený</td><td></td><td></td></tr>
            <tr><td>Algebra 1</td><td>Riadny termín skúšky</td><td>27.01.2027 08:30</td><td>A-101</td><td></td></tr>
            </table>
            """.utf8)
        let result = try MAISStudentReader.exams(fromPage: page, owner: "Jana Vzorová")
        #expect(result.exams.map { "\($0.date) \($0.kind.rawValue) \($0.title) \($0.notes ?? "-")" } == [
            "2027-01-27 final Riadny termín skúšky 08:30 · A-101",
        ])
        #expect(result.leftOut == 1)
    }

    /// Canary: session IDs, cookies and student numbers never show in descriptions, dumps or mirrors.
    @Test func secretsStayOutOfDescriptionsAndDumps() throws {
        let canary = "CANARY0123456789"
        let url = URL(string: "https://student.unipo.sk/maisportal/rozvrhy.mais;jsessionid=\(canary)?x=\(canary)")!
        let request = MAISRequest(method: "POST", url: url, headers: ["Cookie": "JSESSIONID=\(canary)"], form: [MAISFormField(name: "a", value: canary)])
        let response = MAISResponse(status: 200, url: url, location: "report.htm;jsessionid=\(canary)", body: Data("Študent \(canary)".utf8))
        let page = String(decoding: Self.page(), as: UTF8.self)
            .replacingOccurrences(of: "<input id=\"akcia\"", with: "<input name=\"token\" type=\"hidden\" value=\"\(canary)\"/><input id=\"akcia\"")
            .replacingOccurrences(of: "jsessionid=0000AAAA", with: "jsessionid=\(canary)")
        var flow = MAISTimetableFlow(university: Self.unipo)
        _ = try flow.read(Self.ok(Data(page.utf8), url: url))
        let grades = try MAISStudentReader.grades(fromPage: Data("""
            <p>Jana Vzorová, študentské číslo \(canary)</p><table><tr><td>Predmet</td><td>Známka</td><td>Dátum</td></tr>
            <tr><td>Algebra</td><td>A</td><td>1.2.2027</td></tr></table>
            """.utf8), owner: "Jana Vzorová")
        for value in [request, response, flow, grades] as [Any] {
            var dumped = ""
            dump(value, to: &dumped)
            let texts = [String(describing: value), String(reflecting: value), dumped,
                         Mirror(reflecting: value).children.map { String(describing: $0.value) }.joined()]
            for text in texts { #expect(!text.contains(canary), "\(type(of: value)): \(text)") }
        }
    }

    // MARK: Review fixes

    @Test func twoGroupLevelsAreChosenSeparately() throws {
        func event(_ n: Int, _ summary: String, _ day: String, sub: String? = nil) -> String {
            "BEGIN:VEVENT\r\nDTSTART:\(day)T080000\r\nDTEND:\(day)T090000\r\nUID:u\(n)\r\nSUMMARY:\(summary)\r\n"
                + (sub.map { "DESCRIPTION:\($0)\r\n" } ?? "") + "END:VEVENT\r\n"
        }
        let data = Data(("BEGIN:VCALENDAR\r\nVERSION:2.0\r\n" + [
            event(1, "Jazyk\\, 1/1 G11aX\\, G11bX - C", "20270111", sub: "1. skupina"),
            event(2, "Jazyk\\, 1/1 G11aX\\, G11bX - C", "20270112", sub: "2. skupina"),
            event(3, "Taktika\\, 1/1 G11bX - C", "20270113"),
            event(4, "Prednáška pre všetkých - P", "20270114"),
        ].joined() + "END:VCALENDAR\r\n").utf8)
        let calendar = try MAISCalendar.read(data)
        let aos = MAISUniversity.all.first { $0.id == "aos" }!
        func run(_ groups: [String]?, portal: [String] = []) throws -> [String] {
            let choice = MAISChoice(term: "T", groups: portal, fileGroups: groups)
            return try MAISCalendar.snapshot(calendar, university: aos, choice: choice, connection: "C", name: "n", today: Self.today)
                .snapshot.timetable!.lessons.map { $0.validity!.start.isoString }.sorted()
        }
        #expect(MAISCalendar.groups(calendar, choice: MAISChoice()) == MAISGroupLevels(studyGroups: ["G11aX", "G11bX"],
                                                                                      subgroups: ["1. skupina", "2. skupina"]))
        #expect(try run(["G11aX", "2. skupina"]) == ["2027-01-12", "2027-01-14"])
        #expect(try run(["G11bX", "1. skupina"]) == ["2027-01-11", "2027-01-13", "2027-01-14"])
        #expect(throws: MAISError.groupNeeded) { try run(["G11aX"]) }
        #expect(throws: MAISError.groupNeeded) { try run(nil) }
        #expect(throws: MAISError.choiceGone) { try run(["G11aX", "3. skupina"]) }
        // The portal exported only the chosen groups: the titles are not filtered again.
        #expect(MAISCalendar.groups(calendar, choice: MAISChoice(groups: ["9001"])).studyGroups.isEmpty)
        #expect(try run(["1. skupina"], portal: ["9001"]) == ["2027-01-11", "2027-01-13", "2027-01-14"])
    }

    @Test func redirectsAndRequestsAreBounded() throws {
        func ready() throws -> MAISTimetableFlow {
            var flow = MAISTimetableFlow(university: Self.unipo, choice: MAISChoice(faculty: "1", term: "105", programme: "777", year: "PRVY", groups: []))
            _ = try flow.start()
            let page = Self.page(faculty: "1", terms: [("105", "ZS")], term: "105", programmes: [("777", "P")], programme: "777", year: "PRVY")
            guard case .send = try flow.read(Self.ok(page)) else { throw MAISError.pageChanged }
            return flow
        }
        for location in ["/student/terminy.mais?akcia=prihlas", "/maisportal/../student/x", "report.htm;jsessionid=1", "report.htm#x",
                         "https://student.unipo.sk:8443/maisportal/report.htm", "/maisportalX/report.htm", "report.htm?x=1",
                         "%2e%2e/student/home.mais", "rep%6Frt.htm", "a/report.htm"] {
            var flow = try ready()
            #expect(throws: MAISError.notAllowed, "\(location)") {
                try flow.read(MAISResponse(status: 302, url: Self.portal, location: location, body: Data()))
            }
        }
        var flow = try ready()
        for _ in 0..<3 {
            guard case .send = try flow.read(MAISResponse(status: 302, url: Self.portal, location: "report.htm", body: Data())) else {
                Issue.record("redirect"); return
            }
        }
        #expect(throws: MAISError.pageChanged) { try flow.read(MAISResponse(status: 302, url: Self.portal, location: "report.htm", body: Data())) }

        // At most `maxRequests` requests per run, whatever the pages do.
        var busy = MAISTimetableFlow(university: Self.unipo)
        for _ in 0..<MAISTimetableFlow.maxRequests { _ = try busy.start() }
        #expect(throws: MAISError.pageChanged) { try busy.start() }
    }

    @Test func readerDetailsFromTheReview() throws {
        // Disabled fields are not sent; the page title is no page text.
        let html = Data("<title>Jana Vzorová</title><form><input name=a value=1><select name=x disabled><option value=b selected>b</select></form>".utf8)
        let tokens = try #require(HTML.tokens(html))
        #expect(HTML.forms(tokens).first?.submission().map(\.name) == ["a"])
        #expect(!tokens.contains(.text("Jana Vzorová")))
        // A page cut by the token limit is not read at all.
        #expect(HTML.tokens(Data(String(repeating: "<b>", count: HTML.maxTokens + 1).utf8)) == nil)
        let huge = Data(("<p>Jana Vzorová</p><table><tr><th>Predmet</th><th>Hodnotenie</th><th>Dátum</th></tr><tr>"
            + String(repeating: "<td>x", count: HTML.maxCells + 10)).utf8)
        #expect(HTML.tables(try #require(HTML.tokens(huge))) == nil)
        #expect(throws: MAISError.tooLarge) { try MAISStudentReader.grades(fromPage: huge, owner: "Jana Vzorová") }

        func grades(_ head: String, owner: String) -> Bool {
            (try? MAISStudentReader.grades(fromPage: Data("\(head)<table><tr><th>Predmet</th><th>Hodnotenie</th><th>Dátum</th></tr><tr><td>Mat</td><td>A</td><td>15.01.2027</td></tr></table>".utf8),
                                           owner: owner)) != nil
        }
        #expect(grades("<div>Prihlásený: Novák Ján</div>", owner: "Ján Novák"))
        #expect(grades("<div>J&aacute;n Nov&aacute;k</div>", owner: "Ján Novák"))
        #expect(!grades("<title>Ján Novák</title>", owner: "Ján Novák"))
        #expect(!grades("<div>Ján Nováková</div>", owner: "Ján Novák"))
        #expect(!grades("<input value='Ján Novák'>", owner: "Ján Novák"))
        #expect(MAISStudentReader.date("15.01.27") == nil && MAISStudentReader.date("15.01.2101") == nil)
        #expect(MAISStudentReader.date("15.01.2027 08:00") == Fixture.date("2027-01-15"))
        #expect(MAISCalendar.describe(ICSEventText(summary: "Algebra, Príprava na test G11aX - C"))?.exam == nil)
        #expect(MAISCalendar.describe(ICSEventText(summary: "Algebra, Konzultácia ku kolokviu G11aX - C"))?.exam == nil)
    }

    @Test func everyKeyIsInTheCatalog() throws {
        let data = try Data(contentsOf: RepositoryFile.url("Resources/Localizable.xcstrings"))
        let strings = try #require((try JSONSerialization.jsonObject(with: data) as? [String: Any])?["strings"] as? [String: Any])
        for key in MAISL10n.allKeys { #expect(strings[key] != nil, "\(key) missing") }
        #expect(Set(MAISL10n.allKeys).count == MAISL10n.allKeys.count)
    }
}

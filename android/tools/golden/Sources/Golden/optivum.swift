// optivum.json: Optivum (SCHOOL_SYNC_OPTIVUM) as the Swift core reads it. Sections whose key holds the input, each a list of lines as in
// main.swift: "bytes|<charset>" (0x80…0xFF, one line each), "address|<text>", "owns|<school>|<address>" (owned, may follow),
// "outcome|<school>|<status>|<location>" ("-" = no location), "request|<school>|<number>", "href|<text>", "date|<text>", "split|<text>",
// "school|<JSON>", "entry|<JSON>", "selection|<JSON>" (stored values), "named|<class>" (in the fixture list), "answer|<Base64>" (a page read as a
// list and as a class page), "fixture|<name>", "days|<today>" (the fixture class connected that day) and "fuzz|<Base64>" (random pages).
import Foundation
@testable import TimetableCore
import TimetableUI

private let folder = fixtures.appending(path: "optivum")
private let schools = ["plan.example", "https://plan.example:8443/plan/", "https://plan.example/plany/", "https://185.12.34.56/a~b/"]

private func read(_ body: () throws -> [String]) -> [String] {
    do { return try body() } catch let error as OptivumError { return ["E|" + error.rawValue] } catch let error as SchoolSyncError {
        return ["E|sync." + error.rawValue]
    } catch { return ["E|" + (error is DecodingError ? "decoding" : "\(error)")] }
}

/// Tells "no value" from "".
private func given(_ text: String?) -> String? { text.map { "=" + $0 } }

private func lines(_ list: OptivumClassList) -> [String] { list.classes.map { line("C", $0.number, $0.name) } }

private func lines(_ page: OptivumClassPage) -> [String] {
    [line("P", page.className, page.days.map { "\($0.rawValue)" }, page.validFrom, given(page.validityText), page.generated, page.unreadable)]
        + page.rows.map { line("H", $0.label, $0.start, $0.end) }
        + page.cells.flatMap { cell in
            cell.lessons.map { line("L", cell.weekday.rawValue, cell.row, cell.span, $0.subject, given($0.group), given($0.code), given($0.teacher), given($0.room)) }
        }
}

/// Divisions, then the snapshot and the plan of a new connection (whole when `isFull`, else its SHA-256) for the first and the last group of every subject,
/// none of them, and a selection without answers.
private func lines(_ timetable: OptivumTimetable, today: LocalDate, isFull: Bool) throws -> [String] {
    let school = try OptivumSchool(address: schools[1])
    var out = timetable.divisions.map { line("G", $0.key, $0.groups) }
    for pick in 0..<4 {
        var selection = OptivumTimetable.Selection(className: " " + timetable.page.className + "  ")
        for division in timetable.divisions where pick < 3 { selection.groups[division.key] = pick == 0 ? division.groups[0] : pick == 1 ? division.groups.last! : "" }
        out += read {
            let (snapshot, leftOut) = try timetable.snapshot(school: school, selection: selection)
            let id = SchoolSyncPlanner.timetableID(source: snapshot.source, scope: snapshot.scope)
            return [line("L", leftOut.unplaced, leftOut.sharedPeriod, leftOut.total), "S|" + (try compact(tree(snapshot)))] + read {
                let plan = try compact(tree(SchoolSyncPlanner.plan(previous: nil, current: snapshot, database: DatabaseMutation.emptyBase, timetableID: id, today: today)))
                return ["K|" + (isFull ? plan : TabulaSHA256.digest(Data(plan.utf8)).map { String(format: "%02x", $0) }.joined())]
            }
        }
    }
    return out
}

private func lines(answer: Data, today: LocalDate = LocalDate("2027-01-11")!, isFull: Bool = false) -> [String] {
    read { lines(try OptivumClassList(answer: answer)) } + read {
        let page = try OptivumClassPage(answer: answer)
        return lines(page) + read { try lines(OptivumTimetable(page: page), today: today, isFull: isFull) }
    }
}

private func text(_ name: String) throws -> String { try String(contentsOf: folder.appending(path: name), encoding: .utf8) }

private let moreAddresses = [
    "https://plan.example/plan/index.html", "https://plan.example/plan/INDEX.HTM", "https://plan.example/plan/lista.html/", "https://plan.example/plan/plany/o6.html", "https://plan.example/plan/plany/o6.html/", "https://plan.example/plan/PLANY/O6.HTML",
    "https://plan.example/plan/plany/n6.html", "https://plan.example/plan/plany/s99999.html", "https://plan.example/plan/plany/o100000.html", "https://plan.example/plan/plany/o06.html", "https://plan.example/plan/plany/o6.htm", "https://plan.example/plan/plany/x6.html",
    "https://plan.example/plan/plany/", "https://plan.example/plany", "https://plan.example/plany/index.html", "https://plan.example/plany/plany/o1.html", "https://plan.example/plany/plany/", "https://plan.example/plany/o1.html", "https://plan.example/o1.html",
    "https://plan.example/plan/index.html//", "https://plan.example/plan//index.html", "https://plan.example/plan/index.html?a=b#c", "https://plan.example/plan/index.html/x", "https://plan.example/.html", "https://plan.example/plan/.htm/", "https://plan.example/a.html/b.html",
    "https://plan.example/plan/%70lany/o1.html", "https://plan.example/plan/index%2Ehtml", "https://plan.example/plan/index.html%20", "https://plan.example/../index.html", "https://plan.example//plany/o1.html", "https://plan.example/plan;x/index.html", "index.html", "plany/o1.html",
    "https://plan.example/" + String(repeating: "x", count: 118) + "/index.html", "https://plan.example/" + String(repeating: "x", count: 119) + "/plany/o1.html",
]

private let moreLocations = [
    "index.html", "INDEX.html", "lista.html", "lista.html?v=2", "lista.html#x", "lista.html/", "plany/o1.html", "plany/O1.html", "plany/n2.html", "/plany/s3.html?x", "plany/o0.html", "plany/o123456.html", "plany/x1.html", "plany/", "plany/../lista.html", "./lista.html",
    "/", "/admin/", "/login.php", "/plan/lista.html", "/plan/", "/plan", "/PLAN/x", "/plany/o1.html", "/plany/../plany/o1.html", "//plan.example/lista.html", "//plan.example:8443/plan/x", "https://plan.example/lista.html", "https://plan.example:443/index.html", "http://plan.example/lista.html",
    "https://plan.example:8443/plan/index.html", "https://plan.example:8443/plan/../index.html", "https://u@plan.example/lista.html", "https://other.example/plan/lista.html", "lista%2Ehtml", "plany%2Fo1.html", "plany/o1%2ehtml", "/%6Cista.html", "//lista.html", "///lista.html", "plany/o１.html",
]

private let hrefs = [
    "plany/o1.html", "plany/n12.html", "plany/s99999.html", "plany/o100000.html", "plany/o0.html", "plany/o01.html", "plany/o.html", "plany/x1.html", "plany/o1.htm", "PLANY/o1.html", "plany/O1.html", "plany/o1.HTML", "./plany/o1.html", "/plany/o1.html", " plany/o1.html",
    "plany/o1.html ", "plany/o1.html?x", "plany/o1.html#x", "plany/o+1.html", "plany/o-1.html", "plany/o1\u{301}.html", "plany/o\u{301}1.html", "plany\u{301}/o1.html", "plany/o1.html\u{301}", "plany/o1\u{600}.html", "plany/\u{600}o1.html", "plany/o１.html", "plany/o٣.html", "plany/ó1.html",
    "plany/.html", "plany.html", "", "plany/o1.html/..", "plany/o1.htmlplany/o2.html", "plany/o1\u{0}.html", "plany\\o1.html",
]

private let dates = [
    "", "1.02.2027 r.", "5.01.2004", "21 grudnia 2026 r.", "1 września 2026 zaktualizowany", "3 PAŹDZIERNIKA 2026", "3 paz\u{301}dziernika 2026", "31.02.2027", "wkrótce", "14.12.26", "14 grudzień 2026", "od 1.9.2026, do 2.9.2026", "1,9,2026", "1..9..2026", ".1.9.2026.", "1.9.2026.5", "+1.+9.+202", "-1.9.2026",
    "1.13.2026", "0.1.2026", "1.1.0000", "1.1.-202", "99999999999999999999.1.2026 2 maja 2026", "4294967297.1.2026", "٣.1.2026", "1 maja 2026", "1  maja,2026", "1 maja 26", "+1 maja +202", "29 lutego 2028", "29 lutego 2027", "x 3 maja 2026", "3 maja", "1.1.9999", "3\u{a0}maja\u{a0}2026", "3\tmaja\t2026", "1. maja 2026", "01 STYCZNIA 2027r.",
]

private let splits = [
    "j.niemiecki-1/2", "tech.sieci-2/2", "e-learning", "-1/2", " -1/2", "a-1/2/3", "a-1/", "a-/2", "a-1234/2", "a-123/456", "a -1/2", "a- 1/2", "a-1/2 ", "a-b-1/2", "a-1/2-3", "a-r", "a", "", "-", "a\u{301}-1/2", "a-\u{301}1/2", "a\u{600}-1/2", "a-1/2\u{301}", "a-1\u{301}/2", "a-1/\u{600}2", "a-٣/2", "\u{a0}-1/2", "a\u{a0}-1/2", "a–1/2", "a-1\u{338}/2", "👩‍🏫-1/2",
]

private let meta = "<meta name=\"description\" content=\"Plan lekcji oddziału 2A utworzony za pomocą programu Plan lekcji Optivum firmy VULCAN\">"
private let header = "<tr><th>Nr</th><th>Godz</th><th>Poniedziałek</th><th>Wtorek</th></tr>"
private let lesson = "<span class=\"p\">matematyka</span> <a href=\"n1.html\" class=\"n\">Qa</a> <a href=\"s1.html\" class=\"s\">101</a>"

private func page(_ rows: String, header: String = header, head: String = meta, after: String = "") -> String {
    "<html><head>" + head + "<title>Plan lekcji oddziału - 2A</title></head><body><span class=\"tytulnapis\">2A</span><table class=\"tabela\">" + header + rows + "</table>" + after
}

private func cells(_ cells: String...) -> String {
    "<tr><td class=\"nr\">1</td><td class=\"g\">8:00- 8:45</td>" + cells.map { "<td class=\"l\">\($0)</td>" }.joined() + "</tr>"
}

private func list(_ body: String) -> String { "<html><head>" + meta + "</head><body>" + body }

private func p(_ text: String) -> String { "<span class=\"p\">" + text + "</span>" }

private func answers() throws -> [String] {
    let plan = try text("o3.html")
    return [
        "", "\u{FEFF}<html>", "\u{FEFF}" + page(cells(lesson, "")), "<html><body>Optivum</body></html>", "<meta name=\"keywords\" content=\"Optivum\">", "<body>" + meta, meta, "<!-- " + meta + " -->", "<!-- -->" + meta, "<!---->" + meta, "<!--->" + meta + "-->" + meta, "<!-" + meta, "<meta name=description content=optivum",
        "<meta name=description content=OPTİVUM>", "<meta name=description content=\"optivum\u{301}\">", "<meta name=\"descr&#105;ption\" content=\"&#79;ptivum\">", "<meta name=generator content='x OptivuM y'/>", "<meta name = \"description\"content=\"Optivum\">", "</meta name=description content=optivum>",
        // Lists.
        list("<a href=\"plany/o1.html\">1A</a><a href='plany/o2.html'>1B</a><A HREF=plany/o3.html>2A</A><a href=plany/o4.html/>2B</a><a target=x href = \"plany/o5.html\" >3A"),
        list("<a href=\"plany/o1.html\">1A<a href=\"plany/o2.html\">1B<li>x<a href=\"plany/o3.html\"><b>2</b>A</b><br>y</a><a href=\"plany/o4.html\">&nbsp;</a><a>z</a><a href>u</a>"),
        list("<a href=\"plany/o1.html\">1A</a><a href=\"plany/o1.html\">1A</a><a href=\"plany/o1.html\">1Ą</a><a href=\"plany/o1.html\">1A\u{328}</a><a href=\"plany/o2.html\">1A</a>"),
        list("<select name=\"oddzialy\"><option value=\"\">-</option><option value=1>1A<option value=\"plany/o2.html\">1B<option value=\"plany/n3.html\">N<option value=\"03\">x<option value=\"123456\">y</select><option value=5>z</option>"),
        list("<select name=\"ODDZIAŁY\"><option value=1>1A</select><select name=\"nauczyciele\"><option value=2>N</select><select><option value=3>M</select><select name=oddzialy><a href=\"plany/o4.html\">L</a><option value=5>1E"),
        list("<a href=\"plany/o1.html\">a<!-- </a> -->b</a><a href=\"plany/o2.html\">a < b</a><a href=\"plany/o3.html\">a<1>b</a><a href=\"plany/o4.html\">\u{202E}x\u{0}y</a><a href=\"plany/o5.html\">" + String(repeating: "długa ", count: 40) + "</a>"),
        list(hrefs.enumerated().map { "<a href=\"\($0.element)\">K\($0.offset)</a>" }.joined()), list("<a href=\"plany&#47;o8.html\">K</a><a href=\"plany/o9.html&#0;\">K</a><a x=\"\" href=\"plany/o1.html\" href=\"plany/o2.html\">F</a><a data-href=\"plany/o3.html\">D</a>"),
        // Class pages.
        page(cells(lesson, "&nbsp;")), page(cells(lesson), header: "<tr><th>Nr</th><th>Godz</th><th>Monday</th></tr>"), page(cells(lesson), header: "<tr><th>Nr</th><th>Poniedziałek</th><th>PONIEDZIAŁEK</th></tr>"), page(cells(lesson), header: "<tr><th>Nr</th><th>Godz</th></tr>"), page(cells(lesson), header: ""),
        page(cells(lesson, lesson, lesson)), page(cells(lesson, ""), header: "<tr><th>nr <th>GODZ.<th>S\u{301}roda<th><b>Nie</b>dziela"), "<html>" + meta + "<table class=tabela>" + header + cells(lesson), "<html>" + meta + "<title>Plan - lekcji - 3 B</title><table class=\"x TABELA y\">" + header + cells(lesson),
        "<html>" + meta + "<title>Plan-2A</title><table class=tabela>" + header + cells(lesson), "<html>" + meta + "<title>Plan - 2A</title><span class=tytulnapis></span><table class=tabela>" + header + cells(lesson), "<html>" + meta + "<span class=tytulnapis>1</span><span class=TYTULNAPIS>2  &amp;\n3</span><table class=\"tabela\">" + header + cells(lesson),
        page(cells("", "")), page(cells(p("#w07"), p("#w07") + "<br>" + lesson)), page(cells("<span class=n>Qa</span>", "<span class=s>1</span> " + p("a") + "<span class=s>2</span>")), page(cells(p("a") + p("b") + "<span class=n>x</span><span class=n>y</span>", "a<br>b<br/><br>c</br>d")),
        page(cells(p("a") + "-2/4", p("a") + " -r x")), page(cells(p("a") + "- r", p("a") + "-")), page(cells(p("a") + "x-1/2", p("a") + "<b>-1</b>/2")), page(cells(p("a") + "-\u{301}r", p("a") + "–r")), page(cells(p("a-1/2") + "-3/4", p("a") + "-r" + p("#x") + p("#y"))), page(cells(p("a") + p("#x") + "-r", p("a") + "<a class=n>N</a>-r")),
        page(cells(p("#\u{301}x"), p("a") + p("#"))), page(cells("<span class=p>a<span class=n>N</span>b</span>", "<span class=p>a<span>b</span>c<i>d</i></span>")), page(cells("</span></a>" + lesson, "<span class=\"P\">a</span><span class=\"p x\">b</span>")), page(cells("<span style=\"font-size:85%\">" + lesson + "</span><br><span style=\"x\">" + p("b-1/2") + "</span>", "a &amp; b")),
        page(cells(p(" a  b\n\tc ") + "<a class=s>&nbsp;</a>", p("&#109;at&#x0;") + "<span class=n>" + String(repeating: "ą", count: 150) + "</span>")), page(cells(p("Cafe\u{301}-1/2"), p("Café-2/2"))), page(cells(p("a-2/10") + "<br>" + p("a-10/10") + "<br>" + p("a-1/10"), p("B") + "<br>" + p("B10") + "-x<br>" + p("B9") + "-x")),
        page(cells(lesson + "<br>" + lesson + "<br>" + lesson, lesson + "<br>" + p("matematyka") + "-r")),
        // Merged cells, missing closes, rows without times.
        page("<tr><td class=nr>1<td class=g>8:00-8:45<td class=l rowspan=3>" + lesson + "<td class=l>" + lesson + "<tr><td class=nr>2<td class=g>8:55-9:40<td class=l>" + lesson + "<tr><td class=nr>3<td class=g>?<td class=l>" + lesson),
        page("<tr><td class=nr>1</td><td class=g>8:00-8:45</td><td class=l rowspan=2 colspan=2>" + lesson + "</td></tr><tr><td class=nr>1</td><td class=g>8:55-9:40</td></tr><tr><td class=nr>3</td><td class=g>9:30-10:35</td><td class=l>" + lesson + "</td><td class=l colspan=9 rowspan=99>" + lesson + "</td></tr>"),
        page("<tr><td class=l colspan=\" 2 \">" + lesson + "</td></tr><tr><td class=g>9:00-8:00</td><td class=l colspan=-1 rowspan=0>" + lesson + "</td><td class=l colspan=x>" + lesson + "</td></tr><tr><td class=g>24:00-25:00</td><td class=g>8:00-9:00</td></tr>"),
        page("<td class=nr>1</td><td class=g>8:00-9:00</td><td class=l>" + lesson + "</td></tr></tr><tr></tr><td class=L>" + lesson), page("<tr><td class=nr>1</td><td class=g>8:00–8:45</td><td class=l>" + lesson + "</td></tr><tr><td class=nr>2</td><td class=g>8:0 - 08:45 </td><td class=l>a</td></tr><tr><td class=nr>3</td><td class=g>8:45-٩:٠٠</td><td class=l>a</td></tr><tr><td class=nr>4</td><td class=g>8:45-9:00-9:15</td><td class=l>a</td></tr>"),
        page("<tr><td class=nr>1</td><td class=g>8:00-8:45</td><td class=l><table><tr><td class=l>x</td></tr></table>" + lesson + "</td></tr>"), page("<table></table></table>" + cells(lesson)), page(cells(lesson, "<td class=\"l\" " + String(repeating: "a", count: 500))), page(cells(lesson) + "<!-- " + cells(lesson)), page(cells(lesson) + "<tr><th>Nr</th><td class=l>x</td></tr>"),
        // Dates after the table.
        page(cells(lesson), after: "<p>Obowiązuje od: 1.02.2027 r.</p>wygenerowano 29.01.2027<br>"), page(cells(lesson), after: "OBOWIĄZUJE OD 3 lutego 2027 zaktualizowany WYGENEROWANO: : 8 stycznia 2027"), page(cells(lesson), after: "Obowia\u{328}zuje od: 1.02.2027"), page(cells(lesson), after: "Obowiązuje od\u{301} 1.1.2027 Obowiązuje od 2.1.2027"),
        page(cells(lesson), after: "Obowiązuje od: <b>1.02.2027</b>"), page(cells(lesson), after: "Obowiązuje od" + String(repeating: " ", count: 195) + "1.02.2027"), page(cells(lesson), after: "Obowiązuje od" + String(repeating: "a\u{301}", count: 195) + " 1.02.2027"), page(cells(lesson), after: "Obowiązuje&nbsp;od: 1.02.2027 wygenerowano&nbsp;1.02.2027"), page(cells(lesson), after: "obowiazuje od 1.1.2027"),
        page(cells(lesson), after: String(repeating: "x", count: 64 * 1024 - 8 - 20) + "wygenerowano 1.1.2027 i ą"), page(cells(lesson), after: String(repeating: "ą", count: 33_000) + "wygenerowano 1.1.2027"),
        // Caps.
        page(String(repeating: "<tr></tr>", count: 59)), page(String(repeating: "<tr></tr>", count: 60)), page(cells(Array(repeating: "a", count: 16).joined(separator: "<br>"))), page(cells(Array(repeating: "a", count: 17).joined(separator: "<br>"))), page(cells(String(repeating: p("a"), count: 16))), page(cells(String(repeating: p("a"), count: 17))),
        page(cells(p(String(repeating: "<span>", count: 62) + "ma" + String(repeating: "</span>", count: 62) + "te"))), page(cells(p(String(repeating: "<span>", count: 70) + "ma<span class=n>N</span>" + String(repeating: "</span>", count: 70) + "te") + "<span class=n>Q</span>")),
        page(cells(p(String(repeating: "&#x10FFFF;&bogus;&#99999999999;&", count: 20)))), page(cells(String(repeating: "<span class=\"p\"><b><", count: 50), "")), page(String(repeating: "<table class=\"tabela\">", count: 20) + cells(lesson)),
        // Changed fixture pages.
        plan.replacingOccurrences(of: "<td class=\"g\"> 9:50-10:35</td>", with: "<td class=\"g\"> 9:30-10:35</td>"), plan.replacingOccurrences(of: "#w07", with: "#w09"), plan.replacingOccurrences(of: "<span class=\"p\">historia</span>", with: "<span class=\"p\">historia-1/2</span>"), plan.replacingOccurrences(of: "</td>", with: ""),
        plan.replacingOccurrences(of: "class=", with: "CLASS = "), plan.replacingOccurrences(of: "\"", with: "'"), plan.replacingOccurrences(of: "\n", with: "\r\n"), plan.replacingOccurrences(of: "<th>", with: "<th>\u{301}"), String(plan.prefix(3_000)),
    ]
}

/// Small random class pages, a third of them in an old encoding, some damaged.
private struct PlanMaker {
    var rng: SplitMix
    mutating func int(_ count: Int) -> Int { Int(rng.next() % UInt64(count)) }
    mutating func chance(_ n: Int) -> Bool { int(n) == 0 }
    mutating func pick<T>(_ items: [T]) -> T { items[int(items.count)] }

    static let subjects = ["matematyka", "j.polski", "j.angielski", "wf dz.", "religia", "źródła", "Cafe\u{301}", "Café", "łąka 2", "łąka 10", "e-learning", "a&amp;b", "", " ", "x|y", "\u{202E}fizyka", "👩‍🏫"]
    static let marks = ["", "", "", "-1/2", "-2/2", "-3/10", "-10/10", "-r", " -2/4 x", "-", "-1/2-1/3"]
    static let times = ["8:00- 8:45", " 8:55- 9:40", "9:50-10:35", "10:45-11:30", "11:40-12:25", "12:35-13:20"]

    mutating func lesson() -> String {
        let subject = pick(chance(6) ? Self.subjects : Array(Self.subjects.prefix(6))), mark = pick(Self.marks)
        var out = chance(20) ? "" : chance(2) ? p(subject + mark) : p(subject) + mark
        if chance(6) { out += p(pick(["#w07", "#e01", "#"])) }
        if !chance(5) { out += " " + pick(["<a href=\"n2.html\" class=\"n\">Qa</a>", "<span class=\"n\">Jk</span>", "<span class='n'>Żó</span>"]) }
        if !chance(5) { out += " " + pick(["<a href=\"s1.html\" class=\"s\">101</a>", "<span class=\"s\">B12</span>", "<a class=s>sala ćw.</a>"]) }
        return chance(4) ? "<span style=\"font-size:85%\">" + out + "</span>" : out
    }

    mutating func page() -> Data {
        let days = Array(["Poniedziałek", "Wtorek", "Środa", "Czwartek", "Piątek", "Sobota", "Niedziela"].prefix(1 + int(6)))
        var body = "<tr><th>Nr</th><th>Godz</th>" + days.map { "<th>\($0)</th>" }.joined() + "</tr>\n"
        for row in 0..<(1 + int(6)) {
            body += "<tr>\n<td class=\"nr\">\(chance(15) ? "" : String(row + 1))</td>\n<td class=\"g\">\(chance(15) ? pick(["", "wkrótce", "8:00-9:30"]) : Self.times[row])</td>\n"
            for _ in 0..<max(days.count - (chance(4) ? 1 : 0), 0) {
                let merged = chance(15) ? pick([" rowspan=\"2\"", " colspan=\"2\"", " rowspan=3 colspan=2"]) : ""
                let content = chance(4) ? "&nbsp;" : chance(12) ? "koło matematyczne" : (0..<(1 + int(3))).map { _ in lesson() }.joined(separator: "<br>")
                body += "<td class=\"l\"\(merged)>" + content + (chance(20) ? "\n" : "</td>\n")
            }
            body += "</tr>\n"
        }
        let charset = pick(["utf-8", "iso-8859-2", "windows-1250"])
        let text = "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=" + charset + "\">" + meta + "<title>Plan lekcji oddziału - 1Ż</title></head><body>"
            + (chance(5) ? "" : "<span class=\"tytulnapis\">1Ż</span>") + "<table class=\"tabela\">" + body + "</table><table><tr><td>Obowiązuje od: " + pick(["1.02.2027 r.", "3 września 2026", "zaraz"]) + "</td></tr></table>wygenerowano 29.01.2027<br></body></html>"
        // Characters the old encodings do not have are left out.
        func encoded(_ encoding: String.Encoding) -> Data {
            text.unicodeScalars.reduce(into: Data()) { out, scalar in
                if let bytes = String(Character(scalar)).data(using: encoding), bytes.count == 1 { out.append(bytes) }
            }
        }
        var bytes = Array(charset == "utf-8" ? Data(text.utf8) : encoded(charset == "iso-8859-2" ? .isoLatin2 : .windowsCP1250))
        if chance(4) {
            for _ in 0...int(4) {
                let index = int(bytes.count)
                switch int(3) {
                case 0: bytes[index] = UInt8(int(256))
                case 1: bytes.remove(at: index)
                default: bytes.insert(contentsOf: Array(pick(["\"", "<", ">", "\u{301}", "&#x41;", "-", "/", "\u{600}", "<br>", "</span>", "<td>", "<!--"]).utf8), at: index)
                }
            }
        }
        return Data(bytes)
    }
}

func writeOptivum(to file: URL, count: Int = 150, seed: UInt64 = 1) throws {
    var sections: [String: [String]] = [:]
    for charset in ["iso-8859-2", "windows-1250", "ISO-8859-2 windows-1250", "iso-8859-1", "utf-8", ""] {
        sections["bytes|" + charset] = (0x80...0xFF).flatMap { (byte: Int) -> [String] in
            var answer = Data(("<" + charset + ">").utf8)
            answer.append(UInt8(byte))
            return read { [line("B", byte, String(decoding: try OptivumHTML(answer: answer).bytes, as: UTF8.self))] }
        }
    }
    for charset in ["iso-8859-2", "windows-1250"] {
        sections["all256|" + charset] = read {
            [line("B", String(decoding: try OptivumHTML(answer: Data(("<" + charset + ">").utf8) + Data((0...255).map { UInt8($0) })).bytes, as: UTF8.self).unicodeScalars.map { String($0.value, radix: 16) })]
        }
    }
    for address in addresses + moreAddresses {
        sections["address|" + address] = read {
            let stored = try compact(tree(OptivumSchool(address: address)))
            return try [line("K", OptivumSchool(address: address).key, JSONDecoder().decode(OptivumSchool.self, from: Data(stored.utf8)).key), "J|" + stored]
        }
    }
    for base in schools {
        let school = try OptivumSchool(address: base), request = OptivumRequest.list(school)
        for target in Set(targets("https://" + school.key) + others + moreLocations.filter { $0.hasPrefix("http") }) {
            sections["owns|\(base)|\(target)"] = [URL(string: target).map { (school.owns($0) ? "1" : "0") + (request.following($0) != nil ? "1" : "0") } ?? "00"]
        }
        func outcome(_ status: Int, _ location: String) {
            sections["outcome|\(base)|\(status)|\(location)"] = switch request.outcome(status: status, location: location == "-" ? nil : location) {
            case .answer: ["A"]
            case .redirect(let url): [line("R", url.absoluteString, request.following(url)?.url.absoluteString)]
            case .failure(let error): ["E|" + error.rawValue]
            }
        }
        for location in locations + moreLocations { outcome(302, location) }
        for status in [0, 100, 199, 200, 204, 299, 300, 304, 399, 400, 401, 403, 404, 408, 410, 418, 429, 499, 500, 503, 599, 600, -1] { outcome(status, "-") }
        for number in [0, 1, 3, 99_999, 100_000, -1, Int(Int32.max)] {
            sections["request|\(base)|\(number)"] = read {
                try [.index(school), .list(school), .classPage(school, .init(name: "2A", number: number))].map { (request: OptivumRequest) in
                    line("Q", request.url.absoluteString, request.description, request.headers.map { $0.key + "=" + $0.value }, school.owns(request.url), request.maxBytes)
                }
            }
        }
    }
    for href in hrefs { sections["href|" + href] = [OptivumClassList.page(href).map { "\($0.kind)\($0.number)" } ?? "-"] }
    for text in dates { sections["date|" + text] = [line("", OptivumClassPage.date(text))] }
    for text in splits { sections["split|" + text] = [line("", OptivumClassPage.splitGroup(text).0, given(OptivumClassPage.splitGroup(text).1))] }
    for stored in [#"{"host":"plan.example","path":"/"}"#, #"{"host":"plan.example","port":null,"path":"/a/"}"#, #"{"host":"plan.example","path":"/a"}"#, #"{"host":"Plan.example","path":"/"}"#, #"{"host":"localhost","path":"/"}"#, #"{"host":"plan.example","path":"/../"}"#,
                   #"{"host":"plan.example","path":"/plan/index.html"}"#, #"{"host":"plan.example","path":"/plan/index.html/"}"#, #"{"host":"plan.example","path":"/plany/"}"#, #"{"host":"plan.example","port":0,"path":"/"}"#, #"{"host":"plan.example","port":443,"path":"/"}"#, #"{"host":"plan.example","port":70000,"path":"/"}"#,
                   #"{"host":"plan.example","port":-5,"path":"/"}"#, #"{"host":"plan.example","port":8443,"path":"/b/"}"#, #"{"host":"u@plan.example","path":"/"}"#, #"{"host":"plan.example/x","path":"/"}"#, #"{"host":"plan.example?x","path":"/"}"#, #"{"host":"plan.example ","path":"/"}"#, #"{"host":"plan.example:8443","path":"/"}"#,
                   #"{"host":"xn--pln-5na.example","path":"/"}"#, #"{"host":"plan.example","path":""}"#, #"{"host":"plan.example"}"#, #"{"path":"/"}"#, "{}", "[]", #"{"host":1,"path":"/"}"#, #"{"host":"plan.example","port":9223372036854775807,"path":"/"}"#] {
        sections["school|" + stored] = read { ["J|" + (try compact(tree(JSONDecoder().decode(OptivumSchool.self, from: Data(stored.utf8)))))] }
    }
    for stored in [#"{"name":"2A","number":3}"#, #"{"name":"2A","number":0}"#, #"{"name":"","number":3}"#, #"{"name":"2A","number":99999}"#, #"{"name":"2A","number":100000}"#, #"{"name":"2A","number":9223372036854775807}"#, #"{"name":"2A","number":"3"}"#, #"{"number":3}"#, #"{"name":"2A"}"#,
                   "{\"name\":\"\(String(repeating: "ą", count: 200))\",\"number\":3}", "{\"name\":\"\(String(repeating: "ą", count: 200))a\",\"number\":3}"] {
        sections["entry|" + stored] = read { ["J|" + (try compact(tree(JSONDecoder().decode(OptivumClassList.Entry.self, from: Data(stored.utf8)))))] }
    }
    let plan = try OptivumTimetable(page: OptivumClassPage(answer: Data(text("o3.html").utf8)))
    let none = plan.divisions.map { "\"\($0.key)\":\"\"" }.joined(separator: ",")
    for stored in [#"{"className":"2A"}"#, #"{"className":""}"#, "{}", "[]", #"{"className":" 2A ","groups":null}"#, #"{"className":"2A","groups":[]}"#, #"{"className":"2A","groups":{"a":1}}"#, "{\"className\":\"2A\",\"groups\":{\(none)}}", "{\"className\":\"2B\",\"groups\":{\(none)}}", "{\"className\":\" 2A\\t\",\"groups\":{\(none)}}",
                   "{\"className\":\"2A\",\"groups\":{\(none),\"matematyka\":\"\"}}", "{\"className\":\"2A\",\"groups\":{\(none),\"matematyka\":\"1/2\"}}", "{\"className\":\"2A\",\"groups\":{\(none.replacingOccurrences(of: "\"wf\":\"\"", with: "\"wf\":\"2/2\""))}}", "{\"className\":\"2A\",\"groups\":{\(none.replacingOccurrences(of: "\"wf\":\"\"", with: "\"wf\":\"3/2\""))}}",
                   "{\"className\":\"\(String(repeating: "a", count: 401))\"}", "{\"className\":\"2A\",\"groups\":{\"\(String(repeating: "a", count: 401))\":\"\"}}", "{\"className\":\"2A\",\"groups\":{\"a\":\"\(String(repeating: "a", count: 401))\"}}",
                   "{\"className\":\"2A\",\"groups\":{\((0..<200).map { "\"s\($0 + 100)\":\"\"" }.joined(separator: ","))}}", "{\"className\":\"2A\",\"groups\":{\((0..<201).map { "\"s\($0 + 100)\":\"\"" }.joined(separator: ","))}}"] {
        sections["selection|" + stored] = read {
            let selection = try JSONDecoder().decode(OptivumTimetable.Selection.self, from: Data(stored.utf8))
            return try ["J|" + compact(tree(selection))] + read {
                let (snapshot, leftOut) = try plan.snapshot(school: OptivumSchool(address: schools[0]), selection: selection)
                return [line("L", leftOut.unplaced, leftOut.sharedPeriod), "S|" + (try compact(tree(snapshot)))]
            }
        }
    }
    let classes = try OptivumClassList(answer: Data(text("lista.html").utf8))
    for name in ["1A", "2A", "2a", " 3A/B  3TA/TB ", "3A/B 3TA/TB", "3A/B\u{a0}3TA/TB", "", "9Z", "2A\u{301}", "2A\u{200B}", "2\u{0}A"] { sections["named|" + name] = read { [line("N", try classes.entry(named: name).name, try classes.entry(named: name).number)] } }
    for answer in try answers() { sections["answer|" + Data(answer.utf8).base64EncodedString()] = lines(answer: Data(answer.utf8)) }
    // Bytes that are no UTF-8, with and without a charset, also named too late to count.
    for bytes: [UInt8] in [[0xFF], [0xC3, 0x28], [0xED, 0xA0, 0x80], [0xC0, 0xAF], [0xF4, 0x90, 0x80, 0x80], [0xE2, 0x82], [0xB1, 0xB9, 0xA6, 0x8C]] {
        for before in ["", "<meta charset=iso-8859-2>", "<meta charset=windows-1250>", "<!--" + String(repeating: " ", count: 2040) + "iso-8859-2-->", "<!--" + String(repeating: " ", count: 2034) + "iso-8859-2-->"] {
            let answer = Data(before.utf8) + Data("<html><head>\(meta)</head><body><span class=tytulnapis>2A</span><table class=tabela><tr><th>Wtorek</th></tr><tr><td class=g>8:00-8:45</td><td class=l>x".utf8) + Data(bytes) + Data("y</td></tr></table>".utf8)
            sections["answer|" + answer.base64EncodedString()] = lines(answer: answer)
        }
    }
    for name in try names(in: folder, suffix: ".html") { sections["fixture|\(name).html"] = lines(answer: Data(try text(name + ".html").utf8)) }
    // The fixture class connected on other days: the change of year with ISO week 53, both clock changes, a leap day, the end of the school year.
    for day in ["2026-10-24", "2026-10-25", "2026-12-31", "2027-01-01", "2027-01-03", "2027-01-11", "2027-03-27", "2027-03-28", "2027-06-25", "2028-02-29"] {
        sections["days|" + day] = lines(answer: Data(try text("o3.html").utf8), today: LocalDate(day)!, isFull: true)
    }
    var maker = PlanMaker(rng: SplitMix(state: seed))
    for _ in 0..<count {
        let answer = maker.page()
        sections["fuzz|" + answer.base64EncodedString()] = lines(answer: answer)
    }
    try json(sections).write(to: file)
    print(sections.count, "Optivum cases")
}

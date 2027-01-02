// bakalari.json: Bakaláři (SCHOOL_SYNC_BAKALARI) as the Swift core reads it. Sections whose key holds the input, each a list of lines as in
// main.swift: "address|<text>", "host|<host>", "owns|<school>|<address>", "outcome|<school>|<status>|<location>" ("" = the finder, "-" = no
// location), "request|<school>|<class ID>", "town|<name>", "school|<JSON>" and "selection|<JSON>" (stored values), "html|…", "password|…", "time|…",
// "date|<near>|…", "search|<query>", "finder|<Base64>", "page|<kind>|<today>|<Base64>", "fixture|<name>|<kind>|<today>", "days|<today>" (the
// fixture class read on that day) and "fuzz|<today>|<permanent>|<actual>|<next>" (random pages, Base64).
import Foundation
@testable import TimetableCore
import TimetableUI

private let folder = fixtures.appending(path: "bakalari")
private let schools = ["skola.example", "https://zs-vzorov.example:4443/bakaweb/", "https://185.12.34.56/", "https://skola.example/a~b/"]

private func read(_ body: () throws -> [String]) -> [String] {
    do { return try body() } catch let error as BakalariError { return ["E|" + error.rawValue] } catch let error as SchoolSyncError {
        return ["E|sync." + error.rawValue]
    } catch { return ["E|" + (error is DecodingError ? "decoding" : "\(error)")] }
}

private func compact(_ value: Any) throws -> String {
    String(decoding: try JSONSerialization.data(withJSONObject: value, options: [.sortedKeys, .withoutEscapingSlashes, .fragmentsAllowed]), as: UTF8.self)
}

private func lines(_ page: BakalariPage) -> [String] {
    var out = [line("P", page.selectedClassID, page.selectedClassName, page.offeredWeeks.map { $0.map(\.rawValue).sorted() })]
        + page.classes.map { line("C", $0.id, $0.name) }
    guard let week = page.week else { return out }
    out.append(line("W", week.kind.rawValue, week.unreadable))
    out += week.periods.map { line("H", $0.caption, $0.start, $0.end) }
    for day in week.days {
        out.append(line("D", day.weekday.rawValue, day.date, day.offName.map { "=" + $0 }))
        out += day.atoms.map { line("A", $0.subject, $0.subjectShort, $0.teacher, $0.room, $0.groups, $0.cycles, $0.start, $0.end, $0.cancelled, $0.changed) }
    }
    return out
}

private func line(_ detection: BakalariTimetable.WeekDetection) -> String {
    switch detection {
    case .notNeeded: "N|notNeeded"
    case .unclear: "N|unclear"
    case .found(let anchor): line("N", anchor.date, anchor.week, anchor.isoWeekParityOffset)
    }
}

private func lines(_ result: (SchoolSnapshot, BakalariTimetable.LeftOut)) throws -> [String] {
    [line("L", result.1.unplaced, result.1.unsupportedWeeks, result.1.unreadableChanges), "S|" + (try compact(tree(result.0)))]
}

/// The scope decided on 2027-01-02 (school and class ID "ZB"); Swift main gives the class name until its follow-up is merged, then this changes nothing.
private func scoped(_ result: (SchoolSnapshot, BakalariTimetable.LeftOut), _ school: BakalariSchool) -> (SchoolSnapshot, BakalariTimetable.LeftOut) {
    var result = result
    result.0.scope = school.key + "|classID:ZB"
    return result
}

/// Choices, week, snapshot and the plan of a new connection (whole for the first choice of the fixture, else its SHA-256); `dated` pages that could not be read are left out.
private func lines(_ timetable: BakalariTimetable, className: String, dated: [BakalariPage], today: LocalDate, isFull: Bool) throws -> [String] {
    let school = try BakalariSchool(address: schools[1])
    var out = [line("T", timetable.className, timetable.cycleLabels)] + timetable.divisions.map { line("G", $0.key, $0.groups, $0.subjects) }
    for pick in 0..<3 {
        var selection = BakalariTimetable.Selection(classID: "ZB", className: className)
        for division in timetable.divisions where pick < 2 { selection.groups[division.key] = division.groups[min(pick, division.groups.count - 1)] }
        out.append(line(timetable.detectWeek(dated, selection: selection)))
        // The second choice starts one week off, so the refresh finds a shift; the third has no anchor.
        if pick == 1 { selection.weekAnchor = .init(date: today, week: 1) }
        let refreshed = timetable.refreshed(selection, dated: dated)
        out.append(line("R", timetable.needsWeekCycle(selection), refreshed.weekAnchor?.date, refreshed.weekAnchor?.week, refreshed.weekAnchor?.isoWeekParityOffset, refreshed.weekShift))
        out += read {
            let result = scoped(try timetable.snapshot(school: school, selection: refreshed, dated: dated, today: today), school)
            let empty = DatabaseMutation.emptyBase, id = SchoolSyncPlanner.timetableID(source: result.0.source, scope: result.0.scope)
            return try lines(result) + read {
                let plan = try compact(tree(SchoolSyncPlanner.plan(previous: nil, current: result.0, database: empty, timetableID: id, today: today)))
                return ["K|" + (pick == 0 && isFull ? plan : TabulaSHA256.digest(Data(plan.utf8)).map { String(format: "%02x", $0) }.joined())]
            }
        }
    }
    return out
}

private func text(_ name: String) throws -> String { try String(contentsOf: folder.appending(path: name), encoding: .utf8) }

/// The fixture with its dates moved from the week of `from` to the week of `to`.
private func moved(_ name: String, from: LocalDate, to: LocalDate) throws -> Data {
    var page = try text(name)
    for offset in 0..<5 {
        let old = from.adding(days: offset), new = to.adding(days: offset)
        page = page.replacingOccurrences(of: "\"Date\":\"\(old.day).\(old.month).\"", with: "\"Date\":\"~\(new.day).\(new.month).\"")
    }
    return Data(page.replacingOccurrences(of: "\"Date\":\"~", with: "\"Date\":\"").utf8)
}

// Not in the table: a port too large to parse ("skola.example:99999999999999999999"). Kotlin refuses it already, Swift with the follow-up of 2027-01-02.
private let addresses = [
    "", " ", "skola", "skola.example", "  HTTPS://Skola.Example:443  ", "skola.example:443", "skola.example:0443/x", "skola.example:", "skola.example:/x", "skola.example:0", "skola.example:65535",
    "skola.example:65536", "skola.example:-1", "skola.example:8a", "skola.example:+80", "https:///x", "https://", "https:skola.example", "https:/skola.example", "https//skola.example",
    "http://skola.example", "HTTP://skola.example", "http://u@skola.example", "http://localhost", "http://[", "ftp://skola.example/", "://skola.example", "1https://skola.example", "a b://skola.example",
    "https://user:pw@skola.example/", "https://user@skola.example/", "https://@skola.example/", "https://:@skola.example/", "https://a@b@skola.example/", "https://skola.example@evil.example/",
    "https://[::1]/", "https://[::1]:443/", "https://[::ffff:10.0.0.1]/", "https://[fe80::1%25eth0]/", "https://::1/", "https://[skola.example]/", "https://sk%6Fla.example/", "https://127%2E0.0.1/", "https://skola%2Eexample/",
    "https://skola.example%00/", "https://skola.example%/", "https://skola%zz.example/", "https://skola_x.example/", "https://skola.example./", "https://.skola.example/", "https://skola..example/", "https://-skola.example/",
    "https://skola-.example/", "https://škola.example/", "https://xn--kola-g1a.example/", "https://xn--a.example/", "https://xn--zzzzzzzz.example/", "https://x.xn--p1ai/", "https://XN--KOLA-G1A.example/", "https://axn--kola-g1a.example/",
    "https://xn--skola-.example/", "https://xn--.example/", "https://xn--skola.example/", "https://skola.example\\@evil.example/", "https://skola.example\\x", "https://sk<ola.example/", "https://sk*la.example/",
    "https://skola.example/../etc/", "https://skola.example/./x", "https://skola.example/..", "https://skola.example/.", "https://skola.example/...", "https://skola.example/%2e%2e/", "https://skola.example//x", "https://skola.example/x//",
    "https://skola.example/a%20b/", "https://skola.example/a%zz/", "https://skola.example/a\\b", "https://skola.example/a|b", "https://skola.example/a\"b", "https://skola.example/a;b", "https://skola.example/a:b", "https://skola.example/~a_b-c.d",
    "https://skola.example?x=1", "https://skola.example/?u=https://x.example/", "skola.example/?u=https://x.example/", "https://skola.example#x", "https://skola.example/#", "https://skola.example/bakaweb?#",
    "https://skola.example/bakaweb/Timetable/Public/Actual/Class/ZB?x=1#top", "https://skola.example/bakaweb/TIMETABLE", "https://skola.example/timetables/x", "https://skola.example/login", "https://skola.example/loginx/y",
    "https://skola.example/bakaweb/login/next/", "https://skola.example/next", "https://skola.example/next/zmeny.aspx", "https://skola.example/nextcloud/", "https://skola.example/dashboard", "https://skola.example/api/3", "https://skola.example/api",
    "https://skola.example/a/../login", "https://skola.example/..//login", "https://skola.example/bakaweb/\u{301}", "\u{7f}skola.example", "skola.example\u{0}", "skola.example\n", "\u{a0}skola.example\u{2003}", "\u{feff}skola.example",
    "javascript:alert(1)", "data:text/html,x", "file:///etc/passwd", "https://" + String(repeating: "a", count: 63) + ".example/", "https://" + String(repeating: "a", count: 64) + ".example/",
    "https://" + String(repeating: "abcdefgh.", count: 28) + "example/", "https://" + String(repeating: "abcdefgh.", count: 27) + "example/", "https://skola.example/" + String(repeating: "x", count: 118), "https://skola.example/" + String(repeating: "x", count: 119),
    "https://skola.example/" + String(repeating: "x", count: 300),
]

// Not in the table: "xn--…". Kotlin refuses it already, Swift with the follow-up of 2027-01-02.
private let hosts = [
    "skola.example", "a.b", "a", "", ".", "a.", ".a", "a..b", "-a.b", "a-.b", "a.-b", "a--b.c", "A.b", "a_b.c", "š.cz", "localhost", "x.localhost", "x.local", "local", "x.lan", "lan.x", "x.internal", "router.home.arpa", "home.arpa", "xhome.arpa", "nas.localdomain", "localhost.localdomain", "localdomain", "xlocaldomain.example", "x.arpa",
    "localhost.example", "xlocal.example", "0.0.0.0", "0.1.2.3", "1.0.0.0", "9.255.255.255", "10.0.0.8", "11.0.0.1", "100.63.0.1", "100.64.0.1", "100.127.0.1", "100.128.0.1", "126.0.0.1", "127.0.0.1", "127.1", "128.0.0.1", "169.253.0.1",
    "169.254.1.1", "169.255.0.1", "172.15.0.1", "172.16.0.1", "172.31.255.255", "172.32.0.1", "185.12.34.56", "192.167.1.1", "192.168.0.1", "192.169.0.1", "223.255.255.255", "224.0.0.1", "255.255.255.255", "256.1.1.1", "1.2.3", "1.2.3.4.5",
    "1.2.3.4", "1.2.3.04", "01.2.3.4", "0177.0.0.1", "010.1.2.3", "1.2.3.00", "1.2.3.0", "0x7f.0.0.1", "0x7f000001", "2130706433", "1.2130706433", "1.2.3.99999999999999999999", "a.1", "a.b.c.1", "1.2.3.x", "1.2.3.4x", "[::1]", "::1", "1.2.3.4:80",
    "a.b/c", "a.b\\c", "a b.c", "a.٣", "1.2.3.٣",
]

private func targets(_ base: String) -> [String] {
    let bare = base.replacingOccurrences(of: "https://", with: "")
    return [
        base, base + "Timetable/Public", base.uppercased() + "x", bare, "//" + bare, "http://" + bare, "https://u@" + bare, "https://@" + bare, "https://u:p@" + bare, "https://:@" + bare, base + "#x", base + "#", base + "?", base + "?x=1&y=/../", base + "?x#y",
        base + "../admin", base + "..", base + ".", base + "./x", base + "...", base + ".a", base + "%2E%2E/admin", base + ".%2e/admin", base + "a%2Fb", base + "a%5cb", base + "a\\b", base + "..\\x", base + "a%252fb", base + "a%zz", base + "%2e%2e/%zz", base + "%",
        base + "a b", base + "a%20b", base + "a\"b<c>", base + "a|b^c`{d}", base + "á", base + "\u{301}", base + "a/\u{2025}/b", base + "%c5%99", base + "%ff", base + "//x", base + "/x/./y", base + "x;y", base + "x:y@z", base + "a\u{0}b", base + "a\nb", base + "a\tb", " " + base, base + " ",
        String(base.dropLast()), String(base.dropLast()) + "x", base + "login", base + "a[b]", base + "?a[b]=\\", base + "x%2e", base + "x.%2Fy",
    ]
}

private let others = [
    "https://skola.example:443/Timetable/Public", "https://skola.example:0443/x", "https://skola.example:/x", "https://skola.example:4443/", "https://skola.example:99999999999999999999/", "https://skola.example", "https://skola.example?x", "https://skola.example.evil.example/",
    "https://skola.example./", "https://sk%6Fla.example/", "https://skola%2Eexample/", "https://skola.example%00/", "https://skola.example%2f.evil.example/", "https://skola.example\\@evil.example/", "https://evil.example\\@skola.example/", "https://skola.example@evil.example/",
    "https://evil.example@skola.example/", "https://škola.example/a~b/", "https://ŠKOLA.example/a~b/", "https://xn--kola-g1a.example/A~B/x", "https://ｓkola.example/", "https://skola。example/", "https://skola．example/", "https://sko\u{AD}la.example/", "https://sko\u{200B}la.example/", "https://ſkola.example/", "https://skola.example\u{301}/", "https://skola.e%78ample%E3%80%82/", "https://%EF%BD%93kola.example/",
    "https://skola.example\t/", "https://skola.example\n/", "https://skola.example /", "https:////skola.example/", "https://skola.example:443:443/", "https://skola.example:+443/", "https://sluzby.bakalari.cz/api/v1/municipality", "https://SLUZBY.bakalari.cz/x",
    "https://sluzby.bakalari.cz:443/x", "https://sluzby.bakalari.cz:/x", "https://u@sluzby.bakalari.cz/x", "https://sluzby.bakalari.cz/x#y", "http://sluzby.bakalari.cz/x", "https://sluzby.bakalari.cz.evil.example/", "https://zs-vzorov.example/bakaweb/",
    "https://zs-vzorov.example:4443/other/", "https://zs-vzorov.example:4443/Bakaweb/x?y=1", "https://zs-vzorov.example:04443/bakaweb/", "https://[::1]/", "https:skola.example/", "https:/skola.example/", "https:///skola.example/", "", "/", "?", "#", "x", "javascript:alert(1)",
    "ftp://skola.example/", "https://185.12.34.56/x", "https://185.12.34.056/", "https://3104580152/", "wss://skola.example/", "mailto:a@skola.example", "https://sluzby.bakalari.cz/../x",
]

private let locations = [
    "-", "", "/", "?", "?a=b", "#", "#x", "x", "ZB/", "./x", "../x", "..", ".", "../../../x", "../../../../../x", "../../../../../../../x", "/Timetable/Public", "/bakaweb/Login", "/bakaweb/%4cogin", "/bakaweb/x?r=login", "/bakaweb/x#login", "/bakaweb/a/../b", "/bakaweb/../b",
    "/bakaweb/./b/", "/bakaweb/..", "/bakaweb/.", "/bakaweb/%2e%2e/x", "/bakaweb/a%2fb", "/bakaweb/a b", "/bakaweb/á", "/bakaweb/%zz", "/bakaweb/%ff/x", "/bakaweb/%ff/login", "/bakaweb/%4cogin/%ff", "//skola.example/x", "//zs-vzorov.example:4443/bakaweb/x", "//login.example/", "https://login.example/oauth", "https://LOGIN.example",
    "https://u:login@evil.example/", "https://evil.example/", "http://zs-vzorov.example:4443/bakaweb/x", "http://skola.example/x", "HTTPS://Skola.Example/X", "https://skola.example", "https://skola.example/a/../b", "https://skola.example/a/./b", "https://zs-vzorov.example:4443/bakaweb/a/../b",
    "https:x", "https:/bakaweb/x", "https:///bakaweb/x", "javascript:login", "javascript:x", "mailto:login@x", "x:y", "a/b:c", "\\\\evil.example\\x", "/\\evil.example/x", "\\x", " /bakaweb/x", "/bakaweb/x ", "/bakaweb/\nx", "/bakaweb/x\r\nSet-Cookie: a=b", "/bakaweb/x\u{0}", "//", "///x", "//:x", "//[::1]/x", "https://[", "/bakaweb//x",
    "/api/v1/municipality/Vzorov", "https://sluzby.bakalari.cz/x", "//sluzby.bakalari.cz/%4cogin", "LOGİN", "/bakaweb/lo%67in", "/bakaweb/log%69n%", "https://skola.example/x?y#z", "https://skola.example/#", "https://skola.example/?",
    " x:y", "x y:z", "1x:y", ":x", "á:b", "x%3Ay", "./x:y", "//skola.example/a/../b", "//zs-vzorov.example:4443/bakaweb/a/./b", "//skola.example", "//skola.example?x", "x?a[b]=\\|\"%zz%41á/?:@", "x/[a]/(b)!$&'*+,;=:@~", "https://ｓkola.example/x", "//ｓkola.example/x",
    "https://sk%6Fla.example/x", "https://skola.example:/x", "https://skola.example:0443/x", "https://skola.example:99999999999999999999/x", "https://škola.example/login", "https://%4cogin.example/", "https://xn--login-.example/", "https://xn--a.example/", "https://xn--a.example/login", "//xn--a.example/", "https://XN--zzzzzzzz.example/", "https://skola.example/x#", "x//..//y", "x/..", "x/.", "x/...", "..a/.b",
    "/..", "/.", "/a/b/../../../c/./", "https://a b.example/", "https://a|b.example/login", "https://skola.example:x/", "https://[zz]/", "https://[::1/", "https://::1/", "https://a@login.example@x.example/", "https://login.example@x.example/",
]

private let hostilePages: [(String, String)] = [
    ("-", ""), ("-", "\u{FEFF}<html>"), ("-", "<select id=\"selectedClass\">"), ("-", "<select id=\"selectedClass\"><option value=\"a\""), ("-", "<select id=\"selectedClass\"><option value=\"a\">1.A"),
    ("-", "<select id=\"selectedClass\"><option value=\"a\">1.A</option><option value=\"b\" selected>1.A</option><option selected value='c'>2</option><option value=\"d\" data-selected=\"x\">3"),
    ("-", "<select id=\"selectedClass\"><option value=\"a\" selected>1</option></select><option value=\"b\" selected>2</option>"),
    ("-", "<select id=\"selectedClass\"><options value=\"a\">1</option><OPTION value=\"b\">2</OPTION><option value=\"c\">3</option>"),
    ("-", "<select id=\"selectedClass\"><option data-value=\"x\" value=\"a\">1</option><option value=\"a\" value=\"b\">2</option><option value=\"a>b\">3</option>"),
    ("-", "<select id=\"selectedClass\"><option value=\"a\">1\u{301}</option><option value=\"b\"\u{301}>2</option><option\u{301} value=\"c\">3</option><option value=\"d\">\u{301}4</option><option value=\"e\">5<\u{301}/option>"),
    ("-", "<select id=\"selectedClass\"><option value=\"a\">x\u{200D}</option>y<option value=\"b\">\u{600}</option>z<option value=\"c\">3\r\n</option>\r\n<option value=\"d\"\r\n>4</option>"),
    ("-", "<select id=\"selectedClass\"><option value=\"&#90;&#x42;\" selected>&#50;.A &amp;&lt;b&gt;&quot;&apos;&nbsp;&euro;&#0;&#xD800;&#x110000;&#;&#x;&#+65;&#-65;&#x+41;&# 65;&amp\u{37E}&#65\u{301};&AMP;</option>"),
    ("-", "<select id=\"selectedClass\"><option value=\"a\">a < b</option><option value=\"b\">a <b c> d</option><option value=\"c\">&amp;amp;</option><option value=\"d\">&&amp;&aaaaaaaaaaa;&aaaaaaaaaa;</option>"),
    ("-", "<select id=\"selectedClass\"><option value=\"a\">1</option></select><input name=\"options\" value=\"Actual\"><input value=\"Next\" name=\"options\"><input name=\"options\" value=\"actual\"><input name=\"options\" value=\"Permanent"),
    ("-", "<select id=\"selectedClass\"\u{301}><option value=\"a\">1</option></select>"), ("-", "<select id=\"selectedClass\u{301}\"><option value=\"a\">1</option></select>"),
    ("-", "<select id=\"x\"></select>const timetableData = {}"), ("-", "<select id=\"x\"></select>const timetableData = []"), ("-", "<select id=\"x\"></select>const timetableData = {"), ("-", "const timetableData =\u{301} {}"), ("-", "const timetableData = {\"a\":\"}\\\"}\"}"),
    ("-", "const timetableData = {\"a\":\"\\\\\"} }"), ("-", "const timetableData = {]"), ("-", "const timetableData = {]}{}"), ("-", "const timetableData =\u{a0}{}"), ("-", "type=password"), ("-", "TYPE\t=\r\n'PassWord"), ("-", "type=\u{a0}password"), ("-", "type=\"\"password"),
    ("-", "type=pa\u{17F}\u{17F}word"), ("-", "typetype=password"), ("-", "type =\" password"), ("-", "<select id=\"selectedClass\"><option value=\"a\">1</option></select><input type=\"password\">"),
    ("-", "<select id=\"selectedClass\"><option value=\"a\" selected>\u{1F3FB}1</option><option value=\"b\">1\u{1F3FB}</option><option value=\"c\">\u{200C}</option><option value=\"d\">3</option>\u{200C}"),
    // Signs that take the next character to themselves, and marks that join the one before or do not.
    ("-", "<select id=\"selectedClass\"><option value=\"a\">1\u{600}</option><option value=\"b\">\u{E33}2</option><option value=\"c\">\u{102B}3</option><option value=\"d\">\u{D4E}4</option><option value=\"e\">\u{EB3}5</option><option value=\"f\">\u{1038}6</option>"),
    ("-", "<select id=\"selectedClass\"><option value=\"a\">\u{110BD}1</option>\u{6DD}<option value=\"b\">2&#65\u{600};&#66\u{102B};\u{600}&#67;</option><option value=\"c\u{600}\">3</option><option value=\"d\">4\u{600}\n</option><option value=\"e\">5</option>"),
]

/// Small random pages: a class, its groups and cycles, and this and next week with changes; some are damaged.
private struct PageMaker {
    var rng: SplitMix
    mutating func int(_ count: Int) -> Int { Int(rng.next() % UInt64(count)) }
    mutating func chance(_ n: Int) -> Bool { int(n) == 0 }
    mutating func pick<T>(_ items: [T]) -> T { items[int(items.count)] }

    static let subjects = ["Matematika", "Čeština", "Čes\u{30C}tina".decomposedStringWithCanonicalMapping, "Fyzika", "fyzika", "Zeměpis 2", "Zeměpis 10", "Ž", "Z", "", "  ", "a&amp;b", "x|y", "\u{202E}Lab", "数学", "👩‍🏫", "Café", "Cafe\u{301}"]
    static let times = [("8:00", "8:45"), ("08:55:00", "09:40:00"), ("8:55", "9:40"), ("9:50", "10:35"), ("10:20", "11:05"), ("10:45", "11:30"), ("8:00", "9:40"), ("08:00:00", "8:45"), ("9:00", "8:00"), ("24:00", "25:00"), ("", ""), (" 8:00 ", "8:45")]
    static let groups = ["", "", "", "A1", "A2", "B1", "B2", "A1<br>B1", "A1, A2", "<b>B2</b>", "A1\u{600},B2", "A1,\u{E33}B2", "A1,\u{102B}B2", "č1", "c\u{30C}1", "č2", "&#65;1", "10", "9", ","]

    mutating func atom(_ cycles: [String]) -> Object {
        let time = pick(chance(12) ? Self.times : Array(Self.times.prefix(5)))
        let subject = chance(8) ? pick(Self.subjects) : pick(Array(Self.subjects.prefix(5)))
        let all: Object = [
            "Type": chance(15) ? pick(["removed", "event", ""]) : "atom", "SubjectText": subject, "SubjectAbbrev": pick(["M", "", String(subject.prefix(3))]), "Teacher": pick(["VZ", ""]),
            "TeacherFullname": pick(["Mgr. Jana Vzorová", "", "Ing. Petr Ukázka"]), "Room": pick(["U1", "", "U2"]), "RoomFullName": pick(["Učebna 1", ""]), "GroupsNames": pick(Self.groups),
            "CycleAbbreviations": (0..<3).compactMap { _ in chance(2) ? pick(cycles) : nil }, "Begin": time.0, "End": time.1, "HasChanged": chance(3), "InfoChangeCode": pick([2, 2, 2, 2, 1, 0, 3, 4, 5, -1]),
        ]
        // In the order of the names: a dictionary's own order changes from run to run.
        var kept: Object = [:]
        for (name, value) in all.sorted(by: { $0.key < $1.key }) where !chance(40) { kept[name] = chance(60) ? NSNull() : value }
        return kept
    }

    mutating func trio(today: LocalDate) -> [Data] {
        let cycles = pick([["L", "S"], ["L", "S"], ["L", "S"], [""], ["L"], ["1", "2", "3", "10"], ["Š", "S\u{30C}", "L"], ["1", "2", "3", "4", "5", "6", "7"]])
        var days: [[Object]] = (0..<(1 + int(5))).map { _ in (0..<int(6)).map { _ in atom(cycles) } }
        let hours: [Object] = Self.times.prefix(4 + int(4)).enumerated().map { ["Caption": chance(15) ? "" : "\($0.offset + int(2))", "BeginTime": $0.element.0, "EndTime": $0.element.1] }
        let monday = RotationResolver(scheme: .none, firstWeekday: .monday).startOfWeek(containing: today)
        return [nil, monday, monday.adding(days: 7)].map { start in
            if start != nil {
                for day in days.indices where chance(2) {
                    if !days[day].isEmpty, chance(2) { days[day].remove(at: int(days[day].count)) }
                    if chance(2) { days[day].append(atom(cycles)) }
                    if !days[day].isEmpty { days[day][int(days[day].count)]["Room"] = pick(["U3", "", "U1"]) }
                    if chance(8) { days[day] = [] }
                }
            }
            let rows: [Object] = days.enumerated().map { index, atoms in
                let date = start.map { $0.adding(days: index) }
                // The atoms of a day in two slots.
                return ["DayAbbrev": ["po", "út", "St", "ČT", "pá"][index], "Date": date.map { "\($0.day).\($0.month)." } ?? "", "DayOff": chance(4), "DayOffName": atoms.isEmpty ? pick(["", "volno", " "]) : "",
                        "Hours": [["Atoms": Array(atoms.prefix(2))], ["Atoms": Array(atoms.dropFirst(2))]] as [Object]]
            }
            let data = String(decoding: try! JSONSerialization.data(withJSONObject: ["Hours": hours, "Days": rows] as Object, options: [.sortedKeys]), as: UTF8.self)
            let select = "<select id=\"selectedClass\"><option></option><option value=\"ZA\">1.A</option><option value=\"ZB\"\(chance(30) ? "" : " selected=\"selected\"")>\n 2.&#65;\n</option></select>"
            var bytes = Array((select + "<input type=\"radio\" name=\"options\" value=\"Actual\"><script>const timetableData = " + data + ";\n</script>").utf8)
            if chance(8) {
                for _ in 0...int(4) {
                    let index = int(bytes.count)
                    switch int(3) {
                    case 0: bytes[index] = UInt8(int(256))
                    case 1: bytes.remove(at: index)
                    default: bytes.insert(contentsOf: Array(pick(["\"", "<", "\u{301}", "&#x41;", "{", "]", "\u{600}", "\u{E33}", "\u{102B}"]).utf8), at: index)
                    }
                }
            }
            return Data(bytes)
        }
    }
}

private func lines(_ trio: [Data], today: LocalDate, isFull: Bool) -> [String] {
    var pages: [BakalariPage] = [], out: [String] = []
    for (data, kind) in zip(trio, BakalariWeekKind.allCases) {
        out += read { let page = try BakalariPage(answer: data, kind: kind, today: today); pages.append(page); return lines(page) }
    }
    return out + read {
        guard let permanent = pages.first(where: { $0.week?.kind == .permanent }) else { return [] }
        return try lines(BakalariTimetable(permanent: permanent), className: permanent.selectedClassName ?? "", dated: pages.filter { $0.week?.kind != .permanent }, today: today, isFull: isFull)
    }
}

func writeBakalari(to file: URL, count: Int = 100, seed: UInt64 = 1) throws {
    var sections: [String: [String]] = [:]
    for address in addresses { sections["address|" + address] = read { [line("K", try BakalariSchool(address: address).key)] } }
    for host in hosts { sections["host|" + host] = [BakalariSchool.isPublicHost(host) ? "1" : "0"] }
    for base in schools {
        let school = try BakalariSchool(address: base)
        for target in Set(targets("https://" + school.key) + others) {
            sections["owns|\(base)|\(target)"] = [URL(string: target).map { (school.owns($0) ? "1" : "0") + (BakalariFinder.owns($0) ? "1" : "0") } ?? "00"]
        }
        for id in ["ZB", "1Q_a-9", "..", "a/b", "", "a b", "%2e", String(repeating: "Z", count: 64), String(repeating: "Z", count: 65), "Ž", "Z\u{301}"] {
            sections["request|\(base)|\(id)"] = read {
                try ([.classList(school)] + BakalariWeekKind.allCases.map { try .timetable(school, $0, classID: id) }).map { (request: BakalariRequest) in
                    line("Q", request.url.absoluteString, request.description, request.headers.sorted { $0.key < $1.key }.map { $0.key + "=" + $0.value }, school.owns(request.url))
                }
            }
        }
    }
    for base in ["", schools[0], schools[1]] {
        let request = base.isEmpty ? BakalariRequest.towns : try .timetable(BakalariSchool(address: base), .permanent, classID: "ZB")
        func outcome(_ status: Int, _ location: String) {
            sections["outcome|\(base)|\(status)|\(location)"] = switch request.outcome(status: status, location: location == "-" ? nil : location) {
            case .answer: ["A"]
            case .redirect(let url): ["R|" + url.absoluteString]
            case .failure(let error): ["E|" + error.rawValue]
            }
        }
        for location in locations { outcome(302, location) }
        for status in [0, 100, 199, 200, 204, 299, 300, 304, 399, 400, 401, 403, 404, 408, 410, 418, 429, 499, 500, 503, 599, 600, -1] { outcome(status, "-") }
    }
    for town in ["Vzorov", "Ukázkov n. Vltavou", "../x?y#z", "a/b?c", "", ".", "Ústí nad Labem", "Cafe\u{301}", "a%20b", "~-_", "👩‍🏫", "a/", "/", "a//"] {
        let request = BakalariRequest.schools(inTown: town)
        sections["town|" + town] = [line("Q", request.url.absoluteString, request.description, BakalariFinder.owns(request.url))]
    }
    for stored in [#"{"host":"skola.example","path":"/"}"#, #"{"host":"skola.example","port":null,"path":"/a"}"#, #"{"host":"localhost","path":"/"}"#, #"{"host":"skola.example","path":"/../"}"#,
                   #"{"host":"skola.example","port":0,"path":"/"}"#, #"{"host":"skola.example","port":443,"path":"/"}"#, #"{"host":"skola.example","port":-5,"path":"/"}"#, #"{"host":"skola.example","port":4443,"path":"/b/"}"#,
                   #"{"host":"u@skola.example","path":"/"}"#, #"{"host":"skola.example/x","path":"/"}"#, #"{"host":"skola.example","path":"b"}"#, #"{"host":"skola.example","path":":8/b"}"#, #"{"host":"skola.example"}"#, "{}", "[]", #"{"host":1,"path":"/"}"#] {
        sections["school|" + stored] = read { ["J|" + (try compact(tree(JSONDecoder().decode(BakalariSchool.self, from: Data(stored.utf8)))))] }
    }
    for more in ["", #","groups":{"A1|A2":"A1"}"#, #","groups":null"#, #","groups":[]"#, #","weekShift":6"#, #","weekShift":-6"#, #","weekShift":7"#, #","weekShift":-7"#, #","weekShift":9223372036854775807"#, #","weekShift":"1""#, #","weekShift":1.5"#,
                 #","weekAnchor":{"date":"2027-01-11","week":2}"#, #","weekAnchor":{"date":"2027-01-11","week":-9223372036854775808,"isoWeekParityOffset":9223372036854775807}"#, #","weekAnchor":{"date":"x","week":2}"#, #","weekAnchor":{"week":2}"#] {
        let stored = #"{"classID":"ZB","className":"2.A""# + more + "}"
        sections["selection|" + stored] = read {
            let selection = try JSONDecoder().decode(BakalariTimetable.Selection.self, from: Data(stored.utf8))
            let page = try BakalariPage(answer: Data(text("permanent.html").utf8), kind: .permanent, today: LocalDate("2027-01-11")!)
            let school = try BakalariSchool(address: schools[0])
            return try ["J|" + compact(tree(selection))] + read { try lines(scoped(BakalariTimetable(permanent: page).snapshot(school: school, selection: selection, today: LocalDate("2027-01-11")!), school)) }
        }
    }
    for html in ["a &amp; b &#x10FFFF; &#xD800; &bogus; &#99999999999; <", "&", "&;", "&#;", "&#x;", "&#x+41;", "&#+65;", "&#-0;", "&#x-0;", "&#_1;", "&amp&amp;", "&#00000000065;", "&#0000000065;", "&#000000065;", "<", "<<a>b>", "a<b", "&#60;b>", "&lt\u{37E}", "&\u{301}amp;", "&amp;\u{301}", "&amp\u{301};",
                 "\r\n&#13;&#10;", "a\u{301}<b>\u{301}</b>", "&#x0;", "&#X41;", "&#xfffe;", "&#1632;", "&#٣;"] { sections["html|" + html] = [BakalariPage.htmlText(html[...])] }
    for time in ["8:00", " 08:05:00 ", "", "8", "24:00", "8:60", "08:00:00:00", "٨:٠٠", "+8:00", "008:00", "8:0", "8:00:xx", "8:00:99", "8:", ":8", "8 :00", "８:00", "8:0\u{301}0"] { sections["time|" + time] = [line("", BakalariWeek.time(time))] }
    for near in ["2026-12-31", "2027-01-03", "2027-01-11", "2027-03-28", "2028-02-27", "2026-10-25", "0001-01-03", "9999-12-30"] {
        for date in ["28.12.", "1.1.", "4.1.", "31.12.", "11.1.", "18.1.", "25.1.", "26.1.", "28.3.", "25.10.", "29.2.", "1.13.", "0.1.", "x.1.", "", ".", "4.1.2027", "4.1.27", "4.1.2031", "04.01.", " 4.1. ", "4. 1.", "..4..1..", "4.1.1.1", "00004.1.", "٤.1.", "4,1"] {
            sections["date|\(near)|\(date)"] = [line("", BakalariWeek.date(date, near: LocalDate(near)!))]
        }
    }
    let towns = try BakalariFinder.towns(answer: Data(text("municipality.json").utf8))
    let list = try BakalariFinder.schools(answer: Data(text("town.json").utf8))
    for query in ["vzorov", "PRIKLADNA lhota", "  ", "", "a", "n. v", "ž", "skola zakladni", "stredni", "\u{301}", "vzorov,", "ß"] {
        sections["search|" + query] = BakalariFinder.search(query, in: towns, text: \.name).map(\.name) + ["-"] + BakalariFinder.search(query, in: list, text: { $0.name + " " + $0.town }).map(\.id)
    }
    for answer in try [text("municipality.json"), text("town.json"), "", "null", "{}", "[]", "<html>", "[null]", "[{\"name\":5}]", "[{\"schoolCount\":\"1\"}]", "[{\"name\":\"b\",\"schoolCount\":-4},{\"name\":\"a\",\"schoolCount\":99999999999},{\"name\":\"a\"}]", "[{\"name\":\"a\"},]",
                       "{\"schools\":[]}", "{\"schools\":null}", "{\"schools\":{}}", "{\"name\":\"V\",\"schools\":[{\"name\":\"Č 10\",\"schoolUrl\":\" x \"},{\"name\":\"Č 9\",\"schoolUrl\":\"y\",\"id\":\"\\u202ea\"},{\"name\":\"C\",\"schoolUrl\":\"\"},{\"name\":\"D\"},{\"schoolUrl\":\"z\"}]}",
                       "{\"name\":\"V\",\"schools\":[{\"name\":\"x\",\"schoolUrl\":\"\(String(repeating: "á", count: 151))\"}]}", "\u{FEFF}[]", "[1e400]"] {
        let data = Data(answer.utf8)
        sections["finder|" + data.base64EncodedString()] = read { try BakalariFinder.towns(answer: data).map { line("T", $0.name, $0.schoolCount) } }
            + read { try BakalariFinder.schools(answer: data).map { line("S", $0.id, $0.name, $0.town, $0.address) } }
    }
    func page(_ kind: String, _ data: Data) {
        sections["page|\(kind)|2027-01-11|" + data.base64EncodedString()] = read { lines(try BakalariPage(answer: data, kind: BakalariWeekKind(rawValue: kind), today: LocalDate("2027-01-11")!)) }
    }
    for (kind, text) in hostilePages { page(kind, Data(text.utf8)) }
    // Bytes that are no UTF-8.
    for bytes: [UInt8] in [[0xFF], [0xC3], [0xC3, 0x28], [0xED, 0xA0, 0x80], [0xED, 0xA0], [0xED, 0xBF, 0xBF, 0x80], [0xED, 0x9F], [0xED], [0xED, 0xED, 0xA0], [0xF0, 0x9F], [0xF0, 0x9F, 0x41], [0xE2, 0x82], [0xC0, 0xAF], [0xF8, 0x88, 0x80, 0x80, 0x80], [0xF4, 0x90, 0x80, 0x80], [0xE0, 0x80, 0x80], [0x80, 0x80]] {
        page("-", Data("<select id=\"selectedClass\"><option value=\"a\" selected>x".utf8) + Data(bytes) + Data("y</option></select>".utf8))
    }
    for name in ["permanent.html", "actual.html", "next.html", "class-list.html", "sign-in.html", "holiday-permanent.html"] {
        let data = Data(try text(name).utf8)
        for kind in ["-"] + BakalariWeekKind.allCases.map(\.rawValue) {
            for today in ["2027-01-04", "2027-01-11", "2027-01-17", "2027-02-15"] {
                sections["fixture|\(name)|\(kind)|\(today)"] = read { lines(try BakalariPage(answer: data, kind: BakalariWeekKind(rawValue: kind), today: LocalDate(today)!)) }
            }
        }
    }
    // The fixture class read on other days: the change of year with ISO week 53, both clock changes, a leap day.
    for day in ["2026-10-23", "2026-10-24", "2026-10-25", "2026-10-26", "2026-12-21", "2026-12-28", "2026-12-31", "2027-01-01", "2027-01-03", "2027-01-04", "2027-01-11", "2027-01-13", "2027-01-17", "2027-03-26", "2027-03-27", "2027-03-28", "2027-03-29", "2028-02-29"] {
        let today = LocalDate(day)!, monday = RotationResolver(scheme: .none, firstWeekday: .monday).startOfWeek(containing: today)
        sections["days|" + day] = lines([Data(try text("permanent.html").utf8), try moved("actual.html", from: LocalDate("2027-01-11")!, to: monday),
                                        try moved("next.html", from: LocalDate("2027-01-18")!, to: monday.adding(days: 7))], today: today, isFull: true)
    }
    var maker = PageMaker(rng: SplitMix(state: seed))
    for _ in 0..<count {
        let today = LocalDate("2026-12-14")!.adding(days: maker.int(120)), trio = maker.trio(today: today)
        sections["fuzz|\(today)|" + trio.map { $0.base64EncodedString() }.joined(separator: "|")] = lines(trio, today: today, isFull: false)
    }
    try json(sections).write(to: file)
    print(sections.count, "Bakaláři cases")
}

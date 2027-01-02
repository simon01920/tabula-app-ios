import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC_BAKALARI §5: damaged, changed and hostile pages. A changed structure is a clear error, never a guessed timetable;
/// caps on size, rows and nesting; work stays linear in the answer.
@Suite("Bakaláři hostile input")
struct BakalariHostileTests {
    static let today = BakalariTimetableTests.today

    /// The permanent fixture with its `timetableData` replaced.
    static func page(data: String) throws -> Data {
        let text = try BakalariTimetableTests.text("permanent.html")
        let start = try #require(text.range(of: "const timetableData = "))
        let end = try #require(text.range(of: ";\n        self.SetStackLevels"))
        return Data((text[..<start.upperBound] + data + text[end.lowerBound...]).utf8)
    }

    static func atom(_ begin: String = "08:00:00", _ end: String = "08:45:00", subject: String = "Matematika", type: String = "atom",
                     groups: String = "", extra: String = "") -> String {
        "{\"Type\":\"\(type)\",\"SubjectText\":\"\(subject)\",\"SubjectAbbrev\":\"M\",\"Teacher\":\"VZ\",\"TeacherFullname\":\"Mgr. Jana Vzorová\","
            + "\"Room\":\"U12\",\"RoomFullName\":\"Učebna 12\",\"GroupsNames\":\"\(groups)\",\"CycleAbbreviations\":[],\"Begin\":\"\(begin)\","
            + "\"End\":\"\(end)\",\"HasChanged\":false,\"InfoChangeCode\":2\(extra)}"
    }

    static func data(days: [String], hours: String = "[{\"Caption\":\"1\",\"BeginTime\":\"8:00\",\"EndTime\":\"8:45\"}]") -> String {
        "{\"Hours\":\(hours),\"Days\":[" + days.joined(separator: ",") + "]}"
    }

    static func day(_ abbrev: String, _ atoms: [String], date: String = "") -> String {
        "{\"DayAbbrev\":\"\(abbrev)\",\"Date\":\"\(date)\",\"DayOff\":false,\"DayOffName\":\"\",\"Hours\":[{\"Atoms\":[" + atoms.joined(separator: ",") + "]}]}"
    }

    static func decode(_ data: String, kind: BakalariWeekKind = .permanent) throws -> BakalariPage {
        try BakalariPage(answer: page(data: data), kind: kind, today: today)
    }

    @Test func changedStructureIsAnErrorNeverAGuess() throws {
        let ok = Self.data(days: [Self.day("po", [Self.atom()])])
        #expect(try Self.decode(ok).week?.days.first?.atoms.count == 1)
        let unreadable: [String] = [
            "{}", "[]", "{\"Days\":\"x\"}", "{\"Days\":[]}", "{\"Days\":null}",
            Self.data(days: Array(repeating: Self.day("po", []), count: 8)), // more than a week
            Self.data(days: [Self.day("po", []), Self.day("po", [])]), // a day twice
            Self.data(days: [Self.day("xx", [])]), // an unknown day name
            "{\"Hours\":[{\"Caption\":1}],\"Days\":[]}", // a number where text belongs
            Self.data(days: [Self.day("po", [Self.atom().replacingOccurrences(of: "\"InfoChangeCode\":2", with: "\"InfoChangeCode\":\"x\"")])]), // text for a number
            Self.data(days: [Self.day("po", [Self.atom().replacingOccurrences(of: "\"CycleAbbreviations\":[]", with: "\"CycleAbbreviations\":\"L\"")])]),
            "{\"Days\":[" + String(repeating: "[", count: 100) + String(repeating: "]", count: 100) + "]}", // nests too deep
            "{\"Days\":[{\"DayAbbrev\":\"po\"", // never closes
            "null",
        ]
        for bad in unreadable { #expect(throws: BakalariError.unreadable, "\(bad.prefix(80))") { try Self.decode(bad) } }
        // A dated week needs its dates.
        #expect(throws: BakalariError.unreadable) { try Self.decode(ok, kind: .actual) }
        // No marker at all, or a page that is not Bakaláři's.
        let noData = try BakalariTimetableTests.text("permanent.html").replacingOccurrences(of: "const timetableData", with: "const other")
        #expect(throws: BakalariError.unreadable) { try BakalariPage(answer: Data(noData.utf8), kind: .permanent, today: Self.today) }
        for page in ["", "<html><body>Not Found</body></html>", "{\"Days\":[]}", "\u{FEFF}<html>"] {
            #expect(throws: BakalariError.unreadable, "\(page)") { try BakalariPage(answer: Data(page.utf8), kind: .permanent, today: Self.today) }
        }
        // A timetable page without a class list: the school publishes none for classes.
        let noClasses = try BakalariTimetableTests.text("permanent.html").replacingOccurrences(of: "id=\"selectedClass\"", with: "id=\"other\"")
        #expect(throws: BakalariError.notPublished) { try BakalariPage(answer: Data(noClasses.utf8), kind: .permanent, today: Self.today) }
        let emptyList = "<select id=\"selectedClass\"><option></option></select><script>const timetableData = {\"Days\":[]};</script>"
        #expect(throws: BakalariError.notPublished) { try BakalariPage(answer: Data(emptyList.utf8), today: Self.today) }
    }

    @Test func oddAtomsAreCountedNotGuessed() throws {
        let page = try Self.decode(Self.data(days: [Self.day("po", [
            Self.atom(), Self.atom(type: "event"), Self.atom("9:00", "8:00"), Self.atom("x", "8:45"), Self.atom(subject: ""),
            Self.atom("13:10:00", "13:55:00", subject: "Tělesná výchova"), Self.atom(groups: "A1<br>B2, A1"),
        ]), Self.day("ÚT", [])]))
        let week = try #require(page.week)
        #expect(week.unreadable == 3 && week.days.map(\.weekday) == [.monday, .tuesday])
        #expect(week.days[0].atoms.map(\.groups) == [[], [], [], ["A1", "B2"]])
        // A subject given only by its abbreviation keeps it; times outside every bell period stay as times.
        let (snapshot, leftOut) = try BakalariTimetable(permanent: page)
            .snapshot(school: BakalariTimetableTests.school, selection: .init(classID: "ZB", className: "2.A"), today: Self.today)
        #expect(leftOut.unplaced == 3 && leftOut.total == 3 && snapshot.timetable?.lessons.count == 4)
        #expect(snapshot.timetable?.lessons.contains { $0.subjectID == "M" } == true)
        #expect(snapshot.timetable?.lessons.contains { $0.start == Fixture.time("13:10") && $0.periodID == nil } == true)
    }

    @Test func cyclesTabulaCannotHoldAreCounted() throws {
        func cycles(_ labels: [[String]]) throws -> BakalariTimetable.LeftOut {
            let atoms = labels.map { Self.atom().replacingOccurrences(of: "\"CycleAbbreviations\":[]", with: "\"CycleAbbreviations\":[" + $0.map { "\"\($0)\"" }.joined(separator: ",") + "]") }
            let page = try Self.decode(Self.data(days: [Self.day("po", atoms)]))
            return try BakalariTimetable(permanent: page).snapshot(school: BakalariTimetableTests.school,
                                                                   selection: .init(classID: "ZB", className: "2.A"), today: Self.today).1
        }
        // One cycle seen: its length is unknown. Seven cycles: more than a week cycle holds. Every cycle named = every week.
        #expect(try cycles([["L"]]).unsupportedWeeks == 1)
        #expect(try cycles([["1"], ["2"], ["3"], ["4"], ["5"], ["6"], ["7"]]).unsupportedWeeks == 7)
        #expect(try cycles([["1", "2", "3", "4", "5", "6", "7"], ["1"], ["2"], ["3"], ["4"], ["5"], ["6"], ["7"]]).unsupportedWeeks == 7)
        #expect(try cycles([["1"], ["2"], ["3"], ["4"], ["5"], ["6"]]).total == 0)
    }

    @Test func capsOnSizeRowsAndText() throws {
        #expect(throws: BakalariError.tooLarge) { try BakalariPage(answer: Data(count: BakalariPage.maxBytes + 1), today: Self.today) }
        let atoms = Array(repeating: Self.atom(), count: BakalariWeek.maxAtoms + 1)
        #expect(throws: BakalariError.tooLarge) { try Self.decode(Self.data(days: [Self.day("po", atoms)])) }
        let options = String(repeating: "<option value=\"Z\">1.A</option>", count: BakalariPage.maxClasses + 1)
        #expect(throws: BakalariError.tooLarge) {
            try BakalariPage(answer: Data("<select id=\"selectedClass\">\(options)</select>".utf8), today: Self.today)
        }
        // Names lose control and direction characters, character references are read, tags are dropped.
        let select = "<select id=\"selectedClass\"><option value=\"Z&#49;\" selected=\"selected\">2.&#65;\u{202E}<b>x</b>\u{0000}</option>"
            + "<option value=\"\">no id</option><option value=\"Z2\"></option><option value=\"\(String(repeating: "Z", count: 65))\">long</option></select>"
        let page = try BakalariPage(answer: Data(select.utf8), today: Self.today)
        #expect(page.classes == [.init(id: "Z1", name: "2.A x")] && page.selectedClassName == "2.A x")
        #expect(BakalariPage.htmlText("a &amp; b &#x10FFFF; &#xD800; &bogus; &#99999999999; <".dropFirst(0)) == "a & b \u{10FFFF} &#xD800; &bogus; &#99999999999; ")
    }

    /// Work is linear in the answer: the most options allowed followed by thousands of unclosed tags, a page of quotes and brackets,
    /// and the largest week allowed in one period, changed in both dated weeks. (No wall-clock assertion, house rule.)
    @Test func hostilePagesStayLinear() throws {
        let options = String(repeating: "<option value=\"Z\">1.A</option>", count: BakalariPage.maxClasses - 1)
        let junk = "<select id=\"selectedClass\">" + options + String(repeating: "<b><", count: 100_000)
        #expect(try BakalariPage(answer: Data(junk.utf8), today: Self.today).classes.count == BakalariPage.maxClasses - 1)
        let open = "<select id=\"selectedClass\">" + String(repeating: "<option value=\"a\"", count: 100_000)
        #expect(throws: BakalariError.unreadable) { try BakalariPage(answer: Data(open.utf8), today: Self.today) }
        let radios = "<select id=\"selectedClass\"><option value=\"Z\">1</option></select>" + String(repeating: "name=\"options\" value=\"Actual\" ", count: 100_000)
        #expect(try BakalariPage(answer: Data(radios.utf8), today: Self.today).offeredWeeks == [.actual])
        let quotes = "<select id=\"selectedClass\"><option value=\"Z\">1</option></select>const timetableData = {\"" + String(repeating: "{[\\\"", count: 500_000)
        #expect(throws: BakalariError.unreadable) { try BakalariPage(answer: Data(quotes.utf8), kind: .permanent, today: Self.today) }
        let count = BakalariWeek.maxAtoms / 2
        let groups = (0..<count).map { Self.atom(groups: "G\($0)") }
        let permanent = try Self.decode(Self.data(days: [Self.day("po", groups + Array(repeating: Self.atom(), count: count))]))
        let timetable = try BakalariTimetable(permanent: permanent)
        #expect(timetable.divisions.first?.groups.count == count)
        let changed = (0..<count).map { Self.atom(subject: "S\($0)") }
        let dated = try [("po", "11.1.", BakalariWeekKind.actual), ("po", "18.1.", .next)].map { abbrev, date, kind in
            try Self.decode(Self.data(days: [Self.day(abbrev, changed + groups, date: date)]), kind: kind)
        }
        let selection = BakalariTimetable.Selection(classID: "ZB", className: "2.A", groups: [timetable.divisions[0].key: "G0"])
        let (snapshot, _) = try timetable.snapshot(school: BakalariTimetableTests.school, selection: selection, dated: dated, today: Self.today)
        #expect(snapshot.changes?.items.isEmpty == false)
    }
}

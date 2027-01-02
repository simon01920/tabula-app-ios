import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC_OPTIVUM §5a: damaged, changed and hostile pages. A changed layout is a clear error, never a guessed timetable;
/// caps on size, rows, cells and lessons; work stays linear in the page (no wall-clock assertion, house rule).
@Suite("Optivum hostile input")
struct OptivumHostileTests {
    static let meta = "<meta name=\"description\" content=\"Plan lekcji oddziału 2A utworzony za pomocą programu Plan lekcji Optivum firmy VULCAN\">"
    static let header = "<tr><th>Nr</th><th>Godz</th><th>Poniedziałek</th><th>Wtorek</th></tr>"

    /// A class page of class 2A with these table rows.
    static func page(_ rows: String, header: String = header, head: String = meta) -> Data {
        Data(("<html><head>" + head + "<title>Plan lekcji oddziału - 2A</title></head><body><span class=\"tytulnapis\">2A</span>"
              + "<table class=\"tabela\">" + header + rows + "</table><p>Obowiązuje od: 11.01.2027</p></body></html>").utf8)
    }

    static func row(_ cells: [String], label: String = "1", times: String = "8:00- 8:45") -> String {
        "<tr><td class=\"nr\">\(label)</td><td class=\"g\">\(times)</td>" + cells.map { "<td class=\"l\">\($0)</td>" }.joined() + "</tr>"
    }

    static let lesson = "<span class=\"p\">matematyka</span> <a href=\"n1.html\" class=\"n\">Qa</a> <a href=\"s1.html\" class=\"s\">101</a>"

    @Test func changedLayoutIsAnErrorNeverAGuess() throws {
        let ok = try OptivumClassPage(answer: Self.page(Self.row([Self.lesson, "&nbsp;"])))
        #expect(ok.cells.count == 1 && ok.days == [.monday, .tuesday] && ok.validFrom == Fixture.date("2027-01-11"))
        let unreadable: [Data] = [
            Self.page(Self.row([Self.lesson]), header: "<tr><th>Nr</th><th>Godz</th><th>Monday</th></tr>"), // an unknown day name
            Self.page(Self.row([Self.lesson]), header: "<tr><th>Nr</th><th>Poniedziałek</th><th>poniedziałek</th></tr>"), // a day twice
            Self.page(Self.row([Self.lesson]), header: "<tr><th>Nr</th><th>Godz</th></tr>"), // no day at all
            Self.page(Self.row([Self.lesson]), header: ""), // no header
            Self.page(Self.row([Self.lesson, Self.lesson, Self.lesson])), // more lesson cells than days
            Data(("<html><head>" + Self.meta + "</head><body><span class=\"tytulnapis\">2A</span><p>brak planu</p></body></html>").utf8), // no table
            Data(("<html><head>" + Self.meta + "</head><body><table class=\"tabela\">" + Self.header + "</table></body></html>").utf8), // no class name
        ]
        for (index, bad) in unreadable.enumerated() {
            #expect(throws: OptivumError.unreadable, "case \(index)") { try OptivumClassPage(answer: bad) }
        }
        // Not Optivum at all: no meta naming it, or one that only mentions it in the text.
        for bad in ["", "\u{FEFF}<html>", "<html><body>Optivum</body></html>", "<meta name=\"keywords\" content=\"Optivum\">", "{\"Days\":[]}"] {
            #expect(throws: OptivumError.notOptivum, "\(bad)") { try OptivumClassPage(answer: Data(bad.utf8)) }
            #expect(throws: OptivumError.notOptivum, "\(bad)") { try OptivumClassList(answer: Data(bad.utf8)) }
        }
        // The meta in another case, quoting or order, and a generator meta, are Optivum's.
        for head in ["<META NAME=description CONTENT='Plan lekcji OPTIVUM'>", "<meta content=\"x Optivum\" name=\"Generator\">"] {
            #expect(try OptivumClassPage(answer: Self.page(Self.row([Self.lesson, ""]), head: head)).cells.count == 1, "\(head)")
        }
    }

    /// An empty plan, or one whose cells cannot be read, is never "no lessons".
    @Test func emptyOrUnreadablePlanIsNeverNoLessons() throws {
        let empty = try OptivumClassPage(answer: Self.page(Self.row(["&nbsp;", " "]) + Self.row(["", "&nbsp;"], label: "2", times: "8:55- 9:40")))
        #expect(throws: OptivumError.empty) { try OptivumTimetable(page: empty) }
        // Teacher or room without a subject, a code alone: counted, the rest read.
        let odd = try OptivumClassPage(answer: Self.page(Self.row(["<span class=\"n\">Qa</span> <span class=\"s\">101</span>",
                                                                   "<span class=\"p\">#w07</span><br>" + Self.lesson])))
        #expect(odd.unreadable == 2 && odd.cells.map(\.weekday) == [.tuesday])
        let (snapshot, leftOut) = try OptivumTimetable(page: odd).snapshot(school: OptivumTests.school, selection: .init(className: "2A"))
        #expect(leftOut.unplaced == 2 && leftOut.total == 2 && snapshot.timetable?.lessons.count == 1)
        // A class list without classes is not "no classes".
        let teachers = "<html><head>" + Self.meta + "</head><body><ul><li><a href=\"plany/n1.html\">Qa</a></li></ul></body></html>"
        #expect(throws: OptivumError.notPublished) { try OptivumClassList(answer: Data(teachers.utf8)) }
    }

    @Test func oldEncodingsAreReadOrRefused() throws {
        // An older export in ISO-8859-2 that says so: "Środa", "ś" and "ł" are read right.
        var latin2 = Data("<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=iso-8859-2\">".utf8) + Data(Self.meta.utf8)
        latin2 += Data("</head><body><span class=\"tytulnapis\">2A</span><table class=\"tabela\"><tr><th>Nr</th><th>Godz</th><th>".utf8)
        latin2 += Data([0xA6]) + Data("roda</th></tr><tr><td class=\"nr\">1</td><td class=\"g\">8:00-8:45</td><td class=\"l\"><span class=\"p\">wiedza o spo".utf8)
        latin2 += Data([0xB3]) + Data("ecze".utf8) + Data([0xF1]) + Data("stwie</span></td></tr></table></body></html>".utf8)
        let page = try OptivumClassPage(answer: latin2)
        #expect(page.days == [.wednesday] && page.cells.first?.lessons.first?.subject == "wiedza o społeczeństwie")
        // Windows-1250, whose "ą ś ź Ś" bytes differ from ISO-8859-2.
        let cp1250 = "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=windows-1250\">" + Self.meta
            + "</head><body><span class=\"tytulnapis\">2A</span><table class=\"tabela\"><tr><th>Nr</th><th>Godz</th><th>Środa</th></tr>"
            + "<tr><td class=\"nr\">1</td><td class=\"g\">8:00-8:45</td><td class=\"l\"><span class=\"p\">przyroda: źródła, ścieżka, łąka</span></td></tr></table></body></html>"
        let cp1250Data = try #require(cp1250.data(using: .windowsCP1250))
        #expect(cp1250Data != cp1250.data(using: .isoLatin2) && String(data: cp1250Data, encoding: .utf8) == nil)
        let cp1250Page = try OptivumClassPage(answer: cp1250Data)
        #expect(cp1250Page.days == [.wednesday] && cp1250Page.cells.first?.lessons.first?.subject == "przyroda: źródła, ścieżka, łąka")
        // Not UTF-8 and not saying which encoding: refused, never read into wrong letters.
        let unknown = Data(String(decoding: Self.page(Self.row([Self.lesson, ""])), as: UTF8.self).utf8) + Data([0xFF, 0xFE])
        #expect(throws: OptivumError.unreadable) { try OptivumClassPage(answer: unknown) }
    }

    @Test func capsOnSizeRowsCellsAndLessons() throws {
        #expect(throws: OptivumError.tooLarge) { try OptivumClassPage(answer: Data(count: OptivumHTML.maxBytes + 1)) }
        #expect(throws: OptivumError.tooLarge) { try OptivumClassList(answer: Data(count: OptivumHTML.maxBytes + 1)) }
        // 10 000 cells.
        let cells = Self.page(String(repeating: Self.row(["&nbsp;", "&nbsp;"]), count: 2_500))
        #expect(throws: OptivumError.tooLarge) { try OptivumClassPage(answer: cells) }
        let wide = Self.page("<tr>" + String(repeating: "<td class=\"l\"></td>", count: 10_000) + "</tr>")
        #expect(throws: OptivumError.tooLarge) { try OptivumClassPage(answer: wide) }
        // More rows than a day has periods.
        #expect(throws: OptivumError.tooLarge) { try OptivumClassPage(answer: Self.page(String(repeating: "<tr></tr>", count: OptivumClassPage.maxRows + 1))) }
        // More lessons in one cell than a period holds.
        let crowded = Array(repeating: Self.lesson, count: OptivumClassPage.maxLessonsPerCell + 1).joined(separator: "<br>")
        #expect(throws: OptivumError.tooLarge) { try OptivumClassPage(answer: Self.page(Self.row([crowded, ""]))) }
        let spans = String(repeating: "<span class=\"p\">a</span>", count: OptivumClassPage.maxLessonsPerCell + 1)
        #expect(throws: OptivumError.tooLarge) { try OptivumClassPage(answer: Self.page(Self.row([spans, ""]))) }
        // More classes than a school has.
        let links = (1...(OptivumClassList.maxClasses + 1)).map { "<a href=\"plany/o\($0).html\">K\($0)</a>" }.joined()
        #expect(throws: OptivumError.tooLarge) { try OptivumClassList(answer: Data(("<head>" + Self.meta + "</head>" + links).utf8)) }
        // A merged cell cannot claim more than the week or the rows allowed; names lose control and direction characters.
        let merged = try OptivumClassPage(answer: Self.page(Self.row(["<span class=\"p\">mate\u{202E}matyka\u{0000}</span>"]).replacingOccurrences(
            of: "<td class=\"l\">", with: "<td class=\"l\" colspan=\"99999\" rowspan=\"-5\">")))
        #expect(merged.cells.map(\.weekday) == [.monday, .tuesday] && merged.cells.allSatisfy { $0.span == 1 && $0.lessons.first?.subject == "matematyka" })
    }

    /// Work is linear in the page: thousands of unclosed or nested tags, a comment or tag that never closes, huge attributes,
    /// nested tables and a cell nested 100 000 spans deep all end, within the caps.
    @Test func hostilePagesEndAndStayWithinCaps() throws {
        let unclosed = Self.page(Self.row([String(repeating: "<span class=\"p\"><b><", count: 100_000), ""]))
        let read = try? OptivumClassPage(answer: unclosed)
        #expect(read == nil || read!.cells.count <= 2)
        let deep = String(repeating: "<span>", count: 100_000) + Self.lesson + String(repeating: "</span>", count: 100_000)
        let nested = try OptivumClassPage(answer: Self.page(Self.row([deep, ""])))
        #expect(nested.cells.first?.lessons.count == 1)
        // A subject span around 70 nested spans: every close still matches its open, so the subject is whole.
        let wrapped = "<span class=\"p\">" + String(repeating: "<span>", count: 70) + "mate" + String(repeating: "</span>", count: 70) + "matyka</span>"
        #expect(try OptivumClassPage(answer: Self.page(Self.row([wrapped, ""]))).cells.first?.lessons.map(\.subject) == ["matematyka"])
        let deepClassed = String(repeating: "<span class=\"p\">x", count: 50_000)
        #expect(throws: OptivumError.tooLarge) { try OptivumClassPage(answer: Self.page(Self.row(["", deepClassed]))) }
        let tables = String(repeating: "<table class=\"tabela\">", count: 50_000) + Self.row([Self.lesson, ""])
        #expect(throws: OptivumError.empty) { try OptivumTimetable(page: OptivumClassPage(answer: Self.page(tables))) }
        let comment = Self.page(Self.row([Self.lesson, ""]) + "<!-- " + String(repeating: "<td class=\"l\">x", count: 20_000))
        #expect(try OptivumClassPage(answer: comment).cells.count == 1)
        let neverCloses = Data((String(decoding: Self.page(Self.row([Self.lesson, ""])), as: UTF8.self) + "<td class=\"l\" " + String(repeating: "a", count: 500_000)).utf8)
        #expect(try OptivumClassPage(answer: neverCloses).cells.count == 1)
        let attribute = "<td class=\"l\" title=\"" + String(repeating: "\\\"'=", count: 150_000) + "\">x</td>"
        #expect(throws: OptivumError.unreadable) { try OptivumClassPage(answer: Self.page("<tr>" + attribute + attribute + attribute + "</tr>")) }
        let brackets = "<html><head>" + Self.meta + "</head>" + String(repeating: "<<a href=<", count: 200_000)
        #expect(throws: OptivumError.notPublished) { try OptivumClassList(answer: Data(brackets.utf8)) }
        let options = "<html><head>" + Self.meta + "</head><select name=\"oddzialy\">" + String(repeating: "<option value=\"1\"", count: 100_000)
        #expect(throws: OptivumError.notPublished) { try OptivumClassList(answer: Data(options.utf8)) }
        let entities = String(repeating: "&#x10FFFF;&bogus;&#99999999999;&", count: 20_000)
        #expect(try OptivumClassPage(answer: Self.page(Self.row(["<span class=\"p\">" + entities + "</span>", ""]))).cells.count == 1)
    }

    /// Only `SchoolSnapshot` fields leave the decoder: no teacher page, room page or address from the page is kept.
    @Test func onlyWhatTheSnapshotNamesIsKept() throws {
        let (snapshot, _) = try OptivumTests.timetable().snapshot(school: OptivumTests.school, selection: OptivumTests.pupil)
        let json = String(decoding: try JSONEncoder().encode(snapshot), as: UTF8.self)
        for leaked in ["n2.html", "s1.html", "plany", "vulcan", "Liceum", "#w07", "#e01"] { #expect(!json.contains(leaked), "\(leaked)") }
    }
}

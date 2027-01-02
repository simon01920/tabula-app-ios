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

    /// Names equal as numbers ("wf 1"/"wf 01", "1/2"/"01/2") keep one order however the cells come (a Set's order is random per
    /// process): the group questions, the snapshot's subjects and the planner's comparison stay the same between app starts.
    @Test func namesEqualAsNumbersKeepOneOrder() throws {
        func lesson(_ subject: String) -> String { "<span class=\"p\">\(subject)</span>" }
        let cells = ["wf 1-1/2", "wf 01-01/2", "wf 1-01/2", "wf 01-1/2", "wf 10", "wf 2"].map(lesson)
        let base = try OptivumClassPage(answer: Self.page(cells.enumerated().map { Self.row([$0.element, ""], label: "\($0.offset + 1)",
                                                                                          times: "\($0.offset + 8):00- \($0.offset + 8):45") }.joined()))
        var generator = SystemRandomNumberGenerator()
        for _ in 0..<200 {
            var page = base
            page.cells.shuffle(using: &generator)
            let timetable = try OptivumTimetable(page: page)
            #expect(timetable.divisions == [.init(key: "wf 01", groups: ["01/2", "1/2"]), .init(key: "wf 1", groups: ["01/2", "1/2"])])
            let groups = ["wf 01": "1/2", "wf 1": "01/2"]
            let subjects = try timetable.snapshot(school: OptivumTests.school, selection: .init(className: "2A", groups: groups)).0.subjects.map(\.name)
            #expect(subjects == ["wf 01", "wf 1", "wf 2", "wf 10"])
        }
    }

    /// A row with a `th` in it (a period label written as `th`) is read like any row: its lessons never vanish uncounted. A lesson
    /// cell inside the header row makes the page `unreadable`.
    @Test func lessonsInARowWithAHeadingCellAreRead() throws {
        let labelled = "<tr><th class=\"nr\">2</th><td class=\"g\">8:55- 9:40</td><td class=\"l\">" + Self.lesson + "</td><td class=\"l\"></td></tr>"
        let page = try OptivumClassPage(answer: Self.page(Self.row(["", Self.lesson]) + labelled))
        #expect(page.rows.map(\.label) == ["1", "2"] && page.cells.map(\.weekday) == [.tuesday, .monday] && page.cells.map(\.row) == [0, 1])
        #expect(page.unreadable == 0)
        let (snapshot, leftOut) = try OptivumTimetable(page: page).snapshot(school: OptivumTests.school, selection: .init(className: "2A"))
        #expect(snapshot.timetable?.lessons.map(\.externalID) == ["matematyka||2|1", "matematyka||1|2"] && leftOut.total == 0)
        let inHeader = Self.header.replacingOccurrences(of: "</tr>", with: "<td class=\"l\">" + Self.lesson + "</td></tr>")
        #expect(throws: OptivumError.unreadable) { try OptivumClassPage(answer: Self.page(Self.row([Self.lesson, ""]), header: inHeader)) }
        // A later `th` row whose period cannot be known (no times, or times that cannot be read) with a lesson: `unreadable`, never
        // a plan with lessons missing. The same row without a lesson (a repeated heading) changes nothing.
        for times in ["", "<td class=\"g\">8:55</td>", "<td class=\"g\">9:40- 8:55</td>"] {
            let untimed = "<tr><th class=\"nr\">2</th>" + times + "<td class=\"l\">" + Self.lesson + "</td><td class=\"l\"></td></tr>"
            #expect(throws: OptivumError.unreadable, "\(times)") { try OptivumClassPage(answer: Self.page(Self.row([Self.lesson, ""]) + untimed)) }
        }
        let repeated = try OptivumClassPage(answer: Self.page(Self.row([Self.lesson, ""]) + Self.header))
        #expect(repeated.cells.count == 1 && repeated.unreadable == 0)
    }

    /// A merged lesson that reaches into a repeated header row: that row is no period and has no times. Ending there, the lesson
    /// has no end time and is counted (`unplaced`); reaching on into the next period, it keeps the rows' own times (8:00–9:40).
    @Test func aMergedLessonOverARepeatedHeaderRow() throws {
        let merged = "<tr><td class=\"nr\">1</td><td class=\"g\">8:00- 8:45</td><td class=\"l\" rowspan=\"SPAN\">" + Self.lesson + "</td><td class=\"l\"></td></tr>"
        let next = "<tr><td class=\"nr\">2</td><td class=\"g\">8:55- 9:40</td><td class=\"l\"></td></tr>"
        let endsThere = try OptivumTimetable(page: OptivumClassPage(answer: Self.page(merged.replacingOccurrences(of: "SPAN", with: "2") + Self.header)))
        let (lost, leftOut) = try endsThere.snapshot(school: OptivumTests.school, selection: .init(className: "2A"))
        #expect(lost.timetable?.lessons.isEmpty == true && leftOut.unplaced == 1)
        let goesOn = try OptivumTimetable(page: OptivumClassPage(answer: Self.page(merged.replacingOccurrences(of: "SPAN", with: "3") + Self.header + next)))
        let (kept, none) = try goesOn.snapshot(school: OptivumTests.school, selection: .init(className: "2A"))
        let lesson = try #require(kept.timetable?.lessons.first)
        #expect(none.total == 0 && lesson.periodID == nil && lesson.start == Fixture.time("08:00") && lesson.end == Fixture.time("09:40"))
    }

    /// The time cell is split at "-" as a Character: a "-" that carries a combining mark, or follows a prepend sign, is not a split
    /// point (Android keeps the same rule), so the row has no times.
    @Test func aDashJoinedToAMarkDoesNotSplitTheTimes() throws {
        for times in ["8:00\u{0600}-8:45", "8:00-\u{0301}8:45"] {
            let page = try OptivumClassPage(answer: Self.page(Self.row([Self.lesson, ""], times: times)))
            #expect(page.rows.first?.start == nil && page.rows.first?.end == nil, "\(times.unicodeScalars.map { String($0.value, radix: 16) })")
        }
        #expect(try OptivumClassPage(answer: Self.page(Self.row([Self.lesson, ""], times: "8:00 -8:45"))).rows.first?.end == Fixture.time("08:45"))
    }

    /// The two older encodings are decoded by the core's own tables (Foundation's differ between Linux and Darwin): all 128 upper
    /// bytes against the standard codecs (Python's `iso8859_2` and `cp1250`, the five bytes cp1250 leaves undefined as U+0081…),
    /// equal to Android's. No upper byte can become markup or an ASCII letter.
    @Test func ownEncodingTablesMatchTheStandards() throws {
        let latin2: [UInt32] = [
            0x0080, 0x0081, 0x0082, 0x0083, 0x0084, 0x0085, 0x0086, 0x0087, 0x0088, 0x0089, 0x008A, 0x008B, 0x008C, 0x008D, 0x008E, 0x008F,
            0x0090, 0x0091, 0x0092, 0x0093, 0x0094, 0x0095, 0x0096, 0x0097, 0x0098, 0x0099, 0x009A, 0x009B, 0x009C, 0x009D, 0x009E, 0x009F,
            0x00A0, 0x0104, 0x02D8, 0x0141, 0x00A4, 0x013D, 0x015A, 0x00A7, 0x00A8, 0x0160, 0x015E, 0x0164, 0x0179, 0x00AD, 0x017D, 0x017B,
            0x00B0, 0x0105, 0x02DB, 0x0142, 0x00B4, 0x013E, 0x015B, 0x02C7, 0x00B8, 0x0161, 0x015F, 0x0165, 0x017A, 0x02DD, 0x017E, 0x017C,
            0x0154, 0x00C1, 0x00C2, 0x0102, 0x00C4, 0x0139, 0x0106, 0x00C7, 0x010C, 0x00C9, 0x0118, 0x00CB, 0x011A, 0x00CD, 0x00CE, 0x010E,
            0x0110, 0x0143, 0x0147, 0x00D3, 0x00D4, 0x0150, 0x00D6, 0x00D7, 0x0158, 0x016E, 0x00DA, 0x0170, 0x00DC, 0x00DD, 0x0162, 0x00DF,
            0x0155, 0x00E1, 0x00E2, 0x0103, 0x00E4, 0x013A, 0x0107, 0x00E7, 0x010D, 0x00E9, 0x0119, 0x00EB, 0x011B, 0x00ED, 0x00EE, 0x010F,
            0x0111, 0x0144, 0x0148, 0x00F3, 0x00F4, 0x0151, 0x00F6, 0x00F7, 0x0159, 0x016F, 0x00FA, 0x0171, 0x00FC, 0x00FD, 0x0163, 0x02D9]
        let windows1250: [UInt32] = [
            0x20AC, 0x0081, 0x201A, 0x0083, 0x201E, 0x2026, 0x2020, 0x2021, 0x0088, 0x2030, 0x0160, 0x2039, 0x015A, 0x0164, 0x017D, 0x0179,
            0x0090, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2013, 0x2014, 0x0098, 0x2122, 0x0161, 0x203A, 0x015B, 0x0165, 0x017E, 0x017A,
            0x00A0, 0x02C7, 0x02D8, 0x0141, 0x00A4, 0x0104, 0x00A6, 0x00A7, 0x00A8, 0x00A9, 0x015E, 0x00AB, 0x00AC, 0x00AD, 0x00AE, 0x017B,
            0x00B0, 0x00B1, 0x02DB, 0x0142, 0x00B4, 0x00B5, 0x00B6, 0x00B7, 0x00B8, 0x0105, 0x015F, 0x00BB, 0x013D, 0x02DD, 0x013E, 0x017C,
            0x0154, 0x00C1, 0x00C2, 0x0102, 0x00C4, 0x0139, 0x0106, 0x00C7, 0x010C, 0x00C9, 0x0118, 0x00CB, 0x011A, 0x00CD, 0x00CE, 0x010E,
            0x0110, 0x0143, 0x0147, 0x00D3, 0x00D4, 0x0150, 0x00D6, 0x00D7, 0x0158, 0x016E, 0x00DA, 0x0170, 0x00DC, 0x00DD, 0x0162, 0x00DF,
            0x0155, 0x00E1, 0x00E2, 0x0103, 0x00E4, 0x013A, 0x0107, 0x00E7, 0x010D, 0x00E9, 0x0119, 0x00EB, 0x011B, 0x00ED, 0x00EE, 0x010F,
            0x0111, 0x0144, 0x0148, 0x00F3, 0x00F4, 0x0151, 0x00F6, 0x00F7, 0x0159, 0x016F, 0x00FA, 0x0171, 0x00FC, 0x00FD, 0x0163, 0x02D9]
        #expect(OptivumHTML.latin2.map(\.value) == latin2 && OptivumHTML.windows1250.map(\.value) == windows1250)
        // All 256 bytes through the page decoder: a body of every byte after a head naming the charset.
        for (charset, upper) in [("iso-8859-2", latin2), ("windows-1250", windows1250)] {
            let head = Data("<head><meta charset=\"\(charset)\"></head>".utf8), all = Data((0...255).map { UInt8($0) })
            let decoded = String(decoding: try OptivumHTML(answer: head + all).bytes, as: UTF8.self).unicodeScalars.suffix(256)
            #expect(decoded.map(\.value) == (0..<128).map(UInt32.init) + upper, "\(charset)")
            #expect(!upper.contains { [0x3C, 0x3E, 0x22, 0x26].contains($0) || (0x41...0x5A).contains($0) || (0x61...0x7A).contains($0) }, "\(charset)")
        }
    }

    /// Only `SchoolSnapshot` fields leave the decoder: no teacher page, room page or address from the page is kept.
    @Test func onlyWhatTheSnapshotNamesIsKept() throws {
        let (snapshot, _) = try OptivumTests.timetable().snapshot(school: OptivumTests.school, selection: OptivumTests.pupil)
        let json = String(decoding: try JSONEncoder().encode(snapshot), as: UTF8.self)
        for leaked in ["n2.html", "s1.html", "plany", "vulcan", "Liceum", "#w07", "#e01"] { #expect(!json.contains(leaked), "\(leaked)") }
    }
}

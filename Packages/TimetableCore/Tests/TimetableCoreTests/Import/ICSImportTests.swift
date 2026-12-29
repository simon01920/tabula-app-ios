import Foundation
import Testing
@testable import TimetableCore

/// STUDENT_TOOLS §4: iCalendar reader, pattern finding, and the invariant "resolves to exactly the file's occurrences".
@Suite("Calendar import")
struct ICSImportTests {
    static let bratislava = CalendarContext(timeZone: Fixture.zone("Europe/Bratislava"), firstWeekday: .monday)
    static let today = Fixture.date("2026-12-28")

    static func calendar(_ lines: String) -> Data {
        Data(("BEGIN:VCALENDAR\nVERSION:2.0\n" + lines + "\nEND:VCALENDAR\n").replacingOccurrences(of: "\n", with: "\r\n").utf8)
    }

    static func event(_ lines: String, summary: String = "Math") -> String { "BEGIN:VEVENT\nSUMMARY:\(summary)\n\(lines)\nEND:VEVENT" }

    static func run(_ data: Data, context: CalendarContext = bratislava, languages: [String] = ["en"]) throws -> ICSImportResult {
        try ICSImport.result(from: data, timeZone: context.timeZone, today: today, languages: languages, name: "Timetable",
                             breakName: "No school")
    }

    /// What the timetable shows after the real share import: every resolved lesson of the period and a bit around it.
    static func resolved(_ payload: SharePayloadV1, context: CalendarContext = bratislava, padding: Int = 21) throws -> [ICSOccurrence] {
        var ids = SequentialIDGenerator(namespace: 0x1C5), clock = TestClock()
        let imported = try ShareImport.materialize(payload, ids: &ids, clock: &clock, now: Fixture.now)
        let database = try imported.inserted(into: TabulaDatabase(settings: AppSettings(meta: Fixture.meta())))
        #expect(database.validate().filter { $0.severity == .error }.isEmpty)
        let resolver = try #require(ScheduleResolver(database: database, timetableID: imported.timetable.id, context: context))
        let period = ICSImport.period(today: today)
        return resolver.days(in: LocalDateRange(start: period.start.adding(days: -padding), end: period.end.adding(days: padding)))
            .flatMap(\.entries).map {
                ICSOccurrence(date: $0.date, start: $0.startTime, end: $0.endTime, subject: $0.subject.name, lessonType: $0.lessonType, room: $0.room)
            }
    }

    static func lines(_ occurrences: some Sequence<ICSOccurrence>) -> [String] {
        occurrences.map { "\($0.date) \($0.start)-\($0.end) \($0.subject) \($0.lessonType?.rawValue ?? "-") \($0.room ?? "-")" }.sorted()
    }

    /// Imports, checks the invariant and returns the result.
    static func checked(_ data: Data, context: CalendarContext = bratislava, languages: [String] = ["en"]) throws -> ICSImportResult {
        let result = try run(data, context: context, languages: languages)
        #expect(try lines(resolved(result.payload, context: context)) == lines(result.occurrences))
        return result
    }

    static func dates(_ data: Data, context: CalendarContext = bratislava) throws -> [String] {
        try checked(data, context: context).occurrences.map { "\($0.date) \($0.start)" }
    }

    // MARK: Reader

    @Test func foldsEscapesAndParameters() throws {
        let data = Self.calendar("""
            X-WR-CALNAME:Zimn\u{FD} semester
            BEGIN:VEVENT
            summary;LANGUAGE="x;y:z":Lineárna algebra\\, geo
             metria \\; úvod\\nII \\\\ x
            LOCATION;ALTREP="http://a:b/;c":Miestnosť 12
            DTSTART;TZID="Europe/Bratislava";X-A=1:20270104T080000
            DTEND;TZID="Europe/Bratislava":20270104T093000
            BEGIN:VALARM
            SUMMARY:not this
            TRIGGER:-PT15M
            END:VALARM
            END:VEVENT
            """)
        let result = try Self.checked(data)
        #expect(Self.lines(result.occurrences) == ["2027-01-04 08:00-09:30 Lineárna algebra, geometria ; úvod II \\ x - Miestnosť 12"])
        #expect(result.payload.timetable.name == "Zimný semester" && result.notices.isEmpty)
    }

    @Test func foldInsideACharacterAndBareLineFeeds() throws {
        var bytes = Array("BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:F".utf8)
        bytes += [0xC3] + Array("\n ".utf8) + [0xA9] // é cut in two
        bytes += Array("\nDTSTART:20270104T080000\nDURATION:PT1H30M\nEND:VEVENT\nEND:VCALENDAR".utf8)
        let result = try Self.checked(Data([0xEF, 0xBB, 0xBF] + bytes))
        #expect(Self.lines(result.occurrences) == ["2027-01-04 08:00-09:30 Fé - -"])
    }

    // MARK: Rules

    @Test func rules() throws {
        let rule = { (rule: String, more: String) in
            try Self.dates(Self.calendar(Self.event("DTSTART;TZID=Europe/Bratislava:20270105T080000\nDTEND;TZID=Europe/Bratislava:20270105T090000\nRRULE:\(rule)\(more)")))
                .map { $0.dropFirst(5).prefix(5) }
        }
        #expect(try rule("FREQ=WEEKLY;COUNT=3", "") == ["01-05", "01-12", "01-19"])
        #expect(try rule("FREQ=DAILY;INTERVAL=2;UNTIL=20270109T070000Z", "") == ["01-05", "01-07", "01-09"])
        #expect(try rule("FREQ=DAILY;INTERVAL=2;UNTIL=20270109T065959Z", "") == ["01-05", "01-07"], "UNTIL is one hour behind the wall clock")
        #expect(try rule("FREQ=WEEKLY;BYDAY=TU,TH;UNTIL=20270114", "") == ["01-05", "01-07", "01-12", "01-14"])
        #expect(try rule("FREQ=DAILY;BYDAY=MO,TU;COUNT=3", "") == ["01-05", "01-11", "01-12"])
        // RFC 5545 §3.8.5.3: the same rule with another week start.
        #expect(try rule("FREQ=WEEKLY;INTERVAL=2;COUNT=4;BYDAY=TU,SU;WKST=MO", "") == ["01-05", "01-10", "01-19", "01-24"])
        #expect(try rule("FREQ=WEEKLY;INTERVAL=2;COUNT=4;BYDAY=TU,SU;WKST=SU", "") == ["01-05", "01-17", "01-19", "01-31"])
        // DTSTART counts even when the rule does not name its day.
        #expect(try rule("FREQ=WEEKLY;BYDAY=WE;COUNT=3", "") == ["01-05", "01-06", "01-13"])
        // EXDATE: with zone, UTC, without zone, whole day; excluded dates still count.
        #expect(try rule("FREQ=WEEKLY;COUNT=5", "\nEXDATE;TZID=Europe/Bratislava:20270105T080000\nEXDATE:20270112T070000Z,20270119T080000\nEXDATE;VALUE=DATE:20270126")
            == ["02-02"])
        #expect(try rule("FREQ=WEEKLY;COUNT=1", "\nRDATE;TZID=Europe/Bratislava:20270108T080000,20270105T080000\nRDATE;VALUE=PERIOD:20270111T070000Z/PT45M")
            == ["01-05", "01-08", "01-11"])
        for unsupported in ["FREQ=MONTHLY", "FREQ=WEEKLY;BYDAY=1MO", "FREQ=WEEKLY;INTERVAL=0", "FREQ=WEEKLY;BYSETPOS=1", "COUNT=3", "x",
                            "FREQ=WEEKLY;COUNT=3\nEXRULE:FREQ=WEEKLY", "FREQ=WEEKLY;INTERVAL=99999999999999999999"] {
            #expect(try rule(unsupported, "") == ["01-05"], "\(unsupported)")
        }
    }

    @Test func replacementsAndCancellations() throws {
        let master = Self.event("UID:a\nDTSTART;TZID=Europe/Bratislava:20270105T080000\nDTEND;TZID=Europe/Bratislava:20270105T090000\nRRULE:FREQ=WEEKLY;COUNT=5")
        let moved = Self.event("UID:a\nSEQUENCE:2\nRECURRENCE-ID;TZID=Europe/Bratislava:20270112T080000\nDTSTART;TZID=Europe/Bratislava:20270113T100000\nDTEND;TZID=Europe/Bratislava:20270113T110000")
        let older = Self.event("UID:a\nSEQUENCE:1\nRECURRENCE-ID;TZID=Europe/Bratislava:20270112T080000\nDTSTART:20270114T100000\nDTEND:20270114T110000")
        let cancelled = Self.event("UID:a\nRECURRENCE-ID:20270119T070000Z\nSTATUS:CANCELLED\nDTSTART:20270119T070000Z\nDTEND:20270119T080000Z")
        let whole = Self.event("UID:b\nSTATUS:cancelled\nDTSTART:20270106T080000\nDTEND:20270106T090000")
        let other = Self.event("UID:c\nRECURRENCE-ID:20270202T070000Z\nDTSTART:20270203T080000\nDTEND:20270203T090000")
        // The replacements may come before their series.
        #expect(try Self.dates(Self.calendar([moved, older, master, cancelled, whole, other].joined(separator: "\n")))
            == ["2027-01-05 08:00", "2027-01-13 10:00", "2027-01-26 08:00", "2027-02-02 08:00", "2027-02-03 08:00"])
    }

    // MARK: Time zones

    @Test func zones() throws {
        func times(_ zone: String, _ extra: String = "") throws -> (String, [ICSImportNotice]) {
            let data = Self.calendar(extra + Self.event("DTSTART;TZID=\(zone):20270601T080000\nDTEND;TZID=\(zone):20270601T090000"))
            let result = try Self.checked(data)
            return (result.occurrences[0].start.isoString, result.notices)
        }
        for same in ["Central Europe Standard Time", "W. Europe Standard Time", "Europe/Prague", "/freeassociation.sourceforge.net/Europe/Prague",
                     "/mozilla.org/20050126_1/Europe/Bratislava"] {
            #expect(try times(same) == ("08:00", []), "\(same)")
        }
        #expect(try times("GMT Standard Time") == ("09:00", [.convertedTimeZone("Europe/London")]))
        #expect(try times("/x.org/1/America/Argentina/Ushuaia").0 == "13:00")
        #expect(try times("Moon Time") == ("08:00", [.unknownTimeZone]))
        #expect(try times("My Zone", "BEGIN:VTIMEZONE\nTZID:My Zone\nX-LIC-LOCATION:Europe/London\nEND:VTIMEZONE\n").0 == "09:00")
        for (name, identifier) in WindowsTimeZones.identifiers where TimeZone(identifier: identifier) == nil {
            Issue.record("\(name): no zone \(identifier) on this platform")
        }
        #expect(WindowsTimeZones.identifiers.count == 142)
    }

    /// A UTC series keeps its instant, so its wall-clock time changes with daylight saving; a zoned one does not. The two
    /// zones below change on different days (14 and 28 March 2027).
    @Test func daylightSaving() throws {
        let series = { (start: String) in
            try Self.checked(Self.calendar(Self.event("\(start)\nDURATION:PT1H\nRRULE:FREQ=WEEKLY;COUNT=5")))
        }
        #expect(try series("DTSTART:20270308T070000Z").occurrences.map(\.start.isoString) == ["08:00", "08:00", "08:00", "09:00", "09:00"])
        #expect(try series("DTSTART;TZID=Europe/Bratislava:20270308T080000").payload.lessons.count == 1)
        #expect(try series("DTSTART;TZID=America/New_York:20270308T080000").occurrences.map(\.start.isoString)
            == ["14:00", "13:00", "13:00", "14:00", "14:00"])
    }

    // MARK: Pattern

    @Test func holidaysAndHoles() throws {
        // Lessons on Monday, Tuesday and Wednesday; two weeks off at Christmas, one single Tuesday lesson cancelled.
        let days = ["20261116", "20261117", "20261118"]
        let events = days.enumerated().map { index, day in
            // In typed steps: Apple's compiler cannot type-check the whole chain in time (CI, 2026-12-29).
            let first = LocalDate("2026-11-16")!
            let dates: [String] = (0..<14).map { (week: Int) -> String in first.adding(days: index + 7 * week).isoString }
            let holes: [String] = dates.filter { (date: String) -> Bool in
                (date >= "2026-12-21" && date <= "2027-01-01") || date == "2027-01-12"
            }
            let skipped: [String] = holes.map { (date: String) -> String in
                "EXDATE:\(date.replacingOccurrences(of: "-", with: ""))T080000"
            }
            return Self.event(("DTSTART:\(day)T080000\nDTEND:\(day)T090000\nRRULE:FREQ=WEEKLY;COUNT=14\n" + skipped.joined(separator: "\n"))
                .trimmingCharacters(in: .newlines), summary: "S\(index)")
        }
        let extra = Self.event("DTSTART:20270112T120000\nDTEND:20270112T130000", summary: "Visit")
        let payload = try Self.checked(Self.calendar((events + [extra]).joined(separator: "\n"))).payload
        #expect(payload.breaks == [ShareBreak(name: "No school", range: LocalDateRange(start: Fixture.date("2026-12-21"), end: Fixture.date("2026-12-30")), kind: .noSchool)])
        #expect(payload.lessons.count == 5, "Tuesday is split around 12 January, where another lesson takes place")
        #expect(payload.timetable.rotation == .none && payload.timetable.enabledDays == Weekday.workweek)
    }

    /// 2026 has 53 ISO weeks: "odd weeks" and "every second week" part in January 2027.
    @Test func alternatingWeeksOverALongYear() throws {
        let series = { (dates: [String]) in
            try Self.checked(Self.calendar(dates.map { Self.event("DTSTART:\($0)T080000\nDTEND:\($0)T090000") }.joined(separator: "\n"))).payload
        }
        let odd = try series(["20261116", "20261130", "20261214", "20261228", "20270104", "20270118", "20270201"])
        #expect(odd.lessons.count == 1 && odd.lessons[0].cycleWeeks == [1])
        #expect(odd.timetable.rotation == .weekCycle(WeekCycle(length: 2, anchor: .isoWeekParity(policy: .strict, offset: 0))))
        let second = try series(["20261116", "20261130", "20261214", "20261228", "20270111", "20270125", "20270208"])
        #expect(second.lessons.count == 1)
        #expect(second.timetable.rotation == .weekCycle(WeekCycle(length: 2, anchor: .referenceWeek(date: Fixture.date("2026-11-16"), cycleWeek: 1))))
        // Two dates are no rotation.
        #expect(try series(["20270104", "20270118"]).timetable.rotation == .none)
    }

    // MARK: Titles

    @Test func lessonTypesLeaveTheTitle() {
        let split = { (title: String, language: String) in
            let (subject, type) = ICSExpansion.splitTitle(title, languages: [language])
            return "\(subject)|\(type?.rawValue ?? "-")"
        }
        #expect(split("Physics (Lecture)", "en") == "Physics|lecture")
        #expect(split("Lecture: Physics 1", "en") == "Physics 1|lecture")
        #expect(split("Fyzika 2 - cvičenie", "sk") == "Fyzika 2|tutorial")
        #expect(split("Databázy (P)", "sk") == "Databázy|lecture")
        #expect(split("Databázy (P) skupina 3", "ja") == "Databázy (P) skupina 3|-")
        #expect(split("VL Analysis I", "de") == "Analysis I|lecture")
        #expect(split("Analysis I UE", "de") == "Analysis I|tutorial")
        #expect(split("INF-101, Seminar, Group B", "en") == "INF-101, Group B|seminar")
        #expect(split("PHYS_LEC_01", "en") == "PHYS_01|lecture" && split("E-Lab", "en") == "E-Lab|-")
        #expect(split("Chemistry Lab", "en") == "Chemistry|lab")
        #expect(split("Labor Economics", "en") == "Labor Economics|-")
        #expect(split("Seminar", "en") == "Seminar|seminar")
        #expect(split("Art ea", "en") == "Art ea|-")
        #expect(split("(((", "en") == "(((|-" && split("", "en") == "|-")
    }

    // MARK: Notices and errors

    @Test func whatIsLeftOutIsCounted() throws {
        let result = try Self.checked(Self.calendar([
            Self.event("DTSTART:20270104T080000\nDTEND:20270104T090000"),
            Self.event("DTSTART;VALUE=DATE:20270104\nRRULE:FREQ=YEARLY"), Self.event("DTSTART:20270105"),
            Self.event("DTSTART:20270104T220000\nDTEND:20270105T000000\nRRULE:FREQ=WEEKLY;COUNT=9"),
            Self.event("DTSTART:20270104T080000"), Self.event("DTSTART:20270104T080000\nDTEND:20270104T080000"),
            Self.event("DTSTART:20270104T080000\nDURATION:-PT1H"), Self.event("DTSTART:tomorrow"),
            Self.event("DTSTART:20270104T080000\nDTEND:20270104T090000", summary: " "),
            Self.event("DTSTART:20270106T080000\nDTEND:20270106T090000\nRRULE:FREQ=MONTHLY"),
        ].joined(separator: "\n")))
        #expect(result.occurrences.count == 2)
        #expect(result.notices == [.unsupportedRepeat(1), .allDay(2), .overMidnight(1), .unreadable(5)])
    }

    @Test func endlessAndOldRepetitionsAreCut() throws {
        let result = try Self.checked(Self.calendar(Self.event("DTSTART:20100104T080000\nDTEND:20100104T090000\nRRULE:FREQ=WEEKLY")))
        #expect(result.notices == [.onlyPeriod(LocalDateRange(start: Fixture.date("2025-12-28"), end: Fixture.date("2028-12-27")))])
        #expect(result.occurrences.count == 157 && result.payload.lessons.count == 1)
        #expect(throws: ICSImportError.noLessons) {
            try Self.run(Self.calendar(Self.event("DTSTART:20100104T080000\nDTEND:20100104T090000\nRRULE:FREQ=WEEKLY;COUNT=20")))
        }
    }

    @Test func typedErrors() {
        let failure = { (data: Data) -> ICSImportError? in
            do { _ = try Self.run(data) } catch let error as ICSImportError { return error } catch {}
            return nil
        }
        let good = Self.event("DTSTART:20270104T080000\nDTEND:20270104T090000")
        #expect(failure(Data()) == .notACalendar)
        #expect(failure(Data("<!DOCTYPE html><html><body>Sign in: now</body></html>".utf8)) == .notACalendar)
        #expect(failure(Data("END:VCALENDAR".utf8)) == .notACalendar)
        #expect(failure(Self.calendar("")) == .noLessons)
        #expect(failure(Data("BEGIN:VCALENDAR\n\(good)\n".utf8)) == .damaged)
        #expect(failure(Data("BEGIN:VCALENDAR\nBEGIN:VEVENT\nDTSTART:2027".utf8)) == .damaged)
        #expect(failure(Self.calendar("BEGIN:VEVENT\nSUMMARY:a\n" + good)) == .damaged)
        #expect(failure(Self.calendar(good + "\nEND:VEVENT")) == .damaged)
        #expect(failure(Self.calendar(String(repeating: "BEGIN:X\n", count: 100_000))) == .damaged)
        #expect(failure(Data(count: ICSImport.maxBytes + 1)) == .tooLarge)
        #expect(failure(Data(String(repeating: "\n", count: 200_001).utf8)) == .tooLarge)
        // 201 subjects do not fit a timetable.
        let many = (0..<201).map { Self.event("DTSTART:20270104T080000\nDTEND:20270104T090000", summary: "S\($0)") }.joined(separator: "\n")
        #expect(failure(Self.calendar(many)) == .tooLarge)
    }

    /// The slowest inputs found: each must end quickly, with a result or a typed error (debug build, generous limit).
    @Test func hostileInputIsFast() {
        let body = "DTSTART:19700101T080000\nDTEND:19700101T090000\nRRULE:FREQ=DAILY"
        let filler = String(repeating: "x", count: 5_000_000)
        let inputs: [(String, Data)] = [
            ("many endless rules", Self.calendar(Array(repeating: Self.event(body), count: 20_000).joined(separator: "\n"))),
            ("huge count", Self.calendar(Self.event("DTSTART:00010101T080000\nDURATION:PT1H\nRRULE:FREQ=DAILY;COUNT=9223372036854775807"))),
            ("one long line", Self.calendar(Self.event("DTSTART:20270104T080000\nDURATION:PT1H", summary: filler))),
            ("many commas", Self.calendar(Self.event("DTSTART:20270104T080000\nDURATION:PT1H\nRDATE:" + String(repeating: "20270104T080000,", count: 300_000)))),
            ("quoted parameter", Self.calendar("BEGIN:VEVENT\nSUMMARY;X=\"" + filler + "\nEND:VEVENT")),
            ("brackets", Self.calendar(Self.event("DTSTART:20270104T080000\nDURATION:PT1H", summary: String(repeating: "(", count: 4_000_000)))),
            ("no colons", Data(filler.utf8)), ("folds", Data(String(repeating: "\n ", count: 199_000).utf8)),
            ("zeros", Data(count: ICSImport.maxBytes)),
            // Every series with this UID has to leave out every replaced instance.
            ("many replacements", Self.calendar((0..<4_000).map { index in
                let stamp = "2027\(String(1_0101 + index / 1_440).suffix(4))T\(String(100 + index / 60 % 24).suffix(2))\(String(100 + index % 60).suffix(2))00"
                return Self.event("UID:a\nRECURRENCE-ID:\(stamp)\nDTSTART:\(stamp)\nDURATION:PT1M")
                    + "\n" + Self.event("UID:a\nDTSTART:\(stamp)\nDURATION:PT1M")
            }.joined(separator: "\n"))),
        ]
        for (name, data) in inputs {
            let clock = ContinuousClock()
            let time = clock.measure { _ = try? Self.run(data) }
            #expect(time < .seconds(10), "\(name): \(time)")
        }
    }

    @Test func theWorkOfReplacementsIsLimitedAndACancelledImportStops() async throws {
        func many(_ count: Int, series: Int) -> Data {
            let replacements = (0..<count).map {
                let minute = String(100 + $0 % 60).suffix(2), hour = String(100 + $0 / 60 % 24).suffix(2), day = String(101 + $0 / 1_440).suffix(2)
                return Self.event("UID:a\nRECURRENCE-ID:202701\(day)T\(hour)\(minute)00\nDTSTART:20270201T080000\nDURATION:PT1H")
            }
            return Self.calendar((replacements + Array(repeating: Self.event("UID:a\nDTSTART:20270104T080000\nDURATION:PT1H"), count: series))
                .joined(separator: "\n"))
        }
        #expect(throws: ICSImportError.tooLarge) { try Self.run(many(2_000, series: 600)) }   // 1.2 million exclusions
        _ = try Self.run(many(500, series: 1))
        let small = many(1, series: 1)
        let task = Task { () -> Bool in
            while !Task.isCancelled { await Task.yield() }
            return (try? Self.run(small)) == nil
        }
        task.cancel()
        #expect(await task.value)
    }

    /// Random damage never crashes and never breaks the invariant.
    @Test func mutatedFilesNeverCrash() throws {
        var rng = TestRNG(seed: 0x1C5)
        let base = Array(ICSGenerator.make(&rng).data)
        for _ in 0..<300 {
            var bytes = base
            for _ in 0..<Int.random(in: 1...6, using: &rng) {
                let index = Int.random(in: 0..<bytes.count, using: &rng)
                switch Int.random(in: 0..<3, using: &rng) {
                case 0: bytes[index] = UInt8.random(in: 0...255, using: &rng)
                case 1: bytes.remove(at: index)
                default: bytes.insert(contentsOf: bytes[max(0, index - 30)..<index], at: index)
                }
            }
            do { _ = try Self.run(Data(bytes)) } catch is ICSImportError {}
        }
    }

    // MARK: The invariant

    /// Generated calendars (see `ICSGenerator`): the file's occurrences, worked out day by day without the reader, are
    /// what the import finds and what the imported timetable shows.
    @Test func importedTimetableShowsExactlyTheFile() throws {
        var rng = TestRNG(seed: 20261228), budget = FailureBudget(limit: 3)
        for round in 0..<120 {
            let sample = ICSGenerator.make(&rng)
            let expected = Self.lines(sample.expected)
            if expected.isEmpty { continue }
            let result = try Self.run(sample.data, context: sample.context)
            let found = Self.lines(result.occurrences)
            let shown = try Self.lines(Self.resolved(result.payload, context: sample.context))
            for (name, lines) in [("reader", found), ("timetable", shown)] where lines != expected {
                let extra = Set(lines).subtracting(expected).sorted().prefix(3), missing = Set(expected).subtracting(lines).sorted().prefix(3)
                guard budget.record("round \(round) \(name): \(lines.count) of \(expected.count); extra \(extra) missing \(missing)") else { return }
            }
        }
    }

    /// The pattern finder alone, on sets no calendar would have: any set of dates comes back exactly.
    @Test func anySetOfDatesComesBack() throws {
        var rng = TestRNG(seed: 53), budget = FailureBudget(limit: 3)
        for round in 0..<150 {
            var occurrences: Set<ICSOccurrence> = []
            let start = LocalDate("2026-09-01")!.adding(days: Int.random(in: 0...200, using: &rng))
            let density = Int.random(in: 1...10, using: &rng), step = [1, 1, 2, 3].randomElement(using: &rng)!
            for lesson in 0..<Int.random(in: 1...4, using: &rng) {
                let first = start.adding(days: Int.random(in: 0...6, using: &rng))
                let hour = Int.random(in: 8...9, using: &rng)
                for week in stride(from: 0, to: Int.random(in: 1...40, using: &rng), by: step) where Int.random(in: 1...10, using: &rng) <= density {
                    occurrences.insert(ICSOccurrence(date: first.adding(days: 7 * week), start: LocalTime(hour: hour, minute: 0)!,
                                                     end: LocalTime(hour: hour, minute: 45)!, subject: "S\(lesson % 2)"))
                }
            }
            if occurrences.isEmpty { continue }
            let sorted = occurrences.sorted { ($0.date, $0.start, $0.subject) < ($1.date, $1.start, $1.subject) }
            let payload = ICSTimetable.payload(sorted, name: "T", breakName: "No school")
            if try Self.lines(Self.resolved(payload)) != Self.lines(occurrences) {
                guard budget.record("round \(round): \(sorted.map { "\($0.date) \($0.start)" })") else { return }
            }
        }
    }

    // MARK: Real exports

    @Test func ownExportComesBack() throws {
        let world = ExportTests.World()
        let rows = world.rows
        for zone in [nil, world.world.context.timeZone] {
            let data = ICSExport.data(rows: rows, labels: ExportTests.labels, timeZone: zone, stamp: Fixture.now, calendarName: "Škola")
            let result = try Self.checked(data, context: world.world.context)
            let expected = rows.filter { $0.status != .cancelled }.map {
                ICSOccurrence(date: $0.date, start: $0.start, end: $0.end, subject: $0.subject, room: $0.room)
            }
            #expect(Self.lines(result.occurrences) == Self.lines(expected))
            #expect(result.payload.timetable.name == "Škola" && result.notices.isEmpty)
        }
    }

    /// Google Calendar: IANA zones, a moved and a deleted instance, an endless rule, a birthday.
    @Test func googleCalendar() throws {
        let result = try Self.checked(Self.calendar("""
            PRODID:-//Google Inc//Google Calendar 70.9054//EN
            CALSCALE:GREGORIAN
            METHOD:PUBLISH
            X-WR-CALNAME:Uni
            X-WR-TIMEZONE:Europe/Bratislava
            BEGIN:VTIMEZONE
            TZID:Europe/Bratislava
            X-LIC-LOCATION:Europe/Bratislava
            BEGIN:DAYLIGHT
            TZOFFSETFROM:+0100
            TZOFFSETTO:+0200
            TZNAME:CEST
            DTSTART:19700329T020000
            RRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=-1SU
            END:DAYLIGHT
            END:VTIMEZONE
            BEGIN:VEVENT
            DTSTART;TZID=Europe/Bratislava:20260921T100000
            DTEND;TZID=Europe/Bratislava:20260921T113000
            RRULE:FREQ=WEEKLY;WKST=MO;UNTIL=20261213T225959Z;BYDAY=MO,WE
            EXDATE;TZID=Europe/Bratislava:20261026T100000
            DTSTAMP:20261228T100000Z
            UID:7kukuqrfedlm2f9t0vp8@google.com
            SEQUENCE:0
            STATUS:CONFIRMED
            SUMMARY:Algorithms (Lecture)
            LOCATION:FIIT\\, Aula Magna
            TRANSP:OPAQUE
            END:VEVENT
            BEGIN:VEVENT
            DTSTART;TZID=Europe/Bratislava:20261008T140000
            DTEND;TZID=Europe/Bratislava:20261008T153000
            UID:7kukuqrfedlm2f9t0vp8@google.com
            RECURRENCE-ID;TZID=Europe/Bratislava:20261007T100000
            SEQUENCE:1
            SUMMARY:Algorithms (Lecture)
            LOCATION:FIIT\\, Aula Magna
            END:VEVENT
            BEGIN:VEVENT
            DTSTART;TZID=Europe/Bratislava:20260922T180000
            DTEND;TZID=Europe/Bratislava:20260922T190000
            RRULE:FREQ=WEEKLY;BYDAY=TU
            UID:2@google.com
            SUMMARY:Choir
            END:VEVENT
            BEGIN:VEVENT
            DTSTART;VALUE=DATE:20270214
            DTEND;VALUE=DATE:20270215
            RRULE:FREQ=YEARLY
            UID:3@google.com
            SUMMARY:Birthday
            END:VEVENT
            """))
        let lectures = result.occurrences.filter { $0.subject == "Algorithms" }
        #expect(lectures.count == 23 && lectures.allSatisfy { $0.lessonType == .lecture && $0.room == "FIIT, Aula Magna" })
        #expect(lectures.contains { $0.date == Fixture.date("2026-10-08") } && !lectures.contains { $0.date == Fixture.date("2026-10-07") })
        #expect(result.payload.subjects.map(\.name) == ["Algorithms", "Choir"])
        #expect(result.notices == [.onlyPeriod(ICSImport.period(today: Self.today)), .allDay(1)])
        #expect(result.payload.breaks.map(\.range) == ["2026-10-07", "2026-10-26"].map { LocalDateRange(day: Fixture.date($0)) },
                "days whose only lesson was moved or cancelled")
    }

    /// Outlook: Windows zone names, a VTIMEZONE of the same name, every second week.
    @Test func outlook() throws {
        let result = try Self.checked(Self.calendar("""
            PRODID:-//Microsoft Corporation//Outlook 16.0 MIMEDIR//EN
            METHOD:PUBLISH
            BEGIN:VTIMEZONE
            TZID:Central Europe Standard Time
            BEGIN:STANDARD
            DTSTART:16011028T030000
            RRULE:FREQ=YEARLY;BYDAY=-1SU;BYMONTH=10
            TZOFFSETFROM:+0200
            TZOFFSETTO:+0100
            END:STANDARD
            END:VTIMEZONE
            BEGIN:VEVENT
            CLASS:PUBLIC
            DTEND;TZID="Central Europe Standard Time":20270216T094500
            DTSTART;TZID="Central Europe Standard Time":20270216T080000
            LOCATION:B-204
            RRULE:FREQ=WEEKLY;COUNT=6;INTERVAL=2;BYDAY=TU
            SUMMARY;LANGUAGE=sk:Štatistika - cvičenie
            UID:040000008200E00074C5B7101A82E008
            X-MICROSOFT-CDO-BUSYSTATUS:BUSY
            END:VEVENT
            """))
        #expect(result.payload.lessons.count == 1 && result.payload.lessons[0].cycleWeeks == [1], "ISO weeks 7, 9 … 17")
        #expect(result.payload.lessons[0].lessonType == .tutorial && result.payload.subjects[0].name == "Štatistika")
        #expect(result.payload.lessons[0].slot == .time(start: Fixture.time("08:00"), end: Fixture.time("09:45")))
        #expect(result.notices.isEmpty)
    }

    /// TimeEdit, Untis, AIS2: one event a week in UTC or local time, without any rule; free weeks are simply absent.
    @Test func singleEventsPerWeek() throws {
        var events: [String] = []
        let context = Self.bratislava
        for week in 0..<13 where week != 6 {
            for (offset, hour, title, room) in [(0, 8, "Databázové systémy - Prednáška", "AB300"), (0, 10, "Databázové systémy - Cvičenie", "C104"),
                                                (3, 13, "Angličtina 2", "D1")] {
                let date = LocalDate("2027-02-15")!.adding(days: 7 * week + offset)
                let start = context.date(date, LocalTime(hour: hour, minute: 0)!)
                let stamp = { (instant: Date) in ICSExport.format(localSeconds: CalendarContext.floorSeconds(instant)) + "Z" }
                events.append(Self.event("UID:\(week)-\(offset)-\(hour)\nDTSTART:\(stamp(start))\nDTEND:\(stamp(start.addingTimeInterval(100 * 60)))\nLOCATION:\(room)",
                                         summary: title))
            }
        }
        let result = try Self.checked(Self.calendar(events.joined(separator: "\n")), languages: ["sk"])
        #expect(result.payload.lessons.count == 3 && result.payload.subjects.map(\.name) == ["Databázové systémy", "Angličtina 2"])
        #expect(result.payload.lessons.map(\.lessonType) == [.lecture, .tutorial, nil])
        #expect(result.payload.breaks.map(\.range) == [LocalDateRange(start: Fixture.date("2027-03-29"), end: Fixture.date("2027-04-01"))])
        #expect(result.payload.timetable.timeStructure == .freeForm(defaultDurationMinutes: 100) && result.notices.isEmpty)
    }

    // MARK: Links

    @Test func links() throws {
        let link = { (text: String) in try ICSLink.url(from: text).absoluteString }
        #expect(try link(" webcal://cloud.timeedit.net/x/ri1.ics?a=1&b=%20 \n") == "https://cloud.timeedit.net/x/ri1.ics?a=1&b=%20")
        #expect(try link("HTTP://ais2.example.sk:80/cal.ics") == "https://ais2.example.sk/cal.ics")
        #expect(try link("https://a.example:8443/cal") == "https://a.example:8443/cal")
        #expect(try link("<webcals://a.example/c>") == "https://a.example/c" && link("a.example/c.ics") == "https://a.example/c.ics")
        for bad in ["", "hello", "ftp://a.example/c", "file:///etc/passwd", "https://", "https:///x", "javascript:alert(1)", "https://a b.example",
                    "https://localhost/x", "https://a.example/" + String(repeating: "x", count: 5000)] {
            #expect(throws: ICSLinkProblem.notALink, "\(bad.prefix(40))") { try link(bad) }
        }
        #expect(throws: ICSLinkProblem.hasLogin) { try link("https://me:secret@a.example/c.ics") }
    }
}

/// Builds random calendars together with their occurrences. The expected set is counted day by day from the plan of each
/// series and shares only `CalendarContext` (instant ↔ wall clock) with the code under test.
enum ICSGenerator {
    struct Sample {
        var data: Data
        var expected: [ICSOccurrence]
        var context: CalendarContext
    }

    static func make(_ rng: inout TestRNG) -> Sample {
        let target = CalendarContext(timeZone: Fixture.zone(["Europe/Bratislava", "America/New_York", "Asia/Tokyo"].randomElement(using: &rng)!),
                                     firstWeekday: .monday)
        let period = ICSImport.period(today: ICSImportTests.today)
        let stamp = { (date: LocalDate, time: LocalTime) in ICSExport.format(date, time) }
        var lines: [String] = []
        var expected: Set<ICSOccurrence> = []
        // Days without school, left out of most series.
        let holiday = LocalDate("2026-12-20")!.adding(days: Int.random(in: -30...30, using: &rng))
        let holidays = LocalDateRange(start: holiday, end: holiday.adding(days: Int.random(in: 0...16, using: &rng)))

        for number in 0..<Int.random(in: 1...6, using: &rng) {
            // Zone of the series: floating, the target's, another one, or UTC.
            let zoneKind = Int.random(in: 0..<6, using: &rng)
            let zone = zoneKind == 4 ? CalendarContext(timeZone: Fixture.zone("Europe/London"), firstWeekday: .monday)
                : zoneKind == 5 ? CalendarContext(timeZone: Fixture.zone("UTC"), firstWeekday: .monday) : target
            let prefix = zoneKind == 0 || zoneKind == 5 ? "" : ";TZID=\(zone.timeZone.identifier)", suffix = zoneKind == 5 ? "Z" : ""
            let start = LocalDate("2026-08-20")!.adding(days: Int.random(in: 0...220, using: &rng))
            let time = LocalTime(minuteOfDay: Int.random(in: 7 * 12...15 * 12, using: &rng) * 5)!
            let minutes = [45, 50, 90, 120].randomElement(using: &rng)!
            let subject = "Subject \(number % 3)", type = [nil, LessonType.lecture, .lab].randomElement(using: &rng)!
            let room = Bool.random(using: &rng) ? "R\(number % 2)" : nil
            let summary = subject + (type == .lecture ? " (Lecture)" : type == .lab ? " - Lab" : "")

            func text(_ date: LocalDate, _ time: LocalTime) -> String { "\(prefix):\(stamp(date, time))\(suffix)" }
            func add(_ date: LocalDate, _ time: LocalTime) {
                let from = target.local(from: zone.date(date, time))
                let to = target.local(from: zone.date(date, time).addingTimeInterval(TimeInterval(minutes * 60)))
                guard from.date == to.date, period.contains(from.date) else { return }
                expected.insert(ICSOccurrence(date: from.date, start: from.time, end: to.time, subject: subject, lessonType: type, room: room))
            }
            func open(_ date: LocalDate, _ time: LocalTime) -> [String] {
                let end = time.adding(minutes: minutes)!
                return ["BEGIN:VEVENT", "UID:u\(number)", "SUMMARY:" + summary, "DTSTART" + text(date, time)]
                    + (Bool.random(using: &rng) ? ["DTEND" + text(date, end)] : ["DURATION:PT\(minutes)M"]) + (room.map { ["LOCATION:" + $0] } ?? [])
            }

            // The plan: which days from the start on.
            let isWeekly = Int.random(in: 0..<4, using: &rng) > 0
            let interval = [1, 1, 1, 2, 2, 3].randomElement(using: &rng)!
            var days: Set<Weekday> = [start.weekday]
            if Bool.random(using: &rng) { days.insert(Weekday.allCases.randomElement(using: &rng)!) }
            let sundayWeeks = Bool.random(using: &rng)
            let weekStart = start.adding(days: -(sundayWeeks ? start.weekday.rawValue % 7 : start.weekday.rawValue - 1))
            func isPlanned(_ date: LocalDate) -> Bool {
                isWeekly ? days.contains(date.weekday) && weekStart.days(to: date) / 7 % interval == 0 : start.days(to: date) % interval == 0
            }
            let count = Int.random(in: 1...40, using: &rng)
            let last = start.adding(days: Int.random(in: 0...250, using: &rng))
            let limit = Int.random(in: 0..<5, using: &rng) // 0, 1: COUNT · 2, 3: UNTIL · 4: endless
            var planned: [LocalDate] = []
            for date in LocalDateRange(start: start, end: limit == 2 || limit == 3 ? last : period.end.adding(days: 1)).days where isPlanned(date) {
                if limit < 2, planned.count == count { break }
                planned.append(date)
            }

            var rule = isWeekly ? "FREQ=WEEKLY;BYDAY=" + days.sorted().map { ["MO", "TU", "WE", "TH", "FR", "SA", "SU"][$0.rawValue - 1] }.joined(separator: ",")
                + (sundayWeeks ? ";WKST=SU" : "") : "FREQ=DAILY"
            if interval > 1 { rule += ";INTERVAL=\(interval)" }
            if limit < 2 { rule += ";COUNT=\(count)" }
            if limit == 2 || limit == 3 {
                rule += ";UNTIL=" + ICSExport.format(localSeconds: CalendarContext.floorSeconds(zone.date(last, time))) + "Z"
            }
            // The same plan as a rule or as one event per date.
            let isSingle = planned.count < 60 && Int.random(in: 0..<3, using: &rng) == 0
            var removed: [LocalDate] = []
            for date in planned {
                if holidays.contains(date) || Int.random(in: 0..<25, using: &rng) == 0 {
                    removed.append(date)
                } else if !isSingle, Int.random(in: 0..<30, using: &rng) == 0 {
                    // Moved to another day, or cancelled by a replacement.
                    let other = Bool.random(using: &rng) ? (date.adding(days: 1), LocalTime(hour: 17, minute: 5)!) : nil
                    lines += open(other?.0 ?? date, other?.1 ?? time) + ["RECURRENCE-ID" + text(date, time)]
                        + (other == nil ? ["STATUS:CANCELLED"] : []) + ["END:VEVENT"]
                    if let other { add(other.0, other.1) }
                } else {
                    add(date, time)
                    if isSingle { lines += open(date, time) + ["END:VEVENT"] }
                }
            }
            if !isSingle {
                lines += open(start, time) + ["RRULE:" + rule] + removed.map { "EXDATE" + text($0, time) } + ["END:VEVENT"]
            }
        }
        // Moved lessons were written before their series, which is allowed.
        let body = (["BEGIN:VCALENDAR", "VERSION:2.0"] + lines + ["END:VCALENDAR"]).map(ICSExport.fold).joined()
        return Sample(data: Data(body.utf8), expected: Array(expected), context: target)
    }
}

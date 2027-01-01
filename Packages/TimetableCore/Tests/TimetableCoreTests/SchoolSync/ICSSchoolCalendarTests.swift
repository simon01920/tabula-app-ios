import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC_MAIS §1: a calendar file as a `SchoolSnapshot` (MAIS exports, refreshing calendar links). Samples are cut down and
/// anonymised (the repository is public): no real teacher or student names.
@Suite("Calendar → school snapshot")
struct ICSSchoolCalendarTests {
    static let zone = Fixture.zone("Europe/Bratislava")
    static let context = CalendarContext(timeZone: zone, firstWeekday: .monday)
    static let today = Fixture.date("2026-12-31")

    static func calendar(_ events: [String], header: String = "X-WR-TIMEZONE:Europe/Bratislava") -> Data {
        Data((["BEGIN:VCALENDAR", "VERSION:2.0", header] + events + ["END:VCALENDAR", ""]).joined(separator: "\r\n").utf8)
    }

    static func event(_ summary: String, _ start: String, _ end: String, rule: String? = nil, uid: String = UUID().uuidString,
                      extra: [String] = []) -> String {
        (["BEGIN:VEVENT", "UID:\(uid)", "SUMMARY:\(summary)", "DTSTART:\(start)", "DTEND:\(end)"] + (rule.map { ["RRULE:\($0)"] } ?? [])
            + extra + ["END:VEVENT"]).joined(separator: "\r\n")
    }

    static func read(_ data: Data) throws -> ICSSchoolCalendar {
        try ICSSchoolCalendar.read(data) { ICSEventInfo.standard($0, languages: ["sk"]) }
    }

    static func snapshot(_ data: Data, group: String? = nil, window: LocalDateRange? = nil, previous: SchoolSnapshot? = nil) throws -> ICSSchoolCalendarResult {
        try read(data).snapshot(source: "calendar", scope: "feed-1", name: "Feed", group: group, timeZone: zone, today: today, window: window,
                                previous: previous)
    }

    static func apply(_ snapshot: SchoolSnapshot, previous: SchoolSnapshot?, to database: TabulaDatabase) throws -> (TabulaDatabase, SchoolSyncPlan) {
        var clock = TestClock()
        let plan = try SchoolSyncPlanner.plan(previous: previous, current: snapshot, database: database,
                                              timetableID: SchoolSyncPlanner.timetableID(source: snapshot.source, scope: snapshot.scope),
                                              confirmed: true)
        return (try SchoolSyncPlannerTests.apply(plan, to: database, clock: &clock), plan)
    }

    /// What the timetable shows after the real planner and resolver: "date start-end subject room".
    static func shown(_ database: TabulaDatabase, scope: String = "feed-1") throws -> [String] {
        let resolver = try #require(ScheduleResolver(database: database, timetableID: SchoolSyncPlanner.timetableID(source: "calendar", scope: scope),
                                                     context: context))
        let period = ICSImport.period(today: today)
        return resolver.days(in: period).flatMap(\.entries).map { "\($0.date) \($0.startTime)-\($0.endTime) \($0.subject.name) \($0.room ?? "-")" }.sorted()
    }

    /// The same lines from the calendar import, which is property-tested against the file's occurrences.
    static func expected(_ data: Data) throws -> [String] {
        try ICSImport.result(from: data, timeZone: zone, today: today, languages: ["sk"], name: "x", breakName: "No school").occurrences
            .map { "\($0.date) \($0.start)-\($0.end) \($0.subject) \($0.room ?? "-")" }.sorted()
    }

    // An export shaped like a MAIS one (UNIPO style: group in DESCRIPTION, floating times, a holiday cut out by EXDATE).
    static let groupsSample = calendar([
        event("Jazyk 1 (1XX/KJ1/22) - Seminár", "20260921T080000", "20260921T094000", rule: "FREQ=WEEKLY;WKST=MO;UNTIL=20261214T094000;BYDAY=MO",
              extra: ["DESCRIPTION:2. skupina", "CATEGORIES:Rozvrh", "LOCATION:Ulica 1\\, 101 Xx (101 Xx)"]),
        event("Jazyk 1 (1XX/KJ1/22) - Seminár", "20260922T080000", "20260922T094000", rule: "FREQ=WEEKLY;WKST=TU;UNTIL=20261215T094000;BYDAY=TU",
              extra: ["DESCRIPTION:1. skupina", "LOCATION:Ulica 1\\, 101 Xx (101 Xx)"]),
        event("Informatika 1 (9XX/IT1/22) - Cvičenie", "20260922T155500", "20260922T173000",
              rule: "FREQ=WEEKLY;WKST=TU;UNTIL=20270511T173000;BYDAY=TU",
              extra: ["EXDATE:20261222T155500,20261229T155500,20270105T155500", "DESCRIPTION:Bc. Jana Vzorová"]),
    ])

    // MARK: Groups, holes, teacher

    @Test func groupsComeFromDescriptionAndTheChoiceFilters() throws {
        let calendar = try Self.read(Self.groupsSample)
        #expect(calendar.groups == ["1. skupina", "2. skupina"])
        #expect(calendar.eventCount == 3)

        let all = try Self.snapshot(Self.groupsSample)
        let second = try Self.snapshot(Self.groupsSample, group: "2. skupina")
        #expect(second.otherGroups == 1 && all.otherGroups == 0)
        #expect(Set(second.snapshot.timetable!.lessons.map(\.weekday)) == [.monday, .tuesday])
        #expect(second.snapshot.timetable!.lessons.filter { $0.subjectID.contains("kj1") }.map(\.weekday) == [.monday])
        #expect(second.texts.map(\.key) == [ICSSchoolCalendar.otherGroupsKey])
    }

    @Test func holesSplitTheRunAndTheTeacherIsReadWhenClearlyGiven() throws {
        let lessons = try Self.snapshot(Self.groupsSample).snapshot.timetable!.lessons.filter { $0.subjectID.hasPrefix("name:informatika") }
        // Dec 22 … Jan 5 are left out: two runs, no lesson in the holes.
        #expect(lessons.map { "\($0.validity!.start)…\($0.validity!.end)" } == ["2026-09-22…2026-12-15", "2027-01-12…2027-05-11"])
        #expect(lessons.allSatisfy { $0.teacher == "Bc. Jana Vzorová" && $0.lessonType == .tutorial })
        #expect(ICSSchoolText.teacher("Alfa - uč. 101, Beta - uč. 102") == nil)
        #expect(ICSSchoolText.teacher("07:15 - 07:50 hod.") == nil)
        #expect(ICSSchoolText.group("2. skupina") == "2. skupina" && ICSSchoolText.group("skupina B") == "skupina B")
        #expect(ICSSchoolText.group("cvičenie s KB") == nil)
    }

    @Test func theSnapshotResolvesToExactlyTheFilesOccurrences() throws {
        let (database, _) = try Self.apply(Self.snapshot(Self.groupsSample).snapshot, previous: nil, to: SchoolSyncPlannerTests.empty)
        #expect(try Self.shown(database) == Self.expected(Self.groupsSample))
    }

    // MARK: Times

    @Test func utcZonedAndFloatingTimesLandOnTheWallClock() throws {
        let data = Self.calendar([
            Self.event("Floating", "20270111T080000", "20270111T093000"),
            Self.event("Utc", "20270111T070000Z", "20270111T083000Z"),
            "BEGIN:VEVENT\r\nUID:p\r\nSUMMARY:Zoned\r\nDTSTART;TZID=Europe/London:20270111T070000\r\nDTEND;TZID=Europe/London:20270111T080000\r\nEND:VEVENT",
            // Across the March change: the same wall-clock time every week.
            Self.event("Weekly", "20270322T080000", "20270322T090000", rule: "FREQ=WEEKLY;COUNT=3"),
        ])
        let lessons = try Self.snapshot(data).snapshot.timetable!.lessons
        func times(_ name: String) -> String {
            lessons.filter { $0.subjectID == "name:" + name.lowercased() }.map { "\($0.start!)-\($0.end!)" }.joined(separator: ",")
        }
        #expect(times("Floating") == "08:00-09:30" && times("Utc") == "08:00-09:30" && times("Zoned") == "08:00-09:00")
        #expect(times("Weekly") == "08:00-09:00")
        #expect(lessons.first { $0.subjectID == "name:weekly" }?.validity == LocalDateRange(start: Fixture.date("2027-03-22"), end: Fixture.date("2027-04-05")))
    }

    // MARK: A/B weeks

    @Test func everySecondWeekIsACycleWeekAcrossAFiftyThreeWeekYear() throws {
        // 2026 has ISO week 53: parity by week number breaks here, a strict alternation does not.
        let data = Self.calendar([
            Self.event("Alt", "20261207T080000", "20261207T090000", rule: "FREQ=WEEKLY;INTERVAL=2;COUNT=5"),
            Self.event("Every", "20261208T080000", "20261208T090000", rule: "FREQ=WEEKLY;COUNT=6"),
        ])
        let timetable = try #require(try Self.snapshot(data).snapshot.timetable)
        #expect(timetable.weekCycle == SchoolWeekCycle(length: 2, labels: nil, anchorDate: Fixture.date("2026-12-07"), anchorWeek: 1))
        #expect(timetable.lessons.map(\.cycleWeeks) == [[1], nil])
        let (database, _) = try Self.apply(Self.snapshot(data).snapshot, previous: nil, to: SchoolSyncPlannerTests.empty)
        #expect(try Self.shown(database) == Self.expected(data))
    }

    // MARK: Exams and single events

    @Test func singleEventsAreDatedAndExamsOnlyWhenTheTextSaysSo() throws {
        let data = Self.calendar([
            Self.event("Matematika - skúška", "20270120T090000", "20270120T110000", extra: ["LOCATION:A1"]),
            Self.event("Fyzika", "20270121T090000", "20270121T110000", extra: ["CATEGORIES:Exam"]),
            Self.event("Testovanie softvéru", "20270122T090000", "20270122T100000"),
            Self.event("Konzultácia", "20270123T090000", "20270123T100000"),
        ])
        let snapshot = try Self.snapshot(data).snapshot
        #expect(snapshot.exams?.items.map { "\($0.date) \($0.kind.rawValue) \($0.title)" } == [
            "2027-01-20 final Matematika - skúška", "2027-01-21 final Fyzika",
        ])
        #expect(snapshot.exams?.items.first?.notes == "09:00–11:00 · A1")
        #expect(snapshot.timetable!.lessons.map { "\($0.validity!.start)…\($0.validity!.end)" } == [
            "2027-01-22…2027-01-22", "2027-01-23…2027-01-23",
        ])
        #expect(ICSSchoolText.examKind("Priebežný test 2") == .test && ICSSchoolText.examKind("Zkouška") == .final)
        #expect(ICSSchoolText.examKind("egzamin") == .final && ICSSchoolText.examKind("Vizsga") == .final)
        #expect(ICSSchoolText.examKind("Testovanie") == nil)
    }

    /// Two exams of one subject at the same time that differ only in kind share an ID: the first in the file wins, every run.
    @Test func sameTimeExamsOfTwoKindsResolveInFileOrder() throws {
        let exam = Self.event("Fyzika", "20270121T090000", "20270121T110000", extra: ["CATEGORIES:Exam"])
        let test = Self.event("Fyzika", "20270121T090000", "20270121T110000", extra: ["CATEGORIES:Test"])
        let lessons = (1...6).map { Self.event("Predmet \($0)", "2027011\($0)T080000", "2027011\($0)T090000") }
        for _ in 0..<8 {
            #expect(try Self.snapshot(Self.calendar(lessons + [exam, test])).snapshot.exams?.items.map(\.kind) == [.final])
            #expect(try Self.snapshot(Self.calendar([test] + lessons + [exam])).snapshot.exams?.items.map(\.kind) == [.test])
        }
    }

    @Test func aFileWithOnlyExamsLeavesTheLessonsAlone() throws {
        let lessons = try Self.snapshot(Self.calendar([Self.event("Algebra", "20270111T080000", "20270111T090000", rule: "FREQ=WEEKLY;COUNT=4")])).snapshot
        let (database, _) = try Self.apply(lessons, previous: nil, to: SchoolSyncPlannerTests.empty)
        let examsOnly = try Self.snapshot(Self.calendar([Self.event("Algebra - skúška", "20270201T080000", "20270201T100000")]),
                                          window: LocalDateRange(start: Fixture.date("2027-02-01"), end: Fixture.date("2027-02-14"))).snapshot
        #expect(examsOnly.timetable == nil && examsOnly.exams?.items.count == 1)
        let (after, plan) = try Self.apply(examsOnly, previous: lessons, to: database)
        #expect(plan.deletedLessons.isEmpty && plan.exams.count == 1)
        #expect(try Self.shown(after) == Self.shown(database))
    }

    @Test func categoriesGiveTheTypeWhenTheTitleHasNone() throws {
        let data = Self.calendar([Self.event("Algebra", "20270111T080000", "20270111T090000", extra: ["CATEGORIES:Prednáška"])])
        #expect(try Self.snapshot(data).snapshot.timetable!.lessons.first?.lessonType == .lecture)
    }

    // MARK: Refresh

    /// Property: the same export twice, with new UIDs and the events in another order, is the same snapshot, and applying it
    /// again changes nothing.
    @Test func theSameExportTwiceChangesNothing() throws {
        var random = TestRNG(seed: 0x1C5_5CA1)
        for _ in 0..<25 {
            let events = Self.randomEvents(&random)
            let first = Self.calendar(events.map { $0("a\(random.next())") })
            let second = Self.calendar(events.shuffled(using: &random).map { $0("b\(random.next())") })
            let one = try Self.snapshot(first).snapshot, two = try Self.snapshot(second).snapshot
            #expect(one == two)
            let (database, _) = try Self.apply(one, previous: nil, to: SchoolSyncPlannerTests.empty)
            let (_, again) = try Self.apply(two, previous: one, to: database)
            #expect(again.isEmpty)
            #expect(try Self.shown(database) == Self.expected(first).filter { line in !line.contains("Skúška") })
        }
    }

    /// Weekly and every-second-week series with exceptions, single lessons, one exam; UID given later.
    static func randomEvents(_ random: inout TestRNG) -> [(String) -> String] {
        let subjects = ["Algebra", "Fyzika (2619611) - Prednáška", "Chémia - cvičenie", "Dejepis"]
        let start = Fixture.date("2026-09-21")
        return (0..<Int.random(in: 2...7, using: &random)).map { _ in
            let day = start.adding(days: Int.random(in: 0..<5, using: &random) + 7 * Int.random(in: 0..<3, using: &random))
            let hour = Int.random(in: 8...16, using: &random)
            let stamp = day.isoString.replacingOccurrences(of: "-", with: "")
            let summary = subjects.randomElement(using: &random)!
            let room = ["A1", "B2", ""].randomElement(using: &random)!
            let kind = Int.random(in: 0..<4, using: &random)
            let excluded = day.adding(days: 7 * Int.random(in: 1...4, using: &random)).isoString.replacingOccurrences(of: "-", with: "")
            return { uid in
                let begin = String(format: "%@T%02d0000", stamp, hour), end = String(format: "%@T%02d3000", stamp, hour)
                switch kind {
                case 0: return event(summary, begin, end, rule: "FREQ=WEEKLY;COUNT=12", uid: uid,
                                     extra: ["LOCATION:\(room)", String(format: "EXDATE:%@T%02d0000", excluded, hour)])
                case 1: return event(summary, begin, end, rule: "FREQ=WEEKLY;INTERVAL=2;COUNT=6", uid: uid, extra: ["LOCATION:\(room)"])
                case 2: return event("Skúška", begin, end, uid: uid)
                default: return event(summary, begin, end, uid: uid, extra: ["LOCATION:\(room)"])
                }
            }
        }
    }

    @Test func aMovedEventLeavesNoDuplicateWhetherTheUIDStaysOrNot() throws {
        for uid in ["stable", nil] as [String?] {
            let before = Self.calendar([Self.event("Algebra", "20260921T080000", "20260921T090000", rule: "FREQ=WEEKLY;COUNT=10", uid: uid ?? "x1")])
            let after = Self.calendar([Self.event("Algebra", "20260923T100000", "20260923T110000", rule: "FREQ=WEEKLY;COUNT=10", uid: uid ?? "x2")])
            let old = try Self.snapshot(before).snapshot, new = try Self.snapshot(after).snapshot
            let (first, _) = try Self.apply(old, previous: nil, to: SchoolSyncPlannerTests.empty)
            let (second, plan) = try Self.apply(new, previous: old, to: first)
            #expect(plan.deletedLessons.count == 1 && plan.counts[.lessons]?.added == 1)
            #expect(try Self.shown(second) == Self.expected(after))
        }
    }

    /// A feed of a moving window (EduPage, USOS "near future"): weeks before the window stay, nothing doubles, and a lesson
    /// that runs on keeps its ID.
    @Test func aWindowFeedKeepsThePastAndMovesWithoutDuplicates() throws {
        func feed(from: String, weeks: Int, tuesdayFrom: String? = nil) -> Data {
            var events = [Self.event("Algebra", from.replacingOccurrences(of: "-", with: "") + "T080000",
                                     from.replacingOccurrences(of: "-", with: "") + "T090000", rule: "FREQ=WEEKLY;COUNT=\(weeks)")]
            if let tuesdayFrom {
                let day = tuesdayFrom.replacingOccurrences(of: "-", with: "")
                events.append(Self.event("Fyzika", day + "T100000", day + "T110000", rule: "FREQ=WEEKLY;COUNT=2"))
            } else {
                events.append(Self.event("Fyzika", "20270104T100000", "20270104T110000", rule: "FREQ=WEEKLY;COUNT=2"))
            }
            return Self.calendar(events)
        }
        let window1 = LocalDateRange(start: Fixture.date("2027-01-04"), end: Fixture.date("2027-01-17"))
        let window2 = LocalDateRange(start: Fixture.date("2027-01-11"), end: Fixture.date("2027-01-24"))
        let one = try Self.snapshot(feed(from: "2027-01-04", weeks: 2), window: window1).snapshot
        // A week later: Algebra runs on, Fyzika moved from Monday to Tuesday.
        let two = try Self.snapshot(feed(from: "2027-01-11", weeks: 2, tuesdayFrom: "2027-01-12"), window: window2, previous: one).snapshot
        #expect(one.timetable!.lessons.first { $0.subjectID == "name:algebra" }!.externalID
                == two.timetable!.lessons.first { $0.subjectID == "name:algebra" }!.externalID)
        let (first, _) = try Self.apply(one, previous: nil, to: SchoolSyncPlannerTests.empty)
        let (second, plan) = try Self.apply(two, previous: one, to: first)
        #expect(plan.deletedLessons.isEmpty)
        #expect(try Self.shown(second) == [
            "2027-01-04 08:00-09:00 Algebra -", "2027-01-04 10:00-11:00 Fyzika -",
            "2027-01-11 08:00-09:00 Algebra -", "2027-01-12 10:00-11:00 Fyzika -",
            "2027-01-18 08:00-09:00 Algebra -", "2027-01-19 10:00-11:00 Fyzika -",
        ])
        // Fyzika ended: its lessons lie before the third window and stay.
        let window3 = LocalDateRange(start: Fixture.date("2027-01-25"), end: Fixture.date("2027-02-07"))
        let three = try Self.snapshot(Self.calendar([Self.event("Algebra", "20270125T080000", "20270125T090000", rule: "FREQ=WEEKLY;COUNT=2")]),
                                      window: window3, previous: two).snapshot
        let (third, plan3) = try Self.apply(three, previous: two, to: second)
        #expect(plan3.deletedLessons.isEmpty && plan3.counts[.lessons]?.removed == 0)
        #expect(try Self.shown(third).count == 8)
        // The next window with nothing in it (holidays) is no deletion.
        let empty = try Self.snapshot(Self.calendar([]), window: window2)
        #expect(empty.isEmpty && empty.snapshot.timetable == nil && empty.snapshot.exams == nil)
    }

    // MARK: Damaged and hostile files

    @Test func damagedAndHostileFilesAreRefused() throws {
        #expect(throws: ICSImportError.notACalendar) { try Self.read(Data("<html><body>Prihlásenie</body></html>".utf8)) }
        #expect(throws: ICSImportError.damaged) { try Self.read(Data("BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nSUMMARY:x\r\n".utf8)) }
        #expect(throws: ICSImportError.tooLarge) { try Self.read(Data(count: ICSImport.maxBytes + 1)) }
        // Escapes only, a broken date, control characters and a huge description: read, cleaned, nothing invented.
        let odd = Self.calendar([
            "BEGIN:VEVENT\r\nSUMMARY:\\,\\;\\n\r\nDTSTART:20270111T080000\r\nDTEND:20270111T090000\r\nEND:VEVENT",
            "BEGIN:VEVENT\r\nSUMMARY:Ok\r\nDTSTART:2027XX11T080000\r\nEND:VEVENT",
            "BEGIN:VEVENT\r\nSUMMARY:\u{202E}Ok\u{0}\r\nDTSTART:20270111T100000\r\nDURATION:PT1H\r\nDESCRIPTION:" + String(repeating: "x", count: 10_000)
                + "\r\nEND:VEVENT",
        ])
        let result = try Self.snapshot(odd)
        #expect(result.snapshot.timetable?.lessons.map(\.subjectID) == ["name:,;", "name:ok"])
        #expect(result.notices == [.unreadable(1)])
    }

    @Test func everyKeyIsInTheCatalog() throws {
        let data = try Data(contentsOf: RepositoryFile.url("Resources/Localizable.xcstrings"))
        let strings = try #require((try JSONSerialization.jsonObject(with: data) as? [String: Any])?["strings"] as? [String: Any])
        for key in ICSSchoolCalendar.allL10nKeys { #expect(strings[key] != nil, "\(key) missing") }
    }
}

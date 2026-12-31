import Foundation
import Testing
@testable import TimetableCore

/// The rule for every connector (SCHOOL_SYNC §2): a refresh never removes or shortens anything before today, and notes,
/// attendance and edits survive. Calendar feeds (whole term or a moving window) are the hardest case, so they are tested here.
@Suite("School sync keeps the past")
struct SchoolSyncPastTests {
    typealias C = ICSSchoolCalendarTests
    static let id = SchoolSyncPlanner.timetableID(source: "calendar", scope: "feed-1")

    static func stamp(_ date: LocalDate, _ time: String) -> String { date.isoString.replacingOccurrences(of: "-", with: "") + "T" + time }

    /// One event per date (no RRULE), as many exports write them.
    static func feed(_ slots: [(subject: String, dates: [LocalDate], start: String, end: String)]) -> Data {
        C.calendar(slots.flatMap { slot in slot.dates.map { C.event(slot.subject, stamp($0, slot.start), stamp($0, slot.end)) } })
    }

    static func snapshot(_ data: Data, today: LocalDate, window: LocalDateRange?, previous: SchoolSnapshot?) throws -> SchoolSnapshot {
        try C.read(data).snapshot(source: "calendar", scope: "feed-1", name: "Feed", group: nil, timeZone: C.zone, today: today, window: window,
                                  previous: previous).snapshot
    }

    static func sync(_ previous: SchoolSnapshot?, _ current: SchoolSnapshot, into db: TabulaDatabase, today: LocalDate,
                     clock: inout TestClock) throws -> TabulaDatabase {
        let plan = try SchoolSyncPlanner.plan(previous: previous, current: current, database: db, timetableID: id, confirmed: true, today: today)
        return try SchoolSyncPlannerTests.apply(plan, to: db, clock: &clock)
    }

    /// "date time subject note" of every lesson shown before `today`.
    static func past(_ db: TabulaDatabase, from: LocalDate, before today: LocalDate) throws -> [String] {
        guard let resolver = ScheduleResolver(database: db, timetableID: id, context: C.context) else { return [] }
        return resolver.days(in: LocalDateRange(start: from, end: today.adding(days: -1))).flatMap(\.entries)
            .map { "\($0.date) \($0.startTime) \($0.subject.name) \($0.notes ?? "-")" }.sorted()
    }

    static func weeks(_ first: String, _ count: Int) -> [LocalDate] { (0..<count).map { Fixture.date(first).adding(days: 7 * $0) } }

    /// The calendar-link case: a whole-term feed from 4 January, today 1 February; the file later drops 11 January.
    @Test func aWholeTermFeedThatDropsAPastWeekKeepsIt() throws {
        var clock = TestClock()
        let today = Fixture.date("2027-02-01"), term = LocalDateRange(start: today, end: Fixture.date("2027-02-28"))
        let first = try Self.snapshot(Self.feed([("Algebra", Self.weeks("2027-01-04", 8), "080000", "093000")]), today: today, window: term, previous: nil)
        var db = try Self.sync(nil, first, into: SchoolSyncPlannerTests.empty, today: today, clock: &clock)
        let before = try Self.past(db, from: Fixture.date("2027-01-01"), before: today)
        #expect(before.count == 4)
        let dropped = Self.weeks("2027-01-04", 8).filter { $0 != Fixture.date("2027-01-11") }
        let second = try Self.snapshot(Self.feed([("Algebra", dropped, "080000", "093000")]), today: today, window: term, previous: first)
        db = try Self.sync(first, second, into: db, today: today, clock: &clock)
        let after = try Self.past(db, from: Fixture.date("2027-01-01"), before: today)
        #expect(after == before, "\(db.lessons.map { "\($0.validity) \($0.isDeleted)" }) \(second.timetable!.lessons.map { "\($0.externalID) \($0.validity!)" }) \(first.timetable!.lessons.map(\.externalID))")
    }

    /// A block that has not started when a moving window first shows it keeps its ID (and the user's note) once the window
    /// passes its start.
    @Test func aBlockKeepsItsIDWhenAMovingWindowPassesItsStart() throws {
        var clock = TestClock()
        let block = Self.weeks("2027-01-18", 4)
        func window(_ today: LocalDate) -> LocalDateRange { LocalDateRange(start: today, end: today.adding(days: 13)) }
        let day1 = Fixture.date("2027-01-11"), day2 = Fixture.date("2027-01-25")
        let first = try Self.snapshot(Self.feed([("Seminar", block.filter(window(day1).contains), "100000", "113000")]), today: day1,
                                      window: window(day1), previous: nil)
        var db = try Self.sync(nil, first, into: SchoolSyncPlannerTests.empty, today: day1, clock: &clock)
        let index = try #require(db.lessons.indices.first)
        db.lessons[index].notes = "read chapter 2"
        let second = try Self.snapshot(Self.feed([("Seminar", block.filter(window(day2).contains), "100000", "113000")]), today: day2,
                                       window: window(day2), previous: first)
        #expect(second.timetable?.lessons.map(\.externalID) == first.timetable?.lessons.map(\.externalID))
        db = try Self.sync(first, second, into: db, today: day2, clock: &clock)
        #expect(db.lessons.filter { !$0.isDeleted }.map(\.notes) == ["read chapter 2"])
        #expect(try Self.past(db, from: day1, before: day2.adding(days: 21)).allSatisfy { $0.hasSuffix("read chapter 2") })
    }

    /// Random refresh sequences, whole-term and moving-window feeds, weeks dropped and added, notes on every lesson: after each
    /// refresh every lesson shown before today is still shown with its note, and no past lesson is shown twice.
    @Test func propertyNothingBeforeTodayIsLost() throws {
        var rng = TestRNG(seed: 0x9A57)
        var budget = FailureBudget()
        let start = Fixture.date("2027-01-04")
        let slots = [("Algebra", 0, "080000", "093000"), ("Physics", 1, "100000", "113000"), ("History", 2, "120000", "133000")]
        for round in 0..<60 {
            var clock = TestClock()
            // A moving window, a whole-term feed, or a file without a window (the planner's `today` alone protects the past).
            let mode = Int.random(in: 0...2, using: &rng)
            let moving = mode == 0
            var db = SchoolSyncPlannerTests.empty
            var previous: SchoolSnapshot?
            var today = start.adding(days: Int.random(in: 0...6, using: &rng))
            for step in 0..<7 {
                let termEnd = start.adding(days: 70)
                let window: LocalDateRange? = moving ? LocalDateRange(start: today, end: today.adding(days: 13))
                    : mode == 1 ? LocalDateRange(start: today, end: termEnd) : nil
                let feed = slots.map { slot in
                    (slot.0, (0..<10).map { start.adding(days: 7 * $0 + slot.1) }
                        .filter { date in (!moving || window?.contains(date) == true) && Int.random(in: 0...9, using: &rng) > 1 }, slot.2, slot.3)
                }
                guard feed.contains(where: { !$0.1.isEmpty }) else { today = today.adding(days: 7); continue }
                let current = try Self.snapshot(Self.feed(feed), today: today, window: window, previous: previous)
                guard current.timetable != nil else { today = today.adding(days: 7); continue }
                let before = try Self.past(db, from: start, before: today)
                db = try Self.sync(previous, current, into: db, today: today, clock: &clock)
                if !db.validate().filter({ $0.severity == .error }).isEmpty { budget.record("round \(round) step \(step): invalid") }
                let after = try Self.past(db, from: start, before: today)
                if !Set(before).isSubset(of: Set(after)) {
                    budget.record("round \(round) step \(step) moving \(moving): lost \(Set(before).subtracting(after).sorted())")
                }
                let days = after.map { $0.split(separator: " ").prefix(3).joined(separator: " ") }
                if Set(days).count != days.count {
                    let twice = Dictionary(grouping: days, by: { $0 }).filter { $0.value.count > 1 }.keys.sorted()
                    budget.record("round \(round) step \(step) moving \(moving): a past lesson twice \(today) \(twice)")
                }
                // The user writes a note on every lesson.
                for index in db.lessons.indices where !db.lessons[index].isDeleted && db.lessons[index].notes == nil {
                    db.lessons[index].notes = "note \(index)"
                }
                previous = current
                today = today.adding(days: 7)
            }
        }
        #expect(budget.count == 0)
    }
}

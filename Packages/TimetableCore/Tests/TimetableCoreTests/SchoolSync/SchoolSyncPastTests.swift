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

    /// A lesson of 4–25 January that the school brings back from 15 February (same ID, today 10 February): a new generation
    /// starts, the old one keeps its days, and 1 and 8 February stay empty.
    @Test func aLessonBackAfterAGapIsNotJoinedAcrossIt() throws {
        var clock = TestClock()
        typealias T = SchoolSyncPlannerTests
        func lesson(_ range: LocalDateRange) -> SchoolLesson {
            SchoolLesson(externalID: "L", subjectID: "s0", weekday: .monday, start: Fixture.time("08:00"), end: Fixture.time("09:00"), validity: range)
        }
        func snapshot(_ range: LocalDateRange) -> SchoolSnapshot {
            SchoolSnapshot(source: "calendar", scope: "feed-1", name: "Feed", subjects: [T.subjects[0]],
                           timetable: SchoolTimetable(periods: [], days: Weekday.workweek, lessons: [lesson(range)]))
        }
        let first = snapshot(LocalDateRange(start: Fixture.date("2027-01-04"), end: Fixture.date("2027-01-25")))
        var db = try Self.sync(nil, first, into: T.empty, today: Fixture.date("2027-01-04"), clock: &clock)
        let today = Fixture.date("2027-02-10")
        let before = try Self.past(db, from: Fixture.date("2027-01-01"), before: today)
        let second = snapshot(LocalDateRange(start: Fixture.date("2027-02-15"), end: Fixture.date("2027-03-08")))
        db = try Self.sync(first, second, into: db, today: today, clock: &clock)
        #expect(try Self.past(db, from: Fixture.date("2027-01-01"), before: today) == before)
        #expect(try Self.past(db, from: Fixture.date("2027-01-01"), before: Fixture.date("2027-03-09")).count == 4 + 4)
        // The next refresh with the same answer changes nothing; the new generation is the one that follows the school.
        #expect(try SchoolSyncPlanner.plan(previous: second, current: second, database: db, timetableID: Self.id, today: today).isEmpty)
    }

    /// Random refresh sequences, whole-term and moving-window feeds, weeks dropped and added, notes on every lesson: after each
    /// refresh the days before today show exactly what they showed before (nothing lost, nothing added, notes kept), and no past
    /// lesson is shown twice.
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
                // Connecting fills the past; every refresh after it leaves the past exactly as it was.
                if previous != nil, before != after {
                    budget.record("round \(round) step \(step) moving \(moving): lost \(Set(before).subtracting(after).sorted()) "
                                  + "added \(Set(after).subtracting(before).sorted())")
                }
                let days = after.map { $0.split(separator: " ").prefix(3).joined(separator: " ") }
                if Set(days).count != days.count {
                    let twice = Dictionary(grouping: days, by: { $0 }).filter { $0.value.count > 1 }.keys.sorted()
                    budget.record("round \(round) step \(step) moving \(moving): a past lesson twice \(today) \(twice)")
                }
                // A second phone (no snapshot, this database) passes the result's `plannerPrevious`: it shows exactly what this one
                // shows, keeps the past with its notes, and nothing twice, right after the connect too.
                let result = try C.read(Self.feed(feed)).snapshot(source: "calendar", scope: "feed-1", name: "Feed", group: nil, timeZone: C.zone,
                                                                  today: today, window: window, database: db)
                var clockOther = TestClock(node: 3)
                clockOther.receive(db.latestTimestamp)
                let other = try SchoolSyncPlannerTests.apply(SchoolSyncPlanner.plan(previous: result.plannerPrevious, current: result.snapshot,
                                                                                    database: db, timetableID: Self.id, confirmed: true, today: today),
                                                             to: db, clock: &clockOther)
                let everything = start.adding(days: 80)
                func plain(_ lines: [String]) -> [String] { lines.map { $0.split(separator: " ").prefix(3).joined(separator: " ") } }
                if try Self.past(other, from: start, before: today) != after
                    || plain(try Self.past(other, from: start, before: everything)) != plain(try Self.past(db, from: start, before: everything)) {
                    budget.record("round \(round) step \(step) mode \(mode) today \(today): a second phone shows something else")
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

    /// The same rule for connectors with stable IDs and date ranges (MAIS, AIS): random ranges per lesson, lessons leaving and
    /// coming back, today moving on. The past never changes after the connect, and no past day shows a lesson twice.
    @Test func propertyStableIDsKeepThePast() throws {
        typealias T = SchoolSyncPlannerTests
        var rng = TestRNG(seed: 0x51AB)
        var budget = FailureBudget()
        let start = Fixture.date("2027-01-04")
        for round in 0..<60 {
            var clock = TestClock()
            var db = T.empty
            var previous: SchoolSnapshot?
            var today = start.adding(days: Int.random(in: 0...6, using: &rng))
            for step in 0..<7 {
                let lessons = (0..<3).compactMap { index -> SchoolLesson? in
                    guard Int.random(in: 0...4, using: &rng) > 0 else { return nil }
                    let first = start.adding(days: 7 * Int.random(in: 0...7, using: &rng) + index)
                    let range = LocalDateRange(start: first, end: first.adding(days: 7 * Int.random(in: 0...5, using: &rng)))
                    return SchoolLesson(externalID: "L\(index)", subjectID: "s\(index)", weekday: first.weekday, start: Fixture.time("08:00"),
                                        end: Fixture.time("09:00"), validity: range)
                }
                guard !lessons.isEmpty else { today = today.adding(days: 7); continue }
                let current = SchoolSnapshot(source: "calendar", scope: "feed-1", name: "Feed", subjects: Array(T.subjects.prefix(3)),
                                             timetable: SchoolTimetable(periods: [], days: Weekday.workweek, lessons: lessons))
                let before = try Self.past(db, from: start, before: today)
                db = try Self.sync(previous, current, into: db, today: today, clock: &clock)
                let after = try Self.past(db, from: start, before: today)
                if previous != nil, before != after {
                    budget.record("round \(round) step \(step): lost \(Set(before).subtracting(after).sorted()) added \(Set(after).subtracting(before).sorted())")
                }
                let days = after.map { $0.split(separator: " ").prefix(3).joined(separator: " ") }
                if Set(days).count != days.count { budget.record("round \(round) step \(step): a past lesson twice") }
                for index in db.lessons.indices where !db.lessons[index].isDeleted && db.lessons[index].notes == nil {
                    db.lessons[index].notes = "note \(index)"
                }
                previous = current
                today = today.adding(days: 7)
            }
        }
        #expect(budget.count == 0)
    }

    /// A future lesson whose first week the file drops keeps its ID (first date 11 January) while it now starts 18 January; an
    /// every-second-week one likewise (12 → 26 January). A second phone without a snapshot still recognises both, and only when
    /// it passes `database:`; stored lessons of other slots are not even hashed (2000 of them stay fast).
    @Test func aSecondPhoneRecognisesLessonsWhoseStartMovedLater() throws {
        let today = Fixture.date("2027-01-04")
        func file(dropFirst: Bool) -> Data {
            let weekly = Self.weeks("2027-01-11", 6), alternate = (0..<4).map { Fixture.date("2027-01-12").adding(days: 14 * $0) }
            return Self.feed([("Algebra", Array(weekly.dropFirst(dropFirst ? 1 : 0)), "080000", "093000"),
                              ("Physics", Array(alternate.dropFirst(dropFirst ? 1 : 0)), "100000", "113000")])
        }
        var clock = TestClock(node: 1)
        let first = try Self.snapshot(file(dropFirst: false), today: today, window: nil, previous: nil)
        var a = try Self.sync(nil, first, into: SchoolSyncPlannerTests.empty, today: today, clock: &clock)
        let second = try Self.snapshot(file(dropFirst: true), today: today, window: nil, previous: first)
        #expect(second.timetable?.lessons.map(\.externalID) == first.timetable?.lessons.map(\.externalID))
        a = try Self.sync(first, second, into: a, today: today, clock: &clock)
        func phoneB(_ database: TabulaDatabase?) throws -> SchoolSnapshot {
            try C.read(file(dropFirst: true)).snapshot(source: "calendar", scope: "feed-1", name: "Feed", group: nil, timeZone: C.zone,
                                                       today: today, previous: nil, database: database).snapshot
        }
        let b = try phoneB(a)
        #expect(b.timetable?.lessons.map(\.externalID) == second.timetable?.lessons.map(\.externalID))
        #expect(try SchoolSyncPlanner.plan(previous: nil, current: b, database: a, timetableID: Self.id, confirmed: true, today: today).lessons.isEmpty)
        let result = try C.read(file(dropFirst: true)).snapshot(source: "calendar", scope: "feed-1", name: "Feed", group: nil, timeZone: C.zone,
                                                                today: today, database: a)
        #expect(result.plannerPrevious?.timetable?.lessons.map(\.externalID).sorted() == second.timetable?.lessons.map(\.externalID).sorted())
        #expect(try SchoolSyncPlanner.plan(previous: result.plannerPrevious, current: result.snapshot, database: a, timetableID: Self.id,
                                           today: today).isEmpty)
        // Forgetting `database:` makes new lessons beside the stored ones (shown twice).
        #expect(try SchoolSyncPlanner.plan(previous: nil, current: phoneB(nil), database: a, timetableID: Self.id, confirmed: true,
                                           today: today).lessons.count == 2)
        // 2000 stored lessons in slots the file does not have.
        var big = a
        let lesson = try #require(a.lessons.first)
        for index in 0..<2000 {
            var copy = lesson
            copy.id = Lesson.ID(UUID())
            copy.room = "Room \(index)"
            big.lessons.append(copy)
        }
        let start = Date()
        #expect(try phoneB(big).timetable?.lessons.map(\.externalID) == second.timetable?.lessons.map(\.externalID))
        #expect(Date().timeIntervalSince(start) < 20)   // generous: CI is a small busy machine
    }

    /// A connects on 11 January with a 14-day window, B (a second phone, no saved snapshot) on 25 January; both refresh every
    /// week and merge through `SyncMerge`: no day shows a lesson twice, and B's first answer recognises A's lessons.
    @Test func aSecondPhoneWithoutASnapshotShowsNothingTwice() throws {
        let term = (0..<12).map { Fixture.date("2027-01-04").adding(days: 7 * $0) }
        func feed(_ today: LocalDate) -> (Data, LocalDateRange) {
            let window = LocalDateRange(start: today, end: today.adding(days: 13))
            let dates = term.filter(window.contains)
            return (Self.feed([("Algebra", dates, "080000", "093000"), ("Physics", dates.map { $0.adding(days: 1) }, "100000", "113000")]), window)
        }
        func snapshot(_ today: LocalDate, previous: SchoolSnapshot?, database: TabulaDatabase?) throws -> SchoolSnapshot {
            let (data, window) = feed(today)
            return try C.read(data).snapshot(source: "calendar", scope: "feed-1", name: "Feed", group: nil, timeZone: C.zone, today: today,
                                             window: window, previous: previous, database: database).snapshot
        }
        func doubled(_ db: TabulaDatabase) throws -> [String] {
            let shown = try Self.past(db, from: Fixture.date("2027-01-01"), before: Fixture.date("2027-04-01"))
                .map { $0.split(separator: " ").prefix(3).joined(separator: " ") }
            return Dictionary(grouping: shown, by: { $0 }).filter { $0.value.count > 1 }.keys.sorted()
        }
        var clockA = TestClock(node: 1), clockB = TestClock(node: 2)
        var today = Fixture.date("2027-01-11")
        var previousA = try snapshot(today, previous: nil, database: nil)
        var a = try Self.sync(nil, previousA, into: SchoolSyncPlannerTests.empty, today: today, clock: &clockA)
        today = Fixture.date("2027-01-18")
        let nextA = try snapshot(today, previous: previousA, database: nil)
        a = try Self.sync(previousA, nextA, into: a, today: today, clock: &clockA)
        previousA = nextA
        today = Fixture.date("2027-01-25")
        var b = a
        var previousB = try snapshot(today, previous: nil, database: b)
        #expect(previousB.timetable?.lessons.map(\.externalID).allSatisfy { external in
            previousA.timetable!.lessons.contains { $0.externalID == external }
        } == true)
        b = try Self.sync(nil, previousB, into: b, today: today, clock: &clockB)
        #expect(try doubled(b).isEmpty)
        for _ in 0..<6 {
            let nextA = try snapshot(today, previous: previousA, database: nil)
            a = try Self.sync(previousA, nextA, into: a, today: today, clock: &clockA)
            previousA = nextA
            b = try SyncMerge.merge(local: b, remote: a)
            let nextB = try snapshot(today, previous: previousB, database: nil)
            b = try Self.sync(previousB, nextB, into: b, today: today, clock: &clockB)
            previousB = nextB
            a = try SyncMerge.merge(local: a, remote: b)
            b = try SyncMerge.merge(local: b, remote: a)
            #expect(try doubled(a).isEmpty, "\(today)")
            today = today.adding(days: 7)
        }
        // Every week from A's first window on, Monday and Tuesday, once.
        let shown = try Self.past(a, from: Fixture.date("2027-01-01"), before: today)
        #expect(shown.count == 2 * term.filter { $0 >= Fixture.date("2027-01-11") && $0 < today }.count, "\(shown)")
    }
}

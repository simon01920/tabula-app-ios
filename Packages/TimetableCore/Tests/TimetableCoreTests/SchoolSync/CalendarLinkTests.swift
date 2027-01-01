import Foundation
import Testing
@testable import TimetableCore

/// CALENDAR_LINKS §3, §4, §7: the window of a refreshing feed, the refresh policy and the connection's state. Feeds are invented.
@Suite("Calendar links")
struct CalendarLinkTests {
    typealias Feed = ICSSchoolCalendarTests
    static let zone = Fixture.zone("Europe/Bratislava")
    static let context = CalendarContext(timeZone: zone, firstWeekday: .monday)
    static let scope = "test-scope"

    static func snapshot(_ data: Data, today: String, group: String? = nil, scope: String = scope, previous: SchoolSnapshot? = nil,
                         database: TabulaDatabase? = nil) throws -> ICSSchoolCalendarResult {
        try CalendarLinkFeed.snapshot(CalendarLinkFeed.read(data, languages: ["sk"]), scope: scope, name: "Feed", group: group,
                                      timeZone: zone, today: Fixture.date(today), previous: previous, database: database)
    }

    /// The planner as `applySchoolSync` runs it, with `today` (the past is frozen).
    static func sync(_ previous: SchoolSnapshot?, _ current: SchoolSnapshot, into db: TabulaDatabase, today: String,
                     confirmed: Bool = false) throws -> TabulaDatabase {
        var clock = TestClock()
        let plan = try SchoolSyncPlanner.plan(previous: previous, current: current, database: db,
                                              timetableID: SchoolSyncPlanner.timetableID(source: current.source, scope: current.scope),
                                              confirmed: confirmed, today: Fixture.date(today))
        let result = try SchoolSyncPlannerTests.apply(plan, to: db, clock: &clock)
        #expect(result.validate().filter { $0.severity == .error }.isEmpty)
        return result
    }

    /// "date start subject" of every lesson the timetable shows from Jan to Mar 2027.
    static func shown(_ database: TabulaDatabase, scope: String = scope) throws -> [String] {
        let id = SchoolSyncPlanner.timetableID(source: CalendarLinkConnection.source, scope: scope)
        let resolver = try #require(ScheduleResolver(database: database, timetableID: id, context: context))
        return resolver.days(in: LocalDateRange(start: Fixture.date("2027-01-01"), end: Fixture.date("2027-03-31"))).flatMap(\.entries)
            .map { "\($0.date) \($0.startTime) \($0.subject.name)" }.sorted()
    }

    static func weekly(_ name: String, from day: String, count: Int, time: String = "080000", end: String = "093000") -> String {
        Feed.event(name, "\(day)T\(time)", "\(day)T\(end)", rule: "FREQ=WEEKLY;COUNT=\(count)")
    }

    // MARK: Window

    @Test func aMovingWindowFeedNeverDeletesThePast() throws {
        // USOS style: only the coming weeks. Monday Jan 11: Algebra Mondays, Physics Wednesdays, three weeks each.
        let first = try Self.snapshot(Feed.calendar([Self.weekly("Algebra", from: "20270111", count: 3),
                                                     Self.weekly("Fyzika", from: "20270113", count: 3)]), today: "2027-01-11")
        #expect(first.snapshot.timetable?.range == LocalDateRange(start: Fixture.date("2027-01-11"), end: Fixture.date("2027-01-27")))
        var db = try Self.sync(nil, first.snapshot, into: SchoolSyncPlannerTests.empty, today: "2027-01-11")

        // A week later the feed starts at Jan 18 and Physics is gone: its Jan 13 lesson happened and stays, the later ones go.
        let second = try Self.snapshot(Feed.calendar([Self.weekly("Algebra", from: "20270118", count: 3)]), today: "2027-01-18",
                                       previous: first.snapshot)
        db = try Self.sync(first.snapshot, second.snapshot, into: db, today: "2027-01-18", confirmed: true)
        #expect(try Self.shown(db) == [
            "2027-01-11 08:00 Algebra", "2027-01-13 08:00 Fyzika", "2027-01-18 08:00 Algebra", "2027-01-25 08:00 Algebra",
            "2027-02-01 08:00 Algebra",
        ])
    }

    @Test func aWholeTermFeedThatDropsAPastWeekKeepsIt() throws {
        // STAG style: the whole term. Today is Feb 1; the university later removes the Jan 11 lesson from the file.
        let term = try Self.snapshot(Feed.calendar([Self.weekly("Algebra", from: "20270104", count: 8)]), today: "2027-02-01")
        #expect(term.snapshot.timetable?.range?.start == Fixture.date("2027-02-01"))
        var db = try Self.sync(nil, term.snapshot, into: SchoolSyncPlannerTests.empty, today: "2027-02-01")
        let shownBefore = try Self.shown(db)
        let edited = Feed.calendar([Feed.event("Algebra", "20270104T080000", "20270104T093000"),
                                    Self.weekly("Algebra", from: "20270118", count: 6)])
        db = try Self.sync(term.snapshot, Self.snapshot(edited, today: "2027-02-01", previous: term.snapshot).snapshot, into: db,
                           today: "2027-02-01", confirmed: true)
        #expect(try Self.shown(db) == shownBefore)
    }

    @Test func aReinstallWithTheSameLinkDoublesNothingAndKeepsNotes() throws {
        let link = try #require(URL(string: "https://feeds.example.edu/cal/student-1.ics?key=k1"))
        let scope = try #require(CalendarLinkConnection.scope(for: link))
        // The same address written differently gives the same scope; another link another one.
        #expect(CalendarLinkConnection.scope(for: URL(string: "https://FEEDS.example.edu:443/cal/student-1.ics?key=k1#top")!) == scope)
        #expect(CalendarLinkConnection.scope(for: URL(string: "https://feeds.example.edu/cal/student-1.ics?key=k2")!) != scope)
        #expect(CalendarLinkConnection.scope(for: URL(string: "http://feeds.example.edu/cal/student-1.ics?key=k1")!) == nil)
        #expect(scope.count == 64 && !scope.contains("k1") && !scope.contains("feeds"))

        let data = Feed.calendar([Self.weekly("Algebra", from: "20270111", count: 6), Self.weekly("Fyzika", from: "20270112", count: 6)])
        let first = try Self.snapshot(data, today: "2027-01-11", scope: scope)
        var db = try Self.sync(nil, first.snapshot, into: SchoolSyncPlannerTests.empty, today: "2027-01-11")
        let shownBefore = try Self.shown(db, scope: scope)
        let noted = try #require(db.lessons.firstIndex { !$0.isDeleted })
        db.lessons[noted].notes = "Bring a calculator"

        // Reinstalled a week later (or a second phone): no saved snapshot, the same link, the timetable is already there.
        let again = try Self.snapshot(data, today: "2027-01-18", scope: scope, database: db)
        db = try Self.sync(nil, again.snapshot, into: db, today: "2027-01-18")
        let timetableID = SchoolSyncPlanner.timetableID(source: CalendarLinkConnection.source, scope: scope)
        #expect(db.lessons.filter { !$0.isDeleted && $0.timetableID == timetableID }.count == 2)
        #expect(db.lessons[noted].notes == "Bring a calculator" && !db.lessons[noted].isDeleted)
        #expect(try Self.shown(db, scope: scope) == shownBefore)
        // The database (and so backups and iCloud records, made from it) holds neither the link nor its hash.
        let stored = String(decoding: try JSONEncoder().encode(db), as: UTF8.self)
        #expect(!stored.contains(scope) && !stored.contains("student-1") && !stored.contains("feeds.example.edu"))
    }


    /// A second phone, or Keep and connecting the link again: a lesson the user deleted stays deleted (the reader counts the
    /// deleted lessons as there, `TabulaDatabase.forReader`).
    @Test func aSecondPhoneDoesNotBringBackADeletedLesson() throws {
        let data = Feed.calendar([Self.weekly("Algebra", from: "20270111", count: 6), Self.weekly("Fyzika", from: "20270112", count: 6)])
        let first = try Self.snapshot(data, today: "2027-01-11")
        var db = try Self.sync(nil, first.snapshot, into: SchoolSyncPlannerTests.empty, today: "2027-01-11")
        let physics = try #require(db.subjects.first { $0.name == "Fyzika" })
        let index = try #require(db.lessons.firstIndex { !$0.isDeleted && $0.subjectID == physics.id })
        db.lessons[index].meta.isDeleted = true
        let again = try Self.snapshot(data, today: "2027-01-18", database: db.forReader(scope: Self.scope))
        db = try Self.sync(again.plannerPrevious, again.snapshot, into: db, today: "2027-01-18", confirmed: true)
        let timetableID = SchoolSyncPlanner.timetableID(source: CalendarLinkConnection.source, scope: Self.scope)
        #expect(!db.lessons.contains { !$0.isDeleted && $0.timetableID == timetableID && $0.subjectID == physics.id })
        #expect(db.lessons.filter { !$0.isDeleted && $0.timetableID == timetableID }.count == 1)
    }

    @Test func theWindowStartsAtTheFirstDateWhenTheFeedStartsLaterAndEndsAtItsLastDate() throws {
        let later = try Self.snapshot(Feed.calendar([Self.weekly("Algebra", from: "20270301", count: 2)]), today: "2027-01-11")
        #expect(later.snapshot.timetable?.range == LocalDateRange(start: Fixture.date("2027-03-01"), end: Fixture.date("2027-03-08")))

        let examsOnly = try Self.snapshot(Feed.calendar([Feed.event("Skúška Algebra", "20270120T090000", "20270120T110000")]), today: "2027-01-11")
        #expect(examsOnly.snapshot.timetable == nil)
        #expect(examsOnly.snapshot.exams?.range == LocalDateRange(start: Fixture.date("2027-01-20"), end: Fixture.date("2027-01-20")))

        // Only the past: the window is today alone, so nothing that happened can go.
        let past = try Self.snapshot(Feed.calendar([Self.weekly("Algebra", from: "20261102", count: 2)]), today: "2027-01-11")
        #expect(past.snapshot.timetable?.range == LocalDateRange(day: Fixture.date("2027-01-11")))

        let empty = try Self.snapshot(Feed.calendar([]), today: "2027-01-11")
        #expect(empty.isEmpty)
        #expect(CalendarLinkFeed.window(of: SchoolSnapshot(source: "ics", scope: "s", name: "n"), today: Fixture.date("2027-01-11")) == nil)
    }

    @Test func muchSmallerAnswersAskAndDeleteLessonsRemovesOnlyWhatCameFromTheLink() throws {
        let full = try Self.snapshot(Feed.calendar([Self.weekly("Algebra", from: "20270111", count: 3),
                                                    Self.weekly("Fyzika", from: "20270112", count: 3),
                                                    Self.weekly("Chémia", from: "20270113", count: 3)]), today: "2027-01-11")
        var db = try Self.sync(nil, full.snapshot, into: SchoolSyncPlannerTests.empty, today: "2027-01-11")
        let smaller = try Self.snapshot(Feed.calendar([Self.weekly("Algebra", from: "20270111", count: 3)]), today: "2027-01-11")
        #expect(throws: SchoolSyncError.suspiciousAnswer) {
            try SchoolSyncPlanner.plan(previous: full.snapshot, current: smaller.snapshot, database: db,
                                       timetableID: SchoolSyncPlanner.timetableID(source: "ics", scope: Self.scope))
        }

        // The user's own lesson in a subject of the link, and their own subject.
        let timetableID = SchoolSyncPlanner.timetableID(source: "ics", scope: Self.scope)
        let algebra = try #require(db.subjects.first { $0.name == "Algebra" })
        var own = try #require(db.lessons.first { $0.subjectID == algebra.id })
        own.id = Lesson.ID(UUID())
        own.occurrence = LessonOccurrenceRule(day: .weekday(.friday))
        own.validity = .always
        db.lessons.append(own)
        db = try Self.sync(full.snapshot, CalendarLinkFeed.emptied(full.snapshot), into: db, today: "2027-01-11", confirmed: true)
        #expect(db.lessons.filter { !$0.isDeleted && $0.timetableID == timetableID }.map(\.id) == [own.id])
        #expect(db.subjects.filter { !$0.isDeleted }.map(\.name) == ["Algebra"])   // still used by the user's lesson
    }

    @Test func aChosenGroupFiltersTheFeed() throws {
        let data = Feed.calendar([
            Feed.event("Jazyk", "20270111T080000", "20270111T093000", rule: "FREQ=WEEKLY;COUNT=3", extra: ["DESCRIPTION:1. skupina"]),
            Feed.event("Jazyk", "20270112T080000", "20270112T093000", rule: "FREQ=WEEKLY;COUNT=3", extra: ["DESCRIPTION:2. skupina"]),
        ])
        #expect(try CalendarLinkFeed.read(data, languages: ["sk"]).groups == ["1. skupina", "2. skupina"])
        let second = try Self.snapshot(data, today: "2027-01-11", group: "2. skupina").snapshot
        #expect(second.timetable?.lessons.map(\.weekday) == [.tuesday])
        #expect(second.exams == nil)   // no exams in the feed: the part was not read
    }

    // MARK: Policy and state

    static let t0 = Date(timeIntervalSince1970: 1_800_000_000)
    /// An invented private feed address; it must never appear in anything the connection writes or prints.
    static let canaryLink = URL(string: "https://feeds.example.edu/cal/CANARY-link-token-1.ics?key=CANARY-link-key-1")!

    static func connection(group: String? = nil, previous: SchoolSnapshot? = nil) -> CalendarLinkConnection {
        CalendarLinkConnection(link: canaryLink, group: group, name: "n", timeZone: zone, previous: previous, at: t0)!
    }

    @Test func refreshIsDueAfterSixHoursAndBacksOffAfterFailures() {
        var connection = Self.connection()
        #expect(!CalendarLinkPolicy.isDue(connection, now: Self.t0.addingTimeInterval(5 * 3600)))
        #expect(CalendarLinkPolicy.isDue(connection, now: Self.t0.addingTimeInterval(6 * 3600 + 1)))
        // A clock that moved back does not block refreshing.
        #expect(CalendarLinkPolicy.isDue(connection, now: Self.t0.addingTimeInterval(-60)))

        let later = Self.t0.addingTimeInterval(7 * 3600)
        connection.failed(.download, at: later)
        #expect(!CalendarLinkPolicy.isDue(connection, now: later.addingTimeInterval(59 * 60)))
        #expect(CalendarLinkPolicy.isDue(connection, now: later.addingTimeInterval(61 * 60)))
        connection.failed(.download, at: later)
        #expect(!CalendarLinkPolicy.isDue(connection, now: later.addingTimeInterval(2 * 3600)))
        #expect(CalendarLinkPolicy.isDue(connection, now: later.addingTimeInterval(3 * 3600 + 1)))
        connection.failed(.unreadable, at: later)
        #expect(connection.isPaused && !CalendarLinkPolicy.isDue(connection, now: later.addingTimeInterval(30 * 86400)))

        connection.succeeded(at: later, etag: "\"v2\"", lastModified: nil, snapshot: nil)
        #expect(!connection.isPaused && connection.failures == 0 && connection.problem == nil && connection.etag == "\"v2\"")
        // A 304 carries no validators: the old ones stay.
        connection.succeeded(at: later, etag: nil, lastModified: nil, snapshot: nil)
        #expect(connection.etag == "\"v2\"")
    }

    /// An exams-only file (or a lessons-only one) does not make the connection forget the other part.
    @Test func aPartialFileKeepsTheOtherPartInPrevious() throws {
        let feed = try Self.snapshot(Feed.calendar([Self.weekly("Algebra", from: "20270111", count: 3)]), today: "2027-01-11").snapshot
        var connection = Self.connection(previous: feed)
        var examsOnly = feed
        examsOnly.timetable = nil
        examsOnly.exams = SchoolPart(items: [SchoolExam(externalID: "e", subjectID: feed.subjects.first?.externalID, title: "Test", kind: .test,
                                                        date: Fixture.date("2027-01-20"))])
        connection.succeeded(at: Self.t0, etag: nil, lastModified: nil, snapshot: examsOnly)
        #expect(connection.previous?.timetable == feed.timetable && connection.previous?.exams == examsOnly.exams)
    }

    @Test func notNowIsAskedAgainOnlyAfterSixHours() throws {
        let feed = try Self.snapshot(Feed.calendar([Self.weekly("Algebra", from: "20270111", count: 3)]), today: "2027-01-11")
        var connection = Self.connection(previous: feed.snapshot)
        let asked = Self.t0.addingTimeInterval(7 * 3600)
        let ask = connection.record(.suspicious, snapshot: feed.snapshot, etag: "e", lastModified: nil, at: asked)
        #expect(ask)
        #expect(connection.lastSuccess == Self.t0 && connection.etag == nil && connection.failures == 0)
        #expect(!CalendarLinkPolicy.isDue(connection, now: asked.addingTimeInterval(5 * 3600)))
        #expect(CalendarLinkPolicy.isDue(connection, now: asked.addingTimeInterval(6 * 3600 + 1)))
    }

    @Test func eachApplyOutcomeLeavesTheRightState() throws {
        let feed = try Self.snapshot(Feed.calendar([Self.weekly("Algebra", from: "20270111", count: 3)]), today: "2027-01-11")
        var applied = Self.connection()
        let asksAfterApply = applied.record(.applied, snapshot: feed.snapshot, etag: "e1", lastModified: "m1", at: Self.t0)
        #expect(!asksAfterApply)
        #expect(applied.previous == feed.snapshot && applied.etag == "e1" && applied.problem == nil)
        var deleted = Self.connection()
        _ = deleted.record(.timetableDeleted, snapshot: feed.snapshot, etag: nil, lastModified: nil, at: Self.t0)
        #expect(deleted.problem == .timetableDeleted && deleted.isPaused && deleted.previous == nil)
        var refused = Self.connection()
        _ = refused.record(.refused, snapshot: feed.snapshot, etag: nil, lastModified: nil, at: Self.t0)
        #expect(refused.problem == .refused && refused.failures == 1 && refused.previous == nil)

        // Cancelled background time is not a failure; Remove forgets the link only after Delete Lessons worked.
        #expect(CalendarLinkPolicy.problem(for: URLError(.cancelled), appActive: true) == nil)
        #expect(CalendarLinkPolicy.problem(for: URLError(.timedOut), appActive: true) == .download)
        #expect(CalendarLinkPolicy.problem(for: URLError(.dataLengthExceedsMaximum), appActive: true) == .tooLarge)
        // Suspended in the background mid-request: "connection lost" is not counted.
        #expect(CalendarLinkPolicy.problem(for: URLError(.networkConnectionLost), appActive: false) == nil)
        #expect(CalendarLinkPolicy.problem(for: URLError(.networkConnectionLost), appActive: true) == .download)
        #expect(CalendarLinkPolicy.mayForget(after: .applied) && CalendarLinkPolicy.mayForget(after: .timetableDeleted))
        #expect(!CalendarLinkPolicy.mayForget(after: .refused) && !CalendarLinkPolicy.mayForget(after: .suspicious))
    }

    @Test func aDeadLinkStopsAutomaticRefreshWithoutCountingAsAFailure() {
        var connection = Self.connection()
        for status in [401, 403, 404, 410] { #expect(CalendarLinkPolicy.answer(status: status) == .linkGone) }
        #expect(CalendarLinkPolicy.answer(status: 200) == .content && CalendarLinkPolicy.answer(status: 304) == .notModified)
        for status in [301, 429, 500, 503] { #expect(CalendarLinkPolicy.answer(status: status) == .failed) }
        connection.failed(.linkGone, at: Self.t0)
        #expect(connection.isPaused && connection.failures == 0)
        connection.etag = "x"
        connection.linkReplaced(host: "new.example.edu")
        #expect(!connection.isPaused && connection.etag == nil && connection.host == "new.example.edu")
    }

    @Test func theConnectionFileHoldsOnlyItsFixedFieldsAndNeverTheLink() throws {
        let feed = try Self.snapshot(Feed.calendar([Self.weekly("Algebra", from: "20270111", count: 3)]), today: "2027-01-11")
        var connection = Self.connection(group: "2. skupina", previous: feed.snapshot)
        connection.failed(.download, at: Self.t0)
        connection.etag = "\"v1\""
        connection.lastModified = "Mon, 11 Jan 2027 08:00:00 GMT"
        let data = try JSONEncoder().encode(connection)
        let keys = try #require(JSONSerialization.jsonObject(with: data) as? [String: Any]).keys
        #expect(Set(keys) == ["scope", "host", "group", "name", "timeZoneID", "lastSuccess", "lastAttempt", "failures", "problem",
                              "etag", "lastModified", "previous"])
        #expect(try JSONDecoder().decode(CalendarLinkConnection.self, from: data) == connection)
        #expect(connection.host == "feeds.example.edu" && connection.timeZoneID == "Europe/Bratislava")
        #expect(connection.timeZone(fallback: .gmt) == Self.zone)

        // Canary: the link's path and query are in no encoded form, description or problem text key.
        let outputs = [String(decoding: data, as: UTF8.self), String(describing: connection), String(reflecting: connection)]
            + CalendarLinkProblem.allCases.map { "\($0) \($0.l10nKey)" }
        #expect(outputs.allSatisfy { !$0.contains("CANARY") })
        #expect(CalendarLinkConnection(link: URL(string: "file:///tmp/x.ics")!, group: nil, name: "n", timeZone: Self.zone,
                                       previous: nil, at: Self.t0) == nil)
    }
}

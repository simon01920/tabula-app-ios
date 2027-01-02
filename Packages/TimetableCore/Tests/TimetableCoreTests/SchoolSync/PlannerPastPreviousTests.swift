import Foundation
import Testing
@testable import TimetableCore

/// Known issue in the shared planner, shown for a calendar link (reported 2027-01-02; fix in a separate task, both platforms).
/// `SchoolSyncPlanner` filters the **current** lessons by the frozen-past border (SchoolSyncPlanner.swift, `lessons()`: lessons
/// wholly before today are not read) but not `previous`. A one-time event that lay before today is still in `previous`, is
/// missing from `current` (calendar feeds build runs from today on), so the planner reads it as removed: it counts it, "ends"
/// it yesterday, and hands its notes to the one lesson of the same subject that came in this refresh. The Rozklad connector works
/// around it with `RozkladTimetable.plannerPrevious`. Remove `.disabled` when the planner filters `previous` the same way.
@Suite("Planner: past lessons left in previous")
struct PlannerPastPreviousTests {
    static func file(_ dates: [String]) -> Data {
        ICSSchoolCalendarTests.calendar([
            ICSSchoolCalendarTests.event("Matematika - Prednáška", "20270104T080000", "20270104T094000", rule: "FREQ=WEEKLY;UNTIL=20270329T094000;BYDAY=MO", uid: "w"),
        ] + dates.map { ICSSchoolCalendarTests.event("Konzultácia", "\($0)T100000", "\($0)T110000", uid: "c\($0)") })
    }

    static func snapshot(_ data: Data, today: LocalDate, previous: SchoolSnapshot?) throws -> SchoolSnapshot {
        try ICSSchoolCalendarTests.read(data).snapshot(source: "calendar", scope: "feed-1", name: "Feed", group: nil, timeZone: ICSSchoolCalendarTests.zone,
                                                      today: today, previous: previous).snapshot
    }

    @Test(.disabled("Known planner issue: previous is not filtered by the frozen past (see the suite comment)"))
    func aPastOneTimeEventIsNotRemovedAndKeepsItsNotes() throws {
        let id = SchoolSyncPlanner.timetableID(source: "calendar", scope: "feed-1")
        var clock = TestClock()
        // Connect on Monday 4 January with a consultation on Tuesday 5 January.
        let monday = Fixture.date("2027-01-04")
        let first = try Self.snapshot(Self.file(["20270105"]), today: monday, previous: nil)
        var db = try SchoolSyncPlannerTests.apply(try SchoolSyncPlanner.plan(previous: nil, current: first, database: SchoolSyncPlannerTests.empty,
                                                                              timetableID: id, today: monday), to: SchoolSyncPlannerTests.empty, clock: &clock)
        let consultation = try #require(db.lessons.first { $0.validity == .range(LocalDateRange(start: Fixture.date("2027-01-05"), end: Fixture.date("2027-01-05"))) })
        db.lessons[try #require(db.lessons.firstIndex { $0.id == consultation.id })].notes = "otázky k úlohe 3"
        // Wednesday 6 January: the same file plus a consultation on 19 January.
        let wednesday = Fixture.date("2027-01-06")
        let previous = first.keepingUnread(from: nil)
        let second = try Self.snapshot(Self.file(["20270105", "20270119"]), today: wednesday, previous: previous)
        let plan = try SchoolSyncPlanner.plan(previous: previous, current: second, database: db, timetableID: id, today: wednesday)
        // Only the new consultation is added; the past one is neither removed nor rewritten, and its note stays with it alone.
        #expect(plan.counts[.lessons] == SchoolSyncCount(added: 1, changed: 0, removed: 0))
        db = try SchoolSyncPlannerTests.apply(plan, to: db, clock: &clock)
        #expect(db.lessons.first { $0.id == consultation.id }?.notes == "otázky k úlohe 3")
        #expect(db.lessons.filter { $0.notes == "otázky k úlohe 3" }.count == 1)
    }
}

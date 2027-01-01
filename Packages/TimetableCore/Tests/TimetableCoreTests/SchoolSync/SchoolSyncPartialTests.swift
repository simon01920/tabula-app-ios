import Foundation
import Testing
@testable import TimetableCore

/// A refresh that reads only some parts (`nil` = not read, or a narrower `range`): the next `previous` keeps what was not read
/// (`SchoolSnapshot.keepingUnread`), so a user's deletion stays and a school's withdrawal is carried out at the next full read.
@Suite("School sync with parts not read")
struct SchoolSyncPartialTests {
    typealias T = SchoolSyncPlannerTests
    static let tt = SchoolSyncPlanner.timetableID(source: "test", scope: "school-a|class:1")
    static let week = LocalDateRange(start: T.monday, end: T.monday.adding(days: 6))

    static func full(lessons: [SchoolLesson] = T.base, grades: [String] = ["g0", "g1", "g2"]) -> SchoolSnapshot {
        var snapshot = T.snapshot(lessons)
        snapshot.grades = SchoolPart(items: grades.map { grade($0) }, range: week)
        return snapshot
    }

    /// Grade "gN" is dated monday + N.
    static func grade(_ id: String) -> SchoolGrade {
        SchoolGrade(externalID: id, subjectID: "s0", title: id, valueHundredths: 100, date: T.monday.adding(days: Int(id.dropFirst())!))
    }

    static func live<E: SyncEntity>(_ items: [E], _ kind: String, _ external: String) -> Bool {
        items.first { $0.id == SchoolSyncPlanner.id(kind, external, source: "test", scope: "school-a|class:1") }.map { !$0.isDeleted } ?? false
    }

    /// Syncs `current` and returns the next `previous` as a connector stores it.
    static func sync(_ previous: SchoolSnapshot?, _ current: SchoolSnapshot, _ db: inout TabulaDatabase, _ clock: inout TestClock) throws -> SchoolSnapshot {
        db = try T.apply(SchoolSyncPlanner.plan(previous: previous, current: current, database: db, timetableID: tt, confirmed: true), to: db, clock: &clock)
        return current.keepingUnread(from: previous)
    }

    // full → lessons only → full: the grade the user deleted stays deleted, the one the school withdrew goes; and the other way
    // round for lessons (grades only in between).
    @Test func fullPartialFull() throws {
        var clock = TestClock()
        var db = T.empty
        var previous = try Self.sync(nil, Self.full(), &db, &clock)
        let g0 = try #require(db.grades.firstIndex { $0.id == SchoolSyncPlanner.id("grade", "g0", source: "test", scope: "school-a|class:1") })
        db.grades[g0] = try MutationStamper.delete(db.grades[g0], clock: &clock, now: Fixture.now)
        let c3 = try #require(db.lessons.firstIndex { $0.id == T.lesson(db, Self.full(), "c3")?.id })
        db.lessons[c3] = try MutationStamper.delete(db.lessons[c3], clock: &clock, now: Fixture.now)
        var lessonsOnly = Self.full()
        lessonsOnly.grades = nil
        previous = try Self.sync(previous, lessonsOnly, &db, &clock)
        #expect(previous.grades?.items.map(\.externalID) == ["g0", "g1", "g2"])
        var gradesOnly = Self.full()
        gradesOnly.timetable = nil
        previous = try Self.sync(previous, gradesOnly, &db, &clock)
        #expect(previous.timetable?.lessons.map(\.externalID) == T.base.map(\.externalID))
        // The school withdraws g1 and c2; g0 and c3 are still in its answer.
        previous = try Self.sync(previous, Self.full(lessons: T.base.filter { $0.externalID != "c2" }, grades: ["g0", "g2"]), &db, &clock)
        #expect(!Self.live(db.grades, "grade", "g0") && !Self.live(db.grades, "grade", "g1") && Self.live(db.grades, "grade", "g2"))
        #expect(!Self.live(db.lessons, "lesson", "c3") && !Self.live(db.lessons, "lesson", "c2") && Self.live(db.lessons, "lesson", "c1"))
    }

    // A narrower range read keeps the items of the days it did not read: g2 (not read on Monday–Tuesday) goes at the next full read
    // when the school withdrew it.
    @Test func itemsOutsideANarrowerRangeStayKnown() throws {
        var clock = TestClock()
        var db = T.empty
        var previous = try Self.sync(nil, Self.full(), &db, &clock)
        var narrow = Self.full(grades: ["g0", "g1"])
        narrow.grades?.range = LocalDateRange(start: T.monday, end: T.monday.adding(days: 1))
        previous = try Self.sync(previous, narrow, &db, &clock)
        #expect(Self.live(db.grades, "grade", "g2"))
        #expect(previous.grades?.items.map(\.externalID).sorted() == ["g0", "g1", "g2"])
        _ = try Self.sync(previous, Self.full(grades: ["g0", "g1"]), &db, &clock)
        #expect(!Self.live(db.grades, "grade", "g2"))
    }

    // Subjects of the parts taken from `previous` come along; another source or scope takes nothing.
    @Test func subjectsComeAlongAndOtherFeedsAreIgnored() throws {
        var previous = Self.full()
        previous.subjects = [SchoolSubject(externalID: "s0", name: "Maths"), SchoolSubject(externalID: "s1", name: "Physics"),
                             SchoolSubject(externalID: "s9", name: "Unused")]
        var partial = SchoolSnapshot(source: "test", scope: "school-a|class:1", name: "1.A")
        partial.grades = SchoolPart(items: [Self.grade("g1")], range: Self.week)
        let kept = partial.keepingUnread(from: previous)
        #expect(kept.timetable == previous.timetable && kept.grades == partial.grades)
        #expect(Set(kept.subjects.map(\.externalID)) == ["s0", "s1"])
        var other = previous
        other.scope = "school-b|class:1"
        #expect(partial.keepingUnread(from: other) == partial && partial.keepingUnread(from: nil) == partial)
    }

    // A refresh without a timetable part (exams only, grades only) touches neither the timetable nor its bells: a free-form
    // timetable keeps its 90-minute default, a bell-schedule one stays one.
    @Test func aRefreshWithoutATimetableLeavesTheTimetableAlone() throws {
        let free = T.snapshot([SchoolLesson(externalID: "f", subjectID: "s0", weekday: .monday, start: Fixture.time("08:00"), end: Fixture.time("09:30"))],
                              periods: [])
        for first in [free, Self.full()] {
            var clock = TestClock()
            var db = T.empty
            let previous = try Self.sync(nil, first, &db, &clock)
            var partial = first
            partial.timetable = nil
            partial.exams = SchoolPart(items: [SchoolExam(externalID: "e", subjectID: "s0", title: "Test", kind: .test, date: T.monday)])
            let plan = try SchoolSyncPlanner.plan(previous: previous, current: partial, database: db, timetableID: Self.tt, confirmed: true)
            #expect(plan.timetables.isEmpty && plan.bellSchedules.isEmpty && plan.lessons.isEmpty && plan.deletedLessons.isEmpty)
            #expect(plan.exams.count == 1)
        }
    }

    /// Random refreshes that read random parts (and narrower ranges), with user deletions: after every step the parts read show
    /// exactly the school's items minus those the user deleted, and the parts not read are untouched.
    @Test func propertyPartialRefreshes() throws {
        var rng = TestRNG(seed: 0x9A27)
        var budget = FailureBudget()
        let lessonPool = T.base + (0..<3).map { T.lesson("x\($0)", 4, .friday, period: $0) }
        for round in 0..<40 {
            var clock = TestClock()
            var db = T.empty
            var previous: SchoolSnapshot?
            var deletedLessons = Set<String>(), deletedGrades = Set<String>()
            for step in 0..<8 {
                let lessons = lessonPool.filter { _ in Int.random(in: 0...3, using: &rng) > 0 }
                let readLessons = step == 0 || Bool.random(using: &rng)
                let readGrades = step == 0 || !readLessons || Bool.random(using: &rng)
                let narrow = step > 0 && Int.random(in: 0...2, using: &rng) == 0
                let range = narrow ? LocalDateRange(start: T.monday, end: T.monday.adding(days: 2)) : Self.week
                let grades = (0..<6).map { "g\($0)" }.filter { range.contains(Self.grade($0).date) && Int.random(in: 0...3, using: &rng) > 0 }
                var current = Self.full(lessons: lessons, grades: grades)
                current.grades?.range = range
                if !readLessons { current.timetable = nil }
                if !readGrades { current.grades = nil }
                let before = db
                previous = try Self.sync(previous, current, &db, &clock)
                if readLessons {
                    deletedLessons.formIntersection(lessons.map(\.externalID))
                    for lesson in lessonPool where Self.live(db.lessons, "lesson", lesson.externalID)
                        != (lessons.contains(lesson) && !deletedLessons.contains(lesson.externalID)) {
                        budget.record("round \(round) step \(step): lesson \(lesson.externalID) live \(Self.live(db.lessons, "lesson", lesson.externalID))")
                    }
                } else if db.lessons != before.lessons || db.timetables != before.timetables || db.bellSchedules != before.bellSchedules {
                    budget.record("round \(round) step \(step): timetable, bells or lessons changed without a timetable read")
                }
                if !readGrades, db.grades != before.grades { budget.record("round \(round) step \(step): grades changed without a read") }
                if readGrades {
                    deletedGrades = deletedGrades.filter { !range.contains(Self.grade($0).date) || grades.contains($0) }
                }
                for id in (0..<6).map({ "g\($0)" }) {
                    let wasLive = Self.live(before.grades, "grade", id), isLive = Self.live(db.grades, "grade", id)
                    if readGrades && range.contains(Self.grade(id).date) {
                        if isLive != (grades.contains(id) && !deletedGrades.contains(id)) {
                            budget.record("round \(round) step \(step): grade \(id) live \(isLive)")
                        }
                    } else if isLive != wasLive {
                        budget.record("round \(round) step \(step): grade \(id) not read but changed")
                    }
                }
                // The user deletes a live lesson and a live grade.
                if let index = db.lessons.indices.filter({ !db.lessons[$0].isDeleted }).randomElement(using: &rng), Bool.random(using: &rng),
                   let lesson = lessonPool.first(where: { T.lesson(db, current, $0.externalID)?.id == db.lessons[index].id }) {
                    db.lessons[index] = try MutationStamper.delete(db.lessons[index], clock: &clock, now: Fixture.now)
                    deletedLessons.insert(lesson.externalID)
                }
                if let index = db.grades.indices.filter({ !db.grades[$0].isDeleted }).randomElement(using: &rng), Bool.random(using: &rng),
                   let id = (0..<6).map({ "g\($0)" }).first(where: { SchoolSyncPlanner.id("grade", $0, source: "test", scope: "school-a|class:1") == db.grades[index].id }) {
                    db.grades[index] = try MutationStamper.delete(db.grades[index], clock: &clock, now: Fixture.now)
                    deletedGrades.insert(id)
                }
            }
        }
        #expect(budget.count == 0)
    }
}

import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC §2, the frozen past on a refresh: a lesson or change that lies wholly before today takes no part, on either side
/// of the merge (`previous` and `current`): not removed, not added, not rewritten, not counted, and its notes stay where they are.
/// A subject missing from the last answer is not new when it is stored: the user's name stays.
@Suite("Planner: past lessons left in previous")
struct PlannerPastPreviousTests {
    typealias T = SchoolSyncPlannerTests

    static func file(_ dates: [String]) -> Data {
        ICSSchoolCalendarTests.calendar([
            ICSSchoolCalendarTests.event("Matematika - Prednáška", "20270104T080000", "20270104T094000", rule: "FREQ=WEEKLY;UNTIL=20270329T094000;BYDAY=MO", uid: "w"),
        ] + dates.map { ICSSchoolCalendarTests.event("Konzultácia", "\($0)T100000", "\($0)T110000", uid: "c\($0)") })
    }

    static func snapshot(_ data: Data, today: LocalDate, previous: SchoolSnapshot?) throws -> SchoolSnapshot {
        try ICSSchoolCalendarTests.read(data).snapshot(source: "calendar", scope: "feed-1", name: "Feed", group: nil, timeZone: ICSSchoolCalendarTests.zone,
                                                      today: today, previous: previous).snapshot
    }

    /// Calendar feeds build runs from today on: a one-time event of last week is in `previous` only.
    @Test func aPastOneTimeEventIsNotRemovedAndKeepsItsNotes() throws {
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

    /// EduPage-style: a weekly lesson whose version ended on 25 January, still in every answer; on 10 February the school adds a
    /// lesson of the same subject. The ended one stays with its note (nothing "moved"), the new one has none.
    @Test func aWeeklyLessonThatEndedInThePastStaysWithItsNotes() throws {
        var clock = TestClock()
        var ended = T.lesson("c1", 0, .monday, period: 0)
        ended.validity = LocalDateRange(start: Fixture.date("2027-01-04"), end: Fixture.date("2027-01-25"))
        let first = T.snapshot([ended, T.lesson("c3", 2, .tuesday, period: 0)], subjects: Array(T.subjects.prefix(3)))
        let id = T.timetableID(first)
        var db = try T.apply(SchoolSyncPlanner.plan(previous: nil, current: first, database: T.empty, timetableID: id,
                                                    today: Fixture.date("2027-01-04")), to: T.empty, clock: &clock)
        let lesson = try #require(T.lesson(db, first, "c1"))
        db.lessons[try #require(db.lessons.firstIndex { $0.id == lesson.id })].notes = "test on fractions"
        var added = T.lesson("c9", 0, .wednesday, period: 1)
        added.validity = LocalDateRange(start: Fixture.date("2027-02-15"), end: Fixture.date("2027-06-30"))
        var second = first
        second.timetable!.lessons.append(added)
        let today = Fixture.date("2027-02-10")
        let plan = try SchoolSyncPlanner.plan(previous: first, current: second, database: db, timetableID: id, today: today)
        #expect(plan.counts[.lessons] == SchoolSyncCount(added: 1))
        #expect(plan.deletedLessons.isEmpty && !plan.lessons.contains { $0.id == lesson.id })
        db = try T.apply(plan, to: db, clock: &clock)
        #expect(T.lesson(db, second, "c1")?.notes == "test on fractions" && T.lesson(db, second, "c1")?.validity == lesson.validity)
        #expect(T.lesson(db, second, "c9")?.notes == nil)
        #expect(try SchoolSyncPlanner.plan(previous: second, current: second, database: db, timetableID: id, today: today.adding(days: 7)).isEmpty)
    }

    /// MAIS/AIS: one course in two runs with stable IDs around the exam break; the first run is over. The same answer changes
    /// nothing, and a make-up run of the course does not take the first run's note.
    @Test func aSplitRunThatEndedIsNotRemovedOrRewritten() throws {
        func run(_ external: String, _ from: String, _ to: String) -> SchoolLesson {
            SchoolLesson(externalID: external, subjectID: "s0", weekday: .monday, start: Fixture.time("08:00"), end: Fixture.time("09:30"),
                         validity: LocalDateRange(start: Fixture.date(from), end: Fixture.date(to)))
        }
        let answer = SchoolSnapshot(source: "mais", scope: "uni|group:1", name: "Group", subjects: [T.subjects[0]],
                                    timetable: SchoolTimetable(periods: [], days: Weekday.workweek,
                                                               lessons: [run("L#1", "2027-01-04", "2027-01-18"), run("L#2", "2027-02-08", "2027-03-29")]))
        let id = SchoolSyncPlanner.timetableID(source: "mais", scope: "uni|group:1")
        var clock = TestClock()
        var db = try T.apply(SchoolSyncPlanner.plan(previous: nil, current: answer, database: T.empty, timetableID: id,
                                                    today: Fixture.date("2027-01-04")), to: T.empty, clock: &clock)
        let first = try #require(T.lesson(db, answer, "L#1"))
        db.lessons[try #require(db.lessons.firstIndex { $0.id == first.id })].notes = "seminar paper"
        let today = Fixture.date("2027-02-10")
        #expect(try SchoolSyncPlanner.plan(previous: answer, current: answer, database: db, timetableID: id, today: today).isEmpty)
        var makeUp = answer
        makeUp.timetable!.lessons.append(run("L#3", "2027-04-05", "2027-04-26"))
        let plan = try SchoolSyncPlanner.plan(previous: answer, current: makeUp, database: db, timetableID: id, today: today)
        #expect(plan.counts[.lessons] == SchoolSyncCount(added: 1))
        db = try T.apply(plan, to: db, clock: &clock)
        #expect(T.lesson(db, makeUp, "L#1")?.notes == "seminar paper" && T.lesson(db, makeUp, "L#1")?.validity == first.validity)
        #expect(T.lesson(db, makeUp, "L#3")?.notes == nil)
    }

    /// An edit the app makes: stamped, so the field's clock tells it was written after the sync created the entity.
    static func edit<E: SyncEntity>(_ items: inout [E], _ id: E.ID?, clock: inout TestClock, _ change: (inout E) -> Void) throws {
        let index = try #require(items.firstIndex { $0.id == id })
        var edited = items[index]
        change(&edited)
        items[index] = try MutationStamper.stamp(old: items[index], new: edited, clock: &clock, now: Fixture.now)
    }

    static func dated(_ external: String, _ subject: Int, _ date: String, room: String? = nil, teacher: String? = nil) -> SchoolLesson {
        let day = Fixture.date(date)
        return SchoolLesson(externalID: external, subjectID: "s\(subject)", weekday: day.weekday, start: Fixture.time("08:00"),
                            end: Fixture.time("09:00"), validity: LocalDateRange(start: day, end: day), room: room, teacher: teacher)
    }

    static func windowed(_ lessons: [SchoolLesson], _ subjects: [SchoolSubject], _ from: String, _ to: String) -> SchoolSnapshot {
        SchoolSnapshot(source: "calendar", scope: "feed-1", name: "Feed", subjects: subjects,
                       timetable: SchoolTimetable(periods: [], days: Weekday.workweek, lessons: lessons,
                                                  range: LocalDateRange(start: Fixture.date(from), end: Fixture.date(to))))
    }

    /// A feed of a window: Physics and Chemistry have lessons only in March, so January's answer does not list them. Back in the
    /// window, Physics keeps the name the student gave it; Chemistry, which the school renamed meanwhile and nobody touched,
    /// takes the school's new name.
    @Test func aRenamedSubjectMissingFromTheLastAnswerKeepsTheUsersName() throws {
        let algebra = Self.dated("a", 0, "2027-01-11"), physics = Self.dated("p", 1, "2027-03-01"), chemistry = Self.dated("c", 2, "2027-03-02")
        let id = SchoolSyncPlanner.timetableID(source: "calendar", scope: "feed-1")
        var clock = TestClock()
        let first = Self.windowed([algebra, physics, chemistry], Array(T.subjects.prefix(3)), "2027-01-04", "2027-03-31")
        var db = try T.apply(SchoolSyncPlanner.plan(previous: nil, current: first, database: T.empty, timetableID: id,
                                                    today: Fixture.date("2027-01-04")), to: T.empty, clock: &clock)
        try Self.edit(&db.subjects, T.subject(db, first, "s1")?.id, clock: &clock) { $0.name = "Fyzika (moja)"; $0.shortName = "FYZ" }
        let second = Self.windowed([algebra], [T.subjects[0]], "2027-01-11", "2027-01-24")
        db = try T.apply(SchoolSyncPlanner.plan(previous: first, current: second, database: db, timetableID: id,
                                                today: Fixture.date("2027-01-11")), to: db, clock: &clock)
        #expect(T.subject(db, second, "s1")?.isDeleted == false && T.subject(db, second, "s2")?.isDeleted == false)
        let renamed = SchoolSubject(externalID: "s2", name: "Chemistry 2", shortName: "CH2")
        let third = Self.windowed([physics, chemistry], [T.subjects[1], renamed], "2027-02-22", "2027-03-07")
        let plan = try SchoolSyncPlanner.plan(previous: second.keepingUnread(from: first), current: third, database: db, timetableID: id,
                                              today: Fixture.date("2027-02-22"))
        #expect(plan.counts[.subjects] == SchoolSyncCount(changed: 1))   // both remembered when they left: nothing guessed
        db = try T.apply(plan, to: db, clock: &clock)
        #expect(T.subject(db, third, "s1")?.name == "Fyzika (moja)" && T.subject(db, third, "s1")?.shortName == "FYZ")
        #expect(T.subject(db, third, "s2")?.name == "Chemistry 2" && T.subject(db, third, "s2")?.shortName == "CH2")
    }

    /// The fallback: a snapshot saved before 2027-01-02 has no remembered records (it loads with `departed == nil`). A lesson
    /// back in the window after that snapshot missed it keeps the room the student changed; the teacher the school changed (and
    /// nobody wrote since the sync made the lesson) follows the school.
    @Test func anOldSnapshotWithoutRecordsFallsBackPerField() throws {
        let algebra = Self.dated("a", 0, "2027-01-11"), physics = Self.dated("p", 1, "2027-03-01", room: "R1", teacher: "T1")
        let id = SchoolSyncPlanner.timetableID(source: "calendar", scope: "feed-1")
        var clock = TestClock()
        let first = Self.windowed([algebra, physics], Array(T.subjects.prefix(2)), "2027-01-04", "2027-03-31")
        var db = try T.apply(SchoolSyncPlanner.plan(previous: nil, current: first, database: T.empty, timetableID: id,
                                                    today: Fixture.date("2027-01-04")), to: T.empty, clock: &clock)
        try Self.edit(&db.lessons, T.lesson(db, first, "p")?.id, clock: &clock) { $0.room = "Lab 2" }
        let second = Self.windowed([algebra], [T.subjects[0]], "2027-01-11", "2027-01-24")
        db = try T.apply(SchoolSyncPlanner.plan(previous: first, current: second, database: db, timetableID: id,
                                                today: Fixture.date("2027-01-11")), to: db, clock: &clock)
        let third = Self.windowed([Self.dated("p", 1, "2027-03-01", room: "R1", teacher: "T9")], [T.subjects[1]], "2027-02-22", "2027-03-07")
        // As the previous app version saved it: the bare answer, no remembered records.
        let data = try JSONEncoder().encode(second)
        #expect(String(decoding: data, as: UTF8.self).contains("departed") == false)
        let old = try JSONDecoder().decode(SchoolSnapshot.self, from: data)
        #expect(old.departed == nil && old == second)
        let plan = try SchoolSyncPlanner.plan(previous: old, current: third, database: db, timetableID: id, today: Fixture.date("2027-02-22"))
        #expect(plan.counts[.lessons] == SchoolSyncCount(changed: 1, kept: 1))
        db = try T.apply(plan, to: db, clock: &clock)
        #expect(T.lesson(db, third, "p")?.room == "Lab 2" && T.lesson(db, third, "p")?.teacher == "T9")
    }

    /// Device A brought a homework and a test; the student wrote their own notes on both. Device B, whose last answer knew
    /// neither, refreshes after the school moved both dates: the notes stay the student's, the dates follow the school.
    @Test func aTaskAndAnExamMissingFromPreviousKeepTheStudentsNotes() throws {
        let range = LocalDateRange(start: Fixture.date("2027-01-04"), end: Fixture.date("2027-03-31"))
        func answer(due: String, date: String) -> SchoolSnapshot {
            var snapshot = T.snapshot(T.base, subjects: Array(T.subjects.prefix(4)))
            snapshot.tasks = SchoolPart(items: [SchoolTask(externalID: "t1", subjectID: "s0", title: "Exercises", kind: .homework,
                                                           due: Fixture.date(due), notes: "p. 12")], range: range)
            snapshot.exams = SchoolPart(items: [SchoolExam(externalID: "e1", subjectID: "s1", title: "Test 1", kind: .test,
                                                           date: Fixture.date(date), notes: "chapter 1")], range: range)
            return snapshot
        }
        var none = T.snapshot(T.base, subjects: Array(T.subjects.prefix(4)))
        none.tasks = SchoolPart(items: [], range: range)
        none.exams = SchoolPart(items: [], range: range)
        let id = T.timetableID(none)
        var clock = TestClock()
        let today = Fixture.date("2027-01-11")
        var db = try T.apply(SchoolSyncPlanner.plan(previous: nil, current: none, database: T.empty, timetableID: id, today: today),
                             to: T.empty, clock: &clock)
        db = try T.apply(SchoolSyncPlanner.plan(previous: none, current: answer(due: "2027-01-20", date: "2027-01-25"), database: db,
                                                timetableID: id, today: today), to: db, clock: &clock)
        let task: TaskItem.ID = SchoolSyncPlanner.id("task", "t1", source: "test", scope: "school-a|class:1")
        let exam: Exam.ID = SchoolSyncPlanner.id("exam", "e1", source: "test", scope: "school-a|class:1")
        try Self.edit(&db.tasks, task, clock: &clock) { $0.notes = "mine: ask about 4b" }
        try Self.edit(&db.exams, exam, clock: &clock) { $0.notes = "mine: revise 1.3" }
        let plan = try SchoolSyncPlanner.plan(previous: none, current: answer(due: "2027-01-21", date: "2027-01-26"), database: db,
                                              timetableID: id, today: today)
        #expect(plan.counts[.tasks] == SchoolSyncCount(changed: 1, kept: 1) && plan.counts[.exams] == SchoolSyncCount(changed: 1, kept: 1))
        db = try T.apply(plan, to: db, clock: &clock)
        let storedTask = try #require(db.tasks.first { $0.id == task }), storedExam = try #require(db.exams.first { $0.id == exam })
        #expect(storedTask.notes == "mine: ask about 4b" && storedTask.due == .date(Fixture.date("2027-01-21")))
        #expect(storedExam.notes == "mine: revise 1.3" && storedExam.date == Fixture.date("2027-01-26"))
    }

    /// A lesson that ended on Monday 25 January, extended by the school on Wednesday 27 January without a gap (its next turn,
    /// 1 February, is still to come): the same lesson goes on, with its note; no new generation.
    @Test func aLessonExtendedWithoutAGapStaysOneLesson() throws {
        var clock = TestClock()
        var ended = T.lesson("c1", 0, .monday, period: 0)
        ended.validity = LocalDateRange(start: Fixture.date("2027-01-04"), end: Fixture.date("2027-01-25"))
        let first = T.snapshot([ended, T.lesson("c3", 2, .tuesday, period: 0)], subjects: Array(T.subjects.prefix(3)))
        let id = T.timetableID(first)
        var db = try T.apply(SchoolSyncPlanner.plan(previous: nil, current: first, database: T.empty, timetableID: id,
                                                    today: Fixture.date("2027-01-04")), to: T.empty, clock: &clock)
        try Self.edit(&db.lessons, T.lesson(db, first, "c1")?.id, clock: &clock) { $0.notes = "compass" }
        var second = first
        second.timetable!.lessons[0].validity = LocalDateRange(start: Fixture.date("2027-01-04"), end: Fixture.date("2027-03-29"))
        let plan = try SchoolSyncPlanner.plan(previous: first, current: second, database: db, timetableID: id, today: Fixture.date("2027-01-27"))
        #expect(plan.counts[.lessons] == SchoolSyncCount(changed: 1))
        db = try T.apply(plan, to: db, clock: &clock)
        #expect(T.lesson(db, second, "c1")?.validity == .range(LocalDateRange(start: Fixture.date("2027-01-04"), end: Fixture.date("2027-03-29"))))
        #expect(db.lessons.filter { !$0.isDeleted }.count == 2)
        let resolver = try #require(ScheduleResolver(database: db, timetableID: id, context: T.context))
        #expect(resolver.day(Fixture.date("2027-02-01")).entries.first?.notes == "compass")
    }

    /// A file without a window: three consultations of last week are in `previous` only. They are not read, so they do not make
    /// the answer "much smaller" either, and the refresh changes nothing.
    @Test func pastLessonsInPreviousDoNotMakeAnAnswerSuspicious() throws {
        func lesson(_ external: String, _ date: String?) -> SchoolLesson {
            let day = date.map(Fixture.date)
            return SchoolLesson(externalID: external, subjectID: "s0", weekday: day?.weekday ?? .monday, start: Fixture.time("10:00"),
                                end: Fixture.time("11:00"), validity: day.map { LocalDateRange(start: $0, end: $0) })
        }
        let weekly = lesson("w", nil)
        func answer(_ lessons: [SchoolLesson]) -> SchoolSnapshot {
            SchoolSnapshot(source: "calendar", scope: "feed-1", name: "Feed", subjects: [T.subjects[0]],
                           timetable: SchoolTimetable(periods: [], days: Weekday.workweek, lessons: lessons))
        }
        let first = answer([weekly, lesson("a", "2027-01-05"), lesson("b", "2027-01-06"), lesson("c", "2027-01-07")])
        let id = SchoolSyncPlanner.timetableID(source: "calendar", scope: "feed-1")
        var clock = TestClock()
        let db = try T.apply(SchoolSyncPlanner.plan(previous: nil, current: first, database: T.empty, timetableID: id,
                                                    today: Fixture.date("2027-01-04")), to: T.empty, clock: &clock)
        #expect(try SchoolSyncPlanner.plan(previous: first, current: answer([weekly]), database: db, timetableID: id,
                                           today: Fixture.date("2027-01-11")).isEmpty)
        // Without `today` (and no window) nothing is past: three of four gone is suspicious.
        #expect(throws: SchoolSyncError.suspiciousAnswer) {
            try SchoolSyncPlanner.plan(previous: first, current: answer([weekly]), database: db, timetableID: id)
        }
    }

    static let week = LocalDateRange(start: Fixture.date("2027-01-11"), end: Fixture.date("2027-01-17"))

    static func withChanges(_ items: [SchoolChange]) -> SchoolSnapshot {
        T.snapshot(T.base, subjects: Array(T.subjects.prefix(4)), changes: SchoolPart(items: items, range: week))
    }

    static func cancel(_ external: String, _ date: String, _ lesson: String) -> SchoolChange {
        SchoolChange(externalID: external, date: Fixture.date(date), kind: .cancel, lessonID: lesson)
    }

    static func overrideID(_ external: String) -> ScheduleOverride.ID {
        SchoolSyncPlanner.id("change", external, source: "test", scope: "school-a|class:1")
    }

    static func apply(_ previous: SchoolSnapshot?, _ current: SchoolSnapshot, _ db: TabulaDatabase, today: String,
                      clock: inout TestClock) throws -> TabulaDatabase {
        try T.apply(SchoolSyncPlanner.plan(previous: previous, current: current, database: db, timetableID: T.timetableID(current),
                                           today: Fixture.date(today)), to: db, clock: &clock)
    }

    /// Monday's cancellation came on Friday 8 January and the user removed it on Tuesday. On this device (its last answer has
    /// it) and on device B (its last answer knew no changes) a refresh on Wednesday leaves it removed: a past change already in
    /// the database is never brought back. Wednesday's (today) is written.
    @Test func aPastCancellationTheUserRemovedDoesNotComeBackOnAnotherDevice() throws {
        var clock = TestClock()
        let none = Self.withChanges([])
        let id = T.timetableID(none)
        var db = try Self.apply(nil, none, T.empty, today: "2027-01-04", clock: &clock)
        let answer = Self.withChanges([Self.cancel("x1", "2027-01-11", "c1")])
        db = try Self.apply(none, answer, db, today: "2027-01-08", clock: &clock)
        try Self.edit(&db.overrides, Self.overrideID("x1"), clock: &clock) { $0.meta.isDeleted = true }
        var later = answer
        later.changes!.items.append(Self.cancel("x4", "2027-01-13", "c4"))
        for previous in [answer, none] {
            let plan = try SchoolSyncPlanner.plan(previous: previous, current: later, database: db, timetableID: id, today: Fixture.date("2027-01-13"))
            #expect(plan.overrides.map(\.id) == [Self.overrideID("x4")])
            #expect(plan.counts[.changes] == SchoolSyncCount(added: 1))
            let after = try T.apply(plan, to: db, clock: &clock)
            #expect(after.overrides.first { $0.id == Self.overrideID("x1") }?.isDeleted == true)
        }
    }

    /// A refresh on Wednesday: a past change is never removed or rewritten (Monday's, no longer listed, stays; Tuesday's room
    /// change keeps its first room), but one never seen is added late (Monday's cancellation of c2), and today's is read.
    @Test func pastChangesAreNeverRemovedOrRewrittenButLateOnesAreAdded() throws {
        var clock = TestClock()
        func room(_ room: String) -> SchoolChange {
            SchoolChange(externalID: "x2", date: Fixture.date("2027-01-12"), kind: .modify, lessonID: "c3", room: room)
        }
        let first = Self.withChanges([Self.cancel("x1", "2027-01-11", "c1"), room("R5")])
        let id = T.timetableID(first)
        var db = try Self.apply(nil, first, T.empty, today: "2027-01-04", clock: &clock)
        let second = Self.withChanges([room("R9"), Self.cancel("x3", "2027-01-11", "c2"), Self.cancel("x4", "2027-01-13", "c4")])
        let plan = try SchoolSyncPlanner.plan(previous: first, current: second, database: db, timetableID: id, today: Fixture.date("2027-01-13"))
        #expect(plan.deletedOverrides.isEmpty && Set(plan.overrides.map(\.id)) == [Self.overrideID("x3"), Self.overrideID("x4")])
        #expect(plan.counts[.changes] == SchoolSyncCount(added: 2))
        db = try T.apply(plan, to: db, clock: &clock)
        #expect(db.overrides.first { $0.id == Self.overrideID("x1") }?.isDeleted == false)
        guard case .modifyLesson(_, let patch)? = db.overrides.first(where: { $0.id == Self.overrideID("x2") })?.change else {
            Issue.record("x2 missing"); return
        }
        #expect(patch.room == "R5")
    }

    /// An own change and a school change on the same past lesson: a refresh removes neither (the past is frozen); the resolver
    /// replays both. On a future day the own one wins (the school's is removed), and once the user removes the own one the
    /// school's comes back, also when the refresh runs only after that day.
    @Test func ownAndSchoolChangesOnAPastDayAndTheFreedReturn() throws {
        var clock = TestClock()
        let answer = Self.withChanges([Self.cancel("x1", "2027-01-11", "c1")])
        let id = T.timetableID(answer)
        let c1: Lesson.ID = SchoolSyncPlanner.id("lesson", "c1", source: "test", scope: "school-a|class:1")
        func own(_ db: inout TabulaDatabase) throws -> ScheduleOverride.ID {
            let made = ScheduleOverride(id: ScheduleOverride.ID(UUID()), meta: .created(at: .zero), timetableID: id, date: Fixture.date("2027-01-11"),
                                        change: .modifyLesson(c1, LessonPatch(room: "Gym")))
            db.overrides.append(try MutationStamper.stamp(old: nil, new: made, clock: &clock, now: Fixture.now))
            return made.id
        }
        var db = try Self.apply(nil, answer, T.empty, today: "2027-01-04", clock: &clock)
        // After the day: the user adds an own change on Monday's lesson; Wednesday's refresh keeps both.
        var past = db
        _ = try own(&past)
        #expect(try SchoolSyncPlanner.plan(previous: answer, current: answer, database: past, timetableID: id, today: Fixture.date("2027-01-13")).isEmpty)
        // Before the day: the own change wins on Friday's refresh, the user removes it on Saturday, the next refresh is Wednesday.
        let mine = try own(&db)
        db = try Self.apply(answer, answer, db, today: "2027-01-08", clock: &clock)
        #expect(db.overrides.first { $0.id == Self.overrideID("x1") }?.isDeleted == true)
        try Self.edit(&db.overrides, mine, clock: &clock) { $0.meta.isDeleted = true }
        db = try Self.apply(answer, answer, db, today: "2027-01-13", clock: &clock)
        #expect(db.overrides.first { $0.id == Self.overrideID("x1") }?.isDeleted == false)
    }

    /// The school moves Tuesday's cancellation (past) to next Tuesday under the same ID: the past day keeps its own, the new
    /// date is a new change; when the school drops it later, only the new one goes.
    @Test func aChangeMovedFromAPastDayIsANewOne() throws {
        var clock = TestClock()
        let week = LocalDateRange(start: Fixture.date("2027-01-11"), end: Fixture.date("2027-01-24"))
        func answer(_ items: [SchoolChange]) -> SchoolSnapshot {
            T.snapshot(T.base, subjects: Array(T.subjects.prefix(4)), changes: SchoolPart(items: items, range: week))
        }
        let first = answer([Self.cancel("x5", "2027-01-12", "c3")])
        let id = T.timetableID(first)
        var db = try Self.apply(nil, first, T.empty, today: "2027-01-04", clock: &clock)
        let moved = answer([Self.cancel("x5", "2027-01-19", "c3")])
        let plan = try SchoolSyncPlanner.plan(previous: first, current: moved, database: db, timetableID: id, today: Fixture.date("2027-01-13"))
        let again = Self.overrideID("x5|again")
        #expect(plan.overrides.map(\.id) == [again] && plan.deletedOverrides.isEmpty && plan.counts[.changes] == SchoolSyncCount(added: 1))
        db = try T.apply(plan, to: db, clock: &clock)
        #expect(db.overrides.first { $0.id == Self.overrideID("x5") }?.date == Fixture.date("2027-01-12"))
        #expect(db.overrides.first { $0.id == again }?.date == Fixture.date("2027-01-19"))
        #expect(try SchoolSyncPlanner.plan(previous: moved, current: moved, database: db, timetableID: id, today: Fixture.date("2027-01-14")).isEmpty)
        let dropped = try SchoolSyncPlanner.plan(previous: moved, current: answer([]), database: db, timetableID: id, confirmed: true,
                                                 today: Fixture.date("2027-01-14"))
        #expect(dropped.deletedOverrides == [again])
    }

    /// The reverse: on Wednesday the school moves next Tuesday's cancellation to yesterday under the same ID. It is not lost: the
    /// one change moves to the past day (a late one there), and the coming Tuesday is held again.
    @Test func aChangeMovedIntoThePastMovesThere() throws {
        var clock = TestClock()
        let week = LocalDateRange(start: Fixture.date("2027-01-11"), end: Fixture.date("2027-01-24"))
        func answer(_ date: String) -> SchoolSnapshot {
            T.snapshot(T.base, subjects: Array(T.subjects.prefix(4)), changes: SchoolPart(items: [Self.cancel("x6", date, "c3")], range: week))
        }
        let first = answer("2027-01-19")
        var db = try Self.apply(nil, first, T.empty, today: "2027-01-04", clock: &clock)
        let plan = try SchoolSyncPlanner.plan(previous: first, current: answer("2027-01-12"), database: db, timetableID: T.timetableID(first),
                                              today: Fixture.date("2027-01-13"))
        #expect(plan.overrides.map(\.id) == [Self.overrideID("x6")] && plan.deletedOverrides.isEmpty)
        db = try T.apply(plan, to: db, clock: &clock)
        #expect(db.overrides.filter { !$0.isDeleted }.map(\.date) == [Fixture.date("2027-01-12")])
    }

    // MARK: Remembered records (items that left the answer)

    /// RISKS #189's old case: the school changed a room, a teacher, a grade and a due date in ordinary refreshes, then the items
    /// left the answer and came back changed again. Merged against the remembered version, each field the school changed follows
    /// it; what the student did meanwhile (a note, a room, a weight, task notes) stays. Nothing is guessed.
    @Test func aReturningItemFollowsTheSchoolWhereTheSchoolChangedIt() throws {
        let range = LocalDateRange(start: Fixture.date("2027-01-04"), end: Fixture.date("2027-03-31"))
        func answer(_ lessons: [SchoolLesson], subjects: [Int], window: (String, String), grade: Int?, due: String?) -> SchoolSnapshot {
            var snapshot = Self.windowed(lessons, subjects.map { T.subjects[$0] }, window.0, window.1)
            snapshot.grades = SchoolPart(items: grade.map { [SchoolGrade(externalID: "g1", subjectID: "s0", title: "Quiz", valueHundredths: $0,
                                                                        date: Fixture.date("2027-01-05"))] } ?? [], range: range)
            snapshot.tasks = SchoolPart(items: due.map { [SchoolTask(externalID: "t1", subjectID: "s0", title: "Exercises", kind: .homework,
                                                                    due: Fixture.date($0), notes: "p. 12")] } ?? [], range: range)
            return snapshot
        }
        let a = Self.dated("a", 0, "2027-01-11")
        func p(_ room: String, _ teacher: String) -> SchoolLesson { Self.dated("p", 1, "2027-03-01", room: room, teacher: teacher) }
        func q(_ room: String, _ teacher: String) -> SchoolLesson { Self.dated("q", 1, "2027-03-02", room: room, teacher: teacher) }
        let id = SchoolSyncPlanner.timetableID(source: "calendar", scope: "feed-1")
        var clock = TestClock()
        var db = T.empty, stored: SchoolSnapshot?
        func refresh(_ current: SchoolSnapshot, _ today: String) throws -> SchoolSyncPlan {
            let plan = try SchoolSyncPlanner.plan(previous: stored, current: current, database: db, timetableID: id, today: Fixture.date(today))
            db = try T.apply(plan, to: db, clock: &clock)
            stored = current.keepingUnread(from: stored)
            return plan
        }
        let whole = ("2027-01-04", "2027-03-31")
        _ = try refresh(answer([a, p("R1", "T1"), q("R1", "T1")], subjects: [0, 1], window: whole, grade: 200, due: "2027-01-20"), "2027-01-04")
        _ = try refresh(answer([a, p("R2", "T1"), q("R1", "T2")], subjects: [0, 1], window: whole, grade: 300, due: "2027-01-21"), "2027-01-05")
        let grade: Grade.ID = SchoolSyncPlanner.id("grade", "g1", source: "calendar", scope: "feed-1")
        let task: TaskItem.ID = SchoolSyncPlanner.id("task", "t1", source: "calendar", scope: "feed-1")
        try Self.edit(&db.lessons, T.lesson(db, stored!, "p")?.id, clock: &clock) { $0.notes = "bring laptop" }
        try Self.edit(&db.lessons, T.lesson(db, stored!, "q")?.id, clock: &clock) { $0.room = "Lab 2" }
        try Self.edit(&db.grades, grade, clock: &clock) { $0.weightHundredths = 50 }
        try Self.edit(&db.tasks, task, clock: &clock) { $0.notes = "mine" }
        // Two weeks: the window holds neither lesson, the school lists neither the quiz nor the homework (touched: they stay).
        _ = try refresh(answer([a], subjects: [0], window: ("2027-01-11", "2027-01-24"), grade: nil, due: nil), "2027-01-11")
        #expect(stored?.departed?.lessons.map(\.externalID).sorted() == ["p", "q"])
        #expect(stored?.departed?.grades.map(\.valueHundredths) == [300] && stored?.departed?.tasks.map(\.due) == [Fixture.date("2027-01-21")])
        let plan = try refresh(answer([p("R3", "T9"), q("R1", "T8")], subjects: [1, 0], window: ("2027-02-22", "2027-03-07"), grade: 400,
                                      due: "2027-01-22"), "2027-02-22")
        #expect(plan.counts[.lessons] == SchoolSyncCount(changed: 2) && plan.counts[.grades] == SchoolSyncCount(changed: 1)
                && plan.counts[.tasks] == SchoolSyncCount(changed: 1))
        let lessonP = try #require(T.lesson(db, stored!, "p")), lessonQ = try #require(T.lesson(db, stored!, "q"))
        #expect(lessonP.room == "R3" && lessonP.teacher == "T9" && lessonP.notes == "bring laptop")
        #expect(lessonQ.room == "Lab 2" && lessonQ.teacher == "T8")
        #expect(db.grades.first { $0.id == grade }.map { ($0.valueHundredths, $0.weightHundredths) } ?? (0, 0) == (400, 50))
        #expect(db.tasks.first { $0.id == task }?.due == .date(Fixture.date("2027-01-22")) && db.tasks.first { $0.id == task }?.notes == "mine")
        // Back in the answer: no longer remembered.
        #expect(stored?.departed?.lessons.map(\.externalID) == ["a"])   // p and q are back; a left now
    }

    /// A weekly lesson of March the student ended on 15 March: it leaves the window and comes back with the school's dates
    /// unchanged, so the student's end stays (with a record the dates do not follow blindly).
    @Test func aLessonTheStudentShortenedKeepsItsEndWhenItReturns() throws {
        let march = LocalDateRange(start: Fixture.date("2027-03-01"), end: Fixture.date("2027-03-29"))
        let p = SchoolLesson(externalID: "p", subjectID: "s1", weekday: .monday, start: Fixture.time("10:00"), end: Fixture.time("11:00"),
                             validity: march)
        let a = Self.dated("a", 0, "2027-01-11")
        let id = SchoolSyncPlanner.timetableID(source: "calendar", scope: "feed-1")
        var clock = TestClock()
        let first = Self.windowed([a, p], Array(T.subjects.prefix(2)), "2027-01-04", "2027-04-30")
        var db = try T.apply(SchoolSyncPlanner.plan(previous: nil, current: first, database: T.empty, timetableID: id,
                                                    today: Fixture.date("2027-01-04")), to: T.empty, clock: &clock)
        let shortened = LessonValidity.range(LocalDateRange(start: Fixture.date("2027-03-01"), end: Fixture.date("2027-03-15")))
        try Self.edit(&db.lessons, T.lesson(db, first, "p")?.id, clock: &clock) { $0.validity = shortened }
        let second = Self.windowed([a], [T.subjects[0]], "2027-01-11", "2027-01-24")
        db = try T.apply(SchoolSyncPlanner.plan(previous: first, current: second, database: db, timetableID: id,
                                                today: Fixture.date("2027-01-11")), to: db, clock: &clock)
        let stored = second.keepingUnread(from: first)
        let third = Self.windowed([p], [T.subjects[1]], "2027-02-22", "2027-04-04")
        db = try T.apply(SchoolSyncPlanner.plan(previous: stored, current: third, database: db, timetableID: id,
                                                today: Fixture.date("2027-02-22")), to: db, clock: &clock)
        #expect(T.lesson(db, third, "p")?.validity == shortened)
    }

    /// Moved away from a past day twice: one generation per move (`x5`, `x5|again`, `x5|again|again`), each past day keeps its
    /// own, and the same answer again changes nothing.
    @Test func aChangeMovedTwiceMakesOneGenerationPerMove() throws {
        var clock = TestClock()
        let weeks = LocalDateRange(start: Fixture.date("2027-01-11"), end: Fixture.date("2027-02-07"))
        func answer(_ date: String) -> SchoolSnapshot {
            T.snapshot(T.base, subjects: Array(T.subjects.prefix(4)), changes: SchoolPart(items: [Self.cancel("x5", date, "c3")], range: weeks))
        }
        var db = try Self.apply(nil, answer("2027-01-12"), T.empty, today: "2027-01-04", clock: &clock)
        db = try Self.apply(answer("2027-01-12"), answer("2027-01-19"), db, today: "2027-01-13", clock: &clock)
        db = try Self.apply(answer("2027-01-19"), answer("2027-01-26"), db, today: "2027-01-20", clock: &clock)
        let dates = ["x5", "x5|again", "x5|again|again"].map { key in db.overrides.first { $0.id == Self.overrideID(key) }?.date }
        #expect(dates == ["2027-01-12", "2027-01-19", "2027-01-26"].map(Fixture.date) && db.overrides.count == 3)
        #expect(db.overrides.allSatisfy { !$0.isDeleted })
        #expect(try SchoolSyncPlanner.plan(previous: answer("2027-01-26"), current: answer("2027-01-26"), database: db,
                                           timetableID: T.timetableID(answer("2027-01-26")), today: Fixture.date("2027-01-21")).isEmpty)
    }

    /// The user's own change on Monday's lesson came first, so the school's cancellation of that day was never stored (blocked).
    /// The user removes the own change on Sunday; the next refresh is on Wednesday: the school's cancellation is added late.
    @Test func aLateChangeBlockedOnceIsAddedOnceTheOwnChangeIsGone() throws {
        var clock = TestClock()
        let none = Self.withChanges([]), answer = Self.withChanges([Self.cancel("x1", "2027-01-11", "c1")])
        let id = T.timetableID(none)
        let c1: Lesson.ID = SchoolSyncPlanner.id("lesson", "c1", source: "test", scope: "school-a|class:1")
        var db = try Self.apply(nil, none, T.empty, today: "2027-01-04", clock: &clock)
        let mine = ScheduleOverride(id: ScheduleOverride.ID(UUID()), meta: .created(at: .zero), timetableID: id, date: Fixture.date("2027-01-11"),
                                    change: .cancelLesson(c1))
        db.overrides.append(try MutationStamper.stamp(old: nil, new: mine, clock: &clock, now: Fixture.now))
        db = try Self.apply(none, answer, db, today: "2027-01-08", clock: &clock)
        #expect(db.overrides.first { $0.id == Self.overrideID("x1") } == nil)
        try Self.edit(&db.overrides, mine.id, clock: &clock) { $0.meta.isDeleted = true }
        db = try Self.apply(answer, answer, db, today: "2027-01-13", clock: &clock)
        #expect(db.overrides.first { $0.id == Self.overrideID("x1") }?.isDeleted == false)
    }

    /// Lesson c1 ran 4–25 January and comes back from 15 February (a new generation, `c1|again`). A late cancellation of
    /// 18 January belongs to the January lesson (the one that ran that day); one of 22 February to the new one.
    @Test func aLateChangeGoesToTheLessonGenerationOfItsDay() throws {
        var clock = TestClock()
        func lesson(_ from: String, _ to: String) -> SchoolLesson {
            var made = T.lesson("c1", 0, .monday, period: 0)
            made.validity = LocalDateRange(start: Fixture.date(from), end: Fixture.date(to))
            return made
        }
        let all = LocalDateRange(start: Fixture.date("2027-01-04"), end: Fixture.date("2027-03-31"))
        let first = T.snapshot([lesson("2027-01-04", "2027-01-25")], subjects: [T.subjects[0]], changes: SchoolPart(items: [], range: all))
        let id = T.timetableID(first)
        var db = try Self.apply(nil, first, T.empty, today: "2027-01-04", clock: &clock)
        let second = T.snapshot([lesson("2027-02-15", "2027-03-29")], subjects: [T.subjects[0]],
                                changes: SchoolPart(items: [Self.cancel("x7", "2027-01-18", "c1"), Self.cancel("x8", "2027-02-22", "c1")], range: all))
        db = try T.apply(SchoolSyncPlanner.plan(previous: first, current: second, database: db, timetableID: id, confirmed: true,
                                                today: Fixture.date("2027-02-10")), to: db, clock: &clock)
        let january: Lesson.ID = SchoolSyncPlanner.id("lesson", "c1", source: "test", scope: "school-a|class:1")
        let again: Lesson.ID = SchoolSyncPlanner.id("lesson", "c1|again", source: "test", scope: "school-a|class:1")
        #expect(db.lessons.contains { $0.id == again })
        #expect(db.overrides.first { $0.id == Self.overrideID("x7") }?.change == .cancelLesson(january))
        #expect(db.overrides.first { $0.id == Self.overrideID("x8") }?.change == .cancelLesson(again))
    }

    /// The bounds of the remembered records, and that they are only a baseline: a remembered item the answer does not have is
    /// neither applied nor counted nor brought back, and it makes no answer "much smaller".
    @Test func rememberedRecordsAreBoundedAndNeverApplied() throws {
        func lesson(_ n: Int, end: String? = nil) -> SchoolLesson {
            SchoolLesson(externalID: "L\(n)", subjectID: "s0", weekday: .monday, start: Fixture.time("08:00"), end: Fixture.time("09:00"),
                         validity: end.map { LocalDateRange(start: Fixture.date($0), end: Fixture.date($0)) })
        }
        func answer(_ lessons: [SchoolLesson]) -> SchoolSnapshot {
            SchoolSnapshot(source: "calendar", scope: "feed-1", name: "Feed", subjects: [T.subjects[0]],
                           timetable: SchoolTimetable(periods: [], days: Weekday.workweek, lessons: lessons))
        }
        // At most 2000 per part; the earliest departures go first.
        let many = answer((0..<2005).map { lesson($0) }).keepingUnread(from: nil)
        let left = answer([lesson(9000)]).keepingUnread(from: many)
        #expect(left.departed?.lessons.count == SchoolDeparted.maxPerPart && left.departed?.lessons.first?.externalID == "L5")
        // One back in the answer is no longer remembered.
        #expect(answer([lesson(9000), lesson(10)]).keepingUnread(from: left).departed?.lessons.contains { $0.externalID == "L10" } == false)
        // A record whose own date lies more than 400 days before the lower median of the dates the part knows goes.
        let dated = answer([lesson(1, end: "2024-06-01"), lesson(2, end: "2026-12-01"), lesson(3, end: "2027-01-11")]).keepingUnread(from: nil)
        #expect(answer([lesson(3, end: "2027-01-11")]).keepingUnread(from: dated).departed?.lessons.map(\.externalID) == ["L2"])
        // Nothing left: no records, the snapshot stays as before.
        #expect(answer([lesson(3, end: "2027-01-11")]).keepingUnread(from: answer([lesson(3, end: "2027-01-11")])).departed == nil)
        // Only a baseline: L1 and L2 are remembered, L2's lesson was deleted by the user; the same answer changes nothing.
        let id = SchoolSyncPlanner.timetableID(source: "calendar", scope: "feed-1")
        var clock = TestClock()
        let full = answer([lesson(1, end: "2027-03-01"), lesson(2, end: "2027-03-08"), lesson(3, end: "2027-03-15")])
        var db = try T.apply(SchoolSyncPlanner.plan(previous: nil, current: full, database: T.empty, timetableID: id,
                                                    today: Fixture.date("2027-01-04")), to: T.empty, clock: &clock)
        try Self.edit(&db.lessons, T.lesson(db, full, "L2")?.id, clock: &clock) { $0.meta.isDeleted = true }
        var stored = answer([lesson(3, end: "2027-03-15")])
        stored.departed = SchoolDeparted()
        stored.departed?.lessons = [lesson(1, end: "2027-03-01"), lesson(2, end: "2027-03-08")]
        #expect(try SchoolSyncPlanner.plan(previous: stored, current: answer([lesson(3, end: "2027-03-15")]), database: db, timetableID: id,
                                           today: Fixture.date("2027-01-11")).isEmpty)
    }

    /// Into the student's own timetable (MAIS, AIS): a subject the sync made for an unmatched school subject, missing from the
    /// last answer's subjects, returns renamed at the school. With the remembered version, and without any record while nobody
    /// wrote its name, it takes the school's new name; a name the student gave it stays. The student's own subjects are never
    /// written (the matching rules).
    @Test func aSubjectTheSyncMadeInTheOwnTimetableFollowsTheRulesOfReturningItems() throws {
        typealias O = OwnTimetableSyncTests
        let (db, _) = try O.sync(nil, O.first, into: O.database)
        let made: Subject.ID = SchoolSyncPlanner.id("subject", "code:KX/NEW", source: "mais", scope: O.scope)
        #expect(db.subjects.first { $0.id == made }?.name == "Nový predmet")
        let renamed = O.snapshot(O.first.grades!.items, exams: O.first.exams!.items, names: ["KX/NEW": "Nový predmet 2"])
        var missing = O.first
        missing.subjects.removeAll { $0.externalID == "code:KX/NEW" }
        var remembered = missing
        remembered.departed = SchoolDeparted()
        remembered.departed?.subjects = O.first.subjects.filter { $0.externalID == "code:KX/NEW" }
        for previous in [remembered, missing] {
            let (after, plan) = try O.sync(previous, renamed, into: db)
            #expect(after.subjects.first { $0.id == made }?.name == "Nový predmet 2" && plan.counts[.subjects]?.kept == 0)
            #expect(after.subjects.first { $0.id == O.algebra.id }?.name == "Algebra 1")
        }
        var edited = db, clock = TestClock()
        try Self.edit(&edited.subjects, made, clock: &clock) { $0.name = "Môj nový" }
        let (after, plan) = try O.sync(missing, renamed, into: edited)
        #expect(after.subjects.first { $0.id == made }?.name == "Môj nový" && plan.counts[.subjects]?.kept == 1)
    }

    /// One hostile date cannot steer the age limit: an item dated 2100 does not make the other records go, an item dated 1970
    /// does not keep itself (the reference is the lower median of the part's dates, not the newest).
    @Test func theAgeLimitIgnoresOneFarFutureOrFarPastDate() throws {
        func grade(_ id: String, _ date: String) -> SchoolGrade {
            SchoolGrade(externalID: id, subjectID: "s0", title: "B", valueHundredths: 200, date: Fixture.date(date))
        }
        func answer(_ grades: [SchoolGrade]) -> SchoolSnapshot {
            SchoolSnapshot(source: "test", scope: "s", name: "N", subjects: [T.subjects[0]], grades: SchoolPart(items: grades))
        }
        let before = answer([grade("old", "1970-01-01"), grade("autumn", "2026-10-05"), grade("now", "2027-01-11")])
        let after = answer([grade("now", "2027-01-11"), grade("hostile", "2100-01-01")]).keepingUnread(from: before)
        #expect(after.departed?.grades.map(\.externalID) == ["autumn"])
        // Saved again with the same answer: the record stays (it does not go at every save).
        #expect(answer([grade("now", "2027-01-11"), grade("hostile", "2100-01-01")]).keepingUnread(from: after).departed?.grades.map(\.externalID)
                == ["autumn"])
    }

    /// A part that was not read (`nil`) keeps all its items, and none of them counts as left.
    @Test func aPartNotReadMovesNothingIntoTheRecords() throws {
        var first = T.snapshot(T.base, subjects: Array(T.subjects.prefix(4)))
        first.grades = SchoolPart(items: [SchoolGrade(externalID: "g1", subjectID: "s0", title: "B", valueHundredths: 200, date: Fixture.date("2027-01-05"))])
        first.tasks = SchoolPart(items: [SchoolTask(externalID: "t1", subjectID: "s1", title: "Read", kind: .homework, due: Fixture.date("2027-01-20"))])
        var second = T.snapshot(T.base, subjects: Array(T.subjects.prefix(4)))
        second.timetable = nil   // the timetable was not read either
        let stored = second.keepingUnread(from: first)
        #expect(stored.grades == first.grades && stored.tasks == first.tasks && stored.timetable == first.timetable)
        #expect(stored.departed == nil)
    }

    /// On Monday 4 January a feed's window starts a week later (11–24 January): the planner cuts a lesson of 4 January – 29 March
    /// that left it to end on 10 January. When the lesson comes back with the school's dates unchanged, that cut was the
    /// sync's, not the student's: the lesson runs to 29 March again.
    @Test func aLessonTheSyncCutAtAWindowStartGetsItsDatesBack() throws {
        let term = LocalDateRange(start: Fixture.date("2027-01-04"), end: Fixture.date("2027-03-29"))
        let p = SchoolLesson(externalID: "p", subjectID: "s1", weekday: .monday, start: Fixture.time("10:00"), end: Fixture.time("11:00"),
                             validity: term)
        let a = Self.dated("a", 0, "2027-01-12")
        let id = SchoolSyncPlanner.timetableID(source: "calendar", scope: "feed-1")
        var clock = TestClock()
        let today = Fixture.date("2027-01-04")
        let first = Self.windowed([a, p], Array(T.subjects.prefix(2)), "2027-01-04", "2027-03-31")
        var db = try T.apply(SchoolSyncPlanner.plan(previous: nil, current: first, database: T.empty, timetableID: id, today: today),
                             to: T.empty, clock: &clock)
        var stored = first.keepingUnread(from: nil)
        let second = Self.windowed([a], Array(T.subjects.prefix(2)), "2027-01-11", "2027-01-24")
        db = try T.apply(SchoolSyncPlanner.plan(previous: stored, current: second, database: db, timetableID: id, confirmed: true, today: today),
                         to: db, clock: &clock)
        #expect(T.lesson(db, first, "p")?.validity == .range(LocalDateRange(start: term.start, end: Fixture.date("2027-01-10"))))
        stored = second.keepingUnread(from: stored)
        db = try T.apply(SchoolSyncPlanner.plan(previous: stored, current: first, database: db, timetableID: id, today: today),
                         to: db, clock: &clock)
        #expect(T.lesson(db, first, "p")?.validity == .range(term))
    }

    static let fortnight = LocalDateRange(start: Fixture.date("2027-01-11"), end: Fixture.date("2027-01-24"))

    static func cancelling(_ items: [SchoolChange]) -> SchoolSnapshot {
        T.snapshot(T.base, subjects: Array(T.subjects.prefix(4)), changes: SchoolPart(items: items, range: fortnight))
    }

    /// Cancellation x1 of Monday 11 January, seen on the 4th; on Wednesday 13th the school has it on Monday 18th (11th keeps its
    /// own, 18th gets `x1|again`); on Thursday 14th it is back on the 11th. The past day is never touched, and the 18th's goes
    /// because the school no longer lists it there.
    @Test func aChangeMovedOffAPastDayAndBackKeepsThePastDayAndRemovesTheComingOne() throws {
        var clock = TestClock()
        let on11 = Self.cancelling([Self.cancel("x1", "2027-01-11", "c1")]), on18 = Self.cancelling([Self.cancel("x1", "2027-01-18", "c1")])
        var db = try Self.apply(nil, on11, T.empty, today: "2027-01-04", clock: &clock)
        db = try Self.apply(on11, on18, db, today: "2027-01-13", clock: &clock)
        let plan = try SchoolSyncPlanner.plan(previous: on18, current: on11, database: db, timetableID: T.timetableID(on11),
                                              today: Fixture.date("2027-01-14"))
        #expect(plan.deletedOverrides == [Self.overrideID("x1|again")] && plan.overrides.isEmpty)
        db = try T.apply(plan, to: db, clock: &clock)
        #expect(db.overrides.first { $0.id == Self.overrideID("x1") }.map { ($0.date, $0.isDeleted) } ?? (Fixture.date("2000-01-01"), true)
                == (Fixture.date("2027-01-11"), false))
        #expect(db.overrides.first { $0.id == Self.overrideID("x1|again") }?.isDeleted == true)
    }

    /// This phone's last answer never had x1; another device stored it on Monday 18th. The school now lists it on Monday 11th
    /// (past), where the student has an own change: the 18th's goes (the school no longer lists it there), the student's own
    /// change stays, and the school's late change is not added while the own one sits there.
    @Test func aChangeMovedOntoAnOwnChangeOfAPastDayRemovesTheComingOneWithoutALastAnswer() throws {
        var clock = TestClock()
        let none = Self.cancelling([]), on18 = Self.cancelling([Self.cancel("x1", "2027-01-18", "c1")])
        let on11 = Self.cancelling([Self.cancel("x1", "2027-01-11", "c1")])
        let id = T.timetableID(none)
        var db = try Self.apply(nil, none, T.empty, today: "2027-01-04", clock: &clock)
        db = try Self.apply(none, on18, db, today: "2027-01-08", clock: &clock)   // device A
        let c1: Lesson.ID = SchoolSyncPlanner.id("lesson", "c1", source: "test", scope: "school-a|class:1")
        let mine = ScheduleOverride(id: ScheduleOverride.ID(UUID()), meta: .created(at: .zero), timetableID: id, date: Fixture.date("2027-01-11"),
                                    change: .modifyLesson(c1, LessonPatch(room: "Gym")))
        db.overrides.append(try MutationStamper.stamp(old: nil, new: mine, clock: &clock, now: Fixture.now))
        let plan = try SchoolSyncPlanner.plan(previous: none, current: on11, database: db, timetableID: id, today: Fixture.date("2027-01-14"))
        #expect(plan.deletedOverrides == [Self.overrideID("x1")] && plan.overrides.isEmpty)
        db = try T.apply(plan, to: db, clock: &clock)
        #expect(db.overrides.first { $0.id == mine.id }?.isDeleted == false)
        #expect(db.overrides.filter { !$0.isDeleted }.map(\.id) == [mine.id])
    }

    /// The school reuses x1 for another lesson: on a past day the stored change stays as it was (frozen); on a coming day the
    /// same change follows the school onto the other lesson.
    @Test func anExternalIDReusedForAnotherLessonRewritesOnlyAComingDay() throws {
        var clock = TestClock()
        let c1: Lesson.ID = SchoolSyncPlanner.id("lesson", "c1", source: "test", scope: "school-a|class:1")
        let c3: Lesson.ID = SchoolSyncPlanner.id("lesson", "c3", source: "test", scope: "school-a|class:1")
        let past = Self.cancelling([Self.cancel("x1", "2027-01-11", "c1"), Self.cancel("x2", "2027-01-18", "c1")])
        var db = try Self.apply(nil, past, T.empty, today: "2027-01-04", clock: &clock)
        let reused = Self.cancelling([Self.cancel("x1", "2027-01-11", "c3"), Self.cancel("x2", "2027-01-18", "c3")])
        db = try Self.apply(past, reused, db, today: "2027-01-13", clock: &clock)
        #expect(db.overrides.first { $0.id == Self.overrideID("x1") }?.change == .cancelLesson(c1))
        #expect(db.overrides.first { $0.id == Self.overrideID("x2") }?.change == .cancelLesson(c3))
    }

    static let threeWeeks = LocalDateRange(start: Fixture.date("2027-01-11"), end: Fixture.date("2027-01-31"))

    static func cancelling(_ items: [SchoolChange], in range: LocalDateRange) -> SchoolSnapshot {
        T.snapshot(T.base, subjects: Array(T.subjects.prefix(4)), changes: SchoolPart(items: items, range: range))
    }

    /// Tuesday 12 January's cancellation (past on the 13th) moves to Tuesday 19th, back to the 12th, and to the 19th again: the
    /// 19th gets it each time (the sync removed `x1|again` when it moved back; that is no deletion by the user).
    @Test func aChangeMovedBackAndForthAThirdTimeArrives() throws {
        var clock = TestClock()
        let on12 = Self.cancelling([Self.cancel("x1", "2027-01-12", "c3")], in: Self.threeWeeks)
        let on19 = Self.cancelling([Self.cancel("x1", "2027-01-19", "c3")], in: Self.threeWeeks)
        var db = try Self.apply(nil, on12, T.empty, today: "2027-01-04", clock: &clock)
        db = try Self.apply(on12, on19, db, today: "2027-01-13", clock: &clock)
        db = try Self.apply(on19, on12, db, today: "2027-01-13", clock: &clock)
        #expect(db.overrides.first { $0.id == Self.overrideID("x1|again") }?.isDeleted == true)
        db = try Self.apply(on12, on19, db, today: "2027-01-13", clock: &clock)
        #expect(db.overrides.first { $0.id == Self.overrideID("x1|again") }.map { ($0.date, $0.isDeleted) } ?? (Fixture.date("2000-01-01"), true)
                == (Fixture.date("2027-01-19"), false))
        #expect(db.overrides.first { $0.id == Self.overrideID("x1") }.map { ($0.date, $0.isDeleted) } ?? (Fixture.date("2000-01-01"), true)
                == (Fixture.date("2027-01-12"), false))
    }

    /// The user deletes the 19th's cancellation by hand while the school keeps listing it: it stays deleted.
    @Test func aMovedChangeTheUserDeletedStaysDeletedWhileTheSchoolListsIt() throws {
        var clock = TestClock()
        let on12 = Self.cancelling([Self.cancel("x1", "2027-01-12", "c3")], in: Self.threeWeeks)
        let on19 = Self.cancelling([Self.cancel("x1", "2027-01-19", "c3")], in: Self.threeWeeks)
        var db = try Self.apply(nil, on12, T.empty, today: "2027-01-04", clock: &clock)
        db = try Self.apply(on12, on19, db, today: "2027-01-13", clock: &clock)
        try Self.edit(&db.overrides, Self.overrideID("x1|again"), clock: &clock) { $0.meta.isDeleted = true }
        db = try Self.apply(on19, on19, db, today: "2027-01-14", clock: &clock)
        #expect(db.overrides.first { $0.id == Self.overrideID("x1|again") }?.isDeleted == true)
    }

    /// The school removes the 19th's cancellation and lists it again later: it comes back (the sync removed it, not the user).
    @Test func aMovedChangeTheSchoolRemovedComesBackWhenListedAgain() throws {
        var clock = TestClock()
        let on12 = Self.cancelling([Self.cancel("x1", "2027-01-12", "c3")], in: Self.threeWeeks)
        let on19 = Self.cancelling([Self.cancel("x1", "2027-01-19", "c3")], in: Self.threeWeeks)
        let none = Self.cancelling([], in: Self.threeWeeks)
        var db = try Self.apply(nil, on12, T.empty, today: "2027-01-04", clock: &clock)
        db = try Self.apply(on12, on19, db, today: "2027-01-13", clock: &clock)
        db = try T.apply(SchoolSyncPlanner.plan(previous: on19, current: none, database: db, timetableID: T.timetableID(none), confirmed: true,
                                                today: Fixture.date("2027-01-13")), to: db, clock: &clock)
        #expect(db.overrides.first { $0.id == Self.overrideID("x1|again") }?.isDeleted == true)
        db = try Self.apply(none, on19, db, today: "2027-01-14", clock: &clock)
        #expect(db.overrides.first { $0.id == Self.overrideID("x1|again") }?.isDeleted == false)
    }
}

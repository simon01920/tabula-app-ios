import Foundation
import Testing
@testable import TimetableCore

/// The review of the sync base (2026-12-31): suspicious parts, removed lessons that already took place, moved lessons, items the
/// user touched, days not read, subjects still used, own changes, and two devices merged through `SyncMerge`.
@Suite("School sync review")
struct SchoolSyncReviewTests {
    typealias T = SchoolSyncPlannerTests
    static let tt = SchoolSyncPlanner.timetableID(source: "test", scope: "school-a|class:1")

    static func plan(_ previous: SchoolSnapshot?, _ current: SchoolSnapshot, _ db: TabulaDatabase, today: LocalDate? = nil) throws -> SchoolSyncPlan {
        try SchoolSyncPlanner.plan(previous: previous, current: current, database: db, timetableID: tt, today: today)
    }

    static func withParts(_ snapshot: SchoolSnapshot, grades: Int, tasks: Int, exams: Int) -> SchoolSnapshot {
        var copy = snapshot
        copy.grades = SchoolPart(items: (0..<grades).map { SchoolGrade(externalID: "g\($0)", subjectID: "s0", title: "G\($0)", valueHundredths: 100,
                                                                        date: T.monday) })
        copy.tasks = SchoolPart(items: (0..<tasks).map { SchoolTask(externalID: "t\($0)", subjectID: "s1", title: "T\($0)", kind: .homework,
                                                                     due: T.monday) }, range: LocalDateRange(start: T.monday, end: T.monday.adding(days: 30)))
        copy.exams = SchoolPart(items: (0..<exams).map { SchoolExam(externalID: "e\($0)", subjectID: "s2", title: "E\($0)", kind: .test,
                                                                     date: T.monday) }, range: copy.tasks?.range)
        return copy
    }

    // B1, B3: much smaller or renumbered parts need confirmation.
    @Test func everyPartIsCheckedForSuspiciousAnswers() throws {
        var clock = TestClock()
        let first = Self.withParts(T.snapshot(T.base), grades: 4, tasks: 6, exams: 6)
        let db = try T.sync(nil, first, into: T.empty, clock: &clock)
        // Every lesson renumbered: as many lessons, but all of them "new".
        let renumbered = T.snapshot(T.base.map { var lesson = $0; lesson.externalID += "x"; return lesson })
        #expect(throws: SchoolSyncError.suspiciousAnswer) { try Self.plan(first, Self.withParts(renumbered, grades: 4, tasks: 6, exams: 6), db) }
        for (grades, tasks, exams) in [(0, 6, 6), (4, 2, 6), (4, 6, 0)] {
            #expect(throws: SchoolSyncError.suspiciousAnswer, "\(grades) \(tasks) \(exams)") {
                try Self.plan(first, Self.withParts(T.snapshot(T.base), grades: grades, tasks: tasks, exams: exams), db)
            }
        }
        #expect((try? Self.plan(first, Self.withParts(T.snapshot(T.base), grades: 2, tasks: 4, exams: 6), db)) != nil)
        // Small lists change a lot by themselves: fewer than 5 tasks or exams, fewer than 3 grades, are never asked about.
        let small = Self.withParts(T.snapshot(T.base), grades: 2, tasks: 4, exams: 4)
        let smallDB = try T.sync(nil, small, into: T.empty, clock: &clock)
        #expect((try? Self.plan(small, Self.withParts(T.snapshot(T.base), grades: 0, tasks: 0, exams: 0), smallDB)) != nil)
        // Items outside the range read now do not count as gone.
        var later = Self.withParts(T.snapshot(T.base), grades: 4, tasks: 0, exams: 6)
        later.tasks?.range = LocalDateRange(start: T.monday.adding(days: 60), end: T.monday.adding(days: 90))
        #expect((try? Self.plan(first, later, db)) != nil)
        // A first connect without lessons says so in its own words.
        #expect(throws: SchoolSyncError.noLessons) { try Self.plan(nil, T.snapshot([]), T.empty) }
    }

    // B1: a removed lesson that already took place ends yesterday; one that merely moved takes the user's notes along.
    @Test func removedLessonsEndYesterdayAndMovedOnesKeepNotes() throws {
        var clock = TestClock()
        var lessons = T.base.map { var lesson = $0; lesson.groups = ""; return lesson }
        let first = T.snapshot(lessons)
        var db = try T.sync(nil, first, into: T.empty, clock: &clock)
        let index = try #require(db.lessons.firstIndex { $0.id == T.lesson(db, first, "c1")!.id })
        db.lessons[index].notes = "bring compass"
        db.lessons[index].bringList = ["compass"]
        // c1 (subject 0, Monday 1st period) moves to Friday; c4 is dropped.
        lessons[0] = T.lesson("c1-new", 0, .friday, period: 3)
        lessons[0].groups = ""
        lessons.removeLast()
        let second = T.snapshot(lessons)
        let today = T.monday.adding(days: 2)
        let plan = try Self.plan(first, second, db, today: today)
        #expect(plan.deletedLessons.isEmpty)
        db = try T.apply(plan, to: db, clock: &clock)
        let ended = try #require(T.lesson(db, first, "c1"))
        #expect(!ended.isDeleted && ended.validity == .range(LocalDateRange(start: .earliest, end: today.adding(days: -1))))
        #expect(ended.notes == "bring compass") // the past keeps its notes
        let moved = try #require(T.lesson(db, second, "c1-new"))
        #expect(moved.notes == "bring compass" && moved.bringList == ["compass"])
        // c4 (no namesake) ends too, and nothing is carried to an unrelated lesson.
        #expect(T.lesson(db, first, "c4")?.validity == .range(LocalDateRange(start: .earliest, end: today.adding(days: -1))))
        let resolver = try #require(ScheduleResolver(database: db, timetableID: Self.tt, context: T.context))
        #expect(resolver.day(T.monday).entries.map(\.subject.name).contains("Subject 0")) // past Monday as it was
        #expect(!resolver.day(T.monday.adding(days: 7)).entries.map(\.subject.name).contains("Subject 0"))
        #expect(resolver.day(T.monday.adding(days: 4)).entries.map(\.subject.name).contains("Subject 0"))
        // The same answer again changes nothing.
        #expect(try SchoolSyncPlanner.plan(previous: second, current: second, database: db, timetableID: Self.tt, today: today).isEmpty)
    }

    // B4: a homework, test or grade the user touched stays when the school removes it.
    @Test func touchedItemsStayWhenTheSchoolRemovesThem() throws {
        var clock = TestClock()
        let first = Self.withParts(T.snapshot(T.base), grades: 4, tasks: 4, exams: 4)
        var db = try T.sync(nil, first, into: T.empty, clock: &clock)
        func task(_ title: String) -> Int { db.tasks.firstIndex { $0.title == title }! }
        db.tasks[task("T0")].notes = "my notes"
        db.tasks[task("T1")].subtasks = [Subtask(id: Subtask.ID(UUID()), meta: Fixture.meta(), title: "step", completedAt: nil, sortIndex: 0)]
        db.tasks[task("T2")].reminderOverride = ReminderOverride(isEnabled: false)
        let exam = try #require(db.exams.firstIndex { $0.title == "E0" })
        db.exams[exam].topics = ["algebra"]
        let grade = try #require(db.grades.firstIndex { $0.title == "G0" })
        db.grades[grade].weightHundredths = 300
        let second = Self.withParts(T.snapshot(T.base), grades: 2, tasks: 2, exams: 2)
        let plan = try SchoolSyncPlanner.plan(previous: first, current: second, database: db, timetableID: Self.tt, confirmed: true)
        let deletedTasks = Set(plan.deletedTasks.compactMap { id in db.tasks.first { $0.id == id }?.title })
        #expect(deletedTasks == ["T3"]) // T2 has a reminder choice, T0 and T1 are still in the answer anyway
        #expect(plan.deletedExams.compactMap { id in db.exams.first { $0.id == id }?.title }.sorted() == ["E2", "E3"])
        let third = Self.withParts(T.snapshot(T.base), grades: 0, tasks: 0, exams: 0)
        let all = try SchoolSyncPlanner.plan(previous: first, current: third, database: db, timetableID: Self.tt, confirmed: true)
        #expect(Set(all.deletedTasks.compactMap { id in db.tasks.first { $0.id == id }?.title }) == ["T3"])
        #expect(Set(all.deletedExams.compactMap { id in db.exams.first { $0.id == id }?.title }) == ["E1", "E2", "E3"])
        #expect(Set(all.deletedGrades.compactMap { id in db.grades.first { $0.id == id }?.title }) == ["G1", "G2", "G3"])
    }

    // M2: a day the school did not publish keeps its earlier change.
    @Test func daysNotReadKeepTheirChanges() throws {
        var clock = TestClock()
        let range = LocalDateRange(start: T.monday, end: T.monday.adding(days: 13))
        let holiday = SchoolChange(externalID: "day", date: T.monday.adding(days: 1), kind: .cancelDay, note: "Holiday")
        let first = T.snapshot(T.base, changes: SchoolPart(items: [holiday], range: range))
        let db = try T.sync(nil, first, into: T.empty, clock: &clock)
        let second = T.snapshot(T.base, changes: SchoolPart(items: [], range: range, dates: [T.monday]))
        let kept = try Self.plan(first, second, db)
        #expect(kept.deletedOverrides.isEmpty, "\(kept.deletedOverrides) \(kept.overrides)")
        let third = T.snapshot(T.base, changes: SchoolPart(items: [], range: range, dates: [T.monday.adding(days: 1)]))
        #expect(try Self.plan(first, third, db).deletedOverrides.count == 1)
    }

    // M1: a subject still used after the plan (a lesson moved to it, an absence) is not deleted.
    @Test func subjectsInUseAfterThePlanStay() throws {
        var clock = TestClock()
        let first = T.snapshot(T.base)
        var db = try T.sync(nil, first, into: T.empty, clock: &clock)
        let s7 = try #require(T.subject(db, first, "s7"))
        let c1 = try #require(T.lesson(db, first, "c1"))
        db.absences.append(Absence(meta: Fixture.meta(), timetableID: Self.tt, lessonID: c1.id, date: T.monday, subjectID: s7.id))
        // s3 leaves; c4 (subject 3) moves to subject 2, so s3 is unused; s7 leaves but an absence counts under it.
        var lessons = T.base
        lessons[3].subjectID = "s2"
        let second = T.snapshot(lessons, subjects: T.subjects.filter { $0.externalID != "s3" && $0.externalID != "s7" })
        let plan = try Self.plan(first, second, db)
        #expect(plan.deletedSubjects == [T.subject(db, first, "s3")!.id])
    }

    // A change the user made wins while it exists; once the user removes it, the school's change comes in.
    @Test func aRemovedOwnChangeNoLongerBlocks() throws {
        var clock = TestClock()
        let range = LocalDateRange(start: T.monday, end: T.monday.adding(days: 13))
        let schoolCancel = SchoolChange(externalID: "x", date: T.monday, kind: .cancel, lessonID: "c1")
        var db = try T.sync(nil, T.snapshot(T.base, changes: SchoolPart(items: [], range: range)), into: T.empty, clock: &clock)
        let own = ScheduleOverride(id: ScheduleOverride.ID(UUID()), meta: { var meta = Fixture.meta(); meta.isDeleted = true; return meta }(), timetableID: Self.tt, date: T.monday,
                                   change: .modifyLesson(T.lesson(db, T.snapshot(T.base), "c1")!.id, LessonPatch(room: "Lab")))
        db.overrides.append(own)
        let plan = try Self.plan(T.snapshot(T.base, changes: SchoolPart(items: [], range: range)),
                                 T.snapshot(T.base, changes: SchoolPart(items: [schoolCancel], range: range)), db)
        #expect(plan.overrides.count == 1)
        db.overrides[db.overrides.count - 1].meta.isDeleted = false
        let blocked = try Self.plan(T.snapshot(T.base, changes: SchoolPart(items: [], range: range)),
                                    T.snapshot(T.base, changes: SchoolPart(items: [schoolCancel], range: range)), db)
        #expect(blocked.overrides.isEmpty)
    }

    // The school cancels a lesson, the user's own change on that lesson and day removes the school's, the user removes theirs:
    // the next refresh brings the school's back. One the user deleted before making their own stays deleted.
    @Test func aRemovedOwnChangeBringsTheSchoolsBack() throws {
        let range = LocalDateRange(start: T.monday, end: T.monday.adding(days: 13))
        let answer = T.snapshot(T.base, changes: SchoolPart(items: [SchoolChange(externalID: "x", date: T.monday, kind: .cancel, lessonID: "c1")],
                                                            range: range))
        let schoolID: ScheduleOverride.ID = SchoolSyncPlanner.id("change", "x", source: answer.source, scope: answer.scope)
        func school(_ db: TabulaDatabase) -> Bool? { db.overrides.first { $0.id == schoolID }.map { !$0.isDeleted } }
        func run(userDeletesTheSchoolsFirst: Bool) throws -> TabulaDatabase {
            var clock = TestClock()
            var db = try T.sync(nil, answer, into: T.empty, clock: &clock)
            #expect(school(db) == true)
            if userDeletesTheSchoolsFirst {
                let index = try #require(db.overrides.firstIndex { $0.id == schoolID })
                db.overrides[index] = try MutationStamper.delete(db.overrides[index], clock: &clock, now: Fixture.now)
            }
            let lesson = try #require(T.lesson(db, answer, "c1"))
            let own = try MutationStamper.stamp(old: nil, new: ScheduleOverride(id: ScheduleOverride.ID(UUID()), meta: .created(at: .zero),
                                                                              timetableID: Self.tt, date: T.monday,
                                                                              change: .modifyLesson(lesson.id, LessonPatch(room: "Lab"))),
                                                clock: &clock, now: Fixture.now)
            db.overrides.append(own)
            db = try T.sync(answer, answer, into: db, clock: &clock)
            #expect(school(db) == false)
            let index = try #require(db.overrides.firstIndex { $0.id == own.id })
            db.overrides[index] = try MutationStamper.delete(db.overrides[index], clock: &clock, now: Fixture.now)
            db = try T.sync(answer, answer, into: db, clock: &clock)
            #expect(try Self.plan(answer, answer, db).isEmpty)
            return db
        }
        var back = try run(userDeletesTheSchoolsFirst: false)
        #expect(school(back) == true)
        #expect(school(try run(userDeletesTheSchoolsFirst: true)) == false)
        // Deleted by the user after it came back: stays deleted.
        var clock = TestClock(node: 9)
        let index = try #require(back.overrides.firstIndex { $0.id == schoolID })
        back.overrides[index] = try MutationStamper.delete(back.overrides[index], clock: &clock, now: Fixture.now.addingTimeInterval(60))
        #expect(try Self.plan(answer, answer, back).isEmpty)
    }

    // ISO week parity: a cycle by the printed week number goes through the planner and repeats week A after W53 of 2026.
    @Test func isoWeekParityCycle() throws {
        var clock = TestClock()
        let cycle = SchoolWeekCycle(length: 2, labels: ["A", "B"], isoWeekParityOffset: 0)
        let current = T.snapshot([T.lesson("a", 0, .monday, period: 0, weeks: [1]), T.lesson("b", 1, .monday, period: 0, weeks: [2])], cycle: cycle)
        let db = try T.sync(nil, current, into: T.empty, clock: &clock)
        #expect(db.timetables[0].rotation == .weekCycle(WeekCycle(length: 2, anchor: .isoWeekParity(policy: .strict, offset: 0), labels: ["A", "B"])))
        let resolver = try #require(ScheduleResolver(database: db, timetableID: Self.tt, context: T.context))
        #expect(resolver.day(Fixture.date("2026-12-28")).entries.map(\.subject.name) == ["Subject 0"]) // W53, odd
        #expect(resolver.day(Fixture.date("2027-01-04")).entries.map(\.subject.name) == ["Subject 0"]) // W01, odd again
        #expect(resolver.day(Fixture.date("2027-01-11")).entries.map(\.subject.name) == ["Subject 1"])
        // Older snapshots without the field decode as a reference week.
        let old = #"{"length":2,"anchorDate":"2027-01-11","anchorWeek":1}"#
        let decoded = try JSONDecoder().decode(SchoolWeekCycle.self, from: Data(old.utf8))
        #expect(decoded.anchor == .referenceWeek(date: Fixture.date("2027-01-11"), cycleWeek: 1))
    }

    /// Two devices sync the same answers with every part, edit, and merge through `SyncMerge` after each step: they end equal,
    /// valid, and a re-plan on the merged data changes nothing. B refreshes less often (an older `previous`); the user on A makes
    /// and removes own changes and deletes lessons: a lesson the user deleted stays deleted while every answer since has it.
    @Test func propertyTwoDevicesMergedThroughSyncMerge() throws {
        var rng = TestRNG(seed: 0x7E57)
        var budget = FailureBudget()
        for round in 0..<24 {
            var clockA = TestClock(node: 1), clockB = TestClock(node: 2)
            var a = T.empty, b = T.empty
            var previousA: SchoolSnapshot?, previousB: SchoolSnapshot?
            var userDeleted = Set<String>()
            let range = LocalDateRange(start: T.monday, end: T.monday.adding(days: 13))
            for step in 0..<6 {
                let lessons = T.base.filter { _ in Int.random(in: 0...3, using: &rng) > 0 }
                    + [T.lesson("x\(Int.random(in: 0...2, using: &rng))", 4, .friday, period: Int.random(in: 0...5, using: &rng))]
                // A lesson the school removed may come back when it returns (new at the school).
                userDeleted = userDeleted.filter { external in lessons.contains { $0.externalID == external } }
                var current = Self.withParts(T.snapshot(lessons), grades: Int.random(in: 3...4, using: &rng), tasks: Int.random(in: 3...4, using: &rng),
                                             exams: 4)
                current.changes = SchoolPart(items: lessons.prefix(1).map {
                    SchoolChange(externalID: "c|\($0.externalID)", date: T.monday, kind: .cancel, lessonID: $0.externalID)
                }, range: range)
                // Device A syncs, the user ticks a task there; device B syncs after the merge (not every time).
                a = try T.sync(previousA, current, into: a, clock: &clockA, confirmed: true)
                if let index = a.tasks.indices.first(where: { !a.tasks[$0].isDeleted && a.tasks[$0].completedAt == nil }) {
                    a.tasks[index] = try MutationStamper.stamp(old: a.tasks[index], new: { var t = a.tasks[index]; t.completedAt = Fixture.now; return t }(),
                                                               clock: &clockA, now: Fixture.now)
                }
                // The user on A makes an own change on the lesson the school cancels, or removes theirs again.
                let schoolIDs = Set((current.changes?.items ?? []).map { SchoolSyncPlanner.id("change", $0.externalID, source: current.source,
                                                                                               scope: current.scope) as ScheduleOverride.ID })
                // (From the second step on: B's first sync attaches and removes nothing, so it cannot block yet.)
                if step > 0, Bool.random(using: &rng) {
                    if let index = a.overrides.indices.first(where: { !schoolIDs.contains(a.overrides[$0].id) && !a.overrides[$0].isDeleted }) {
                        a.overrides[index] = try MutationStamper.delete(a.overrides[index], clock: &clockA, now: Fixture.now)
                    } else if let first = lessons.first, let lesson = T.lesson(a, current, first.externalID) {
                        a.overrides.append(try MutationStamper.stamp(old: nil, new: ScheduleOverride(
                            id: ScheduleOverride.ID(DerivedUUID.make("own|\(round)|\(step)")), meta: .created(at: .zero), timetableID: Self.tt,
                            date: T.monday, change: .modifyLesson(lesson.id, LessonPatch(room: "Own"))), clock: &clockA, now: Fixture.now))
                    }
                }
                // The user on A deletes a lesson both devices' last answers have.
                if step > 0, Bool.random(using: &rng),
                   let victim = lessons.filter({ lesson in previousB?.timetable?.lessons.contains { $0.externalID == lesson.externalID } == true })
                       .randomElement(using: &rng),
                   let index = a.lessons.firstIndex(where: { $0.id == T.lesson(a, current, victim.externalID)?.id && !$0.isDeleted }) {
                    a.lessons[index] = try MutationStamper.delete(a.lessons[index], clock: &clockA, now: Fixture.now)
                    userDeleted.insert(victim.externalID)
                }
                b = try SyncMerge.merge(local: b, remote: a)
                clockB.receive(a.latestTimestamp)
                let bRefreshes = step == 0 || Int.random(in: 0...2, using: &rng) > 0
                if bRefreshes {
                    b = try T.sync(previousB, current, into: b, clock: &clockB, confirmed: true)
                    previousB = current
                }
                a = try SyncMerge.merge(local: a, remote: b)
                clockA.receive(b.latestTimestamp)
                b = try SyncMerge.merge(local: b, remote: a)
                previousA = current
                for external in userDeleted.sorted() where T.lesson(a, current, external)?.isDeleted != true {
                    budget.record("round \(round) step \(step): the user's deleted lesson \(external) is back")
                }
                // The school's change shows exactly while no own change is on its lesson and day (once B synced after the edit).
                if step > 0, bRefreshes, let first = lessons.first, let lesson = T.lesson(a, current, first.externalID), !lesson.isDeleted {
                    let own = a.overrides.contains {
                        !schoolIDs.contains($0.id) && !$0.isDeleted && $0.change == .modifyLesson(lesson.id, LessonPatch(room: "Own"))
                    }
                    let shown = a.overrides.contains { schoolIDs.contains($0.id) && !$0.isDeleted }
                    if shown == own { budget.record("round \(round) step \(step): own change \(own), school's change shown \(shown)") }
                }
                if a.canonicalized() != b.canonicalized() { budget.record("round \(round) step \(step): devices differ") }
                if !a.validate().filter({ $0.severity == .error }).isEmpty { budget.record("round \(round) step \(step): invalid") }
                if bRefreshes, !(try Self.plan(current, current, a)).isEmpty { budget.record("round \(round) step \(step): re-plan not empty") }
            }
        }
        #expect(budget.count == 0)
    }
}

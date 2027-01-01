import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC §2: derived IDs, three-way merge, suspicious answers, and the properties of §7.
@Suite("School sync planner")
struct SchoolSyncPlannerTests {
    static let context = CalendarContext(timeZone: Fixture.zone("Europe/Bratislava"), firstWeekday: .monday)
    static let empty = TabulaDatabase(settings: AppSettings(meta: Fixture.meta()))
    static let monday = Fixture.date("2027-01-11")

    static let periods = (0..<6).map { index in
        SchoolPeriod(externalID: String(index), label: String(index + 1), start: LocalTime(minuteOfDay: 480 + index * 55)!,
                     end: LocalTime(minuteOfDay: 525 + index * 55)!)
    }
    static let subjects = (0..<8).map { SchoolSubject(externalID: "s\($0)", name: "Subject \($0)", shortName: "S\($0)") }

    static func snapshot(_ lessons: [SchoolLesson], subjects: [SchoolSubject] = subjects, changes: SchoolPart<SchoolChange>? = nil,
                         scope: String = "school-a|class:1", cycle: SchoolWeekCycle? = nil, periods: [SchoolPeriod] = periods) -> SchoolSnapshot {
        SchoolSnapshot(source: "test", scope: scope, name: "1.A", subjects: subjects,
                       timetable: SchoolTimetable(periods: periods, days: Weekday.workweek, weekCycle: cycle, lessons: lessons),
                       changes: changes)
    }

    static func lesson(_ id: String, _ subject: Int, _ day: Weekday, period: Int, span: Int = 1, room: String? = "R1",
                       teacher: String? = "T1", weeks: Set<Int>? = nil) -> SchoolLesson {
        SchoolLesson(externalID: id, subjectID: "s\(subject)", weekday: day, cycleWeeks: weeks, periodID: String(period), span: span,
                     room: room, teacher: teacher)
    }

    static let base = [lesson("c1", 0, .monday, period: 0), lesson("c2", 1, .monday, period: 1, span: 2),
                       lesson("c3", 2, .tuesday, period: 0), lesson("c4", 3, .wednesday, period: 2, teacher: nil)]

    static func timetableID(_ snapshot: SchoolSnapshot) -> Timetable.ID {
        SchoolSyncPlanner.timetableID(source: snapshot.source, scope: snapshot.scope)
    }

    /// Applies a plan the way `DatabaseMutation.applySchoolSync` does (stamped upserts, tombstones), without the UI layer.
    static func apply(_ plan: SchoolSyncPlan, to database: TabulaDatabase, clock: inout TestClock) throws -> TabulaDatabase {
        var db = database
        func upsert<E: SyncEntity>(_ items: [E], _ path: WritableKeyPath<TabulaDatabase, [E]>) throws {
            for item in items {
                let index = db[keyPath: path].firstIndex { $0.id == item.id }
                let stamped = try MutationStamper.stamp(old: index.map { db[keyPath: path][$0] }, new: item, clock: &clock, now: Fixture.now)
                if let index { db[keyPath: path][index] = stamped } else { db[keyPath: path].append(stamped) }
            }
        }
        func delete<E: SyncEntity>(_ ids: [E.ID], _ path: WritableKeyPath<TabulaDatabase, [E]>) throws {
            for id in ids {
                let index = try #require(db[keyPath: path].firstIndex { $0.id == id })
                db[keyPath: path][index] = try MutationStamper.delete(db[keyPath: path][index], clock: &clock, now: Fixture.now)
            }
        }
        try upsert(plan.timetables, \.timetables)
        try upsert(plan.bellSchedules, \.bellSchedules)
        try upsert(plan.subjects, \.subjects)
        try upsert(plan.lessons, \.lessons)
        try upsert(plan.overrides, \.overrides)
        try upsert(plan.grades, \.grades)
        try upsert(plan.tasks, \.tasks)
        try upsert(plan.exams, \.exams)
        try delete(plan.deletedOverrides, \.overrides)
        try delete(plan.deletedLessons, \.lessons)
        try delete(plan.deletedGrades, \.grades)
        try delete(plan.deletedTasks, \.tasks)
        try delete(plan.deletedExams, \.exams)
        try delete(plan.deletedSubjects, \.subjects)
        return db
    }

    static func sync(_ previous: SchoolSnapshot?, _ current: SchoolSnapshot, into db: TabulaDatabase, clock: inout TestClock,
                     confirmed: Bool = false) throws -> TabulaDatabase {
        let plan = try SchoolSyncPlanner.plan(previous: previous, current: current, database: db, timetableID: timetableID(current),
                                              confirmed: confirmed)
        let result = try apply(plan, to: db, clock: &clock)
        let errors = result.validate().filter { $0.severity == .error }
        #expect(errors.isEmpty, "\(errors)")
        return result
    }

    static func lesson(_ db: TabulaDatabase, _ snapshot: SchoolSnapshot, _ external: String) -> Lesson? {
        db.lessons.first { $0.id == SchoolSyncPlanner.id("lesson", external, source: snapshot.source, scope: snapshot.scope) }
    }

    static func subject(_ db: TabulaDatabase, _ snapshot: SchoolSnapshot, _ external: String) -> Subject? {
        db.subjects.first { $0.id == SchoolSyncPlanner.id("subject", external, source: snapshot.source, scope: snapshot.scope) }
    }

    // MARK: Connect

    @Test func connectCreatesATimetableThatResolvesToTheLessons() throws {
        var clock = TestClock()
        let current = Self.snapshot(Self.base, subjects: Array(Self.subjects.prefix(4)))
        let plan = try SchoolSyncPlanner.plan(previous: nil, current: current, database: Self.empty, timetableID: Self.timetableID(current))
        #expect(plan.counts[.lessons] == SchoolSyncCount(added: 4))
        #expect(plan.counts[.subjects] == SchoolSyncCount(added: 4))
        let db = try Self.apply(plan, to: Self.empty, clock: &clock)
        #expect(db.validate().filter { $0.severity == .error }.isEmpty)
        let resolver = try #require(ScheduleResolver(database: db, timetableID: Self.timetableID(current), context: Self.context))
        let monday = resolver.day(Self.monday).entries
        #expect(monday.map(\.subject.name) == ["Subject 0", "Subject 1"])
        #expect(monday.map(\.startTime.isoString) == ["08:00", "08:55"])
        #expect(monday.last?.endTime.isoString == "10:35") // the double lesson
        #expect(resolver.day(Self.monday.adding(days: 2)).entries.first?.teacher == nil)
        let timetable = try #require(db.timetables.first)
        #expect(timetable.name == "1.A" && timetable.rotation == .none)
        #expect(db.bellSchedules.first?.periods.map(\.label) == ["1", "2", "3", "4", "5", "6"])
    }

    @Test func idsAreTheSameOnEveryDeviceAndDependOnScope() {
        let a: Lesson.ID = SchoolSyncPlanner.id("lesson", "c1", source: "edupage", scope: "school-a|class:1")
        #expect(a == SchoolSyncPlanner.id("lesson", "c1", source: "edupage", scope: "school-a|class:1"))
        #expect(a != SchoolSyncPlanner.id("lesson", "c1", source: "edupage", scope: "school-a|class:2"))
        #expect(a != SchoolSyncPlanner.id("lesson", "c1", source: "mais", scope: "school-a|class:1"))
        #expect(a.uuidString == DerivedUUID.make("tabula.school.v1|edupage|school-a|class:1|lesson|c1").uuidString)
    }

    @Test func sameAnswerTwiceChangesNothing() throws {
        var clock = TestClock()
        let current = Self.snapshot(Self.base)
        let db = try Self.sync(nil, current, into: Self.empty, clock: &clock)
        let again = try SchoolSyncPlanner.plan(previous: current, current: current, database: db, timetableID: Self.timetableID(current))
        #expect(again.isEmpty)
    }

    // MARK: Three-way merge

    @Test func userEditsSurviveARefreshAndSchoolChangesArrive() throws {
        var clock = TestClock()
        let first = Self.snapshot(Self.base)
        var db = try Self.sync(nil, first, into: Self.empty, clock: &clock)
        // The user renames a subject, recolours it, and changes a room and a note.
        var subject = try #require(Self.subject(db, first, "s0"))
        subject.name = "Maths (mine)"
        subject.color = ColorValue(hex: "#123456")!
        db.subjects[db.subjects.firstIndex { $0.id == subject.id }!] = subject
        var lesson = try #require(Self.lesson(db, first, "c1"))
        lesson.room = "My room"
        lesson.notes = "bring compass"
        db.lessons[db.lessons.firstIndex { $0.id == lesson.id }!] = lesson
        // The school changes the teacher of c1 and the name of another subject.
        var second = first
        second.timetable!.lessons[0].teacher = "T9"
        second.subjects[1].name = "Physics"
        db = try Self.sync(first, second, into: db, clock: &clock)
        let after = try #require(Self.lesson(db, second, "c1"))
        #expect(after.teacher == "T9" && after.room == "My room" && after.notes == "bring compass")
        let mine = try #require(Self.subject(db, second, "s0"))
        #expect(mine.name == "Maths (mine)" && mine.color == ColorValue(hex: "#123456"))
        #expect(Self.subject(db, second, "s1")?.name == "Physics")
        // When the school renames the user's subject too, the school's name wins (it changed there).
        var third = second
        third.subjects[0].name = "Mathematics"
        db = try Self.sync(second, third, into: db, clock: &clock)
        #expect(Self.subject(db, third, "s0")?.name == "Mathematics")
        #expect(Self.subject(db, third, "s0")?.color == ColorValue(hex: "#123456"))
    }

    /// The user's deletion stays, also when the school changes the lesson; only a lesson the school removed and brings back
    /// (new at the school for this device) comes back.
    @Test func aLessonTheUserDeletedStaysDeletedUntilTheSchoolRemovesAndReturnsIt() throws {
        var clock = TestClock()
        let first = Self.snapshot(Self.base)
        var db = try Self.sync(nil, first, into: Self.empty, clock: &clock)
        let index = try #require(db.lessons.firstIndex { $0.id == Self.lesson(db, first, "c3")!.id })
        db.lessons[index] = try MutationStamper.delete(db.lessons[index], clock: &clock, now: Fixture.now)
        db = try Self.sync(first, first, into: db, clock: &clock)
        #expect(Self.lesson(db, first, "c3")?.isDeleted == true)
        var second = first
        second.timetable!.lessons[2].room = "R7"
        db = try Self.sync(first, second, into: db, clock: &clock)
        #expect(Self.lesson(db, second, "c3")?.isDeleted == true)
        // The school removes it, then brings it back: this device saw both answers, so it is new at the school.
        let removed = Self.snapshot(Self.base.filter { $0.externalID != "c3" })
        db = try Self.sync(second, removed, into: db, clock: &clock)
        db = try Self.sync(removed, second, into: db, clock: &clock)
        #expect(Self.lesson(db, second, "c3")?.isDeleted == false)
        #expect(Self.lesson(db, second, "c3")?.room == "R7")
    }

    /// The school removes a lesson and returns it; device A sees both answers, B (refreshing less often) only the return. After
    /// merging through `SyncMerge` the lesson is back on both.
    @Test func aRemovedAndReturnedLessonComesBackWithTwoDevices() throws {
        var clockA = TestClock(node: 1), clockB = TestClock(node: 2)
        let first = Self.snapshot(Self.base), removed = Self.snapshot(Self.base.filter { $0.externalID != "c3" })
        var a = try Self.sync(nil, first, into: Self.empty, clock: &clockA)
        var b = try SyncMerge.merge(local: Self.empty, remote: a)
        b = try Self.sync(nil, first, into: b, clock: &clockB)
        a = try Self.sync(first, removed, into: a, clock: &clockA)
        b = try SyncMerge.merge(local: b, remote: a)
        clockB.receive(a.latestTimestamp)
        // In both orders: B refreshes (old `previous`, the lesson tombstoned by A) before or after A sees the return.
        for bFirst in [true, false] {
            var a2 = a, b2 = b, clockA2 = clockA, clockB2 = clockB
            if bFirst { b2 = try Self.sync(first, first, into: b2, clock: &clockB2) }
            a2 = try Self.sync(removed, first, into: a2, clock: &clockA2)
            b2 = try SyncMerge.merge(local: b2, remote: a2)
            clockB2.receive(a2.latestTimestamp)
            if !bFirst { b2 = try Self.sync(first, first, into: b2, clock: &clockB2) }
            a2 = try SyncMerge.merge(local: a2, remote: b2)
            #expect(Self.lesson(a2, first, "c3")?.isDeleted == false, "B first \(bFirst)")
            #expect(Self.lesson(b2, first, "c3")?.isDeleted == false, "B first \(bFirst)")
        }
    }

    @Test func removedLessonsGoButWhatTheUserMadeStays() throws {
        var clock = TestClock()
        let first = Self.snapshot(Self.base)
        var db = try Self.sync(nil, first, into: Self.empty, clock: &clock)
        let tt = Self.timetableID(first)
        let ownSubject = Subject(id: Subject.ID(UUID()), meta: Fixture.meta(), timetableID: tt, name: "Choir", color: ColorValue(hex: "#FF0000")!)
        let own = Lesson(id: Lesson.ID(UUID()), meta: Fixture.meta(), timetableID: tt, subjectID: ownSubject.id,
                         occurrence: .every(.friday), slot: .time(start: Fixture.time("15:00"), end: Fixture.time("16:00")))
        // The user also puts their own lesson into a school subject that the school then drops.
        let ownInSchoolSubject = Lesson(id: Lesson.ID(UUID()), meta: Fixture.meta(), timetableID: tt, subjectID: Self.subject(db, first, "s3")!.id,
                                        occurrence: .every(.thursday), slot: .time(start: Fixture.time("15:00"), end: Fixture.time("16:00")))
        db.subjects.append(ownSubject)
        db.lessons += [own, ownInSchoolSubject]
        let second = Self.snapshot(Array(Self.base.prefix(3)), subjects: Self.subjects.filter { $0.externalID != "s3" && $0.externalID != "s7" })
        let plan = try SchoolSyncPlanner.plan(previous: first, current: second, database: db, timetableID: tt)
        #expect(plan.deletedLessons == [Self.lesson(db, first, "c4")!.id])
        #expect(plan.deletedSubjects == [Self.subject(db, first, "s7")!.id]) // s3 is still used by the user's lesson
        #expect(plan.counts[.subjects]?.removed == 1)
        db = try Self.apply(plan, to: db, clock: &clock)
        #expect(db.lessons.first { $0.id == own.id } == own)
        #expect(db.lessons.first { $0.id == ownInSchoolSubject.id } == ownInSchoolSubject)
        #expect(db.subjects.first { $0.id == ownSubject.id } == ownSubject)
    }

    @Test func suspiciousAnswersNeedConfirmation() throws {
        var clock = TestClock()
        let first = Self.snapshot(Self.base)
        let db = try Self.sync(nil, first, into: Self.empty, clock: &clock)
        let small = Self.snapshot([Self.base[0]])
        #expect(throws: SchoolSyncError.suspiciousAnswer) {
            try SchoolSyncPlanner.plan(previous: first, current: small, database: db, timetableID: Self.timetableID(first))
        }
        #expect(throws: SchoolSyncError.suspiciousAnswer) {
            try SchoolSyncPlanner.plan(previous: first, current: Self.snapshot([]), database: db, timetableID: Self.timetableID(first))
        }
        let half = Self.snapshot(Array(Self.base.prefix(2)))
        #expect((try? SchoolSyncPlanner.plan(previous: first, current: half, database: db, timetableID: Self.timetableID(first))) != nil)
        let confirmed = try SchoolSyncPlanner.plan(previous: first, current: small, database: db, timetableID: Self.timetableID(first),
                                                   confirmed: true)
        #expect(confirmed.deletedLessons.count == 3)
        // Grades only (no timetable asked): no lesson check.
        var gradesOnly = first
        gradesOnly.timetable = nil
        #expect((try? SchoolSyncPlanner.plan(previous: first, current: gradesOnly, database: db, timetableID: Self.timetableID(first))) != nil)
    }

    @Test func aDeletedTimetableIsNotBroughtBackByARefreshButByAConnect() throws {
        var clock = TestClock()
        let first = Self.snapshot(Self.base)
        var db = try Self.sync(nil, first, into: Self.empty, clock: &clock)
        db.timetables[0] = try MutationStamper.delete(db.timetables[0], clock: &clock, now: Fixture.now)
        for index in db.lessons.indices { db.lessons[index] = try MutationStamper.delete(db.lessons[index], clock: &clock, now: Fixture.now) }
        #expect(throws: SchoolSyncError.timetableDeleted) {
            try SchoolSyncPlanner.plan(previous: first, current: first, database: db, timetableID: Self.timetableID(first))
        }
        db = try Self.sync(nil, first, into: db, clock: &clock)
        #expect(db.timetables[0].isDeleted == false)
        #expect(db.lessons.filter { !$0.isDeleted }.count == 4)
    }

    @Test func anotherDeviceThatAlreadySyncedOnlyGetsWhatIsMissing() throws {
        var clock = TestClock()
        let first = Self.snapshot(Self.base)
        var db = try Self.sync(nil, first, into: Self.empty, clock: &clock)
        // This device edited a lesson; the second device connects the same class with no previous answer.
        db.lessons[0].room = "Edited"
        let plan = try SchoolSyncPlanner.plan(previous: nil, current: first, database: db, timetableID: Self.timetableID(first))
        #expect(plan.isEmpty)
        var second = first
        second.timetable!.lessons.append(Self.lesson("c5", 4, .friday, period: 3))
        let more = try SchoolSyncPlanner.plan(previous: nil, current: second, database: db, timetableID: Self.timetableID(first))
        #expect(more.lessons.map(\.id) == [Self.lesson(db, second, "c5")?.id ?? SchoolSyncPlanner.id("lesson", "c5", source: "test",
                                                                                                   scope: second.scope)])
        #expect(more.timetables.isEmpty && more.subjects.isEmpty)
    }

    @Test func anotherScopeIsNotAPreviousAnswer() throws {
        var clock = TestClock()
        let first = Self.snapshot(Self.base)
        let db = try Self.sync(nil, first, into: Self.empty, clock: &clock)
        let other = Self.snapshot([Self.base[0]], scope: "school-a|class:2")
        let plan = try SchoolSyncPlanner.plan(previous: first, current: other, database: db, timetableID: Self.timetableID(other),
                                              confirmed: true)
        #expect(plan.deletedLessons.isEmpty && plan.lessons.count == 1)
    }

    // MARK: Week cycle, free-form, validity

    @Test func weekCycleBecomesAReferenceWeekRotation() throws {
        var clock = TestClock()
        let cycle = SchoolWeekCycle(length: 2, labels: ["A", "B"], anchorDate: Self.monday, anchorWeek: 2)
        let current = Self.snapshot([Self.lesson("a", 0, .monday, period: 0, weeks: [1]), Self.lesson("b", 1, .monday, period: 0, weeks: [2])],
                                    cycle: cycle)
        let db = try Self.sync(nil, current, into: Self.empty, clock: &clock)
        let resolver = try #require(ScheduleResolver(database: db, timetableID: Self.timetableID(current), context: Self.context))
        #expect(resolver.day(Self.monday).entries.map(\.subject.name) == ["Subject 1"])
        #expect(resolver.day(Self.monday.adding(days: 7)).entries.map(\.subject.name) == ["Subject 0"])
        // The user swaps A and B; a refresh with the same cycle keeps that.
        var edited = db
        edited.timetables[0].rotation = .weekCycle(WeekCycle(length: 2, anchor: .referenceWeek(date: Self.monday, cycleWeek: 1), labels: ["A", "B"]))
        let plan = try SchoolSyncPlanner.plan(previous: current, current: current, database: edited, timetableID: Self.timetableID(current))
        #expect(plan.timetables.isEmpty)
    }

    @Test func lessonsWithOwnTimesMakeAFreeFormTimetable() throws {
        var clock = TestClock()
        let block = LocalDateRange(start: Self.monday, end: Self.monday.adding(days: 13))
        let lessons = [
            SchoolLesson(externalID: "u1", subjectID: "s0", weekday: .monday, start: Fixture.time("09:00"), end: Fixture.time("10:30"),
                         room: "A1", building: "Main", teacher: "Prof", lessonType: .lecture),
            SchoolLesson(externalID: "u2", subjectID: "s1", weekday: .tuesday, start: Fixture.time("11:00"), end: Fixture.time("12:30"),
                         validity: block, lessonType: .seminar),
            // Both forms, and neither: left out.
            SchoolLesson(externalID: "bad1", subjectID: "s1", weekday: .tuesday, periodID: "0", start: Fixture.time("11:00"), end: Fixture.time("12:30")),
            SchoolLesson(externalID: "bad2", subjectID: "s1", weekday: .tuesday),
        ]
        let current = Self.snapshot(lessons, periods: [])
        let db = try Self.sync(nil, current, into: Self.empty, clock: &clock)
        #expect(db.bellSchedules.isEmpty)
        #expect(db.timetables[0].timeStructure == .freeForm(defaultDurationMinutes: 90))
        #expect(db.timetables[0].fieldVisibility.isVisible(.building) && db.timetables[0].fieldVisibility.isVisible(.lessonType))
        #expect(db.lessons.count == 2)
        let resolver = try #require(ScheduleResolver(database: db, timetableID: Self.timetableID(current), context: Self.context))
        #expect(resolver.day(Self.monday).entries.first?.building == "Main")
        #expect(resolver.day(Self.monday.adding(days: 1)).entries.first?.lessonType == .seminar)
        #expect(resolver.day(Self.monday.adding(days: 15)).entries.isEmpty)
        // Three-way on the new fields: the user's building stays, the school's new validity arrives.
        var edited = db
        let u1 = try #require(edited.lessons.firstIndex { $0.id == Self.lesson(db, current, "u1")!.id })
        edited.lessons[u1].building = "Annex"
        var next = current
        next.timetable!.lessons[1].validity = nil
        next.timetable!.lessons[1].end = Fixture.time("13:00")
        let after = try Self.sync(current, next, into: edited, clock: &clock)
        #expect(Self.lesson(after, next, "u1")?.building == "Annex")
        #expect(Self.lesson(after, next, "u2")?.validity == .always)
        #expect(Self.lesson(after, next, "u2")?.slot == .time(start: Fixture.time("11:00"), end: Fixture.time("13:00")))
    }

    // MARK: Changes

    @Test func changesAreOverridesAndHandMadeOnesWin() throws {
        var clock = TestClock()
        let range = LocalDateRange(start: Self.monday, end: Self.monday.adding(days: 13))
        let changes = [
            SchoolChange(externalID: "\(Self.monday)|c1", date: Self.monday, kind: .cancel, lessonID: "c1"),
            SchoolChange(externalID: "\(Self.monday)|c2", date: Self.monday, kind: .modify, lessonID: "c2", subjectID: "s5", teacher: ""),
            SchoolChange(externalID: "\(Self.monday)|add", date: Self.monday, kind: .add, subjectID: "s6", periodID: "4", room: "Gym"),
            SchoolChange(externalID: "\(Self.monday.adding(days: 1))|day", date: Self.monday.adding(days: 1), kind: .cancelDay, note: "Trip"),
            SchoolChange(externalID: "bad", date: Self.monday, kind: .cancel, lessonID: "unknown"),
        ]
        let first = Self.snapshot(Self.base, changes: SchoolPart(items: changes, range: range))
        var db = try Self.sync(nil, first, into: Self.empty, clock: &clock)
        #expect(db.overrides.count == 4)
        let resolver = try #require(ScheduleResolver(database: db, timetableID: Self.timetableID(first), context: Self.context))
        let day = resolver.day(Self.monday)
        #expect(day.entries.filter { $0.status != .cancelled }.map(\.subject.name) == ["Subject 5", "Subject 6"])
        #expect(resolver.day(Self.monday.adding(days: 1)).entries.allSatisfy { $0.status == .cancelled })
        // Next week: c1 is back on, and an old change before the range stays.
        let later = LocalDateRange(start: Self.monday.adding(days: 7), end: Self.monday.adding(days: 20))
        let second = Self.snapshot(Self.base, changes: SchoolPart(items: [], range: later))
        var plan = try SchoolSyncPlanner.plan(previous: first, current: second, database: db, timetableID: Self.timetableID(first))
        #expect(plan.deletedOverrides.isEmpty)
        // A hand-made change on c1 on the same day wins: the school's cancel of c1 is dropped.
        let hand = ScheduleOverride(id: ScheduleOverride.ID(UUID()), meta: Fixture.meta(), timetableID: Self.timetableID(first), date: Self.monday,
                                    change: .modifyLesson(Self.lesson(db, first, "c1")!.id, LessonPatch(room: "Lab")))
        db.overrides.append(hand)
        plan = try SchoolSyncPlanner.plan(previous: first, current: first, database: db, timetableID: Self.timetableID(first))
        #expect(plan.deletedOverrides == [SchoolSyncPlanner.id("change", "\(Self.monday)|c1", source: "test", scope: first.scope)])
        #expect(plan.overrides.isEmpty)
    }

    // MARK: Grades, tasks, exams

    @Test func gradesTasksAndExamsKeepWhatTheUserDid() throws {
        var clock = TestClock()
        var first = Self.snapshot(Self.base)
        first.grades = SchoolPart(items: [SchoolGrade(externalID: "g1", subjectID: "s0", title: "Test", valueHundredths: 200, date: Self.monday)])
        first.tasks = SchoolPart(items: [SchoolTask(externalID: "h1", subjectID: "s1", title: "Read", kind: .homework, due: Self.monday),
                                         SchoolTask(externalID: "h2", subjectID: nil, title: "Project", kind: .assignment, due: nil)],
                                 range: LocalDateRange(start: Self.monday, end: Self.monday.adding(days: 30)))
        first.exams = SchoolPart(items: [SchoolExam(externalID: "e1", subjectID: "s2", title: "Quiz", kind: .test, date: Self.monday)])
        var db = try Self.sync(nil, first, into: Self.empty, clock: &clock)
        #expect(db.grades.count == 1 && db.tasks.count == 2 && db.exams.count == 1)
        // The user ticks h1; the school then drops it and changes h2's title.
        let h1 = try #require(db.tasks.firstIndex { $0.title == "Read" })
        db.tasks[h1].completedAt = Fixture.now
        var second = first
        second.tasks!.items = [SchoolTask(externalID: "h2", subjectID: nil, title: "Project 2", kind: .assignment, due: nil)]
        second.grades!.items[0].valueHundredths = 150
        db = try Self.sync(first, second, into: db, clock: &clock)
        #expect(db.tasks[h1].isCompleted && !db.tasks[h1].isDeleted)
        #expect(db.tasks.first { $0.title == "Project 2" } != nil)
        #expect(db.grades[0].valueHundredths == 150)
        // A grade of a subject the user deleted is not created.
        var third = second
        let s3 = try #require(db.subjects.firstIndex { $0.name == "Subject 3" })
        db.subjects[s3] = try MutationStamper.delete(db.subjects[s3], clock: &clock, now: Fixture.now)
        third.grades!.items.append(SchoolGrade(externalID: "g2", subjectID: "s3", title: "", valueHundredths: 100, date: Self.monday))
        let plan = try SchoolSyncPlanner.plan(previous: second, current: third, database: db, timetableID: Self.timetableID(third))
        #expect(plan.grades.isEmpty)
    }

    // MARK: Properties

    /// Random answers and random user edits in between: applying twice changes nothing, the user's own entities and the fields
    /// they edited are never changed by a sync, and the database stays valid.
    @Test func propertyRandomRefreshes() throws {
        var rng = TestRNG(seed: 0x5C001)
        var budget = FailureBudget()
        for round in 0..<40 {
            var clock = TestClock()
            var db = Self.empty
            var previous: SchoolSnapshot?
            let ownSubject = Subject(id: Subject.ID(UUID()), meta: Fixture.meta(), timetableID: SchoolSyncPlanner.timetableID(source: "test",
                                     scope: "school-a|class:1"), name: "Own", color: ColorValue(hex: "#00FF00")!)
            var noted: Set<Lesson.ID> = []
            for step in 0..<6 {
                var lessons: [SchoolLesson] = []
                for index in 0..<Int.random(in: 3...12, using: &rng) {
                    let day = Weekday(rawValue: Int.random(in: 1...5, using: &rng))!
                    lessons.append(Self.lesson("c\(Int.random(in: 0...14, using: &rng))-\(index % 3)", Int.random(in: 0...7, using: &rng), day,
                                               period: Int.random(in: 0...4, using: &rng), span: Int.random(in: 1...2, using: &rng),
                                               room: Bool.random(using: &rng) ? "R\(Int.random(in: 1...3, using: &rng))" : nil))
                }
                let current = Self.snapshot(lessons, subjects: Self.subjects.filter { subject in
                    lessons.contains { $0.subjectID == subject.externalID } || Bool.random(using: &rng)
                })
                let before = db
                guard let plan = try? SchoolSyncPlanner.plan(previous: previous, current: current, database: db,
                                                             timetableID: Self.timetableID(current), confirmed: true) else {
                    budget.record("round \(round) step \(step): plan threw"); continue
                }
                db = try Self.apply(plan, to: db, clock: &clock)
                if !db.validate().filter({ $0.severity == .error }).isEmpty { budget.record("round \(round) step \(step): invalid") }
                let again = try SchoolSyncPlanner.plan(previous: current, current: current, database: db, timetableID: Self.timetableID(current),
                                                       confirmed: true)
                if !again.isEmpty { budget.record("round \(round) step \(step): second apply not empty") }
                for subject in before.subjects where subject.id == ownSubject.id && db.subjects.first(where: { $0.id == subject.id }) != subject {
                    budget.record("round \(round) step \(step): user subject changed")
                }
                for lesson in db.lessons where noted.contains(lesson.id) && lesson.notes != "mine" && !lesson.isDeleted {
                    budget.record("round \(round) step \(step): user note lost")
                }
                // User edits for the next step: a note on a random live lesson, an own subject.
                if !db.subjects.contains(where: { $0.id == ownSubject.id }) { db.subjects.append(ownSubject) }
                if let index = db.lessons.indices.filter({ !db.lessons[$0].isDeleted }).randomElement(using: &rng) {
                    db.lessons[index].notes = "mine"
                    noted.insert(db.lessons[index].id)
                }
                previous = current
            }
        }
        #expect(budget.count == 0)
    }

    /// Two devices that sync the same answers (each with its own previous) end with the same entities.
    @Test func propertyTwoDevicesAgree() throws {
        var rng = TestRNG(seed: 0x2DE7)
        for _ in 0..<20 {
            var clockA = TestClock(node: 1), clockB = TestClock(node: 2)
            var a = Self.empty, b = Self.empty
            var previous: SchoolSnapshot?
            for _ in 0..<4 {
                let lessons = Self.base.filter { _ in Bool.random(using: &rng) } + [Self.lesson("x\(Int.random(in: 0...3, using: &rng))", 4, .friday,
                                                                                               period: Int.random(in: 0...5, using: &rng))]
                let current = Self.snapshot(lessons)
                a = try Self.sync(previous, current, into: a, clock: &clockA, confirmed: true)
                b = try Self.sync(previous, current, into: b, clock: &clockB, confirmed: true)
                previous = current
            }
            func content(_ db: TabulaDatabase) -> [String] {
                db.lessons.filter { !$0.isDeleted }.map { "\($0.id) \($0.subjectID) \($0.slot) \($0.room ?? "-")" }.sorted()
                    + db.subjects.filter { !$0.isDeleted }.map { "\($0.id) \($0.name) \($0.color)" }.sorted()
            }
            #expect(content(a) == content(b))
        }
    }
}

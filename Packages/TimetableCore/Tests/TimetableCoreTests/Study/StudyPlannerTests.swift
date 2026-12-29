import Foundation
import Testing
@testable import TimetableCore

/// Math seminar Mon 08:00–09:30 and lecture Mon 10:00–11:30, Physics Tue 08:00–09:00, Chemistry Wed 08:00–09:30.
@Suite("StudyPlanner")
struct StudyPlannerTests {
    typealias F = AbsenceFixture
    typealias M = StudentToolsModelTests

    private func now(_ date: String, _ time: String = "07:00") -> LocalDateTime {
        LocalDateTime(date: Fixture.date(date), time: Fixture.time(time))
    }

    private func days(_ exam: Exam, _ db: TabulaDatabase = F.database(), today: String) -> [StudyDay] {
        StudyPlanner.days(for: exam, in: db, resolvers: ScheduleResolver.all(database: db, context: F.context),
                          today: Fixture.date(today))
    }

    private func exam(on date: String) -> Exam {
        var exam = M.exam
        exam.date = Fixture.date(date)
        return exam
    }

    private func slots(_ plan: StudyPlan) -> [String] {
        plan.sessions.map { "\($0.date.isoString) \($0.start.isoString)-\($0.end.isoString)" }
    }

    @Test func freePeriodsFirstThenAfterSchool() {
        // Mon 5 Oct … Wed 7 Oct; Monday's gap 09:30–10:00 holds 25 minutes.
        let days = days(exam(on: "2026-10-08"), today: "2026-10-05")
        let options = StudyPlanOptions(sessionCount: 4, minutes: 25)
        let plan = StudyPlanner.plan(topics: ["A", " ", "B"], options: options, days: days, now: now("2026-10-05"))
        #expect(slots(plan) == ["2026-10-05 09:30-09:55", "2026-10-05 15:00-15:25", "2026-10-06 15:00-15:25",
                                "2026-10-07 15:00-15:25"])
        #expect(plan.sessions.map(\.topic) == ["A", "B", "A", "B"])   // dealt round robin, blank topics skipped
        #expect(plan.unplacedCount == 0 && plan.capacity == 4)
    }

    @Test func withoutFreePeriodsOnlyTheAfternoonIsUsed() {
        let days = days(exam(on: "2026-10-08"), today: "2026-10-05")
        var options = StudyPlanOptions(sessionCount: 5, minutes: 45)   // the gap is too short
        let plan = StudyPlanner.plan(topics: [], options: options, days: days, now: now("2026-10-05"))
        #expect(plan.sessions.count == 3 && plan.unplacedCount == 2 && plan.capacity == 3)   // too few days
        #expect(plan.sessions.allSatisfy { $0.start == Fixture.time("15:00") && $0.topic == nil })
        options.usesAfterSchool = false
        let none = StudyPlanner.plan(topics: [], options: options, days: days, now: now("2026-10-05"))
        #expect(none.sessions.isEmpty && none.unplacedCount == 5 && none.capacity == 0)
        #expect(StudyPlanner.defaultSessionCount(topics: [], capacity: 0) == 1)
        #expect(StudyPlanner.defaultSessionCount(topics: ["a", "b", ""], capacity: 9) == 2)
        #expect(StudyPlanner.defaultSessionCount(topics: [], capacity: 3) == 3)
        #expect(StudyPlanner.defaultSessionCount(topics: [], capacity: 30) == 5)
    }

    @Test func examTodayOrTomorrow() {
        #expect(days(exam(on: "2026-10-05"), today: "2026-10-05").isEmpty)
        #expect(days(exam(on: "2026-10-01"), today: "2026-10-05").isEmpty)
        let today = days(exam(on: "2026-10-06"), today: "2026-10-05")
        #expect(today.count == 1)
        func plan(_ time: String) -> [String] {
            slots(StudyPlanner.plan(topics: [], options: StudyPlanOptions(sessionCount: 1), days: today, now: now("2026-10-05", time)))
        }
        #expect(plan("14:00") == ["2026-10-05 15:00-15:45"])
        #expect(plan("16:02") == ["2026-10-05 16:05-16:50"])   // from now, on the next five minutes
        #expect(plan("19:15") == ["2026-10-05 19:15-20:00"] && plan("19:16").isEmpty)   // latest end 20:00
    }

    @Test func occupiedTimeIsSkipped() {
        var db = F.database()
        var other = Exam(id: SyncFixture.id(2, namespace: 0x6F), meta: Fixture.meta(), title: "Driving", date: Fixture.date("2026-10-05"),
                         start: Fixture.time("15:30"))   // no end: an hour
        db.exams = [M.exam, other]
        db.tasks = [M.session(1, exam: other.id, due: "2026-10-05", end: "17:15"),           // 16:30–17:15
                    M.session(2, exam: M.exam.id, due: "2026-10-05", end: "18:00"),           // replaced by the new plan
                    M.session(3, exam: M.exam.id, due: "2026-10-06", end: "15:45", done: true)]   // stays
        let options = StudyPlanOptions(sessionCount: 2)
        let target = exam(on: "2026-10-07")
        #expect(slots(StudyPlanner.plan(topics: [], options: options, days: days(target, db, today: "2026-10-05"),
                                        now: now("2026-10-05"))) == ["2026-10-05 17:15-18:00", "2026-10-06 15:45-16:30"])
        other.start = nil   // an exam without a time occupies nothing
        db.exams = [M.exam, other]
        db.tasks = []
        #expect(slots(StudyPlanner.plan(topics: [], options: options, days: days(target, db, today: "2026-10-05"),
                                        now: now("2026-10-05"))).first == "2026-10-05 15:00-15:45")
    }

    @Test func cancelledLessonsAndDaysOff() {
        var db = F.database()
        // Physics on Tuesday is cancelled: a day off.
        db.overrides = [ScheduleOverride(id: SyncFixture.id(5), meta: Fixture.meta(), timetableID: F.tt, date: Fixture.date("2026-10-06"),
                                         change: .cancelLesson(F.physicsLesson))]
        let days = days(exam(on: "2026-10-07"), db, today: "2026-10-06")
        #expect(days.map(\.lessons) == [[]])
        var options = StudyPlanOptions(sessionCount: 1)
        #expect(StudyPlanner.plan(topics: [], options: options, days: days, now: now("2026-10-06")).sessions.isEmpty)
        options.usesDaysOff = true
        #expect(slots(StudyPlanner.plan(topics: [], options: options, days: days, now: now("2026-10-06")))
                == ["2026-10-06 10:00-10:45"])
    }

    @Test func spreadsEvenlyAndAlwaysUsesTheLastDay() {
        let start = Fixture.date("2026-10-05")
        let days = (0..<10).map { StudyDay(date: start.adding(days: $0), lessons: [480..<570, 660..<720]) }
        func offsets(_ count: Int) -> [Int] {
            StudyPlanner.plan(topics: [], options: StudyPlanOptions(sessionCount: count), days: days, now: now("2026-10-05"))
                .sessions.map { start.days(to: $0.date) }
        }
        #expect(offsets(1) == [9] && offsets(2) == [4, 9] && offsets(5) == [1, 3, 5, 7, 9])
        #expect(offsets(10) == Array(0..<10) && offsets(12) == [0, 1, 2, 3, 4, 4, 5, 6, 7, 8, 9, 9])
    }

    /// Whatever the input: inside the days, no overlap, at most two a day, a second one only when every day has one.
    @Test func randomPlansKeepTheRules() {
        var rng = TestRNG(seed: 0x57D7)
        let start = Fixture.date("2026-10-05")
        for _ in 0..<400 {
            let days = (0..<Int.random(in: 0...12, using: &rng)).map { offset -> StudyDay in
                var minute = 480
                var lessons: [Range<Int>] = [], busy: [Range<Int>] = []
                for _ in 0..<Int.random(in: 0...6, using: &rng) {
                    minute += Int.random(in: 1...80, using: &rng)
                    lessons.append(minute..<(minute + 45))
                    minute += 45
                }
                for _ in 0..<Int.random(in: 0...3, using: &rng) {
                    let from = Int.random(in: 480...1300, using: &rng)
                    busy.append(from..<(from + Int.random(in: 1...120, using: &rng)))
                }
                return StudyDay(date: start.adding(days: offset), lessons: lessons,
                                busy: busy.sorted { ($0.lowerBound, $0.upperBound) < ($1.lowerBound, $1.upperBound) })
            }
            let options = StudyPlanOptions(sessionCount: Int.random(in: 1...20, using: &rng),
                                           minutes: StudyPlanOptions.minuteChoices.randomElement(using: &rng)!,
                                           usesFreePeriods: .random(using: &rng), usesAfterSchool: .random(using: &rng),
                                           usesDaysOff: .random(using: &rng))
            let now = LocalDateTime(date: start, time: LocalTime(minuteOfDay: Int.random(in: 0..<1440, using: &rng))!)
            let plan = StudyPlanner.plan(topics: ["x"], options: options, days: days, now: now)
            #expect(plan == StudyPlanner.plan(topics: ["x"], options: options, days: days, now: now))
            #expect(plan.sessions.count == min(options.sessionCount, plan.capacity))
            #expect(plan.sessions.count + plan.unplacedCount == options.sessionCount)
            let perDay = Dictionary(grouping: plan.sessions, by: \.date)
            #expect(perDay.values.allSatisfy { $0.count <= 2 })
            for session in plan.sessions {
                let day = days.first { $0.date == session.date }!
                let range = session.start.minuteOfDay..<session.end.minuteOfDay
                #expect(range.count == options.minutes && session.end <= options.latestEnd)
                #expect(!(day.lessons + day.busy).contains { $0.overlaps(range) })
                #expect(session.date > now.date || session.start >= now.time)
            }
            for (a, b) in zip(plan.sessions, plan.sessions.dropFirst()) {
                #expect(a.date < b.date || a.end <= b.start)
            }
            if perDay.values.contains(where: { $0.count == 2 }) {
                #expect(perDay.count == plan.capacity - days.filter { day in
                    StudyPlanner.plan(topics: [], options: options, days: [day], now: now).capacity == 2
                }.count)
            }
        }
    }

    @Test func sessionIDsDeriveFromTheSlot() {
        let session = StudySession(date: Fixture.date("2026-10-06"), start: Fixture.time("15:00"), end: Fixture.time("15:45"), topic: "A")
        var other = session
        other.topic = "B"
        other.end = Fixture.time("16:00")
        #expect(session.taskID(examID: M.exam.id) == other.taskID(examID: M.exam.id))
        other.start = Fixture.time("15:05")
        #expect(session.taskID(examID: M.exam.id) != other.taskID(examID: M.exam.id))
        #expect(session.taskID(examID: M.exam.id) != session.taskID(examID: M.exam.id, attempt: 1))
        // Frozen derivation: a change would duplicate synced sessions.
        #expect(session.taskID(examID: M.exam.id)
                == TaskItem.ID(DerivedUUID.make("tabula.study.v1|\(M.exam.id.uuidString)|2026-10-06|15:00")))
    }

    @Test func aSessionBecomesATaskRemindedAtItsStart() {
        let session = StudySession(date: Fixture.date("2026-10-06"), start: Fixture.time("15:00"), end: Fixture.time("15:45"))
        let task = session.task(id: SyncFixture.id(1), meta: Fixture.meta(), exam: M.exam)
        #expect(task.title == "Algebra" && task.kind == .study && task.examID == M.exam.id && task.durationMinutes == 45)
        #expect(task.studyStart == session.start && task.subjectID == F.math && task.timetableID == F.tt)
        // Homework and to-do rules do not apply; the session's own reminder does.
        let rules = [PlannerFixture.rule(1, .homework, [.minutesBefore(10)]), PlannerFixture.rule(2, .todo, [.minutesBefore(5)])]
        let plan = ReminderPlanner.plan(PlannerFixture.input(now: F.at("2026-10-06", "08:00"), rules: rules, tasks: [task]))
        #expect(plan.notifications.map(\.fireDate) == [F.at("2026-10-06", "15:00")])
        #expect(plan.notifications.first?.target?.rawValue == "study" && plan.notifications.first?.effectiveTier == .standard)
        #expect(plan.notifications.first?.content.body
                == LocalizedText(key: "reminder.study.today", args: [.time(session.start), .time(session.end)]))
    }
}

import Foundation
import Testing
@testable import TimetableCore

/// STUDENT_TOOLS §2: with "Quiet During Lessons" reminders wait for the lesson's end; and §1: nothing about lessons in a break.
@Suite("Quiet during lessons")
struct QuietDuringLessonsTests {
    typealias F = PlannerFixture
    private let maths = F.subject(1, "Math")

    private func settings(on: Bool? = true, quiet: QuietHours? = nil, alarms: AlarmPolicy = AlarmPolicy()) -> AppSettings {
        var settings = F.settings(quiet: quiet, alarms: alarms)
        settings.quietDuringLessons = on
        return settings
    }

    private func lesson(_ n: UInt64, _ start: String, _ end: String, date: String = "2026-10-06",
                        status: ResolvedLesson.Status = .scheduled) -> ResolvedLesson {
        F.lesson(n, date: date, start: start, end: end, subject: maths, status: status)
    }

    /// A to-do at `due`, reminded `minutes` before, planned at 07:00 of that day.
    private func plan(due: String, minutes: Int = 0, tier: DeliveryTier = .standard, _ settings: AppSettings,
                      _ lessons: [ResolvedLesson], date: String = "2026-10-06") -> ReminderPlan {
        ReminderPlanner.plan(F.input(now: F.at(date, "00:30"), settings: settings, rules: [F.rule(1, .todo, [.minutesBefore(minutes)], tier: tier)],
                                     tasks: [F.task(1, due: .dateTime(F.d(date), F.t(due)), kind: .todo)], lessons: lessons))
    }

    @Test func remindersWaitForTheEndOfBackToBackLessons() {
        let lessons = [lesson(1, "08:00", "08:45"), lesson(2, "08:45", "09:30"), lesson(3, "09:40", "10:25")]
        let moved = plan(due: "12:00", minutes: 220, tier: .timeSensitive, settings(), lessons)   // 08:20
        #expect(moved.notifications.map(\.fireDate) == [F.at("2026-10-06", "09:30")] && moved.notifications[0].movedByQuietHours)
        #expect(plan(due: "12:00", minutes: 220, settings(on: nil), lessons).notifications.map(\.fireDate) == [F.at("2026-10-06", "08:20")])
        #expect(plan(due: "12:00", minutes: 220, settings(on: false), lessons).notifications[0].movedByQuietHours == false)
        // [start, end): the end itself is not quiet, the start is.
        #expect(plan(due: "12:00", minutes: 150, settings(), lessons).notifications[0].movedByQuietHours == false)
        #expect(plan(due: "12:00", minutes: 140, settings(), lessons).notifications.map(\.fireDate) == [F.at("2026-10-06", "10:25")])
    }

    /// Tasks and exams lose nothing: too late after the block (lessons without a break) → at its start.
    @Test func pastTheDeadlineATaskOrExamReminderComesAtTheStartOfTheBlock() {
        let block = [lesson(1, "08:00", "08:45"), lesson(2, "08:45", "09:30"), lesson(3, "09:30", "10:15")]
        let task = plan(due: "10:00", minutes: 30, settings(), block)
        #expect(task.notifications.map(\.fireDate) == [F.at("2026-10-06", "08:00")] && task.dropped.isEmpty)
        #expect(task.notifications[0].movedByQuietHours)
        let exam = ReminderPlanner.plan(F.input(now: F.at("2026-10-06", "00:30"), settings: settings(),
                                                rules: [F.rule(1, .exam, [.minutesBefore(20), .minutesBefore(40)])],
                                                exams: [F.exam(1, date: "2026-10-06", start: "10:00")], lessons: block))
        // Two offsets at the same instant are one reminder (existing rule).
        #expect(exam.notifications.map(\.fireDate) == [F.at("2026-10-06", "08:00")] && exam.dropped.map(\.reason) == [.duplicate])
        // Already past without quiet lessons: still dropped.
        #expect(plan(due: "10:00", minutes: 30, settings(on: nil), block).notifications.map(\.fireDate) == [F.at("2026-10-06", "09:30")])
        // The block starts inside quiet hours: the reminder's own time.
        let quiet = QuietHours(start: F.t("06:00"), end: F.t("08:10"))
        #expect(plan(due: "10:00", minutes: 30, settings(quiet: quiet), block).notifications.map(\.fireDate) == [F.at("2026-10-06", "09:30")])
    }

    /// Planned while the block is running: at its own time, unless it was delivered at the start before.
    @Test func duringTheBlockTheReminderComesAtItsOwnTimeOnce() {
        var input = F.input(now: F.at("2026-10-06", "08:20"), settings: settings(), rules: [F.rule(1, .todo, [.minutesBefore(30)])],
                            tasks: [F.task(1, due: .dateTime(F.d("2026-10-06"), F.t("10:00")), kind: .todo)],
                            lessons: [lesson(1, "08:00", "09:15"), lesson(2, "09:15", "10:15")])
        let late = ReminderPlanner.plan(input)
        #expect(late.notifications.map(\.fireDate) == [F.at("2026-10-06", "09:30")])
        input.deliveredEarly = [late.notifications[0].id]
        let again = ReminderPlanner.plan(input)
        #expect(again.notifications.isEmpty && again.dropped.isEmpty)
    }

    @Test func followUpsAreNotLostEither() {
        func fires(followUp minutes: Int, lessons: [ResolvedLesson]) -> [Date] {
            ReminderPlanner.plan(F.input(now: F.at("2026-10-06", "00:30"), settings: settings(),
                                         rules: [F.rule(1, .todo, [.minutesBefore(180)], followUp: .afterMinutes(minutes))],
                                         tasks: [F.task(1, due: .dateTime(F.d("2026-10-06"), F.t("10:00")), kind: .todo)],
                                         lessons: lessons)).notifications.map(\.fireDate)
        }
        // Primary 07:00; follow-up 09:00 in 08:00–10:15.
        let block = [lesson(1, "08:00", "09:15"), lesson(2, "09:15", "10:15")]
        #expect(fires(followUp: 120, lessons: block) == [F.at("2026-10-06", "07:00"), F.at("2026-10-06", "08:00")])
        // Both in one block: one reminder at its start.
        #expect(fires(followUp: 60, lessons: [lesson(1, "06:50", "10:15")]) == [F.at("2026-10-06", "06:50")])
    }

    @Test func cancelledLessonsAreNotQuiet() {
        let result = plan(due: "12:00", minutes: 220, settings(), [lesson(1, "08:00", "08:45", status: .cancelled)])
        #expect(result.notifications.map(\.fireDate) == [F.at("2026-10-06", "08:20")])
    }

    @Test func quietHoursAndLessonsChain() {
        let quiet = QuietHours(start: F.t("06:00"), end: F.t("08:10"))
        let result = plan(due: "12:00", minutes: 300, settings(quiet: quiet), [lesson(1, "08:00", "08:45")])   // 07:00 → 08:10 → 08:45
        #expect(result.notifications.map(\.fireDate) == [F.at("2026-10-06", "08:45")])
    }

    @Test func loudAlarmsStillRing() {
        let result = plan(due: "12:00", minutes: 220, tier: .alarm, settings(alarms: F.alarmsOn), [lesson(1, "08:00", "08:45")])
        #expect(result.alarms.map(\.fireDate) == [F.at("2026-10-06", "08:20")])
    }

    /// 25 Oct 2026: 03:00 → 02:00 in Bratislava. A lesson 01:30–03:30 lasts three hours.
    @Test func aLessonOverTheClockChangeIsQuietToItsEnd() {
        let night = lesson(1, "01:30", "03:30", date: "2026-10-25")
        #expect(LessonIntervals.merged([night])[0].duration == 3 * 3600)
        let result = plan(due: "08:00", minutes: 5 * 60 + 30, settings(), [night], date: "2026-10-25")   // 02:30, second time
        #expect(result.notifications.map(\.fireDate) == [F.at("2026-10-25", "03:30")])
    }

    @Test func aLessonReminderDuringThePreviousLesson() {
        let rules = [F.rule(1, .lesson, [.minutesBefore(15)])]
        func fires(_ next: ResolvedLesson) -> ReminderPlan {
            ReminderPlanner.plan(F.input(now: F.at("2026-10-06", "07:50"), settings: settings(), rules: rules,
                                         lessons: [lesson(1, "08:00", "08:45"), next]))
        }
        // A break in between: the reminder comes when the break starts.
        #expect(fires(lesson(2, "08:55", "09:40")).notifications.map(\.fireDate) == [F.at("2026-10-06", "08:45")])
        // Back to back there is no moment left before it starts.
        let none = fires(lesson(2, "08:45", "09:30"))
        #expect(none.notifications.isEmpty && none.dropped.map(\.reason) == [.quietHoursAfterDue])
    }

    @Test func intervalsMergeEveryLiveTimetable() {
        typealias A = AbsenceFixture
        var db = A.database()
        db.subjects.append(Subject(id: SyncFixture.id(40), meta: Fixture.meta(), timetableID: A.other, name: "Club", color: .black))
        db.lessons.append(A.lesson(SyncFixture.id(41), SyncFixture.id(40), .monday, "09:00", "10:00", nil, timetable: A.other))
        func intervals(_ db: TabulaDatabase) -> [DateInterval] {
            LessonIntervals.merged(resolvers: ScheduleResolver.all(database: db, context: A.context),
                                   in: DateInterval(start: A.at("2026-10-05", "00:00"), end: A.at("2026-10-06", "00:00")))
        }
        // 08:00–09:30, 09:00–10:00 and 10:00–11:30 are one interval.
        #expect(intervals(db) == [DateInterval(start: A.at("2026-10-05", "08:00"), end: A.at("2026-10-05", "11:30"))])
        db.timetables[1].meta.isDeleted = true
        #expect(intervals(db).count == 2)
    }

    /// STUDENT_TOOLS §1: during a break no lesson and no pack-tonight reminder fires; homework still does.
    @Test func breaksSilenceLessonAndPackReminders() {
        typealias A = AbsenceFixture
        var db = A.database()
        for index in db.lessons.indices { db.lessons[index].bringList = ["book"] }
        let homework = F.task(1, due: .dateTime(F.d("2026-10-06"), F.t("18:00")))
        let rules = [F.rule(1, .lesson, [.minutesBefore(10)]), F.rule(2, .packTonight, [.daysBefore(1, at: F.t("19:00"))]),
                     F.rule(3, .homework, [.minutesBefore(60)])]
        func plan(_ db: TabulaDatabase) -> [PlannedNotification] {
            let now = A.at("2026-10-04", "12:00")   // Sunday
            let lessons = ScheduleResolver.all(database: db, context: A.context)
                .flatMap { $0.occurrences(in: DateInterval(start: now, end: now.addingTimeInterval(7 * 86_400))) }
            return ReminderPlanner.plan(F.input(now: now, context: A.context, rules: rules, tasks: [homework], lessons: lessons,
                                                packTonight: PackTonightDay.days(from: lessons), horizonDays: 7)).notifications
        }
        #expect(plan(db).filter { !$0.source.isCompletable }.count == 4 + 3)
        db.breaks = [CalendarBreak(id: SyncFixture.id(60), meta: Fixture.meta(), name: "Autumn break",
                                   range: LocalDateRange(start: F.d("2026-10-05"), end: F.d("2026-10-09")), kind: .holiday)]
        #expect(plan(db).map(\.source) == [.task(homework.id)])
    }
}

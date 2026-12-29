package sk.simondev.tabula.core.reminders

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.LessonIntervals
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.sync.SyncFixture
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.core.reminders.PlannerFixture as F
import sk.simondev.tabula.core.schedule.AbsenceFixture as A

/** With "Quiet During Lessons" reminders wait for the lesson's end; and nothing about lessons comes in a break. */
class QuietDuringLessonsTests {
    private val maths = F.subject(1, "Math")
    private val day = "2026-10-06"

    private fun settings(on: Boolean? = true, quiet: QuietHours? = null, alarms: AlarmPolicy = AlarmPolicy()) =
        F.settings(quiet = quiet, alarms = alarms).copy(quietDuringLessons = on)

    private fun lesson(
        n: Int, start: String, end: String, date: String = day, status: ResolvedLesson.Status = ResolvedLesson.Status.scheduled,
    ) = F.lesson(n, date, start, end, maths, status = status)

    /** A to-do at [due], reminded [minutes] before, planned at 00:30 of that day. */
    private fun plan(
        due: String, minutes: Int, settings: AppSettings, lessons: List<ResolvedLesson>, tier: DeliveryTier = DeliveryTier.standard, date: String = day,
    ) = ReminderPlanner.plan(F.input(
        now = F.at(date, "00:30"), settings = settings, rules = listOf(F.rule(1, ReminderTarget.todo, listOf(ReminderOffset.MinutesBefore(minutes)), tier)),
        tasks = listOf(F.task(1, TaskDue.DateTime(F.d(date), F.t(due)), TaskKind.todo)), lessons = lessons,
    ))

    private val ReminderPlan.fires get() = notifications.map { it.fireDate }

    @Test fun remindersWaitForTheEndOfBackToBackLessons() {
        val lessons = listOf(lesson(1, "08:00", "08:45"), lesson(2, "08:45", "09:30"), lesson(3, "09:40", "10:25"))
        val moved = plan("12:00", 220, settings(), lessons, DeliveryTier.timeSensitive) // 08:20
        expect(moved.fires == listOf(F.at(day, "09:30")) && moved.notifications[0].movedByQuietHours)
        plan("12:00", 220, settings(on = null), lessons).fires shouldBe listOf(F.at(day, "08:20"))
        plan("12:00", 220, settings(on = false), lessons).notifications[0].movedByQuietHours shouldBe false
        // [start, end): the end itself is not quiet, the start is.
        plan("12:00", 150, settings(), lessons).notifications[0].movedByQuietHours shouldBe false
        plan("12:00", 140, settings(), lessons).fires shouldBe listOf(F.at(day, "10:25"))
    }

    /** Tasks and exams lose nothing: too late after the block (lessons without a break) → at its start. */
    @Test fun pastTheDeadlineATaskOrExamReminderComesAtTheStartOfTheBlock() {
        val block = listOf(lesson(1, "08:00", "08:45"), lesson(2, "08:45", "09:30"), lesson(3, "09:30", "10:15"))
        val task = plan("10:00", 30, settings(), block)
        expect(task.fires == listOf(F.at(day, "08:00")) && task.dropped.isEmpty() && task.notifications[0].movedByQuietHours)
        val exam = ReminderPlanner.plan(F.input(
            now = F.at(day, "00:30"), settings = settings(),
            rules = listOf(F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(20), ReminderOffset.MinutesBefore(40)))),
            exams = listOf(F.exam(1, date = day, start = "10:00")), lessons = block,
        ))
        // Two offsets at the same instant are one reminder (existing rule).
        expect(exam.fires == listOf(F.at(day, "08:00")) && exam.dropped.map { it.reason } == listOf(DropReason.duplicate))
        plan("10:00", 30, settings(on = null), block).fires shouldBe listOf(F.at(day, "09:30"))
        // The block starts inside quiet hours: the reminder's own time.
        plan("10:00", 30, settings(quiet = QuietHours(F.t("06:00"), F.t("08:10"))), block).fires shouldBe listOf(F.at(day, "09:30"))
    }

    /** Planned while the block is running: at its own time, unless it was delivered at the start before. */
    @Test fun duringTheBlockTheReminderComesAtItsOwnTimeOnce() {
        val input = F.input(
            now = F.at(day, "08:20"), settings = settings(), rules = listOf(F.rule(1, ReminderTarget.todo, listOf(ReminderOffset.MinutesBefore(30)))),
            tasks = listOf(F.task(1, TaskDue.DateTime(F.d(day), F.t("10:00")), TaskKind.todo)),
            lessons = listOf(lesson(1, "08:00", "09:15"), lesson(2, "09:15", "10:15")),
        )
        val late = ReminderPlanner.plan(input)
        late.fires shouldBe listOf(F.at(day, "09:30"))
        val again = ReminderPlanner.plan(input.copy(deliveredEarly = setOf(late.notifications[0].id)))
        expect(again.notifications.isEmpty() && again.dropped.isEmpty())
    }

    @Test fun followUpsAreNotLostEither() {
        fun fires(followUp: Int, lessons: List<ResolvedLesson>) = ReminderPlanner.plan(F.input(
            now = F.at(day, "00:30"), settings = settings(),
            rules = listOf(F.rule(1, ReminderTarget.todo, listOf(ReminderOffset.MinutesBefore(180)), followUp = FollowUp.AfterMinutes(followUp))),
            tasks = listOf(F.task(1, TaskDue.DateTime(F.d(day), F.t("10:00")), TaskKind.todo)), lessons = lessons,
        )).fires
        // Primary 07:00; follow-up 09:00 in 08:00–10:15.
        fires(120, listOf(lesson(1, "08:00", "09:15"), lesson(2, "09:15", "10:15"))) shouldBe listOf(F.at(day, "07:00"), F.at(day, "08:00"))
        // Both in one block: one reminder at its start.
        fires(60, listOf(lesson(1, "06:50", "10:15"))) shouldBe listOf(F.at(day, "06:50"))
    }

    @Test fun cancelledLessonsAreNotQuiet() {
        plan("12:00", 220, settings(), listOf(lesson(1, "08:00", "08:45", status = ResolvedLesson.Status.cancelled))).fires shouldBe
            listOf(F.at(day, "08:20"))
    }

    @Test fun quietHoursAndLessonsChain() {
        val quiet = QuietHours(F.t("06:00"), F.t("08:10"))
        plan("12:00", 300, settings(quiet = quiet), listOf(lesson(1, "08:00", "08:45"))).fires shouldBe listOf(F.at(day, "08:45")) // 07:00 → 08:10 → 08:45
    }

    @Test fun loudAlarmsStillRing() {
        plan("12:00", 220, settings(alarms = F.alarmsOn), listOf(lesson(1, "08:00", "08:45")), DeliveryTier.alarm).alarms.map { it.fireDate } shouldBe
            listOf(F.at(day, "08:20"))
    }

    /** 25 Oct 2026: 03:00 → 02:00 in Bratislava. A lesson 01:30–03:30 lasts three hours. */
    @Test fun aLessonOverTheClockChangeIsQuietToItsEnd() {
        val night = lesson(1, "01:30", "03:30", date = "2026-10-25")
        LessonIntervals.merged(listOf(night))[0].duration shouldBe 3.0 * 3600
        plan("08:00", 5 * 60 + 30, settings(), listOf(night), date = "2026-10-25").fires shouldBe listOf(F.at("2026-10-25", "03:30")) // 02:30, second time
    }

    @Test fun aLessonReminderDuringThePreviousLesson() {
        val rules = listOf(F.rule(1, ReminderTarget.lesson, listOf(ReminderOffset.MinutesBefore(15))))
        fun plan(next: ResolvedLesson) =
            ReminderPlanner.plan(F.input(now = F.at(day, "07:50"), settings = settings(), rules = rules, lessons = listOf(lesson(1, "08:00", "08:45"), next)))
        // A break in between: the reminder comes when the break starts.
        plan(lesson(2, "08:55", "09:40")).fires shouldBe listOf(F.at(day, "08:45"))
        // Back to back there is no moment left before it starts.
        val none = plan(lesson(2, "08:45", "09:30"))
        expect(none.notifications.isEmpty() && none.dropped.map { it.reason } == listOf(DropReason.quietHoursAfterDue))
    }

    @Test fun intervalsMergeEveryLiveTimetable() {
        val base = A.database()
        val db = base.copy(
            subjects = base.subjects + Subject(SyncFixture.id(40), Fixture.meta(), A.other, "Club", color = ColorValue.black),
            lessons = base.lessons + A.lesson(SyncFixture.id(41), SyncFixture.id(40), Weekday.monday, "09:00", "10:00", null, timetable = A.other),
        )
        fun intervals(db: TabulaDatabase) =
            LessonIntervals.merged(ScheduleResolver.all(db, A.context), DateInterval(A.at("2026-10-05", "00:00"), A.at("2026-10-06", "00:00")))
        // 08:00–09:30, 09:00–10:00 and 10:00–11:30 are one interval.
        intervals(db) shouldBe listOf(DateInterval(A.at("2026-10-05", "08:00"), A.at("2026-10-05", "11:30")))
        intervals(db.copy(timetables = db.timetables.with(1) { copy(meta = meta.copy(isDeleted = true)) })).size shouldBe 2
    }

    /** During a break no lesson and no pack-tonight reminder fires; homework still does. */
    @Test fun breaksSilenceLessonAndPackReminders() {
        val base = A.database()
        val db = base.copy(lessons = base.lessons.map { it.copy(bringList = listOf("book")) })
        val homework = F.task(1, TaskDue.DateTime(F.d(day), F.t("18:00")))
        val rules = listOf(
            F.rule(1, ReminderTarget.lesson, listOf(ReminderOffset.MinutesBefore(10))),
            F.rule(2, ReminderTarget.packTonight, listOf(ReminderOffset.DaysBefore(1, F.t("19:00")))),
            F.rule(3, ReminderTarget.homework, listOf(ReminderOffset.MinutesBefore(60))),
        )
        fun plan(db: TabulaDatabase): List<PlannedNotification> {
            val now = A.at("2026-10-04", "12:00") // Sunday
            val lessons = ScheduleResolver.all(db, A.context).flatMap { it.occurrences(DateInterval(now, now.plusSeconds(7 * 86_400L))) }
            return ReminderPlanner.plan(F.input(
                now = now, context = A.context, rules = rules, tasks = listOf(homework), lessons = lessons, packTonight = PackTonightDay.days(lessons),
                horizonDays = 7,
            )).notifications
        }
        plan(db).count { !it.source.isCompletable } shouldBe 4 + 3
        val holiday = CalendarBreak(
            SyncFixture.id(60), Fixture.meta(), name = "Autumn break", range = LocalDateRange(F.d("2026-10-05"), F.d("2026-10-09")), kind = BreakKind.holiday,
        )
        plan(db.copy(breaks = listOf(holiday))).map { it.source } shouldBe listOf(ReminderSource.Task(homework.id))
    }
}

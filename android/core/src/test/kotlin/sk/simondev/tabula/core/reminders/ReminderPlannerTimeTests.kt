package sk.simondev.tabula.core.reminders

import java.time.Instant
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.PlannerFixture as F
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.support.*

/** DST weekends, time-zone changes, horizon and re-plan date. */
class ReminderPlannerTimeTests {
    /** [dayBefore], [morningOf]: expected UTC instants of "1 day before at 19:00" and "morning of at 07:00". */
    private data class DSTCase(
        val zone: String, val now: Instant, val examDate: String, val examStart: String, val dayBefore: Instant, val morningOf: Instant,
    )
    private val dstCases: List<DSTCase> = listOf(
        // Europe/Bratislava fall-back 2026-10-25 03:00 CEST → 02:00 CET.
        DSTCase("Europe/Bratislava", Fixture.utc("2026-10-20", "10:00"), "2026-10-25", "10:00",
                Fixture.utc("2026-10-24", "17:00"), Fixture.utc("2026-10-25", "06:00")),
        DSTCase("Europe/Bratislava", Fixture.utc("2026-10-20", "10:00"), "2026-10-26", "08:00",
                Fixture.utc("2026-10-25", "18:00"), Fixture.utc("2026-10-26", "06:00")),
        // Europe/Bratislava spring-forward 2027-03-28 02:00 CET → 03:00 CEST.
        DSTCase("Europe/Bratislava", Fixture.utc("2027-03-22", "10:00"), "2027-03-28", "09:00",
                Fixture.utc("2027-03-27", "18:00"), Fixture.utc("2027-03-28", "05:00")),
        DSTCase("Europe/Bratislava", Fixture.utc("2027-03-22", "10:00"), "2027-03-29", "08:00",
                Fixture.utc("2027-03-28", "17:00"), Fixture.utc("2027-03-29", "05:00")),
        // America/New_York fall-back 2026-11-01 02:00 EDT → 01:00 EST.
        DSTCase("America/New_York", Fixture.utc("2026-10-26", "12:00"), "2026-11-01", "10:00",
                Fixture.utc("2026-10-31", "23:00"), Fixture.utc("2026-11-01", "12:00")),
        DSTCase("America/New_York", Fixture.utc("2026-10-26", "12:00"), "2026-11-02", "08:00",
                Fixture.utc("2026-11-02", "00:00"), Fixture.utc("2026-11-02", "12:00")),
        // America/New_York spring-forward 2027-03-14 02:00 EST → 03:00 EDT.
        DSTCase("America/New_York", Fixture.utc("2027-03-08", "12:00"), "2027-03-14", "10:00",
                Fixture.utc("2027-03-14", "00:00"), Fixture.utc("2027-03-14", "11:00")),
        DSTCase("America/New_York", Fixture.utc("2027-03-08", "12:00"), "2027-03-15", "08:00",
                Fixture.utc("2027-03-14", "23:00"), Fixture.utc("2027-03-15", "11:00")))

    @Test fun dayBeforeAndMorningOfAcrossDST() {
        for (dst in dstCases) dayBeforeAndMorningOfAcrossDST(dst)
    }

    private fun dayBeforeAndMorningOfAcrossDST(dst: DSTCase) {
        val context = CalendarContext(timeZone = Fixture.zone(dst.zone), firstWeekday = Weekday.monday)
        val rule = F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.DaysBefore(1, at = F.t("19:00")), ReminderOffset.DaysBefore(0, at = F.t("07:00"))))
        val plan = ReminderPlanner.plan(F.input(now = dst.now, context = context, rules = listOf(rule),
                                                exams = listOf(F.exam(1, date = dst.examDate, start = dst.examStart))))
        plan.notifications.map { it.fireDate } shouldBe listOf(dst.dayBefore, dst.morningOf)
        // The wall clock is preserved even though the UTC offset changed in between.
        plan.notifications.map { context.local(from = it.fireDate).time } shouldBe listOf(F.t("19:00"), F.t("07:00"))
        plan.notifications.map { it.localFireTime.time } shouldBe listOf(F.t("19:00"), F.t("07:00"))
        expect(plan.dropped.isEmpty())
    }

    @Test fun nonexistentLocalTimeShiftsForward() {
        // "1 day before at 02:30" lands on the spring-forward Sunday, where 02:30 does not exist.
        val rule = F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.DaysBefore(1, at = F.t("02:30"))))
        val bratislava = ReminderPlanner.plan(F.input(now = Fixture.utc("2027-03-22", "10:00"), rules = listOf(rule),
                                                      exams = listOf(F.exam(1, date = "2027-03-29", start = "08:00"))))
        val note = bratislava.notifications.first()
        note.fireDate shouldBe Fixture.utc("2027-03-28", "01:30")
        note.localFireTime shouldBe LocalDateTime(date = F.d("2027-03-28"), time = F.t("03:30"))
        val newYork = ReminderPlanner.plan(F.input(now = Fixture.utc("2027-03-08", "12:00"), context = F.newYork, rules = listOf(rule),
                                                   exams = listOf(F.exam(1, date = "2027-03-15", start = "08:00"))))
        newYork.notifications.map { it.fireDate } shouldBe listOf(Fixture.utc("2027-03-14", "07:30"))
        newYork.notifications.map { it.localFireTime.time } shouldBe listOf(F.t("03:30"))
    }

    @Test fun ambiguousLocalTimeTakesTheEarlierInstant() {
        val rule = F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.DaysBefore(1, at = F.t("01:30"))))
        val plan = ReminderPlanner.plan(F.input(now = Fixture.utc("2026-10-26", "12:00"), context = F.newYork, rules = listOf(rule),
                                                exams = listOf(F.exam(1, date = "2026-11-02", start = "08:00"))))
        expect(plan.notifications.map { it.fireDate } == listOf(Fixture.utc("2026-11-01", "05:30")), "01:30 EDT, not 01:30 EST")
    }

    @Test fun minutesBeforeIsElapsedTimeAcrossDST() {
        // Exam 2026-10-25 08:00 CET (07:00Z); 600 min earlier = 21:00Z = 23:00 CEST (not 22:00 wall clock).
        val rule = F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(600)))
        val plan = ReminderPlanner.plan(F.input(now = Fixture.utc("2026-10-20", "10:00"), rules = listOf(rule),
                                                exams = listOf(F.exam(1, date = "2026-10-25", start = "08:00"))))
        plan.notifications.map { it.fireDate } shouldBe listOf(Fixture.utc("2026-10-24", "21:00"))
        plan.notifications.map { it.localFireTime.time } shouldBe listOf(F.t("23:00"))
    }

    @Test fun timeZoneChangeKeepsIDsAndRemapsInstants() {
        val rules = listOf(F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.DaysBefore(1, at = F.t("19:00")), ReminderOffset.MinutesBefore(45))),
                     F.rule(2, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(0, at = F.t("07:00"))), followUp = FollowUp.AfterMinutes(30)))
        val tasks = listOf(F.task(1, due = TaskDue.DateTime(F.d("2026-10-10"), F.t("12:00"))), F.task(2, due = TaskDue.Date(F.d("2026-10-11"))))
        val exams = listOf(F.exam(1, date = "2026-10-09", start = "09:00"), F.exam(2, date = "2026-10-12"))
        val now = Fixture.utc("2026-10-06", "00:00")
        val home = ReminderPlanner.plan(F.input(now = now, context = F.bratislava, rules = rules, tasks = tasks, exams = exams))
        val away = ReminderPlanner.plan(F.input(now = now, context = F.newYork, rules = rules, tasks = tasks, exams = exams))
        home.notifications.size shouldBe 8 // 2 per item (offsets or primary + follow-up)
        home.notifications.map { it.id } shouldBe away.notifications.map { it.id }
        for ((a, b) in home.notifications.zip(away.notifications)) {
            a.localFireTime shouldBe b.localFireTime
            expect(b.fireDate == a.fireDate.plusSeconds(6 * 3600), "CEST (UTC+2) → EDT (UTC−4)")
            a.content shouldBe b.content
        }
        val diff = ReminderPlanDiff.diff(old = home, new = away)
        expect(diff.notifications.unchanged.isEmpty())
        diff.notifications.changed shouldBe home.notifications.map { it.id }.sorted()
        diff.notifications.toRemove shouldBe diff.notifications.changed
        diff.notifications.toAdd.map { it.id } shouldBe diff.notifications.changed
    }

    @Test fun horizonEndAndReplanDate() {
        val rule = F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(30)))
        val one = ReminderPlanner.plan(F.input(rules = listOf(rule), horizonDays = 1))
        one.horizonEnd shouldBe Fixture.utc("2026-10-07", "10:00")
        one.nextReplanDate shouldBe one.horizonEnd
        val zero = ReminderPlanner.plan(F.input(rules = listOf(rule), horizonDays = 0))
        expect(zero.horizonEnd == one.horizonEnd, "horizon is at least one day")
        val three = ReminderPlanner.plan(F.input(rules = listOf(rule), exams = listOf(F.exam(1, date = "2026-10-09", start = "10:00")),
                                                 horizonDays = 3))
        three.horizonEnd shouldBe Fixture.utc("2026-10-09", "10:00")
        expect(three.notifications.size == 1, "09:30 local = 07:30Z is inside the horizon")
        expect(three.nextReplanDate == Fixture.utc("2026-10-08", "10:00"), "horizon end − 1 day beats the 07:30Z fire")
        // Horizon end across the fall-back night: same wall-clock time, 25 h later on that day.
        val dst = ReminderPlanner.plan(F.input(now = Fixture.utc("2026-10-20", "10:00"), rules = listOf(rule), horizonDays = 7))
        dst.horizonEnd shouldBe Fixture.utc("2026-10-27", "11:00")
    }

    @Test fun nowIsExclusive() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, at = F.t("17:00"))))
        val task = F.task(1, due = TaskDue.DateTime(F.d("2026-10-08"), F.t("08:00")))
        val atFire = ReminderPlanner.plan(F.input(now = Fixture.utc("2026-10-07", "15:00"), rules = listOf(rule), tasks = listOf(task)))
        expect(atFire.notifications.isEmpty())
        val justBefore = ReminderPlanner.plan(F.input(now = Fixture.utc("2026-10-07", "14:59"), rules = listOf(rule), tasks = listOf(task)))
        justBefore.notifications.size shouldBe 1
    }

    @Test fun secondsOfNowDoNotLeakIntoFireDates() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.MinutesBefore(15)))
        val plan = ReminderPlanner.plan(F.input(now = Fixture.utc("2026-10-06", "10:00", seconds = 37), rules = listOf(rule),
                                                tasks = listOf(F.task(1, due = TaskDue.DateTime(F.d("2026-10-07"), F.t("08:00"))))))
        plan.notifications.map { it.fireDate } shouldBe listOf(Fixture.utc("2026-10-07", "05:45"))
    }
}

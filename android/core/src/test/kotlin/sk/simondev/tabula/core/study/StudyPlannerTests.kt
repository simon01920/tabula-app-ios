package sk.simondev.tabula.core.study

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.PlannerFixture
import sk.simondev.tabula.core.reminders.ReminderPlanner
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.SyncFixture
import sk.simondev.tabula.core.model.StudentToolsModelTests.Companion as M
import sk.simondev.tabula.core.schedule.AbsenceFixture as F

/** Math seminar Mon 08:00–09:30 and lecture Mon 10:00–11:30, Physics Tue 08:00–09:00, Chemistry Wed 08:00–09:30. */
class StudyPlannerTests {
    private fun now(date: String, time: String = "07:00") = LocalDateTime(date(date), time(time))
    private fun days(exam: Exam, today: String, db: TabulaDatabase = F.database()) =
        StudyPlanner.days(exam, db, ScheduleResolver.all(db, F.context), date(today))
    private fun exam(on: String) = M.exam.copy(date = date(on))
    private fun slots(plan: StudyPlan) = plan.sessions.map { "${it.date.isoString} ${it.start.isoString}-${it.end.isoString}" }

    @Test fun freePeriodsFirstThenAfterSchool() {
        // Mon 5 Oct … Wed 7 Oct; Monday's gap 09:30–10:00 holds 25 minutes.
        val days = days(exam(on = "2026-10-08"), today = "2026-10-05")
        val plan = StudyPlanner.plan(listOf("A", " ", "B"), StudyPlanOptions(sessionCount = 4, minutes = 25), days, now("2026-10-05"))
        slots(plan) shouldBe listOf(
            "2026-10-05 09:30-09:55", "2026-10-05 15:00-15:25", "2026-10-06 15:00-15:25", "2026-10-07 15:00-15:25",
        )
        plan.sessions.map { it.topic } shouldBe listOf("A", "B", "A", "B") // dealt round robin, blank topics skipped
        expect(plan.unplacedCount == 0 && plan.capacity == 4)
    }

    @Test fun withoutFreePeriodsOnlyTheAfternoonIsUsed() {
        val days = days(exam(on = "2026-10-08"), today = "2026-10-05")
        val options = StudyPlanOptions(sessionCount = 5, minutes = 45) // the gap is too short
        val plan = StudyPlanner.plan(emptyList(), options, days, now("2026-10-05"))
        expect(plan.sessions.size == 3 && plan.unplacedCount == 2 && plan.capacity == 3) // too few days
        expect(plan.sessions.all { it.start == time("15:00") && it.topic == null })
        val none = StudyPlanner.plan(emptyList(), options.copy(usesAfterSchool = false), days, now("2026-10-05"))
        expect(none.sessions.isEmpty() && none.unplacedCount == 5 && none.capacity == 0)
        StudyPlanner.defaultSessionCount(emptyList(), 0) shouldBe 1
        StudyPlanner.defaultSessionCount(listOf("a", "b", ""), 9) shouldBe 2
        StudyPlanner.defaultSessionCount(emptyList(), 3) shouldBe 3
        StudyPlanner.defaultSessionCount(emptyList(), 30) shouldBe 5
    }

    @Test fun examTodayOrTomorrow() {
        days(exam(on = "2026-10-05"), today = "2026-10-05") shouldBe emptyList()
        days(exam(on = "2026-10-01"), today = "2026-10-05") shouldBe emptyList()
        val today = days(exam(on = "2026-10-06"), today = "2026-10-05")
        today.size shouldBe 1
        fun plan(time: String) = slots(StudyPlanner.plan(emptyList(), StudyPlanOptions(sessionCount = 1), today, now("2026-10-05", time)))
        plan("14:00") shouldBe listOf("2026-10-05 15:00-15:45")
        plan("16:02") shouldBe listOf("2026-10-05 16:05-16:50") // from now, on the next five minutes
        plan("19:15") shouldBe listOf("2026-10-05 19:15-20:00")
        plan("19:16") shouldBe emptyList() // latest end 20:00
    }

    @Test fun occupiedTimeIsSkipped() {
        val other = Exam(SyncFixture.id(2, 0x6F), Fixture.meta(), title = "Driving", date = date("2026-10-05"), start = time("15:30")) // no end: an hour
        val db = F.database().copy(
            exams = listOf(M.exam, other),
            tasks = listOf(
                M.session(1, other.id, due = "2026-10-05", end = "17:15"), // 16:30–17:15
                M.session(2, M.exam.id, due = "2026-10-05", end = "18:00"), // replaced by the new plan
                M.session(3, M.exam.id, due = "2026-10-06", end = "15:45", done = true), // stays
            ),
        )
        val target = exam(on = "2026-10-07")
        fun plan(db: TabulaDatabase) =
            slots(StudyPlanner.plan(emptyList(), StudyPlanOptions(sessionCount = 2), days(target, "2026-10-05", db), now("2026-10-05")))
        plan(db) shouldBe listOf("2026-10-05 17:15-18:00", "2026-10-06 15:45-16:30")
        // An exam without a time occupies nothing.
        plan(db.copy(exams = listOf(M.exam, other.copy(start = null)), tasks = emptyList())).first() shouldBe "2026-10-05 15:00-15:45"
    }

    @Test fun cancelledLessonsAndDaysOff() {
        // Physics on Tuesday is cancelled: a day off.
        val db = F.database().copy(
            overrides = listOf(
                ScheduleOverride(SyncFixture.id(5), Fixture.meta(), F.tt, date("2026-10-06"), OverrideChange.CancelLesson(F.physicsLesson)),
            ),
        )
        val days = days(exam(on = "2026-10-07"), "2026-10-06", db)
        days.map { it.lessons } shouldBe listOf(emptyList())
        val options = StudyPlanOptions(sessionCount = 1)
        StudyPlanner.plan(emptyList(), options, days, now("2026-10-06")).sessions shouldBe emptyList()
        slots(StudyPlanner.plan(emptyList(), options.copy(usesDaysOff = true), days, now("2026-10-06"))) shouldBe listOf("2026-10-06 10:00-10:45")
    }

    @Test fun spreadsEvenlyAndAlwaysUsesTheLastDay() {
        val start = date("2026-10-05")
        val days = (0 until 10).map { StudyDay(start.adding(days = it), listOf(MinuteSpan(480, 570), MinuteSpan(660, 720))) }
        fun offsets(count: Int) = StudyPlanner.plan(emptyList(), StudyPlanOptions(sessionCount = count), days, now("2026-10-05"))
            .sessions.map { start.days(to = it.date) }
        offsets(1) shouldBe listOf(9)
        offsets(2) shouldBe listOf(4, 9)
        offsets(5) shouldBe listOf(1, 3, 5, 7, 9)
        offsets(10) shouldBe (0 until 10).toList()
        offsets(12) shouldBe listOf(0, 1, 2, 3, 4, 4, 5, 6, 7, 8, 9, 9)
    }

    /** Whatever the input: inside the days, no overlap, at most two a day, a second one only when every day has one. */
    @Test fun randomPlansKeepTheRules() {
        val rng = TestRNG(0x57D7)
        val start = date("2026-10-05")
        repeat(400) {
            val days = (0 until rng.nextInt(0, 13)).map { offset ->
                var minute = 480
                val lessons = List(rng.nextInt(0, 7)) {
                    minute += rng.nextInt(1, 81)
                    MinuteSpan(minute, minute + 45).also { minute += 45 }
                }
                val busy = List(rng.nextInt(0, 4)) { rng.nextInt(480, 1301).let { from -> MinuteSpan(from, from + rng.nextInt(1, 121)) } }
                StudyDay(start.adding(days = offset), lessons, busy.sortedWith(compareBy({ it.start }, { it.end })))
            }
            val options = StudyPlanOptions(
                rng.nextInt(1, 21), StudyPlanOptions.minuteChoices.random(rng), rng.nextBoolean(), rng.nextBoolean(), rng.nextBoolean(),
            )
            val now = LocalDateTime(start, LocalTime.of(rng.nextInt(0, 1440))!!)
            val plan = StudyPlanner.plan(listOf("x"), options, days, now)
            plan shouldBe StudyPlanner.plan(listOf("x"), options, days, now)
            plan.sessions.size shouldBe minOf(options.sessionCount, plan.capacity)
            plan.sessions.size + plan.unplacedCount shouldBe options.sessionCount
            val perDay = plan.sessions.groupBy { it.date }
            expect(perDay.values.all { it.size <= 2 })
            for (session in plan.sessions) {
                val day = days.first { it.date == session.date }
                val from = session.start.minuteOfDay
                val to = session.end.minuteOfDay
                expect(to - from == options.minutes && session.end <= options.latestEnd)
                expect((day.lessons + day.busy).none { it.start < to && from < it.end })
                expect(session.date > now.date || session.start >= now.time)
            }
            for ((a, b) in plan.sessions.zipWithNext()) expect(a.date < b.date || a.end <= b.start)
            if (perDay.values.any { it.size == 2 }) {
                perDay.size shouldBe plan.capacity - days.count { StudyPlanner.plan(emptyList(), options, listOf(it), now).capacity == 2 }
            }
        }
    }

    @Test fun sessionIDsDeriveFromTheSlot() {
        val session = StudySession(date("2026-10-06"), time("15:00"), time("15:45"), "A")
        session.copy(topic = "B", end = time("16:00")).taskID(M.exam.id) shouldBe session.taskID(M.exam.id)
        expect(session.copy(start = time("15:05")).taskID(M.exam.id) != session.taskID(M.exam.id))
        expect(session.taskID(M.exam.id, attempt = 1) != session.taskID(M.exam.id))
        // Frozen derivation: a change would duplicate synced sessions.
        session.taskID(M.exam.id) shouldBe EntityID<TaskItem>(DerivedUUID.make("tabula.study.v1|${M.exam.id.uuidString}|2026-10-06|15:00"))
    }

    @Test fun aSessionBecomesATaskRemindedAtItsStart() {
        val session = StudySession(date("2026-10-06"), time("15:00"), time("15:45"))
        val task = session.task(SyncFixture.id(1), Fixture.meta(), M.exam)
        expect(task.title == "Algebra" && task.kind == TaskKind.study && task.examID == M.exam.id && task.durationMinutes == 45)
        expect(task.studyStart == session.start && task.subjectID == F.math && task.timetableID == F.tt)
        // Homework and to-do rules do not apply; the session's own reminder does.
        val rules = listOf(
            PlannerFixture.rule(1, ReminderTarget.homework, listOf(ReminderOffset.MinutesBefore(10))),
            PlannerFixture.rule(2, ReminderTarget.todo, listOf(ReminderOffset.MinutesBefore(5))),
        )
        val plan = ReminderPlanner.plan(PlannerFixture.input(now = F.at("2026-10-06", "08:00"), rules = rules, tasks = listOf(task)))
        plan.notifications.map { it.fireDate } shouldBe listOf(F.at("2026-10-06", "15:00"))
        expect(plan.notifications[0].target?.rawValue == "study" && plan.notifications[0].effectiveTier == DeliveryTier.standard)
        plan.notifications[0].content.body shouldBe
            LocalizedText("reminder.study.today", listOf(LocalizedArgument.Time(session.start), LocalizedArgument.Time(session.end)))
    }
}

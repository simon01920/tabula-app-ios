package sk.simondev.tabula.core.reminders

import java.time.Instant
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.PlannerFixture as F
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.support.*

/** The 64-pending cap (60 planned + 4 reserved), ordering and tie-breaks. */
class ReminderPlannerBudgetTests {
    /** 120 tasks, 10 per day from 2026-10-07, due every 30 min from 08:00; one reminder 30 min before each. */
    private fun manyTasks(count: Int = 120): List<TaskItem> = List(count) { index ->
        val time = LocalTime.of(8 * 60 + (index % 10) * 30)!!
        F.task(index + 1, due = TaskDue.DateTime(F.d("2026-10-07").adding(days = index / 10), time))
    }
    @Test fun capKeepsTheSoonestSixtyOfMoreThanAHundred() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.MinutesBefore(30)))
        val tasks = manyTasks()
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = tasks))
        plan.notifications.size shouldBe 60
        plan.notifications.map { it.source } shouldBe tasks.take(60).map { ReminderSource.Task(it.id) }
        expect(plan.isSaturated)
        plan.dropped.size shouldBe 60
        expect(plan.dropped.all { it.reason == DropReason.budget })
        plan.dropped.map { it.source } shouldBe tasks.takeLast(60).map { ReminderSource.Task(it.id) }
        plan.budgetDroppedCount shouldBe 60
        plan.saturationNotice shouldBe LocalizedText(key = "reminder.notice.saturated", args = listOf(LocalizedArgument.Integer(60)))
        val last = plan.notifications.last()
        expect(plan.nextReplanDate == last.fireDate, "re-plan when the window runs out")
        // Never silent: every candidate is either scheduled or listed.
        expect((plan.notifications.map { it.id } intersect plan.dropped.map { it.id }.toSet()).isEmpty())
    }

    @Test fun budgetCountsFollowUpsAndHonoursReserve() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.MinutesBefore(60)), followUp = FollowUp.AfterMinutes(30))
        val tasks = manyTasks(40) // 40 primaries + 40 follow-ups = 80 candidates
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = tasks))
        plan.notifications.size shouldBe 60
        plan.dropped.size shouldBe 20
        val small = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = tasks, budget = NotificationBudget(maxPending = 10, reserved = 3)))
        small.notifications.size shouldBe 7
        expect(small.isSaturated)
        val none = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = tasks, budget = NotificationBudget(maxPending = 4, reserved = 4)))
        expect(none.notifications.isEmpty())
        none.dropped.size shouldBe 80
        expect(none.isSaturated)
    }

    @Test fun exactlyAvailableIsNotSaturated() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.MinutesBefore(30)))
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = manyTasks(60)))
        plan.notifications.size shouldBe 60
        expect(!plan.isSaturated)
        expect(plan.dropped.isEmpty())
    }

    @Test fun tiesBreakByTierThenID() {
        val rules = listOf(F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.MinutesBefore(30))),
                     F.rule(2, ReminderTarget.assignment, listOf(ReminderOffset.MinutesBefore(30)), tier = DeliveryTier.timeSensitive))
        val due = TaskDue.DateTime(F.d("2026-10-08"), F.t("10:00"))
        val tasks = listOf(F.task(1, due = due), F.task(2, due = due), F.task(3, due = due, kind = TaskKind.assignment))
        val all = ReminderPlanner.plan(F.input(rules = rules, tasks = tasks))
        all.notifications.size shouldBe 3
        expect(all.notifications.firstOrNull()?.source == ReminderSource.Task(F.taskID(3)), "Time Sensitive first at the same instant")
        val standardIDs = all.notifications.drop(1).map { it.id }
        expect(standardIDs == standardIDs.sorted(), "same tier → ascending ID")

        val capped = ReminderPlanner.plan(F.input(rules = rules, tasks = tasks, budget = NotificationBudget(maxPending = 2, reserved = 0)))
        capped.notifications.map { it.id } shouldBe all.notifications.take(2).map { it.id }.toList()
        capped.dropped.map { it.id } shouldBe listOf(all.notifications[2].id)
        capped.dropped.map { it.reason } shouldBe listOf(DropReason.budget)
    }

    @Test fun soonestBeatsHigherTier() {
        val rules = listOf(F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.MinutesBefore(30))),
                     F.rule(2, ReminderTarget.assignment, listOf(ReminderOffset.MinutesBefore(30)), tier = DeliveryTier.timeSensitive))
        val tasks = listOf(F.task(1, due = TaskDue.DateTime(F.d("2026-10-08"), F.t("10:00"))),
                     F.task(2, due = TaskDue.DateTime(F.d("2026-10-08"), F.t("10:01")), kind = TaskKind.assignment))
        val plan = ReminderPlanner.plan(F.input(rules = rules, tasks = tasks, budget = NotificationBudget(maxPending = 1, reserved = 0)))
        plan.notifications.map { it.source } shouldBe listOf(ReminderSource.Task(F.taskID(1)))
        plan.dropped.map { it.source } shouldBe listOf(ReminderSource.Task(F.taskID(2)))
    }

    @Test fun alarmsDoNotUseTheNotificationBudget() {
        val alarmRule = F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(30)), tier = DeliveryTier.alarm)
        val homework = F.rule(2, ReminderTarget.homework, listOf(ReminderOffset.MinutesBefore(30)))
        val plan = ReminderPlanner.plan(F.input(
            settings = F.settings(alarms = F.alarmsOn), rules = listOf(alarmRule, homework), tasks = manyTasks(70),
            exams = listOf(F.exam(1, date = "2026-10-07", start = "07:00"))))
        plan.alarms.size shouldBe 1
        plan.notifications.size shouldBe 60
        plan.budgetDroppedCount shouldBe 10
    }

    @Test fun budgetDefaults() {
        NotificationBudget.iOSDefault shouldBe NotificationBudget(maxPending = 64, reserved = 4)
        NotificationBudget.iOSDefault.available shouldBe 60
        NotificationBudget(maxPending = 3, reserved = 5).available shouldBe 0
        NotificationBudget(maxPending = 10, reserved = -2).available shouldBe 10
    }
}

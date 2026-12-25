package sk.simondev.tabula.core.reminders

import java.time.Instant
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.PlannerFixture as F
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.support.*

/** ID stability across re-plans and `ReminderPlanDiff`. */
class ReminderPlanDiffTests {
    val rules = listOf(F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, at = F.t("17:00")), ReminderOffset.MinutesBefore(30)), followUp = FollowUp.AfterMinutes(20)),
                        F.rule(2, ReminderTarget.exam, listOf(ReminderOffset.DaysBefore(3, at = F.t("18:00"))), tier = DeliveryTier.timeSensitive))
    val base = F.task(1, due = TaskDue.DateTime(F.d("2026-10-09"), F.t("08:00")))

    @Test fun idsAreStableAcrossUnrelatedChanges() {
        val before = ReminderPlanner.plan(F.input(rules = rules, tasks = listOf(base)))
        val after = ReminderPlanner.plan(F.input(
            now = Fixture.now.plusSeconds(3600), // planned an hour later
            settings = F.settings(timeSensitive = TimeSensitivePolicy(isEnabled = true, maxLeadMinutes = 30)),
            rules = rules.reversed(),
            tasks = listOf(F.task(9, due = TaskDue.DateTime(F.d("2026-10-08"), F.t("09:00"))), base,
                    F.task(10, due = TaskDue.Date(F.d("2026-10-10")))),
            exams = listOf(F.exam(1, date = "2026-10-12", start = "08:00")),
            lessons = listOf(F.lesson(1, date = "2026-10-08", start = "08:00", end = "08:45", subject = F.subject(1, "Bio")))))
        val mine = after.plannerNotifications(ReminderSource.Task(base.id))
        before.notifications.size shouldBe 4
        mine shouldBe before.notifications
        val diff = ReminderPlanDiff.diff(old = before, new = after)
        diff.notifications.unchanged.toSet() shouldBe before.notifications.map { it.id }.toSet()
        expect(diff.notifications.toRemove.isEmpty())
        expect(diff.notifications.changed.isEmpty())
        diff.notifications.toAdd.size shouldBe (after.notifications.size - 4)
    }

    @Test fun idsDependOnRuleOffsetSourceAndWallClock() {
        val plan = ReminderPlanner.plan(F.input(rules = rules, tasks = listOf(base)))
        val ids = plan.notifications.map { it.id }
        ids.toSet().size shouldBe ids.size
        // Moving the due date changes the wall-clock keys and therefore every ID.
        val moved = F.task(1, due = TaskDue.DateTime(F.d("2026-10-10"), F.t("08:00")))
        val movedIDs = ReminderPlanner.plan(F.input(rules = rules, tasks = listOf(moved))).notifications.map { it.id }
        expect(movedIDs.none { it in ids })
        // A different time on the same day keeps the daysBefore ID (same nominal 17:00) but not the minutesBefore one.
        val later = F.task(1, due = TaskDue.DateTime(F.d("2026-10-09"), F.t("09:00")))
        val laterPlan = ReminderPlanner.plan(F.input(rules = rules, tasks = listOf(later)))
        val shared = laterPlan.notifications.map { it.id }.toSet() intersect ids.toSet()
        expect(shared.size == 2, "17:00 primary and its follow-up")
    }

    @Test fun diffFromNothingAddsEverything() {
        val plan = ReminderPlanner.plan(F.input(settings = F.settings(alarms = F.alarmsOn),
                                                rules = rules + listOf(F.rule(3, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(60)), tier = DeliveryTier.alarm)),
                                                tasks = listOf(base), exams = listOf(F.exam(1, date = "2026-10-12", start = "08:00"))))
        val diff = ReminderPlanDiff.diff(old = null, new = plan)
        diff.notifications.toAdd.map { it.id } shouldBe plan.notifications.map { it.id }.sorted()
        diff.alarms.toAdd shouldBe plan.alarms
        expect(diff.notifications.toRemove.isEmpty())
        expect(diff.alarms.toRemove.isEmpty())
        expect(!diff.isEmpty)
        expect(ReminderPlanDiff.diff(old = plan, new = plan).isEmpty)
        ReminderPlanDiff.diff(old = plan, new = plan).notifications.unchanged.size shouldBe plan.notifications.size
    }

    @Test fun diffAddsRemovesAndReplaces() {
        val t2 = F.task(2, due = TaskDue.DateTime(F.d("2026-10-10"), F.t("08:00")))
        val old = ReminderPlanner.plan(F.input(rules = rules, tasks = listOf(base, t2)))
        val renamed = F.task(1, due = TaskDue.DateTime(F.d("2026-10-09"), F.t("08:00")), title = "Renamed")
        val t3 = F.task(3, due = TaskDue.DateTime(F.d("2026-10-11"), F.t("08:00")))
        val new = ReminderPlanner.plan(F.input(rules = rules, tasks = listOf(renamed, F.task(2, due = t2.due, completed = true), t3)))
        val diff = ReminderPlanDiff.diff(old = old, new = new).notifications
        val baseIDs = old.plannerNotifications(ReminderSource.Task(base.id)).map { it.id }
        val t2IDs = old.plannerNotifications(ReminderSource.Task(t2.id)).map { it.id }
        val t3IDs = new.plannerNotifications(ReminderSource.Task(t3.id)).map { it.id }
        expect(diff.changed == baseIDs.sorted(), "same IDs, new title")
        diff.toRemove shouldBe (t2IDs + baseIDs).sorted()
        diff.toAdd.map { it.id } shouldBe (t3IDs + baseIDs).sorted()
        expect(diff.unchanged.isEmpty())
        val replacement = diff.toAdd.firstOrNull { it.source == ReminderSource.Task(base.id) }!!
        replacement.content.title.args shouldBe listOf(LocalizedArgument.Text("Renamed"))
    }

    @Test fun alarmDiffUsesReminderIDs() {
        val settings = F.settings(alarms = F.alarmsOn)
        val rule = F.rule(3, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(60)), tier = DeliveryTier.alarm)
        val a = ReminderPlanner.plan(F.input(settings = settings, rules = listOf(rule), exams = listOf(F.exam(1, date = "2026-10-12", start = "08:00"))))
        val b = ReminderPlanner.plan(F.input(settings = settings, rules = listOf(rule), exams = listOf(F.exam(1, date = "2026-10-12", start = "09:00"))))
        val diff = ReminderPlanDiff.diff(old = a, new = b).alarms
        diff.toRemove shouldBe a.alarms.map { it.id }
        diff.toAdd shouldBe b.alarms
        expect(a.alarms.firstOrNull()?.alarmID != b.alarms.firstOrNull()?.alarmID)
    }

    @Test fun reconcilingAgainstPendingIdentifiers() {
        val plan = ReminderPlanner.plan(F.input(rules = rules, tasks = listOf(base)))
        val ids = plan.notifications.map { it.id.rawValue }
        val stale = "rem.0123456789abcdef"
        val pending = listOf(ids[0], ids[2], stale, "snooze-123", "rem.XYZ")
        val diff = ReminderDiff.reconciling(pending = pending, new = plan.notifications)
        expect(diff.toRemove == listOf(ReminderID(stale)), "foreign identifiers are left alone")
        diff.unchanged shouldBe listOf(ids[0], ids[2]).map(::ReminderID).sorted()
        diff.toAdd.map { it.id.rawValue }.toSet() shouldBe setOf(ids[1], ids[3]).toSet()
        expect(diff.changed.isEmpty())
    }

    @Test fun diffToleratesDuplicateIDsOnInput() {
        val plan = ReminderPlanner.plan(F.input(rules = rules, tasks = listOf(base)))
        val doubled = plan.notifications + plan.notifications
        val diff = ReminderDiff.between(old = doubled, new = plan.notifications)
        diff.unchanged.size shouldBe plan.notifications.size
        expect(diff.isEmpty)
    }
}

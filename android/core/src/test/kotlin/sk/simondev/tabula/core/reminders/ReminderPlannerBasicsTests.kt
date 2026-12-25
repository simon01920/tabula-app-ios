package sk.simondev.tabula.core.reminders

import java.time.Instant
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.PlannerFixture as F
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.support.*

/** Items, rules, overrides and content. Now = 2026-10-06 10:00Z = 12:00 CEST (Tuesday), Bratislava. */
class ReminderPlannerBasicsTests {
    @Test fun emptyInputPlansNothing() {
        val plan = ReminderPlanner.plan(F.input(rules = emptyList()))
        expect(plan.notifications.isEmpty())
        expect(plan.alarms.isEmpty())
        expect(plan.dropped.isEmpty())
        expect(!plan.isSaturated)
        expect(!plan.isAlarmSaturated)
        plan.saturationNotice shouldBe null
        plan.alarmOverflowNotice shouldBe null
        plan.generatedAt shouldBe Fixture.now
        plan.horizonEnd shouldBe Fixture.utc("2026-10-20", "10:00")
        plan.nextReplanDate shouldBe Fixture.utc("2026-10-19", "10:00")
    }

    @Test fun rulesWithoutItemsAndItemsWithoutRulesPlanNothing() {
        val rules = listOf(F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, at = F.t("17:00")))))
        expect(ReminderPlanner.plan(F.input(rules = rules)).notifications.isEmpty())
        val task = F.task(1, due = TaskDue.DateTime(F.d("2026-10-08"), F.t("08:00")))
        expect(ReminderPlanner.plan(F.input(rules = emptyList(), tasks = listOf(task))).notifications.isEmpty())
    }

    @Test fun homeworkDayBeforeReminder() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, at = F.t("17:00"))))
        val task = F.task(1, due = TaskDue.DateTime(F.d("2026-10-08"), F.t("08:00")), title = "Úloha 3")
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = listOf(task)))
        val note = plan.notifications.first()
        plan.notifications.size shouldBe 1
        note.fireDate shouldBe Fixture.utc("2026-10-07", "15:00")
        note.localFireTime shouldBe LocalDateTime(date = F.d("2026-10-07"), time = F.t("17:00"))
        note.requestedTier shouldBe DeliveryTier.standard
        note.effectiveTier shouldBe DeliveryTier.standard
        expect(note.tierChanges.isEmpty())
        note.content.title shouldBe LocalizedText(key = "reminder.task.title", args = listOf(LocalizedArgument.Text("Úloha 3")))
        note.content.subtitle shouldBe null
        note.content.body shouldBe LocalizedText(key = "reminder.task.dueTomorrowAt", args = listOf(LocalizedArgument.Time(F.t("08:00"))))
        note.threadID shouldBe "task/${task.id.uuidString}"
        note.categoryID shouldBe ReminderCategory.task
        note.source shouldBe ReminderSource.Task(task.id)
        note.ruleID shouldBe rule.id
        expect(!note.isFollowUp)
        expect(!note.movedByQuietHours)
        expect(ReminderID.isPlannerID(note.id.rawValue))
        plan.nextReplanDate shouldBe note.fireDate
    }

    @Test fun taskKindSelectsTheRuleTarget() {
        val rules = listOf(F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.MinutesBefore(60))), F.rule(2, ReminderTarget.assignment, listOf(ReminderOffset.MinutesBefore(120))),
                     F.rule(3, ReminderTarget.todo, listOf(ReminderOffset.MinutesBefore(30))))
        val due = TaskDue.DateTime(F.d("2026-10-08"), F.t("10:00"))
        val tasks = listOf(F.task(1, due = due, kind = TaskKind.homework), F.task(2, due = due, kind = TaskKind.assignment),
                     F.task(3, due = due, kind = TaskKind.todo), F.task(4, due = due, kind = TaskKind("essay")))
        val plan = ReminderPlanner.plan(F.input(rules = rules, tasks = tasks))
        plan.plannerNotifications(ReminderSource.Task(F.taskID(1))).map { it.localFireTime.time } shouldBe listOf(F.t("09:00"))
        plan.plannerNotifications(ReminderSource.Task(F.taskID(2))).map { it.localFireTime.time } shouldBe listOf(F.t("08:00"))
        plan.plannerNotifications(ReminderSource.Task(F.taskID(3))).map { it.localFireTime.time } shouldBe listOf(F.t("09:30"))
        expect(plan.plannerNotifications(ReminderSource.Task(F.taskID(4))).isEmpty(), "unknown kind matches no known target")
    }

    @Test fun relativeDayWordingFollowsTheFireDate() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(3, at = F.t("18:00")), ReminderOffset.DaysBefore(1, at = F.t("18:00")),
                                         ReminderOffset.DaysBefore(0, at = F.t("07:00"))))
        val timed = F.task(1, due = TaskDue.DateTime(F.d("2026-10-12"), F.t("08:00")))
        val dated = F.task(2, due = TaskDue.Date(F.d("2026-10-12")))
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = listOf(timed, dated)))
        plan.plannerNotifications(ReminderSource.Task(timed.id)).map { it.content.body } shouldBe listOf(
            LocalizedText(key = "reminder.task.dueInDaysAt", args = listOf(LocalizedArgument.Integer(3), LocalizedArgument.Date(F.d("2026-10-12")), LocalizedArgument.Time(F.t("08:00")))),
            LocalizedText(key = "reminder.task.dueTomorrowAt", args = listOf(LocalizedArgument.Time(F.t("08:00")))),
            LocalizedText(key = "reminder.task.dueTodayAt", args = listOf(LocalizedArgument.Time(F.t("08:00")))))
        plan.plannerNotifications(ReminderSource.Task(dated.id)).map { it.content.body } shouldBe listOf(
            LocalizedText(key = "reminder.task.dueInDays", args = listOf(LocalizedArgument.Integer(3), LocalizedArgument.Date(F.d("2026-10-12")))),
            LocalizedText(key = "reminder.task.dueTomorrow"),
            LocalizedText(key = "reminder.task.dueToday"))
    }

    @Test fun dateOnlyTaskAnchorsAtEightAndAllowsTheWholeDueDay() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.MinutesBefore(60), ReminderOffset.DaysBefore(0, at = F.t("19:00"))))
        val task = F.task(1, due = TaskDue.Date(F.d("2026-10-08")))
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = listOf(task)))
        plan.notifications.map { it.localFireTime } shouldBe listOf(
            LocalDateTime(date = F.d("2026-10-08"), time = F.t("07:00")),
            LocalDateTime(date = F.d("2026-10-08"), time = F.t("19:00")))
        expect(plan.dropped.isEmpty())
    }

    @Test fun dateOnlyAnchorTimeIsConfigurable() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.MinutesBefore(60)))
        var input = F.input(rules = listOf(rule), tasks = listOf(F.task(1, due = TaskDue.Date(F.d("2026-10-08")))))
        input = input.copy(dateOnlyAnchorTime = F.t("12:30"))
        ReminderPlanner.plan(input).notifications.map { it.localFireTime.time } shouldBe listOf(F.t("11:30"))
    }

    @Test fun dateOnlyTaskLinkedToALessonAnchorsAtTheLessonStart() {
        val maths = F.subject(1, "Matematika")
        val lesson = F.lesson(7, date = "2026-10-08", start = "10:00", end = "10:45", subject = maths)
        val lessonID: EntityID<Lesson> = F.id(7, ns = F.lessonNS)
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.MinutesBefore(60), ReminderOffset.DaysBefore(0, at = F.t("11:00"))))
        val linked = F.task(1, due = TaskDue.Date(F.d("2026-10-08")), linked = LessonLink(lessonID = lessonID, date = F.d("2026-10-08")))
        val otherDay = F.task(2, due = TaskDue.Date(F.d("2026-10-08")), linked = LessonLink(lessonID = lessonID, date = F.d("2026-10-09")))
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = listOf(linked, otherDay), lessons = listOf(lesson)))
        // Linked: anchored at 10:00 and due then, so 11:00 is after the deadline.
        plan.plannerNotifications(ReminderSource.Task(linked.id)).map { it.localFireTime.time } shouldBe listOf(F.t("09:00"))
        plan.dropped.map { it.reason } shouldBe listOf(DropReason.afterDue)
        plan.dropped.firstOrNull()?.source shouldBe ReminderSource.Task(linked.id)
        // A link to another date is ignored: date-only semantics (08:00 anchor, whole day allowed).
        plan.plannerNotifications(ReminderSource.Task(otherDay.id)).map { it.localFireTime.time } shouldBe listOf(F.t("07:00"), F.t("11:00"))
        // The text stays date-only (the user never set a time).
        plan.plannerNotifications(ReminderSource.Task(linked.id)).firstOrNull()?.content?.body shouldBe LocalizedText(key = "reminder.task.dueToday")
    }

    @Test fun examContentWithAndWithoutStart() {
        val rule = F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.DaysBefore(1, at = F.t("18:00"))))
        val timed = F.exam(1, date = "2026-10-09", start = "09:00", room = " 204 ", title = "Písomka")
        val dated = F.exam(2, date = "2026-10-09", room = "  ", title = "Oral")
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), exams = listOf(timed, dated)))
        val first = plan.plannerNotifications(ReminderSource.Exam(timed.id)).first()
        first.content shouldBe ReminderContent(
            title = LocalizedText(key = "reminder.exam.title", args = listOf(LocalizedArgument.Text("Písomka"))),
            subtitle = LocalizedText(key = "reminder.room", args = listOf(LocalizedArgument.Text("204"))),
            body = LocalizedText(key = "reminder.exam.tomorrowAt", args = listOf(LocalizedArgument.Time(F.t("09:00")))))
        first.categoryID shouldBe ReminderCategory.exam
        first.threadID shouldBe "exam/${timed.id.uuidString}"
        val second = plan.plannerNotifications(ReminderSource.Exam(dated.id)).first()
        expect(second.content.subtitle == null, "blank room → no subtitle")
        second.content.body shouldBe LocalizedText(key = "reminder.exam.tomorrow")
    }

    @Test fun lessonReminders() {
        val physics = F.subject(1, "Fyzika")
        val lessons = listOf(
            F.lesson(1, date = "2026-10-07", start = "08:00", end = "08:45", subject = physics, room = "Lab 2"),
            F.lesson(2, date = "2026-10-07", start = "08:55", end = "09:40", subject = physics, status = ResolvedLesson.Status.cancelled),
            F.lesson(3, date = "2026-10-07", start = "10:00", end = "10:45", subject = physics, status = ResolvedLesson.Status.modified),
            F.lesson(4, date = "2026-10-08", start = "08:00", end = "08:45", subject = physics, status = ResolvedLesson.Status.added))
        val rules = listOf(F.rule(1, ReminderTarget.lesson, listOf(ReminderOffset.MinutesBefore(5)), tier = DeliveryTier.timeSensitive, followUp = FollowUp.AfterMinutes(10)))
        val plan = ReminderPlanner.plan(F.input(rules = rules, lessons = lessons))
        plan.notifications.map { it.localFireTime.time } shouldBe listOf(F.t("07:55"), F.t("09:55"), F.t("07:55"))
        expect(plan.notifications.all { it.effectiveTier == DeliveryTier.timeSensitive && !it.isFollowUp })
        val first = plan.notifications.first()
        first.content shouldBe ReminderContent(
            title = LocalizedText(key = "reminder.lesson.title", args = listOf(LocalizedArgument.Text("Fyzika"))),
            subtitle = LocalizedText(key = "reminder.room", args = listOf(LocalizedArgument.Text("Lab 2"))),
            body = LocalizedText(key = "reminder.lesson.todayAt", args = listOf(LocalizedArgument.Time(F.t("08:00")))))
        first.categoryID shouldBe ReminderCategory.lesson
        first.threadID shouldBe "lessons"
        first.source shouldBe ReminderSource.Lesson(lessons[0].id)
        // Lesson-derived reminders make the plan re-plan at the next local midnight (2026-10-07 00:00 CEST).
        plan.nextReplanDate shouldBe Fixture.utc("2026-10-06", "22:00")
    }

    @Test fun lessonDayBeforeWording() {
        val lesson = F.lesson(1, date = "2026-10-12", start = "08:00", end = "08:45", subject = F.subject(1, "Bio"))
        val rule = F.rule(1, ReminderTarget.lesson, listOf(ReminderOffset.DaysBefore(1, at = F.t("20:00")), ReminderOffset.DaysBefore(4, at = F.t("20:00"))))
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), lessons = listOf(lesson)))
        plan.notifications.map { it.content.body } shouldBe listOf(
            LocalizedText(key = "reminder.lesson.inDaysAt", args = listOf(LocalizedArgument.Integer(4), LocalizedArgument.Date(F.d("2026-10-12")), LocalizedArgument.Time(F.t("08:00")))),
            LocalizedText(key = "reminder.lesson.tomorrowAt", args = listOf(LocalizedArgument.Time(F.t("08:00")))))
    }

    @Test fun deletedDisabledCompletedAndUndatedPlanNothing() {
        val due = TaskDue.DateTime(F.d("2026-10-08"), F.t("08:00"))
        val offsets: List<ReminderOffset> = listOf(ReminderOffset.DaysBefore(1, at = F.t("17:00")))
        val rules = listOf(F.rule(1, ReminderTarget.homework, offsets, enabled = false), F.rule(2, ReminderTarget.homework, offsets, deleted = true),
                     F.rule(3, ReminderTarget.exam, offsets), F.rule(4, ReminderTarget.assignment, offsets))
        val plan = ReminderPlanner.plan(F.input(
            rules = rules,
            tasks = listOf(F.task(1, due = due), F.task(2, due = due, kind = TaskKind.assignment, completed = true),
                    F.task(3, due = due, kind = TaskKind.assignment, deleted = true), F.task(4, due = null, kind = TaskKind.assignment)),
            exams = listOf(F.exam(1, date = "2026-10-08", start = "08:00", completed = true))))
        expect(plan.notifications.isEmpty())
        expect(plan.dropped.isEmpty())
    }

    @Test fun pastItemsPlanNothingAndReportNothing() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, at = F.t("17:00")), ReminderOffset.MinutesBefore(-5)), followUp = FollowUp.NextMorning(at = F.t("07:00")))
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = listOf(F.task(1, due = TaskDue.DateTime(F.d("2026-10-01"), F.t("08:00"))))))
        expect(plan.notifications.isEmpty())
        expect(plan.dropped.isEmpty())
    }

    @Test fun remindersBeyondTheHorizonAreDeferredNotDropped() {
        val rule = F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.DaysBefore(7, at = F.t("18:00")), ReminderOffset.DaysBefore(1, at = F.t("18:00"))))
        // Exam on 2026-10-25: 7 days before = 10-18 (inside), 1 day before = 10-24 (after horizon end 10-20).
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), exams = listOf(F.exam(1, date = "2026-10-25", start = "09:00"))))
        plan.notifications.map { it.localFireTime } shouldBe listOf(LocalDateTime(date = F.d("2026-10-18"), time = F.t("18:00")))
        expect(plan.dropped.isEmpty())
    }

    @Test fun overrideDisablesReplacesAndStandsAlone() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, at = F.t("17:00"))))
        val due = TaskDue.DateTime(F.d("2026-10-08"), F.t("10:00"))
        val silenced = F.task(1, due = due, override = ReminderOverride(isEnabled = false))
        val replaced = F.task(2, due = due, override = ReminderOverride(offsets = listOf(ReminderOffset.MinutesBefore(15)), tier = DeliveryTier.timeSensitive))
        val inherits = F.task(3, due = due, override = ReminderOverride())
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = listOf(silenced, replaced, inherits)))
        expect(plan.plannerNotifications(ReminderSource.Task(silenced.id)).isEmpty())
        val replacedNotes = plan.plannerNotifications(ReminderSource.Task(replaced.id))
        replacedNotes.map { it.localFireTime.time } shouldBe listOf(F.t("09:45"))
        replacedNotes.map { it.effectiveTier } shouldBe listOf(DeliveryTier.timeSensitive)
        replacedNotes.map { it.ruleID } shouldBe listOf(rule.id)
        plan.plannerNotifications(ReminderSource.Task(inherits.id)).map { it.localFireTime.time } shouldBe listOf(F.t("17:00"))

        // No matching rule: override offsets still plan (a virtual user rule without rule ID).
        val todo = F.task(4, due = due, kind = TaskKind.todo,
                          override = ReminderOverride(offsets = listOf(ReminderOffset.MinutesBefore(30)), followUp = FollowUpOverride.Custom(FollowUp.AfterMinutes(10))))
        val lonely = F.task(5, due = due, kind = TaskKind.todo, override = ReminderOverride(tier = DeliveryTier.timeSensitive))
        val standalone = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = listOf(todo, lonely)))
        standalone.notifications.map { it.localFireTime.time } shouldBe listOf(F.t("09:30"), F.t("09:40"))
        expect(standalone.notifications.all { it.ruleID == null && it.source == ReminderSource.Task(todo.id) })
        standalone.notifications.map { it.isFollowUp } shouldBe listOf(false, true)
        standalone.notifications.map { it.effectiveTier } shouldBe listOf(DeliveryTier.standard, DeliveryTier.standard)
    }

    @Test fun unknownAndNegativeOffsetsAreReportedNotPlanned() {
        val unknown = ReminderOffset.Unknown(JSONValue.Object(mapOf("kind" to JSONValue.Text("weeksBefore"), "weeks" to JSONValue.Integer(1))))
        val rule = F.rule(1, ReminderTarget.exam, listOf(unknown, ReminderOffset.MinutesBefore(-5), ReminderOffset.DaysBefore(-1, at = F.t("08:00")), ReminderOffset.MinutesBefore(30)))
        val exam = F.exam(1, date = "2026-10-09", start = "09:00")
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), exams = listOf(exam)))
        plan.notifications.size shouldBe 1
        (plan.dropped.map { it.reason }.sortedBy { it.name }) shouldBe listOf(DropReason.invalidOffset, DropReason.invalidOffset, DropReason.unsupportedOffset)
        expect(plan.dropped.all { it.fireDate == null && it.source == ReminderSource.Exam(exam.id) && it.ruleID == rule.id })
        plan.dropped.map { it.id }.toSet().size shouldBe 3
    }

    @Test fun sameItemSameInstantIsDeduplicated() {
        val offsets: List<ReminderOffset> = listOf(ReminderOffset.DaysBefore(1, at = F.t("17:00")))
        val rules = listOf(F.rule(1, ReminderTarget.homework, offsets), F.rule(2, ReminderTarget.homework, offsets))
        val task = F.task(1, due = TaskDue.DateTime(F.d("2026-10-08"), F.t("08:00")))
        val plan = ReminderPlanner.plan(F.input(rules = rules, tasks = listOf(task)))
        val kept = plan.notifications.first()
        val dup = plan.dropped.first()
        plan.notifications.size shouldBe 1
        plan.dropped.size shouldBe 1
        dup.reason shouldBe DropReason.duplicate
        dup.fireDate shouldBe kept.fireDate
        expect(kept.id < dup.id, "the smaller ID wins a tie")
    }

    @Test fun deduplicationKeepsTheHigherTier() {
        val rules = listOf(F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(30))), F.rule(2, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(30)), tier = DeliveryTier.timeSensitive))
        val plan = ReminderPlanner.plan(F.input(rules = rules, exams = listOf(F.exam(1, date = "2026-10-08", start = "09:00"))))
        val kept = plan.notifications.first()
        plan.notifications.size shouldBe 1
        kept.effectiveTier shouldBe DeliveryTier.timeSensitive
        kept.ruleID shouldBe F.ruleID(2)
        plan.dropped.map { it.reason } shouldBe listOf(DropReason.duplicate)
        plan.dropped.firstOrNull()?.ruleID shouldBe F.ruleID(1)
    }

    @Test fun identicalReminderGeneratedTwiceIsPlannedOnce() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.MinutesBefore(30), ReminderOffset.MinutesBefore(30)), followUp = FollowUp.AfterMinutes(10))
        val task = F.task(1, due = TaskDue.DateTime(F.d("2026-10-08"), F.t("08:00")))
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = listOf(task, task)))
        plan.notifications.map { it.localFireTime.time } shouldBe listOf(F.t("07:30"), F.t("07:40"))
        expect(plan.dropped.isEmpty(), "not a drop: it is literally the same reminder")
    }

    @Test fun rulesForUnknownTargetsAreIgnored() {
        val rule = F.rule(1, ReminderTarget("club"), listOf(ReminderOffset.MinutesBefore(5)))
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = listOf(F.task(1, due = TaskDue.DateTime(F.d("2026-10-08"), F.t("08:00"))))))
        expect(plan.notifications.isEmpty())
    }
}

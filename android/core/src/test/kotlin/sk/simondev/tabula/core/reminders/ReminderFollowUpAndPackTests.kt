package sk.simondev.tabula.core.reminders

import java.time.Instant
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.PlannerFixture as F
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.support.*

/** Follow-ups (only for incomplete items) and the pack-tonight reminder. Now = 2026-10-06 12:00 CEST. */
class ReminderFollowUpAndPackTests {
    val due = TaskDue.DateTime(F.d("2026-10-08"), F.t("08:00"))

    // MARK: Follow-ups

    @Test fun followUpAfterMinutesForIncompleteTask() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, at = F.t("17:00"))), followUp = FollowUp.AfterMinutes(120))
        val task = F.task(1, due = due, title = "Essay")
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = listOf(task)))
        plan.notifications.map { it.isFollowUp } shouldBe listOf(false, true)
        val followUp = plan.notifications.last()
        followUp.localFireTime shouldBe LocalDateTime(date = F.d("2026-10-07"), time = F.t("19:00"))
        followUp.content.title shouldBe LocalizedText(key = "reminder.followUp.title", args = listOf(LocalizedArgument.Text("Essay")))
        followUp.content.body shouldBe LocalizedText(key = "reminder.task.dueTomorrowAt", args = listOf(LocalizedArgument.Time(F.t("08:00"))))
        expect(followUp.threadID == plan.notifications[0].threadID, "same thread as its primary")
        followUp.categoryID shouldBe ReminderCategory.task
        followUp.ruleID shouldBe rule.id
        expect(followUp.id != plan.notifications[0].id)
    }

    @Test fun followUpNextMorning() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, at = F.t("17:00"))), followUp = FollowUp.NextMorning(at = F.t("07:00")))
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = listOf(F.task(1, due = due))))
        plan.notifications.map { it.localFireTime } shouldBe listOf(
            LocalDateTime(date = F.d("2026-10-07"), time = F.t("17:00")),
            LocalDateTime(date = F.d("2026-10-08"), time = F.t("07:00")))
        plan.notifications.lastOrNull()?.content?.body shouldBe LocalizedText(key = "reminder.task.dueTodayAt", args = listOf(LocalizedArgument.Time(F.t("08:00"))))
    }

    @Test fun completedItemsGetNoReminderAndNoFollowUp() {
        val rules = listOf(F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, at = F.t("17:00"))), followUp = FollowUp.AfterMinutes(120)),
                     F.rule(2, ReminderTarget.exam, listOf(ReminderOffset.DaysBefore(1, at = F.t("17:00"))), followUp = FollowUp.AfterMinutes(60)))
        val open = ReminderPlanner.plan(F.input(rules = rules, tasks = listOf(F.task(1, due = due)),
                                                exams = listOf(F.exam(1, date = "2026-10-09", start = "08:00"))))
        open.notifications.filter { it.isFollowUp }.size shouldBe 2
        val done = ReminderPlanner.plan(F.input(rules = rules, tasks = listOf(F.task(1, due = due, completed = true)),
                                                exams = listOf(F.exam(1, date = "2026-10-09", start = "08:00", completed = true))))
        expect(done.notifications.isEmpty())
        expect(done.dropped.isEmpty())
        // Re-planning after completion removes the follow-ups (and the primaries) through the diff.
        val diff = ReminderPlanDiff.diff(old = open, new = done)
        diff.notifications.toRemove shouldBe open.notifications.map { it.id }.sorted()
        expect(diff.notifications.toAdd.isEmpty())
    }

    @Test fun followUpSurvivesItsPrimaryFiring() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, at = F.t("17:00"))), followUp = FollowUp.AfterMinutes(120))
        val task = F.task(1, due = due)
        val before = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = listOf(task)))
        // 18:00 CEST: the 17:00 primary has fired, the 19:00 follow-up is still pending with the same ID.
        val after = ReminderPlanner.plan(F.input(now = Fixture.utc("2026-10-07", "16:00"), rules = listOf(rule), tasks = listOf(task)))
        val followUp = after.notifications.first()
        after.notifications.size shouldBe 1
        expect(followUp.isFollowUp)
        followUp shouldBe before.notifications.lastOrNull()
    }

    @Test fun overrideControlsTheFollowUp() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, at = F.t("17:00"))), followUp = FollowUp.AfterMinutes(120))
        val none = F.task(1, due = due, override = ReminderOverride(followUp = FollowUpOverride.None))
        val custom = F.task(2, due = due, override = ReminderOverride(followUp = FollowUpOverride.Custom(FollowUp.AfterMinutes(30))))
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = listOf(none, custom)))
        plan.plannerNotifications(ReminderSource.Task(none.id)).map { it.isFollowUp } shouldBe listOf(false)
        plan.plannerNotifications(ReminderSource.Task(custom.id)).map { it.localFireTime.time } shouldBe listOf(F.t("17:00"), F.t("17:30"))
    }

    @Test fun followUpAfterTheDeadlineIsDropped() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(0, at = F.t("07:00"))), followUp = FollowUp.NextMorning(at = F.t("07:00")))
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = listOf(F.task(1, due = due))))
        plan.notifications.map { it.isFollowUp } shouldBe listOf(false)
        val dropped = plan.dropped.first()
        dropped.reason shouldBe DropReason.afterDue
        expect(dropped.isFollowUp)
        dropped.fireDate shouldBe F.at("2026-10-09", "07:00")
    }

    @Test fun followUpHonoursQuietHours() {
        val rule = F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.DaysBefore(1, at = F.t("21:00"))), followUp = FollowUp.AfterMinutes(120))
        val plan = ReminderPlanner.plan(F.input(settings = F.settings(quiet = QuietHours(start = F.t("22:00"), end = F.t("07:00"))),
                                                rules = listOf(rule), exams = listOf(F.exam(1, date = "2026-10-09", start = "10:00"))))
        plan.notifications.map { it.localFireTime } shouldBe listOf(
            LocalDateTime(date = F.d("2026-10-08"), time = F.t("21:00")),
            LocalDateTime(date = F.d("2026-10-09"), time = F.t("07:00")))
        plan.notifications.map { it.movedByQuietHours } shouldBe listOf(false, true)
    }

    @Test fun invalidFollowUpIsReported() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, at = F.t("17:00"))), followUp = FollowUp.AfterMinutes(0))
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = listOf(F.task(1, due = due))))
        plan.notifications.size shouldBe 1
        plan.dropped.map { it.reason } shouldBe listOf(DropReason.invalidOffset)
        plan.dropped.map { it.isFollowUp } shouldBe listOf(true)
    }

    // MARK: Pack tonight

    val chemistry = F.subject(1, "Chémia")
    val maths = F.subject(2, "Matematika")
    val pe = F.subject(3, "Telesná")
    val art = F.subject(4, "Výtvarná")

    val week: List<ResolvedLesson> = listOf(
        F.lesson(1, date = "2026-10-07", start = "07:10", end = "07:55", subject = art, bring = listOf("Paint"), status = ResolvedLesson.Status.cancelled),
        F.lesson(2, date = "2026-10-07", start = "08:00", end = "08:45", subject = chemistry, bring = listOf("Goggles", "Lab coat")),
        F.lesson(3, date = "2026-10-07", start = "09:00", end = "09:45", subject = maths, bring = listOf("Calculator")),
        F.lesson(4, date = "2026-10-07", start = "10:00", end = "10:45", subject = pe, bring = listOf(" ", "")),
        F.lesson(5, date = "2026-10-07", start = "11:00", end = "11:45", subject = chemistry, bring = listOf(" Goggles ")),
        F.lesson(6, date = "2026-10-08", start = "08:00", end = "08:45", subject = maths),
        F.lesson(7, date = "2026-10-09", start = "08:00", end = "08:45", subject = pe, bring = listOf("Shoes")),
        F.lesson(8, date = "2026-10-12", start = "09:30", end = "10:15", subject = maths, bring = listOf("Ruler")))

    @Test fun packTonightDaysSummariseBringLists() {
        val days = PackTonightDay.days(from = week.reversed())
        days.map { it.date } shouldBe listOf(F.d("2026-10-07"), F.d("2026-10-09"), F.d("2026-10-12"))
        val wednesday = days.first()
        expect(wednesday.firstLessonStart == F.t("08:00"), "the cancelled 07:10 lesson does not count")
        wednesday.subjects shouldBe listOf(PackTonightSubject(subject = chemistry, itemCount = 2),
                                       PackTonightSubject(subject = maths, itemCount = 1))
        wednesday.itemCount shouldBe 3
        days[2].firstLessonStart shouldBe F.t("09:30")
        expect(PackTonightDay.days(from = emptyList()).isEmpty())
    }

    @Test fun packTonightEveningBeforeEachSchoolDay() {
        val rule = F.rule(1, ReminderTarget.packTonight, listOf(ReminderOffset.DaysBefore(1, at = F.t("19:00"))), followUp = FollowUp.AfterMinutes(30))
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), lessons = week, packTonight = PackTonightDay.days(from = week)))
        plan.notifications.map { it.localFireTime } shouldBe listOf(
            LocalDateTime(date = F.d("2026-10-06"), time = F.t("19:00")),
            LocalDateTime(date = F.d("2026-10-08"), time = F.t("19:00")),
            LocalDateTime(date = F.d("2026-10-11"), time = F.t("19:00")), // Sunday evening before Monday
        )
        expect(plan.notifications.all { !it.isFollowUp && it.categoryID == ReminderCategory.packTonight && it.threadID == "packTonight" })
        val first = plan.notifications.first()
        first.source shouldBe ReminderSource.PackTonight(F.d("2026-10-07"))
        first.content shouldBe ReminderContent(
            title = LocalizedText(key = "reminder.packTonight.title"),
            body = LocalizedText(key = "reminder.packTonight.tomorrow", args = listOf(LocalizedArgument.Integer(3), LocalizedArgument.Text("Chémia"))))
        // Privacy: the item texts never reach the notification.
        val allArgs = plan.notifications.flatMap { listOf(it.content.title, it.content.body) }.flatMap { it.args }
        for (item in listOf("Goggles", "Lab coat", "Calculator", "Shoes", "Ruler", "Paint")) {
            expect(!allArgs.contains(LocalizedArgument.Text(item)))
        }
        expect(plan.nextReplanDate == Fixture.utc("2026-10-06", "22:00"), "lesson-derived → next local midnight")
    }

    @Test fun packTonightWordingAndDeadline() {
        val days = PackTonightDay.days(from = week)
        val rule = F.rule(1, ReminderTarget.packTonight, listOf(ReminderOffset.DaysBefore(0, at = F.t("06:30")), ReminderOffset.DaysBefore(3, at = F.t("18:00")),
                                            ReminderOffset.DaysBefore(0, at = F.t("09:00"))))
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), packTonight = listOf(days[2])))
        plan.notifications.map { it.content.body } shouldBe listOf(
            LocalizedText(key = "reminder.packTonight.inDays",
                          args = listOf(LocalizedArgument.Integer(1), LocalizedArgument.Text("Matematika"), LocalizedArgument.Date(F.d("2026-10-12")))),
            LocalizedText(key = "reminder.packTonight.today", args = listOf(LocalizedArgument.Integer(1), LocalizedArgument.Text("Matematika"))),
            LocalizedText(key = "reminder.packTonight.today", args = listOf(LocalizedArgument.Integer(1), LocalizedArgument.Text("Matematika"))))
        plan.notifications.map { it.localFireTime.time } shouldBe listOf(F.t("18:00"), F.t("06:30"), F.t("09:00"))
        // 09:00 is before the 09:30 first lesson → allowed; nothing after the first lesson.
        expect(plan.dropped.isEmpty())
        val late = ReminderPlanner.plan(F.input(rules = listOf(F.rule(2, ReminderTarget.packTonight, listOf(ReminderOffset.DaysBefore(0, at = F.t("10:00"))))),
                                                packTonight = listOf(days[2])))
        expect(late.notifications.isEmpty())
        late.dropped.map { it.reason } shouldBe listOf(DropReason.afterDue)
    }

    @Test fun packTonightWithoutItemsOrRulePlansNothing() {
        val empty = PackTonightDay(date = F.d("2026-10-08"), firstLessonStart = F.t("08:00"), subjects = emptyList())
        val rule = F.rule(1, ReminderTarget.packTonight, listOf(ReminderOffset.DaysBefore(1, at = F.t("19:00"))))
        expect(ReminderPlanner.plan(F.input(rules = listOf(rule), packTonight = listOf(empty))).notifications.isEmpty())
        val days = PackTonightDay.days(from = week)
        expect(ReminderPlanner.plan(F.input(rules = emptyList(), packTonight = days)).notifications.isEmpty())
    }
}

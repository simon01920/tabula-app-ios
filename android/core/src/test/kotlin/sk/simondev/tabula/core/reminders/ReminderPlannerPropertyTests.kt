package sk.simondev.tabula.core.reminders

import java.time.Duration
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.PlannerFixture as F
import sk.simondev.tabula.core.support.JSONValue

/** Randomised scenarios (seeded, reproducible) checked against the planner's invariants. */
class ReminderPlannerPropertyTests {
    private val zones = listOf(
        "Europe/Bratislava", "America/New_York", "UTC", "Asia/Tokyo", "Australia/Lord_Howe", "America/Sao_Paulo", "Pacific/Chatham", "Asia/Kolkata",
    )
    private val targets = ReminderTarget.knownValues + ReminderTarget("future")

    /** A random but valid-ish world: rules (including negative/unknown offsets), tasks, exams, lessons. */
    private fun scenario(seed: Long): PlannerInput {
        val rng = TestRNG(seed)
        fun int(range: IntRange) = rng.nextInt(range.first, range.last + 1)
        fun chance(percent: Int) = int(1..100) <= percent
        fun time() = LocalTime.of(int(0..95) * 15)!!
        fun quiet(percent: Int) = if (chance(percent)) QuietHours(time(), time()) else null
        val context = CalendarContext(Fixture.zone(zones.random(rng)), Weekday.entries.random(rng))
        val now = Fixture.utc("2026-01-01", "00:00").plusSeconds(int(0..730 * 1440) * 60L + int(0..59))
        val today = context.localDate(now)
        val settings = F.settings(
            quiet(50), TimeSensitivePolicy(chance(80), listOf(0, 30, 60, 120).random(rng)), AlarmPolicy(chance(60), chance(30)),
        )
        fun offset(): ReminderOffset = when (int(1..20)) {
            1 -> ReminderOffset.Unknown(JSONValue.Object(mapOf("kind" to JSONValue.Text("x"))))
            2 -> ReminderOffset.MinutesBefore(-int(1..30))
            in 3..10 -> ReminderOffset.MinutesBefore(int(0..1500))
            else -> ReminderOffset.DaysBefore(if (chance(5)) -1 else int(0..10), time())
        }
        val rules = (1..int(1..6)).map { n ->
            val followUp = if (!chance(40)) null else if (chance(50)) FollowUp.AfterMinutes(int(0..600)) else FollowUp.NextMorning(time())
            F.rule(
                n, targets.random(rng), List(int(1..3)) { offset() }, DeliveryTier.knownValues.random(rng), followUp, quiet(20),
                if (chance(50)) RuleOrigin.user else RuleOrigin.preset, enabled = chance(90), deleted = chance(5),
            )
        }
        fun override(): ReminderOverride? = if (!chance(15)) null else ReminderOverride(
            chance(80), if (chance(50)) listOf(offset()) else null, if (chance(50)) DeliveryTier.knownValues.random(rng) else null,
            listOf(FollowUpOverride.Inherit, FollowUpOverride.None, FollowUpOverride.Custom(FollowUp.AfterMinutes(int(1..120)))).random(rng),
        )
        val tasks = List(int(0..80)) { n ->
            val date = today.adding(days = int(-3..20))
            val due = if (chance(10)) null else if (chance(50)) TaskDue.DateTime(date, time()) else TaskDue.Date(date)
            F.task(n + 1, due, listOf(TaskKind.homework, TaskKind.assignment, TaskKind.todo).random(rng), completed = chance(15), override = override())
        }
        val exams = List(int(0..20)) { n ->
            Exam(
                F.examID(n + 1), Fixture.meta(), title = "E$n", date = today.adding(days = int(-2..25)), start = if (chance(60)) time() else null,
                reminderOverride = override(), completedAt = if (chance(10)) now else null,
            )
        }
        val subjects = (1..4).map { F.subject(it, "S$it") }
        val lessons = List(int(0..40)) { n ->
            val start = LocalTime.of(int(28..64) * 15)!!
            F.lesson(
                n + 1, today.adding(days = int(-1..15)).isoString, start.isoString, start.adding(minutes = 45)!!.isoString, subjects.random(rng),
                bring = if (chance(30)) List(int(1..3)) { "item$it" } else emptyList(),
                status = if (chance(10)) ResolvedLesson.Status.cancelled else ResolvedLesson.Status.scheduled, context = context,
            )
        }
        val budget = if (chance(70)) NotificationBudget.iOSDefault else NotificationBudget(int(0..20), int(0..5))
        return PlannerInput(
            now, context, settings, rules, tasks, exams, lessons, PackTonightDay.days(lessons), budget, int(0..12), int(0..21), chance(80),
        )
    }

    @Test fun invariantsHoldForRandomScenarios() {
        val failures = FailureBudget(limit = 8)
        var totalScheduled = 0
        var totalDropped = 0
        var saturated = 0
        var withAlarms = 0
        for (seed in 1L..300L) {
            val input = scenario(seed)
            val plan = ReminderPlanner.plan(input)
            totalScheduled += plan.plannerScheduledIDs.size
            totalDropped += plan.dropped.size
            if (plan.isSaturated) saturated += 1
            if (plan.alarms.isNotEmpty()) withAlarms += 1
            for (problem in violations(plan, input)) failures.record("seed $seed: $problem")
            if (ReminderPlanner.plan(input) != plan) failures.record("seed $seed: not deterministic")
        }
        failures.verify()
        // The generator must actually exercise the interesting paths.
        expect(totalScheduled > 3000)
        expect(totalDropped > 300)
        expect(saturated > 10)
        expect(withAlarms > 10)
    }

    private fun violations(plan: ReminderPlan, input: PlannerInput): List<String> {
        val problems = ArrayList<String>()
        fun check(isFine: Boolean, problem: () -> String) { if (!isFine) problems += problem() }
        val context = input.context
        val now = input.now
        class Item(val id: ReminderID, val fire: java.time.Instant, val local: LocalDateTime, val source: ReminderSource)
        val all = plan.notifications.map { Item(it.id, it.fireDate, it.localFireTime, it.source) } +
            plan.alarms.map { Item(it.id, it.fireDate, it.localFireTime, it.source) }
        fun inWindow(fire: java.time.Instant?) = fire != null && fire > now && fire <= plan.horizonEnd

        // Window: nothing in the past, nothing past the horizon.
        check(plan.horizonEnd > now) { "horizon end not after now" }
        for (item in all) check(inWindow(item.fire)) { "${item.id} fires outside (now, horizonEnd]" }

        // Budgets.
        check(plan.notifications.size <= input.budget.available) { "over budget" }
        check(input.budget != NotificationBudget.iOSDefault || plan.notifications.size <= 60) { "more than 60" }
        check(plan.alarms.size <= maxOf(0, input.alarmSoftLimit)) { "over alarm soft limit" }
        check(plan.isSaturated == plan.dropped.any { it.reason == DropReason.budget }) { "isSaturated mismatch" }
        check(!plan.isSaturated || plan.notifications.size == input.budget.available) { "saturated but not full" }

        // Unique IDs across scheduled and dropped.
        val ids = all.map { it.id } + plan.dropped.map { it.id }
        check(ids.toSet().size == ids.size) { "duplicate IDs" }

        // Order.
        val order = compareBy(PlannedNotification::fireDate).thenByDescending { DeliveryTier.knownValues.indexOf(it.effectiveTier) }.thenBy { it.id }
        check(plan.notifications == plan.notifications.sortedWith(order)) { "notifications out of order" }

        // Tiers.
        for (note in plan.notifications) {
            check(note.effectiveTier != DeliveryTier.alarm) { "notification with alarm tier" }
            check(note.effectiveTier <= note.requestedTier) { "tier upgraded" }
            check(note.tierChanges.isEmpty() == (note.effectiveTier == note.requestedTier)) { "tierChanges mismatch" }
            check(!note.isFollowUp || note.source.isCompletable) { "follow-up for a non-completable source" }
        }

        // Wall clock: consistent and never a nonexistent local time.
        for (item in all) {
            check(context.local(item.fire) == item.local) { "${item.id} localFireTime mismatch" }
            when (val resolution = context.resolve(item.local.date, item.local.time)) {
                is CalendarContext.Resolution.Skipped -> problems += "${item.id} at a nonexistent local time"
                is CalendarContext.Resolution.Unique -> check(resolution.date == item.fire) { "${item.id} wall clock does not map back" }
                is CalendarContext.Resolution.Repeated ->
                    check(item.fire == resolution.earlier || item.fire == resolution.later) { "${item.id} repeated-hour mismatch" }
            }
        }

        // Global quiet hours (rules without own quiet hours; alarms are exempt, also when they fell back to a notification).
        val ownQuietHours = input.rules.associate { it.id to it.quietHours }
        val quiet = input.settings.globalQuietHours
        for (note in plan.notifications) {
            if (quiet == null || ownQuietHours[note.ruleID] != null || TierChangeReason.alarmLimitReached in note.tierChanges) continue
            check(note.localFireTime.time !in quiet) { "${note.id} inside global quiet hours" }
        }

        // Completed or deleted items never appear.
        val closed = input.tasks.filter { it.isCompleted || it.isDeleted }.map { ReminderSource.Task(it.id) }.toSet<ReminderSource>() +
            input.exams.filter { it.isCompleted }.map { ReminderSource.Exam(it.id) }
        for (source in all.map { it.source } + plan.dropped.map { it.source }) check(source !in closed) { "completed item ${source.rawValue} planned" }

        // Timed exams: never after the start; Time Sensitive only within the lead limit.
        val timedExams = input.exams.filter { it.start != null }.associate { ReminderSource.Exam(it.id) to context.date(it.date, it.start!!) }
        val policy = input.settings.timeSensitivePolicy
        for (note in plan.notifications) {
            val start = timedExams[note.source] ?: continue
            check(note.fireDate <= start) { "${note.id} after the exam start" }
            check(note.effectiveTier != DeliveryTier.timeSensitive ||
                (policy.isEnabled && Duration.between(note.fireDate, start) <= Duration.ofMinutes(policy.maxLeadMinutes.toLong()))) {
                "${note.id} Time Sensitive beyond the lead limit"
            }
        }

        // Drops inside the window carry a date; content keys are all catalogued.
        for (drop in plan.dropped) {
            if (drop.reason == DropReason.budget || drop.reason == DropReason.duplicate) {
                check(inWindow(drop.fireDate)) { "${drop.id} ${drop.reason} without an in-window date" }
            }
        }
        val unknownKeys = plan.plannerContentKeys - ReminderL10n.allKeys.toSet()
        check(unknownKeys.isEmpty()) { "uncatalogued keys $unknownKeys" }
        // Re-plan date.
        check(inWindow(plan.nextReplanDate)) { "nextReplanDate out of range" }
        // Diff against itself is empty; against nothing adds everything.
        check(ReminderPlanDiff.diff(plan, plan).isEmpty) { "self-diff not empty" }
        check(ReminderPlanDiff.diff(null, plan).notifications.toAdd.size == plan.notifications.size) { "diff from nil incomplete" }
        return problems
    }
}

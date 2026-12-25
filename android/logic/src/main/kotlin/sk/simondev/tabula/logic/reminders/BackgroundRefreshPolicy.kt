package sk.simondev.tabula.logic.reminders

import sk.simondev.tabula.core.reminders.ReminderPlan
import java.time.Duration
import java.time.Instant

/**
 * When to wake the app for the next background re-plan. The wake-up may come much later than asked, so it asks for the planner's
 * `nextReplanDate` minus a lead (a late one still lands before the plan runs out), never sooner than 15 minutes from now, and never later
 * than 12 hours from now (the plan's day-relative wording and the lesson window slide daily).
 */
object BackgroundRefreshPolicy {
    /** Name of the one pending wake-up (asking again replaces it). */
    const val taskIdentifier = "sk.simondev.tabula.reminders.refresh"
    val minimumDelay: Duration = Duration.ofMinutes(15)
    val maximumDelay: Duration = Duration.ofHours(12)
    val lead: Duration = Duration.ofHours(1)
    /** Distance kept between a re-plan and any planned fire instant. */
    val fireInstantGap: Duration = Duration.ofMinutes(1)

    /**
     * The plan's `nextReplanDate`, moved later in 1-minute steps until it is at least [fireInstantGap] away from every planned fire instant
     * (the planner's next re-plan is often the last fire date itself; a re-plan at that instant must not race the delivery).
     */
    fun replanDate(plan: ReminderPlan): Instant {
        val fires = plan.alarms.map { it.fireDate } + plan.notifications.map { it.fireDate }
        var date = plan.nextReplanDate
        repeat(fires.size + 1) {
            if (fires.none { Duration.between(it, date).abs() < fireInstantGap }) return date
            date += fireInstantGap
        }
        return date
    }

    /** Earliest date of the next wake-up. No [nextReplanDate] (no plan yet) → [now] + 1 h. */
    fun earliestBeginDate(nextReplanDate: Instant?, now: Instant): Instant =
        if (nextReplanDate == null) now + lead else (nextReplanDate - lead).coerceIn(now + minimumDelay, now + maximumDelay)

    /**
     * The same, moved earlier to [additional] (no lead, never sooner than [minimumDelay] from now) when another feature needs a refresh then:
     * the next lesson boundary or exam start / end while a live update runs.
     */
    fun earliestBeginDate(nextReplanDate: Instant?, now: Instant, additional: Instant?): Instant {
        val base = earliestBeginDate(nextReplanDate, now)
        return if (additional == null) base else minOf(base, maxOf(additional, now + minimumDelay))
    }
}

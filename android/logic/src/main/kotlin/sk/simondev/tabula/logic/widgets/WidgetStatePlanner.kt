package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.uuidString
import sk.simondev.tabula.logic.thenByText
import java.time.Instant
import java.time.ZoneId

// Timeline planning for the *Homework* and *Next exam* widgets, next to the Now & Next planner (whose cut and reload rules they share).

/** One entry of a state-based widget timeline: [state] from [date] until the next entry. */
data class WidgetStateEntry<State>(val date: Instant, val state: State)

/** A planned timeline of states. */
data class WidgetStatePlan<State>(
    /** Ascending by date, the first at "now"; never empty. */
    val entries: List<WidgetStateEntry<State>>,
    /** When to plan again. */
    val reloadDate: Instant,
    /** The calendar context the instants were computed in (null without a snapshot). */
    val context: CalendarContext?,
)

/** The last day the snapshot covers: its last day, else a week after the day it was written. */
private fun coverageLastDay(snapshot: WidgetSnapshot, context: CalendarContext): LocalDate =
    snapshot.lastDay ?: context.localDate(snapshot.generatedAt).adding(days = WidgetSnapshotBuilder.fallbackCoveredDays)

private fun midnights(from: LocalDate, through: LocalDate, context: CalendarContext): Set<Instant> =
    // At most `maxEntries` midnights matter; do not walk months for a far exam.
    generateSequence(from) { it.adding(days = 1) }.takeWhile { it <= through }.take(WidgetTimelinePlanner.maxEntries)
        .map { context.startOfDay(it.adding(days = 1)) }.toSet()

private fun <State> assemble(
    now: Instant, boundaries: Set<Instant>, first: LocalDate, last: LocalDate, context: CalendarContext, state: (Instant) -> State,
): WidgetStatePlan<State> {
    val coverageEnd = context.startOfDay(last.adding(days = 1))
    val (dates, reloadDate) = WidgetTimelinePlanner.schedule(now, boundaries, midnights(first, last, context), coverageEnd)
    return WidgetStatePlan((listOf(now) + dates).map { WidgetStateEntry(it, state(it)) }, reloadDate, context)
}

private fun <State> single(now: Instant, state: State, context: CalendarContext?) =
    WidgetStatePlan(listOf(WidgetStateEntry(now, state)), now + WidgetTimelinePlanner.unavailableRetry, context)

// Homework

/** What the Homework widget lists at one instant. */
data class HomeworkList(
    /** Overdue tasks first (oldest first), then by due date / time. */
    val rows: List<Row>,
    /** Every overdue task at the instant, listed or not. */
    val overdueTotal: Int,
    /** Overdue tasks the snapshot did not list. */
    val unlistedOverdue: Int,
    /** The true number of open tasks (the snapshot's `openTaskCount`, at least [knownTotal]). */
    val total: Int,
) {
    /** One open task; [isOverdue]: past its due date / time at the instant. */
    data class Row(val task: WidgetSnapshot.DueTask, val isOverdue: Boolean)

    /** Open tasks known to the widget (overdue + due within a week), listed or not. */
    val knownTotal: Int get() = rows.size + unlistedOverdue
}

/** The Homework widget's state. */
sealed interface HomeworkState {
    data class Tasks(val list: HomeworkList) : HomeworkState
    data class NotAvailable(val reason: NowNextState.Unavailable) : HomeworkState
}

/**
 * State at an instant = the snapshot's overdue list + its tasks due within 7 days, with "overdue" re-evaluated at the instant (a task due 16:00 is
 * overdue from 16:01, the Tasks tab's rule). Entries: `now`, every midnight of the covered days (relative texts change) and one minute after each
 * due time.
 */
object HomeworkPlanner {
    fun plan(snapshot: WidgetSnapshot?, now: Instant, deviceTimeZone: ZoneId): WidgetStatePlan<HomeworkState> {
        if (snapshot == null) return single(now, HomeworkState.NotAvailable(NowNextState.Unavailable.noSnapshot), null)
        val context = WidgetTimelinePlanner.context(snapshot, deviceTimeZone)
        val first = state(snapshot, now, context)
        if (first is HomeworkState.NotAvailable) return single(now, first, context)
        val last = coverageLastDay(snapshot, context)
        val boundaries = WidgetTimelinePlanner.taskDueBoundaries(snapshot, now, context, last).toSet()
        return assemble(now, boundaries, context.localDate(now), last, context) { state(snapshot, it, context) }
    }

    /** The state at [instant]. */
    fun state(snapshot: WidgetSnapshot, instant: Instant, context: CalendarContext): HomeworkState {
        val local = context.local(instant)
        if (local.date > coverageLastDay(snapshot, context)) return HomeworkState.NotAvailable(NowNextState.Unavailable.outdated)
        fun isOverdue(task: WidgetSnapshot.DueTask) =
            if (task.dueDate != local.date) task.dueDate < local.date else task.dueTime != null && task.dueTime < local.time
        val rows = (snapshot.overdueTasks + snapshot.tasks).map { HomeworkList.Row(it, isOverdue(it)) }.sortedWith(order)
        val unlisted = maxOf(0, snapshot.overdueTaskCount - snapshot.overdueTasks.size)
        return HomeworkState.Tasks(HomeworkList(
            rows, snapshot.overdueTaskCount + snapshot.tasks.count(::isOverdue), unlisted, maxOf(snapshot.openTaskCount ?: 0, rows.size + unlisted),
        ))
    }

    /** Overdue before open; then due date, due time (a task without a time after those with one), priority (highest first), title, id. */
    internal val order: Comparator<HomeworkList.Row> = compareByDescending<HomeworkList.Row> { it.isOverdue }.thenBy { it.task.dueDate }
        .thenBy { it.task.dueTime?.minuteOfDay ?: Int.MAX_VALUE }.thenByDescending { it.task.priority }.thenByText { it.task.title }
        .thenBy { it.task.id.uuidString }
}

// Next exam

/** The Next exam widget's state. */
sealed interface ExamState {
    /** Where the exam is today. */
    sealed interface Phase {
        /** Before the start: a live countdown to [start]. */
        data class BeforeStart(val start: Instant) : Phase
        /** No start time: "Today". */
        data object AllDay : Phase
        data class InProgress(val start: Instant, val end: Instant) : Phase
        /** After the start; the exam has no known end. */
        data class Started(val start: Instant) : Phase
        data object Finished : Phase
    }

    /** The exam is on a later day. */
    data class Upcoming(val exam: WidgetSnapshot.UpcomingExam, val daysUntil: Int) : ExamState
    /** The exam is today. */
    data class Today(val exam: WidgetSnapshot.UpcomingExam, val phase: Phase) : ExamState
    /** No upcoming exam. */
    data object None : ExamState
    data class NotAvailable(val reason: NowNextState.Unavailable) : ExamState
}

/**
 * State at an instant = the snapshot's next exam relative to today. Entries: `now`, each midnight up to the last listed exam's day, every exam's
 * start and end. When every listed exam has passed the next one is unknown until the app writes again (`outdated`).
 */
object ExamPlanner {
    fun plan(snapshot: WidgetSnapshot?, now: Instant, deviceTimeZone: ZoneId): WidgetStatePlan<ExamState> {
        if (snapshot == null) return single(now, ExamState.NotAvailable(NowNextState.Unavailable.noSnapshot), null)
        val context = WidgetTimelinePlanner.context(snapshot, deviceTimeZone)
        val first = state(snapshot, now, context)
        if (first is ExamState.NotAvailable) return single(now, first, context)
        val today = context.localDate(now)
        val exams = snapshot.upcomingExams.filter { it.date >= today }
        val boundaries = HashSet<Instant>()
        for (exam in exams) {
            val start = exam.start ?: continue
            boundaries += context.date(exam.date, start)
            if (exam.end != null && exam.end > start) boundaries += context.date(exam.date, exam.end)
        }
        val last = exams.lastOrNull()?.date ?: coverageLastDay(snapshot, context)
        return assemble(now, boundaries, today, last, context) { state(snapshot, it, context) }
    }

    /**
     * The state at [instant]: the first listed exam that has not ended (an exam without a valid end lasts until midnight); a day's earlier exam
     * hands over to the later one when it ends.
     */
    fun state(snapshot: WidgetSnapshot, instant: Instant, context: CalendarContext): ExamState {
        val today = context.localDate(instant)
        val exams = snapshot.upcomingExams
        val exam = exams.firstOrNull { !isOver(it, instant, today, context) }
        if (exam == null) {
            // Everything listed is over: the last one finished today, else nothing is known (a full list may hide later exams; so may a
            // snapshot older than its covered days).
            val last = exams.lastOrNull()
            return when {
                last != null && last.date == today -> ExamState.Today(last, ExamState.Phase.Finished)
                exams.size >= WidgetSnapshotBuilder.maxExams || today > coverageLastDay(snapshot, context) ->
                    ExamState.NotAvailable(NowNextState.Unavailable.outdated)
                else -> ExamState.None
            }
        }
        val daysUntil = today.days(to = exam.date)
        if (daysUntil > 0) return ExamState.Upcoming(exam, daysUntil)
        val start = exam.start?.let { context.date(exam.date, it) } ?: return ExamState.Today(exam, ExamState.Phase.AllDay)
        return ExamState.Today(exam, when {
            instant < start -> ExamState.Phase.BeforeStart(start)
            exam.end == null || exam.end <= exam.start -> ExamState.Phase.Started(start)
            else -> ExamState.Phase.InProgress(start, context.date(exam.date, exam.end))
        })
    }

    private fun isOver(exam: WidgetSnapshot.UpcomingExam, instant: Instant, today: LocalDate, context: CalendarContext): Boolean =
        if (exam.date != today) exam.date < today
        else exam.start != null && exam.end != null && exam.end > exam.start && instant >= context.date(exam.date, exam.end)
}

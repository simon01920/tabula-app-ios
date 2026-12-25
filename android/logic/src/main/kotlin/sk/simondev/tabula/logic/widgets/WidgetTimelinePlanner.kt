package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.Weekday
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** What Now & Next shows at one instant. [next]: the next lesson shown, if any. */
sealed interface NowNextState {
    /** Why nothing can be shown. */
    enum class Unavailable {
        /** No snapshot (the app never ran, unreadable file). */
        noSnapshot,
        /** The app has no timetable yet (onboarding). */
        noTimetable,
        /** "Today" lies outside the snapshot's days. */
        outdated,
    }

    val next: WidgetSnapshot.Lesson?

    /** A lesson is in progress; [next] is the following lesson (maybe on a later day). */
    data class Current(val lesson: WidgetSnapshot.Lesson, override val next: WidgetSnapshot.Lesson?) : NowNextState
    /** Before the first lesson or between lessons; the lesson starts later today. */
    data class Upcoming(val lesson: WidgetSnapshot.Lesson, val isFirstOfDay: Boolean) : NowNextState { override val next get() = lesson }
    /** Today's lessons are over. */
    data class DayOver(override val next: WidgetSnapshot.Lesson?) : NowNextState
    /** No lessons today. */
    data class Free(override val next: WidgetSnapshot.Lesson?) : NowNextState
    /** A holiday covers today. */
    data class Holiday(val name: String?, override val next: WidgetSnapshot.Lesson?) : NowNextState
    data class DayCancelled(val note: String?, override val next: WidgetSnapshot.Lesson?) : NowNextState
    /** Nothing to show; the widget offers to open the app. */
    data class NotAvailable(val reason: Unavailable) : NowNextState { override val next get() = null }
}

/** One timeline entry: what to show from [date] until the next entry. */
data class NowNextTimelineEntry(
    val date: Instant,
    val state: NowNextState,
    /** Lessons after the shown next lesson on the same day (at most [WidgetTimelinePlanner.maxLaterLessons]), for the medium size. */
    val laterLessons: List<WidgetSnapshot.Lesson> = emptyList(),
)

/** A planned timeline. */
data class NowNextTimelinePlan(
    /** Ascending by date, the first at "now"; never empty. */
    val entries: List<NowNextTimelineEntry>,
    /** When to plan again. */
    val reloadDate: Instant,
    /** The calendar context the instants were computed in (null without a snapshot). */
    val context: CalendarContext?,
)

/**
 * Plans a widget timeline from a [WidgetSnapshot]: the entry dates, the Now & Next state of each entry and the reload date. Android has no widget
 * timelines: the app draws the first entry and sets an alarm for the next one.
 *
 * The state at an instant mirrors `ScheduleResolver.nowAndNext` + `TodayState.make` exactly: half-open lesson boundaries, cancelled lessons
 * ignored, the current lesson of overlapping ones is the one that started last; before/between lessons → "upcoming"; after the last lesson →
 * "day over"; a day without lessons → holiday / cancelled day / free day, each with the next lesson.
 *
 * Entries: `now`, then every start and end of a lesson that takes place, and every midnight of the covered days ("tomorrow" becomes "today"), at
 * most [maxEntries]. The live remaining time is NOT an entry: views count by themselves.
 *
 * Instants come from the snapshot's wall-clock values in the zone that applies now. A day outside the covered range is `outdated`: the widget
 * asks to open the app instead of guessing.
 *
 * Reload: when the list was cut at [maxEntries], at its last midnight; otherwise at the end of the covered range; for an unavailable state
 * [unavailableRetry] later. Always at most [maxReloadInterval] after now.
 */
object WidgetTimelinePlanner {
    /** Upper bound of entries per timeline. */
    const val maxEntries = 29
    /** Lessons listed after the next one. */
    const val maxLaterLessons = 3
    /** Reload delay while nothing can be shown. */
    val unavailableRetry: Duration = Duration.ofHours(6)
    val maxReloadInterval: Duration = Duration.ofHours(6)

    /** The calendar context the snapshot is planned in on a device in [deviceTimeZone]. */
    fun context(snapshot: WidgetSnapshot, deviceTimeZone: ZoneId) = CalendarContext(snapshot.effectiveTimeZone(deviceTimeZone), Weekday.monday)

    /**
     * The timeline from [now]. [includeCancelledBoundaries] also puts entries at the start / end of cancelled lessons (the Today widget lists them
     * struck through and drops them when over). [includeTaskDueBoundaries] adds an entry one minute after each due time of a listed task (the
     * large Today widget's "Due today" list flips a task to overdue then).
     */
    fun plan(
        snapshot: WidgetSnapshot?, now: Instant, deviceTimeZone: ZoneId, includeCancelledBoundaries: Boolean = false,
        includeTaskDueBoundaries: Boolean = false,
    ): NowNextTimelinePlan {
        val context = snapshot?.let { context(it, deviceTimeZone) }
        val timed = if (snapshot == null || context == null) null else TimedLessons(snapshot, context)
        val first = timed?.let { entry(it, now) } ?: NowNextTimelineEntry(now, NowNextState.NotAvailable(NowNextState.Unavailable.noSnapshot))
        if (snapshot == null || context == null || first.state is NowNextState.NotAvailable) {
            return NowNextTimelinePlan(listOf(first), now + unavailableRetry, context)
        }
        val boundaries = HashSet<Instant>()
        for (lesson in snapshot.days.flatMap { it.lessons }) {
            if (lesson.takesPlace || includeCancelledBoundaries) boundaries += listOf(lesson.start(context), lesson.end(context))
        }
        if (includeTaskDueBoundaries) boundaries += taskDueBoundaries(snapshot, now, context, snapshot.lastDay)
        val midnights = snapshot.days.map { context.startOfDay(it.date.adding(days = 1)) }.toSet()
        val coverageEnd = snapshot.lastDay?.let { context.startOfDay(it.adding(days = 1)) } ?: now
        val (dates, reloadDate) = schedule(now, boundaries, midnights, coverageEnd)
        return NowNextTimelinePlan(listOf(first) + dates.map { entry(timed!!, it) }, reloadDate, context)
    }

    /** One minute after each due time of a listed task from today through [last]: overdue once the minute has passed. */
    internal fun taskDueBoundaries(snapshot: WidgetSnapshot, now: Instant, context: CalendarContext, last: LocalDate?): List<Instant> {
        val today = context.localDate(now)
        return snapshot.tasks.mapNotNull { task ->
            val time = task.dueTime
            if (time == null || last == null || task.dueDate < today || task.dueDate > last) null else context.date(task.dueDate, time).plusSeconds(60)
        }
    }

    /**
     * The entry dates after [now] and the reload date. A list that is cut ends at the last midnight inside the kept range: if the reload comes
     * late, the last state (the next day's "first lesson") stays valid for hours instead of a mid-day state that is wrong minutes later.
     */
    internal fun schedule(now: Instant, boundaries: Set<Instant>, midnights: Set<Instant>, coverageEnd: Instant): Pair<List<Instant>, Instant> {
        val future = (boundaries + midnights).filter { it > now }.sorted()
        var kept = future.take(maxEntries - 1)
        val isCut = kept.size < future.size
        if (isCut) kept.indexOfLast { it in midnights }.let { if (it >= 0) kept = kept.take(it + 1) }
        val natural = if (isCut) kept.lastOrNull() ?: now else maxOf(coverageEnd, now)
        return kept to minOf(natural, now + maxReloadInterval)
    }

    /** The entry (state + later lessons) at [instant]. */
    fun entry(snapshot: WidgetSnapshot, instant: Instant, context: CalendarContext): NowNextTimelineEntry = entry(TimedLessons(snapshot, context), instant)

    /** The state at [instant]. */
    fun state(snapshot: WidgetSnapshot, instant: Instant, context: CalendarContext): NowNextState = state(TimedLessons(snapshot, context), instant)

    private fun entry(timed: TimedLessons, instant: Instant): NowNextTimelineEntry {
        val state = state(timed, instant)
        val next = state.next ?: return NowNextTimelineEntry(instant, state)
        val nextStart = next.start(timed.context)
        val later = timed.active(next.date).orEmpty().filter { it.lesson.id != next.id && it.start >= nextStart && it.start > instant }
        return NowNextTimelineEntry(instant, state, later.take(maxLaterLessons).map { it.lesson })
    }

    private fun state(timed: TimedLessons, instant: Instant): NowNextState {
        if (!timed.snapshot.hasTimetable) return NowNextState.NotAvailable(NowNextState.Unavailable.noTimetable)
        val today = timed.context.localDate(instant)
        val day = timed.snapshot.day(today) ?: return NowNextState.NotAvailable(NowNextState.Unavailable.outdated)
        val lessons = timed.active(today).orEmpty()
        val current = lessons.filter { instant >= it.start && instant < it.end }
            .maxWithOrNull(compareBy<TimedLessons.Item> { it.start }.thenByDescending { it.end }.thenByDescending { it.lesson.id })
        val next = nextLesson(timed, instant, today)
        return when {
            current != null -> NowNextState.Current(current.lesson, next)
            lessons.isEmpty() -> when (day.kind) {
                WidgetSnapshot.Day.Kind.holiday -> NowNextState.Holiday(day.note, next)
                WidgetSnapshot.Day.Kind.cancelled -> NowNextState.DayCancelled(day.note, next)
                WidgetSnapshot.Day.Kind.school, WidgetSnapshot.Day.Kind.free -> NowNextState.Free(next)
            }
            // Before the first lesson or between lessons; only "upcoming" when the next lesson is today.
            instant < lessons.maxOf { it.end } && next != null && next.date == today ->
                NowNextState.Upcoming(next, isFirstOfDay = instant < lessons[0].start)
            else -> NowNextState.DayOver(next)
        }
    }

    /**
     * The first lesson that takes place and starts after [instant]: today, the later covered days, then the snapshot's following lesson.
     */
    private fun nextLesson(timed: TimedLessons, instant: Instant, today: LocalDate): WidgetSnapshot.Lesson? =
        timed.snapshot.days.asSequence().filter { it.date >= today }
            .firstNotNullOfOrNull { day -> timed.active(day.date)?.firstOrNull { it.start > instant }?.lesson }
            ?: timed.snapshot.followingLesson?.takeIf { it.start(timed.context) > instant }
}

/** The snapshot's lessons as instants in one planning context; each day is resolved and sorted at most once. */
internal class TimedLessons(val snapshot: WidgetSnapshot, val context: CalendarContext) {
    /** One lesson that takes place, with its instants. */
    class Item(val lesson: WidgetSnapshot.Lesson, val start: Instant, val end: Instant)

    private val days = HashMap<LocalDate, List<Item>?>()

    /** The lessons of the covered day [date] that take place, by (start, end, id); null when it is not covered. */
    fun active(date: LocalDate): List<Item>? = days.getOrPut(date) { snapshot.day(date)?.let { active(it, context) } }

    companion object {
        fun active(day: WidgetSnapshot.Day, context: CalendarContext): List<Item> = day.lessons.filter { it.takesPlace }
            .map { Item(it, it.start(context), it.end(context)) }.sortedWith(compareBy({ it.start }, { it.end }, { it.lesson.id }))
    }
}

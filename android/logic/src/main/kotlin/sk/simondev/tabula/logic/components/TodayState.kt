package sk.simondev.tabula.logic.components

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.DayResolution
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.logic.editors.EditorText
import java.time.Instant

/** One row of a day's timeline. */
sealed interface TodayItem {
    /** Where a lesson is relative to "now". */
    enum class Timing { past, current, upcoming }

    /** What fills a gap between lessons. */
    enum class GapKind {
        /** A lunch period of the day's bell schedule lies in the gap. */
        lunch,
        /** At least one whole lesson period of the bell schedule is free. */
        freePeriod,
        /** A short break. */
        breakTime,
    }

    val id: String
    /** Null for gaps. */
    val timing: Timing? get() = null
    /** Minutes of a gap (0 for lessons). */
    val gapMinutes: Int get() = 0

    data class Lesson(val lesson: ResolvedLesson, val reasons: List<ModificationReason>, override val timing: Timing) : TodayItem {
        override val id get() = lesson.id.rawValue
    }

    data class Gap(val start: LocalTime, val end: LocalTime, val kind: GapKind) : TodayItem {
        override val id get() = "gap:${start.isoString}-${end.isoString}"
        override val gapMinutes get() = start.minutes(to = end)
    }
}

/**
 * The Today tab: the Now & Next header and today's timeline, plus the next school day's lessons once today has nothing left. Built from
 * `ScheduleResolver.nowAndNext`, so the header follows the engine's half-open boundaries. Rebuild it once a minute.
 */
data class TodayState(
    val date: LocalDate,
    val header: Header,
    /** Today's lessons (cancelled ones included, struck through) with separators. */
    val items: List<TodayItem>,
    /** When today has nothing left: the next school day's schedule (the day of the header's next lesson). */
    val upcomingDay: DaySchedule?,
    /** Its timeline (all upcoming). */
    val upcomingItems: List<TodayItem>,
    /** The last day of the holiday shown by a `Holiday` header ("until Fri, Oct 30"). */
    val holidayEnd: LocalDate?,
    /** Today's rotation position ("Week B"), for the navigation subtitle. */
    val cycle: CycleLabel?,
) {
    /** The Now & Next header. [next]: the next lesson it shows (maybe on a later day), if any. */
    sealed interface Header {
        val next: ResolvedLesson?

        /** A lesson is in progress. */
        data class Current(val lesson: ResolvedLesson, override val next: ResolvedLesson?) : Header
        /** Before the first lesson or between lessons: [lesson] starts later today. */
        data class Upcoming(val lesson: ResolvedLesson, val isFirstOfDay: Boolean) : Header { override val next get() = lesson }
        /** Today's lessons are over. */
        data class DayOver(override val next: ResolvedLesson?) : Header
        /** No lessons today (weekend, free day). */
        data class Free(override val next: ResolvedLesson?) : Header
        /** A holiday/break covers today ([name] = the break's user name). */
        data class Holiday(val name: String?, override val next: ResolvedLesson?) : Header
        /** Today was cancelled ("cancel day" with an optional user note). */
        data class DayCancelled(val note: String?, override val next: ResolvedLesson?) : Header
    }

    /** "Rest of today": today's lessons that have not started yet, minus what the hero already shows. Gaps are dropped. */
    val remainingItems: List<TodayItem>
        get() = items.filter { it.timing == TodayItem.Timing.upcoming && it.id != header.next?.id?.rawValue }

    /** "Earlier today": the lessons that are over (a collapsed disclosure). */
    val earlierItems: List<TodayItem> get() = items.filter { it.timing == TodayItem.Timing.past }

    /** Modification reasons of every listed occurrence (for the header's badge and TalkBack sentence). */
    val reasonsByOccurrence: Map<OccurrenceID, List<ModificationReason>>
        get() = (items + upcomingItems).filterIsInstance<TodayItem.Lesson>().filter { it.reasons.isNotEmpty() }
            .associate { it.lesson.id to it.reasons }

    companion object {
        /**
         * What to bring for [items] (a day's timeline): the visible bring lists of the lessons that take place, in lesson order, without
         * repeats (case-insensitive).
         */
        fun bringList(items: List<TodayItem>, visibility: FieldVisibility): List<String> =
            items.filterIsInstance<TodayItem.Lesson>().filter { it.lesson.status != ResolvedLesson.Status.cancelled }
                .flatMap { VisibleLessonFields.of(it.lesson, visibility).bringList }.distinctBy { it.lowercase() }

        /** Builds the state at [now]. [database] provides break names, cancel-day notes and bell schedules (for gap kinds). */
        fun make(now: Instant, resolver: ScheduleResolver, database: TabulaDatabase): TodayState {
            val today = resolver.context.localDate(now)
            val resolution = resolver.resolution(today)
            val schedule = resolution.schedule
            val nowNext = resolver.nowAndNext(now)
            val current = nowNext.current
            val next = nowNext.next
            var holiday: CalendarBreak? = null
            fun holiday(id: EntityID<CalendarBreak>): Header {
                holiday = database.breaks.firstOrNull { it.id == id }
                return Header.Holiday(EditorText.trimmedOrNil(holiday?.name), next)
            }
            val cancelledBy = schedule.cancellingOverrideID
            val activeBreak = schedule.activeBreakID
            val header = when (val state = nowNext.state) {
                NowNext.State.InLesson -> if (current != null) Header.Current(current, next) else Header.DayOver(next)
                NowNext.State.BeforeFirstLesson, NowNext.State.BetweenLessons ->
                    if (next != null && next.date == today) Header.Upcoming(next, isFirstOfDay = state == NowNext.State.BeforeFirstLesson)
                    else Header.DayOver(next)
                NowNext.State.AfterLastLesson -> Header.DayOver(next)
                is NowNext.State.InBreak -> holiday(state.breakID)
                NowNext.State.NoLessonsToday -> when {
                    cancelledBy != null -> {
                        val change = database.overrides.firstOrNull { it.id == cancelledBy }?.change
                        Header.DayCancelled(EditorText.trimmedOrNil((change as? OverrideChange.CancelDay)?.note), next)
                    }
                    activeBreak != null -> holiday(activeBreak)
                    else -> Header.Free(next)
                }
            }
            val upcoming = if (header is Header.Current || header is Header.Upcoming || next == null || next.date == today) null
            else resolver.resolution(next.date)
            return TodayState(
                today, header, timeline(resolution, database, now), upcoming?.schedule, upcoming?.let { timeline(it, database, now) }.orEmpty(),
                holiday?.range?.end, CycleLabel.of(schedule, resolver.timetable.rotation),
            )
        }

        private fun timeline(resolution: DayResolution, database: TabulaDatabase, now: Instant): List<TodayItem> {
            val bell = database.bellSchedules.firstOrNull { it.id == resolution.schedule.bellScheduleID && !it.isDeleted }
            return timeline(resolution.schedule.entries, resolution, bell, now)
        }

        /**
         * Lessons in wall-clock order with a gap item wherever time passes between the end of everything so far and the next start. Gaps are
         * measured between lessons that take place; cancelled lessons are listed but do not close a gap.
         */
        fun timeline(entries: List<ResolvedLesson>, resolution: DayResolution, bell: BellSchedule?, now: Instant): List<TodayItem> {
            val items = mutableListOf<TodayItem>()
            var latestEnd: LocalTime? = null
            for (entry in entries) {
                val isCancelled = entry.status == ResolvedLesson.Status.cancelled
                val gapStart = latestEnd
                if (!isCancelled && gapStart != null && gapStart < entry.startTime) {
                    items += TodayItem.Gap(gapStart, entry.startTime, gapKind(gapStart, entry.startTime, bell))
                }
                val timing = when {
                    entry.end <= now -> TodayItem.Timing.past
                    entry.start <= now && !isCancelled -> TodayItem.Timing.current
                    else -> TodayItem.Timing.upcoming
                }
                items += TodayItem.Lesson(entry, resolution.reasons(entry.id), timing)
                if (!isCancelled) latestEnd = maxOf(latestEnd ?: entry.endTime, entry.endTime)
            }
            return items
        }

        /** What a gap from [start] to [end] is, from the day's bell schedule (a plain break without one). */
        fun gapKind(start: LocalTime, end: LocalTime, bell: BellSchedule?): TodayItem.GapKind {
            val inside = bell?.periods.orEmpty().filter { it.start < end && start < it.end }
            return when {
                inside.any { it.kind == PeriodKind.lunch } -> TodayItem.GapKind.lunch
                inside.any { it.kind == PeriodKind.lesson && start <= it.start && it.end <= end } -> TodayItem.GapKind.freePeriod
                else -> TodayItem.GapKind.breakTime
            }
        }
    }
}

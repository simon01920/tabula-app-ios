package sk.simondev.tabula.logic.components

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.FieldVisibility
import sk.simondev.tabula.core.model.ResolvedLesson
import sk.simondev.tabula.logic.exams.ExamRow
import sk.simondev.tabula.logic.exams.ExamTexts
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.formatting.TimetableFormatter.ContextualDateStyle
import sk.simondev.tabula.logic.formatting.TimetableFormatter.DateStyle
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.logic.widgets.WidgetCountdownBuilder
import java.time.Duration
import java.time.Instant
import kotlin.math.ceil

/** The five moments of the Today hero. */
enum class TodayMoment { beforeSchool, breakTime, inLesson, afterSchool, dayOff }

/** The hero moment of this header. */
val TodayState.Header.moment: TodayMoment
    get() = when (this) {
        is TodayState.Header.Current -> TodayMoment.inLesson
        is TodayState.Header.Upcoming -> if (isFirstOfDay) TodayMoment.beforeSchool else TodayMoment.breakTime
        is TodayState.Header.DayOver -> TodayMoment.afterSchool
        is TodayState.Header.Free, is TodayState.Header.Holiday, is TodayState.Header.DayCancelled -> TodayMoment.dayOff
    }

/**
 * The strings of the Today hero and its rows. Countdowns are whole minutes rounded up ("1 min left" with 20 s to go), never seconds;
 * durations reuse the widgets' units, so Today, widgets and live updates say the same thing.
 */
class TodayHeroText(val renderer: LocalizedTextRenderer, val visibility: FieldVisibility) {
    // Countdowns

    /** "25 min left" / "1 h 5 min left". */
    fun left(until: Instant, now: Instant): String = renderer.format("widget.countdown.leftPhrase", duration(until, now))

    /** "in 2 min" / "in 1 h 30 min". */
    fun startsIn(start: Instant, now: Instant): String = renderer.format("widget.countdown.inPhrase", duration(start, now))

    /** "until 10:45" (the end of the current lesson). */
    fun until(time: LocalTime): String = renderer.format("today.hero.until", renderer.formatter.time(time))

    /** "until Fri, Oct 30" (the last day of a holiday; the year only when it is not this year). */
    fun until(date: LocalDate, today: LocalDate): String =
        renderer.format("today.hero.untilDate", renderer.formatter.contextualDate(date, today, ContextualDateStyle.abbreviated))

    // Lessons

    /** The lesson's place: its visible room and building ("214", "214, Building A"); null when both are absent. */
    fun place(lesson: ResolvedLesson): String? = VisibleLessonFields.of(lesson, visibility)
        .let { listOfNotNull(it.room, it.building) }.ifEmpty { null }?.let(renderer::joined)

    /** When a lesson starts: "10:55" today, "Tomorrow, 8:00", "Mon, Oct 19, 8:00" later. */
    fun start(lesson: ResolvedLesson, today: LocalDate): String {
        val time = renderer.formatter.time(lesson.startTime)
        if (lesson.date == today) return time
        val day = if (lesson.date == today.adding(days = 1)) renderer.string("today.header.tomorrow")
        else renderer.formatter.date(lesson.date, DateStyle.weekdayDayMonth)
        return renderer.format("today.header.dayAndTime", day, time)
    }

    /** The one-line lesson: "10:55 · Biology · 214" (without a place: "10:55 · Biology"). */
    fun line(lesson: ResolvedLesson, today: LocalDate): String {
        val start = start(lesson, today)
        val place = place(lesson) ?: return renderer.format("today.hero.lesson", start, lesson.subject.name)
        return renderer.format("today.hero.lessonPlace", start, lesson.subject.name, place)
    }

    /** "What to bring: atlas, ruler"; null for an empty list. */
    fun bring(items: List<String>): String? =
        if (items.isEmpty()) null else renderer.format("today.hero.bring", renderer.formatter.list(items))

    // Day off

    /** Symbol, title and detail of a day without lessons left. */
    data class DayOff(val symbolName: String, val title: String, val detail: String?)

    /**
     * The holiday's name (or "Holidays") with "until Fri, Oct 30", "No lessons today", or "Lessons are cancelled today" with the user's note.
     */
    fun dayOff(header: TodayState.Header, holidayEnd: LocalDate?, today: LocalDate): DayOff = when (header) {
        is TodayState.Header.Holiday -> DayOff(
            AppSymbol.holiday.rawValue, header.name ?: renderer.string("today.header.holiday"), holidayEnd?.let { until(it, today) },
        )
        is TodayState.Header.DayCancelled ->
            DayOff(AppSymbol.cancelledDay.rawValue, renderer.string("today.header.dayCancelled"), header.note)
        is TodayState.Header.DayOver -> DayOff(AppSymbol.completed.rawValue, renderer.string("widget.dayOver"), null)
        // The Timetable's "no lessons" symbol, not the Today tab's sun (one meaning per symbol).
        else -> DayOff("moon.zzz", renderer.string("today.header.free"), null)
    }

    // TalkBack

    /**
     * The hero as one TalkBack sentence, in the reading order of the card (subject, room, time left, next lesson; the teacher last). [bring]
     * is the list the card shows.
     */
    fun accessibilityLabel(state: TodayState, now: Instant, bring: List<String>): String {
        val today = state.date
        val header = state.header
        fun lesson(lesson: ResolvedLesson) = listOfNotNull(
            lesson.subject.name, place(lesson)?.let { renderer.format("a11y.lesson.room", it) },
            LessonStatusBadgeModel.make(lesson.status, state.reasonsByOccurrence[lesson.id].orEmpty())?.let { renderer.string(it.titleKey) },
        )
        fun next(lesson: ResolvedLesson?, captionKey: String) =
            if (lesson == null) listOf(renderer.string("today.header.nothingAhead")) else listOf(renderer.string(captionKey), line(lesson, today))
        val parts = when (header) {
            is TodayState.Header.Current -> listOf(renderer.string("now.marker")) + lesson(header.lesson) + listOf(
                left(header.lesson.end, now),
                renderer.format("widget.nowNext.a11y.endsAt", renderer.formatter.time(header.lesson.endTime)),
            ) + header.next?.let { next(it, "today.header.next") }.orEmpty() + listOfNotNull(
                VisibleLessonFields.of(header.lesson, visibility).teacher?.let { renderer.format("a11y.lesson.teacher", it) },
            )
            is TodayState.Header.Upcoming ->
                listOf(renderer.string(if (header.isFirstOfDay) "today.header.first" else "today.header.next")) + lesson(header.lesson) + listOf(
                    startsIn(header.lesson.start, now),
                    renderer.format("widget.nowNext.a11y.startsAt", renderer.formatter.time(header.lesson.startTime)),
                )
            else -> dayOff(header, state.holidayEnd, today).let { listOfNotNull(it.title, it.detail) } +
                next(header.next, "today.header.nextLesson")
        }
        return renderer.joined(parts + listOfNotNull(bring(bring)))
    }

    // Screen texts

    /** The navigation subtitle: "Tue, Oct 13 · Week B". */
    fun subtitle(state: TodayState): String {
        val date = renderer.formatter.contextualDate(state.date, today = state.date, style = ContextualDateStyle.abbreviated)
        return if (state.cycle == null) date else renderer.format("today.subtitle.withCycle", date, state.cycle.text(renderer))
    }

    /** The exam row's second line: "Thu, Oct 22 · in 9 days". */
    fun examWhen(row: ExamRow): String =
        ExamTexts(renderer).let { renderer.format("today.exam.when", it.date(row.exam.date), it.`when`(row.`when`)) }

    /** "1 overdue task" / "3 overdue tasks". */
    fun overdue(count: Int): String = renderer.format("today.tasks.overdueRow", count)

    private fun duration(until: Instant, now: Instant): String =
        WidgetCountdownBuilder(renderer).durationText(minutesLeft(until, now) * 60.0)

    companion object {
        /** Catalog keys this type formats at runtime. */
        val catalogKeys = listOf(
            "today.hero.until", "today.hero.untilDate", "today.hero.lesson", "today.hero.lessonPlace", "today.hero.bring",
            "today.subtitle.withCycle", "today.exam.when", "today.tasks.overdueRow",
        )

        /**
         * The bring list the hero shows: today's before school, the next school day's after school (pack your bag); none during the day or on
         * days off.
         */
        fun bringItems(state: TodayState, visibility: FieldVisibility): List<String> = when (state.header.moment) {
            TodayMoment.beforeSchool -> TodayState.bringList(state.items, visibility)
            TodayMoment.afterSchool -> TodayState.bringList(state.upcomingItems, visibility)
            TodayMoment.breakTime, TodayMoment.inLesson, TodayMoment.dayOff -> emptyList()
        }

        /** Whole minutes from [now] to [until], rounded up (20 s left has 1 min left); 0 once it is over. */
        fun minutesLeft(until: Instant, now: Instant): Int = maxOf(0, ceil(Duration.between(now, until).toMillis() / 60_000.0).toInt())
    }
}

package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.HourCycle
import sk.simondev.tabula.core.model.ResolvedLesson
import sk.simondev.tabula.core.model.SubjectSummary
import sk.simondev.tabula.logic.components.LessonStatusBadgeModel
import sk.simondev.tabula.logic.formatting.CatalogLookup
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.formatting.TextFormats
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.logic.formatting.TimetableFormatter.DateStyle
import sk.simondev.tabula.logic.reminders.ItemLink
import java.time.Duration
import java.time.Instant
import java.util.Locale

/**
 * Everything a Now & Next widget needs for one entry: every text (in the app's language, times with the app's 12/24 h setting), the live-timer
 * interval, the TalkBack sentence and the deep link. The texts reuse the Today header's catalog keys, so the widget and the Today tab use the
 * same words. The live remaining time is never a text: views count down [timer]; TalkBack names the end / start time instead.
 */
data class NowNextDisplay(
    /** The entry's date. */
    val date: Instant,
    val kind: Kind,
    /** "Now" / "Next" / "First Lesson" (lesson kinds only). */
    val caption: String? = null,
    /** "Time left" / "Starts in" (lesson kinds only). */
    val timerCaption: String? = null,
    /** Live countdown interval: lesson start…end (current), entry date…lesson start (upcoming). */
    val timer: ClosedRange<Instant>? = null,
    /** The next lesson after the main content (current → following lesson; status → next lesson). */
    val next: LessonLine? = null,
    /** "Next" (after a current lesson) / "Next Lesson" (after a status). */
    val nextCaption: String? = null,
    /** "Next: Biology 9:50": one line for small families. */
    val nextShort: String? = null,
    /** "No lessons in the next few weeks." (status without a next lesson). */
    val nothingAhead: String? = null,
    /** Further lessons on the next lesson's day (medium size). */
    val later: List<LessonLine> = emptyList(),
    /** One line without a live timer; for a current lesson the subject name shown before the timer. */
    val inlineText: String,
    /** One TalkBack sentence for the whole widget. */
    val accessibilityLabel: String,
    /** Where a tap goes. */
    val link: ItemLink = ItemLink.Today,
    /** Caption of the medium size's list: "Next" after a current lesson, else "Later". */
    val laterCaption: String = "",
    /** The live countdown with its unit word (lesson kinds only). */
    val countdown: WidgetCountdown? = null,
    /** "Next: BIO, 10:55" with the short subject name. */
    val nextCompact: String? = null,
    /** "8:00": the start of the next lesson. */
    val nextStartText: String? = null,
    /** Joins a lesson's details ("8:00–8:45 · 214") in the snapshot's language: the separator of its inline format. */
    val detailSeparator: String = NowNextPresenter.defaultDetailSeparator,
) {
    /** One lesson, formatted. */
    data class LessonLine(
        /** Occurrence ID. */
        val id: String,
        val subject: SubjectSummary,
        /** "8:55 – 9:40". */
        val timeRange: String,
        /** "8:55". */
        val startText: String,
        /** "8:55" today, "Tomorrow, 8:55", "Mon 19 Oct, 8:55" later. */
        val whenText: String,
        val room: String?,
        /** Status badge text ("Room changed", "Extra lesson"), if the lesson differs from the regular timetable. */
        val badgeText: String?,
        val start: Instant,
        /** ≥ [start]. */
        val end: Instant,
        /** The subject's short name, else letters derived from its name ("SJL"). */
        val shortName: String,
    ) {
        val name: String get() = subject.name
    }

    /** The main content. */
    sealed interface Kind {
        /** A lesson in progress. */
        data class Current(val lesson: LessonLine) : Kind
        /** The next lesson today. */
        data class Upcoming(val lesson: LessonLine) : Kind
        /** No lesson now or later today: why. */
        data class Status(val symbolName: String, val title: String, val detail: String?) : Kind
        /** Nothing can be shown: open the app. */
        data class NotAvailable(val title: String, val detail: String) : Kind
    }

    /** Fraction of the current lesson elapsed at [instant] (0…1), for static progress views. */
    fun progress(instant: Instant): Double =
        (kind as? Kind.Current)?.let { elapsedFraction(it.lesson.start, it.lesson.end, instant) } ?: 0.0
}

/** The elapsed part (0…1) of [start]…[end] at [instant]. */
internal fun elapsedFraction(start: Instant, end: Instant, instant: Instant): Double {
    val total = Duration.between(start, end).toMillis()
    return if (total <= 0) 1.0 else (Duration.between(start, instant).toMillis().toDouble() / total).coerceIn(0.0, 1.0)
}

/** Builds [NowNextDisplay] values. [context]: the one the instants were planned in. */
class NowNextPresenter(val renderer: LocalizedTextRenderer, val context: CalendarContext) {
    private fun joined(phrases: List<String?>) = renderer.joined(phrases.filterNotNull())

    /** The display of [entry]. */
    fun display(entry: NowNextTimelineEntry): NowNextDisplay {
        val today = context.localDate(entry.date)
        val later = entry.laterLessons.map { line(it, today) }
        val shown = when (val state = entry.state) {
            is NowNextState.Current -> current(entry, state, today)
            is NowNextState.Upcoming -> upcoming(entry, state, today)
            is NowNextState.NotAvailable -> {
                val (title, detail) = WidgetUnavailableText.texts(state.reason, renderer)
                return NowNextDisplay(
                    entry.date, NowNextDisplay.Kind.NotAvailable(title, detail), inlineText = title, accessibilityLabel = joined(listOf(title, detail)),
                    detailSeparator = detailSeparator(),
                )
            }
            else -> status(entry, state, today)
        }
        return shown.copy(
            later = later, detailSeparator = detailSeparator(), nextCompact = shown.next?.let(::nextCompact), nextStartText = shown.next?.startText,
            laterCaption = renderer.string(if (shown.kind is NowNextDisplay.Kind.Current) "today.header.next" else "widget.nowNext.later"),
            countdown = shown.timer?.let {
                val kind = if (shown.kind is NowNextDisplay.Kind.Current) WidgetCountdown.Kind.left else WidgetCountdown.Kind.untilStart
                WidgetCountdownBuilder(renderer).make(it.start, it.endInclusive, entry.date, kind, allowsSeconds = true)
            },
        )
    }

    private fun current(entry: NowNextTimelineEntry, state: NowNextState.Current, today: LocalDate): NowNextDisplay {
        val main = line(state.lesson, today)
        val next = state.next?.let { line(it, today) }
        val caption = renderer.string("today.header.now")
        return NowNextDisplay(
            entry.date, NowNextDisplay.Kind.Current(main), caption, renderer.string("today.header.timeLeft"), main.start..main.end, next,
            next?.let { renderer.string("today.header.next") }, next?.let(::nextShort), inlineText = main.shortName,
            accessibilityLabel = joined(
                listOf(caption) + lessonParts(main, state.lesson) +
                    renderer.format("widget.nowNext.a11y.endsAt", renderer.formatter.time(state.lesson.endTime)) +
                    next?.let { nextSentence(it, "today.header.next") },
            ),
        )
    }

    private fun upcoming(entry: NowNextTimelineEntry, state: NowNextState.Upcoming, today: LocalDate): NowNextDisplay {
        val main = line(state.lesson, today)
        val caption = renderer.string(if (state.isFirstOfDay) "today.header.first" else "today.header.next")
        return NowNextDisplay(
            entry.date, NowNextDisplay.Kind.Upcoming(main), caption, renderer.string("today.header.startsIn"),
            entry.date..maxOf(entry.date, main.start), inlineText = renderer.format("widget.nowNext.inline.next", main.startText, main.shortName),
            accessibilityLabel =
                joined(listOf(caption) + lessonParts(main, state.lesson) + renderer.format("widget.nowNext.a11y.startsAt", main.startText)),
        )
    }

    private fun status(entry: NowNextTimelineEntry, state: NowNextState, today: LocalDate): NowNextDisplay {
        val kind = statusKind(state)
        val next = state.next?.let { line(it, today) }
        val nothingAhead = if (next == null) renderer.string("today.header.nothingAhead") else null
        return NowNextDisplay(
            entry.date, kind, next = next, nextCaption = next?.let { renderer.string("today.header.nextLesson") }, nextShort = next?.let(::nextShort),
            nothingAhead = nothingAhead,
            // "Done for today" after school, else the next lesson in short form.
            inlineText = if (state is NowNextState.DayOver || next == null) kind.title else nextCompact(next),
            accessibilityLabel = joined(listOf(kind.title, kind.detail, next?.let { nextSentence(it, "today.header.nextLesson") }, nothingAhead)),
        )
    }

    internal fun line(lesson: WidgetSnapshot.Lesson, today: LocalDate): NowNextDisplay.LessonLine {
        val formatter = renderer.formatter
        val start = formatter.time(lesson.startTime)
        val day = when (lesson.date) {
            today -> null
            today.adding(days = 1) -> renderer.string("today.header.tomorrow")
            else -> formatter.date(lesson.date, DateStyle.weekdayDayMonth)
        }
        val badge = LessonStatusBadgeModel.make(lesson.status, lesson.reasons.orEmpty())
        return NowNextDisplay.LessonLine(
            lesson.id, lesson.subject, formatter.timeRange(lesson.startTime, lesson.endTime), start,
            if (day == null) start else renderer.format("today.header.dayAndTime", day, start), lesson.room,
            badge?.let { renderer.string(it.titleKey) }, lesson.start(context), lesson.end(context), SubjectAbbreviation.short(lesson.subject),
        )
    }

    /** "Next: BIO, 9:50". */
    private fun nextCompact(line: NowNextDisplay.LessonLine) = renderer.format("widget.nowNext.nextShort", line.shortName, line.whenText)

    /** "Next: Biology, 9:50". */
    private fun nextShort(line: NowNextDisplay.LessonLine) = renderer.format("widget.nowNext.nextShort", line.name, line.whenText)

    /** Subject, time, room and change, as in the Today header's TalkBack sentence. */
    internal fun lessonParts(line: NowNextDisplay.LessonLine, lesson: WidgetSnapshot.Lesson): List<String> = listOfNotNull(
        line.name, renderer.format("a11y.lesson.time", renderer.formatter.time(lesson.startTime), renderer.formatter.time(lesson.endTime)),
        line.room?.let { renderer.format("a11y.lesson.room", it) },
        when (lesson.status) {
            ResolvedLesson.Status.scheduled -> null
            ResolvedLesson.Status.cancelled -> renderer.string("a11y.lesson.cancelled")
            ResolvedLesson.Status.added -> renderer.string("a11y.lesson.added")
            ResolvedLesson.Status.modified ->
                if (lesson.reasons.isNullOrEmpty()) renderer.string("a11y.lesson.modified")
                else renderer.format("a11y.lesson.modifiedReasons", renderer.formatter.list(lesson.reasons.map { renderer.string(it.l10nKey) }))
        },
    )

    /** "Next, Tomorrow, 8:00, Biology, room 12". */
    private fun nextSentence(line: NowNextDisplay.LessonLine, captionKey: String): String =
        joined(listOf(renderer.string(captionKey), line.whenText, line.name, line.room?.let { renderer.format("a11y.lesson.room", it) }))

    private fun statusKind(state: NowNextState): NowNextDisplay.Kind.Status = when (state) {
        is NowNextState.DayOver -> NowNextDisplay.Kind.Status("checkmark.circle", renderer.string("widget.dayOver"), null)
        is NowNextState.Holiday -> {
            val holiday = renderer.string("today.header.holiday")
            NowNextDisplay.Kind.Status("beach.umbrella", state.name ?: holiday, if (state.name == null) null else holiday)
        }
        is NowNextState.DayCancelled -> NowNextDisplay.Kind.Status("xmark.circle", renderer.string("today.header.dayCancelled"), state.note)
        else -> NowNextDisplay.Kind.Status("sun.max", renderer.string("today.header.free"), null)
    }

    /** What the inline format puts between its two values ("·", Japanese "・"); the default when it has nothing there. */
    private fun detailSeparator(): String =
        renderer.format("widget.nowNext.inline.current %@ %@", "\u0001", "\u0002").substringAfter('\u0001', "").substringBefore('\u0002', "")
            .ifEmpty { defaultDetailSeparator }

    companion object {
        /** The detail separator when the catalog has no inline format. */
        const val defaultDetailSeparator = " · "

        /** The renderer for [snapshot]: its locale + 12/24 h, the planning zone, and [lookup] (the catalog in its language). */
        fun renderer(snapshot: WidgetSnapshot?, context: CalendarContext, lookup: CatalogLookup, formats: TextFormats): LocalizedTextRenderer {
            val locale = snapshot?.let { Locale.forLanguageTag(it.localeID) } ?: Locale.US
            return LocalizedTextRenderer(TimetableFormatter(locale, snapshot?.hourCycle ?: HourCycle.auto, context.timeZone, formats), lookup)
        }
    }
}

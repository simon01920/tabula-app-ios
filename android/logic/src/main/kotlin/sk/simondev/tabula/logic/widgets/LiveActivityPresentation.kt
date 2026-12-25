package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.SubjectSummary
import sk.simondev.tabula.logic.formatting.CatalogLookup
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.formatting.TextFormats
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.logic.reminders.ItemLink
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * Everything a live update shows at one instant. The live remaining time is never a text: the notification counts down [timer]; TalkBack gets static
 * sentences naming the end / start time instead.
 */
data class LiveActivityDisplay(
    val phase: Phase,
    /** True for the exam-day live update. */
    val isExam: Boolean,
    /** "Now", "Next", "First Lesson", "Exam today", "In progress", "Exam finished"; null for "No more lessons today". */
    val caption: String?,
    /** Subject name, exam title, or the finished state's text. */
    val title: String,
    /** The subject badge; null → [symbolName]. */
    val subject: SubjectSummary?,
    /** Symbol when there is no subject badge. */
    val symbolName: String,
    /** "12 · 8:55–9:40" (room and time). */
    val detail: String? = null,
    /** "Time left" / "Starts in". */
    val timerCaption: String? = null,
    /** Live countdown interval (to the end while running, to the start before). */
    val timer: ClosedRange<Instant>? = null,
    /** Live progress interval (running lessons and exams with an end). */
    val progress: ClosedRange<Instant>? = null,
    /** "Next: Biology, 9:50" (running lessons). */
    val next: String? = null,
    /** Short static text for the status-bar chip when there is no timer (start time, "✓"). */
    val compactText: String,
    /** One TalkBack sentence for the whole live update. */
    val accessibilityLabel: String,
    /** Spoken text of a timer shown alone: "Mathematics, ends at 9:40". */
    val timerAccessibilityLabel: String,
    /** Where a tap goes. */
    val link: ItemLink,
    /** The countdown with its unit word; null without a timer. Exams are always minutes only. */
    val countdown: WidgetCountdown? = null,
) {
    enum class Phase {
        /** Before the lesson / exam (counting down to the start). */
        upcoming,
        running,
        /** The day's lessons / the exam are over (final content). */
        finished,
    }

    /** True while a lesson runs: the highlighter "NOW" marker is drawn in place of the caption. */
    val showsNowMarker: Boolean get() = phase == Phase.running && !isExam

    /** Fraction of [progress] elapsed at [instant] (0…1). */
    fun progressValue(instant: Instant): Double = progress?.let { elapsedFraction(it.start, it.endInclusive, instant) } ?: 0.0
}

/** Builds [LiveActivityDisplay] values. [context]: the calendar context of the style's zone. */
class LiveActivityPresenter(val renderer: LocalizedTextRenderer, val context: CalendarContext) {
    /** The presenter for [style] with [lookup] (the catalog in the style's language). */
    constructor(style: LiveActivityStyle, lookup: CatalogLookup, formats: TextFormats) : this(
        LocalizedTextRenderer(TimetableFormatter(Locale.forLanguageTag(style.localeID), style.hourCycle, style.timeZone, formats), lookup),
        CalendarContext(style.timeZone, Weekday.monday),
    )

    /** The lesson live update at [now]. */
    fun lesson(state: LessonActivityAttributes.ContentState, now: Instant): LiveActivityDisplay {
        val lessons = state.lessons
        val index = if (state.isFinal) null else LiveActivityTimeline.currentIndex(lessons, now, from = state.index)
        if (index == null) {
            val title = renderer.string("widget.dayOver")
            return LiveActivityDisplay(
                LiveActivityDisplay.Phase.finished, isExam = false, caption = null, title = title, subject = null, symbolName = "checkmark.circle.fill",
                compactText = "✓", accessibilityLabel = title, timerAccessibilityLabel = title, link = ItemLink.Today,
            )
        }
        val lesson = lessons[index]
        val name = lesson.subject.name
        val isRunning = lesson.start <= now
        val following = if (isRunning) lessons.drop(index + 1).firstOrNull { it.start >= now } else null
        val caption = renderer.string(if (isRunning) "today.header.now" else if (index == 0) "today.header.first" else "today.header.next")
        val boundary = if (isRunning) renderer.format("widget.nowNext.a11y.endsAt", time(lesson.end))
        else renderer.format("widget.nowNext.a11y.startsAt", time(lesson.start))
        val interval = lesson.start..lesson.end
        return LiveActivityDisplay(
            if (isRunning) LiveActivityDisplay.Phase.running else LiveActivityDisplay.Phase.upcoming, isExam = false, caption = caption, title = name,
            subject = lesson.subject.summary, symbolName = "book.closed.fill", detail = detail(lesson.room, timeRange(lesson.start, lesson.end)),
            timerCaption = renderer.string(if (isRunning) "today.header.timeLeft" else "today.header.startsIn"),
            timer = if (isRunning) interval else now..lesson.start, progress = if (isRunning) interval else null,
            next = following?.let { renderer.format("widget.nowNext.nextShort", it.subject.name, time(it.start)) },
            compactText = time(if (isRunning) lesson.end else lesson.start),
            accessibilityLabel = renderer.joined(listOfNotNull(
                caption, name, renderer.format("a11y.lesson.time", time(lesson.start), time(lesson.end)), room(lesson.room), boundary,
                following?.let { renderer.joined(listOf(renderer.string("today.header.next"), time(it.start), it.subject.name)) },
            )),
            timerAccessibilityLabel = renderer.joined(listOf(name, boundary)), link = ItemLink.Today,
        ).withCountdown(now, allowsSeconds = true)
    }

    /** The exam live update of [examID] at [now]. */
    fun exam(state: ExamActivityAttributes.ContentState, examID: UUID, now: Instant): LiveActivityDisplay {
        val end = state.end
        val phase = when {
            state.isFinal || now >= state.close -> LiveActivityDisplay.Phase.finished
            now >= state.start -> LiveActivityDisplay.Phase.running
            else -> LiveActivityDisplay.Phase.upcoming
        }
        val caption = renderer.string("liveActivity.exam." + when (phase) {
            LiveActivityDisplay.Phase.upcoming -> "today"
            LiveActivityDisplay.Phase.running -> "inProgress"
            LiveActivityDisplay.Phase.finished -> "finished"
        })
        // A running exam without a known end has nothing to count to.
        val target = when (phase) {
            LiveActivityDisplay.Phase.upcoming -> state.start
            LiveActivityDisplay.Phase.running -> end
            LiveActivityDisplay.Phase.finished -> null
        }
        val isRunning = phase == LiveActivityDisplay.Phase.running
        val boundary = target?.let { renderer.format(if (isRunning) "widget.nowNext.a11y.endsAt" else "widget.nowNext.a11y.startsAt", time(it)) }
        return LiveActivityDisplay(
            phase, isExam = true, caption = caption, title = state.title, subject = state.subject?.summary, symbolName = "graduationcap.fill",
            detail = detail(state.room, end?.let { timeRange(state.start, it) } ?: time(state.start)),
            timerCaption = target?.let { renderer.string(if (isRunning) "today.header.timeLeft" else "today.header.startsIn") },
            timer = target?.let { (if (isRunning) state.start else now)..it }, progress = if (isRunning && end != null) state.start..end else null,
            compactText = if (phase == LiveActivityDisplay.Phase.finished) "✓" else time(target ?: state.start),
            accessibilityLabel = renderer.joined(listOfNotNull(
                caption, state.title, state.subject?.name?.takeIf { it != state.title },
                end?.let { renderer.format("a11y.lesson.time", time(state.start), time(it)) } ?: time(state.start), room(state.room), boundary,
            )),
            timerAccessibilityLabel = renderer.joined(listOf(state.title, boundary ?: caption)), link = ItemLink.Exam(EntityID(examID)),
        ).withCountdown(now, allowsSeconds = false)
    }

    private fun LiveActivityDisplay.withCountdown(now: Instant, allowsSeconds: Boolean): LiveActivityDisplay = copy(countdown = timer?.let {
        val kind = if (phase == LiveActivityDisplay.Phase.running) WidgetCountdown.Kind.left else WidgetCountdown.Kind.untilStart
        WidgetCountdownBuilder(renderer).make(it.start, it.endInclusive, now, kind, allowsSeconds)
    })

    private fun detail(room: String?, time: String) = listOfNotNull(room, time).joinToString(" · ")
    private fun room(room: String?) = room?.let { renderer.format("a11y.lesson.room", it) }
    private fun time(instant: Instant) = renderer.formatter.time(instant)
    private fun timeRange(start: Instant, end: Instant) = renderer.formatter.timeRange(context.local(start).time, context.local(end).time)
}

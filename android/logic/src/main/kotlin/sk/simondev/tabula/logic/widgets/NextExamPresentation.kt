package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.SubjectSummary
import sk.simondev.tabula.logic.exams.ExamTexts
import sk.simondev.tabula.logic.exams.ExamWhen
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.formatting.TimetableFormatter.DateStyle
import sk.simondev.tabula.logic.reminders.ItemLink
import java.time.Instant
import java.util.UUID

/**
 * Everything a Next exam widget needs for one entry. The countdown text escalates as the exam nears: "in 9 days" → "Tomorrow" → "Today, 10:00" with
 * a live countdown → "In progress" → "Finished", each with its own symbol.
 */
data class ExamDisplay(
    val date: Instant,
    val kind: Kind,
    /** "Next Exam". */
    val title: String,
    /** One TalkBack sentence for the whole widget. */
    val accessibilityLabel: String,
    /** Where a tap goes: the exam, else the Today tab. */
    val link: ItemLink = ItemLink.Today,
) {
    /** How close the exam is; drives the symbol (and the view's emphasis). */
    enum class Escalation(val symbolName: String) {
        later("calendar"),
        soon("calendar.badge.clock"),
        tomorrow("exclamationmark.circle.fill"),
        today("alarm.fill"),
        inProgress("pencil"),
        finished("checkmark.circle"),
    }

    /** One exam, formatted. */
    data class Info(
        val id: UUID,
        val subject: SubjectSummary?,
        val title: String,
        /** "Tue, Oct 20". */
        val dateText: String,
        /** "10:00" / "10:00 – 10:45", null without a start. */
        val timeText: String?,
        val room: String?,
        /** "in 9 days" / "Tomorrow" / "Today, 10:00" / "In progress" / "Finished". */
        val whenText: String,
        /** Short form for a circle: "9", "1", "10:00". */
        val circularValue: String,
        val escalation: Escalation,
        /** Live countdown interval on the exam day (entry…start before it, start…end while it runs). */
        val timer: ClosedRange<Instant>?,
        /** "Starts in" / "Time left" for [timer]. */
        val timerCaption: String?,
        /** "Tue, Oct 20 · 10:00 – 10:45 · Lab". */
        val detailLine: String,
        /** One short line: "Thu 22 · 10:00 · Lab"; the date is left out on the exam day. */
        val rectangularLine: String,
        /** The small size's line: the date is left out on the exam day (the countdown says it). */
        val smallLine: String,
        /** "Today, 10:00 · in 1 h 30 min" (static sentence). */
        val whenLine: String,
        /** The countdown with its unit word, minutes only; null without a timer. */
        val countdown: WidgetCountdown?,
    )

    sealed interface Kind {
        data class Exam(val info: Info) : Kind
        /** No upcoming exam. */
        data class Empty(val title: String, val detail: String) : Kind
        /** Nothing can be shown: open the app. */
        data class NotAvailable(val title: String, val detail: String) : Kind
    }
}

/** Builds [ExamDisplay] values. */
class ExamPresenter(val renderer: LocalizedTextRenderer, val context: CalendarContext) {
    /** The display of [entry]. */
    fun display(entry: WidgetStateEntry<ExamState>): ExamDisplay {
        val title = renderer.string("widget.exam.name")
        return when (val state = entry.state) {
            is ExamState.NotAvailable -> {
                val (heading, detail) = WidgetUnavailableText.texts(state.reason, renderer)
                ExamDisplay(entry.date, ExamDisplay.Kind.NotAvailable(heading, detail), title, renderer.joined(listOf(heading, detail)))
            }
            ExamState.None -> {
                val heading = renderer.string("exams.empty.upcoming.title")
                val detail = renderer.string("widget.exam.empty.detail")
                ExamDisplay(entry.date, ExamDisplay.Kind.Empty(heading, detail), title, renderer.joined(listOf(title, heading, detail)))
            }
            is ExamState.Upcoming -> display(entry.date, state.exam, state.daysUntil, null, title)
            is ExamState.Today -> display(entry.date, state.exam, 0, state.phase, title)
        }
    }

    private fun display(instant: Instant, exam: WidgetSnapshot.UpcomingExam, days: Int, phase: ExamState.Phase?, title: String): ExamDisplay {
        val formatter = renderer.formatter
        val startText = exam.start?.let(formatter::time)
        val timeText = if (exam.start != null && exam.end != null && exam.end > exam.start) formatter.timeRange(exam.start, exam.end) else startText
        val dateText = formatter.date(exam.date, DateStyle.weekdayDayMonth)
        val todayWord = renderer.string("exams.when.today")
        val todayText = if (startText == null) todayWord else renderer.format("tasks.due.todayAt", startText)
        val (whenText, escalation) = when (phase) {
            null -> ExamTexts(renderer).`when`(ExamWhen.of(days)) to
                if (days == 1) ExamDisplay.Escalation.tomorrow else if (days <= 7) ExamDisplay.Escalation.soon else ExamDisplay.Escalation.later
            is ExamState.Phase.BeforeStart, ExamState.Phase.AllDay -> todayText to ExamDisplay.Escalation.today
            is ExamState.Phase.InProgress -> renderer.string("widget.exam.inProgress") to ExamDisplay.Escalation.inProgress
            is ExamState.Phase.Started -> todayText to ExamDisplay.Escalation.inProgress
            ExamState.Phase.Finished -> renderer.string("widget.exam.finished") to ExamDisplay.Escalation.finished
        }
        val timer = when (phase) {
            is ExamState.Phase.BeforeStart -> minOf(instant, phase.start)..phase.start
            is ExamState.Phase.InProgress -> phase.start..maxOf(phase.start, phase.end)
            else -> null
        }
        val isRunning = phase is ExamState.Phase.InProgress
        val countdown = timer?.let {
            val kind = if (isRunning) WidgetCountdown.Kind.left else WidgetCountdown.Kind.untilStart
            WidgetCountdownBuilder(renderer).make(it.start, it.endInclusive, instant, kind, allowsSeconds = false)
        }
        val dot = renderer.string("widget.separator")
        fun line(vararg parts: String?) = parts.filterNotNull().joinToString(dot)
        val info = ExamDisplay.Info(
            exam.id, exam.subject, exam.title, dateText, timeText, exam.room, whenText,
            circularValue = if (phase == null) days.toString() else startText ?: todayWord, escalation = escalation, timer = timer,
            timerCaption = timer?.let { renderer.string(if (isRunning) "today.header.timeLeft" else "today.header.startsIn") },
            detailLine = line(dateText, timeText, exam.room),
            rectangularLine = line(if (timer == null) formatter.date(exam.date, DateStyle.weekdayDay) else null, startText, exam.room),
            smallLine = line(if (timer == null) dateText else null, timeText, exam.room), whenLine = line(whenText, countdown?.phrase),
            countdown = countdown,
        )
        val spoken = listOfNotNull(
            title, exam.title, exam.subject?.name, whenText, countdown?.phrase, formatter.date(exam.date, DateStyle.full), timeText,
            exam.room?.let { renderer.format("exams.a11y.room", it) },
        )
        return ExamDisplay(instant, ExamDisplay.Kind.Exam(info), title, formatter.list(spoken), ItemLink.Exam(EntityID(exam.id)))
    }
}

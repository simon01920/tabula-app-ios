package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.logic.components.LessonStatusBadgeModel
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.formatting.TimetableFormatter.DateStyle
import sk.simondev.tabula.logic.reminders.ItemLink
import java.time.Instant

/**
 * Everything a Today widget needs for one entry.
 *
 * Which day: the Now & Next state decides (so the widget never disagrees with the Today tab): a lesson in progress or still to come today → today's
 * list; lessons over and tomorrow has lessons → tomorrow's list; otherwise the status with the next lesson, or the "Open Tabula" state. Plan the
 * entries with `WidgetTimelinePlanner.plan(…, includeCancelledBoundaries = true)`.
 */
data class TodayDisplay(
    val date: Instant,
    val kind: Kind,
    /** The day's one-sentence label. */
    val spokenHeader: String,
    /** Joins spoken phrases in the widget's language. */
    val spokenSeparator: String,
    /** "Now": the word on the highlighter marker of the current row. */
    val nowText: String,
) {
    /** One lesson of the listed day. */
    data class Row(
        val line: NowNextDisplay.LessonLine,
        /** Struck through, "Cancelled" badge. */
        val isCancelled: Boolean,
        /** In progress at the entry's instant. */
        val isCurrent: Boolean,
        /** Over at the entry's instant. */
        val isPast: Boolean,
        /** Symbol of the change badge, if the lesson differs from the timetable. */
        val badgeSymbolName: String?,
        /** "Mathematics, 8:55 to 9:40, room 12, room changed". */
        val spoken: String,
    )

    /** A day's lesson list. */
    data class Day(
        /** "Today" / "Tomorrow". */
        val header: String,
        /** "Tue 13 Oct". */
        val dateText: String,
        val isTomorrow: Boolean,
        val rows: List<Row>,
        /** "Due today" / "Due tomorrow". */
        val dueTitle: String,
        /** Tasks due that day (at most [maxDueTasks]). */
        val dueTasks: List<HomeworkDisplay.TaskLine>,
        /** Due tasks left out. */
        val hiddenDue: Int,
    )

    sealed interface Kind {
        data class Lessons(val day: Day) : Kind
        /** No lessons to list: why, and the next lesson. */
        data class Status(
            val status: NowNextDisplay.Kind.Status, val next: NowNextDisplay.LessonLine?, val nextCaption: String?, val nothingAhead: String?,
        ) : Kind
        /** Nothing can be shown: open the app. */
        data class NotAvailable(val title: String, val detail: String) : Kind
    }

    val link: ItemLink get() = ItemLink.Today

    /**
     * The rows [family] shows and how many it leaves out after them. Large: the whole day (the earliest ended lessons are dropped first when it is
     * too long). Medium: the lessons from now on, 4 rows, or 3 when a shown row has a change line.
     */
    fun visibleRows(family: WidgetFamilyKind): Pair<List<Row>, Int> {
        val day = (kind as? Kind.Lessons)?.day ?: return emptyList<Row>() to 0
        if (family.isLarge) {
            val limit = if (day.dueTasks.isEmpty()) largeRowsWithoutTasks else largeRowsWithTasks
            val excess = maxOf(0, day.rows.size - limit)
            val rows = day.rows.drop(minOf(excess, day.rows.takeWhile { it.isPast }.size))
            return rows.take(limit) to maxOf(0, rows.size - limit)
        }
        val upcoming = day.rows.filter { !it.isPast }
        val four = upcoming.take(mediumRows)
        val shown = if (four.any { it.line.badgeText != null }) four.take(mediumRowsWithChange) else four
        return shown to upcoming.size - shown.size
    }

    /** One TalkBack sentence for the widget in [family]: the day, the visible lessons and (large) the due tasks. */
    fun accessibilityLabel(family: WidgetFamilyKind): String {
        val day = (kind as? Kind.Lessons)?.day ?: return spokenHeader
        val due = if (family.isLarge && day.dueTasks.isNotEmpty()) listOf(day.dueTitle) + day.dueTasks.map { it.accessibilityLabel } else emptyList()
        return (listOf(spokenHeader) + visibleRows(family).first.map { it.spoken } + due).joinToString(spokenSeparator)
    }

    companion object {
        /** Tasks listed under "Due today" in the large size. */
        const val maxDueTasks = 3
        const val largeRowsWithTasks = 7
        const val largeRowsWithoutTasks = 9
        const val mediumRows = 4
        const val mediumRowsWithChange = 3
    }
}

/** Builds [TodayDisplay] values. */
class TodayPresenter(val renderer: LocalizedTextRenderer, val context: CalendarContext) {
    private val nowNext = NowNextPresenter(renderer, context)
    private val homework = HomeworkPresenter(renderer, context)

    /** "+2 more". */
    fun moreText(hidden: Int): String = homework.moreText(hidden)

    /** The display of [entry] (planned from [snapshot]). */
    fun display(snapshot: WidgetSnapshot?, entry: NowNextTimelineEntry): TodayDisplay {
        val today = context.localDate(entry.date)
        val tomorrow = today.adding(days = 1)
        val listed = when (entry.state) {
            is NowNextState.Current, is NowNextState.Upcoming -> today
            is NowNextState.DayOver -> tomorrow.takeIf { snapshot?.day(it)?.lessons?.any { lesson -> lesson.takesPlace } == true }
            else -> null
        }
        val day = if (snapshot == null || listed == null) null else day(snapshot, listed, entry)
        if (day != null) return make(entry, TodayDisplay.Kind.Lessons(day), renderer.joined(listOf(day.header, day.dateText)))
        val shown = nowNext.display(entry)
        return when (val kind = shown.kind) {
            is NowNextDisplay.Kind.Status ->
                make(entry, TodayDisplay.Kind.Status(kind, shown.next, shown.nextCaption, shown.nothingAhead), shown.accessibilityLabel)
            is NowNextDisplay.Kind.NotAvailable -> make(entry, TodayDisplay.Kind.NotAvailable(kind.title, kind.detail), shown.accessibilityLabel)
            is NowNextDisplay.Kind.Current, is NowNextDisplay.Kind.Upcoming -> {
                // Only reached when a listed day is missing from the snapshot; ask for an update rather than guess.
                val (title, detail) = WidgetUnavailableText.texts(NowNextState.Unavailable.outdated, renderer)
                make(entry, TodayDisplay.Kind.NotAvailable(title, detail), renderer.joined(listOf(title, detail)))
            }
        }
    }

    private fun make(entry: NowNextTimelineEntry, kind: TodayDisplay.Kind, spoken: String) =
        TodayDisplay(entry.date, kind, spoken, renderer.string("a11y.separator"), renderer.string("today.header.now"))

    /**
     * The lesson list of [date] (today or tomorrow) whatever the entry's state, or null when the snapshot does not cover it. Rows are past / current
     * relative to [entry].
     */
    fun day(snapshot: WidgetSnapshot, date: LocalDate, entry: NowNextTimelineEntry): TodayDisplay.Day? {
        val day = snapshot.day(date) ?: return null
        val local = context.local(entry.date)
        val isTomorrow = date != local.date
        val currentID = (entry.state as? NowNextState.Current)?.lesson?.id
        val rows = day.lessons.sortedWith(compareBy({ it.start(context) }, { it.end(context) }, { it.id })).map { lesson ->
            val line = nowNext.line(lesson, local.date)
            val isCurrent = !isTomorrow && lesson.id == currentID
            TodayDisplay.Row(
                line, isCancelled = !lesson.takesPlace, isCurrent = isCurrent, isPast = !isTomorrow && line.end <= entry.date,
                badgeSymbolName = LessonStatusBadgeModel.make(lesson.status, lesson.reasons.orEmpty())?.symbolName,
                spoken = renderer.joined(listOfNotNull(if (isCurrent) renderer.string("today.header.now") else null) + nowNext.lessonParts(line, lesson)),
            )
        }
        // The snapshot's list plus its overdue list (a task due today whose time has passed).
        val due = (snapshot.tasks + snapshot.overdueTasks).filter { it.dueDate == date }
            .map { HomeworkList.Row(it, isOverdue = !isTomorrow && it.dueTime != null && it.dueTime < local.time) }.sortedWith(HomeworkPlanner.order)
            .map { homework.taskLine(it.task, it.isOverdue, local.date) }
        val shownDue = due.take(TodayDisplay.maxDueTasks)
        return TodayDisplay.Day(
            renderer.string(if (isTomorrow) "today.section.tomorrow" else "shell.tab.today"), renderer.formatter.date(date, DateStyle.weekdayDayMonth),
            isTomorrow, rows, renderer.string(if (isTomorrow) "widget.today.dueTomorrow" else "today.section.dueToday"), shownDue,
            due.size - shownDue.size,
        )
    }
}

package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.SubjectSummary
import sk.simondev.tabula.core.model.TaskPriority
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.formatting.TimetableFormatter.DateStyle
import sk.simondev.tabula.logic.formatting.TimetableFormatter.WeekdayWidth
import sk.simondev.tabula.logic.reminders.ItemLink
import sk.simondev.tabula.logic.tasks.TaskL10nKeys
import java.time.Instant
import java.util.UUID

/** Everything a Homework widget needs for one entry. */
data class HomeworkDisplay(
    val date: Instant,
    val kind: Kind,
    /** "Homework". */
    val title: String,
    /** "3 tasks to do" (empty for the non-task kinds). */
    val countText: String = "",
    /** Overdue first, then due soonest. */
    val lines: List<TaskLine> = emptyList(),
    /** Overdue tasks the snapshot did not list. */
    val unlistedOverdue: Int = 0,
    /** Overdue tasks (listed or not). */
    val overdueCount: Int = 0,
    /** Open tasks in total (the count shown), listed or not. */
    val totalCount: Int = 0,
    /** One TalkBack sentence for the whole widget in the small size (rows have their own in larger ones). */
    val accessibilityLabel: String,
    /** The list header's TalkBack sentence: "Homework, 3 tasks to do". */
    val listHeaderLabel: String = "",
) {
    /** One open task, formatted. */
    data class TaskLine(
        val id: UUID,
        val title: String,
        val subject: SubjectSummary?,
        /** "Today", "Fri", "2 days overdue". */
        val dueText: String,
        /** Also shown with a warning icon and spoken, so the mark is never colour alone. */
        val isOverdue: Boolean,
        /** High or urgent priority (shown as an icon). */
        val isHighPriority: Boolean,
        /** One TalkBack sentence: title, subject, overdue, due, priority. */
        val accessibilityLabel: String,
        /** TalkBack label of the checkbox: "Mark “Essay” as done". */
        val markDoneLabel: String,
    ) {
        val link: ItemLink get() = ItemLink.Task(EntityID(id))
    }

    sealed interface Kind {
        /** Open tasks ([lines]). */
        data object Tasks : Kind
        /** Nothing to do. */
        data class AllDone(val title: String, val detail: String) : Kind
        /** Nothing can be shown: open the app. */
        data class NotAvailable(val title: String, val detail: String) : Kind
    }

    /** The lines [family] shows and how many tasks it leaves out (including the unlisted overdue ones). */
    fun visible(family: WidgetFamilyKind, withCheckbox: Boolean = false): Pair<List<TaskLine>, Int> {
        val shown = lines.take(capacity(family, withCheckbox))
        return shown to maxOf(0, totalCount - shown.size)
    }

    /** Where a tap on the widget goes: the top task (small size), else the Today tab. */
    val link: ItemLink get() = lines.firstOrNull()?.link ?: ItemLink.Today

    companion object {
        /** Tasks the small widget lists (with only one task it keeps the larger type). */
        const val smallTaskCount = 2
        /** Height of a row with the checkbox (minimum touch target). */
        const val checkboxRowHeight = 44.0

        /** Rows per size. With a checkbox every row is [checkboxRowHeight] high, so fewer fit. */
        fun capacity(family: WidgetFamilyKind, withCheckbox: Boolean = false): Int = when {
            family.isLarge -> if (withCheckbox) 7 else 9
            family == WidgetFamilyKind.systemMedium -> if (withCheckbox) 2 else 3
            else -> 1
        }
    }
}

/** Builds [HomeworkDisplay] values. */
class HomeworkPresenter(val renderer: LocalizedTextRenderer, val context: CalendarContext) {
    /** "+3 more". */
    fun moreText(hidden: Int): String = renderer.format("widget.more", hidden)

    /** The display of [entry]. */
    fun display(entry: WidgetStateEntry<HomeworkState>): HomeworkDisplay {
        val title = renderer.string("widget.homework.name")
        val list = when (val state = entry.state) {
            is HomeworkState.NotAvailable -> {
                val (heading, detail) = WidgetUnavailableText.texts(state.reason, renderer)
                return HomeworkDisplay(
                    entry.date, HomeworkDisplay.Kind.NotAvailable(heading, detail), title, accessibilityLabel = renderer.joined(listOf(heading, detail)),
                )
            }
            is HomeworkState.Tasks -> state.list
        }
        if (list.total == 0) {
            val heading = renderer.string("widget.homework.allDone.title")
            val detail = renderer.string("widget.homework.allDone.detail")
            return HomeworkDisplay(
                entry.date, HomeworkDisplay.Kind.AllDone(heading, detail), title,
                accessibilityLabel = renderer.joined(listOf(title, heading, detail)),
            )
        }
        val today = context.localDate(entry.date)
        val lines = list.rows.map { taskLine(it.task, it.isOverdue, today) }
        val header = listOf(title, renderer.format("widget.homework.count", list.total))
        return HomeworkDisplay(
            entry.date, HomeworkDisplay.Kind.Tasks, title, header[1], lines, list.unlistedOverdue, list.overdueTotal, list.total,
            accessibilityLabel = renderer.joined(header + lines.take(HomeworkDisplay.smallTaskCount).map { it.accessibilityLabel }),
            listHeaderLabel = renderer.joined(header),
        )
    }

    /** One task line. [isOverdue] is evaluated by the caller at the entry's instant. */
    internal fun taskLine(task: WidgetSnapshot.DueTask, isOverdue: Boolean, today: LocalDate): HomeworkDisplay.TaskLine {
        val spokenDue = dueText(task, isOverdue, today, WeekdayWidth.wide)
        val isHighPriority = task.priority >= TaskPriority.high
        val due = if (task.dueDate < today) listOf(spokenDue) // "2 days overdue"
        else listOfNotNull(if (isOverdue) renderer.string("a11y.task.overdue") else null, if (task.startTime == null) renderer.format("a11y.task.due", spokenDue) else spokenDue)
        val priority = if (isHighPriority) renderer.string(TaskL10nKeys.priorityAccessibility(task.priority)) else null
        return HomeworkDisplay.TaskLine(
            task.id, task.title, task.subject, dueText(task, isOverdue, today, WeekdayWidth.abbreviated), isOverdue, isHighPriority,
            renderer.joined(listOfNotNull(task.title, task.subject?.name) + due + listOfNotNull(priority)),
            renderer.format("widget.homework.markDone", task.title),
        )
    }

    /**
     * "Today" / "Today, 16:00" / "Tomorrow" / a weekday for 2–6 days ahead ("Fri, 8:00", where the Tasks tab says "In 3 days") / "20 Oct" later;
     * overdue by days "2 days overdue", overdue today "Overdue".
     */
    private fun dueText(task: WidgetSnapshot.DueTask, isOverdue: Boolean, today: LocalDate, weekdayWidth: WeekdayWidth): String {
        val formatter = renderer.formatter
        val delta = today.days(to = task.dueDate)
        val time = task.dueTime?.let { formatter.time(it, from = task.startTime) }
        fun phrase(key: String, vararg arguments: Any) =
            if (time == null) renderer.format(key, *arguments) else renderer.format("${key}At", *arguments, time)
        return when {
            delta < 0 -> renderer.format("tasks.due.overdueDays", -delta)
            isOverdue -> renderer.string("widget.homework.overdue")
            delta == 0 -> phrase("tasks.due.today")
            delta == 1 -> phrase("tasks.due.tomorrow")
            delta <= 6 -> {
                val weekday = formatter.weekdayName(task.dueDate.weekday, weekdayWidth)
                if (time == null) weekday else renderer.format("today.header.dayAndTime", weekday, time)
            }
            else -> phrase("tasks.due.onDate", formatter.date(task.dueDate, DateStyle.dayMonth))
        }
    }
}

/** The texts all widgets share: "Open Tabula" and the Pro placeholder. */
object WidgetUnavailableText {
    /** Title and detail. */
    fun texts(reason: NowNextState.Unavailable, renderer: LocalizedTextRenderer): Pair<String, String> =
        renderer.string("widget.open.title") to renderer.string("widget.open.$reason")

    /** "Available in Tabula Pro" and the short "Pro". */
    fun pro(renderer: LocalizedTextRenderer): Pair<String, String> = renderer.string("widget.pro.title") to renderer.string("widget.pro.short")
}

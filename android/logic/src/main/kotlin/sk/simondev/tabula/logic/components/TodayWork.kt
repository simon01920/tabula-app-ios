package sk.simondev.tabula.logic.components

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDateTime
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.model.TaskItem
import sk.simondev.tabula.logic.exams.ExamListModel
import sk.simondev.tabula.logic.exams.ExamRow
import sk.simondev.tabula.logic.tasks.TaskListModel
import sk.simondev.tabula.logic.tasks.TaskSegment

/**
 * The work part of the Today tab: the "Due today" tasks with an overdue count, and the next exam when it is close. Same classification as
 * the Tasks and Exams tabs, so the numbers always agree.
 */
data class TodayWork(
    /** Open tasks due today, in the Tasks tab's order. */
    val dueToday: List<TaskItem>,
    /** Open tasks whose due date (or due time today) has passed. */
    val overdueCount: Int,
    /** The next upcoming exam within the horizon. */
    val nextExam: ExamRow?,
) {
    /** True when the "Due today" section has something to show. */
    val showsTasks: Boolean get() = dueToday.isNotEmpty() || overdueCount > 0

    companion object {
        /** How far ahead (whole days) the next exam is shown on Today. */
        const val examHorizonDays = 14

        /** Builds the state at [now] (wall clock in the user's calendar context). */
        fun make(database: TabulaDatabase, now: LocalDateTime, context: CalendarContext) = TodayWork(
            TaskListModel.tasks(TaskSegment.today, database.tasks, now), TaskListModel.counts(database.tasks, now).overdue,
            ExamListModel.make(database, now.date, context).next?.takeIf { it.daysUntil <= examHorizonDays },
        )
    }
}

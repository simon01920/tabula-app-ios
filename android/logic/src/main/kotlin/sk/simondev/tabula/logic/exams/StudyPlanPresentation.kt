package sk.simondev.tabula.logic.exams

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateTime
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.study.*
import sk.simondev.tabula.logic.editors.EditorText
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.formatting.TimetableFormatter.DateStyle
import sk.simondev.tabula.logic.tasks.TaskListModel
import sk.simondev.tabula.logic.tasks.TaskSegment
import java.time.Instant
import java.time.ZoneId

/**
 * The plan sheet's state with its live preview. The free time is resolved once, so [plan] is cheap to read after every change of [options].
 */
data class StudyPlanDraft(
    val examID: EntityID<Exam>,
    /** True when the exam has open sessions, which the new plan replaces ("Change Plan"). */
    val replacesPlan: Boolean,
    val options: StudyPlanOptions,
    private val topics: List<String>,
    private val days: List<StudyDay>,
    private val now: LocalDateTime,
) {
    /** The live preview. */
    val plan: StudyPlan get() = StudyPlanner.plan(topics, options, days, now)

    companion object {
        /** [resolvers]: every live timetable (`ScheduleResolver.all`). An existing plan keeps its number and length of sessions. */
        fun of(exam: Exam, database: TabulaDatabase, resolvers: List<ScheduleResolver>, now: LocalDateTime): StudyPlanDraft {
            val topics = EditorText.cleanedList(exam.topics)
            val days = StudyPlanner.days(exam, database, resolvers, now.date)
            val open = StudySessions.open(exam.id, database)
            val minutes = open.firstOrNull()?.durationMinutes?.takeIf { it in StudyPlanOptions.minuteChoices }
            val options = StudyPlanOptions().let { if (minutes == null) it else it.copy(minutes = minutes) }
            val count = if (open.isEmpty()) StudyPlanner.defaultSessionCount(topics, StudyPlanner.plan(topics, options, days, now).capacity)
            else minOf(open.size, StudyPlanOptions.sessionCounts.last)
            return StudyPlanDraft(exam.id, open.isNotEmpty(), options.copy(sessionCount = count), topics, days, now)
        }
    }
}

/** The revision sessions of an exam. */
object StudySessions {
    /** One line of the exam detail or of the preview. */
    data class Row(
        /** The task's ID, or the position in the preview. */
        val id: String,
        /** The stored session (null in the preview). */
        val taskID: EntityID<TaskItem>?,
        /** The topic, or "Whole exam". */
        val title: String,
        /** "Tue, Oct 20". */
        val dateText: String,
        /** "14:00 – 14:45". */
        val timeText: String,
        val isCompleted: Boolean,
        /** Not done and its end has passed. */
        val isOverdue: Boolean,
        /** "alkanes, Tue, Oct 20, 14:00 – 14:45, completed". */
        val accessibilityLabel: String,
    )

    /** The live sessions of [of], by time. */
    fun tasks(of: EntityID<Exam>, database: TabulaDatabase): List<TaskItem> =
        database.tasks.filter { !it.isDeleted && it.kind == TaskKind.study && it.examID == of }.sortedWith(
            compareBy<TaskItem, LocalDateTime?>(nullsLast()) { task -> task.due?.date?.let { LocalDateTime(it, task.due?.time ?: LocalTime.midnight) } }
                .thenBy { it.id },
        )

    /** The sessions of [of] that are not done; deleting or finishing the exam deletes them too (`editor.impact.sessions`). */
    fun open(of: EntityID<Exam>, database: TabulaDatabase): List<TaskItem> = tasks(of, database).filter { !it.isCompleted }

    /**
     * Open sessions with nothing left to revise for: their exam is deleted, or finished with a date today or earlier (they would only turn
     * overdue). [of] limits the search to one exam. A mutation has no calendar context, so "today" is [now] in the settings' time zone, else
     * the device's.
     */
    internal fun obsoleteIDs(database: TabulaDatabase, now: Instant, of: EntityID<Exam>? = null): List<EntityID<TaskItem>> {
        val today = CalendarContext(database.settings, ZoneId.systemDefault(), Weekday.monday).localDate(now)
        val over = database.exams.filter { it.isDeleted || (it.isCompleted && it.date <= today) }.map { it.id }.toSet()
        return database.tasks.filter {
            !it.isDeleted && !it.isCompleted && it.kind == TaskKind.study && it.examID in over && (of == null || it.examID == of)
        }.map { it.id }.sorted()
    }

    /** Rows of the stored sessions. */
    fun rows(of: EntityID<Exam>, database: TabulaDatabase, now: LocalDateTime, renderer: LocalizedTextRenderer): List<Row> =
        tasks(of, database).map { task ->
            row(
                task.id.uuidString, task.id, task.title, task.due?.date,
                task.due?.time?.let { renderer.formatter.time(it, from = task.studyStart) }.orEmpty(), task.isCompleted,
                TaskListModel.segment(task, now) == TaskSegment.overdue, renderer,
            )
        }

    /** Rows of a plan that is not saved yet. */
    fun rows(of: StudyPlan, renderer: LocalizedTextRenderer): List<Row> = of.sessions.mapIndexed { index, session ->
        row(
            "$index", null, session.topic ?: renderer.string("exams.revision.wholeExam"), session.date,
            renderer.formatter.timeRange(session.start, session.end), isCompleted = false, isOverdue = false, renderer,
        )
    }

    /** Keys looked up at runtime. */
    internal val catalogKeys = listOf("exams.revision.wholeExam", "a11y.task.completed", "a11y.task.overdue", "a11y.separator")

    private fun row(
        id: String, taskID: EntityID<TaskItem>?, title: String, date: LocalDate?, time: String, isCompleted: Boolean, isOverdue: Boolean,
        renderer: LocalizedTextRenderer,
    ): Row {
        val dateText = date?.let { renderer.formatter.date(it, DateStyle.weekdayDayMonth) }.orEmpty()
        val state = if (isCompleted) renderer.string("a11y.task.completed") else if (isOverdue) renderer.string("a11y.task.overdue") else ""
        return Row(
            id, taskID, title, dateText, time, isCompleted, isOverdue,
            renderer.joined(listOf(title, dateText, time, state).filter { it.isNotEmpty() }),
        )
    }
}

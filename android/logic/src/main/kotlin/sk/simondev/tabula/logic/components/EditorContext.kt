package sk.simondev.tabula.logic.components

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.logic.tasks.NextLesson
import sk.simondev.tabula.logic.tasks.TaskDraft

/** What an editor sheet opened from a timetable view should edit. No context means "opened as a launch route": pick sample data. */
data class EditorContext(val timetableID: EntityID<Timetable>, val target: Target) {
    sealed interface Target {
        /** Edit a recurring lesson. */
        data class Lesson(val id: EntityID<sk.simondev.tabula.core.model.Lesson>) : Target
        /** Create a lesson in an empty slot (prefilled day, cycle week and slot). */
        data class NewLesson(val slot: QuickAddTarget) : Target
        /** Create a subject (e.g. "New subject…" from the quick-add sheet). */
        data object NewSubject : Target
        /** Change one date ("Change for this day"): optionally about one occurrence. */
        data class DayChange(
            val date: LocalDate, val occurrence: OccurrenceID?, val lessonID: EntityID<sk.simondev.tabula.core.model.Lesson>?,
        ) : Target
        /** A new task for one lesson occurrence ("Add homework for this lesson"). */
        data class NewTask(val prefill: TaskPrefill) : Target
    }

    /** Route ids of the editors opened from timetable views. */
    object RouteID {
        const val lesson = "editor.lesson"
        const val subject = "editor.subject"
        const val dayChange = "editor.day-change"
        const val newTask = "tasks.editor-new"
    }
}

/**
 * What "Add homework for this lesson" prefills in the task editor: the subject, the occurrence's date as the due date and, for a recurring
 * lesson, the occurrence as `linkedLesson` ([lessonID] is null for a one-off lesson, which cannot be linked).
 */
data class TaskPrefill(val subjectID: EntityID<Subject>, val date: LocalDate, val startTime: LocalTime?, val lessonID: EntityID<Lesson>?) {
    constructor(lesson: ResolvedLesson) :
        this(lesson.subject.id, lesson.date, lesson.startTime, (lesson.source as? ResolvedLesson.Source.Lesson)?.id)

    /** The occurrence as the editor's "lesson" due (due = its date, linked when recurring). */
    val lesson: NextLesson get() = NextLesson(date, startTime, lessonID)

    /** A new homework draft for this occurrence. */
    fun draft(id: EntityID<TaskItem>, today: LocalDate, timetableID: EntityID<Timetable>?): TaskDraft =
        TaskDraft.new(id, today, timetableID, subjectID, lesson)
}

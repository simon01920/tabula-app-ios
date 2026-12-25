package sk.simondev.tabula.logic.components

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Lesson
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.logic.editors.NewLessonContext

/** What an editor opens on, derived from the [EditorContext] a timetable view passes. */
sealed interface EditorLaunchTarget {
    val timetableID: EntityID<Timetable>

    data class EditLesson(val lessonID: EntityID<Lesson>, override val timetableID: EntityID<Timetable>) : EditorLaunchTarget
    /** New lesson prefilled from the tapped empty cell. */
    data class NewLesson(val context: NewLessonContext, override val timetableID: EntityID<Timetable>) : EditorLaunchTarget
    data class NewSubject(override val timetableID: EntityID<Timetable>) : EditorLaunchTarget
    /** "Change for this day" for [date], optionally with one lesson preselected. */
    data class DayChange(val date: LocalDate, val lessonID: EntityID<Lesson>?, override val timetableID: EntityID<Timetable>) : EditorLaunchTarget

    companion object {
        /** Null without a context (launch route: the editor falls back to sample data) and for tasks (the task editor reads the prefill itself). */
        fun of(context: EditorContext?): EditorLaunchTarget? {
            val id = context?.timetableID ?: return null
            return when (val target = context.target) {
                is EditorContext.Target.Lesson -> EditLesson(target.id, id)
                is EditorContext.Target.NewLesson ->
                    NewLesson(NewLessonContext(target.slot.dayKey, target.slot.slot, null, target.slot.cycleWeek), id)
                EditorContext.Target.NewSubject -> NewSubject(id)
                is EditorContext.Target.DayChange -> DayChange(target.date, target.lessonID, id)
                is EditorContext.Target.NewTask -> null
            }
        }
    }
}

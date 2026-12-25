package sk.simondev.tabula.logic.reminders

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Exam as ExamEntity
import sk.simondev.tabula.core.model.OccurrenceID
import sk.simondev.tabula.core.model.TaskItem
import sk.simondev.tabula.core.reminders.ReminderSource

/** The item a notification or a deep link points to. */
sealed interface ItemLink {
    data class Task(val id: EntityID<TaskItem>) : ItemLink
    data class Exam(val id: EntityID<ExamEntity>) : ItemLink
    data class Lesson(val id: OccurrenceID) : ItemLink
    data class PackTonight(val date: LocalDate) : ItemLink
    /** The Today tab (widget taps; never produced by a notification). */
    data object Today : ItemLink
    /** The Tasks tab with the editor for a new task ("Add homework" shortcut; never produced by a notification). */
    data object NewTask : ItemLink

    companion object {
        fun of(source: ReminderSource): ItemLink = when (source) {
            is ReminderSource.Task -> Task(source.id)
            is ReminderSource.Exam -> Exam(source.id)
            is ReminderSource.Lesson -> Lesson(source.occurrenceID)
            is ReminderSource.PackTonight -> PackTonight(source.date)
        }
    }
}

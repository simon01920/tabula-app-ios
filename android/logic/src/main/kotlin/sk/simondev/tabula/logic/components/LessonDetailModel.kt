package sk.simondev.tabula.logic.components

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.core.schedule.ResolutionOptions
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.logic.formatting.TimetableFormatter

/** One change of an occurrence against its regular version. */
data class LessonChangeLine(
    val reason: ModificationReason,
    /** The regular value ("usually 214"), when the field is visible and the regular occurrence is known. */
    val usualValue: String?,
)

/** Read-only lesson detail: what the occurrence looks like on its date and what changed against the regular timetable. */
data class LessonDetailModel(
    val lesson: ResolvedLesson,
    val reasons: List<ModificationReason>,
    /** Visible, non-empty optional fields. */
    val fields: List<LessonFieldLine>,
    val changes: List<LessonChangeLine>,
    /** The recurring lesson behind the occurrence (null for one-off lessons). */
    val lessonID: EntityID<Lesson>?,
    /** The lesson runs only in some cycle weeks (week cycles): their numbers, ascending. */
    val cycleWeeks: List<Int>,
) {
    companion object {
        /** The detail of [occurrenceID] on [date], or null when it does not exist (deleted meanwhile). */
        fun make(
            occurrenceID: OccurrenceID, date: LocalDate, resolver: ScheduleResolver, database: TabulaDatabase, formatter: TimetableFormatter,
        ): LessonDetailModel? {
            val actual = resolver.resolution(date)
            val lesson = actual.schedule.entries.firstOrNull { it.id == occurrenceID } ?: return null
            val reasons = actual.reasons(occurrenceID)
            val visibility = resolver.timetable.fieldVisibility
            val regular = resolver.day(date, ResolutionOptions.regular).entries.firstOrNull { it.id == occurrenceID }
            val lessonID = (lesson.source as? ResolvedLesson.Source.Lesson)?.id
            val weeks = if (lessonID == null || resolver.timetable.rotation !is RotationScheme.WeekCycle) null
            else database.lessons.firstOrNull { it.id == lessonID }?.occurrence?.cycleWeeks
            return LessonDetailModel(
                lesson, reasons, LessonFieldLines.make(lesson, visibility),
                reasons.map { reason -> LessonChangeLine(reason, regular?.let { usualValue(reason, it, visibility, formatter) }) },
                lessonID, weeks.orEmpty().sorted(),
            )
        }

        /** The regular value of the field a reason is about, respecting the field rule (hidden or empty → null). */
        internal fun usualValue(
            of: ModificationReason, regular: ResolvedLesson, visibility: FieldVisibility, formatter: TimetableFormatter,
        ): String? {
            val fields = VisibleLessonFields.of(regular, visibility)
            return when (of) {
                ModificationReason.timeChanged -> formatter.timeRange(regular.startTime, regular.endTime)
                ModificationReason.subjectChanged -> regular.subject.name
                ModificationReason.roomChanged -> fields.room
                ModificationReason.buildingChanged -> fields.building
                ModificationReason.teacherChanged -> fields.teacher
                ModificationReason.notesChanged, ModificationReason.lessonTypeChanged, ModificationReason.bringListChanged -> null
            }
        }
    }
}

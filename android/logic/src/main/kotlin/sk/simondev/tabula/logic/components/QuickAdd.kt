package sk.simondev.tabula.logic.components

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.GridLayout
import java.util.Locale

/**
 * An empty grid slot to fill: "tap an empty cell → pick a subject → the lesson exists". Captures everything the new recurring lesson needs
 * from the tapped cell.
 */
data class QuickAddTarget(
    val timetableID: EntityID<Timetable>,
    /** The tapped column's date (for the sheet title). */
    val date: LocalDate,
    /** Day key of the new lesson's occurrence rule. */
    val dayKey: DayKey,
    /** Cycle week of the column (week cycles only: the lesson runs in that week only, the way a printed A/B timetable is entered). */
    val cycleWeek: Int?,
    /** Period of the row (bell-schedule timetables); null → [start]/[end] are used. */
    val periodID: EntityID<Period>?,
    /** 1-based lesson number of the row, if any. */
    val lessonNumber: Int?,
    val start: LocalTime,
    val end: LocalTime,
) {
    val id: String get() = "${timetableID.uuidString}:${date.isoString}:${start.isoString}"

    /** The occurrence rule of the new lesson. */
    val occurrence: LessonOccurrenceRule get() = LessonOccurrenceRule(dayKey, cycleWeek?.let(::setOf))

    /** The slot of the new lesson: one period, else explicit times. */
    val slot: LessonSlot get() = periodID?.let { LessonSlot.Period(it, span = 1) } ?: LessonSlot.Time(start, end)

    /**
     * The new recurring lesson (no optional fields: room, teacher and building come from the subject's defaults). Its metadata is a
     * placeholder; `AppModel.apply` stamps it.
     */
    fun makeLesson(id: EntityID<Lesson>, subjectID: EntityID<Subject>) =
        Lesson(id, EntityMeta.created(at = HLCTimestamp.zero), timetableID, subjectID, occurrence, slot)

    companion object {
        /** The target of the slot at ([column], [row]) in [layout], or null when it is not a lesson row of a column with a day key. */
        fun make(layout: GridLayout, column: Int, row: Int, timetable: Timetable): QuickAddTarget? {
            val day = layout.columns.getOrNull(column) ?: return null
            val period = layout.rows.getOrNull(row)?.takeIf { it.isLessonRow } ?: return null
            return QuickAddTarget(
                timetable.id, day.date, day.dayKey ?: return null, if (timetable.rotation is RotationScheme.WeekCycle) day.cycleWeek else null,
                period.periodID, period.lessonNumber, period.start, period.end,
            )
        }
    }
}

/** Subjects offered by the quick-add sheet. */
object QuickAddSubjects {
    /** Live subjects of [timetableID] in display order. */
    fun list(database: TabulaDatabase, timetableID: EntityID<Timetable>, locale: Locale): List<Subject> =
        SubjectOrder.live(database, timetableID, locale)
}

package sk.simondev.tabula.core.export

import java.util.UUID
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.core.schedule.ScheduleResolver

data class ExportRow(
    val occurrenceID: OccurrenceID,
    val sourceID: UUID,
    val date: LocalDate,
    val start: LocalTime,
    val end: LocalTime,
    val subject: String,
    val room: String? = null,
    val teacher: String? = null,
    val status: ResolvedLesson.Status = ResolvedLesson.Status.scheduled,
    val reasons: List<ModificationReason> = emptyList(),
)

object ExportRows {
    fun build(database: TabulaDatabase, timetableID: EntityID<Timetable>, range: LocalDateRange, context: CalendarContext): List<ExportRow> =
        ScheduleResolver.of(database, timetableID, context)?.let { build(it, range) }.orEmpty()

    fun build(resolver: ScheduleResolver, range: LocalDateRange): List<ExportRow> = range.days.flatMap { date ->
        val resolution = resolver.resolution(date)
        resolution.schedule.entries.map { entry ->
            val sourceID = when (val source = entry.source) {
                is ResolvedLesson.Source.Lesson -> source.id.uuid
                is ResolvedLesson.Source.OneOff -> source.id.uuid
            }
            ExportRow(
                entry.id, sourceID, entry.date, entry.startTime, entry.endTime, entry.subject.name, entry.room, entry.teacher, entry.status,
                resolution.reasons(entry.id),
            )
        }
    }.toList()
}

/** Localised column titles and the text of a row's change (empty = none). */
class ExportLabels(
    val date: String, val start: String, val end: String, val subject: String, val room: String, val teacher: String, val change: String,
    val changeText: (ExportRow) -> String,
) {
    val header: List<String> get() = listOf(date, start, end, subject, room, teacher, change)

    fun cells(row: ExportRow): List<String> = listOf(
        row.date.isoString, row.start.isoString, row.end.isoString, row.subject, row.room.orEmpty(), row.teacher.orEmpty(), changeText(row),
    )
}

/** Swift `Character.isNewline`. */
internal fun isNewline(c: Char): Boolean = c in '\n'..'\r' || c == '\u0085' || c == '\u2028' || c == '\u2029'

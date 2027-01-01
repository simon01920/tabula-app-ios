package sk.simondev.tabula.core.share

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.JSONEncodable
import sk.simondev.tabula.core.support.TextValue
import sk.simondev.tabula.core.theme.ColorValue

// Share DTOs (wire format v1, docs/specs/SHARE_FORMAT.md §3–4).
//
// These types are separate from the persisted entities: no IDs, no sync metadata. Entities reference each
// other by **index** into the payload's lists (subjects, bell schedules, terms, lessons) and periods by a
// payload-wide **period key**, so a payload carries no UUIDs at all. Import (`ShareImport.materialize`)
// assigns fresh IDs and metadata. Small value types without IDs (`RotationScheme`, `DayKey`, `TaskDue`,
// `RepeatRule`, `SubjectSymbol`, `TextValue`, calendar values, vocabularies) are reused; their wire encoding is
// defined in `SharePayloadCoding.kt`, independently of the persisted encoding.

data class SharePayloadV1(
    val timetable: ShareTimetable,
    val subjects: List<ShareSubject> = emptyList(),
    val bellSchedules: List<ShareBellSchedule> = emptyList(),
    val lessons: List<ShareLesson> = emptyList(),
    val terms: List<ShareTerm> = emptyList(),
    val breaks: List<ShareBreak> = emptyList(),
    val includesTasks: Boolean = false,
    val tasks: List<ShareTask> = emptyList(),
    val exams: List<ShareExam> = emptyList(),
) : JSONEncodable {
    override fun toJSON() = wire()

    companion object {
        const val version = 1
    }
}

data class ShareTimetable(
    val name: String,
    val emoji: String? = null,
    val enabledDays: Set<Weekday> = Weekday.workweek,
    val rotation: RotationScheme = RotationScheme.None,
    val rotationWeekStart: Weekday = Weekday.monday,
    val timeStructure: ShareTimeStructure,
    val fieldVisibility: Set<LessonField> = emptySet(),
    val defaultView: TimetableViewKind = TimetableViewKind.grid,
    val density: Density = Density.comfortable,
    val palettePackID: PalettePackID? = null,
)

sealed interface ShareTimeStructure {
    data class BellSchedule(val defaultIndex: Int, val perWeekday: Map<Weekday, Int> = emptyMap()) : ShareTimeStructure
    data class FreeForm(val defaultDurationMinutes: Int) : ShareTimeStructure
}

data class ShareSubject(
    val name: String,
    val shortName: String? = null,
    val color: ColorValue,
    val colorName: TextValue? = null,
    val symbol: SubjectSymbol? = null,
    val defaultRoom: String? = null,
    val defaultBuilding: String? = null,
    val defaultTeacher: String? = null,
    val notes: String? = null,
    val sortIndex: Int? = null,
    /** Credits × 100 (`cr`, `SubjectCredits.range`); never whether they are earned. Optional key added within `v` = 1: older apps ignore it. */
    val creditsHundredths: Int? = null,
)

data class ShareBellSchedule(val name: String, val periods: List<SharePeriod>)

data class SharePeriod(
    val key: Int,
    val label: String? = null,
    val start: LocalTime,
    val end: LocalTime,
    val kind: PeriodKind = PeriodKind.lesson,
)

sealed interface ShareLessonSlot {
    data class Period(val key: Int, val span: Int) : ShareLessonSlot
    data class Time(val start: LocalTime, val end: LocalTime) : ShareLessonSlot
}

sealed interface ShareValidity {
    data object Always : ShareValidity
    data class Terms(val terms: Set<Int>) : ShareValidity
    data class Range(val range: LocalDateRange) : ShareValidity
}

data class ShareLesson(
    val subject: Int,
    val day: DayKey,
    val cycleWeeks: Set<Int>? = null,
    val slot: ShareLessonSlot,
    val validity: ShareValidity = ShareValidity.Always,
    val room: String? = null,
    val building: String? = null,
    val teacher: String? = null,
    val lessonType: LessonType? = null,
    val notes: String? = null,
    val bringList: List<String> = emptyList(),
)

data class ShareTerm(val name: String, val range: LocalDateRange)

data class ShareBreak(val name: String, val range: LocalDateRange, val kind: BreakKind = BreakKind.holiday)

data class ShareLessonLink(val lesson: Int, val date: LocalDate)

data class ShareTask(
    val title: String,
    val kind: TaskKind = TaskKind.homework,
    val subject: Int? = null,
    val due: TaskDue? = null,
    val linkedLesson: ShareLessonLink? = null,
    val priority: TaskPriority = TaskPriority.normal,
    val notes: String? = null,
    val repeatRule: RepeatRule? = null,
    val subtasks: List<String> = emptyList(),
)

data class ShareExam(
    val title: String,
    val kind: ExamKind = ExamKind.written,
    val subject: Int? = null,
    val date: LocalDate,
    val start: LocalTime? = null,
    val end: LocalTime? = null,
    val room: String? = null,
    val building: String? = null,
    val topics: List<String> = emptyList(),
    val notes: String? = null,
)

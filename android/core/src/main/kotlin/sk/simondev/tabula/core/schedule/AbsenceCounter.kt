package sk.simondev.tabula.core.schedule

import java.time.Instant
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.compareScalars

// Counting and recording missed lessons (docs/specs/ABSENCES.md). Pure and deterministic.

@ConsistentCopyVisibility
data class AbsenceGroup private constructor(val subjectID: EntityID<Subject>, val lessonType: LessonType?) : Comparable<AbsenceGroup> {
    /** By subject ID, then type key (`""` first). The UI re-sorts by subject display order. */
    override fun compareTo(other: AbsenceGroup): Int {
        val bySubject = subjectID.compareTo(other.subjectID)
        return if (bySubject != 0) bySubject else compareScalars(AbsenceSettings.key(lessonType), AbsenceSettings.key(other.lessonType))
    }

    companion object {
        /** An empty type is no type. */
        fun of(subjectID: EntityID<Subject>, lessonType: LessonType?) = AbsenceGroup(subjectID, lessonType?.takeIf { it.rawValue.isNotEmpty() })
    }
}

sealed interface AbsenceState {
    data object NoAllowance : AbsenceState
    data class Under(val remaining: Int) : AbsenceState
    data object Reached : AbsenceState
    data class Exceeded(val by: Int) : AbsenceState

    companion object {
        fun of(count: Int, allowance: Int?): AbsenceState = when {
            allowance == null -> NoAllowance
            count < allowance -> Under(allowance - count)
            count == allowance -> Reached
            else -> Exceeded(count - allowance)
        }
    }
}

data class AbsenceGroupCount(val group: AbsenceGroup, val count: Int, val allowance: Int?) {
    val state: AbsenceState get() = AbsenceState.of(count, allowance)
}

data class AbsenceSummary(
    val settings: AbsenceSettings,
    val period: LocalDateRange,
    val total: Int,
    val untrackedTotal: Int,
    val groups: List<AbsenceGroupCount>,
    val cancelledRecordIDs: List<EntityID<Absence>>,
) {
    fun count(group: AbsenceGroup): AbsenceGroupCount? = groups.firstOrNull { it.group == group }
}

object AbsenceCounter {
    fun group(of: Absence, database: TabulaDatabase): AbsenceGroup = group(of, liveLessons(database))

    fun record(lessonID: EntityID<Lesson>, date: LocalDate, database: TabulaDatabase): Absence? {
        val live = liveRecords(lessonID, date, database)
        return live.firstOrNull { it.hasDerivedID } ?: live.firstOrNull()
    }

    fun orphanedRecordIDs(database: TabulaDatabase): List<EntityID<Absence>> {
        val (deleted, live) = database.timetables.partition { it.isDeleted }
        val gone = deleted.map { it.id }.toSet() - live.map { it.id }.toSet()
        return database.absences.filter { !it.isDeleted && it.timetableID in gone }.map { it.id }.sorted()
    }

    fun liveRecords(lessonID: EntityID<Lesson>, date: LocalDate, database: TabulaDatabase): List<Absence> =
        database.absences.filter { !it.isDeleted && it.lessonID == lessonID && it.date == date }.sortedBy { it.id }

    fun records(of: EntityID<Timetable>, database: TabulaDatabase, period: LocalDateRange): List<Absence> =
        database.absences.filter { !it.isDeleted && it.timetableID == of && it.date in period }
            .sortedWith(compareBy({ it.date }, { it.lessonID }, { it.id }))
            .distinctBy { it.occurrenceID } // invalid data with a foreign ID never counts twice

    fun summary(of: EntityID<Timetable>, database: TabulaDatabase, today: LocalDate, context: CalendarContext): AbsenceSummary {
        val settings = database.settings.absenceSettings
        val terms = database.terms.filter { it.timetableID == of }
        val period = settings.period.dateRange(today, terms)
        val lessons = liveLessons(database)
        val subjects = database.subjects.sortedByDescending { it.isDeleted }.associateBy { it.id } // a live one wins
        val records = records(of, database, period)

        val counts = HashMap<AbsenceGroup, Int>()
        for (lesson in lessons.values) {
            if (lesson.timetableID == of && isValid(lesson.validity, period, terms)) {
                counts.putIfAbsent(AbsenceGroup.of(lesson.subjectID, lesson.lessonType), 0)
            }
        }
        for (record in records) counts.merge(group(record, lessons), 1, Int::plus)

        val groups = ArrayList<AbsenceGroupCount>()
        var untracked = 0
        for ((group, count) in counts) {
            when (val allowance = settings.allowance(group.lessonType, subjects[group.subjectID])) {
                AbsenceAllowance.Untracked -> untracked += count
                AbsenceAllowance.Unset -> groups += AbsenceGroupCount(group, count, null)
                is AbsenceAllowance.Limit -> groups += AbsenceGroupCount(group, count, allowance.count)
            }
        }

        val resolver = ScheduleResolver.of(database, of, context)
        val cancelled = records.filter { it.lessonID in lessons }.groupBy { it.date }.flatMap { (date, onDate) ->
            val off = resolver?.day(date)?.entries.orEmpty().filter { it.status == ResolvedLesson.Status.cancelled }.map { it.id }.toSet()
            onDate.filter { it.occurrenceID in off }.map { it.id }
        }
        return AbsenceSummary(settings, period, records.size, untracked, groups.sortedBy { it.group }, cancelled.sorted())
    }

    private fun liveLessons(database: TabulaDatabase): Map<EntityID<Lesson>, Lesson> =
        HashMap<EntityID<Lesson>, Lesson>().apply { for (lesson in database.lessons) if (!lesson.isDeleted) putIfAbsent(lesson.id, lesson) }

    private fun group(of: Absence, lessons: Map<EntityID<Lesson>, Lesson>): AbsenceGroup {
        val lesson = lessons[of.lessonID] ?: return AbsenceGroup.of(of.subjectID, of.lessonType)
        return AbsenceGroup.of(lesson.subjectID, lesson.lessonType)
    }

    private fun isValid(validity: LessonValidity, overlapping: LocalDateRange, terms: List<Term>): Boolean = when (validity) {
        LessonValidity.Always -> true
        is LessonValidity.Range -> validity.range.overlaps(overlapping)
        is LessonValidity.Terms -> terms.any { !it.isDeleted && it.id in validity.termIDs && it.range.overlaps(overlapping) }
        is LessonValidity.Unknown -> false
    }
}

object AbsenceRecorder {
    enum class Reason { lessonNotFound, notScheduled, cancelled, notStarted }

    class Rejection(val reason: Reason) : Exception(reason.name)

    fun canMark(occurrence: ResolvedLesson, now: Instant): Boolean =
        occurrence.source is ResolvedLesson.Source.Lesson && occurrence.status != ResolvedLesson.Status.cancelled && occurrence.start <= now

    /** The record to save, or null when the lesson is already marked. Throws [Rejection]. */
    fun markedRecord(
        lessonID: EntityID<Lesson>, date: LocalDate, database: TabulaDatabase, context: CalendarContext, now: Instant,
    ): Absence? {
        if (AbsenceCounter.record(lessonID, date, database) != null) return null
        val lesson = database.lessons.firstOrNull { it.id == lessonID && !it.isDeleted } ?: throw Rejection(Reason.lessonNotFound)
        val resolver = ScheduleResolver.of(database, lesson.timetableID, context) ?: throw Rejection(Reason.lessonNotFound)
        val occurrence = resolver.day(date).entries.firstOrNull { it.id == OccurrenceID.lesson(lessonID, on = date) }
            ?: throw Rejection(Reason.notScheduled)
        if (occurrence.status == ResolvedLesson.Status.cancelled) throw Rejection(Reason.cancelled)
        if (occurrence.start > now) throw Rejection(Reason.notStarted)
        // A cleared record of the same lesson and day comes back to life with its history.
        val id = Absence.id(lessonID, date)
        val meta = database.absences.firstOrNull { it.id == id }?.meta ?: EntityMeta.created(at = HLCTimestamp.zero)
        return Absence(meta.copy(isDeleted = false), lesson.timetableID, lessonID, date, lesson.subjectID, lesson.lessonType)
    }

    fun clearedRecordIDs(lessonID: EntityID<Lesson>, date: LocalDate, database: TabulaDatabase): List<EntityID<Absence>> =
        AbsenceCounter.liveRecords(lessonID, date, database).map { it.id }
}

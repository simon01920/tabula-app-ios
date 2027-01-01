package sk.simondev.tabula.core.share

import java.time.Instant
import java.util.UUID
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.IDGenerator
import sk.simondev.tabula.core.support.TextValue
import sk.simondev.tabula.core.support.next

data class SharePreview(
    val timetableName: String,
    val emoji: String?,
    val rotation: RotationScheme,
    val subjectCount: Int,
    val lessonCount: Int,
    val bellScheduleCount: Int,
    val termCount: Int,
    val breakCount: Int,
    val includesTasks: Boolean,
    val taskCount: Int,
    val examCount: Int,
    val warnings: List<ShareWarning>,
)

data class ShareImportedTimetable(
    val timetable: Timetable,
    val subjects: List<Subject>,
    val bellSchedules: List<BellSchedule>,
    val lessons: List<Lesson>,
    val terms: List<Term>,
    val breaks: List<CalendarBreak>,
    val tasks: List<TaskItem>,
    val exams: List<Exam>,
    val warnings: List<ShareWarning>,
) {
    val allIDs: List<UUID>
        get() = (listOf(timetable) + subjects + bellSchedules + lessons + terms + breaks + tasks + exams).map { it.id.uuid }

    /** [db] plus this timetable. Never replaces anything: an ID that already exists is an error. */
    fun inserted(into: TabulaDatabase): TabulaDatabase {
        val db = into
        val existing = (
            listOf(db.settings) + db.timetables + db.subjects + db.bellSchedules + db.lessons + db.terms + db.breaks + db.overrides +
                db.tasks + db.exams + db.reminderRules + db.absences + db.grades
            ).mapTo(HashSet()) { it.id.uuid }
        if (!allIDs.all(existing::add)) throw ShareError.IdCollision
        return db.copy(
            timetables = db.timetables + timetable, subjects = db.subjects + subjects, bellSchedules = db.bellSchedules + bellSchedules,
            lessons = db.lessons + lessons, terms = db.terms + terms, breaks = db.breaks + breaks, tasks = db.tasks + tasks,
            exams = db.exams + exams,
        )
    }
}

object ShareImport {
    fun decode(envelope: String): SharePayloadV1 = ShareCodec.decode(envelope)

    fun preview(payload: SharePayloadV1): SharePreview {
        val warnings = payload.validate()
        return SharePreview(
            payload.timetable.name, payload.timetable.emoji, payload.timetable.rotation, payload.subjects.size, payload.lessons.size,
            payload.bellSchedules.size, payload.terms.size, payload.breaks.size, payload.includesTasks, payload.tasks.size,
            payload.exams.size, warnings,
        )
    }

    fun preview(envelope: String): SharePreview = preview(ShareCodec.decode(envelope))

    /** Turns [payload] into entities with fresh IDs and stamps. The order of the `ids.next()` calls is the iOS app's. */
    fun materialize(
        payload: SharePayloadV1, ids: IDGenerator, clock: TimestampClock, now: Instant, sortIndex: Int = 0,
    ): ShareImportedTimetable {
        val warnings = payload.validate()
        fun meta() = EntityMeta.created(at = clock.tick(now))
        val timetableID: EntityID<Timetable> = ids.next()
        val timetableMeta = meta()
        val scheduleIDs = payload.bellSchedules.map { ids.next<BellSchedule>() }
        val periodIDs = HashMap<Int, EntityID<Period>>()
        for (schedule in payload.bellSchedules) for (period in schedule.periods) periodIDs.getOrPut(period.key) { ids.next() }

        val bellSchedules = payload.bellSchedules.mapIndexed { index, schedule ->
            val periods = schedule.periods.sortedWith(compareBy(SharePeriod::start, SharePeriod::end, SharePeriod::key))
                .map { Period(periodIDs.getValue(it.key), it.label, it.start, it.end, it.kind) }
            BellSchedule(scheduleIDs[index], meta(), timetableID, schedule.name, periods)
        }
        val subjects = payload.subjects.map { shared ->
            val colorName = shared.colorName.takeUnless { it is TextValue.Key && it.value !in SharePalette.colorKeys }
            Subject(
                ids.next(), meta(), timetableID, shared.name, shared.shortName, shared.color, colorName, shared.symbol,
                shared.defaultRoom, shared.defaultBuilding, shared.defaultTeacher, shared.notes, shared.sortIndex,
                creditsHundredths = shared.creditsHundredths,
            )
        }
        val terms = payload.terms.map { Term(ids.next(), meta(), timetableID, it.name, it.range) }
        val breaks = payload.breaks.map { CalendarBreak(ids.next(), meta(), timetableID, it.name, it.range, it.kind) }
        val lessons = payload.lessons.map { shared ->
            val slot = when (val slot = shared.slot) {
                is ShareLessonSlot.Period -> LessonSlot.Period(periodIDs.getValue(slot.key), slot.span)
                is ShareLessonSlot.Time -> LessonSlot.Time(slot.start, slot.end)
            }
            val validity = when (val validity = shared.validity) {
                ShareValidity.Always -> LessonValidity.Always
                is ShareValidity.Terms -> LessonValidity.Terms(validity.terms.map { terms[it].id }.toSet())
                is ShareValidity.Range -> LessonValidity.Range(validity.range)
            }
            Lesson(
                ids.next(), meta(), timetableID, subjects[shared.subject].id, LessonOccurrenceRule(shared.day, shared.cycleWeeks), slot,
                validity, shared.room, shared.building, shared.teacher, shared.lessonType, shared.notes, shared.bringList,
            )
        }
        val tasks = payload.tasks.map { shared ->
            val taskID = ids.next<TaskItem>()
            val taskMeta = meta()
            val subtasks = shared.subtasks.mapIndexed { index, title -> Subtask(ids.next(), meta(), title, sortIndex = index) }
            TaskItem(
                taskID, taskMeta, shared.title, shared.kind, shared.subject?.let { subjects[it].id }, timetableID, shared.due,
                shared.linkedLesson?.let { LessonLink(lessons[it.lesson].id, it.date) }, shared.priority, shared.notes, shared.repeatRule,
                subtasks = subtasks,
            )
        }
        val exams = payload.exams.map { shared ->
            Exam(
                ids.next(), meta(), timetableID, shared.subject?.let { subjects[it].id }, shared.title, shared.kind, shared.date,
                shared.start, shared.end, shared.room, shared.building, shared.topics, shared.notes,
            )
        }
        val source = payload.timetable
        val timeStructure = when (val structure = source.timeStructure) {
            is ShareTimeStructure.BellSchedule ->
                TimeStructure.BellSchedule(scheduleIDs[structure.defaultIndex], structure.perWeekday.mapValues { scheduleIDs[it.value] })
            is ShareTimeStructure.FreeForm -> TimeStructure.FreeForm(structure.defaultDurationMinutes)
        }
        val timetable = Timetable(
            timetableID, timetableMeta, source.name, source.emoji, source.enabledDays, source.rotation, source.rotationWeekStart,
            timeStructure, FieldVisibility(source.fieldVisibility), source.defaultView, source.density, source.palettePackID, sortIndex,
        )
        return ShareImportedTimetable(timetable, subjects, bellSchedules, lessons, terms, breaks, tasks, exams, warnings)
    }
}

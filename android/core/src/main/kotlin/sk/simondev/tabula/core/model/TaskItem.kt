package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.support.*
import java.time.Instant

/**
 * A homework, assignment or to-do. [subtasks] and [attachments] are child records with their own `id` + `meta`, set-merged by
 * ID during sync, encoded in canonical order (`sortIndex`, then `id`); display order is `sortIndex`.
 */
data class TaskItem(
    override val id: EntityID<TaskItem>,
    override val meta: EntityMeta,
    val title: String,
    val kind: TaskKind = TaskKind.homework,
    val subjectID: EntityID<Subject>? = null,
    /** Null = not tied to a timetable. */
    val timetableID: EntityID<Timetable>? = null,
    /** Null = no due date. */
    val due: TaskDue? = null,
    /** The lesson occurrence the task belongs to ("for next Maths lesson"). */
    val linkedLesson: LessonLink? = null,
    val priority: TaskPriority = TaskPriority.normal,
    val notes: String? = null,
    /** Null = one-off. */
    val repeatRule: RepeatRule? = null,
    /** Null = open. */
    val completedAt: Instant? = null,
    val subtasks: List<Subtask> = emptyList(),
    val attachments: List<AttachmentRef> = emptyList(),
    /** Null = follow the matching `ReminderRule`s. */
    val reminderOverride: ReminderOverride? = null,
    /** The exam a revision session prepares for (`kind == study`); omitted when null. */
    val examID: EntityID<Exam>? = null,
    /** Length of a revision session, which ends at [due] ([studyDurations]); omitted when null. */
    val durationMinutes: Int? = null,
) : SyncEntity {
    override val entityType get() = EntityType.task
    override fun withMeta(meta: EntityMeta) = copy(meta = meta)
    val isCompleted: Boolean get() = completedAt != null

    /**
     * When a revision session starts: its length before the due time. Null for every other task, and when the length is invalid or reaches
     * back over midnight (the session then shows its end as a plain due time).
     */
    val studyStart: LocalTime?
        get() = durationMinutes?.takeIf { kind == TaskKind.study && it in studyDurations }?.let { due?.time?.adding(minutes = -it) }

    /** With children in canonical order. */
    internal fun canonicalized(): TaskItem = copy(
        subtasks = subtasks.sortedWith(compareBy(Subtask::sortIndex, Subtask::id)),
        attachments = attachments.sortedWith(compareBy(AttachmentRef::sortIndex, AttachmentRef::id)),
    )

    override fun toJSON(): JSONValue.Object {
        val canonical = canonicalized()
        return jsonObject(
            "id" to id, "meta" to meta, "title" to title, "kind" to kind, "subjectID" to subjectID,
            "timetableID" to timetableID, "due" to due, "linkedLesson" to linkedLesson, "priority" to priority,
            "notes" to notes, "repeatRule" to repeatRule, "completedAt" to completedAt, "subtasks" to canonical.subtasks,
            "attachments" to canonical.attachments, "reminderOverride" to reminderOverride,
            "examID" to examID, "durationMinutes" to durationMinutes,
        )
    }

    companion object : SyncEntityType<TaskItem> {
        override val entityType = EntityType.task

        /** Valid values of `durationMinutes`. */
        val studyDurations = 5..600

        override fun fromJSON(json: JSONValue) = TaskItem(
            id = json.need("id", EntityID.json()),
            meta = json.need("meta", EntityMeta),
            title = json.need("title", Decode.string),
            kind = json.need("kind", TaskKind),
            subjectID = json.opt("subjectID", EntityID.json()),
            timetableID = json.opt("timetableID", EntityID.json()),
            due = json.opt("due", TaskDue),
            linkedLesson = json.opt("linkedLesson", LessonLink),
            priority = json.need("priority", Decode.enumeration<TaskPriority>()),
            notes = json.opt("notes", Decode.string),
            repeatRule = json.opt("repeatRule", RepeatRule),
            completedAt = json.opt("completedAt", Decode.instant),
            subtasks = json.need("subtasks", Decode.list(Subtask)),
            attachments = json.need("attachments", Decode.list(AttachmentRef)),
            reminderOverride = json.opt("reminderOverride", ReminderOverride),
            examID = json.opt("examID", EntityID.json()),
            durationMinutes = json.opt("durationMinutes", Decode.int),
        )
    }
}

/**
 * When a task is due. JSON: `{"kind":"date","date":"…"}` or `{"kind":"dateTime","date":"…","time":"…"}`. **Open union**: treat
 * a task with an [Unknown] due as undated (no reminders, no due date in lists, no next repetition).
 */
sealed interface TaskDue : JSONEncodable {
    /** The due date; null for [Unknown]. */
    val date: LocalDate?
    /** The due time, if any. */
    val time: LocalTime? get() = null

    /** Due some time on [date] (Swift `.date`; reminders use rule times). */
    data class Date(override val date: LocalDate) : TaskDue
    /** Due at a wall-clock time. */
    data class DateTime(override val date: LocalDate, override val time: LocalTime) : TaskDue
    /** A kind from a newer app version; preserved. */
    data class Unknown(val raw: JSONValue) : TaskDue { override val date: LocalDate? get() = null }

    val isKnown: Boolean get() = this !is Unknown

    override fun toJSON() = when (this) {
        is Date -> jsonObject("kind" to "date", "date" to date)
        is DateTime -> jsonObject("kind" to "dateTime", "date" to date, "time" to time)
        is Unknown -> raw
    }

    companion object : JSONDecodable<TaskDue> {
        override fun fromJSON(json: JSONValue): TaskDue = when (json["kind"]?.stringValue) {
            "date" -> Date(json.need("date", LocalDate))
            "dateTime" -> DateTime(json.need("date", LocalDate), json.need("time", LocalTime))
            else -> Unknown(json)
        }
    }
}

/** A reference to one occurrence of a recurring lesson. JSON: `{"date":"…","lessonID":"…"}`. */
data class LessonLink(val lessonID: EntityID<Lesson>, val date: LocalDate) : JSONEncodable {
    override fun toJSON() = jsonObject("lessonID" to lessonID, "date" to date)

    companion object : JSONDecodable<LessonLink> {
        override fun fromJSON(json: JSONValue) = LessonLink(json.need("lessonID", EntityID.json()), json.need("date", LocalDate))
    }
}

/** How a task repeats after completion. JSON: `{"frequency":"weekly","interval":1,"weekdays":[1,3],"until":"…"}`. */
data class RepeatRule(
    val frequency: RepeatFrequency,
    /** Every [interval] units, ≥ 1. */
    val interval: Int = 1,
    /** For weekly repeats: the weekdays; empty = the weekday of the due date. */
    val weekdays: Set<Weekday> = emptySet(),
    /** Last date a repetition may fall on; null = forever. */
    val until: LocalDate? = null,
) : JSONEncodable {
    override fun toJSON() =
        jsonObject("frequency" to frequency, "interval" to interval, "weekdays" to weekdays, "until" to until)

    companion object : JSONDecodable<RepeatRule> {
        override fun fromJSON(json: JSONValue) = RepeatRule(
            json.need("frequency", RepeatFrequency), json.need("interval", Decode.int),
            json.need("weekdays", Decode.set(Weekday)), json.opt("until", LocalDate),
        )
    }
}

/** A checklist item of a task (child record). */
data class Subtask(
    override val id: EntityID<Subtask>,
    override val meta: EntityMeta,
    val title: String,
    /** Null = open. */
    val completedAt: Instant? = null,
    /** Display order (ascending). */
    val sortIndex: Int = 0,
) : ChildEntity {
    override fun toJSON() = jsonObject(
        "id" to id, "meta" to meta, "title" to title, "completedAt" to completedAt, "sortIndex" to sortIndex,
    )

    companion object : JSONDecodable<Subtask> {
        override fun fromJSON(json: JSONValue) = Subtask(
            json.need("id", EntityID.json()), json.need("meta", EntityMeta), json.need("title", Decode.string),
            json.opt("completedAt", Decode.instant), json.need("sortIndex", Decode.int),
        )
    }
}

/** A reference to an attachment (child record). The bytes live outside the database. */
data class AttachmentRef(
    /** Also names the stored file. */
    override val id: EntityID<AttachmentRef>,
    override val meta: EntityMeta,
    val kind: AttachmentKind,
    val title: String? = null,
    /** File name inside the attachments folder (for stored files). */
    val fileName: String? = null,
    /** URL string of link attachments (never opened automatically). */
    val url: String? = null,
    /** Apple uniform type identifier string (e.g. `public.jpeg`). */
    val contentType: String? = null,
    /** Size in bytes, for quota accounting. */
    val byteCount: Long? = null,
    /** Display order (ascending). */
    val sortIndex: Int = 0,
) : ChildEntity {
    override fun toJSON() = jsonObject(
        "id" to id, "meta" to meta, "kind" to kind, "title" to title, "fileName" to fileName, "url" to url,
        "contentType" to contentType, "byteCount" to byteCount, "sortIndex" to sortIndex,
    )

    companion object : JSONDecodable<AttachmentRef> {
        override fun fromJSON(json: JSONValue) = AttachmentRef(
            json.need("id", EntityID.json()), json.need("meta", EntityMeta), json.need("kind", AttachmentKind),
            json.opt("title", Decode.string), json.opt("fileName", Decode.string), json.opt("url", Decode.string),
            json.opt("contentType", Decode.string), json.opt("byteCount", Decode.long), json.need("sortIndex", Decode.int),
        )
    }
}

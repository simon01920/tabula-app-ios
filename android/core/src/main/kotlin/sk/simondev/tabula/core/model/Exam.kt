package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.support.*
import java.time.Instant

/** An exam, test or quiz. */
data class Exam(
    override val id: EntityID<Exam>,
    override val meta: EntityMeta,
    /** Null = not tied to a timetable. */
    val timetableID: EntityID<Timetable>? = null,
    val subjectID: EntityID<Subject>? = null,
    val title: String,
    val kind: ExamKind = ExamKind.written,
    val date: LocalDate,
    val start: LocalTime? = null,
    /** Must be after [start] when both are set. */
    val end: LocalTime? = null,
    val room: String? = null,
    val building: String? = null,
    /** Topics to study, in the user's order. */
    val topics: List<String> = emptyList(),
    val notes: String? = null,
    /** Null = follow the matching `ReminderRule`s. */
    val reminderOverride: ReminderOverride? = null,
    /** When the user marked it done; null = open. */
    val completedAt: Instant? = null,
) : SyncEntity {
    override val entityType get() = EntityType.exam
    override fun withMeta(meta: EntityMeta) = copy(meta = meta)
    val isCompleted: Boolean get() = completedAt != null

    override fun toJSON() = jsonObject(
        "id" to id, "meta" to meta, "timetableID" to timetableID, "subjectID" to subjectID, "title" to title, "kind" to kind,
        "date" to date, "start" to start, "end" to end, "room" to room, "building" to building, "topics" to topics,
        "notes" to notes, "reminderOverride" to reminderOverride, "completedAt" to completedAt,
    )

    companion object : SyncEntityType<Exam> {
        override val entityType = EntityType.exam
        override fun fromJSON(json: JSONValue) = Exam(
            id = json.need("id", EntityID.json()),
            meta = json.need("meta", EntityMeta),
            timetableID = json.opt("timetableID", EntityID.json()),
            subjectID = json.opt("subjectID", EntityID.json()),
            title = json.need("title", Decode.string),
            kind = json.need("kind", ExamKind),
            date = json.need("date", LocalDate),
            start = json.opt("start", LocalTime),
            end = json.opt("end", LocalTime),
            room = json.opt("room", Decode.string),
            building = json.opt("building", Decode.string),
            topics = json.need("topics", Decode.list(Decode.string)),
            notes = json.opt("notes", Decode.string),
            reminderOverride = json.opt("reminderOverride", ReminderOverride),
            completedAt = json.opt("completedAt", Decode.instant),
        )
    }
}

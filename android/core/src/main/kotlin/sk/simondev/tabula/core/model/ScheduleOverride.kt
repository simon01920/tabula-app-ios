package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.support.*

/**
 * A one-off change to one date of a timetable. Several overrides may target the same date; the resolver applies them in the
 * order `FollowDay`, `UseBellSchedule`, then `CancelDay`/`CancelLesson`/`ModifyLesson`/`AddLesson`.
 */
data class ScheduleOverride(
    /** Also the occurrence ID source for `AddLesson`. */
    override val id: EntityID<ScheduleOverride>,
    override val meta: EntityMeta,
    val timetableID: EntityID<Timetable>,
    val date: LocalDate,
    val change: OverrideChange,
) : SyncEntity {
    override val entityType get() = EntityType.scheduleOverride
    override fun withMeta(meta: EntityMeta) = copy(meta = meta)

    override fun toJSON() =
        jsonObject("id" to id, "meta" to meta, "timetableID" to timetableID, "date" to date, "change" to change)

    companion object : SyncEntityType<ScheduleOverride> {
        override val entityType = EntityType.scheduleOverride
        override fun fromJSON(json: JSONValue) = ScheduleOverride(
            json.need("id", EntityID.json()), json.need("meta", EntityMeta), json.need("timetableID", EntityID.json()),
            json.need("date", LocalDate), json.need("change", OverrideChange),
        )
    }
}

/**
 * The change an override makes. **Open union:** an unknown `kind` (or a non-object) is [Unknown] and round-trips; a *known*
 * kind with a malformed payload is a decoding error.
 *
 * JSON (`"kind"` discriminator):
 * - `{"kind":"cancelLesson","lessonID":"…"}`
 * - `{"kind":"modifyLesson","lessonID":"…","patch":{…LessonPatch…}}`
 * - `{"kind":"addLesson","lesson":{…OneOffLesson…}}`
 * - `{"kind":"cancelDay","note":"…"}` (`note` optional)
 * - `{"kind":"useBellSchedule","bellScheduleID":"…"}`
 * - `{"kind":"followDay","day":{…DayKey…},"cycleWeek":2}` (`cycleWeek` optional)
 */
sealed interface OverrideChange : JSONEncodable {
    /** The lesson's occurrence on this date does not take place. */
    data class CancelLesson(val lessonID: EntityID<Lesson>) : OverrideChange
    /** The lesson's occurrence on this date is changed (room, teacher, time, subject, …). */
    data class ModifyLesson(val lessonID: EntityID<Lesson>, val patch: LessonPatch) : OverrideChange
    /** An extra lesson on this date only. */
    data class AddLesson(val lesson: OneOffLesson) : OverrideChange
    /** No lessons on this date; optional user note. */
    data class CancelDay(val note: String? = null) : OverrideChange
    /** This date uses another bell schedule of the timetable. */
    data class UseBellSchedule(val bellScheduleID: EntityID<BellSchedule>) : OverrideChange
    /** This date follows another day's lessons. [cycleWeek] (1-based) picks the week; null = the date's own cycle week. */
    data class FollowDay(val day: DayKey, val cycleWeek: Int? = null) : OverrideChange
    /** Written by a newer app version. Ignored by the resolver, preserved. */
    data class Unknown(val raw: JSONValue) : OverrideChange

    val isUnknown: Boolean get() = this is Unknown

    override fun toJSON() = when (this) {
        is CancelLesson -> jsonObject("kind" to "cancelLesson", "lessonID" to lessonID)
        is ModifyLesson -> jsonObject("kind" to "modifyLesson", "lessonID" to lessonID, "patch" to patch)
        is AddLesson -> jsonObject("kind" to "addLesson", "lesson" to lesson)
        is CancelDay -> jsonObject("kind" to "cancelDay", "note" to note)
        is UseBellSchedule -> jsonObject("kind" to "useBellSchedule", "bellScheduleID" to bellScheduleID)
        is FollowDay -> jsonObject("kind" to "followDay", "day" to day, "cycleWeek" to cycleWeek)
        is Unknown -> raw
    }

    companion object : JSONDecodable<OverrideChange> {
        override fun fromJSON(json: JSONValue): OverrideChange = when (json["kind"]?.stringValue) {
            "cancelLesson" -> CancelLesson(json.need("lessonID", EntityID.json()))
            "modifyLesson" -> ModifyLesson(json.need("lessonID", EntityID.json()), json.need("patch", LessonPatch))
            "addLesson" -> AddLesson(json.need("lesson", OneOffLesson))
            "cancelDay" -> CancelDay(json.opt("note", Decode.string))
            "useBellSchedule" -> UseBellSchedule(json.need("bellScheduleID", EntityID.json()))
            "followDay" -> FollowDay(json.need("day", DayKey), json.opt("cycleWeek", Decode.int))
            else -> Unknown(json)
        }
    }
}

/**
 * Changes to one occurrence of a lesson. Null = keep the effective value. A non-null value replaces it (after subject
 * defaults); an **empty** string/list explicitly clears the field for that occurrence.
 */
data class LessonPatch(
    val subjectID: EntityID<Subject>? = null,
    val slot: LessonSlot? = null,
    val room: String? = null,
    val building: String? = null,
    val teacher: String? = null,
    val lessonType: LessonType? = null,
    val notes: String? = null,
    val bringList: List<String>? = null,
) : JSONEncodable {
    /** True when the patch changes nothing. */
    val isEmpty: Boolean get() = this == LessonPatch()

    override fun toJSON() = jsonObject(
        "subjectID" to subjectID, "slot" to slot, "room" to room, "building" to building, "teacher" to teacher,
        "lessonType" to lessonType, "notes" to notes, "bringList" to bringList,
    )

    companion object : JSONDecodable<LessonPatch> {
        override fun fromJSON(json: JSONValue) = LessonPatch(
            json.opt("subjectID", EntityID.json()), json.opt("slot", LessonSlot), json.opt("room", Decode.string),
            json.opt("building", Decode.string), json.opt("teacher", Decode.string), json.opt("lessonType", LessonType),
            json.opt("notes", Decode.string), json.opt("bringList", Decode.list(Decode.string)),
        )
    }
}

/** An extra lesson that exists on a single date (`OverrideChange.AddLesson`). Same field rules as [Lesson]. */
data class OneOffLesson(
    val subjectID: EntityID<Subject>,
    val slot: LessonSlot,
    val room: String? = null,
    val building: String? = null,
    val teacher: String? = null,
    val lessonType: LessonType? = null,
    val notes: String? = null,
    val bringList: List<String> = emptyList(),
) : JSONEncodable {
    override fun toJSON() = jsonObject(
        "subjectID" to subjectID, "slot" to slot, "room" to room, "building" to building, "teacher" to teacher,
        "lessonType" to lessonType, "notes" to notes, "bringList" to bringList,
    )

    companion object : JSONDecodable<OneOffLesson> {
        override fun fromJSON(json: JSONValue) = OneOffLesson(
            json.need("subjectID", EntityID.json()), json.need("slot", LessonSlot), json.opt("room", Decode.string),
            json.opt("building", Decode.string), json.opt("teacher", Decode.string), json.opt("lessonType", LessonType),
            json.opt("notes", Decode.string), json.need("bringList", Decode.list(Decode.string)),
        )
    }
}

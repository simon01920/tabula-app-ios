package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.support.*

/**
 * A grade in a subject. Any numeric scale (1–5, 1–6, 0–20, percent); value and weight are integers in hundredths, so stored bytes and
 * averages are equal on every platform. Synced and in backups, never shared or exported.
 */
data class Grade(
    override val id: EntityID<Grade>,
    override val meta: EntityMeta,
    /** The subject's timetable. */
    val timetableID: EntityID<Timetable>,
    val subjectID: EntityID<Subject>,
    /** What it was for (user text, may be empty). */
    val title: String = "",
    /** The grade × 100 (1.5 = 150). */
    val valueHundredths: Int,
    /** The weight × 100 (1 = 100). */
    val weightHundredths: Int = 100,
    /** When it was given. */
    val date: LocalDate,
    /** The exam it was given for, if any. */
    val examID: EntityID<Exam>? = null,
) : SyncEntity {
    override val entityType get() = EntityType.grade
    override fun withMeta(meta: EntityMeta) = copy(meta = meta)

    /** False for damaged foreign data, which averages leave out. */
    val isInRange: Boolean get() = valueHundredths in valueRange && weightHundredths in weightRange

    override fun toJSON() = jsonObject(
        "id" to id, "meta" to meta, "timetableID" to timetableID, "subjectID" to subjectID, "title" to title,
        "valueHundredths" to valueHundredths, "weightHundredths" to weightHundredths, "date" to date, "examID" to examID,
    )

    companion object : SyncEntityType<Grade> {
        override val entityType = EntityType.grade

        /** Valid values of `valueHundredths` (0…1000). */
        val valueRange = 0..100_000
        /** Valid values of `weightHundredths` (0.01…100). */
        val weightRange = 1..10_000

        override fun fromJSON(json: JSONValue) = Grade(
            json.need("id", EntityID.json()), json.need("meta", EntityMeta), json.need("timetableID", EntityID.json()),
            json.need("subjectID", EntityID.json()), json.need("title", Decode.string), json.need("valueHundredths", Decode.int),
            json.need("weightHundredths", Decode.int), json.need("date", LocalDate), json.opt("examID", EntityID.json()),
        )
    }
}

package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.support.*

/**
 * A named set of periods (e.g. "Normal day", "Short Friday") belonging to one timetable.
 *
 * **Period-ID convention:** lessons reference periods by ID. A variant schedule of the same timetable is created by copying
 * the default schedule *including its period IDs* and changing the times, so a lesson in "period 3" lands in period 3 of
 * whichever schedule applies. Period IDs are unique **within** a schedule, not across schedules.
 * For merge purposes the whole [periods] list is one field.
 */
data class BellSchedule(
    override val id: EntityID<BellSchedule>,
    override val meta: EntityMeta,
    val timetableID: EntityID<Timetable>,
    val name: String,
    /** Ascending by start time; must not overlap. */
    val periods: List<Period>,
) : SyncEntity {
    override val entityType get() = EntityType.bellSchedule
    override fun withMeta(meta: EntityMeta) = copy(meta = meta)

    /** Periods of kind `lesson`, ascending by start. */
    val lessonPeriods: List<Period>
        get() = periods.filter { it.kind == PeriodKind.lesson }.sortedWith(compareBy(Period::start, Period::end))

    /** The period with [id], if present. */
    fun period(id: EntityID<Period>): Period? = periods.firstOrNull { it.id == id }

    override fun toJSON() =
        jsonObject("id" to id, "meta" to meta, "timetableID" to timetableID, "name" to name, "periods" to periods)

    companion object : SyncEntityType<BellSchedule> {
        override val entityType = EntityType.bellSchedule
        override fun fromJSON(json: JSONValue) = BellSchedule(
            json.need("id", EntityID.json()), json.need("meta", EntityMeta), json.need("timetableID", EntityID.json()),
            json.need("name", Decode.string), json.need("periods", Decode.list(Period)),
        )
    }
}

/** One period of a bell schedule. Not a sync entity: it is part of `BellSchedule.periods`. */
data class Period(
    /** Unique within its schedule and shared with corresponding periods of variant schedules. */
    val id: EntityID<Period>,
    /** User text, e.g. "0"; null → the UI numbers lesson periods 1, 2, …. */
    val label: String? = null,
    val start: LocalTime,
    /** Must be after [start] (periods never span midnight). */
    val end: LocalTime,
    val kind: PeriodKind = PeriodKind.lesson,
) : JSONEncodable {
    /** Length in minutes (≤ 0 for an invalid period). */
    val durationMinutes: Int get() = start.minutes(end)

    override fun toJSON() = jsonObject("id" to id, "label" to label, "start" to start, "end" to end, "kind" to kind)

    companion object : JSONDecodable<Period> {
        override fun fromJSON(json: JSONValue) = Period(
            json.need("id", EntityID.json()), json.opt("label", Decode.string), json.need("start", LocalTime),
            json.need("end", LocalTime), json.need("kind", PeriodKind),
        )
    }
}

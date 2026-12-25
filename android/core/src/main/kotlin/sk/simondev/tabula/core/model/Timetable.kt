package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.support.*

/** A timetable ("School", "Sport", "College"): its days, rotation, time structure and presentation. */
data class Timetable(
    override val id: EntityID<Timetable>,
    override val meta: EntityMeta,
    /** User text. */
    val name: String,
    val emoji: String? = null,
    /** Weekdays shown and scheduled. JSON: ascending ISO numbers. */
    val enabledDays: Set<Weekday> = Weekday.workweek,
    val rotation: RotationScheme = RotationScheme.None,
    /**
     * First day of the week **for rotation arithmetic**, fixed when the timetable is created. Never the device's current
     * week start, so changing the device locale or `AppSettings.weekStartOverride` never moves an A/B week. Missing in data
     * written before the field existed → Monday.
     */
    val rotationWeekStart: Weekday = Weekday.monday,
    val timeStructure: TimeStructure,
    /** Which optional lesson fields are shown (disabled → hidden everywhere, including the editor). */
    val fieldVisibility: FieldVisibility = FieldVisibility(),
    /** View the timetable opens in. */
    val defaultView: TimetableViewKind = TimetableViewKind.grid,
    val density: Density = Density.comfortable,
    /** Palette pack for this timetable; null → `AppSettings.palettePackID`. */
    val palettePackID: PalettePackID? = null,
    /** Position among timetables (ascending). */
    val sortIndex: Int = 0,
) : SyncEntity {
    override val entityType get() = EntityType.timetable
    override fun withMeta(meta: EntityMeta) = copy(meta = meta)

    override fun toJSON() = jsonObject(
        "id" to id, "meta" to meta, "name" to name, "emoji" to emoji, "enabledDays" to enabledDays, "rotation" to rotation,
        "rotationWeekStart" to rotationWeekStart, "timeStructure" to timeStructure, "fieldVisibility" to fieldVisibility,
        "defaultView" to defaultView, "density" to density, "palettePackID" to palettePackID, "sortIndex" to sortIndex,
    )

    companion object : SyncEntityType<Timetable> {
        override val entityType = EntityType.timetable
        override fun fromJSON(json: JSONValue) = Timetable(
            id = json.need("id", EntityID.json()),
            meta = json.need("meta", EntityMeta),
            name = json.need("name", Decode.string),
            emoji = json.opt("emoji", Decode.string),
            enabledDays = json.need("enabledDays", Decode.set(Weekday)),
            rotation = json.need("rotation", RotationScheme),
            rotationWeekStart = json.opt("rotationWeekStart", Weekday) ?: Weekday.monday,
            timeStructure = json.need("timeStructure", TimeStructure),
            fieldVisibility = json.need("fieldVisibility", FieldVisibility),
            defaultView = json.need("defaultView", TimetableViewKind),
            density = json.need("density", Density),
            palettePackID = json.opt("palettePackID", PalettePackID),
            sortIndex = json.need("sortIndex", Decode.int),
        )
    }
}

/**
 * How lesson times are defined for a timetable. Closed union.
 * JSON: `{"kind":"bellSchedule","defaultID":"…","perWeekday":{"5":"…"}}` (keys are ISO weekday numbers) or
 * `{"kind":"freeForm","defaultDurationMinutes":90}`.
 */
sealed interface TimeStructure : JSONEncodable {
    /** Fixed periods from a bell schedule, with optional per-weekday schedules (e.g. a short Friday). */
    data class BellSchedule(
        val defaultID: EntityID<sk.simondev.tabula.core.model.BellSchedule>,
        val perWeekday: Map<Weekday, EntityID<sk.simondev.tabula.core.model.BellSchedule>> = emptyMap(),
    ) : TimeStructure

    /** Free start/end times; new lessons default to [defaultDurationMinutes]. */
    data class FreeForm(val defaultDurationMinutes: Int) : TimeStructure

    /** The bell schedule that applies on [weekday] before overrides (null for free-form). */
    fun bellScheduleID(weekday: Weekday): EntityID<sk.simondev.tabula.core.model.BellSchedule>? = when (this) {
        is BellSchedule -> perWeekday[weekday] ?: defaultID
        is FreeForm -> null
    }

    /** Every bell schedule referenced (default first, then per-weekday ones by weekday). */
    val referencedBellScheduleIDs: List<EntityID<sk.simondev.tabula.core.model.BellSchedule>>
        get() = when (this) {
            is BellSchedule -> listOf(defaultID) + perWeekday.toSortedMap().values
            is FreeForm -> emptyList()
        }

    override fun toJSON() = when (this) {
        is BellSchedule -> jsonObject(
            "kind" to "bellSchedule", "defaultID" to defaultID, "perWeekday" to perWeekday.mapKeys { it.key.rawValue.toString() },
        )
        is FreeForm -> jsonObject("kind" to "freeForm", "defaultDurationMinutes" to defaultDurationMinutes)
    }

    companion object : JSONDecodable<TimeStructure> {
        override fun fromJSON(json: JSONValue): TimeStructure = when (val kind = json.need("kind", Decode.string)) {
            "bellSchedule" -> {
                val ids = EntityID.json<sk.simondev.tabula.core.model.BellSchedule>()
                BellSchedule(
                    json.need("defaultID", ids),
                    json.opt("perWeekday", Decode.map(ids)).orEmpty().mapKeys { (key, _) ->
                        key.toIntOrNull()?.let(Weekday::of) ?: throw DecodingError("Invalid weekday key '$key'")
                    },
                )
            }
            "freeForm" -> FreeForm(json.need("defaultDurationMinutes", Decode.int))
            else -> unknownKind(kind, "TimeStructure")
        }
    }
}

/**
 * The set of optional lesson fields a timetable shows. JSON: an ascending array of field names. A disabled field is hidden
 * everywhere including the editor; an enabled but empty field is simply absent from the UI.
 */
data class FieldVisibility(val visibleFields: Set<LessonField> = emptySet()) : JSONEncodable {
    fun isVisible(field: LessonField): Boolean = field in visibleFields

    override fun toJSON() = jsonOf(visibleFields)

    companion object : JSONDecodable<FieldVisibility> {
        /** Every known field enabled. */
        val all = FieldVisibility(LessonField.knownValues.toSet())
        override fun fromJSON(json: JSONValue) = FieldVisibility(Decode.set(LessonField).fromJSON(json))
    }
}

package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.theme.ColorValue

/** A subject (course) of a timetable, with its colour and default lesson fields. */
data class Subject(
    override val id: EntityID<Subject>,
    override val meta: EntityMeta,
    val timetableID: EntityID<Timetable>,
    val name: String,
    /** Short name for tight grid cells; null → the UI truncates [name]. */
    val shortName: String? = null,
    val color: ColorValue,
    /** Accessible colour name: a palette key until the user names it. */
    val colorName: TextValue? = null,
    val symbol: SubjectSymbol? = null,
    /** Defaults inherited by lessons that leave theirs empty. */
    val defaultRoom: String? = null,
    val defaultBuilding: String? = null,
    val defaultTeacher: String? = null,
    val notes: String? = null,
    /** Manual display order (ascending); null = never ordered, shown after every indexed subject. See [SubjectOrder]. */
    val sortIndex: Int? = null,
    /** Absence allowances per lesson type, keyed by `AbsenceSettings.key(type)`; read with [absenceAllowance]. */
    val absenceAllowances: Map<String, Int>? = null,
    /** The course's credits × 100 (7.5 = 750), `SubjectCredits.range`; null = none. Read and written through `credits`, which leaves damaged values out. */
    val creditsHundredths: Int? = null,
    /** The credits are earned (true; null = not earned). Only meaningful with [creditsHundredths]; never in share payloads. */
    val creditsEarned: Boolean? = null,
) : SyncEntity {
    override val entityType get() = EntityType.subject
    override fun withMeta(meta: EntityMeta) = copy(meta = meta)

    override fun toJSON() = jsonObject(
        "id" to id, "meta" to meta, "timetableID" to timetableID, "name" to name, "shortName" to shortName, "color" to color,
        "colorName" to colorName, "symbol" to symbol, "defaultRoom" to defaultRoom, "defaultBuilding" to defaultBuilding,
        "defaultTeacher" to defaultTeacher, "notes" to notes, "sortIndex" to sortIndex, "absenceAllowances" to absenceAllowances,
        "creditsHundredths" to creditsHundredths, "creditsEarned" to creditsEarned,
    )

    companion object : SyncEntityType<Subject> {
        override val entityType = EntityType.subject
        override fun fromJSON(json: JSONValue) = Subject(
            id = json.need("id", EntityID.json()),
            meta = json.need("meta", EntityMeta),
            timetableID = json.need("timetableID", EntityID.json()),
            name = json.need("name", Decode.string),
            shortName = json.opt("shortName", Decode.string),
            color = json.need("color", ColorValue),
            colorName = json.opt("colorName", TextValue),
            symbol = json.opt("symbol", SubjectSymbol),
            defaultRoom = json.opt("defaultRoom", Decode.string),
            defaultBuilding = json.opt("defaultBuilding", Decode.string),
            defaultTeacher = json.opt("defaultTeacher", Decode.string),
            notes = json.opt("notes", Decode.string),
            sortIndex = json.opt("sortIndex", Decode.int),
            absenceAllowances = json.opt("absenceAllowances", Decode.map(Decode.int)),
            creditsHundredths = json.opt("creditsHundredths", Decode.int),
            creditsEarned = json.opt("creditsEarned", Decode.bool),
        )
    }
}

/** A subject's pictogram. JSON: `{"kind":"emoji","value":"📐"}` or `{"kind":"systemImage","value":"function"}`. Closed. */
sealed interface SubjectSymbol : JSONEncodable {
    data class Emoji(val value: String) : SubjectSymbol
    /** An SF Symbol name; the UI falls back to no symbol if it has no icon for it. */
    data class SystemImage(val value: String) : SubjectSymbol

    override fun toJSON() = when (this) {
        is Emoji -> jsonObject("kind" to "emoji", "value" to value)
        is SystemImage -> jsonObject("kind" to "systemImage", "value" to value)
    }

    companion object : JSONDecodable<SubjectSymbol> {
        override fun fromJSON(json: JSONValue): SubjectSymbol {
            val value = json.need("value", Decode.string)
            return when (val kind = json.need("kind", Decode.string)) {
                "emoji" -> Emoji(value)
                "systemImage" -> SystemImage(value)
                else -> unknownKind(kind, "SubjectSymbol")
            }
        }
    }
}

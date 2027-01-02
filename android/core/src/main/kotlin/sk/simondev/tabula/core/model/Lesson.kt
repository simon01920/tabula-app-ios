package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.support.*

/**
 * A recurring lesson: subject + when (rotation day, slot) + validity + optional fields. Null or empty optional fields mean
 * "inherit the subject default, else absent". Placeholders are never stored.
 */
data class Lesson(
    override val id: EntityID<Lesson>,
    override val meta: EntityMeta,
    val timetableID: EntityID<Timetable>,
    /** Subject taught (same timetable). */
    val subjectID: EntityID<Subject>,
    /** Day key and optional cycle weeks. */
    val occurrence: LessonOccurrenceRule,
    /** Period(s) of the bell schedule, or explicit times. */
    val slot: LessonSlot,
    val validity: LessonValidity = LessonValidity.Always,
    val room: String? = null,
    val building: String? = null,
    val teacher: String? = null,
    val lessonType: LessonType? = null,
    val notes: String? = null,
    /** Items to bring (feeds the "pack tonight" reminder), in the user's order. */
    val bringList: List<String> = emptyList(),
    /**
     * The online-lesson link a school connection gave (ПС-Розклад), never the student's note. The sync writes only what
     * [OnlineLessonLink.validated] accepts; a stored value is kept as decoded (store, Drive, backup: nothing another version wrote is
     * dropped) and checked where it is read: open it only through [OnlineLessonLink.validated]. Never in share payloads, widgets, the
     * watch or notifications.
     */
    val link: String? = null,
) : SyncEntity {
    override val entityType get() = EntityType.lesson
    override fun withMeta(meta: EntityMeta) = copy(meta = meta)

    override fun toJSON() = jsonObject(
        "id" to id, "meta" to meta, "timetableID" to timetableID, "subjectID" to subjectID, "occurrence" to occurrence,
        "slot" to slot, "validity" to validity, "room" to room, "building" to building, "teacher" to teacher,
        "lessonType" to lessonType, "notes" to notes, "bringList" to bringList, "link" to link,
    )

    companion object : SyncEntityType<Lesson> {
        override val entityType = EntityType.lesson
        override fun fromJSON(json: JSONValue) = Lesson(
            id = json.need("id", EntityID.json()),
            meta = json.need("meta", EntityMeta),
            timetableID = json.need("timetableID", EntityID.json()),
            subjectID = json.need("subjectID", EntityID.json()),
            occurrence = json.need("occurrence", LessonOccurrenceRule),
            slot = json.need("slot", LessonSlot),
            validity = json.need("validity", LessonValidity),
            room = json.opt("room", Decode.string),
            building = json.opt("building", Decode.string),
            teacher = json.opt("teacher", Decode.string),
            lessonType = json.opt("lessonType", LessonType),
            notes = json.opt("notes", Decode.string),
            bringList = json.need("bringList", Decode.list(Decode.string)),
            link = json.opt("link", Decode.string),
        )
    }
}

/**
 * Where a lesson sits in the day. Closed union.
 * JSON: `{"kind":"period","periodID":"…","span":2}` or `{"kind":"time","start":"08:00","end":"09:30"}`.
 */
sealed interface LessonSlot : JSONEncodable {
    /**
     * Starts at [periodID] and covers [span] (≥ 1) consecutive **lesson** periods of the applicable bell schedule, including
     * any break periods in between.
     */
    data class Period(val periodID: EntityID<sk.simondev.tabula.core.model.Period>, val span: Int) : LessonSlot
    /** Explicit wall-clock times; `end > start`. */
    data class Time(val start: LocalTime, val end: LocalTime) : LessonSlot

    override fun toJSON() = when (this) {
        is Period -> jsonObject("kind" to "period", "periodID" to periodID, "span" to span)
        is Time -> jsonObject("kind" to "time", "start" to start, "end" to end)
    }

    companion object : JSONDecodable<LessonSlot> {
        override fun fromJSON(json: JSONValue): LessonSlot = when (val kind = json.need("kind", Decode.string)) {
            "period" -> Period(json.need("periodID", EntityID.json()), json.need("span", Decode.int))
            "time" -> Time(json.need("start", LocalTime), json.need("end", LocalTime))
            else -> unknownKind(kind, "LessonSlot")
        }
    }
}

/**
 * On which dates a recurring lesson exists (before rotation and overrides).
 * JSON: `{"kind":"always"}`, `{"kind":"terms","termIDs":[…ascending…]}` or `{"kind":"range","range":{…}}`.
 * **Open union**: an unknown kind, a missing kind or a non-object is [Unknown] and re-encodes unchanged. Such a lesson is
 * **not shown** on any date (it may be a narrower restriction this version cannot evaluate). A known kind with a malformed
 * payload is a decoding error.
 */
sealed interface LessonValidity : JSONEncodable {
    data object Always : LessonValidity
    /** Only on dates inside one of these terms. */
    data class Terms(val termIDs: Set<EntityID<Term>>) : LessonValidity
    /** Only on dates inside this inclusive range. */
    data class Range(val range: LocalDateRange) : LessonValidity
    /** A kind from a newer app version; preserved, admits no date. */
    data class Unknown(val raw: JSONValue) : LessonValidity

    val isKnown: Boolean get() = this !is Unknown

    override fun toJSON() = when (this) {
        Always -> jsonObject("kind" to "always")
        is Terms -> jsonObject("kind" to "terms", "termIDs" to termIDs)
        is Range -> jsonObject("kind" to "range", "range" to range)
        is Unknown -> raw
    }

    companion object : JSONDecodable<LessonValidity> {
        override fun fromJSON(json: JSONValue): LessonValidity = when (json["kind"]?.stringValue) {
            "always" -> Always
            "terms" -> Terms(json.need("termIDs", Decode.set(EntityID.json())))
            "range" -> Range(json.need("range", LocalDateRange))
            else -> Unknown(json)
        }
    }
}

/** A term or semester of a timetable (lesson validity, rotation context, exam periods). */
data class Term(
    override val id: EntityID<Term>,
    override val meta: EntityMeta,
    val timetableID: EntityID<Timetable>,
    val name: String,
    val range: LocalDateRange,
) : SyncEntity {
    override val entityType get() = EntityType.term
    override fun withMeta(meta: EntityMeta) = copy(meta = meta)

    override fun toJSON() = jsonObject("id" to id, "meta" to meta, "timetableID" to timetableID, "name" to name, "range" to range)

    companion object : SyncEntityType<Term> {
        override val entityType = EntityType.term
        override fun fromJSON(json: JSONValue) = Term(
            json.need("id", EntityID.json()), json.need("meta", EntityMeta), json.need("timetableID", EntityID.json()),
            json.need("name", Decode.string), json.need("range", LocalDateRange),
        )
    }
}

/** A holiday/vacation/exam-period range during which regular lessons do not take place. */
data class CalendarBreak(
    override val id: EntityID<CalendarBreak>,
    override val meta: EntityMeta,
    /** Timetable it applies to; null = every timetable. */
    val timetableID: EntityID<Timetable>? = null,
    val name: String,
    val range: LocalDateRange,
    val kind: BreakKind = BreakKind.holiday,
) : SyncEntity {
    override val entityType get() = EntityType.calendarBreak
    override fun withMeta(meta: EntityMeta) = copy(meta = meta)

    override fun toJSON() = jsonObject(
        "id" to id, "meta" to meta, "timetableID" to timetableID, "name" to name, "range" to range, "kind" to kind,
    )

    companion object : SyncEntityType<CalendarBreak> {
        override val entityType = EntityType.calendarBreak
        override fun fromJSON(json: JSONValue) = CalendarBreak(
            json.need("id", EntityID.json()), json.need("meta", EntityMeta), json.opt("timetableID", EntityID.json()),
            json.need("name", Decode.string), json.need("range", LocalDateRange), json.need("kind", BreakKind),
        )
    }
}

/**
 * The check of `Lesson.link` and `SchoolLesson.link` (DOMAIN_MODEL §3.5), by its own rule so both apps agree: printable ASCII without a
 * backslash, at most [maxBytes] bytes, `https://` (any case, kept as written), then an authority up to the first `/`, `?`, `#` or the end that
 * is `host`, `host:port` or `[ipv6]` with an optional port (1–5 digits). A host has only `A–Z a–z 0–9 . -`, 1…253 bytes, no empty label, no
 * label that starts or ends with a hyphen (so no `@`, `%` or user info; punycode `xn--` passes, raw IDN does not).
 */
object OnlineLessonLink {
    const val maxBytes = 500

    /** [text] unchanged when it passes, else null (never repaired). */
    fun validated(text: String?): String? = text?.takeIf { hostOf(it) != null }

    /** The host to show instead of the whole link, lower-cased ("meet.example", "[2001:db8::1]"), from the same parse. */
    fun host(text: String?): String? = text?.let(::hostOf)

    private fun hostOf(text: String): String? {
        if (text.length !in 1..maxBytes || !text.all { it in '!'..'~' && it != '\\' } || !text.startsWith("https://", ignoreCase = true)) return null
        val authority = text.drop(8).takeWhile { it !in "/?#" }
        val end = if (authority.startsWith('[')) authority.indexOf(']') + 1 else authority.indexOf(':').let { if (it < 0) authority.length else it }
        val host = authority.take(end)
        val port = authority.drop(end)
        val isHost = if (authority.startsWith('[')) {
            val inner = host.drop(1).dropLast(1)
            inner.length in 2..45 && ':' in inner && inner.all { isHex(it) || it == ':' || it == '.' }
        } else {
            host.length in 1..253 && host.split('.').all { label ->
                label.isNotEmpty() && !label.startsWith('-') && !label.endsWith('-') && label.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }
            }
        }
        val isPort = port.isEmpty() || port[0] == ':' && port.length in 2..6 && port.drop(1).all { it in '0'..'9' }
        return if (isHost && isPort) host.lowercase() else null
    }

    private fun isHex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
}

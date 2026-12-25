package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.timeZone
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.logic.reminders.uuidDecoder
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

// Live update data: the static attributes and the dynamic content of the two live updates, (a) the current lesson, (b) exam day. On Android each is
// one ongoing notification. The app stores the running ones as JSON (a notification cannot be read back), so the planner knows them after the
// process was gone.
//
// Instants, not wall-clock values: unlike the widget snapshot, the content carries precomputed instants plus the zone (for formatting only). The app
// plans again on every time-zone change.

/** Text and count limits of a live update. */
object LiveActivityLimits {
    /** Lessons carried by one lesson state (the first ones of the day). */
    const val maxLessons = 10
    /** Subject name / exam title (characters). */
    const val maxTitleLength = 48
    const val maxShortNameLength = 4
    const val maxRoomLength = 10
    /** UTF-8 byte cap of a title. */
    const val maxTitleBytes = 112
    /** Symbol name of a subject (longer symbols are dropped). */
    const val maxSymbolLength = 30

    /**
     * [text] cut to [limit] characters (the ellipsis included) and, if given, [maxBytes] UTF-8 bytes. A cut value ends with "…" so it reads as
     * shortened. Null when blank.
     */
    fun cut(text: String?, limit: Int, maxBytes: Int = Int.MAX_VALUE): String? {
        val trimmed = text?.trimBlank()?.ifEmpty { null } ?: return null
        if (trimmed.characterCount <= limit && trimmed.toByteArray().size <= maxBytes) return trimmed
        val result = StringBuilder()
        var bytes = "…".toByteArray().size
        for (character in trimmed.characters().take(limit - 1)) {
            bytes += character.toByteArray().size
            if (bytes > maxBytes) break
            result.append(character)
        }
        return result.toString().trimSpaces() + "…"
    }
}

/** How the content is formatted: the app's locale, UI language, 12/24 h preference and the zone the instants are shown in. */
data class LiveActivityStyle(val localeID: String, val languageCode: String?, val hourCycle: HourCycle, val timeZoneID: String) : JSONEncodable {
    /** The zone (device zone if the identifier is unknown). */
    val timeZone: ZoneId get() = timeZone(timeZoneID) ?: ZoneId.systemDefault()

    override fun toJSON() = jsonObject("loc" to localeID, "lang" to languageCode, "hc" to hourCycle, "tz" to timeZoneID)

    companion object : JSONDecodable<LiveActivityStyle> {
        override fun fromJSON(json: JSONValue) = LiveActivityStyle(
            json.need("loc", Decode.string), json.opt("lang", Decode.string), json.need("hc", HourCycle), json.need("tz", Decode.string),
        )
    }
}

/** A subject as a live update shows it. */
data class LiveActivitySubject(val name: String, val shortName: String? = null, val color: ColorValue, val symbol: SubjectSymbol? = null) : JSONEncodable {
    /** The summary cut to the live update's limits. */
    constructor(summary: SubjectSummary) : this(
        LiveActivityLimits.cut(summary.name, LiveActivityLimits.maxTitleLength, LiveActivityLimits.maxTitleBytes).orEmpty(),
        LiveActivityLimits.cut(summary.shortName, LiveActivityLimits.maxShortNameLength), summary.color,
        summary.symbol?.takeIf {
            when (it) {
                is SubjectSymbol.Emoji -> it.value.characterCount <= 2
                is SubjectSymbol.SystemImage -> it.value.characterCount <= LiveActivityLimits.maxSymbolLength
            }
        },
    )

    /** A [SubjectSummary] for the shared badge (fixed placeholder ID; never stored). */
    val summary: SubjectSummary get() = SubjectSummary(placeholderID, name, shortName, color, symbol)

    override fun toJSON() = jsonObject("n" to name, "sn" to shortName, "c" to color, "sy" to symbol)

    companion object : JSONDecodable<LiveActivitySubject> {
        private val placeholderID = EntityID.parse<Subject>("00000000-0000-4000-8000-00000000AC71")!!

        override fun fromJSON(json: JSONValue) = LiveActivitySubject(
            json.need("n", Decode.string), json.opt("sn", Decode.string), json.need("c", ColorValue), json.opt("sy", SubjectSymbol),
        )
    }
}

/** One lesson of a lesson live update. */
data class LiveActivityLesson(val subject: LiveActivitySubject, val room: String?, val start: Instant, /** ≥ [start]. */ val end: Instant) : JSONEncodable {
    override fun toJSON() = jsonObject("s" to subject, "r" to room, "st" to start, "et" to end)

    companion object : JSONDecodable<LiveActivityLesson> {
        override fun fromJSON(json: JSONValue) = LiveActivityLesson(
            json.need("s", LiveActivitySubject), json.opt("r", Decode.string), json.need("st", Decode.instant), json.need("et", Decode.instant),
        )
    }
}

/** (a) The current-lesson live update. One per school day: the day is the static identity. */
data class LessonActivityAttributes(val day: LocalDate) : JSONEncodable {
    override fun toJSON() = jsonObject("d" to day)

    /** The dynamic content. */
    data class ContentState(
        /** The day's lessons that take place, in start order. */
        val lessons: List<LiveActivityLesson>,
        /**
         * Index of the lesson in progress or, between lessons, of the next one at update time (`lessons.size` after the last one). The presenter
         * computes the current lesson when it draws and never goes back before this index.
         */
        val index: Int,
        /** The final content after the last lesson ("No more lessons today"). */
        val isFinal: Boolean,
        val style: LiveActivityStyle,
    ) : JSONEncodable {
        override fun toJSON() = jsonObject("l" to lessons, "i" to index, "f" to isFinal, "y" to style)

        companion object : JSONDecodable<ContentState> {
            override fun fromJSON(json: JSONValue) = ContentState(
                json.need("l", Decode.list(LiveActivityLesson)), json.need("i", Decode.int), json.need("f", Decode.bool), json.need("y", LiveActivityStyle),
            )
        }
    }

    companion object : JSONDecodable<LessonActivityAttributes> {
        override fun fromJSON(json: JSONValue) = LessonActivityAttributes(json.need("d", LocalDate))
    }
}

/** (b) The exam-day live update: one per exam (the exam's ID is the static identity). */
data class ExamActivityAttributes(val examID: UUID) : JSONEncodable {
    override fun toJSON() = jsonObject("id" to examID.uuidString)

    /** The dynamic content (title, time and room can be edited while it runs). */
    data class ContentState(
        val title: String,
        val subject: LiveActivitySubject?,
        /** Field rule applied. */
        val room: String?,
        val start: Instant,
        /** Null when the exam has no end time. */
        val end: Instant?,
        /** The final content after the exam ("Exam finished"). */
        val isFinal: Boolean,
        val style: LiveActivityStyle,
    ) : JSONEncodable {
        /** When the "in progress" phase ends: the end time, else [LiveActivityPolicy.examAssumedDuration] after the start. */
        val close: Instant get() = end ?: (start + LiveActivityPolicy.examAssumedDuration)

        override fun toJSON() =
            jsonObject("t" to title, "s" to subject, "r" to room, "st" to start, "et" to end, "f" to isFinal, "y" to style)

        companion object : JSONDecodable<ContentState> {
            override fun fromJSON(json: JSONValue) = ContentState(
                json.need("t", Decode.string), json.opt("s", LiveActivitySubject), json.opt("r", Decode.string), json.need("st", Decode.instant),
                json.opt("et", Decode.instant), json.need("f", Decode.bool), json.need("y", LiveActivityStyle),
            )
        }
    }

    companion object : JSONDecodable<ExamActivityAttributes> {
        override fun fromJSON(json: JSONValue) = ExamActivityAttributes(json.need("id", uuidDecoder))
    }
}

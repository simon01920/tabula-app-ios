package sk.simondev.tabula.core.imports

import java.io.ByteArrayOutputStream
import java.time.ZoneId
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.LessonType
import sk.simondev.tabula.core.share.ShareError
import sk.simondev.tabula.core.share.SharePayloadV1
import sk.simondev.tabula.core.share.ShareTimeStructure
import sk.simondev.tabula.core.share.validate
import sk.simondev.tabula.core.support.*

// Calendar import: iCalendar (RFC 5545) → the lessons of a `SharePayloadV1`. `ICSReader` reads the file, `ICSExpansion` turns events
// into dated occurrences, `ICSTimetable` finds the weekly pattern.
// Invariant (property-tested): the imported timetable resolves to exactly those occurrences.

/** One lesson of the file on one date, in the timetable's wall-clock time. */
data class ICSOccurrence(
    val date: LocalDate, val start: LocalTime, val end: LocalTime, val subject: String, val lessonType: LessonType? = null, val room: String? = null,
)

/** Something the user should know about the import; it does not stop it. */
sealed interface ICSImportNotice {
    /** Events left out because they last all day. */
    data class AllDay(val count: Int) : ICSImportNotice
    /** Events left out because they end after midnight. */
    data class OverMidnight(val count: Int) : ICSImportNotice
    /** Events left out because they have no name, start or length. */
    data class Unreadable(val count: Int) : ICSImportNotice
    /** Events whose repetition is not daily or weekly: only their first date was imported. */
    data class UnsupportedRepeat(val count: Int) : ICSImportNotice
    /** Times in a zone nobody knows were taken as they are. */
    data object UnknownTimeZone : ICSImportNotice
    /** Times were converted from this zone (IANA identifier) to the timetable's. */
    data class ConvertedTimeZone(val zone: String) : ICSImportNotice
    /** The file has lessons outside these dates (or a repetition without an end); they were left out. */
    data class OnlyPeriod(val range: LocalDateRange) : ICSImportNotice

    val text: LocalizedText
        get() = when (this) {
            is AllDay -> LocalizedText(keys[0], listOf(LocalizedArgument.Integer(count)))
            is OverMidnight -> LocalizedText(keys[1], listOf(LocalizedArgument.Integer(count)))
            is Unreadable -> LocalizedText(keys[2], listOf(LocalizedArgument.Integer(count)))
            is UnsupportedRepeat -> LocalizedText(keys[3], listOf(LocalizedArgument.Integer(count)))
            UnknownTimeZone -> LocalizedText(keys[4])
            is ConvertedTimeZone -> LocalizedText(keys[5], listOf(LocalizedArgument.Text(zone)))
            is OnlyPeriod -> LocalizedText(keys[6], listOf(LocalizedArgument.Date(range.start), LocalizedArgument.Date(range.end)))
        }

    companion object {
        val keys: List<String> = listOf(
            "allDay", "overMidnight", "unreadable", "unsupportedRepeat", "unknownTimeZone", "convertedTimeZone", "onlyPeriod",
        ).map { "import.calendar.notice.$it" }
    }
}

/** Why nothing could be imported. */
sealed class ICSImportError(val rawValue: String) : Exception(rawValue, null, false, false) {
    /** Over a limit of [ICSImport] or of the share format. */
    data object TooLarge : ICSImportError("tooLarge") { private fun readResolve(): Any = TooLarge }
    /** Not an iCalendar file, e.g. the web page of a login form. */
    data object NotACalendar : ICSImportError("notACalendar") { private fun readResolve(): Any = NotACalendar }
    /** Cut off or wrongly nested: part of the lessons would be missing. */
    data object Damaged : ICSImportError("damaged") { private fun readResolve(): Any = Damaged }
    /** No event that could be a lesson. */
    data object NoLessons : ICSImportError("noLessons") { private fun readResolve(): Any = NoLessons }

    val l10nKey: String get() = "import.calendar.error.$rawValue"

    companion object {
        val allCases: List<ICSImportError> get() = listOf(TooLarge, NotACalendar, Damaged, NoLessons)
    }
}

/** A calendar file as a timetable, ready for the import preview. */
data class ICSImportResult(
    val payload: SharePayloadV1,
    /** Every lesson of the file, ascending by date and time. */
    val occurrences: List<ICSOccurrence>,
    val notices: List<ICSImportNotice>,
    /**
     * One-time events (STUDENT_TOOLS.md §4.1), ascending by date and time (all-day first); apply a choice per event with `payload(choices)`.
     * Timed ones are also in [occurrences] and [payload].
     */
    val singles: List<ICSSingleEvent>,
    /** The break name [payload] was made with, for `payload(choices)`. */
    internal val breakName: String,
)

/** Throws the [ICSImportError] of a payload the share format refuses. */
internal fun SharePayloadV1.validateImport() {
    try {
        validate()
    } catch (e: ShareError) {
        throw if (e is ShareError.TooMany) ICSImportError.TooLarge else ICSImportError.Damaged
    }
}

object ICSImport {
    /** Largest file, in bytes (5 MB); also the download cap. */
    const val maxBytes = 5 * 1024 * 1024
    internal const val maxLines = 200_000
    internal const val maxOccurrences = 20_000
    /** Dates computed for repetitions, so that thousands of long rules cannot hang the import. */
    internal const val maxSteps = 1_000_000

    /** The imported dates: 3 years, from one year before [today]. A rule without an end needs a last date. */
    fun period(today: LocalDate): LocalDateRange = LocalDateRange(today.adding(days = -365), today.adding(days = 730))

    /**
     * Reads [data]. [timeZone] is the zone the timetable's times are in (`CalendarContext.timeZone`), [languages] the app languages (for
     * "(P)" codes), [name] the timetable's name when the file has none, [breakName] the localised name of a day without lessons
     * ("No school"). Throws [ICSImportError].
     */
    fun result(data: ByteArray, timeZone: ZoneId, today: LocalDate, languages: List<String>, name: String, breakName: String): ICSImportResult {
        val file = ICSReader.read(data)
        val expansion = ICSExpansion(file, timeZone, period(today), languages, findsExams = true)
        expansion.run()
        // A file with only exam days (all-day) is a timetable without lessons and the exams the student picks.
        if (expansion.occurrences.isEmpty() && expansion.examDays.isEmpty()) throw ICSImportError.NoLessons
        val text = Comparator(::compareScalars)
        val occurrences = expansion.occurrences.sortedWith(
            compareBy<ICSOccurrence>({ it.date }, { it.start }, { it.end }).thenBy(text) { it.subject }
                .thenBy(text) { it.lessonType?.rawValue.orEmpty() }.thenBy(text) { it.room.orEmpty() },
        )
        val title = file.name?.let(ICSExpansion::clean).orEmpty()
        val timetableName = title.ifEmpty { name }
        // No lesson to measure: the usual school lesson length.
        val payload = if (occurrences.isEmpty()) ICSTimetable.withoutLessons(timetableName, ShareTimeStructure.FreeForm(45))
            else ICSTimetable.payload(occurrences, timetableName, breakName)
        payload.validateImport()
        return ICSImportResult(payload, occurrences, expansion.notices, singles(occurrences, expansion.examKinds, expansion.examDays), breakName)
    }
}

// Reader

/** A date or date-time property value (§3.3.4, §3.3.5), to the minute. */
internal sealed interface ICSValue {
    data class Day(val date: LocalDate) : ICSValue
    /** [zone] is the TZID parameter; null = floating. */
    data class Local(val value: LocalDateTime, val zone: String?) : ICSValue
    data class UTC(val value: LocalDateTime) : ICSValue

    companion object {
        fun of(text: String, zone: String?): ICSValue? {
            fun number(range: IntRange): Int? {
                var value = 0
                for (index in range) value = value * 10 + ((text[index] - '0').takeIf { it in 0..9 } ?: return null)
                return value
            }
            if (text.length < 8) return null
            val date = LocalDate.of(number(0..3) ?: return null, number(4..5) ?: return null, number(6..7) ?: return null) ?: return null
            if (text.length == 8) return Day(date)
            if (text.length != 15 && !(text.length == 16 && text[15] in "zZ") || text[8] !in "tT") return null
            val time = LocalTime.of(number(9..10) ?: return null, number(11..12) ?: return null) ?: return null
            if ((number(13..14) ?: return null) > 60) return null
            val value = LocalDateTime(date, time)
            return if (text.length == 16) UTC(value) else Local(value, zone)
        }
    }
}

internal class ICSEvent {
    var uid = ""
    var summary = ""
    var location = ""
    /** DESCRIPTION; the calendar import ignores it, school sync reads groups and teachers from it. */
    var description = ""
    /** CATEGORIES, as written (comma-separated). */
    var categories = ""
    var isCancelled = false
    var sequence = 0L
    var start: ICSValue? = null
    var end: ICSValue? = null
    /** Minutes. */
    var duration: Long? = null
    val rules = ArrayList<String>()
    /** RDATE values; a PERIOD has its own end or duration. */
    val extra = ArrayList<Extra>()
    val excluded = ArrayList<ICSValue>()
    var replaces: ICSValue? = null
    /** EXRULE or RANGE=THISANDFUTURE: not evaluated. */
    var hasUnsupported = false

    class Extra(val start: ICSValue, val end: ICSValue?, val duration: Long?)

    /** The same dates with another name and no place (school sync). */
    fun named(summary: String): ICSEvent = ICSEvent().also {
        it.uid = uid
        it.summary = summary
        it.isCancelled = isCancelled
        it.sequence = sequence
        it.start = start
        it.end = end
        it.duration = duration
        it.rules += rules
        it.extra += extra
        it.excluded += excluded
        it.replaces = replaces
        it.hasUnsupported = hasUnsupported
    }
}

internal class ICSFile {
    var name: String? = null
    val events = ArrayList<ICSEvent>()
    /** TZID → X-LIC-LOCATION of the file's VTIMEZONEs. */
    val zoneLocations = HashMap<String, String>()

    /** The same file with other events. */
    fun with(events: List<ICSEvent>): ICSFile = ICSFile().also {
        it.name = name
        it.zoneLocations += zoneLocations
        it.events += events
    }
}

/** Swift `split(separator:maxSplits: 1)` with exactly two parts. */
internal fun String.pairAt(separator: Char): Pair<String, String>? {
    val text = trimStart(separator)
    val index = text.indexOf(separator)
    return if (index < 0 || index == text.length - 1) null else text.substring(0, index) to text.substring(index + 1)
}

/** Swift `Int(text)`: a sign and ASCII digits, 64 bits. */
internal fun String.swiftInt(): Long? = if (matches(Regex("[+-]?[0-9]+"))) removePrefix("+").toLongOrNull() else null

internal class ICSReader private constructor() {
    private val file = ICSFile()
    private val stack = ArrayList<String>()
    private var hasCalendar = false
    private var event = ICSEvent()
    private var zone = ""
    private var location = ""

    private fun read(bytes: ByteArray): ICSFile {
        // Unfold (§3.1) on bytes: a fold may cut a UTF-8 sequence.
        val logical = ByteArrayOutputStream()
        var lines = 0
        var index = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) 3 else 0
        while (index < bytes.size) {
            var end = index
            while (end < bytes.size && bytes[end] != LF) end += 1
            lines += 1
            if (lines > ICSImport.maxLines) throw ICSImportError.TooLarge
            val stop = if (end > index && bytes[end - 1] == CR) end - 1 else end
            if (bytes[index] == SPACE || bytes[index] == TAB) {
                val from = minOf(index + 1, stop)
                logical.write(bytes, from, stop - from)
            } else {
                handle(logical.toByteArray())
                logical.reset()
                logical.write(bytes, index, stop - index)
            }
            index = end + 1
        }
        handle(logical.toByteArray())
        if (!hasCalendar) throw ICSImportError.NotACalendar
        if (stack.isNotEmpty()) throw ICSImportError.Damaged
        return file
    }

    private fun handle(line: ByteArray) {
        var nameEnd = 0
        while (nameEnd < line.size && line[nameEnd] != COLON && line[nameEnd] != SEMICOLON) nameEnd += 1
        if (nameEnd == line.size || nameEnd > 40) return
        when (val name = String(line, 0, nameEnd).uppercase()) {
            "BEGIN" -> {
                val component = component(line, nameEnd)
                if (stack.size >= maxDepth || component == "VEVENT" && stack.lastOrNull() != "VCALENDAR") throw ICSImportError.Damaged
                if (component == "VCALENDAR") hasCalendar = true
                if (component == "VEVENT") event = ICSEvent()
                if (component == "VTIMEZONE") { zone = ""; location = "" }
                stack += component
            }
            "END" -> {
                val open = stack.removeLastOrNull()
                if (open == null || open != component(line, nameEnd)) throw if (hasCalendar) ICSImportError.Damaged else ICSImportError.NotACalendar
                if (open == "VEVENT") file.events += event
                if (open == "VTIMEZONE" && location.isNotEmpty()) file.zoneLocations[zone] = location
            }
            else -> when (stack.lastOrNull()) {
                "VEVENT" -> if (name in eventProperties) split(line, nameEnd).let { (parameters, value) -> set(name, parameters, value) }
                "VTIMEZONE" -> if (name == "TZID") zone = split(line, nameEnd).second
                    else if (name == "X-LIC-LOCATION") location = split(line, nameEnd).second
                "VCALENDAR" -> if (name == "X-WR-CALNAME" || name == "NAME") file.name = unescaped(split(line, nameEnd).second)
            }
        }
    }

    /** The upper-cased value of a BEGIN or END line. */
    private fun component(line: ByteArray, nameEnd: Int): String = split(line, nameEnd).second.trimSpaces().uppercase()

    /** Parameters (upper-cased names, unquoted values) and the raw value of `NAME;PARAM="x":value` (§3.1). */
    private fun split(line: ByteArray, nameEnd: Int): Pair<Map<String, String>, String> {
        val parameters = HashMap<String, String>()
        var index = nameEnd
        while (index < line.size && line[index] == SEMICOLON) {
            var isQuoted = false
            var end = index + 1
            while (end < line.size && (isQuoted || line[end] != COLON && line[end] != SEMICOLON)) {
                if (line[end] == QUOTE) isQuoted = !isQuoted
                end += 1
            }
            String(line, index + 1, end - index - 1).pairAt('=')?.let { (name, value) ->
                parameters[name.uppercase()] = value.trim { it == '"' || it == ' ' }
            }
            index = end
        }
        val start = minOf(index + 1, line.size)
        return parameters to String(line, start, line.size - start)
    }

    private fun set(name: String, parameters: Map<String, String>, value: String) {
        val zone = parameters["TZID"]
        fun date(text: String): ICSValue? = ICSValue.of(text.trimSpaces(), zone)
        when (name) {
            "UID" -> event.uid = value
            "SUMMARY" -> event.summary = unescaped(value)
            "LOCATION" -> event.location = unescaped(value)
            "DESCRIPTION" -> event.description = unescaped(value)
            "CATEGORIES" -> event.categories += (if (event.categories.isEmpty()) "" else ",") + unescaped(value)
            "STATUS" -> event.isCancelled = value.trimSpaces().uppercase() == "CANCELLED"
            "SEQUENCE" -> event.sequence = value.swiftInt() ?: 0
            "DTSTART" -> event.start = date(value)
            "DTEND" -> event.end = date(value)
            "DURATION" -> event.duration = duration(value)
            "RRULE" -> event.rules += value
            "EXDATE" -> value.parts(',').mapNotNullTo(event.excluded, ::date)
            "RDATE" -> for (item in value.parts(',')) {
                val period = item.pairAt('/')
                val start = date(period?.first ?: item.parts('/').firstOrNull() ?: continue) ?: continue
                event.extra += ICSEvent.Extra(start, period?.let { date(it.second) }, period?.let { duration(it.second) })
            }
            "EXRULE" -> event.hasUnsupported = true
            "RECURRENCE-ID" -> {
                event.replaces = date(value)
                if ("RANGE" in parameters) event.hasUnsupported = true
            }
        }
    }

    companion object {
        private const val LF = '\n'.code.toByte()
        private const val CR = '\r'.code.toByte()
        private const val SPACE = ' '.code.toByte()
        private const val TAB = '\t'.code.toByte()
        private const val COLON = ':'.code.toByte()
        private const val SEMICOLON = ';'.code.toByte()
        private const val QUOTE = '"'.code.toByte()

        /** Components nest at most this deep (VCALENDAR › VEVENT › VALARM is 3). */
        private const val maxDepth = 8
        private val eventProperties = setOf(
            "UID", "SUMMARY", "DESCRIPTION", "CATEGORIES", "LOCATION", "STATUS", "SEQUENCE", "DTSTART", "DTEND", "DURATION",
            "RRULE", "RDATE", "EXDATE", "EXRULE", "RECURRENCE-ID",
        )

        fun read(data: ByteArray): ICSFile {
            if (data.size > ICSImport.maxBytes) throw ICSImportError.TooLarge
            return ICSReader().read(data)
        }

        /** Minutes of a DURATION such as "PT1H30M" or "P1W" (§3.3.6); null when malformed or negative. */
        private fun duration(text: String): Long? {
            var minutes = 0L
            var number: Int? = null
            val characters = text.uppercase().removePrefix("+")
            if (!characters.startsWith("P")) return null
            for (character in characters.drop(1)) {
                if (character in '0'..'9') {
                    number = (number ?: 0) * 10 + (character - '0')
                    if (number >= 1_000_000) return null
                    continue
                }
                if (character == 'T' && number == null) continue
                val unit = when (character) {
                    'W' -> 7 * 1440L
                    'D' -> 1440L
                    'H' -> 60L
                    'M' -> 1L
                    'S' -> 0L
                    else -> return null
                }
                minutes += (number ?: return null) * unit
                number = null
            }
            return minutes
        }

        /** TEXT without its escapes (§3.3.11). */
        private fun unescaped(text: String): String {
            if ('\\' !in text) return text
            val result = StringBuilder(text.length)
            var isEscaped = false
            for (character in text) {
                if (isEscaped) {
                    result.append(if (character == 'n' || character == 'N') '\n' else character)
                    isEscaped = false
                } else if (character == '\\') {
                    isEscaped = true
                } else {
                    result.append(character)
                }
            }
            return result.toString()
        }
    }
}

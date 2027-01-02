package sk.simondev.tabula.core.rozklad

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import sk.simondev.tabula.core.bakalari.BakalariWeek
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.imports.ICSExpansion
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.model.OnlineLessonLink
import sk.simondev.tabula.core.support.*

/** The body of an answer, as the app's transport received it. */
class RozkladAnswer(val body: ByteArray) {
    /** [content] is null when nothing was found ([code] -4). */
    internal class Export(val content: JSONValue.Object?, val code: Int)

    /**
     * The text: UTF-8 when the bytes are valid UTF-8 (a UTF-8 BOM is dropped), else windows-1251 (some servers ignore `coding_mode`). No
     * Content-Type header switches it. Control characters become spaces (a raw line break inside a title is invalid JSON, elsewhere it is plain
     * space).
     */
    private fun text(): String {
        if (body.size > maxBytes) throw RozkladError.TooLarge
        val bytes = ByteArray(body.size) { if (body[it] in 0..0x1F) 0x20 else body[it] }
        val text = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            windows1251(bytes)
        }
        return text.removePrefix("\uFEFF")
    }

    /**
     * The `psrozklad_export` object. Its `code` says what happened: "0" fine, "-4" nothing found (for lessons: an empty answer, never
     * "delete"), the rest an error that names what the user can do. Throws [RozkladError].
     */
    internal fun export(): Export {
        val text = text()
        if (text.trimStart(' ').firstOrNull() != '{') throw RozkladError.Unreadable
        val export = try { TabulaJSON.parse(text.toByteArray(), strict = false, marksBroken = true)["psrozklad_export"] as? JSONValue.Object } catch (_: DecodingError) { null }
            ?: throw RozkladError.Unreadable
        val error = export["error"].takeIf { it != JSONValue.Null }
        if (error != null && error !is JSONValue.Object) throw RozkladError.Unreadable
        val code = (loose(export["code"]) ?: loose(error?.get("errorcode")) ?: if (error == null) "0" else null)?.trimSpaces()?.let(::signedInt)
        when (code) {
            0 -> return Export(export, code)
            -4 -> return Export(null, code)
            -1, -2, -3 -> throw RozkladError.NotReady
            -5, -7, -8, -100, -200 -> throw RozkladError.Busy
            -90 -> throw RozkladError.GroupNotFound
            else -> throw RozkladError.Unreadable
        }
    }

    companion object {
        /** Largest answer read (a whole semester of one group was 180 KB). */
        const val maxBytes = 4 * 1024 * 1024

        /** windows-1251 (written out here: Android does not guarantee the charset). 0x98 is unassigned. */
        internal fun windows1251(bytes: ByteArray): String = buildString(bytes.size) {
            for (byte in bytes) {
                val value = byte.toInt() and 0xFF
                append(if (value < 0x80) value.toChar() else if (value >= 0xC0) '\u0410' + (value - 0xC0) else high[value - 0x80])
            }
        }

        private const val high =
            "\u0402\u0403\u201A\u0453\u201E\u2026\u2020\u2021\u20AC\u2030\u0409\u2039\u040A\u040C\u040B\u040F" +
                "\u0452\u2018\u2019\u201C\u201D\u2022\u2013\u2014\uFFFD\u2122\u0459\u203A\u045A\u045C\u045B\u045F" +
                "\u00A0\u040E\u045E\u0408\u00A4\u0490\u00A6\u00A7\u0401\u00A9\u0404\u00AB\u00AC\u00AD\u00AE\u0407" +
                "\u00B0\u00B1\u0406\u0456\u0491\u00B5\u00B6\u00B7\u0451\u2116\u0454\u00BB\u0458\u0405\u0455\u0457"

        /**
         * A JSON value read as text whatever its type: a string, an integer or a finite number, a Boolean; `null` and anything else (an object,
         * an array) = null. The servers write every field as a string, but a changed version must not fail on "0" vs 0.
         */
        internal fun loose(value: JSONValue?): String? = when (value) {
            is JSONValue.Text -> value.value
            is JSONValue.Integer -> value.value.toString()
            is JSONValue.Real -> if (value.value.isFinite()) TabulaJSON.number(value.value) else null
            is JSONValue.Bool -> value.value.toString()
            else -> null
        }

        /** The member [key]: a list of objects, null when it is missing or `null`. Anything else is `Unreadable`. */
        internal fun objects(owner: JSONValue.Object?, key: String): List<JSONValue.Object>? = when (val value = owner?.get(key)) {
            null, JSONValue.Null -> null
            is JSONValue.Array -> value.items.map { it as? JSONValue.Object ?: throw RozkladError.Unreadable }
            else -> throw RozkladError.Unreadable
        }

        /** Swift `Int(text)`: an optional sign and ASCII digits. */
        internal fun signedInt(text: String): Int? = if (text.all { it in '0'..'9' || it == '-' || it == '+' }) text.toIntOrNull() else null
    }
}

/** One group of the server's list. */
data class RozkladGroup(
    /** ПС-Розклад's ID ("-3722"), `RozkladRequest.isGroupID`. */
    val id: String,
    val name: String,
    /** The faculty or department it is listed under. */
    val department: String,
) : JSONEncodable {
    override fun toJSON() = jsonObject("id" to id, "name" to name, "department" to department)

    companion object : JSONDecodable<RozkladGroup> {
        const val maxGroups = 20_000

        override fun fromJSON(json: JSONValue) = RozkladGroup(json.need("id", Decode.string), json.need("name", Decode.string), json.need("department", Decode.string))

        /**
         * The group list (`RozkladRequest.groupList`). A row without a name or with an ID that is not an ID is dropped, so one bad row never
         * hides the others; no group at all is `NotPublished`. Throws [RozkladError].
         */
        fun list(answer: RozkladAnswer): List<RozkladGroup> {
            val departments = RozkladAnswer.objects(answer.export().content, "departments").orEmpty()
                .map { it to RozkladAnswer.objects(it, "objects").orEmpty() }
            if (departments.sumOf { it.second.size } > maxGroups) throw RozkladError.TooLarge
            return departments.flatMap { (department, objects) ->
                val departmentName = RozkladLesson.clean(RozkladAnswer.loose(department["name"])).orEmpty()
                objects.mapNotNull { row ->
                    val id = RozkladAnswer.loose(row["ID"])?.trimSpaces()?.takeIf(RozkladRequest::isGroupID) ?: return@mapNotNull null
                    RozkladLesson.clean(RozkladAnswer.loose(row["name"]))?.let { RozkladGroup(id, it, departmentName) }
                }
            }.ifEmpty { throw RozkladError.NotPublished }
        }

        /** The names as the search compares them, folded once for a long list (20 000 groups, searched at every keystroke). */
        fun folded(groups: List<RozkladGroup>): List<String> = groups.map { ImportText.fold(it.name) }

        /**
         * Groups whose name contains every word of [text], ignoring case and diacritics; names that start with the first word first. [folded] is
         * `folded(groups)`, made once when the list loads.
         */
        fun search(groups: List<RozkladGroup>, text: String, folded: List<String> = folded(groups)): List<RozkladGroup> {
            val words = ImportText.fold(text).parts(' ')
            if (words.isEmpty() || folded.size != groups.size) return groups
            val (first, other) = groups.indices.filter { index -> words.all { it in folded[index] } }.partition { folded[it].startsWith(words[0]) }
            return (first + other).map { groups[it] }
        }
    }
}

/** One dated lesson as the server gives it (text cleaned and capped). */
data class RozkladLesson(
    val date: LocalDate,
    /** The pair's number ("4"), null when it gives none. */
    val number: Int? = null,
    /** Null when the answer has no real time ("00:00-00:00", empty). */
    val start: LocalTime? = null,
    val end: LocalTime? = null,
    /** "1 півпара", "2 півпара": half a pair; null = the whole pair. */
    val half: String? = null,
    /** The title, else the reservation text ("Практика" comes without a title). */
    val subject: String? = null,
    /** The kind as the server writes it ("Л", "Лаб", "ПрС"). */
    val kind: String? = null,
    /** The substitute when the server says so ("Заміна! … замість …"), else the teacher (and co-teachers). */
    val teacher: String? = null,
    /** The new room when the server says the lesson moved, else the room. */
    val room: String? = null,
    /** Subgroup, stream or elective text ("підгр. 1", "Збірна група …"); null = the whole group. */
    val group: String? = null,
    /** An https link for an online lesson; never opened by the core, anything else is dropped. */
    val link: String? = null,
    /** The server marks it cancelled ("Заняття відмінено"). */
    val cancelled: Boolean = false,
    /**
     * The server gave two times that are no lesson ("23:00-01:00" across midnight, an end before the start): such a lesson never takes another
     * lesson's time. False for no time at all ("00:00-00:00", empty).
     */
    val badTime: Boolean = false,
) {
    internal companion object {
        /** Single-line text (control and bidi characters removed, at most `ShareLimits.maxNameLength` characters), null when empty. */
        fun clean(value: String?): String? = value?.let(ICSExpansion::cleanAsWritten)?.ifEmpty { null }
    }
}

/** A lessons answer (`RozkladRequest.lessons`). */
data class RozkladLessons(
    /** The group the server says these lessons are for (`object`); null when it sent none (an empty answer). */
    val `object`: String?,
    val lessons: List<RozkladLesson>,
    /** Rows without a readable date. */
    val unreadable: Int = 0,
) {
    companion object {
        const val maxLessons = 2_000

        /**
         * "Nothing found" (-4) is an empty answer, not an error: the planner's much-smaller-answer rule decides what it means. Rows that name two
         * different groups make the answer `Unreadable` (it cannot be tied to the asked group). Throws [RozkladError].
         */
        fun read(answer: RozkladAnswer): RozkladLessons {
            val content = answer.export().content ?: return RozkladLessons(null, emptyList())
            val items = RozkladAnswer.objects(content, "roz_items") ?: throw RozkladError.Unreadable
            if (items.size > maxLessons) throw RozkladError.TooLarge
            var group: String? = null
            var unreadable = 0
            val lessons = items.mapNotNull { item ->
                fun raw(key: String) = RozkladAnswer.loose(item[key])
                fun text(key: String) = RozkladLesson.clean(raw(key))
                val date = raw("date")?.let(::date)
                if (date == null) {
                    unreadable += 1
                    return@mapNotNull null
                }
                text("object")?.let { name ->
                    if (group != null && nfc(group!!) != nfc(name)) throw RozkladError.Unreadable
                    group = name
                }
                val time = raw("lesson_time")
                val times = time?.let(::times)
                val replacement = text("replacement").orEmpty()
                val lower = replacement.lowercase()
                RozkladLesson(
                    date, raw("lesson_number")?.trimSpaces()?.let(RozkladAnswer::signedInt)?.takeIf { it in 0..20 }, times?.first, times?.second,
                    text("half"), text("title") ?: text("reservation"), text("type"),
                    substitute(replacement) ?: RozkladLesson.clean(listOfNotNull(text("teacher"), text("teachers_add")).joinToString(", ")),
                    movedRoom(replacement) ?: text("room"), text("group"), OnlineLessonLink.validated(raw("link")?.trimSpaces()),
                    cancelled = lower.indexOfWord("відмінено") != null || lower.indexOfWord("скасовано") != null, badTime = times == null && time != null && isBadTime(time),
                )
            }
            return RozkladLessons(group, lessons, unreadable)
        }

        /** "dd.mm.yyyy". */
        internal fun date(text: String): LocalDate? {
            val parts = text.trimSpaces().split('.')
            if (parts.size != 3 || parts.any { part -> part.length !in 1..4 || !part.all { it in '0'..'9' } }) return null
            val (day, month, year) = parts.map { it.toInt() }
            return if (year in 2000..2100) LocalDate.of(year, month, day) else null
        }

        /** Two readable times, in any order. */
        private fun pair(text: String): Pair<LocalTime, LocalTime>? {
            val parts = text.parts('-').map(BakalariWeek::time)
            return if (parts.size == 2) (parts[0] ?: return null) to (parts[1] ?: return null) else null
        }

        /** "08:30-09:50"; "00:00-00:00", an end not after the start or anything else = no time. */
        internal fun times(text: String): Pair<LocalTime, LocalTime>? = pair(text)?.takeIf { it.first < it.second }

        /** Two readable times that are not "00:00-00:00" and whose end is not after the start. */
        internal fun isBadTime(text: String): Boolean =
            pair(text)?.let { (start, end) -> start >= end && !(start == LocalTime.midnight && end == start) } ?: false

        /** "Увага! Заміна! <teacher> замість: <teacher>" → the substitute. */
        private fun substitute(text: String): String? {
            val from = (text.indexOfWord("Заміна!") ?: return null) + "Заміна!".length
            return RozkladLesson.clean(text.substring(from, text.indexOfWord("замість", from) ?: return null))
        }

        /** "Увага! Заняття перенесено у іншу аудиторію <room>!" → the room. */
        private fun movedRoom(text: String): String? =
            text.indexOfWord("аудиторію")?.let { RozkladLesson.clean(text.substring(it + "аудиторію".length).trim(' ', '!')) }

        /** Where [word] stands in whole characters, as Swift finds it: not where its last letter carries an accent. */
        private fun String.indexOfWord(word: String, from: Int = 0): Int? =
            generateSequence(indexOf(word, from)) { indexOf(word, it + 1) }.takeWhile { it >= 0 }
                .firstOrNull { at -> (at + word.length).let { it == length || !isExtending(codePointAt(it)) } }
    }
}

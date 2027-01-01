package sk.simondev.tabula.core.mais

import java.time.ZoneId
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.timeZone
import sk.simondev.tabula.core.imports.*
import sk.simondev.tabula.core.model.LessonType
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.share.ShareText
import sk.simondev.tabula.core.support.*

// A MAIS "Export do iCal" file → `SchoolSnapshot`, on the general calendar part (`ICSSchoolCalendar`). Shapes seen in public exports
// (2026-12-31): SUMMARY "Name (code) - Type" (TUKE, UNIPO, SZU, APZ), "Name (code), Name (code) - Type" for a joint lecture, AOS "Name,
// topic group, group - C"; LOCATION "Street 1, name (room)"; DESCRIPTION "2. skupina" (UNIPO) or a teacher. Times are floating,
// Europe/Bratislava.

/** The groups of an export, by level ([MAISCalendar.groups]). */
data class MAISGroupLevels(val studyGroups: List<String>, val subgroups: List<String>) {
    val isEmpty: Boolean get() = studyGroups.isEmpty() && subgroups.isEmpty()
}

object MAISCalendar {
    /** The zone of MAIS's floating times. */
    val timeZone: ZoneId = timeZone("Europe/Bratislava")!!

    /** Reads an export. A file without events (BISLA today) is `EmptyTimetable`. Throws [MAISError]. */
    fun read(data: ByteArray): ICSSchoolCalendar {
        if (!isCalendar(data)) throw if (data.isEmpty()) MAISError.EmptyAnswer else MAISError.NotACalendar
        val calendar = mapped { ICSSchoolCalendar.read(data, ::describe) }
        if (calendar.eventCount == 0) throw MAISError.EmptyTimetable
        return calendar
    }

    /**
     * The groups to choose from in the file, by level: AOS names study groups in SUMMARY ("B11aBOŠ") and sub-groups in DESCRIPTION ("1.
     * skupina"); UNIPO only sub-groups. Study groups are empty when the portal already exported only the groups in `choice.groups`.
     */
    fun groups(calendar: ICSSchoolCalendar, choice: MAISChoice): MAISGroupLevels {
        val study = HashSet<String>()
        val sub = HashSet<String>()
        for ((event, info) in calendar.file.events.zip(calendar.infos)) {
            if (info == null || isLeave(info)) continue
            val levels = levels(event, info)
            study += levels.study
            levels.sub?.let { sub += it }
        }
        return MAISGroupLevels(
            if (choice.groups.isNullOrEmpty()) ICSSchoolCalendar.naturallySorted(study) else emptyList(), ICSSchoolCalendar.naturallySorted(sub),
        )
    }

    /**
     * The snapshot of the groups in `choice.fileGroups`: one or more per level of [groups] (`GroupNeeded` otherwise), each still in the
     * file (`ChoiceGone` otherwise). An event without groups of a level is for everybody of that level. [connection]: the app's stable key
     * of the connection (`MAISChoice.scope`). [previous] and [database] as in `ICSSchoolCalendar.snapshot`: pass the last snapshot on every
     * refresh, the database when there is none, and give the planner the result's `plannerPrevious` as `previous`. Throws [MAISError].
     */
    fun snapshot(
        calendar: ICSSchoolCalendar, university: MAISUniversity, choice: MAISChoice, connection: String, name: String, today: LocalDate,
        previous: SchoolSnapshot? = null, database: TabulaDatabase? = null,
    ): ICSSchoolCalendarResult {
        val levels = groups(calendar, choice)
        val chosen = choice.fileGroups.orEmpty().toSet()
        if (!(levels.studyGroups + levels.subgroups).containsAll(chosen)) throw MAISError.ChoiceGone
        for (level in listOf(levels.studyGroups, levels.subgroups)) if (level.isNotEmpty() && level.none { it in chosen }) throw MAISError.GroupNeeded
        val kept = ArrayList<ICSEvent>()
        val infos = ArrayList<ICSEventInfo?>()
        var otherGroups = 0
        for ((event, info) in calendar.file.events.zip(calendar.infos)) {
            if (info != null) {
                // Holidays in the timetable ("Riadna dovolenka") are no lessons.
                if (isLeave(info)) continue
                val groups = levels(event, info)
                if (levels.studyGroups.isNotEmpty() && groups.study.isNotEmpty() && groups.study.none { it in chosen } ||
                    groups.sub != null && groups.sub !in chosen
                ) {
                    otherGroups += 1
                    continue
                }
            }
            kept += event
            infos += info
        }
        val result = mapped {
            ICSSchoolCalendar(calendar.file.with(kept), infos, emptyList())
                .snapshot("mais", choice.scope(university, connection), name, null, timeZone, today, previous = previous, database = database)
        }
        if (result.isEmpty) throw MAISError.EmptyTimetable
        return result.copy(otherGroups = otherGroups)
    }

    private class Levels(val study: List<String>, val sub: String?)

    private fun levels(event: ICSEvent, info: ICSEventInfo): Levels {
        val sub = ICSSchoolText.group(event.description)
        return Levels(info.groups.filter { it != sub }, sub)
    }

    internal fun isLeave(info: ICSEventInfo): Boolean = ImportText.fold(info.subject) == "riadna dovolenka"

    internal inline fun <T> mapped(body: () -> T): T = try {
        body()
    } catch (error: ICSImportError) {
        throw when (error) {
            ICSImportError.TooLarge -> MAISError.TooLarge
            ICSImportError.NotACalendar -> MAISError.NotACalendar
            ICSImportError.Damaged -> MAISError.Damaged
            ICSImportError.NoLessons -> MAISError.EmptyTimetable
        }
    }

    /** The file starts with "BEGIN:VCALENDAR" (after a byte-order mark and white space); MAIS sends it as `application/plain`. */
    internal fun isCalendar(data: ByteArray): Boolean =
        String(data, 0, minOf(data.size, 64)).removePrefix("\uFEFF").trimStart('\t', '\n', '\r', ' ').startsWith("BEGIN:VCALENDAR", ignoreCase = true)

    // Event text

    internal fun describe(text: ICSEventText): ICSEventInfo? {
        // Groups and type are read from the whole title (AOS lists up to ~40 groups); only name and topic are shortened.
        val summary = ShareText.sanitize(text.summary, 20_000).text.collapsed()
        if (summary.isEmpty()) return null
        var head = summary
        var typeText = ""
        var type: LessonType? = null
        val dash = summary.lastIndexOf(" - ")
        if (dash >= 0) {
            val tail = summary.substring(dash + 3)
            // AOS also has codes Tabula has no type for ("PZ", "V", "Proj"): they go, the type stays empty.
            val isCode = tail.characterCount <= 4 && (tail == tail.uppercase() || ImportText.fold(tail) == "proj") &&
                tail.characters().all { isLetter(it.codePointAt(0)) }
            val known = lessonType(tail)
            // After "Name (code)" the tail is always the type, also one Tabula has no type for ("Odborná prax").
            if (known != null || isCode || summary[maxOf(dash - 1, 0)] == ')') {
                type = known
                typeText = tail
                head = summary.substring(0, dash)
            }
        }
        // A joint lecture names its subjects one after another: the first one names it.
        if ("), " in head) head = head.substringBefore("), ") + ")"
        var name = head
        var code: String? = null
        var topic: String? = null
        val groups = ArrayList<String>()
        val open = head.lastIndexOf('(')
        if (head.endsWith(")") && open > 0) {
            val inner = head.substring(open + 1, head.length - 1).trimSpaces()
            if (inner.isNotEmpty()) {
                code = inner
                name = head.substring(0, open).trimSpaces()
                // "Ruský jazyk 1 (AJAKb)": a one-word programme note before the code is no part of the subject's name; "Matematika (pre
                // informatikov)" is.
                val note = name.lastIndexOf('(')
                if (name.endsWith(")") && note > 0 && name.indexOf(' ', note) < 0) name = name.substring(0, note).trimSpaces()
            }
        } else {
            // AOS: "Name[, topic] G1, G2, …" — the groups are codes with a digit ("B11aBOŠ"), the first one after a space.
            val parts = head.split(", ").toMutableList()
            while (parts.size > 1 && isGroupCode(parts.last())) groups.add(0, parts.removeAt(parts.size - 1))
            val words = parts.last().parts(' ')
            if (words.size > 1 && isGroupCode(words.last())) {
                groups.add(0, words.last())
                parts[parts.size - 1] = words.dropLast(1).joinToString(" ")
            }
            name = parts[0]
            topic = if (parts.size > 1) parts.drop(1).joinToString(", ") else null
        }
        name = ICSExpansion.cleanAsWritten(name)
        topic = topic?.let(ICSExpansion::cleanAsWritten)
        if (name.isEmpty()) return null
        ICSSchoolText.group(text.description)?.let { groups += it }
        // "Príprava na test", "Konzultácia ku skúške" are lessons.
        val about = ImportText.fold(topic.orEmpty() + " " + typeText)
        val exam = if ("priprava" in about || "konzult" in about) null else ICSSchoolText.examKind(topic.orEmpty()) ?: ICSSchoolText.examKind(typeText)
        val (room, building) = place(text.location)
        return ICSEventInfo(
            name, code, type, groups, ICSSchoolText.teacher(text.description), room, building, exam, if (exam == null) null else topic ?: typeText,
        )
    }

    /** "Prednáška", "Cvičenie laboratórne" (lab), "Seminár", AOS's letters "P", "C". */
    internal fun lessonType(text: String): LessonType? {
        val words = text.parts(' ')
        if (words.size !in 1..3) return null
        if (words.drop(1).any { ImportVocabulary.lessonType(it, bracketed = false, slovak) == LessonType.lab }) return LessonType.lab
        return ImportVocabulary.lessonType(words[0], bracketed = true, slovak)
    }

    private val slovak = listOf("sk")

    internal fun isGroupCode(word: String): Boolean {
        val characters = word.characters()
        return characters.size in 3..20 && ' ' !in word && '/' !in word && characters.any { isNumber(it.codePointAt(0)) } &&
            characters.any { isLetter(it.codePointAt(0)) }
    }

    internal data class Place(val room: String?, val building: String?)

    /** "Street 1, name (room)" → room and building; "4109" → room; "Neuvedená 0, …" is "not given". */
    internal fun place(location: String): Place {
        val text = ICSExpansion.cleanAsWritten(location)
        if (text.isEmpty()) return Place(null, null)
        val open = text.lastIndexOf('(')
        val room = if (text.endsWith(")") && open >= 0) text.substring(open + 1, text.length - 1).trimSpaces() else ""
        if (room.isEmpty()) return Place(text, null)
        val before = text.substring(0, open)
        val building = if (", " in before) before.substringBefore(", ").trimSpaces() else ""
        return Place(room, building.takeIf { it.isNotEmpty() && !ImportText.fold(it).startsWith("neuveden") })
    }
}

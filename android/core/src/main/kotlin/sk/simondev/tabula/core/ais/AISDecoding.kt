package sk.simondev.tabula.core.ais

import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.model.DerivedUUID
import sk.simondev.tabula.core.model.ISOWeekParityPolicy
import sk.simondev.tabula.core.model.uuidString
import sk.simondev.tabula.core.schedule.WeekParity
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.*

// Shared reading of AIS answers (owner's coordinator decision M1, 2026-12-31): several spellings of a field are accepted where clients
// disagree. Always refused, with the field's name and never its value: an unknown key at the root, a missing required field, a wrong type,
// an unknown value of a known field. An unknown key inside a list item (`AISObject.classify`): empty value → ignored; a name about
// cancelling, moving, substituting, signing off or repeating → refused; a name about groups, enrolment, state or validity → imported but
// listed in `uncertainFields`; anything else → ignored. Ignored names go to `unknownFields`. Nothing is guessed into the database.

/** What one read produced, before [AISSnapshot.make] joins the reads. */
data class AISRead<Part>(
    /** Subjects the part refers to. */
    val subjects: List<SchoolSubject>,
    val part: Part,
    /** Items understood but left out on purpose (a letter grade of a subject without credits), shown as a count. */
    val leftOut: Int = 0,
    /** Names of keys inside list items that were ignored (never values), for the volunteer report. */
    val unknownFields: List<String> = emptyList(),
    /**
     * Names of unknown keys inside items that could mean the item is not the student's (group, enrolment, state, validity): the items were
     * imported, and the preview says some may not apply.
     */
    val uncertainFields: List<String> = emptyList(),
    /**
     * Timetable reads with odd/even weeks: what the user's odd-week answer belongs to (AiS2: first date of those lessons, UIS: the term
     * ID). Keep it with the answer and pass it back in `AISWeekAnchor.OddWeek`: a different one means "ask again".
     */
    val weekTerm: String? = null,
)

/** How odd and even weeks are counted for one timetable. */
sealed interface AISWeekAnchor {
    /**
     * The user said the week containing [containing] is odd, for the term [term] (`AISRead.weekTerm` of that time; null the first time). A
     * timetable of another term throws `WeekParityNeeded` so the user is asked again.
     */
    data class OddWeek(val containing: LocalDate, val term: String?) : AISWeekAnchor
    /** Odd = odd ISO calendar week, also across a 53-week year (2026: W53 and W01 are both odd). */
    data object CalendarWeeks : AISWeekAnchor
}

/**
 * The person a connection belongs to, only from the refresh's own proof read (`AiS2.person`, `UIS.person`), compared there with the stored
 * one. [AISSnapshot.make] takes nothing else, so a refresh cannot write another student's data into this connection.
 */
@ConsistentCopyVisibility
data class AISPerson private constructor(
    val university: AISUniversity,
    /** AiS2 study ID or UIS student number: store it with the connection, never log it. */
    val id: String,
) {
    override fun toString(): String = "AISPerson(${university.id})"

    internal companion object {
        /** [stored] is the connection's person (null when connecting); another one is `WrongPerson`. */
        fun of(university: AISUniversity, id: String, stored: String?): AISPerson {
            if (stored != null && stored != id) throw AISError.WrongPerson
            return AISPerson(university, id)
        }
    }
}

/** One refresh's snapshot plus what the preview shows besides it. */
@ConsistentCopyVisibility
data class AISSnapshot private constructor(
    val snapshot: SchoolSnapshot,
    /** Items left out on purpose, by kind (grades of subjects without credits). */
    val leftOut: Map<SchoolSyncKind, Int>,
    /** Ignored key names of all reads, for the volunteer report. */
    val unknownFields: List<String>,
    /** Uncertain key names of all reads (`AISRead.uncertainFields`). */
    val uncertainFields: List<String>,
) {
    /** The snapshot's scope holds the person's ID: never in logs. */
    override fun toString(): String = "AISSnapshot(${snapshot.source}, ${snapshot.subjects.size} subjects)"

    companion object {
        /**
         * One snapshot from the reads of one refresh. Subjects are joined by external ID (the first name read wins) and sorted, so the same
         * answers always give the same snapshot. Null parts were not read and change nothing (SCHOOL_SYNC.md §2).
         */
        fun make(
            person: AISPerson, name: String, timetable: AISRead<SchoolTimetable>? = null, changes: AISRead<SchoolPart<SchoolChange>>? = null,
            grades: AISRead<SchoolPart<SchoolGrade>>? = null, exams: AISRead<SchoolPart<SchoolExam>>? = null,
        ): AISSnapshot {
            val reads = mapOf(
                SchoolSyncKind.lessons to timetable, SchoolSyncKind.changes to changes, SchoolSyncKind.grades to grades, SchoolSyncKind.exams to exams,
            )
            val subjects = HashMap<String, SchoolSubject>()
            for (subject in reads.values.flatMap { it?.subjects.orEmpty() }) {
                subjects.merge(subject.externalID, subject) { known, more ->
                    known.copy(shortName = known.shortName ?: more.shortName, credits = known.credits ?: more.credits)
                }
            }
            val university = person.university
            val snapshot = SchoolSnapshot(
                university.product.source, university.scope(person.id), name, subjects.values.sortedWith(AISText.subjectOrder), timetable?.part,
                changes?.part, grades?.part, exams = exams?.part,
            )
            return AISSnapshot(
                snapshot, reads.mapValues { it.value?.leftOut ?: 0 }.filterValues { it > 0 },
                reads.values.flatMapTo(HashSet()) { it?.unknownFields.orEmpty() }.sortedByScalars(),
                reads.values.flatMapTo(HashSet()) { it?.uncertainFields.orEmpty() }.sortedByScalars(),
            )
        }

        /**
         * AiS2 reads one year sheet: subjects of the last answer with credits that [current] does not name (earlier years) are carried, so the
         * credit total never drops a passed course (RISKS #157), also when only exam dates were read. Swift: `AISConnection.carryingCredits`.
         */
        fun carryingCredits(current: SchoolSnapshot, previous: SchoolSnapshot?): SchoolSnapshot =
            if (previous?.scope != current.scope) current else current.addingSubjects(previous.subjects.filter { it.credits != null })
    }
}

/** Names of fields that were not understood, collected while decoding. */
internal class AISReport {
    private val fields = HashSet<String>()
    private val ignored = HashSet<String>()
    private val uncertain = HashSet<String>()

    fun add(path: String) { if (fields.size < 40) fields += path }
    /** An ignored key inside a list item. */
    fun ignore(path: String) { if (ignored.size < 40) ignored += path }
    /** An unknown key inside an item that was imported anyway but may mean "not the student's". */
    fun doubt(path: String) { if (uncertain.size < 40) uncertain += path }

    fun finish() { if (fields.isNotEmpty()) throw AISError.UnexpectedAnswer(fields.sortedByScalars()) }

    val unknownFields: List<String> get() = ignored.sortedByScalars()
    val uncertainFields: List<String> get() = uncertain.sortedByScalars()
}

/** One JSON object: every key must be known at the root; inside list items unknown keys are classified ([classify]). */
internal class AISObject private constructor(val members: Map<String, JSONValue>, val path: String, private val report: AISReport) {
    enum class Kind { ignored, refused, uncertain }

    /** The first of [keys] that is present and not null or an empty string. */
    fun first(keys: List<String>): Pair<String, JSONValue>? {
        for (key in keys) {
            val value = members[key]
            if (value == null || value == JSONValue.Null || value is JSONValue.Text && AISText.clean(value.value).isEmpty()) continue
            return key to value
        }
        return null
    }

    fun has(key: String): Boolean = key in members

    private fun <T> refused(key: String): T? { report.add("$path.$key"); return null }

    /** Cleaned text of a string or integer field; anything else is reported. */
    fun text(vararg keys: String): String? {
        val (key, value) = first(keys.asList()) ?: return null
        return when (value) {
            is JSONValue.Text -> AISText.clean(value.value)
            is JSONValue.Integer -> value.value.toString()
            else -> refused(key)
        }
    }

    /** A number given as a number or as text with a decimal comma or point. */
    fun number(vararg keys: String): Double? {
        val (key, value) = first(keys.asList()) ?: return null
        return when (value) {
            is JSONValue.Integer -> value.value.toDouble()
            is JSONValue.Real -> value.value
            is JSONValue.Text -> AISText.clean(value.value).replace(',', '.').swiftDouble()
            else -> null
        } ?: refused(key)
    }

    /** `true`/`false` as JSON or as the text "true"/"false" (UIS sends booleans as text: mendelu-is-extension reis-data.md). */
    fun flag(vararg keys: String): Boolean? {
        val (key, value) = first(keys.asList()) ?: return null
        return when (value) {
            is JSONValue.Bool -> value.value
            is JSONValue.Text -> AISText.clean(value.value).toBooleanStrictOrNull()
            else -> null
        } ?: refused(key)
    }

    /** An array field; null or missing is null, any other type is reported. */
    fun list(key: String): List<JSONValue>? = when (val value = members[key]) {
        null, JSONValue.Null -> null
        is JSONValue.Array -> value.items
        else -> refused(key)
    }

    /** An array field that must be there: missing or null is reported too. */
    fun requiredList(key: String): List<JSONValue>? = list(key) ?: refused(key)

    companion object {
        /** Folded name parts that mean cancelled, moved, substituted, signed off or repeating: refused when the value is not empty. */
        val refusedNameParts = listOf(
            "zrus", "storno", "cancel", "odpad", "presun", "nahrad", "supl", "odhlas", "tyzd", "tyden", "week", "parit", "pravid", "period",
            "freq", "cykl", "cycle",
        )
        /** Folded name parts about group, enrolment, state or validity: imported, but listed in `uncertainFields`. */
        val uncertainNameParts = listOf(
            "skup", "group", "kruz", "zapis", "zaps", "regist", "prihl", "stav", "status", "state", "platn", "valid", "datum", "date", "aktiv",
            "active",
        )

        /** What an unknown key inside a list item means: empty values say nothing; the name decides the rest. */
        fun classify(key: String, value: JSONValue): Kind {
            val isEmpty = when (value) {
                JSONValue.Null -> true
                is JSONValue.Bool -> !value.value
                is JSONValue.Integer -> value.value == 0L
                is JSONValue.Real -> value.value == 0.0
                is JSONValue.Text -> AISText.clean(value.value).isEmpty()
                is JSONValue.Array -> value.items.isEmpty()
                is JSONValue.Object -> false
            }
            if (isEmpty) return Kind.ignored
            val folded = ImportText.fold(key).lowercase()
            return if (refusedNameParts.any { it in folded }) Kind.refused
            else if (uncertainNameParts.any { it in folded }) Kind.uncertain else Kind.ignored
        }

        /** Null (reported) when [value] is not an object. Unknown keys are refused at `(root)`, else classified. */
        fun of(value: JSONValue, path: String, known: Set<String>, report: AISReport): AISObject? {
            if (value !is JSONValue.Object) {
                report.add(path)
                return null
            }
            for ((key, member) in value.members) {
                if (key in known) continue
                val name = path + "." + safeName(key)
                when (if (path == "(root)") Kind.refused else classify(key, member)) {
                    Kind.ignored -> report.ignore(name)
                    Kind.refused -> report.add(name)
                    Kind.uncertain -> report.doubt(name)
                }
            }
            return AISObject(value.members, path, report)
        }

        /** A key as it may appear in a report: a plain identifier, else "?" (a key could itself be data). */
        fun safeName(key: String): String {
            fun isLetter(c: Char) = c in 'A'..'Z' || c in 'a'..'z' || c == '_'
            return if (key.length in 1..40 && isLetter(key[0]) && key.all { isLetter(it) || it in '0'..'9' }) key else "?"
        }
    }
}

internal object AISText {
    /** Control characters and runs of white space become one space; at most 300 characters. */
    fun clean(text: String): String {
        val out = StringBuilder(text.length)
        var hasSpace = false
        for (scalar in text.codePoints()) {
            val type = Character.getType(scalar).toByte()
            if (type == Character.CONTROL || type == Character.FORMAT || Character.isSpaceChar(scalar)) {
                hasSpace = out.isNotEmpty()
            } else {
                if (hasSpace) out.append(' ')
                hasSpace = false
                out.appendCodePoint(scalar)
            }
        }
        return out.toString().prefixCharacters(300)
    }

    val subjectOrder: Comparator<SchoolSubject> =
        Comparator<SchoolSubject> { a, b -> compareCanonical(ImportText.fold(a.name), ImportText.fold(b.name)) }.thenByCanonical { it.externalID }

    /** A subject from a code and a name, either of which may be missing; null when both are. */
    fun subject(code: String?, name: String?): SchoolSubject? {
        val externalID = code ?: name ?: return null
        return SchoolSubject(externalID, name ?: externalID, if (name != null && code != name) code else null)
    }

    /** Unique values in order, joined by ", "; null when empty. */
    fun join(values: List<String>): String? = values.filter { it.isNotEmpty() }.distinct().ifEmpty { null }?.joinToString(", ")
}

internal object AISDates {
    private val compact = Regex("([0-9]{4})([0-9]{2})([0-9]{2})")
    private val iso = Regex("([0-9]{4})-([0-9]{2})-([0-9]{2})(?![0-9])(.*)", RegexOption.DOT_MATCHES_ALL)
    private val slovak = Regex("([0-9]{1,2})\\. *([0-9]{1,2})\\. *([0-9]{4})(?![0-9]).*", RegexOption.DOT_MATCHES_ALL)

    /**
     * Accepts `YYYYMMDD` (UIS, mendelu-is-extension), `YYYY-MM-DD` alone or with a time and zone (ais2-exam-watcher `datumEn`; see [zoned])
     * and `D.M.YYYY` with optional spaces and anything after (`datumSk`, ais-euba `skDate`: "18.12.2026, 08.00"). Years 2000…2100 only.
     */
    fun date(text: String): LocalDate? {
        fun of(year: String, month: String, day: String) = LocalDate.of(year.toInt(), month.toInt(), day.toInt())
        val date = compact.matchEntire(text)?.destructured?.let { (y, m, d) -> of(y, m, d) }
            ?: iso.matchEntire(text)?.destructured?.let { (y, m, d, rest) -> of(y, m, d)?.let { if (rest.isEmpty()) it else zoned(it, rest) } }
            ?: slovak.matchEntire(text)?.destructured?.let { (d, m, y) -> of(y, m, d) }
        return date?.takeIf { it.year in 2000..2100 }
    }

    private val zone: ZoneId = timeZone("Europe/Bratislava")!!
    private val clock = Regex("[T ]([0-9]{2}):([0-9]{2})(?::([0-9]{2})(?:\\.[0-9]+)?)?(Z|[+-][0-9]{2}:?[0-9]{2})?")

    /**
     * The day of [day] + [rest] (`T`/space, `HH:MM[:SS[.fff]]`, then nothing, `Z` or `±HH[:]MM`) in Europe/Bratislava: a time with a zone is
     * converted ("2026-12-07T23:30:00Z" is 8 December there), a time without one is local. Anything else is null.
     */
    fun zoned(day: LocalDate, rest: String): LocalDate? {
        val (hours, minutes, seconds, offset) = clock.matchEntire(rest)?.destructured ?: return null
        val second = seconds.ifEmpty { "0" }.toInt()
        if (hours.toInt() > 23 || minutes.toInt() > 59 || second > 60) return null
        if (offset.isEmpty()) return day
        var shift = 0
        if (offset != "Z") {
            val (h, m) = offset.substring(1, 3).toInt() to offset.takeLast(2).toInt()
            if (h > 14 || m > 59) return null
            shift = (h * 3600 + m * 60) * if (offset[0] == '-') -1 else 1
        }
        val instant = Instant.ofEpochSecond(day.daysSinceEpoch * 86_400L + hours.toInt() * 3600 + minutes.toInt() * 60 + second - shift)
        return LocalDate.of(instant.atZone(zone).toLocalDate())
    }

    private val hourMinute = Regex("(?<![0-9])([0-9]{1,2}):([0-9]{2})(?![0-9])")

    /** The first `H:MM` or `HH:MM` in [text] ("09:15 - 10:45 (90min)" → 09:15, as ais-euba `hhmm`). */
    fun time(text: String): LocalTime? = hourMinute.find(text)?.destructured?.let { (hour, minute) -> LocalTime.of(hour.toInt(), minute.toInt()) }
}

/**
 * Slovak university letter grades (SCHOOL_SYNC_MAIS.md §2, owner decision M-1): A=1, B=1.5, C=2, D=2.5, E=3, FX=4; the weight is the
 * subject's credits and the letter is the grade's title.
 */
enum class AISLetterGrade(val rawValue: String, val valueHundredths: Int) {
    a("A", 100), b("B", 150), c("C", 200), d("D", 250), e("E", 300), fx("FX", 400);

    companion object {
        fun of(text: String): AISLetterGrade? = AISText.clean(text).uppercase(Locale.ROOT).let { letter -> entries.firstOrNull { it.rawValue == letter } }
    }
}

/** Odd or even weeks of a lesson. */
internal enum class AISWeekParity {
    odd, even;

    val cycleWeeks: Set<Int> get() = setOf(if (this == odd) 1 else 2)

    companion object {
        private val oddWords = setOf("neparny", "neparne", "neparnom", "neparnych", "lichy", "liche", "lichem", "lichych", "odd")
        private val evenWords = setOf("parny", "parne", "parnom", "parnych", "sudy", "sude", "sudem", "sudych", "even")
        private val weekWords = setOf("tyzden", "tyzdne", "tyzdni", "tyzdnoch", "tyden", "tydny", "tydnu", "tydnech", "week", "weeks")

        /**
         * From words only ("nepárny týždeň", "sudý týden", "odd weeks"); a code nobody has shown is null. With [needsWeekWord] the word for
         * "week" must follow, so a free note that merely contains "párny" is not read (AIS+ schedule.js reads notes that way).
         */
        fun of(text: String, needsWeekWord: Boolean = false): AISWeekParity? {
            val words = ImportText.fold(text).partsWhere { !isLetter(it) }
            for ((index, word) in words.withIndex()) {
                val parity = if (word in oddWords) odd else if (word in evenWords) even else continue
                if (!needsWeekWord || words.getOrNull(index + 1) in weekWords) return parity
            }
            return null
        }

        /** The two-week cycle in which the week of [oddWeek] (any day of it) is week 1. */
        fun cycle(oddWeek: LocalDate) = SchoolWeekCycle(2, null, oddWeek, 1)
    }
}

internal object AISLessons {
    /**
     * A free-form timetable (lessons at their own times, no bells) with IDs; a two-week cycle when a lesson has odd or even weeks. [term] is
     * the answer's `weekTerm`.
     */
    fun timetable(
        subjects: Map<String, SchoolSubject>, lessons: List<SchoolLesson>, weeks: AISWeekAnchor?, term: String?, report: AISReport,
    ): AISRead<SchoolTimetable> {
        val named = withIDs(lessons)
        var cycle: SchoolWeekCycle? = null
        // Without a term from the answer, the odd/even lessons themselves are the term: when they change, ask again.
        val parityIDs = named.filter { it.cycleWeeks != null }.map { it.externalID }.sortedCanonically()
        val weekTerm = term ?: if (parityIDs.isEmpty()) null else "lessons:" + DerivedUUID.make("ais.weekTerm|" + parityIDs.joinToString("\n")).uuidString
        if (parityIDs.isNotEmpty()) {
            cycle = when (weeks) {
                null -> throw AISError.WeekParityNeeded
                is AISWeekAnchor.OddWeek -> {
                    if (weeks.term != null && weeks.term != weekTerm) throw AISError.WeekParityNeeded
                    AISWeekParity.cycle(oddWeek = weeks.containing)
                }
                AISWeekAnchor.CalendarWeeks -> SchoolWeekCycle(2, null, isoWeekParityOffset = 0)
            }
        }
        // Weekdays shown: Monday–Friday plus any day that has a lesson.
        return AISRead(
            subjects.values.sortedWith(AISText.subjectOrder), SchoolTimetable(emptyList(), Weekday.workweek + named.map { it.weekday }, cycle, named),
            unknownFields = report.unknownFields, uncertainFields = report.uncertainFields, weekTerm = if (cycle == null) null else weekTerm,
        )
    }

    /**
     * Content-derived external IDs (subject, type, day, times, weeks, first date), numbered when equal, in a fixed order. AiS2 shows no
     * lesson ID and UIS's `id` is only seen on dated lessons; room and teacher stay out, so a room change updates the lesson.
     */
    private fun withIDs(lessons: List<SchoolLesson>): List<SchoolLesson> {
        fun key(l: SchoolLesson) = listOf(
            l.subjectID, l.lessonType?.rawValue.orEmpty(), l.weekday.rawValue.toString(), l.start?.isoString.orEmpty(), l.end?.isoString.orEmpty(),
            l.cycleWeeks?.sorted()?.joinToString(",") ?: "*", l.validity?.start?.isoString.orEmpty(),
        ).joinToString("|")
        fun order(l: SchoolLesson) = listOf(key(l), l.validity?.end?.isoString.orEmpty(), l.room.orEmpty(), l.building.orEmpty(), l.teacher.orEmpty()).joinToString("|")
        val counts = HashMap<String, Int>()
        return lessons.map { order(it) to it }.sortedWith { a, b -> compareCanonical(a.first, b.first) }.map { (_, lesson) ->
            val base = key(lesson)
            lesson.copy(externalID = base + "#" + counts.merge(base, 1, Int::plus))
        }.sortedWith(compareBy<SchoolLesson>({ it.weekday }, { it.start?.minuteOfDay ?: 0 }).thenByCanonical { it.externalID })
    }

    /** Week of [cycle] that contains [date] (weeks start on Monday, as at Slovak universities). */
    fun cycleWeek(date: LocalDate, cycle: SchoolWeekCycle): Int {
        cycle.isoWeekParityOffset?.let {
            return WeekParity.cycleWeek(WeekParity.representativeISOWeek(date, Weekday.monday), ISOWeekParityPolicy.strict, it, cycle.length)
        }
        fun monday(day: LocalDate) = day.adding(days = 1 - day.weekday.rawValue)
        return Math.floorMod(monday(cycle.anchorDate).days(to = monday(date)) / 7 + cycle.anchorWeek - 1, cycle.length) + 1
    }

    /** Whether the weekly [lesson] takes place on [date]. */
    fun occurs(lesson: SchoolLesson, date: LocalDate, cycle: SchoolWeekCycle?): Boolean {
        if (lesson.weekday != date.weekday || lesson.validity != null && date !in lesson.validity) return false
        return lesson.cycleWeeks == null || cycle == null || cycleWeek(date, cycle) in lesson.cycleWeeks
    }
}

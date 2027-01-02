package sk.simondev.tabula.core.edupage

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.imports.ICSExpansion
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.RotationResolver
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.share.ShareLimits
import sk.simondev.tabula.core.support.*

/** What a school publishes without sign-in (`getTTViewerData`). */
data class EduPageTimetableList(
    val entries: List<Entry>,
    val defaultNumber: String?,
    /** Whether the dated view (changes) may be read. */
    val datedAllowed: Boolean,
    val asksLogin: Boolean,
) {
    data class Entry(val number: String, val year: Long?, val text: String, val from: LocalDate?, val hidden: Boolean)

    sealed interface Availability {
        /** A timetable can be read: this one. */
        data class Published(val entry: Entry) : Availability
        /** The school shows its timetable only to signed-in users. */
        data object SignInRequired : Availability
        /** Nothing visible and no sign-in offered. */
        data object NothingPublished : Availability
    }

    /**
     * The timetable to read on [today]: the school's default when it is visible, else the visible one that started last on or before
     * today, else the next one to start. Hidden timetables are never read. Private = no visible one and `asklogin`.
     */
    fun availability(today: LocalDate): Availability {
        val visible = entries.filter { !it.hidden }
        val entry = visible.firstOrNull { defaultNumber != null && it.number == defaultNumber }
            ?: visible.filter { (it.from ?: LocalDate.earliest) <= today }.maxByOrNull { it.from ?: LocalDate.earliest }
            ?: visible.minByOrNull { it.from ?: LocalDate.latest }
        return if (entry != null) Availability.Published(entry) else if (asksLogin) Availability.SignInRequired else Availability.NothingPublished
    }

    companion object {
        /** Throws [EduPageError]. */
        fun read(answer: ByteArray): EduPageTimetableList {
            val r = EduPageJSON.obj(EduPageJSON.parse(answer)["r"]) ?: throw EduPageError.Unreadable
            val regular = EduPageJSON.obj(r["regular"])
            val entries = EduPageJSON.objects(regular?.get("timetables")).mapNotNull { row ->
                val number = EduPageJSON.text(row["tt_num"]) ?: return@mapNotNull null
                Entry(
                    number, EduPageJSON.int(row["year"]), EduPageJSON.name(row["text"]) ?: number, EduPageJSON.date(row["datefrom"]),
                    EduPageJSON.bool(row["hidden"]),
                )
            }
            return EduPageTimetableList(
                entries, EduPageJSON.text(regular?.get("default_num")), EduPageJSON.bool(EduPageJSON.obj(r["current"])?.get("allow")),
                EduPageJSON.bool(r["asklogin"]),
            )
        }

        /** The year EduPage files a date under: the school year starting in August. */
        fun schoolYear(of: LocalDate): Int = if (of.month >= 8) of.year else of.year - 1
    }
}

/** One timetable (`regularttGetData`): its tables, read leniently. `studentids` are never read. */
class EduPageBase private constructor(
    /** Ascending, without overlaps (a period that overlaps an earlier one is left out). */
    val periods: List<Period>,
    /** Week names of the cycle (`weeks` table), e.g. ["Week A", "Week B"]. */
    val weeks: List<Named>,
    val terms: List<Named>,
    val days: List<Named>,
    /** By name. */
    val classes: List<Named>,
    val subjects: Map<String, Named>,
    internal val groups: Map<String, Group>,
    private val divisionRows: List<Division>,
    /** Short names only: the public timetable has no full teacher names. */
    internal val teachers: Map<String, String>,
    internal val classrooms: Map<String, String>,
    private val lessons: Map<String, LessonRow>,
    private val cards: List<Card>,
) {
    data class Period(
        /** What cards and dated items name it by (`period`; at some schools period "0" is named "1"). */
        val key: String,
        val label: String?,
        val start: LocalTime,
        val end: LocalTime,
    )

    data class Named(val id: String, val name: String, val short: String?)
    data class Group(val id: String, val name: String, val classID: String, val entireClass: Boolean)

    /** A way a class is split; only divisions with more than one group are offered. */
    data class Division(val id: String, val classID: String, val groups: List<Group>)

    internal class LessonRow(
        val subjectID: String, val teacherIDs: List<String>, val groupIDs: List<String>, val classIDs: Set<String>, val span: Int, val terms: String,
    )

    internal class Card(val id: String, val lessonID: String, val period: String, val days: String, val weeks: String, val classroomIDs: List<String>)

    // Choices

    /** The divisions of a class in which the user picks a group (more than one group, none of them the whole class). */
    fun divisions(ofClass: String): List<Division> =
        divisionRows.filter { division -> division.classID == ofClass && division.groups.size > 1 && division.groups.none { it.entireClass } }

    /** True when the lessons of the class differ between weeks of the cycle, so which week is A must be known. */
    fun needsWeekCycle(selection: Selection, today: LocalDate): Boolean {
        val chosen = if (cycleLength == null) null else resolveOrNull(selection)
        return chosen != null && placements(chosen, term(selection, today)).lessons.any { it.cycleWeeks != null }
    }

    /** 2…6 weeks; null when the timetable has one week, or more than a week cycle can hold. */
    internal val cycleLength: Int? get() = weeks.size.takeIf { it in WeekCycle.validLengths }

    /**
     * The half-year of [today] when the timetable has two terms (February–July = the second), else the first; null with one.
     * EduPage's public terms have no dates.
     */
    fun defaultTerm(today: LocalDate): Int? = if (terms.size <= 1) null else if (terms.size == 2 && today.month in 2..7) 1 else 0

    internal fun term(selection: Selection, today: LocalDate): Int? = selection.term ?: defaultTerm(today)

    // Snapshot

    /**
     * What the user chose, by name, because EduPage numbers classes, groups, lessons and cards anew in every timetable version: the
     * class; per division (key: [divisionKeys]) the chosen group's name, a division not named = "None"; a term (null = by date); which
     * week of the cycle the week containing `weekAnchor.date` is, and [weekShift], a correction found later (it moves the lessons from
     * today on, never the cycle, so past weeks stay). Found again by name after every read ([check]).
     */
    data class Selection(
        val className: String, val groups: Map<String, String> = emptyMap(), val term: Int? = null, val weekAnchor: WeekAnchor? = null,
        val weekShift: Int? = null,
    ) : JSONEncodable {
        override fun toJSON() = jsonObject(
            "className" to className, "groups" to groups, "term" to term, "weekAnchor" to weekAnchor, "weekShift" to weekShift,
        )

        companion object : JSONDecodable<Selection> {
            override fun fromJSON(json: JSONValue) = Selection(
                json.need("className", Decode.string), json.need("groups", Decode.map(Decode.string)), json.opt("term", Decode.int),
                json.opt("weekAnchor", WeekAnchor), json.opt("weekShift", Decode.int),
            )
        }
    }

    /**
     * The subjects the groups of [division] are taught (names, sorted): tells a pupil which split of the class a choice is about
     * ("English, German" rather than "Group 1 / Group 2").
     */
    fun subjectNames(division: Division): List<String> {
        val ids = division.groups.mapTo(HashSet()) { it.id }
        return lessons.values.filter { division.classID in it.classIDs && it.groupIDs.any(ids::contains) }.mapNotNullTo(HashSet()) { subjectName(it.subjectID) }.sortedCanonically()
    }

    data class KeyedDivision(val division: Division, val key: String)

    /**
     * The key of a division in a selection: its sorted group names; when another division of the class has the same names, plus "#" and
     * the sorted subject names of its lessons, so the key never depends on the order in the answer. Divisions equal in both ("twins")
     * get "#2", "#3" by order: a school that swaps twins swaps the user's choice there (documented limit; never asked again for good).
     */
    fun divisionKeys(ofClass: String): List<KeyedDivision> {
        val all = divisions(ofClass).map { KeyedDivision(it, it.groups.map(Group::name).sortedCanonically().joinToString("|")) }
        val counts = all.groupingBy { it.key }.eachCount()
        // Subject names per group of the class, once (only needed when two divisions share their names).
        val subjectsByGroup = HashMap<String, HashSet<String>>()
        if (counts.size < all.size) {
            for (lesson in lessons.values) {
                if (ofClass !in lesson.classIDs) continue
                val name = subjectName(lesson.subjectID) ?: continue
                for (group in lesson.groupIDs) subjectsByGroup.getOrPut(group) { HashSet() } += name
            }
        }
        val seen = HashMap<String, Int>()
        return all.map { keyed ->
            if (counts.getValue(keyed.key) == 1) return@map keyed
            val subjects = keyed.division.groups.flatMapTo(HashSet()) { subjectsByGroup[it.id].orEmpty() }
            val key = keyed.key + "#" + subjects.sortedCanonically().joinToString(",")
            val count = seen.merge(key, 1, Int::plus)!!
            keyed.copy(key = if (count == 1) key else "$key#$count")
        }
    }

    /**
     * The week containing [date] is cycle week [week]; with [isoWeekParityOffset] the cycle follows the printed ISO week number
     * (`SchoolWeekCycle.isoWeekParityOffset`) and [date]/[week] only record what was seen.
     */
    data class WeekAnchor(val date: LocalDate, val week: Int, val isoWeekParityOffset: Int? = null) : JSONEncodable {
        override fun toJSON() = jsonObject("date" to date, "week" to week, "isoWeekParityOffset" to isoWeekParityOffset)

        companion object : JSONDecodable<WeekAnchor> {
            override fun fromJSON(json: JSONValue) =
                WeekAnchor(json.need("date", LocalDate), json.need("week", Decode.int), json.opt("isoWeekParityOffset", Decode.int))
        }
    }

    /** What was left out, counted for the preview. */
    data class LeftOut(
        /** Cards without a day, a known period or a known subject. */
        val unplaced: Int = 0,
        /** Cards in only some weeks of a cycle longer than 6 weeks. */
        val unsupportedWeeks: Int = 0,
        /** Dated items whose period or subject is not in the timetable. */
        val unreadableChanges: Int = 0,
    )

    /** The class and the user's groups in this timetable version, by their IDs here; [offered] = groups of divisions the user picks in. */
    internal class Chosen(val classID: String, val groupIDs: Set<String>, val offered: Set<String>)

    /** Throws `ClassNotFound` or `GroupsChanged` when [selection] no longer fits this timetable version (ask again). */
    fun check(selection: Selection) { resolve(selection) }

    /**
     * The class and groups of [selection] in this version, found by name. A class that is gone is `ClassNotFound`; a chosen group or its
     * division that is gone is `GroupsChanged` (ask again: never silently fewer lessons).
     */
    internal fun resolve(selection: Selection): Chosen {
        val schoolClass = classes.firstOrNull { it.name == selection.className } ?: throw EduPageError.ClassNotFound
        val keyed = divisionKeys(schoolClass.id)
        val chosen = selection.groups.mapTo(HashSet()) { (key, name) ->
            keyed.firstOrNull { it.key == key }?.division?.groups?.firstOrNull { it.name == name }?.id ?: throw EduPageError.GroupsChanged
        }
        return Chosen(schoolClass.id, chosen, keyed.flatMapTo(HashSet()) { entry -> entry.division.groups.map { it.id } })
    }

    internal fun resolveOrNull(selection: Selection): Chosen? = try { resolve(selection) } catch (_: EduPageError) { null }

    data class SnapshotResult(val snapshot: SchoolSnapshot, val leftOut: LeftOut)

    /**
     * The weekly timetable of the chosen class and groups as a snapshot (subjects by name; colours come from the planner). Every
     * external ID comes from content (subject name, groups, day, period, weeks), never from EduPage's numbers. A cycle without
     * `selection.weekAnchor` takes the week of [today] as week 1: ask first ([needsWeekCycle], [detectWeek]). Throws [EduPageError].
     */
    fun snapshot(school: EduPageSchool, selection: Selection, today: LocalDate): SnapshotResult {
        val length = cycleLength
        // Any stored number is safe: the shift and the offset are taken modulo the cycle (no overflow).
        val shift = Math.floorMod(selection.weekShift ?: 0, length ?: 1)
        val placed = placements(resolve(selection), term(selection, today), shift)
        var lessons = placed.lessons
        var leftOut = placed.leftOut
        var cycle: SchoolWeekCycle? = null
        if (length != null && lessons.any { it.cycleWeeks != null }) {
            // The cycle's labels follow the shift, so "A" stays the school's A.
            val names = weeks.map { it.short ?: it.name }
            val labels = names.indices.map { names[Math.floorMod(it + shift, length)] }
            cycle = weekCycle(selection.weekAnchor ?: WeekAnchor(today, 1), length, labels.takeIf { it.toSet().size == length })
        } else {
            lessons = lessons.map { if (it.cycleWeeks == null) it else it.copy(cycleWeeks = null) }
        }
        if (lessons.size > ShareLimits.maxLessons) {
            leftOut = leftOut.copy(unplaced = leftOut.unplaced + lessons.size - ShareLimits.maxLessons)
            lessons = lessons.take(ShareLimits.maxLessons)
        }
        val days = this.days.indices.mapNotNull { Weekday.of(it + 1) }.toSet() + lessons.map { it.weekday }
        val snapshot = SchoolSnapshot(
            "edupage", scope(school, selection.className), selection.className, schoolSubjects(lessons.mapTo(HashSet()) { it.subjectID }),
            SchoolTimetable(periods.map { SchoolPeriod(it.key, it.label, it.start, it.end) }, days.ifEmpty { Weekday.workweek }, cycle, lessons),
        )
        return SnapshotResult(snapshot, leftOut)
    }

    private fun weekCycle(anchor: WeekAnchor, length: Int, labels: List<String>?): SchoolWeekCycle =
        anchor.isoWeekParityOffset?.let { SchoolWeekCycle(length, labels, isoWeekParityOffset = Math.floorMod(it, length)) }
            ?: SchoolWeekCycle(length, labels, mondays.startOfWeek(containing = anchor.date), anchor.week.coerceIn(1, length))

    /**
     * [selection] with the week of the cycle found again in the dated weeks (every refresh, when the school allows the dated view: a
     * school may restart its A/B count, e.g. after the ISO week 53 of 2026); unchanged when they do not say. Without an anchor yet the
     * found one is taken. With one, the cycle stays (past weeks never move) and `weekShift` records how far the school's weeks are off
     * from today on.
     */
    fun refreshed(selection: Selection, dated: List<EduPageDated>, today: LocalDate): Selection {
        val found = (detectWeek(dated, selection, today) as? WeekDetection.Found)?.anchor ?: return selection
        val length = cycleLength ?: return selection
        val anchor = selection.weekAnchor ?: return selection.copy(weekAnchor = found)
        val cycle = RotationScheme.WeekCycle(WeekCycle(length, weekCycle(anchor, length, null).anchor))
        val rotationWeek = RotationResolver(cycle, Weekday.monday).cycleWeek(on = found.date) ?: return selection
        return selection.copy(weekShift = Math.floorMod(found.week - rotationWeek, length).takeIf { it != 0 })
    }

    /** The subjects with these names (a subject's external ID is its name), by name. */
    internal fun schoolSubjects(names: Set<String>): List<SchoolSubject> =
        subjects.values.sortedWith(byName).filter { it.name in names }.distinctBy { it.name }.map { SchoolSubject(it.name, it.name, it.short) }

    /** The name of the subject with this ID in this version. */
    internal fun subjectName(id: String?): String? = id?.let { subjects[it]?.name }

    /** Groups of the class the user is in: the whole class, the chosen ones, and groups nobody chooses (a division of one). */
    private fun isUsersGroup(group: Group, chosen: Chosen): Boolean =
        group.entireClass || group.id in chosen.groupIDs || group.id !in chosen.offered

    /** Names of the user's groups in the class, plus "" for the whole class (dated items name groups, not IDs). */
    internal fun groupNames(chosen: Chosen): Set<String> =
        groups.values.filter { it.classID == chosen.classID && isUsersGroup(it, chosen) }.mapTo(hashSetOf("")) { it.name }

    /** What a lesson gives to each of its cards; null = not the user's. */
    private class LessonPart(val row: LessonRow, val groupKey: String, val teacher: String?, val isInTerm: Boolean)

    private fun part(row: LessonRow, chosen: Chosen, term: Int?): LessonPart? {
        if (chosen.classID !in row.classIDs) return null
        // The groups of the class the lesson names; empty = the whole class.
        val own = row.groupIDs.mapNotNull { groups[it] }.filter { it.classID == chosen.classID }
        if (own.isNotEmpty() && own.none { isUsersGroup(it, chosen) }) return null
        return LessonPart(
            row, own.filter { !it.entireClass }.map { it.name }.sortedCanonically().joinToString(","), text(row.teacherIDs, teachers),
            // Like weeks: a position missing from a shorter mask is off.
            isInTerm = term == null || terms.size <= 1 || row.terms.isEmpty() || row.terms.getOrNull(term) == '1',
        )
    }

    private fun text(ids: List<String>, names: Map<String, String>): String? =
        ids.mapNotNull { names[it] }.ifEmpty { null }?.let { ICSExpansion.cleanAsWritten(it.joinToString(", ")) }

    internal class Placements(val lessons: List<SchoolLesson>, val leftOut: LeftOut)

    /**
     * The weekly lessons of the class: one per card and day. Masks of any length are read position by position (day 0 = Monday); an empty
     * weeks mask, or one with every week of the cycle, is every week. External ID = subject name, groups, day, period and weeks, plus a
     * counter for identical ones (in room and teacher order). [shift]: the school's week w is cycle week w − shift (a correction found
     * after connecting).
     */
    internal fun placements(chosen: Chosen, term: Int?, shift: Int = 0): Placements {
        val result = ArrayList<SchoolLesson>()
        var unplaced = 0
        var unsupportedWeeks = 0
        val periodKeys = periods.mapTo(HashSet()) { it.key }
        val weekCount = weeks.size
        val parts = HashMap<String, LessonPart?>()
        for (card in cards) {
            val part = parts.getOrPut(card.lessonID) { lessons[card.lessonID]?.let { part(it, chosen, term) } } ?: continue
            if (!part.isInTerm) continue
            val days = Weekday.entries.filter { card.days.getOrNull(it.ordinal) == '1' }
            val subject = subjectName(part.row.subjectID)
            if (card.period !in periodKeys || days.isEmpty() || subject == null) {
                unplaced += 1
                continue
            }
            var cycleWeeks: Set<Int>? = null
            if (weekCount > 1 && card.weeks.isNotEmpty()) {
                val on = (0 until minOf(weekCount, card.weeks.length)).filter { card.weeks[it] == '1' }
                if (on.isEmpty()) {
                    unplaced += 1
                    continue
                }
                if (on.size < weekCount) {
                    val length = cycleLength
                    if (length == null) {
                        unsupportedWeeks += 1
                        continue
                    }
                    cycleWeeks = on.mapTo(HashSet()) { Math.floorMod(it - shift.toLong(), length) + 1 }
                }
            }
            val weeksKey = cycleWeeks?.sorted()?.joinToString(",") ?: "*"
            for (day in days) {
                result += SchoolLesson(
                    "$subject|${part.groupKey}|${day.rawValue}|${card.period}|$weeksKey", subject, day, cycleWeeks, card.period,
                    span(part.row.span, from = card.period), room = text(card.classroomIDs, classrooms), teacher = part.teacher, groups = part.groupKey,
                )
            }
        }
        // Identical keys (two lessons of one subject and group in one period) get a counter, in a stable order.
        val order = Comparator<SchoolLesson> { a, b -> compareCanonical(a.externalID, b.externalID) }
            .thenByCanonical { it.room.orEmpty() }.thenByCanonical { it.teacher.orEmpty() }.thenBy { it.span }
        val counts = HashMap<String, Int>()
        val lessons = result.sortedWith(order).map { lesson ->
            val count = counts.merge(lesson.externalID, 1, Int::plus)!! - 1
            if (count > 0) lesson.copy(externalID = "${lesson.externalID}|$count") else lesson
        }
        return Placements(lessons, LeftOut(unplaced, unsupportedWeeks))
    }

    /** [span] cut to the periods left from [from] on. */
    internal fun span(span: Int, from: String): Int {
        val index = periods.indexOfFirst { it.key == from }
        return if (index < 0) 1 else minOf(maxOf(span, 1), periods.size - index)
    }

    companion object {
        internal val mondays = RotationResolver(RotationScheme.None, Weekday.monday)

        /** Name order with numbers compared as numbers ("2.A" before "10.A"), the same on every device; ties by ID. */
        private val byName = Comparator<Named> { a, b -> compareNumeric(a.name, b.name) }.thenByCanonical { it.id }

        /** The scope of a class connection: school and class name (part of every ID; class numbers change between versions). */
        fun scope(school: EduPageSchool, className: String): String = "${school.subdomain}|class:$className"

        /** Throws [EduPageError]. */
        fun read(answer: ByteArray): EduPageBase {
            val tables = EduPageJSON.obj(EduPageJSON.obj(EduPageJSON.parse(answer)["r"])?.get("dbiAccessorRes"))?.get("tables") as? JSONValue.Array
                ?: throw EduPageError.Unreadable
            val rows = HashMap<String, List<JSONValue.Object>>()
            for (table in EduPageJSON.objects(tables)) EduPageJSON.string(table["id"])?.let { rows[it] = EduPageJSON.objects(table["data_rows"]) }
            fun rows(table: String) = rows[table].orEmpty()
            fun named(table: String, name: String = "name"): List<Named> = rows(table).mapNotNull { row ->
                val id = EduPageJSON.text(row["id"]) ?: return@mapNotNull null
                val short = EduPageJSON.name(row["short"])
                Named(id, EduPageJSON.name(row[name]) ?: short ?: return@mapNotNull null, short)
            }
            fun <T> byID(items: List<Named>, value: (Named) -> T): Map<String, T> {
                val result = HashMap<String, T>()
                for (item in items) if (item.id !in result) result[item.id] = value(item)
                return result
            }

            val periods = ArrayList<Period>()
            val keys = HashSet<String>()
            val allPeriods = rows("periods").mapNotNull { row ->
                val key = EduPageJSON.text(row["period"]) ?: EduPageJSON.text(row["id"])
                val start = EduPageJSON.time(row["starttime"])
                val end = EduPageJSON.time(row["endtime"])
                if (key == null || start == null || end == null || start >= end) null
                else Period(key, EduPageJSON.name(row["name"]) ?: EduPageJSON.name(row["short"]), start, end)
            }
            for (period in allPeriods.sortedWith(compareBy({ it.start }, { it.end }))) {
                if ((periods.isEmpty() || periods.last().end <= period.start) && keys.add(period.key)) periods += period
            }
            val groups = HashMap<String, Group>()
            for (row in rows("groups")) {
                val id = EduPageJSON.text(row["id"]) ?: continue
                val classID = EduPageJSON.text(row["classid"]) ?: continue
                groups[id] = Group(id, EduPageJSON.name(row["name"]) ?: id, classID, EduPageJSON.bool(row["entireclass"]))
            }
            val divisions = rows("divisions").mapNotNull { row ->
                val id = EduPageJSON.text(row["id"])
                val classID = EduPageJSON.text(row["classid"])
                if (id == null || classID == null) null else Division(id, classID, EduPageJSON.strings(row["groupids"]).mapNotNull { groups[it] })
            }
            val lessons = HashMap<String, LessonRow>()
            for (row in rows("lessons")) {
                val id = EduPageJSON.text(row["id"]) ?: continue
                lessons[id] = LessonRow(
                    EduPageJSON.text(row["subjectid"]) ?: continue, EduPageJSON.strings(row["teacherids"]), EduPageJSON.strings(row["groupids"]),
                    EduPageJSON.strings(row["classids"]).toSet(), EduPageJSON.span(row["durationperiods"]), EduPageJSON.string(row["terms"]).orEmpty(),
                )
            }
            val cards = rows("cards").mapNotNull { row ->
                val id = EduPageJSON.text(row["id"])
                val lesson = EduPageJSON.text(row["lessonid"])
                if (id == null || lesson == null) null else Card(
                    id, lesson, EduPageJSON.text(row["period"]).orEmpty(), EduPageJSON.string(row["days"]).orEmpty(),
                    EduPageJSON.string(row["weeks"]).orEmpty(), EduPageJSON.strings(row["classroomids"]),
                )
            }
            val classes = named("classes").sortedWith(byName)
            if (periods.isEmpty() && classes.isEmpty()) throw EduPageError.Unreadable
            return EduPageBase(
                periods.take(ShareLimits.maxPeriodsPerSchedule), named("weeks"), named("terms"), named("days"), classes, byID(named("subjects")) { it },
                groups, divisions, byID(named("teachers", name = "short")) { it.name }, byID(named("classrooms")) { it.name }, lessons,
                cards.sortedWith { a, b -> compareCanonical(a.id, b.id) },
            )
        }
    }
}

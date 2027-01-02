package sk.simondev.tabula.core.optivum

import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.imports.ICSExpansion
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.share.ShareLimits
import sk.simondev.tabula.core.support.*

/**
 * The weekly plan of one class, the group choices it offers and the snapshot (docs/specs/SCHOOL_SYNC_OPTIVUM.md §3). Optivum publishes one
 * plan without dates of change: every lesson is weekly. The class is known by its name; its page number is looked up in the list on every
 * refresh (`OptivumClassList.entry(named)`), because numbers move between plan versions. Names keep the page's form of an accent and are
 * compared in NFC, as Swift compares them.
 *
 * A [page] without any lesson is `Empty` (a plan between versions): try later, never delete. Throws [OptivumError].
 */
class OptivumTimetable(val page: OptivumClassPage) {
    /**
     * The groups of one subject ("j.niemiecki": "1/2", "2/2"). A page writes marks per lesson, not which split they belong to, and "1/2" of one
     * subject need not be the same pupils as "1/2" of another: the pupil chooses per subject.
     */
    data class Division(
        /** The subject: the key of the choice in a selection. */
        val key: String,
        /** Marks as written ("1/2", "r", "#w07"), in order. */
        val groups: List<String>,
    )

    /**
     * What the user chose: the class by name (the connection's scope), and per subject (`Division.key`) the group the pupil is in, a `#` code
     * included; "" = none of its marked lessons (unmarked lessons are always in). Every divided subject has an answer: one the user was never
     * asked about is a question (`GroupsChanged`), never silently fewer lessons.
     */
    data class Selection(val className: String, val groups: Map<String, String> = emptyMap()) : JSONEncodable {
        override fun toJSON() = jsonObject("className" to className, "groups" to groups)

        companion object : JSONDecodable<Selection> {
            /** A stored selection is range-checked (the connection file is outside the core's control). */
            override fun fromJSON(json: JSONValue): Selection {
                val selection = Selection(json.need("className", Decode.string), json.opt("groups", Decode.map(Decode.string)).orEmpty())
                fun isLong(text: String) = text.toByteArray().size > 400
                if (selection.className.isEmpty() || isLong(selection.className) || selection.groups.size > ShareLimits.maxSubjects ||
                    selection.groups.any { isLong(it.key) || isLong(it.value) }
                ) throw DecodingError("not a class selection")
                return selection
            }
        }
    }

    /** What was left out or needs a look, counted for the preview. */
    data class LeftOut(
        /** Parts of cells without a subject, lessons in rows without times, and lessons over the cap. */
        val unplaced: Int = 0,
        /**
         * The user's lessons that share a period with another of the user's lessons. Kept: they may be a school's alternating weeks, which
         * Optivum pages do not mark in a way seen so far (OPT-1).
         */
        val sharedPeriod: Int = 0,
    ) {
        val total: Int get() = unplaced + sharedPeriod
    }

    val divisions: List<Division>

    init {
        val lessons = page.cells.flatMap { it.lessons }
        if (lessons.isEmpty()) throw OptivumError.Empty
        divisions = lessons.filter { it.group != null }.groupBy { nfc(it.subject) }.values
            .map { marked -> Division(marked[0].subject, marked.map { it.group!! }.distinctBy(::nfc).sortedWith(byName)) }
            .sortedWith(compareBy(byName) { it.key })
    }

    /** Without the names on the page. */
    override fun toString(): String = "OptivumTimetable($page)"

    /**
     * Throws `GroupsChanged` when a chosen group (or `#` code) is gone, or a subject is divided that the user has no answer for (a subject
     * split in a new plan version): ask again, never silently fewer lessons.
     */
    fun check(selection: Selection) { answers(selection) }

    /** The chosen mark per subject, both in NFC. */
    private fun answers(selection: Selection): Map<String, String> {
        val answers = selection.groups.entries.associate { nfc(it.key) to nfc(it.value) }
        val offered = divisions.associate { division -> nfc(division.key) to division.groups.map(::nfc) }
        if (answers.any { (subject, group) -> group.isNotEmpty() && group !in offered[subject].orEmpty() } || !answers.keys.containsAll(offered.keys)) {
            throw OptivumError.GroupsChanged
        }
        return answers
    }

    data class SnapshotResult(val snapshot: SchoolSnapshot, val leftOut: LeftOut)

    private class Slot(val period: String?, val span: Int, val start: LocalTime?, val end: LocalTime?, val key: String)

    /**
     * The weekly lessons of the class for the user's groups. Every external ID comes from content (subject, mark, day, period), never from the
     * page's numbers or a `#` code (both change between plan versions), so the student's notes stay. A page of another class than the
     * selection is `ClassNotFound` (look it up by name again). Throws [OptivumError].
     */
    fun snapshot(school: OptivumSchool, selection: Selection): SnapshotResult {
        if (nfc(page.className) != nfc(ICSExpansion.cleanAsWritten(selection.className))) throw OptivumError.ClassNotFound
        val answers = answers(selection)
        var unplaced = page.unreadable
        // Bell periods: rows with a label and valid times, in order, not overlapping; a row that is not one keeps its own times.
        val periods = ArrayList<SchoolPeriod>()
        val periodOfRow = HashMap<Int, Int>()
        for ((index, row) in page.rows.withIndex()) {
            if (row.start == null || row.end == null || row.start >= row.end || row.label.isEmpty() || periods.size >= ShareLimits.maxPeriodsPerSchedule ||
                periods.any { nfc(it.externalID) == nfc(row.label) } || periods.isNotEmpty() && periods.last().end > row.start
            ) continue
            periodOfRow[index] = periods.size
            periods += SchoolPeriod(row.label, row.label, row.start, row.end)
        }
        val rowsOf = ArrayList<List<Pair<Int, Int>>>()
        val taken = HashMap<Pair<Int, Int>, Int>()
        // Identical keys (one subject and group twice at one time) get a counter in page order, so a new room or teacher keeps the IDs (rows
        // the school reorders can still swap them: RISKS 184).
        val counts = HashMap<String, Int>()
        val placed = ArrayList<SchoolLesson>()
        for (cell in page.cells) {
            val last = minOf(cell.row + cell.span, page.rows.size) - 1
            val first = periodOfRow[cell.row]
            val end = periodOfRow[last]
            val from = page.rows[cell.row].start
            val until = page.rows[last].end
            val slot = if (first != null && end != null && end - first == last - cell.row) {
                Slot(periods[first].externalID, last - cell.row + 1, null, null, periods[first].externalID)
            } else if (from != null && until != null && from < until) {
                Slot(null, 1, from, until, "t${from.minuteOfDay}-${until.minuteOfDay}")
            } else null
            for (lesson in cell.lessons) {
                if (lesson.group != null && answers[nfc(lesson.subject)] != nfc(lesson.group)) continue
                if (slot == null) {
                    unplaced += 1
                    continue
                }
                val rows = (cell.row..last).map { cell.weekday.rawValue to it }
                rows.forEach { taken.merge(it, 1, Int::plus) }
                rowsOf += rows
                val mark = lesson.group?.let { if (OptivumClassPage.begins(it, '#')) "#" else it }.orEmpty()
                val id = "${lesson.subject}|$mark|${cell.weekday.rawValue}|${slot.key}"
                val count = counts.merge(nfc(id), 1, Int::plus)!! - 1
                placed += SchoolLesson(
                    if (count > 0) "$id|$count" else id, lesson.subject, cell.weekday, periodID = slot.period, span = slot.span, start = slot.start,
                    end = slot.end, room = lesson.room, teacher = lesson.teacher, groups = lesson.group,
                )
            }
        }
        // Every row a lesson covers counts, so a two-period lesson meeting another in its second period is shared too.
        val sharedPeriod = rowsOf.count { rows -> rows.any { taken.getValue(it) > 1 } }
        unplaced += maxOf(placed.size - ShareLimits.maxLessons, 0)
        val lessons = placed.take(ShareLimits.maxLessons)
        val subjects = lessons.map { it.subjectID }.distinctBy(::nfc).sortedWith(byName).map { SchoolSubject(it, it) }
        val snapshot = SchoolSnapshot(
            "optivum", scope(school, page.className), page.className, subjects, SchoolTimetable(periods, page.days.toSet(), lessons = lessons),
        )
        return SnapshotResult(snapshot, LeftOut(unplaced, sharedPeriod))
    }

    companion object {
        /** Numbers as numbers; names equal in that ("1", "01") by their characters, so the order never changes (Swift leaves it open). */
        private val byName = Comparator<String> { a, b -> compareNumeric(a, b) }.thenByCanonical { it }

        /** The scope of a class connection: the plan's folder and the class name (part of every ID; page numbers move). */
        fun scope(school: OptivumSchool, className: String): String = "${school.key}|class:$className"
    }
}

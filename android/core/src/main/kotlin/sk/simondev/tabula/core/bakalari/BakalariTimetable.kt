package sk.simondev.tabula.core.bakalari

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.RotationScheme
import sk.simondev.tabula.core.model.WeekCycle
import sk.simondev.tabula.core.schedule.RotationResolver
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.share.ShareLimits
import sk.simondev.tabula.core.support.*

/**
 * The permanent timetable of one class, the choices it offers (groups, week cycle) and the snapshot: weekly lessons from the permanent
 * week, one-day changes from this week and next week (docs/specs/SCHOOL_SYNC_BAKALARI.md §3). Names keep the page's form of an accent and
 * are compared in NFC, as Swift compares them.
 *
 * A [permanent] page with no lesson at all is `Empty` (a school may show an empty week in the holidays): try later, never delete. Throws
 * [BakalariError].
 */
class BakalariTimetable(permanent: BakalariPage) {
    /**
     * Groups of the class that are taught at the same time in some lesson (the public page names groups, not splits), so a pupil is in one
     * of them at most. Only splits of more than one group are offered.
     */
    data class Division(
        /** The sorted group names joined by "|": the key of the choice in a selection. */
        val key: String,
        val groups: List<String>,
        /** Subjects taught to these groups, by name: tells the pupil what the choice is about. */
        val subjects: List<String>,
    )

    /**
     * What the user chose. The class by name (the connection's scope) and by Bakaláři's ID (for the address; refresh the ID with
     * `BakalariPage.classID(named)` when a page shows another class); per division (`Division.key`) the chosen group's name, a division not
     * named = none of its groups; which week of the cycle the week containing `weekAnchor.date` is, and [weekShift], a correction found
     * later (it moves the lessons from today on, never the cycle, so past weeks stay). [scopeName]: the class name the connection was made
     * with, when the class later got another name and the user confirmed that it is the same one (same ID): the scope, the timetable and every
     * derived ID stay; null = [className].
     */
    data class Selection(
        val classID: String, val className: String, val groups: Map<String, String> = emptyMap(), val weekAnchor: WeekAnchor? = null, val weekShift: Int? = null,
        val scopeName: String? = null,
    ) : JSONEncodable {
        /** The name in the connection's scope. */
        val scopeClass: String get() = scopeName ?: className

        override fun toJSON() = jsonObject(
            "classID" to classID, "className" to className, "groups" to groups, "weekAnchor" to weekAnchor, "weekShift" to weekShift, "scopeName" to scopeName,
        )

        companion object : JSONDecodable<Selection> {
            /** A stored selection is range-checked like the address: a shift outside −6…6 is dropped (it is found again). */
            override fun fromJSON(json: JSONValue) = Selection(
                json.need("classID", Decode.string), json.need("className", Decode.string), json.opt("groups", Decode.map(Decode.string)).orEmpty(),
                json.opt("weekAnchor", WeekAnchor), json.opt("weekShift", Decode.long)?.takeIf { it in -6..6 }?.toInt(), json.opt("scopeName", Decode.string),
            )
        }
    }

    /**
     * The week containing [date] is cycle week [week] (the [week]-th of [cycleLabels]); with [isoWeekParityOffset] the cycle follows the
     * printed ISO week number (`SchoolWeekCycle.isoWeekParityOffset`). `Long`, because any stored number must stay readable, as on iOS.
     */
    data class WeekAnchor(val date: LocalDate, val week: Long, val isoWeekParityOffset: Long? = null) : JSONEncodable {
        override fun toJSON() = jsonObject("date" to date, "week" to week, "isoWeekParityOffset" to isoWeekParityOffset)

        companion object : JSONDecodable<WeekAnchor> {
            override fun fromJSON(json: JSONValue) =
                WeekAnchor(json.need("date", LocalDate), json.need("week", Decode.long), json.opt("isoWeekParityOffset", Decode.long))
        }
    }

    sealed interface WeekDetection {
        /** The user's lessons are the same every week. */
        data object NotNeeded : WeekDetection
        data class Found(val anchor: WeekAnchor) : WeekDetection
        /** This week and next week do not say it clearly: ask the user, as the photo import does. */
        data object Unclear : WeekDetection
    }

    /** What was left out, counted for the preview. */
    data class LeftOut(
        /** Lessons without a subject or valid times. */
        val unplaced: Int = 0,
        /**
         * Lessons in only some weeks of a cycle Tabula cannot hold (one cycle seen, or more than six): this week and next week still show them,
         * as changes.
         */
        val unsupportedWeeks: Int = 0,
        /** Lessons of this or next week without a subject, valid times or a known type. */
        val unreadableChanges: Int = 0,
    ) {
        val total: Int get() = unplaced + unsupportedWeeks + unreadableChanges
    }

    /** The class the page showed; null when the page marked none. */
    val className: String? = permanent.selectedClassName
    val week: BakalariWeek
    val divisions: List<Division>
    /** Week cycles the class's lessons name ("L", "S"), in name order: the n-th is cycle week n. */
    val cycleLabels: List<String>
    /** In NFC. */
    private val groups: Set<String>

    init {
        week = permanent.week?.takeIf { it.kind == BakalariWeekKind.permanent } ?: throw BakalariError.Unreadable
        val atoms = week.days.flatMap { it.atoms }
        if (atoms.isEmpty()) throw BakalariError.Empty
        cycleLabels = atoms.flatMap { it.cycles }.distinctBy(::nfc).sortedWith(byName)
        val names = LinkedHashMap<String, String>()
        for (atom in atoms) for (group in atom.groups) names.putIfAbsent(nfc(group), group)
        groups = names.keys
        // Groups of single-group lessons at the same time of a day are one split.
        val parent = names.keys.associateWithTo(HashMap()) { it }
        fun root(of: String): String {
            var group = of
            while (true) group = parent.getValue(group).takeIf { it != group } ?: return group
        }
        for (day in week.days) {
            for (slot in day.atoms.filter { it.groups.size == 1 }.groupBy { it.start }.values) {
                val first = root(nfc(slot[0].groups[0]))
                for (atom in slot.drop(1)) root(nfc(atom.groups[0])).let { if (it != first) parent[it] = first }
            }
        }
        divisions = names.keys.groupBy(::root).values.filter { it.size > 1 }.map { members ->
            val sorted = members.map(names::getValue).sortedWith(byName)
            val own = members.toSet()
            val subjects = atoms.filter { atom -> atom.groups.any { nfc(it) in own } }.mapNotNull { it.subject }.distinctBy(::nfc).sortedCanonically()
            Division(sorted.joinToString("|"), sorted, subjects)
        }.sortedWith { a, b -> byName.compare(a.key, b.key) }
    }

    /** Without the names on the page. */
    override fun toString(): String = "BakalariTimetable(${week.days.sumOf { it.atoms.size }} lessons)"

    // Choices

    /** Throws `GroupsChanged` when a chosen group or its split is gone (ask again: never silently fewer lessons). */
    fun check(selection: Selection) { included(selection) }

    /** True when the user's lessons differ between weeks of the cycle, so which week is which must be known. */
    fun needsWeekCycle(selection: Selection): Boolean =
        includedOrNull(selection)?.let { included -> placements(included, shift = 0).lessons.any { it.cycleWeeks != null } } ?: false

    /** The groups whose lessons the user has (in NFC): chosen ones, and every group nobody chooses. */
    private fun included(selection: Selection): Set<String> {
        val chosen = selection.groups.map { (key, name) ->
            val offered = divisions.firstOrNull { nfc(it.key) == nfc(key) }?.groups.orEmpty()
            nfc(name).takeIf { wanted -> offered.any { nfc(it) == wanted } } ?: throw BakalariError.GroupsChanged
        }
        return groups - divisions.flatMapTo(HashSet()) { it.groups.map(::nfc) } + chosen
    }

    private fun includedOrNull(selection: Selection): Set<String>? = try { included(selection) } catch (_: BakalariError) { null }

    /** Whole-class lessons and those of an included group. Groups the permanent week does not know are never the user's. */
    private fun isUsers(atom: BakalariWeek.Atom, included: Set<String>): Boolean = atom.groups.isEmpty() || atom.groups.any { nfc(it) in included }

    // Snapshot

    data class SnapshotResult(val snapshot: SchoolSnapshot, val leftOut: LeftOut)

    /**
     * The weekly lessons of the class and the user's groups, plus the changes of this and next week ([dated]: the Actual and Next pages;
     * days before [today] are not read). Every external ID comes from content (subject, groups, day, period or times, cycle weeks), never
     * from Bakaláři's numbers. A cycle without `selection.weekAnchor` takes the week of [today] as week 1: ask first ([needsWeekCycle],
     * [detectWeek]). A page of another class is `ClassNotFound`. Throws [BakalariError].
     */
    fun snapshot(school: BakalariSchool, selection: Selection, dated: List<BakalariPage> = emptyList(), today: LocalDate): SnapshotResult {
        fun isOther(name: String?) = name != null && nfc(name) != nfc(selection.className)
        if (isOther(className)) throw BakalariError.ClassNotFound
        val weeks = dated.map { page ->
            val week = page.week?.takeIf { it.kind != BakalariWeekKind.permanent } ?: throw BakalariError.Unreadable
            if (isOther(page.selectedClassName)) throw BakalariError.ClassNotFound
            week
        }
        val included = included(selection)
        val length = cycleLabels.size
        // Any stored number is safe: the shift and the offset are taken modulo the cycle (no overflow).
        val shift = Math.floorMod(selection.weekShift ?: 0, maxOf(length, 1))
        val placed = placements(included, shift)
        var lessons = placed.lessons
        var leftOut = placed.leftOut
        var cycle: SchoolWeekCycle? = null
        if (lessons.any { it.cycleWeeks != null }) {
            // The labels follow the shift, so "L" stays the school's L.
            cycle = weekCycle(selection.weekAnchor ?: WeekAnchor(today, 1), cycleLabels.indices.map { cycleLabels[(it + shift) % length] })
        }
        if (lessons.size > ShareLimits.maxLessons) {
            leftOut = leftOut.copy(unplaced = leftOut.unplaced + lessons.size - ShareLimits.maxLessons)
            lessons = lessons.take(ShareLimits.maxLessons)
        }
        val snapshot = SchoolSnapshot(
            "bakalari", scope(school, selection.scopeClass), selection.className, subjects(lessons.map { it.subjectID }, weeks),
            SchoolTimetable(week.periods.map { SchoolPeriod(it.caption, it.caption, it.start, it.end) }, week.days.mapTo(HashSet()) { it.weekday }, cycle, lessons),
        )
        if (weeks.isEmpty()) return SnapshotResult(snapshot, leftOut)
        val (changed, unreadable) = addingChanges(weeks, snapshot, included, today)
        return SnapshotResult(changed, leftOut.copy(unreadableChanges = unreadable + weeks.sumOf { it.unreadable }))
    }

    private fun weekCycle(anchor: WeekAnchor, labels: List<String>?): SchoolWeekCycle {
        val length = cycleLabels.size
        return anchor.isoWeekParityOffset?.let { SchoolWeekCycle(length, labels, isoWeekParityOffset = it.mod(length)) }
            ?: SchoolWeekCycle(length, labels, mondays.startOfWeek(containing = anchor.date), anchor.week.coerceIn(1, length.toLong()).toInt())
    }

    /** The subjects with these names (a subject's external ID is its name), by name, with the abbreviation the pages give. */
    private fun subjects(names: Collection<String>, weeks: List<BakalariWeek>): List<SchoolSubject> {
        val short = HashMap<String, String>()
        for (atom in (listOf(week) + weeks).flatMap { it.days }.flatMap { it.atoms }) {
            val name = nfc(atom.subject ?: continue)
            val abbrev = atom.subjectShort ?: continue
            if (nfc(abbrev) != name) short.putIfAbsent(name, abbrev)
        }
        return names.distinctBy(::nfc).sortedWith(byName).map { SchoolSubject(it, it, short[nfc(it)]) }
    }

    private class Slot(val period: String?, val span: Int, val start: LocalTime?, val end: LocalTime?, val key: String)

    /**
     * A bell period when the times start one period and end one (span = the periods covered), else the lesson's own times (a period that
     * overlaps an earlier one is not a bell period).
     */
    private fun slot(atom: BakalariWeek.Atom): Slot {
        val periods = week.periods
        val first = periods.indexOfFirst { it.start == atom.start }
        val last = periods.indexOfFirst { it.end == atom.end }
        if (first >= 0 && last >= first) return Slot(periods[first].caption, last - first + 1, null, null, periods[first].caption)
        return Slot(null, 1, atom.start, atom.end, timeKey(atom.start, atom.end))
    }

    private fun timeKey(start: LocalTime, end: LocalTime) = "t${start.minuteOfDay}-${end.minuteOfDay}"

    private fun key(lesson: SchoolLesson): String =
        lesson.periodID ?: if (lesson.start != null && lesson.end != null) timeKey(lesson.start, lesson.end) else ""

    private class Placements(val lessons: List<SchoolLesson>, val leftOut: LeftOut)

    /**
     * The weekly lessons of the user: one per atom of the permanent week. A lesson naming every cycle, or none, is every week. [shift]: the
     * school's week w is cycle week w − shift (a correction found after connecting).
     */
    private fun placements(included: Set<String>, shift: Int): Placements {
        val result = ArrayList<SchoolLesson>()
        var unplaced = week.unreadable
        var unsupportedWeeks = 0
        val length = cycleLabels.size
        val index = cycleLabels.withIndex().associate { nfc(it.value) to it.index }
        for (day in week.days) {
            for (atom in day.atoms) {
                if (atom.cancelled || !isUsers(atom, included)) continue
                val subject = atom.subject
                if (subject == null) {
                    unplaced += 1
                    continue
                }
                var cycleWeeks: Set<Int>? = null
                // Every cycle named = every week, but only when at least two are known (one seen says nothing about the length).
                if (atom.cycles.isNotEmpty() && (atom.cycles.size < length || length < 2)) {
                    if (length !in WeekCycle.validLengths) {
                        unsupportedWeeks += 1
                        continue
                    }
                    cycleWeeks = atom.cycles.mapTo(HashSet()) { Math.floorMod(index.getValue(nfc(it)) - shift, length) + 1 }
                }
                val slot = slot(atom)
                val groupKey = atom.groups.joinToString(",")
                val weeksKey = cycleWeeks?.sorted()?.joinToString(",") ?: "*"
                result += SchoolLesson(
                    "$subject|$groupKey|${day.weekday.rawValue}|${slot.key}|$weeksKey", subject, day.weekday, cycleWeeks, slot.period, slot.span, slot.start, slot.end,
                    room = atom.room, teacher = atom.teacher, groups = groupKey,
                )
            }
        }
        // Identical keys (two lessons of one subject and group at one time) get a counter, in a stable order.
        val order = Comparator<SchoolLesson> { a, b -> compareCanonical(a.externalID, b.externalID) }
            .thenByCanonical { it.room.orEmpty() }.thenByCanonical { it.teacher.orEmpty() }.thenBy { it.span }
        val counts = HashMap<String, Int>()
        val lessons = result.sortedWith(order).map { lesson ->
            val count = counts.merge(nfc(lesson.externalID), 1, Int::plus)!! - 1
            if (count > 0) lesson.copy(externalID = "${lesson.externalID}|$count") else lesson
        }
        return Placements(lessons, LeftOut(unplaced, unsupportedWeeks))
    }

    // Changes

    private data class AddedChanges(val snapshot: SchoolSnapshot, val unreadable: Int)

    /**
     * [to] with the one-day changes of the dated [weeks] from [today] on, against the weekly lessons: the same time with another subject,
     * teacher, room or length is `modify`, a missing (or cancelled) lesson `cancel`, an extra one `add`; a moved lesson is a `cancel` and an
     * `add`. A day without any lesson is read only when the school names it off (then `cancelDay` with its name); otherwise it is left alone.
     * `dates` = the days really read. Also returns the number of lessons without a subject.
     */
    private fun addingChanges(weeks: List<BakalariWeek>, to: SchoolSnapshot, included: Set<String>, today: LocalDate): AddedChanges {
        val timetable = to.timetable ?: return AddedChanges(to, 0)
        val days = weeks.flatMap { it.days }.filter { it.date != null && it.date >= today }.sortedBy { it.date }
        val last = days.lastOrNull()?.date ?: return AddedChanges(to, 0)
        val scheme = timetable.weekCycle?.let { RotationScheme.WeekCycle(WeekCycle(it.length, it.anchor)) } ?: RotationScheme.None
        val resolver = RotationResolver(scheme, Weekday.monday)
        val changes = ArrayList<SchoolChange>()
        var unreadable = 0
        val extra = ArrayList<String>()
        val read = HashSet<LocalDate>()
        val known = to.subjects.mapTo(HashSet()) { nfc(it.externalID) }
        fun isSame(a: String?, b: String?) = nfc(a.orEmpty()) == nfc(b.orEmpty())
        val order = Comparator<SchoolLesson> { a, b -> compareCanonical(key(a), key(b)) }.thenByCanonical { it.externalID }
        for (day in days) {
            val date = day.date!!
            if (date in read) continue
            val cycleWeek = resolver.cycleWeek(on = date)
            val base = timetable.lessons.filter { it.weekday == day.weekday && (it.cycleWeeks == null || cycleWeek in it.cycleWeeks) }.sortedWith(order)
            if (day.atoms.isEmpty()) {
                val off = day.offName ?: continue
                read += date
                if (base.isNotEmpty()) changes += SchoolChange("$date|day", date, SchoolChange.Kind.cancelDay, note = off.ifEmpty { null })
                continue
            }
            read += date
            var held = ArrayList<Pair<Slot, BakalariWeek.Atom>>()
            for (atom in day.atoms) {
                if (atom.cancelled || !isUsers(atom, included)) continue
                if (atom.subject == null) unreadable += 1 else held += slot(atom) to atom
            }
            val open = base.toMutableList()
            val pairs = ArrayList<Triple<SchoolLesson, Slot, BakalariWeek.Atom>>()
            // Exact, then same subject, then anything at the same time.
            for (pass in 0 until 3) {
                val rest = ArrayList<Pair<Slot, BakalariWeek.Atom>>()
                for ((slot, atom) in held) {
                    val found = open.indexOfFirst { lesson ->
                        isSame(key(lesson), slot.key) && when (pass) {
                            0 -> isSame(lesson.subjectID, atom.subject) && isSame(atom.teacher ?: lesson.teacher, lesson.teacher) &&
                                isSame(atom.room ?: lesson.room, lesson.room) && slot.span == lesson.span
                            1 -> isSame(lesson.subjectID, atom.subject)
                            else -> true
                        }
                    }
                    if (found >= 0) pairs += Triple(open.removeAt(found), slot, atom) else rest += slot to atom
                }
                held = rest
            }
            for ((lesson, slot, atom) in pairs) {
                val subject = atom.subject.takeIf { !isSame(it, lesson.subjectID) }
                val teacher = atom.teacher?.takeIf { !isSame(it, lesson.teacher) }
                val room = atom.room?.takeIf { !isSame(it, lesson.room) }
                val period = slot.period?.takeIf { slot.span != lesson.span }
                if (subject == null && teacher == null && room == null && period == null) continue
                changes += SchoolChange(
                    "$date|${lesson.externalID}", date, SchoolChange.Kind.modify, lesson.externalID, subject, period, slot.span.takeIf { period != null },
                    room = room, teacher = teacher,
                )
                if (subject != null && nfc(subject) !in known) extra += subject
            }
            open.mapTo(changes) { SchoolChange("$date|${it.externalID}", date, SchoolChange.Kind.cancel, lessonID = it.externalID) }
            val added = HashMap<String, Int>()
            for ((slot, atom) in held) {
                val subject = atom.subject!!
                val id = "$date|add|${slot.key}|$subject"
                val count = added.merge(nfc(id), 1, Int::plus)!! - 1
                changes += SchoolChange(
                    if (count == 0) id else "$id|$count", date, SchoolChange.Kind.add, subjectID = subject, periodID = slot.period,
                    span = slot.span.takeIf { slot.period != null }, start = slot.start, end = slot.end, room = atom.room, teacher = atom.teacher,
                )
                if (nfc(subject) !in known) extra += subject
            }
        }
        return AddedChanges(to.addingSubjects(subjects(extra, weeks)).copy(changes = SchoolPart(changes, LocalDateRange(today, last), read)), unreadable)
    }

    // Week cycle

    /** Which week of the cycle this and next week are, from the user's lessons that differ between weeks. */
    fun detectWeek(dated: List<BakalariPage>, selection: Selection): WeekDetection {
        val included = includedOrNull(selection) ?: return WeekDetection.Unclear
        val alternating = placements(included, shift = 0).lessons.filter { it.cycleWeeks != null }
        val length = cycleLabels.size
        if (length !in WeekCycle.validLengths || alternating.isEmpty()) return WeekDetection.NotNeeded
        fun at(weekday: Weekday, key: String, subject: String?) = Triple(weekday, nfc(key), nfc(subject.orEmpty()))
        val bySlot = alternating.groupBy { at(it.weekday, key(it), it.subjectID) }
        val votes = HashMap<LocalDate, Int>()
        val days = dated.mapNotNull { it.week }.filter { it.kind != BakalariWeekKind.permanent }.flatMap { it.days }.filter { it.date != null }
        for ((monday, group) in days.groupBy { mondays.startOfWeek(containing = it.date!!) }) {
            val score = IntArray(length + 1)
            for (day in group) for (atom in day.atoms) {
                if (atom.cancelled || !isUsers(atom, included)) continue
                for (lesson in bySlot[at(day.weekday, slot(atom).key, atom.subject)].orEmpty()) for (week in lesson.cycleWeeks!!) score[week] += 1
            }
            val best = score.max()
            if (best > 0 && score.count { it == best } == 1) votes[monday] = score.indexOf(best)
        }
        val first = votes.keys.minOrNull() ?: return WeekDetection.Unclear
        val implied = votes.map { (monday, week) -> Math.floorMod(week - 1 - first.days(to = monday) / 7, length) + 1 }.toSet()
        implied.singleOrNull()?.let { return WeekDetection.Found(WeekAnchor(first, it.toLong())) }
        // Counting on contradicts the weeks, the printed week number explains them (ISO week 53 in between): odd/even calendar weeks.
        val offsets = votes.map { (monday, week) -> Math.floorMod(week - 1 - (monday.isoWeek.week - 1), length) }.toSet()
        offsets.singleOrNull()?.let { return WeekDetection.Found(WeekAnchor(first, votes.getValue(first).toLong(), it.toLong())) }
        return WeekDetection.Unclear
    }

    /**
     * [selection] with the week of the cycle found again in this and next week (every refresh: a school may restart its count); unchanged
     * when they do not say. Without an anchor yet the found one is taken. With one, the cycle stays (past weeks never move) and `weekShift`
     * records how far the school's weeks are off from today on.
     */
    fun refreshed(selection: Selection, dated: List<BakalariPage>): Selection {
        val found = (detectWeek(dated, selection) as? WeekDetection.Found)?.anchor ?: return selection
        val anchor = selection.weekAnchor ?: return selection.copy(weekAnchor = found)
        val length = cycleLabels.size
        val cycle = RotationScheme.WeekCycle(WeekCycle(length, weekCycle(anchor, null).anchor))
        val rotationWeek = RotationResolver(cycle, Weekday.monday).cycleWeek(on = found.date) ?: return selection
        return selection.copy(weekShift = (found.week - rotationWeek).mod(length).takeIf { it != 0 })
    }

    companion object {
        private val mondays = RotationResolver(RotationScheme.None, Weekday.monday)

        private val byName = BakalariFinder.byName

        /** The scope of a class connection: school address and class name (part of every ID; class IDs may change). */
        fun scope(school: BakalariSchool, className: String): String = "${school.key}|class:$className"
    }
}

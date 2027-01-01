package sk.simondev.tabula.core.edupage

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.edupage.EduPageBase.Selection
import sk.simondev.tabula.core.edupage.EduPageBase.WeekAnchor
import sk.simondev.tabula.core.imports.ICSExpansion
import sk.simondev.tabula.core.model.RotationScheme
import sk.simondev.tabula.core.model.WeekCycle
import sk.simondev.tabula.core.schedule.RotationResolver
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.*

/** The dated lessons and events of one class for some days (`curentttGetData`; one call is one week). */
data class EduPageDated(val items: List<Item>) {
    enum class Kind { lesson, event, cancelled, other }

    data class Item(
        val kind: Kind, val date: LocalDate, val period: String?, val start: LocalTime?, val end: LocalTime?, val subjectID: String?,
        val classIDs: List<String>, val groupNames: List<String>, val teacherIDs: List<String>, val classroomIDs: List<String>, val span: Int,
        val name: String?, val allDay: Boolean,
    )

    companion object {
        /** Throws [EduPageError]. */
        fun read(answer: ByteArray): EduPageDated {
            val rows = EduPageJSON.obj(EduPageJSON.parse(answer)["r"])?.get("ttitems") as? JSONValue.Array ?: throw EduPageError.Unreadable
            return EduPageDated(EduPageJSON.objects(rows).mapNotNull { row ->
                val date = EduPageJSON.date(row["date"]) ?: return@mapNotNull null
                val type = EduPageJSON.string(row["type"]).orEmpty()
                val flags = EduPageJSON.obj(EduPageJSON.obj(row["flags"])?.get("dp0"))
                val isCancelled = EduPageJSON.bool(row["removed"]) || EduPageJSON.bool(flags?.get("cancelled")) || type == "absent"
                val kind = if (isCancelled) Kind.cancelled else when (type) {
                    "card", "lesson" -> Kind.lesson
                    "event" -> Kind.event
                    else -> Kind.other
                }
                val period = EduPageJSON.text(row["uniperiod"]) ?: EduPageJSON.text(row["period"])
                Item(
                    kind, date, period, EduPageJSON.time(row["starttime"]), EduPageJSON.time(row["endtime"]), EduPageJSON.text(row["subjectid"]),
                    EduPageJSON.strings(row["classids"]), EduPageJSON.strings(row["groupnames"]).map(ICSExpansion::cleanAsWritten),
                    EduPageJSON.strings(row["teacherids"]), EduPageJSON.strings(row["classroomids"]), EduPageJSON.span(row["durationperiods"]),
                    EduPageJSON.name(row["name"]) ?: EduPageJSON.name(EduPageJSON.obj(row["event"])?.get("name")),
                    EduPageJSON.bool(row["allday"]) || period == "ad",
                )
            })
        }
    }
}

sealed interface WeekDetection {
    /** The class has the same lessons every week. */
    data object NotNeeded : WeekDetection
    data class Found(val anchor: WeekAnchor) : WeekDetection
    /** The dated weeks do not say it clearly: ask the user, as the photo import does. */
    data object Unclear : WeekDetection
}

/**
 * The items of the class and the user's groups, with the subject named (`subjectID` = name, null when unknown). Items naming only
 * groups the class does not have are left out.
 */
internal fun EduPageBase.userItems(dated: List<EduPageDated>, selection: Selection): List<EduPageDated.Item> {
    val chosen = resolveOrNull(selection) ?: return emptyList()
    val names = groupNames(chosen)
    return dated.flatMap { it.items }.filter { item ->
        (item.classIDs.isEmpty() || chosen.classID in item.classIDs) && (item.groupNames.isEmpty() || item.groupNames.any { it in names })
    }.map { it.copy(subjectID = subjectName(it.subjectID)) }
}

/** The period key of an item: its own, else the period starting at its start time. */
internal fun EduPageBase.periodKey(item: EduPageDated.Item): String? =
    item.period?.takeIf { key -> periods.any { it.key == key } } ?: item.start?.let { start -> periods.firstOrNull { it.start == start }?.key }

/** Which week of the cycle the dated weeks are, from the lessons that differ between weeks. */
fun EduPageBase.detectWeek(dated: List<EduPageDated>, selection: Selection, today: LocalDate): WeekDetection {
    val chosen = resolveOrNull(selection) ?: return WeekDetection.Unclear
    val alternating = placements(chosen, term(selection, today)).lessons.filter { it.cycleWeeks != null }
    val length = cycleLength
    if (length == null || alternating.isEmpty()) return WeekDetection.NotNeeded
    fun slot(weekday: Weekday, period: String?, subject: String?) = Triple(weekday, period, subject)
    val bySlot = alternating.groupBy { slot(it.weekday, it.periodID, it.subjectID) }
    val votes = HashMap<LocalDate, Int>()
    val byWeek = userItems(dated, selection).filter { it.kind == EduPageDated.Kind.lesson }.groupBy { EduPageBase.mondays.startOfWeek(containing = it.date) }
    for ((monday, items) in byWeek) {
        val score = IntArray(length + 1)
        for (item in items) {
            val key = periodKey(item) ?: continue
            for (lesson in bySlot[slot(item.date.weekday, key, item.subjectID)].orEmpty()) for (week in lesson.cycleWeeks!!) score[week] += 1
        }
        val best = score.max()
        if (best > 0 && score.count { it == best } == 1) votes[monday] = score.indexOf(best)
    }
    val first = votes.keys.minOrNull() ?: return WeekDetection.Unclear
    val implied = votes.map { (monday, week) -> Math.floorMod(week - 1 - first.days(to = monday) / 7, length) + 1 }.toSet()
    implied.singleOrNull()?.let { return WeekDetection.Found(WeekAnchor(first, it)) }
    // Counting on contradicts the weeks, the printed week number explains all of them (a 53-week year in between): clear evidence that
    // the school goes by odd/even calendar weeks.
    val offsets = votes.map { (monday, week) -> Math.floorMod(week - 1 - (monday.isoWeek.week - 1), length) }.toSet()
    offsets.singleOrNull()?.let { return WeekDetection.Found(WeekAnchor(first, votes.getValue(first), it)) }
    return WeekDetection.Unclear
}

data class AddedChanges(val snapshot: SchoolSnapshot, val unreadable: Int)

/**
 * [to] (from `snapshot(school, selection, today)`) with the one-day changes of [range] found in [dated]: against the weekly lessons,
 * the same period with another subject, teacher, room or length is `modify`, a missing lesson `cancel`, an extra one `add`. A day without
 * any item is left alone (not published, or a holiday) unless an event covers it; a day with only events cancels the lessons they cover,
 * the whole day when they cover all of it. Subjects of added lessons join the snapshot; items that cannot be placed are counted. `dates`
 * of the result = the days really read, so a later answer without items for a day keeps that day's earlier changes.
 */
fun EduPageBase.addingChanges(dated: List<EduPageDated>, to: SchoolSnapshot, selection: Selection, range: LocalDateRange): AddedChanges {
    val timetable = to.timetable ?: return AddedChanges(to, 0)
    val scheme = timetable.weekCycle?.let { RotationScheme.WeekCycle(WeekCycle(it.length, it.anchor)) } ?: RotationScheme.None
    val resolver = RotationResolver(scheme, Weekday.monday)
    val items = userItems(dated, selection).filter { it.date in range }.groupBy { it.date }
    val changes = ArrayList<SchoolChange>()
    var unreadable = 0
    val extraSubjects = HashSet<String>()
    val read = HashSet<LocalDate>()
    val known = to.subjects.mapTo(HashSet()) { it.externalID }
    /** "" = the item names nobody, null = unknown names. */
    fun text(ids: List<String>, names: Map<String, String>): String? =
        if (ids.isEmpty()) "" else ids.mapNotNull { names[it] }.ifEmpty { null }?.let { ICSExpansion.cleanAsWritten(it.joinToString(", ")) }
    fun teacher(item: EduPageDated.Item) = text(item.teacherIDs, teachers)
    fun room(item: EduPageDated.Item) = text(item.classroomIDs, classrooms)
    val order = Comparator<SchoolLesson> { a, b -> compareCanonical(a.periodID.orEmpty(), b.periodID.orEmpty()) }.thenByCanonical { it.externalID }

    for (date in items.keys.sorted()) {
        val day = items.getValue(date)
        val week = resolver.cycleWeek(on = date)
        val base = timetable.lessons.filter { it.weekday == date.weekday && (it.cycleWeeks == null || week in it.cycleWeeks) }.sortedWith(order)
        fun cancel(lesson: SchoolLesson) = SchoolChange("$date|${lesson.externalID}", date, SchoolChange.Kind.cancel, lessonID = lesson.externalID)
        var lessons = ArrayList<Pair<String, EduPageDated.Item>>()
        for (item in day) {
            if (item.kind != EduPageDated.Kind.lesson) continue
            val key = periodKey(item)
            if (key == null || item.subjectID == null) unreadable += 1 else lessons += key to item
        }
        if (day.none { it.kind == EduPageDated.Kind.lesson || it.kind == EduPageDated.Kind.cancelled }) {
            val events = day.filter { it.kind == EduPageDated.Kind.event }
            if (events.isEmpty()) continue
            read += date
            val covered = base.filter { lesson ->
                val period = periods.firstOrNull { it.key == lesson.periodID }
                period != null && events.any { it.allDay || it.start != null && it.start < period.end && it.end != null && it.end > period.start }
            }
            if (base.isNotEmpty() && covered.size == base.size) {
                changes += SchoolChange("$date|day", date, SchoolChange.Kind.cancelDay, note = events.firstNotNullOfOrNull { it.name })
            } else {
                covered.mapTo(changes, ::cancel)
            }
            continue
        }
        read += date
        val open = base.toMutableList()
        val pairs = ArrayList<Triple<SchoolLesson, String, EduPageDated.Item>>()
        // Exact, then same subject, then anything in the same period.
        for (pass in 0 until 3) {
            val rest = ArrayList<Pair<String, EduPageDated.Item>>()
            for ((key, item) in lessons) {
                val index = open.indexOfFirst { lesson ->
                    lesson.periodID == key && when (pass) {
                        0 -> lesson.subjectID == item.subjectID && (teacher(item) ?: lesson.teacher.orEmpty()) == lesson.teacher.orEmpty() &&
                            (room(item) ?: lesson.room.orEmpty()) == lesson.room.orEmpty() && span(item.span, from = key) == lesson.span
                        1 -> lesson.subjectID == item.subjectID
                        else -> true
                    }
                }
                if (index >= 0) pairs += Triple(open.removeAt(index), key, item) else rest += key to item
            }
            lessons = rest
        }
        for ((lesson, key, item) in pairs) {
            val subject = item.subjectID.takeIf { it != lesson.subjectID }
            val teacher = teacher(item)?.takeIf { it != lesson.teacher.orEmpty() }
            val room = room(item)?.takeIf { it != lesson.room.orEmpty() }
            val length = span(item.span, from = key).takeIf { it != lesson.span }
            if (subject == null && teacher == null && room == null && length == null) continue
            changes += SchoolChange(
                "$date|${lesson.externalID}", date, SchoolChange.Kind.modify, lesson.externalID, subject, key.takeIf { length != null }, length,
                room = room, teacher = teacher,
            )
            if (subject != null && subject !in known) extraSubjects += subject
        }
        open.mapTo(changes, ::cancel)
        val added = HashMap<String, Int>()
        for ((key, item) in lessons) {
            val subject = item.subjectID!!
            val id = "$date|add|$key|$subject"
            val count = added.merge(id, 1, Int::plus)!! - 1
            changes += SchoolChange(
                if (count == 0) id else "$id|$count", date, SchoolChange.Kind.add, subjectID = subject, periodID = key, span = span(item.span, from = key),
                room = room(item)?.ifEmpty { null }, teacher = teacher(item)?.ifEmpty { null },
            )
            if (subject !in known) extraSubjects += subject
        }
    }
    return AddedChanges(to.copy(subjects = to.subjects + schoolSubjects(extraSubjects), changes = SchoolPart(changes, range, read)), unreadable)
}

package sk.simondev.tabula.core.schedule

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.LocalizedArgument
import sk.simondev.tabula.core.support.LocalizedText

/** Lessons of the regular timetable that overlap on [dayKey] (and in [cycleWeek]). */
data class TemplateConflict(val dayKey: DayKey, val cycleWeek: Int?, val lessonIDs: List<EntityID<Lesson>>) {
    val message: LocalizedText get() = LocalizedText(Conflict.Kind.overlap.l10nKey, listOf(LocalizedArgument.Integer(lessonIDs.size)))
}

object ConflictDetector {
    fun overlaps(entries: List<ResolvedLesson>, date: LocalDate): List<Conflict> =
        clusters(entries.filter { it.status != ResolvedLesson.Status.cancelled }.map { Item(it.id, it.startTime.minuteOfDay, it.endTime.minuteOfDay) })
            .map { Conflict.of(Conflict.Kind.overlap, date, it) }

    fun templateConflicts(resolver: ScheduleResolver): List<TemplateConflict> {
        val result = ArrayList<TemplateConflict>()
        val timetable = resolver.timetable
        val rotation = timetable.rotation
        val weeks: List<Int?> = if (rotation is RotationScheme.WeekCycle) (1..maxOf(1, rotation.cycle.length)).toList() else listOf(null)
        val defaultIndex = (timetable.timeStructure as? TimeStructure.BellSchedule)?.let { resolver.schedulesByID[it.defaultID] }
        for ((dayKey, lessons) in resolver.lessonsByDayKey.toSortedMap()) {
            val scheduleIndex = if (dayKey is DayKey.Weekday) {
                timetable.timeStructure.bellScheduleID(dayKey.weekday)?.let { resolver.schedulesByID[it] }
            } else {
                defaultIndex
            }
            val sources = listOfNotNull(defaultIndex, scheduleIndex)
            val placed = lessons.mapNotNull { lesson ->
                (SlotPlacement.place(lesson.slot, scheduleIndex, sources) as? Placement.Placed)?.let { lesson to it.slot }
            }
            for (week in weeks) {
                val running = placed.filter { resolver.occurs(it.first, week) }
                val groups = UnionFind(running.size)
                for (i in running.indices) for (j in i + 1 until running.size) {
                    val (lessonA, a) = running[i]
                    val (lessonB, b) = running[j]
                    if (a.startTime < b.endTime && b.startTime < a.endTime &&
                        validitiesMeet(lessonA.validity, lessonB.validity, resolver.termsByID)
                    ) groups.union(i, j)
                }
                for (members in groups.groups()) {
                    if (members.size > 1) result += TemplateConflict(dayKey, week, members.map { running[it].first.id }.sorted())
                }
            }
        }
        // Stable: groups of one day and week still need the order of their IDs.
        return result.sortedWith(compareBy(TemplateConflict::dayKey).thenBy { it.cycleWeek ?: 0 }.thenComparing { a, b -> lexicographic(a.lessonIDs, b.lessonIDs) })
    }

    internal fun validitiesMeet(lhs: LessonValidity, rhs: LessonValidity, terms: Map<EntityID<Term>, Term>): Boolean {
        fun ranges(validity: LessonValidity): List<LocalDateRange>? = when (validity) { // null = unbounded
            LessonValidity.Always -> null
            is LessonValidity.Unknown -> emptyList() // never shown
            is LessonValidity.Range -> listOf(validity.range).filter { !it.isEmpty }
            is LessonValidity.Terms -> validity.termIDs.mapNotNull { terms[it]?.range }.filter { !it.isEmpty }
        }
        val a = ranges(lhs)
        val b = ranges(rhs)
        return when {
            a == null && b == null -> true
            a == null || b == null -> (a ?: b)!!.isNotEmpty()
            else -> a.any { x -> b.any(x::overlaps) }
        }
    }

    internal class Item<ID : Comparable<ID>>(val id: ID, val start: Int, val end: Int)

    /** Groups of two or more items that overlap directly or through others; touching ends do not overlap. */
    internal fun <ID : Comparable<ID>> clusters(of: List<Item<ID>>): List<List<ID>> {
        val result = ArrayList<List<ID>>()
        var current = ArrayList<ID>()
        var currentEnd = Int.MIN_VALUE
        for (item in of.sortedWith(compareBy({ it.start }, { it.end }, { it.id }))) {
            if (current.isNotEmpty() && item.start < currentEnd) {
                current += item.id
                currentEnd = maxOf(currentEnd, item.end)
            } else {
                if (current.size > 1) result += current.sorted()
                current = arrayListOf(item.id)
                currentEnd = item.end
            }
        }
        if (current.size > 1) result += current.sorted()
        return result
    }
}

/** Swift `lexicographicallyPrecedes`, as a comparator. */
internal fun <T : Comparable<T>> lexicographic(a: List<T>, b: List<T>): Int {
    for (i in 0 until minOf(a.size, b.size)) a[i].compareTo(b[i]).let { if (it != 0) return it }
    return a.size - b.size
}

internal class UnionFind(count: Int) {
    private val parent = IntArray(count) { it }

    fun find(x: Int): Int {
        var root = x
        while (parent[root] != root) root = parent[root]
        var node = x
        while (parent[node] != root) node = parent[node].also { parent[node] = root }
        return root
    }

    fun union(a: Int, b: Int) {
        val ra = find(a)
        val rb = find(b)
        if (ra != rb) parent[maxOf(ra, rb)] = minOf(ra, rb)
    }

    /** Members ascending, groups by their first member. */
    fun groups(): List<List<Int>> = parent.indices.groupBy(::find).values.toList()
}

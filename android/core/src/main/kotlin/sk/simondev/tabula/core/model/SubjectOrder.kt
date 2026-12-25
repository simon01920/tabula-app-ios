package sk.simondev.tabula.core.model

import java.text.Collator
import java.util.Locale

/**
 * The canonical display order of subjects and the planning of order changes (DOMAIN_MODEL §3.3). A total order:
 * 1. `sortIndex` ascending; subjects without one come after every indexed subject;
 * 2. name, compared case-insensitively with the rules of the given locale;
 * 3. ID.
 *
 * Ties in step 1 are normal for data that was never reordered and after concurrent reorders on two devices. Everything is pure;
 * the caller applies the returned subjects through `MutationStamper`. Only subjects whose index changes are returned.
 */
object SubjectOrder {
    /** The order for [locale]. Case is ignored, accents are not (Swift `.caseInsensitive` with a locale). */
    fun comparator(locale: Locale): Comparator<Subject> {
        val names = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
        return compareBy<Subject, Int?>(nullsLast()) { it.sortIndex }
            .thenComparing { a, b -> names.compare(a.name, b.name) }
            .thenBy { it.id }
    }

    /** True when [lhs] is shown before [rhs]. */
    fun precedes(lhs: Subject, rhs: Subject, locale: Locale): Boolean = comparator(locale).compare(lhs, rhs) < 0

    /** [subjects] in canonical order (deleted ones are kept; filter first). */
    fun sorted(subjects: Iterable<Subject>, locale: Locale): List<Subject> = subjects.sortedWith(comparator(locale))

    /**
     * Subjects of several timetables: grouped by timetable in [timetableOrder] (timetables not listed follow, ordered by ID),
     * canonical order within each. Used by lists that mix timetables.
     */
    fun sorted(subjects: Iterable<Subject>, timetableOrder: List<EntityID<Timetable>>, locale: Locale): List<Subject> =
        subjects.sortedWith(
            compareBy<Subject> { timetableOrder.indexOf(it.timetableID).let { rank -> if (rank < 0) Int.MAX_VALUE else rank } }
                .thenBy { it.timetableID }.then(comparator(locale)),
        )

    /** The live subjects of [timetableID] in canonical order. */
    fun live(database: TabulaDatabase, timetableID: EntityID<Timetable>, locale: Locale): List<Subject> =
        sorted(database.subjects.filter { !it.isDeleted && it.timetableID == timetableID }, locale)

    /**
     * Reorder plan: the live subjects of [timetableID] take [order] and get the dense indices `0..<n`. IDs that are not live
     * subjects of the timetable, and repeated IDs, are ignored; live subjects missing from [order] keep their relative order
     * behind the named ones (a concurrent addition on another device is not lost). Returns only the subjects whose `sortIndex`
     * changes, in their new order, so the field clocks of the others stay as they are.
     */
    fun reordered(
        order: List<EntityID<Subject>>, database: TabulaDatabase, timetableID: EntityID<Timetable>, locale: Locale,
    ): List<Subject> {
        val current = live(database, timetableID, locale)
        val byID = current.asReversed().associateBy { it.id }
        val named = order.distinct().mapNotNull(byID::get)
        val seen = named.mapTo(HashSet()) { it.id }
        return (named + current.filter { it.id !in seen }).mapIndexedNotNull { index, subject ->
            if (subject.sortIndex == index) null else subject.copy(sortIndex = index)
        }
    }

    /** Where a new subject goes: always at the end of the list. */
    data class Insertion(
        /** The new subject's `sortIndex`. */
        val sortIndex: Int,
        /** Existing subjects that are renumbered in the same change. */
        val renumbered: List<Subject>,
    )

    /**
     * The `sortIndex` for a new subject. When every live subject has an index, it is `max + 1` and nothing else changes. When some
     * have none, or `max + 1` would overflow (a crafted backup), the visible order is first written down densely and the new
     * subject gets the count, so it is always added at the end.
     */
    fun insertion(database: TabulaDatabase, timetableID: EntityID<Timetable>, locale: Locale): Insertion {
        val current = live(database, timetableID, locale)
        val indices = current.mapNotNull { it.sortIndex }
        val next = if (indices.size == current.size) appendedIndex(indices) else null
        if (next != null) return Insertion(next, emptyList())
        return Insertion(current.size, reordered(current.map { it.id }, database, timetableID, locale))
    }

    /** `max(after) + 1` (0 for none), or null when that overflows: the caller then renumbers densely. */
    fun appendedIndex(after: Iterable<Int>): Int? = when (val max = after.maxOrNull()) {
        null -> 0
        Int.MAX_VALUE -> null
        else -> max + 1
    }

    /**
     * [ids] with [id] moved by [by] positions (negative = towards the start), or null when [id] is not in [ids], [by] is 0 or the
     * move would leave the list (the accessibility "Move up" / "Move down" actions).
     */
    fun moving(id: EntityID<Subject>, by: Int, ids: List<EntityID<Subject>>): List<EntityID<Subject>>? {
        val from = ids.indexOf(id)
        val to = from + by.toLong()
        if (by == 0 || from < 0 || to !in ids.indices) return null
        return ids.toMutableList().apply { add(to.toInt(), removeAt(from)) }
    }

    /**
     * Dense ranks of the indexed subjects (equal `sortIndex` values share a rank; subjects without an index have none). The share
     * export writes these, independent of any locale.
     */
    fun denseRanks(subjects: Collection<Subject>): Map<EntityID<Subject>, Int> {
        val rankOfValue = subjects.mapNotNull { it.sortIndex }.distinct().sorted().withIndex().associate { (rank, value) -> value to rank }
        return subjects.filter { it.sortIndex != null }.associate { it.id to rankOfValue.getValue(it.sortIndex!!) }
    }
}

/** The subjects in canonical display order ([SubjectOrder]). */
fun Iterable<Subject>.sortedForDisplay(locale: Locale): List<Subject> = SubjectOrder.sorted(this, locale)

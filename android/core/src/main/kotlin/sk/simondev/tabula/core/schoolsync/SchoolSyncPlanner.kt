package sk.simondev.tabula.core.schoolsync

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.SubjectCredits
import sk.simondev.tabula.core.schedule.credits
import sk.simondev.tabula.core.schedule.withCredits
import sk.simondev.tabula.core.support.DecodingError
import sk.simondev.tabula.core.support.JSONEncodable
import sk.simondev.tabula.core.support.TextValue
import sk.simondev.tabula.core.schoolsync.SchoolSubjectMatch.Companion.mostThenSmallest
import sk.simondev.tabula.core.sync.SyncJSON
import sk.simondev.tabula.core.theme.PalettePack

/** Why a school answer is not applied. */
sealed class SchoolSyncError(val rawValue: String) : Exception(rawValue, null, false, false) {
    /** Fewer than half of the last lessons, grades, tasks or exams, or more than half of them gone: the user must confirm first. */
    data object SuspiciousAnswer : SchoolSyncError("suspiciousAnswer") { private fun readResolve(): Any = SuspiciousAnswer }
    /** The timetable has no lessons at all (first connect, or the school emptied it): confirm to apply it anyway. */
    data object NoLessons : SchoolSyncError("noLessons") { private fun readResolve(): Any = NoLessons }
    /** The user deleted the timetable of this connection; nothing is brought back. */
    data object TimetableDeleted : SchoolSyncError("timetableDeleted") { private fun readResolve(): Any = TimetableDeleted }
    /** The answer has a timetable or changes of its own: it cannot go into the user's own timetable (only grades, tasks, exams). */
    data object OwnTimetable : SchoolSyncError("ownTimetable") { private fun readResolve(): Any = OwnTimetable }
    /** Grades, exams or subjects of this connection are in another timetable: move them first (no references across timetables). */
    data object ConnectedElsewhere : SchoolSyncError("connectedElsewhere") { private fun readResolve(): Any = ConnectedElsewhere }

    val l10nKey: String get() = "schoolSync.error.$rawValue"

    companion object {
        val allCases: List<SchoolSyncError> get() = listOf(SuspiciousAnswer, NoLessons, TimetableDeleted, OwnTimetable, ConnectedElsewhere)
    }
}

/** The later entity of two with the same ID never counts (Swift `uniquingKeysWith: first`). */
internal fun <E : SyncEntity> byID(entities: List<E>): HashMap<EntityID<*>, E> {
    val result = HashMap<EntityID<*>, E>(entities.size * 2)
    for (entity in entities) result.putIfAbsent(entity.id, entity)
    return result
}

/** What a sync changes, by kind, for the preview and the quiet notice. */
enum class SchoolSyncKind { subjects, lessons, changes, grades, tasks, exams }

data class SchoolSyncCount(
    val added: Int = 0, val changed: Int = 0, val removed: Int = 0,
    /**
     * Stored items back in the answer after this device's last one missed them, with a field the school has otherwise that was kept as stored
     * (written since the sync made it: maybe by the student). Not a change: [isEmpty] ignores it.
     */
    val kept: Int = 0,
) {
    val isEmpty: Boolean get() = added == 0 && changed == 0 && removed == 0
}

/** Entities to upsert (stamped by the caller) and IDs to delete, from [SchoolSyncPlanner.plan]. */
data class SchoolSyncPlan(
    val timetables: List<Timetable> = emptyList(),
    val bellSchedules: List<BellSchedule> = emptyList(),
    val subjects: List<Subject> = emptyList(),
    val lessons: List<Lesson> = emptyList(),
    val overrides: List<ScheduleOverride> = emptyList(),
    val grades: List<Grade> = emptyList(),
    val tasks: List<TaskItem> = emptyList(),
    val exams: List<Exam> = emptyList(),
    val deletedSubjects: List<EntityID<Subject>> = emptyList(),
    val deletedLessons: List<EntityID<Lesson>> = emptyList(),
    val deletedOverrides: List<EntityID<ScheduleOverride>> = emptyList(),
    val deletedGrades: List<EntityID<Grade>> = emptyList(),
    val deletedTasks: List<EntityID<TaskItem>> = emptyList(),
    val deletedExams: List<EntityID<Exam>> = emptyList(),
    val counts: Map<SchoolSyncKind, SchoolSyncCount> = emptyMap(),
    /**
     * Into the user's own timetable: school subject (external ID) → the user's subject it goes to. Keep it with the connection and pass it as
     * `matches` next time, with the student's own choices added.
     */
    val subjectMatches: Map<String, EntityID<Subject>> = emptyMap(),
    /**
     * Into the user's own timetable: school subjects no subject of the user was found for; each got a subject of its own
     * (`SchoolSyncPlanner.id("subject", externalID, …)`). The app lets the student choose one of theirs (into `matches`).
     */
    val unmatchedSubjects: List<SchoolSubject> = emptyList(),
) {
    /** True when applying it would change nothing. */
    val isEmpty: Boolean get() = copy(counts = emptyMap(), subjectMatches = emptyMap(), unmatchedSubjects = emptyList()) == SchoolSyncPlan()
}

/**
 * Snapshot + database → changes, as a three-way merge (docs/specs/SCHOOL_SYNC.md §2). Pure and deterministic.
 *
 * - IDs are derived from source, scope, kind and external ID, so every device and every refresh names an item the same way.
 * - A field is written only when the school changed it (`previous` ≠ `current`) or the entity is new: what the user edited stays.
 * - An entity is deleted only when it was in `previous`, is gone from `current`, and its part (and date range) was read.
 *   Subjects still used by something else, and finished tasks and exams, stay.
 * - A tombstone comes back only when the item is new at the school (not in `previous`): the user's deletion always stays.
 * - `previous == null`: into a timetable that is missing or deleted, everything is written ("connect"); into a live one (another
 *   device connected it), only entities that do not exist yet are created.
 * - A one-day change the user made by hand (cancel, modify on a lesson, or a cancelled day) wins over the school's on that lesson
 *   and day.
 */
object SchoolSyncPlanner {
    /** The ID of an item of [source]/[scope]. */
    fun <E> id(kind: String, externalID: String, source: String, scope: String): EntityID<E> =
        EntityID(DerivedUUID.make("tabula.school.v1|$source|$scope|$kind|$externalID"))

    /** The timetable a connection syncs into when it is added as a new timetable. */
    fun timetableID(source: String, scope: String): EntityID<Timetable> = id("timetable", "main", source, scope)

    /**
     * [today]: lessons the school removed that already took place end the day before instead of being deleted, so past days, their
     * absences and notes stay; null deletes them. Throws [SchoolSyncError].
     */
    fun plan(
        previous: SchoolSnapshot?, current: SchoolSnapshot, database: TabulaDatabase, timetableID: EntityID<Timetable>,
        confirmed: Boolean = false, today: LocalDate? = null,
    ): SchoolSyncPlan {
        val last = previous?.takeIf { it.source == current.source && it.scope == current.scope }
        if (!confirmed) check(last, current, today)
        val stored = database.timetables.firstOrNull { it.id == timetableID }
        if (last != null && stored?.isDeleted == true) throw SchoolSyncError.TimetableDeleted
        val mode = if (last != null) Mode.refresh else if (stored?.isDeleted != false) Mode.connect else Mode.attach
        return Run(last, current, database, timetableID, today, mode).run {
            timetableAndBells(stored)
            subjects()
            lessons()
            changes()
            grades()
            tasks()
            exams()
            unusedSubjects()
            subjectCredits()
            plan
        }
    }

    /**
     * Grades, tasks and exams of a school that publishes no timetable, **into the user's own timetable** [into] (typed or from a photo). Only an
     * answer without timetable and changes (`OwnTimetable` otherwise): the timetable, its days, cycle, time structure and bells are never written.
     * Each school subject goes to a subject of the user ([SchoolSubjectMatch]), whose name, colour, teacher and the rest stay the user's, and which
     * the sync never deletes; an unmatched one gets a subject of its own, deleted again when nothing uses it. [matches]: the last plan's
     * `subjectMatches` plus the student's choices. [corrected]: the school subjects (external IDs) the student picked a subject for just now; only in
     * that run do their items move away from another subject of the student. Throws `ConnectedElsewhere` when this connection's items are in another
     * live timetable ([connectedTimetable] names it), except for a removal (an answer with no subjects, grades, tasks and exams), which deletes them
     * wherever they are. An own name (Swift: `plan(…, into:)`): called without names, an overload would silently plan the connection's own timetable.
     */
    fun planInto(
        into: EntityID<Timetable>, previous: SchoolSnapshot?, current: SchoolSnapshot, database: TabulaDatabase,
        matches: Map<String, EntityID<Subject>> = emptyMap(), corrected: Set<String> = emptySet(), confirmed: Boolean = false, today: LocalDate? = null,
    ): SchoolSyncPlan {
        if (current.timetable != null || current.changes != null) throw SchoolSyncError.OwnTimetable
        if (database.timetables.none { it.id == into && !it.isDeleted }) throw SchoolSyncError.TimetableDeleted
        val last = previous?.takeIf { it.source == current.source && it.scope == current.scope }
        if (!confirmed) check(last, current)
        // Rows left in a deleted timetable (the student deleted the one the connection went into) are not there: the plan makes them again in
        // `into` under the same IDs, which takes them over.
        val dead = database.timetables.filter { it.isDeleted }.mapTo(HashSet<EntityID<Timetable>?>()) { it.id }
        val living = database.copy(
            subjects = database.subjects.filter { it.timetableID !in dead }, grades = database.grades.filter { it.timetableID !in dead },
            tasks = database.tasks.filter { it.timetableID !in dead }, exams = database.exams.filter { it.timetableID !in dead },
        )
        val match = SchoolSubjectMatch(last, current, living, into, matches, corrected)
        val isRemoval = current.subjects.isEmpty() && current.grades?.items.isNullOrEmpty() && current.tasks?.items.isNullOrEmpty() &&
            current.exams?.items.isNullOrEmpty()
        // shortcut: until a "move to another timetable" step exists, a connection stays in the timetable its items are in.
        if (!isRemoval && match.isElsewhere) throw SchoolSyncError.ConnectedElsewhere
        // Where the last answer went: the kept match, for a school subject the student corrected just now where its items are, else what the rules
        // give without the pick (the earlier pick of one without items is not known: RISKS #155).
        val before = if (corrected.isEmpty()) null else SchoolSubjectMatch(last, current, living, into, matches - corrected, emptySet())
        val inOwn = living.subjects.filter { it.timetableID == into }.mapTo(HashSet()) { it.id }
        val writtenTargets = match.targets.mapValues { (external, target) ->
            if (external in corrected) match.movesFrom[external] ?: before?.targets?.get(external) ?: target
            else matches[external]?.takeIf { it in inOwn } ?: target
        }
        val addedAsNew = corrected.filterTo(HashSet()) { matches[it] != null && matches[it] == match.targets[it] } // ownSubjects checks it is the derived ID
        return Run(last, current, living, into, today, if (last != null) Mode.refresh else Mode.attach, match, isRemoval, writtenTargets, addedAsNew).run {
            ownSubjects(match)
            grades()
            tasks()
            exams()
            unusedSubjects()
            subjectCredits()
            plan.copy(subjectMatches = match.targets.filter { (external, subject) -> subject !in match.derived || matches[external] == subject })
        }
    }

    /**
     * The live timetable holding this connection's live subjects, grades, tasks and exams (the most of them, then the smallest ID); null when no
     * live timetable holds any. After `ConnectedElsewhere`, or when the stored target is deleted, the app offers to keep syncing there.
     */
    fun connectedTimetable(previous: SchoolSnapshot?, current: SchoolSnapshot, database: TabulaDatabase): EntityID<Timetable>? {
        val snapshots = listOfNotNull(current, previous)
        fun ids(kind: String, externals: List<String?>) = externals.filterNotNull().mapTo(HashSet<EntityID<*>>()) { id<Any>(kind, it, current.source, current.scope) }
        val grades = snapshots.flatMap { it.grades?.items.orEmpty() }
        val tasks = snapshots.flatMap { it.tasks?.items.orEmpty() }
        val exams = snapshots.flatMap { it.exams?.items.orEmpty() }
        val named = snapshots.flatMap { it.subjects }.map { it.externalID } + grades.map { it.subjectID } + tasks.map { it.subjectID } + exams.map { it.subjectID }
        val live = database.timetables.filter { !it.isDeleted }.mapTo(HashSet()) { it.id }
        val counts = HashMap<EntityID<Timetable>, Int>()
        fun <E : SyncEntity> count(stored: List<E>, ids: Set<EntityID<*>>, timetable: (E) -> EntityID<Timetable>?) {
            for (item in stored) if (!item.isDeleted && item.id in ids) timetable(item)?.takeIf { it in live }?.let { counts.merge(it, 1, Int::plus) }
        }
        count(database.subjects, ids("subject", named)) { it.timetableID }
        count(database.grades, ids("grade", grades.map { it.externalID })) { it.timetableID }
        count(database.tasks, ids("task", tasks.map { it.externalID })) { it.timetableID }
        count(database.exams, ids("exam", exams.map { it.externalID })) { it.timetableID }
        return counts.entries.mostThenSmallest()
    }

    /**
     * Throws when a part that was read lost much of what it had: fewer than half are left, or more than half are gone (a
     * renumbering, an empty page, a broken answer). Only items inside the range that was read count, and no lesson of the frozen
     * past ([today], else the window start): a refresh does not read those.
     */
    internal fun check(previous: SchoolSnapshot?, current: SchoolSnapshot, today: LocalDate? = null) {
        fun <Item> shrunk(old: List<Item>, new: List<Item>, key: (Item) -> String, inRange: (Item) -> Boolean): Boolean {
            val before = old.filter(inRange)
            if (before.isEmpty()) return false
            val now = new.mapTo(HashSet(), key)
            return new.count(inRange) * 2 < before.size || before.count { key(it) !in now } * 2 > before.size
        }
        /** [least]: small lists change a lot by themselves (one homework done), so they are checked only from this many items. */
        fun <Item : Any> part(
            old: SchoolPart<Item>?, new: SchoolPart<Item>?, least: Int, key: (Item) -> String, date: (Item) -> LocalDate?,
        ): Boolean where Item : JSONEncodable {
            if (old == null || new == null || old.items.size < least) return false
            return shrunk(old.items, new.items, key) { item -> date(item)?.let { new.covers(it) } ?: true }
        }
        current.timetable?.let { timetable ->
            val old = previous?.timetable?.lessons.orEmpty()
            if (timetable.lessons.isEmpty()) throw if (old.isEmpty()) SchoolSyncError.NoLessons else SchoolSyncError.SuspiciousAnswer
            val isShrunk = shrunk(old, timetable.lessons, SchoolLesson::externalID) { lesson ->
                isUpcoming(lesson.validity?.end, today ?: timetable.range?.start) &&
                    (timetable.range == null || lesson.validity?.overlaps(timetable.range) ?: true)
            }
            if (isShrunk) throw SchoolSyncError.SuspiciousAnswer
        }
        if (part(previous?.grades, current.grades, 3, SchoolGrade::externalID, SchoolGrade::date) ||
            part(previous?.tasks, current.tasks, 5, SchoolTask::externalID, SchoolTask::due) ||
            part(previous?.exams, current.exams, 5, SchoolExam::externalID, SchoolExam::date)
        ) throw SchoolSyncError.SuspiciousAnswer
    }

    /**
     * SCHOOL_SYNC §2, the one exception to "the sync never writes the student's subjects": their credits are filled while empty and updated while
     * they still hold what the sync wrote ([written], from the last answer); without a last answer with credits (a second phone, a reinstall) the
     * same number counts as the sync's, so only "earned" follows the school. A value the student typed stays. null = no change.
     */
    internal fun credits(stored: SubjectCredits?, written: SubjectCredits?, school: SubjectCredits?): SubjectCredits? = school?.takeIf {
        stored != school && (stored == null || stored == written || (written == null && stored.hundredths == school.hundredths))
    }

    /** False for an item that ends (or falls) before [border]: on a refresh it lies in the frozen past. */
    private fun isUpcoming(end: LocalDate?, border: LocalDate?): Boolean = border == null || end == null || end >= border

    private enum class Mode { connect, attach, refresh }

    private class Merge<E : SyncEntity>(val upserts: List<E>, val deletes: List<EntityID<E>>, val count: SchoolSyncCount)

    private class Gaps(val external: Set<String>, val endings: List<Lesson>)

    private val allDays = LocalDateRange(LocalDate.earliest, LocalDate.latest)

    @Suppress("UNCHECKED_CAST")
    private fun <E : SyncEntity> E.withMetaOf(meta: EntityMeta): E = withMeta(meta) as E

    private class Run(
        val previous: SchoolSnapshot?, val current: SchoolSnapshot, val database: TabulaDatabase, val timetableID: EntityID<Timetable>,
        val today: LocalDate?, val mode: Mode,
        /** Into the user's own timetable: where each school subject goes. */
        val match: SchoolSubjectMatch? = null,
        /** Into the own timetable, an answer with nothing in it: the subjects the sync made go from every live timetable. */
        val isRemoval: Boolean = false,
        /** Into the own timetable: where each school subject went when the last answer was written (see [planInto]). */
        val writtenTargets: Map<String, EntityID<Subject>> = emptyMap(),
        /** Into the own timetable: the school subjects the student picked "Add as New" for just now (their derived ID). */
        val addedAsNew: Set<String> = emptySet(),
    ) {
        var plan = SchoolSyncPlan()
        private var pendingSubjectDeletes: List<EntityID<Subject>> = emptyList()

        private fun <E> id(kind: String, externalID: String): EntityID<E> = id(kind, externalID, current.source, current.scope)

        /** The subject entity of a school subject. */
        private fun subjectEntity(external: String): EntityID<Subject> = match?.targets?.get(external) ?: id("subject", external)

        /**
         * Into the own timetable: an item still on a subject the sync made, or on the one the student corrected away from, moves to the one it goes to
         * now. Items the student moved one by one stay. Never onto a subject the student deleted (the item would point at a tombstone).
         */
        private fun moves(stored: EntityID<Subject>?, external: String?, live: Set<EntityID<Subject>>): Boolean {
            if (match == null || stored == null || external == null) return false
            val target = subjectEntity(external)
            return (stored in match.derived || match.movesFrom[external] == stored) && stored != target && target in live
        }

        private val bellID: EntityID<BellSchedule> = id("bellSchedule", "main")
        private val created = EntityMeta.created(at = HLCTimestamp.zero)

        private fun count(kind: SchoolSyncKind, count: SchoolSyncCount) { plan = plan.copy(counts = plan.counts + (kind to count)) }

        /**
         * Upserts for [current], deletes for what left [previous]; [make] builds a new entity, [update] writes the fields the school
         * changed (`old == null`: all of them).
         */
        private fun <Item, E : SyncEntity> merge(
            idKind: String, previous: SchoolPart<Item>?, current: SchoolPart<Item>?, externalID: (Item) -> String, date: (Item) -> LocalDate?,
            stored: List<E>, make: (Item, Int) -> E?, update: (Item?, Item, E) -> E, keep: (E, Item) -> Boolean = { _, _ -> false },
            resolve: (Item, Boolean) -> EntityID<E> = { item, _ -> id(idKind, externalID(item)) },
            /** The item in this timetable when it is one left without a timetable, else null. */
            adopt: (E, Item) -> E? = { _, _ -> null },
            departed: List<Item>? = null, follows: Set<String> = emptySet(),
        ): Merge<E> where Item : JSONEncodable {
            if (current == null) return Merge(emptyList(), emptyList(), SchoolSyncCount())
            val byID = byID(stored)
            val old = HashMap<String, Item>()
            for (item in previous?.items.orEmpty()) old.putIfAbsent(externalID(item), item)
            val remembered = departed.orEmpty().associateBy(externalID)
            var added = 0
            var changed = 0
            var kept = 0
            val upserts = ArrayList<E>()
            val deletes = ArrayList<EntityID<E>>()
            val seen = HashSet<String>()
            current.items.forEachIndexed { index, item ->
                val external = externalID(item)
                if (!seen.add(external)) return@forEachIndexed
                val last = old[external]
                val entityID = resolve(item, last == null)
                val existing = byID[entityID]
                if (existing == null) {
                    make(item, index)?.let { upserts += it; added += 1 }
                    return@forEachIndexed
                }
                // A live item left without a timetable (its timetable was deleted) joins this one, in every mode.
                val adopted = if (existing.isDeleted) null else adopt(existing, item)
                if (mode == Mode.attach) {
                    if (adopted != null) { upserts += adopted; changed += 1 }
                    return@forEachIndexed
                }
                // The last answer counts for this entity only when it names this entity (a change moved off a past day has one generation per
                // day): otherwise the entity was not in the last answer, and its tombstone is the sync's, not the user's.
                val before = last?.takeIf { resolve(it, false) == entityID }
                val base = adopted ?: existing
                val edited = if (before != null || mode != Mode.refresh || existing.isDeleted) {
                    update(before, item, base)
                } else {
                    // Left the answer and came back: merged against the school's last version of it, as if it were in `previous`.
                    remembered[external]?.let { update(it, item, base) } ?: run {
                        // Stored and live, but no record of it (another device wrote it, or a snapshot from before 2027-01-02): a field nobody
                        // wrote since the sync created it follows the school; one written since (by the student, or by a school change: not to
                        // be told apart) stays, and the item is counted as kept. [follows]: fields that follow anyway.
                        val decided = update(item, item, base) // only what the student decided in this run (a corrected match)
                        val (written, hasKept) = keepWritten(existing, decided, school = update(null, item, decided), follows)
                        if (hasKept) kept += 1
                        written
                    }
                }
                if (existing.isDeleted) {
                    // In this device's last answer and deleted since: the user (or another device) deleted it, and that stays.
                    // Only an item new at the school (not in `previous`) comes back.
                    if (before != null) return@forEachIndexed
                    upserts += edited.withMetaOf(edited.meta.copy(isDeleted = false))
                    added += 1
                } else if (edited != existing) {
                    upserts += edited
                    changed += 1
                }
            }
            for (item in previous?.items.orEmpty()) {
                val external = externalID(item)
                if (external in seen || date(item)?.let { !current.covers(it) } == true) continue
                val entityID = resolve(item, false)
                val existing = byID[entityID] ?: continue
                if (existing.isDeleted || keep(existing, item)) continue
                seen += external
                deletes += entityID
            }
            return Merge(upserts, deletes, SchoolSyncCount(added, changed, deletes.size, kept))
        }

        /**
         * [edited] with each field [school] has differently from [stored] that nobody wrote since the entity was created (its field clock is still
         * `createdAt`: the sync made it with the school's value), and the keys in [follows] (fields the planner keeps in step itself). True when a
         * field the school has differently was kept as stored. Data that cannot be read back (Swift's `try?`) changes nothing.
         */
        private fun <E : SyncEntity> keepWritten(stored: E, edited: E, school: E, follows: Set<String>): Pair<E, Boolean> {
            val had = SyncJSON.record(stored)
            val wanted = SyncJSON.record(school)
            val result = SyncJSON.record(edited).toMutableMap()
            var kept = false
            for (key in had.keys + wanted.keys) {
                if (key == "meta" || wanted[key] == had[key] || result[key] != had[key]) continue
                val value = wanted[key]
                if (key !in follows && stored.meta.clock(key) != stored.meta.createdAt) kept = true else if (value == null) result -= key else result[key] = value
            }
            return try {
                SyncJSON.decode<E>(result, stored.entityType) to kept
            } catch (_: DecodingError) {
                edited to false
            }
        }

        // Timetable and bell schedule

        /** Bell schedule when there are periods, else free-form with the most common lesson length. */
        private fun structure(timetable: SchoolTimetable?): TimeStructure {
            if (timetable != null && timetable.periods.isNotEmpty()) return TimeStructure.BellSchedule(bellID)
            val lengths = HashMap<Int, Int>()
            for (lesson in timetable?.lessons.orEmpty()) {
                if (lesson.start != null && lesson.end != null && lesson.start < lesson.end) lengths.merge(lesson.start.minutes(to = lesson.end), 1, Int::plus)
            }
            return TimeStructure.FreeForm(lengths.entries.maxWithOrNull(compareBy({ it.value }, { -it.key }))?.key ?: 45)
        }

        fun timetableAndBells(stored: Timetable?) {
            val read = current.timetable
            val structure = structure(read)
            if (stored == null) {
                val timetable = Timetable(
                    id = timetableID, meta = created, name = current.name, enabledDays = read?.days ?: Weekday.workweek,
                    rotation = rotation(read?.weekCycle), timeStructure = structure, fieldVisibility = fields(),
                    sortIndex = (database.timetables.filter { !it.isDeleted }.maxOfOrNull { it.sortIndex } ?: -1) + 1,
                )
                plan = plan.copy(timetables = listOf(timetable))
            } else if (mode != Mode.attach) {
                var edited = stored
                // No timetable read (exams or grades only): days, cycle and time structure stay as they are.
                if (read != null) {
                    if (previous?.timetable?.days != read.days) edited = edited.copy(enabledDays = read.days)
                    if (previous == null || previous.timetable?.weekCycle != read.weekCycle) edited = edited.copy(rotation = rotation(read.weekCycle))
                    if (previous == null || structure(previous.timetable) != structure) edited = edited.copy(timeStructure = structure)
                }
                if (mode == Mode.connect) edited = edited.copy(meta = edited.meta.copy(isDeleted = false))
                if (edited != stored) plan = plan.copy(timetables = listOf(edited))
            }
            val periods = read?.periods.orEmpty()
            if (periods.isEmpty()) return
            val made = periods.map { Period(id("period", it.externalID), it.label, it.start, it.end) }
            val bell = database.bellSchedules.firstOrNull { it.id == bellID }
            if (bell == null) {
                plan = plan.copy(bellSchedules = listOf(BellSchedule(bellID, created, timetableID, current.name, made)))
            } else if (mode != Mode.attach) {
                var edited = bell
                if (previous?.timetable?.periods != periods || mode == Mode.connect) edited = edited.copy(periods = made)
                if (bell.isDeleted && (edited != bell || previous?.timetable == null)) edited = edited.copy(meta = edited.meta.copy(isDeleted = false))
                if (edited != bell) plan = plan.copy(bellSchedules = listOf(edited))
            }
        }

        /** Room and teacher, plus building and lesson type when a lesson has them. */
        private fun fields(): FieldVisibility {
            val lessons = current.timetable?.lessons.orEmpty()
            return FieldVisibility(
                setOfNotNull(
                    LessonField.room, LessonField.teacher, LessonField.building.takeIf { lessons.any { it.building != null } },
                    LessonField.lessonType.takeIf { lessons.any { it.lessonType != null } },
                ),
            )
        }

        private fun rotation(cycle: SchoolWeekCycle?): RotationScheme =
            if (cycle == null) RotationScheme.None else RotationScheme.WeekCycle(WeekCycle(cycle.length, cycle.anchor, cycle.labels))

        // Subjects and lessons

        /** Subjects live after the plan (stored or planned). */
        private fun liveSubjects(): Set<EntityID<Subject>> {
            val live = database.subjects.filter { !it.isDeleted }.mapTo(HashSet()) { it.id }
            plan.subjects.filter { !it.isDeleted }.mapTo(live) { it.id }
            return live
        }

        fun subjects() {
            val colors = PalettePack.classic.colors
            val result = merge(
                "subject", previous?.let { SchoolPart(it.subjects) }, SchoolPart(current.subjects), SchoolSubject::externalID, { null }, database.subjects,
                make = { item, index ->
                    val color = colors[index % colors.size]
                    Subject(
                        id = id("subject", item.externalID), meta = created, timetableID = timetableID, name = item.name, shortName = item.shortName,
                        color = color.value, colorName = TextValue.Key(color.nameKey), sortIndex = index,
                    )
                },
                update = { old, new, subject ->
                    subject.copy(
                        name = if (old?.name != new.name) new.name else subject.name,
                        shortName = if (old == null || old.shortName != new.shortName) new.shortName else subject.shortName,
                    )
                },
                departed = previous?.departed?.subjects,
            )
            count(SchoolSyncKind.subjects, result.count)
            plan = plan.copy(subjects = result.upserts)
            // Subjects are deleted at the end, only when nothing uses them any more.
            pendingSubjectDeletes = result.deletes
        }

        /**
         * Into the own timetable: a subject of its own for each school subject used now that goes to none of the user's; those the sync made earlier
         * and that go elsewhere now, or are used and listed no more, are deleted when nothing uses them. The user's subjects are never written or deleted.
         */
        fun ownSubjects(match: SchoolSubjectMatch) {
            val used = HashSet<String?>()
            current.grades?.items?.mapTo(used) { it.subjectID }
            current.tasks?.items?.mapTo(used) { it.subjectID }
            current.exams?.items?.mapTo(used) { it.subjectID }
            // A subject with credits counts as used (enrolled, or completed without a letter): the credit total needs it.
            for (subject in current.subjects) if (subject.credits != null && subject.credits.hundredths in SubjectCredits.range) used += subject.externalID
            val byID = byID(database.subjects)
            // One the sync made stays while the school lists it (a blank credits cell once does not delete it).
            for (subject in current.subjects) if (byID[id<Subject>("subject", subject.externalID)]?.isDeleted == false) used += subject.externalID
            val old = HashMap<String, SchoolSubject>()
            for (subject in previous?.subjects.orEmpty()) old.putIfAbsent(subject.externalID, subject)
            val remembered = previous?.departed?.subjects.orEmpty().associateBy { it.externalID }
            val colors = PalettePack.classic.colors
            val subjects = ArrayList<Subject>()
            val unmatched = ArrayList<SchoolSubject>()
            var added = 0
            var keptCount = 0
            var next = (database.subjects.filter { it.timetableID == timetableID && !it.isDeleted }.mapNotNull { it.sortIndex }.maxOrNull() ?: -1) + 1
            val seen = HashSet<String>()
            for (item in current.subjects) {
                if (item.externalID !in used || !seen.add(item.externalID)) continue
                val subjectID: EntityID<Subject> = id("subject", item.externalID)
                if (match.targets[item.externalID] != subjectID) continue
                val stored = byID[subjectID]
                if (stored == null) {
                    unmatched += item
                    val color = colors[Math.floorMod(next, colors.size)] // `next` already counts the added ones
                    subjects += Subject(
                        id = subjectID, meta = created, timetableID = timetableID, name = item.name, shortName = item.shortName, color = color.value,
                        colorName = TextValue.Key(color.nameKey), sortIndex = next,
                    )
                    next += 1
                    added += 1
                    continue
                }
                // Deleted (by the user, or by the sync after Skip): stays deleted, with its grades, and is not asked about again, unless the student
                // picked "Add as New" for it just now.
                val revives = stored.isDeleted && item.externalID in addedAsNew
                if (stored.isDeleted && !revives) continue
                unmatched += item
                if (mode == Mode.attach && !revives) continue
                // Like every returning item (SCHOOL_SYNC §2): against the last answer, else the remembered version, else per field.
                val before = old[item.externalID] ?: remembered[item.externalID]
                var edited = stored.copy(
                    meta = stored.meta.copy(isDeleted = false),
                    name = if (before != null && before.name != item.name) item.name else stored.name,
                    shortName = if (before != null && before.shortName != item.shortName) item.shortName else stored.shortName,
                )
                if (before == null && !stored.isDeleted && mode == Mode.refresh) {
                    val (written, hasKept) = keepWritten(stored, edited, school = edited.copy(name = item.name, shortName = item.shortName), emptySet())
                    edited = written
                    if (hasKept) keptCount += 1
                }
                if (edited != stored) subjects += edited
            }
            val kept = unmatched.mapTo(HashSet()) { id<Subject>("subject", it.externalID) }
            // In any live timetable (the rows of deleted ones are not in `database` here): unused, it goes (`unusedSubjects`).
            pendingSubjectDeletes = match.derived.filter { it !in kept && byID[it]?.isDeleted == false }.sorted()
            plan = plan.copy(subjects = subjects, unmatchedSubjects = unmatched)
            count(SchoolSyncKind.subjects, SchoolSyncCount(added, subjects.size - added, pendingSubjectDeletes.size, keptCount))
        }

        /** A period slot or a time slot: exactly one form, else null. */
        private fun slot(periodID: String?, span: Int?, start: LocalTime?, end: LocalTime?): LessonSlot? = when {
            periodID != null && start == null && end == null -> LessonSlot.Period(id("period", periodID), maxOf(1, span ?: 1))
            periodID == null && start != null && end != null && start < end -> LessonSlot.Time(start, end)
            else -> null
        }

        private fun slot(lesson: SchoolLesson) = slot(lesson.periodID, lesson.span, lesson.start, lesson.end)

        /** Days before this are never removed or shortened by a refresh: [today], else the start of a feed's window. */
        private val frozenBefore: LocalDate? get() = today ?: current.timetable?.range?.start

        /** The stored dates as a range; null for terms and unknown forms. */
        private fun LessonValidity.asRange(): LocalDateRange? = when (this) {
            is LessonValidity.Range -> range
            LessonValidity.Always -> allDays
            is LessonValidity.Terms, is LessonValidity.Unknown -> null
        }

        /**
         * The school's new dates for a lesson with the past frozen both ways: the days before [frozenBefore] stay exactly as the
         * stored lesson had them, the days from then on follow the school.
         * shortcut: one range per lesson, so when the school's run starts later than today the two parts are joined and the weeks
         * between show the lesson; upgrade to a second entity for the past when a school is seen doing it.
         */
        private fun keepingPast(stored: LessonValidity, new: LocalDateRange?): LessonValidity {
            val made = if (new == null) LessonValidity.Always else LessonValidity.Range(new)
            val border = frozenBefore ?: return made
            val had = stored.asRange() ?: return made
            val now = new ?: allDays
            val past = if (had.start < border) LocalDateRange(had.start, minOf(had.end, border.adding(days = -1))) else null
            val future = if (now.end >= border) LocalDateRange(maxOf(now.start, border), now.end) else null
            val range = if (past != null && future != null) LocalDateRange(past.start, future.end) else past ?: future ?: return made
            return if (range == allDays) LessonValidity.Always else LessonValidity.Range(range)
        }

        /**
         * A lesson a refresh creates starts today at the earliest: the past is frozen (a new run must not show up twice next to the
         * lesson that already covers those days). Null when it lies wholly before today.
         */
        private fun refreshValidity(new: LocalDateRange?): LessonValidity? {
            val border = frozenBefore
            if (mode != Mode.refresh || border == null) return if (new == null) LessonValidity.Always else LessonValidity.Range(new)
            val range = new ?: allDays
            return if (range.end >= border) LessonValidity.Range(LocalDateRange(maxOf(range.start, border), range.end)) else null
        }

        /**
         * The lesson entity of an external ID. A lesson this sync ended in the past (frozen) that the school brings back later is a
         * new generation ("|again"), so its past days stay as they were and the new run does not join them across a gap.
         */
        private fun lessonID(external: String, revive: Boolean, known: Map<EntityID<*>, Lesson>, force: Boolean = false): EntityID<Lesson> {
            var key = external
            var candidate: EntityID<Lesson> = id("lesson", key)
            while (true) {
                val stored = known[candidate] ?: return candidate
                val next: EntityID<Lesson> = id("lesson", "$key|again")
                if (next in known) {
                    key += "|again"
                    candidate = next
                    continue
                }
                if (force) return next
                val border = frozenBefore
                val validity = stored.validity
                val ended = border != null && validity is LessonValidity.Range && validity.range.end < border
                return if (revive && mode == Mode.refresh && ended) next else candidate
            }
        }

        /**
         * The generation of lesson [external] that runs [on] a date (a change of a past day belongs to the lesson of that day), else the newest one.
         */
        private fun lessonID(external: String, on: LocalDate, known: Map<EntityID<*>, Lesson>): EntityID<Lesson> {
            var key = external
            while (true) {
                val candidate: EntityID<Lesson> = id("lesson", key)
                val lesson = known[candidate] ?: return lessonID(external, revive = false, known)
                val validity = lesson.validity
                if (validity !is LessonValidity.Range || on in validity.range) return candidate
                key += "|again"
            }
        }

        private fun knownLessons(): Map<EntityID<*>, Lesson> = byID(database.lessons).also { known -> for (lesson in plan.lessons) known[lesson.id] = lesson }

        /**
         * Lessons whose new dates cannot join the stored lesson's past without filling days in between (4–25 January, back from 15
         * February): they get a new generation, and the stored lesson ends yesterday at the latest.
         */
        private fun gaps(stored: Map<EntityID<*>, Lesson>): Gaps {
            val border = frozenBefore
            if (mode != Mode.refresh || border == null) return Gaps(emptySet(), emptyList())
            val old = HashMap<String, SchoolLesson>()
            for (lesson in previous?.timetable?.lessons.orEmpty()) old.putIfAbsent(lesson.externalID, lesson)
            val external = HashSet<String>()
            val endings = ArrayList<Lesson>()
            for (item in current.timetable?.lessons.orEmpty()) {
                val before = old[item.externalID]
                if (before != null && before.validity == item.validity) continue
                val lesson = stored[lessonID(item.externalID, revive = false, stored)] ?: continue
                if (lesson.isDeleted) continue
                val had = lesson.validity.asRange() ?: continue
                val now = item.validity ?: allDays
                if (had.start >= border || now.end < border) continue
                // Joined only when the school's dates go on at the lesson's next turn after its last stored day: anything else would
                // fill days in between (past ones that are frozen, or future ones the school left out).
                val pastEnd = minOf(had.end, border.adding(days = -1))
                val length = current.timetable?.weekCycle?.length ?: 2
                val step = if (item.cycleWeeks?.size == 1) 7 * length else 7
                val last = pastEnd.adding(days = -Math.floorMod(pastEnd.weekday.rawValue - item.weekday.rawValue, 7))
                if (maxOf(now.start, border) <= last.adding(days = step)) continue
                external += item.externalID
                if (had.end > pastEnd) endings += lesson.copy(validity = LessonValidity.Range(LocalDateRange(had.start, pastEnd)))
            }
            return Gaps(external, endings)
        }

        fun lessons() {
            val live = liveSubjects()
            val stored = knownLessons()
            val gapped = gaps(stored)
            // On a refresh a lesson that lies wholly before today takes no part, on both sides: the past is frozen, so it is neither
            // added, rewritten nor removed (and gives its notes to nobody). One the school moves into the future now is read.
            val border = if (mode == Mode.refresh) frozenBefore else null
            val readable = current.timetable?.let { timetable -> SchoolPart(timetable.lessons.filter { isUpcoming(it.validity?.end, border) }) }
            val read = readable?.items.orEmpty().mapTo(HashSet()) { it.externalID }
            val before = previous?.timetable?.let { timetable ->
                SchoolPart(timetable.lessons.filter { isUpcoming(it.validity?.end, border) || it.externalID in read })
            }
            val result = merge(
                "lesson", before, readable, SchoolLesson::externalID, { null }, database.lessons,
                make = { item, _ ->
                    val subjectID: EntityID<Subject> = id("subject", item.subjectID)
                    val slot = slot(item)
                    val validity = refreshValidity(item.validity)
                    if (subjectID !in live || slot == null || validity == null) null else Lesson(
                        lessonID(item.externalID, revive = true, stored, force = item.externalID in gapped.external), created, timetableID, subjectID,
                        LessonOccurrenceRule(DayKey.Weekday(item.weekday), item.cycleWeeks), slot, validity, item.room, item.building,
                        item.teacher, item.lessonType, link = OnlineLessonLink.validated(item.link),
                    )
                },
                update = { old, new, lesson ->
                    val newSlot = slot(new)
                    // As room and teacher, compared as validated (an invalid link from a connector counts as none), except that a link the
                    // school took away stays when it is no longer the school's last one (the student set it).
                    val link = OnlineLessonLink.validated(new.link)
                    val had = OnlineLessonLink.validated(old?.link)
                    Lesson(
                        lesson.id, lesson.meta, lesson.timetableID,
                        if (old?.subjectID != new.subjectID) id("subject", new.subjectID) else lesson.subjectID,
                        if (old?.weekday != new.weekday || old.cycleWeeks != new.cycleWeeks) LessonOccurrenceRule(DayKey.Weekday(new.weekday), new.cycleWeeks)
                        else lesson.occurrence,
                        if (newSlot != null && old?.let(::slot) != newSlot) newSlot else lesson.slot,
                        // A deleted lesson has no past to keep: coming back, it starts today at the earliest like a new one.
                        if (old != null && old.validity == new.validity) lesson.validity
                        else if (lesson.isDeleted) refreshValidity(new.validity) ?: lesson.validity
                        else keepingPast(lesson.validity, new.validity),
                        if (old == null || old.room != new.room) new.room else lesson.room,
                        if (old == null || old.building != new.building) new.building else lesson.building,
                        if (old == null || old.teacher != new.teacher) new.teacher else lesson.teacher,
                        if (old == null || old.lessonType != new.lessonType) new.lessonType else lesson.lessonType,
                        lesson.notes, lesson.bringList,
                        if (old == null || had != link && (link != null || lesson.link == had)) link else lesson.link,
                    )
                },
                resolve = { item, revive -> lessonID(item.externalID, revive, stored, force = item.externalID in gapped.external) },
                departed = previous?.departed?.lessons,
                follows = setOf("validity"), // without a record: dates follow the school (the frozen-past rules keep the past)
            )
            var (added, changed, removed) = result.count
            val upserts = result.upserts.toMutableList()
            for (ending in gapped.endings) {
                if (upserts.any { it.id == ending.id }) continue
                upserts += ending
                changed += 1
            }
            val byID = byID(database.lessons)
            fun ending(lesson: Lesson, had: LocalDateRange, before: LocalDate) =
                lesson.copy(validity = LessonValidity.Range(LocalDateRange(had.start, minOf(had.end, before.adding(days = -1)))))
            // A feed of a window (`SchoolTimetable.range`): a lesson that left it keeps its dates outside the window.
            val window = current.timetable?.range
            var deletes = result.deletes.filter { lessonID ->
                val lesson = byID[lessonID]
                val had = (lesson?.validity as? LessonValidity.Range)?.range
                if (window == null || lesson == null || had == null) return@filter true
                if (had.end < window.start || had.start > window.end) {
                    removed -= 1
                    return@filter false
                }
                if (had.start >= window.start) return@filter true
                upserts += lesson.copy(validity = LessonValidity.Range(LocalDateRange(had.start, window.start.adding(days = -1))))
                false
            }
            // A lesson that already took place ends yesterday instead (its past days, absences and notes stay).
            if (today != null) {
                deletes = deletes.filter { lessonID ->
                    val lesson = byID[lessonID] ?: return@filter true
                    val had = if (lesson.validity is LessonValidity.Terms) allDays else lesson.validity.asRange()
                    if (had == null || had.start >= today) return@filter true
                    upserts += ending(lesson, had, today)
                    false
                }
            }
            // A lesson that merely moved (exactly one left and one came with the same subject, groups and type) takes the user's
            // notes and bring list along.
            val removedIDs = result.deletes.toSet()
            val addedIDs = result.upserts.map { it.id }.filterTo(HashSet()) { it !in byID }
            val removedItems = previous?.timetable?.lessons.orEmpty().filter { lessonID(it.externalID, revive = false, stored) in removedIDs }
            val addedItems = current.timetable?.lessons.orEmpty().filter { lessonID(it.externalID, revive = true, stored) in addedIDs }
            fun key(lesson: SchoolLesson) = "${lesson.subjectID}|${lesson.groups.orEmpty()}|${lesson.lessonType?.rawValue.orEmpty()}"
            val came = addedItems.groupBy(::key)
            for ((group, left) in removedItems.groupBy(::key)) {
                val arrived = came[group] ?: continue
                if (left.size != 1 || arrived.size != 1) continue
                val old = byID[lessonID(left[0].externalID, revive = false, stored)] ?: continue
                val arrivedID = lessonID(arrived[0].externalID, revive = true, stored)
                val index = upserts.indexOfFirst { it.id == arrivedID }
                if (index < 0) continue
                val lesson = upserts[index]
                upserts[index] = lesson.copy(notes = lesson.notes ?: old.notes, bringList = lesson.bringList.ifEmpty { old.bringList })
            }
            count(SchoolSyncKind.lessons, SchoolSyncCount(added, changed, removed, result.count.kept))
            // A lesson whose subject the user deleted stays deleted.
            plan = plan.copy(lessons = upserts.filter { it.subjectID in live }, deletedLessons = deletes)
        }

        // Changes

        fun changes() {
            val answer = current.changes ?: return
            val known = knownLessons()
            val liveLessons = database.lessons.filter { !it.isDeleted }.mapTo(HashSet()) { it.id }
            plan.lessons.mapTo(liveLessons) { it.id }
            liveLessons -= plan.deletedLessons.toSet()
            val live = liveSubjects()
            val border = if (mode == Mode.refresh) frozenBefore else null
            val storedByID = byID(database.overrides)
            val all = previous?.changes?.items.orEmpty() + answer.items
            /**
             * The entity of a school change dated [on] (the date of the item in hand: the answer's for a write, the last answer's for a removal).
             * One the school moved away from a day now past is a new one (`…|again`): the past day keeps its own, frozen.
             */
            fun changeID(external: String, on: LocalDate): EntityID<ScheduleOverride> {
                var key = external
                while (true) {
                    val candidate: EntityID<ScheduleOverride> = id("change", key)
                    val stored = storedByID[candidate]
                    if (border == null || stored == null || stored.date >= border || stored.date == on) return candidate
                    key += "|again"
                }
            }
            fun lessonKey(item: SchoolChange): String? = item.lessonID?.let { "${item.date}|${lessonID(it, on = item.date, known)}" }
            // Every generation of a school change is the school's, never the user's own.
            val ours = HashSet<EntityID<ScheduleOverride>>()
            for (item in all) {
                var key = item.externalID
                while (true) {
                    val candidate: EntityID<ScheduleOverride> = id("change", key)
                    ours += candidate
                    if (candidate !in storedByID) break
                    key += "|again"
                }
            }
            val handLessons = HashSet<String>()
            val handDays = HashSet<LocalDate>()
            // Removed own changes ("date|lesson", "date|" for a day) → when each one lived (created … deleted).
            val removed = HashMap<String, MutableList<ClosedRange<HLCTimestamp>>>()
            // A change the user made wins over the school's on that lesson and day (only while it exists).
            for (item in database.overrides) {
                if (item.timetableID != timetableID || item.id in ours) continue
                val key = when (val change = item.change) {
                    is OverrideChange.CancelLesson -> "${item.date}|${change.lessonID}"
                    is OverrideChange.ModifyLesson -> "${item.date}|${change.lessonID}"
                    is OverrideChange.CancelDay -> "${item.date}|"
                    else -> continue
                }
                if (item.isDeleted) {
                    if (item.meta.createdAt <= item.meta.updatedAt) removed.getOrPut(key) { ArrayList() } += item.meta.createdAt..item.meta.updatedAt
                } else if (key.endsWith("|")) {
                    handDays += item.date
                } else {
                    handLessons += key
                }
            }
            // A school change tombstoned while an own change was on its lesson and day (this sync removed it) comes back once that
            // own change is gone: merged as new, also on a past day. One the user deleted before or after stays deleted.
            fun freed(item: SchoolChange): Boolean {
                val stored = storedByID[changeID(item.externalID, item.date)]?.takeIf { it.isDeleted } ?: return false
                return listOfNotNull("${item.date}|", lessonKey(item)).any { key -> removed[key]?.any { stored.meta.updatedAt in it } == true }
            }
            fun change(item: SchoolChange): OverrideChange? {
                val lessonID = item.lessonID?.let { lessonID(it, on = item.date, known) }
                val subjectID: EntityID<Subject>? = item.subjectID?.let { id("subject", it) }
                if (subjectID != null && subjectID !in live) return null
                val slot = slot(item.periodID, item.span, item.start, item.end)
                return when (item.kind) {
                    SchoolChange.Kind.cancel -> lessonID?.takeIf { it in liveLessons }?.let { OverrideChange.CancelLesson(it) }
                    SchoolChange.Kind.modify -> {
                        if (lessonID == null || lessonID !in liveLessons) return null
                        if (slot == null && (item.periodID != null || item.start != null || item.end != null)) return null
                        val patch = LessonPatch(subjectID, slot, item.room, item.building, item.teacher)
                        if (patch.isEmpty) null else OverrideChange.ModifyLesson(lessonID, patch)
                    }
                    SchoolChange.Kind.add ->
                        if (subjectID == null || slot == null) null
                        else OverrideChange.AddLesson(OneOffLesson(subjectID, slot, item.room, item.building, item.teacher))
                    SchoolChange.Kind.cancelDay -> OverrideChange.CancelDay(item.note)
                }
            }
            fun isBlocked(item: SchoolChange) = item.date in handDays || lessonKey(item)?.let { it in handLessons } == true
            // On a refresh a change dated before today that is already in the database on that day (seen before, here or on another device)
            // is left exactly as it is: never rewritten, brought back (unless freed) or removed. One never seen there is added late, so the
            // history stays complete (one the school moved there from a coming day moves with it). Of the last answer, only changes the
            // answer still reads (or from today on) may go.
            val currentPart = answer.copy(
                items = answer.items.filter { isUpcoming(it.date, border) || storedByID[changeID(it.externalID, it.date)]?.date != it.date || freed(it) },
            )
            val read = currentPart.items.mapTo(HashSet()) { it.externalID }
            val kept = currentPart.items.filter { !isBlocked(it) && change(it) != null }
            val freedIDs = kept.filter(::freed).mapTo(HashSet()) { it.externalID }
            val result = merge(
                "change",
                previous?.changes?.let { part ->
                    part.copy(items = part.items.filter { it.externalID !in freedIDs && (isUpcoming(it.date, border) || it.externalID in read) })
                },
                currentPart.copy(items = kept), SchoolChange::externalID, SchoolChange::date, database.overrides,
                make = { item, _ -> ScheduleOverride(changeID(item.externalID, item.date), created, timetableID, item.date, change(item)!!) },
                update = { old, new, override ->
                    val made = if (old != new) change(new) else null
                    if (made != null) override.copy(date = new.date, change = made) else override
                },
                resolve = { item, _ -> changeID(item.externalID, item.date) },
                departed = previous?.departed?.changes,
            )
            // Also a school change that is still in the answer gives way to an own one (another device may have written it after the
            // own change was made, or the own change is newer than this device's last answer). Never from a past day: there nothing is
            // removed (both stay; the resolver replays them in order). The stored one counts, not the answer's date: one the school moved from
            // a coming day onto the own change of a past day goes from the coming day.
            val deletes = LinkedHashSet(result.deletes)
            for (item in currentPart.items) {
                if (!isBlocked(item)) continue
                val stored = storedByID[changeID(item.externalID, item.date)] ?: continue
                if (!stored.isDeleted && isUpcoming(stored.date, border)) deletes += stored.id
            }
            count(SchoolSyncKind.changes, result.count.copy(removed = deletes.size))
            plan = plan.copy(overrides = result.upserts, deletedOverrides = deletes.toList())
        }

        // Grades, tasks, exams

        fun grades() {
            val live = liveSubjects()
            val result = merge(
                "grade", previous?.grades, current.grades, SchoolGrade::externalID, SchoolGrade::date, database.grades,
                make = { item, _ -> makeGrade(item, live) },
                update = { old, new, grade ->
                    grade.copy(
                        subjectID = if (old?.subjectID != new.subjectID || moves(grade.subjectID, new.subjectID, live)) subjectEntity(new.subjectID) else grade.subjectID,
                        title = if (old?.title != new.title) new.title else grade.title,
                        valueHundredths = if (old?.valueHundredths != new.valueHundredths) new.valueHundredths else grade.valueHundredths,
                        weightHundredths = if (old?.weightHundredths != new.weightHundredths) new.weightHundredths else grade.weightHundredths,
                        date = if (old?.date != new.date) new.date else grade.date,
                    )
                },
                // In a removal the grade may sit in another timetable: where it sits is no edit of the student, its other fields are.
                keep = { stored, item ->
                    isTouched(
                        stored,
                        if (!isRemoval) makeGrade(item, live)
                        else Grade(stored.id, stored.meta, stored.timetableID, stored.subjectID, item.title, item.valueHundredths, item.weightHundredths, item.date),
                    )
                },
                departed = previous?.departed?.grades,
            )
            count(SchoolSyncKind.grades, result.count)
            plan = plan.copy(grades = result.upserts.filter { it.subjectID in live }, deletedGrades = result.deletes)
        }

        private fun makeGrade(item: SchoolGrade, live: Set<EntityID<Subject>>): Grade? {
            val subjectID = subject(item.subjectID, live) ?: return null
            return Grade(id("grade", item.externalID), created, timetableID, subjectID, item.title, item.valueHundredths, item.weightHundredths, item.date)
        }

        private fun makeTask(item: SchoolTask, live: Set<EntityID<Subject>>) = TaskItem(
            id = id("task", item.externalID), meta = created, title = item.title, kind = item.kind, subjectID = subject(item.subjectID, live),
            timetableID = timetableID, due = item.due?.let { TaskDue.Date(it) }, notes = item.notes,
        )

        private fun makeExam(item: SchoolExam, live: Set<EntityID<Subject>>) = Exam(
            id = id("exam", item.externalID), meta = created, timetableID = timetableID, subjectID = subject(item.subjectID, live),
            title = item.title, kind = item.kind, date = item.date, notes = item.notes,
        )

        /**
         * True when the stored entity is not what the school's last answer made of it: the user ticked it, added notes, subtasks,
         * attachments, topics, a reminder, a link… Such an item stays when the school removes it.
         */
        private fun <E : SyncEntity> isTouched(stored: E, made: E?): Boolean = made == null || made.withMeta(stored.meta) != stored

        private fun subject(external: String?, live: Set<EntityID<Subject>>): EntityID<Subject>? =
            external?.let(::subjectEntity)?.takeIf { it in live }

        fun tasks() {
            val live = liveSubjects()
            val result = merge(
                "task", previous?.tasks, current.tasks, SchoolTask::externalID, SchoolTask::due, database.tasks,
                make = { item, _ -> makeTask(item, live) },
                update = { old, new, task ->
                    task.copy(
                        title = if (old?.title != new.title) new.title else task.title,
                        kind = if (old?.kind != new.kind) new.kind else task.kind,
                        subjectID = if (old == null || old.subjectID != new.subjectID || moves(task.subjectID, new.subjectID, live)) subject(new.subjectID, live)
                        else task.subjectID,
                        due = if (old == null || old.due != new.due) new.due?.let { TaskDue.Date(it) } else task.due,
                        notes = if (old == null || old.notes != new.notes) new.notes else task.notes,
                    )
                },
                keep = { stored, item ->
                    val made = makeTask(item, live)
                    isTouched(stored, if (isRemoval) made.copy(timetableID = stored.timetableID, subjectID = stored.subjectID) else made)
                },
                adopt = { task, item ->
                    if (match == null || task.timetableID != null) null else task.copy(timetableID = timetableID, subjectID = subject(item.subjectID, live))
                },
                departed = previous?.departed?.tasks,
            )
            count(SchoolSyncKind.tasks, result.count)
            plan = plan.copy(tasks = result.upserts, deletedTasks = result.deletes)
        }

        fun exams() {
            val live = liveSubjects()
            val result = merge(
                "exam", previous?.exams, current.exams, SchoolExam::externalID, SchoolExam::date, database.exams,
                make = { item, _ -> makeExam(item, live) },
                update = { old, new, exam ->
                    exam.copy(
                        title = if (old?.title != new.title) new.title else exam.title,
                        kind = if (old?.kind != new.kind) new.kind else exam.kind,
                        subjectID = if (old == null || old.subjectID != new.subjectID || moves(exam.subjectID, new.subjectID, live)) subject(new.subjectID, live)
                        else exam.subjectID,
                        date = if (old?.date != new.date) new.date else exam.date,
                        notes = if (old == null || old.notes != new.notes) new.notes else exam.notes,
                    )
                },
                keep = { stored, item ->
                    val made = makeExam(item, live)
                    isTouched(stored, if (isRemoval) made.copy(timetableID = stored.timetableID, subjectID = stored.subjectID) else made)
                },
                adopt = { exam, item ->
                    if (match == null || exam.timetableID != null) null else exam.copy(timetableID = timetableID, subjectID = subject(item.subjectID, live))
                },
                departed = previous?.departed?.exams,
            )
            count(SchoolSyncKind.exams, result.count)
            plan = plan.copy(exams = result.upserts, deletedExams = result.deletes)
        }

        /**
         * Credits per subject entity of [snapshot]: school subjects going to one subject add up (earned when all are); those without credits read
         * are left out.
         */
        private fun credits(snapshot: SchoolSnapshot?, target: (String) -> EntityID<Subject>): Map<EntityID<Subject>, SubjectCredits> {
            val sums = HashMap<EntityID<Subject>, SubjectCredits>()
            for (item in snapshot?.subjects.orEmpty().distinctBy { it.externalID }) {
                val credits = item.credits?.takeIf { it.hundredths in SubjectCredits.range } ?: continue
                sums.merge(target(item.externalID), credits) { old, new -> SubjectCredits(old.hundredths + new.hundredths, old.earned && new.earned) }
            }
            return sums.filterValues { it.hundredths in SubjectCredits.range }
        }

        private fun wrote(external: String): EntityID<Subject> = writtenTargets[external] ?: subjectEntity(external)

        /**
         * The credits of the subjects the school subjects go to (`SchoolSyncPlanner.credits`), also on the student's own subjects. The last answer
         * counts where it was written ([writtenTargets]), so a subject a school subject left (a corrected match) is cleared while it still holds
         * what the sync wrote, like all of them on a removal.
         */
        fun subjectCredits() {
            val school = if (isRemoval) emptyMap() else credits(current, ::subjectEntity)
            val written = credits(previous, ::wrote)
            // Old targets of school subjects still in this answer that no school subject goes to any more. (A blank or unread credits cell of a listed
            // subject changes nothing: one bad page must not shrink the total.)
            val left = current.subjects.mapTo(HashSet()) { wrote(it.externalID) } - current.subjects.mapTo(HashSet()) { subjectEntity(it.externalID) }
            val subjects = plan.subjects.toMutableList()
            var changed = 0
            for (target in (school.keys + written.keys).sorted()) {
                val planned = subjects.indexOfFirst { it.id == target }
                val subject = if (planned >= 0) subjects[planned] else database.subjects.firstOrNull { it.id == target } ?: continue
                if (subject.isDeleted || subject.timetableID != timetableID) continue
                val next = if (isRemoval || target in left) {
                    if (subject.credits == null || subject.credits != written[target]) continue else null
                } else {
                    credits(stored = subject.credits, written = written[target], school = school[target]) ?: continue
                }
                if (planned >= 0) {
                    subjects[planned] = subject.withCredits(next)
                } else {
                    subjects += subject.withCredits(next)
                    changed += 1
                }
            }
            plan = plan.copy(subjects = subjects)
            if (changed > 0) plan.counts[SchoolSyncKind.subjects].let { old ->
                count(SchoolSyncKind.subjects, (old ?: SchoolSyncCount()).run { copy(changed = this.changed + changed) })
            }
        }

        /**
         * Deletes subjects that left the school only when nothing live uses them after the plan (planned entities replace the stored
         * ones; absences count too).
         */
        fun unusedSubjects() {
            if (pendingSubjectDeletes.isEmpty()) return
            fun <E : SyncEntity> after(stored: List<E>, planned: List<E>, deleted: List<EntityID<E>>): List<E> {
                val byID = byID(stored)
                for (entity in planned) byID[entity.id] = entity
                for (id in deleted) byID.remove(id)
                return byID.values.filter { !it.isDeleted }
            }
            val used = HashSet<EntityID<Subject>>()
            after(database.lessons, plan.lessons, plan.deletedLessons).mapTo(used) { it.subjectID }
            after(database.grades, plan.grades, plan.deletedGrades).mapTo(used) { it.subjectID }
            after(database.tasks, plan.tasks, plan.deletedTasks).mapNotNullTo(used) { it.subjectID }
            after(database.exams, plan.exams, plan.deletedExams).mapNotNullTo(used) { it.subjectID }
            database.absences.filter { !it.isDeleted }.mapTo(used) { it.subjectID }
            for (item in after(database.overrides, plan.overrides, plan.deletedOverrides)) when (val change = item.change) {
                is OverrideChange.ModifyLesson -> change.patch.subjectID?.let { used += it }
                is OverrideChange.AddLesson -> used += change.lesson.subjectID
                else -> {}
            }
            val deleted = pendingSubjectDeletes.filter { it !in used }
            plan = plan.copy(deletedSubjects = deleted)
            count(SchoolSyncKind.subjects, plan.counts.getValue(SchoolSyncKind.subjects).copy(removed = deleted.size))
        }
    }
}

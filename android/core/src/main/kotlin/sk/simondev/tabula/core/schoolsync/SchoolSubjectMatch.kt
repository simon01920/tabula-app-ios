package sk.simondev.tabula.core.schoolsync

import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.sortedCanonically
import sk.simondev.tabula.core.support.trimSpaces

/**
 * Where the school's subjects go when grades, tasks and exams are synced into the user's own timetable (SCHOOL_SYNC §2). For each school subject,
 * in this order:
 * 1. the subject the connection kept from the last time or the student chose (`matches`), also a deleted one (it stays deleted), or the derived ID
 *    itself ("none of mine": a subject of its own, made when missing). When rule 2 finds the stored items on another subject of the student: right
 *    after the student picked (`corrected`) they move there ([movesFrom]), so a second phone then finds the chosen one too; otherwise the kept match
 *    gives way to rule 2, so two phones with different maps settle on where the items are instead of moving them back and forth;
 * 2. the subject the stored items of that school subject are on (the derived item IDs find them on a second phone or after a reinstall too, and
 *    keep the match when the user renames the subject or adds another of the same name);
 * 3. the subject the sync made for it earlier, while it is live (so a subject of the same name added later takes nothing over);
 * 4. the user's one live subject whose short name or name is the school's code ("Algebra (KX/ALG1)" too);
 * 5. the user's one live subject with the same name (case, accents, a trailing "(…)" and the short name ignored);
 * 6. else a subject of its own with the derived ID.
 *
 * Two candidates in 4 or 5 are no match. Deterministic: every device with the same data comes to the same result.
 */
internal class SchoolSubjectMatch(
    previous: SchoolSnapshot?, current: SchoolSnapshot, database: TabulaDatabase, timetableID: EntityID<Timetable>,
    matches: Map<String, EntityID<Subject>>, corrected: Set<String>,
) {
    /** Every school subject named in the last or the new answer → its subject. */
    val targets: Map<String, EntityID<Subject>>
    /** The derived IDs of those school subjects (the subjects the sync makes itself). */
    val derived: Set<EntityID<Subject>>
    /** A school subject whose items sit on another subject than the one the student chose: that subject (rule 2's winner). */
    val movesFrom: Map<String, EntityID<Subject>>
    /**
     * A live item of this connection, or a live subject it made that this run would use, is in another live timetable (a deleted timetable takes
     * nothing with it).
     */
    val isElsewhere: Boolean

    init {
        fun <E> id(kind: String, external: String): EntityID<E> = SchoolSyncPlanner.id(kind, external, current.source, current.scope)
        val snapshots = listOfNotNull(current, previous)
        val names = HashMap<String, SchoolSubject>()
        for (subject in snapshots.flatMap { it.subjects }) names.putIfAbsent(subject.externalID, subject)
        // Which stored item says which subject: grades, tasks, exams, tombstones too (they keep their subject).
        val votes = HashMap<String, HashMap<EntityID<Subject>, Int>>()
        val externals = HashSet(names.keys)
        var elsewhere = false
        val live = database.timetables.filter { !it.isDeleted }.mapTo(HashSet()) { it.id }
        fun note(external: String?, subject: EntityID<Subject>?, timetable: EntityID<Timetable>?, isDeleted: Boolean) {
            if (timetable == timetableID) {
                if (external != null && subject != null) votes.getOrPut(external) { HashMap() }.merge(subject, 1, Int::plus)
            } else if (!isDeleted && timetable != null && timetable in live) {
                elsewhere = true
            }
        }
        val grades = byID(database.grades)
        val tasks = byID(database.tasks)
        val exams = byID(database.exams)
        for (snapshot in snapshots) {
            for (item in snapshot.grades?.items.orEmpty()) {
                externals += item.subjectID
                grades[id<Grade>("grade", item.externalID)]?.let { note(item.subjectID, it.subjectID, it.timetableID, it.isDeleted) }
            }
            for (item in snapshot.tasks?.items.orEmpty()) {
                item.subjectID?.let { externals += it }
                tasks[id<TaskItem>("task", item.externalID)]?.let { note(item.subjectID, it.subjectID, it.timetableID, it.isDeleted) }
            }
            for (item in snapshot.exams?.items.orEmpty()) {
                item.subjectID?.let { externals += it }
                exams[id<Exam>("exam", item.externalID)]?.let { note(item.subjectID, it.subjectID, it.timetableID, it.isDeleted) }
            }
        }
        derived = externals.mapTo(HashSet()) { id("subject", it) }
        val own = byID(database.subjects.filter { it.timetableID == timetableID })
        val users = database.subjects.filter { it.timetableID == timetableID && !it.isDeleted && it.id !in derived }.map { it.id to keys(it) }
        fun only(keys: Set<String>): EntityID<Subject>? = users.filter { (_, own) -> own.any { it in keys } }.singleOrNull()?.first

        val targets = HashMap<String, EntityID<Subject>>()
        val movesFrom = HashMap<String, EntityID<Subject>>()
        for (external in externals.sortedCanonically()) {
            val made: EntityID<Subject> = id("subject", external)
            val winner = votes[external]?.entries?.filter { it.key in own && it.key !in derived }?.mostThenSmallest()
            val chosen = matches[external]
            if (chosen != null && (chosen == made || chosen in own) && (winner == null || winner == chosen || external in corrected)) {
                targets[external] = chosen
                if (winner != null && winner != chosen) movesFrom[external] = winner
            } else {
                targets[external] = winner ?: made.takeIf { own[it]?.isDeleted == false } ?: only(codeKeys(external)) ?: only(nameKeys(names[external])) ?: made
            }
        }
        this.targets = targets
        this.movesFrom = movesFrom
        // A subject the sync made in another live timetable counts only when this run would use it; an unused one is deleted.
        val used = targets.values.toSet()
        isElsewhere = elsewhere || database.subjects.any { it.id in used && it.id in derived && !it.isDeleted && it.timetableID != timetableID && it.timetableID in live }
    }

    companion object {
        /** The key counted most often, then the smallest ID. */
        fun <E> Collection<Map.Entry<EntityID<E>, Int>>.mostThenSmallest(): EntityID<E>? =
            minWithOrNull(compareByDescending<Map.Entry<EntityID<E>, Int>> { it.value }.thenBy { it.key })?.key

        /** A subject's folded name, the name without a trailing "(…)", its code in that bracket, its short name. */
        fun keys(subject: Subject): Set<String> = setOfNotNull(
            ImportText.fold(subject.name), stripped(subject.name), bracket(subject.name), subject.shortName?.let(ImportText::fold),
        ) - ""

        /** "code:KX/ALG1" → "kx/alg1". */
        fun codeKeys(external: String): Set<String> = if (external.startsWith("code:")) setOf(ImportText.fold(external.drop(5))) - "" else emptySet()

        fun nameKeys(subject: SchoolSubject?): Set<String> =
            if (subject == null) emptySet() else setOf(ImportText.fold(subject.name), stripped(subject.name), ImportText.fold(subject.shortName.orEmpty())) - ""

        /** "Algebra 1 (KX/ALG1)" → "algebra 1". */
        fun stripped(name: String): String {
            val text = name.trimSpaces()
            val open = text.lastIndexOf('(')
            return ImportText.fold(if (text.endsWith(")") && open > 0) text.substring(0, open) else text)
        }

        /** "Algebra 1 (KX/ALG1)" → "kx/alg1". */
        fun bracket(name: String): String? {
            val text = name.trimSpaces()
            val open = text.lastIndexOf('(')
            return if (text.endsWith(")") && open >= 0) ImportText.fold(text.substring(open + 1, text.length - 1)).ifEmpty { null } else null
        }
    }
}

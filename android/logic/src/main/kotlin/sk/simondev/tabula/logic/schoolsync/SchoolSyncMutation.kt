package sk.simondev.tabula.logic.schoolsync

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.trimBlank
import sk.simondev.tabula.logic.editors.TimetableManagement
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.MutationError

// Applying a school system's answer (docs/specs/SCHOOL_SYNC.md §2): one `DatabaseMutation`, so one undo, stamped and validated by
// `AppModel.apply` like every other change. The plan is made inside the step, against the database it is applied to.

/**
 * Syncs [current] into the connection's own timetable (`SchoolSyncPlanner.timetableID`). [replacing]: "into the current timetable" — the
 * synced timetable takes its place; grades, absences, homework and exams of the old one move to the subjects of the same name (ask first with
 * [schoolSyncReplaceImpact]), the rest goes as with "Delete Timetable" (the app writes a backup first). Replacing the synced timetable itself is a
 * plain refresh. A timetable this sync creates becomes active. [today]: removed lessons that already took place end yesterday. A suspicious
 * answer (without [confirmed]) or a deleted timetable throws [MutationError.SchoolSync]; a [replacing] timetable that no longer exists throws
 * [MutationError.NotFound].
 */
fun DatabaseMutation.Companion.applySchoolSync(
    previous: SchoolSnapshot?, current: SchoolSnapshot, replacing: EntityID<Timetable>? = null, confirmed: Boolean = false, today: LocalDate? = null,
) = DatabaseMutation(if (replacing == null) "school sync" else "school sync (replace)") { start, clock, now ->
    var database = start
    fun run(steps: List<DatabaseMutation>) { for (step in steps) database = step.step(database, clock, now) }

    val id = SchoolSyncPlanner.timetableID(current.source, current.scope)
    val replaced = replacing?.takeIf { it != id }?.let { old ->
        database.timetables.firstOrNull { it.id == old && !it.isDeleted } ?: throw MutationError.NotFound(EntityType.timetable, old.uuid)
    }
    val plan = try {
        SchoolSyncPlanner.plan(previous, current, database, id, confirmed, today)
    } catch (error: SchoolSyncError) {
        throw MutationError.SchoolSync(error)
    }
    val isNew = database.timetables.none { it.id == id && !it.isDeleted }
    var timetables = plan.timetables
    if (isNew && timetables.any { it.id == id }) {
        val sortIndex = replaced?.sortIndex ?: TimetableManagement.appendIndex(database).let { append -> run(append.steps); append.sortIndex }
        timetables = timetables.map { if (it.id == id) it.copy(sortIndex = sortIndex) else it }
    }
    run((timetables + plan.bellSchedules + plan.subjects + plan.lessons + plan.overrides + plan.grades + plan.tasks + plan.exams).map { upsert(it) })
    run(plan.deletedOverrides.map { delete(it) })
    // Lessons go with the changes that refer to them, and tasks lose their link (the existing delete rules).
    for (lesson in plan.deletedLessons) run(listOf(TimetableManagement.deleteLessonMutation(lesson, database)))
    // Grades, homework and tests the school removed keep no text in their tombstones (privacy: they may name a pupil's results); the same
    // stamp writes the cleared fields and the delete.
    val grades = database.grades.filter { it.id in plan.deletedGrades }.associateBy { it.id }
    val tasks = database.tasks.filter { it.id in plan.deletedTasks }.associateBy { it.id }
    val exams = database.exams.filter { it.id in plan.deletedExams }.associateBy { it.id }
    val cleared = plan.deletedGrades.mapNotNull { grades[it]?.copy(title = "") } +
        plan.deletedTasks.mapNotNull { tasks[it]?.copy(title = "", notes = null) } +
        plan.deletedExams.mapNotNull { exams[it]?.copy(title = "", notes = null, topics = emptyList()) }
    run(cleared.map { upsert(it.withMeta(it.meta.copy(isDeleted = true))) })
    run(plan.deletedSubjects.map { delete(it) })
    if (replaced != null) {
        run(SchoolSyncReplace.moves(from = replaced.id, to = id, database))
        run(listOfNotNull(TimetableManagement.deleteMutation(replaced.id, database)))
    }
    if (isNew || replaced != null) run(listOf(settings { it.copy(activeTimetableID = id) }))
    database
}

/**
 * Change Class (a new scope for the same pupil): first the old connection's grades, homework and tests go, as when the school removes them
 * (untouched ones with their texts; ones the user touched stay), then [current] is synced, in one change (one undo), so the same marks are
 * never imported twice under new IDs. An old timetable the user deleted is skipped. Only parts [current] reads are retired: the others
 * (not signed in, a parent account, a part switched off) stay.
 */
fun DatabaseMutation.Companion.applySchoolSync(
    previous: SchoolSnapshot?, current: SchoolSnapshot, retiring: SchoolSnapshot, replacing: EntityID<Timetable>? = null, confirmed: Boolean = false,
    today: LocalDate? = null,
): DatabaseMutation {
    val emptied = EduPageConnection.withoutSignedInParts(retiring).let {
        it.copy(grades = it.grades.takeIf { current.grades != null }, tasks = it.tasks.takeIf { current.tasks != null }, exams = it.exams.takeIf { current.exams != null })
    }
    val retire = applySchoolSync(retiring, emptied, confirmed = true, today = today)
    val sync = applySchoolSync(previous, current, replacing, confirmed, today)
    return DatabaseMutation(sync.label) { start, clock, now ->
        val database = try {
            retire.step(start, clock, now)
        } catch (error: MutationError.SchoolSync) {
            if (error.error != SchoolSyncError.TimetableDeleted) throw error
            start   // nothing left to retire
        }
        sync.step(database, clock, now)
    }
}

/**
 * Delete Lessons / Delete Data of a connection: [emptied] ("nothing there") synced over [previous], and every other lesson the school ever brought into
 * the timetable: one it changed or dropped on the way was only ended, and [previous] no longer knows it. Without a day, because a refresh never
 * removes the past. What the user made stays.
 * Known limit: a subject only such older lessons used stays.
 */
fun DatabaseMutation.Companion.deleteSchoolData(previous: SchoolSnapshot, emptied: SchoolSnapshot): DatabaseMutation {
    val sync = applySchoolSync(previous, emptied, confirmed = true)
    val timetable = SchoolSyncPlanner.timetableID(previous.source, previous.scope)
    return DatabaseMutation(sync.label) { start, clock, now ->
        sync.step(start, clock, now).let { synced ->
            schoolLessons(timetable, synced).fold(synced) { database, lesson -> TimetableManagement.deleteLessonMutation(lesson.id, database).step(database, clock, now) }
        }
    }
}

/** The lessons a school brought into [timetable], known by their derived IDs (UUID version 8); the user's own are random. */
private fun schoolLessons(timetable: EntityID<Timetable>, database: TabulaDatabase): List<Lesson> =
    database.lessons.filter { !it.isDeleted && it.timetableID == timetable && it.id.uuid.version() == 8 }

/**
 * The `previous` for connecting [current]: [known], when this phone or the reader recognised something. Else, when the timetable is still there but
 * everything of the school in it was deleted (Delete Data, then connected again), an empty answer: the planner then brings all of it back as new.
 * With null it would take the deleted lessons for the user's wish and leave the timetable empty.
 */
fun previousForConnecting(known: SchoolSnapshot?, current: SchoolSnapshot, database: TabulaDatabase?): SchoolSnapshot? {
    val id = SchoolSyncPlanner.timetableID(current.source, current.scope)
    if (known != null || database == null || database.timetables.none { it.id == id && !it.isDeleted } || schoolLessons(id, database).isNotEmpty()) return known
    return EduPageConnection.emptied(current)
}

data class SchoolSyncReplaceImpact(val grades: Int, val absences: Int)

/**
 * What replacing [replacing] with the timetable of [current] deletes: grades and absences of subjects that have no namesake in the school's
 * subjects (the others move). For the question before "into the current timetable".
 */
fun schoolSyncReplaceImpact(current: SchoolSnapshot, replacing: EntityID<Timetable>, database: TabulaDatabase): SchoolSyncReplaceImpact {
    val names = current.subjects.mapTo(HashSet()) { SchoolSyncReplace.key(it.name) }
    val lost = database.subjects.filter { !it.isDeleted && it.timetableID == replacing && SchoolSyncReplace.key(it.name) !in names }.mapTo(HashSet()) { it.id }
    return SchoolSyncReplaceImpact(
        grades = database.grades.count { !it.isDeleted && it.timetableID == replacing && it.subjectID in lost },
        absences = database.absences.count { !it.isDeleted && it.timetableID == replacing && it.subjectID in lost },
    )
}

/** Moving the user's records from a replaced timetable to the synced one, by subject name. */
internal object SchoolSyncReplace {
    /** Name comparison: case, accents and surrounding spaces do not matter. */
    fun key(name: String): String = ImportText.folding(name.trimBlank())

    fun moves(from: EntityID<Timetable>, to: EntityID<Timetable>, database: TabulaDatabase): List<DatabaseMutation> {
        val target = HashMap<String, EntityID<Subject>>()
        for (subject in database.subjects) if (!subject.isDeleted && subject.timetableID == to) target.putIfAbsent(key(subject.name), subject.id)
        val mapped = HashMap<EntityID<Subject>, EntityID<Subject>>()
        for (subject in database.subjects) {
            if (!subject.isDeleted && subject.timetableID == from) target[key(subject.name)]?.let { mapped[subject.id] = it }
        }
        fun moved(id: EntityID<Timetable>?) = if (id == from) to else id
        fun movedSubject(id: EntityID<Subject>?) = mapped[id] ?: id
        val grades = database.grades.filter { !it.isDeleted && it.timetableID == from }
            .mapNotNull { grade -> mapped[grade.subjectID]?.let { grade.copy(timetableID = to, subjectID = it) } }
        val absences = database.absences.filter { !it.isDeleted && it.timetableID == from }
            .mapNotNull { absence -> mapped[absence.subjectID]?.let { absence.copy(timetableID = to, subjectID = it) } }
        val tasks = database.tasks.filter { !it.isDeleted }.mapNotNull { task ->
            task.copy(timetableID = moved(task.timetableID), subjectID = movedSubject(task.subjectID)).takeIf { it != task }
        }
        val exams = database.exams.filter { !it.isDeleted }.mapNotNull { exam ->
            exam.copy(timetableID = moved(exam.timetableID), subjectID = movedSubject(exam.subjectID)).takeIf { it != exam }
        }
        return (grades + absences + tasks + exams).map { DatabaseMutation.upsert(it) }
    }
}

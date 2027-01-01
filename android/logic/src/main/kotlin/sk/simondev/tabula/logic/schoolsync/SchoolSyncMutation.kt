package sk.simondev.tabula.logic.schoolsync

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.JSONEncodable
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
    run(listOf(applying(plan.copy(timetables = timetables))))
    if (replaced != null) {
        run(SchoolSyncReplace.moves(from = replaced.id, to = id, database))
        run(listOfNotNull(TimetableManagement.deleteMutation(replaced.id, database)))
    }
    if (isNew || replaced != null) run(listOf(settings { it.copy(activeTimetableID = id) }))
    database
}

/**
 * Grades, homework and exams of a school that publishes no timetable, **into the user's own timetable** [into] (`SchoolSyncPlanner.planInto`): the
 * timetable itself is never written, the user's subjects are never changed or deleted. Plan first with the same arguments to get `subjectMatches` (keep
 * them with the connection) and `unmatchedSubjects` (let the student choose). [corrected]: the school subjects the student picked a subject for just now
 * (only that run moves their items away from another subject of the student). An answer with a timetable throws `SchoolSync(OwnTimetable)`; items in
 * another live timetable throw `ConnectedElsewhere` (ask `SchoolSyncPlanner.connectedTimetable` where), except for a removal.
 * [isConnecting]: see [forConnecting].
 * An own name (Swift: `applySchoolSync(…, into:)`), so that it is never mixed up with `replacing`, which deletes the student's timetable.
 */
fun DatabaseMutation.Companion.applySchoolSyncInto(
    into: EntityID<Timetable>, previous: SchoolSnapshot?, current: SchoolSnapshot, matches: Map<String, EntityID<Subject>> = emptyMap(), corrected: Set<String> = emptySet(),
    confirmed: Boolean = false, today: LocalDate? = null, isConnecting: Boolean = false,
) = DatabaseMutation("school sync (own timetable)") { database, clock, now ->
    val plan = try {
        SchoolSyncPlanner.planInto(into, previous, current, if (isConnecting) database.forConnecting(current) else database, matches, corrected, confirmed, today)
    } catch (error: SchoolSyncError) {
        throw MutationError.SchoolSync(error)
    }
    applying(plan).step(database, clock, now)
}

/** Upserts, then deletes: lessons with their changes, and removed grades, homework and exams with their texts cleared. */
private fun DatabaseMutation.Companion.applying(plan: SchoolSyncPlan) = DatabaseMutation("school sync") { start, clock, now ->
    var database = start
    fun run(steps: List<DatabaseMutation>) { for (step in steps) database = step.step(database, clock, now) }
    run((plan.timetables + plan.bellSchedules + plan.subjects + plan.lessons + plan.overrides + plan.grades + plan.tasks + plan.exams).map { upsert(it) })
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
 * Delete Lessons / Delete Data of a connection ([previous]: its last answer): everything the school ever brought goes, past weeks and what older answers
 * brought too; the user's own homework, lessons, absences and touched grades stay. A lesson with something of the user's on it follows the rule for a
 * lesson the school removes: it ends yesterday, so its past with the notes stays, and nothing of it stays in the coming weeks.
 * Known limit: a subject only an older answer named stays.
 */
fun DatabaseMutation.Companion.deleteSchoolData(previous: SchoolSnapshot, today: LocalDate): DatabaseMutation {
    // Lessons and changes are handled here: the planner knows only those of the last answer.
    val rest = applySchoolSync(previous, EduPageConnection.emptied(previous).copy(timetable = null, changes = null), confirmed = true)
    val timetable = SchoolSyncPlanner.timetableID(previous.source, previous.scope)
    return DatabaseMutation(rest.label) { start, clock, now ->
        var database = start
        fun run(steps: List<DatabaseMutation>) { for (step in steps) database = step.step(database, clock, now) }
        val lessons = schoolLessons(timetable, start)
        val kept = lessons.filter { isTouched(it, start) && it.days.start < today }
        val keptIDs = kept.mapTo(HashSet()) { it.id }
        run(TimetableManagement.lessonRemovalSteps(lessons.mapTo(HashSet()) { it.id } - keptIDs, start))
        run(kept.filter { it.days.end >= today }.map { upsert(it.copy(validity = LessonValidity.Range(LocalDateRange(it.days.start, today.adding(days = -1))))) })
        // Of the changes stay the user's own, and the school's where they are part of a past that stays.
        val gone = database.overrides.filter { item ->
            val isKeptLessons = TimetableManagement.refersToLesson(item.change, keptIDs)
            val isPast = item.date < today
            !item.isDeleted && item.timetableID == timetable &&
                if (item.id.isFromSchool) !(isPast && (isKeptLessons || kept.isNotEmpty() && item.change is OverrideChange.CancelDay)) else isKeptLessons && !isPast
        }
        run(gone.map { delete(it.id) })
        rest.step(database, clock, now)
    }
}

/** A school's entities have derived IDs (UUID version 8); what the user makes in the timetable has random ones. */
private val EntityID<*>.isFromSchool: Boolean get() = uuid.version() == 8

private fun schoolLessons(timetable: EntityID<Timetable>, database: TabulaDatabase): List<Lesson> =
    database.lessons.filter { !it.isDeleted && it.timetableID == timetable && it.id.isFromSchool }

/** Notes, a bring list, or an own change of one day. */
private fun isTouched(lesson: Lesson, database: TabulaDatabase): Boolean = !lesson.notes.isNullOrBlank() || lesson.bringList.isNotEmpty() ||
    database.overrides.any { !it.isDeleted && !it.id.isFromSchool && TimetableManagement.refersToLesson(it.change, setOf(lesson.id)) }

private val Lesson.days: LocalDateRange get() = (validity as? LessonValidity.Range)?.range ?: LocalDateRange(LocalDate.earliest, LocalDate.latest)

/**
 * The planner's `previous` for connecting [current]. [known]: what the reader of a calendar recognised in the database, else null.
 *
 * - The timetable is there, but no lesson of the school is left in it besides touched ones that ended (Delete, then connected again): an answer without
 *   lessons, so that all of them come back as new. What the user changed and kept (a grade with another weight) is taken as known and not written over.
 * - Else another phone keeps it connected, or the user removed the connection with Keep: [known] as it is, and a lesson deleted by hand stays deleted.
 */
fun previousForConnecting(known: SchoolSnapshot?, current: SchoolSnapshot, database: TabulaDatabase?, today: LocalDate): SchoolSnapshot? {
    fun id(kind: String, externalID: String) = SchoolSyncPlanner.id<Any>(kind, externalID, current.source, current.scope).uuid
    val timetable = SchoolSyncPlanner.timetableID(current.source, current.scope)
    if (database == null || database.timetables.none { it.id == timetable && !it.isDeleted }) return known
    if (schoolLessons(timetable, database).all { isTouched(it, database) && it.days.end < today }) {
        val live = listOf(database.subjects, database.overrides, database.grades, database.tasks, database.exams)
            .flatMapTo(HashSet()) { entities -> entities.filter { !it.isDeleted }.map { it.id.uuid } }
        fun <Item : JSONEncodable> kept(part: SchoolPart<Item>?, kind: String, externalID: (Item) -> String) =
            part?.copy(items = part.items.filter { id(kind, externalID(it)) in live })
        return current.copy(
            subjects = current.subjects.filter { id("subject", it.externalID) in live }, timetable = null, changes = kept(current.changes, "change") { it.externalID },
            grades = kept(current.grades, "grade") { it.externalID }, tasks = kept(current.tasks, "task") { it.externalID },
            exams = kept(current.exams, "exam") { it.externalID },
        )
    }
    return known
}

/**
 * The database for a calendar's reader (`CalendarLinkFeed.snapshot`, `MAISCalendar.snapshot`) on a phone that does not know the connection yet: lessons
 * deleted from the timetable of [scope] count as there. The reader then recognises them and the planner leaves them deleted; otherwise one the user deleted would come back as new.
 */
fun TabulaDatabase.forReader(scope: String, source: String = CalendarLinkConnection.source): TabulaDatabase {
    val timetable = SchoolSyncPlanner.timetableID(source, scope)
    return copy(lessons = lessons.map { if (it.isDeleted && it.timetableID == timetable) it.copy(meta = it.meta.copy(isDeleted = false)) else it })
}

/**
 * The database for connecting [current] into the student's own timetable on a phone without a last answer. After Sign Out with Delete its grades, exams and the
 * subjects the sync made are deleted rows: nothing of the connection is left but items the student had changed. Then those rows are not there, so that
 * everything comes back, into whichever timetable. When an item is left as the school has it, another phone keeps the connection (or Keep was chosen): what is
 * deleted was deleted by hand, and stays deleted. The same rule as [previousForConnecting].
 */
fun TabulaDatabase.forConnecting(current: SchoolSnapshot): TabulaDatabase {
    fun <E> id(kind: String, external: String): EntityID<E> = SchoolSyncPlanner.id(kind, external, current.source, current.scope)
    val made = current.subjects.mapTo(HashSet()) { id<Subject>("subject", it.externalID) }
    val marks = current.grades?.items.orEmpty().associateBy { id<Grade>("grade", it.externalID) }
    val dates = current.exams?.items.orEmpty().associateBy { id<Exam>("exam", it.externalID) }
    fun Grade.isSchools(item: SchoolGrade) = title == item.title && valueHundredths == item.valueHundredths && weightHundredths == item.weightHundredths && date == item.date
    fun Exam.isSchools(item: SchoolExam) = this == Exam(id, meta, timetableID, subjectID, item.title, item.kind, item.date, notes = item.notes)
    val isConnected = grades.any { !it.isDeleted && marks[it.id]?.let(it::isSchools) == true } || exams.any { !it.isDeleted && dates[it.id]?.let(it::isSchools) == true }
    return if (isConnected) this else copy(
        subjects = subjects.filter { !it.isDeleted || it.id !in made }, grades = grades.filter { !it.isDeleted || it.id !in marks },
        exams = exams.filter { !it.isDeleted || it.id !in dates },
    )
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

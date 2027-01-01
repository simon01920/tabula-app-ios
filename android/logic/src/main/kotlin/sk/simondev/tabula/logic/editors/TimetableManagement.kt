package sk.simondev.tabula.logic.editors

import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.BellScheduleTemplate
import sk.simondev.tabula.core.support.IDGenerator
import sk.simondev.tabula.core.support.next
import sk.simondev.tabula.logic.state.ActiveTimetable
import sk.simondev.tabula.logic.state.DatabaseMutation
import java.util.Locale

/** What deleting a timetable removes (shown in the confirmation). */
data class DeletionImpact(
    val lessons: Int = 0,
    val subjects: Int = 0,
    val bellSchedules: Int = 0,
    val terms: Int = 0,
    val breaks: Int = 0,
    val overrides: Int = 0,
    /** Recorded absences (deleted with the timetable). */
    val absences: Int = 0,
    /** Grades (deleted with the timetable). */
    val grades: Int = 0,
    /** Tasks and exams that keep existing but lose their link. */
    val linkedTasks: Int = 0,
    val linkedExams: Int = 0,
)

/** Whether a timetable may be deleted. */
enum class TimetableDeletionGuard {
    allowed,
    /** It is the only live timetable (the app would fall back to onboarding): refused. */
    lastRemaining,
    notFound,
}

/** How a new timetable gets its time structure. */
sealed interface NewTimetableStructure {
    /** Free-form lessons of [minutes] (no bell schedule). */
    data class FreeForm(val minutes: Int) : NewTimetableStructure
    /** A new bell schedule from a preset template. */
    data class Template(val template: BellScheduleTemplate, val scheduleName: String) : NewTimetableStructure
    /** A copy of the default bell schedule of another timetable. */
    data class CopyBellSchedule(val of: EntityID<Timetable>, val scheduleName: String) : NewTimetableStructure
}

/** A mutation that creates the timetable [timetableID]. */
data class NewTimetable(val mutation: DatabaseMutation, val timetableID: EntityID<Timetable>)

/** The live children of one timetable, for deleting it and for unlinking the tasks and exams that point into it. */
internal class TimetableScope(val timetableID: EntityID<Timetable>, database: TabulaDatabase) {
    val lessons = database.lessons.filter { !it.isDeleted && it.timetableID == timetableID }
    val subjects = database.subjects.filter { !it.isDeleted && it.timetableID == timetableID }
    val bellSchedules = database.bellSchedules.filter { !it.isDeleted && it.timetableID == timetableID }
    val terms = database.terms.filter { !it.isDeleted && it.timetableID == timetableID }
    val breaks = database.breaks.filter { !it.isDeleted && it.timetableID == timetableID }
    val overrides = database.overrides.filter { !it.isDeleted && it.timetableID == timetableID }
    /** Absences and grades only mean something inside their timetable, so they go with it; tasks and exams stay. */
    val absences = database.absences.filter { !it.isDeleted && it.timetableID == timetableID }
    val grades = database.grades.filter { !it.isDeleted && it.timetableID == timetableID }
    val children: List<SyncEntity> = lessons + subjects + bellSchedules + terms + breaks + overrides + absences + grades
    private val lessonIDs = lessons.mapTo(HashSet()) { it.id }
    private val subjectIDs = subjects.mapTo(HashSet()) { it.id }

    /** [task] without its links into this timetable, or null when it has none. */
    fun unlinked(task: TaskItem): TaskItem? = task.copy(
        timetableID = task.timetableID.takeIf { it != timetableID }, subjectID = task.subjectID.takeIf { it !in subjectIDs },
        linkedLesson = task.linkedLesson?.takeIf { it.lessonID !in lessonIDs },
    ).takeIf { it != task }

    /** [exam] without its links into this timetable, or null when it has none. */
    fun unlinked(exam: Exam): Exam? = exam.copy(
        timetableID = exam.timetableID.takeIf { it != timetableID }, subjectID = exam.subjectID.takeIf { it !in subjectIDs },
    ).takeIf { it != exam }
}

/**
 * Pure planning of the multi-entity changes behind the timetables manager and the subjects list. Every function returns ONE
 * [DatabaseMutation] (or null when a guard refuses), so the database never contains half of a change.
 *
 * Data-loss guard: the shell shows onboarding when no live timetable exists, so the LAST live timetable can never be deleted; the manager
 * offers "Reset timetable" (clear its lessons) instead.
 */
object TimetableManagement {
    // Queries

    /** Live timetables in display order. */
    fun live(database: TabulaDatabase): List<Timetable> = ActiveTimetable.ordered(database)

    /** May [id] be deleted? */
    fun deletionGuard(id: EntityID<Timetable>, database: TabulaDatabase): TimetableDeletionGuard = live(database).let { timetables ->
        if (timetables.none { it.id == id }) TimetableDeletionGuard.notFound
        else if (timetables.size == 1) TimetableDeletionGuard.lastRemaining else TimetableDeletionGuard.allowed
    }

    /** May another timetable be added with the entitlement [limit] (null = unlimited)? */
    fun canAdd(database: TabulaDatabase, limit: Int?): Boolean = limit == null || live(database).size < limit

    /** What deleting [of] removes. */
    fun impact(of: EntityID<Timetable>, database: TabulaDatabase): DeletionImpact {
        val scope = TimetableScope(of, database)
        return DeletionImpact(
            scope.lessons.size, scope.subjects.size, scope.bellSchedules.size, scope.terms.size, scope.breaks.size, scope.overrides.size,
            scope.absences.size, scope.grades.size, database.tasks.count { !it.isDeleted && scope.unlinked(it) != null },
            database.exams.count { !it.isDeleted && scope.unlinked(it) != null },
        )
    }

    data class ResetImpact(val lessons: Int, val changes: Int)

    /** How many lessons and lesson-level changes "Reset timetable" removes. */
    fun resetImpact(of: EntityID<Timetable>, database: TabulaDatabase): ResetImpact {
        val scope = TimetableScope(of, database)
        val lessonIDs = scope.lessons.map { it.id }.toSet()
        return ResetImpact(lessonIDs.size, scope.overrides.count { refersToLesson(it.change, lessonIDs) })
    }

    // Mutations

    /** Makes [id] the active timetable. */
    fun setActiveMutation(id: EntityID<Timetable>): DatabaseMutation = DatabaseMutation.settings { it.copy(activeTimetableID = id) }

    /**
     * Deletes [id] with everything that belongs to it. Null when the guard refuses. If it was the active timetable, another one becomes active
     * in the same batch.
     */
    fun deleteMutation(id: EntityID<Timetable>, database: TabulaDatabase): DatabaseMutation? {
        if (deletionGuard(id, database) != TimetableDeletionGuard.allowed) return null
        val scope = TimetableScope(id, database)
        return DatabaseMutation.batch(
            scope.children.map { DatabaseMutation.delete(it) } +
                database.tasks.filter { !it.isDeleted }.mapNotNull(scope::unlinked).map { DatabaseMutation.upsert(it) } +
                database.exams.filter { !it.isDeleted }.mapNotNull(scope::unlinked).map { DatabaseMutation.upsert(it) } +
                deletingTimetable(id, database),
            label = "delete timetable",
        )
    }

    /** Deletes the timetable itself and activates the next one when it was the active one. */
    internal fun deletingTimetable(id: EntityID<Timetable>, database: TabulaDatabase): List<DatabaseMutation> = listOfNotNull(
        DatabaseMutation.delete(id),
        if (database.settings.activeTimetableID == id) live(database).firstOrNull { it.id != id }?.let { setActiveMutation(it.id) } else null,
    )

    /** Removes every lesson of [id] and the changes that refer to them; subjects, bell schedules, terms and day-level changes stay. */
    fun resetMutation(id: EntityID<Timetable>, database: TabulaDatabase): DatabaseMutation {
        val lessonIDs = database.lessons.filter { !it.isDeleted && it.timetableID == id }.map { it.id }.toSet()
        return DatabaseMutation.batch(lessonRemovalSteps(lessonIDs, database), label = "reset timetable")
    }

    /** Re-orders the live timetables to [order] (IDs not named keep their relative position behind). */
    fun reorderMutation(order: List<EntityID<Timetable>>, database: TabulaDatabase): DatabaseMutation =
        DatabaseMutation.batch(reorderSteps(order, database), label = "reorder timetables")

    /** True when [reorderMutation] would change nothing (the UI then skips the apply). */
    fun reorderIsNoOp(order: List<EntityID<Timetable>>, database: TabulaDatabase): Boolean = reorderSteps(order, database).isEmpty()

    private fun reorderSteps(order: List<EntityID<Timetable>>, database: TabulaDatabase): List<DatabaseMutation> {
        val current = live(database)
        val named = order.mapNotNull { id -> current.firstOrNull { it.id == id } }
        return (named + current.filter { it.id !in order }).mapIndexedNotNull { index, timetable ->
            if (timetable.sortIndex == index) null else DatabaseMutation.upsert(timetable.copy(sortIndex = index))
        }
    }

    /** The `sortIndex` for a timetable appended at the end and the steps to run first. */
    data class AppendIndex(val sortIndex: Int, val steps: List<DatabaseMutation>)

    /** Normally `max + 1`; when that would overflow (a crafted backup) the live timetables are renumbered densely first. */
    fun appendIndex(database: TabulaDatabase): AppendIndex {
        val current = live(database)
        return SubjectOrder.appendedIndex(after = current.map { it.sortIndex })?.let { AppendIndex(it, emptyList()) }
            ?: AppendIndex(current.size, reorderSteps(current.map { it.id }, database))
    }

    /** A new, empty timetable. Presentation settings are taken from [like] when given. */
    fun addMutation(
        name: String, emoji: String?, structure: NewTimetableStructure, like: Timetable?, database: TabulaDatabase, ids: IDGenerator,
    ): NewTimetable {
        val newID: EntityID<Timetable> = ids.next()
        val (periods, scheduleName) = when (structure) {
            is NewTimetableStructure.FreeForm -> null to ""
            is NewTimetableStructure.Template -> structure.template.makePeriods(ids) to structure.scheduleName
            is NewTimetableStructure.CopyBellSchedule -> {
                val source = database.timetables.firstOrNull { it.id == structure.of }?.timeStructure as? TimeStructure.BellSchedule
                database.bellSchedules.firstOrNull { it.id == source?.defaultID && !it.isDeleted }
                    ?.periods?.map { it.copy(id = ids.next()) } to structure.scheduleName
            }
        }
        val schedule = periods?.let { BellSchedule(ids.next(), EditorEntities.placeholderMeta, newID, scheduleName, it) }
        val append = appendIndex(database)
        val timetable = Timetable(
            newID, EditorEntities.placeholderMeta, name, emoji, rotationWeekStart = like?.rotationWeekStart ?: Weekday.monday,
            timeStructure = if (schedule != null) TimeStructure.BellSchedule(schedule.id)
            else TimeStructure.FreeForm((structure as? NewTimetableStructure.FreeForm)?.minutes ?: 45),
            fieldVisibility = like?.fieldVisibility ?: FieldVisibility(), defaultView = like?.defaultView ?: TimetableViewKind.grid,
            density = like?.density ?: Density.comfortable, palettePackID = like?.palettePackID, sortIndex = append.sortIndex,
        )
        val steps = append.steps + listOfNotNull(schedule?.let { DatabaseMutation.upsert(it) }, DatabaseMutation.upsert(timetable))
        return NewTimetable(DatabaseMutation.batch(steps, label = "add timetable"), newID)
    }

    /**
     * A full copy of [id] (subjects, bell schedules, terms, lessons, day changes, breaks) under [name], put at the end of the list. Tasks and
     * exams are not copied. Null when [id] is not a live timetable.
     */
    fun duplicateMutation(id: EntityID<Timetable>, name: String, database: TabulaDatabase, ids: IDGenerator): NewTimetable? {
        val source = live(database).firstOrNull { it.id == id } ?: return null
        val scope = TimetableScope(id, database)
        val newID: EntityID<Timetable> = ids.next()
        val meta = EditorEntities.placeholderMeta
        /** Old → new IDs of everything copied; an ID that was not copied stays. */
        val copies = HashMap<EntityID<*>, EntityID<*>>()
        fun <E> copyID(of: EntityID<E>): EntityID<E> = @Suppress("UNCHECKED_CAST") (copies.getOrPut(of) { ids.next<E>() } as EntityID<E>)
        fun <E> mapped(old: EntityID<E>): EntityID<E> = @Suppress("UNCHECKED_CAST") (copies[old] as EntityID<E>? ?: old)
        fun slot(slot: LessonSlot): LessonSlot = if (slot is LessonSlot.Period) slot.copy(periodID = mapped(slot.periodID)) else slot

        val schedules = scope.bellSchedules.map { schedule ->
            schedule.copy(
                id = copyID(schedule.id), meta = meta, timetableID = newID, periods = schedule.periods.map { it.copy(id = copyID(it.id)) },
            )
        }
        val subjects = scope.subjects.map { it.copy(id = copyID(it.id), meta = meta, timetableID = newID) }
        val terms = scope.terms.map { it.copy(id = copyID(it.id), meta = meta, timetableID = newID) }
        val lessons = scope.lessons.map { lesson ->
            val validity = lesson.validity
            lesson.copy(
                id = copyID(lesson.id), meta = meta, timetableID = newID, subjectID = mapped(lesson.subjectID), slot = slot(lesson.slot),
                validity = if (validity is LessonValidity.Terms) LessonValidity.Terms(validity.termIDs.map { mapped(it) }.toSet()) else validity,
            )
        }
        val overrides = scope.overrides.map { item ->
            val change = when (val change = item.change) {
                is OverrideChange.CancelLesson -> OverrideChange.CancelLesson(mapped(change.lessonID))
                is OverrideChange.ModifyLesson -> OverrideChange.ModifyLesson(
                    mapped(change.lessonID),
                    change.patch.copy(subjectID = change.patch.subjectID?.let { mapped(it) }, slot = change.patch.slot?.let(::slot)),
                )
                is OverrideChange.AddLesson ->
                    OverrideChange.AddLesson(change.lesson.copy(subjectID = mapped(change.lesson.subjectID), slot = slot(change.lesson.slot)))
                is OverrideChange.UseBellSchedule -> OverrideChange.UseBellSchedule(mapped(change.bellScheduleID))
                is OverrideChange.CancelDay, is OverrideChange.FollowDay, is OverrideChange.Unknown -> change
            }
            item.copy(id = ids.next(), meta = meta, timetableID = newID, change = change)
        }
        val breaks = scope.breaks.map { it.copy(id = ids.next(), meta = meta, timetableID = newID) }
        val append = appendIndex(database)
        val structure = source.timeStructure
        val timetable = source.copy(
            id = newID, meta = meta, name = name, sortIndex = append.sortIndex,
            timeStructure = if (structure is TimeStructure.BellSchedule) {
                TimeStructure.BellSchedule(mapped(structure.defaultID), structure.perWeekday.mapValues { mapped(it.value) })
            } else structure,
        )
        val entities: List<SyncEntity> = schedules + subjects + terms + lessons + overrides + breaks + timetable
        return NewTimetable(
            DatabaseMutation.batch(append.steps + entities.map { DatabaseMutation.upsert(it) }, label = "duplicate timetable"), newID,
        )
    }

    // Lessons

    /** Deletes one lesson together with the day changes that refer to it; tasks lose their link to it. */
    fun deleteLessonMutation(id: EntityID<Lesson>, database: TabulaDatabase): DatabaseMutation =
        DatabaseMutation.batch(lessonRemovalSteps(setOf(id), database), label = "delete lesson")

    /** How many day changes deleting the lesson removes. */
    fun lessonChangeCount(id: EntityID<Lesson>, database: TabulaDatabase): Int =
        database.overrides.count { !it.isDeleted && refersToLesson(it.change, setOf(id)) }

    // Subjects

    /** Live subjects of [of] in display order. */
    fun subjects(of: EntityID<Timetable>, database: TabulaDatabase, locale: Locale): List<Subject> = SubjectOrder.live(database, of, locale)

    /**
     * Re-orders the live subjects of [timetableID] to [order] with dense indices (IDs not named keep their relative position behind). Only
     * subjects whose index changes are written. Null when the order is unchanged.
     */
    fun reorderSubjectsMutation(
        order: List<EntityID<Subject>>, timetableID: EntityID<Timetable>, database: TabulaDatabase, locale: Locale,
    ): DatabaseMutation? = SubjectOrder.reordered(order, database, timetableID, locale).ifEmpty { null }
        ?.let { changed -> DatabaseMutation.batch(changed.map { DatabaseMutation.upsert(it) }, label = "reorder subjects") }

    /**
     * Moves a subject one or more places within its timetable (the accessibility "Move up" / "Move down" actions). Null when the subject is
     * not live or cannot move that far.
     */
    fun moveSubjectMutation(id: EntityID<Subject>, by: Int, database: TabulaDatabase, locale: Locale): DatabaseMutation? {
        val timetableID = database.subjects.firstOrNull { it.id == id && !it.isDeleted }?.timetableID ?: return null
        val order = SubjectOrder.moving(id, by, subjects(timetableID, database, locale).map { it.id }) ?: return null
        return reorderSubjectsMutation(order, timetableID, database, locale)
    }

    /**
     * Saves a subject from the subject editor. A new one is added at the END of its timetable's list. For an existing one the stored
     * `sortIndex` is kept: a reorder made meanwhile is never overwritten by the editor's stale copy.
     */
    fun saveSubjectMutation(subject: Subject, database: TabulaDatabase, locale: Locale): DatabaseMutation {
        val stored = database.subjects.firstOrNull { it.id == subject.id }
        if (stored != null) return DatabaseMutation.upsert(subject.copy(sortIndex = stored.sortIndex))
        val plan = SubjectOrder.insertion(database, subject.timetableID, locale)
        return DatabaseMutation.batch(
            (plan.renumbered + subject.copy(sortIndex = plan.sortIndex)).map { DatabaseMutation.upsert(it) }, label = "add subject",
        )
    }

    /** [linkedItems]: tasks and exams that lose the link. */
    data class SubjectImpact(val lessons: Int, val changes: Int, val linkedItems: Int, val grades: Int)

    /** What deleting a subject removes: its lessons, the changes that refer to it and its grades; tasks and exams lose the link. */
    fun subjectImpact(of: EntityID<Subject>, database: TabulaDatabase): SubjectImpact {
        val lessonIDs = lessonIDs(of, database)
        return SubjectImpact(
            lessonIDs.size,
            database.overrides.count { !it.isDeleted && (refersToLesson(it.change, lessonIDs) || refersToSubject(it.change, of)) },
            database.tasks.count { !it.isDeleted && (it.subjectID == of || it.linkedLesson?.lessonID in lessonIDs) } +
                database.exams.count { !it.isDeleted && it.subjectID == of },
            database.grades.count { !it.isDeleted && it.subjectID == of },
        )
    }

    /** Deletes a subject together with its lessons, the changes that refer to it and its grades. */
    fun deleteSubjectMutation(id: EntityID<Subject>, database: TabulaDatabase): DatabaseMutation {
        val lessonIDs = lessonIDs(id, database)
        return DatabaseMutation.batch(
            lessonRemovalSteps(lessonIDs, database, clearingSubject = id) +
                database.overrides.filter { !it.isDeleted && refersToSubject(it.change, id) && !refersToLesson(it.change, lessonIDs) }
                    .map { DatabaseMutation.delete(it.id) } +
                database.exams.filter { !it.isDeleted && it.subjectID == id }.map { DatabaseMutation.upsert(it.copy(subjectID = null)) } +
                database.grades.filter { !it.isDeleted && it.subjectID == id }.map { DatabaseMutation.delete(it.id) } +
                DatabaseMutation.delete(id),
            label = "delete subject",
        )
    }

    // Internals

    private fun lessonIDs(of: EntityID<Subject>, database: TabulaDatabase): Set<EntityID<Lesson>> =
        database.lessons.filter { !it.isDeleted && it.subjectID == of }.map { it.id }.toSet()

    internal fun refersToLesson(change: OverrideChange, lessonIDs: Set<EntityID<Lesson>>): Boolean = when (change) {
        is OverrideChange.CancelLesson -> change.lessonID in lessonIDs
        is OverrideChange.ModifyLesson -> change.lessonID in lessonIDs
        else -> false
    }

    private fun refersToSubject(change: OverrideChange, id: EntityID<Subject>): Boolean = when (change) {
        is OverrideChange.ModifyLesson -> change.patch.subjectID == id
        is OverrideChange.AddLesson -> change.lesson.subjectID == id
        else -> false
    }

    /** Deletes lessons, the changes that refer to them and clears task links to them. */
    internal fun lessonRemovalSteps(
        lessonIDs: Set<EntityID<Lesson>>, database: TabulaDatabase, clearingSubject: EntityID<Subject>? = null,
    ): List<DatabaseMutation> =
        database.lessons.filter { !it.isDeleted && it.id in lessonIDs }.map { DatabaseMutation.delete(it.id) } +
            database.overrides.filter { !it.isDeleted && refersToLesson(it.change, lessonIDs) }.map { DatabaseMutation.delete(it.id) } +
            database.tasks.filter { !it.isDeleted }.mapNotNull { task ->
                task.copy(
                    linkedLesson = task.linkedLesson?.takeIf { it.lessonID !in lessonIDs },
                    subjectID = task.subjectID.takeIf { it == null || it != clearingSubject },
                ).takeIf { it != task }
            }.map { DatabaseMutation.upsert(it) }
}

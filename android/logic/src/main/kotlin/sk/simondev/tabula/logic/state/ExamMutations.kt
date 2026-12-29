package sk.simondev.tabula.logic.state

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.study.StudySession
import sk.simondev.tabula.logic.editors.EditorEntities
import sk.simondev.tabula.logic.exams.StudySessions

// Revision plans and exam deletion. The rules run inside the step, against the database the mutation is applied to, like `completeTask`.

/**
 * Replaces the open revision sessions of [examID] with [sessions]; finished ones stay. A session's ID comes from its slot
 * (`StudySession.taskID`), so the same plan made twice, or on two devices, is one plan. Unknown or deleted exam → [MutationError.NotFound].
 */
fun DatabaseMutation.Companion.setStudyPlan(examID: EntityID<Exam>, sessions: List<StudySession>) =
    DatabaseMutation("set study plan") { database, clock, now ->
        val exam = database.exams.firstOrNull { it.id == examID && !it.isDeleted } ?: throw MutationError.NotFound(EntityType.exam, examID.uuid)
        // A finished session keeps its ID even when the user moved it away from its slot.
        val finished = database.tasks.filter { !it.isDeleted && it.isCompleted }.map { it.id }.toSet()
        val planned = sessions.map { session ->
            val id = generateSequence(0) { it + 1 }.map { session.taskID(examID, attempt = it) }.first { it !in finished }
            session.task(id, EditorEntities.placeholderMeta, exam)
        }
        val kept = planned.map { it.id }.toSet()
        batch(StudySessions.open(examID, database).filter { it.id !in kept }.map { delete(it.id) } + planned.map { upsert(it) })
            .step(database, clock, now)
    }

/**
 * Creates or changes an exam and keeps its open revision sessions in step: an exam moved to an earlier date loses those on or after the new
 * date; the others get its new title, subject and timetable where they still had the old one (a title or subject the user changed by hand,
 * and a topic, stay).
 */
fun DatabaseMutation.Companion.saveExam(exam: Exam) = DatabaseMutation("save exam") { database, clock, now ->
    val old = database.exams.firstOrNull { it.id == exam.id && !it.isDeleted }
    val sessions = if (old == null) emptyList() else StudySessions.open(exam.id, database).mapNotNull { task ->
        val date = task.due?.date
        if (exam.date < old.date && date != null && date >= exam.date) return@mapNotNull delete(task.id)
        val edited = task.copy(
            title = if (task.title == old.title) exam.title else task.title,
            subjectID = if (task.subjectID == old.subjectID) exam.subjectID else task.subjectID,
            timetableID = if (task.timetableID == old.timetableID) exam.timetableID else task.timetableID,
        )
        if (edited == task) null else upsert(edited)
    }
    batch(listOf(upsert(exam)) + sessions).step(database, clock, now)
}

/** Deletes the exam and its open revision sessions. Finished sessions and grades stay and lose the link. */
fun DatabaseMutation.Companion.deleteExam(id: EntityID<Exam>) = DatabaseMutation("delete exam") { database, clock, now ->
    batch(
        database.tasks.filter { !it.isDeleted && it.examID == id }
            .map { if (it.kind == TaskKind.study && !it.isCompleted) delete(it.id) else upsert(it.copy(examID = null)) } +
            database.grades.filter { !it.isDeleted && it.examID == id }.map { upsert(it.copy(examID = null)) } + delete(id),
    ).step(database, clock, now)
}

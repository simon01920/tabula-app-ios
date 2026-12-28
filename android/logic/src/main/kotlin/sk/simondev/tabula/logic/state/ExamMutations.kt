package sk.simondev.tabula.logic.state

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.study.StudySession
import sk.simondev.tabula.logic.editors.EditorEntities
import sk.simondev.tabula.logic.exams.StudySessions
import java.util.UUID

// Revision plans and exam deletion. The rules run inside the step, against the database the mutation is applied to, like `completeTask`.

/** Replaces the open revision sessions of [examID] with [sessions]; finished ones stay. Unknown or deleted exam → [MutationError.NotFound]. */
fun DatabaseMutation.Companion.setStudyPlan(examID: EntityID<Exam>, sessions: List<StudySession>) =
    DatabaseMutation("set study plan") { database, clock, now ->
        val exam = database.exams.firstOrNull { it.id == examID && !it.isDeleted } ?: throw MutationError.NotFound(EntityType.exam, examID.uuid)
        batch(
            StudySessions.open(examID, database).map { delete(it.id) } +
                sessions.map { upsert(it.task(EntityID(UUID.randomUUID()), EditorEntities.placeholderMeta, exam)) },
        ).step(database, clock, now)
    }

/** Deletes the exam and its open revision sessions. Finished sessions and grades stay and lose the link. */
fun DatabaseMutation.Companion.deleteExam(id: EntityID<Exam>) = DatabaseMutation("delete exam") { database, clock, now ->
    batch(
        database.tasks.filter { !it.isDeleted && it.examID == id }
            .map { if (it.kind == TaskKind.study && !it.isCompleted) delete(it.id) else upsert(it.copy(examID = null)) } +
            database.grades.filter { !it.isDeleted && it.examID == id }.map { upsert(it.copy(examID = null)) } + delete(id),
    ).step(database, clock, now)
}

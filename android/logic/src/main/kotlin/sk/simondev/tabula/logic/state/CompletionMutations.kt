package sk.simondev.tabula.logic.state

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.logic.exams.StudySessions
import java.time.Instant

// Completing tasks and exams (editors and the notification "Mark done"), so the repeat rule is applied in exactly one place.
//
// DOMAIN_MODEL §3.9 caller rule: when a repeating task is completed, insert `nextOccurrence` only if NO task with that id exists, live
// or tombstoned (a tombstone means the user deleted that next occurrence). The check runs inside the step, against the database the
// mutation is applied to, so it cannot race with other edits.

/**
 * Marks the task completed and, for a repeating task, inserts its successor. Already completed → no change (a second "Mark done" from
 * another notification is harmless). Unknown or deleted task → [MutationError.NotFound].
 */
fun DatabaseMutation.Companion.completeTask(id: EntityID<TaskItem>, at: Instant) = DatabaseMutation("complete task") { database, clock, now ->
    val old = database.tasks.firstOrNull { it.id == id && !it.isDeleted } ?: throw MutationError.NotFound(EntityType.task, id.uuid)
    if (old.isCompleted) return@DatabaseMutation database
    val completed = upsert(old.copy(completedAt = at)).step(database, clock, now)
    // `meta` of the successor is replaced by the stamper (creation at the mutation timestamp).
    val next = old.nextOccurrence(createdAt = clock.last)
    if (next == null || completed.tasks.any { it.id == next.id }) completed else upsert(next).step(completed, clock, now)
}

/**
 * Marks the exam completed (already completed → no change; unknown/deleted → [MutationError.NotFound]). From the exam's day on its open
 * revision sessions are deleted; finished earlier, the plan stays, also for a later reopening.
 */
fun DatabaseMutation.Companion.completeExam(id: EntityID<Exam>, at: Instant) = DatabaseMutation("complete exam") { database, clock, now ->
    val old = database.exams.firstOrNull { it.id == id && !it.isDeleted } ?: throw MutationError.NotFound(EntityType.exam, id.uuid)
    if (old.isCompleted) return@DatabaseMutation database
    val completed = upsert(old.copy(completedAt = at)).step(database, clock, now)
    batch(StudySessions.obsoleteIDs(completed, now, of = id).map { delete(it) }).step(completed, clock, now)
}

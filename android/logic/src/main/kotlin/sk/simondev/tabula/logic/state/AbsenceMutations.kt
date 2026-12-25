package sk.simondev.tabula.logic.state

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Lesson
import sk.simondev.tabula.core.schedule.AbsenceCounter
import sk.simondev.tabula.core.schedule.AbsenceRecorder

// Marking missed lessons (docs/specs/ABSENCES.md). The rules (past occurrences only, not cancelled, idempotent) are checked inside
// the step against the database the mutation is applied to, like `completeTask`.

/**
 * Marks the occurrence of [lessonID] on [date] as missed. Already marked → no change. A future, cancelled or unscheduled occurrence, or a
 * deleted lesson → [MutationError.AbsenceRejected].
 */
fun DatabaseMutation.Companion.markAbsence(lessonID: EntityID<Lesson>, date: LocalDate, context: CalendarContext) =
    DatabaseMutation("mark absence") { database, clock, now ->
        val record = try {
            AbsenceRecorder.markedRecord(lessonID, date, database, context, now)
        } catch (error: AbsenceRecorder.Rejection) {
            throw MutationError.AbsenceRejected(error.reason)
        }
        if (record == null) database else upsert(record).step(database, clock, now)
    }

/** Clears the mark of the occurrence (a tombstone; marking again restores it). Not marked → no change. */
fun DatabaseMutation.Companion.clearAbsence(lessonID: EntityID<Lesson>, date: LocalDate) =
    DatabaseMutation("clear absence") { database, clock, now ->
        AbsenceRecorder.clearedRecordIDs(lessonID, date, database).fold(database) { current, id -> delete(id).step(current, clock, now) }
    }

/** Clears the mark when the occurrence is marked, else marks it (same rules as [markAbsence]). */
fun DatabaseMutation.Companion.toggleAbsence(lessonID: EntityID<Lesson>, date: LocalDate, context: CalendarContext) =
    DatabaseMutation("toggle absence") { database, clock, now ->
        val marked = AbsenceCounter.record(lessonID, date, database) != null
        (if (marked) clearAbsence(lessonID, date) else markAbsence(lessonID, date, context)).step(database, clock, now)
    }

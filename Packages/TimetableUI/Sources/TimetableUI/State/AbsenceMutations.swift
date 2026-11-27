// Marking missed lessons (docs/specs/ABSENCES.md). The rules (past occurrences only, not cancelled, idempotent) are
// checked inside the step against the database the mutation is applied to, like `completeTask`.
import Foundation
import TimetableCore

extension DatabaseMutation {
    /// Marks the occurrence of `lessonID` on `date` as missed. Already marked → no change. A future, cancelled or
    /// unscheduled occurrence, or a deleted lesson → `MutationError.absenceRejected`. `context`: the app's calendar
    /// context (the occurrence's start is compared with the mutation's `now`).
    public static func markAbsence(lessonID: Lesson.ID, date: LocalDate, context: CalendarContext) -> DatabaseMutation {
        DatabaseMutation(label: "mark absence") { database, clock, now in
            let record: Absence?
            do throws(AbsenceRecorder.Rejection) {
                record = try AbsenceRecorder.markedRecord(lessonID: lessonID, date: date, in: database,
                                                          context: context, now: now)
            } catch {
                throw MutationError.absenceRejected(error)
            }
            if let record { try DatabaseMutation.upsert(record).step(&database, &clock, now) }
        }
    }

    /// Clears the mark of the occurrence (a tombstone; marking again restores it). Not marked → no change.
    public static func clearAbsence(lessonID: Lesson.ID, date: LocalDate) -> DatabaseMutation {
        DatabaseMutation(label: "clear absence") { database, clock, now in
            if let id = AbsenceRecorder.clearedRecordID(lessonID: lessonID, date: date, in: database) {
                try DatabaseMutation.delete(id).step(&database, &clock, now)
            }
        }
    }

    /// Clears the mark when the occurrence is marked, else marks it (same rules as `markAbsence`).
    public static func toggleAbsence(lessonID: Lesson.ID, date: LocalDate, context: CalendarContext) -> DatabaseMutation {
        DatabaseMutation(label: "toggle absence") { database, clock, now in
            let marked = AbsenceCounter.record(lessonID: lessonID, date: date, in: database) != nil
            let next = marked ? clearAbsence(lessonID: lessonID, date: date)
                : markAbsence(lessonID: lessonID, date: date, context: context)
            try next.step(&database, &clock, now)
        }
    }
}

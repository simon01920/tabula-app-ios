// Revision plans and exam deletion (STUDENT_TOOLS §3, §5). The rules run inside the step, against the database the mutation is
// applied to, like `completeTask`.
import Foundation
import TimetableCore

extension DatabaseMutation {
    /// Replaces the open revision sessions of `examID` with `sessions`; finished ones stay. A session's ID comes from its slot
    /// (`StudySession.taskID`), so the same plan made twice, or on two devices, is one plan. Unknown or deleted exam →
    /// `MutationError.notFound`. An open session planned again keeps what the user added to it (`replanned`).
    public static func setStudyPlan(_ examID: Exam.ID, sessions: [StudySession]) -> DatabaseMutation {
        DatabaseMutation(label: "set study plan") { database, clock, now in
            guard let exam = database.exams.first(where: { $0.id == examID && !$0.isDeleted }) else {
                throw MutationError.notFound(.exam, examID.uuid)
            }
            // A finished session keeps its ID even when the user moved it away from its slot.
            let finished = Set(database.tasks.filter { !$0.isDeleted && $0.isCompleted }.map(\.id))
            let planned = sessions.map { session -> TaskItem in
                var attempt = 0
                while finished.contains(session.taskID(examID: examID, attempt: attempt)) { attempt += 1 }
                return session.task(id: session.taskID(examID: examID, attempt: attempt), meta: EditorEntities.placeholderMeta,
                                    exam: exam)
            }
            let kept = Set(planned.map(\.id))
            for task in StudySessions.tasks(of: examID, in: database) where !task.isCompleted && !kept.contains(task.id) {
                try DatabaseMutation.delete(task.id).step(&database, &clock, now)
            }
            for task in planned {
                let stored = database.tasks.first { $0.id == task.id && !$0.isDeleted }
                try DatabaseMutation.upsert(stored.map { replanned($0, as: task, exam: exam) } ?? task).step(&database, &clock, now)
            }
        }
    }

    /// `stored` with the date, length and topic of `planned`. Everything else stays: notes, subtasks, attachments, priority,
    /// subject, the reminder choice, and a title that is neither the exam's nor one of its topics (changed by hand).
    private static func replanned(_ stored: TaskItem, as planned: TaskItem, exam: Exam) -> TaskItem {
        var task = stored
        task.due = planned.due
        task.durationMinutes = planned.durationMinutes
        if stored.title == exam.title || EditorText.cleanedList(exam.topics).contains(stored.title) { task.title = planned.title }
        // The reminder at the start follows the new length.
        if stored.reminderOverride == stored.durationMinutes.map({ .studySession(minutes: $0) }) {
            task.reminderOverride = planned.reminderOverride
        }
        return task
    }

    /// Deletes the open sessions that have nothing left to revise for (`StudySessions.obsoleteIDs`): an exam finished early
    /// whose day has come. The app applies it after loading and on a new day. `nil` = nothing to do.
    public static func sessionCleanUp(in database: TabulaDatabase, now: Date) -> DatabaseMutation? {
        let ids = StudySessions.obsoleteIDs(in: database, now: now)
        return ids.isEmpty ? nil : .batch(ids.map { .delete($0) }, label: "clean up sessions")
    }

    /// Creates or changes an exam and keeps its open revision sessions in step: an exam moved to an earlier date loses those on
    /// or after the new date; the others get its new title, subject and timetable where they still had the old one (a title or
    /// subject the user changed by hand, and a topic, stay).
    public static func saveExam(_ exam: Exam) -> DatabaseMutation {
        DatabaseMutation(label: "save exam") { database, clock, now in
            let old = database.exams.first { $0.id == exam.id && !$0.isDeleted }
            try DatabaseMutation.upsert(exam).step(&database, &clock, now)
            guard let old else { return }
            for task in StudySessions.tasks(of: exam.id, in: database) where !task.isCompleted {
                if exam.date < old.date, let date = task.due?.date, date >= exam.date {
                    try DatabaseMutation.delete(task.id).step(&database, &clock, now)
                    continue
                }
                var edited = task
                if task.title == old.title { edited.title = exam.title }
                if task.subjectID == old.subjectID { edited.subjectID = exam.subjectID }
                if task.timetableID == old.timetableID { edited.timetableID = exam.timetableID }
                if edited != task { try DatabaseMutation.upsert(edited).step(&database, &clock, now) }
            }
        }
    }

    /// Deletes the exam and its open revision sessions. Finished sessions and grades stay and lose the link.
    public static func deleteExam(_ id: Exam.ID) -> DatabaseMutation {
        DatabaseMutation(label: "delete exam") { database, clock, now in
            for task in database.tasks where !task.isDeleted && task.examID == id {
                if task.kind == .study && !task.isCompleted {
                    try DatabaseMutation.delete(task.id).step(&database, &clock, now)
                } else {
                    var edited = task
                    edited.examID = nil
                    try DatabaseMutation.upsert(edited).step(&database, &clock, now)
                }
            }
            for grade in database.grades where !grade.isDeleted && grade.examID == id {
                var edited = grade
                edited.examID = nil
                try DatabaseMutation.upsert(edited).step(&database, &clock, now)
            }
            try DatabaseMutation.delete(id).step(&database, &clock, now)
        }
    }
}

// Revision plans and exam deletion (STUDENT_TOOLS §3, §5). The rules run inside the step, against the database the mutation is
// applied to, like `completeTask`.
import Foundation
import TimetableCore

extension DatabaseMutation {
    /// Replaces the open revision sessions of `examID` with `sessions`; finished ones stay. Unknown or deleted exam →
    /// `MutationError.notFound`.
    public static func setStudyPlan(_ examID: Exam.ID, sessions: [StudySession]) -> DatabaseMutation {
        DatabaseMutation(label: "set study plan") { database, clock, now in
            guard let exam = database.exams.first(where: { $0.id == examID && !$0.isDeleted }) else {
                throw MutationError.notFound(.exam, examID.uuid)
            }
            for task in StudySessions.tasks(of: examID, in: database) where !task.isCompleted {
                try DatabaseMutation.delete(task.id).step(&database, &clock, now)
            }
            for session in sessions {
                let task = session.task(id: TaskItem.ID(UUID()), meta: EditorEntities.placeholderMeta, exam: exam)
                try DatabaseMutation.upsert(task).step(&database, &clock, now)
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

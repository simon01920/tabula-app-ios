// Applying a school system's answer (docs/specs/SCHOOL_SYNC.md §2): one `DatabaseMutation`, so one undo, stamped and validated
// by `AppModel.apply` like every other change. The plan is made inside the step, against the database it is applied to.
import Foundation
import TimetableCore

extension DatabaseMutation {
    /// Syncs `current` into `timetableID` (default: the connection's own timetable, `SchoolSyncPlanner.timetableID`).
    /// `replacing`: "into the current timetable" — the synced timetable takes its place and the old one is deleted like
    /// "Delete Timetable" (the app writes a backup first). A timetable this sync creates becomes the active one.
    /// A suspicious answer (`confirmed == false`) or a deleted timetable throws `MutationError.schoolSync`; a `replacing`
    /// timetable that no longer exists throws `MutationError.notFound`.
    public static func applySchoolSync(previous: SchoolSnapshot?, current: SchoolSnapshot, timetableID: Timetable.ID? = nil,
                                       replacing: Timetable.ID? = nil, confirmed: Bool = false) -> DatabaseMutation {
        DatabaseMutation(label: replacing == nil ? "school sync" : "school sync (replace)") { database, clock, now in
            let id = timetableID ?? SchoolSyncPlanner.timetableID(source: current.source, scope: current.scope)
            let replaced = replacing.flatMap { old in database.timetables.first { $0.id == old && !$0.isDeleted } }
            if let replacing, replaced == nil { throw MutationError.notFound(.timetable, replacing.uuid) }
            var plan: SchoolSyncPlan
            do throws(SchoolSyncError) {
                plan = try SchoolSyncPlanner.plan(previous: previous, current: current, database: database, timetableID: id, confirmed: confirmed)
            } catch {
                throw MutationError.schoolSync(error)
            }
            let isNew = !database.timetables.contains { $0.id == id && !$0.isDeleted }
            if isNew, let index = plan.timetables.firstIndex(where: { $0.id == id }) {
                if let replaced {
                    plan.timetables[index].sortIndex = replaced.sortIndex
                } else {
                    let append = TimetableManagement.appendIndex(in: database)
                    for step in append.steps { try step.step(&database, &clock, now) }
                    plan.timetables[index].sortIndex = append.sortIndex
                }
            }
            var steps: [DatabaseMutation] = plan.timetables.map { .upsert($0) } + plan.bellSchedules.map { .upsert($0) }
            steps += plan.subjects.map { .upsert($0) } + plan.lessons.map { .upsert($0) } + plan.overrides.map { .upsert($0) }
            steps += plan.grades.map { .upsert($0) } + plan.tasks.map { .upsert($0) } + plan.exams.map { .upsert($0) }
            steps += plan.deletedOverrides.map { .delete($0) }
            for step in steps { try step.step(&database, &clock, now) }
            // Lessons go with the changes that refer to them, and tasks lose their link (the existing delete rules).
            for lesson in plan.deletedLessons {
                try TimetableManagement.deleteLessonMutation(lesson, in: database).step(&database, &clock, now)
            }
            // Grades, homework and tests the school removed keep no text in their tombstones (privacy: they may name a pupil's
            // results); the same stamp writes the cleared fields and the delete.
            var deletes: [DatabaseMutation] = []
            for id in plan.deletedGrades {
                guard var grade = database.grades.first(where: { $0.id == id }) else { continue }
                grade.title = ""
                grade.meta.isDeleted = true
                deletes.append(.upsert(grade))
            }
            for id in plan.deletedTasks {
                guard var task = database.tasks.first(where: { $0.id == id }) else { continue }
                task.title = ""
                task.notes = nil
                task.meta.isDeleted = true
                deletes.append(.upsert(task))
            }
            for id in plan.deletedExams {
                guard var exam = database.exams.first(where: { $0.id == id }) else { continue }
                exam.title = ""
                exam.notes = nil
                exam.topics = []
                exam.meta.isDeleted = true
                deletes.append(.upsert(exam))
            }
            deletes += plan.deletedSubjects.map { .delete($0) }
            for step in deletes { try step.step(&database, &clock, now) }
            if let replaced, let delete = TimetableManagement.deleteMutation(replaced.id, in: database) {
                try delete.step(&database, &clock, now)
            }
            if isNew || replaced != nil {
                try DatabaseMutation.settings { $0.activeTimetableID = id }.step(&database, &clock, now)
            }
        }
    }
}

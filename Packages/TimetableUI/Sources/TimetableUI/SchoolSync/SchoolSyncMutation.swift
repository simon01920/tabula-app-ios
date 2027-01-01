// Applying a school system's answer (docs/specs/SCHOOL_SYNC.md §2): one `DatabaseMutation`, so one undo, stamped and validated
// by `AppModel.apply` like every other change. The plan is made inside the step, against the database it is applied to.
import Foundation
import TimetableCore

extension DatabaseMutation {
    /// Syncs `current` into the connection's own timetable (`SchoolSyncPlanner.timetableID`). `replacing`: "into the current
    /// timetable" — the synced timetable takes its place; grades, absences, homework and exams of the old one move to the subjects
    /// of the same name (ask first with `schoolSyncReplaceImpact`), the rest goes as with "Delete Timetable" (the app writes a
    /// backup first). Replacing the synced timetable itself is a plain refresh. A timetable this sync creates becomes active.
    /// `today`: removed lessons that already took place end yesterday (`SchoolSyncPlanner.plan`).
    /// A suspicious answer (`confirmed == false`) or a deleted timetable throws `MutationError.schoolSync`; a `replacing`
    /// timetable that no longer exists throws `MutationError.notFound`.
    public static func applySchoolSync(previous: SchoolSnapshot?, current: SchoolSnapshot, replacing: Timetable.ID? = nil,
                                       confirmed: Bool = false, today: LocalDate? = nil) -> DatabaseMutation {
        DatabaseMutation(label: replacing == nil ? "school sync" : "school sync (replace)") { database, clock, now in
            let id = SchoolSyncPlanner.timetableID(source: current.source, scope: current.scope)
            let replacing = replacing == id ? nil : replacing
            let replaced = replacing.flatMap { old in database.timetables.first { $0.id == old && !$0.isDeleted } }
            if let replacing, replaced == nil { throw MutationError.notFound(.timetable, replacing.uuid) }
            var plan: SchoolSyncPlan
            do throws(SchoolSyncError) {
                plan = try SchoolSyncPlanner.plan(previous: previous, current: current, database: database, timetableID: id,
                                                  confirmed: confirmed, today: today)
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
            try apply(plan, to: &database, clock: &clock, now: now)
            if let replaced {
                for step in SchoolSyncReplace.moves(from: replaced.id, to: id, in: database) { try step.step(&database, &clock, now) }
                if let delete = TimetableManagement.deleteMutation(replaced.id, in: database) { try delete.step(&database, &clock, now) }
            }
            if isNew || replaced != nil {
                try DatabaseMutation.settings { $0.activeTimetableID = id }.step(&database, &clock, now)
            }
        }
    }

    /// Grades, homework and exams of a school that publishes no timetable, **into the user's own timetable** `into`
    /// (`SchoolSyncPlanner.plan(…, into:matches:)`): the timetable itself is never written, the user's subjects are never changed
    /// or deleted. Plan first with the same arguments to get `subjectMatches` (keep them with the connection) and
    /// `unmatchedSubjects` (let the student choose). `corrected`: the school subjects the student picked a subject for just now
    /// (only that run moves their items away from another subject of the student). An answer with a timetable throws
    /// `MutationError.schoolSync(.ownTimetable)`; items in another live timetable throw `.connectedElsewhere` (ask
    /// `SchoolSyncPlanner.connectedTimetable` where), except for a removal.
    public static func applySchoolSync(previous: SchoolSnapshot?, current: SchoolSnapshot, into own: Timetable.ID,
                                       matches: [String: Subject.ID] = [:], corrected: Set<String> = [], confirmed: Bool = false,
                                       today: LocalDate? = nil) -> DatabaseMutation {
        DatabaseMutation(label: "school sync (own timetable)") { database, clock, now in
            let plan: SchoolSyncPlan
            do throws(SchoolSyncError) {
                plan = try SchoolSyncPlanner.plan(previous: previous, current: current, database: database, into: own, matches: matches,
                                                  corrected: corrected, confirmed: confirmed, today: today)
            } catch {
                throw MutationError.schoolSync(error)
            }
            try apply(plan, to: &database, clock: &clock, now: now)
        }
    }

    /// Upserts, then deletes: lessons with their changes, and removed grades, homework and exams with their texts cleared.
    static func apply(_ plan: SchoolSyncPlan, to database: inout TabulaDatabase, clock: inout HybridLogicalClock, now: Date) throws {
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
    }

    /// Change Class (a new scope for the same pupil): first the old connection's grades, homework and tests go, as when the
    /// school removes them (untouched ones with their texts; ones the user touched stay), then `current` is synced, in one change
    /// (one undo), so the same marks are never imported twice under new IDs. An old timetable the user deleted is skipped.
    /// Only parts `current` reads are retired: the others (not signed in, a parent account, a part switched off) stay.
    public static func applySchoolSync(previous: SchoolSnapshot?, current: SchoolSnapshot, retiring old: SchoolSnapshot,
                                       replacing: Timetable.ID? = nil, confirmed: Bool = false, today: LocalDate? = nil) -> DatabaseMutation {
        var emptied = EduPageConnection.withoutSignedInParts(old)
        if current.grades == nil { emptied.grades = nil }
        if current.tasks == nil { emptied.tasks = nil }
        if current.exams == nil { emptied.exams = nil }
        let retire = applySchoolSync(previous: old, current: emptied, confirmed: true, today: today)
        let sync = applySchoolSync(previous: previous, current: current, replacing: replacing, confirmed: confirmed, today: today)
        return DatabaseMutation(label: sync.label) { database, clock, now in
            do {
                try retire.step(&database, &clock, now)
            } catch MutationError.schoolSync(.timetableDeleted) {
                // nothing left to retire
            }
            try sync.step(&database, &clock, now)
        }
    }

    /// What replacing `old` with the timetable of `current` deletes: grades and absences of subjects that have no namesake in the
    /// school's subjects (the others move). For the question before "into the current timetable".
    public static func schoolSyncReplaceImpact(_ current: SchoolSnapshot, replacing old: Timetable.ID,
                                               in database: TabulaDatabase) -> (grades: Int, absences: Int) {
        let names = Set(current.subjects.map { SchoolSyncReplace.key($0.name) })
        let lost = Set(database.subjects.filter { !$0.isDeleted && $0.timetableID == old && !names.contains(SchoolSyncReplace.key($0.name)) }
            .map(\.id))
        let grades = database.grades.filter { !$0.isDeleted && $0.timetableID == old && lost.contains($0.subjectID) }.count
        let absences = database.absences.filter { !$0.isDeleted && $0.timetableID == old && lost.contains($0.subjectID) }.count
        return (grades, absences)
    }
}

/// Moving the user's records from a replaced timetable to the synced one, by subject name.
enum SchoolSyncReplace {
    /// Name comparison: case, accents and surrounding spaces do not matter.
    static func key(_ name: String) -> String {
        name.trimmingCharacters(in: .whitespacesAndNewlines).folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
    }

    static func moves(from old: Timetable.ID, to new: Timetable.ID, in database: TabulaDatabase) -> [DatabaseMutation] {
        let target = Dictionary(database.subjects.filter { !$0.isDeleted && $0.timetableID == new }.map { (key($0.name), $0.id) },
                                uniquingKeysWith: { first, _ in first })
        var mapped: [Subject.ID: Subject.ID] = [:]
        for subject in database.subjects where !subject.isDeleted && subject.timetableID == old {
            if let match = target[key(subject.name)] { mapped[subject.id] = match }
        }
        var steps: [DatabaseMutation] = []
        for var grade in database.grades where !grade.isDeleted && grade.timetableID == old {
            guard let subject = mapped[grade.subjectID] else { continue }
            grade.timetableID = new
            grade.subjectID = subject
            steps.append(.upsert(grade))
        }
        for var absence in database.absences where !absence.isDeleted && absence.timetableID == old {
            guard let subject = mapped[absence.subjectID] else { continue }
            absence.timetableID = new
            absence.subjectID = subject
            steps.append(.upsert(absence))
        }
        for task in database.tasks where !task.isDeleted {
            var edited = task
            if task.timetableID == old { edited.timetableID = new }
            if let subject = task.subjectID.flatMap({ mapped[$0] }) { edited.subjectID = subject }
            if edited != task { steps.append(.upsert(edited)) }
        }
        for exam in database.exams where !exam.isDeleted {
            var edited = exam
            if exam.timetableID == old { edited.timetableID = new }
            if let subject = exam.subjectID.flatMap({ mapped[$0] }) { edited.subjectID = subject }
            if edited != exam { steps.append(.upsert(edited)) }
        }
        return steps
    }
}

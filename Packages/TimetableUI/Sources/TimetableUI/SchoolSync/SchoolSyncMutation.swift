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
        syncing(SchoolSyncPlanner.timetableID(source: current.source, scope: current.scope), replacing: replacing) { database, id in
            do throws(SchoolSyncError) {
                return try SchoolSyncPlanner.plan(previous: previous, current: current, database: database, timetableID: id,
                                                  confirmed: confirmed, today: today)
            } catch {
                throw MutationError.schoolSync(error)
            }
        }
    }

    /// The timetable `id` synced with the plan `make` gives for the database it is applied to (`nil`: nothing to write), with
    /// `replacing` as in `applySchoolSync(previous:current:replacing:confirmed:today:)`. Shared by every connector that brings a
    /// timetable of its own (ПС-Розклад plans through its own entry point).
    static func syncing(_ id: Timetable.ID, replacing: Timetable.ID?, label: String = "school sync",
                        plan make: @escaping @Sendable (TabulaDatabase, Timetable.ID) throws -> SchoolSyncPlan?) -> DatabaseMutation {
        DatabaseMutation(label: replacing == nil ? label : label + " (replace)") { database, clock, now in
            let replacing = replacing == id ? nil : replacing
            let replaced = replacing.flatMap { old in database.timetables.first { $0.id == old && !$0.isDeleted } }
            if let replacing, replaced == nil { throw MutationError.notFound(.timetable, replacing.uuid) }
            guard var plan = try make(database, id) else { return }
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
    /// `SchoolSyncPlanner.connectedTimetable` where), except for a removal. `connecting`: a connection just made
    /// (`TabulaDatabase.forConnecting`; plan with the same database).
    public static func applySchoolSync(previous: SchoolSnapshot?, current: SchoolSnapshot, into own: Timetable.ID,
                                       matches: [String: Subject.ID] = [:], corrected: Set<String> = [], connecting: Bool = false,
                                       confirmed: Bool = false, today: LocalDate? = nil) -> DatabaseMutation {
        DatabaseMutation(label: "school sync (own timetable)") { database, clock, now in
            let plan: SchoolSyncPlan
            do throws(SchoolSyncError) {
                plan = try SchoolSyncPlanner.plan(previous: previous, current: current,
                                                  database: connecting ? database.forConnecting(current) : database, into: own, matches: matches,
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

    /// Delete Lessons / Delete Data of a connection (EduPage, calendar links, MAIS; SCHOOL_SYNC §5; `previous`: its last
    /// answer): everything the school ever brought goes, past weeks and what older answers brought too. A lesson with something of
    /// the user's on it (a note, a bring list, the user's own change on a day) follows the rule for a lesson the school removes:
    /// it ends yesterday, so its past with the notes (and the school's past changes on it) stays; nothing of it stays in the
    /// coming weeks, the user's own future changes on it go too; not started yet, it goes. Homework, exams, absences, the user's
    /// own lessons and touched grades stay. A school's item is known by its derived ID (`SchoolSyncPlanner.id`, UUID version 8;
    /// the app's own are random). Known limit: a subject only an older answer named stays.
    public static func deleteSchoolData(previous: SchoolSnapshot, today: LocalDate) -> DatabaseMutation {
        // Lessons and changes are handled here (the planner knows only those of the last answer); the planner does the rest.
        var emptied = EduPageConnection.emptied(previous)
        emptied.timetable = nil
        emptied.changes = nil
        let rest = applySchoolSync(previous: previous, current: emptied, confirmed: true)
        let timetable = SchoolSyncPlanner.timetableID(source: previous.source, scope: previous.scope)
        return DatabaseMutation(label: rest.label) { database, clock, now in
            let start = database
            let lessons = SchoolSnapshot.schoolLessons(in: timetable, start)
            let kept = lessons.filter { SchoolSnapshot.isTouched($0, in: start) && SchoolSnapshot.days($0).start < today }
            let keptIDs = Set(kept.map(\.id))
            for lesson in lessons where !keptIDs.contains(lesson.id) {
                try TimetableManagement.deleteLessonMutation(lesson.id, in: database).step(&database, &clock, now)
            }
            for var lesson in kept where SchoolSnapshot.days(lesson).end >= today {
                lesson.validity = .range(LocalDateRange(start: SchoolSnapshot.days(lesson).start, end: today.adding(days: -1)))
                try DatabaseMutation.upsert(lesson).step(&database, &clock, now)
            }
            // Of the changes stay the user's own in the past of a kept lesson, and the school's where they are part of a past that stays.
            let gone = database.overrides.filter { item in
                guard !item.isDeleted, item.timetableID == timetable else { return false }
                let onKept = SchoolSnapshot.refers(item.change, to: keptIDs), isPast = item.date < today
                if SchoolSnapshot.isDerived(item.id.uuid) {
                    if case .cancelDay = item.change { return !(isPast && !kept.isEmpty) }
                    return !(isPast && onKept)
                }
                return onKept && !isPast
            }
            for item in gone { try DatabaseMutation.delete(item.id).step(&database, &clock, now) }
            try rest.step(&database, &clock, now)
        }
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

extension SchoolSnapshot {
    /// The lessons a school brought into `timetable`, known by their derived IDs (UUID version 8); the user's own are random.
    static func schoolLessons(in timetable: Timetable.ID, _ database: TabulaDatabase) -> [Lesson] {
        database.lessons.filter { !$0.isDeleted && $0.timetableID == timetable && isDerived($0.id.uuid) }
    }

    static func isDerived(_ id: UUID) -> Bool { id.uuid.6 >> 4 == 8 }

    /// Something of the user's is on a school's lesson: a note, a bring list, or the user's own change on a day (a cancellation,
    /// a move or another change; the school's changes have derived IDs).
    static func isTouched(_ lesson: Lesson, in database: TabulaDatabase) -> Bool {
        if !(lesson.notes ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !lesson.bringList.isEmpty { return true }
        return database.overrides.contains { !$0.isDeleted && !isDerived($0.id.uuid) && refers($0.change, to: [lesson.id]) }
    }

    static func refers(_ change: OverrideChange, to lessons: Set<Lesson.ID>) -> Bool {
        switch change {
        case .cancelLesson(let id), .modifyLesson(let id, _): lessons.contains(id)
        default: false
        }
    }

    /// The days a lesson is valid (always and terms: every day).
    static func days(_ lesson: Lesson) -> LocalDateRange {
        if case .range(let range) = lesson.validity { return range }
        return LocalDateRange(start: .earliest, end: .latest)
    }

    /// The `previous` of a connect sheet's Add (Bakaláři, EduPage, ПС-Розклад): `stored`, the connection's last applied snapshot,
    /// when it is of `current`'s scope and its timetable still exists; once the user deleted that timetable, none (the planner
    /// would refuse with `timetableDeleted`; Add makes it afresh); else the rule below without anything known.
    public static func previousForConnecting(stored: SchoolSnapshot?, current: SchoolSnapshot, database: TabulaDatabase?,
                                             today: LocalDate) -> SchoolSnapshot? {
        let timetable = SchoolSyncPlanner.timetableID(source: current.source, scope: current.scope)
        guard let stored, stored.source == current.source, stored.scope == current.scope else {
            return previousForConnecting(known: nil, current: current, database: database, today: today)
        }
        return database?.timetables.contains { $0.id == timetable && $0.isDeleted } == true ? nil : stored
    }

    /// The planner's `previous` for connecting `current` without a `previous` of this phone (`known`: what a calendar's reader
    /// recognised, else `nil`).
    /// - The timetable is there, but no school lesson is left in it that is untouched or still running (Delete, then connected
    ///   again; touched lessons Delete ended may remain): an answer without lessons, so that all of them come back as new. What
    ///   the user changed and kept (a grade with another weight, a subject) counts as known and is not written over.
    /// - Else another phone keeps it connected, or the user removed the connection with Keep: `known` as it is, so a lesson the
    ///   user deleted by hand stays deleted.
    public static func previousForConnecting(known: SchoolSnapshot?, current: SchoolSnapshot, database: TabulaDatabase?,
                                             today: LocalDate) -> SchoolSnapshot? {
        let timetable = SchoolSyncPlanner.timetableID(source: current.source, scope: current.scope)
        guard let database, database.timetables.contains(where: { $0.id == timetable && !$0.isDeleted }),
              schoolLessons(in: timetable, database).allSatisfy({ isTouched($0, in: database) && days($0).end < today }) else { return known }
        func uuid<E>(_ kind: String, _ externalID: String, _: E.Type) -> UUID {
            (SchoolSyncPlanner.id(kind, externalID, source: current.source, scope: current.scope) as EntityID<E>).uuid
        }
        var live = Set<UUID>()
        for item in database.subjects where !item.isDeleted { live.insert(item.id.uuid) }
        for item in database.overrides where !item.isDeleted { live.insert(item.id.uuid) }
        for item in database.grades where !item.isDeleted { live.insert(item.id.uuid) }
        for item in database.tasks where !item.isDeleted { live.insert(item.id.uuid) }
        for item in database.exams where !item.isDeleted { live.insert(item.id.uuid) }
        var result = current
        result.timetable = nil
        result.subjects = current.subjects.filter { live.contains(uuid("subject", $0.externalID, Subject.self)) }
        result.changes = current.changes.map { SchoolPart(items: $0.items.filter { live.contains(uuid("change", $0.externalID, ScheduleOverride.self)) },
                                                          range: $0.range, dates: $0.dates) }
        result.grades = current.grades.map { SchoolPart(items: $0.items.filter { live.contains(uuid("grade", $0.externalID, Grade.self)) },
                                                        range: $0.range, dates: $0.dates) }
        result.tasks = current.tasks.map { SchoolPart(items: $0.items.filter { live.contains(uuid("task", $0.externalID, TaskItem.self)) },
                                                      range: $0.range, dates: $0.dates) }
        result.exams = current.exams.map { SchoolPart(items: $0.items.filter { live.contains(uuid("exam", $0.externalID, Exam.self)) },
                                                      range: $0.range, dates: $0.dates) }
        return result
    }
}

extension TabulaDatabase {
    /// The database for connecting `current` into the student's own timetable without a last answer. After Sign Out with Delete
    /// its grades, exams and the subjects the sync made are deleted rows, and nothing of the connection is left but items the
    /// student changed: then those rows count as not there, so everything comes back. When an item is left as the school has it,
    /// another phone keeps the connection (or Keep was chosen): what is deleted was deleted by hand and stays deleted. The same
    /// rule as `SchoolSnapshot.previousForConnecting`.
    public func forConnecting(_ current: SchoolSnapshot) -> TabulaDatabase {
        func id<E>(_ kind: String, _ externalID: String) -> EntityID<E> {
            SchoolSyncPlanner.id(kind, externalID, source: current.source, scope: current.scope)
        }
        let made = Set(current.subjects.map { id("subject", $0.externalID) as Subject.ID })
        let marks = Dictionary((current.grades?.items ?? []).map { (id("grade", $0.externalID) as Grade.ID, $0) }, uniquingKeysWith: { first, _ in first })
        let dates = Dictionary((current.exams?.items ?? []).map { (id("exam", $0.externalID) as Exam.ID, $0) }, uniquingKeysWith: { first, _ in first })
        // Left as the school has it (wherever it sits).
        let isConnected = grades.contains { grade in
            guard !grade.isDeleted, let item = marks[grade.id] else { return false }
            return grade == Grade(id: grade.id, meta: grade.meta, timetableID: grade.timetableID, subjectID: grade.subjectID, title: item.title,
                                  valueHundredths: item.valueHundredths, weightHundredths: item.weightHundredths, date: item.date)
        } || exams.contains { exam in
            guard !exam.isDeleted, let item = dates[exam.id] else { return false }
            return exam == Exam(id: exam.id, meta: exam.meta, timetableID: exam.timetableID, subjectID: exam.subjectID, title: item.title,
                                kind: item.kind, date: item.date, notes: item.notes)
        }
        guard !isConnected else { return self }
        var copy = self
        copy.subjects.removeAll { $0.isDeleted && made.contains($0.id) }
        copy.grades.removeAll { $0.isDeleted && marks[$0.id] != nil }
        copy.exams.removeAll { $0.isDeleted && dates[$0.id] != nil }
        return copy
    }
}

extension DatabaseMutation {
    /// Add as New / Replace of a connect sheet (Bakaláři, ПС-Розклад): with `replacing`, the automatic copy of the database comes
    /// first, and `writeBackup()` failing stops everything (`nil`: nothing is replaced). Add writes no copy.
    public static func connecting(replacing: Timetable.ID?, writeBackup: () -> Bool, _ mutation: () -> DatabaseMutation) -> DatabaseMutation? {
        if replacing != nil, !writeBackup() { return nil }
        return mutation()
    }
}

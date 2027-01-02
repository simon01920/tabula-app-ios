import Foundation

/// Why a school answer is not applied.
public enum SchoolSyncError: String, Error, Hashable, Sendable, CaseIterable {
    /// Fewer than half of the last lessons, grades, tasks or exams, or more than half of them gone: the user must confirm before
    /// data goes away.
    case suspiciousAnswer
    /// The timetable has no lessons at all (first connect, or the school emptied it): confirm to apply it anyway.
    case noLessons
    /// The user deleted the timetable of this connection; nothing is brought back.
    case timetableDeleted
    /// The answer has a timetable or changes of its own: it cannot go into the user's own timetable (only grades, tasks, exams).
    case ownTimetable
    /// Grades, exams or subjects of this connection are in another timetable: move them first (no references across timetables).
    case connectedElsewhere

    public var l10nKey: String { "schoolSync.error." + rawValue }
}

/// What a sync changes, by kind, for the preview and the quiet notice.
public enum SchoolSyncKind: String, Hashable, Sendable, CaseIterable { case subjects, lessons, changes, grades, tasks, exams }

public struct SchoolSyncCount: Hashable, Sendable {
    public var added = 0, changed = 0, removed = 0
    /// Stored items back in the answer after this device's last one missed them, with a field the school has otherwise that
    /// was kept as stored (written since the sync made it: maybe by the student). Not a change: `isEmpty` ignores it.
    public var kept = 0

    public var isEmpty: Bool { added == 0 && changed == 0 && removed == 0 }
}

/// Entities to upsert (stamped by the caller) and IDs to delete, from `SchoolSyncPlanner.plan`.
public struct SchoolSyncPlan: Hashable, Sendable {
    public var timetables: [Timetable] = []
    public var bellSchedules: [BellSchedule] = []
    public var subjects: [Subject] = []
    public var lessons: [Lesson] = []
    public var overrides: [ScheduleOverride] = []
    public var grades: [Grade] = []
    public var tasks: [TaskItem] = []
    public var exams: [Exam] = []
    public var deletedSubjects: [Subject.ID] = []
    public var deletedLessons: [Lesson.ID] = []
    public var deletedOverrides: [ScheduleOverride.ID] = []
    public var deletedGrades: [Grade.ID] = []
    public var deletedTasks: [TaskItem.ID] = []
    public var deletedExams: [Exam.ID] = []
    public var counts: [SchoolSyncKind: SchoolSyncCount] = [:]
    /// Into the user's own timetable: school subject (external ID) → the user's subject it goes to. Keep it with the connection
    /// and pass it as `matches` next time, with the student's own choices added.
    public var subjectMatches: [String: Subject.ID] = [:]
    /// Into the user's own timetable: school subjects no subject of the user was found for; each got a subject of its own
    /// (`SchoolSyncPlanner.id("subject", externalID, …)`). The app lets the student choose one of theirs (into `matches`).
    public var unmatchedSubjects: [SchoolSubject] = []

    /// `true` when applying it would change nothing.
    public var isEmpty: Bool {
        timetables.isEmpty && bellSchedules.isEmpty && subjects.isEmpty && lessons.isEmpty && overrides.isEmpty && grades.isEmpty
            && tasks.isEmpty && exams.isEmpty && deletedSubjects.isEmpty && deletedLessons.isEmpty && deletedOverrides.isEmpty
            && deletedGrades.isEmpty && deletedTasks.isEmpty && deletedExams.isEmpty
    }
}

/// Snapshot + database → changes, as a three-way merge (docs/specs/SCHOOL_SYNC.md §2). Pure and deterministic.
///
/// - IDs are derived from source, scope, kind and external ID, so every device and every refresh names an item the same way.
/// - A field is written only when the school changed it (`previous` ≠ `current`) or the entity is new: what the user edited stays.
/// - An entity is deleted only when it was in `previous`, is gone from `current`, and its part (and date range) was read.
///   Subjects still used by something else, and finished tasks and exams, stay.
/// - A tombstone comes back only when the item is new at the school (not in `previous`): the user's deletion always stays.
/// - `previous == nil`: into a timetable that is missing or deleted, everything is written ("connect"); into a live one (another
///   device connected it), only entities that do not exist yet are created.
/// - A one-day change the user made by hand (cancel, modify on a lesson, or a cancelled day) wins over the school's on that lesson
///   and day.
public enum SchoolSyncPlanner {
    /// The ID of an item of `source`/`scope`.
    public static func id<E>(_ kind: String, _ externalID: String, source: String, scope: String) -> EntityID<E> {
        EntityID(DerivedUUID.make("tabula.school.v1|\(source)|\(scope)|\(kind)|\(externalID)"))
    }

    /// The timetable a connection syncs into when it is added as a new timetable.
    public static func timetableID(source: String, scope: String) -> Timetable.ID { id("timetable", "main", source: source, scope: scope) }

    /// `today`: lessons the school removed that already took place end the day before instead of being deleted, so past days,
    /// their absences and notes stay; `nil` deletes them.
    public static func plan(previous: SchoolSnapshot?, current: SchoolSnapshot, database: TabulaDatabase, timetableID: Timetable.ID,
                            confirmed: Bool = false, today: LocalDate? = nil) throws(SchoolSyncError) -> SchoolSyncPlan {
        let previous = previous.flatMap { $0.source == current.source && $0.scope == current.scope ? $0 : nil }
        if !confirmed { try check(previous: previous, current: current, today: today) }
        let stored = database.timetables.first { $0.id == timetableID }
        if previous != nil, stored?.isDeleted == true { throw .timetableDeleted }
        var run = Run(previous: previous, current: current, database: database, timetableID: timetableID, today: today,
                      mode: previous != nil ? .refresh : stored.map { $0.isDeleted } ?? true ? .connect : .attach)
        run.timetableAndBells(stored: stored)
        run.subjects()
        run.lessons()
        run.changes()
        run.grades()
        run.tasks()
        run.exams()
        run.unusedSubjects()
        run.subjectCredits()
        return run.plan
    }

    /// Grades, tasks and exams of a school that publishes no timetable, **into the user's own timetable** `own` (typed or from a
    /// photo). Only an answer without timetable and changes (`ownTimetable` otherwise): the timetable, its days, cycle, time
    /// structure and bells are never written. Each school subject goes to a subject of the user (`SchoolSubjectMatch`), whose
    /// name, colour, teacher and the rest stay the user's, and which the sync never deletes; an unmatched one gets a subject of
    /// its own, deleted again when nothing uses it. `matches`: the last plan's `subjectMatches` plus the student's choices.
    /// `corrected`: the school subjects (external IDs) the student picked a subject for just now; only in that run do their items
    /// move away from another subject of the student. Throws `connectedElsewhere` when this connection's items are in another
    /// live timetable (`connectedTimetable` names it), except for a removal (an answer with no subjects, grades, tasks and exams),
    /// which deletes them wherever they are.
    public static func plan(previous: SchoolSnapshot?, current: SchoolSnapshot, database: TabulaDatabase, into own: Timetable.ID,
                            matches: [String: Subject.ID] = [:], corrected: Set<String> = [], confirmed: Bool = false,
                            today: LocalDate? = nil) throws(SchoolSyncError) -> SchoolSyncPlan {
        guard current.timetable == nil, current.changes == nil else { throw .ownTimetable }
        guard database.timetables.contains(where: { $0.id == own && !$0.isDeleted }) else { throw .timetableDeleted }
        let previous = previous.flatMap { $0.source == current.source && $0.scope == current.scope ? $0 : nil }
        if !confirmed { try check(previous: previous, current: current) }
        // Rows left in a deleted timetable (the student deleted the one the connection went into) are not there: the plan makes
        // them again in `own` under the same IDs, which takes them over.
        var database = database
        let dead = Set(database.timetables.filter(\.isDeleted).map(\.id))
        if !dead.isEmpty {
            database.subjects.removeAll { dead.contains($0.timetableID) }
            database.grades.removeAll { dead.contains($0.timetableID) }
            database.tasks.removeAll { $0.timetableID.map(dead.contains) ?? false }
            database.exams.removeAll { $0.timetableID.map(dead.contains) ?? false }
        }
        let match = SchoolSubjectMatch(previous: previous, current: current, database: database, timetableID: own, matches: matches,
                                       corrected: corrected)
        let removal = current.subjects.isEmpty && (current.grades?.items.isEmpty ?? true) && (current.tasks?.items.isEmpty ?? true)
            && (current.exams?.items.isEmpty ?? true)
        // shortcut: until a "move to another timetable" step exists, a connection stays in the timetable its items are in.
        guard removal || !match.isElsewhere else { throw .connectedElsewhere }
        var run = Run(previous: previous, current: current, database: database, timetableID: own, today: today,
                      mode: previous != nil ? .refresh : .attach, match: match)
        run.isRemoval = removal
        run.addedAsNew = corrected.filter { matches[$0] != nil && matches[$0] == match.targets[$0] }   // ownSubjects checks it is the derived ID
        // Where the last answer went: the kept match, for a school subject the student corrected just now where its items are,
        // else what the rules give without the pick (the earlier pick of one without items is not known: RISKS #155).
        let before = corrected.isEmpty ? nil : SchoolSubjectMatch(previous: previous, current: current, database: database, timetableID: own,
                                                                  matches: matches.filter { !corrected.contains($0.key) })
        let inOwn = Set(database.subjects.filter { $0.timetableID == own }.map(\.id))
        for (external, target) in match.targets {
            run.writtenTargets[external] = corrected.contains(external) ? match.movesFrom[external] ?? before?.targets[external] ?? target
                : matches[external].flatMap { inOwn.contains($0) ? $0 : nil } ?? target
        }
        run.ownSubjects()
        run.grades()
        run.tasks()
        run.exams()
        run.unusedSubjects()
        run.subjectCredits()
        run.plan.subjectMatches = match.targets.filter { !match.derived.contains($0.value) || matches[$0.key] == $0.value }
        return run.plan
    }

    /// The live timetable holding this connection's live subjects, grades, tasks and exams (the most of them, then the smallest
    /// ID); `nil` when no live timetable holds any. After `connectedElsewhere`, or when the stored target is deleted, the app
    /// offers to keep syncing there.
    public static func connectedTimetable(previous: SchoolSnapshot?, current: SchoolSnapshot, database: TabulaDatabase) -> Timetable.ID? {
        let snapshots = [current] + (previous.map { [$0] } ?? [])
        func ids<E>(_ kind: String, _ externals: [String]) -> Set<EntityID<E>> {
            Set(externals.map { id(kind, $0, source: current.source, scope: current.scope) })
        }
        let grades: Set<Grade.ID> = ids("grade", snapshots.flatMap { $0.grades?.items.map(\.externalID) ?? [] })
        let tasks: Set<TaskItem.ID> = ids("task", snapshots.flatMap { $0.tasks?.items.map(\.externalID) ?? [] })
        let exams: Set<Exam.ID> = ids("exam", snapshots.flatMap { $0.exams?.items.map(\.externalID) ?? [] })
        var named: [String] = []
        for snapshot in snapshots {
            named += snapshot.subjects.map(\.externalID)
            named += snapshot.grades?.items.map(\.subjectID) ?? []
            named += snapshot.tasks?.items.compactMap(\.subjectID) ?? []
            named += snapshot.exams?.items.compactMap(\.subjectID) ?? []
        }
        let subjects: Set<Subject.ID> = ids("subject", named)
        let live = Set(database.timetables.filter { !$0.isDeleted }.map(\.id))
        var counts: [Timetable.ID: Int] = [:]
        func count(_ timetable: Timetable.ID?) {
            if let timetable, live.contains(timetable) { counts[timetable, default: 0] += 1 }
        }
        for item in database.subjects where !item.isDeleted && subjects.contains(item.id) { count(item.timetableID) }
        for item in database.grades where !item.isDeleted && grades.contains(item.id) { count(item.timetableID) }
        for item in database.tasks where !item.isDeleted && tasks.contains(item.id) { count(item.timetableID) }
        for item in database.exams where !item.isDeleted && exams.contains(item.id) { count(item.timetableID) }
        return counts.max { ($0.value, $1.key) < ($1.value, $0.key) }?.key
    }

    /// Throws when a part that was read lost much of what it had: fewer than half are left, or more than half are gone (a
    /// renumbering, an empty page, a broken answer). Only items inside the range that was read count, and no lesson of the frozen
    /// past (`today`, else the window start): a refresh does not read those.
    static func check(previous: SchoolSnapshot?, current: SchoolSnapshot, today: LocalDate? = nil) throws(SchoolSyncError) {
        func shrunk<Item>(_ old: [Item], _ new: [Item], _ key: (Item) -> String, inRange: (Item) -> Bool) -> Bool {
            let before = old.filter(inRange)
            guard !before.isEmpty else { return false }
            let now = Set(new.map(key))
            return new.filter(inRange).count * 2 < before.count || before.filter { !now.contains(key($0)) }.count * 2 > before.count
        }
        /// `least`: small lists change a lot by themselves (one homework done), so they are checked only from this many items.
        func part<Item>(_ old: SchoolPart<Item>?, _ new: SchoolPart<Item>?, _ key: (Item) -> String, _ date: (Item) -> LocalDate?,
                        least: Int) -> Bool {
            guard let old, let new, old.items.count >= least else { return false }
            return shrunk(old.items, new.items, key) { item in
                guard let day = date(item) else { return true }
                return (new.range?.contains(day) ?? true) && (new.dates?.contains(day) ?? true)
            }
        }
        if let lessons = current.timetable?.lessons {
            let window = current.timetable?.range
            let old = previous?.timetable?.lessons ?? []
            if lessons.isEmpty { throw old.isEmpty ? .noLessons : .suspiciousAnswer }
            if shrunk(old, lessons, \.externalID, inRange: { lesson in
                Run.upcoming(lesson.validity?.end, today ?? window?.start)
                    && window.map { range in lesson.validity.map { $0.overlaps(range) } ?? true } ?? true
            }) { throw .suspiciousAnswer }
        }
        if part(previous?.grades, current.grades, \.externalID, \.date, least: 3)
            || part(previous?.tasks, current.tasks, \.externalID, \.due, least: 5)
            || part(previous?.exams, current.exams, \.externalID, \.date, least: 5) { throw .suspiciousAnswer }
    }

    /// SCHOOL_SYNC §2, the one exception to "the sync never writes the student's subjects": their credits are filled while empty
    /// and updated while they still hold what the sync wrote (`written`, from the last answer); without a last answer with credits
    /// (a second phone, a reinstall) the same number counts as the sync's, so only "earned" follows the school. A value the student
    /// typed stays. `nil` = no change.
    static func credits(stored: SubjectCredits?, written: SubjectCredits?, school: SubjectCredits?) -> SubjectCredits?? {
        guard let school, stored != school else { return nil }
        guard stored == nil || stored == written || (written == nil && stored?.hundredths == school.hundredths) else { return nil }
        return .some(school)
    }

    private enum Mode { case connect, attach, refresh }

    private struct Run {
        let previous: SchoolSnapshot?
        let current: SchoolSnapshot
        let database: TabulaDatabase
        let timetableID: Timetable.ID
        let today: LocalDate?
        let mode: Mode
        /// Into the user's own timetable: where each school subject goes.
        var match: SchoolSubjectMatch?
        /// Into the own timetable, an answer with nothing in it: the subjects the sync made go from every live timetable.
        var isRemoval = false
        /// Into the own timetable: where each school subject went when the last answer was written (see `plan(…, into:)`).
        var writtenTargets: [String: Subject.ID] = [:]
        /// Into the own timetable: the school subjects the student picked "Add as New" for just now (their derived ID).
        var addedAsNew: Set<String> = []
        var plan = SchoolSyncPlan()

        /// The subject entity of a school subject.
        func subjectEntity(_ external: String) -> Subject.ID { match?.targets[external] ?? id("subject", external) }

        /// Into the own timetable: an item still on a subject the sync made, or on the one the student corrected away from, moves
        /// to the one it goes to now. Items the student moved one by one stay.
        func moves(_ stored: Subject.ID?, to external: String?) -> Bool {
            guard let match, let stored, let external else { return false }
            let target = subjectEntity(external)
            // Never onto a subject the student deleted (the item would point at a tombstone).
            return (match.derived.contains(stored) || match.movesFrom[external] == stored) && stored != target && liveSubjects.contains(target)
        }

        func id<E>(_ kind: String, _ externalID: String) -> EntityID<E> {
            SchoolSyncPlanner.id(kind, externalID, source: current.source, scope: current.scope)
        }

        var bellID: BellSchedule.ID { id("bellSchedule", "main") }

        /// Upserts for `current`, deletes for what left `previous`; `make` builds a new entity, `update` writes the fields the
        /// school changed (`old == nil`: all of them).
        func merge<Item, E: SyncEntity>(
            idKind: String, previous: SchoolPart<Item>?, current: SchoolPart<Item>?,
            externalID: (Item) -> String, date: (Item) -> LocalDate?, stored: [E], make: (Item, Int) -> E?,
            update: (Item?, Item, inout E) -> Void, keep: (E, Item) -> Bool = { _, _ in false },
            resolve: (Item, Bool) -> E.ID? = { _, _ in nil }, adopt: (inout E, Item) -> Bool = { _, _ in false },
            departed: [Item] = [], follows: Set<String> = []
        ) -> (upserts: [E], deletes: [E.ID], count: SchoolSyncCount) {
            guard let current else { return ([], [], SchoolSyncCount()) }
            let byID = Dictionary(stored.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
            let remembered = Dictionary(departed.map { (externalID($0), $0) }, uniquingKeysWith: { _, last in last })
            let old = Dictionary((previous?.items ?? []).map { (externalID($0), $0) }, uniquingKeysWith: { first, _ in first })
            var count = SchoolSyncCount()
            var upserts: [E] = [], deletes: [E.ID] = [], seen = Set<String>()
            for (index, item) in current.items.enumerated() where seen.insert(externalID(item)).inserted {
                let entityID: E.ID = resolve(item, old[externalID(item)] == nil) ?? id(idKind, externalID(item))
                guard let existing = byID[entityID] else {
                    if let made = make(item, index) { upserts.append(made); count.added += 1 }
                    continue
                }
                var edited = existing
                // A live item left without a timetable (its timetable was deleted) joins this one, in every mode.
                let adopted = !existing.isDeleted && adopt(&edited, item)
                if mode == .attach {
                    if adopted { upserts.append(edited); count.changed += 1 }
                    continue
                }
                // The last answer counts for this entity only when it names this entity (a change moved off a past day has one
                // generation per day): otherwise the entity was not in the last answer, and its tombstone is the sync's, not the user's.
                let before = old[externalID(item)].flatMap { (resolve($0, false) ?? id(idKind, externalID($0))) == entityID ? $0 : nil }
                if before == nil, mode == .refresh, !existing.isDeleted, let known = remembered[externalID(item)] {
                    // Left the answer and came back: merged against the school's last version of it, as if it were in `previous`.
                    update(known, item, &edited)
                } else if before == nil, mode == .refresh, !existing.isDeleted {
                    // Stored and live, but no record of it (another device wrote it, or a snapshot from before 2027-01-02): a field
                    // nobody wrote since the sync created it follows the school; one written since (by the student, or by a school
                    // change: not to be told apart) stays, and the item is counted as kept. `follows`: fields that follow anyway.
                    update(item, item, &edited)   // only what the student decided in this run (a corrected match)
                    var school = edited
                    update(nil, item, &school)
                    if Self.keepWritten(stored: existing, into: &edited, school: school, follows: follows) { count.kept += 1 }
                } else {
                    update(before, item, &edited)
                }
                if existing.isDeleted {
                    // In this device's last answer and deleted since: the user (or another device) deleted it, and that stays.
                    // Only an item new at the school (not in `previous`) comes back.
                    guard before == nil else { continue }
                    edited.meta.isDeleted = false
                    upserts.append(edited)
                    count.added += 1
                } else if edited != existing {
                    upserts.append(edited)
                    count.changed += 1
                }
            }
            for item in previous?.items ?? [] where !seen.contains(externalID(item)) {
                if let day = date(item), !(current.range?.contains(day) ?? true) || !(current.dates?.contains(day) ?? true) { continue }
                let entityID: E.ID = resolve(item, false) ?? id(idKind, externalID(item))
                guard let existing = byID[entityID], !existing.isDeleted, !keep(existing, item) else { continue }
                seen.insert(externalID(item))
                deletes.append(entityID)
                count.removed += 1
            }
            return (upserts, deletes, count)
        }

        /// Takes into `edited` each field `school` has differently from `stored` that nobody wrote since the entity was created
        /// (its field clock is still `createdAt`: the sync made it with the school's value), and the keys in `follows` (fields
        /// the planner keeps in step itself). `true` when a field the school has differently was kept as stored.
        static func keepWritten<E: SyncEntity>(stored: E, into edited: inout E, school: E, follows: Set<String>) -> Bool {
            guard var result = try? SyncJSON.object(edited), let had = try? SyncJSON.object(stored),
                  let wanted = try? SyncJSON.object(school) else { return false }
            var kept = false
            for key in Set(had.keys).union(wanted.keys) where key != "meta" && wanted[key] != had[key] && result[key] == had[key] {
                if follows.contains(key) || stored.meta.clock(for: key) == stored.meta.createdAt { result[key] = wanted[key] } else { kept = true }
            }
            guard let merged = try? SyncJSON.decode(result, as: E.self) else { return false }
            edited = merged
            return kept
        }

        // MARK: Timetable and bell schedule

        /// Bell schedule when there are periods, else free-form with the most common lesson length.
        static func structure(_ timetable: SchoolTimetable?, bell: BellSchedule.ID) -> TimeStructure {
            guard let timetable, !timetable.periods.isEmpty else {
                var lengths: [Int: Int] = [:]
                for lesson in timetable?.lessons ?? [] {
                    if let start = lesson.start, let end = lesson.end, start < end { lengths[start.minutes(to: end), default: 0] += 1 }
                }
                return .freeForm(defaultDurationMinutes: lengths.max { ($0.value, -$0.key) < ($1.value, -$1.key) }?.key ?? 45)
            }
            return .bellSchedule(defaultID: bell, perWeekday: [:])
        }

        mutating func timetableAndBells(stored: Timetable?) {
            let structure = Self.structure(current.timetable, bell: bellID)
            if let stored {
                if mode != .attach {
                    var edited = stored
                    let old = previous.map { ($0.timetable?.days, $0.timetable?.weekCycle, Self.structure($0.timetable, bell: bellID)) }
                    // No timetable read (exams or grades only): days, cycle and time structure stay as they are.
                    if let timetable = current.timetable {
                        if old?.0 != timetable.days { edited.enabledDays = timetable.days }
                        if old.map({ $0.1 != timetable.weekCycle }) ?? true { edited.rotation = rotation(timetable.weekCycle) }
                        if old.map({ $0.2 != structure }) ?? true { edited.timeStructure = structure }
                    }
                    if mode == .connect { edited.meta.isDeleted = false }
                    if edited != stored { plan.timetables.append(edited) }
                }
            } else {
                plan.timetables.append(Timetable(
                    id: timetableID, meta: .created(at: .zero), name: current.name,
                    enabledDays: current.timetable?.days ?? Weekday.workweek, rotation: rotation(current.timetable?.weekCycle),
                    timeStructure: structure, fieldVisibility: fields,
                    sortIndex: (database.timetables.filter { !$0.isDeleted }.map(\.sortIndex).max() ?? -1) + 1))
            }
            guard let periods = current.timetable?.periods, !periods.isEmpty else { return }
            let made = periods.map { Period(id: id("period", $0.externalID), label: $0.label, start: $0.start, end: $0.end) }
            if let bell = database.bellSchedules.first(where: { $0.id == bellID }) {
                guard mode != .attach else { return }
                var edited = bell
                if previous?.timetable?.periods != periods || mode == .connect { edited.periods = made }
                if bell.isDeleted && (edited != bell || previous?.timetable == nil) { edited.meta.isDeleted = false }
                if edited != bell { plan.bellSchedules.append(edited) }
            } else {
                plan.bellSchedules.append(BellSchedule(id: bellID, meta: .created(at: .zero), timetableID: timetableID,
                                                       name: current.name, periods: made))
            }
        }

        /// Room and teacher, plus building and lesson type when a lesson has them.
        var fields: FieldVisibility {
            let lessons = current.timetable?.lessons ?? []
            var fields: Set<LessonField> = [.room, .teacher]
            if lessons.contains(where: { $0.building != nil }) { fields.insert(.building) }
            if lessons.contains(where: { $0.lessonType != nil }) { fields.insert(.lessonType) }
            return FieldVisibility(fields)
        }

        func rotation(_ cycle: SchoolWeekCycle?) -> RotationScheme {
            guard let cycle else { return .none }
            return .weekCycle(WeekCycle(length: cycle.length, anchor: cycle.anchor, labels: cycle.labels))
        }

        // MARK: Subjects and lessons

        /// Subjects live after the plan (stored or planned).
        var liveSubjects: Set<Subject.ID> {
            Set(database.subjects.filter { !$0.isDeleted }.map(\.id)).union(plan.subjects.filter { !$0.isDeleted }.map(\.id))
                .subtracting(plan.deletedSubjects)
        }

        mutating func subjects() {
            let colors = PalettePack.classic.colors
            let result = merge(idKind: "subject", previous: previous.map { SchoolPart(items: $0.subjects) },
                               current: SchoolPart(items: current.subjects), externalID: \.externalID, date: { _ in nil },
                               stored: database.subjects, make: { item, index in
                let color = colors[index % colors.count]
                return Subject(id: id("subject", item.externalID), meta: .created(at: .zero), timetableID: timetableID, name: item.name,
                               shortName: item.shortName, color: color.value, colorName: .key(color.nameKey), sortIndex: index)
            }, update: { old, new, subject in
                if old?.name != new.name { subject.name = new.name }
                if old?.shortName != new.shortName || old == nil { subject.shortName = new.shortName }
            }, departed: previous?.departed?.subjects ?? [])
            plan.counts[.subjects] = result.count
            plan.subjects = result.upserts
            // Subjects are deleted at the end, only when nothing uses them any more.
            plan.deletedSubjects = []
            pendingSubjectDeletes = result.deletes
        }

        var pendingSubjectDeletes: [Subject.ID] = []

        /// Into the own timetable: a subject of its own for each school subject used now that goes to none of the user's; those
        /// the sync made earlier and that go elsewhere now, or are used and listed no more, are deleted when nothing uses them. The user's
        /// subjects are never written or deleted.
        mutating func ownSubjects() {
            guard let match else { return }
            let byID = Dictionary(database.subjects.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
            // A subject with credits counts as used (enrolled, or completed without a letter): the credit total needs it. One the
            // sync made stays while the school lists it (a blank credits cell once does not delete it).
            let used = Set((current.grades?.items.map(\.subjectID) ?? []) + (current.tasks?.items.compactMap(\.subjectID) ?? [])
                + (current.exams?.items.compactMap(\.subjectID) ?? [])
                + current.subjects.filter { $0.credits.map { SubjectCredits.range.contains($0.hundredths) } ?? false }.map(\.externalID)
                + current.subjects.filter { byID[id("subject", $0.externalID)].map { !$0.isDeleted } ?? false }.map(\.externalID))
            let old = Dictionary((previous?.subjects ?? []).map { ($0.externalID, $0) }, uniquingKeysWith: { first, _ in first })
            let remembered = Dictionary((previous?.departed?.subjects ?? []).map { ($0.externalID, $0) }, uniquingKeysWith: { _, last in last })
            let colors = PalettePack.classic.colors
            var count = SchoolSyncCount()
            var next = (database.subjects.filter { $0.timetableID == timetableID && !$0.isDeleted }.compactMap(\.sortIndex).max() ?? -1) + 1
            var seen = Set<String>()
            for item in current.subjects where used.contains(item.externalID) && seen.insert(item.externalID).inserted {
                let subjectID: Subject.ID = id("subject", item.externalID)
                guard match.targets[item.externalID] == subjectID else { continue }
                guard let stored = byID[subjectID] else {
                    plan.unmatchedSubjects.append(item)
                    let color = colors[LocalDate.floorMod(next, colors.count)]   // `next` already counts the added ones; a negative sortIndex is fine
                    plan.subjects.append(Subject(id: subjectID, meta: .created(at: .zero), timetableID: timetableID, name: item.name,
                                                 shortName: item.shortName, color: color.value, colorName: .key(color.nameKey), sortIndex: next))
                    next += 1
                    count.added += 1
                    continue
                }
                // Deleted (by the user, or by the sync after Skip): stays deleted, with its grades, and is not asked about again,
                // unless the student picked "Add as New" for it just now.
                let revive = stored.isDeleted && addedAsNew.contains(item.externalID)
                guard !stored.isDeleted || revive else { continue }
                plan.unmatchedSubjects.append(item)
                guard mode != .attach || revive else { continue }
                var edited = stored
                edited.meta.isDeleted = false
                // Like every returning item (SCHOOL_SYNC §2): against the last answer, else the remembered version, else per field.
                if let before = old[item.externalID] ?? remembered[item.externalID] {
                    if before.name != item.name { edited.name = item.name }
                    if before.shortName != item.shortName { edited.shortName = item.shortName }
                } else if !stored.isDeleted, mode == .refresh {
                    var school = edited
                    (school.name, school.shortName) = (item.name, item.shortName)
                    if Self.keepWritten(stored: stored, into: &edited, school: school, follows: []) { count.kept += 1 }
                }
                if edited != stored {
                    plan.subjects.append(edited)
                    count.changed += 1
                }
            }
            let kept = Set(plan.unmatchedSubjects.map { id("subject", $0.externalID) as Subject.ID })
            pendingSubjectDeletes = match.derived.subtracting(kept).filter { id in
                // In any live timetable (the rows of deleted ones are not in `database` here): unused, it goes (`unusedSubjects`).
                byID[id].map { !$0.isDeleted } ?? false
            }.sorted()
            count.removed = pendingSubjectDeletes.count
            plan.counts[.subjects] = count
        }

        /// A period slot or a time slot: exactly one form, else `nil`.
        func slot(_ periodID: String?, span: Int?, start: LocalTime?, end: LocalTime?) -> LessonSlot? {
            switch (periodID, start, end) {
            case let (period?, nil, nil): return .period(id("period", period), span: max(1, span ?? 1))
            case let (nil, start?, end?) where start < end: return .time(start: start, end: end)
            default: return nil
            }
        }

        /// Days before this are never removed or shortened by a refresh: `today`, else the start of a feed's window.
        var frozenBefore: LocalDate? { today ?? current.timetable?.range?.start }

        /// `false` for an item that ends (or falls) before `border`: on a refresh it lies in the frozen past.
        static func upcoming(_ end: LocalDate?, _ border: LocalDate?) -> Bool {
            guard let border, let end else { return true }
            return end >= border
        }

        /// The school's new dates for a lesson with the past frozen both ways: the days before `frozenBefore` stay exactly as the
        /// stored lesson had them, the days from then on follow the school.
        /// shortcut: one range per lesson, so when the school's run starts later than today the two parts are joined and the weeks
        /// between show the lesson; upgrade to a second entity for the past when a school is seen doing it.
        func keepingPast(_ stored: LessonValidity, _ new: LocalDateRange?) -> LessonValidity {
            let made: LessonValidity = new.map { .range($0) } ?? .always
            let all = LocalDateRange(start: .earliest, end: .latest)
            guard let border = frozenBefore else { return made }
            let had: LocalDateRange
            switch stored {
            case .range(let range): had = range
            case .always: had = all
            case .terms, .unknown: return made
            }
            let now = new ?? all
            let pastPart = had.start < border ? LocalDateRange(start: had.start, end: min(had.end, border.adding(days: -1))) : nil
            let futurePart = now.end >= border ? LocalDateRange(start: max(now.start, border), end: now.end) : nil
            let range: LocalDateRange
            switch (pastPart, futurePart) {
            case let (past?, future?): range = LocalDateRange(start: past.start, end: future.end)
            case let (past?, nil): range = past
            case let (nil, future?): range = future
            case (nil, nil): return made
            }
            return range == all ? .always : .range(range)
        }

        /// A lesson a refresh creates starts today at the earliest: the past is frozen (a new run must not show up twice next to
        /// the lesson that already covers those days). `nil` when it lies wholly before today.
        func refreshValidity(_ new: LocalDateRange?) -> LessonValidity? {
            guard mode == .refresh, let border = frozenBefore else { return new.map { .range($0) } ?? .always }
            let range = new ?? LocalDateRange(start: .earliest, end: .latest)
            guard range.end >= border else { return nil }
            return .range(LocalDateRange(start: max(range.start, border), end: range.end))
        }

        func slot(_ lesson: SchoolLesson) -> LessonSlot? { slot(lesson.periodID, span: lesson.span, start: lesson.start, end: lesson.end) }

        /// The lesson entity of an external ID. A lesson this sync ended in the past (frozen) that the school brings back later is
        /// a new generation ("|again"), so its past days stay as they were and the new run does not join them across a gap.
        func lessonID(_ external: String, revive: Bool, in known: [Lesson.ID: Lesson], force: Bool = false) -> Lesson.ID {
            var key = external
            var candidate: Lesson.ID = id("lesson", key)
            while let stored = known[candidate] {
                let next: Lesson.ID = id("lesson", key + "|again")
                if known[next] != nil {
                    key += "|again"
                    candidate = next
                    continue
                }
                if force { return next }
                if revive, mode == .refresh, let border = frozenBefore, case .range(let range) = stored.validity, range.end < border {
                    return next
                }
                break
            }
            return candidate
        }

        /// The generation of lesson `external` that runs on `date` (a change of a past day belongs to the lesson of that day), else
        /// the newest one.
        func lessonID(_ external: String, on date: LocalDate, in known: [Lesson.ID: Lesson]) -> Lesson.ID {
            var key = external
            var candidate: Lesson.ID = id("lesson", key)
            while let lesson = known[candidate] {
                guard case .range(let range) = lesson.validity, !range.contains(date) else { return candidate }
                key += "|again"
                candidate = id("lesson", key)
            }
            return lessonID(external, revive: false, in: known)
        }

        var knownLessons: [Lesson.ID: Lesson] {
            var known = Dictionary(database.lessons.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
            for lesson in plan.lessons { known[lesson.id] = lesson }
            return known
        }

        /// Lessons whose new dates cannot join the stored lesson's past without filling days in between (4–25 January, back from
        /// 15 February): they get a new generation, and the stored lesson ends yesterday at the latest.
        func gaps(_ stored: [Lesson.ID: Lesson]) -> (external: Set<String>, endings: [Lesson]) {
            guard mode == .refresh, let border = frozenBefore else { return ([], []) }
            let old = Dictionary((previous?.timetable?.lessons ?? []).map { ($0.externalID, $0) }, uniquingKeysWith: { first, _ in first })
            let all = LocalDateRange(start: .earliest, end: .latest)
            var external = Set<String>(), endings: [Lesson] = []
            for item in current.timetable?.lessons ?? [] where old[item.externalID]?.validity != item.validity || old[item.externalID] == nil {
                guard var lesson = stored[lessonID(item.externalID, revive: false, in: stored)], !lesson.isDeleted else { continue }
                let had: LocalDateRange
                switch lesson.validity {
                case .range(let range): had = range
                case .always: had = all
                case .terms, .unknown: continue
                }
                let now = item.validity ?? all
                guard had.start < border, now.end >= border else { continue }
                // Joined only when the school's dates go on at the lesson's next turn after its last stored day: anything else would
                // fill days in between (past ones that are frozen, or future ones the school left out).
                let pastEnd = min(had.end, border.adding(days: -1))
                let length = current.timetable?.weekCycle?.length ?? 2
                let step = item.cycleWeeks.map { $0.count == 1 ? 7 * length : 7 } ?? 7
                let last = pastEnd.adding(days: -LocalDate.floorMod(pastEnd.weekday.rawValue - item.weekday.rawValue, 7))
                guard max(now.start, border) > last.adding(days: step) else { continue }
                external.insert(item.externalID)
                if had.end > pastEnd {
                    lesson.validity = .range(LocalDateRange(start: had.start, end: pastEnd))
                    endings.append(lesson)
                }
            }
            return (external, endings)
        }

        mutating func lessons() {
            let live = liveSubjects
            let stored = knownLessons
            let gapped = gaps(stored)
            // On a refresh a lesson that lies wholly before today takes no part, on both sides: the past is frozen, so it is
            // neither added, rewritten nor removed (and gives its notes to nobody). One the school moves into the future now is read.
            let border = mode == .refresh ? frozenBefore : nil
            let readable = current.timetable.map { SchoolPart(items: $0.lessons.filter { Self.upcoming($0.validity?.end, border) }) }
            let read = Set(readable?.items.map(\.externalID) ?? [])
            let before = previous?.timetable.map { timetable in
                SchoolPart(items: timetable.lessons.filter { Self.upcoming($0.validity?.end, border) || read.contains($0.externalID) })
            }
            let result = merge(idKind: "lesson", previous: before, current: readable, externalID: \.externalID,
                               date: { _ in nil }, stored: database.lessons, make: { item, _ in
                let subjectID: Subject.ID = id("subject", item.subjectID)
                guard live.contains(subjectID), let slot = slot(item) else { return nil }
                guard let validity = refreshValidity(item.validity) else { return nil }
                var lesson = Lesson(id: lessonID(item.externalID, revive: true, in: stored, force: gapped.external.contains(item.externalID)), meta: .created(at: .zero), timetableID: timetableID, subjectID: subjectID,
                                    occurrence: LessonOccurrenceRule(day: .weekday(item.weekday), cycleWeeks: item.cycleWeeks),
                                    slot: slot, validity: validity, room: item.room,
                                    building: item.building, teacher: item.teacher, lessonType: item.lessonType)
                lesson.link = OnlineLessonLink.validated(item.link)
                return lesson
            }, update: { old, new, lesson in
                if old?.subjectID != new.subjectID { lesson.subjectID = id("subject", new.subjectID) }
                if old?.weekday != new.weekday || old?.cycleWeeks != new.cycleWeeks {
                    lesson.occurrence = LessonOccurrenceRule(day: .weekday(new.weekday), cycleWeeks: new.cycleWeeks)
                }
                if old.flatMap({ slot($0) }) != slot(new), let slot = slot(new) { lesson.slot = slot }
                if old.map({ $0.validity != new.validity }) ?? true {
                    // A deleted lesson has no past to keep: coming back, it starts today at the earliest like a new one.
                    lesson.validity = lesson.isDeleted ? refreshValidity(new.validity) ?? lesson.validity : keepingPast(lesson.validity, new.validity)
                }
                if old.map({ $0.room != new.room }) ?? true { lesson.room = new.room }
                if old.map({ $0.building != new.building }) ?? true { lesson.building = new.building }
                if old.map({ $0.teacher != new.teacher }) ?? true { lesson.teacher = new.teacher }
                if old.map({ $0.lessonType != new.lessonType }) ?? true { lesson.lessonType = new.lessonType }
                // As room and teacher, compared as validated (an invalid link from a connector counts as none), except that a link the
                // school took away stays when it is no longer the school's last one (the student set it).
                let link = OnlineLessonLink.validated(new.link)
                if let old {
                    let had = OnlineLessonLink.validated(old.link)
                    if had != link, link != nil || lesson.link == had { lesson.link = link }
                } else {
                    lesson.link = link
                }
            }, resolve: { item, revive in lessonID(item.externalID, revive: revive, in: stored, force: gapped.external.contains(item.externalID)) },
                               departed: previous?.departed?.lessons ?? [],
                               follows: ["validity"])   // without a record: dates follow the school (the frozen-past rules keep the past)
            var count = result.count
            var upserts = result.upserts, deletes: [Lesson.ID] = []
            for ending in gapped.endings where !upserts.contains(where: { $0.id == ending.id }) {
                upserts.append(ending)
                count.changed += 1
            }
            let byID = Dictionary(database.lessons.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
            // A feed of a window (`SchoolTimetable.range`): a lesson that left it keeps its dates outside the window.
            for lessonID in result.deletes {
                guard let window = current.timetable?.range, var lesson = byID[lessonID], case .range(let had) = lesson.validity else {
                    deletes.append(lessonID)
                    continue
                }
                if had.end < window.start || had.start > window.end {
                    count.removed -= 1
                } else if had.start < window.start {
                    lesson.validity = .range(LocalDateRange(start: had.start, end: window.start.adding(days: -1)))
                    upserts.append(lesson)
                } else {
                    deletes.append(lessonID)
                }
            }
            // A lesson that already took place ends yesterday instead (its past days, absences and notes stay).
            if let today {
                deletes = deletes.filter { lessonID in
                    guard var lesson = byID[lessonID] else { return true }
                    let had: LocalDateRange
                    switch lesson.validity {
                    case .range(let range): had = range
                    case .always, .terms: had = LocalDateRange(start: .earliest, end: .latest)
                    case .unknown: return true
                    }
                    guard had.start < today else { return true }
                    lesson.validity = .range(LocalDateRange(start: had.start, end: min(had.end, today.adding(days: -1))))
                    upserts.append(lesson)
                    return false
                }
            }
            // A lesson that merely moved (exactly one left and one came with the same subject, groups and type) takes the user's
            // notes and bring list along.
            func entity(_ external: String) -> Lesson.ID { lessonID(external, revive: false, in: stored) }
            let removedItems = (previous?.timetable?.lessons ?? []).filter { result.deletes.contains(entity($0.externalID)) }
            let addedIDs = Set(result.upserts.map(\.id)).subtracting(byID.keys)
            let addedItems = (current.timetable?.lessons ?? []).filter { item in
                addedIDs.contains(lessonID(item.externalID, revive: true, in: stored))
            }
            func key(_ lesson: SchoolLesson) -> String { "\(lesson.subjectID)|\(lesson.groups ?? "")|\(lesson.lessonType?.rawValue ?? "")" }
            let gone = Dictionary(grouping: removedItems, by: key), came = Dictionary(grouping: addedItems, by: key)
            for (group, left) in gone {
                let arrived = came[group]
                let arrivedID = arrived.map { lessonID($0[0].externalID, revive: true, in: stored) }
                guard left.count == 1, let arrived, arrived.count == 1, let old = byID[entity(left[0].externalID)],
                      let index = upserts.firstIndex(where: { $0.id == arrivedID }) else { continue }
                if upserts[index].notes == nil { upserts[index].notes = old.notes }
                if upserts[index].bringList.isEmpty { upserts[index].bringList = old.bringList }
            }
            plan.counts[.lessons] = count
            // A lesson whose subject the user deleted stays deleted.
            plan.lessons = upserts.filter { live.contains($0.subjectID) }
            plan.deletedLessons = deletes
        }

        // MARK: Changes

        mutating func changes() {
            guard var currentPart = current.changes else { return }
            let known = knownLessons
            let liveLessons = Set(database.lessons.filter { !$0.isDeleted }.map(\.id)).union(plan.lessons.map(\.id))
                .subtracting(plan.deletedLessons)
            let live = liveSubjects
            let border = mode == .refresh ? frozenBefore : nil
            let storedByID = Dictionary(database.overrides.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
            let all = (previous?.changes?.items ?? []) + currentPart.items
            /// The entity of a school change dated `date` (the date of the item in hand: the answer's for a write, the last answer's for a
            /// removal). One the school moved away from a day now past is a new one (`…|again`): the past
            /// day keeps its own, frozen.
            func changeID(_ external: String, on date: LocalDate) -> ScheduleOverride.ID {
                var key = external
                var candidate: ScheduleOverride.ID = id("change", key)
                while let border, let stored = storedByID[candidate], stored.date < border, stored.date != date {
                    key += "|again"
                    candidate = id("change", key)
                }
                return candidate
            }
            // Every generation of a school change is the school's, never the user's own.
            var ours = Set<ScheduleOverride.ID>()
            for item in all {
                var key = item.externalID
                while true {
                    let candidate: ScheduleOverride.ID = id("change", key)
                    ours.insert(candidate)
                    guard storedByID[candidate] != nil else { break }
                    key += "|again"
                }
            }
            var handLessons = Set<String>(), handDays = Set<LocalDate>()
            // Removed own changes ("date|lesson", "date|" for a day) → when each one lived (created … deleted).
            var removed: [String: [ClosedRange<HLCTimestamp>]] = [:]
            // A change the user made wins over the school's on that lesson and day (only while it exists).
            for item in database.overrides where item.timetableID == timetableID && !ours.contains(item.id) {
                let key: String
                switch item.change {
                case .cancelLesson(let lesson), .modifyLesson(let lesson, _): key = "\(item.date)|\(lesson)"
                case .cancelDay: key = "\(item.date)|"
                default: continue
                }
                if item.isDeleted {
                    if item.meta.createdAt <= item.meta.updatedAt { removed[key, default: []].append(item.meta.createdAt...item.meta.updatedAt) }
                } else if key.hasSuffix("|") {
                    handDays.insert(item.date)
                } else {
                    handLessons.insert(key)
                }
            }
            // A school change tombstoned while an own change was on its lesson and day (this sync removed it) comes back once that
            // own change is gone: merged as new, also on a past day. One the user deleted before or after stays deleted.
            func freed(_ item: SchoolChange) -> Bool {
                guard let stored = storedByID[changeID(item.externalID, on: item.date)], stored.isDeleted else { return false }
                let keys = ["\(item.date)|"] + (item.lessonID.map { ["\(item.date)|\(self.lessonID($0, on: item.date, in: known))"] } ?? [])
                return keys.contains { removed[$0]?.contains { $0.contains(stored.meta.updatedAt) } ?? false }
            }
            func change(_ item: SchoolChange) -> OverrideChange? {
                let lessonID = item.lessonID.map { self.lessonID($0, on: item.date, in: known) }
                let subjectID = item.subjectID.map { id("subject", $0) as Subject.ID }
                if let subjectID, !live.contains(subjectID) { return nil }
                switch item.kind {
                case .cancel:
                    return lessonID.flatMap { liveLessons.contains($0) ? .cancelLesson($0) : nil }
                case .modify:
                    guard let lessonID, liveLessons.contains(lessonID) else { return nil }
                    let moved = slot(item.periodID, span: item.span, start: item.start, end: item.end)
                    if moved == nil && (item.periodID != nil || item.start != nil || item.end != nil) { return nil }
                    let patch = LessonPatch(subjectID: subjectID, slot: moved, room: item.room, building: item.building, teacher: item.teacher)
                    return patch.isEmpty ? nil : .modifyLesson(lessonID, patch)
                case .add:
                    guard let subjectID, let slot = slot(item.periodID, span: item.span, start: item.start, end: item.end) else { return nil }
                    return .addLesson(OneOffLesson(subjectID: subjectID, slot: slot, room: item.room, building: item.building,
                                                   teacher: item.teacher))
                case .cancelDay:
                    return .cancelDay(note: item.note)
                }
            }
            func blocked(_ item: SchoolChange) -> Bool {
                handDays.contains(item.date) || (item.lessonID.map { lesson in
                    handLessons.contains("\(item.date)|\(self.lessonID(lesson, on: item.date, in: known))") } ?? false)
            }
            // On a refresh a change dated before today that is already in the database on that day (seen before, here or on another
            // device) is left exactly as it is: never rewritten, brought back (unless freed) or removed. One never seen there is added
            // late, so the history stays complete (one the school moved there from a coming day moves with it). Of the last answer,
            // only changes the answer still reads (or from today on) may go.
            currentPart.items.removeAll { item in
                !Self.upcoming(item.date, border) && storedByID[changeID(item.externalID, on: item.date)]?.date == item.date && !freed(item)
            }
            let read = Set(currentPart.items.map(\.externalID))
            let kept = currentPart.items.filter { !blocked($0) && change($0) != nil }
            let freedIDs = Set(kept.filter(freed).map(\.externalID))
            let before = previous?.changes.map { part in
                SchoolPart(items: part.items.filter { !freedIDs.contains($0.externalID) && (Self.upcoming($0.date, border) || read.contains($0.externalID)) },
                           range: part.range, dates: part.dates)
            }
            let result = merge(idKind: "change", previous: before, current: SchoolPart(items: kept, range: currentPart.range, dates: currentPart.dates),
                               externalID: \.externalID, date: \.date, stored: database.overrides, make: { item, _ in
                ScheduleOverride(id: changeID(item.externalID, on: item.date), meta: .created(at: .zero), timetableID: timetableID, date: item.date,
                                 change: change(item)!)
            }, update: { old, new, override in
                if old != new, let made = change(new) { override.date = new.date; override.change = made }
            }, resolve: { item, _ in changeID(item.externalID, on: item.date) }, departed: previous?.departed?.changes ?? [])
            var count = result.count, deletes = result.deletes
            // Also a school change that is still in the answer gives way to an own one (another device may have written it after
            // the own change was made, or the own change is newer than this device's last answer). Never from a past day: there
            // nothing is removed (both stay; the resolver replays them in order). The stored one counts, not the answer's date: one the
            // school moved from a coming day onto the own change of a past day goes from the coming day.
            for item in currentPart.items where blocked(item) {
                let entity = changeID(item.externalID, on: item.date)
                guard let stored = storedByID[entity], !stored.isDeleted, Self.upcoming(stored.date, border), !deletes.contains(entity) else { continue }
                deletes.append(entity)
                count.removed += 1
            }
            plan.counts[.changes] = count
            plan.overrides = result.upserts
            plan.deletedOverrides = deletes
        }

        // MARK: Grades, tasks, exams

        mutating func grades() {
            let live = liveSubjects
            let result = merge(idKind: "grade", previous: previous?.grades, current: current.grades, externalID: \.externalID,
                               date: \.date, stored: database.grades, make: { item, _ in makeGrade(item, live) }, update: { old, new, grade in
                if old?.subjectID != new.subjectID || moves(grade.subjectID, to: new.subjectID) { grade.subjectID = subjectEntity(new.subjectID) }
                if old?.title != new.title { grade.title = new.title }
                if old?.valueHundredths != new.valueHundredths { grade.valueHundredths = new.valueHundredths }
                if old?.weightHundredths != new.weightHundredths { grade.weightHundredths = new.weightHundredths }
                if old?.date != new.date { grade.date = new.date }
            }, keep: { stored, item in
                // In a removal the grade may sit in another timetable: where it sits is no edit of the student, its other fields are.
                guard isRemoval else { return touched(stored, as: makeGrade(item, live)) }
                return touched(stored, as: Grade(id: stored.id, meta: stored.meta, timetableID: stored.timetableID, subjectID: stored.subjectID,
                                                 title: item.title, valueHundredths: item.valueHundredths,
                                                 weightHundredths: item.weightHundredths, date: item.date))
            }, departed: previous?.departed?.grades ?? [])
            plan.counts[.grades] = result.count
            plan.grades = result.upserts.filter { live.contains($0.subjectID) }
            plan.deletedGrades = result.deletes
        }

        func makeGrade(_ item: SchoolGrade, _ live: Set<Subject.ID>) -> Grade? {
            let subjectID = subjectEntity(item.subjectID)
            guard live.contains(subjectID) else { return nil }
            return Grade(id: id("grade", item.externalID), meta: .created(at: .zero), timetableID: timetableID, subjectID: subjectID,
                         title: item.title, valueHundredths: item.valueHundredths, weightHundredths: item.weightHundredths, date: item.date)
        }

        func makeTask(_ item: SchoolTask, _ live: Set<Subject.ID>) -> TaskItem {
            TaskItem(id: id("task", item.externalID), meta: .created(at: .zero), title: item.title, kind: item.kind,
                     subjectID: subject(item.subjectID, live), timetableID: timetableID, due: item.due.map { .date($0) }, notes: item.notes)
        }

        func makeExam(_ item: SchoolExam, _ live: Set<Subject.ID>) -> Exam {
            Exam(id: id("exam", item.externalID), meta: .created(at: .zero), timetableID: timetableID,
                 subjectID: subject(item.subjectID, live), title: item.title, kind: item.kind, date: item.date, notes: item.notes)
        }

        /// `true` when the stored entity is not what the school's last answer made of it: the user ticked it, added notes,
        /// subtasks, attachments, topics, a reminder, a link… Such an item stays when the school removes it.
        func touched<E: SyncEntity>(_ stored: E, as made: E?) -> Bool {
            guard var made else { return true }
            made.meta = stored.meta
            return made != stored
        }

        func subject(_ external: String?, _ live: Set<Subject.ID>) -> Subject.ID? {
            external.map(subjectEntity).flatMap { live.contains($0) ? $0 : nil }
        }

        mutating func tasks() {
            let live = liveSubjects
            let result = merge(idKind: "task", previous: previous?.tasks, current: current.tasks, externalID: \.externalID,
                               date: \.due, stored: database.tasks, make: { item, _ in makeTask(item, live) }, update: { old, new, task in
                if old?.title != new.title { task.title = new.title }
                if old?.kind != new.kind { task.kind = new.kind }
                if old.map({ $0.subjectID != new.subjectID }) ?? true || moves(task.subjectID, to: new.subjectID) {
                    task.subjectID = subject(new.subjectID, live)
                }
                if old.map({ $0.due != new.due }) ?? true { task.due = new.due.map { .date($0) } }
                if old.map({ $0.notes != new.notes }) ?? true { task.notes = new.notes }
            }, keep: { stored, item in
                var made = makeTask(item, live)
                if isRemoval { (made.timetableID, made.subjectID) = (stored.timetableID, stored.subjectID) }
                return touched(stored, as: made)
            }, adopt: { task, item in
                guard match != nil, task.timetableID == nil else { return false }
                task.timetableID = timetableID
                task.subjectID = subject(item.subjectID, live)
                return true
            }, departed: previous?.departed?.tasks ?? [])
            plan.counts[.tasks] = result.count
            plan.tasks = result.upserts
            plan.deletedTasks = result.deletes
        }

        mutating func exams() {
            let live = liveSubjects
            let result = merge(idKind: "exam", previous: previous?.exams, current: current.exams, externalID: \.externalID,
                               date: \.date, stored: database.exams, make: { item, _ in makeExam(item, live) }, update: { old, new, exam in
                if old?.title != new.title { exam.title = new.title }
                if old?.kind != new.kind { exam.kind = new.kind }
                if old.map({ $0.subjectID != new.subjectID }) ?? true || moves(exam.subjectID, to: new.subjectID) {
                    exam.subjectID = subject(new.subjectID, live)
                }
                if old?.date != new.date { exam.date = new.date }
                if old.map({ $0.notes != new.notes }) ?? true { exam.notes = new.notes }
            }, keep: { stored, item in
                var made = makeExam(item, live)
                if isRemoval { (made.timetableID, made.subjectID) = (stored.timetableID, stored.subjectID) }
                return touched(stored, as: made)
            }, adopt: { exam, item in
                guard match != nil, exam.timetableID == nil else { return false }
                exam.timetableID = timetableID
                exam.subjectID = subject(item.subjectID, live)
                return true
            }, departed: previous?.departed?.exams ?? [])
            plan.counts[.exams] = result.count
            plan.exams = result.upserts
            plan.deletedExams = result.deletes
        }

        /// Credits per subject entity of `snapshot`: school subjects going to one subject add up (earned when all are); those
        /// without credits read are left out.
        func credits(of snapshot: SchoolSnapshot?, at target: (String) -> Subject.ID) -> [Subject.ID: SubjectCredits] {
            var sums: [Subject.ID: SubjectCredits] = [:], seen = Set<String>()
            for item in snapshot?.subjects ?? [] where seen.insert(item.externalID).inserted {
                guard let credits = item.credits, SubjectCredits.range.contains(credits.hundredths) else { continue }
                let target = target(item.externalID), old = sums[target]
                sums[target] = SubjectCredits(hundredths: (old?.hundredths ?? 0) + credits.hundredths,
                                              earned: (old?.earned ?? true) && credits.earned)
            }
            return sums.filter { SubjectCredits.range.contains($0.value.hundredths) }
        }

        /// The credits of the subjects the school subjects go to (`SchoolSyncPlanner.credits(stored:written:school:)`), also
        /// on the student's own subjects. The last answer counts where it was written (`writtenTargets`), so a subject a school
        /// subject left (a corrected match) is cleared while it still holds what the sync wrote, like all of them on a removal.
        func wrote(_ external: String) -> Subject.ID { writtenTargets[external] ?? subjectEntity(external) }

        mutating func subjectCredits() {
            let school = isRemoval ? [:] : credits(of: current, at: subjectEntity)
            let written = credits(of: previous, at: wrote)
            // Old targets of school subjects still in this answer that no school subject goes to any more. (A blank or unread
            // credits cell of a listed subject changes nothing: one bad page must not shrink the total.)
            let left = Set(current.subjects.map { wrote($0.externalID) }).subtracting(current.subjects.map { subjectEntity($0.externalID) })
            for target in Set(school.keys).union(written.keys).sorted() {
                let planned = plan.subjects.firstIndex { $0.id == target }
                guard var subject = planned.map({ plan.subjects[$0] }) ?? database.subjects.first(where: { $0.id == target }),
                      !subject.isDeleted, subject.timetableID == timetableID else { continue }
                let next = isRemoval || left.contains(target) ? (subject.credits != nil && subject.credits == written[target] ? .some(nil) : nil)
                    : SchoolSyncPlanner.credits(stored: subject.credits, written: written[target], school: school[target])
                guard let next else { continue }
                subject.credits = next
                if let planned {
                    plan.subjects[planned] = subject
                } else {
                    plan.subjects.append(subject)
                    plan.counts[.subjects, default: SchoolSyncCount()].changed += 1
                }
            }
        }

        /// Deletes subjects that left the school only when nothing live uses them after the plan (planned entities replace the
        /// stored ones; absences count too).
        mutating func unusedSubjects() {
            guard !pendingSubjectDeletes.isEmpty else { return }
            func after<E: SyncEntity>(_ stored: [E], _ planned: [E], _ deleted: [E.ID]) -> [E] {
                var byID = Dictionary(stored.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
                for entity in planned { byID[entity.id] = entity }
                for id in deleted { byID[id] = nil }
                return byID.values.filter { !$0.isDeleted }
            }
            var used = Set(after(database.lessons, plan.lessons, plan.deletedLessons).map(\.subjectID))
            used.formUnion(after(database.grades, plan.grades, plan.deletedGrades).map(\.subjectID))
            used.formUnion(after(database.tasks, plan.tasks, plan.deletedTasks).compactMap(\.subjectID))
            used.formUnion(after(database.exams, plan.exams, plan.deletedExams).compactMap(\.subjectID))
            used.formUnion(database.absences.filter { !$0.isDeleted }.map(\.subjectID))
            for item in after(database.overrides, plan.overrides, plan.deletedOverrides) {
                switch item.change {
                case .modifyLesson(_, let patch): if let id = patch.subjectID { used.insert(id) }
                case .addLesson(let lesson): used.insert(lesson.subjectID)
                default: break
                }
            }
            plan.deletedSubjects = pendingSubjectDeletes.filter { !used.contains($0) }
            let kept = pendingSubjectDeletes.count - plan.deletedSubjects.count
            plan.counts[.subjects]?.removed -= kept
        }
    }
}

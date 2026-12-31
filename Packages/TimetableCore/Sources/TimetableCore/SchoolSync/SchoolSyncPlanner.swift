import Foundation

/// Why a school answer is not applied.
public enum SchoolSyncError: String, Error, Hashable, Sendable, CaseIterable {
    /// No lessons, or fewer than half of the last ones: the user must confirm before data goes away.
    case suspiciousAnswer
    /// The user deleted the timetable of this connection; nothing is brought back.
    case timetableDeleted

    public var l10nKey: String { "schoolSync.error." + rawValue }
}

/// What a sync changes, by kind, for the preview and the quiet notice.
public enum SchoolSyncKind: String, Hashable, Sendable, CaseIterable { case subjects, lessons, changes, grades, tasks, exams }

public struct SchoolSyncCount: Hashable, Sendable {
    public var added = 0, changed = 0, removed = 0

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
/// - A tombstone comes back only when the school changed the item.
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

    public static func plan(previous: SchoolSnapshot?, current: SchoolSnapshot, database: TabulaDatabase, timetableID: Timetable.ID,
                            confirmed: Bool = false) throws(SchoolSyncError) -> SchoolSyncPlan {
        let previous = previous.flatMap { $0.source == current.source && $0.scope == current.scope ? $0 : nil }
        if !confirmed, let lessons = current.timetable?.lessons,
           lessons.isEmpty || lessons.count * 2 < (previous?.timetable?.lessons.count ?? 0) {
            throw .suspiciousAnswer
        }
        let stored = database.timetables.first { $0.id == timetableID }
        if previous != nil, stored?.isDeleted == true { throw .timetableDeleted }
        var run = Run(previous: previous, current: current, database: database, timetableID: timetableID,
                      mode: previous != nil ? .refresh : stored.map { $0.isDeleted } ?? true ? .connect : .attach)
        run.timetableAndBells(stored: stored)
        run.subjects()
        run.lessons()
        run.changes()
        run.grades()
        run.tasks()
        run.exams()
        run.unusedSubjects()
        return run.plan
    }

    private enum Mode { case connect, attach, refresh }

    private struct Run {
        let previous: SchoolSnapshot?
        let current: SchoolSnapshot
        let database: TabulaDatabase
        let timetableID: Timetable.ID
        let mode: Mode
        var plan = SchoolSyncPlan()

        func id<E>(_ kind: String, _ externalID: String) -> EntityID<E> {
            SchoolSyncPlanner.id(kind, externalID, source: current.source, scope: current.scope)
        }

        var bellID: BellSchedule.ID { id("bellSchedule", "main") }

        /// Upserts for `current`, deletes for what left `previous`; `make` builds a new entity, `update` writes the fields the
        /// school changed (`old == nil`: all of them).
        func merge<Item, E: SyncEntity>(
            idKind: String, previous: SchoolPart<Item>?, current: SchoolPart<Item>?,
            externalID: (Item) -> String, date: (Item) -> LocalDate?, stored: [E], make: (Item, Int) -> E?,
            update: (Item?, Item, inout E) -> Void, keep: (E) -> Bool = { _ in false }
        ) -> (upserts: [E], deletes: [E.ID], count: SchoolSyncCount) {
            guard let current else { return ([], [], SchoolSyncCount()) }
            let byID = Dictionary(stored.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
            let old = Dictionary((previous?.items ?? []).map { (externalID($0), $0) }, uniquingKeysWith: { first, _ in first })
            var count = SchoolSyncCount()
            var upserts: [E] = [], deletes: [E.ID] = [], seen = Set<String>()
            for (index, item) in current.items.enumerated() where seen.insert(externalID(item)).inserted {
                let entityID: E.ID = id(idKind, externalID(item))
                guard let existing = byID[entityID] else {
                    if let made = make(item, index) { upserts.append(made); count.added += 1 }
                    continue
                }
                if mode == .attach { continue }
                let before = old[externalID(item)]
                var edited = existing
                update(before, item, &edited)
                if existing.isDeleted {
                    guard before == nil || edited != existing else { continue }
                    edited.meta.isDeleted = false
                    upserts.append(edited)
                    count.added += 1
                } else if edited != existing {
                    upserts.append(edited)
                    count.changed += 1
                }
            }
            for item in previous?.items ?? [] where !seen.contains(externalID(item)) {
                if let range = current.range, let day = date(item), !range.contains(day) { continue }
                let entityID: E.ID = id(idKind, externalID(item))
                guard let existing = byID[entityID], !existing.isDeleted, !keep(existing) else { continue }
                seen.insert(externalID(item))
                deletes.append(entityID)
                count.removed += 1
            }
            return (upserts, deletes, count)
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
                    let new = (current.timetable?.days, current.timetable?.weekCycle, structure)
                    if let days = new.0, old?.0 != days { edited.enabledDays = days }
                    if old.map({ $0.1 != new.1 }) ?? true, current.timetable != nil { edited.rotation = rotation(new.1) }
                    if old.map({ $0.2 != new.2 }) ?? true { edited.timeStructure = structure }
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
            return .weekCycle(WeekCycle(length: cycle.length, anchor: .referenceWeek(date: cycle.anchorDate, cycleWeek: cycle.anchorWeek),
                                        labels: cycle.labels))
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
            })
            plan.counts[.subjects] = result.count
            plan.subjects = result.upserts
            // Subjects are deleted at the end, only when nothing uses them any more.
            plan.deletedSubjects = []
            pendingSubjectDeletes = result.deletes
        }

        var pendingSubjectDeletes: [Subject.ID] = []

        /// A period slot or a time slot: exactly one form, else `nil`.
        func slot(_ periodID: String?, span: Int?, start: LocalTime?, end: LocalTime?) -> LessonSlot? {
            switch (periodID, start, end) {
            case let (period?, nil, nil): return .period(id("period", period), span: max(1, span ?? 1))
            case let (nil, start?, end?) where start < end: return .time(start: start, end: end)
            default: return nil
            }
        }

        func slot(_ lesson: SchoolLesson) -> LessonSlot? { slot(lesson.periodID, span: lesson.span, start: lesson.start, end: lesson.end) }

        mutating func lessons() {
            let live = liveSubjects
            let result = merge(idKind: "lesson", previous: previous?.timetable.map { SchoolPart(items: $0.lessons) },
                               current: current.timetable.map { SchoolPart(items: $0.lessons) }, externalID: \.externalID,
                               date: { _ in nil }, stored: database.lessons, make: { item, _ in
                let subjectID: Subject.ID = id("subject", item.subjectID)
                guard live.contains(subjectID), let slot = slot(item) else { return nil }
                return Lesson(id: id("lesson", item.externalID), meta: .created(at: .zero), timetableID: timetableID, subjectID: subjectID,
                              occurrence: LessonOccurrenceRule(day: .weekday(item.weekday), cycleWeeks: item.cycleWeeks),
                              slot: slot, validity: item.validity.map { .range($0) } ?? .always, room: item.room,
                              building: item.building, teacher: item.teacher, lessonType: item.lessonType)
            }, update: { old, new, lesson in
                if old?.subjectID != new.subjectID { lesson.subjectID = id("subject", new.subjectID) }
                if old?.weekday != new.weekday || old?.cycleWeeks != new.cycleWeeks {
                    lesson.occurrence = LessonOccurrenceRule(day: .weekday(new.weekday), cycleWeeks: new.cycleWeeks)
                }
                if old.flatMap({ slot($0) }) != slot(new), let slot = slot(new) { lesson.slot = slot }
                if old.map({ $0.validity != new.validity }) ?? true {
                    let stored = lesson.validity
                    lesson.validity = new.validity.map { .range($0) } ?? .always
                    // A feed of a window: the lesson's weeks before the window still happened, keep its earlier start.
                    if let window = current.timetable?.range, case .range(let had) = stored, let now = new.validity,
                       had.start < window.start, had.end >= window.start.adding(days: -14), now.start >= window.start {
                        lesson.validity = .range(LocalDateRange(start: had.start, end: now.end))
                    }
                }
                if old.map({ $0.room != new.room }) ?? true { lesson.room = new.room }
                if old.map({ $0.building != new.building }) ?? true { lesson.building = new.building }
                if old.map({ $0.teacher != new.teacher }) ?? true { lesson.teacher = new.teacher }
                if old.map({ $0.lessonType != new.lessonType }) ?? true { lesson.lessonType = new.lessonType }
            })
            var count = result.count
            var upserts = result.upserts, deletes: [Lesson.ID] = []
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
            plan.counts[.lessons] = count
            // A lesson whose subject the user deleted stays deleted.
            plan.lessons = upserts.filter { live.contains($0.subjectID) }
            plan.deletedLessons = deletes
        }

        // MARK: Changes

        mutating func changes() {
            guard let currentPart = current.changes else { return }
            let liveLessons = Set(database.lessons.filter { !$0.isDeleted }.map(\.id)).union(plan.lessons.map(\.id))
                .subtracting(plan.deletedLessons)
            let live = liveSubjects
            let ours = Set(((previous?.changes?.items ?? []) + currentPart.items).map { id("change", $0.externalID) as ScheduleOverride.ID })
            var handLessons = Set<String>(), handDays = Set<LocalDate>()
            for item in database.overrides where !item.isDeleted && item.timetableID == timetableID && !ours.contains(item.id) {
                switch item.change {
                case .cancelLesson(let lesson), .modifyLesson(let lesson, _): handLessons.insert("\(item.date)|\(lesson)")
                case .cancelDay: handDays.insert(item.date)
                default: break
                }
            }
            func change(_ item: SchoolChange) -> OverrideChange? {
                let lessonID = item.lessonID.map { id("lesson", $0) as Lesson.ID }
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
            let kept = currentPart.items.filter { item in
                !handDays.contains(item.date) && !(item.lessonID.map { lesson in
                    handLessons.contains("\(item.date)|\(id("lesson", lesson) as Lesson.ID)") } ?? false) && change(item) != nil
            }
            let result = merge(idKind: "change", previous: previous?.changes, current: SchoolPart(items: kept, range: currentPart.range),
                               externalID: \.externalID, date: \.date, stored: database.overrides, make: { item, _ in
                ScheduleOverride(id: id("change", item.externalID), meta: .created(at: .zero), timetableID: timetableID, date: item.date,
                                 change: change(item)!)
            }, update: { old, new, override in
                if old != new, let made = change(new) { override.date = new.date; override.change = made }
            })
            plan.counts[.changes] = result.count
            plan.overrides = result.upserts
            plan.deletedOverrides = result.deletes
        }

        // MARK: Grades, tasks, exams

        mutating func grades() {
            let live = liveSubjects
            let result = merge(idKind: "grade", previous: previous?.grades, current: current.grades, externalID: \.externalID,
                               date: \.date, stored: database.grades, make: { item, _ in
                let subjectID: Subject.ID = id("subject", item.subjectID)
                guard live.contains(subjectID) else { return nil }
                return Grade(id: id("grade", item.externalID), meta: .created(at: .zero), timetableID: timetableID, subjectID: subjectID,
                             title: item.title, valueHundredths: item.valueHundredths, weightHundredths: item.weightHundredths,
                             date: item.date)
            }, update: { old, new, grade in
                if old?.subjectID != new.subjectID { grade.subjectID = id("subject", new.subjectID) }
                if old?.title != new.title { grade.title = new.title }
                if old?.valueHundredths != new.valueHundredths { grade.valueHundredths = new.valueHundredths }
                if old?.weightHundredths != new.weightHundredths { grade.weightHundredths = new.weightHundredths }
                if old?.date != new.date { grade.date = new.date }
            })
            plan.counts[.grades] = result.count
            plan.grades = result.upserts.filter { live.contains($0.subjectID) }
            plan.deletedGrades = result.deletes
        }

        func subject(_ external: String?, _ live: Set<Subject.ID>) -> Subject.ID? {
            external.map { id("subject", $0) as Subject.ID }.flatMap { live.contains($0) ? $0 : nil }
        }

        mutating func tasks() {
            let live = liveSubjects
            let result = merge(idKind: "task", previous: previous?.tasks, current: current.tasks, externalID: \.externalID,
                               date: \.due, stored: database.tasks, make: { item, _ in
                TaskItem(id: id("task", item.externalID), meta: .created(at: .zero), title: item.title, kind: item.kind,
                         subjectID: subject(item.subjectID, live), timetableID: timetableID, due: item.due.map { .date($0) },
                         notes: item.notes)
            }, update: { old, new, task in
                if old?.title != new.title { task.title = new.title }
                if old?.kind != new.kind { task.kind = new.kind }
                if old.map({ $0.subjectID != new.subjectID }) ?? true { task.subjectID = subject(new.subjectID, live) }
                if old.map({ $0.due != new.due }) ?? true { task.due = new.due.map { .date($0) } }
                if old.map({ $0.notes != new.notes }) ?? true { task.notes = new.notes }
            }, keep: \.isCompleted)
            plan.counts[.tasks] = result.count
            plan.tasks = result.upserts
            plan.deletedTasks = result.deletes
        }

        mutating func exams() {
            let live = liveSubjects
            let result = merge(idKind: "exam", previous: previous?.exams, current: current.exams, externalID: \.externalID,
                               date: \.date, stored: database.exams, make: { item, _ in
                Exam(id: id("exam", item.externalID), meta: .created(at: .zero), timetableID: timetableID,
                     subjectID: subject(item.subjectID, live), title: item.title, kind: item.kind, date: item.date, notes: item.notes)
            }, update: { old, new, exam in
                if old?.title != new.title { exam.title = new.title }
                if old?.kind != new.kind { exam.kind = new.kind }
                if old.map({ $0.subjectID != new.subjectID }) ?? true { exam.subjectID = subject(new.subjectID, live) }
                if old?.date != new.date { exam.date = new.date }
                if old.map({ $0.notes != new.notes }) ?? true { exam.notes = new.notes }
            }, keep: \.isCompleted)
            plan.counts[.exams] = result.count
            plan.exams = result.upserts
            plan.deletedExams = result.deletes
        }

        /// Deletes subjects that left the school only when nothing live uses them after the plan.
        mutating func unusedSubjects() {
            guard !pendingSubjectDeletes.isEmpty else { return }
            let lessons = Set(plan.deletedLessons), grades = Set(plan.deletedGrades)
            var used = Set<Subject.ID>()
            for lesson in database.lessons + plan.lessons where !lesson.isDeleted && !lessons.contains(lesson.id) { used.insert(lesson.subjectID) }
            for grade in database.grades + plan.grades where !grade.isDeleted && !grades.contains(grade.id) { used.insert(grade.subjectID) }
            let tasks = Set(plan.deletedTasks), exams = Set(plan.deletedExams)
            for task in database.tasks + plan.tasks where !task.isDeleted && !tasks.contains(task.id) {
                if let id = task.subjectID { used.insert(id) }
            }
            for exam in database.exams + plan.exams where !exam.isDeleted && !exams.contains(exam.id) {
                if let id = exam.subjectID { used.insert(id) }
            }
            let deletedOverrides = Set(plan.deletedOverrides)
            for item in database.overrides + plan.overrides where !item.isDeleted && !deletedOverrides.contains(item.id) {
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

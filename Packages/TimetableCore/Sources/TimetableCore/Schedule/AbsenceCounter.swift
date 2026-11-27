import Foundation

// Counting and recording missed lessons (docs/specs/ABSENCES.md). Pure, deterministic, Linux-tested.

/// A counting group: subject × lesson type ("no type" is its own group).
public struct AbsenceGroup: Hashable, Comparable, Sendable {
    /// Subject.
    public var subjectID: Subject.ID
    /// Lesson type; `nil` = no type (an empty raw value is normalised to `nil`).
    public var lessonType: LessonType?

    /// Creates a group.
    public init(subjectID: Subject.ID, lessonType: LessonType?) {
        self.subjectID = subjectID
        self.lessonType = (lessonType?.rawValue.isEmpty ?? true) ? nil : lessonType
    }

    /// By subject ID, then type key (`""` first). The UI re-sorts by subject display order.
    public static func < (lhs: AbsenceGroup, rhs: AbsenceGroup) -> Bool {
        (lhs.subjectID, AbsenceSettings.key(for: lhs.lessonType)) < (rhs.subjectID, AbsenceSettings.key(for: rhs.lessonType))
    }
}

/// How a group's count compares with its allowance. Never a negative "remaining".
public enum AbsenceState: Hashable, Sendable {
    /// No allowance applies.
    case noAllowance
    /// Below the allowance; `remaining` ≥ 1 more absences reach it.
    case under(remaining: Int)
    /// Exactly at the allowance (allowance 2, 2 absences; or allowance 0, none).
    case reached
    /// Above the allowance by `by` ≥ 1.
    case exceeded(by: Int)

    /// The state of `count` absences against `allowance`.
    public init(count: Int, allowance: Int?) {
        guard let allowance else { self = .noAllowance; return }
        if count < allowance { self = .under(remaining: allowance - count) }
        else if count == allowance { self = .reached }
        else { self = .exceeded(by: count - allowance) }
    }
}

/// One tracked group of the per-course summary.
public struct AbsenceGroupCount: Hashable, Sendable {
    /// The group.
    public var group: AbsenceGroup
    /// Live records of the group inside the period.
    public var count: Int
    /// The allowance that applies (`nil` = none set).
    public var allowance: Int?
    /// `count` against `allowance`.
    public var state: AbsenceState { AbsenceState(count: count, allowance: allowance) }
}

/// The absences of one timetable over the configured period.
public struct AbsenceSummary: Hashable, Sendable {
    /// The settings used.
    public var settings: AbsenceSettings
    /// The counted dates (inclusive).
    public var period: LocalDateRange
    /// Missed lessons in the period: every live record once, untracked types included.
    public var total: Int
    /// Of `total`, the records in untracked groups.
    public var untrackedTotal: Int
    /// Tracked groups, ascending: every group of a live lesson valid in the period (count 0 included) and every group
    /// with a record. Untracked groups are left out.
    public var groups: [AbsenceGroupCount]
    /// Records in the period whose occurrence is now cancelled. They stay and are counted until the user clears them.
    public var cancelledRecordIDs: [Absence.ID]

    /// The count of `group`, if it is listed.
    public func count(for group: AbsenceGroup) -> AbsenceGroupCount? { groups.first { $0.group == group } }
}

/// Counts absences.
public enum AbsenceCounter {
    /// Largest allowance validation accepts.
    public static let maxAllowance = 999

    /// The group `absence` counts in: the lesson's current subject and type while the lesson exists (live), else the
    /// snapshot taken when marking.
    public static func group(of absence: Absence, in database: TabulaDatabase) -> AbsenceGroup {
        group(of: absence, lessons: liveLessons(database))
    }

    /// The live record of the occurrence (`lessonID`, `date`), if marked: the one with the derived ID, else any (foreign
    /// data with another ID).
    public static func record(lessonID: Lesson.ID, date: LocalDate, in database: TabulaDatabase) -> Absence? {
        let live = liveRecords(lessonID: lessonID, date: date, in: database)
        return live.first(where: \.hasDerivedID) ?? live.first
    }

    /// Live records of timetables that are tombstoned (marked on one device while another deleted the timetable).
    /// `DatabaseMutation.mergeRemote` tombstones them after a sync; validation warns about them.
    public static func orphanedRecordIDs(in database: TabulaDatabase) -> [Absence.ID] {
        let deleted = Set(database.timetables.filter(\.isDeleted).map(\.id))
            .subtracting(database.timetables.filter { !$0.isDeleted }.map(\.id))
        return database.absences.filter { !$0.isDeleted && deleted.contains($0.timetableID) }.map(\.id).sorted()
    }

    static func liveRecords(lessonID: Lesson.ID, date: LocalDate, in database: TabulaDatabase) -> [Absence] {
        database.absences.filter { !$0.isDeleted && $0.lessonID == lessonID && $0.date == date }.sorted { $0.id < $1.id }
    }

    /// The live records of `timetableID` inside `period`, one per occurrence, ascending by (date, lesson ID).
    public static func records(of timetableID: Timetable.ID, in database: TabulaDatabase,
                               period: LocalDateRange) -> [Absence] {
        var seen = Set<OccurrenceID>()
        return database.absences
            .filter { !$0.isDeleted && $0.timetableID == timetableID && period.contains($0.date) }
            .sorted { ($0.date, $0.lessonID, $0.id) < ($1.date, $1.lessonID, $1.id) }
            .filter { seen.insert($0.occurrenceID).inserted }  // invalid data with a foreign ID never counts twice
    }

    /// The summary of `timetableID` on `today` with the database's settings. `context` resolves cancellations.
    public static func summary(of timetableID: Timetable.ID, in database: TabulaDatabase, today: LocalDate,
                               context: CalendarContext) -> AbsenceSummary {
        let settings = database.settings.absenceSettings
        let terms = database.terms.filter { $0.timetableID == timetableID }
        let period = settings.period.dateRange(today: today, terms: terms)
        let lessons = liveLessons(database)
        let subjects = Dictionary(database.subjects.map { ($0.id, $0) }, uniquingKeysWith: { live, other in
            live.isDeleted ? other : live })
        let records = records(of: timetableID, in: database, period: period)

        var counts: [AbsenceGroup: Int] = [:]
        for lesson in lessons.values where lesson.timetableID == timetableID
            && isValid(lesson.validity, overlapping: period, terms: terms) {
            counts[AbsenceGroup(subjectID: lesson.subjectID, lessonType: lesson.lessonType), default: 0] += 0
        }
        for record in records { counts[group(of: record, lessons: lessons), default: 0] += 1 }

        var groups: [AbsenceGroupCount] = []
        var untracked = 0
        for (group, count) in counts {
            switch settings.allowance(for: group.lessonType, subject: subjects[group.subjectID]) {
            case .untracked: untracked += count
            case .unset: groups.append(AbsenceGroupCount(group: group, count: count, allowance: nil))
            case .limit(let limit): groups.append(AbsenceGroupCount(group: group, count: count, allowance: limit))
            }
        }

        var cancelled: [Absence.ID] = []
        if let resolver = ScheduleResolver(database: database, timetableID: timetableID, context: context) {
            for (date, onDate) in Dictionary(grouping: records.filter { lessons[$0.lessonID] != nil }, by: \.date) {
                let statuses = Dictionary(resolver.day(date).entries.map { ($0.id, $0.status) },
                                          uniquingKeysWith: { first, _ in first })
                cancelled += onDate.filter { statuses[$0.occurrenceID] == .cancelled }.map(\.id)
            }
        }

        return AbsenceSummary(settings: settings, period: period, total: records.count, untrackedTotal: untracked,
                              groups: groups.sorted { $0.group < $1.group }, cancelledRecordIDs: cancelled.sorted())
    }

    // MARK: Internals

    private static func liveLessons(_ database: TabulaDatabase) -> [Lesson.ID: Lesson] {
        Dictionary(database.lessons.filter { !$0.isDeleted }.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
    }

    private static func group(of absence: Absence, lessons: [Lesson.ID: Lesson]) -> AbsenceGroup {
        if let lesson = lessons[absence.lessonID] {
            return AbsenceGroup(subjectID: lesson.subjectID, lessonType: lesson.lessonType)
        }
        return AbsenceGroup(subjectID: absence.subjectID, lessonType: absence.lessonType)
    }

    /// Whether a lesson with `validity` can occur inside `period` (decides which zero-count groups are listed).
    private static func isValid(_ validity: LessonValidity, overlapping period: LocalDateRange, terms: [Term]) -> Bool {
        switch validity {
        case .always: return true
        case .range(let range): return range.overlaps(period)
        case .terms(let ids): return terms.contains { !$0.isDeleted && ids.contains($0.id) && $0.range.overlaps(period) }
        case .unknown: return false
        }
    }
}

/// Builds the records that marking and clearing write. `DatabaseMutation.markAbsence` and friends (TimetableUI) apply
/// them with the current database at apply time.
public enum AbsenceRecorder {
    /// Why an occurrence cannot be marked.
    public enum Rejection: Error, Hashable, Sendable {
        /// The timetable or the live lesson does not exist.
        case lessonNotFound
        /// The lesson does not occur on that date.
        case notScheduled
        /// The occurrence is cancelled.
        case cancelled
        /// The occurrence has not started yet.
        case notStarted
    }

    /// `true` when `occurrence` may be newly marked at `now`: a recurring lesson, not cancelled, started at or before
    /// `now` (earlier today included). One-off lessons (`addLesson`) have no lesson identity and cannot be marked.
    public static func canMark(_ occurrence: ResolvedLesson, now: Date) -> Bool {
        guard case .lesson = occurrence.source else { return false }
        return occurrence.status != .cancelled && occurrence.start <= now
    }

    /// The record to upsert to mark (`lessonID`, `date`), or `nil` when it is already marked (idempotent). A cleared
    /// record (tombstone) comes back restored, with a fresh snapshot of the lesson's subject and type.
    public static func markedRecord(lessonID: Lesson.ID, date: LocalDate, in database: TabulaDatabase,
                                    context: CalendarContext, now: Date) throws(Rejection) -> Absence? {
        if AbsenceCounter.record(lessonID: lessonID, date: date, in: database) != nil { return nil }
        guard let lesson = database.lessons.first(where: { $0.id == lessonID && !$0.isDeleted }),
              let resolver = ScheduleResolver(database: database, timetableID: lesson.timetableID, context: context) else {
            throw .lessonNotFound
        }
        guard let occurrence = resolver.day(date).entries.first(where: { $0.id == .lesson(lessonID, on: date) }) else {
            throw .notScheduled
        }
        if occurrence.status == .cancelled { throw .cancelled }
        if occurrence.start > now { throw .notStarted }
        let id = Absence.id(lessonID: lessonID, date: date)
        var record = Absence(meta: database.absences.first { $0.id == id }?.meta ?? .created(at: .zero),
                             timetableID: lesson.timetableID, lessonID: lessonID, date: date,
                             subjectID: lesson.subjectID, lessonType: lesson.lessonType)
        record.meta.isDeleted = false
        return record
    }

    /// The IDs to tombstone to clear (`lessonID`, `date`): every live record of the occurrence, including foreign data
    /// whose ID is not the derived one; empty when it is not marked. Clearing is always allowed (future, cancelled or
    /// deleted lessons included).
    public static func clearedRecordIDs(lessonID: Lesson.ID, date: LocalDate, in database: TabulaDatabase) -> [Absence.ID] {
        AbsenceCounter.liveRecords(lessonID: lessonID, date: date, in: database).map(\.id)
    }
}

import Foundation

/// Which grades are averaged. A view choice, never stored.
public enum GradePeriod: String, CaseIterable, Hashable, Sendable {
    /// The timetable's term containing today (the school year when there is none).
    case term
    /// 1 September – 31 August containing today.
    case schoolYear
    case all

    /// The periods to offer: `.term` only while a term of the timetable contains `today`.
    public static func available(today: LocalDate, terms: [Term]) -> [GradePeriod] {
        terms.contains { !$0.isDeleted && $0.range.contains(today) } ? allCases : [.schoolYear, .all]
    }

    /// The period a screen opens with.
    public static func initial(today: LocalDate, terms: [Term]) -> GradePeriod {
        available(today: today, terms: terms)[0]
    }

    /// The inclusive range, `nil` = no limit.
    public func dateRange(today: LocalDate, terms: [Term]) -> LocalDateRange? {
        switch self {
        case .term: return AbsencePeriod.currentTerm.dateRange(today: today, terms: terms)
        case .schoolYear: return AbsencePeriod.schoolYear(containing: today)
        case .all: return nil
        }
    }
}

/// Averages in hundredths, rounded half up (STUDENT_TOOLS §5).
public enum GradeAverage {
    /// One subject's result.
    public struct SubjectResult: Hashable, Sendable {
        public let subjectID: Subject.ID
        public let averageHundredths: Int
        public let count: Int
    }

    /// The result of one timetable.
    public struct Summary: Hashable, Sendable {
        /// The plain mean of the unrounded subject means; `nil` without grades.
        public let overallHundredths: Int?
        /// Subjects with at least one grade, ascending by ID (the UI sorts by `SubjectOrder`).
        public let subjects: [SubjectResult]
    }

    /// The weighted mean of `grades`; `nil` when there is none in range.
    public static func weighted(_ grades: [Grade]) -> Int? {
        guard let sums = sums(grades) else { return nil }
        return (2 * sums.points + sums.weight) / (2 * sums.weight)
    }

    /// The grades of a timetable's live subjects in `period`, newest first (ties: by ID).
    public static func grades(of timetableID: Timetable.ID, in database: TabulaDatabase, period: GradePeriod,
                              today: LocalDate) -> [Grade] {
        let range = period.dateRange(today: today, terms: database.terms.filter { $0.timetableID == timetableID })
        let subjects = Set(database.subjects.filter { !$0.isDeleted }.map(\.id))
        return database.grades
            .filter { !$0.isDeleted && $0.timetableID == timetableID && subjects.contains($0.subjectID) && $0.isInRange
                && range?.contains($0.date) != false }
            .sorted { ($1.date, $0.id) < ($0.date, $1.id) }
    }

    /// Averages of `grades` (from `grades(of:in:period:today:)`) per subject and overall.
    public static func summary(of grades: [Grade]) -> Summary {
        var results: [SubjectResult] = []
        var means = 0.0
        for (subjectID, own) in Dictionary(grouping: grades, by: \.subjectID).sorted(by: { $0.key < $1.key }) {
            guard let sums = sums(own), let average = weighted(own) else { continue }
            results.append(SubjectResult(subjectID: subjectID, averageHundredths: average, count: own.count))
            means += Double(sums.points) / Double(sums.weight)
        }
        // The epsilon keeps an exact half (1/3 + 1/6 …) from falling below .5 in binary; the same IEEE steps run on Android.
        let overall = results.isEmpty ? nil : Int((means / Double(results.count) + 0.5 + 1e-9).rounded(.down))
        return Summary(overallHundredths: overall, subjects: results)
    }

    /// Live grades whose timetable or subject is tombstoned (added on one device while another deleted it).
    /// `DatabaseMutation.mergeRemote` tombstones them after a sync, like orphaned absences.
    public static func orphanedRecordIDs(in database: TabulaDatabase) -> [Grade.ID] {
        let timetables = Set(database.timetables.filter(\.isDeleted).map(\.id))
        let subjects = Set(database.subjects.filter(\.isDeleted).map(\.id))
        return database.grades.filter {
            !$0.isDeleted && (timetables.contains($0.timetableID) || subjects.contains($0.subjectID))
        }.map(\.id).sorted()
    }

    private static func sums(_ grades: [Grade]) -> (points: Int, weight: Int)? {
        let valid = grades.filter(\.isInRange)
        guard !valid.isEmpty else { return nil }
        return (valid.reduce(0) { $0 + $1.valueHundredths * $1.weightHundredths }, valid.reduce(0) { $0 + $1.weightHundredths })
    }
}

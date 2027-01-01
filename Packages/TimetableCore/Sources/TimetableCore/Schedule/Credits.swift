import Foundation

/// A course's credits (STUDENT_TOOLS §7): hundredths (7.5 = 750) and whether they are earned. Integers, so stored bytes and
/// totals are the same on every platform.
public struct SubjectCredits: Codable, Hashable, Sendable {
    /// Valid hundredths: 0…60 credits.
    public static let range = 0...6000

    public var hundredths: Int
    public var earned: Bool

    public init(hundredths: Int, earned: Bool = false) {
        self.hundredths = hundredths
        self.earned = earned
    }

    /// `nil` without credits or with a value out of `range` (damaged foreign data).
    public init?(hundredths: Int?, earned: Bool?) {
        guard let hundredths, Self.range.contains(hundredths) else { return nil }
        self.init(hundredths: hundredths, earned: earned == true)
    }
}

extension Subject {
    /// The stored credits; `nil` = none or damaged. Writing stores `creditsEarned` only when `true`.
    public var credits: SubjectCredits? {
        get { SubjectCredits(hundredths: creditsHundredths, earned: creditsEarned) }
        set {
            creditsHundredths = newValue?.hundredths
            creditsEarned = newValue?.earned == true ? true : nil
        }
    }
}

/// Credit totals and the credit-weighted average of one timetable (STUDENT_TOOLS §7).
public enum CreditSummary {
    public struct Totals: Hashable, Sendable {
        public let earnedHundredths: Int
        public let totalHundredths: Int
    }

    public struct WeightedAverage: Hashable, Sendable {
        /// `nil` when no subject with credits has a grade.
        public let averageHundredths: Int?
        /// Subjects with grades but without credits (none or 0): the average leaves them out.
        public let leftOut: Int
    }

    /// All live subjects of the timetable with credits, whatever the period; `nil` when none has credits.
    public static func totals(of timetableID: Timetable.ID, in database: TabulaDatabase) -> Totals? {
        let credits = database.subjects.filter { !$0.isDeleted && $0.timetableID == timetableID }.compactMap(\.credits)
        guard !credits.isEmpty else { return nil }
        return Totals(earnedHundredths: credits.filter(\.earned).reduce(0) { $0 + $1.hundredths },
                      totalHundredths: credits.reduce(0) { $0 + $1.hundredths })
    }

    /// Σ credits × unrounded subject mean / Σ credits over the subjects of `grades` (from `GradeAverage.grades`) that have
    /// credits, rounded half up like `GradeAverage`. Subjects in ascending ID order, each term `credits × points / weight` in
    /// doubles: the Android twin does the same steps.
    public static func weightedAverage(of grades: [Grade], subjects: [Subject]) -> WeightedAverage {
        let credits = Dictionary(subjects.compactMap { subject in subject.credits.map { (subject.id, $0.hundredths) } },
                                 uniquingKeysWith: { first, _ in first })
        var points = 0.0, weight = 0, leftOut = 0
        for (subjectID, own) in Dictionary(grouping: grades, by: \.subjectID).sorted(by: { $0.key < $1.key }) {
            guard let sums = GradeAverage.sums(own) else { continue }
            guard let hundredths = credits[subjectID], hundredths > 0 else { leftOut += 1; continue }
            points += Double(hundredths) * Double(sums.points) / Double(sums.weight)
            weight += hundredths
        }
        // The epsilon as in `GradeAverage.summary`: an exact half must not fall below .5 in binary.
        let average = weight == 0 ? nil : Int((points / Double(weight) + 0.5 + 1e-9).rounded(.down))
        return WeightedAverage(averageHundredths: average, leftOut: leftOut)
    }
}

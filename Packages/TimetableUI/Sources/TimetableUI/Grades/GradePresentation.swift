// What the grade screens show (STUDENT_TOOLS §5): the averages page, one subject's grades, and the number format. Pure,
// Linux-tested. Averages are core's (`GradeAverage`). No scale has a "best" direction, so nothing here judges a grade.
import Foundation
import TimetableCore

extension TimetableFormatter {
    /// A number stored in hundredths: "1.5" / "1,5", at least `minimumDigits` decimals. No grouping, so an editor can
    /// parse it back (`GradeDraft.hundredths(from:)`).
    public func hundredths(_ value: Int, minimumDigits: Int = 0) -> String {
        (Decimal(value) / 100).formatted(Decimal.FormatStyle(locale: locale).grouping(.never)
            .precision(.fractionLength(minimumDigits...2)))
    }

    /// An average, always with two decimals: "1.50".
    public func gradeAverage(_ value: Int) -> String { hundredths(value, minimumDigits: 2) }

    /// "6 credits" (plural on whole numbers), "7.5 credits".
    func credits(_ value: Int, renderer: LocalizedTextRenderer) -> String {
        value % 100 == 0 ? renderer.format(key: "grades.credits", arguments: [.integer(Int64(value / 100))])
            : renderer.format(key: "grades.credits.decimal", arguments: [.text(hundredths(value))])
    }
}

/// The "Grades" page of one timetable.
public struct GradesModel: Equatable, Sendable {
    public struct SubjectRow: Equatable, Sendable, Identifiable {
        public let subject: SubjectSummary
        /// "1.50".
        public let averageText: String
        /// "3 grades".
        public let countText: String
        /// "6 credits"; `nil` without credits.
        public let creditsText: String?
        public let creditsEarned: Bool
        /// "Maths, average 1.50, 3 grades".
        public let accessibilityLabel: String
        public var id: Subject.ID { subject.id }
    }

    /// The credits card: "24 of 30" with the earned share 0…1.
    public struct Credits: Equatable, Sendable {
        public let valueText: String
        public let fraction: Double
    }

    /// The periods the picker offers.
    public let periods: [GradePeriod]
    /// The period shown.
    public let period: GradePeriod
    /// The overall average; `nil` without grades in the period.
    public let overallText: String?
    /// Subjects with grades in the period, in display order.
    public let rows: [SubjectRow]
    /// `true` when the timetable has grades in any period (an empty list then says "none in this period").
    public let hasAnyGrade: Bool
    /// `nil` when no subject of the timetable has credits (STUDENT_TOOLS §7).
    public let credits: Credits?
    /// The credit-weighted average of the period; `nil` without credits or grades.
    public let creditAverageText: String?
    /// `true` when the credit-weighted average leaves subjects with grades out (none or 0 credits).
    public let creditAverageLeavesOut: Bool
    /// The page shows its list (else the empty state).
    public var showsList: Bool { hasAnyGrade || credits != nil }

    /// `period`: the user's choice; `nil`, or one that is no longer offered, = the initial one.
    public static func make(database: TabulaDatabase, timetableID: Timetable.ID, period: GradePeriod? = nil,
                            today: LocalDate, renderer: LocalizedTextRenderer) -> GradesModel {
        let periods = Self.periods(database: database, timetableID: timetableID, today: today)
        let shown = period.flatMap { periods.contains($0) ? $0 : nil } ?? periods[0]
        let summary = GradeAverage.summary(of: GradeAverage.grades(of: timetableID, in: database, period: shown, today: today))
        let results = Dictionary(summary.subjects.map { ($0.subjectID, $0) }, uniquingKeysWith: { first, _ in first })
        let subjects = SubjectOrder.sorted(database.subjects.filter { !$0.isDeleted && results[$0.id] != nil },
                                           timetableOrder: [timetableID], locale: renderer.formatter.locale)
        let rows = subjects.compactMap { subject -> SubjectRow? in
            guard let result = results[subject.id] else { return nil }
            let average = renderer.formatter.gradeAverage(result.averageHundredths)
            let count = renderer.format(key: "grades.count", arguments: [.integer(Int64(result.count))])
            let credits = subject.credits.map { renderer.formatter.credits($0.hundredths, renderer: renderer) }
            let earned = subject.credits?.earned == true
            let spoken = [subject.name, renderer.format(key: "a11y.grades.average", arguments: [.text(average)]), count, credits,
                          earned ? renderer.string(forKey: "grades.credits.earnedMark") : nil].compactMap { $0 }
            return SubjectRow(subject: SubjectSummary(subject), averageText: average, countText: count, creditsText: credits, creditsEarned: earned,
                              accessibilityLabel: spoken.joined(separator: renderer.string(forKey: "a11y.separator")))
        }
        let hasAny = !GradeAverage.grades(of: timetableID, in: database, period: .all, today: today).isEmpty
        let totals = CreditSummary.totals(of: timetableID, in: database)
        let weighted = CreditSummary.weightedAverage(of: GradeAverage.grades(of: timetableID, in: database, period: shown, today: today),
                                                     subjects: database.subjects.filter { !$0.isDeleted })
        let card = totals.map { totals in
            Credits(valueText: renderer.format(key: "grades.credits.ofTotal", arguments: [.text(renderer.formatter.hundredths(totals.earnedHundredths)),
                                                                                           .text(renderer.formatter.hundredths(totals.totalHundredths))]),
                    fraction: totals.totalHundredths == 0 ? 0 : Double(totals.earnedHundredths) / Double(totals.totalHundredths))
        }
        return GradesModel(periods: periods, period: shown,
                           overallText: summary.overallHundredths.map(renderer.formatter.gradeAverage), rows: rows,
                           hasAnyGrade: hasAny, credits: card,
                           creditAverageText: totals == nil ? nil : weighted.averageHundredths.map(renderer.formatter.gradeAverage),
                           creditAverageLeavesOut: totals != nil && weighted.averageHundredths != nil && weighted.leftOut > 0)
    }

    /// Catalog key of a period's name.
    public static func periodKey(_ period: GradePeriod) -> String { "grades.period." + period.rawValue }

    static func periods(database: TabulaDatabase, timetableID: Timetable.ID, today: LocalDate) -> [GradePeriod] {
        GradePeriod.available(today: today, terms: database.terms.filter { $0.timetableID == timetableID })
    }

    /// Keys these models look up at runtime.
    public static let catalogKeys = GradePeriod.allCases.map(periodKey) + GradeDraft.Issue.allCases.map(\.l10nKey)
        + ["grades.count", "grades.weight", "grades.untitled", "a11y.grades.average", "a11y.separator", "grades.credits",
           "grades.credits.decimal", "grades.credits.ofTotal", "grades.credits.earnedMark"]
}

/// One subject's page: its grades by date.
public struct SubjectGradesModel: Equatable, Sendable {
    public struct Row: Equatable, Sendable, Identifiable {
        public let id: Grade.ID
        /// The grade's name, else its exam's title, else "Grade".
        public let title: String
        /// "1.5".
        public let valueText: String
        /// "Weight 2"; `nil` for the normal weight 1.
        public let weightText: String?
        /// "Tue, Oct 6".
        public let dateText: String
        /// "Essay, 1.5, Weight 2, Tue, Oct 6".
        public let accessibilityLabel: String
    }

    /// `nil` without grades in the period.
    public let averageText: String?
    /// The subject's credits ("6 credits"); `nil` without.
    public let creditsText: String?
    public let creditsEarned: Bool
    /// Newest first.
    public let rows: [Row]

    /// `period`: as shown on the averages page (`GradesModel.period`).
    public static func make(database: TabulaDatabase, subject: Subject, period: GradePeriod, today: LocalDate,
                            renderer: LocalizedTextRenderer) -> SubjectGradesModel {
        let formatter = renderer.formatter
        let grades = GradeAverage.grades(of: subject.timetableID, in: database, period: period, today: today)
            .filter { $0.subjectID == subject.id }
        let rows = grades.map { grade -> Row in
            let exam = grade.examID.flatMap { id in database.exams.first { $0.id == id && !$0.isDeleted } }
            let title = EditorText.trimmedOrNil(grade.title) ?? exam.flatMap { EditorText.trimmedOrNil($0.title) }
                ?? renderer.string(forKey: "grades.untitled")
            let value = formatter.hundredths(grade.valueHundredths)
            let weight = grade.weightHundredths == 100 ? nil
                : renderer.format(key: "grades.weight", arguments: [.text(formatter.hundredths(grade.weightHundredths))])
            let date = formatter.date(grade.date, style: .weekdayDayMonth)
            return Row(id: grade.id, title: title, valueText: value, weightText: weight, dateText: date,
                       accessibilityLabel: [title, value, weight, date].compactMap { $0 }
                           .joined(separator: renderer.string(forKey: "a11y.separator")))
        }
        return SubjectGradesModel(averageText: GradeAverage.weighted(grades).map(formatter.gradeAverage),
                                  creditsText: subject.credits.map { formatter.credits($0.hundredths, renderer: renderer) },
                                  creditsEarned: subject.credits?.earned == true, rows: rows)
    }
}

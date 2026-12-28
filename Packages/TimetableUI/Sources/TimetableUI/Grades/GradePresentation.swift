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
}

/// The "Grades" page of one timetable.
public struct GradesModel: Equatable, Sendable {
    public struct SubjectRow: Equatable, Sendable, Identifiable {
        public let subject: SubjectSummary
        /// "1.50".
        public let averageText: String
        /// "3 grades".
        public let countText: String
        /// "Maths, average 1.50, 3 grades".
        public let accessibilityLabel: String
        public var id: Subject.ID { subject.id }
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
            let spoken = [subject.name, renderer.format(key: "a11y.grades.average", arguments: [.text(average)]), count]
            return SubjectRow(subject: SubjectSummary(subject), averageText: average, countText: count,
                              accessibilityLabel: spoken.joined(separator: renderer.string(forKey: "a11y.separator")))
        }
        let hasAny = !GradeAverage.grades(of: timetableID, in: database, period: .all, today: today).isEmpty
        return GradesModel(periods: periods, period: shown,
                           overallText: summary.overallHundredths.map(renderer.formatter.gradeAverage), rows: rows,
                           hasAnyGrade: hasAny)
    }

    /// Catalog key of a period's name.
    public static func periodKey(_ period: GradePeriod) -> String { "grades.period." + period.rawValue }

    static func periods(database: TabulaDatabase, timetableID: Timetable.ID, today: LocalDate) -> [GradePeriod] {
        GradePeriod.available(today: today, terms: database.terms.filter { $0.timetableID == timetableID })
    }

    /// Keys these models look up at runtime.
    public static let catalogKeys = GradePeriod.allCases.map(periodKey) + GradeDraft.Issue.allCases.map(\.l10nKey)
        + ["grades.count", "grades.weight", "grades.untitled", "a11y.grades.average", "a11y.separator"]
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
        return SubjectGradesModel(averageText: GradeAverage.weighted(grades).map(formatter.gradeAverage), rows: rows)
    }
}

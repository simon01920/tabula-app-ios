// Edit state of the grade editor: subject, name (optional), grade, weight, date. Pure, Linux-tested. The numbers are typed
// text, so decimal comma and point both work whatever the keyboard and language offer.
import Foundation
import TimetableCore

public struct GradeDraft: Equatable, Sendable {
    /// A problem that blocks saving.
    public enum Issue: String, CaseIterable, Equatable, Sendable {
        case noSubject, value, weight

        /// Catalog key of the explanation.
        public var l10nKey: String { "grades.editor.issue." + rawValue }
    }

    public let gradeID: Grade.ID
    public let isNew: Bool
    public private(set) var timetableID: Timetable.ID?
    public private(set) var subjectID: Subject.ID?
    public var title: String
    public var valueText: String
    public var weightText: String
    public var date: LocalDate
    public let examID: Exam.ID?
    private let base: Grade?

    /// Edits `grade`; `formatter` writes its numbers.
    public init(grade: Grade, formatter: TimetableFormatter) {
        gradeID = grade.id
        isNew = false
        base = grade
        timetableID = grade.timetableID
        subjectID = grade.subjectID
        title = grade.title
        valueText = formatter.hundredths(grade.valueHundredths)
        weightText = formatter.hundredths(grade.weightHundredths)
        date = grade.date
        examID = grade.examID
    }

    /// A new grade today; from a finished `exam` it takes the title and the exam's date.
    public init(newOn today: LocalDate, subject: Subject? = nil, exam: Exam? = nil, id: Grade.ID = Grade.ID(UUID())) {
        gradeID = id
        isNew = true
        base = nil
        timetableID = subject?.timetableID
        subjectID = subject?.id
        title = exam?.title ?? ""
        valueText = ""
        weightText = "1"
        date = exam.map { min($0.date, today) } ?? today
        examID = exam?.id
    }

    /// Chooses the subject (and with it the timetable).
    public mutating func setSubject(_ subject: Subject) {
        subjectID = subject.id
        timetableID = subject.timetableID
    }

    /// Problems that block saving, in display order.
    public var issues: [Issue] {
        var found: [Issue] = []
        if subjectID == nil || timetableID == nil { found.append(.noSubject) }
        if value == nil { found.append(.value) }
        if weight == nil { found.append(.weight) }
        return found
    }

    public var canSave: Bool { issues.isEmpty }

    /// The grade to store (`AppModel.apply(.upsert(_:))` stamps it), or `nil` while `issues` is not empty.
    public func makeGrade() -> Grade? {
        guard let timetableID, let subjectID, let value, let weight else { return nil }
        var grade = base ?? Grade(id: gradeID, meta: EditorEntities.placeholderMeta, timetableID: timetableID,
                                  subjectID: subjectID, valueHundredths: value, date: date, examID: examID)
        grade.timetableID = timetableID
        grade.subjectID = subjectID
        grade.title = title.trimmingCharacters(in: .whitespacesAndNewlines)
        grade.valueHundredths = value
        grade.weightHundredths = weight
        grade.date = date
        return grade
    }

    /// `makeGrade()` against the grade stored now: one deleted meanwhile is not brought back, and an exam link cleared
    /// meanwhile (exam deleted) stays cleared.
    public func gradeForSave(stored: Grade?) -> EditorSaveMerge<Grade>? {
        guard var grade = makeGrade() else { return nil }
        guard let stored else { return isNew ? .save(grade) : .deletedMeanwhile }
        if stored.isDeleted { return .deletedMeanwhile }
        grade.examID = stored.examID
        return .save(grade)
    }

    private var value: Int? { Self.hundredths(from: valueText).flatMap { Grade.valueRange.contains($0) ? $0 : nil } }
    private var weight: Int? { Self.hundredths(from: weightText).flatMap { Grade.weightRange.contains($0) ? $0 : nil } }

    /// Parses "1", "1.5", "1,25", "92" (also full-width digits) into hundredths; `nil` for anything else, more than two
    /// decimals included.
    public static func hundredths(from text: String) -> Int? {
        let parts = text.trimmingCharacters(in: .whitespacesAndNewlines)
            .split(omittingEmptySubsequences: false) { ".,．，".contains($0) }
        guard (1...2).contains(parts.count), (1...6).contains(parts[0].count) else { return nil }
        let decimals = parts.count == 2 ? String(parts[1]) : "0"
        guard (1...2).contains(decimals.count) else { return nil }
        var result = 0
        for character in String(parts[0]) + decimals + (decimals.count == 1 ? "0" : "") {
            guard let digit = character.wholeNumberValue, (0...9).contains(digit) else { return nil }
            result = result * 10 + digit
        }
        return result
    }
}

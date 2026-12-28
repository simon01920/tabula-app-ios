import Foundation

/// A grade in a subject (STUDENT_TOOLS §5). Any numeric scale (1–5, 1–6, 0–20, percent); value and weight are integers in
/// hundredths, so stored bytes and averages are equal on every platform. Synced and in backups, never shared or exported.
public struct Grade: SyncEntity {
    public typealias ID = EntityID<Grade>
    public static let entityType: EntityType = .grade

    /// Valid values of `valueHundredths` (0…1000).
    public static let valueRange = 0...100_000
    /// Valid values of `weightHundredths` (0.01…100).
    public static let weightRange = 1...10_000

    /// Stable identifier.
    public var id: ID
    /// Sync metadata.
    public var meta: EntityMeta
    /// The subject's timetable.
    public var timetableID: Timetable.ID
    /// The subject.
    public var subjectID: Subject.ID
    /// What it was for (user text, may be empty).
    public var title: String
    /// The grade × 100 (1.5 = 150).
    public var valueHundredths: Int
    /// The weight × 100 (1 = 100).
    public var weightHundredths: Int
    /// When it was given.
    public var date: LocalDate
    /// The exam it was given for, if any.
    public var examID: Exam.ID?

    /// Creates a grade.
    public init(id: ID, meta: EntityMeta, timetableID: Timetable.ID, subjectID: Subject.ID, title: String = "",
                valueHundredths: Int, weightHundredths: Int = 100, date: LocalDate, examID: Exam.ID? = nil) {
        self.id = id
        self.meta = meta
        self.timetableID = timetableID
        self.subjectID = subjectID
        self.title = title
        self.valueHundredths = valueHundredths
        self.weightHundredths = weightHundredths
        self.date = date
        self.examID = examID
    }

    /// `false` for damaged foreign data, which averages leave out.
    public var isInRange: Bool {
        Self.valueRange.contains(valueHundredths) && Self.weightRange.contains(weightHundredths)
    }
}

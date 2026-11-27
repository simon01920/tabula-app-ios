// What the absence screens say (A2, human decisions 2026-11-27): a record of missed lessons, never attendance.
// Pure, Linux-tested. Counting is A1's (`AbsenceCounter`, TimetableCore); this file only turns its results into
// catalog phrases (full phrases with plural variations, never concatenated fragments), sorts groups by urgency and
// names the counted period.
import Foundation
import TimetableCore

/// Presentation of absence counts.
public enum AbsencePresentation {
    /// Every key this type renders (for `DynamicL10nKeys`-style checks and the catalog).
    public static let catalogKeys = [
        "absences.line.used", "absences.line.reached", "absences.line.over", "absences.line.count",
        "absences.line.missed", "absences.group.typed", "absences.period.footer", "absences.period.schoolYear",
        "absences.period.range", "absences.period.currentTerm", "absences.error.notStarted",
        "absences.error.notScheduled", "absences.error.cancelled", "absences.error.lessonNotFound",
    ]

    /// The alert message for a refused mark (`MutationError.absenceRejected`).
    public static func rejectionKey(_ rejection: AbsenceRecorder.Rejection) -> String {
        switch rejection {
        case .notStarted: return "absences.error.notStarted"
        case .notScheduled: return "absences.error.notScheduled"
        case .cancelled: return "absences.error.cancelled"
        case .lessonNotFound: return "absences.error.lessonNotFound"
        }
    }

    /// Subjects by ID for naming courses: every subject, a live one preferred over a tombstone with the same ID, so a
    /// course whose subject was deleted keeps its name (its records still count under the snapshot).
    public static func subjectsByID(_ subjects: [Subject]) -> [Subject.ID: Subject] {
        Dictionary(subjects.map { ($0.id, $0) }, uniquingKeysWith: { first, second in first.isDeleted ? second : first })
    }

    /// The occurrences marked absent in `timetableID`, or none while tracking is off (the switch hides every mark but
    /// keeps the records).
    public static func markedOccurrences(in database: TabulaDatabase?, timetableID: Timetable.ID) -> Set<OccurrenceID> {
        guard let database, database.settings.absenceSettings.isEnabled else { return [] }
        return Set(database.absences.filter { !$0.isDeleted && $0.timetableID == timetableID }.map(\.occurrenceID))
    }

    /// The one-line summary of a group: "1 of 2 absences used · 1 remaining", "2 of 2 · allowance reached",
    /// "3 of 2 · 1 over", or "2 absences" without an allowance. Never a negative remaining.
    public static func line(_ count: AbsenceGroupCount, renderer: LocalizedTextRenderer) -> String {
        line(count: count.count, allowance: count.allowance, renderer: renderer)
    }

    /// `line(_:renderer:)` for `count` absences against `allowance` (`nil` = "2 absences").
    public static func line(count: Int, allowance: Int?, renderer: LocalizedTextRenderer) -> String {
        let used = Int64(count)
        switch AbsenceState(count: count, allowance: allowance) {
        case .noAllowance:
            return renderer.format(key: "absences.line.count", arguments: [.integer(used)])
        case .under(let remaining):
            // Plural on argument 1 (the allowance: "of 2 absences"), the other numbers positional.
            return renderer.format(key: "absences.line.used", arguments: [
                .integer(Int64(allowance ?? 0)), .integer(used), .integer(Int64(remaining))])
        case .reached:
            return renderer.format(key: "absences.line.reached", arguments: [
                .integer(used), .integer(Int64(allowance ?? 0))])
        case .exceeded(let by):
            return renderer.format(key: "absences.line.over", arguments: [
                .integer(used), .integer(Int64(allowance ?? 0)), .integer(Int64(by))])
        }
    }

    /// "N missed lessons" (overall mode).
    public static func total(_ count: Int, renderer: LocalizedTextRenderer) -> String {
        renderer.format(key: "absences.line.missed", arguments: [.integer(Int64(count))])
    }

    /// The status symbol of a group: reached and exceeded get one (so the state is never carried by colour alone);
    /// below the allowance or without one there is none.
    public static func symbol(_ state: AbsenceState) -> AppSymbol? {
        switch state {
        case .reached: return .absenceLimitReached
        case .exceeded: return .absenceLimitExceeded
        case .under, .noAllowance: return nil
        }
    }

    /// "Matematika · Seminar", or the subject alone for lessons without a type. Unknown types show their raw value.
    public static func groupName(_ group: AbsenceGroup, subjects: [Subject.ID: Subject],
                                 renderer: LocalizedTextRenderer) -> String {
        let subject = subjects[group.subjectID]?.name ?? ""
        guard let type = group.lessonType else { return subject }
        let typeName = VisibleLessonFields.nameKey(of: type).map(renderer.string(forKey:)) ?? type.rawValue
        return renderer.format(key: "absences.group.typed", arguments: [.text(subject), .text(typeName)])
    }

    /// Most urgent first: over the allowance (most over first), at it, below it (fewest remaining first), then groups
    /// without an allowance (most absences first). Ties: the subjects' display order (`SubjectOrder`), then the type key.
    public static func sortedByUrgency(_ groups: [AbsenceGroupCount], subjects: [Subject.ID: Subject],
                                       locale: Locale) -> [AbsenceGroupCount] {
        func rank(_ count: AbsenceGroupCount) -> (Int, Int) {
            switch count.state {
            case .exceeded(let by): return (0, -by)
            case .reached: return (1, 0)
            case .under(let remaining): return (2, remaining)
            case .noAllowance: return (3, -count.count)
            }
        }
        return groups.sorted { a, b in
            let (ra, rb) = (rank(a), rank(b))
            if ra != rb { return ra < rb }
            if a.group.subjectID != b.group.subjectID, let sa = subjects[a.group.subjectID], let sb = subjects[b.group.subjectID] {
                if SubjectOrder.precedes(sa, sb, locale: locale) { return true }
                if SubjectOrder.precedes(sb, sa, locale: locale) { return false }
            }
            return a.group < b.group
        }
    }

    /// The name of the counted period: the term's name, "School year 2026/27", or a date range. `today` decides which
    /// term is current, as in `AbsencePeriod.dateRange(today:terms:)`.
    public static func periodName(_ period: AbsencePeriod, range: LocalDateRange, terms: [Term], today: LocalDate,
                                  renderer: LocalizedTextRenderer) -> String {
        let live = terms.filter { !$0.isDeleted }
        func termName(_ term: Term) -> String {
            let name = term.name.trimmingCharacters(in: .whitespacesAndNewlines)
            return name.isEmpty ? renderer.string(forKey: "absences.period.currentTerm") : name
        }
        switch period {
        case .range:
            return renderer.format(key: "absences.period.range", arguments: [
                .text(renderer.formatter.date(range.start)), .text(renderer.formatter.date(range.end))])
        case .term, .currentTerm:
            // The term the range came from (a deleted term falls back to the current one, which `range` reflects).
            if let term = live.first(where: { $0.range == range }) { return termName(term) }
            return schoolYearName(range, renderer: renderer)
        case .schoolYear, .unknown:
            return schoolYearName(range, renderer: renderer)
        }
    }

    /// "Period: Winter semester 2026/27" (always shown with a count).
    public static func periodFooter(_ name: String, renderer: LocalizedTextRenderer) -> String {
        renderer.format(key: "absences.period.footer", arguments: [.text(name)])
    }

    /// "School year 2026/27" for a 1 Sep – 31 Aug range.
    static func schoolYearName(_ range: LocalDateRange, renderer: LocalizedTextRenderer) -> String {
        let start = range.start.year
        let next = (start + 1) % 100
        let years = "\(start)/\(next < 10 ? "0" : "")\(next)"
        return renderer.format(key: "absences.period.schoolYear", arguments: [.text(years)])
    }
}

import Foundation

// One-time events of a calendar import (STUDENT_TOOLS.md §4.1, "Pick in the preview"): listed apart from the weekly lessons,
// each with a suggestion; the student's choice per event goes into `ICSImportResult.payload(choices:)`. Nothing becomes an exam
// unseen. Android and the desktop copy these rules; keep them and the spec in step.

/// What the student does with one single event.
public enum ICSSingleChoice: String, CaseIterable, Hashable, Sendable {
    /// An exam of the new timetable.
    case exam
    /// A lesson on that one date, exactly as the import has always made it.
    case lesson
    /// Nothing.
    case leaveOut

    public var l10nKey: String { "import.calendar.single.choice." + rawValue }
}

/// An event of the file that is no weekly lesson: it occurs once in its slot, or its name or category says exam.
public struct ICSSingleEvent: Hashable, Sendable {
    public var date: LocalDate
    /// `nil` for an exam day without a time (an all-day event).
    public var start: LocalTime?
    public var end: LocalTime?
    /// The title as the import reads it (lesson type words taken out).
    public var subject: String
    public var lessonType: LessonType?
    public var room: String?
    /// The kind its SUMMARY or CATEGORIES names (`ICSSchoolText.suggestedExamKind`); `nil` = suggested as a single lesson.
    public var examKind: ExamKind?

    public var suggestion: ICSSingleChoice { examKind == nil ? .lesson : .exam }
    /// What the student may pick: a day without a time can be no lesson.
    public var choices: [ICSSingleChoice] { start == nil ? [.exam, .leaveOut] : ICSSingleChoice.allCases }

    /// The occurrence it is among `ICSImportResult.occurrences`; `nil` for an all-day event.
    var occurrence: ICSOccurrence? {
        guard let start, let end else { return nil }
        return ICSOccurrence(date: date, start: start, end: end, subject: subject, lessonType: lessonType, room: room)
    }
}

extension ICSImportResult {
    /// The suggestions, one per `singles` element.
    public var suggestedChoices: [ICSSingleChoice] { singles.map(\.suggestion) }

    /// The timetable with `choices` applied, one per `singles` element in order (missing ones = the suggestion; a choice the
    /// event does not offer = `.leaveOut`). `.lesson` for every timed event gives exactly `payload`, byte for byte.
    ///
    /// The lessons are made from the occurrences that stay lessons, as `payload` is from all of them (so the timetable resolves
    /// to exactly those). None left: a timetable without lessons that keeps `payload`'s name and times, or `.noLessons` when
    /// no exam was chosen either. Each exam: title = the event's title, kind = its suggestion or `.written`, date, start, end
    /// and room of the event, subject = `examSubject`. Over a share format limit (1,000 exams) → `.tooLarge`.
    public func payload(choices: [ICSSingleChoice]) throws(ICSImportError) -> SharePayloadV1 {
        var removed: Set<ICSOccurrence> = [], exams: [ICSSingleEvent] = []
        for (index, single) in singles.enumerated() {
            let wanted = choices.indices.contains(index) ? choices[index] : single.suggestion
            let choice = single.choices.contains(wanted) ? wanted : .leaveOut
            if choice != .lesson, let occurrence = single.occurrence { removed.insert(occurrence) }
            if choice == .exam { exams.append(single) }
        }
        let kept = removed.isEmpty ? occurrences : occurrences.filter { !removed.contains($0) }
        var result: SharePayloadV1
        if removed.isEmpty {
            result = payload
        } else if kept.isEmpty {
            guard !exams.isEmpty else { throw .noLessons }
            result = SharePayloadV1(timetable: ShareTimetable(name: payload.timetable.name, timeStructure: payload.timetable.timeStructure))
        } else {
            result = ICSTimetable.payload(kept, name: payload.timetable.name, breakName: breakName)
        }
        guard !exams.isEmpty else { return result }
        result.includesTasks = true
        result.exams = exams.map { single in
            ShareExam(title: single.subject, kind: single.examKind ?? .written, subject: Self.examSubject(single.subject, in: result.subjects),
                      date: single.date, start: single.start, end: single.end, room: single.room)
        }
        do {
            _ = try result.validate()
        } catch {
            if case .tooMany = error { throw .tooLarge }
            throw .damaged
        }
        return result
    }

    /// The subject of an exam titled `title`: the subject whose name, folded (`ImportText.fold`) and cut into words (runs of
    /// letters and digits), appears as consecutive words of the folded title ("Lineárna algebra" in "LINEÁRNA ALGEBRA – písomka").
    /// Of several, the one with the most words, then the first. None → `nil`: an exam never adds a subject.
    /// shortcut: Japanese and Chinese titles have no spaces, so only a title that is exactly the subject matches; upgrade with a
    /// word segmenter if such calendars turn up.
    static func examSubject(_ title: String, in subjects: [ShareSubject]) -> Int? {
        func words(_ text: String) -> [String] {
            ImportText.fold(text).split(whereSeparator: { !$0.isLetter && !$0.isNumber }).map(String.init)
        }
        let titleWords = words(title)
        var best: (index: Int, count: Int)?
        for (index, subject) in subjects.enumerated() {
            let name = words(subject.name)
            guard !name.isEmpty, name.count <= titleWords.count, name.count > best?.count ?? 0,
                  (0...(titleWords.count - name.count)).contains(where: { Array(titleWords[$0..<($0 + name.count)]) == name }) else { continue }
            best = (index, name.count)
        }
        return best?.index
    }

    /// The single events of sorted `occurrences`: those whose slot (weekday, start, end, subject, type, room) has only their date,
    /// and those `examKinds` names; plus `examDays`, each (date, title, type, room) once. Ascending by date, all-day first, then
    /// start, end, subject, type, room.
    static func singles(_ occurrences: [ICSOccurrence], examKinds: [ICSOccurrence: ExamKind], examDays: [ICSSingleEvent]) -> [ICSSingleEvent] {
        struct Slot: Hashable {
            var weekday: Weekday, start: LocalTime, end: LocalTime, subject: String, type: LessonType?, room: String?
        }
        func slot(_ item: ICSOccurrence) -> Slot {
            Slot(weekday: item.date.weekday, start: item.start, end: item.end, subject: item.subject, type: item.lessonType, room: item.room)
        }
        var counts: [Slot: Int] = [:]
        for item in occurrences { counts[slot(item), default: 0] += 1 }
        var seen: Set<ICSSingleEvent> = []
        var days: [ICSSingleEvent] = []
        for day in examDays {
            var key = day
            key.examKind = nil
            if seen.insert(key).inserted { days.append(day) }
        }
        let timed = occurrences.filter { examKinds[$0] != nil || counts[slot($0)] == 1 }.map {
            ICSSingleEvent(date: $0.date, start: $0.start, end: $0.end, subject: $0.subject, lessonType: $0.lessonType, room: $0.room,
                           examKind: examKinds[$0])
        }
        func key(_ item: ICSSingleEvent) -> (LocalDate, Int, Int, String, String, String) {
            (item.date, item.start?.minuteOfDay ?? -1, item.end?.minuteOfDay ?? -1, item.subject, item.lessonType?.rawValue ?? "", item.room ?? "")
        }
        return (days + timed).sorted { key($0) < key($1) }
    }
}

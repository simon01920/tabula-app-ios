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

/// An event of the file that is no weekly lesson (it occurs once in its slot), or whose name or category says exam.
public struct ICSSingleEvent: Hashable, Sendable {
    public var date: LocalDate
    /// `nil` for an exam day without a time (an all-day event).
    public var start: LocalTime?
    public var end: LocalTime?
    /// The title as the import reads it (lesson type words taken out).
    public var subject: String
    public var lessonType: LessonType?
    public var room: String?
    /// The kind its SUMMARY or CATEGORIES names (`ICSSchoolText.suggestedExamKind`); the kind when it is chosen as an exam.
    public var examKind: ExamKind?
    /// Exam when it names a kind and its event has at most 2 dates (a weekly "Test Driven Development" stays a lesson, a one-off
    /// exam at a lesson's usual slot is an exam), or for an exam day; else Single Lesson.
    public var suggestion: ICSSingleChoice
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
    /// to exactly those). None left: a timetable without lessons that keeps `payload`'s name and times; without an exam either
    /// → `.noLessons`. Each exam: title = the event's title, kind = its `examKind` or `.written`, date, start, end and room of the
    /// event, subject = `examSubject`. Over a share format limit (1,000 exams) → `.tooLarge`.
    public func payload(choices: [ICSSingleChoice]) throws(ICSImportError) -> SharePayloadV1 {
        let result = draft(choices: choices)
        guard !result.lessons.isEmpty || !result.exams.isEmpty else { throw .noLessons }
        guard result != payload else { return payload }   // checked by `ICSImport.result`
        do {
            _ = try result.validate()
        } catch {
            if case .tooMany = error { throw .tooLarge }
            throw .damaged
        }
        return result
    }

    /// What `payload(choices:)` makes, before its checks: the counts of choices that cannot be imported.
    public func draft(choices: [ICSSingleChoice]) -> SharePayloadV1 {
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
            result = ICSTimetable.withoutLessons(name: payload.timetable.name, timeStructure: payload.timetable.timeStructure)
        } else {
            result = ICSTimetable.payload(kept, name: payload.timetable.name, breakName: breakName)
        }
        guard !exams.isEmpty else { return result }
        result.includesTasks = true
        result.exams = exams.map { single in
            ShareExam(title: single.subject, kind: single.examKind ?? .written, subject: Self.examSubject(single.subject, in: result.subjects),
                      date: single.date, start: single.start, end: single.end, room: single.room)
        }
        return result
    }

    /// The subject of an exam titled `title`: the subject whose name, folded (`ImportText.fold`) and cut into words (runs of
    /// letters and digits), appears as consecutive words of the folded title ("Lineárna algebra" in "LINEÁRNA ALGEBRA – písomka").
    /// A name of 2 letters or fewer ("IT", "M") matches only the whole title. Of several, the one with the most words; a tie →
    /// `nil`: an exam never adds a subject and never guesses between two. No subject at all: word **stems** (Slovak and Czech
    /// inflect, "Zápočet z fyziky" names "Fyzika"): two words match when equal, or when after their common beginning (4+ letters)
    /// the subject word ends in a nominative ending and the title word in a case ending (`stemEndings`); a subject (over 2
    /// letters) whose words all match consecutive title words this way is taken only when it is the one such subject.
    /// shortcut: Japanese and Chinese titles have no spaces, so only a title that is exactly the subject matches; upgrade with a
    /// word segmenter if such calendars turn up.
    static func examSubject(_ title: String, in subjects: [ShareSubject]) -> Int? { examSubject(title, names: subjects.map(\.name)) }

    static func examSubject(_ title: String, names: [String]) -> Int? {
        func words(_ text: String) -> [String] {
            ImportText.fold(text).split(whereSeparator: { !$0.isLetter && !$0.isNumber }).map(String.init)
        }
        let titleWords = words(title)
        var best: [Int] = [], bestCount = 0
        for (index, subject) in names.enumerated() {
            let name = words(subject)
            guard !name.isEmpty, name.count <= titleWords.count, name.count >= bestCount else { continue }
            let matches = name.joined().count <= 2 ? name == titleWords
                : (0...(titleWords.count - name.count)).contains { Array(titleWords[$0..<($0 + name.count)]) == name }
            guard matches else { continue }
            if name.count > bestCount { (best, bestCount) = ([index], name.count) } else { best.append(index) }
        }
        guard best.isEmpty else { return best.count == 1 ? best[0] : nil }
        func isStem(_ titleWord: String, _ subjectWord: String) -> Bool {
            let common = zip(titleWord, subjectWord).prefix { $0 == $1 }.count
            return titleWord == subjectWord || common >= 4 && stemEndings.subject.contains(String(subjectWord.dropFirst(common)))
                && stemEndings.title.contains(String(titleWord.dropFirst(common)))
        }
        let stemmed = names.indices.filter { index in
            let name = words(names[index])
            guard !name.isEmpty, name.joined().count > 2, name.count <= titleWords.count else { return false }
            return (0...(titleWords.count - name.count)).contains { start in zip(titleWords[start...], name).allSatisfy(isStem) }
        }
        return stemmed.count == 1 ? stemmed[0] : nil
    }

    /// A calendar's exams (a chosen result with exams and no lessons) for the existing timetable `timetableID` of `database`
    /// (STUDENT_TOOLS.md §4.1): each gets the subject of THAT timetable that `examSubject` finds by its title (the payload's own
    /// subject is ignored), new IDs and metadata. An exam already there — same title, date and start in that timetable, or
    /// earlier in `shared` — is skipped and counted. Nothing else is read or made; the caller appends `exams`.
    public static func exams<G: IDGenerator, C: TimestampClock>(_ shared: [ShareExam], into timetableID: Timetable.ID,
                                                              of database: TabulaDatabase, ids: inout G, clock: inout C,
                                                              now: Date) -> (exams: [Exam], skipped: Int) {
        let subjects = database.subjects.filter { $0.timetableID == timetableID && !$0.isDeleted }
        let names = subjects.map(\.name)
        var seen = Set(database.exams.filter { $0.timetableID == timetableID && !$0.isDeleted }.map { ExamKey(title: ImportText.fold($0.title), date: $0.date, start: $0.start) })
        var exams: [Exam] = [], skipped = 0
        for item in shared {
            guard seen.insert(ExamKey(title: ImportText.fold(item.title), date: item.date, start: item.start)).inserted else {
                skipped += 1
                continue
            }
            exams.append(Exam(id: ids.next(), meta: .created(at: clock.tick(now: now)), timetableID: timetableID,
                              subjectID: examSubject(item.title, names: names).map { subjects[$0].id }, title: item.title, kind: item.kind,
                              date: item.date, start: item.start, end: item.end, room: item.room, building: item.building,
                              topics: item.topics, notes: item.notes))
        }
        return (exams, skipped)
    }

    /// What makes an exam "already there" (`exams(_:into:of:…)`); the title folded, so "Math Exam" is "math exam".
    private struct ExamKey: Hashable {
        var title: String, date: LocalDate, start: LocalTime?
    }

    /// Slovak and Czech endings (folded): a subject's name (nominative) and the same word in a title (other cases).
    static let stemEndings = (subject: Set(["", "a", "o", "e", "y", "ia", "ie"]),
                              title: Set(["a", "e", "i", "o", "u", "y", "ou", "om", "ej", "ov", "ie", "ii", "iu", "ami", "ach"]))

    /// The single events of sorted `occurrences`: those whose slot (weekday, start, end, subject, type, room) has only their date,
    /// and those `examKinds` names; plus `examDays`, each (date, title, type, room) once. Ascending by date, all-day first, then
    /// start, end, subject, type, room.
    static func singles(_ occurrences: [ICSOccurrence], examKinds: [ICSOccurrence: (kind: ExamKind, eventDates: Int)],
                        examDays: [ICSSingleEvent]) -> [ICSSingleEvent] {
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
                           examKind: examKinds[$0]?.kind, suggestion: (examKinds[$0]?.eventDates ?? .max) <= 2 ? .exam : .lesson)
        }
        func key(_ item: ICSSingleEvent) -> (LocalDate, Int, Int, String, String, String) {
            (item.date, item.start?.minuteOfDay ?? -1, item.end?.minuteOfDay ?? -1, item.subject, item.lessonType?.rawValue ?? "", item.room ?? "")
        }
        return (days + timed).sorted { key($0) < key($1) }
    }
}

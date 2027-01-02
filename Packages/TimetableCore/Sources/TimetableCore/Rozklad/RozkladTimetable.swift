import Foundation

/// Dated lessons of one group as a `SchoolSnapshot` and the plan for the database (SCHOOL_SYNC_ROZKLAD §3, §4). **The app layer
/// uses only `plan(stored:answer:request:selection:now:database:timetableID:confirmed:)`**: it fixes today once, in Kyiv, for
/// both the stored snapshot it hands the planner and the planner itself, and takes the dates from the request.
public enum RozkladTimetable {
    /// Part of every derived ID.
    public static let source = "psrozklad"
    public static let noTimeKey = "rozklad.notice.noTime"
    public static let borrowedTimesKey = "rozklad.notice.borrowedTimes"
    public static let leftOutKey = "rozklad.notice.leftOut"
    public static let noLessonsInPeriodKey = "rozklad.status.noLessons"
    public static let notAffiliatedKey = "rozklad.notAffiliated"
    public static var allL10nKeys: [String] {
        RozkladError.allCases.map(\.l10nKey) + [noTimeKey, borrowedTimesKey, leftOutKey, noLessonsInPeriodKey, notAffiliatedKey]
    }

    /// What the user chose: the group by ID (the request and the scope) and by name (checked against every answer), and the
    /// subgroup or stream texts (`RozkladLesson.group`) they do not attend.
    public struct Selection: Codable, Hashable, Sendable {
        public var groupID: String
        public var groupName: String
        public var hiddenGroups: Set<String>

        public init(groupID: String, groupName: String, hiddenGroups: Set<String> = []) {
            self.groupID = groupID
            self.groupName = groupName
            self.hiddenGroups = hiddenGroups
        }

        public init(_ group: RozkladGroup) { self.init(groupID: group.id, groupName: group.name) }

        enum CodingKeys: String, CodingKey { case groupID, groupName, hiddenGroups }

        /// A stored selection is checked like an answer: an ID that is not an ID, or an empty name, does not load (choose again).
        public init(from decoder: any Decoder) throws {
            let values = try decoder.container(keyedBy: CodingKeys.self)
            groupID = try values.decode(String.self, forKey: .groupID)
            groupName = try values.decode(String.self, forKey: .groupName)
            hiddenGroups = try values.decodeIfPresent(Set<String>.self, forKey: .hiddenGroups) ?? []
            guard RozkladRequest.isGroupID(groupID), RozkladLesson.clean(groupName) == groupName, hiddenGroups.count <= 500 else {
                throw DecodingError.dataCorrupted(.init(codingPath: decoder.codingPath, debugDescription: "not a group"))
            }
        }
    }

    /// What was left out or filled in, counted for the preview.
    public struct LeftOut: Hashable, Sendable {
        /// Lessons without a real time ("00:00-00:00") that no lesson of the same date and pair number gives one, and lessons
        /// whose own times are no lesson ("23:00-01:00"): the snapshot has no all-day lesson, so they are not shown.
        public var noTime = 0
        /// Lessons without a real time that took the time of the same pair on the same date.
        public var borrowedTimes = 0
        /// Rows without a subject or readable date.
        public var unreadable = 0
        /// Rows dated outside the asked dates (a server that ignores them): not read, no notice.
        public var outsideRange = 0
        /// Cancelled by the university: kept and shown as cancelled.
        public var cancelled = 0
        /// Of a subgroup or stream the user hides.
        public var hidden = 0

        public init() {}

        /// The notices to show, in order.
        public var texts: [LocalizedText] {
            [(RozkladTimetable.noTimeKey, noTime), (RozkladTimetable.borrowedTimesKey, borrowedTimes), (RozkladTimetable.leftOutKey, unreadable)]
                .filter { $0.1 > 0 }.map { LocalizedText(key: $0.0, args: [.integer($0.1)]) }
        }
    }

    /// The result of `plan`.
    public struct Sync: Hashable, Sendable {
        /// Apply this (it may be empty).
        public var plan: SchoolSyncPlan
        /// Store this once the plan is applied, with the selection and the university.
        public var snapshot: SchoolSnapshot
        public var leftOut: LeftOut
        /// Today at the university, the day this plan was made for.
        public var today: LocalDate
        /// No lesson from today on in the asked dates, and none stored there (holidays): nothing was written; show
        /// `noLessonsInPeriodKey` as the status and keep refreshing as usual. On a first connect the planner asks instead.
        public var noLessonsInPeriod: Bool
    }

    /// A programming error of the caller: `plan` got a request that was not built for the selection's group, or for the
    /// university and group of the stored snapshot. Nothing was written; never shown to the user as a school's answer.
    public enum Misuse: Error, Hashable, Sendable { case requestDoesNotMatch }

    /// The subgroup and stream texts of an answer, sorted (what the user may hide).
    public static func groupTexts(_ lessons: RozkladLessons) -> [String] {
        Set(lessons.lessons.compactMap(\.group)).sorted { $0.compare($1, options: [.numeric, .caseInsensitive]) == .orderedAscending }
    }

    /// **The one entry point.** `answer` is the answer to `request` (a `RozkladRequest.lessons`; a group-list request is
    /// `unreadable`), `stored` the snapshot stored after the last applied plan (`nil` on a first connect), `now` the moment of
    /// the refresh: today is counted in Kyiv (`RozkladRequest.today(at:)`), whatever the phone's zone.
    ///
    /// Throws `RozkladError.groupRenamed` (the answer names another group: nothing is written, ask) or the planner's
    /// `SchoolSyncError` (`suspiciousAnswer`, `noLessons` on a first connect, …; `confirmed: true` applies anyway), or `Misuse`
    /// when `request` was not built for `selection.groupID` and the stored snapshot's university.
    public static func plan(stored: SchoolSnapshot?, answer: RozkladLessons, request: RozkladRequest, selection: Selection, now: Date,
                            database: TabulaDatabase, timetableID: Timetable.ID, confirmed: Bool = false) throws -> Sync {
        guard let range = request.range else { throw RozkladError.unreadable }
        guard request.groupID == selection.groupID,
              stored.map({ $0.source == source && $0.scope == request.university.key + "|group:" + selection.groupID }) ?? true else {
            throw Misuse.requestDoesNotMatch
        }
        let today = RozkladRequest.today(at: now)
        var (current, leftOut) = try snapshot(request.university, selection: selection, lessons: answer, range: range, today: today, previous: stored)
        // On a refresh the past is frozen for changes too: the planner does not freeze them, and the answer still holds last week's,
        // so a cancellation the user removed there would come back. Dropped on both sides, past changes are neither added nor
        // removed; a first connect writes them.
                if stored != nil { current.changes?.items.removeAll { $0.date < today } }
        let previous = plannerPrevious(stored, today: today)
        let upcoming = { (snapshot: SchoolSnapshot?) in snapshot?.timetable?.lessons.contains { ($0.validity?.end ?? today) >= today } ?? false }
        if let stored, !upcoming(previous), !upcoming(current) {
            return Sync(plan: SchoolSyncPlan(), snapshot: stored, leftOut: leftOut, today: today, noLessonsInPeriod: true)
        }
        let plan = try SchoolSyncPlanner.plan(previous: previous, current: current, database: database, timetableID: timetableID,
                                              confirmed: confirmed, today: today)
        return Sync(plan: plan, snapshot: current.keepingUnread(from: stored), leftOut: leftOut, today: today, noLessonsInPeriod: false)
    }

    /// The snapshot of `lessons`, the answer to a request for `range`. Throws `groupRenamed` when the answer names another group
    /// than the selection.
    ///
    /// `previous`: the stored snapshot. Its lessons from `today` on that lie outside `range` were not asked for, so they are kept
    /// as they were (a refresh of other weeks never deletes them).
    ///
    /// A cancelled lesson stays a lesson, with a `.cancel` change on its date (the user's notes stay on it). An empty answer gives
    /// a timetable without lessons (inside `range`).
    static func snapshot(_ university: RozkladUniversity, selection: Selection, lessons answer: RozkladLessons, range: LocalDateRange,
                         today: LocalDate, previous: SchoolSnapshot? = nil) throws(RozkladError) -> (SchoolSnapshot, LeftOut) {
        if let object = answer.object, ImportText.fold(object) != ImportText.fold(selection.groupName) { throw .groupRenamed }
        var leftOut = LeftOut()
        leftOut.unreadable = answer.unreadable
        // The times each pair number has on each date in the answer's timed whole-pair lessons, when they all agree there.
        struct Pair: Hashable { var date: LocalDate, number: Int }
        var bells: [Pair: (LocalTime, LocalTime)?] = [:]
        for lesson in answer.lessons where lesson.half == nil {
            guard let number = lesson.number, let start = lesson.start, let end = lesson.end else { continue }
            let pair = Pair(date: lesson.date, number: number)
            if let known = bells[pair] { if let known, known != (start, end) { bells[pair] = .some(nil) } } else { bells[pair] = (start, end) }
        }
        var subjects: [String: SchoolSubject] = [:]
        var lessons: [SchoolLesson] = [], cancels: [SchoolChange] = []
        var seen: [String: Int] = [:]
        for lesson in answer.lessons {
            guard let subject = lesson.subject else { leftOut.unreadable += 1; continue }
            guard range.contains(lesson.date) else { leftOut.outsideRange += 1; continue }
            if let group = lesson.group, selection.hiddenGroups.contains(group) { leftOut.hidden += 1; continue }
            var times = lesson.start.flatMap { start in lesson.end.map { (start, $0) } }
            if times == nil, !lesson.badTime, lesson.half == nil, let number = lesson.number, let bell = bells[Pair(date: lesson.date, number: number)] ?? nil,
               bell.0 < bell.1 {
                times = bell
                leftOut.borrowedTimes += 1
            }
            guard let (start, end) = times else { leftOut.noTime += 1; continue }
            let subjectID = "name:" + ImportText.fold(subject)
            // Spellings that fold alike ("Вища математика", "вища математика"): the same one whatever the server's order.
            if subjects[subjectID].map({ subject < $0.name }) ?? true { subjects[subjectID] = SchoolSubject(externalID: subjectID, name: subject) }
            let slot = lesson.number.map { "n\($0)" } ?? "\(start.isoString)-\(end.isoString)"
            var id = [lesson.date.isoString, slot, lesson.half ?? "", subjectID, lesson.kind ?? "", lesson.group ?? ""].joined(separator: "|")
            // Rows that differ only in teacher or room (two teachers of one lab): "#2", "#3" by their place in the answer, so a
            // substitution on one of them never swaps the two.
            seen[id, default: 0] += 1
            if seen[id]! > 1 { id += "#\(seen[id]!)" }
            lessons.append(SchoolLesson(externalID: id, subjectID: subjectID, weekday: lesson.date.weekday, start: start, end: end,
                                        validity: LocalDateRange(start: lesson.date, end: lesson.date), room: lesson.room,
                                        teacher: lesson.teacher, lessonType: lesson.kind.map(lessonType), groups: lesson.group))
            if lesson.cancelled {
                leftOut.cancelled += 1
                cancels.append(SchoolChange(externalID: "\(lesson.date.isoString)|\(id)", date: lesson.date, kind: .cancel, lessonID: id))
            }
        }
        let scope = university.key + "|group:" + selection.groupID
        // Weeks not asked for keep what the last answer had there.
        let kept = (previous?.source == source && previous?.scope == scope ? previous?.timetable?.lessons ?? [] : []).filter { lesson in
            guard let day = lesson.validity?.start, lesson.start != nil else { return false }
            return day >= today && !range.contains(day)
        }
        lessons += kept
        var snapshot = SchoolSnapshot(source: source, scope: scope, name: selection.groupName,
                                      subjects: subjects.values.sorted { ($0.name, $0.externalID) < ($1.name, $1.externalID) },
                                      timetable: SchoolTimetable(periods: [], days: Weekday.workweek.union(lessons.map(\.weekday)),
                                                                 lessons: lessons.sorted { ($0.validity!.start, $0.start!, $0.externalID) < ($1.validity!.start, $1.start!, $1.externalID) },
                                                                 range: range),
                                      changes: SchoolPart(items: cancels.sorted { ($0.date, $0.externalID) < ($1.date, $1.externalID) }, range: range))
        snapshot.addSubjects(previous?.subjects.filter { subject in kept.contains { $0.subjectID == subject.externalID } } ?? [])
        return (snapshot, leftOut)
    }

    /// The stored snapshot without the lessons and changes dated before `today`. The planner does not read those days on a
    /// refresh (the past is frozen); left in `previous`, yesterday's lessons would count as removed at every refresh, and their
    /// notes would move to a new lesson of the same subject.
    static func plannerPrevious(_ previous: SchoolSnapshot?, today: LocalDate) -> SchoolSnapshot? {
        guard var previous else { return nil }
        previous.timetable?.lessons.removeAll { ($0.validity?.end ?? today) < today }
        previous.changes?.items.removeAll { $0.date < today }
        return previous
    }

    /// The kinds Ukrainian servers abbreviate (research ua.md §9), else a full word the import knows, else the server's text.
    static func lessonType(_ text: String) -> LessonType {
        switch ImportText.fold(text).trimmingCharacters(in: CharacterSet(charactersIn: ". ")) {
        case "л", "лк", "лек": return .lecture
        case "лаб", "лб": return .lab
        case "пр", "пз", "прс", "прак": return .tutorial
        case "сем": return .seminar
        default: return ImportVocabulary.lessonType(text, bracketed: false, languages: ["uk"]) ?? LessonType(rawValue: text)
        }
    }
}

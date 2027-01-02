import Foundation

/// One dated event of the timetable answer (`ScheduledHour`), text cleaned and capped.
public struct SkolaOnlineLesson: Hashable, Sendable {
    /// The school's date (Prague).
    public var date: LocalDate
    /// `nil` when the answer has no usable time (none, an end not after the start, or across midnight).
    public var start: LocalTime?
    public var end: LocalTime?
    /// The subject's name, else the event's title (a school event without a subject).
    public var subject: String?
    public var shortName: String?
    /// The teachers as the answer names them (a substitute when it is a substitution), joined.
    public var teacher: String?
    public var room: String?
    /// The groups and seminars of the event, sorted and joined; `nil` = the whole class.
    public var groups: String?
    /// UNVERIFIED: the type or kind text says it is cancelled ("odpadá", "zrušeno") and does not say substitution.
    public var cancelled: Bool
    /// UNVERIFIED: the type or kind text says it is a substitution ("suplování"). Shown as it is, with its own teacher and room.
    public var substitution: Bool

    public init(date: LocalDate, start: LocalTime?, end: LocalTime?, subject: String?, shortName: String? = nil, teacher: String? = nil,
                room: String? = nil, groups: String? = nil, cancelled: Bool = false, substitution: Bool = false) {
        self.date = date
        self.start = start
        self.end = end
        self.subject = subject
        self.shortName = shortName
        self.teacher = teacher
        self.room = room
        self.groups = groups
        self.cancelled = cancelled
        self.substitution = substitution
    }
}

/// The answer to `SkolaOnlineRequest.timetable` (`TimetableResponse`: `days[].schedules[]`). Only what a `SchoolSnapshot` can
/// hold is read; supervision, duties, teaching notes and evaluations in the same answer are ignored (read-only timetable).
public struct SkolaOnlineLessons: Hashable, Sendable {
    public static let maxDays = 400
    public static let maxLessons = 3_000

    public var lessons: [SkolaOnlineLesson]
    /// Events without a readable date, or without a subject and a title.
    public var unreadable: Int

    public init(lessons: [SkolaOnlineLesson], unreadable: Int = 0) {
        self.lessons = lessons
        self.unreadable = unreadable
    }

    /// An answer without `days` (an error object, `ProblemDetails`, a string, a web page) is `unreadable`, never "no lessons";
    /// `"days": []` is an empty answer, for the planner's much-smaller-answer rule.
    public init(answer body: Data) throws(SkolaOnlineError) {
        struct Coded: Decodable { var id, name, description, displayName: Loose? }
        struct Subject: Decodable { var abbrev, name: Loose? }
        struct Group: Decodable { var name, kind: Loose? }
        struct Room: Decodable { var abbrev, name: Loose? }
        struct Teacher: Decodable { var abbrev, name, surname, displayName: Loose? }
        struct Hour: Decodable {
            var beginTime, endTime, title: Loose?
            var hourType, hourKind: Coded?
            var subject: Subject?
            var groups: [Group]?
            var rooms: [Room]?
            var teachers: [Teacher]?
        }
        struct Day: Decodable { var date: Loose?, schedules: [Hour]? }
        struct Answer: Decodable { var days: [Day]? }
        guard body.count <= 4 * 1024 * 1024 else { throw .tooLarge }
        guard let answer = try? TabulaJSON.decodeUntrusted(Answer.self, from: body), let days = answer.days else { throw .unreadable }
        guard days.count <= Self.maxDays, days.reduce(0, { $0 + ($1.schedules?.count ?? 0) }) <= Self.maxLessons else { throw .tooLarge }
        var lessons: [SkolaOnlineLesson] = [], unreadable = 0
        for day in days {
            let dayDate = day.date?.text.flatMap(Self.dateTime)?.date
            for hour in day.schedules ?? [] {
                let begin = hour.beginTime?.text.flatMap(Self.dateTime), end = hour.endTime?.text.flatMap(Self.dateTime)
                // The event's own date when it gives a real one, else the day's (a time on a placeholder date).
                guard let date = begin.flatMap({ (2000...2100).contains($0.date.year) ? $0.date : nil }) ?? dayDate,
                      let subject = Self.clean(hour.subject?.name?.text) ?? Self.clean(hour.title?.text) else { unreadable += 1; continue }
                let timed = begin.flatMap { begin in end.map { (begin, $0) } }.flatMap { begin, end -> (LocalTime, LocalTime)? in
                    let sameDay = begin.date == end.date || !(2000...2100).contains(begin.date.year)
                    return sameDay && begin.time < end.time ? (begin.time, end.time) : nil
                }
                let words = ImportText.fold([hour.hourType?.id, hour.hourType?.name, hour.hourType?.description, hour.hourType?.displayName,
                                             hour.hourKind?.id, hour.hourKind?.name, hour.hourKind?.description]
                    .compactMap { $0?.text }.joined(separator: " "))
                let substitution = ["supl", "substit"].contains(where: words.contains)
                let groups = (hour.groups ?? []).filter { $0.kind?.text?.lowercased() != "c" }.compactMap { Self.clean($0.name?.text) }
                let teachers = (hour.teachers ?? []).compactMap { teacher in
                    Self.clean(teacher.displayName?.text)
                        ?? Self.clean([teacher.name?.text, teacher.surname?.text].compactMap { $0 }.joined(separator: " "))
                        ?? Self.clean(teacher.abbrev?.text)
                }
                let rooms = (hour.rooms ?? []).compactMap { Self.clean($0.abbrev?.text) ?? Self.clean($0.name?.text) }
                lessons.append(SkolaOnlineLesson(
                    date: date, start: timed?.0, end: timed?.1, subject: subject,
                    shortName: hour.subject == nil ? nil : Self.clean(hour.subject?.abbrev?.text),
                    teacher: Self.clean(teachers.joined(separator: ", ")), room: Self.clean(rooms.joined(separator: ", ")),
                    groups: Self.clean(Set(groups).sorted().joined(separator: ", ")),
                    // A substitution wording wins ("Suplování za zrušenou hodinu" is held): when in doubt the lesson is held.
                    cancelled: !substitution && ["odpad", "zrus", "cancel"].contains(where: words.contains),
                    substitution: substitution))
            }
        }
        self.init(lessons: lessons, unreadable: unreadable)
    }

    /// Single-line text (control and bidi characters removed, at most `ShareLimits.maxNameLength` characters), `nil` when empty.
    static func clean(_ value: String?) -> String? { value.map(ICSExpansion.clean).flatMap { $0.isEmpty ? nil : $0 } }

    /// "yyyy-MM-dd", optionally "THH:mm[:ss[.fff]]" and "Z" or "±HH:mm": the school's wall-clock date and time in Prague. Without
    /// an offset the text is Prague's own time (UNVERIFIED which form the server sends); with one, it is converted.
    static func dateTime(_ text: String) -> LocalDateTime? {
        let text = Array(text.trimmingCharacters(in: .whitespaces).utf8)
        guard (10...40).contains(text.count), let date = LocalDate(String(decoding: text[0..<10], as: UTF8.self)) else { return nil }
        guard text.count > 10 else { return LocalDateTime(date: date, time: .midnight) }
        func number(_ at: Int, _ length: Int = 2) -> Int? {
            guard at + length <= text.count, text[at..<at + length].allSatisfy({ (48...57).contains($0) }) else { return nil }
            return Int(String(decoding: text[at..<at + length], as: UTF8.self))
        }
        guard text[10] == UInt8(ascii: "T") || text[10] == UInt8(ascii: " "), let hour = number(11), text.count > 13, text[13] == UInt8(ascii: ":"),
              let minute = number(14), let time = LocalTime(hour: hour, minute: minute) else { return nil }
        var at = 16
        if at < text.count, text[at] == UInt8(ascii: ":") {
            guard number(at + 1) != nil else { return nil }
            at += 3
            if at < text.count, text[at] == UInt8(ascii: ".") {
                at += 1
                let digits = text[at...].prefix { (48...57).contains($0) }.count
                guard (1...9).contains(digits) else { return nil }
                at += digits
            }
        }
        let local = LocalDateTime(date: date, time: time)
        guard at < text.count else { return local }
        var offset = 0
        if text[at] == UInt8(ascii: "Z"), at + 1 == text.count {
            offset = 0
        } else if text[at] == UInt8(ascii: "+") || text[at] == UInt8(ascii: "-"), let hours = number(at + 1) {
            let colon = at + 3 < text.count && text[at + 3] == UInt8(ascii: ":") ? 1 : 0
            guard let minutes = number(at + 3 + colon), at + 5 + colon == text.count, hours <= 18, minutes < 60 else { return nil }
            offset = (hours * 60 + minutes) * (text[at] == UInt8(ascii: "-") ? -1 : 1)
        } else {
            return nil
        }
        let utcMinutes = date.daysSinceEpoch * 1440 + time.minuteOfDay - offset
        return CalendarContext(timeZone: SkolaOnline.timeZone, firstWeekday: .monday).local(from: Date(timeIntervalSince1970: Double(utcMinutes) * 60))
    }
}

/// A pupil's dated timetable as a `SchoolSnapshot` and the plan for the database (SCHOOL_SYNC_SKOLAONLINE §4). **The app layer uses
/// only `plan(stored:answer:request:selection:now:database:timetableID:confirmed:)`**: it fixes today once, in Prague, for both the
/// stored snapshot it hands the planner and the planner itself, and takes the pupil and the dates from the request.
public enum SkolaOnlineTimetable {
    /// Part of every derived ID.
    public static let source = "skolaonline"
    public static let noTimeKey = "skolaonline.notice.noTime"
    public static let leftOutKey = "skolaonline.notice.leftOut"
    /// Beta: cancellations are recognised from the school's wording and may be wrong.
    public static let cancelledGuessedKey = "skolaonline.notice.cancelledGuessed"
    public static let noLessonsInPeriodKey = "skolaonline.status.noLessons"
    /// Shown wherever the connection is offered or set up (Beta, SCHOOL_SYNC_SKOLAONLINE §1).
    public static let betaNoticeKey = "skolaonline.beta.notice"
    public static let notAffiliatedKey = "skolaonline.notAffiliated"
    /// Under the password field: where the password goes (S2).
    public static let signInWhereKey = "skolaonline.signIn.where"
    public static var allL10nKeys: [String] {
        SkolaOnlineError.allCases.map(\.l10nKey) + [noTimeKey, leftOutKey, cancelledGuessedKey, noLessonsInPeriodKey, betaNoticeKey, notAffiliatedKey, signInWhereKey]
    }

    /// What the user chose: the pupil by Škola OnLine's person ID (the request and the scope), and the class name for the
    /// timetable's name. Never the pupil's name.
    public struct Selection: Codable, Hashable, Sendable {
        public var pupilID: String
        public var className: String?

        public init(pupilID: String, className: String?) {
            self.pupilID = pupilID
            self.className = className
        }

        public init(_ pupil: SkolaOnlinePupil) { self.init(pupilID: pupil.id, className: pupil.className) }

        enum CodingKeys: String, CodingKey { case pupilID, className }

        /// A stored selection is checked like an answer: an ID that is not an ID does not load (choose again).
        public init(from decoder: any Decoder) throws {
            let values = try decoder.container(keyedBy: CodingKeys.self)
            pupilID = try values.decode(String.self, forKey: .pupilID)
            className = try values.decodeIfPresent(String.self, forKey: .className)
            guard SkolaOnlineRequest.isID(pupilID), className.map({ SkolaOnlineLessons.clean($0) == $0 }) ?? true else {
                throw DecodingError.dataCorrupted(.init(codingPath: decoder.codingPath, debugDescription: "not a pupil"))
            }
        }

        /// "aplikace.skolaonline.cz|person:<id>": the pupil's scope, the fixed host and a stable ID.
        public var scope: String { SkolaOnline.host + "|person:" + pupilID }
    }

    public struct LeftOut: Hashable, Sendable {
        /// Lessons without a usable time: the snapshot has no all-day lesson, so they are not shown.
        public var noTime = 0
        /// Events without a readable date or without a subject and a title.
        public var unreadable = 0
        /// Dated outside the asked dates (a server that ignores them): not read, no notice.
        public var outsideRange = 0
        /// Marked cancelled by guess from the school's wording (SOL-1): kept and shown as cancelled, with `cancelledGuessedKey`.
        public var cancelled = 0

        public init() {}

        /// The notices to show, in order.
        public var texts: [LocalizedText] {
            [(SkolaOnlineTimetable.noTimeKey, noTime), (SkolaOnlineTimetable.leftOutKey, unreadable),
             (SkolaOnlineTimetable.cancelledGuessedKey, cancelled)]
                .filter { $0.1 > 0 }.map { LocalizedText(key: $0.0, args: [.integer($0.1)]) }
        }
    }

    public struct Sync: Hashable, Sendable {
        /// Apply this (it may be empty).
        public var plan: SchoolSyncPlan
        /// Store this once the plan is applied, with the selection.
        public var snapshot: SchoolSnapshot
        public var leftOut: LeftOut
        /// Today at the school, the day this plan was made for.
        public var today: LocalDate
        /// No lesson from today on in the asked dates, and none stored there (holidays): nothing was written; show
        /// `noLessonsInPeriodKey` and keep refreshing as usual. On a first connect the planner asks instead.
        public var noLessonsInPeriod: Bool
    }

    /// A programming error of the caller: `plan` got a request that was not built for the selection's pupil, or the stored
    /// snapshot is another pupil's. Nothing was written; never shown as a school's answer.
    public enum Misuse: Error, Hashable, Sendable { case requestDoesNotMatch }

    /// **The one entry point.** `answer` is the session's `.answer` to a timetable read (body and request together; an answer
    /// to any other read is `unreadable`), `stored` the snapshot stored after the last applied plan (`nil` on a first connect),
    /// `now` the moment of the refresh: today is counted in Prague, whatever the phone's zone.
    ///
    /// Throws `SkolaOnlineError` (the body cannot be read), the planner's `SchoolSyncError` (`suspiciousAnswer`, `noLessons` on a
    /// first connect, …; `confirmed: true` applies anyway), or `Misuse` when the answer's request is for another pupil than the
    /// selection or the stored snapshot: nothing is written.
    public static func plan(stored: SchoolSnapshot?, answer: SkolaOnlineAnswer, selection: Selection, now: Date, database: TabulaDatabase,
                            timetableID: Timetable.ID, confirmed: Bool = false) throws -> Sync {
        guard case .timetable = answer.request.kind else { throw SkolaOnlineError.unreadable }
        return try plan(stored: stored, answer: try SkolaOnlineLessons(answer: answer.body), request: answer.request, selection: selection,
                        now: now, database: database, timetableID: timetableID, confirmed: confirmed)
    }

    /// `plan` with a decoded answer (tests change lessons one by one).
    static func plan(stored: SchoolSnapshot?, answer: SkolaOnlineLessons, request: SkolaOnlineRequest, selection: Selection, now: Date,
                     database: TabulaDatabase, timetableID: Timetable.ID, confirmed: Bool = false) throws -> Sync {
        guard case .timetable(let pupilID, let range) = request.kind else { throw SkolaOnlineError.unreadable }
        guard pupilID == selection.pupilID, stored.map({ $0.source == source && $0.scope == selection.scope }) ?? true else {
            throw Misuse.requestDoesNotMatch
        }
        let today = SkolaOnline.today(at: now)
        let (current, leftOut) = snapshot(selection, lessons: answer, range: range, today: today, previous: stored)
        let upcoming = { (snapshot: SchoolSnapshot?) in snapshot?.timetable?.lessons.contains { ($0.validity?.end ?? today) >= today } ?? false }
        if let stored, !upcoming(stored), !upcoming(current) {
            return Sync(plan: SchoolSyncPlan(), snapshot: stored, leftOut: leftOut, today: today, noLessonsInPeriod: true)
        }
        let plan = try SchoolSyncPlanner.plan(previous: stored, current: current, database: database, timetableID: timetableID,
                                              confirmed: confirmed, today: today)
        return Sync(plan: plan, snapshot: current.keepingUnread(from: stored), leftOut: leftOut, today: today, noLessonsInPeriod: false)
    }

    /// The snapshot of `answer` for `range`. Each event is a one-day lesson; a cancelled one stays a lesson with a `.cancel`
    /// change on its date (the user's notes stay on it). IDs come from content (date, times, subject, groups), so the server's
    /// order and its own IDs change nothing; identical rows (twins) get "#2", "#3" by their place in the answer, so a substitute
    /// teacher on one twin never swaps the two (RISKS #193: a server that reorders twins does). Stored lessons from `today` on
    /// that lie outside `range` were not asked for and are kept.
    static func snapshot(_ selection: Selection, lessons answer: SkolaOnlineLessons, range: LocalDateRange, today: LocalDate,
                         previous: SchoolSnapshot? = nil) -> (SchoolSnapshot, LeftOut) {
        var leftOut = LeftOut()
        leftOut.unreadable = answer.unreadable
        var subjects: [String: SchoolSubject] = [:]
        var lessons: [SchoolLesson] = [], cancels: [SchoolChange] = [], seen: [String: Int] = [:]
        for lesson in answer.lessons {
            guard let subject = lesson.subject else { leftOut.unreadable += 1; continue }
            guard range.contains(lesson.date) else { leftOut.outsideRange += 1; continue }
            guard let start = lesson.start, let end = lesson.end else { leftOut.noTime += 1; continue }
            let subjectID = "name:" + ImportText.fold(subject)
            if subjects[subjectID].map({ subject < $0.name }) ?? true {
                subjects[subjectID] = SchoolSubject(externalID: subjectID, name: subject, shortName: lesson.shortName)
            }
            var id = [lesson.date.isoString, start.isoString + "-" + end.isoString, subjectID, lesson.groups ?? ""].joined(separator: "|")
            seen[id, default: 0] += 1
            if seen[id]! > 1 { id += "#\(seen[id]!)" }
            lessons.append(SchoolLesson(externalID: id, subjectID: subjectID, weekday: lesson.date.weekday, start: start, end: end,
                                        validity: LocalDateRange(start: lesson.date, end: lesson.date), room: lesson.room,
                                        teacher: lesson.teacher, groups: lesson.groups))
            if lesson.cancelled {
                leftOut.cancelled += 1
                cancels.append(SchoolChange(externalID: "\(lesson.date.isoString)|\(id)", date: lesson.date, kind: .cancel, lessonID: id))
            }
        }
        let kept = (previous?.source == source && previous?.scope == selection.scope ? previous?.timetable?.lessons ?? [] : []).filter { lesson in
            guard let day = lesson.validity?.start, lesson.start != nil else { return false }
            return day >= today && !range.contains(day)
        }
        lessons += kept
        var snapshot = SchoolSnapshot(source: source, scope: selection.scope, name: selection.className ?? "Škola OnLine",
                                      subjects: subjects.values.sorted { ($0.name, $0.externalID) < ($1.name, $1.externalID) },
                                      timetable: SchoolTimetable(periods: [], days: Weekday.workweek.union(lessons.map(\.weekday)),
                                                                 lessons: lessons.sorted { ($0.validity!.start, $0.start!, $0.externalID) < ($1.validity!.start, $1.start!, $1.externalID) },
                                                                 range: range),
                                      changes: SchoolPart(items: cancels.sorted { ($0.date, $0.externalID) < ($1.date, $1.externalID) }, range: range))
        snapshot.addSubjects(previous?.subjects.filter { subject in kept.contains { $0.subjectID == subject.externalID } } ?? [])
        return (snapshot, leftOut)
    }

}

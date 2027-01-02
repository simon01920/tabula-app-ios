import Foundation

/// Turns the events of a file into dated occurrences in the timetable's time zone.
struct ICSExpansion {
    private let file: ICSFile
    private let target: CalendarContext
    private let period: LocalDateRange
    private let languages: [String]

    private(set) var occurrences: Set<ICSOccurrence> = []
    private var allDay = 0, overMidnight = 0, unreadable = 0, unsupported = 0
    private var hasUnknownZone = false, isCut = false
    private var convertedZone: String?
    private var steps = 0
    private var zones: [String: CalendarContext?] = [:]
    private var titles: [String: (subject: String, type: LessonType?)] = [:]
    /// Only the one-time import (`ICSImport`) looks for exams; school sync reads them itself.
    private let findsExams: Bool
    /// Occurrences whose SUMMARY or CATEGORIES suggests an exam: the first such event's kind and how many occurrences that event
    /// itself has (a one-off exam at a weekly lesson's slot is 1; a weekly "Test Driven Development" is 13).
    private(set) var examKinds: [ICSOccurrence: (kind: ExamKind, eventDates: Int)] = [:]
    /// One-day, non-repeating all-day events that suggest an exam, in file order (not counted as all-day).
    private(set) var examDays: [ICSSingleEvent] = []

    /// `titles`: subject and type already known for a SUMMARY text (school sync names its events itself).
    init(file: ICSFile, timeZone: TimeZone, period: LocalDateRange, languages: [String],
         titles: [String: (subject: String, type: LessonType?)] = [:], findsExams: Bool = false) {
        self.file = file
        self.titles = titles
        self.findsExams = findsExams
        target = CalendarContext(timeZone: timeZone, firstWeekday: .monday)
        self.period = period
        self.languages = languages
    }

    var notices: [ICSImportNotice] {
        var result: [ICSImportNotice] = []
        if isCut { result.append(.onlyPeriod(period)) }
        if hasUnknownZone { result.append(.unknownTimeZone) }
        if let convertedZone { result.append(.convertedTimeZone(convertedZone)) }
        if unsupported > 0 { result.append(.unsupportedRepeat(unsupported)) }
        if allDay > 0 { result.append(.allDay(allDay)) }
        if overMidnight > 0 { result.append(.overMidnight(overMidnight)) }
        if unreadable > 0 { result.append(.unreadable(unreadable)) }
        return result
    }

    mutating func run() throws(ICSImportError) {
        // A RECURRENCE-ID event takes the place of one instance of the series with its UID; of several for the same
        // instance the newest revision counts.
        struct Instance: Hashable { var uid: String, value: ICSValue }
        var replaced: [String: [ICSValue]] = [:]
        var newest: [Instance: Int] = [:]
        for (index, event) in file.events.enumerated() {
            guard let value = event.replaces else { continue }
            let instance = Instance(uid: event.uid, value: value)
            if let other = newest[instance] {
                if file.events[other].sequence <= event.sequence { newest[instance] = index }
            } else {
                newest[instance] = index
                replaced[event.uid, default: []].append(value)
            }
        }
        for (index, event) in file.events.enumerated() {
            if let value = event.replaces, newest[Instance(uid: event.uid, value: value)] != index { continue }
            if event.isCancelled { continue }
            try add(event, replaced: event.replaces == nil ? replaced[event.uid] ?? [] : [])
        }
    }

    // MARK: One event

    private mutating func add(_ event: ICSEvent, replaced: [ICSValue]) throws(ICSImportError) {
        guard let start = event.start else {
            unreadable += 1
            return
        }
        let exam = findsExams ? ICSSchoolText.suggestedExamKind(event.summary) ?? ICSSchoolText.suggestedExamKind(event.categories) : nil
        guard case let (first, zone)? = localStart(start) else {
            if case .day(let day) = start, let exam, let examDay = examDay(event, day: day, kind: exam) {
                examDays.append(examDay)
            } else {
                allDay += 1
            }
            return
        }
        let title = self.title(event.summary)
        let firstInstant = zone.date(first.date, first.time)
        guard !title.subject.isEmpty, let length = length(from: firstInstant, end: event.end, duration: event.duration, zone: zone),
              length > 0 else {
            unreadable += 1
            return
        }
        if case .local(_, let name?) = start, convertedZone == nil,
           zone.timeZone.secondsFromGMT(for: firstInstant) != target.timeZone.secondsFromGMT(for: firstInstant) {
            convertedZone = zone.timeZone.identifier.isEmpty ? name : zone.timeZone.identifier
        }

        // Each exclusion and replacement is work too: thousands of events may share one UID.
        try countSteps(event.excluded.count + replaced.count + 1)
        // An EXDATE without a zone means the zone of the event; one without a time means the whole day.
        var excludedInstants: Set<Date> = [], excludedDays: Set<LocalDate> = []
        for value in event.excluded + replaced {
            switch value {
            case .day(let day): excludedDays.insert(day)
            case .local, .utc: excludedInstants.insert(instant(value, in: zone)!)
            }
        }

        var instances: [(instant: Date, length: Int)] = []
        var isUnsupported = event.hasUnsupported
        var dates = [first.date]
        if event.rules.count == 1, !isUnsupported, let rule = Rule(event.rules[0], start: first.date) {
            dates = try self.dates(rule, first: first, zone: zone)
        } else if !event.rules.isEmpty {
            isUnsupported = true
        }
        if isUnsupported { unsupported += 1 }
        for date in dates where !excludedDays.contains(date) { instances.append((zone.date(date, first.time), length)) }
        for extra in event.extra {
            guard let instant = instant(extra.start, in: zone) else { continue }
            instances.append((instant, self.length(from: instant, end: extra.end, duration: extra.duration, zone: zone) ?? length))
        }

        let room = ICSExpansion.clean(event.location)
        var crossesMidnight = false
        var produced: Set<ICSOccurrence> = []
        for instance in instances where !excludedInstants.contains(instance.instant) {
            let from = target.local(from: instance.instant)
            let to = target.local(from: instance.instant.addingTimeInterval(TimeInterval(instance.length)))
            guard period.contains(from.date) else {
                isCut = true
                continue
            }
            guard from.date == to.date, from.time < to.time else {
                crossesMidnight = true
                continue
            }
            let occurrence = ICSOccurrence(date: from.date, start: from.time, end: to.time, subject: title.subject,
                                           lessonType: title.type, room: room.isEmpty ? nil : room)
            occurrences.insert(occurrence)
            if exam != nil { produced.insert(occurrence) }
            guard occurrences.count <= ICSImport.maxOccurrences else { throw .tooLarge }
        }
        if let exam {
            for occurrence in produced where examKinds[occurrence] == nil { examKinds[occurrence] = (exam, produced.count) }
        }
        if crossesMidnight { overMidnight += 1 }
    }

    /// An all-day event offered as an exam: one day (no end, an end the next day, or a duration of one day), no repetition, a
    /// name, in the period. Anything else stays left out and counted.
    private mutating func examDay(_ event: ICSEvent, day: LocalDate, kind: ExamKind) -> ICSSingleEvent? {
        let isOneDay: Bool
        switch event.end {
        case nil: isOneDay = event.duration == nil || event.duration == 1440
        case .day(let end)?: isOneDay = end == day.adding(days: 1)
        default: isOneDay = false
        }
        let title = self.title(event.summary), room = ICSExpansion.clean(event.location)
        guard isOneDay, event.rules.isEmpty, event.extra.isEmpty, !event.hasUnsupported, !title.subject.isEmpty, period.contains(day) else { return nil }
        return ICSSingleEvent(date: day, subject: title.subject, lessonType: title.type, room: room.isEmpty ? nil : room, examKind: kind,
                              suggestion: .exam)
    }

    /// Bounds the work for hostile files; a cancelled import stops here too (its result is not used).
    private mutating func countSteps(_ count: Int) throws(ICSImportError) {
        steps += count
        guard steps <= ICSImport.maxSteps, !Task.isCancelled else { throw .tooLarge }
    }

    /// The seconds of an event. The same exact length applies to every instance (§3.8.5.3).
    private mutating func length(from start: Date, end: ICSValue?, duration: Int?, zone: CalendarContext) -> Int? {
        if let end = end.flatMap({ instant($0, in: zone) }) { return Int(end.timeIntervalSince(start)) }
        return duration.map { $0 * 60 }
    }

    /// Wall clock and zone of a DTSTART; `nil` for a date without a time.
    private mutating func localStart(_ value: ICSValue) -> (LocalDateTime, CalendarContext)? {
        switch value {
        case .day: return nil
        case .utc(let local): return (local, Self.utc)
        case let .local(local, name): return (local, name.map { zone($0) } ?? target)
        }
    }

    /// `eventZone` applies to a time without a zone of its own.
    private mutating func instant(_ value: ICSValue, in eventZone: CalendarContext) -> Date? {
        switch value {
        case .day: return nil
        case .utc(let local): return Self.utc.date(local.date, local.time)
        case let .local(local, name): return (name.map { zone($0) } ?? eventZone).date(local.date, local.time)
        }
    }

    // MARK: Repetition

    /// A DAILY or WEEKLY rule (§3.3.10). `nil` for everything else, including BYMONTH, BYSETPOS and "1MO".
    private struct Rule {
        var isWeekly = false
        var interval = 1
        var count: Int?
        var until: ICSValue?
        var days: Set<Weekday> = []
        var weekStart = Weekday.monday

        init?(_ text: String, start: LocalDate) {
            let names = ["MO", "TU", "WE", "TH", "FR", "SA", "SU"]
            func weekday(_ name: some StringProtocol) -> Weekday? { names.firstIndex(of: String(name)).flatMap { Weekday(rawValue: $0 + 1) } }
            var frequency = ""
            for part in text.uppercased().split(separator: ";") {
                let pair = part.split(separator: "=", maxSplits: 1).map { $0.trimmingCharacters(in: .whitespaces) }
                guard pair.count == 2 else { return nil }
                switch pair[0] {
                case "FREQ": frequency = pair[1]
                case "INTERVAL":
                    guard let value = Int(pair[1]), (1...1000).contains(value) else { return nil }
                    interval = value
                case "COUNT":
                    guard let value = Int(pair[1]), value > 0 else { return nil }
                    count = value
                case "UNTIL":
                    guard let value = ICSValue(pair[1][...], zone: nil) else { return nil }
                    until = value
                case "WKST":
                    guard let day = weekday(pair[1]) else { return nil }
                    weekStart = day
                case "BYDAY":
                    for name in pair[1].split(separator: ",") {
                        guard let day = weekday(name) else { return nil }
                        days.insert(day)
                    }
                default: return nil
                }
            }
            guard frequency == "DAILY" || frequency == "WEEKLY" else { return nil }
            isWeekly = frequency == "WEEKLY"
            if days.isEmpty { days = isWeekly ? [start.weekday] : Set(Weekday.allCases) }
        }
    }

    /// The dates of `rule` near the imported period, ascending. DTSTART always is the first one (§3.8.5.3).
    private mutating func dates(_ rule: Rule, first: LocalDateTime, zone: CalendarContext) throws(ICSImportError) -> [LocalDate] {
        let start = first.date
        // Sources can be a day off the timetable's zone.
        let window = LocalDateRange(start: period.start.adding(days: -1), end: period.end.adding(days: 1))
        var result: [LocalDate] = window.contains(start) ? [start] : []
        if start < period.start { isCut = true }
        var count = 1
        let offsets = rule.isWeekly
            ? rule.days.map { LocalDate.floorMod($0.rawValue - rule.weekStart.rawValue, 7) }.sorted() : [0]
        var base = rule.isWeekly ? start.adding(days: -LocalDate.floorMod(start.weekday.rawValue - rule.weekStart.rawValue, 7)) : start
        while true {
            for offset in offsets {
                try countSteps(1)
                let date = base.adding(days: offset)
                guard date > start, rule.days.contains(date.weekday) else { continue }
                if let limit = rule.count, count >= limit { return result }
                if let until = rule.until {
                    if case .day(let day) = until {
                        if date > day { return result }
                    } else if date >= window.start, zone.date(date, first.time) > instant(until, in: zone)! {
                        return result
                    }
                }
                guard date <= window.end else {
                    isCut = true
                    return result
                }
                count += 1
                if window.contains(date) { result.append(date) }
            }
            // A rule whose day never comes ("DAILY;INTERVAL=7;BYDAY=TU" from a Monday) ends here.
            guard base <= window.end else { return result }
            base = base.adding(days: rule.interval * (rule.isWeekly ? 7 : 1))
        }
    }

    // MARK: Time zones

    private static let utc = CalendarContext(timeZone: TimeZone(secondsFromGMT: 0)!, firstWeekday: .monday)

    /// The zone a TZID names; the timetable's own (and a notice) when nobody knows it.
    private mutating func zone(_ name: String) -> CalendarContext {
        if zones[name] == nil {
            zones[name] = .some(Self.timeZone(name, location: file.zoneLocations[name])
                .map { CalendarContext(timeZone: $0, firstWeekday: .monday) })
        }
        guard let known = zones[name]! else {
            hasUnknownZone = true
            return target
        }
        return known
    }

    static func timeZone(_ name: String, location: String?) -> TimeZone? {
        if let windows = WindowsTimeZones.identifiers[name.lowercased()] { return TimeZone(identifier: windows) }
        // "/freeassociation.sourceforge.net/Europe/Prague", "/mozilla.org/20050126_1/America/Argentina/Ushuaia"
        let parts = name.prefix(200).split(separator: "/")
        for length in [parts.count, 3, 2] where (1...min(3, max(1, parts.count))).contains(length) {
            if let zone = TimeZone(identifier: parts.suffix(length).joined(separator: "/")) { return zone }
        }
        return location.flatMap { $0 == name ? nil : timeZone($0, location: nil) }
    }

    // MARK: Text

    static func clean(_ text: String) -> String {
        let short = ShareText.sanitize(text, limit: ShareLimits.maxNotesLength).text
        let words = short.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        return ShareText.sanitize(words, limit: ShareLimits.maxNameLength).text.trimmingCharacters(in: .whitespaces)
    }

    private mutating func title(_ summary: String) -> (subject: String, type: LessonType?) {
        if let known = titles[summary] { return known }
        let (subject, type) = Self.splitTitle(Self.clean(summary), languages: languages)
        titles[summary] = (subject, type)
        return (subject, type)
    }

    /// Takes the lesson type out of a title: "Physics (Lecture)", "Lecture: Physics", "Fyzika - cvičenie", "VL Analysis",
    /// "Physics Lab". A word that merely starts a name ("Labor Economics", "Seminar Skills") stays.
    static func splitTitle(_ title: String, languages: [String]) -> (String, LessonType?) {
        func type(_ text: some StringProtocol, bracketed: Bool = false) -> LessonType? {
            ImportVocabulary.lessonType(text.trimmingCharacters(in: .whitespaces), bracketed: bracketed, languages: languages)
        }
        func result(removing range: Range<String.Index>, _ type: LessonType) -> (String, LessonType?) {
            let rest = (title[..<range.lowerBound] + title[range.upperBound...]).split(separator: " ").joined(separator: " ")
                .trimmingCharacters(in: CharacterSet(charactersIn: " -–—:,;|/•·_"))
            return (rest.isEmpty ? title : rest, type)
        }
        var open: String.Index?
        for index in title.indices {
            if "([".contains(title[index]) { open = index }
            if ")]".contains(title[index]), let start = open {
                let inner = title.index(after: start)
                if inner < index, let found = type(title[inner..<index], bracketed: true) {
                    return result(removing: start..<title.index(after: index), found)
                }
                open = nil
            }
        }
        // Parts between separators; a hyphen only separates beside a space ("E-Lab" is one word).
        var start = title.startIndex
        for index in title.indices + [title.endIndex] {
            let isEnd = index == title.endIndex
            guard isEnd || ":,;|/•·_–—".contains(title[index]) || title[index] == "-" && (index > title.startIndex
                && title[title.index(before: index)] == " " || title[title.index(after: index)...].first == " ") else { continue }
            let next = isEnd ? index : title.index(after: index)
            if start > title.startIndex || !isEnd, let found = type(title[start..<index]) { return result(removing: start..<next, found) }
            start = next
        }
        let words = title.split(separator: " ")
        if words.count > 1, let last = words.last, let first = words.first {
            let isCode = { (word: Substring) in word.count <= 4 && word.allSatisfy(\.isUppercase) }
            if last.count > 2 || isCode(last), let found = type(last) { return result(removing: last.startIndex..<last.endIndex, found) }
            if isCode(first), let found = type(first) { return result(removing: first.startIndex..<first.endIndex, found) }
        }
        return (title, type(title))
    }
}

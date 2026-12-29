import Foundation

/// What the student chose in "Plan Revision" (STUDENT_TOOLS §3).
public struct StudyPlanOptions: Hashable, Sendable {
    public static let sessionCounts = 1...20
    public static let minuteChoices = [25, 45, 60, 90]
    public static let defaultSessionCount = 5
    public static let defaultLatestEnd = LocalTime(hour: 20, minute: 0)!

    public var sessionCount: Int
    public var minutes: Int
    public var usesFreePeriods: Bool
    public var usesAfterSchool: Bool
    public var usesDaysOff: Bool
    public var latestEnd: LocalTime

    public init(sessionCount: Int = defaultSessionCount, minutes: Int = 45, usesFreePeriods: Bool = true,
                usesAfterSchool: Bool = true, usesDaysOff: Bool = false, latestEnd: LocalTime = defaultLatestEnd) {
        self.sessionCount = sessionCount
        self.minutes = minutes
        self.usesFreePeriods = usesFreePeriods
        self.usesAfterSchool = usesAfterSchool
        self.usesDaysOff = usesDaysOff
        self.latestEnd = latestEnd
    }
}

/// One planned session.
public struct StudySession: Hashable, Sendable {
    public var date: LocalDate
    public var start: LocalTime
    public var end: LocalTime
    /// `nil` = the whole exam.
    public var topic: String?

    public init(date: LocalDate, start: LocalTime, end: LocalTime, topic: String? = nil) {
        self.date = date
        self.start = start
        self.end = end
        self.topic = topic
    }

    /// The ID of the session of `examID` planned for this slot: a name-based UUID (version 8) from the SHA-256 of
    /// `"tabula.study.v1|<UPPERCASE-EXAM-UUID>|<yyyy-MM-dd>|<HH:mm>"` (like `Absence.id`), so the same plan made on two
    /// devices is one set of tasks. `attempt` > 0 appends `|<attempt>`: the slot's own ID belongs to a finished session that
    /// was moved away. Frozen: changing it would duplicate sessions.
    public func taskID(examID: Exam.ID, attempt: Int = 0) -> TaskItem.ID {
        let name = "tabula.study.v1|\(examID.uuidString)|\(date.isoString)|\(start.isoString)"
        return TaskItem.ID(DerivedUUID.make(attempt == 0 ? name : "\(name)|\(attempt)"))
    }

    /// The task that stores this session: due at the end, reminded at the start (a per-task override, so no homework or
    /// to-do rule applies).
    public func task(id: TaskItem.ID, meta: EntityMeta, exam: Exam) -> TaskItem {
        let minutes = start.minutes(to: end)
        return TaskItem(id: id, meta: meta, title: topic ?? exam.title, kind: .study, subjectID: exam.subjectID,
                        timetableID: exam.timetableID, due: .dateTime(date, end),
                        reminderOverride: .studySession(minutes: minutes),
                        examID: exam.id, durationMinutes: minutes)
    }
}

extension ReminderOverride {
    /// The reminder of a revision session: at its start (it is due at its end).
    public static func studySession(minutes: Int) -> ReminderOverride {
        ReminderOverride(offsets: [.minutesBefore(minutes)], tier: .standard, followUp: .none)
    }
}

/// The result of planning.
public struct StudyPlan: Hashable, Sendable {
    /// Ascending by date and time.
    public var sessions: [StudySession]
    /// Requested sessions that found no place.
    public var unplacedCount: Int
    /// How many sessions the options leave room for (at most two a day).
    public var capacity: Int
}

/// One day before the exam, reduced to what planning needs. Times are minutes of the day.
public struct StudyDay: Hashable, Sendable {
    public var date: LocalDate
    /// Merged lessons of every live timetable, ascending; cancelled ones left out.
    public var lessons: [Range<Int>]
    /// Other exams and sessions that stay, ascending by start.
    public var busy: [Range<Int>]

    public init(date: LocalDate, lessons: [Range<Int>], busy: [Range<Int>] = []) {
        self.date = date
        self.lessons = lessons
        self.busy = busy
    }
}

/// Splits revision into sessions placed in free time. Pure and deterministic.
public enum StudyPlanner {
    // shortcut: only the last year before an exam is planned; raise it if somebody plans further ahead.
    static let maxDays = 366
    /// Assumed length of an exam without an end.
    static let examMinutes = 60

    /// The days from today to the day before `exam` (empty when it is today or over). Resolve once, then call `plan` for
    /// every change of the options.
    public static func days(for exam: Exam, in database: TabulaDatabase, resolvers: [ScheduleResolver],
                            today: LocalDate) -> [StudyDay] {
        let count = min(today.days(to: exam.date), maxDays)
        guard count > 0 else { return [] }
        var busy: [LocalDate: [Range<Int>]] = [:]
        for other in database.exams where !other.isDeleted && other.id != exam.id {
            guard let start = other.start?.minuteOfDay else { continue }
            let end = max(other.end?.minuteOfDay ?? 0, start)
            busy[other.date, default: []].append(start..<(end > start ? end : start + examMinutes))
        }
        for task in database.tasks where !task.isDeleted && (task.examID != exam.id || task.isCompleted) {
            guard let start = task.studyStart, let date = task.due?.date, let end = task.due?.time else { continue }
            busy[date, default: []].append(start.minuteOfDay..<end.minuteOfDay)
        }
        return (1...count).reversed().map { back in
            let date = exam.date.adding(days: -back)
            let lessons = resolvers.flatMap { $0.day(date).entries }
                .filter { $0.status != .cancelled && $0.endTime > $0.startTime }
                .map { $0.startTime.minuteOfDay..<$0.endTime.minuteOfDay }
            return StudyDay(date: date, lessons: merged(lessons), busy: sorted(busy[date] ?? []))
        }
    }

    /// Places `options.sessionCount` sessions and deals `topics` to them in order, round robin.
    public static func plan(topics: [String], options: StudyPlanOptions, days: [StudyDay], now: LocalDateTime) -> StudyPlan {
        let minutes = min(max(options.minutes, TaskItem.studyDurations.lowerBound), TaskItem.studyDurations.upperBound)
        let available = days.compactMap { day -> (date: LocalDate, starts: [Int])? in
            let starts = starts(on: day, options: options, minutes: minutes, now: now)
            return starts.isEmpty ? nil : (day.date, starts)
        }
        let wanted = min(max(options.sessionCount, 0), StudyPlanOptions.sessionCounts.upperBound)
        let firsts = min(wanted, available.count)
        var placed = spread(firsts, over: available).map { (date: $0.date, start: $0.starts[0]) }
        // A second session a day only when every available day has one.
        let roomy = available.filter { $0.starts.count > 1 }
        placed += spread(min(wanted - firsts, roomy.count), over: roomy).map { (date: $0.date, start: $0.starts[1]) }
        placed.sort { ($0.date, $0.start) < ($1.date, $1.start) }

        let topics = topics.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        let sessions = placed.enumerated().compactMap { index, item -> StudySession? in
            guard let start = LocalTime(minuteOfDay: item.start), let end = start.adding(minutes: minutes) else { return nil }
            return StudySession(date: item.date, start: start, end: end,
                                topic: topics.isEmpty ? nil : topics[index % topics.count])
        }
        return StudyPlan(sessions: sessions, unplacedCount: wanted - sessions.count, capacity: available.count + roomy.count)
    }

    /// One session per topic, else five, never more than fit (at least 1).
    public static func defaultSessionCount(topics: [String], capacity: Int) -> Int {
        let named = topics.filter { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }.count
        return max(1, min(named == 0 ? StudyPlanOptions.defaultSessionCount : named, capacity,
                          StudyPlanOptions.sessionCounts.upperBound))
    }

    // MARK: Internals

    /// `count` of `items`, evenly spaced, the last one always included.
    private static func spread<T>(_ count: Int, over items: [T]) -> [T] {
        (0..<max(count, 0)).map { items[($0 + 1) * items.count / count - 1] }
    }

    /// The starts of at most two sessions on `day`, preferred first: free periods, then after school; or a day off.
    private static func starts(on day: StudyDay, options: StudyPlanOptions, minutes: Int, now: LocalDateTime) -> [Int] {
        guard day.date >= now.date else { return [] }
        // Today: from now, rounded up to five minutes.
        let earliest = day.date == now.date ? (now.time.minuteOfDay + 4) / 5 * 5 : 0
        var windows: [Range<Int>] = []
        if let last = day.lessons.last {
            if options.usesFreePeriods {
                windows += zip(day.lessons, day.lessons.dropFirst()).map { $0.upperBound..<$1.lowerBound }
            }
            if options.usesAfterSchool {
                let start = max(last.upperBound + 60, 15 * 60)
                windows.append(start..<max(start, options.latestEnd.minuteOfDay))
            }
        } else if options.usesDaysOff {
            windows.append(10 * 60..<max(10 * 60, options.latestEnd.minuteOfDay))
        }
        return Array(windows.compactMap { window -> Int? in
            var start = max(window.lowerBound, earliest)
            for item in day.busy where item.lowerBound < start + minutes && item.upperBound > start { start = item.upperBound }
            return start + minutes <= min(window.upperBound, options.latestEnd.minuteOfDay) ? start : nil
        }.prefix(2))
    }

    private static func sorted(_ ranges: [Range<Int>]) -> [Range<Int>] {
        ranges.sorted { ($0.lowerBound, $0.upperBound) < ($1.lowerBound, $1.upperBound) }
    }

    private static func merged(_ ranges: [Range<Int>]) -> [Range<Int>] {
        var result: [Range<Int>] = []
        for range in sorted(ranges) {
            if let last = result.last, range.lowerBound <= last.upperBound {
                result[result.count - 1] = last.lowerBound..<max(last.upperBound, range.upperBound)
            } else {
                result.append(range)
            }
        }
        return result
    }
}

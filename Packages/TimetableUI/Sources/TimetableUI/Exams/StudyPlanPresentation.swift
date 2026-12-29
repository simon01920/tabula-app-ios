// "Plan Revision" (STUDENT_TOOLS §3): the sheet's state with its live preview, and the session rows of the exam detail.
// Pure, Linux-tested. Placing the sessions is core's (`StudyPlanner`).
import Foundation
import TimetableCore

/// The plan sheet. The free time is resolved once, so `plan` is cheap to read after every change of `options`.
public struct StudyPlanDraft: Equatable, Sendable {
    public let examID: Exam.ID
    /// `true` when the exam has open sessions, which the new plan replaces ("Change Plan").
    public let replacesPlan: Bool
    public var options: StudyPlanOptions
    let topics: [String]
    let days: [StudyDay]
    let now: LocalDateTime

    /// `resolvers`: every live timetable (`ScheduleResolver.all`). An existing plan keeps its number and length of sessions.
    public init(exam: Exam, database: TabulaDatabase, resolvers: [ScheduleResolver], now: LocalDateTime) {
        examID = exam.id
        topics = EditorText.cleanedList(exam.topics)
        days = StudyPlanner.days(for: exam, in: database, resolvers: resolvers, today: now.date)
        self.now = now
        options = StudyPlanOptions()
        let open = StudySessions.tasks(of: exam.id, in: database).filter { !$0.isCompleted }
        replacesPlan = !open.isEmpty
        if let minutes = open.first?.durationMinutes, StudyPlanOptions.minuteChoices.contains(minutes) { options.minutes = minutes }
        options.sessionCount = open.isEmpty ? StudyPlanner.defaultSessionCount(topics: topics, capacity: plan.capacity)
            : min(open.count, StudyPlanOptions.sessionCounts.upperBound)
    }

    /// The live preview.
    public var plan: StudyPlan { StudyPlanner.plan(topics: topics, options: options, days: days, now: now) }
}

/// The revision sessions of an exam.
public enum StudySessions {
    /// One line of the exam detail or of the preview.
    public struct Row: Equatable, Sendable, Identifiable {
        /// The task's ID, or the position in the preview.
        public let id: String
        /// The stored session (`nil` in the preview).
        public let taskID: TaskItem.ID?
        /// The topic, or "Whole exam".
        public let title: String
        /// "Tue, Oct 20".
        public let dateText: String
        /// "14:00 – 14:45".
        public let timeText: String
        public let isCompleted: Bool
        /// Not done and its end has passed.
        public let isOverdue: Bool
        /// "alkanes, Tue, Oct 20, 14:00 – 14:45, completed".
        public let accessibilityLabel: String
    }

    /// The live sessions of `examID`, by time.
    public static func tasks(of examID: Exam.ID, in database: TabulaDatabase) -> [TaskItem] {
        func key(_ task: TaskItem) -> LocalDateTime? {
            task.due?.date.map { LocalDateTime(date: $0, time: task.due?.time ?? .midnight) }
        }
        return database.tasks.filter { !$0.isDeleted && $0.kind == .study && $0.examID == examID }.sorted { a, b in
            switch (key(a), key(b)) {
            case let (x?, y?) where x != y: return x < y
            case (_?, nil): return true
            case (nil, _?): return false
            default: return a.id < b.id
            }
        }
    }

    /// Open sessions with nothing left to revise for: their exam is deleted, or finished with a date today or earlier (they
    /// would only turn overdue). `examID` limits the search to one exam. A mutation has no calendar context, so "today" is
    /// `now` in the settings' time zone, else the device's.
    static func obsoleteIDs(in database: TabulaDatabase, now: Date, of examID: Exam.ID? = nil) -> [TaskItem.ID] {
        let today = CalendarContext(settings: database.settings, deviceTimeZone: .current, localeFirstWeekday: .monday)
            .localDate(of: now)
        let over = Set(database.exams.filter { $0.isDeleted || ($0.isCompleted && $0.date <= today) }.map(\.id))
        return database.tasks.filter { task in
            guard !task.isDeleted, !task.isCompleted, task.kind == .study, let id = task.examID, over.contains(id) else { return false }
            return examID == nil || examID == id
        }.map(\.id).sorted()
    }

    /// Rows of the stored sessions.
    public static func rows(of examID: Exam.ID, in database: TabulaDatabase, now: LocalDateTime,
                            renderer: LocalizedTextRenderer) -> [Row] {
        tasks(of: examID, in: database).map { task in
            let end = task.due?.time
            let time = end.map { end in
                task.studyStart.map { renderer.formatter.timeRange($0, end) } ?? renderer.formatter.time(end)
            }
            return row(id: task.id.uuidString, taskID: task.id, title: task.title, date: task.due?.date, time: time ?? "",
                       isCompleted: task.isCompleted, isOverdue: TaskListModel.segment(of: task, now: now) == .overdue,
                       renderer: renderer)
        }
    }

    /// Rows of a plan that is not saved yet.
    public static func rows(of plan: StudyPlan, renderer: LocalizedTextRenderer) -> [Row] {
        plan.sessions.enumerated().map { index, session in
            row(id: String(index), taskID: nil, title: session.topic ?? renderer.string(forKey: "exams.revision.wholeExam"),
                date: session.date, time: renderer.formatter.timeRange(session.start, session.end), isCompleted: false,
                isOverdue: false, renderer: renderer)
        }
    }

    /// How many open sessions deleting `examID` deletes too (`editor.impact.sessions`).
    public static func openCount(of examID: Exam.ID, in database: TabulaDatabase) -> Int {
        tasks(of: examID, in: database).filter { !$0.isCompleted }.count
    }

    /// Keys looked up at runtime.
    static let catalogKeys = ["exams.revision.wholeExam", "a11y.task.completed", "a11y.task.overdue", "a11y.separator"]

    private static func row(id: String, taskID: TaskItem.ID?, title: String, date: LocalDate?, time: String, isCompleted: Bool,
                            isOverdue: Bool, renderer: LocalizedTextRenderer) -> Row {
        let dateText = date.map { renderer.formatter.date($0, style: .weekdayDayMonth) } ?? ""
        let state = isCompleted ? renderer.string(forKey: "a11y.task.completed")
            : isOverdue ? renderer.string(forKey: "a11y.task.overdue") : ""
        return Row(id: id, taskID: taskID, title: title, dateText: dateText, timeText: time, isCompleted: isCompleted,
                   isOverdue: isOverdue,
                   accessibilityLabel: [title, dateText, time, state].filter { !$0.isEmpty }
                       .joined(separator: renderer.string(forKey: "a11y.separator")))
    }
}

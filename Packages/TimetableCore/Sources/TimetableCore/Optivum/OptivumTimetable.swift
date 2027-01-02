import Foundation

/// The weekly plan of one class, the group choices it offers and the snapshot (docs/specs/SCHOOL_SYNC_OPTIVUM.md §3). Optivum
/// publishes one plan without dates of change: every lesson is weekly. The class is known by its name; its page number is looked
/// up in the list on every refresh (`OptivumClassList.entry(named:)`), because numbers move between plan versions.
public struct OptivumTimetable: Hashable, Sendable {
    /// The groups of one subject ("j.niemiecki": "1/2", "2/2"). A page writes marks per lesson, not which split they belong to,
    /// and "1/2" of one subject need not be the same pupils as "1/2" of another: the pupil chooses per subject.
    public struct Division: Hashable, Sendable {
        /// The subject: the key of the choice in a selection.
        public var key: String
        /// Marks as written ("1/2", "r", "#w07"), in order.
        public var groups: [String]
    }

    /// What the user chose: the class by name (the connection's scope), and per subject (`Division.key`) the group the pupil is
    /// in, a `#` code included; "" = none of its marked lessons (unmarked lessons are always in). Every divided subject has an
    /// answer: one the user was never asked about is a question (`groupsChanged`), never silently fewer lessons.
    public struct Selection: Codable, Hashable, Sendable {
        public var className: String
        public var groups: [String: String]

        public init(className: String, groups: [String: String] = [:]) {
            self.className = className
            self.groups = groups
        }

        enum CodingKeys: String, CodingKey { case className, groups }

        /// A stored selection is range-checked (the connection file is outside the core's control).
        public init(from decoder: any Decoder) throws {
            let values = try decoder.container(keyedBy: CodingKeys.self)
            className = try values.decode(String.self, forKey: .className)
            groups = try values.decodeIfPresent([String: String].self, forKey: .groups) ?? [:]
            guard !className.isEmpty, className.utf8.count <= 400, groups.count <= ShareLimits.maxSubjects,
                  groups.allSatisfy({ $0.key.utf8.count <= 400 && $0.value.utf8.count <= 400 }) else {
                throw DecodingError.dataCorrupted(.init(codingPath: decoder.codingPath, debugDescription: "not a class selection"))
            }
        }
    }

    /// What was left out or needs a look, counted for the preview.
    public struct LeftOut: Hashable, Sendable {
        /// Parts of cells without a subject, lessons in rows without times, and lessons over the cap.
        public var unplaced = 0
        /// The user's lessons that share a period with another of the user's lessons. Kept: they may be a school's alternating
        /// weeks, which Optivum pages do not mark in a way seen so far (OPT-1).
        public var sharedPeriod = 0

        public init() {}

        public var total: Int { unplaced + sharedPeriod }
    }

    public let page: OptivumClassPage
    public let divisions: [Division]

    /// A page without any lesson is `empty` (a plan between versions): try later, never delete.
    public init(page: OptivumClassPage) throws(OptivumError) {
        guard page.cells.contains(where: { !$0.lessons.isEmpty }) else { throw .empty }
        self.page = page
        var marks: [String: Set<String>] = [:]
        for lesson in page.cells.flatMap(\.lessons) {
            if let group = lesson.group { marks[lesson.subject, default: []].insert(group) }
        }
        // Numeric order, a plain `<` between names equal as numbers ("wf 1"/"wf 01"): a Set's order is random per process.
        divisions = marks.map { Division(key: $0.key, groups: $0.value.sorted(by: BakalariFinder.byName)) }
            .sorted { BakalariFinder.byName($0.key, $1.key) }
    }

    /// The scope of a class connection: the plan's folder and the class name (part of every ID; page numbers move).
    public static func scope(school: OptivumSchool, className: String) -> String { school.key + "|class:" + className }

    /// Throws `groupsChanged` when a chosen group (or `#` code) is gone, or a subject is divided that the user has no answer for
    /// (a subject split in a new plan version): ask again, never silently fewer lessons.
    public func check(_ selection: Selection) throws(OptivumError) {
        for (subject, group) in selection.groups where !group.isEmpty && divisions.first(where: { $0.key == subject })?.groups.contains(group) != true {
            throw .groupsChanged
        }
        guard divisions.allSatisfy({ selection.groups[$0.key] != nil }) else { throw .groupsChanged }
    }

    /// The weekly lessons of the class for the user's groups. Every external ID comes from content (subject, mark, day, period),
    /// never from the page's numbers or a `#` code (both change between plan versions), so the student's notes stay. A page of another class than the
    /// selection is `classNotFound` (look it up by name again).
    public func snapshot(school: OptivumSchool, selection: Selection) throws(OptivumError) -> (SchoolSnapshot, LeftOut) {
        guard page.className == ICSExpansion.clean(selection.className) else { throw .classNotFound }
        try check(selection)
        var leftOut = LeftOut()
        leftOut.unplaced = page.unreadable
        // Bell periods: rows with a label and valid times, in order, not overlapping; a row that is not one keeps its own times.
        var periods: [SchoolPeriod] = [], periodOfRow: [Int: Int] = [:]
        for (index, row) in page.rows.enumerated() {
            guard let start = row.start, let end = row.end, start < end, !row.label.isEmpty, periods.count < ShareLimits.maxPeriodsPerSchedule,
                  !periods.contains(where: { $0.externalID == row.label }), periods.last.map({ $0.end <= start }) ?? true else { continue }
            periodOfRow[index] = periods.count
            periods.append(SchoolPeriod(externalID: row.label, label: row.label, start: start, end: end))
        }
        var lessons: [SchoolLesson] = [], rowsOf: [[String]] = [], taken: [String: Int] = [:]
        for cell in page.cells {
            let last = min(cell.row + cell.span, page.rows.count) - 1
            var slot: (period: String?, span: Int, start: LocalTime?, end: LocalTime?, key: String)?
            if let first = periodOfRow[cell.row], let end = periodOfRow[last], end - first == last - cell.row {
                slot = (periods[first].externalID, last - cell.row + 1, nil, nil, periods[first].externalID)
            } else if let start = page.rows[cell.row].start, let end = page.rows[last].end, start < end {
                slot = (nil, 1, start, end, "t\(start.minuteOfDay)-\(end.minuteOfDay)")
            }
            for lesson in cell.lessons where lesson.group == nil || selection.groups[lesson.subject] == lesson.group {
                guard let slot else { leftOut.unplaced += 1; continue }
                let rows = (cell.row...last).map { "\(cell.weekday.rawValue)|\($0)" }
                rows.forEach { taken[$0, default: 0] += 1 }
                rowsOf.append(rows)
                let mark = lesson.group.map { $0.hasPrefix("#") ? "#" : $0 } ?? ""
                lessons.append(SchoolLesson(externalID: "\(lesson.subject)|\(mark)|\(cell.weekday.rawValue)|\(slot.key)",
                                            subjectID: lesson.subject, weekday: cell.weekday, periodID: slot.period, span: slot.span,
                                            start: slot.start, end: slot.end, room: lesson.room, teacher: lesson.teacher, groups: lesson.group))
            }
        }
        // Identical keys (one subject and group twice at one time) get a counter in page order, so a new room or teacher keeps
        // the IDs (rows the school reorders can still swap them: RISKS 184).
        var counts: [String: Int] = [:]
        for position in lessons.indices {
            let key = lessons[position].externalID, count = counts[key, default: 0]
            counts[key] = count + 1
            if count > 0 { lessons[position].externalID = key + "|" + String(count) }
        }
        // Every row a lesson covers counts, so a two-period lesson meeting another in its second period is shared too.
        leftOut.sharedPeriod = rowsOf.filter { $0.contains { taken[$0]! > 1 } }.count
        if lessons.count > ShareLimits.maxLessons {
            leftOut.unplaced += lessons.count - ShareLimits.maxLessons
            lessons = Array(lessons.prefix(ShareLimits.maxLessons))
        }
        let subjects = Set(lessons.map(\.subjectID)).sorted(by: BakalariFinder.byName)
            .map { SchoolSubject(externalID: $0, name: $0) }
        let snapshot = SchoolSnapshot(
            source: "optivum", scope: Self.scope(school: school, className: page.className), name: page.className,
            subjects: subjects, timetable: SchoolTimetable(periods: periods, days: Set(page.days), lessons: lessons))
        return (snapshot, leftOut)
    }
}

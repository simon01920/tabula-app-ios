import Foundation

/// What a school publishes without sign-in (`getTTViewerData`).
public struct EduPageTimetableList: Hashable, Sendable {
    public struct Entry: Hashable, Sendable {
        public var number: String
        public var year: Int?
        public var text: String
        public var from: LocalDate?
        public var hidden: Bool
    }

    public enum Availability: Hashable, Sendable {
        /// A timetable can be read: this one.
        case published(Entry)
        /// The school shows its timetable only to signed-in users.
        case signInRequired
        /// Nothing visible and no sign-in offered.
        case nothingPublished
    }

    public var entries: [Entry]
    public var defaultNumber: String?
    /// Whether the dated view (changes) may be read.
    public var datedAllowed: Bool
    public var asksLogin: Bool

    public init(answer: Data) throws(EduPageError) {
        guard let r = EduPageJSON.object(try EduPageJSON.object(answer)["r"]) else { throw .unreadable }
        let regular = EduPageJSON.object(r["regular"])
        entries = EduPageJSON.objects(regular?["timetables"]).compactMap { row in
            guard let number = EduPageJSON.text(row["tt_num"]) else { return nil }
            return Entry(number: number, year: EduPageJSON.int(row["year"]), text: EduPageJSON.name(row["text"]) ?? number,
                         from: EduPageJSON.date(row["datefrom"]), hidden: EduPageJSON.bool(row["hidden"]))
        }
        defaultNumber = EduPageJSON.text(regular?["default_num"])
        datedAllowed = EduPageJSON.bool(EduPageJSON.object(r["current"])?["allow"])
        asksLogin = EduPageJSON.bool(r["asklogin"])
    }

    /// The timetable to read on `today`: the school's default when it is visible, else the visible one that started last on or
    /// before today, else the next one to start. Hidden timetables are never read. Private = no visible one and `asklogin`.
    public func availability(today: LocalDate) -> Availability {
        let visible = entries.filter { !$0.hidden }
        if let number = defaultNumber, let entry = visible.first(where: { $0.number == number }) { return .published(entry) }
        let started = visible.filter { ($0.from ?? .earliest) <= today }.max { ($0.from ?? .earliest) < ($1.from ?? .earliest) }
        if let entry = started ?? visible.min(by: { ($0.from ?? .latest) < ($1.from ?? .latest) }) { return .published(entry) }
        return asksLogin ? .signInRequired : .nothingPublished
    }

    /// The year EduPage files a date under: the school year starting in August.
    public static func schoolYear(of date: LocalDate) -> Int { date.month >= 8 ? date.year : date.year - 1 }
}

/// One timetable (`regularttGetData`): its tables, read leniently. `studentids` are never read.
public struct EduPageBase: Hashable, Sendable {
    public struct Period: Hashable, Sendable {
        /// What cards and dated items name it by (`period`; at some schools period "0" is named "1").
        public var key: String
        public var label: String?
        public var start: LocalTime
        public var end: LocalTime
    }

    public struct Named: Hashable, Sendable {
        public var id: String
        public var name: String
        public var short: String?
    }

    public struct Group: Hashable, Sendable {
        public var id: String
        public var name: String
        public var classID: String
        public var entireClass: Bool
    }

    /// A way a class is split; only divisions with more than one group are offered.
    public struct Division: Hashable, Sendable {
        public var id: String
        public var classID: String
        public var groups: [Group]
    }

    struct LessonRow: Hashable, Sendable {
        var id: String
        var subjectID: String
        var teacherIDs: [String]
        var groupIDs: [String]
        var classIDs: [String]
        var span: Int
        var terms: String
    }

    struct Card: Hashable, Sendable {
        var id: String
        var lessonID: String
        var period: String
        var days: String
        var weeks: String
        var classroomIDs: [String]
    }

    /// Ascending, without overlaps (a period that overlaps an earlier one is left out).
    public var periods: [Period]
    /// Week names of the cycle (`weeks` table), e.g. ["Week A", "Week B"].
    public var weeks: [Named]
    public var terms: [Named]
    public var days: [Named]
    /// By name.
    public var classes: [Named]
    public var subjects: [String: Named]
    var groups: [String: Group]
    var divisionRows: [Division]
    /// Short names only: the public timetable has no full teacher names.
    var teachers: [String: String]
    var classrooms: [String: String]
    var lessons: [String: LessonRow]
    var cards: [Card]

    public init(answer: Data) throws(EduPageError) {
        let root = try EduPageJSON.object(answer)
        guard let tables = EduPageJSON.object(EduPageJSON.object(root["r"])?["dbiAccessorRes"])?["tables"] as? [Any] else {
            throw .unreadable
        }
        var rows: [String: [[String: Any]]] = [:]
        for table in EduPageJSON.objects(tables) {
            if let id = EduPageJSON.string(table["id"]) { rows[id] = EduPageJSON.objects(table["data_rows"]) }
        }
        func named(_ table: String, name: String = "name") -> [Named] {
            (rows[table] ?? []).compactMap { row in
                guard let id = EduPageJSON.text(row["id"]) else { return nil }
                let short = EduPageJSON.name(row["short"])
                guard let label = EduPageJSON.name(row[name]) ?? short else { return nil }
                return Named(id: id, name: label, short: short)
            }
        }
        var periods: [Period] = []
        for row in rows["periods"] ?? [] {
            guard let key = EduPageJSON.text(row["period"]) ?? EduPageJSON.text(row["id"]),
                  let start = EduPageJSON.time(row["starttime"]), let end = EduPageJSON.time(row["endtime"]), start < end else { continue }
            periods.append(Period(key: key, label: EduPageJSON.name(row["name"]) ?? EduPageJSON.name(row["short"]), start: start, end: end))
        }
        periods.sort { ($0.start, $0.end) < ($1.start, $1.end) }
        var kept: [Period] = []
        for period in periods where (kept.last.map { $0.end <= period.start } ?? true) && !kept.contains(where: { $0.key == period.key }) {
            kept.append(period)
        }
        self.periods = Array(kept.prefix(ShareLimits.maxPeriodsPerSchedule))
        weeks = named("weeks")
        terms = named("terms")
        days = named("days")
        classes = named("classes").sorted(by: Self.byName)
        subjects = Dictionary(named("subjects").map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        teachers = Dictionary(named("teachers", name: "short").map { ($0.id, $0.name) }, uniquingKeysWith: { first, _ in first })
        classrooms = Dictionary(named("classrooms").map { ($0.id, $0.name) }, uniquingKeysWith: { first, _ in first })
        var groups: [String: Group] = [:]
        for row in rows["groups"] ?? [] {
            guard let id = EduPageJSON.text(row["id"]), let classID = EduPageJSON.text(row["classid"]) else { continue }
            groups[id] = Group(id: id, name: EduPageJSON.name(row["name"]) ?? id, classID: classID,
                               entireClass: EduPageJSON.bool(row["entireclass"]))
        }
        self.groups = groups
        divisionRows = (rows["divisions"] ?? []).compactMap { row in
            guard let id = EduPageJSON.text(row["id"]), let classID = EduPageJSON.text(row["classid"]) else { return nil }
            return Division(id: id, classID: classID, groups: EduPageJSON.strings(row["groupids"]).compactMap { groups[$0] })
        }
        var lessons: [String: LessonRow] = [:]
        for row in rows["lessons"] ?? [] {
            guard let id = EduPageJSON.text(row["id"]), let subject = EduPageJSON.text(row["subjectid"]) else { continue }
            lessons[id] = LessonRow(id: id, subjectID: subject, teacherIDs: EduPageJSON.strings(row["teacherids"]),
                                    groupIDs: EduPageJSON.strings(row["groupids"]), classIDs: EduPageJSON.strings(row["classids"]),
                                    span: min(max(EduPageJSON.int(row["durationperiods"]) ?? 1, 1), ShareLimits.maxSpan),
                                    terms: EduPageJSON.string(row["terms"]) ?? "")
        }
        self.lessons = lessons
        cards = (rows["cards"] ?? []).compactMap { row in
            guard let id = EduPageJSON.text(row["id"]), let lesson = EduPageJSON.text(row["lessonid"]) else { return nil }
            return Card(id: id, lessonID: lesson, period: EduPageJSON.text(row["period"]) ?? "", days: EduPageJSON.string(row["days"]) ?? "",
                        weeks: EduPageJSON.string(row["weeks"]) ?? "", classroomIDs: EduPageJSON.strings(row["classroomids"]))
        }
        .sorted { $0.id < $1.id }
        guard !self.periods.isEmpty || !classes.isEmpty else { throw .unreadable }
    }

    // MARK: Choices

    /// The divisions of a class in which the user picks a group (more than one group, none of them the whole class).
    public func divisions(ofClass classID: String) -> [Division] {
        divisionRows.filter { $0.classID == classID && $0.groups.count > 1 && !$0.groups.contains(where: \.entireClass) }
    }

    /// `true` when the lessons of the class differ between weeks of the cycle, so which week is A must be known.
    public func needsWeekCycle(classID: String, groupIDs: Set<String>, term: Int?) -> Bool {
        cycleLength != nil && placements(classID: classID, groupIDs: groupIDs, term: term).lessons.contains { $0.cycleWeeks != nil }
    }

    /// 2…6 weeks; `nil` when the timetable has one week, or more than a week cycle can hold.
    var cycleLength: Int? { WeekCycle.validLengths.contains(weeks.count) ? weeks.count : nil }

    // MARK: Snapshot

    /// What the user chose: the class, groups (a division with none of its groups chosen = "None"), a term when there are
    /// several (index into `terms`), and which week of the cycle the week containing `weekAnchor.date` is.
    public struct Selection: Codable, Hashable, Sendable {
        public var classID: String
        public var groupIDs: Set<String>
        public var term: Int?
        public var weekAnchor: WeekAnchor?

        public init(classID: String, groupIDs: Set<String> = [], term: Int? = nil, weekAnchor: WeekAnchor? = nil) {
            self.classID = classID
            self.groupIDs = groupIDs
            self.term = term
            self.weekAnchor = weekAnchor
        }
    }

    public struct WeekAnchor: Codable, Hashable, Sendable {
        public var date: LocalDate
        public var week: Int

        public init(date: LocalDate, week: Int) {
            self.date = date
            self.week = week
        }
    }

    /// What was left out, counted for the preview.
    public struct LeftOut: Hashable, Sendable {
        /// Cards without a day, a known period or a known subject.
        public var unplaced = 0
        /// Cards in only some weeks of a cycle longer than 6 weeks.
        public var unsupportedWeeks = 0
        /// Dated items whose period or subject is not in the timetable.
        public var unreadableChanges = 0

        public init() {}
    }

    /// The scope of a class connection: school and class (part of every ID).
    public static func scope(school: EduPageSchool, classID: String) -> String { school.subdomain + "|class:" + classID }

    /// The weekly timetable of the chosen class and groups as a snapshot (subjects by name; colours come from the planner).
    /// A cycle without `selection.weekAnchor` takes the week of `today` as week 1: ask first (`needsWeekCycle`,
    /// `EduPageDated.detectWeek`).
    public func snapshot(school: EduPageSchool, selection: Selection, today: LocalDate) throws(EduPageError) -> (SchoolSnapshot, LeftOut) {
        guard let schoolClass = classes.first(where: { $0.id == selection.classID }) else { throw .classNotFound }
        var (lessons, leftOut) = placements(classID: selection.classID, groupIDs: selection.groupIDs, term: selection.term)
        var cycle: SchoolWeekCycle?
        if let length = cycleLength, lessons.contains(where: { $0.cycleWeeks != nil }) {
            let anchor = selection.weekAnchor ?? WeekAnchor(date: today, week: 1)
            let labels = weeks.map { $0.short ?? $0.name }
            cycle = SchoolWeekCycle(length: length, labels: Set(labels).count == length ? labels : nil,
                                    anchorDate: RotationResolver(scheme: .none, firstWeekday: .monday).startOfWeek(containing: anchor.date),
                                    anchorWeek: min(max(anchor.week, 1), length))
        } else {
            for index in lessons.indices { lessons[index].cycleWeeks = nil }
        }
        if lessons.count > ShareLimits.maxLessons {
            leftOut.unplaced += lessons.count - ShareLimits.maxLessons
            lessons = Array(lessons.prefix(ShareLimits.maxLessons))
        }
        let days = Set(self.days.indices.compactMap { Weekday(rawValue: $0 + 1) }).union(lessons.map(\.weekday))
        let snapshot = SchoolSnapshot(
            source: "edupage", scope: Self.scope(school: school, classID: selection.classID), name: schoolClass.name,
            subjects: schoolSubjects(Set(lessons.map(\.subjectID))),
            timetable: SchoolTimetable(periods: periods.map { SchoolPeriod(externalID: $0.key, label: $0.label, start: $0.start, end: $0.end) },
                                       days: days.isEmpty ? Weekday.workweek : days, weekCycle: cycle, lessons: lessons))
        return (snapshot, leftOut)
    }

    /// Name order with numbers compared as numbers ("2.A" before "10.A"), the same on every device; ties by ID.
    static func byName(_ a: Named, _ b: Named) -> Bool {
        let order = a.name.compare(b.name, options: .numeric)
        return order == .orderedSame ? a.id < b.id : order == .orderedAscending
    }

    /// Subjects with these IDs, by name.
    func schoolSubjects(_ ids: Set<String>) -> [SchoolSubject] {
        ids.compactMap { subjects[$0] }.sorted(by: Self.byName)
            .map { SchoolSubject(externalID: $0.id, name: $0.name, shortName: $0.short) }
    }

    /// Groups of the class the user is in: the whole class, the chosen ones, and groups nobody chooses (a division of one).
    func isUsersGroup(_ group: Group, chosen: Set<String>, offered: Set<String>) -> Bool {
        group.entireClass || chosen.contains(group.id) || !offered.contains(group.id)
    }

    /// `true` when a lesson with these groups is for the user (a lesson naming no group of the class is for the whole class).
    func isForUser(groupIDs: [String], classID: String, chosen: Set<String>) -> Bool {
        let own = groupIDs.compactMap { groups[$0] }.filter { $0.classID == classID }
        guard !own.isEmpty else { return true }
        let offered = Set(divisions(ofClass: classID).flatMap { $0.groups.map(\.id) })
        return own.contains { isUsersGroup($0, chosen: chosen, offered: offered) }
    }

    /// Names of the user's groups in the class, plus "" for the whole class (dated items name groups, not IDs), and the names of
    /// every group of the class.
    func groupNames(classID: String, chosen: Set<String>) -> (users: Set<String>, all: Set<String>) {
        let offered = Set(divisions(ofClass: classID).flatMap { $0.groups.map(\.id) })
        let own = groups.values.filter { $0.classID == classID }
        return (Set(own.filter { isUsersGroup($0, chosen: chosen, offered: offered) }.map(\.name)).union([""]), Set(own.map(\.name)))
    }

    func teacherText(_ ids: [String]) -> String? {
        let names = ids.compactMap { teachers[$0] }
        return names.isEmpty ? nil : ICSExpansion.clean(names.joined(separator: ", "))
    }

    func roomText(_ ids: [String]) -> String? {
        let names = ids.compactMap { classrooms[$0] }
        return names.isEmpty ? nil : ICSExpansion.clean(names.joined(separator: ", "))
    }

    /// The weekly lessons of the class: one per card and day. Masks of any length are read position by position (day 0 =
    /// Monday); an empty weeks mask, or one with every week of the cycle, is every week.
    func placements(classID: String, groupIDs: Set<String>, term: Int?) -> (lessons: [SchoolLesson], leftOut: LeftOut) {
        var result: [SchoolLesson] = [], leftOut = LeftOut()
        let periodKeys = Set(periods.map(\.key))
        let weekCount = weeks.count
        for card in cards {
            guard let lesson = lessons[card.lessonID], lesson.classIDs.contains(classID),
                  isForUser(groupIDs: lesson.groupIDs, classID: classID, chosen: groupIDs) else { continue }
            let termMask = Array(lesson.terms)
            // Like weeks: a position missing from a shorter mask is off.
            if let term, terms.count > 1, !termMask.isEmpty, (termMask.indices.contains(term) ? termMask[term] : "0") != "1" { continue }
            let days = Array(card.days).enumerated().filter { $0.element == "1" }.compactMap { Weekday(rawValue: $0.offset + 1) }
            guard periodKeys.contains(card.period), !days.isEmpty, subjects[lesson.subjectID] != nil else { leftOut.unplaced += 1; continue }
            var cycleWeeks: Set<Int>?
            let mask = Array(card.weeks)
            if weekCount > 1, !mask.isEmpty {
                let on = Set((0..<weekCount).filter { $0 < mask.count && mask[$0] == "1" }.map { $0 + 1 })
                if on.isEmpty { leftOut.unplaced += 1; continue }
                if on.count < weekCount {
                    guard cycleLength != nil else { leftOut.unsupportedWeeks += 1; continue }
                    cycleWeeks = on
                }
            }
            for day in days {
                result.append(SchoolLesson(externalID: days.count == 1 ? card.id : card.id + "|" + String(day.rawValue),
                                           subjectID: lesson.subjectID, weekday: day, cycleWeeks: cycleWeeks, periodID: card.period,
                                           span: span(lesson.span, from: card.period), room: roomText(card.classroomIDs),
                                           teacher: teacherText(lesson.teacherIDs)))
            }
        }
        return (result, leftOut)
    }

    /// `span` cut to the periods left from `key` on.
    func span(_ span: Int, from key: String) -> Int {
        guard let index = periods.firstIndex(where: { $0.key == key }) else { return 1 }
        return min(max(span, 1), periods.count - index)
    }
}

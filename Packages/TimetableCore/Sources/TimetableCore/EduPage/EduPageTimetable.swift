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
    public func needsWeekCycle(_ selection: Selection, today: LocalDate) -> Bool {
        guard cycleLength != nil, let chosen = try? resolve(selection) else { return false }
        return placements(chosen, term: term(selection, today: today)).lessons.contains { $0.cycleWeeks != nil }
    }

    /// 2…6 weeks; `nil` when the timetable has one week, or more than a week cycle can hold.
    var cycleLength: Int? { WeekCycle.validLengths.contains(weeks.count) ? weeks.count : nil }

    /// The half-year of `today` when the timetable has two terms (February–July = the second), else the first; `nil` with one.
    /// EduPage's public terms have no dates.
    public func defaultTerm(today: LocalDate) -> Int? {
        guard terms.count > 1 else { return nil }
        return terms.count == 2 && (2...7).contains(today.month) ? 1 : 0
    }

    func term(_ selection: Selection, today: LocalDate) -> Int? { selection.term ?? defaultTerm(today: today) }

    // MARK: Snapshot

    /// What the user chose, by name, because EduPage numbers classes, groups, lessons and cards anew in every timetable version:
    /// the class; per division (key: `divisionKey`) the chosen group's name, a division not named = "None"; a term (`nil` = by
    /// date); which week of the cycle the week containing `weekAnchor.date` is, and `weekShift`, a correction found later (it moves
    /// the lessons from today on, never the cycle, so past weeks stay). Found again by name after every read (`resolve`).
    public struct Selection: Codable, Hashable, Sendable {
        public var className: String
        public var groups: [String: String]
        public var term: Int?
        public var weekAnchor: WeekAnchor?
        public var weekShift: Int?

        public init(className: String, groups: [String: String] = [:], term: Int? = nil, weekAnchor: WeekAnchor? = nil) {
            self.className = className
            self.groups = groups
            self.term = term
            self.weekAnchor = weekAnchor
        }
    }

    /// The subjects the groups of `division` are taught (names, sorted): tells a pupil which split of the class a choice is about
    /// ("English, German" rather than "Group 1 / Group 2").
    public func subjectNames(of division: Division) -> [String] {
        let ids = Set(division.groups.map(\.id))
        return Set(lessons.values.filter { $0.classIDs.contains(division.classID) && !ids.isDisjoint(with: $0.groupIDs) }
            .compactMap { subjectName($0.subjectID) }).sorted()
    }

    /// The key of a division in a selection: its sorted group names; when another division of the class has the same names, plus
    /// "#" and the sorted subject names of its lessons, so the key never depends on the order in the answer. Divisions equal in
    /// both ("twins") get "#2", "#3" by order: a school that swaps twins swaps the user's choice there (documented limit; never asked
    /// again for good).
    public func divisionKeys(ofClass classID: String) -> [(division: Division, key: String)] {
        let all = divisions(ofClass: classID)
        let allNames = all.map { $0.groups.map(\.name).sorted().joined(separator: "|") }
        let counts = Dictionary(allNames.map { ($0, 1) }, uniquingKeysWith: +)
        // Subject names per group of the class, once (only needed when two divisions share their names).
        var subjectsByGroup: [String: Set<String>] = [:]
        if counts.values.contains(where: { $0 > 1 }) {
            for lesson in lessons.values where lesson.classIDs.contains(classID) {
                guard let name = subjectName(lesson.subjectID) else { continue }
                for group in lesson.groupIDs { subjectsByGroup[group, default: []].insert(name) }
            }
        }
        var seen: [String: Int] = [:]
        return zip(all, allNames).map { division, names in
            guard counts[names, default: 0] > 1 else { return (division, names) }
            let subjects = Set(division.groups.flatMap { subjectsByGroup[$0.id] ?? [] }).sorted().joined(separator: ",")
            let key = names + "#" + subjects
            seen[key, default: 0] += 1
            return (division, seen[key]! == 1 ? key : key + "#\(seen[key]!)")
        }
    }

    /// The week containing `date` is cycle week `week`; with `isoWeekParityOffset` the cycle follows the printed ISO week number
    /// (`SchoolWeekCycle.isoWeekParityOffset`) and `date`/`week` only record what was seen.
    public struct WeekAnchor: Codable, Hashable, Sendable {
        public var date: LocalDate
        public var week: Int
        public var isoWeekParityOffset: Int?

        public init(date: LocalDate, week: Int, isoWeekParityOffset: Int? = nil) {
            self.date = date
            self.week = week
            self.isoWeekParityOffset = isoWeekParityOffset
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

    /// The class and the user's groups in this timetable version, by their IDs here; `offered` = groups of divisions the user
    /// picks in.
    struct Chosen {
        var classID: String
        var groupIDs: Set<String>
        var offered: Set<String>
    }

    /// Throws `classNotFound` or `groupsChanged` when `selection` no longer fits this timetable version (ask again).
    public func check(_ selection: Selection) throws(EduPageError) { _ = try resolve(selection) }

    /// The class and groups of `selection` in this version, found by name. A class that is gone is `classNotFound`; a chosen
    /// group or its division that is gone is `groupsChanged` (ask again: never silently fewer lessons).
    func resolve(_ selection: Selection) throws(EduPageError) -> Chosen {
        guard let schoolClass = classes.first(where: { $0.name == selection.className }) else { throw .classNotFound }
        let keyed = divisionKeys(ofClass: schoolClass.id)
        var chosen = Set<String>()
        for (key, name) in selection.groups {
            guard let group = keyed.first(where: { $0.key == key })?.division.groups.first(where: { $0.name == name }) else {
                throw .groupsChanged
            }
            chosen.insert(group.id)
        }
        return Chosen(classID: schoolClass.id, groupIDs: chosen, offered: Set(keyed.flatMap { $0.division.groups.map(\.id) }))
    }

    /// The scope of a class connection: school and class name (part of every ID; class numbers change between versions).
    public static func scope(school: EduPageSchool, className: String) -> String { school.subdomain + "|class:" + className }

    /// The weekly timetable of the chosen class and groups as a snapshot (subjects by name; colours come from the planner).
    /// Every external ID comes from content (subject name, groups, day, period, weeks), never from EduPage's numbers.
    /// A cycle without `selection.weekAnchor` takes the week of `today` as week 1: ask first (`needsWeekCycle`, `detectWeek`).
    public func snapshot(school: EduPageSchool, selection: Selection, today: LocalDate) throws(EduPageError) -> (SchoolSnapshot, LeftOut) {
        let chosen = try resolve(selection)
        // Any stored number is safe: the shift and the offset are taken modulo the cycle (no overflow, no trap).
        let shift = LocalDate.floorMod(selection.weekShift ?? 0, cycleLength ?? 1)
        var (lessons, leftOut) = placements(chosen, term: term(selection, today: today), shift: shift)
        var cycle: SchoolWeekCycle?
        if let length = cycleLength, lessons.contains(where: { $0.cycleWeeks != nil }) {
            let anchor = selection.weekAnchor ?? WeekAnchor(date: today, week: 1)
            // The cycle's labels follow the shift, so "A" stays the school's A.
            let school = weeks.map { $0.short ?? $0.name }
            let labels = school.indices.map { school[LocalDate.floorMod($0 + shift, length)] }
            let names = Set(labels).count == length ? labels : nil
            cycle = anchor.isoWeekParityOffset.map { SchoolWeekCycle(length: length, labels: names, isoWeekParityOffset: LocalDate.floorMod($0, length)) }
                ?? SchoolWeekCycle(length: length, labels: names,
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
            source: "edupage", scope: Self.scope(school: school, className: selection.className), name: selection.className,
            subjects: schoolSubjects(Set(lessons.map(\.subjectID))),
            timetable: SchoolTimetable(periods: periods.map { SchoolPeriod(externalID: $0.key, label: $0.label, start: $0.start, end: $0.end) },
                                       days: days.isEmpty ? Weekday.workweek : days, weekCycle: cycle, lessons: lessons))
        return (snapshot, leftOut)
    }

    /// `selection` with the week of the cycle found again in the dated weeks (every refresh, when the school allows the dated
    /// view: a school may restart its A/B count, e.g. after the ISO week 53 of 2026); unchanged when they do not say.
    /// Without an anchor yet the found one is taken. With one, the cycle stays (past weeks never move) and `weekShift` records
    /// how far the school's weeks are off from today on.
    public func refreshed(_ selection: Selection, dated: [EduPageDated], today: LocalDate) -> Selection {
        guard case .found(let found) = detectWeek(dated, selection: selection, today: today), let length = cycleLength else { return selection }
        var result = selection
        guard let anchor = selection.weekAnchor else {
            result.weekAnchor = found
            return result
        }
        let cycle = anchor.isoWeekParityOffset.map { SchoolWeekCycle(length: length, labels: nil, isoWeekParityOffset: LocalDate.floorMod($0, length)) }
            ?? SchoolWeekCycle(length: length, labels: nil,
                               anchorDate: RotationResolver(scheme: .none, firstWeekday: .monday).startOfWeek(containing: anchor.date),
                               anchorWeek: min(max(anchor.week, 1), length))
        guard let rotationWeek = RotationResolver(scheme: .weekCycle(WeekCycle(length: length, anchor: cycle.anchor)), firstWeekday: .monday)
            .cycleWeek(on: found.date) else { return selection }
        let shift = LocalDate.floorMod(found.week - rotationWeek, length)
        result.weekShift = shift == 0 ? nil : shift
        return result
    }

    /// Name order with numbers compared as numbers ("2.A" before "10.A"), the same on every device; ties by ID.
    static func byName(_ a: Named, _ b: Named) -> Bool {
        let order = a.name.compare(b.name, options: .numeric)
        return order == .orderedSame ? a.id < b.id : order == .orderedAscending
    }

    /// The subjects with these names (a subject's external ID is its name), by name.
    func schoolSubjects(_ names: Set<String>) -> [SchoolSubject] {
        var seen = Set<String>()
        return subjects.values.sorted(by: Self.byName).filter { names.contains($0.name) && seen.insert($0.name).inserted }
            .map { SchoolSubject(externalID: $0.name, name: $0.name, shortName: $0.short) }
    }

    /// The name of the subject with this ID in this version.
    func subjectName(_ id: String?) -> String? { id.flatMap { subjects[$0]?.name } }

    /// Groups of the class the user is in: the whole class, the chosen ones, and groups nobody chooses (a division of one).
    func isUsersGroup(_ group: Group, _ chosen: Chosen) -> Bool {
        group.entireClass || chosen.groupIDs.contains(group.id) || !chosen.offered.contains(group.id)
    }

    /// The groups of the class a lesson names; empty = the whole class.
    func ownGroups(_ groupIDs: [String], _ chosen: Chosen) -> [Group] {
        groupIDs.compactMap { groups[$0] }.filter { $0.classID == chosen.classID }
    }

    /// Names of the user's groups in the class, plus "" for the whole class (dated items name groups, not IDs).
    func groupNames(_ chosen: Chosen) -> Set<String> {
        Set(groups.values.filter { $0.classID == chosen.classID && isUsersGroup($0, chosen) }.map(\.name)).union([""])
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
    /// Monday); an empty weeks mask, or one with every week of the cycle, is every week. External ID = subject name, groups,
    /// day, period and weeks, plus a counter for identical ones (in room and teacher order).
    /// `shift`: the school's week w is cycle week w − shift (a correction found after connecting).
    func placements(_ chosen: Chosen, term: Int?, shift: Int = 0) -> (lessons: [SchoolLesson], leftOut: LeftOut) {
        var result: [SchoolLesson] = [], leftOut = LeftOut()
        let periodKeys = Set(periods.map(\.key))
        let weekCount = weeks.count
        // What depends on the lesson only, once per lesson (many cards share one; a hostile lesson can be huge).
        var perLesson: [String: (included: Bool, groupKey: String, teacher: String?)] = [:]
        for card in cards {
            guard let lesson = lessons[card.lessonID] else { continue }
            let info = perLesson[lesson.id] ?? {
                let own = ownGroups(lesson.groupIDs, chosen)
                // Like weeks: a position missing from a shorter mask is off.
                let inTerm = term.map { terms.count <= 1 || lesson.terms.isEmpty || $0 >= 0 && lesson.terms.dropFirst($0).first == "1" } ?? true
                return (lesson.classIDs.contains(chosen.classID) && (own.isEmpty || own.contains { isUsersGroup($0, chosen) }) && inTerm,
                        own.filter { !$0.entireClass }.map(\.name).sorted().joined(separator: ","), teacherText(lesson.teacherIDs))
            }()
            perLesson[lesson.id] = info
            guard info.included else { continue }
            let days = Array(card.days).enumerated().filter { $0.element == "1" }.compactMap { Weekday(rawValue: $0.offset + 1) }
            guard periodKeys.contains(card.period), !days.isEmpty, let subject = subjectName(lesson.subjectID) else {
                leftOut.unplaced += 1
                continue
            }
            var cycleWeeks: Set<Int>?
            let mask = Array(card.weeks)
            if weekCount > 1, !mask.isEmpty {
                let on = Set(mask.indices.filter { $0 < weekCount && mask[$0] == "1" }.map { $0 + 1 })
                if on.isEmpty { leftOut.unplaced += 1; continue }
                if on.count < weekCount {
                    guard let length = cycleLength else { leftOut.unsupportedWeeks += 1; continue }
                    cycleWeeks = Set(on.map { LocalDate.floorMod($0 - 1 - shift, length) + 1 })
                }
            }
            let groupKey = info.groupKey
            for day in days {
                let weeksKey = cycleWeeks.map { $0.sorted().map(String.init).joined(separator: ",") } ?? "*"
                result.append(SchoolLesson(externalID: "\(subject)|\(groupKey)|\(day.rawValue)|\(card.period)|\(weeksKey)",
                                           subjectID: subject, weekday: day, cycleWeeks: cycleWeeks, periodID: card.period,
                                           span: span(lesson.span, from: card.period), room: roomText(card.classroomIDs),
                                           teacher: info.teacher, groups: groupKey))
            }
        }
        // Identical keys (two lessons of one subject and group in one period) get a counter, in a stable order.
        result.sort { ($0.externalID, $0.room ?? "", $0.teacher ?? "", $0.span) < ($1.externalID, $1.room ?? "", $1.teacher ?? "", $1.span) }
        var counts: [String: Int] = [:]
        for index in result.indices {
            let key = result[index].externalID
            let count = counts[key, default: 0]
            counts[key] = count + 1
            if count > 0 { result[index].externalID = key + "|" + String(count) }
        }
        return (result, leftOut)
    }

    /// `span` cut to the periods left from `key` on.
    func span(_ span: Int, from key: String) -> Int {
        guard let index = periods.firstIndex(where: { $0.key == key }) else { return 1 }
        return min(max(span, 1), periods.count - index)
    }
}

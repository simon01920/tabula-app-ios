import Foundation

/// The permanent timetable of one class, the choices it offers (groups, week cycle) and the snapshot: weekly lessons from the
/// permanent week, one-day changes from this week and next week (docs/specs/SCHOOL_SYNC_BAKALARI.md §3).
public struct BakalariTimetable: Hashable, Sendable {
    /// Groups of the class that are taught at the same time in some lesson (the public page names groups, not splits), so a pupil
    /// is in one of them at most. Only splits of more than one group are offered.
    public struct Division: Hashable, Sendable {
        /// The sorted group names joined by "|": the key of the choice in a selection.
        public var key: String
        public var groups: [String]
        /// Subjects taught to these groups, by name: tells the pupil what the choice is about.
        public var subjects: [String]
    }

    /// What the user chose. The class by Bakaláři's ID (the address and the connection's scope) and by name (what the page must
    /// show; another name is asked, never switched silently); per division (`Division.key`) the chosen group's name, a
    /// division not named = none of its groups; which week of the cycle the week containing `weekAnchor.date` is, and `weekShift`, a
    /// correction found later (it moves the lessons from today on, never the cycle, so past weeks stay).
    public struct Selection: Codable, Hashable, Sendable {
        public var classID: String
        public var className: String
        public var groups: [String: String]
        public var weekAnchor: WeekAnchor?
        public var weekShift: Int?

        public init(classID: String, className: String, groups: [String: String] = [:], weekAnchor: WeekAnchor? = nil) {
            self.classID = classID
            self.className = className
            self.groups = groups
            self.weekAnchor = weekAnchor
        }

        enum CodingKeys: String, CodingKey { case classID, className, groups, weekAnchor, weekShift }

        /// A stored selection is range-checked like the address: a shift outside −6…6 is dropped (it is found again).
        public init(from decoder: any Decoder) throws {
            let values = try decoder.container(keyedBy: CodingKeys.self)
            classID = try values.decode(String.self, forKey: .classID)
            className = try values.decode(String.self, forKey: .className)
            groups = try values.decodeIfPresent([String: String].self, forKey: .groups) ?? [:]
            weekAnchor = try values.decodeIfPresent(WeekAnchor.self, forKey: .weekAnchor)
            weekShift = try values.decodeIfPresent(Int.self, forKey: .weekShift).flatMap { (-6...6).contains($0) ? $0 : nil }
        }
    }

    /// The week containing `date` is cycle week `week` (the `week`-th of `cycleLabels`); with `isoWeekParityOffset` the cycle follows
    /// the printed ISO week number (`SchoolWeekCycle.isoWeekParityOffset`).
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

    public enum WeekDetection: Hashable, Sendable {
        /// The user's lessons are the same every week.
        case notNeeded
        case found(WeekAnchor)
        /// This week and next week do not say it clearly: ask the user, as the photo import does.
        case unclear
    }

    /// What was left out, counted for the preview.
    public struct LeftOut: Hashable, Sendable {
        /// Lessons without a subject or valid times.
        public var unplaced = 0
        /// Lessons in only some weeks of a cycle Tabula cannot hold (one cycle seen, or more than six): this week and next week
        /// still show them, as changes.
        public var unsupportedWeeks = 0
        /// Lessons of this or next week without a subject, valid times or a known type.
        public var unreadableChanges = 0

        public init() {}

        public var total: Int { unplaced + unsupportedWeeks + unreadableChanges }
    }

    /// The class the page showed; `nil` when the page marked none.
    public let className: String?
    public let week: BakalariWeek
    public let divisions: [Division]
    /// Week cycles the class's lessons name ("L", "S"), in name order: the n-th is cycle week n.
    public let cycleLabels: [String]
    let groups: Set<String>

    /// A permanent page with no lesson at all is `empty` (a school may show an empty week in the holidays): try later, never
    /// delete.
    public init(permanent page: BakalariPage) throws(BakalariError) {
        guard let week = page.week, week.kind == .permanent else { throw .unreadable }
        guard week.days.contains(where: { !$0.atoms.isEmpty }) else { throw .empty }
        self.week = week
        className = page.selectedClassName
        let atoms = week.days.flatMap(\.atoms)
        cycleLabels = Set(atoms.flatMap(\.cycles)).sorted(by: BakalariFinder.byName)
        groups = Set(atoms.flatMap(\.groups))
        // Groups of single-group lessons at the same time of a day are one split.
        var parent = Dictionary(uniqueKeysWithValues: groups.map { ($0, $0) })
        func root(_ group: String) -> String {
            var group = group
            while let up = parent[group], up != group { group = up }
            return group
        }
        for day in week.days {
            for slot in Dictionary(grouping: day.atoms.filter { $0.groups.count == 1 }, by: \.start).values {
                let first = root(slot[0].groups[0])
                for atom in slot.dropFirst() where root(atom.groups[0]) != first { parent[root(atom.groups[0])] = first }
            }
        }
        divisions = Dictionary(grouping: groups, by: root).values.filter { $0.count > 1 }.map { members in
            let names = members.sorted(by: BakalariFinder.byName)
            let subjects = Set(atoms.filter { !Set($0.groups).isDisjoint(with: members) }.compactMap(\.subject)).sorted()
            return Division(key: names.joined(separator: "|"), groups: names, subjects: subjects)
        }.sorted { BakalariFinder.byName($0.key, $1.key) }
    }

    /// The scope of a class connection (part of every derived ID): the school's address and Bakaláři's class ID, never the class
    /// name. A class the school renames keeps its timetable; another class ID is always another timetable, so two classes can never
    /// share one (a name passed on to another class at a new school year would otherwise replace the first class's lessons).
    /// `host[:port]/folder/|classID:<class ID>`; Android builds the same string.
    public static func scope(school: BakalariSchool, classID: String) -> String { school.key + "|classID:" + classID }

    // MARK: Choices

    /// Throws `groupsChanged` when a chosen group or its split is gone (ask again: never silently fewer lessons).
    public func check(_ selection: Selection) throws(BakalariError) { _ = try included(selection) }

    /// `true` when the user's lessons differ between weeks of the cycle, so which week is which must be known.
    public func needsWeekCycle(_ selection: Selection) -> Bool {
        guard let included = try? included(selection) else { return false }
        return placements(included, shift: 0).lessons.contains { $0.cycleWeeks != nil }
    }

    /// The groups whose lessons the user has: chosen ones, and every group nobody chooses.
    func included(_ selection: Selection) throws(BakalariError) -> Set<String> {
        var chosen = Set<String>()
        for (key, name) in selection.groups {
            guard divisions.first(where: { $0.key == key })?.groups.contains(name) == true else { throw .groupsChanged }
            chosen.insert(name)
        }
        return groups.subtracting(divisions.flatMap(\.groups)).union(chosen)
    }

    /// Whole-class lessons and those of an included group. Groups the permanent week does not know are never the user's.
    func isUsers(_ atom: BakalariWeek.Atom, _ included: Set<String>) -> Bool {
        atom.groups.isEmpty || atom.groups.contains(where: included.contains)
    }

    // MARK: Snapshot

    /// The weekly lessons of the class and the user's groups, plus the changes of this and next week (`dated`: the Actual and
    /// Next pages; days before `today` are not read). Every external ID comes from content (subject, groups, day, period or times,
    /// cycle weeks), never from Bakaláři's numbers. A cycle without `selection.weekAnchor` takes the week of `today` as week 1: ask
    /// first (`needsWeekCycle`, `detectWeek`). A page of another class is `classNotFound`.
    public func snapshot(school: BakalariSchool, selection: Selection, dated: [BakalariPage] = [],
                         today: LocalDate) throws(BakalariError) -> (SchoolSnapshot, LeftOut) {
        if let className, className != selection.className { throw .classNotFound }
        var weeks: [BakalariWeek] = []
        for page in dated {
            guard let week = page.week, week.kind != .permanent else { throw .unreadable }
            if let name = page.selectedClassName, name != selection.className { throw .classNotFound }
            weeks.append(week)
        }
        let included = try included(selection)
        let length = cycleLabels.count
        // Any stored number is safe: the shift and the offset are taken modulo the cycle (no overflow, no trap).
        let shift = LocalDate.floorMod(selection.weekShift ?? 0, max(length, 1))
        var (lessons, leftOut) = placements(included, shift: shift)
        var cycle: SchoolWeekCycle?
        if lessons.contains(where: { $0.cycleWeeks != nil }) {
            let anchor = selection.weekAnchor ?? WeekAnchor(date: today, week: 1)
            // The labels follow the shift, so "L" stays the school's L.
            let labels = cycleLabels.indices.map { cycleLabels[LocalDate.floorMod($0 + shift, length)] }
            cycle = anchor.isoWeekParityOffset.map { SchoolWeekCycle(length: length, labels: labels, isoWeekParityOffset: LocalDate.floorMod($0, length)) }
                ?? SchoolWeekCycle(length: length, labels: labels,
                                   anchorDate: RotationResolver(scheme: .none, firstWeekday: .monday).startOfWeek(containing: anchor.date),
                                   anchorWeek: min(max(anchor.week, 1), length))
        }
        if lessons.count > ShareLimits.maxLessons {
            leftOut.unplaced += lessons.count - ShareLimits.maxLessons
            lessons = Array(lessons.prefix(ShareLimits.maxLessons))
        }
        var snapshot = SchoolSnapshot(
            source: "bakalari", scope: Self.scope(school: school, classID: selection.classID), name: selection.className,
            subjects: subjects(Set(lessons.map(\.subjectID)), weeks: weeks),
            timetable: SchoolTimetable(periods: week.periods.map { SchoolPeriod(externalID: $0.caption, label: $0.caption, start: $0.start, end: $0.end) },
                                       days: Set(week.days.map(\.weekday)), weekCycle: cycle, lessons: lessons))
        if !weeks.isEmpty {
            (snapshot, leftOut.unreadableChanges) = addingChanges(weeks, to: snapshot, included: included, today: today)
            leftOut.unreadableChanges += weeks.map(\.unreadable).reduce(0, +)
        }
        return (snapshot, leftOut)
    }

    /// The subjects with these names (a subject's external ID is its name), by name, with the abbreviation the pages give.
    func subjects(_ names: Set<String>, weeks: [BakalariWeek]) -> [SchoolSubject] {
        var short: [String: String] = [:]
        for atom in ([week] + weeks).flatMap(\.days).flatMap(\.atoms) {
            if let name = atom.subject, short[name] == nil, let abbrev = atom.subjectShort, abbrev != name { short[name] = abbrev }
        }
        return names.sorted(by: BakalariFinder.byName)
            .map { SchoolSubject(externalID: $0, name: $0, shortName: short[$0]) }
    }

    struct Slot {
        var period: String?
        var span: Int
        var start: LocalTime?
        var end: LocalTime?
        var key: String
    }

    /// A bell period when the times start one period and end one (span = the periods covered), else the lesson's own times (a
    /// period that overlaps an earlier one is not a bell period).
    func slot(_ start: LocalTime, _ end: LocalTime) -> Slot {
        let periods = week.periods
        if let first = periods.firstIndex(where: { $0.start == start }), let last = periods[first...].firstIndex(where: { $0.end == end }) {
            return Slot(period: periods[first].caption, span: last - first + 1, start: nil, end: nil, key: periods[first].caption)
        }
        return Slot(period: nil, span: 1, start: start, end: end, key: Self.timeKey(start, end))
    }

    static func timeKey(_ start: LocalTime, _ end: LocalTime) -> String { "t\(start.minuteOfDay)-\(end.minuteOfDay)" }

    func key(_ lesson: SchoolLesson) -> String {
        lesson.periodID ?? lesson.start.flatMap { start in lesson.end.map { Self.timeKey(start, $0) } } ?? ""
    }

    /// The weekly lessons of the user: one per atom of the permanent week. A lesson naming every cycle, or none, is every week.
    /// `shift`: the school's week w is cycle week w − shift (a correction found after connecting).
    func placements(_ included: Set<String>, shift: Int) -> (lessons: [SchoolLesson], leftOut: LeftOut) {
        var result: [SchoolLesson] = [], leftOut = LeftOut()
        leftOut.unplaced = week.unreadable
        let length = cycleLabels.count
        let index = Dictionary(uniqueKeysWithValues: cycleLabels.enumerated().map { ($0.element, $0.offset) })
        for day in week.days {
            for atom in day.atoms where !atom.cancelled && isUsers(atom, included) {
                guard let subject = atom.subject else { leftOut.unplaced += 1; continue }
                var cycleWeeks: Set<Int>?
                // Every cycle named = every week, but only when at least two are known (one seen says nothing about the length).
                if !atom.cycles.isEmpty, atom.cycles.count < length || length < 2 {
                    guard WeekCycle.validLengths.contains(length) else { leftOut.unsupportedWeeks += 1; continue }
                    cycleWeeks = Set(atom.cycles.compactMap { index[$0] }.map { LocalDate.floorMod($0 - shift, length) + 1 })
                }
                let slot = slot(atom.start, atom.end)
                let groupKey = atom.groups.joined(separator: ",")
                let weeksKey = cycleWeeks.map { $0.sorted().map(String.init).joined(separator: ",") } ?? "*"
                result.append(SchoolLesson(externalID: "\(subject)|\(groupKey)|\(day.weekday.rawValue)|\(slot.key)|\(weeksKey)",
                                           subjectID: subject, weekday: day.weekday, cycleWeeks: cycleWeeks, periodID: slot.period,
                                           span: slot.span, start: slot.start, end: slot.end, room: atom.room, teacher: atom.teacher,
                                           groups: groupKey))
            }
        }
        // Identical keys (two lessons of one subject and group at one time) get a counter, in a stable order.
        result.sort { ($0.externalID, $0.room ?? "", $0.teacher ?? "", $0.span) < ($1.externalID, $1.room ?? "", $1.teacher ?? "", $1.span) }
        var counts: [String: Int] = [:]
        for position in result.indices {
            let key = result[position].externalID
            let count = counts[key, default: 0]
            counts[key] = count + 1
            if count > 0 { result[position].externalID = key + "|" + String(count) }
        }
        return (result, leftOut)
    }

    // MARK: Changes

    /// `snapshot` with the one-day changes of the dated weeks from `today` on, against the weekly lessons: the same time with
    /// another subject, teacher, room or length is `modify`, a missing (or cancelled) lesson `cancel`, an extra one `add`; a moved
    /// lesson is a `cancel` and an `add`. A day without any lesson is read only when the school names it off (then `cancelDay` with
    /// its name); otherwise it is left alone. `dates` = the days really read. Returns the lessons without a subject.
    func addingChanges(_ weeks: [BakalariWeek], to snapshot: SchoolSnapshot, included: Set<String>,
                       today: LocalDate) -> (SchoolSnapshot, Int) {
        guard let timetable = snapshot.timetable else { return (snapshot, 0) }
        let days = weeks.flatMap(\.days).filter { ($0.date ?? .earliest) >= today }.sorted { $0.date! < $1.date! }
        guard let last = days.last?.date else { return (snapshot, 0) }
        let resolver = RotationResolver(scheme: timetable.weekCycle.map { .weekCycle(WeekCycle(length: $0.length, anchor: $0.anchor)) } ?? .none,
                                        firstWeekday: .monday)
        var changes: [SchoolChange] = [], unreadable = 0, extra = Set<String>(), read = Set<LocalDate>()
        let known = Set(snapshot.subjects.map(\.externalID))
        for day in days {
            let date = day.date!
            guard !read.contains(date) else { continue }
            let cycleWeek = resolver.cycleWeek(on: date)
            let base = timetable.lessons.filter { $0.weekday == day.weekday && ($0.cycleWeeks == nil || cycleWeek.map($0.cycleWeeks!.contains) == true) }
                .sorted { (key($0), $0.externalID) < (key($1), $1.externalID) }
            if day.atoms.isEmpty {
                guard let off = day.offName else { continue }
                read.insert(date)
                if !base.isEmpty { changes.append(SchoolChange(externalID: "\(date)|day", date: date, kind: .cancelDay, note: off.isEmpty ? nil : off)) }
                continue
            }
            read.insert(date)
            var held: [(slot: Slot, atom: BakalariWeek.Atom)] = []
            for atom in day.atoms where !atom.cancelled && isUsers(atom, included) {
                guard atom.subject != nil else { unreadable += 1; continue }
                held.append((slot(atom.start, atom.end), atom))
            }
            let keys = base.map(key)
            var open = Array(base.indices), pairs: [(SchoolLesson, Slot, BakalariWeek.Atom)] = [], rest: [(slot: Slot, atom: BakalariWeek.Atom)] = []
            // Exact, then same subject, then anything at the same time.
            for pass in 0..<3 {
                rest = []
                for (slot, atom) in held {
                    let found = open.firstIndex { position in
                        let lesson = base[position]
                        guard keys[position] == slot.key else { return false }
                        switch pass {
                        case 0: return lesson.subjectID == atom.subject && (atom.teacher ?? lesson.teacher ?? "") == (lesson.teacher ?? "")
                            && (atom.room ?? lesson.room ?? "") == (lesson.room ?? "") && slot.span == lesson.span
                        case 1: return lesson.subjectID == atom.subject
                        default: return true
                        }
                    }
                    if let found { pairs.append((base[open.remove(at: found)], slot, atom)) } else { rest.append((slot, atom)) }
                }
                held = rest
            }
            for (lesson, slot, atom) in pairs {
                var change = SchoolChange(externalID: "\(date)|\(lesson.externalID)", date: date, kind: .modify, lessonID: lesson.externalID)
                if atom.subject != lesson.subjectID { change.subjectID = atom.subject }
                if let teacher = atom.teacher, teacher != (lesson.teacher ?? "") { change.teacher = teacher }
                if let room = atom.room, room != (lesson.room ?? "") { change.room = room }
                if slot.span != lesson.span, let period = slot.period { change.periodID = period; change.span = slot.span }
                if change.subjectID != nil || change.teacher != nil || change.room != nil || change.periodID != nil {
                    changes.append(change)
                    if let subject = change.subjectID, !known.contains(subject) { extra.insert(subject) }
                }
            }
            changes += open.map { SchoolChange(externalID: "\(date)|\(base[$0].externalID)", date: date, kind: .cancel, lessonID: base[$0].externalID) }
            var added: [String: Int] = [:]
            for (slot, atom) in rest {
                let subject = atom.subject!
                let id = "\(date)|add|\(slot.key)|\(subject)"
                let count = added[id, default: 0]
                added[id] = count + 1
                changes.append(SchoolChange(externalID: count == 0 ? id : "\(id)|\(count)", date: date, kind: .add, subjectID: subject,
                                            periodID: slot.period, span: slot.period == nil ? nil : slot.span, start: slot.start, end: slot.end,
                                            room: atom.room, teacher: atom.teacher))
                if !known.contains(subject) { extra.insert(subject) }
            }
        }
        var result = snapshot
        result.addSubjects(subjects(extra, weeks: weeks))
        result.changes = SchoolPart(items: changes, range: LocalDateRange(start: today, end: last), dates: read)
        return (result, unreadable)
    }

    // MARK: Week cycle

    /// Which week of the cycle this and next week are, from the user's lessons that differ between weeks.
    public func detectWeek(_ dated: [BakalariPage], selection: Selection) -> WeekDetection {
        guard let included = try? included(selection) else { return .unclear }
        let alternating = placements(included, shift: 0).lessons.filter { $0.cycleWeeks != nil }
        let length = cycleLabels.count
        guard WeekCycle.validLengths.contains(length), !alternating.isEmpty else { return .notNeeded }
        let weekStart = RotationResolver(scheme: .none, firstWeekday: .monday)
        let days = dated.compactMap(\.week).filter { $0.kind != .permanent }.flatMap(\.days).filter { $0.date != nil }
        var votes: [LocalDate: Int] = [:]
        for (monday, group) in Dictionary(grouping: days, by: { weekStart.startOfWeek(containing: $0.date!) }) {
            var score = [Int](repeating: 0, count: length + 1)
            for day in group {
                for atom in day.atoms where !atom.cancelled && isUsers(atom, included) {
                    let slotKey = slot(atom.start, atom.end).key
                    for lesson in alternating where lesson.weekday == day.weekday && key(lesson) == slotKey && lesson.subjectID == atom.subject {
                        for week in lesson.cycleWeeks ?? [] where week <= length { score[week] += 1 }
                    }
                }
            }
            let best = score.max() ?? 0
            if best > 0, score.filter({ $0 == best }).count == 1, let week = score.firstIndex(of: best) { votes[monday] = week }
        }
        guard let first = votes.keys.min() else { return .unclear }
        let implied = Set(votes.map { monday, week in LocalDate.floorMod(week - 1 - first.days(to: monday) / 7, length) + 1 })
        if implied.count == 1 { return .found(WeekAnchor(date: first, week: implied.first!)) }
        // Counting on contradicts the weeks, the printed week number explains them (ISO week 53 in between): odd/even calendar weeks.
        let offsets = Set(votes.map { monday, week in LocalDate.floorMod(week - 1 - (monday.isoWeek.week - 1), length) })
        if offsets.count == 1 { return .found(WeekAnchor(date: first, week: votes[first]!, isoWeekParityOffset: offsets.first!)) }
        return .unclear
    }

    /// `selection` with the week of the cycle found again in this and next week (every refresh: a school may restart its count);
    /// unchanged when they do not say. Without an anchor yet the found one is taken. With one, the cycle stays (past weeks never
    /// move) and `weekShift` records how far the school's weeks are off from today on.
    public func refreshed(_ selection: Selection, dated: [BakalariPage]) -> Selection {
        let length = cycleLabels.count
        guard case .found(let found) = detectWeek(dated, selection: selection), WeekCycle.validLengths.contains(length) else { return selection }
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
}

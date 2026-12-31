import Foundation

/// The dated lessons and events of one class for some days (`curentttGetData`; one call is one week).
public struct EduPageDated: Hashable, Sendable {
    public struct Item: Hashable, Sendable {
        public enum Kind: Hashable, Sendable { case lesson, event, cancelled, other }

        public var kind: Kind
        public var date: LocalDate
        public var period: String?
        public var start: LocalTime?
        public var end: LocalTime?
        public var subjectID: String?
        public var classIDs: [String]
        public var groupNames: [String]
        public var teacherIDs: [String]
        public var classroomIDs: [String]
        public var span: Int
        public var name: String?
        public var allDay: Bool
    }

    public var items: [Item]

    public init(answer: Data) throws(EduPageError) {
        guard let r = EduPageJSON.object(try EduPageJSON.object(answer)["r"]), let rows = r["ttitems"] as? [Any] else { throw .unreadable }
        items = EduPageJSON.objects(rows).compactMap { row in
            guard let date = EduPageJSON.date(row["date"]) else { return nil }
            let type = EduPageJSON.string(row["type"]) ?? ""
            let flags = EduPageJSON.object(EduPageJSON.object(row["flags"])?["dp0"])
            let kind: Item.Kind
            if EduPageJSON.bool(row["removed"]) || EduPageJSON.bool(flags?["cancelled"]) || type == "absent" {
                kind = .cancelled
            } else {
                switch type {
                case "card", "lesson": kind = .lesson
                case "event": kind = .event
                default: kind = .other
                }
            }
            let period = EduPageJSON.text(row["uniperiod"]) ?? EduPageJSON.text(row["period"])
            return Item(kind: kind, date: date, period: period, start: EduPageJSON.time(row["starttime"]), end: EduPageJSON.time(row["endtime"]),
                        subjectID: EduPageJSON.text(row["subjectid"]), classIDs: EduPageJSON.strings(row["classids"]),
                        groupNames: EduPageJSON.strings(row["groupnames"]).map { ICSExpansion.clean($0) },
                        teacherIDs: EduPageJSON.strings(row["teacherids"]), classroomIDs: EduPageJSON.strings(row["classroomids"]),
                        span: min(max(EduPageJSON.int(row["durationperiods"]) ?? 1, 1), ShareLimits.maxSpan),
                        name: EduPageJSON.name(row["name"]) ?? EduPageJSON.name(EduPageJSON.object(row["event"])?["name"]),
                        allDay: EduPageJSON.bool(row["allday"]) || period == "ad")
        }
    }
}

extension EduPageBase {
    public enum WeekDetection: Hashable, Sendable {
        /// The class has the same lessons every week.
        case notNeeded
        case found(WeekAnchor)
        /// The dated weeks do not say it clearly: ask the user, as the photo import does.
        case unclear
    }

    /// The items of the class and the user's groups, with the subject named (`subjectID` = name, `nil` when unknown). Items
    /// naming only groups the class does not have are left out.
    func userItems(_ dated: [EduPageDated], selection: Selection) -> [EduPageDated.Item] {
        guard let chosen = try? resolve(selection) else { return [] }
        let names = groupNames(chosen)
        return dated.flatMap(\.items).filter { item in
            (item.classIDs.isEmpty || item.classIDs.contains(chosen.classID))
                && (item.groupNames.isEmpty || item.groupNames.contains { names.contains($0) })
        }.map { item in
            var named = item
            named.subjectID = subjectName(item.subjectID)
            return named
        }
    }

    /// The period key of an item: its own, else the period starting at its start time.
    func periodKey(_ item: EduPageDated.Item) -> String? {
        if let key = item.period, periods.contains(where: { $0.key == key }) { return key }
        return item.start.flatMap { start in periods.first { $0.start == start }?.key }
    }

    /// Which week of the cycle the dated weeks are, from the lessons that differ between weeks.
    public func detectWeek(_ dated: [EduPageDated], selection: Selection, today: LocalDate) -> WeekDetection {
        guard let chosen = try? resolve(selection) else { return .unclear }
        let alternating = placements(chosen, term: term(selection, today: today)).lessons.filter { $0.cycleWeeks != nil }
        guard let length = cycleLength, !alternating.isEmpty else { return .notNeeded }
        let weekStart = RotationResolver(scheme: .none, firstWeekday: .monday)
        var votes: [LocalDate: Int] = [:]
        let byWeek = Dictionary(grouping: userItems(dated, selection: selection).filter { $0.kind == .lesson }) {
            weekStart.startOfWeek(containing: $0.date)
        }
        for (monday, items) in byWeek {
            var score = [Int](repeating: 0, count: length + 1)
            for item in items {
                guard let key = periodKey(item) else { continue }
                for lesson in alternating where lesson.weekday == item.date.weekday && lesson.periodID == key && lesson.subjectID == item.subjectID {
                    for week in lesson.cycleWeeks ?? [] where week <= length { score[week] += 1 }
                }
            }
            let best = score.max() ?? 0
            if best > 0, score.filter({ $0 == best }).count == 1, let week = score.firstIndex(of: best) { votes[monday] = week }
        }
        guard let first = votes.keys.min() else { return .unclear }
        let implied = Set(votes.map { monday, week in LocalDate.floorMod(week - 1 - first.days(to: monday) / 7, length) + 1 })
        if implied.count == 1 { return .found(WeekAnchor(date: first, week: implied.first!)) }
        // Counting on contradicts the weeks, the printed week number explains all of them (a 53-week year in between): clear
        // evidence that the school goes by odd/even calendar weeks.
        let offsets = Set(votes.map { monday, week in LocalDate.floorMod(week - 1 - (monday.isoWeek.week - 1), length) })
        if offsets.count == 1 { return .found(WeekAnchor(date: first, week: votes[first]!, isoWeekParityOffset: offsets.first!)) }
        return .unclear
    }

    /// `snapshot` (from `snapshot(school:selection:today:)`) with the one-day changes of `range` found in `dated`: against the
    /// weekly lessons, the same period with another subject, teacher, room or length is `modify`, a missing lesson `cancel`, an
    /// extra one `add`. A day without any item is left alone (not published, or a holiday) unless an event covers it; a day with
    /// only events cancels the lessons they cover, the whole day when they cover all of it. Subjects of added lessons join the
    /// snapshot; items that cannot be placed are counted. `dates` of the result = the days really read, so a later answer
    /// without items for a day keeps that day's earlier changes.
    public func addingChanges(_ dated: [EduPageDated], to snapshot: SchoolSnapshot, selection: Selection,
                              range: LocalDateRange) -> (SchoolSnapshot, unreadable: Int) {
        guard let timetable = snapshot.timetable else { return (snapshot, 0) }
        let resolver = RotationResolver(scheme: timetable.weekCycle.map {
            .weekCycle(WeekCycle(length: $0.length, anchor: $0.anchor))
        } ?? .none, firstWeekday: .monday)
        let items = Dictionary(grouping: userItems(dated, selection: selection).filter { range.contains($0.date) }, by: \.date)
        var changes: [SchoolChange] = [], unreadable = 0, extraSubjects = Set<String>(), read = Set<LocalDate>()
        let known = Set(snapshot.subjects.map(\.externalID))
        func text(_ ids: [String], _ names: [String: String]) -> String? {
            if ids.isEmpty { return "" }
            let found = ids.compactMap { names[$0] }
            return found.isEmpty ? nil : ICSExpansion.clean(found.joined(separator: ", "))
        }
        for date in items.keys.sorted() {
            let day = items[date]!
            let week = resolver.cycleWeek(on: date)
            let base = timetable.lessons.filter { $0.weekday == date.weekday && ($0.cycleWeeks == nil || week.map($0.cycleWeeks!.contains) == true) }
                .sorted { ($0.periodID ?? "", $0.externalID) < ($1.periodID ?? "", $1.externalID) }
            var lessons: [(key: String, item: EduPageDated.Item)] = []
            for item in day where item.kind == .lesson {
                guard let key = periodKey(item), item.subjectID != nil else { unreadable += 1; continue }
                lessons.append((key, item))
            }
            let hasContent = day.contains { $0.kind == .lesson || $0.kind == .cancelled }
            if !hasContent {
                let events = day.filter { $0.kind == .event }
                guard !events.isEmpty else { continue }
                read.insert(date)
                let covered = base.filter { lesson in
                    guard let period = periods.first(where: { $0.key == lesson.periodID }) else { return false }
                    return events.contains { $0.allDay || ($0.start.map { $0 < period.end } ?? false) && ($0.end.map { $0 > period.start } ?? false) }
                }
                if !base.isEmpty, covered.count == base.count {
                    changes.append(SchoolChange(externalID: "\(date)|day", date: date, kind: .cancelDay, note: events.compactMap(\.name).first))
                } else {
                    changes += covered.map { SchoolChange(externalID: "\(date)|\($0.externalID)", date: date, kind: .cancel, lessonID: $0.externalID) }
                }
                continue
            }
            read.insert(date)
            var open = base
            func teacher(_ item: EduPageDated.Item) -> String? { text(item.teacherIDs, teachers) }
            func room(_ item: EduPageDated.Item) -> String? { text(item.classroomIDs, classrooms) }
            var pairs: [(SchoolLesson, String, EduPageDated.Item)] = []
            var rest: [(key: String, item: EduPageDated.Item)] = []
            // Exact, then same subject, then anything in the same period.
            for pass in 0..<3 {
                rest = []
                for (key, item) in lessons {
                    let index = open.firstIndex { lesson in
                        guard lesson.periodID == key else { return false }
                        switch pass {
                        case 0: return lesson.subjectID == item.subjectID && (teacher(item) ?? lesson.teacher ?? "") == (lesson.teacher ?? "")
                            && (room(item) ?? lesson.room ?? "") == (lesson.room ?? "") && span(item.span, from: key) == lesson.span
                        case 1: return lesson.subjectID == item.subjectID
                        default: return true
                        }
                    }
                    if let index { pairs.append((open.remove(at: index), key, item)) } else { rest.append((key, item)) }
                }
                lessons = rest
            }
            for (lesson, key, item) in pairs {
                var change = SchoolChange(externalID: "\(date)|\(lesson.externalID)", date: date, kind: .modify, lessonID: lesson.externalID)
                if item.subjectID != lesson.subjectID { change.subjectID = item.subjectID }
                if let teacher = teacher(item), teacher != (lesson.teacher ?? "") { change.teacher = teacher }
                if let room = room(item), room != (lesson.room ?? "") { change.room = room }
                let length = span(item.span, from: key)
                if length != lesson.span { change.periodID = key; change.span = length }
                if change.subjectID != nil || change.teacher != nil || change.room != nil || change.periodID != nil {
                    changes.append(change)
                    if let subject = change.subjectID, !known.contains(subject) { extraSubjects.insert(subject) }
                }
            }
            changes += open.map { SchoolChange(externalID: "\(date)|\($0.externalID)", date: date, kind: .cancel, lessonID: $0.externalID) }
            var added: [String: Int] = [:]
            for (key, item) in rest {
                let subject = item.subjectID!
                let base = "\(date)|add|\(key)|\(subject)"
                let count = added[base, default: 0]
                added[base] = count + 1
                changes.append(SchoolChange(externalID: count == 0 ? base : "\(base)|\(count)", date: date, kind: .add, subjectID: subject,
                                            periodID: key, span: span(item.span, from: key), room: room(item).flatMap { $0.isEmpty ? nil : $0 },
                                            teacher: teacher(item).flatMap { $0.isEmpty ? nil : $0 }))
                if !known.contains(subject) { extraSubjects.insert(subject) }
            }
        }
        var result = snapshot
        result.subjects += schoolSubjects(extraSubjects)
        result.changes = SchoolPart(items: changes, range: range, dates: read)
        return (result, unreadable)
    }
}

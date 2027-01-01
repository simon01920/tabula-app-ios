// school.json: school connections (EduPage, MAIS, AIS, calendar links) as the Swift engine reads, plans and applies them. A list of
// scenarios, each a list of steps with their input and, under "out", what came of it: the snapshot, the plan, the database afterwards
// (whole for the fixtures, else its SHA-256) or the error. Phones "A" and "B" keep their database, clock and last snapshot between the
// steps. Kotlin runs the same steps (SchoolGoldenTests). Random scenarios come from a seed; every input is in the file.
import Foundation
import TimetableCore
import TimetableUI

private typealias Object = [String: Any]
private let zone = TimeZone(identifier: "Europe/Bratislava")!

/// The JSON tree of a value, with the sets that Swift encodes in any order sorted.
private func tree(_ value: some Encodable) throws -> Any {
    func sorted(_ value: Any, _ key: String) -> Any {
        if let object = value as? Object { return Dictionary(uniqueKeysWithValues: object.map { ($0.key, sorted($0.value, $0.key)) }) }
        guard let list = value as? [Any] else { return value }
        if ["days", "cycleWeeks"].contains(key), let numbers = list as? [Int] { return numbers.sorted() }
        if key == "dates", let texts = list as? [String] { return texts.sorted() }
        return list.map { sorted($0, "") }
    }
    return sorted(try JSONSerialization.jsonObject(with: TabulaJSON.makeEncoder().encode(value), options: .fragmentsAllowed), "")
}

private func sha(_ data: Data) -> String { TabulaSHA256.digest(data).map { String(format: "%02x", $0) }.joined() }

private func name(of error: Error) -> String {
    switch error {
    case let error as ICSImportError: "ics." + error.rawValue
    case let error as EduPageError: "edupage." + error.rawValue
    case let error as MAISError: "mais." + error.rawValue
    case let error as SchoolSyncError: "sync." + error.rawValue
    case AISError.unexpectedAnswer(let fields): "ais.unexpectedAnswer " + fields.joined(separator: " ")
    case let error as AISError: "ais." + error.l10nKey.split(separator: ".").last!
    default: fatalError("\(error)")
    }
}

private func tree(_ plan: SchoolSyncPlan) throws -> Object {
    let all: [(String, Any)] = [
        ("timetables", try tree(plan.timetables)), ("bellSchedules", try tree(plan.bellSchedules)), ("subjects", try tree(plan.subjects)),
        ("lessons", try tree(plan.lessons)), ("overrides", try tree(plan.overrides)), ("grades", try tree(plan.grades)),
        ("tasks", try tree(plan.tasks)), ("exams", try tree(plan.exams)), ("deletedSubjects", plan.deletedSubjects.map(\.uuidString)),
        ("deletedLessons", plan.deletedLessons.map(\.uuidString)), ("deletedOverrides", plan.deletedOverrides.map(\.uuidString)),
        ("deletedGrades", plan.deletedGrades.map(\.uuidString)), ("deletedTasks", plan.deletedTasks.map(\.uuidString)),
        ("deletedExams", plan.deletedExams.map(\.uuidString)),
    ]
    var result = Dictionary(uniqueKeysWithValues: all.filter { !($0.1 as! [Any]).isEmpty })
    result["counts"] = Dictionary(uniqueKeysWithValues: plan.counts.map { ($0.key.rawValue, [$0.value.added, $0.value.changed, $0.value.removed]) })
    return result
}

private struct Phone {
    var database = DatabaseMutation.emptyBase
    var clock: HybridLogicalClock
    var previous: SchoolSnapshot?
}

/// Runs the steps of one scenario.
private struct Runner {
    /// The whole database in "out", else its hash.
    let isFull: Bool
    var phones = ["A": Phone(clock: HybridLogicalClock(node: 0xA)), "B": Phone(clock: HybridLogicalClock(node: 0xB))]
    var steps: [Object] = []

    private var now: Date { Date(timeIntervalSince1970: 1_798_700_000 + Double(steps.count) * 60) }

    mutating func run(_ input: Object) throws {
        var step = input
        do { step["out"] = try output(input) } catch { step["out"] = ["error": name(of: error)] }
        steps.append(step)
    }

    private mutating func output(_ step: Object) throws -> Object {
        let id = step["phone"] as? String ?? "A"
        let today = (step["today"] as? String).flatMap { LocalDate($0) } ?? LocalDate("2026-12-14")!
        func data(_ key: String) -> Data? { (step[key] as? String).map { Data($0.utf8) } }
        func answer(_ key: String) -> AISAnswer? { data(key).map { AISAnswer(status: 200, body: $0) } }
        func weeks() -> AISWeekAnchor? {
            guard let odd = step["oddWeek"] as? String else { return step["calendarWeeks"] == nil ? nil : .calendarWeeks }
            return .oddWeek(containing: LocalDate(odd)!, term: step["weekTerm"] as? String)
        }
        var out: Object = [:]
        switch step["op"] as! String {
        case "scope":
            out["scope"] = URL(string: step["link"] as! String).flatMap { CalendarLinkConnection.scope(for: $0) } ?? "-"
            return out
        case "calendar":
            let scope = CalendarLinkConnection.scope(for: URL(string: step["link"] as! String)!)!
            let calendar = try CalendarLinkFeed.read(data("ics")!, languages: ["sk"])
            let previous = phones[id]!.previous
            let result = try CalendarLinkFeed.snapshot(calendar, scope: scope, name: "Kalendár", group: step["group"] as? String, timeZone: zone, today: today,
                                                       previous: previous, database: previous == nil ? phones[id]!.database : nil)
            out["groups"] = calendar.groups
            out["texts"] = result.texts.map(\.key)
            return try apply(result.snapshot, previous: result.plannerPrevious, isEmpty: result.isEmpty, phone: id, today: today, step: step, out: out)
        case "edupage":
            let school = try EduPageSchool(input: step["school"] as! String)
            let base = try EduPageBase(answer: data("base")!)
            let dated = try (step["dated"] as? [String] ?? []).map { try EduPageDated(answer: Data($0.utf8)) }
            let wanted = step["selection"] as! Object
            out["classes"] = base.classes.map(\.name)
            guard let schoolClass = base.classes.first(where: { $0.name == wanted["className"] as! String }) else { throw EduPageError.classNotFound }
            let keyed = base.divisionKeys(ofClass: schoolClass.id)
            out["divisions"] = keyed.map(\.key)
            // "picks": the group of each division by its place; null = none.
            var groups = wanted["groups"] as? [String: String] ?? [:]
            for (entry, pick) in zip(keyed, step["picks"] as? [Int] ?? []) where entry.division.groups.indices.contains(pick) {
                groups[entry.key] = entry.division.groups[pick].name
            }
            var selection = EduPageBase.Selection(className: schoolClass.name, groups: groups, term: wanted["term"] as? Int,
                                                  weekAnchor: (wanted["week"] as? Int).map { EduPageBase.WeekAnchor(date: LocalDate(wanted["weekDate"] as! String)!, week: $0) })
            out["needsWeek"] = base.needsWeekCycle(selection, today: today)
            selection = base.refreshed(selection, dated: dated, today: today)
            out["selection"] = try tree(selection)
            var (snapshot, leftOut) = try base.snapshot(school: school, selection: selection, today: today)
            if !dated.isEmpty {
                let result = base.addingChanges(dated, to: snapshot, selection: selection, range: EduPageFlow.changeRange(today: today))
                snapshot = result.0
                leftOut.unreadableChanges = result.unreadable
            }
            out["leftOut"] = [leftOut.unplaced, leftOut.unsupportedWeeks, leftOut.unreadableChanges]
            if let page = data("grades") {
                let read = try EduPageGrades.result(page: page)
                snapshot.addSubjects(read.subjects)
                snapshot.grades = SchoolPart(items: read.grades)
                out["gradesLeftOut"] = read.leftOut
            }
            if let page = data("homework") {
                let read = try EduPageHomework.result(page: page)
                snapshot.addSubjects(read.subjects)
                snapshot.tasks = SchoolPart(items: read.tasks, range: EduPageFlow.homeworkRange(today: today))
                snapshot.exams = SchoolPart(items: read.exams, range: EduPageFlow.homeworkRange(today: today))
                out["homeworkLeftOut"] = read.leftOut
            }
            return try apply(snapshot, previous: phones[id]!.previous, phone: id, today: today, step: step, out: out)
        case "mais":
            let university = MAISUniversity.all.first { $0.id == step["university"] as! String }!
            let choice = MAISChoice(faculty: "1", term: step["term"] as? String, groups: [], fileGroups: step["fileGroups"] as? [String])
            let calendar = try MAISCalendar.read(data("ics")!)
            let levels = MAISCalendar.groups(calendar, choice: choice)
            out["groups"] = [levels.studyGroups, levels.subgroups]
            let previous = phones[id]!.previous
            let result = try MAISCalendar.snapshot(calendar, university: university, choice: choice, connection: "C-1", name: "Rozvrh", today: today,
                                                   previous: previous, database: previous == nil ? phones[id]!.database : nil)
            out["texts"] = result.texts.map(\.key)
            return try apply(result.snapshot, previous: result.plannerPrevious, phone: id, today: today, step: step, out: out)
        case "edupageGrades":
            let read = try EduPageGrades.result(page: data("page")!)
            out["leftOut"] = read.leftOut
            out["subjects"] = try tree(read.subjects)
            out["grades"] = try tree(read.grades)
            return out
        case "universities":
            let country = CalendarLinkGuide.Country(rawValue: step["country"] as! String)!
            out["found"] = CalendarLinkGuide.universities(in: country, matching: step["query"] as! String).map { $0.id + "|" + $0.detail }
            return out
        case "maisPage":
            var flow = MAISTimetableFlow(university: MAISUniversity.all.first { $0.id == "unipo" }!, choice: MAISChoice(faculty: step["faculty"] as? String))
            let page = try flow.start().url
            func form(_ request: MAISRequest) -> [String] { [request.method, request.url.absoluteString, request.body.map { String(decoding: $0, as: UTF8.self) } ?? ""] }
            switch try flow.read(MAISResponse(status: 200, url: page, body: data("page")!)) {
            case .send(let request): out["send"] = form(request)
            case .ask(let asked, let options, let selected):
                out["ask"] = [asked.rawValue, options.map { [$0.value, $0.label] }, selected]
                if let first = options.first { out["send"] = form(try flow.choose([first.value])) }
            case .calendar: fatalError("no export was asked")
            }
            return out
        case "maisStudent":
            let result = step["kind"] as! String == "grades" ? try MAISStudentReader.grades(fromPage: data("page")!, owner: step["owner"] as! String)
                : try MAISStudentReader.exams(fromPage: data("page")!, owner: step["owner"] as! String)
            out["leftOut"] = result.leftOut
            out["subjects"] = try tree(result.subjects)
            if let part = result.gradesPart { out["grades"] = try tree(part) }
            if let part = result.examsPart { out["exams"] = try tree(part) }
            return out
        case "ais2":
            let university = AISUniversity.named("upjs")!
            let studies = try AiS2.decodeStudies(answer("studies")!)
            guard let sheet = AiS2.latestSheets(in: studies.part).first else { throw AISError.wrongPerson }
            let person = try AiS2.person(of: sheet, at: university, stored: step["stored"] as? String)
            let timetable = try answer("timetable").map { try AiS2.decodeTimetable($0, weeks: weeks()) }
            let grades = try answer("grades").map { try AiS2.decodeGrades($0, sheet: sheet) }
            let exams = try answer("exams").map { try AiS2.decodeExams($0, today: today) }
            out["weekTerm"] = timetable?.weekTerm ?? "-"
            return try apply(.make(person: person, name: "AiS2", timetable: timetable, grades: grades, exams: exams), phone: id, today: today, step: step, out: out)
        case "uis":
            let person = try UIS.person(inPage: step["home"] as! String, at: AISUniversity.named("stuba")!, stored: step["stored"] as? String)
            let timetable = try UIS.decodeTimetable(answer("timetable")!, weeks: weeks())
            let range = LocalDateRange(start: today, end: today.adding(days: 13))
            let changes = try answer("dated").map { try UIS.decodeDated($0, range: range, base: timetable.part) }
            out["weekTerm"] = timetable.weekTerm ?? "-"
            return try apply(.make(person: person, name: "UIS", timetable: timetable, changes: changes), phone: id, today: today, step: step, out: out)
        case "merge":
            let other = step["from"] as! String
            phones[id]!.database = try SyncMerge.merge(local: phones[id]!.database, remote: phones[other]!.database)
            _ = phones[id]!.clock.receive(phones[other]!.database.latestTimestamp, now: now)
        case "edit":
            try edit(step["edit"] as! String, phone: id, today: today)
        default: fatalError("\(step)")
        }
        try write(phones[id]!.database, to: &out)
        return out
    }

    private mutating func apply(_ read: AISSnapshot, phone: String, today: LocalDate, step: Object, out: Object) throws -> Object {
        var out = out
        out["unknownFields"] = read.unknownFields
        out["uncertainFields"] = read.uncertainFields
        out["leftOut"] = Dictionary(uniqueKeysWithValues: read.leftOut.map { ($0.key.rawValue, $0.value) })
        return try apply(read.snapshot, previous: phones[phone]!.previous, phone: phone, today: today, step: step, out: out)
    }

    /// Plans and applies `snapshot`, without the parts in "omit" (not read); "check" is what the planner says before the user confirms.
    private mutating func apply(_ read: SchoolSnapshot, previous: SchoolSnapshot?, isEmpty: Bool = false, phone: String, today: LocalDate, step: Object,
                                out: Object) throws -> Object {
        var out = out, snapshot = read
        for part in step["omit"] as? [String] ?? [] {
            switch part {
            case "timetable": snapshot.timetable = nil
            case "changes": snapshot.changes = nil
            case "grades": snapshot.grades = nil
            case "tasks": snapshot.tasks = nil
            default: snapshot.exams = nil
            }
        }
        out["snapshot"] = try tree(snapshot)
        if let previous, previous != phones[phone]!.previous { out["recognised"] = try tree(previous) }
        if isEmpty { return out }
        let id = SchoolSyncPlanner.timetableID(source: snapshot.source, scope: snapshot.scope)
        do {
            _ = try SchoolSyncPlanner.plan(previous: previous, current: snapshot, database: phones[phone]!.database, timetableID: id, today: today)
        } catch { out["check"] = name(of: error) }
        let plan: SchoolSyncPlan
        do {
            plan = try SchoolSyncPlanner.plan(previous: previous, current: snapshot, database: phones[phone]!.database, timetableID: id, confirmed: true, today: today)
        } catch {
            out["planError"] = name(of: error)
            return out
        }
        out["plan"] = try tree(plan)
        phones[phone]!.database = try DatabaseMutation.applySchoolSync(previous: previous, current: snapshot, confirmed: true, today: today)
            .apply(to: phones[phone]!.database, clock: &phones[phone]!.clock, now: now)
        let kept = snapshot.keepingUnread(from: phones[phone]!.previous)
        if kept != snapshot { out["kept"] = try tree(kept) }
        phones[phone]!.previous = kept
        try write(phones[phone]!.database, to: &out)
        return out
    }

    private func write(_ database: TabulaDatabase, to out: inout Object) throws {
        let data = try database.encoded()
        out["sha"] = sha(data)
        out["errors"] = database.validate().filter { $0.severity == .error }.count
        if isFull { out["database"] = try JSONSerialization.jsonObject(with: data) }
    }

    static let ownChange = ScheduleOverride.ID(UUID(uuidString: "00000000-0000-4000-8000-00000000C4A6")!)

    private mutating func edit(_ kind: String, phone: String, today: LocalDate) throws {
        let database = phones[phone]!.database
        let lessons = database.lessons.filter { !$0.isDeleted }.sorted { $0.id.uuidString < $1.id.uuidString }
        guard var lesson = kind == "note" || kind == "change" ? lessons.first : lessons.last else { return }
        let mutation: DatabaseMutation
        switch kind {
        case "note":
            lesson.notes = "moja poznámka"
            lesson.bringList = ["ceruzka"]
            mutation = .upsert(lesson)
        case "room":
            lesson.room = "Moja 1"
            mutation = .upsert(lesson)
        case "delete": mutation = .delete(lesson.id)
        case "change":
            guard case .weekday(let weekday) = lesson.occurrence.day else { return }
            let date = today.adding(days: (weekday.rawValue - today.weekday.rawValue + 7) % 7)
            mutation = .upsert(ScheduleOverride(id: Self.ownChange, meta: .created(at: .zero), timetableID: lesson.timetableID, date: date,
                                                change: .modifyLesson(lesson.id, LessonPatch(room: "Moja 2"))))
        case "unchange":
            guard database.overrides.contains(where: { $0.id == Self.ownChange && !$0.isDeleted }) else { return }
            mutation = .delete(Self.ownChange)
        case "tick":
            guard var task = database.tasks.first(where: { !$0.isDeleted }) else { return }
            task.completedAt = now
            mutation = .upsert(task)
        default: fatalError(kind)
        }
        phones[phone]!.database = try mutation.apply(to: database, clock: &phones[phone]!.clock, now: now)
    }
}

// MARK: Random inputs

private struct Maker {
    var rng: SplitMix
    /// One spelling per scenario: accents as one character or as letter and mark (Swift sees the two as equal, Kotlin does not).
    var decomposes = false

    mutating func int(_ range: ClosedRange<Int>) -> Int { range.lowerBound + Int(rng.next() % UInt64(range.count)) }
    mutating func chance(_ n: Int) -> Bool { rng.next() % UInt64(n) == 0 }
    mutating func pick<T>(_ items: [T]) -> T { items[int(0...(items.count - 1))] }
    mutating func shuffled<T>(_ items: [T]) -> [T] {
        var items = items
        for index in items.indices.reversed() where index > 0 { items.swapAt(index, int(0...index)) }
        return items
    }
    func spelled(_ text: String) -> String { decomposes ? text.decomposedStringWithCanonicalMapping : text.precomposedStringWithCanonicalMapping }

    static let titles = ["Algebra", "Fyzika (2619611) - Prednáška", "Chémia - cvičenie", "Dějiny (S)", "Straße VL", "数学 演習", "Тема (лекція)", "ŁÓDŹ - Lab", "Skúška z algebry",
                         "Priebežný test 2", "👩‍🏫 Seminár", "Ďalší jazyk: čeština", "ALG P", "e-Lab", "Øvelse", "İstanbul", "Matematika\\, štatistika"]
    static let rooms = ["A1", "B 2", "", "Učebňa č. 3", "Ulica 1\\, 101 Xx (101 Xx)", "Kaviareň"]
    static let notes = ["", "", "1. skupina", "2. skupina", "10. skupina", "Skupina B", "Ing. Jana Vzorová\\, PhD.", "Doc. Š. Ťažký", "len poznámka"]

    static func calendar(_ events: [String]) -> String { (["BEGIN:VCALENDAR", "VERSION:2.0"] + events + ["END:VCALENDAR", ""]).joined(separator: "\r\n") }

    struct Series { var title: String, room: String, note: String, categories: String, first: LocalDate, start: Int, length: Int, every: Int, count: Int, zone: String }

    mutating func series(from day: LocalDate) -> Series {
        Series(title: spelled(pick(Self.titles)), room: spelled(pick(Self.rooms)), note: spelled(pick(Self.notes)), categories: spelled(pick(["", "", "Rozvrh", "Prednáška", "Skúška"])),
               first: day.adding(days: int(-21...20)), start: 60 * int(7...16) + 5 * int(0...11), length: pick([45, 90, 100]), every: pick([1, 1, 1, 2]), count: int(1...12),
               zone: pick(["", "", "", ";TZID=Europe/London", "Z"]))
    }

    /// The dates of `series` inside `window`, a few dropped; as one event per date or as a rule with exceptions.
    mutating func events(_ series: [Series], window: LocalDateRange?) -> [String] {
        var result: [String] = []
        for item in series {
            func stamp(_ day: LocalDate, _ minute: Int) -> String {
                day.isoString.replacingOccurrences(of: "-", with: "") + String(format: "T%02d%02d00", minute / 60, minute % 60) + (item.zone == "Z" ? "Z" : "")
            }
            func event(_ day: LocalDate, _ more: [String]) -> String {
                let parameter = item.zone == "Z" ? "" : item.zone
                return (["BEGIN:VEVENT", "UID:\(rng.next())", "SUMMARY:" + item.title, "LOCATION:" + item.room, "DESCRIPTION:" + item.note, "CATEGORIES:" + item.categories,
                         "DTSTART\(parameter):" + stamp(day, item.start), "DTEND\(parameter):" + stamp(day, item.start + item.length)] + more + ["END:VEVENT"])
                    .joined(separator: "\r\n")
            }
            let all = (0..<item.count).map { item.first.adding(days: 7 * item.every * $0) }
            let parameter = item.zone == "Z" ? "" : item.zone
            if window == nil, chance(2) {
                let dropped = all.dropFirst().filter { _ in chance(8) }
                result.append(event(item.first, ["RRULE:FREQ=WEEKLY;INTERVAL=\(item.every);COUNT=\(item.count)"]
                                    + (dropped.isEmpty ? [] : ["EXDATE\(parameter):" + dropped.map { stamp($0, item.start) }.joined(separator: ",")])))
            } else {
                result += all.filter { day in (window?.contains(day) ?? true) && !chance(10) }.map { event($0, []) }
            }
        }
        return shuffled(result)
    }

    /// Feeds of a moving window or of the whole term, read every week by phone A; B joins later without a snapshot.
    mutating func calendarScenario() throws -> Runner {
        var runner = Runner(isFull: false)
        decomposes = chance(4)
        var today = LocalDate("2026-12-01")!.adding(days: int(0...40))
        let isMoving = chance(2), link = "https://feeds.example.edu/\(rng.next() % 1000).ics"
        var series = (0..<int(1...5)).map { _ in self.series(from: today) }
        let group = chance(3) ? "2. skupina" : nil
        for step in 0..<int(2...5) {
            func read(_ phone: String) -> Object {
                var input: Object = ["op": "calendar", "phone": phone, "today": today.isoString, "link": link,
                                     "ics": Self.calendar(events(series, window: isMoving ? LocalDateRange(start: today, end: today.adding(days: 20)) : nil))]
                if let group { input["group"] = spelled(group) }
                return input
            }
            try runner.run(read("A"))
            if !chance(3) { try runner.run(["op": "edit", "phone": "A", "today": today.isoString, "edit": pick(["note", "room", "delete", "change", "unchange"])]) }
            if step > 0 {
                try runner.run(["op": "merge", "phone": "B", "from": "A"])
                try runner.run(read("B"))
                try runner.run(["op": "merge", "phone": "A", "from": "B"])
            }
            if chance(3) { series.append(self.series(from: today)) }
            if chance(4), series.count > 1 { series.removeFirst() }
            if chance(4) { series[0].room = spelled(pick(Self.rooms)) }
            today = today.adding(days: pick([1, 7, 7, 14]))
        }
        return runner
    }

    static func json(_ value: Any) -> String { String(decoding: try! JSONSerialization.data(withJSONObject: value, options: .sortedKeys), as: UTF8.self) }

    /// A class with groups, an A/B (or longer) cycle and dated weeks; the school renumbers and shuffles everything at each read.
    mutating func eduPageScenario() throws -> Runner {
        var runner = Runner(isFull: false)
        decomposes = chance(4)
        let weekCount = pick([1, 1, 2, 2, 3, 7])
        let subjects = Array(shuffled(["Matematika", "Fyzika", "Čeština", "Ďalší jazyk", "Óda", "ľudová hudba", "Zemepis 2", "Zemepis 10", "École"]).prefix(int(2...6))).map(spelled)
        let classNames = ["10.B", "2.A", "1.Š", "02.C"].map(spelled)
        let groupNames = ["1. skupina", "2. skupina", "10. skupina", "chlapci", "dievčatá"].map(spelled)
        let divisions = (0..<int(0...3)).map { _ in Array(shuffled(groupNames).prefix(int(2...3))) }
        func mask(_ count: Int) -> String { (0..<count).map { _ in chance(2) ? "1" : "0" }.joined() }
        var lessons = (0..<int(2...9)).map { _ in
            (subject: int(0...(subjects.count - 1)), division: divisions.isEmpty || chance(2) ? -1 : int(0...(divisions.count - 1)), group: int(0...1),
             day: int(0...5), period: int(1...6), span: pick([1, 1, 2, 9]), weeks: chance(2) ? "" : mask(weekCount), room: int(0...2), teacher: int(0...2), terms: pick(["", "1", "11", "01"]))
        }
        var today = LocalDate("2026-12-07")!.adding(days: int(0...35))
        let week = weekCount > 1 && chance(2) ? int(1...weekCount) : nil, weekDate = today.isoString
        let picks = divisions.map { _ in int(0...3) }
        for step in 0..<int(2...4) {
            let p = pick(["*", "-", "x\(step)"])
            func id(_ kind: String, _ index: Int) -> Any { chance(9) && p == "-" ? index : p + kind + String(index) }
            func rows(_ id: String, _ rows: [Object]) -> Object { ["id": id, "data_rows": shuffled(rows)] }
            let tables: [Object] = [
                rows("periods", (0...7).map { ["id": "\($0)", "period": "\($0)", "name": "\($0).", "starttime": "\(7 + $0):0\($0)", "endtime": "\(7 + $0):50"] }),
                ["id": "weeks", "data_rows": (0..<weekCount).map { ["id": "\($0)", "name": "Týždeň \($0)", "short": "T\($0)"] }],
                ["id": "terms", "data_rows": (0..<2).map { ["id": "\($0)", "name": "Polrok \($0 + 1)"] }],
                ["id": "days", "data_rows": (0..<5).map { ["id": "\($0)", "name": "D\($0)"] }],
                rows("classes", classNames.enumerated().map { ["id": p + "c\($0.offset)", "name": $0.element] }),
                rows("subjects", subjects.enumerated().map { ["id": p + "s\($0.offset)", "name": $0.element, "short": String($0.element.prefix(3))] }),
                rows("teachers", (0...2).map { ["id": p + "t\($0)", "short": spelled(["Nov", "Šim", "Žák"][$0])] }),
                rows("classrooms", (0...2).map { ["id": p + "r\($0)", "name": spelled(["101", "Učebňa č", "Telocvičňa"][$0])] }),
                rows("groups", [["id": p + "g", "name": "Celá trieda", "classid": p + "c1", "entireclass": true]] + divisions.enumerated().flatMap { division in
                    division.element.enumerated().map { ["id": p + "g\(division.offset)-\($0.offset)", "name": $0.element, "classid": p + "c1", "entireclass": false] }
                }),
                ["id": "divisions", "data_rows": divisions.enumerated().map { division in
                    ["id": p + "d\(division.offset)", "classid": p + "c1", "groupids": division.element.indices.map { p + "g\(division.offset)-\($0)" }]
                }],
                rows("lessons", lessons.enumerated().map { ["id": p + "l\($0.offset)", "subjectid": p + "s\($0.element.subject)", "classids": [p + "c1"],
                                                            "groupids": [$0.element.division < 0 ? p + "g" : p + "g\($0.element.division)-\($0.element.group)"],
                                                            "teacherids": [p + "t\($0.element.teacher)"], "durationperiods": $0.element.span, "terms": $0.element.terms] }),
                rows("cards", lessons.enumerated().map { ["id": p + "k\($0.offset)", "lessonid": p + "l\($0.offset)", "period": "\($0.element.period)",
                                                          "days": String(repeating: "0", count: $0.element.day) + "1", "weeks": $0.element.weeks, "classroomids": [p + "r\($0.element.room)"]] }),
            ]
            let monday = today.adding(days: 1 - today.weekday.rawValue)
            let dated: [String] = (0..<2).map { weekIndex in
                var items: [Object] = []
                for lesson in lessons {
                    let date = monday.adding(days: 7 * weekIndex + lesson.day)
                    let number = (date.isoWeek.week - 1) % weekCount, on = lesson.weeks.isEmpty || Array(lesson.weeks)[number] == "1"
                    if !on || date < today || chance(6) { continue }
                    items.append(["type": "card", "date": date.isoString, "uniperiod": "\(lesson.period)", "subjectid": p + "s\(chance(8) ? 0 : lesson.subject)", "classids": [p + "c1"],
                                  "groupnames": [lesson.division < 0 ? "" : divisions[lesson.division][lesson.group]], "teacherids": [p + "t\(chance(8) ? 1 : lesson.teacher)"],
                                  "classroomids": [p + "r\(chance(8) ? 2 : lesson.room)"], "durationperiods": lesson.span])
                }
                if chance(3) { items.append(["type": "event", "date": monday.adding(days: 7 * weekIndex + int(0...4)).isoString, "uniperiod": "ad", "allday": true, "name": "Výlet"]) }
                return Self.json(["r": ["ttitems": shuffled(items)]])
            }
            var wanted: Object = ["className": classNames[1]]
            if let week { wanted["week"] = week; wanted["weekDate"] = weekDate }
            for phone in step > 0 ? ["A", "B"] : ["A"] {
                if phone == "B" { try runner.run(["op": "merge", "phone": "B", "from": "A"]) }
                var input: Object = ["op": "edupage", "phone": phone, "today": today.isoString, "school": "skola-\(weekCount)", "base": Self.json(["r": ["dbiAccessorRes": ["tables": tables]]]),
                                     "dated": dated, "selection": wanted, "picks": picks]
                if chance(3) {
                    input["grades"] = gradesPage.replacingOccurrences(of: #""data":"1,5""#, with: #""data":"\#(int(1...5))""#)
                    input["homework"] = homeworkPage.replacingOccurrences(of: #""homeworkid":"h1""#, with: #""homeworkid":"h\#(int(1...2))""#)
                }
                if step > 0, chance(3) { input["omit"] = ["timetable", "changes", "grades", "tasks", "exams"].filter { _ in chance(2) } }
                try runner.run(input)
                if phone == "A", chance(2) { try runner.run(["op": "edit", "phone": "A", "today": today.isoString, "edit": pick(["note", "room", "delete", "change", "unchange", "tick"])]) }
                if phone == "B" { try runner.run(["op": "merge", "phone": "A", "from": "B"]) }
            }
            if chance(2) { lessons[0].room = int(0...2); lessons[lessons.count - 1].period = int(1...6) }
            if chance(4), lessons.count > 2 { lessons.removeLast() }
            today = today.adding(days: pick([1, 7, 7, 14]))
        }
        return runner
    }

    static let maisTitles = ["Jazyk 1 (1XX/KJ1/22) - Seminár", "Matematika (pre informatikov) (123) - Prednáška", "Psychológia (B 4)\\, Psychológia (C 4) - Prednáška", "Ruský jazyk 1 (AJXb) (9XX) - Seminár",
                             "Taktika\\, 6/1\\,2 G11cX\\, G11aX - C", "Taktika\\, 6/3 G11aX - C", "Anglický jazyk I\\, Priebežný test 2 G11aX - P", "Riadna dovolenka G11aX - PZ", "Zamestnanie\\, Týždeň vedy G14bY - Proj",
                             "Fyzika - Úvod", "Základy (Z6 ) - Odborná prax", "Chémia () - Cvičenie laboratórne", "Algebra (X) - Príprava na test", "Dějiny", "(1) - P", " - ", "G11aX - C", "Skúška (A1) - Skúška"]

    mutating func maisScenario() throws -> Runner {
        var runner = Runner(isFull: false)
        decomposes = false
        var today = LocalDate("2026-12-31")!
        var series = (0..<int(2...6)).map { _ -> Series in
            var item = self.series(from: today)
            item.title = pick(Self.maisTitles)
            item.note = pick(["", "", "1. skupina", "2. skupina", "Ing. Jana Vzorová\\, PhD."])
            item.zone = ""
            return item
        }
        for _ in 0..<2 {
            var input: Object = ["op": "mais", "today": today.isoString, "university": "aos", "term": "105", "ics": Self.calendar(events(series, window: nil))]
            if !chance(5) { input["fileGroups"] = ["G11aX", "1. skupina"].filter { group in series.contains { $0.title.contains(group) || $0.note == group } } }
            try runner.run(input)
            series[0].room = pick(Self.rooms)
            today = today.adding(days: 7)
        }
        return runner
    }

    mutating func aisScenario() throws -> Runner {
        var runner = Runner(isFull: false)
        let codes = ["1-MAT-110", "1-INF-120", "Čítanie", "1-ANG-1"]
        func lesson(_ isUIS: Bool) -> Object {
            let day = int(1...5), start = 7 + int(0...9), length = pick([45, 90, 135]), code = pick(codes)
            let from = String(format: "%02d:00", start), to = String(format: "%02d:%02d", start + length / 60, length % 60)
            let parity = pick(["", "", "", "nepárny týždeň", "Párny týždeň", "sudý", "1.-7. týždeň"])
            var item: Object = isUIS
                ? ["courseId": code, "courseName": "Predmet " + code, "dayOfWeek": chance(2) ? "\(day)" as Any : day, "startTime": from, "endTime": to, "week": parity, "isSeminar": pick(["true", "false"]),
                   "roomStructured": ["name": "R\(int(1...3))", "id": "1"], "teachers": [["fullName": "T\(int(1...2))"]], "periodId": "900"]
                : ["den": chance(2) ? day as Any : ["pondelok", "Utorok", "STREDA", "štvrtok", "piatok"][day - 1], "casOd": from, "casDo": to, "predmetSkratka": code, "predmetNazov": "Predmet " + code,
                   "pravidelnost": parity.isEmpty ? "TYZ" : parity, "typ": pick(["RSP", "RSC", "RSS"]), "miestnosti": ["R\(int(1...3))"]]
            if chance(6) { item[pick(["poznamka", "skupina", "zrusena", "ján", "validFrom", "x y"])] = pick([0, "", 1, "x", 0.0, 2.5] as [Any]) }
            if chance(6), !isUIS { item["datumOd"] = "22.9.2026"; item["datumDo"] = pick(["2026-12-19", "2026-12-18T23:30:00Z", "20261219", "1.2.2026"]) }
            return item
        }
        var today = LocalDate("2026-12-07")!
        let isUIS = chance(2), count = int(1...6)
        var lessons = (0..<count).map { _ in lesson(isUIS) }
        for step in 0..<3 {
            var input: Object = ["op": isUIS ? "uis" : "ais2", "phone": step == 2 ? "B" : "A", "today": today.isoString]
            if !chance(4) { input["oddWeek"] = "2026-09-21" } else if chance(2) { input["calendarWeeks"] = true }
            if isUIS {
                input["home"] = #"<a href="?rozvrh_student=\#(step == 1 && chance(6) ? 2 : 1)">"#
                input["stored"] = "1"
                input["timetable"] = Self.json(["periodicLessons": shuffled(lessons), "blockLessons": [] as [Any]])
                let dated = lessons.map { item -> Object in
                    var item = item
                    let day = Int("\(item["dayOfWeek"]!)")!
                    item["date"] = today.adding(days: (day - today.weekday.rawValue + 7) % 7).isoString.replacingOccurrences(of: "-", with: "")
                    if chance(3) { item["roomStructured"] = ["name": "R9"] }
                    return item
                }
                input["dated"] = Self.json(["blockLessons": shuffled(dated), "daysOff": chance(2) ? [["from": "24.12.2026", "to": "6.1.2027", "name": "Prázdniny"]] : []])
            } else {
                input["studies"] = #"[{"id":101,"zapisneListy":[{"id":1,"akRok":"2025/2026"},{"id":2,"akRok":"2026/27"}]}]"#
                input["timetable"] = Self.json(chance(2) ? shuffled(lessons) as Any : ["data": shuffled(lessons)])
                input["grades"] = Self.json(["znamky": codes.prefix(int(0...4)).map { ["predmetSkratka": $0, "kredit": pick([0, 5, 2.5, "3,5"] as [Any]), "hodnotenieKod": pick(["A", "fx", "E"]), "hodnotenieDatum": "20.01.2027"] }])
                input["exams"] = Self.json(codes.prefix(int(0...4)).enumerated().map { ["id": $0.offset, "predmetSkratka": $0.element, "datumEn": "2027-01-1\($0.offset)", "cas": "8:00", "datumPrihlasenia": chance(3) ? NSNull() as Any : "x"] })
            }
            if step == 2 { try runner.run(["op": "merge", "phone": "B", "from": "A"]) }
            if step > 0, chance(3) { input["omit"] = ["timetable", "changes", "grades", "exams"].filter { _ in chance(2) } }
            try runner.run(input)
            if step == 0 { try runner.run(["op": "edit", "phone": "A", "today": today.isoString, "edit": pick(["note", "change", "tick"])]) }
            if chance(2) { lessons[0] = lesson(isUIS) }
            today = today.adding(days: 7)
        }
        return runner
    }

    /// `input` with a few characters of one of its texts changed, removed or added.
    mutating func damaged(_ input: Object, _ key: String) -> Object {
        var input = input, text = Array((input[key] as! String).unicodeScalars)
        for _ in 0..<int(1...4) where !text.isEmpty {
            let index = int(0...(text.count - 1))
            switch int(0...3) {
            case 0: text[index] = pick(Array("\"{}[]:,0 \n;-&<>=\u{301}\u{A0}š".unicodeScalars))
            case 1: text.remove(at: index)
            case 2: text.insert(pick(Array("\"{}[]:,0 \n;-&<>=\u{301}\u{A0}š".unicodeScalars)), at: index)
            default: text.removeSubrange(index..<min(text.count, index + int(1...30)))
            }
        }
        var view = String.UnicodeScalarView()
        view.append(contentsOf: text)
        input[key] = String(view)
        return input
    }
}

// MARK: Fixed inputs

private func fixture(_ name: String) throws -> String { try String(contentsOf: fixtures.appending(path: "edupage/\(name).json"), encoding: .utf8) }

private let gradesPage = #"""
<script>znamkyStudentViewer({"studentid":"111","predmety":{"10":{"p_meno":"Matematika","p_skratka":"MAT"},"11":{"p_meno":"Fyzika"},"12":{"p_skratka":"INF"}},
"vsetkyUdalosti":{"edupage":{"1":{"UdalostID":"1","p_meno":"Písomka (1)","p_typ_udalosti":"1","p_vaha":"40"},"2":{"p_meno":"Projekt","p_typ_udalosti":"3","p_vaha_body":"20","p_vaha":20},"3":{"p_typ_udalosti":2},"4":{"p_typ_udalosti":"1","PredmetID":"12","p_vaha":"7,77"}}},
"vsetkyZnamky":[{"znamkaid":"g1","data":"1","datum":"2026-10-01 10:00:00","predmetid":"10","udalostid":"1","provider":"edupage"},{"znamkaid":2,"data":"1,5","datum":"2026-10-02","predmetid":10,"udalostid":1},
{"znamkaid":"g4","data":"2-","datum":"2026-10-04","predmetid":"10","udalostid":"1"},{"znamkaid":"g6","data":"13","datum":"2026-10-06","predmetid":"11","udalostid":"2"},
{"znamkaid":"g7","data":"85.55","datum":"2026-10-07","predmetid":"11","udalostid":"3"},{"znamkaid":"g10","data":3,"datum":"2026-10-10","predmetid":"vsetky","udalostid":"4"}]});</script>
"""#
private let homeworkPage = #"""
<script>homeworklist({"homeworks":[{"homeworkid":"h1","typ":"hw","name":"Čítať  s. 10–12","details":"Kapitola 2\r\na 3","dateto":"2026-12-16","predmet_meno":"Matematika"},{"homeworkid":"h2","typ":"projekt","name":"Plagát"},
{"homeworkid":"h3","typ":"lesson|exam","name":"Test z jednotky","dateto":"2026-12-18 00:00:00"},{"homeworkid":"h7","typ":"hw","name":"Preč","stav":"d"}]});</script>
"""#
private let maisPage = """
<html><body><form id="mainForm" method="post"><input name="akcia" type="hidden" value=""/><input name="searchRadio" type="radio" value="S" checked="checked"/><input name="t" value="a &amp; b&#x161;"/>
<select name="zvolenaFakultaId"><option value="">&nbsp;</option><option value="3">Fakulta A</option><option value="1" selected>Filozofická &amp; iná</option></select>
<select name="zvoleneObdobieId"><option value="105" selected>ZS 2026/2027</option><option value="106">LS</option></select><select name="zvolenyStudijnyProgramStudiaId"><option value="777">P</option></select>
<select name="zvolenyRokStudiaPoradie"><option value="PRVY">Prvý</select><select name="zvoleneSkupinyRozvrhovychJednotiekIds" multiple></select><input type="submit" name="s" value="x"></form></body></html>
"""
private let studentPage = """
<p>Prihlásený: <b>Jana Vzorová</b></p><table><tr><th>Kód</th><th>Predmet</th><th>Kredity</th><th>Hodnotenie</th><th>Dátum hodnotenia</th><th>Čas</th><th>Typ</th><th>Miestnosť</th></tr>
<tr><td>KX/ALG</td><td>Algebra 1</td><td>6</td><td>B (veľmi dobre)</td><td>20.01.2027</td><td>08:30</td><td>Skúška</td><td>A-1</td></tr><tr><td></td><td>Čeština</td><td>5,5</td><td>FX</td><td>21. 1. 2027 9:15</td></tr>
<tr><td colspan=2>Ďalší</td><td>1</td><td>absolvoval</td><td>neurčený</td></tr><tr><td>KX/ALG</td><td>Algebra 1</td><td>6</td><td>a</td><td>20.01.2027</td></tr></table>
"""
private let ais2Input: [String: String] = [
    "op": "ais2", "today": "2026-12-01", "studies": #"[{"id":"101","name":"Informatika","zapisneListy":[{"id":5002,"akRok":"2026/2027"}]}]"#,
    "timetable": #"{"data":[{"den":1,"casOd":"08:00","casDo":"09:30","predmetNazov":"Analýza","predmetSkratka":"MAT","typ":"RSP","miestnostNazov":"A","budovaKod":"F1","vyucujuci":["A. Učiteľ","B. Asistent"],"pravidelnost":"TYZ","datumOd":"22.09.2026","datumDo":"19.12.2026"},{"den":"Streda","casOd":"09:15 - 10:45","casDo":"10:45","predmetNazov":"Analýza","predmetSkratka":"MAT","typ":"RSC"}]}"#,
    "grades": #"[{"predmetSkratka":"MAT","kredit":6,"hodnotenieKod":"B","hodnotenieDatum":"20.01.2027"}]"#, "exams": #"[{"id":1,"predmetSkratka":"MAT","datumEn":"2027-01-20","datumPrihlasenia":"x"}]"#,
]
private let uisInput: [String: String] = [
    "op": "uis", "today": "2026-12-14", "home": #"<a href="rozvrh_student=1;">"#, "oddWeek": "2026-09-21",
    "timetable": #"{"periodicLessons":[{"courseId":"390001","courseCode":"PRG","courseName":"Programovanie","dayOfWeek":"1","startTime":"08:00","endTime":"09:50","room":"BC300","typeName":"Prednáška","periodicity":1},{"courseId":"390002","courseName":"Matematika","dayOfWeek":4,"startTime":"12:00","endTime":"13:50","note":"Len nepárny týždeň","campus":"Trnava","isDefaultCampus":"false","isSeminar":"true"}]}"#,
    "dated": #"{"blockLessons":[{"date":"20261214","courseId":"390001","courseName":"Programovanie","startTime":"08:00","endTime":"09:50","room":"BC301"},{"date":"20261218","courseId":"7","courseName":"Navyše","startTime":"14:00","endTime":"15:00"}],"daysOff":["20261221",{"from":"24.12.2026","to":"6.1.2027","name":"Prázdniny"}]}"#,
]

private let links = [
    "https://Example.ORG/a", "https://example.org:443/a?x=1#f", "https://example.org:8443/a", "https://example.org", "https://example.org/", "https://example.org?", "https://example.org/?",
    "https://example.org/%7euser/%c3%a9?q=%2f", "https://xn--ilina-tib.sk/a", "https://XN--ILINA-TIB.sk/a", "https://xn--ilina-abc.sk/a", "https://example.org:/a", "https://example.org:0443/a", "https://[::1]/a",
    "https://example.org/a;b=c?d;e", "https://example.org#", "HTTPS://example.org/A", "http://example.org/a", "ftp://example.org/a", "https:///a", "https://user@example.org/a",
]

func writeSchool(to file: URL, count: Int, seed: UInt64) throws {
    var scenarios: [Object] = []
    func add(_ name: String, _ runner: Runner) { scenarios.append(["name": name, "steps": runner.steps]) }

    // The fixtures: connect, refresh twice with edits, a second phone.
    var edupage = Runner(isFull: true)
    let base = try fixture("school-a-tt"), dated = try fixture("school-a-cur")
    func read(_ phone: String, _ today: String, _ base: String, _ dated: [String], more: Object = [:]) -> Object {
        ["op": "edupage", "phone": phone, "today": today, "school": "school-a", "base": base, "dated": dated, "selection": ["className": "1.A"], "picks": [0, 1, 0, 9, 1]].merging(more) { $1 }
    }
    try edupage.run(read("A", "2026-12-14", base, [dated], more: ["grades": gradesPage, "homework": homeworkPage]))
    for edit in ["note", "change", "tick"] { try edupage.run(["op": "edit", "phone": "A", "today": "2026-12-14", "edit": edit]) }
    let moved = base.replacingOccurrences(of: #""days":"10000""#, with: #""days":"01000""#)
    try edupage.run(read("A", "2026-12-16", moved, [dated], more: ["grades": gradesPage.replacingOccurrences(of: #""data":"1,5""#, with: #""data":"2""#), "homework": homeworkPage]))
    try edupage.run(["op": "merge", "phone": "B", "from": "A"])
    try edupage.run(read("B", "2026-12-16", moved, [dated]))
    try edupage.run(read("B", "2026-12-21", base, []))
    try edupage.run(["op": "merge", "phone": "A", "from": "B"])
    add("EduPage fixture", edupage)
    var university = Runner(isFull: true)
    try university.run(["op": "edupage", "today": "2026-12-14", "school": "uni", "base": try fixture("university-tt"), "selection": ["className": try EduPageBase(answer: Data(fixture("university-tt").utf8)).classes[0].name], "picks": [0]])
    add("EduPage university fixture", university)

    // Calendar: every file of the calendar import, as a link kept up to date, and a feed that turns into exams only.
    for name in try names(in: out.appending(path: "ics"), suffix: ".ics") {
        guard let text = try? String(contentsOf: out.appending(path: "ics/\(name).ics"), encoding: .utf8) else { continue }
        var runner = Runner(isFull: false)
        for (phone, today) in [("A", "2026-12-28"), ("A", "2027-01-11"), ("B", "2027-01-11")] {
            try runner.run(["op": "calendar", "phone": phone, "today": today, "link": "https://feeds.example.edu/\(name).ics?key=k1", "ics": text])
        }
        add("Calendar \(name)", runner)
    }
    var exams = Runner(isFull: true)
    func event(_ title: String, _ day: String, _ from: String, _ to: String, _ rule: String) -> String {
        "BEGIN:VEVENT\r\nUID:1\r\nSUMMARY:\(title)\r\nDTSTART:\(day)T\(from)00\r\nDTEND:\(day)T\(to)00\(rule)\r\nEND:VEVENT"
    }
    let link = "https://feeds.example.edu/term.ics"
    try exams.run(["op": "calendar", "today": "2027-01-04", "link": link, "ics": Maker.calendar([event("Algebra", "20270104", "0800", "0930", "\r\nRRULE:FREQ=WEEKLY;COUNT=6"),
                                                                                                    event("Fyzika", "20270105", "1000", "1130", "\r\nRRULE:FREQ=WEEKLY;INTERVAL=2;COUNT=4")])])
    try exams.run(["op": "edit", "today": "2027-01-04", "edit": "note"])
    try exams.run(["op": "calendar", "today": "2027-02-15", "link": link, "ics": Maker.calendar([event("Skúška Algebra", "20270220", "0800", "1000", "")])])
    try exams.run(["op": "calendar", "today": "2027-02-16", "link": link, "ics": Maker.calendar([])])
    add("Calendar that ends with exams", exams)
    var scopes = Runner(isFull: false)
    for link in links { try scopes.run(["op": "scope", "link": link]) }
    add("Scopes of links", scopes)

    var ais = Runner(isFull: true)
    try ais.run(ais2Input)
    try ais.run((ais2Input as Object).merging(["today": "2026-12-08", "stored": "101", "exams": "[]"]) { $1 })
    try ais.run((ais2Input as Object).merging(["stored": "102"]) { $1 })
    add("AiS2", ais)
    var uis = Runner(isFull: true)
    try uis.run(uisInput)
    try uis.run((uisInput as Object).merging(["today": "2026-12-21", "dated": #"{"blockLessons":[],"daysOff":["20261221"]}"#, "calendarWeeks": true, "oddWeek": "2026-09-28"]) { $1 })
    add("UIS", uis)
    var pages = Runner(isFull: false)
    for faculty in ["1", "3", "9"] { try pages.run(["op": "maisPage", "page": maisPage, "faculty": faculty]) }
    try pages.run(["op": "maisPage", "page": maisPage])
    for kind in ["grades", "exams"] { try pages.run(["op": "maisStudent", "page": studentPage, "owner": "Jana Vzorová", "kind": kind]) }
    add("MAIS pages", pages)

    // Numbers no grade or weight can be.
    var numbers = Runner(isFull: false)
    for number in ["1e300", "-1e300", "1e400", "1e-400", "nan", "inf", "-inf", "infinity", "0x1p3", "0x10", "1.", ".5", "+20", "1e2", "1e", "e5", "-0", "", " 20 ", "7,77", "1,000,5", "007", "２0", "٣",
                   "99", "429496729.4", "2147483647", "9223372036854775808", "4.5", "0.1", "1_000"] {
        try numbers.run(["op": "edupageGrades", "page": gradesPage.replacingOccurrences(of: #""p_vaha":"40""#, with: #""p_vaha":"\#(number)""#)])
        try numbers.run(["op": "edupageGrades", "page": gradesPage.replacingOccurrences(of: #""p_vaha_body":"20""#, with: #""p_vaha_body":"\#(number)""#)])
        try numbers.run(["op": "edupageGrades", "page": gradesPage.replacingOccurrences(of: #""data":"13""#, with: #""data":"\#(number)""#)])
        try numbers.run(["op": "maisStudent", "page": studentPage.replacingOccurrences(of: "<td>5,5</td>", with: "<td>\(number)</td>"), "owner": "Jana Vzorová", "kind": "grades"])
        // AIS credits in hexadecimal: Swift reads them, Kotlin refuses the answer (PORTING.md).
        if !number.hasPrefix("0x") { try numbers.run((ais2Input as Object).merging(["grades": #"[{"predmetSkratka":"MAT","kredit":"\#(number)","hodnotenieKod":"B","hodnotenieDatum":"20.01.2027"}]"#, "omit": ["timetable"]]) { $1 }) }
    }
    for number in ["1e300", "-1e300", "1e15", "20.0", "2e1", "-5"] {
        try numbers.run(["op": "edupageGrades", "page": gradesPage.replacingOccurrences(of: #""p_vaha":20"#, with: #""p_vaha":\#(number)"#)])
    }
    add("Numbers", numbers)
    var lists = Runner(isFull: false)
    for country in CalendarLinkGuide.Country.allCases {
        for query in ["", "univerzita", "lodzki", "ŁÓDŹ uł", " UK ", "usos  aka", "TUDOMÁNY", "vš", "·"] { try lists.run(["op": "universities", "country": country.rawValue, "query": query]) }
    }
    add("University lists", lists)

    // Random ones.
    var maker = Maker(rng: SplitMix(state: seed))
    for index in 0..<count {
        add("Random calendar \(index)", try maker.calendarScenario())
        add("Random EduPage \(index)", try maker.eduPageScenario())
        add("Random MAIS \(index)", try maker.maisScenario())
        add("Random AIS \(index)", try maker.aisScenario())
        // Damaged answers, each on a new phone.
        for (key, input) in [("page", ["op": "edupageGrades", "page": gradesPage]), ("timetable", ais2Input), ("studies", ais2Input), ("timetable", uisInput), ("dated", uisInput), ("page", ["op": "maisPage", "page": maisPage]),
                             ("page", ["op": "maisStudent", "page": studentPage, "owner": "Jana Vzorová", "kind": "grades"])] as [(String, Object)] {
            var runner = Runner(isFull: false)
            try runner.run(maker.damaged(input, key))
            add("Damaged \(input["op"]!) \(key) \(index)", runner)
        }
    }
    // One line per scenario: the file is large, and a change still shows where it is.
    let lines = try scenarios.map { String(decoding: try JSONSerialization.data(withJSONObject: $0, options: [.sortedKeys, .withoutEscapingSlashes]), as: UTF8.self) }
    let data = Data(("[\n" + lines.joined(separator: ",\n") + "\n]\n").utf8)
    try data.write(to: file)
    print(scenarios.count, "school scenarios", data.count, "bytes")
}

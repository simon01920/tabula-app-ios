// school.json: school connections (EduPage, MAIS, AIS, calendar links) as the Swift engine reads, plans and applies them. A list of
// scenarios, each a list of steps with their input and, under "out", what came of it: the snapshot, the plan, the database afterwards
// (whole for the fixtures, else its SHA-256) or the error. Phones "A" and "B" keep their database, clock and last snapshot between the
// steps. Kotlin runs the same steps (SchoolGoldenTests). Random scenarios come from a seed; every input is in the file.
import Foundation
import TimetableCore
import TimetableUI

typealias Object = [String: Any]
private let zone = TimeZone(identifier: "Europe/Bratislava")!

/// The JSON tree of a value, with the sets that Swift encodes in any order sorted.
func tree(_ value: some Encodable) throws -> Any {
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

func tree(_ plan: SchoolSyncPlan) throws -> Object {
    let all: [(String, Any)] = [
        ("timetables", try tree(plan.timetables)), ("bellSchedules", try tree(plan.bellSchedules)), ("subjects", try tree(plan.subjects)),
        ("lessons", try tree(plan.lessons)), ("overrides", try tree(plan.overrides)), ("grades", try tree(plan.grades)),
        ("tasks", try tree(plan.tasks)), ("exams", try tree(plan.exams)), ("deletedSubjects", plan.deletedSubjects.map(\.uuidString)),
        ("deletedLessons", plan.deletedLessons.map(\.uuidString)), ("deletedOverrides", plan.deletedOverrides.map(\.uuidString)),
        ("deletedGrades", plan.deletedGrades.map(\.uuidString)), ("deletedTasks", plan.deletedTasks.map(\.uuidString)),
        ("deletedExams", plan.deletedExams.map(\.uuidString)),
    ]
    var result = Dictionary(uniqueKeysWithValues: all.filter { !($0.1 as! [Any]).isEmpty })
    if !plan.subjectMatches.isEmpty { result["subjectMatches"] = plan.subjectMatches.mapValues(\.uuidString) }
    if !plan.unmatchedSubjects.isEmpty { result["unmatchedSubjects"] = try tree(plan.unmatchedSubjects) }
    result["counts"] = Dictionary(uniqueKeysWithValues: plan.counts.map { ($0.key.rawValue, [$0.value.added, $0.value.changed, $0.value.removed, $0.value.kept]) })
    return result
}

private struct Phone {
    var database = DatabaseMutation.emptyBase
    var clock: HybridLogicalClock
    var previous: SchoolSnapshot?
    /// Into the own timetable: the kept map, and a copy of the database ("save", "restore").
    var matches: [String: Subject.ID] = [:]
    var saved: TabulaDatabase?
}

private let studentScope = "truni|c1|student"
private func timetableID(_ text: Any?) -> Timetable.ID { Timetable.ID(UUID(uuidString: text as! String)!) }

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
        // The last answer as an app from before 2027-01-02 saved it: without the remembered records.
        if step["old"] != nil { phones[id]!.previous?.departed = nil }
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
        case "maisScope":
            out["scope"] = MAISConnection.StudentPart.scope(MAISUniversity.all.first { $0.id == step["university"] as! String }!, owner: step["owner"] as! String)
            return out
        case "own":
            for (index, item) in (step["timetables"] as! [[String]]).enumerated() {
                try change(.upsert(Timetable(id: timetableID(item[0]), meta: .created(at: .zero), name: item[1],
                                             timeStructure: .freeForm(defaultDurationMinutes: 90), sortIndex: index)), phone: id)
            }
            for (index, item) in (step["subjects"] as! [[String]]).enumerated() {
                try change(.upsert(Subject(id: Subject.ID(UUID(uuidString: item[0])!), meta: .created(at: .zero), timetableID: timetableID(item[1]), name: item[2],
                                           shortName: item[3].isEmpty ? nil : item[3], color: ColorValue(red: 40, green: 90, blue: 160),
                                           sortIndex: index % 2 == 0 ? index : nil)), phone: id)
            }
        case "ownEdit":
            try ownEdit(step, phone: id)
        case "refresh":
            let snapshot = try TabulaJSON.makeDecoder().decode(SchoolSnapshot.self, from: data("snapshot")!)
            return try apply(snapshot, previous: phones[id]!.previous, phone: id, today: today, step: step, out: out)
        case "limits":
            // "count" grades leave at once, then the "again"-th returns: which records stay, in order.
            func answer(_ ids: some Sequence<Int>) -> SchoolSnapshot {
                let grades = ids.map { SchoolGrade(externalID: "g\($0)", subjectID: "s", title: "B", valueHundredths: 200, date: today.adding(days: -$0 % 7)) }
                return SchoolSnapshot(source: "test", scope: "limits", name: "N", subjects: [SchoolSubject(externalID: "s", name: "S")], grades: SchoolPart(items: grades))
            }
            let left = answer([-1]).keepingUnread(from: answer(0..<(step["count"] as! Int)))
            out["left"] = [left.departed?.grades.count ?? 0, sha(Data(Maker.json(try tree(left)).utf8))]
            out["again"] = sha(Data(Maker.json(try tree(answer([-2, step["again"] as! Int]).keepingUnread(from: left))).utf8))
            return out
        case "into":
            let snapshot = try (step["snapshot"] as? String).map { try TabulaJSON.makeDecoder().decode(SchoolSnapshot.self, from: Data($0.utf8)) }
                // Removing the connection with its data.
                ?? SchoolSnapshot(source: "mais", scope: studentScope, name: "MAIS", subjects: [], grades: SchoolPart(items: []), tasks: SchoolPart(items: []), exams: SchoolPart(items: []))
            return try applyInto(snapshot, phone: id, today: today, step: step, out: out)
        case "maisStudent":
            // "pages": "GET path?query" / "POST path a=1" → status, location, body.
            let pages = step["pages"] as! [String: [Any]], base = "https://student.truni.sk/student/"
            var flow = MAISStudentFlow(university: MAISUniversity.all.first { $0.id == "truni" }!, owner: step["owner"] as! String, previous: phones[id]!.previous, today: today)
            var log: [String] = [], result: MAISStudentResult?
            do {
                var request = try flow.start()
                while result == nil {
                    let key = request.method + " " + request.url.absoluteString.dropFirst(base.count)
                        + (request.method == "POST" ? " " + request.form.map { $0.name + "=" + $0.value }.joined(separator: "&") : "")
                    log.append(key)
                    let page = pages[key] ?? [404, "", ""], location = page[1] as! String
                    switch try flow.read(MAISResponse(status: page[0] as! Int, url: request.url, location: location.isEmpty ? nil : location, body: Data((page[2] as! String).utf8))) {
                    case .send(let next): request = next
                    case .done(let done): result = done
                    }
                }
            } catch { out["flowError"] = name(of: error) }
            out["log"] = log
            guard let result else { return out }
            out["leftOut"] = [result.leftOut, result.withoutLetter, result.waiting]
            out["texts"] = result.texts.map(\.key)
            return try applyInto(result.snapshot(scope: studentScope, name: "MAIS"), phone: id, today: today, step: step, out: out)
        case "ais2":
            let university = AISUniversity.named("upjs")!
            let studies = try AiS2.decodeStudies(answer("studies")!)
            guard let sheet = AiS2.latestSheets(in: studies.part).first else { throw AISError.wrongPerson }
            let person = try AiS2.person(of: sheet, at: university, stored: step["stored"] as? String)
            let timetable = try answer("timetable").map { try AiS2.decodeTimetable($0, weeks: weeks()) }
            let grades = try answer("grades").map { try AiS2.decodeGrades($0, sheet: sheet) }
            let exams = try answer("exams").map { try AiS2.decodeExams($0, today: today) }
            out["weekTerm"] = timetable?.weekTerm ?? "-"
            let read = AISSnapshot.make(person: person, name: "AiS2", timetable: timetable, grades: grades, exams: exams)
            // What the app plans with: the credits of earlier years.
            out["carried"] = try tree(AISConnection.carryingCredits(read.snapshot, from: phones[id]!.previous))
            return try apply(read, phone: id, today: today, step: step, out: out)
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
            try edit(step["edit"] as! String, phone: id, today: today, step: step)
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

    /// Plans and applies `snapshot` into the own timetable "into". "choices": school subject → the n-th live subject of that timetable, -1 = none of
    /// mine; "corrected": the student chose them just now; "forget": a phone without the kept map; "connect": connecting, without the last answer.
    private mutating func applyInto(_ snapshot: SchoolSnapshot, phone: String, today: LocalDate, step: Object, out: Object) throws -> Object {
        var out = out
        let own = timetableID(step["into"]), database = phones[phone]!.database, previous = step["connect"] == nil ? phones[phone]!.previous : nil
        var matches = step["forget"] == nil ? phones[phone]!.matches : [:]
        let mine = database.subjects.filter { !$0.isDeleted && $0.timetableID == own }.sorted { $0.id < $1.id }
        let choices = step["choices"] as? [String: Int] ?? [:]
        for (external, pick) in choices {
            matches[external] = pick < 0 || mine.isEmpty ? SchoolSyncPlanner.id("subject", external, source: snapshot.source, scope: snapshot.scope) : mine[pick % mine.count].id
        }
        let corrected = step["corrected"] == nil ? [] : Set(choices.keys)
        out["snapshot"] = try tree(snapshot)
        out["connected"] = SchoolSyncPlanner.connectedTimetable(previous: previous, current: snapshot, database: database)?.uuidString ?? "-"
        do {
            _ = try SchoolSyncPlanner.plan(previous: previous, current: snapshot, database: database, into: own, matches: matches, corrected: corrected, today: today)
        } catch { out["check"] = name(of: error) }
        let plan: SchoolSyncPlan
        do {
            plan = try SchoolSyncPlanner.plan(previous: previous, current: snapshot, database: database, into: own, matches: matches, corrected: corrected, confirmed: true, today: today)
        } catch {
            out["planError"] = name(of: error)
            return out
        }
        out["plan"] = try tree(plan)
        try change(.applySchoolSync(previous: previous, current: snapshot, into: own, matches: matches, corrected: corrected, confirmed: true, today: today), phone: phone)
        phones[phone]!.previous = snapshot.keepingUnread(from: previous)
        phones[phone]!.matches = plan.subjectMatches
        try write(phones[phone]!.database, to: &out)
        return out
    }

    private mutating func change(_ mutation: DatabaseMutation, phone: String) throws {
        phones[phone]!.database = try mutation.apply(to: phones[phone]!.database, clock: &phones[phone]!.clock, now: now)
    }

    /// What the student does to the own timetable: the "at"-th live item, or the timetable "id".
    private mutating func ownEdit(_ step: Object, phone: String) throws {
        let database = phones[phone]!.database, at = step["at"] as? Int ?? 0
        func nth<E: SyncEntity>(_ items: [E]) -> E? {
            let live = items.filter { !$0.isDeleted }.sorted { $0.id < $1.id }
            return live.isEmpty ? nil : live[at % live.count]
        }
        var mutations: [DatabaseMutation] = []
        switch step["edit"] as! String {
        case "renameSubject": if var item = nth(database.subjects) { item.name += " (nové)"; mutations = [.upsert(item)] }
        case "deleteSubject":
            if let item = nth(database.subjects) { mutations = database.grades.filter { !$0.isDeleted && $0.subjectID == item.id }.map { .delete($0.id) } + [.delete(item.id)] }
        case "deleteGrade": if let item = nth(database.grades) { mutations = [.delete(item.id)] }
        case "moveGrade":
            if var item = nth(database.grades), let subject = nth(database.subjects.filter { $0.timetableID == item.timetableID }) { item.subjectID = subject.id; mutations = [.upsert(item)] }
        // The student types other credits, the same again, or none.
        case "typeCredits":
            if var item = nth(database.subjects) {
                item.credits = [nil, SubjectCredits(hundredths: 600), SubjectCredits(hundredths: 600, earned: true), SubjectCredits(hundredths: 450)][(step["credits"] as! Int)]
                mutations = [.upsert(item)]
            }
        case "editGrade": if var item = nth(database.grades) { item.valueHundredths = 333; mutations = [.upsert(item)] }
        case "noteTask": if var item = nth(database.tasks) { item.notes = "moja poznámka"; mutations = [.upsert(item)] }
        case "noteExam": if var item = nth(database.exams) { item.topics = ["moja téma"]; mutations = [.upsert(item)] }
        case "deleteExam": if let item = nth(database.exams) { mutations = [.delete(item.id)] }
        case "deleteTimetable": if let delete = TimetableManagement.deleteMutation(timetableID(step["id"]), in: database) { mutations = [delete] }
        // Only the timetable itself, its subjects and grades stay live rows (another phone's older app, a merge).
        case "tombstone": mutations = [.delete(timetableID(step["id"]))]
        case "save": phones[phone]!.saved = database
        case "restore": if let saved = phones[phone]!.saved { mutations = [.restore(saved, mode: .replace)] }
        default: fatalError("\(step)")
        }
        for mutation in mutations { try change(mutation, phone: phone) }
    }

    private func write(_ database: TabulaDatabase, to out: inout Object) throws {
        let data = try database.encoded()
        out["sha"] = sha(data)
        out["errors"] = database.validate().filter { $0.severity == .error }.count
        // Totals and the credit-weighted average of each timetable with credits: earned, all, average (-1 = none), subjects left out.
        let credits = database.timetables.compactMap { timetable in
            CreditSummary.totals(of: timetable.id, in: database).map { totals in
                let average = CreditSummary.weightedAverage(of: database.grades.filter { !$0.isDeleted && $0.timetableID == timetable.id }, subjects: database.subjects)
                return [totals.earnedHundredths, totals.totalHundredths, average.averageHundredths ?? -1, average.leftOut]
            }
        }
        if !credits.isEmpty { out["credits"] = credits }
        if isFull { out["database"] = try JSONSerialization.jsonObject(with: data) }
    }

    static let ownChange = ScheduleOverride.ID(UUID(uuidString: "00000000-0000-4000-8000-00000000C4A6")!)

    /// "at": the lesson or school change by its place, else the first or last lesson.
    private mutating func edit(_ kind: String, phone: String, today: LocalDate, step: Object) throws {
        let database = phones[phone]!.database
        let lessons = database.lessons.filter { !$0.isDeleted }.sorted { $0.id.uuidString < $1.id.uuidString }
        let at = step["at"] as? Int
        guard var lesson = at.flatMap({ lessons.isEmpty ? nil : lessons[$0 % lessons.count] }) ?? (kind == "note" || kind == "change" ? lessons.first : lessons.last) else { return }
        let mutation: DatabaseMutation
        switch kind {
        case "note":
            lesson.notes = "moja poznámka"
            lesson.bringList = ["ceruzka"]
            mutation = .upsert(lesson)
        case "room":
            lesson.room = "Moja 1"
            mutation = .upsert(lesson)
        case "link":
            lesson.link = step["text"] as? String
            mutation = .upsert(lesson)
        case "delete": mutation = .delete(lesson.id)
        case "change":
            guard case .weekday(let weekday) = lesson.occurrence.day else { return }
            let date = today.adding(days: (weekday.rawValue - today.weekday.rawValue + 7) % 7 + (step["days"] as? Int ?? 0))
            mutation = .upsert(ScheduleOverride(id: Self.ownChange, meta: .created(at: .zero), timetableID: lesson.timetableID, date: date,
                                                change: .modifyLesson(lesson.id, LessonPatch(room: "Moja 2"))))
        case "unchange":
            guard database.overrides.contains(where: { $0.id == Self.ownChange && !$0.isDeleted }) else { return }
            mutation = .delete(Self.ownChange)
        case "end":
            lesson.validity = .range(LocalDateRange(start: today.adding(days: -60), end: today.adding(days: 20)))
            mutation = .upsert(lesson)
        case "deleteChange":
            let changes = database.overrides.filter { !$0.isDeleted && $0.id != Self.ownChange }.sorted { $0.id.uuidString < $1.id.uuidString }
            guard let at, !changes.isEmpty else { return }
            mutation = .delete(changes[at % changes.count].id)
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
                input["grades"] = Self.json(["znamky": (codes.prefix(int(0...4)) + (chance(3) ? [codes[0]] : [])).map { ["predmetSkratka": $0, "kredit": pick([0, 5, 2.5, "3,5"] as [Any]), "hodnotenieKod": pick(["A", "fx", "E", "Z", "", NSNull()] as [Any]), "hodnotenieDatum": "20.01.2027"] }])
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

    static let codes = ["KX/ALG", "KX/F", "KY/DEJ", "KX/CHE", "KZ/SEM", "KZ/ETI", "KX/NEW"]
    static let codeNames = ["Algebra", "Fyzika", "Dejiny", "Chemistry", "Seminár", "Etika", "Nový"]
    static let ownNames = ["Algebra", "algebra", "Álgebra", "Algebra 1 (KX/ALG)", "Fyzika", "Fyzika (KX/F)", "Dejiny", " Dejiny ( )", "Chémia", "Seminár", "Seminár (pondelok)", "Etika", "(KX/CHE)", "Nový)"]

    /// Two own timetables on phones A and B, with subjects named somewhat like the school's.
    mutating func ownStart(_ runner: inout Runner) throws {
        let subjects = (1...int(3...9)).map { [subjectID($0), chance(4) ? secondTT : firstTT, pick(Self.ownNames), chance(3) ? pick(Self.codes + ["alg"]) : ""] }
        try runner.run(["op": "own", "timetables": [[firstTT, "Môj"], [secondTT, "Druhý"]], "subjects": subjects])
        try runner.run(["op": "merge", "phone": "B", "from": "A"])
    }

    /// Choices, a phone without its map, sometimes another timetable.
    mutating func intoOptions(_ step: Object) -> Object {
        var step = step
        step["into"] = chance(6) ? secondTT : firstTT
        if chance(2) { step["choices"] = Dictionary(uniqueKeysWithValues: shuffled(Self.codes).prefix(int(1...2)).map { ("code:" + $0, int(-1...8)) }) }
        if !chance(3) { step["corrected"] = step["choices"] == nil ? nil : true }
        if chance(5) { step["forget"] = true }
        return step
    }

    mutating func ownEdits(_ runner: inout Runner, phone: String) throws {
        for _ in 0..<int(0...2) {
            let edit = pick(["renameSubject", "deleteSubject", "deleteGrade", "moveGrade", "moveGrade", "editGrade", "noteTask", "noteExam", "deleteExam", "save", "restore", "deleteTimetable", "tombstone", "typeCredits", "typeCredits", "typeCredits"])
            if ["deleteTimetable", "tombstone", "restore"].contains(edit), !chance(3) { continue }
            try runner.run(["op": "ownEdit", "phone": phone, "edit": edit, "at": int(0...9), "id": chance(2) ? firstTT : secondTT, "credits": int(0...3)])
        }
        if chance(6) {
            try runner.run(["op": "own", "phone": phone, "timetables": [], "subjects": [[subjectID(int(20...29)), chance(4) ? secondTT : firstTT, pick(Self.ownNames), chance(2) ? pick(Self.codes) : ""]]])
        }
    }

    /// The credits of a subject: mostly the same number, sometimes another, none, or one out of range.
    mutating func credits(_ code: Int) -> SubjectCredits? {
        chance(4) ? nil : SubjectCredits(hundredths: chance(6) ? pick([0, 250, 6000, 6001, -1]) : 300 + 50 * code, earned: chance(2))
    }

    /// Random answers (grades, homework, exams) into the own timetables of two phones that merge, with edits, deletions and removals.
    mutating func ownScenario() throws -> Runner {
        var runner = Runner(isFull: false)
        try ownStart(&runner)
        var today = LocalDate("2027-01-10")!
        for _ in 0..<int(3...7) {
            let phone = pick(["A", "A", "B"]), start = today
            func codes(_ maker: inout Maker, _ count: ClosedRange<Int>) -> [Int] { (0..<maker.int(count)).map { _ in maker.int(0...(Self.codes.count - 1)) } }
            let grades = codes(&self, 0...6).map { code in
                SchoolGrade(externalID: "g\(code)-\(int(1...2))", subjectID: "code:" + Self.codes[code], title: pick(["A", "B"]), valueHundredths: pick([100, 150]), weightHundredths: 300, date: start.adding(days: -int(0...3)))
            }
            let tasks = codes(&self, 0...3).map { code in
                SchoolTask(externalID: "t\(code)", subjectID: chance(5) ? nil : "code:" + Self.codes[code], title: pick(["Úloha", "Projekt"]), kind: .homework, due: chance(4) ? nil : start.adding(days: int(0...9)), notes: chance(2) ? "s. 5" : nil)
            }
            let exams = codes(&self, 0...3).map { code in
                SchoolExam(externalID: "e\(code)", subjectID: chance(5) ? nil : "code:" + Self.codes[code], title: "Skúška", kind: .final, date: start.adding(days: int(0...9)))
            }
            let used = Set(grades.map(\.subjectID) + tasks.compactMap(\.subjectID) + exams.compactMap(\.subjectID))
            let subjects = shuffled(Self.codes.indices.filter { used.contains("code:" + Self.codes[$0]) || chance(3) })
                .map { SchoolSubject(externalID: "code:" + Self.codes[$0], name: Self.codeNames[$0] + (chance(6) ? " 2" : ""), shortName: chance(6) ? "X" : nil, credits: credits($0)) }
            let days = LocalDateRange(start: start.adding(days: -3), end: start)
            let ahead = LocalDateRange(start: start, end: start.adding(days: 60))
            let snapshot = SchoolSnapshot(source: "mais", scope: studentScope, name: "MAIS", subjects: subjects, grades: chance(6) ? nil : SchoolPart(items: grades, range: chance(3) ? nil : days),
                                          tasks: chance(4) ? nil : SchoolPart(items: tasks, range: ahead), exams: chance(4) ? nil : SchoolPart(items: exams, range: ahead, dates: chance(4) ? [] : nil))
            var step: Object = ["op": "into", "phone": phone, "today": today.isoString]
            if !chance(8) { step["snapshot"] = String(decoding: try TabulaJSON.makeEncoder().encode(snapshot), as: UTF8.self) }
            step = intoOptions(step)
            try runner.run(step)
            if chance(3) { try runner.run(step) }
            try ownEdits(&runner, phone: phone)
            if chance(2) { try runner.run(["op": "merge", "phone": phone == "A" ? "B" : "A", "from": phone]) }
            today = today.adding(days: int(0...3))
        }
        return runner
    }

    /// A school whose answers lose, move and change items week by week: lessons with an end, windows, changes that arrive late or move to another day,
    /// parts not read, edits, a second phone, last answers saved without the remembered records.
    mutating func returningScenario(hasLinks: Bool = false) throws -> Runner {
        var runner = Runner(isFull: false)
        let first = LocalDate("2027-01-04")!
        var today = first
        let hasPeriods = chance(3), hasWindow = chance(2), hasCycle = chance(4)
        let periods = hasPeriods ? (0..<4).map { SchoolPeriod(externalID: "\($0)", label: nil, start: LocalTime(hour: 8 + $0, minute: 0)!, end: LocalTime(hour: 8 + $0, minute: 45)!) } : []
        func day(_ maker: inout Maker, _ range: ClosedRange<Int>) -> LocalDate {
            maker.chance(25) ? LocalDate(maker.pick(["1970-01-01", "2100-01-01"]))! : today.adding(days: maker.int(range))
        }
        func subject(_ maker: inout Maker) -> String { "s\(maker.int(0...3))" }
        func lesson(_ maker: inout Maker, _ index: Int) -> SchoolLesson {
            let start = maker.int(0...3), from = first.adding(days: maker.int(-10...50))
            let weekday = Weekday(rawValue: maker.int(1...5))!
            let one = maker.chance(4) ? LocalDate("2027-01-04")!.adding(days: weekday.rawValue - 1 + 7 * maker.int(0...5)) : nil
            return SchoolLesson(externalID: "l\(index)", subjectID: subject(&maker), weekday: weekday, cycleWeeks: hasCycle && maker.chance(2) ? [maker.int(1...2)] : nil,
                                periodID: hasPeriods ? "\(start)" : nil, start: hasPeriods ? nil : LocalTime(hour: 8 + start, minute: 0), end: hasPeriods ? nil : LocalTime(hour: 9 + start, minute: 0),
                                validity: one.map { LocalDateRange(start: $0, end: $0) } ?? (maker.chance(3) ? nil : LocalDateRange(start: from, end: from.adding(days: maker.int(0...70)))),
                                room: maker.chance(4) ? nil : "R\(maker.int(1...3))", teacher: maker.chance(4) ? nil : "T\(maker.int(1...3))",
                                link: hasLinks && !maker.chance(3) ? maker.pick(onlineLinks) : nil)
        }
        func change(_ maker: inout Maker, _ index: Int) -> SchoolChange {
            let kind = maker.pick([SchoolChange.Kind.cancel, .cancel, .modify, .add, .cancelDay]), start = maker.int(0...3), isPlaced = kind == .add
            return SchoolChange(externalID: "x\(index)", date: day(&maker, -12...12), kind: kind, lessonID: kind == .cancel || kind == .modify ? "l\(maker.int(0...5))" : nil,
                                subjectID: isPlaced ? subject(&maker) : nil, periodID: isPlaced && hasPeriods ? "\(start)" : nil,
                                start: isPlaced && !hasPeriods ? LocalTime(hour: 14 + start, minute: 0) : nil, end: isPlaced && !hasPeriods ? LocalTime(hour: 15 + start, minute: 0) : nil,
                                room: kind == .cancel || kind == .cancelDay ? nil : "Z\(maker.int(1...3))", note: kind == .cancelDay ? "voľno" : nil)
        }
        func grade(_ maker: inout Maker, _ index: Int) -> SchoolGrade {
            SchoolGrade(externalID: "g\(index)", subjectID: subject(&maker), title: maker.pick(["A", "B"]), valueHundredths: maker.pick([100, 200, 300]), weightHundredths: maker.pick([100, 200]), date: day(&maker, -20...0))
        }
        func task(_ maker: inout Maker, _ index: Int) -> SchoolTask {
            SchoolTask(externalID: "t\(index)", subjectID: maker.chance(5) ? nil : subject(&maker), title: maker.pick(["Úloha", "Projekt"]), kind: .homework, due: maker.chance(5) ? nil : day(&maker, -5...15), notes: maker.chance(2) ? "s. \(maker.int(1...3))" : nil)
        }
        func exam(_ maker: inout Maker, _ index: Int) -> SchoolExam {
            SchoolExam(externalID: "e\(index)", subjectID: maker.chance(5) ? nil : subject(&maker), title: maker.pick(["Test", "Skúška"]), kind: .test, date: day(&maker, -5...15), notes: maker.chance(2) ? "kap. \(maker.int(1...3))" : nil)
        }
        /// All items the school knows; most of them are in one answer, a few change each week.
        var lessons = (0..<6).map { lesson(&self, $0) }, changes = (0..<5).map { change(&self, $0) }, grades = (0..<4).map { grade(&self, $0) }
        var tasks = (0..<4).map { task(&self, $0) }, exams = (0..<4).map { exam(&self, $0) }, names = (0..<4).map { "Predmet \($0)" }
        func some<T>(_ items: [T]) -> [T] { items.filter { _ in !chance(3) } }
        for index in 0..<int(5...9) {
            let window = hasWindow ? LocalDateRange(start: today.adding(days: -int(0...2)), end: today.adding(days: 13)) : nil
            let listed = some(lessons).filter { lesson in window.map { window in lesson.validity.map { $0.overlaps(window) } ?? true } ?? true }
            let near = LocalDateRange(start: today.adding(days: -7), end: today.adding(days: 14))
            let parts = (some(changes).filter { near.contains($0.date) }, some(grades), some(tasks), some(exams))
            let used = Set(listed.map(\.subjectID) + parts.0.compactMap(\.subjectID) + parts.1.map(\.subjectID) + parts.2.compactMap(\.subjectID) + parts.3.compactMap(\.subjectID))
            let snapshot = SchoolSnapshot(
                source: "test", scope: "returning", name: "1.A",
                subjects: names.indices.filter { used.contains("s\($0)") }.map { SchoolSubject(externalID: "s\($0)", name: names[$0], shortName: "P\($0)") },
                timetable: SchoolTimetable(periods: periods, days: Weekday.workweek,
                                           weekCycle: hasCycle ? SchoolWeekCycle(length: 2, labels: nil, anchorDate: first, anchorWeek: 1) : nil, lessons: listed, range: window),
                changes: SchoolPart(items: parts.0, range: near, dates: chance(4) ? Set((0..<14).map { near.start.adding(days: $0) }.filter { _ in chance(2) }) : nil),
                grades: SchoolPart(items: parts.1), tasks: SchoolPart(items: parts.2, range: chance(3) ? nil : near), exams: SchoolPart(items: parts.3, range: chance(3) ? nil : near))
            var step: Object = ["op": "refresh", "phone": index > 1 && chance(4) ? "B" : "A", "today": today.isoString, "snapshot": Self.json(try tree(snapshot))]
            let phone = step["phone"] as! String
            let omitted = ["timetable", "changes", "grades", "tasks", "exams"].filter { _ in chance(10) }
            if !omitted.isEmpty { step["omit"] = omitted }
            if chance(6) { step["old"] = true }
            try runner.run(step)
            for _ in 0..<int(0...3) {
                if hasLinks && chance(2) {
                    try runner.run(["op": "edit", "phone": phone, "today": today.isoString, "edit": "link", "at": int(0...9)].merging(chance(3) ? [:] : ["text": pick(onlineLinks)]) { $1 })
                } else if chance(2) {
                    try runner.run(["op": "edit", "phone": phone, "today": today.isoString, "edit": pick(["note", "room", "room", "end", "delete", "change", "change", "unchange", "deleteChange", "tick"]),
                                    "at": int(0...9), "days": pick([0, 0, -7])])
                } else {
                    try runner.run(["op": "ownEdit", "phone": phone, "edit": pick(["renameSubject", "renameSubject", "deleteSubject", "deleteGrade", "moveGrade", "editGrade", "noteTask", "noteExam", "deleteExam"]), "at": int(0...9)])
                }
            }
            if chance(3) { try runner.run(["op": "merge", "phone": phone == "A" ? "B" : "A", "from": phone]) }
            today = today.adding(days: pick([0, 1, 3, 7, 7, 14]))
            for index in lessons.indices where chance(4) {
                let new = lesson(&self, index)
                if hasLinks && chance(2) { lessons[index].link = new.link } else if chance(2) { lessons[index].room = new.room } else if chance(2) { lessons[index].validity = new.validity } else { lessons[index] = new }
            }
            for index in changes.indices where chance(3) {
                if chance(2) { changes[index].date = day(&self, -12...12) } else { changes[index] = change(&self, index) }
            }
            for index in grades.indices where chance(4) { grades[index] = grade(&self, index) }
            for index in tasks.indices where chance(4) { tasks[index] = task(&self, index) }
            for index in exams.indices where chance(4) { exams[index] = exam(&self, index) }
            for index in names.indices where chance(6) { names[index] = "Predmet \(index) \(int(2...9))" }
        }
        return runner
    }

    /// The signed-in flow over changing pages: terms, grades, details, broken and damaged pages, exams.
    mutating func studentScenario() throws -> Runner {
        var runner = Runner(isFull: false)
        try ownStart(&runner)
        var today = LocalDate("2027-01-10")!
        let labels = pick([["2025/2026 ZS", "2025/2026 LS", "2026/2027 ZS", "2026/2027 LS", "2027/2028 ZS"], ["ZS", "LS", "ZS", "LS", "ZS"], ["zimný 2026", "letný 2026", "LS 2027", "ZS 2027", "summer 2028"]])
        var terms = labels.prefix(int(0...5)).enumerated().map { ["\(5000 + $0.offset)", $0.element] }
        if chance(2) { terms.reverse() }
        if chance(5) { terms.append(["", ""]) }
        let real = terms.filter { !$0[0].isEmpty }.map { $0[0] }, current = real.isEmpty ? "ZS" : pick(real)
        typealias Row = (term: String, subject: String, credits: String, final: String, id: Int, passed: Bool)
        func row(_ maker: inout Maker, _ n: Int) -> Row {
            let code = maker.int(0...(Self.codes.count - 1)), name = Self.codeNames[code]
            return (real.isEmpty ? current : maker.pick(real), maker.pick(["(KX) \(name) (\(Self.codes[code]))", "(KX) \(name) (\(Self.codes[code]))", "\(name) (\(Self.codes[code]))", "(KX) \(name)", "\(name) (pre \(n)) (\(Self.codes[code]))", "", "(KX)"]),
                    maker.pick(["6", "5,5", "", "x", "0"]), maker.pick(["A (1.0)", "B (1.5)", "FX (4)", "fx", "", "Z", "E-", "1"]), 9000 + n, maker.chance(2))
        }
        let many = chance(6)
        var rows = (0..<(many ? int(24...34) : int(0...7))).map { row(&self, $0) }
        for step in 0..<int(2...4) {
            func grades(_ term: String) -> String {
                StudentPages.gradesPage(term: term, terms: terms, rows: rows.filter { $0.term == term }.map { StudentPages.row($0.subject, credits: $0.credits, final: $0.final, id: $0.id % 7 == 0 ? nil : $0.id, passed: $0.passed) })
            }
            var more: [String: [Any]] = [:]
            for term in real { more["POST \(StudentPages.grades) t=a&b&oarksId=\(term)"] = [200, "", grades(term)] }
            for item in rows {
                let date = pick(["08. 01. 2027", "8.1.2027 10:00", "00. 00. 0000", "2026-12-20", "", "x"])
                let partials = (0..<int(0...2)).map { [pick(["\($0 + 1)", "", "1"]), pick(["Test", ""]), pick(["A", "C (2)", "18 b", ""]), pick(["12. 11. 2026", ""])] }
                let finals = (0..<int(0...2)).map { _ in [chance(2) ? item.final : "FX", date] }
                more[StudentPages.detail + "\(item.id)"] = chance(12) ? [pick([500, 404]), "", ""] : chance(60) ? [pick([403, 503, 302]), "", ""]
                    : [200, "", chance(6) ? "<div>nič</div>" : StudentPages.detailPage(partials: partials, finals: finals)]
            }
            let events = (0..<int(0...4)).map { index -> String in
                let code = int(0...(Self.codes.count - 1)), day = "202701\(int(10...28))"
                let times = chance(8) ? pick(["DTSTART;VALUE=DATE:\(day)", "DTSTART:\(day)T230000\r\nDURATION:PT90M", "DURATION:PT90M"]) : "DTSTART:\(day)T\(int(10...15))0000\r\nDURATION:PT90M"
                return StudentPages.event(chance(12) ? "" : "\(Self.codeNames[code]) (\(Self.codes[code]))" + pick(["", "", " - Skúška"]), times, category: pick(["Termín hodnotenia", "Písomka", ""]))
            }
            let phone = step > 0 && chance(3) ? "B" : "A"
            if phone == "B" { try runner.run(["op": "merge", "phone": "B", "from": "A"]) }
            var input = intoOptions(["op": "maisStudent", "phone": phone, "today": today.isoString, "owner": "Jana Vzorová", "pages": StudentPages.pages(grades: grades(current), more: more, events: events)])
            if chance(4) {
                // One page damaged, or another answer in its place.
                var pages = input["pages"] as! [String: [Any]]
                let key = pick(pages.keys.sorted())
                if chance(5) {
                    pages[key] = pick([[302, "/student/login.mais", ""], [302, "https://evil.example/", ""], [200, "", StudentPages.layout("", name: "Peter Iný")], [200, "", "<h1>Prebieha údržba</h1>"], [200, "", ""]])
                } else if !(pages[key]![2] as! String).isEmpty {
                    pages[key]![2] = damaged(["page": pages[key]![2]], "page")["page"]!
                }
                input["pages"] = pages
            }
            try runner.run(input)
            try ownEdits(&runner, phone: phone)
            if phone == "B" { try runner.run(["op": "merge", "phone": "A", "from": "B"]) }
            if !rows.isEmpty, chance(2) { rows[int(0...(rows.count - 1))].final = pick(["A (1.0)", "C (2)", ""]) }
            if chance(4), rows.count > 1 { rows.removeLast() }
            if chance(3) { rows.append(row(&self, 50 + step)) }
            today = today.adding(days: int(0...9))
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
/// The signed-in MAIS pages, cut down and invented (MAISStudentTests has the full shape).
private enum StudentPages {
    static let home = "GET home.mais?site_preference=normal&lang=sk", grades = "mojePredmetyStudia.mais", detail = "POST hodnoteniePredmetuStudia.mais id="
    static let exams = "GET termin/mojeTerminy.mais?smi=22", calendar = "POST tlacKalendar.mais "

    static func layout(_ body: String, name: String = "Bc. Jana Vzorová") -> String {
        #"<html><head><title>MAIS</title></head><body><div><span id="loggedIn">Prihlásený: <strong>\#(name)</strong> (Študent)</span></div><ul><li><a href="/student/mojeStudium.mais?smi=11">Moje štúdium</a></li><li><a href="/student/termin/mojeTerminy.mais;jsessionid=X?x=1&amp;smi=22">Termíny</a></li></ul><div id="content">\#(body)</div></body></html>"#
    }

    static func row(_ subject: String, credits: String, final: String, id: Int?, passed: Bool) -> String {
        #"<tr><td><table><tr><td><img src="/img/icon-pr_stud_\#(passed ? "abs" : "zap").gif"></td><td>\#(subject)</td></tr></table></td><td>P</td><td>\#(credits)</td><td title="Neprospel">\#(final)</td><td>"#
            + (id.map { #"<input type="button" onclick="ukazHodnotenie(\#($0)); return false;">"# } ?? "") + "</td></tr>"
    }

    /// `terms`: value and label; `term`: the selected one.
    static func gradesPage(term: String, terms: [[String]], rows: [String]) -> String {
        layout("<h2>Obdobie: \(term)</h2>" + (terms.isEmpty ? "" : #"<form id="obdobieForm" action="/student/mojePredmetyStudia.mais;jsessionid=Y" method="post"><input type="hidden" name="t" value="a&amp;b"><select name="oarksId">"#
            + terms.map { #"<option value="\#($0[0])"\#($0[0] == term ? " selected" : "")>\#($0[1])</option>"# }.joined() + "</select></form>")
            + #"<table class="basic_grid wide"><thead><tr><th>Predmet</th><th>Záv.</th><th title="Kredity">Kr.</th><th>CH</th><th></th></tr></thead><tr><td colspan="5">Povinné predmety</td></tr>"# + rows.joined() + "</table>")
    }

    /// Partial grades (number, name, grade, date) and final ones (grade, date).
    static func detailPage(partials: [[String]], finals: [[String]]) -> String {
        layout(#"<table class="basic_grid"><tr><th>P.č.</th><th>Názov</th><th>Hodn.</th><th>Dátum</th></tr>"# + partials.map { "<tr>" + $0.map { "<td>\($0)</td>" }.joined() + "</tr>" }.joined()
            + #"</table><table class="basic_grid"><tr><th>Hodn.</th><th>Typ termínu</th><th>Dátum</th></tr>"# + finals.map { "<tr><td>\($0[0])</td><td>Riadny</td><td>\($0[1])</td></tr>" }.joined() + "</table>")
    }

    static func event(_ summary: String, _ times: String, category: String) -> String {
        "BEGIN:VEVENT\r\n\(times)\r\nSUMMARY:\(summary)\r\nUID:1\r\nCATEGORIES:\(category)\r\nLOCATION:Hlavná 1\\, Budova A (A-101)\r\nEND:VEVENT"
    }

    static func pages(grades: String, more: [String: [Any]], events: [String]) -> [String: [Any]] {
        [home: [200, "", layout("Vitajte")], "GET mojeStudium.mais?smi=11": [302, "/student/mojePredmetyStudia.mais", ""], "GET " + Self.grades: [200, "", grades],
         exams: [200, "", layout(#"<form action="/student/tlacKalendar.mais"></form>"#)], calendar: [200, "", Maker.calendar(events)]].merging(more) { $1 }
    }
}
private let firstTT = "00000000-0000-4000-8000-00000000000A", secondTT = "00000000-0000-4000-8000-00000000000B"
private func subjectID(_ n: Int) -> String { "00000000-0000-4000-9000-" + String(format: "%012d", n) }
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

/// Connect into the own timetable, notes, the timetable deleted, connected into another one, a backup restored, the choice corrected, removed.
private func ownTimetable() throws -> Runner {
    var runner = Runner(isFull: true)
    try runner.run(["op": "own", "timetables": [[firstTT, "Môj rozvrh"], [secondTT, "Nový rozvrh"]],
                    "subjects": [[subjectID(1), firstTT, "Algebra (KX/ALG)", ""], [subjectID(2), firstTT, "Dejiny", "KX/DEJ"], [subjectID(3), secondTT, "fyzika", ""]]])
    func snapshot(_ value: Int) throws -> String {
        let day = LocalDate("2027-01-05")!, today = LocalDate("2027-01-10")!
        let value = SchoolSnapshot(
            source: "mais", scope: studentScope, name: "MAIS",
            subjects: [SchoolSubject(externalID: "code:KX/ALG", name: "Algebra 1"), SchoolSubject(externalID: "code:KX/FYZ", name: "Fyzika"), SchoolSubject(externalID: "code:KX/NEW", name: "Nový", shortName: "N")],
            grades: SchoolPart(items: [SchoolGrade(externalID: "g1", subjectID: "code:KX/ALG", title: "B", valueHundredths: value, weightHundredths: 500, date: day),
                                       SchoolGrade(externalID: "g2", subjectID: "code:KX/NEW", title: "A", valueHundredths: 100, weightHundredths: 300, date: day)],
                               range: LocalDateRange(start: day, end: day)),
            tasks: SchoolPart(items: [SchoolTask(externalID: "t1", subjectID: "code:KX/FYZ", title: "Protokol", kind: .homework, due: today)], range: LocalDateRange(start: today, end: today.adding(days: 60))),
            exams: SchoolPart(items: [SchoolExam(externalID: "e1", subjectID: "code:KX/ALG", title: "Algebra 1", kind: .final, date: today.adding(days: 10))], range: LocalDateRange(start: today, end: today.adding(days: 730))))
        return String(decoding: try TabulaJSON.makeEncoder().encode(value), as: UTF8.self)
    }
    func into(_ phone: String, _ timetable: String, _ value: Int? = 150, _ more: Object = [:]) throws {
        var step: Object = ["op": "into", "phone": phone, "today": "2027-01-10", "into": timetable]
        if let value { step["snapshot"] = try snapshot(value) }
        try runner.run(step.merging(more) { $1 })
    }
    try into("A", firstTT)
    for edit in ["noteExam", "save"] { try runner.run(["op": "ownEdit", "edit": edit]) }
    try runner.run(["op": "ownEdit", "edit": "deleteTimetable", "id": firstTT])
    try into("A", firstTT)
    try into("A", secondTT)
    try into("A", secondTT, 200, ["choices": ["code:KX/NEW": 0], "corrected": true])
    try runner.run(["op": "ownEdit", "edit": "restore"])
    try into("A", secondTT)
    try into("A", firstTT, 100)
    try runner.run(["op": "merge", "phone": "B", "from": "A"])
    try into("B", firstTT, 100)
    try into("A", secondTT, nil)
    // Connected again after the removal.
    try into("A", firstTT, 100, ["connect": true, "forget": true])
    return runner
}

/// Credits into the own timetable: filled, a corrected match, two school subjects on one, earned, a typed value, a second phone, removed, connected again.
private func ownCredits() throws -> Runner {
    var runner = Runner(isFull: true)
    try runner.run(["op": "own", "timetables": [[firstTT, "Môj rozvrh"]],
                    "subjects": [[subjectID(1), firstTT, "Algebra (KX/ALG)", ""], [subjectID(2), firstTT, "Dejiny", "KX/DEJ"], [subjectID(3), firstTT, "Šport", ""]]])
    func into(_ phone: String, _ credits: [(String, Int, Bool)]?, _ more: Object = [:]) throws {
        var step: Object = ["op": "into", "phone": phone, "today": "2027-01-10", "into": firstTT]
        if let credits {
            let day = LocalDate("2027-01-05")!
            let value = SchoolSnapshot(
                source: "mais", scope: studentScope, name: "MAIS",
                subjects: credits.map { SchoolSubject(externalID: "code:" + $0.0, name: $0.0, credits: $0.1 < 0 ? nil : SubjectCredits(hundredths: $0.1, earned: $0.2)) },
                grades: SchoolPart(items: [SchoolGrade(externalID: "g1", subjectID: "code:KX/ALG", title: "B", valueHundredths: 150, weightHundredths: 600, date: day),
                                           SchoolGrade(externalID: "g2", subjectID: "code:KX/DEJ", title: "A", valueHundredths: 100, weightHundredths: 300, date: day)], range: nil),
                exams: SchoolPart(items: []))
            step["snapshot"] = String(decoding: try TabulaJSON.makeEncoder().encode(value), as: UTF8.self)
        }
        try runner.run(step.merging(more) { $1 })
    }
    let first = [("KX/ALG", 600, false), ("KX/DEJ", 350, false), ("KX/ONL", 200, true), ("KX/NIC", -1, false)]
    try into("A", first)
    try runner.run(["op": "merge", "phone": "B", "from": "A"])
    try into("A", first, ["choices": ["code:KX/ALG": 2], "corrected": true])   // moves to Šport (or the made one: by ID)
    try into("A", first, ["choices": ["code:KX/DEJ": 2], "corrected": true])   // both on one: they add up
    try into("A", [("KX/ALG", 600, true), ("KX/DEJ", 350, true), ("KX/ONL", 200, true)])
    try into("A", [("KX/ALG", -1, false), ("KX/DEJ", -1, false), ("KX/ONL", -1, false)])   // not read: nothing changes
    try runner.run(["op": "ownEdit", "edit": "typeCredits", "at": 2, "credits": 3])
    try into("A", [("KX/ALG", 500, true), ("KX/DEJ", 350, true), ("KX/ONL", 200, true)])
    try into("B", first)   // a second phone without a last answer
    try runner.run(["op": "merge", "phone": "B", "from": "A"])
    try into("B", first)
    try into("B", nil)
    try into("B", first, ["connect": true, "forget": true])
    return runner
}

/// Links a school could send: two that are kept, and some the check refuses.
private let onlineLinks = ["https://meet.example/1", "https://meet.example/2", "https://meet.example/2", "HTTPS://Meet.example:8443/x?pwd=1", "http://meet.example/1", "https://a%40b/", "https://u@meet.example/", "javascript:alert(1)", ""]

/// SCHOOL_SYNC §2 case by case: the frozen past, changes around today, and items that come back with ("") and without ("old") a remembered record.
private func pastAndReturning() throws -> [(String, Runner)] {
    func date(_ text: String) -> LocalDate { LocalDate(text)! }
    func span(_ from: String, _ to: String) -> LocalDateRange { LocalDateRange(start: date(from), end: date(to)) }
    func lesson(_ external: String, _ subject: String, _ from: String, _ to: String, room: String = "R1", teacher: String = "T1") -> SchoolLesson {
        SchoolLesson(externalID: external, subjectID: subject, weekday: date(from).weekday, start: LocalTime(hour: 8, minute: 0), end: LocalTime(hour: 9, minute: 0),
                     validity: span(from, to), room: room, teacher: teacher)
    }
    func answer(_ lessons: [SchoolLesson]?, window: LocalDateRange? = nil, names: [String: String] = [:], changes: [SchoolChange] = [], grades: [SchoolGrade]? = nil, tasks: [SchoolTask]? = nil,
                exams: [SchoolExam]? = nil) -> SchoolSnapshot {
        let used = Set((lessons ?? []).map(\.subjectID) + (grades ?? []).map(\.subjectID) + (tasks ?? []).compactMap(\.subjectID) + (exams ?? []).compactMap(\.subjectID)).sorted()
        return SchoolSnapshot(source: "test", scope: "past", name: "1.A", subjects: used.map { SchoolSubject(externalID: $0, name: names[$0] ?? "Predmet " + $0) },
                              timetable: lessons.map { SchoolTimetable(periods: [], days: Weekday.workweek, lessons: $0, range: window) },
                              changes: SchoolPart(items: changes, range: span("2027-01-04", "2027-03-31")), grades: grades.map { SchoolPart(items: $0) },
                              tasks: tasks.map { SchoolPart(items: $0) }, exams: exams.map { SchoolPart(items: $0) })
    }
    func cancel(_ external: String, _ day: String, _ lesson: String) -> SchoolChange { SchoolChange(externalID: external, date: date(day), kind: .cancel, lessonID: lesson) }
    func refresh(_ today: String, _ snapshot: SchoolSnapshot, _ more: Object = [:]) throws -> Object {
        ["op": "refresh", "today": today, "snapshot": Maker.json(try tree(snapshot))].merging(more) { $1 }
    }
    func edit(_ today: String, _ kind: String, _ more: Object = [:]) -> Object { ["op": "edit", "today": today, "edit": kind].merging(more) { $1 } }
    func own(_ kind: String, _ at: Int = 0) -> Object { ["op": "ownEdit", "edit": kind, "at": at] }
    var result: [(String, Runner)] = []
    func add(_ name: String, _ steps: [Object]) throws {
        var runner = Runner(isFull: true)
        for step in steps { try runner.run(step) }
        result.append((name, runner))
    }

    // Every lesson has a note, so the one of a past lesson would show on another.
    let noted = [edit("2027-01-04", "note", ["at": 0]), edit("2027-01-04", "note", ["at": 1])]
    let weekly = lesson("w", "a", "2027-01-04", "2027-03-29"), event = lesson("c1", "b", "2027-01-05", "2027-01-05"), ended = lesson("e", "a", "2027-01-06", "2027-01-20")
    try add("Past: one-time event with a note", [refresh("2027-01-04", answer([weekly, event]))] + noted
            + [refresh("2027-01-06", answer([weekly, lesson("c2", "b", "2027-01-19", "2027-01-19")])), refresh("2027-01-07", answer([weekly]))])
    try add("Past: weekly lesson that ended", [refresh("2027-01-04", answer([weekly, ended]))] + noted
            + [refresh("2027-02-10", answer([weekly, ended, lesson("n", "a", "2027-02-18", "2027-06-24")])), refresh("2027-02-11", answer([weekly, lesson("n", "a", "2027-02-18", "2027-06-24")]))])
    func changed(_ changes: [SchoolChange]) -> SchoolSnapshot { answer([weekly, lesson("t", "b", "2027-01-05", "2027-03-30")], changes: changes) }
    let known = changed([cancel("x1", "2027-01-11", "w"), cancel("x2", "2027-01-12", "t")])
    try add("Past: late changes", [refresh("2027-01-04", known), edit("2027-01-04", "deleteChange", ["at": 0]),
                                   refresh("2027-01-20", changed([cancel("x1", "2027-01-11", "w"), cancel("x3", "2027-01-18", "w"), cancel("x4", "2027-01-26", "t")])),
                                   refresh("2027-01-20", changed([cancel("x1", "2027-01-11", "w"), cancel("x5", "2027-01-19", "t")]), ["old": true])])
    try add("Past: changes moved across today", [
        refresh("2027-01-04", changed([cancel("x1", "2027-01-11", "w"), cancel("x2", "2027-01-19", "t")])),
        refresh("2027-01-13", changed([cancel("x1", "2027-01-18", "w"), cancel("x2", "2027-01-12", "t")])),
        refresh("2027-01-20", changed([cancel("x1", "2027-01-25", "w"), cancel("x2", "2027-01-26", "t")])),
        refresh("2027-01-21", changed([cancel("x1", "2027-01-25", "w")])), refresh("2027-01-22", changed([]))])
    try add("Past: own change on a past and a coming day", [
        refresh("2027-01-04", changed([])), edit("2027-01-04", "change", ["at": 0]), refresh("2027-01-05", changed([cancel("x1", "2027-01-04", "w"), cancel("x2", "2027-01-05", "t")])),
        edit("2027-01-06", "change", ["at": 0]), refresh("2027-01-07", changed([cancel("x3", "2027-01-11", "w"), cancel("x4", "2027-01-12", "t")])), edit("2027-01-07", "unchange"),
        refresh("2027-01-14", changed([cancel("x3", "2027-01-11", "w"), cancel("x4", "2027-01-12", "t")]))])
    let both = changed([cancel("x1", "2027-01-11", "w"), cancel("x2", "2027-01-12", "t")])
    try add("Past: own change beside the school's on a past day", [refresh("2027-01-04", both), edit("2027-01-13", "change", ["at": 0, "days": -7]), refresh("2027-01-13", both)])
    try add("Past: school change back once the own one is gone", [refresh("2027-01-04", both), edit("2027-01-07", "change", ["at": 0]), refresh("2027-01-08", both), edit("2027-01-09", "unchange"), refresh("2027-01-13", both)])
    func one(_ changes: [SchoolChange]) -> SchoolSnapshot { answer([weekly], changes: changes) }
    let onB: Object = ["phone": "B"]
    try add("Past: blocked change moved there, unknown to this phone's last answer", [
        refresh("2027-01-04", one([])), ["op": "merge", "phone": "B", "from": "A"], refresh("2027-01-04", one([]), onB), refresh("2027-01-05", one([cancel("x1", "2027-01-18", "w")])),
        ["op": "merge", "phone": "B", "from": "A"], edit("2027-01-13", "change", ["at": 0, "days": -7, "phone": "B"]), refresh("2027-01-13", one([cancel("x1", "2027-01-11", "w")]), onB)])
    let on11 = one([cancel("x1", "2027-01-11", "w")]), on18 = one([cancel("x1", "2027-01-18", "w")])
    for (name, last) in [("", on18), (", without the school's change", one([]))] {
        try add("Past: change moved off a past day, back, and off again" + name, [refresh("2027-01-04", on11), refresh("2027-01-13", on18), refresh("2027-01-14", on11), refresh("2027-01-14", on18),
                                                                                  refresh("2027-01-15", last), refresh("2027-01-15", on18)])
    }
    try add("Past: moved change the student deleted", [refresh("2027-01-04", on11), refresh("2027-01-13", on18), edit("2027-01-13", "deleteChange", ["at": 0]), edit("2027-01-13", "deleteChange", ["at": 0]),
                                                       refresh("2027-01-14", on18), refresh("2027-01-14", on11), refresh("2027-01-14", on18)])
    try add("Past: external ID reused for another lesson", [
        refresh("2027-01-04", changed([cancel("x1", "2027-01-11", "w"), cancel("x2", "2027-01-18", "w")])), refresh("2027-01-13", changed([cancel("x1", "2027-01-11", "t"), cancel("x2", "2027-01-18", "t")]))])
    let january = lesson("g", "a", "2027-01-04", "2027-01-25")
    try add("Past: late change on the lesson generation of its day", [
        refresh("2027-01-04", answer([january])), edit("2027-01-13", "change", ["at": 0]),
        refresh("2027-02-10", answer([lesson("g", "a", "2027-02-15", "2027-03-29")], changes: [cancel("x1", "2027-01-11", "g"), cancel("x2", "2027-01-18", "g"), cancel("x3", "2027-02-22", "g")]))])

    // The student edits everything, the items leave, the school changes them, they return.
    for (name, more) in [("with records", [:]), ("without records", ["old": true])] as [(String, Object)] {
        func whole(_ n: Int, _ names: [String: String]) -> SchoolSnapshot {
            answer([weekly, lesson("p", "b", "2027-03-02", "2027-03-30", room: "R\(n)", teacher: "T\(n)"), lesson("q", "c", "2027-03-03", "2027-03-31", room: "R1", teacher: "T\(n)")],
                   window: span("2027-01-04", "2027-03-31"), names: names, changes: [cancel("x1", n == 1 ? "2027-03-08" : "2027-03-15", "w")],
                   grades: [SchoolGrade(externalID: "g1", subjectID: "a", title: "B\(n)", valueHundredths: 100 * n, date: date("2027-01-05")), SchoolGrade(externalID: "g2", subjectID: "b", title: "A", valueHundredths: 100, date: date("2027-01-05"))],
                   tasks: [SchoolTask(externalID: "t1", subjectID: "a", title: "Úloha \(n)", kind: .homework, due: date("2027-01-1\(n)"), notes: "s. \(n)")],
                   exams: [SchoolExam(externalID: "e1", subjectID: "b", title: "Test \(n)", kind: .test, date: date("2027-01-2\(n)"), notes: "kap. \(n)")])
        }
        let none = answer([lesson("z", "d", "2027-01-11", "2027-01-11")], window: span("2027-01-11", "2027-01-24"), grades: [], tasks: [], exams: [])
        let edits = [edit("2027-01-04", "room", ["at": 0]), edit("2027-01-04", "end", ["at": 1]), edit("2027-01-04", "note", ["at": 2]), own("editGrade"), own("noteTask"), own("noteExam"), own("renameSubject", 1)]
        try add("Returning " + name, [refresh("2027-01-04", whole(1, [:]))] + edits
                + [refresh("2027-01-11", none), refresh("2027-01-12", whole(2, ["b": "Nový b", "c": "Nový c"]), more), refresh("2027-01-13", whole(2, ["b": "Nový b", "c": "Nový c"]))])
        // A lesson the sync cut at the start of a window, and one the student deleted.
        let term = lesson("p", "b", "2027-01-05", "2027-03-30")
        try add("Returning, cut at the window, " + name, [
            refresh("2027-01-04", answer([weekly, term], window: span("2027-01-04", "2027-03-31"))),
            refresh("2027-01-04", answer([weekly], window: span("2027-01-11", "2027-01-24"))),
            refresh("2027-01-04", answer([weekly, term], window: span("2027-01-04", "2027-03-31")), more), edit("2027-01-04", "delete"),
            refresh("2027-01-05", answer([weekly], window: span("2027-01-11", "2027-01-24"))), refresh("2027-01-06", answer([weekly, term], window: span("2027-01-04", "2027-03-31")), more)])
    }
    // The school's online link: written, changed, invalid, taken away; the student's own one and the one they cleared; a lesson that moves or returns.
    let meet = "https://meet.example/1", other = "https://meet.example/2", mine = "https://mine.example/room"
    func online(_ link: String?, _ second: String? = nil, _ externals: [String] = ["l1", "l2"]) -> SchoolSnapshot {
        var first = lesson(externals[0], "a", "2027-01-11", "2027-03-29"), next = lesson(externals[1], "b", "2027-01-12", "2027-03-30")
        (first.link, next.link) = (link, second)
        return answer([first, next], window: span("2027-01-04", "2027-03-31"))
    }
    func gone() -> SchoolSnapshot { answer([lesson("z", "d", "2027-01-13", "2027-01-13")], window: span("2027-01-13", "2027-01-24")) }
    let own0 = edit("2027-01-04", "link", ["at": 0, "text": mine]), own1 = edit("2027-01-04", "link", ["at": 1, "text": mine])
    for (name, edits) in [("untouched", []), ("of the student", [own0, own1]), ("cleared", [edit("2027-01-04", "link", ["at": 0]), edit("2027-01-04", "link", ["at": 1])]), ("damaged", [edit("2027-01-04", "link", ["at": 0, "text": "javascript:x"])])] as [(String, [Object])] {
        try add("Link " + name, [refresh("2027-01-04", online(meet, nil))] + edits + [
            refresh("2027-01-05", online(meet, nil)), refresh("2027-01-05", online("https://a%40b/", other)), refresh("2027-01-06", online("http://meet.example/1", nil)), refresh("2027-01-06", online(nil, "")), refresh("2027-01-07", online(other, meet)),
            refresh("2027-01-08", online(other, meet, ["m1", "m2"])), refresh("2027-01-09", online(nil, nil, ["m1", "m2"]))])
        for more in [[:], ["old": true]] as [Object] {
            try add("Link " + name + " returning" + (more.isEmpty ? "" : " without records"), [refresh("2027-01-04", online(meet, other))] + edits
                    + [refresh("2027-01-13", gone()), refresh("2027-01-14", online(meet, meet), more), refresh("2027-01-15", online(other, nil))])
        }
    }
    // The age limit with a date of 2100 and one of 1970, a part that is not read, and the count limit.
    func graded(_ days: [String]) -> SchoolSnapshot {
        answer([weekly], grades: days.map { SchoolGrade(externalID: "g" + $0, subjectID: "a", title: "B", valueHundredths: 200, date: date($0)) },
               tasks: days.map { SchoolTask(externalID: "t" + $0, subjectID: "a", title: "B", kind: .homework, due: date($0)) })
    }
    try add("Remembered records: age", [
        refresh("2027-01-11", graded(["1970-01-01", "2025-06-30", "2025-12-07", "2025-12-08", "2026-10-05", "2027-01-11"])), refresh("2027-01-11", graded(["2027-01-11", "2100-01-01"]), ["omit": ["tasks"]]),
        refresh("2027-01-12", graded(["2027-01-11", "2027-01-12", "2100-01-01"])), refresh("2027-01-12", graded(["2027-01-11", "2026-10-05"]), ["omit": ["timetable", "grades"]]),
        refresh("2027-01-13", graded([])), refresh("2027-01-14", graded(["1970-01-01"]))])
    try add("Remembered records: exactly 400 days", [   // before 11 January 2027: 7 December 2025 stays
        refresh("2027-01-11", graded(["2025-12-06", "2025-12-07", "2025-12-08"])), refresh("2027-01-11", graded(["2027-01-11", "2027-01-12", "2027-01-13", "2027-01-14", "2027-01-15"]))])
    try add("Remembered records: count", [5, 2000, 2001, 2005, 4100].map { ["op": "limits", "today": "2027-01-11", "count": $0, "again": $0 - 3] })
    return result
}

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
    add("Own timetable", try ownTimetable())
    add("Own credits", try ownCredits())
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
    add("MAIS pages", pages)

    // Numbers no grade or weight can be.
    var numbers = Runner(isFull: false)
    for number in ["1e300", "-1e300", "1e400", "1e-400", "nan", "inf", "-inf", "infinity", "0x1p3", "0x10", "1.", ".5", "+20", "1e2", "1e", "e5", "-0", "", " 20 ", "7,77", "1,000,5", "007", "２0", "٣",
                   "99", "429496729.4", "2147483647", "9223372036854775808", "4.5", "0.1", "1_000"] {
        try numbers.run(["op": "edupageGrades", "page": gradesPage.replacingOccurrences(of: #""p_vaha":"40""#, with: #""p_vaha":"\#(number)""#)])
        try numbers.run(["op": "edupageGrades", "page": gradesPage.replacingOccurrences(of: #""p_vaha_body":"20""#, with: #""p_vaha_body":"\#(number)""#)])
        try numbers.run(["op": "edupageGrades", "page": gradesPage.replacingOccurrences(of: #""data":"13""#, with: #""data":"\#(number)""#)])
        try numbers.run((ais2Input as Object).merging(["grades": #"[{"predmetSkratka":"MAT","kredit":"\#(number)","hodnotenieKod":"B","hodnotenieDatum":"20.01.2027"}]"#, "omit": ["timetable"]]) { $1 })
    }
    var credits = Runner(isFull: false)
    for number in ["1e300", "-1e300", "nan", "inf", "0x10", "1.", ".5", "+20", "1e2", "-0", "", "7,77", "007", "２0", "99", "0.004", "0,005"] {
        let row = StudentPages.row("(KX) Algebra 1 (KX/ALG)", credits: number, final: "A (1.0)", id: nil, passed: true)
        try credits.run(["op": "own", "timetables": [[firstTT, "Môj"]], "subjects": []])
        try credits.run(["op": "maisStudent", "today": "2027-01-10", "owner": "Jana Vzorová", "into": firstTT, "pages": StudentPages.pages(grades: StudentPages.gradesPage(term: "1", terms: [], rows: [row]), more: [:], events: [])])
    }
    add("MAIS credits", credits)
    // The person in the scope of the grades: a hash, never the name; the same on both phones. Every name is invented.
    var people = Runner(isFull: false)
    for (university, owner) in [("truni", "Jana Vzorová"), ("truni", "Bc. Jana Vzorová"), ("truni", "VZOROVÁ Jana, PhD."), ("truni", "jana\u{A0} vzorova"), ("tuke", "Jana Vzorová"),
                                ("truni", "Ján Vzorový"), ("truni", "doc. Ing. Ľubomír Ťažký-Ďalší, CSc."), ("truni", "Łukasz Żółć"), ("truni", "Straße Øvel"), ("truni", "Олена Їжак"),
                                ("truni", "O'Brien Zoë"), ("truni", "MBA Alex Vzorový 2"), ("truni", "İpek Işık"), ("truni", "山田 太郎"), ("truni", ""), ("truni", "Bc. PhD.")] {
        try people.run(["op": "maisScope", "university": university, "owner": owner])
    }
    add("MAIS people", people)
    for number in ["1e300", "-1e300", "1e15", "20.0", "2e1", "-5"] {
        try numbers.run(["op": "edupageGrades", "page": gradesPage.replacingOccurrences(of: #""p_vaha":20"#, with: #""p_vaha":\#(number)"#)])
    }
    add("Numbers", numbers)
    var lists = Runner(isFull: false)
    for country in CalendarLinkGuide.Country.allCases where country != .ua {   // Android has no Ukrainian guide yet
        for query in ["", "univerzita", "lodzki", "ŁÓDŹ uł", " UK ", "usos  aka", "TUDOMÁNY", "vš", "·"] { try lists.run(["op": "universities", "country": country.rawValue, "query": query]) }
    }
    add("University lists", lists)

    for (name, runner) in try pastAndReturning() { add(name, runner) }

    // Random ones. The returning ones have their own numbers, so the others stay as they were.
    var returning = Maker(rng: SplitMix(state: seed &+ 0x9A57))
    for index in 0..<count * 4 { add("Random returning \(index)", try returning.returningScenario()) }
    var linked = Maker(rng: SplitMix(state: seed &+ 0x114C))
    for index in 0..<count * 2 { add("Random links \(index)", try linked.returningScenario(hasLinks: true)) }
    var maker = Maker(rng: SplitMix(state: seed))
    for index in 0..<count {
        add("Random calendar \(index)", try maker.calendarScenario())
        add("Random EduPage \(index)", try maker.eduPageScenario())
        add("Random MAIS \(index)", try maker.maisScenario())
        add("Random AIS \(index)", try maker.aisScenario())
        add("Random MAIS student \(index)", try maker.studentScenario())
        add("Random own timetable \(index)", try maker.ownScenario())
        // Damaged answers, each on a new phone.
        for (key, input) in [("page", ["op": "edupageGrades", "page": gradesPage]), ("timetable", ais2Input), ("studies", ais2Input), ("timetable", uisInput), ("dated", uisInput), ("page", ["op": "maisPage", "page": maisPage])] as [(String, Object)] {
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

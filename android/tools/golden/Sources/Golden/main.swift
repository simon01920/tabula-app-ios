// Files per scenario <s>: <s>.database.json (canonical), <s>.tabulabackup, <s>.plan.json (ReminderPlan as Codable),
// <s>.plan-quiet.json (the same with "Quiet During Lessons"),
// <s>.share.txt (envelope with tasks), <s>.share.json (its canonical payload), <s>.csv, <s>.ics, <s>.xlsx and
// <s>.results.json. The last one and import.json hold results without a stable Codable form in ONE shape: an object of
// sections, each an array of lines "TAG|field|field…". Missing = empty field, Bool = 0/1, list = joined with ";",
// Double = rounded to 1e-9 as an integer count of 1e-9, instants = milliseconds since 1970, week day key = w1…w7,
// cycle day key = c1…. import-fuzz.json holds random tables: line 0 of a case is the RecognizedTable as JSON. The field order is the order in the functions below.
// ics.json, ics-fuzz.json and ics-exams-fuzz.json: see ics.swift. bakalari.json: see bakalari.swift. optivum.json: see optivum.swift. rozklad.json: see rozklad.swift.
import Foundation
import TimetableCore
import TimetableUI

func line(_ tag: String, _ fields: Any?...) -> String { ([tag] + fields.map(text)).joined(separator: "|") }

func text(_ value: Any?) -> String {
    switch value {
    case nil: return ""
    case let value as Bool: return value ? "1" : "0"
    case let value as Double: return String(Int((value * 1e9).rounded()))
    case let value as Date: return String(Int((value.timeIntervalSince1970 * 1000).rounded()))
    case let value as LocalDate: return value.isoString
    case let value as LocalTime: return value.isoString
    case let value as [String]: return value.joined(separator: ";")
    case let value as DayKey:
        switch value {
        case .weekday(let day): return "w\(day.rawValue)"
        case .cycleDay(let day): return "c\(day)"
        }
    case let value?:
        let mirror = Mirror(reflecting: value)
        if mirror.displayStyle == .optional { return mirror.children.first.map { text($0.value) } ?? "" }
        return "\(value)"
    }
}

func lesson(_ e: ResolvedLesson) -> String {
    line("L", e.id.rawValue, e.startTime, e.endTime, e.start, e.end, e.subject.name, e.subject.shortName, e.periodID?.uuidString,
         e.periodLabel, e.periodNumber, e.periodSpan, e.room, e.building, e.teacher, e.lessonType?.rawValue, e.notes, e.bringList,
         e.status.rawValue, e.appliedOverrideIDs.map(\.uuidString))
}

func week(_ start: LocalDate, _ resolver: ScheduleResolver) -> [String] {
    (0..<7).flatMap { offset -> [String] in
        let r = resolver.resolution(for: start.adding(days: offset)), d = r.schedule
        return [line("D", d.date, d.dayKey, d.cycleWeek, d.cycleLabel, d.isSchoolDay, d.activeBreakID?.uuidString,
                     d.cancellingOverrideID?.uuidString, d.bellScheduleID?.uuidString, d.termID?.uuidString, r.naturalDayKey,
                     r.naturalCycleWeek, r.followDayOverrideID?.uuidString, r.bellScheduleOverrideID?.uuidString)]
            + d.entries.map(lesson)
            + d.conflicts.map { line("K", $0.kind.rawValue, $0.date, $0.occurrenceIDs.map(\.rawValue)) }
            + r.changes.map { line("M", $0.occurrenceID.rawValue, $0.reasons.map(\.rawValue)) }
            + r.warnings.map { line("W", $0.kind.rawValue, $0.date, $0.occurrenceID?.rawValue, $0.lessonID?.uuidString,
                                    $0.overrideID?.uuidString, $0.supersededByID?.uuidString, $0.periodID?.uuidString,
                                    $0.bellScheduleID?.uuidString, $0.subjectID?.uuidString) }
    }
}

func grid(_ g: GridLayout) -> [String] {
    let lanes = g.cellLanes
    return [line("G", g.weekStart, g.cycleWeek, g.cycleLabel, g.referenceBellScheduleID?.uuidString)]
        + g.rows.map { line("R", $0.index, $0.kind.rawValue, $0.periodID?.uuidString, $0.label, $0.lessonNumber, $0.start, $0.end) }
        + g.columns.map { line("C", $0.index, $0.date, $0.dayKey, $0.cycleWeek, $0.cycleLabel, $0.isSchoolDay,
                               $0.activeBreakID?.uuidString, $0.cancellingOverrideID?.uuidString, $0.bellScheduleID?.uuidString) }
        + g.cells.map { line("X", $0.column, $0.row, $0.rowSpan, $0.isInConflict, $0.entry.id.rawValue,
                             lanes[$0.entry.id]?.lane, lanes[$0.entry.id]?.count) }
        + g.emptySlots.map { line("E", $0.column, $0.row) }
        + g.unplaced.map { line("U", $0.id.rawValue) }
}

func blocks(_ t: TimeBlockLayout) -> [String] {
    [line("T", t.startMinute, t.endMinute)]
        + t.columns.map { line("C", $0.index, $0.date, $0.dayKey, $0.cycleLabel, $0.isSchoolDay, $0.activeBreakID?.uuidString) }
        + t.blocks.map { line("B", $0.column, $0.top, $0.height, $0.lane, $0.laneCount, $0.isClippedAtStart, $0.isClippedAtEnd,
                              $0.isInConflict, $0.entry.id.rawValue) }
        + t.hourMarks.map { line("H", $0.minuteOfDay, $0.position) }
        + t.outOfBounds.map { line("O", $0.id.rawValue) }
}

func absences(_ s: AbsenceSummary) -> [String] {
    [line("A", s.period.start, s.period.end, s.total, s.untrackedTotal, s.cancelledRecordIDs.map(\.uuidString))]
        + s.groups.map { group in
            let state: String
            switch group.state {
            case .noAllowance: state = "noAllowance"
            case .under(let remaining): state = "under \(remaining)"
            case .reached: state = "reached"
            case .exceeded(let by): state = "exceeded \(by)"
            }
            return line("G", group.group.subjectID.uuidString, group.group.lessonType?.rawValue, group.count, group.allowance, state)
        }
}

/// Per period: P|period|overall, S per subject average, G per grade in display order.
func grades(_ id: Timetable.ID, _ database: TabulaDatabase, _ today: LocalDate) -> [String] {
    GradePeriod.allCases.flatMap { period -> [String] in
        let grades = GradeAverage.grades(of: id, in: database, period: period, today: today)
        let summary = GradeAverage.summary(of: grades)
        return [line("P", period.rawValue, summary.overallHundredths)]
            + summary.subjects.map { line("S", $0.subjectID.uuidString, $0.averageHundredths, $0.count) } + grades.map { line("G", $0.id.uuidString) }
    }
}

/// Every upcoming exam with several options: E per exam and its days, O|options|capacity|unplaced|default count, S per session.
func studyPlans(_ database: TabulaDatabase, _ resolvers: [ScheduleResolver], _ now: LocalDateTime) -> [String] {
    var options: [StudyPlanOptions] = []
    for count in [1, 3, 7, 20] {
        for minutes in StudyPlanOptions.minuteChoices {
            options.append(StudyPlanOptions(sessionCount: count, minutes: minutes))
            options.append(StudyPlanOptions(sessionCount: count, minutes: minutes, usesAfterSchool: false, usesDaysOff: true,
                                            latestEnd: LocalTime(hour: 17, minute: 30)!))
        }
    }
    func spans(_ spans: [Range<Int>]) -> [String] { spans.map { "\($0.lowerBound)-\($0.upperBound)" } }
    return database.exams.filter { !$0.isDeleted && $0.date > now.date }.flatMap { exam -> [String] in
        let days = StudyPlanner.days(for: exam, in: database, resolvers: resolvers, today: now.date)
        return [line("E", exam.id.uuidString)] + days.map { line("D", $0.date, spans($0.lessons), spans($0.busy)) }
            + options.flatMap { option -> [String] in
                let plan = StudyPlanner.plan(topics: exam.topics, options: option, days: days, now: now)
                return [line("O", option.sessionCount, option.minutes, option.usesAfterSchool, option.usesDaysOff, option.latestEnd, plan.capacity,
                             plan.unplacedCount, StudyPlanner.defaultSessionCount(topics: exam.topics, capacity: plan.capacity))]
                    + plan.sessions.map { line("S", $0.date, $0.start, $0.end, $0.topic, $0.taskID(examID: exam.id).uuidString) }
            }
    }
}

func rect(_ r: NormalizedRect?) -> String { r.map { [$0.x, $0.y, $0.width, $0.height].map(text).joined(separator: ",") } ?? "" }

func candidate(_ c: ImportCandidate) -> [String] {
    [line("I", c.orientation.rawValue, c.days.map { String($0.rawValue) }, c.weekCycleLength, c.notices.map(\.rawValue), c.languages, c.isTimed)]
        + c.periods.map { line("P", $0.number, $0.start, $0.end, $0.timeSource.rawValue) }
        + c.lessons.map { l in
            line("L", l.id, l.day.rawValue, l.period, l.span, l.times?.start, l.times?.end, l.cycleWeeks?.sorted().map(String.init),
                 l.subject, l.room, l.teacher, l.building, l.lessonType?.rawValue, l.notes, l.sourceText, rect(l.box),
                 l.ocrConfidence, l.confidence, l.reasons.sorted().map(\.rawValue),
                 l.alternatives.map { "\($0.field.rawValue)/\($0.kind.rawValue)=\($0.values.joined(separator: "~"))" })
        }
}

func cells(_ table: RecognizedTable) -> [String] {
    table.lines.map { line("N", $0.text, rect($0.box), rect($0.cell), rect($0.flat)) } + table.blankCells.map { line("Z", rect($0)) }
}

func json(_ value: some Encodable) throws -> Data {
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes, .prettyPrinted]
    return try encoder.encode(value)
}

struct SplitMix: RandomNumberGenerator {
    var state: UInt64
    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }
}

/// Random cells and loose lines from fragments that reach every rule and the odd corners of Unicode.
func fuzz(_ count: Int, seed: UInt64) throws -> [String: [String]] {
    var rng = SplitMix(state: seed)
    let fragments = [
        "Matematika", "MAT", "Fyz.", "Anglický jazyk", "Angličtina B2", "Teor. a prax", "ŁÓDŹ", "Đuro", "Straße", "İzmir", "ılık", "Øre",
        "e\u{301}cole", "数学", "体育館", "田中先生", "王老师", "Математика", "Українська", "Їжа", "Фізика", "ΑΒΓ", "Mgr. Novák", "Ing. Ján Kováč, PhD.",
        "Novák, PhD.", "J. Kováč", "Ján Novák", "Horváth P.", "lvan K.", "Novák l.", "loan P.", "Nov", "LF", "204", "2O4", "2l4", "B-204", "C1.04", "3P1", "12.",
        "Lab", "Lab 2", "Aula", "каб. 21", "sala 12", "(P)", "[cv]", "(Lab)", "(M4)", "(A)", "(b)", "A: MAT", "B:", "(A) FYZ", "MAT / FYZ", "A: X / B: Y", "a / b",
        "8:00", "8.00-8.45", "8h55-9h50", "1:00–1:50 p.m.", "1 PM", "10 AM", "302 Am", "B302 Pm", "8 a.m.", "13.30 PM", "1. hod", "第3节", "3限", "Period 4",
        "٣", "１２", "²", "Ⅳ", "\u{A0}", "\u{2009}", "\u{200B}", "•", "·", "|", " - ", "– ", "-", "/", ",", ".", "👩‍🏫", "🇸🇰", "K", "P", "Po", "Ut", "St", "Štvrtok", "So", "周五", "пн",
        "seminár", "cvičenie", "lecture", "ЛЕКЦІЯ", "Ü", "V", "abcdefghijklmnop",
    ]
    func pick<T>(_ items: [T]) -> T { items[Int(rng.next() % UInt64(items.count))] }
    func text(_ most: UInt64) -> String {
        (0...rng.next() % most).map { _ in pick(fragments) + pick([" ", " ", "\n", "\n", ""]) }.joined()
    }
    func unit() -> Double { Double(rng.next() % 1000) / 1000 }
    var result: [String: [String]] = [:]
    for index in 0..<count {
        var table = RecognizedTable(languages: [pick(["sk", "de", "en", "pl", "hu", "ro", "uk"])])
        let days = pick([["Po", "Ut", "St", "Št", "Pi"], ["Mo", "Di", "Mi", "Do", "Fr"], ["Sun", "Mon", "Tue"], ["Pn", "??", "Śr", "Pn", "Wt"]])
        if index % 2 == 0 {
            for column in 1...4 { table.cells.append(RecognizedCell(text: pick(["\(column)\n\(6 + 2 * column).00", "\(column)", text(2), ""]), row: 0, column: column)) }
            for (row, day) in days.enumerated() {
                table.cells.append(RecognizedCell(text: day, row: row + 1, column: 0, rowSpan: Int(1 + rng.next() % 2)))
                for column in 1...4 where rng.next() % 3 > 0 {
                    table.cells.append(RecognizedCell(text: text(4), row: row + 1, column: column, columnSpan: Int(1 + rng.next() % 2), confidence: unit()))
                }
            }
        } else {
            let across = rng.next() % 2 == 0, jitter = 0.02
            for (position, day) in days.enumerated() {
                let along = 0.15 + 0.17 * Double(position)
                func box(_ depth: Double) -> NormalizedRect {
                    let a = along + jitter * unit(), width = 0.05 + 0.1 * unit()
                    return across ? NormalizedRect(x: a, y: depth, width: width, height: 0.015) : NormalizedRect(x: depth, y: a, width: width, height: 0.015)
                }
                table.lines.append(RecognizedLine(text: day, box: box(0.03)))
                for _ in 0..<rng.next() % 6 {
                    let own = box(0.1 + 0.8 * unit())
                    let cell = rng.next() % 3 == 0 ? NormalizedRect(x: own.x - 0.01, y: own.y - 0.01, width: 0.15, height: 0.1) : nil
                    table.lines.append(RecognizedLine(text: text(3).replacingOccurrences(of: "\n", with: " "), box: own, confidence: unit(), cell: cell))
                }
            }
            for hour in 0..<rng.next() % 7 {
                table.lines.append(RecognizedLine(text: pick(["\(8 + hour):00", "\(8 + hour)", "\(hour + 1)"]), box: NormalizedRect(x: 0.01, y: 0.1 + 0.12 * Double(hour), width: 0.04, height: 0.015)))
            }
        }
        let known = index % 3 == 0 ? ["Matematika", "Fyzika", "Anglický jazyk"] : []
        let parsed = TimetableImportParser.parse(table, options: ImportParserOptions(knownSubjects: known))
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        result[String(format: "%05d", index)] = [String(decoding: try encoder.encode(table), as: UTF8.self)] + candidate(parsed)
    }
    return result
}

let arguments = CommandLine.arguments
let repo = URL(fileURLWithPath: arguments[1])
let out = repo.appending(path: "android/golden")
let fixtures = repo.appending(path: "Packages/TimetableCore/Tests/Fixtures")

func names(in folder: URL, suffix: String) throws -> [String] {
    try FileManager.default.contentsOfDirectory(atPath: folder.path).filter { $0.hasSuffix(suffix) }.map { String($0.dropLast(suffix.count)) }.sorted()
}

func ocr(_ name: String) throws -> RecognizedTable {
    try JSONDecoder().decode(RecognizedTable.self, from: Data(contentsOf: fixtures.appending(path: "import-images/ocr/\(name).json")))
}

/// Names are "sk-…" or "blind-ro-…": the picture's language, as the app's language would be.
func options(_ name: String) -> ImportParserOptions {
    ImportParserOptions(language: name.split(separator: "-").first { $0.count == 2 }.map(String.init))
}

if arguments.count == 4, arguments[2] == "verify" {
    let folder = URL(fileURLWithPath: arguments[3])
    for name in try names(in: folder, suffix: ".share.txt") {
        let envelope = try String(contentsOf: folder.appending(path: "\(name).share.txt"), encoding: .utf8)
        let payload = Data(try ShareCodec.canonicalJSON(ShareCodec.decode(envelope)))
        let golden = try Data(contentsOf: out.appending(path: "\(name).share.json"))
        guard payload == golden else { fatalError("\(name): payload differs") }
        print("\(name): decoded, payload equal")
    }
} else if arguments.count == 4, arguments[2] == "decode" {
    let text = try String(contentsOfFile: arguments[3], encoding: .utf8)
    guard case .envelope(let envelope) = try ShareInbound.parse(pasted: text, configuration: ShareService.configuration) else { fatalError("no inline link") }
    print(String(decoding: try ShareCodec.canonicalJSON(ShareImport.decode(envelope)), as: UTF8.self))
} else if arguments.count == 4, arguments[2] == "cells" {
    let folder = URL(fileURLWithPath: arguments[3])
    for name in try names(in: folder, suffix: ".ppm") {
        let data = [UInt8](try Data(contentsOf: folder.appending(path: "\(name).ppm")))
        // P6: three numbers, one whitespace byte, then the pixels.
        var fields: [Int] = [], index = 2
        while fields.count < 3 {
            while data[index] <= 32 { index += 1 }
            var value = 0
            while data[index] > 32 { value = value * 10 + Int(data[index] - 48); index += 1 }
            fields.append(value)
        }
        guard let pixels = ImportPixels(width: fields[0], height: fields[1], rgb: Array(data[(index + 1)...])) else { fatalError(name) }
        let table = CellRegions.attach(to: try ocr(name), pixels: pixels)
        try (cells(table) + candidate(TimetableImportParser.parse(table, options: options(name)))).joined(separator: "\n")
            .write(to: folder.appending(path: "\(name).cells.txt"), atomically: true, encoding: .utf8)
        print(name)
    }
} else if arguments.count == 6, arguments[2] == "fuzz" {
    try json(try fuzz(Int(arguments[3])!, seed: UInt64(arguments[4])!)).write(to: URL(fileURLWithPath: arguments[5]))
} else if arguments.count == 3, arguments[2] == "formats" {
    try writeFormats()
} else if arguments.count == 3, arguments[2] == "ics" {
    try writeICS(to: out)
} else if arguments.count == 6, arguments[2] == "ics" {
    try writeICSExams(to: URL(fileURLWithPath: arguments[5]), count: Int(arguments[3])!, seed: UInt64(arguments[4])!)
} else if arguments.count == 3, arguments[2] == "school" {
    try writeSchool(to: out.appending(path: "school.json"), count: 12, seed: 1)
} else if arguments.count == 6, arguments[2] == "school" {
    try writeSchool(to: URL(fileURLWithPath: arguments[5]), count: Int(arguments[3])!, seed: UInt64(arguments[4])!)
} else if arguments.count == 3, arguments[2] == "bakalari" {
    try writeBakalari(to: out.appending(path: "bakalari.json"))
} else if arguments.count == 6, arguments[2] == "bakalari" {
    try writeBakalari(to: URL(fileURLWithPath: arguments[5]), count: Int(arguments[3])!, seed: UInt64(arguments[4])!)
} else if arguments.count == 3, arguments[2] == "optivum" {
    try writeOptivum(to: out.appending(path: "optivum.json"))
} else if arguments.count == 6, arguments[2] == "optivum" {
    try writeOptivum(to: URL(fileURLWithPath: arguments[5]), count: Int(arguments[3])!, seed: UInt64(arguments[4])!)
} else if arguments.count == 3, arguments[2] == "rozklad" {
    try writeRozklad(to: out.appending(path: "rozklad.json"))
} else if arguments.count == 6, arguments[2] == "rozklad" {
    try writeRozklad(to: URL(fileURLWithPath: arguments[5]), count: Int(arguments[3])!, seed: UInt64(arguments[4])!, isFull: true)
} else {
    let labels = ExportLabels(date: "Date", start: "Start", end: "End", subject: "Subject", room: "Room", teacher: "Teacher", change: "Change") {
        $0.status == .scheduled ? "" : ([$0.status.rawValue] + $0.reasons.map(\.rawValue)).joined(separator: ", ")
    }
    let variants: [(SeedKind, String?)] = [(.elementary, nil), (.secondary, nil), (.university, nil), (.preview, nil),
                                           (.secondary, "en"), (.university, "uk")]
    for (kind, language) in variants {
        let scenario = SampleScenarios.make(kind)
        let database = language.map { ScenarioLocalization.localized(scenario.database!, language: $0) } ?? scenario.database!
        let name = kind.rawValue + (language.map { "-" + $0 } ?? "")
        let context = CalendarContext(settings: database.settings, deviceTimeZone: scenario.timeZone, localeFirstWeekday: scenario.localeFirstWeekday)
        let now = scenario.referenceNow, start = context.startOfWeek(containing: scenario.today)
        let resolver = ScheduleResolver.all(database: database, context: context)[0]
        let id = resolver.timetable.id
        func write(_ data: Data, _ ending: String) throws { try data.write(to: out.appending(path: "\(name).\(ending)")) }

        try write(database.encoded(), "database.json")
        try write(BackupArchive.make(from: database, createdAt: now).encoded(), "tabulabackup")
        let nowNext = resolver.nowAndNext(at: now)
        var sections: [String: [String]] = [
            "scenario": [line("S", scenario.timeZone.identifier, now, scenario.today, scenario.localeFirstWeekday.rawValue, id.uuidString)],
            "weekCurrent": week(start, resolver), "weekNext": week(start.adding(days: 7), resolver),
            "gridCurrent": grid(.week(containing: start, resolver: resolver)),
            "gridNextNoBreaks": grid(.week(containing: start.adding(days: 7), resolver: resolver, includeBreakRows: false)),
            "blocksCurrent": blocks(.week(containing: start, resolver: resolver)),
            "blocksNext": blocks(.week(containing: start.adding(days: 7), resolver: resolver)),
            "templateConflicts": ConflictDetector.templateConflicts(in: resolver).map {
                line("Q", $0.dayKey, $0.cycleWeek, $0.lessonIDs.map(\.uuidString))
            },
            "nowNext": [line("N", nowNext.at, "\(nowNext.state)", nowNext.current?.id.rawValue, nowNext.remaining,
                             nowNext.next?.id.rawValue, nowNext.untilNext)],
            "absences": absences(AbsenceCounter.summary(of: id, in: database, today: scenario.today, context: context)),
            "grades": grades(id, database, scenario.today),
            "studyPlans": studyPlans(database, ScheduleResolver.all(database: database, context: context), context.local(from: now)),
            "lessonIntervals": LessonIntervals.merged(resolvers: ScheduleResolver.all(database: database, context: context),
                                                      in: DateInterval(start: now, end: context.date(start.adding(days: 21), .midnight)))
                .map { line("L", $0.start, $0.end) },
        ]

        let input = ReminderInputBuilder.input(database: database, context: context, now: now, options: .init(canScheduleAlarms: true))
        try write(TabulaJSON.makeEncoder().encode(ReminderPlanner.plan(input)), "plan.json")
        // More reminders inside lessons than the seeds have: every kind also 100 minutes before.
        var quiet = input
        quiet.settings.quietDuringLessons = true
        quiet.settings.globalQuietHours = QuietHours(start: LocalTime(hour: 6, minute: 30)!, end: LocalTime(hour: 8, minute: 10)!)
        quiet.rules = input.rules.map { rule in
            var rule = rule
            rule.offsets += [.minutesBefore(100), .minutesBefore(5)]
            return rule
        }
        // Due ten minutes before a lesson ends: these come at the start of the lesson block instead of being lost.
        var ids = SequentialIDGenerator(namespace: 0x6016)
        quiet.tasks += input.lessons.prefix(12).map { lesson in
            TaskItem(id: ids.next(), meta: .untouchedSingleton, title: "Due in class",
                     due: .dateTime(lesson.date, lesson.endTime.adding(minutes: -10)!),
                     reminderOverride: ReminderOverride(offsets: [.minutesBefore(15)], followUp: .custom(.afterMinutes(5))))
        }
        try write(TabulaJSON.makeEncoder().encode(ReminderPlanner.plan(quiet)), "plan-quiet.json")

        let share = try ShareExport.makePayload(from: database, timetableID: id, includeTasks: true)
        let envelope = try ShareCodec.encode(share.payload)
        try write(Data(envelope.text.utf8), "share.txt")
        try write(Data(ShareCodec.canonicalJSON(share.payload)), "share.json")
        sections["share"] = [line("V", envelope.jsonByteCount, envelope.compressedByteCount, envelope.route.rawValue, share.warnings.map(\.description))]
        try write(json(sections), "results.json")

        let rows = ExportRows.build(resolver: resolver, range: LocalDateRange(start: start, end: start.adding(days: 13)))
        try write(CSVExport.data(rows: rows, labels: labels), "csv")
        try write(ICSExport.data(rows: rows, labels: labels, timeZone: context.timeZone, stamp: now, calendarName: resolver.timetable.name), "ics")
        try write(XLSXExport.data(rows: rows, labels: labels, sheetName: resolver.timetable.name), "xlsx")
        print(name, rows.count, "rows")
    }

    var parsed: [String: [String]] = [:]
    for name in try names(in: fixtures.appending(path: "import-images/ocr"), suffix: ".json") {
        parsed[name] = candidate(TimetableImportParser.parse(try ocr(name), options: options(name)))
    }
    try json(parsed).write(to: out.appending(path: "import.json"))
    try json(try fuzz(120, seed: 1)).write(to: out.appending(path: "import-fuzz.json"))
    try writeFormats()
    try writeICS(to: out)
    try writeSchool(to: out.appending(path: "school.json"), count: 12, seed: 1)
    try writeBakalari(to: out.appending(path: "bakalari.json"))
    try writeOptivum(to: out.appending(path: "optivum.json"))
    try writeRozklad(to: out.appending(path: "rozklad.json"))
    print(parsed.count, "import fixtures")
}

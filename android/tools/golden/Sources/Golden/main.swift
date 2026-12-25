// Files per scenario <s>: <s>.database.json (canonical), <s>.tabulabackup, <s>.plan.json (ReminderPlan as Codable),
// <s>.share.txt (envelope with tasks), <s>.share.json (its canonical payload), <s>.csv, <s>.ics, <s>.xlsx and
// <s>.results.json. The last one and import.json hold results without a stable Codable form in ONE shape: an object of
// sections, each an array of lines "TAG|field|field…". Missing = empty field, Bool = 0/1, list = joined with ";",
// Double = rounded to 1e-9 as an integer count of 1e-9, instants = milliseconds since 1970, week day key = w1…w7,
// cycle day key = c1…. The field order is the order in the functions below.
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
        ]

        let input = ReminderInputBuilder.input(database: database, context: context, now: now, options: .init(canScheduleAlarms: true))
        try write(TabulaJSON.makeEncoder().encode(ReminderPlanner.plan(input)), "plan.json")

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
    print(parsed.count, "import fixtures")
}

import Foundation
import Testing
@testable import TimetableCore

// The honest import eval: `Fixtures/import-images/*.jpg` are realistic pictures (screenshots and phone photos),
// `ocr/<name>.json` is what the app's Vision reader saw in them (.github/workflows/import-ocr.yml, macOS 26), and
// `truth.json` is what is printed. Scores the parser on real OCR, by day and clock time as the user sees it.

private struct TruthLesson: Decodable {
    var day: Int
    var start: String
    var end: String?
    var subject: String
    var room: String?
    var teacher: String?
    var span: Int?
}

struct ImportImageEvalTests {
    struct Score {
        var truth = 0, slot = 0, correct = 0, subject = 0, room = 0, teacher = 0, extra = 0

        static func += (a: inout Score, b: Score) {
            a.truth += b.truth; a.slot += b.slot; a.correct += b.correct; a.subject += b.subject
            a.room += b.room; a.teacher += b.teacher; a.extra += b.extra
        }
    }

    private static let directory = ImportFixture.directory.deletingLastPathComponent().appending(path: "import-images")

    private static func minutes(_ text: String) -> Int {
        let parts = text.split(separator: ":").compactMap { Int($0) }
        return parts[0] * 60 + parts[1]
    }

    private static func same(_ a: String?, _ b: String?) -> Bool { ImportText.fold(a ?? "") == ImportText.fold(b ?? "") }

    private static func score(_ candidate: ImportCandidate, _ truth: [TruthLesson], name: String, verbose: Bool) -> Score {
        let periods = Dictionary(candidate.periods.map { ($0.number, $0) }, uniquingKeysWith: { a, _ in a })
        var left = candidate.lessons
        var result = Score(truth: truth.count)
        for lesson in truth {
            let start = minutes(lesson.start)
            let options = left.indices.filter { left[$0].day.rawValue == lesson.day && (left[$0].times?.start ?? periods[left[$0].period]?.start)?.minuteOfDay == start }
            let rank = { (index: Int) in (same(left[index].subject, lesson.subject) ? 0 : 2) + (same(left[index].teacher, lesson.teacher) ? 0 : 1) }
            guard let index = options.min(by: { rank($0) < rank($1) }) else {
                if verbose { print("  missing", lesson.day, lesson.start, lesson.subject) }
                continue
            }
            let found = left.remove(at: index)
            let last = periods[found.period + max(1, found.span) - 1]
            let end = lesson.end.map { (found.times?.end ?? last?.end)?.minuteOfDay == minutes($0) } ?? (found.span == lesson.span ?? 1)
            let subject = same(found.subject, lesson.subject), room = same(found.room, lesson.room), teacher = same(found.teacher, lesson.teacher)
            result.slot += 1
            result.subject += subject ? 1 : 0
            result.room += room ? 1 : 0
            result.teacher += teacher ? 1 : 0
            result.correct += end && subject && room && teacher ? 1 : 0
            if verbose, !(end && subject && room && teacher) {
                print("  wrong", lesson.day, lesson.start, lesson.subject, lesson.room ?? "-", lesson.teacher ?? "-", "| got", found.subject,
                      found.room ?? "-", found.teacher ?? "-", "span", found.span, end ? "" : "END", found.notes ?? "")
            }
        }
        result.extra = left.count
        if verbose { for item in left { print("  extra", item.day.rawValue, item.period, item.span, item.subject.debugDescription) } }
        return result
    }

    /// A binary PPM ("P6 w h 255" + RGB bytes).
    private static func ppm(_ url: URL) throws -> ImportPixels {
        let data = [UInt8](try Data(contentsOf: url))
        var fields: [Int] = [], index = 2
        while fields.count < 3 {
            while data[index] <= 32 { index += 1 }
            var value = 0
            while data[index] > 32 { value = value * 10 + Int(data[index] - 48); index += 1 }
            fields.append(value)
        }
        return try #require(ImportPixels(width: fields[0], height: fields[1], rgb: Array(data[(index + 1)...])))
    }

    @Test func realOCR() throws {
        let truth = try JSONDecoder().decode([String: [TruthLesson]].self, from: Data(contentsOf: Self.directory.appending(path: "truth.json")))
        let debug = ProcessInfo.processInfo.environment["IMPORT_EVAL_DEBUG"]
        var total = Score()
        for name in truth.keys.sorted() {
            var table = try JSONDecoder().decode(RecognizedTable.self, from: Data(contentsOf: Self.directory.appending(path: "ocr/\(name).json")))
            // IMPORT_EVAL_PPM=<dir> (scripts/import-images.py --ppm <dir>): find the cells again, to work on CellRegions.
            if let dir = ProcessInfo.processInfo.environment["IMPORT_EVAL_PPM"] {
                table = CellRegions.attach(to: table, pixels: try Self.ppm(URL(fileURLWithPath: dir).appending(path: "\(name).ppm")))
            }
            // Names are "sk-…" or "blind-ro-…": the picture's language, as the app's language would be.
            let language = name.split(separator: "-").first { $0.count == 2 }.map(String.init)
            let candidate = TimetableImportParser.parse(table, options: ImportParserOptions(language: language))
            if debug == name { print("PERIODS", candidate.periods.map { "\($0.number) \($0.start.isoString)-\($0.end.isoString)" }) }
            if debug == name { for cell in table.gridCells { print("CELL r\(cell.row) c\(cell.column) \(cell.rowSpan)x\(cell.columnSpan) \(cell.text.debugDescription)") } }
            let score = Self.score(candidate, truth[name]!, name: name, verbose: debug == name || debug == "all")
            print(name.padding(toLength: 26, withPad: " ", startingAt: 0), "truth \(score.truth) slot \(score.slot) all-correct \(score.correct) subject \(score.subject)",
                  "room \(score.room) teacher \(score.teacher) extra \(score.extra)", candidate.notices.map(\.rawValue))
            total += score
        }
        print("TOTAL", total)
        // Measured 2026-12-25: 417 of 417 slots, 405 fully right, nothing invented (docs/eval/IMPORT_EVAL.md).
        #expect(total.slot * 100 >= total.truth * 97)
        #expect(total.correct * 100 >= total.truth * 93)
        #expect(total.extra <= 3)
    }
}

struct CellRegionsTests {
    /// White paper with black lines: a header row of three cells over one merged cell; `lean` shears it.
    private func page(lean: Double) -> ImportPixels {
        let w = 400, h = 300
        var rgb = [UInt8](repeating: 255, count: w * h * 3)
        func dot(_ x: Double, _ y: Double) {
            let px = Int(x), py = Int(y + lean * x)
            for (dx, dy) in [(0, 0), (1, 0), (0, 1), (1, 1)] where px + dx < w && py + dy < h {
                for c in 0..<3 { rgb[((py + dy) * w + px + dx) * 3 + c] = 0 }
            }
        }
        for x in stride(from: 40.0, through: 340, by: 0.5) { for y in [40.0, 100, 160, 220] { dot(x, y) } }
        for y in stride(from: 40.0, through: 220, by: 0.5) {
            for x in [40.0, 140, 240, 340] where !((160...220).contains(y) && x == 240) { dot(x, y) }
        }
        return ImportPixels(width: w, height: h, rgb: rgb)!
    }

    private func line(_ text: String, _ x: Double, _ y: Double, lean: Double) -> RecognizedLine {
        RecognizedLine(text: text, box: NormalizedRect(x: (x - 10) / 400, y: (y + lean * x - 6) / 300, width: 20 / 400, height: 12 / 300))
    }

    @Test(arguments: [0, 0.12])
    func mergedCellsKeepTheirSpan(lean: Double) throws {
        let texts = [("Po", 90.0, 70.0), ("Ut", 190, 70), ("St", 290, 70), ("a", 90, 130), ("b", 190, 130), ("c", 290, 130), ("d", 90, 190), ("ee", 290, 190)]
        let table = CellRegions.attach(to: RecognizedTable(lines: texts.map { line($0.0, $0.1, $0.2, lean: lean) }), pixels: page(lean: lean))
        #expect(table.lines.allSatisfy { $0.cell != nil })
        let grid = Dictionary(uniqueKeysWithValues: table.gridCells.map { ($0.text, [$0.row, $0.column, $0.columnSpan]) })
        #expect(grid == ["Po": [0, 0, 1], "Ut": [0, 1, 1], "St": [0, 2, 1], "a": [1, 0, 1], "b": [1, 1, 1], "c": [1, 2, 1], "d": [2, 0, 1], "ee": [2, 1, 2]])
    }

    @Test func badPixelsAreRefused() {
        #expect(ImportPixels(width: 10, height: 10, rgb: []) == nil)
        #expect(ImportPixels(width: 1, height: 1, rgb: [0, 0, 0]) == nil)
        #expect(ImportPixels(width: .max, height: 2, rgb: []) == nil)
    }

    @Test func tilesReplaceThePageButNotWithCutText() {
        func line(_ text: String, _ x: Double, _ width: Double, _ confidence: Double = 0.5) -> RecognizedLine {
            RecognizedLine(text: text, box: NormalizedRect(x: x, y: 0.2, width: width, height: 0.04), confidence: confidence)
        }
        let page = [line("181", 0.1, 0.05), line("Pol\u{E1}k", 0.44, 0.1)]
        let left = NormalizedRect(x: 0, y: 0, width: 0.55, height: 1), right = NormalizedRect(x: 0.45, y: 0, width: 0.55, height: 1)
        let merged = OCRTiles.merge(page: page, tiles: [(left, [line("1S1", 0.1 / 0.55, 0.05 / 0.55, 0.9)]), (right, [line("ol\u{E1}k", 0.02, 0.15, 1)])])
        #expect(Set(merged.map(\.text)) == ["1S1", "Pol\u{E1}k"])
    }

    @Test func calendarWeekKeepsOverlappingTimes() throws {
        func line(_ text: String, _ x: Double, _ y: Double, cell: NormalizedRect? = nil) -> RecognizedLine {
            RecognizedLine(text: text, box: NormalizedRect(x: x - 0.05, y: y - 0.01, width: 0.1, height: 0.02), cell: cell)
        }
        // 8:00 at y 0.2, one hour is 0.1 high; Tuesday's block has no printed time.
        let hours = (0..<6).map { line("\(8 + $0):00", 0.05, 0.2 + 0.1 * Double($0)) }
        let table = RecognizedTable(lines: hours + [
            line("Monday", 0.3, 0.1), line("Tuesday", 0.6, 0.1),
            line("Algebra", 0.3, 0.22, cell: NormalizedRect(x: 0.2, y: 0.2, width: 0.2, height: 0.15)), line("8:00 - 9:30", 0.3, 0.25, cell: NormalizedRect(x: 0.2, y: 0.2, width: 0.2, height: 0.15)),
            line("Physics", 0.6, 0.32, cell: NormalizedRect(x: 0.5, y: 0.3, width: 0.2, height: 0.2)),
        ])
        let candidate = TimetableImportParser.parse(table)
        #expect(candidate.isTimed)
        #expect(candidate.lessons.map { "\($0.day.rawValue) \($0.times!.start.isoString)-\($0.times!.end.isoString) \($0.subject)" }
                == ["1 08:00-09:30 Algebra", "2 09:00-11:00 Physics"])
        let payload = try ImportPayloadBuilder.payload(from: candidate, name: "Week", bellScheduleName: "Bells")
        #expect(payload.bellSchedules.isEmpty)
        #expect(payload.lessons.map(\.slot) == candidate.lessons.map { .time(start: $0.times!.start, end: $0.times!.end) })
    }

    private func calendar(_ days: [String], block: (Int) -> [String]) -> RecognizedTable {
        let step = 0.9 / Double(days.count)
        return RecognizedTable(lines: days.enumerated().flatMap { index, day in
            let x = 0.1 + step * Double(index), cell = NormalizedRect(x: x, y: 0.2, width: step * 0.9, height: 0.2)
            return [RecognizedLine(text: day, box: NormalizedRect(x: x, y: 0.05, width: step * 0.6, height: 0.02))]
                + block(index).enumerated().map { row, text in
                    RecognizedLine(text: text, box: NormalizedRect(x: x + 0.005, y: 0.21 + 0.03 * Double(row), width: step * 0.7, height: 0.02), cell: cell)
                }
        })
    }

    @Test func calendarMayStartOnSunday() {
        let days = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"]
        let candidate = TimetableImportParser.parse(calendar(days) { ["Topic\($0)", "\(8 + $0 % 3):15 - \(9 + $0 % 3):30"] })
        #expect(candidate.days == [.sunday, .monday, .tuesday, .wednesday, .thursday, .friday, .saturday])
        #expect(candidate.isTimed && candidate.weekCycleLength == nil && candidate.notices.isEmpty)
        #expect(candidate.lessons.first { $0.subject == "Topic2" }.map { [$0.day.rawValue, $0.times!.start.minuteOfDay] } == [2, 10 * 60 + 15])
    }

    @Test func roomBeforeATeacherCodeIsNotATime() {
        let candidate = TimetableImportParser.parse(calendar(["Mon", "Tue"]) { [["Fyzika", "8:00 - 9:30", "B302", "Pm"], ["Dejepis", "8:00 - 9:30", "302 Am"]][$0] })
        #expect(candidate.lessons.first.map { [$0.room, $0.teacher] } == ["B302", "Pm"])
        #expect(candidate.lessons.last?.notes == "302 Am") // unclear, but kept
        #expect(ImportBellInference.times(in: "B302 Pm").isEmpty && ImportBellInference.times(in: "302 AM").isEmpty)
        #expect(ImportBellInference.times(in: "1 PM").map(\.minuteOfDay) == [13 * 60])
    }

    @Test(.timeLimit(.minutes(1))) func hostileLinesNeitherTrapNorHang() {
        let odd = [NormalizedRect(x: 1e300, y: 1e300, width: 1e300, height: 1e300), NormalizedRect(x: .nan, y: 0, width: .infinity, height: 0), NormalizedRect(x: 0.5, y: 0.5, width: 0, height: 0)]
        var table = calendar(["Mon", "Tue"]) { _ in ["A", "B"] }
        table.lines += (0..<4).map { RecognizedLine(text: "\(8 + $0):00", box: NormalizedRect(x: 0, y: 0.2 + 1e-9 * Double($0), width: 0.01, height: 0.01)) }
        for box in odd {
            var broken = table
            for index in broken.lines.indices where index % 2 == 0 { broken.lines[index].cell = box; broken.lines[index].flat = box }
            broken.lines.append(RecognizedLine(text: "X", box: box, cell: box))
            broken.blankCells = odd
            _ = TimetableImportParser.parse(broken)
        }
        _ = TimetableImportParser.parse(RecognizedTable(lines: (0..<4000).map {
            RecognizedLine(text: ["Mon", "Tue", "Wed"][$0 % 3], box: NormalizedRect(x: Double($0 % 60) / 60, y: Double($0 / 60) / 70, width: 0.01, height: 0.01))
        }))
    }
}

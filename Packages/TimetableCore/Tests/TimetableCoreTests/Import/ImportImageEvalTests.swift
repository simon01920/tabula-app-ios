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
            let candidate = TimetableImportParser.parse(table)
            if debug == name { for cell in table.gridCells { print("CELL r\(cell.row) c\(cell.column) \(cell.rowSpan)x\(cell.columnSpan) \(cell.text.debugDescription)") } }
            let score = Self.score(candidate, truth[name]!, name: name, verbose: debug == name || debug == "all")
            print(name.padding(toLength: 26, withPad: " ", startingAt: 0), "truth \(score.truth) slot \(score.slot) all-correct \(score.correct) subject \(score.subject)",
                  "room \(score.room) teacher \(score.teacher) extra \(score.extra)", candidate.notices.map(\.rawValue))
            total += score
        }
        print("TOTAL", total)
    }
}

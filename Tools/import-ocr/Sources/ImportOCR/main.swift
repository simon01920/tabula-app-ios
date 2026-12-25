// ImportOCR <pictures dir> <output dir>: per picture, `<name>.json` is the RecognizedTable the app would parse and
// `<name>.raw.json` is everything Vision saw (all tables, all lines per OCR setting), for working on the parser offline.
import Foundation
import FoundationModels
import ImageIO
import TimetableCore
import Vision

struct RawLine: Codable { var text: String; var box: [Double]; var confidence: Double }
struct RawTable: Codable { var rows: Int; var cells: [RecognizedCell] }
struct Raw: Codable {
    var width: Int, height: Int
    var tables: [RawTable] = []
    var documentLines: [RawLine] = []
    var textLines: [String: [RawLine]] = [:]
    var seconds: [String: Double] = [:]
}

func box(_ r: Vision.NormalizedRect) -> [Double] {
    [r.origin.x, 1 - r.origin.y - r.height, r.width, r.height].map { (Double($0) * 1e5).rounded() / 1e5 }
}
func raw(_ line: RecognizedTextObservation) -> RawLine? {
    line.topCandidates(1).first.map { RawLine(text: $0.string, box: box(line.boundingBox), confidence: Double($0.confidence)) }
}

let arguments = CommandLine.arguments
let input = URL(fileURLWithPath: arguments[1]), output = URL(fileURLWithPath: arguments[2])
try FileManager.default.createDirectory(at: output, withIntermediateDirectories: true)
let encoder = JSONEncoder()
encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]

print("documents languages:", RecognizeDocumentsRequest().supportedRecognitionLanguages.map(\.minimalIdentifier).joined(separator: " "))
print("text languages:", RecognizeTextRequest().supportedRecognitionLanguages.map(\.minimalIdentifier).joined(separator: " "))
print("foundation model:", SystemLanguageModel.default.availability, "languages:",
      SystemLanguageModel.default.supportedLanguages.map(\.minimalIdentifier).sorted().joined(separator: " "))

for url in try FileManager.default.contentsOfDirectory(at: input, includingPropertiesForKeys: nil).sorted(by: { $0.path < $1.path })
where url.pathExtension == "jpg" {
    let name = url.deletingPathExtension().lastPathComponent
    guard let source = CGImageSourceCreateWithURL(url as CFURL, nil), let image = CGImageSourceCreateImageAtIndex(source, 0, nil) else { continue }
    var result = Raw(width: image.width, height: image.height)
    let clock = ContinuousClock()
    func timed<T>(_ key: String, _ work: () async throws -> T) async rethrows -> T {
        let start = clock.now
        let value = try await work()
        let spent = clock.now - start
        result.seconds[key] = Double(spent.components.seconds) + Double(spent.components.attoseconds) / 1e18
        return value
    }
    do {
        let table = try await timed("app") { try await VisionTableReader.read(image) }
        try encoder.encode(table).write(to: output.appending(path: "\(name).json"))
        let documents = try await RecognizeDocumentsRequest().perform(on: image, orientation: .up)
        for document in documents {
            result.documentLines += document.document.text.lines.compactMap(raw)
            for table in document.document.tables {
                result.tables.append(RawTable(rows: table.rows.count, cells: table.rows.joined().map { cell in
                    let b = box(cell.content.boundingRegion.boundingBox)
                    return RecognizedCell(text: cell.content.text.transcript, row: cell.rowRange.lowerBound, column: cell.columnRange.lowerBound,
                                          rowSpan: cell.rowRange.count, columnSpan: cell.columnRange.count,
                                          box: .init(x: b[0], y: b[1], width: b[2], height: b[3]))
                }))
            }
        }
        for correction in [false, true] {
            var request = RecognizeTextRequest()
            request.recognitionLevel = .accurate
            request.usesLanguageCorrection = correction
            request.automaticallyDetectsLanguage = true
            let lines = try await timed("text-\(correction)") { try await request.perform(on: image, orientation: .up) }
            result.textLines["correction-\(correction)"] = lines.compactMap(raw)
        }
        print(name, "tables:", result.tables.map { "\($0.rows)x\($0.cells.count)" }, "document lines:", result.documentLines.count,
              "text lines:", result.textLines.values.map(\.count), result.seconds)
    } catch {
        print(name, "FAILED", error)
    }
    try encoder.encode(result).write(to: output.appending(path: "\(name).raw.json"))
}

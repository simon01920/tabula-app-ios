// The Vision adapter of the photo import (AI_IMPORT pipeline steps 1–2): one upright picture in, one `RecognizedTable`
// (TimetableCore) out. Runs off the main actor (`@concurrent`).
//   1. `RecognizeTextRequest` (accurate; language correction off so room numbers stay as printed) → text lines,
//      once over the page and once per quarter (`OCRTiles`: small codes need the zoom).
//   2. `CellRegions` (TimetableCore) finds the cell around every line in the pixels.
// Vision's own tables (`RecognizeDocumentsRequest`) are not used: measured on real pictures they ignore merged cells and
// join neighbours (docs/eval/IMPORT_EVAL.md). Also compiled by Tools/import-ocr on macOS CI, so no UIKit here.
// APIs: RecognizeTextRequest .recognitionLevel, .usesLanguageCorrection, .perform(on: CGImage, orientation:) →
// [RecognizedTextObservation] .topCandidates(_:), .boundingBox (NormalizedRect, lower-left origin), .topLeft / .topRight
// (corners in reading direction), .recognitionLanguages.
import CoreGraphics
import Foundation
import TimetableCore
import Vision

enum VisionTableReader {
    enum Failure: Error { case nothingFound }

    /// Reads `image`. Throws `CancellationError` when the task is cancelled on the way.
    @concurrent
    static func read(_ image: CGImage) async throws -> RecognizedTable {
        let page = try await lines(in: image)
        var tiles: [(area: TimetableCore.NormalizedRect, lines: [RecognizedLine])] = []
        for area in OCRTiles.quarters {
            let width = Double(image.width), height = Double(image.height)
            let rect = CGRect(x: area.x * width, y: area.y * height, width: area.width * width, height: area.height * height)
            // A quarter that cannot be read is no reason to lose the page.
            guard let tile = image.cropping(to: rect), let read = try? await lines(in: tile) else { continue }
            tiles.append((area, read.lines))
        }
        try Task.checkCancellation()
        let lines = OCRTiles.merge(page: page.lines, tiles: tiles)
        guard !lines.isEmpty else { throw Failure.nothingFound }
        let table = RecognizedTable(pageWidth: Double(image.width), pageHeight: Double(image.height), languages: page.languages, lines: lines)
        guard let pixels = pixels(of: image) else { return table }
        return CellRegions.attach(to: table, pixels: pixels)
    }

    /// The text lines of one picture, boxes in its own 0…1 coordinates.
    private static func lines(in image: CGImage) async throws -> (lines: [RecognizedLine], languages: [String]) {
        var request = RecognizeTextRequest()
        request.recognitionLevel = .accurate
        request.usesLanguageCorrection = false
        let observations = try await request.perform(on: image, orientation: .up)
        try Task.checkCancellation()
        let lines = observations.compactMap { observation -> RecognizedLine? in
            // Vision sometimes reads a crop upside down ("History" → "AIOSIH"): such a line runs right to left.
            let run = (x: observation.topRight.x - observation.topLeft.x, y: observation.topRight.y - observation.topLeft.y)
            guard run.x > -abs(run.y), let best = observation.topCandidates(1).first, !best.string.isEmpty else { return nil }
            return RecognizedLine(text: best.string, box: topLeft(observation.boundingBox), confidence: Double(best.confidence))
        }
        return (lines, languages(observations))
    }

    /// The picture at `CellRegions.workingSide` as RGB bytes.
    private static func pixels(of image: CGImage) -> ImportPixels? {
        let scale = min(1, Double(CellRegions.workingSide) / Double(max(image.width, image.height)))
        let width = Int((Double(image.width) * scale).rounded()), height = Int((Double(image.height) * scale).rounded())
        guard width > 0, height > 0,
              let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
                                      space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)
        else { return nil }
        context.interpolationQuality = .high
        context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        guard let data = context.data else { return nil }
        let bytes = data.bindMemory(to: UInt8.self, capacity: width * height * 4)
        var rgb = [UInt8](repeating: 0, count: width * height * 3)
        for index in 0..<(width * height) { for channel in 0..<3 { rgb[index * 3 + channel] = bytes[index * 4 + channel] } }
        return ImportPixels(width: width, height: height, rgb: rgb)
    }

    /// Vision's lower-left normalised rectangle as TimetableCore's top-left one.
    private static func topLeft(_ rect: Vision.NormalizedRect) -> TimetableCore.NormalizedRect {
        TimetableCore.NormalizedRect(x: Double(rect.origin.x), y: Double(1 - rect.origin.y - rect.height),
                                     width: Double(rect.width), height: Double(rect.height))
    }

    /// The languages Vision recognised in, BCP-47, most frequent first.
    private static func languages(_ lines: [RecognizedTextObservation]) -> [String] {
        var counts: [String: Int] = [:]
        for line in lines { for language in line.recognitionLanguages { counts[language.minimalIdentifier, default: 0] += 1 } }
        return counts.sorted { ($0.value, $1.key) > ($1.value, $0.key) }.map(\.key)
    }
}

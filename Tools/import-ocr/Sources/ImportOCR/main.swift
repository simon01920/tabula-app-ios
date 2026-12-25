// ImportOCR <pictures dir> <output dir>: `<name>.json` is the RecognizedTable the app would parse;
// `<name>.<variant>.txt` lists what other OCR settings read (experiments, printed one line per text).
import CoreGraphics
import Foundation
import ImageIO
import TimetableCore
import Vision

let input = URL(fileURLWithPath: CommandLine.arguments[1]), output = URL(fileURLWithPath: CommandLine.arguments[2])
try FileManager.default.createDirectory(at: output, withIntermediateDirectories: true)
let encoder = JSONEncoder()
encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
let clock = ContinuousClock()

func scaled(_ image: CGImage, _ factor: Double) -> CGImage {
    let width = Int(Double(image.width) * factor), height = Int(Double(image.height) * factor)
    let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
                            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    context.interpolationQuality = .high
    context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
    return context.makeImage()!
}

func texts(_ image: CGImage, _ regions: [CGRect] = [CGRect(x: 0, y: 0, width: 1, height: 1)]) async throws -> [String] {
    var result: [String] = []
    for region in regions {
        var request = RecognizeTextRequest()
        request.recognitionLevel = .accurate
        request.usesLanguageCorrection = false
        request.regionOfInterest = Vision.NormalizedRect(normalizedRect: region)
        result += try await request.perform(on: image, orientation: .up).compactMap { $0.topCandidates(1).first?.string }
    }
    return result
}

for url in try FileManager.default.contentsOfDirectory(at: input, includingPropertiesForKeys: nil).sorted(by: { $0.path < $1.path })
where url.pathExtension == "jpg" {
    let name = url.deletingPathExtension().lastPathComponent
    guard let source = CGImageSourceCreateWithURL(url as CFURL, nil), let image = CGImageSourceCreateImageAtIndex(source, 0, nil) else { continue }
    do {
        var start = clock.now
        let table = try await VisionTableReader.read(image)
        print(name, "lines:", table.lines.count, "in cells:", table.lines.count { $0.cell != nil }, "blank:", table.blankCells.count, clock.now - start)
        try encoder.encode(table).write(to: output.appending(path: "\(name).json"))
        guard name.hasSuffix("photo") else { continue }
        let quarters = [(0.0, 0.0), (0.45, 0), (0, 0.45), (0.45, 0.45)].map { CGRect(x: $0.0, y: $0.1, width: 0.55, height: 0.55) }
        let ninths = (0..<9).map { CGRect(x: Double($0 % 3) * 0.32, y: Double($0 / 3) * 0.32, width: 0.36, height: 0.36) }
        let variants: [(String, CGImage, [CGRect])] = [("x2", scaled(image, 2), [CGRect(x: 0, y: 0, width: 1, height: 1)]), ("quarters", image, quarters),
                                                       ("ninths", image, ninths), ("x2-quarters", scaled(image, 2), quarters), ("x2-ninths", scaled(image, 2), ninths)]
        for (key, picture, regions) in variants {
            start = clock.now
            let lines = try await texts(picture, regions)
            print(name, key, lines.count, clock.now - start)
            try lines.joined(separator: "\n").write(to: output.appending(path: "\(name).\(key).txt"), atomically: true, encoding: .utf8)
        }
    } catch {
        print(name, "FAILED", error)
    }
}

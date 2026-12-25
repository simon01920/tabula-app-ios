// ImportOCR <pictures dir> <output dir>: `<name>.json` is the RecognizedTable the app would parse.
import Foundation
import ImageIO
import TimetableCore

let input = URL(fileURLWithPath: CommandLine.arguments[1]), output = URL(fileURLWithPath: CommandLine.arguments[2])
try FileManager.default.createDirectory(at: output, withIntermediateDirectories: true)
let encoder = JSONEncoder()
encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
let clock = ContinuousClock()

for url in try FileManager.default.contentsOfDirectory(at: input, includingPropertiesForKeys: nil).sorted(by: { $0.path < $1.path })
where url.pathExtension == "jpg" {
    let name = url.deletingPathExtension().lastPathComponent
    guard let source = CGImageSourceCreateWithURL(url as CFURL, nil), let image = CGImageSourceCreateImageAtIndex(source, 0, nil) else { continue }
    do {
        let start = clock.now
        let table = try await VisionTableReader.read(image)
        print(name, "lines:", table.lines.count, "in cells:", table.lines.count { $0.cell != nil }, "blank:", table.blankCells.count, clock.now - start)
        try encoder.encode(table).write(to: output.appending(path: "\(name).json"))
    } catch {
        print(name, "FAILED", error)
    }
}

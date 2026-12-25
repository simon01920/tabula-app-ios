import Foundation

/// Reading a page in overlapping quarters as well as whole: OCR shrinks a large picture, and small room and teacher
/// codes get lost (measured: 81 → 96 of 102 texts right on a dense photo).
public enum OCRTiles {
    /// The quarters, in page coordinates; they overlap by a tenth so most text is whole in one of them.
    public static let quarters = [(0.0, 0.0), (0.45, 0), (0, 0.45), (0.45, 0.45)].map {
        NormalizedRect(x: $0.0, y: $0.1, width: 0.55, height: 0.55)
    }

    /// One set of lines from the whole-page pass and the passes over `tiles` (boxes relative to their tile). Tile lines
    /// win, except those cut by an inner tile edge; of two readings of one text the more confident stays.
    public static func merge(page: [RecognizedLine], tiles: [(area: NormalizedRect, lines: [RecognizedLine])]) -> [RecognizedLine] {
        var kept: [RecognizedLine] = []
        for (area, lines) in tiles {
            for var line in lines {
                let b = line.box
                let isCut = (b.minX < 0.01 && area.minX > 0) || (b.maxX > 0.99 && area.maxX < 1)
                    || (b.minY < 0.01 && area.minY > 0) || (b.maxY > 0.99 && area.maxY < 1)
                guard !isCut else { continue }
                line.box = NormalizedRect(x: area.x + b.x * area.width, y: area.y + b.y * area.height,
                                          width: b.width * area.width, height: b.height * area.height)
                if let index = kept.firstIndex(where: { overlap($0.box, line.box) > 0.5 * min(size($0.box), size(line.box)) }) {
                    if kept[index].confidence < line.confidence { kept[index] = line }
                } else {
                    kept.append(line)
                }
            }
        }
        return kept + page.filter { line in
            kept.reduce(0) { $0 + overlap($1.box, line.box) } < 0.5 * size(line.box)
        }
    }

    private static func size(_ r: NormalizedRect) -> Double { r.width * r.height }

    private static func overlap(_ a: NormalizedRect, _ b: NormalizedRect) -> Double {
        max(0, min(a.maxX, b.maxX) - max(a.minX, b.minX)) * max(0, min(a.maxY, b.maxY) - max(a.minY, b.minY))
    }
}

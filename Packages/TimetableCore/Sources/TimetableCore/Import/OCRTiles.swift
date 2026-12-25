import Foundation

/// Reading a page in overlapping quarters as well as whole: OCR shrinks a large picture, and small room and teacher
/// codes get lost (measured: 81 → 96 of 102 texts right on a dense photo).
public enum OCRTiles {
    /// The quarters, in page coordinates; they overlap by a tenth so most text is whole in one of them.
    public static let quarters = [(0.0, 0.0), (0.45, 0), (0, 0.45), (0.45, 0.45)].map {
        NormalizedRect(x: $0.0, y: $0.1, width: 0.55, height: 0.55)
    }

    /// One set of lines from the whole-page pass and the passes over `tiles` (boxes relative to their tile). Tile lines
    /// win, except those an inner tile edge cuts; of two readings of one text the more confident stays.
    public static func merge(page: [RecognizedLine], tiles: [(area: NormalizedRect, lines: [RecognizedLine])]) -> [RecognizedLine] {
        var kept: [RecognizedLine] = []
        for (area, lines) in tiles {
            // The part of the tile away from its inner edges.
            let x0 = area.minX > 0 ? 0.01 : -1, x1 = area.maxX < 1 ? 0.99 : 2, y0 = area.minY > 0 ? 0.01 : -1, y1 = area.maxY < 1 ? 0.99 : 2
            for var line in lines {
                let b = line.box
                guard b.minX > x0, b.maxX < x1, b.minY > y0, b.maxY < y1 else { continue }
                line.box = NormalizedRect(x: area.x + b.x * area.width, y: area.y + b.y * area.height,
                                          width: b.width * area.width, height: b.height * area.height)
                // "olák": the page has the whole word, reaching over the tile's edge.
                let isPart = page.contains { whole in
                    same(whole.box, line.box) && ((area.minX > 0 && whole.box.minX < area.minX) || (area.maxX < 1 && whole.box.maxX > area.maxX))
                }
                guard !isPart else { continue }
                if let index = kept.firstIndex(where: { same($0.box, line.box) }) {
                    if kept[index].confidence < line.confidence { kept[index] = line }
                } else {
                    kept.append(line)
                }
            }
        }
        return kept + page.filter { line in !kept.contains { same($0.box, line.box) } }
    }

    /// Two boxes around the same text: they share half of the smaller one.
    private static func same(_ a: NormalizedRect, _ b: NormalizedRect) -> Bool { overlap(a, b) > 0.5 * min(size(a), size(b)) }

    private static func size(_ r: NormalizedRect) -> Double { r.width * r.height }

    private static func overlap(_ a: NormalizedRect, _ b: NormalizedRect) -> Double {
        max(0, min(a.maxX, b.maxX) - max(a.minX, b.minX)) * max(0, min(a.maxY, b.maxY) - max(a.minY, b.minY))
    }
}

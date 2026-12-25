import Foundation

/// Rebuilds the table from the cells `CellRegions` found: the cell edges are the row and column boundaries, so a merged
/// cell covers as many rows and columns as it does on paper.
enum CellGrid {
    /// The grid cells, or `nil` when the lines are not laid out as a bordered table.
    static func cells(from lines: [RecognizedLine], blanks: [NormalizedRect]) -> [RecognizedCell]? {
        let bounded = lines.filter { $0.cell != nil }
        let rects = Array(Set(bounded.map { $0.cell! })) + blanks
        guard rects.count >= 6, Double(bounded.count) >= 0.6 * Double(lines.count) else { return nil }
        let columns = boundaries(rects.map { ($0.minX, $0.maxX) }), rows = boundaries(rects.map { ($0.minY, $0.maxY) })
        guard columns.count > 2, rows.count > 2 else { return nil }

        struct Slot: Hashable { var row, column, rowSpan, columnSpan: Int }
        var slots: [Slot: [RecognizedLine]] = [:]
        for (rect, lines) in Dictionary(grouping: bounded, by: { $0.cell! }) {
            let (column, columnSpan) = place(rect.minX, rect.maxX, columns), (row, rowSpan) = place(rect.minY, rect.maxY, rows)
            slots[Slot(row: row, column: column, rowSpan: rowSpan, columnSpan: columnSpan), default: []] += lines
        }
        // Text without a cell of its own: inside the table a cell whose border was missed; around it only when the days
        // stand there (cards on open paper), else it is a title.
        let outside = !bounded.contains { !ImportVocabulary.days(in: $0.text).isEmpty }
        for line in lines where line.cell == nil {
            let box = line.flat ?? line.box
            let row = index(box.midY, rows), column = index(box.midX, columns)
            let isInside = (0..<rows.count - 1).contains(row) && (0..<columns.count - 1).contains(column)
            guard isInside || outside, row < rows.count - 1, column < columns.count - 1 else { continue }
            let slot = slots.keys.sorted { ($0.row, $0.column, $0.rowSpan, $0.columnSpan) < ($1.row, $1.column, $1.rowSpan, $1.columnSpan) }.first { ($0.row..<$0.row + $0.rowSpan).contains(row) && ($0.column..<$0.column + $0.columnSpan).contains(column) }
            slots[slot ?? Slot(row: row, column: column, rowSpan: 1, columnSpan: 1), default: []].append(line)
        }
        let shift = outside ? 1 : 0
        return slots.map { slot, lines in
            let ordered = reading(lines)
            return RecognizedCell(text: ordered.map(\.text).joined(separator: "\n"), row: slot.row + shift, column: slot.column + shift,
                                  rowSpan: slot.rowSpan, columnSpan: slot.columnSpan,
                                  box: ordered.dropFirst().reduce(ordered[0].box) { $0.union($1.box) }, confidence: ordered.map(\.confidence).min() ?? 1)
        }.sorted { ($0.row, $0.column, $0.rowSpan, $0.columnSpan, $0.text) < ($1.row, $1.column, $1.rowSpan, $1.columnSpan, $1.text) }
    }

    /// The interval of `boundaries` that holds `value`; -1 before the first.
    private static func index(_ value: Double, _ boundaries: [Double]) -> Int { (boundaries.lastIndex { $0 <= value } ?? -1) }

    /// The lines of one cell from top to bottom, but a large subject comes before the small codes printed above it ("204" in
    /// the corner over "M").
    static func reading(_ lines: [RecognizedLine]) -> [RecognizedLine] {
        let ordered = lines.sorted { ($0.box.midY, $0.box.minX) < ($1.box.midY, $1.box.minX) }
        guard let subject = ordered.indices.max(by: { ordered[$0].box.height < ordered[$1].box.height }),
              ordered[subject].text.contains(where: \.isLetter),
              ordered[..<subject].allSatisfy({ $0.text.count <= 4 && $0.box.height * 1.15 < ordered[subject].box.height }) else { return ordered }
        return [ordered[subject]] + ordered[..<subject] + ordered[(subject + 1)...]
    }

    /// Edges closer than a fraction of a cell are one boundary.
    private static func boundaries(_ extents: [(Double, Double)]) -> [Double] {
        let sizes = extents.map { $0.1 - $0.0 }.sorted()
        let tolerance = min(0.3 * sizes[sizes.count / 2], 0.6 * sizes[sizes.count / 20])
        var clusters: [(sum: Double, count: Int)] = []
        for edge in extents.flatMap({ [$0.0, $0.1] }).sorted() {
            if let last = clusters.last, edge - last.sum / Double(last.count) <= tolerance {
                clusters[clusters.count - 1] = (last.sum + edge, last.count + 1)
            } else {
                clusters.append((edge, 1))
            }
        }
        // Text can cut a small cell in two; an edge only one cell has, inside the table, is no boundary.
        return clusters.indices.filter { clusters[$0].count > 1 || $0 == 0 || $0 == clusters.count - 1 }
            .map { clusters[$0].sum / Double(clusters[$0].count) }
    }

    private static func place(_ low: Double, _ high: Double, _ boundaries: [Double]) -> (Int, Int) {
        func nearest(_ value: Double) -> Int { boundaries.indices.min { abs(boundaries[$0] - value) < abs(boundaries[$1] - value) }! }
        let first = min(nearest(low), boundaries.count - 2)
        return (first, max(1, nearest(high) - first))
    }
}

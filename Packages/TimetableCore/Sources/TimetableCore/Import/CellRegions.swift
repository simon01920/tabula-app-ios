import Foundation

/// An 8-bit RGB picture, rows top to bottom, 3 bytes per pixel.
public struct ImportPixels: Sendable {
    public let width: Int
    public let height: Int
    public let rgb: [UInt8]

    /// `nil` unless `rgb` holds exactly `width × height × 3` bytes.
    public init?(width: Int, height: Int, rgb: [UInt8]) {
        guard width > 2, height > 2, width <= 8192, height <= 8192, rgb.count == width * height * 3 else { return nil }
        self.width = width
        self.height = height
        self.rgb = rgb
    }
}

/// Finds the table cell (or calendar block) around every OCR line from the picture itself.
///
/// Vision reads the text well, but its table ignores merged cells and glues neighbours together
/// (docs/eval/IMPORT_EVAL.md), so the structure comes from here: borders and colour changes are strong gradients;
/// the pixels between them form connected regions; the region around a line of text is its cell. When the cells
/// fill a four-sided shape (a photographed page) their corners are mapped to an upright rectangle.
public enum CellRegions {
    /// Long side the picture should be scaled to before calling `attach` (bigger is only slower).
    public static let workingSide = 1600

    /// `table` with `cell` set on every line that sits in a bounded cell, and `blankCells`.
    public static func attach(to table: RecognizedTable, pixels: ImportPixels) -> RecognizedTable {
        var table = table
        let (labels, regions) = segment(pixels)
        table.lines = table.lines.flatMap { split($0) { owner(of: $0, labels: labels, regions: regions, pixels: pixels) } }
        let owners = table.lines.map { owner(of: $0.box, labels: labels, regions: regions, pixels: pixels) }
        // The page around a table is a region too: it is not a cell when other cells with text lie inside it.
        let used = Set(owners.compactMap { $0 })
        let centres = used.map { (id: $0, point: regions[$0].centre) }
        let cells = used.filter { id in centres.count { $0.id != id && regions[id].contains($0.point) } == 0 }
        guard !cells.isEmpty else { return table }

        let widths = cells.map { regions[$0].width }.sorted(), heights = cells.map { regions[$0].height }.sorted()
        let width = widths[widths.count / 2], height = heights[heights.count / 2]
        let blanks = regions.indices.filter { id in
            let region = regions[id]
            return !used.contains(id) && region.isCell && (0.5...2.5).contains(region.width / width)
                && (0.4...6).contains(region.height / height) && !centres.contains { region.contains($0.point) }
        }
        let flat = Flattening((cells + blanks).map { regions[$0] })
        let size = (Double(pixels.width), Double(pixels.height))
        for (index, id) in owners.enumerated() {
            if let id, cells.contains(id) {
                table.lines[index].cell = flat.rect(regions[id], size)
            } else if flat.isTilted {
                table.lines[index].flat = flat.rect(table.lines[index].box, size)
            }
        }
        table.blankCells = blanks.map { flat.rect(regions[$0], size) }
        return table
    }

    /// OCR joins texts of neighbouring cells ("11:45 - 12:30 wf"): cuts such a line where its words change cell.
    private static func split(_ line: RecognizedLine, owner: (NormalizedRect) -> Int?) -> [RecognizedLine] {
        let words = line.text.split(separator: " ")
        guard words.count > 1 else { return [line] }
        let width = line.box.width / Double(line.text.count)
        let box = { (from: Substring, to: Substring) -> NormalizedRect in
            let start = line.text.distance(from: line.text.startIndex, to: from.startIndex), end = line.text.distance(from: line.text.startIndex, to: to.endIndex)
            return NormalizedRect(x: line.box.x + Double(start) * width, y: line.box.y, width: Double(end - start) * width, height: line.box.height)
        }
        let owners = words.map { owner(box($0, $0)) }
        guard Set(owners.compactMap { $0 }).count > 1, !owners.contains(nil) else { return [line] }
        var result: [RecognizedLine] = []
        var first = 0
        for index in words.indices where index + 1 == words.count || owners[index + 1] != owners[index] {
            result.append(RecognizedLine(text: words[first...index].joined(separator: " "), box: box(words[first], words[index]), confidence: line.confidence))
            first = index + 1
        }
        return result
    }

    // MARK: Regions

    private typealias Point = (x: Double, y: Double)

    /// A connected area without strong gradients, with its extreme corners.
    private struct Region {
        var area = 0
        var topLeft: Point = (.infinity, .infinity)
        var topRight: Point = (-.infinity, .infinity)
        var bottomRight: Point = (-.infinity, -.infinity)
        var bottomLeft: Point = (.infinity, -.infinity)
        var low: Point = (.infinity, .infinity)
        var high: Point = (-.infinity, -.infinity)

        mutating func add(_ x: Int, _ y: Int) {
            let p = (x: Double(x), y: Double(y))
            area += 1
            low = (min(low.x, p.x), min(low.y, p.y))
            high = (max(high.x, p.x), max(high.y, p.y))
            if p.x + p.y < topLeft.x + topLeft.y { topLeft = p }
            if p.x - p.y > topRight.x - topRight.y { topRight = p }
            if p.x + p.y > bottomRight.x + bottomRight.y { bottomRight = p }
            if p.x - p.y < bottomLeft.x - bottomLeft.y { bottomLeft = p }
        }

        var corners: [Point] { [topLeft, topRight, bottomRight, bottomLeft] }
        var width: Double { max(1, (topRight.x + bottomRight.x - topLeft.x - bottomLeft.x) / 2) }
        var height: Double { max(1, (bottomLeft.y + bottomRight.y - topLeft.y - topRight.y) / 2) }
        var centre: Point { (corners.map(\.x).reduce(0, +) / 4, corners.map(\.y).reduce(0, +) / 4) }
        var quadArea: Double { CellRegions.area(corners) }
        /// Cells fill their four corners (text and its outline take some of it); page margins and gaps do not.
        var isCell: Bool { area > 60 && Double(area) > 0.45 * quadArea }

        func contains(_ p: Point) -> Bool {
            let c = corners
            return (0..<4).allSatisfy { i in
                let a = c[i], b = c[(i + 1) % 4]
                return (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x) > 0
            }
        }
    }

    private static func area(_ c: [Point]) -> Double {
        abs((0..<c.count).reduce(0.0) { sum, i in
            let a = c[i], b = c[(i + 1) % c.count]
            return sum + a.x * b.y - b.x * a.y
        }) / 2
    }

    /// Labels every pixel with its region (-1 = border, edge or speck).
    private static func segment(_ pixels: ImportPixels) -> ([Int32], [Region]) {
        let w = pixels.width, h = pixels.height
        // 3×3 mean per channel: camera noise would otherwise look like borders.
        var smooth = [Int32](repeating: 0, count: w * h * 3)
        pixels.rgb.withUnsafeBufferPointer { rgb in
            for y in 0..<h {
                let rows = [max(0, y - 1), y, min(h - 1, y + 1)]
                for x in 0..<w {
                    let columns = (max(0, x - 1), x, min(w - 1, x + 1))
                    for c in 0..<3 {
                        var sum: Int32 = 0
                        for row in rows {
                            sum += Int32(rgb[(row * w + columns.0) * 3 + c]) + Int32(rgb[(row * w + columns.1) * 3 + c])
                                + Int32(rgb[(row * w + columns.2) * 3 + c])
                        }
                        smooth[(y * w + x) * 3 + c] = sum
                    }
                }
            }
        }
        var gradient = [Int32](repeating: 0, count: w * h)
        var histogram = [Int](repeating: 0, count: 4096)
        for y in 0..<h {
            for x in 0..<w {
                let left = (y * w + max(0, x - 1)) * 3, right = (y * w + min(w - 1, x + 1)) * 3
                let up = (max(0, y - 1) * w + x) * 3, down = (min(h - 1, y + 1) * w + x) * 3
                var dx: Int32 = 0, dy: Int32 = 0
                for c in 0..<3 {
                    dx += abs(smooth[right + c] - smooth[left + c])
                    dy += abs(smooth[down + c] - smooth[up + c])
                }
                let value = max(dx, dy) / 9 // back to 8-bit levels, summed over the channels
                gradient[y * w + x] = value
                histogram[min(4095, Int(value))] += 1
            }
        }
        // Most of a page is flat, so the median gradient is the noise level.
        var seen = 0
        let noise = histogram.firstIndex { count in seen += count; return seen * 2 > w * h } ?? 0
        let threshold = Int32(min(60, max(14, noise * 4)))

        var labels = [Int32](repeating: -1, count: w * h)
        var regions: [Region] = []
        var stack: [Int] = []
        for start in 0..<(w * h) where labels[start] == -1 && gradient[start] < threshold {
            let id = Int32(regions.count)
            var region = Region()
            labels[start] = id
            stack.append(start)
            while let index = stack.popLast() {
                let x = index % w, y = index / w
                region.add(x, y)
                if x > 0, labels[index - 1] == -1, gradient[index - 1] < threshold { labels[index - 1] = id; stack.append(index - 1) }
                if x < w - 1, labels[index + 1] == -1, gradient[index + 1] < threshold { labels[index + 1] = id; stack.append(index + 1) }
                if y > 0, labels[index - w] == -1, gradient[index - w] < threshold { labels[index - w] = id; stack.append(index - w) }
                if y < h - 1, labels[index + w] == -1, gradient[index + w] < threshold { labels[index + w] = id; stack.append(index + w) }
            }
            regions.append(region)
        }
        return (labels, regions)
    }

    /// The cell around a line of text: the largest region in and just around its box that is big enough to be one.
    private static func owner(of box: NormalizedRect, labels: [Int32], regions: [Region], pixels: ImportPixels) -> Int? {
        let w = pixels.width, h = pixels.height
        let margin = 0.2 * box.height * Double(h)
        let x0 = Int(min(max(box.minX * Double(w) - margin, 0), Double(w - 1))), x1 = Int(min(max(box.maxX * Double(w) + margin, 0), Double(w - 1)))
        let y0 = Int(min(max(box.minY * Double(h) - margin, 0), Double(h - 1))), y1 = Int(min(max(box.maxY * Double(h) + margin, 0), Double(h - 1)))
        guard x0 < x1, y0 < y1 else { return nil }
        var counts: [Int32: Int] = [:]
        for y in y0...y1 { for x in x0...x1 { counts[labels[y * w + x], default: 0] += 1 } }
        counts[-1] = nil
        // Letters enclose small regions of their own ("O"); skip whatever cannot hold the text.
        let best = counts.filter { id, _ in
            let region = regions[Int(id)]
            return region.width > 0.8 * box.width * Double(w) && region.height > 0.6 * box.height * Double(h)
        }.max { ($0.value, -$0.key) < ($1.value, -$1.key) }
        guard let best, regions[Int(best.key)].isCell, Double(regions[Int(best.key)].area) < 0.5 * Double(w * h) else { return nil }
        return Int(best.key)
    }

    // MARK: Flattening

    /// Maps the four-sided outline of a photographed table to an upright rectangle; identity for anything else.
    private struct Flattening {
        private var map: [Double]?
        private var origin: Point = (0, 0)
        private var size: Point = (1, 1)

        init(_ cells: [Region]) {
            // Blocks scattered over a calendar do not outline a table.
            guard cells.count >= 6, let corners = Self.outline(cells.flatMap(\.corners)),
                  cells.map(\.quadArea).reduce(0, +) > 0.6 * CellRegions.area(corners) else { return }
            var outline = Region()
            (outline.topLeft, outline.topRight, outline.bottomRight, outline.bottomLeft) = (corners[0], corners[1], corners[2], corners[3])
            origin = outline.topLeft
            size = (outline.width, outline.height)
            map = Self.unitSquare(from: corners)
            // Keep it only when it straightens the cells: the hull of loose cards need not be a tilted rectangle.
            let lean = { (cells: [[Point]]) in
                cells.reduce(0.0) { $0 + abs($1[0].y - $1[1].y) + abs($1[3].y - $1[2].y) + abs($1[0].x - $1[3].x) + abs($1[1].x - $1[2].x) }
            }
            if lean(cells.map { $0.corners.map(flat) }) > 0.7 * lean(cells.map(\.corners)) { map = nil }
        }

        /// The four corners (clockwise from top left) where the four longest sides of the hull meet, so a table whose
        /// corner cell is missing still gets its true corner.
        private static func outline(_ points: [Point]) -> [Point]? {
            func cross(_ o: Point, _ a: Point, _ b: Point) -> Double { (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x) }
            func chain(_ points: [Point]) -> [Point] {
                var result: [Point] = []
                for p in points {
                    while result.count > 1, cross(result[result.count - 2], result[result.count - 1], p) <= 0 { result.removeLast() }
                    result.append(p)
                }
                return result.dropLast()
            }
            let sorted = points.sorted { ($0.x, $0.y) < ($1.x, $1.y) }
            var hull = chain(sorted) + chain(sorted.reversed()) // clockwise on screen (y grows down)
            // Drop corners that stick out by a few pixels only: jagged borders split one side into many.
            let slack = 0.004 * hypot(sorted.last!.x - sorted[0].x, (points.map(\.y).max()! - points.map(\.y).min()!))
            while hull.count > 4 {
                let bulge = hull.indices.map { i -> Double in
                    let a = hull[(i + hull.count - 1) % hull.count], b = hull[(i + 1) % hull.count]
                    return abs(cross(a, b, hull[i])) / max(1, hypot(b.x - a.x, b.y - a.y))
                }
                guard let flattest = bulge.indices.min(by: { bulge[$0] < bulge[$1] }), bulge[flattest] < slack else { break }
                hull.remove(at: flattest)
            }
            guard hull.count >= 4 else { return nil }
            let sides = hull.indices.map { (hull[$0], hull[($0 + 1) % hull.count]) }
            let longest = sides.indices.sorted { hypot(sides[$0].1.x - sides[$0].0.x, sides[$0].1.y - sides[$0].0.y)
                > hypot(sides[$1].1.x - sides[$1].0.x, sides[$1].1.y - sides[$1].0.y) }.prefix(4).sorted()
            var corners: [Point] = []
            for i in 0..<4 {
                let (a, b) = sides[longest[i]], (c, d) = sides[longest[(i + 1) % 4]]
                let denominator = (b.x - a.x) * (d.y - c.y) - (b.y - a.y) * (d.x - c.x)
                guard abs(denominator) > 1e-6 else { return nil }
                let t = ((c.x - a.x) * (d.y - c.y) - (c.y - a.y) * (d.x - c.x)) / denominator
                corners.append((a.x + t * (b.x - a.x), a.y + t * (b.y - a.y)))
            }
            let first = corners.indices.min { corners[$0].x + corners[$0].y < corners[$1].x + corners[$1].y }!
            return Array(corners[first...] + corners[..<first])
        }

        var isTilted: Bool { map != nil }

        /// The upright rectangle of a text box.
        func rect(_ box: NormalizedRect, _ page: (Double, Double)) -> NormalizedRect {
            let a = flat((box.minX * page.0, box.midY * page.1)), b = flat((box.maxX * page.0, box.midY * page.1))
            let height = box.height
            return NormalizedRect(x: a.x / page.0, y: (a.y + b.y) / 2 / page.1 - height / 2, width: (b.x - a.x) / page.0, height: height)
        }

        /// The upright rectangle of `region`, in 0…1 page coordinates.
        func rect(_ region: Region, _ page: (Double, Double)) -> NormalizedRect {
            // Upright pictures: the full extent (rounded corners would pull the four corners in).
            let c: [Point] = isTilted ? region.corners.map(flat) : [region.low, (x: region.high.x, y: region.low.y), region.high, (x: region.low.x, y: region.high.y)]
            let x0 = (c[0].x + c[3].x) / 2, x1 = (c[1].x + c[2].x) / 2, y0 = (c[0].y + c[1].y) / 2, y1 = (c[2].y + c[3].y) / 2
            // The gradient hides about 1.5 pixels on each side.
            return NormalizedRect(x: (x0 - 1.5) / page.0, y: (y0 - 1.5) / page.1, width: (x1 - x0 + 3) / page.0, height: (y1 - y0 + 3) / page.1)
        }

        private func flat(_ p: Point) -> Point {
            guard let m = map else { return p }
            let d = m[6] * p.x + m[7] * p.y + 1
            guard abs(d) > 1e-9 else { return p }
            return (origin.x + size.x * (m[0] * p.x + m[1] * p.y + m[2]) / d, origin.y + size.y * (m[3] * p.x + m[4] * p.y + m[5]) / d)
        }

        /// The projective map taking `corners` (clockwise from top left) to the unit square; `nil` when degenerate.
        private static func unitSquare(from corners: [Point]) -> [Double]? {
            var rows: [[Double]] = []
            for (p, q) in zip(corners, [(0.0, 0.0), (1, 0), (1, 1), (0, 1)]) {
                rows.append([p.x, p.y, 1, 0, 0, 0, -q.0 * p.x, -q.0 * p.y, q.0])
                rows.append([0, 0, 0, p.x, p.y, 1, -q.1 * p.x, -q.1 * p.y, q.1])
            }
            for column in 0..<8 { // Gauss–Jordan with partial pivoting
                guard let pivot = (column..<8).max(by: { abs(rows[$0][column]) < abs(rows[$1][column]) }), abs(rows[pivot][column]) > 1e-12 else { return nil }
                rows.swapAt(column, pivot)
                let scale = rows[column][column]
                rows[column] = rows[column].map { $0 / scale }
                for row in 0..<8 where row != column {
                    let factor = rows[row][column]
                    if factor != 0 { for i in column..<9 { rows[row][i] -= factor * rows[column][i] } }
                }
            }
            return rows.map { $0[8] }
        }
    }
}

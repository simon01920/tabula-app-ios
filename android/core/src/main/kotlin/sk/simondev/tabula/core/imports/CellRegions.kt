package sk.simondev.tabula.core.imports

import kotlin.math.abs
import kotlin.math.hypot
import sk.simondev.tabula.core.support.characterCount

/** An RGB picture, 3 bytes per pixel. */
class ImportPixels private constructor(val width: Int, val height: Int, val rgb: ByteArray) {
    companion object {
        /** Null unless the size is 3…8192 on each side and [rgb] holds exactly that many pixels. */
        fun of(width: Int, height: Int, rgb: ByteArray): ImportPixels? =
            if (width in 3..8192 && height in 3..8192 && rgb.size == width * height * 3) ImportPixels(width, height, rgb) else null
    }
}

object CellRegions {
    const val workingSide = 1600

    fun attach(to: RecognizedTable, pixels: ImportPixels): RecognizedTable {
        val page = segment(pixels)
        val regions = page.regions
        val lines = to.lines.flatMap { split(it, page::owner) }.toTypedArray()
        val owners = lines.map { page.owner(it.box) }
        // The page around a table is a region too: it is not a cell when other cells with text lie inside it.
        val used = owners.filterNotNull().toSortedSet()
        val centres = used.map { it to regions[it].centre }
        val cells = used.filter { id -> centres.none { (other, point) -> other != id && regions[id].contains(point) } }
        if (cells.isEmpty()) return to.copy(lines = lines.asList())
        val width = cells.map { regions[it].width }.sorted()[cells.size / 2]
        val height = cells.map { regions[it].height }.sorted()[cells.size / 2]
        val blanks = regions.indices.filter { id ->
            val region = regions[id]
            region.isCell && id !in used && region.width / width in 0.5..2.5 && region.height / height in 0.4..6.0 &&
                centres.none { region.contains(it.second) }
        }
        val flat = Flattening((cells + blanks).map(regions::get))
        val size = Point(pixels.width.toDouble(), pixels.height.toDouble())
        val cellIDs = cells.toSet()
        owners.forEachIndexed { index, id ->
            if (id != null && id in cellIDs) lines[index] = lines[index].copy(cell = flat.rect(regions[id], size))
            else if (flat.isTilted) lines[index] = lines[index].copy(flat = flat.rect(lines[index].box, size))
        }
        return to.copy(lines = lines.asList(), blankCells = blanks.map { flat.rect(regions[it], size) })
    }

    /** One line read across a border becomes one line per cell. */
    private fun split(line: RecognizedLine, owner: (NormalizedRect) -> Int?): List<RecognizedLine> {
        val words = word.findAll(line.text).map { it.range }.toList()
        if (words.size <= 1) return listOf(line)
        val width = line.box.width / line.text.characterCount
        fun box(from: IntRange, to: IntRange): NormalizedRect {
            val start = line.text.substring(0, from.first).characterCount
            val end = line.text.substring(0, to.last + 1).characterCount
            return NormalizedRect(line.box.x + start * width, line.box.y, (end - start) * width, line.box.height)
        }
        val owners = words.map { owner(box(it, it)) }
        if (null in owners || owners.distinct().size <= 1) return listOf(line)
        val result = ArrayList<RecognizedLine>()
        var first = 0
        for (index in words.indices) {
            if (index + 1 < words.size && owners[index + 1] == owners[index]) continue
            val text = words.subList(first, index + 1).joinToString(" ") { line.text.substring(it) }
            result += RecognizedLine(text, box(words[first], words[index]), line.confidence)
            first = index + 1
        }
        return result
    }

    private val word = Regex("[^ ]+")

    // Regions

    private class Point(val x: Double, val y: Double)

    private class Region {
        var area = 0
            private set
        // The outermost pixels in the four diagonal directions, as x and y.
        private val corner = IntArray(8)
        private var lowX = Int.MAX_VALUE
        private var lowY = Int.MAX_VALUE
        private var highX = Int.MIN_VALUE
        private var highY = Int.MIN_VALUE

        fun add(x: Int, y: Int) {
            val isFirst = area++ == 0
            if (x < lowX) lowX = x
            if (y < lowY) lowY = y
            if (x > highX) highX = x
            if (y > highY) highY = y
            if (isFirst || x + y < corner[0] + corner[1]) { corner[0] = x; corner[1] = y }
            if (isFirst || x - y > corner[2] - corner[3]) { corner[2] = x; corner[3] = y }
            if (isFirst || x + y > corner[4] + corner[5]) { corner[4] = x; corner[5] = y }
            if (isFirst || x - y < corner[6] - corner[7]) { corner[6] = x; corner[7] = y }
        }

        /** Top left, top right, bottom right, bottom left. */
        val corners: List<Point> get() = List(4) { Point(corner[2 * it].toDouble(), corner[2 * it + 1].toDouble()) }
        /** The corners of the full extent. */
        val extent: List<Point>
            get() {
                val (x0, x1) = lowX.toDouble() to highX.toDouble()
                val (y0, y1) = lowY.toDouble() to highY.toDouble()
                return listOf(Point(x0, y0), Point(x1, y0), Point(x1, y1), Point(x0, y1))
            }
        val width: Double get() = maxOf(1.0, (corner[2] + corner[4] - corner[0] - corner[6]) / 2.0)
        val height: Double get() = maxOf(1.0, (corner[7] + corner[5] - corner[1] - corner[3]) / 2.0)
        val centre: Point
            get() = Point((corner[0] + corner[2] + corner[4] + corner[6]) / 4.0, (corner[1] + corner[3] + corner[5] + corner[7]) / 4.0)
        val quadArea: Double get() = area(corners)
        val isCell: Boolean get() = area > 60 && area > 0.45 * quadArea

        fun contains(p: Point): Boolean = (0 until 4).all { i ->
            val ax = corner[2 * i]
            val ay = corner[2 * i + 1]
            val bx = corner[(2 * i + 2) % 8]
            val by = corner[(2 * i + 3) % 8]
            (bx - ax) * (p.y - ay) - (by - ay) * (p.x - ax) > 0
        }
    }

    private fun area(c: List<Point>): Double = abs(c.indices.sumOf { i ->
        val a = c[i]
        val b = c[(i + 1) % c.size]
        a.x * b.y - b.x * a.y
    }) / 2

    /** The connected flat areas of a picture; [labels] holds the region of each pixel, -1 on borders and text. */
    private class Segmentation(val w: Int, val h: Int, val labels: IntArray, val regions: List<Region>) {
        private val counts = IntArray(regions.size)

        fun owner(box: NormalizedRect): Int? {
            val margin = 0.2 * box.height * h
            fun pixel(value: Double, size: Int) = value.coerceIn(0.0, size - 1.0).toInt()
            val x0 = pixel(box.minX * w - margin, w)
            val x1 = pixel(box.maxX * w + margin, w)
            val y0 = pixel(box.minY * h - margin, h)
            val y1 = pixel(box.maxY * h + margin, h)
            if (x0 >= x1 || y0 >= y1) return null
            val seen = ArrayList<Int>()
            for (y in y0..y1) for (x in x0..x1) {
                val id = labels[y * w + x]
                if (id >= 0 && counts[id]++ == 0) seen += id
            }
            // Letters enclose small regions of their own ("O"); skip whatever cannot hold the text.
            val best = seen.filter { regions[it].width > 0.8 * box.width * w && regions[it].height > 0.6 * box.height * h }
                .maxWithOrNull(compareBy({ counts[it] }, { -it }))
            for (id in seen) counts[id] = 0
            return best?.takeIf { regions[it].isCell && regions[it].area < 0.5 * (w.toLong() * h) }
        }
    }

    private fun segment(pixels: ImportPixels): Segmentation {
        val w = pixels.width
        val h = pixels.height
        val rgb = pixels.rgb
        // 3×3 mean per channel: camera noise would otherwise look like borders. Kept as the sum of 9 (fits a short).
        val rows = ShortArray(w * h * 3) // sums of 3 neighbours in a row
        for (y in 0 until h) for (x in 0 until w) {
            val here = (y * w + x) * 3
            val left = if (x > 0) here - 3 else here
            val right = if (x < w - 1) here + 3 else here
            for (c in 0 until 3) {
                rows[here + c] = ((rgb[left + c].toInt() and 255) + (rgb[here + c].toInt() and 255) + (rgb[right + c].toInt() and 255)).toShort()
            }
        }
        val stride = w * 3
        val smooth = ShortArray(w * h * 3)
        for (y in 0 until h) {
            val up = if (y > 0) -stride else 0
            val down = if (y < h - 1) stride else 0
            for (i in y * stride until (y + 1) * stride) smooth[i] = (rows[i + up] + rows[i] + rows[i + down]).toShort()
        }
        val gradient = ShortArray(w * h)
        val histogram = IntArray(4096)
        for (y in 0 until h) for (x in 0 until w) {
            val here = (y * w + x) * 3
            val left = if (x > 0) here - 3 else here
            val right = if (x < w - 1) here + 3 else here
            val up = if (y > 0) here - stride else here
            val down = if (y < h - 1) here + stride else here
            var dx = 0
            var dy = 0
            for (c in 0 until 3) {
                dx += abs(smooth[right + c] - smooth[left + c])
                dy += abs(smooth[down + c] - smooth[up + c])
            }
            val value = maxOf(dx, dy) / 9 // back to 8-bit levels, summed over the channels
            gradient[y * w + x] = value.toShort()
            histogram[value] += 1
        }
        // Most of a page is flat, so the median gradient is the noise level.
        var seen = 0
        val noise = histogram.indexOfFirst { count -> seen += count; seen * 2L > w * h }
        val threshold = (noise * 4).coerceIn(14, 60)

        val labels = IntArray(w * h) { -1 }
        val regions = ArrayList<Region>()
        var stack = IntArray(4096)
        for (start in labels.indices) {
            if (labels[start] != -1 || gradient[start] >= threshold) continue
            val id = regions.size
            val region = Region()
            labels[start] = id
            stack[0] = start
            var count = 1
            while (count > 0) {
                val index = stack[--count]
                val x = index % w
                val y = index / w
                region.add(x, y)
                if (count + 4 > stack.size) stack = stack.copyOf(stack.size * 2)
                if (x > 0 && labels[index - 1] == -1 && gradient[index - 1] < threshold) { labels[index - 1] = id; stack[count++] = index - 1 }
                if (x < w - 1 && labels[index + 1] == -1 && gradient[index + 1] < threshold) { labels[index + 1] = id; stack[count++] = index + 1 }
                if (y > 0 && labels[index - w] == -1 && gradient[index - w] < threshold) { labels[index - w] = id; stack[count++] = index - w }
                if (y < h - 1 && labels[index + w] == -1 && gradient[index + w] < threshold) { labels[index + w] = id; stack[count++] = index + w }
            }
            regions += region
        }
        return Segmentation(w, h, labels, regions)
    }

    // Flattening

    /** Undoes the perspective of a photographed table; the identity for upright pictures and scattered blocks. */
    private class Flattening(cells: List<Region>) {
        private var map: DoubleArray? = null
        private var origin = Point(0.0, 0.0)
        private var size = Point(1.0, 1.0)

        init {
            // Blocks scattered over a calendar do not outline a table.
            val c = if (cells.size >= 6) outline(cells.flatMap { it.corners }) else null
            if (c != null && cells.sumOf { it.quadArea } > 0.6 * area(c)) {
                origin = c[0]
                size = Point(
                    maxOf(1.0, (c[1].x + c[2].x - c[0].x - c[3].x) / 2), maxOf(1.0, (c[3].y + c[2].y - c[0].y - c[1].y) / 2),
                )
                map = unitSquare(c)
                // Keep it only when it straightens the cells: the hull of loose cards need not be a tilted rectangle.
                fun lean(cells: List<List<Point>>): Double = cells.fold(0.0) { sum, p ->
                    sum + abs(p[0].y - p[1].y) + abs(p[3].y - p[2].y) + abs(p[0].x - p[3].x) + abs(p[1].x - p[2].x)
                }
                val corners = cells.map { it.corners }
                if (lean(corners.map { it.map(::flat) }) > 0.7 * lean(corners)) map = null
            }
        }

        val isTilted: Boolean get() = map != null

        fun rect(box: NormalizedRect, page: Point): NormalizedRect {
            val a = flat(Point(box.minX * page.x, box.midY * page.y))
            val b = flat(Point(box.maxX * page.x, box.midY * page.y))
            return NormalizedRect(a.x / page.x, (a.y + b.y) / 2 / page.y - box.height / 2, (b.x - a.x) / page.x, box.height)
        }

        fun rect(region: Region, page: Point): NormalizedRect {
            // Upright pictures: the full extent (rounded corners would pull the four corners in).
            val c = if (isTilted) region.corners.map(::flat) else region.extent
            val x0 = (c[0].x + c[3].x) / 2
            val x1 = (c[1].x + c[2].x) / 2
            val y0 = (c[0].y + c[1].y) / 2
            val y1 = (c[2].y + c[3].y) / 2
            // The gradient hides about 1.5 pixels on each side.
            return NormalizedRect((x0 - 1.5) / page.x, (y0 - 1.5) / page.y, (x1 - x0 + 3) / page.x, (y1 - y0 + 3) / page.y)
        }

        private fun flat(p: Point): Point {
            val m = map ?: return p
            val d = m[6] * p.x + m[7] * p.y + 1
            if (abs(d) <= 1e-9) return p
            return Point(origin.x + size.x * (m[0] * p.x + m[1] * p.y + m[2]) / d, origin.y + size.y * (m[3] * p.x + m[4] * p.y + m[5]) / d)
        }

        companion object {
            private fun cross(o: Point, a: Point, b: Point): Double = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

            private fun chain(points: List<Point>): List<Point> {
                val result = ArrayList<Point>()
                for (p in points) {
                    while (result.size > 1 && cross(result[result.size - 2], result.last(), p) <= 0) result.removeAt(result.lastIndex)
                    result += p
                }
                return result.dropLast(1)
            }

            /** The four corners around all [points], or null when they do not outline a quadrilateral. */
            private fun outline(points: List<Point>): List<Point>? {
                val sorted = points.sortedWith(compareBy(Point::x, Point::y))
                val hull = (chain(sorted) + chain(sorted.asReversed())).toMutableList() // clockwise on screen (y grows down)
                // Drop corners that stick out by a few pixels only: jagged borders split one side into many.
                val slack = 0.004 * hypot(sorted.last().x - sorted[0].x, points.maxOf { it.y } - points.minOf { it.y })
                while (hull.size > 4) {
                    val bulge = hull.indices.map { i ->
                        val a = hull[(i + hull.size - 1) % hull.size]
                        val b = hull[(i + 1) % hull.size]
                        abs(cross(a, b, hull[i])) / maxOf(1.0, hypot(b.x - a.x, b.y - a.y))
                    }
                    val flattest = bulge.indices.minBy { bulge[it] }
                    if (bulge[flattest] >= slack) break
                    hull.removeAt(flattest)
                }
                if (hull.size < 4) return null
                fun end(i: Int) = hull[(i + 1) % hull.size]
                val longest = hull.indices.sortedByDescending { hypot(end(it).x - hull[it].x, end(it).y - hull[it].y) }.take(4).sorted()
                val corners = (0 until 4).map { i ->
                    val a = hull[longest[i]]
                    val b = end(longest[i])
                    val c = hull[longest[(i + 1) % 4]]
                    val d = end(longest[(i + 1) % 4])
                    val denominator = (b.x - a.x) * (d.y - c.y) - (b.y - a.y) * (d.x - c.x)
                    if (abs(denominator) <= 1e-6) return null
                    val t = ((c.x - a.x) * (d.y - c.y) - (c.y - a.y) * (d.x - c.x)) / denominator
                    Point(a.x + t * (b.x - a.x), a.y + t * (b.y - a.y))
                }
                val first = corners.indices.minBy { corners[it].x + corners[it].y }
                return corners.drop(first) + corners.take(first)
            }

            /** The projective map that takes [corners] to the unit square. */
            private fun unitSquare(corners: List<Point>): DoubleArray? {
                val square = listOf(0.0 to 0.0, 1.0 to 0.0, 1.0 to 1.0, 0.0 to 1.0)
                val rows = corners.zip(square).flatMap { (p, q) ->
                    listOf(
                        doubleArrayOf(p.x, p.y, 1.0, 0.0, 0.0, 0.0, -q.first * p.x, -q.first * p.y, q.first),
                        doubleArrayOf(0.0, 0.0, 0.0, p.x, p.y, 1.0, -q.second * p.x, -q.second * p.y, q.second),
                    )
                }.toTypedArray()
                for (column in 0 until 8) { // Gauss–Jordan with partial pivoting
                    val pivot = (column until 8).maxBy { abs(rows[it][column]) }
                    if (abs(rows[pivot][column]) <= 1e-12) return null
                    rows[pivot] = rows[column].also { rows[column] = rows[pivot] }
                    val scale = rows[column][column]
                    for (i in 0 until 9) rows[column][i] /= scale
                    for (row in 0 until 8) {
                        val factor = rows[row][column]
                        if (row == column || factor == 0.0) continue
                        for (i in column until 9) rows[row][i] -= factor * rows[column][i]
                    }
                }
                return DoubleArray(8) { rows[it][8] }
            }
        }
    }
}

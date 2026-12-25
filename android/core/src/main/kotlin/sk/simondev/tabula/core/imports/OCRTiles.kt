package sk.simondev.tabula.core.imports

object OCRTiles {
    val quarters: List<NormalizedRect> =
        listOf(0.0 to 0.0, 0.45 to 0.0, 0.0 to 0.45, 0.45 to 0.45).map { (x, y) -> NormalizedRect(x, y, 0.55, 0.55) }

    /** [tiles]: the area of each tile on the page and the lines read in it. */
    fun merge(page: List<RecognizedLine>, tiles: List<Pair<NormalizedRect, List<RecognizedLine>>>): List<RecognizedLine> {
        val kept = ArrayList<RecognizedLine>()
        for ((area, lines) in tiles) {
            // The part of the tile away from its inner edges.
            val x0 = if (area.minX > 0) 0.01 else -1.0
            val x1 = if (area.maxX < 1) 0.99 else 2.0
            val y0 = if (area.minY > 0) 0.01 else -1.0
            val y1 = if (area.maxY < 1) 0.99 else 2.0
            for (read in lines) {
                val b = read.box
                if (!(b.minX > x0 && b.maxX < x1 && b.minY > y0 && b.maxY < y1)) continue
                val line = read.copy(box = NormalizedRect(
                    area.x + b.x * area.width, area.y + b.y * area.height, b.width * area.width, b.height * area.height,
                ))
                // "olák": the page has the whole word, reaching over the tile's edge.
                val isPart = page.any { whole ->
                    same(whole.box, line.box) &&
                        ((area.minX > 0 && whole.box.minX < area.minX) || (area.maxX < 1 && whole.box.maxX > area.maxX))
                }
                if (isPart) continue
                val index = kept.indexOfFirst { same(it.box, line.box) }
                if (index < 0) kept.add(line) else if (kept[index].confidence < line.confidence) kept[index] = line
            }
        }
        return kept + page.filter { line -> kept.none { same(it.box, line.box) } }
    }

    private fun same(a: NormalizedRect, b: NormalizedRect): Boolean = overlap(a, b) > 0.5 * minOf(size(a), size(b))
    private fun size(r: NormalizedRect): Double = r.width * r.height
    private fun overlap(a: NormalizedRect, b: NormalizedRect): Double =
        maxOf(0.0, minOf(a.maxX, b.maxX) - maxOf(a.minX, b.minX)) * maxOf(0.0, minOf(a.maxY, b.maxY) - maxOf(a.minY, b.minY))
}

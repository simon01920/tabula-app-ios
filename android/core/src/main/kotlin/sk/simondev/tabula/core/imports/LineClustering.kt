package sk.simondev.tabula.core.imports

import kotlin.math.abs
import sk.simondev.tabula.core.support.trimBlank

object LineClustering {
    fun cells(lines: List<RecognizedLine>): List<RecognizedCell> {
        val texts = lines.filter { it.text.trimBlank().isNotEmpty() }
        if (texts.isEmpty()) return emptyList()
        val dayLines = ImportVocabulary.dayLabels(texts).labels
        if (dayLines.size < 2) return unanchored(texts)
        if (spread(dayLines.map { it.box.midY }) >= spread(dayLines.map { it.box.midX })) return anchored(texts, dayLines)
        return anchored(texts.map(::swapped), dayLines.map(::swapped)).map { cell ->
            cell.copy(row = cell.column, column = cell.row, rowSpan = cell.columnSpan, columnSpan = cell.rowSpan, box = cell.box?.let(::swapped))
        }
    }

    private fun spread(values: List<Double>): Double = values.max() - values.min()
    private fun swapped(rect: NormalizedRect) = NormalizedRect(rect.y, rect.x, rect.height, rect.width)
    private fun swapped(line: RecognizedLine) = RecognizedLine(line.text, swapped(line.box), line.confidence)

    private fun anchored(lines: List<RecognizedLine>, days: List<RecognizedLine>): List<RecognizedCell> {
        // One anchor per day row (labels on the same height merge).
        val anchors = ArrayList<Double>()
        val height = median(lines.map { it.box.height })
        for (mid in days.map { it.box.midY }.sorted()) if (anchors.isEmpty() || mid - anchors.last() > height / 2) anchors += mid
        val dayRight = days.maxOf { it.box.maxX } + 0.002
        val spacing = if (anchors.size > 1) (anchors.last() - anchors.first()) / (anchors.size - 1) else height * 4
        val bounds = ArrayList<Double>()
        bounds += anchors[0] - spacing / 2
        anchors.zipWithNext { a, b -> bounds += (a + b) / 2 }
        bounds += anchors.last() + spacing / 2
        val top = bounds[0]
        val labels = days.toSet()
        val headerLines = lines.filter { it.box.midY < top && it.box.minX >= dayRight - 0.002 }
        val body = lines.filter { it.box.midY >= top && it.box.midY < bounds.last() && it !in labels && it.box.midX > dayRight }

        // Columns: x clusters of the header, else of the body (ignoring wide, merged-cell lines).
        val widest = 2 * median(body.map { it.box.width })
        val columns = clusters((headerLines.ifEmpty { body.filter { it.box.width <= widest } }).map { it.box.minX to it.box.maxX })
            .ifEmpty { listOf(dayRight to 1.0) }
        val centres = columns.map { (it.first + it.second) / 2 }
        val edges = listOf(dayRight) + centres.zipWithNext { a, b -> (a + b) / 2 } + 1.0
        val headerRow = if (headerLines.isEmpty()) 0 else 1

        fun columnRange(box: NormalizedRect): Pair<Int, Int> {
            val covered = centres.indices.filter { box.minX <= centres[it] && centres[it] <= box.maxX }
            if (covered.size > 1) return covered[0] to covered.size
            // Short text centred over a merged cell sits on the edge between two columns.
            for (edge in 1 until edges.size - 1) {
                if (abs(box.midX - edges[edge]) < 0.15 * (edges[edge + 1] - edges[edge - 1]) / 2) return edge - 1 to 2
            }
            return (covered.firstOrNull() ?: edges.indexOfLast { it <= box.midX }.coerceIn(0, edges.size - 2)) to 1
        }
        fun band(line: RecognizedLine): Int = bounds.indexOfLast { it <= line.box.midY }.coerceIn(0, anchors.size - 1)

        val groups = HashMap<Key, MutableList<RecognizedLine>>()
        val spans = HashMap<Key, Int>()
        for (line in headerLines) groups.getOrPut(Key(0, columnRange(line.box).first + 1)) { ArrayList() } += line
        for (line in days) groups.getOrPut(Key(band(line) + headerRow, 0)) { ArrayList() } += line
        // Lines of one cell are centred on the same x (subject over room): group them first, so a merged cell's
        // short room line follows its subject. shortcut: spans come from the text extent only (a short "prax" over six
        // periods reads as 1–2 periods); table cells carry the real span.
        val columnWidth = (1 - dayRight) / centres.size
        for ((band, bandLines) in body.groupBy(::band)) {
            val blobs = ArrayList<MutableList<RecognizedLine>>()
            for (line in bandLines.sortedBy { it.box.minY }) {
                val blob = blobs.firstOrNull { blob -> blob.any { abs(it.box.midX - line.box.midX) < columnWidth / 4 } }
                if (blob != null) blob += line else blobs += mutableListOf(line)
            }
            for (blob in blobs) {
                val (column, span) = columnRange(blob.map { it.box }.reduce(NormalizedRect::union))
                val key = Key(band + headerRow, column + 1)
                groups.getOrPut(key) { ArrayList() } += blob
                spans[key] = maxOf(spans[key] ?: 1, span)
            }
        }
        return makeCells(groups, spans)
    }

    private fun unanchored(lines: List<RecognizedLine>): List<RecognizedCell> {
        val rows = clusters(lines.map { it.box.minY to it.box.maxY })
        val columns = clusters(lines.map { it.box.minX to it.box.maxX })
        val groups = lines.groupBy { line ->
            Key(
                maxOf(0, rows.indexOfFirst { it.first <= line.box.midY && line.box.midY <= it.second }),
                maxOf(0, columns.indexOfFirst { it.first <= line.box.midX && line.box.midX <= it.second }),
            )
        }
        return makeCells(groups, emptyMap())
    }

    private data class Key(val row: Int, val column: Int)

    private fun makeCells(groups: Map<Key, List<RecognizedLine>>, spans: Map<Key, Int>): List<RecognizedCell> =
        groups.keys.sortedWith(compareBy(Key::row, Key::column)).map { key ->
            val lines = groups.getValue(key).sortedWith(compareBy({ it.box.minY }, { it.box.minX }))
            RecognizedCell(
                lines.joinToString("\n") { it.text }, key.row, key.column, columnSpan = spans[key] ?: 1,
                box = lines.map { it.box }.reduce(NormalizedRect::union), confidence = lines.minOf { it.confidence },
            )
        }

    /** Merges overlapping extents. */
    private fun clusters(extents: List<Pair<Double, Double>>): List<Pair<Double, Double>> {
        val result = ArrayList<Pair<Double, Double>>()
        for (extent in extents.sortedBy { it.first }) {
            val last = result.lastOrNull()
            if (last != null && extent.first <= last.second) result[result.lastIndex] = last.first to maxOf(last.second, extent.second)
            else result += extent
        }
        return result
    }

    private fun median(values: List<Double>): Double = if (values.isEmpty()) 0.02 else values.sorted()[values.size / 2]
}

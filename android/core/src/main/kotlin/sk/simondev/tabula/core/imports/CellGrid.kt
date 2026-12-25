package sk.simondev.tabula.core.imports

import kotlin.math.abs
import sk.simondev.tabula.core.support.characterCount
import sk.simondev.tabula.core.support.compareScalars

object CellGrid {
    private data class Slot(val row: Int, val column: Int, val rowSpan: Int, val columnSpan: Int) {
        fun contains(row: Int, column: Int) = row in this.row until this.row + rowSpan && column in this.column until this.column + columnSpan
    }

    private val slotOrder = compareBy(Slot::row, Slot::column, Slot::rowSpan, Slot::columnSpan)

    fun cells(lines: List<RecognizedLine>, blanks: List<NormalizedRect>): List<RecognizedCell>? {
        val bounded = lines.filter { it.cell != null }
        val rects = bounded.map { it.cell!! }.distinct() + blanks
        if (rects.size < 6 || bounded.size < 0.6 * lines.size) return null
        val columns = boundaries(rects.map { it.minX to it.maxX })
        val rows = boundaries(rects.map { it.minY to it.maxY })
        if (columns.size <= 2 || rows.size <= 2) return null

        val slots = HashMap<Slot, MutableList<RecognizedLine>>()
        for ((rect, own) in bounded.groupBy { it.cell!! }) {
            val (column, columnSpan) = place(rect.minX, rect.maxX, columns)
            val (row, rowSpan) = place(rect.minY, rect.maxY, rows)
            slots.getOrPut(Slot(row, column, rowSpan, columnSpan)) { ArrayList() } += own
        }
        // Text without a cell of its own: inside the table a cell whose border was missed; around it only when the days
        // stand there (cards on open paper), else it is a title.
        val outside = bounded.none { ImportVocabulary.days(it.text).isNotEmpty() }
        for (line in lines) {
            if (line.cell != null) continue
            val box = line.flat ?: line.box
            val row = index(box.midY, rows)
            val column = index(box.midX, columns)
            val isInside = row in 0 until rows.size - 1 && column in 0 until columns.size - 1
            if (!(isInside || outside) || row >= rows.size - 1 || column >= columns.size - 1) continue
            val slot = slots.keys.filter { it.contains(row, column) }.minWithOrNull(slotOrder)
            slots.getOrPut(slot ?: Slot(row, column, 1, 1)) { ArrayList() } += line
        }
        val shift = if (outside) 1 else 0
        return slots.map { (slot, own) ->
            val ordered = reading(own)
            RecognizedCell(
                ordered.joinToString("\n") { it.text }, slot.row + shift, slot.column + shift, slot.rowSpan, slot.columnSpan,
                ordered.map { it.box }.reduce(NormalizedRect::union), ordered.minOf { it.confidence },
            )
        }.sortedWith(
            compareBy(RecognizedCell::row, RecognizedCell::column, RecognizedCell::rowSpan, RecognizedCell::columnSpan)
                .thenComparing { a, b -> compareScalars(a.text, b.text) },
        )
    }

    private fun index(value: Double, boundaries: List<Double>): Int = boundaries.indexOfLast { it <= value }

    fun reading(lines: List<RecognizedLine>): List<RecognizedLine> {
        val ordered = lines.sortedWith(compareBy({ it.box.midY }, { it.box.minX }))
        val subject = ordered.indices.maxByOrNull { ordered[it].box.height } ?: return ordered
        if (ordered[subject].text.none(Char::isLetter)) return ordered
        val before = ordered.subList(0, subject)
        if (!before.all { it.text.characterCount <= 4 && it.box.height * 1.15 < ordered[subject].box.height }) return ordered
        return listOf(ordered[subject]) + before + ordered.drop(subject + 1)
    }

    private fun boundaries(extents: List<Pair<Double, Double>>): List<Double> {
        val sizes = extents.map { it.second - it.first }.sorted()
        val tolerance = minOf(0.3 * sizes[sizes.size / 2], 0.6 * sizes[sizes.size / 20])
        val sums = ArrayList<Double>()
        val counts = ArrayList<Int>()
        for (edge in extents.flatMap { listOf(it.first, it.second) }.sorted()) {
            if (sums.isNotEmpty() && edge - sums.last() / counts.last() <= tolerance) {
                sums[sums.lastIndex] += edge
                counts[counts.lastIndex] += 1
            } else {
                sums += edge
                counts += 1
            }
        }
        // Text can cut a small cell in two; an edge only one cell has, inside the table, is no boundary.
        return sums.indices.filter { counts[it] > 1 || it == 0 || it == sums.lastIndex }.map { sums[it] / counts[it] }
    }

    private fun place(low: Double, high: Double, boundaries: List<Double>): Pair<Int, Int> {
        fun nearest(value: Double): Int = boundaries.indices.minBy { abs(boundaries[it] - value) }
        val first = minOf(nearest(low), boundaries.size - 2)
        return first to maxOf(1, nearest(high) - first)
    }
}

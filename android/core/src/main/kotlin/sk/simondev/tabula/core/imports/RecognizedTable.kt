package sk.simondev.tabula.core.imports

import java.text.Normalizer
import sk.simondev.tabula.core.support.*

// The seam between the text recogniser (app) and the import parser. The adapter fills a `RecognizedTable` with loose
// `lines` (or `cells`, when the recogniser reports a table). Everything here is plain data; the JSON form is what the eval
// fixtures (`Packages/TimetableCore/Tests/Fixtures/import/`) store.

data class NormalizedRect(val x: Double, val y: Double, val width: Double, val height: Double) : JSONEncodable {
    val minX: Double get() = x
    val maxX: Double get() = x + width
    val minY: Double get() = y
    val maxY: Double get() = y + height
    val midX: Double get() = x + width / 2
    val midY: Double get() = y + height / 2

    fun union(other: NormalizedRect): NormalizedRect {
        val x0 = minOf(minX, other.minX)
        val y0 = minOf(minY, other.minY)
        return NormalizedRect(x0, y0, maxOf(maxX, other.maxX) - x0, maxOf(maxY, other.maxY) - y0)
    }

    override fun toJSON() = jsonObject("x" to x, "y" to y, "width" to width, "height" to height)

    companion object : JSONDecodable<NormalizedRect> {
        override fun fromJSON(json: JSONValue) = NormalizedRect(
            json.need("x", Decode.double), json.need("y", Decode.double), json.need("width", Decode.double), json.need("height", Decode.double),
        )
    }
}

data class RecognizedCell(
    val text: String,
    val row: Int,
    val column: Int,
    val rowSpan: Int = 1,
    val columnSpan: Int = 1,
    val box: NormalizedRect? = null,
    val confidence: Double = 1.0,
) : JSONEncodable {
    override fun toJSON() = jsonObject(
        "text" to text, "row" to row, "column" to column, "rowSpan" to rowSpan, "columnSpan" to columnSpan, "box" to box,
        "confidence" to confidence,
    )

    companion object : JSONDecodable<RecognizedCell> {
        override fun fromJSON(json: JSONValue) = RecognizedCell(
            json.need("text", Decode.string), json.need("row", Decode.int), json.need("column", Decode.int),
            json.opt("rowSpan", Decode.int) ?: 1, json.opt("columnSpan", Decode.int) ?: 1, json.opt("box", NormalizedRect),
            json.opt("confidence", Decode.double) ?: 1.0,
        )
    }
}

data class RecognizedLine(
    val text: String,
    val box: NormalizedRect,
    val confidence: Double = 1.0,
    val cell: NormalizedRect? = null,
    val flat: NormalizedRect? = null,
) : JSONEncodable {
    override fun toJSON() = jsonObject("text" to text, "box" to box, "confidence" to confidence, "cell" to cell, "flat" to flat)

    companion object : JSONDecodable<RecognizedLine> {
        override fun fromJSON(json: JSONValue) = RecognizedLine(
            json.need("text", Decode.string), json.need("box", NormalizedRect), json.opt("confidence", Decode.double) ?: 1.0,
            json.opt("cell", NormalizedRect), json.opt("flat", NormalizedRect),
        )
    }
}

data class RecognizedTable(
    val version: Int = currentVersion,
    val pageWidth: Double = 1.0,
    val pageHeight: Double = 1.0,
    val languages: List<String> = emptyList(),
    val cells: List<RecognizedCell> = emptyList(),
    val lines: List<RecognizedLine> = emptyList(),
    val blankCells: List<NormalizedRect> = emptyList(),
) : JSONEncodable {
    val gridCells: List<RecognizedCell>
        get() {
            if (cells.isNotEmpty()) return Bounds.cells(cells)
            val lines = Bounds.lines(lines)
            val blanks = blankCells.asSequence().filter(Bounds::isSane).take(Bounds.maxItems).toList()
            return Bounds.cells(CellGrid.cells(lines, blanks) ?: LineClustering.cells(lines))
        }

    override fun toJSON() = jsonObject(
        "version" to version, "pageWidth" to pageWidth, "pageHeight" to pageHeight, "languages" to languages, "cells" to cells,
        "lines" to lines, "blankCells" to blankCells,
    )

    object Bounds {
        const val maxIndex = 256
        const val maxSpan = 64
        const val maxItems = 4000
        const val maxText = 1000

        fun cells(cells: List<RecognizedCell>): List<RecognizedCell> {
            val seen = HashSet<Int>()
            val result = ArrayList<RecognizedCell>()
            for (cell in cells) {
                if (result.size >= maxItems) break
                if (cell.row !in 0 until maxIndex || cell.column !in 0 until maxIndex || !seen.add(cell.row * maxIndex + cell.column)) continue
                result.add(cell.copy(
                    rowSpan = cell.rowSpan.coerceIn(1, maxSpan), columnSpan = cell.columnSpan.coerceIn(1, maxSpan),
                    confidence = clamp(cell.confidence), text = text(cell.text),
                ))
            }
            return result
        }

        fun isSane(box: NormalizedRect): Boolean =
            box.x in -1.0..2.0 && box.y in -1.0..2.0 && box.width in -1.0..2.0 && box.height in -1.0..2.0

        fun lines(lines: List<RecognizedLine>): List<RecognizedLine> =
            lines.asSequence().filter { isSane(it.box) }.take(maxItems).map { line ->
                line.copy(
                    confidence = clamp(line.confidence), text = ImportText.singleScript(text(line.text)),
                    cell = line.cell?.takeIf(::isSane), flat = line.flat?.takeIf(::isSane),
                )
            }.toList()

        /** Composed, because Swift's patterns match "é" as one letter however it is written and ours do not. */
        private fun text(text: String): String = Normalizer.normalize(text.prefixCharacters(maxText), Normalizer.Form.NFC)

        private fun clamp(value: Double): Double = if (value.isFinite()) value.coerceIn(0.0, 1.0) else 0.0
    }

    companion object : JSONDecodable<RecognizedTable> {
        const val currentVersion = 1

        override fun fromJSON(json: JSONValue) = RecognizedTable(
            json.opt("version", Decode.int) ?: currentVersion, json.opt("pageWidth", Decode.double) ?: 1.0,
            json.opt("pageHeight", Decode.double) ?: 1.0, json.opt("languages", Decode.list(Decode.string)).orEmpty(),
            json.opt("cells", Decode.list(RecognizedCell)).orEmpty(), json.opt("lines", Decode.list(RecognizedLine)).orEmpty(),
            json.opt("blankCells", Decode.list(NormalizedRect)).orEmpty(),
        )
    }
}

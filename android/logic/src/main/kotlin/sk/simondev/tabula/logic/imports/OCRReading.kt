package sk.simondev.tabula.logic.imports

import sk.simondev.tabula.core.imports.ImportScoring
import sk.simondev.tabula.core.imports.NormalizedRect
import sk.simondev.tabula.core.imports.OCRTiles
import sk.simondev.tabula.core.imports.RecognizedLine
import sk.simondev.tabula.core.support.*

/** One word as ML Kit returns it; [box] is in the 0…1 coordinates of the picture that was read. */
data class OCRWord(val text: String, val box: NormalizedRect, val confidence: Double) : JSONEncodable {
    override fun toJSON() = jsonObject("t" to text, "b" to box, "c" to confidence)

    companion object : JSONDecodable<OCRWord> {
        override fun fromJSON(json: JSONValue) = OCRWord(json.need("t", Decode.string), json.need("b", NormalizedRect), json.need("c", Decode.double))
    }
}

/** What ML Kit read in one picture (the page or one of its quarters), as lines of words. */
data class OCRReading(val width: Int, val height: Int, val lines: List<List<OCRWord>>) : JSONEncodable {
    override fun toJSON() = jsonObject("w" to width, "h" to height, "l" to JSONValue.Array(lines.map { line -> JSONValue.Array(line.map { it.toJSON() }) }))

    private fun recognizedLines(): List<RecognizedLine> = lines.filter { it.isNotEmpty() }.map { words ->
        val text = StringBuilder(words[0].text)
        for ((last, word) in words.zipWithNext()) text.append(if (hasSeparator(last, word)) " • " else " ").append(word.text)
        RecognizedLine(text.toString(), words.map { it.box }.reduce(NormalizedRect::union), words.minOf { it.confidence })
    }

    /**
     * ML Kit leaves out the dot or dash between two texts ("Seminár • J21" → "Seminár J21"), which tells the parser where the room starts. The gap
     * still shows it: words of one text stand 0.2 to 0.65 text heights apart, columns of a table more than one. Never before an initial ("Kiss P.").
     */
    private fun hasSeparator(left: OCRWord, right: OCRWord): Boolean {
        val gap = (right.box.minX - left.box.maxX) * width / (maxOf(left.box.height, right.box.height) * height)
        return gap in 0.7..1.0 && !initial.matches(right.text)
    }

    companion object : JSONDecodable<OCRReading> {
        private val initial = Regex("\\p{Lu}\\p{Ll}?\\.")

        /**
         * Below this a reading is doubtful. ML Kit is less sure of good text than Vision, which nearly always says 1: at the parser's own limit every
         * second lesson would "need checking". Measured in `android/docs/IMPORT_EVAL.md`.
         */
        private const val doubtful = 0.45

        /** The lines the shared parser reads, from the whole [page] and its [quarters]. */
        fun lines(page: OCRReading, quarters: List<Pair<NormalizedRect, OCRReading>>): List<RecognizedLine> {
            val whole = page.recognizedLines()
            return OCRTiles.merge(whole, quarters.map { (area, reading) -> area to reading.recognizedLines() }).map { line ->
                // ML Kit swallows narrow spaces ("v C" → "vC") but hardly ever invents one: of two readings with the same letters, the wider spaced one.
                val spaced = whole.filter { it.box.midX in line.box.minX..line.box.maxX && it.box.midY in line.box.minY..line.box.maxY && letters(it) == letters(line) }
                    .maxByOrNull(::spaces)
                line.copy(
                    text = if (spaced != null && spaces(spaced) > spaces(line)) spaced.text else line.text,
                    confidence = minOf(1.0, line.confidence * ImportScoring.lowOCR / doubtful),
                )
            }
        }

        private fun letters(line: RecognizedLine) = line.text.filterNot { it == ' ' }.lowercase()
        private fun spaces(line: RecognizedLine) = line.text.count { it == ' ' }

        override fun fromJSON(json: JSONValue) =
            OCRReading(json.need("w", Decode.int), json.need("h", Decode.int), json.need("l", Decode.list(Decode.list(OCRWord))))
    }
}

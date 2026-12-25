package sk.simondev.tabula.logic.imports

import sk.simondev.tabula.core.imports.NormalizedRect
import sk.simondev.tabula.core.imports.RecognizedLine
import sk.simondev.tabula.core.support.*

/** One word as the text recogniser returns it; [box] is in the 0…1 coordinates of the picture that was read. */
data class OCRWord(val text: String, val box: NormalizedRect, val confidence: Double) : JSONEncodable {
    override fun toJSON() = jsonObject("t" to text, "b" to box, "c" to confidence)

    companion object : JSONDecodable<OCRWord> {
        override fun fromJSON(json: JSONValue) = OCRWord(json.need("t", Decode.string), json.need("b", NormalizedRect), json.need("c", Decode.double))
    }
}

/** What the text recogniser read in one picture (the page or one of its quarters), as lines of words. */
data class OCRReading(val width: Int, val height: Int, val lines: List<List<OCRWord>>) : JSONEncodable {
    override fun toJSON() = jsonObject("w" to width, "h" to height, "l" to JSONValue.Array(lines.map { line -> JSONValue.Array(line.map { it.toJSON() }) }))

    /** The lines the parser reads. */
    fun recognizedLines(): List<RecognizedLine> = lines.filter { it.isNotEmpty() }.map(::line)

    private fun line(words: List<OCRWord>) = RecognizedLine(
        words.joinToString(" ") { it.text }, words.map { it.box }.reduce(NormalizedRect::union), words.minOf { it.confidence },
    )

    companion object : JSONDecodable<OCRReading> {
        override fun fromJSON(json: JSONValue) =
            OCRReading(json.need("w", Decode.int), json.need("h", Decode.int), json.need("l", Decode.list(Decode.list(OCRWord))))
    }
}

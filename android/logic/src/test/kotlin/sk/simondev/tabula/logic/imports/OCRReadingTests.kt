package sk.simondev.tabula.logic.imports

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.imports.NormalizedRect
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.core.support.TabulaJSON

/** What ML Kit does differently from Vision, on words 20 px high in a picture of 1000 × 1000. */
class OCRReadingTests {
    private val page = NormalizedRect(0.0, 0.0, 1.0, 1.0)

    /** Words 50 px wide, each [gaps] px after the one before. */
    private fun line(vararg words: String, gaps: List<Int> = List(words.size) { 8 }, confidence: Double = 0.9): List<OCRWord> {
        var x = 100
        return words.mapIndexed { index, text ->
            x += if (index == 0) 0 else 50 + gaps[index - 1]
            OCRWord(text, NormalizedRect(x / 1000.0, 0.1, 0.05, 0.02), confidence)
        }
    }
    private fun read(vararg lines: List<OCRWord>) = OCRReading(1000, 1000, lines.toList())
    private fun texts(whole: OCRReading, vararg quarters: OCRReading) = OCRReading.lines(whole, quarters.map { page to it }).map { it.text }

    @Test fun aWideGapIsASeparatorButAColumnOrAnInitialIsNot() {
        texts(read(line("Seminár", "J21", gaps = listOf(16)))) shouldBe listOf("Seminár • J21")
        texts(read(line("Lineárna", "algebra", gaps = listOf(11)))) shouldBe listOf("Lineárna algebra")
        texts(read(line("9:15", "Deutsch", gaps = listOf(30)))) shouldBe listOf("9:15 Deutsch")
        for (initial in listOf("K.", "Ľ.", "Zs.")) texts(read(line("Szabó", initial, gaps = listOf(16)))) shouldBe listOf("Szabó $initial")
    }

    @Test fun theReadingThatKeptTheSpacesWins() {
        val swallowed = listOf(line("vC", confidence = 0.95)[0].copy(box = NormalizedRect(0.1, 0.1, 0.108, 0.02)))
        texts(read(line("v", "C")), read(swallowed)) shouldBe listOf("v C")
        texts(read(line("v", "D")), read(swallowed)) shouldBe listOf("vC") // other letters: the quarter's own text
    }

    @Test fun onlyDoubtfulWordsFallBelowTheParsersLimit() {
        fun confidence(vararg values: Double) =
            OCRReading.lines(read(line("a", "b").mapIndexed { index, word -> word.copy(confidence = values[index]) }), emptyList()).single().confidence
        expect(confidence(0.9, 0.5) >= 0.6 && confidence(0.9, 0.4) < 0.6 && confidence(0.9, 0.9) == 1.0)
    }

    @Test fun emptyLinesAreSkippedAndReadingsRoundTrip() {
        texts(read(emptyList(), line("a"))) shouldBe listOf("a")
        val reading = read(line("Seminár", "J21"))
        TabulaJSON.decode(OCRReading, TabulaJSON.encode(reading)) shouldBe reading
    }
}

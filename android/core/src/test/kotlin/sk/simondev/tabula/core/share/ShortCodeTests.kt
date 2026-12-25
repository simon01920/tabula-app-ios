package sk.simondev.tabula.core.share

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.support.DecodingError

class ShortCodeTests {
    @Test fun alphabetExcludesAmbiguousCharacters() {
        val alphabet = ShortCode.alphabet
        alphabet.length shouldBe 31
        alphabet.toSet().size shouldBe 31
        alphabet.toList() shouldBe alphabet.toList().sorted()
        expect(alphabet.none { it in "0O1IL" })
        expect(alphabet.all { it in '0'..'9' || it in 'A'..'Z' })
    }

    @Test fun randomCodesAreCanonicalAndDeterministic() {
        val a = TestRNG(2026)
        val b = TestRNG(2026)
        repeat(1000) {
            val code = ShortCode.random(a::next)
            ShortCode.random(b::next) shouldBe code
            ShortCode.of(code.rawValue) shouldBe code
        }
        // The mapping from 64-bit draws to symbols: `draw % 31`; with this seed no draw hits the rejection band.
        val rng = TestRNG(2026)
        val check = TestRNG(2026)
        repeat(3) { ShortCode.random(rng::next).rawValue shouldBe String(CharArray(8) { ShortCode.alphabet[check.below(31)] }) }
    }

    @Test fun codesAreUniformlyDistributed() {
        val rng = TestRNG(0x5EED)
        val codes = 20_000
        val counts = IntArray(31)
        val positional = Array(8) { IntArray(31) }
        val seen = HashSet<ShortCode>()
        repeat(codes) {
            val code = ShortCode.random(rng::next)
            seen += code
            code.rawValue.forEachIndexed { position, character ->
                val symbol = ShortCode.alphabet.indexOf(character)
                counts[symbol] += 1
                positional[position][symbol] += 1
            }
        }
        seen.size shouldBe codes // 20 000 codes out of 8.5 × 10¹¹: a collision would point at a broken generator
        val total = codes * 8.0
        val expected = total / 31
        val sigma = sqrt(total * (1.0 / 31) * (30.0 / 31))
        for (count in counts) expect(abs(count - expected) < 5 * sigma, "$count vs $expected")
        // Chi-square, 30 degrees of freedom: 59.7 is the 0.1 % point.
        fun chiSquare(counts: IntArray, expected: Double) = counts.sumOf { (it - expected).pow(2) / expected }
        expect(chiSquare(counts, expected) < 59.7)
        for (position in positional) expect(chiSquare(position, codes / 31.0) < 59.7)
    }

    @Test fun rejectionSamplingDiscardsBiasedDraws() {
        // The largest multiple of 31 below 2⁶⁴ is 2⁶⁴ − 16, so the 16 draws ≥ ULong.MAX − 15 are rejected.
        val max = ULong.MAX_VALUE
        val draws = listOf(max, max - 15u, max - 16u, 0u, 30u, 31u, 61u, 62u, 93u, 1u)
        var calls = 0
        val code = ShortCode.random { draws[calls++].toLong() }
        code.rawValue shouldBe draws.drop(2).map { ShortCode.alphabet[(it % 31u).toInt()] }.joinToString("")
        calls shouldBe 10
    }

    @Test fun normalizeAccepts() {
        val cases = listOf(
            "ABCDEFGH" to "ABCDEFGH", "abcdefgh" to "ABCDEFGH", "abcd-efgh" to "ABCDEFGH", " ab cd ef gh " to "ABCDEFGH",
            "ABCD–EFGH" to "ABCDEFGH", "ABCD‐EFGH" to "ABCDEFGH", "AB\tCD\nEF GH" to "ABCDEFGH", "2345-6789" to "23456789",
            "zyxw-vuts" to "ZYXWVUTS", "\u00A07KX2M9QH\u3000" to "7KX2M9QH", "7kx2-m9qh" to "7KX2M9QH",
        )
        for ((input, expected) in cases) {
            ShortCode.normalize(input)?.rawValue shouldBe expected
            ShortCode.parse(input).rawValue shouldBe expected
        }
    }

    @Test fun normalizeRejects() {
        val inputs = listOf(
            "", "ABCDEFG", "ABCDEFGHJ", "ABCDEFG0", "ABCDEFGO", "ABCDEFG1", "ABCDEFGI", "ABCDEFGL", "abcdefgl", "ABCD_EFG", "ÀBCDEFGH",
            "ＡＢＣＤＥＦＧＨ", "ABCDEFGß", "ABCDEFG\u0000", "ABCD.EFGH", "ABCD/EFGH", "ABC😀EFGH", " ".repeat(100) + "ABCDEFGH",
        )
        for (input in inputs) {
            expect(ShortCode.normalize(input) == null, input)
            failsWith(ShareError.InvalidShortCode) { ShortCode.parse(input) }
        }
    }

    @Test fun strictInitAndFormatting() {
        ShortCode.of("abcdefgh") shouldBe null // lowercase is not canonical
        ShortCode.of("ABCD-EFGH") shouldBe null
        val code = ShortCode.of("7KX2M9QH")!!
        code.formatted shouldBe "7KX2-M9QH"
        ShortCode.normalize(code.formatted) shouldBe code
        Fixture.roundTrip(ShortCode, code) shouldBe code
        Fixture.json(code) shouldBe "\"7KX2M9QH\""
        expectThrows<DecodingError> { Fixture.decode(ShortCode, "\"7kx2m9qh\"") }
    }
}

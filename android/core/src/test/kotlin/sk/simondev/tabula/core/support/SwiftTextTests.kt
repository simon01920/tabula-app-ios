package sk.simondev.tabula.core.support

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.shouldBe

/** Text and number rules of Swift and Foundation, as a probe on Linux Foundation gave them (2027-01-01). */
class SwiftTextTests {
    /** "a|b|numeric|numeric + caseInsensitive" of `a.compare(b, options:)`. */
    @Test fun numericComparisonEqualsFoundation() {
        val cases = """
            2.A|10.A|-1|-1  2.A|02.A|0|0  2.a|2.A|1|0  a2|A10|1|-1  č|d|-1|-1  č|c|1|1  cz|č|-1|-1  čz|ca|1|1  á1|b|-1|-1  Š|s|-1|1  š|Sz|1|1  ž|z|1|1  Z|a|-1|1
            ß|ss|1|0  ß|st|1|-1  1.|1|1|1  1a|01b|-1|-1  10|9a|1|1  99999999999999999999|100000000000000000000|-1|-1  99999999999999999999|99999999999999999998|1|1
            ٣|4|1|1  a1b2|a1b10|-1|-1  a01b2|a1b10|-1|-1  a01b1|a1b1|0|0  é|f|-1|-1  é|e1|1|1  й|и|1|1  Й|к|-1|-1  ガ|カ|1|1  ł|m|1|1  A|a|-1|0  _|A|1|-1  _|a|-1|-1  Z|_|-1|1
            I|ı|-1|-1  İ|i|-1|1  ﬁ|fi|1|0  1-2|1-10|-1|-1  1.10|1.9|1|1  0|00|0|0  a0|a|1|1
        """.trim().split(Regex("\\s{2,}"))
        for (case in cases + listOf("Café|Cafe\u0301|0|0", "😀|\uFFFD|1|1")) {
            val (a, b, plain, ignoringCase) = case.split("|")
            fun sign(value: Int) = Integer.signum(value).toString()
            expect(sign(compareNumeric(a, b)) == plain && sign(compareNumeric(a, b, ignoreCase = true)) == ignoringCase, case)
            expect(sign(compareNumeric(b, a)) == sign(-plain.toInt()), case)
        }
    }

    @Test fun decomposedTextSortsLikeComposed() {
        // "é" (U+00E9) is after "z" and before "ž"; the decomposed form starts with "e".
        listOf("ž", "e\u0301a", "z", "e", "éb").sortedCanonically() shouldBe listOf("e", "z", "e\u0301a", "éb", "ž")
        listOf("\uFFFD", "😀").sortedCanonically() shouldBe listOf("\uFFFD", "😀")
    }

    @Test fun splittingGoesByCharacters() {
        "  a\u00A0 b\r\nc\u2003".collapsed() shouldBe "a b c"
        "".collapsed() shouldBe ""
        // A mark belongs to the character before it, also after a space.
        "a \u0301b".collapsed() shouldBe "a b"
        "e\u0301te\u0301 1".partsWhere { !isLetter(it) } shouldBe listOf("e\u0301te\u0301")
        "x👩‍🏫y".partsWhere { !isLetter(it) } shouldBe listOf("x", "y")
    }

    @Test fun numbersAreReadAsInSwift() {
        listOf("1.", ".5", "1e3", "-1", "+1", " 1", "1 ", "1e", "", "1d", "1f", "nan", "inf", "1e400", "٣").map { it.swiftDouble() } shouldBe
            listOf(1.0, 0.5, 1000.0, -1.0, 1.0, null, null, null, null, null, null, null, null, null, null)
        listOf(0.5, 1.5, 2.5, -0.5, -2.5, 0.49999999999999994, 2147483647.4, 2147483647.5, 1e300, Double.NaN).map(::roundedInt) shouldBe
            listOf(1, 2, 3, -1, -3, 0, Int.MAX_VALUE, null, null, null)
    }

    @Test fun theStrictParserKeepsTheFormOfNumbers() {
        fun number(text: String) = runCatching { TabulaJSON.parse(text.toByteArray(), strict = true, keepsNumberForm = true) }.getOrNull()
        listOf("5", "5.0", "1e3", "007", ".5", "-0", "9223372036854775808", "1e400", "-", "1-2", "+5").map(::number) shouldBe listOf(
            JSONValue.Integer(5), JSONValue.Real(5.0), JSONValue.Real(1000.0), JSONValue.Integer(7), JSONValue.Real(0.5), JSONValue.Integer(0),
            JSONValue.Real(9223372036854775808.0), null, null, null, JSONValue.Real(5.0),
        )
    }
}

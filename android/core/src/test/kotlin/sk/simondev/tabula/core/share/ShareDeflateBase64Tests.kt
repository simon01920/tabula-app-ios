package sk.simondev.tabula.core.share

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.TestRNG
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.failsWith
import sk.simondev.tabula.core.shouldBe

class ShareDeflateBase64Tests {
    @Test fun deflateRoundTripsRandomAndRepetitiveData() {
        val rng = TestRNG(3)
        for (length in listOf(0, 1, 2, 100, 4096, 16_383, 16_384, 16_385, 70_000)) {
            val random = ByteArray(length) { rng.next().toByte() }
            val repetitive = ByteArray(length) { (it % 7).toByte() }
            for (input in listOf(random, repetitive)) {
                assertArrayEquals(input, ShareDeflate.decompress(ShareDeflate.compress(input), maxOutput = maxOf(length, 1)))
            }
        }
    }

    @Test fun rawStreamHasNoZlibHeader() {
        val compressed = ShareDeflate.compress("hello hello hello".toByteArray())
        // A zlib stream would start with 0x78; raw DEFLATE starts with a block header.
        expect(compressed[0] != 0x78.toByte())
        failsWith(ShareError.DecompressionFailed) { ShareDeflate.decompress(byteArrayOf(0x78, 0x9C.toByte(), 3, 0), maxOutput = 100) }
        failsWith(ShareError.DecompressionFailed) { ShareDeflate.decompress(ByteArray(0), maxOutput = 100) }
    }

    @Test fun outputCapIsExact() {
        val input = ByteArray(50_000) { 0x41 }
        val compressed = ShareDeflate.compress(input)
        assertArrayEquals(input, ShareDeflate.decompress(compressed, maxOutput = 50_000))
        failsWith(ShareError.DecompressedTooLarge) { ShareDeflate.decompress(compressed, maxOutput = 49_999) }
    }

    @Test fun base64urlVectors() {
        for ((plain, encoded) in listOf("" to "", "f" to "Zg", "fo" to "Zm8", "foo" to "Zm9v", "foob" to "Zm9vYg", "fooba" to "Zm9vYmE", "foobar" to "Zm9vYmFy")) {
            Base64URL.encode(plain.toByteArray()) shouldBe encoded
            String(Base64URL.decode(encoded.toByteArray())!!) shouldBe plain
        }
    }

    @Test fun base64urlUsesTheURLAlphabetAndIsStrict() {
        val bytes = byteArrayOf(0xFB.toByte(), 0xFF.toByte())
        Base64URL.encode(bytes) shouldBe "-_8"
        assertArrayEquals(bytes, Base64URL.decode("-_8".toByteArray()))
        for (bad in listOf("Zg==", "Zh", "Zm9", "+/8", "Zm 9v", "A", "Zm9vY", "Zm9v\n", "Zm9vÄ")) {
            expect(Base64URL.decode(bad.toByteArray()) == null, bad)
        }
        val rng = TestRNG(4)
        for (length in 0 until 200) {
            val random = ByteArray(length) { rng.next().toByte() }
            val text = Base64URL.encode(random)
            expect(text.none { it in "=+/" })
            assertArrayEquals(random, Base64URL.decode(text.toByteArray()))
        }
    }

    @Test fun textPolicySanitizer() {
        ShareText.sanitize("a\u202Eb\u0000c", limit = 100) shouldBe ShareText.Sanitized("abc", removedCharacters = true, shortened = false)
        val short = ShareText.sanitize("ab👩‍🔬", limit = 4)
        expect(short.text == "ab" && short.shortened) // the 3-scalar emoji is not split
        ShareText.sanitize("x\r\ny", limit = 10, kind = ShareText.Kind.multiLine).text shouldBe "x\ny"
        ShareText.sanitize("x\ty", limit = 10).text shouldBe "x y"
        ShareText.sanitize("plain", limit = 10) shouldBe ShareText.Sanitized("plain", removedCharacters = false, shortened = false)
    }

    /** Not in the Swift tests: a Kotlin string can hold half a surrogate pair, which has no UTF-8 form. */
    @Test fun loneSurrogatesAreRemoved() {
        ShareText.sanitize("a\uD83Db", limit = 10).text shouldBe "ab"
    }
}

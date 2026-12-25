package sk.simondev.tabula.core.share

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.model.ValidationIssue
import sk.simondev.tabula.core.model.validate
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.support.TabulaJSON

/**
 * Seeded fuzzing of the decode pipeline. Every input must either decode to a valid payload — which then must re-encode
 * losslessly and import as an error-free database — or throw a typed `ShareError`. Any other exception fails the test.
 */
class ShareFuzzTests {
    /** Tally of outcomes, to show the fuzzer reached every layer. */
    private class Outcomes {
        val errors = sortedMapOf<String, Int>()
        var accepted = 0
        var total = 0

        fun run(envelope: String) {
            total += 1
            val payload = try {
                ShareCodec.decode(envelope)
            } catch (error: ShareError) {
                errors.merge(error::class.simpleName!!, 1, Int::plus)
                return
            }
            accepted += 1
            ShareCodec.decode(ShareCodec.encode(payload).text) shouldBe payload
            val (db, _) = ShareFixture.importIntoEmptyDatabase(payload)
            db.validate().filter { it.severity == ValidationIssue.Severity.error } shouldBe emptyList()
        }

        fun report(name: String) = println("SHARE-FUZZ $name: $total inputs, accepted $accepted, errors $errors")
    }

    private val baseJSON: ByteArray =
        ShareCodec.canonicalJSON(ShareFixture.payload(ShareFixture.secondary(), ShareFixture.secondaryTimetableID, includeTasks = true))

    private fun TestRNG.bytes(count: Int) = ByteArray(count) { next().toByte() }

    private fun TestRNG.flipBits(bytes: ByteArray, count: Int) = repeat(count) {
        val index = below(bytes.size)
        bytes[index] = (bytes[index].toInt() xor (1 shl below(8))).toByte()
    }

    @Test fun randomTextAndBytes() {
        val rng = TestRNG(0xF022_0001)
        val outcomes = Outcomes()
        val alphabet = "0123456789.ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz-_=+/ "
        repeat(400) {
            val text = String(CharArray(rng.below(300)) { alphabet[rng.below(alphabet.length)] })
            outcomes.run(text)
            outcomes.run("1." + text.filter { Base64URL.value(it.code.toByte()) != null })
        }
        repeat(200) { outcomes.run("1." + Base64URL.encode(rng.bytes(1 + rng.below(2000)))) } // random bytes as the compressed stream
        repeat(100) { outcomes.run(ShareFixture.envelope(rng.bytes(rng.below(500)))) } // random bytes as the JSON
        outcomes.report("random")
        outcomes.total shouldBe 1100
        outcomes.accepted shouldBe 0
    }

    @Test fun truncationsAndBitFlips() {
        val rng = TestRNG(0xF022_0002)
        val outcomes = Outcomes()
        val compressed = ShareDeflate.compress(baseJSON)
        val envelope = "1." + Base64URL.encode(compressed)
        repeat(300) { outcomes.run(envelope.take(rng.below(envelope.length))) }
        repeat(400) { // bit flips in the compressed stream
            val bytes = compressed.clone()
            rng.flipBits(bytes, 1 + rng.below(3))
            outcomes.run("1." + Base64URL.encode(bytes))
        }
        repeat(400) { // bit flips in the JSON (reach UTF-8, JSON and validation layers)
            val bytes = baseJSON.clone()
            rng.flipBits(bytes, 1 + rng.below(2))
            outcomes.run(ShareFixture.envelope(bytes))
        }
        outcomes.report("flips")
        outcomes.total shouldBe 1100
        for (layer in listOf("DecompressionFailed", "InvalidUTF8", "MalformedPayload")) {
            expect(outcomes.errors[layer] != null, "fuzzing never reached $layer")
        }
    }

    @Test fun structuralMutations() {
        val rng = TestRNG(0xF022_0003)
        val outcomes = Outcomes()
        val base = TabulaJSON.parse(baseJSON)
        repeat(1000) {
            var value = base
            repeat(1 + rng.below(3)) { value = mutated(value, rng, depth = 0) }
            outcomes.run(ShareFixture.envelope(TabulaJSON.encode(value)))
        }
        outcomes.report("structural")
        outcomes.total shouldBe 1000
        expect(outcomes.accepted > 0) // harmless mutations (e.g. an unknown key) must still decode
        expect(outcomes.errors.size >= 6, "too few distinct error kinds: ${outcomes.errors.keys}")
    }

    /** Replaces, deletes or duplicates a random node of the JSON tree with hostile values. */
    private fun mutated(value: JSONValue, rng: TestRNG, depth: Int): JSONValue {
        val descend = depth < 6 && rng.below(4) != 0
        return when {
            value is JSONValue.Object && descend && value.members.isNotEmpty() -> {
                val key = value.members.keys.sorted().let { it[rng.below(it.size)] }
                JSONValue.Object(when (rng.below(6)) {
                    0 -> value.members - key
                    1 -> value.members + ("zz${rng.below(10)}" to hostile(rng))
                    else -> value.members + (key to mutated(value.members.getValue(key), rng, depth + 1))
                })
            }
            value is JSONValue.Array && descend && value.items.isNotEmpty() -> {
                val index = rng.below(value.items.size)
                JSONValue.Array(when (rng.below(5)) {
                    0 -> value.items.filterIndexed { i, _ -> i != index }
                    1 -> value.items + value.items[index]
                    else -> value.items.with(index) { mutated(this, rng, depth + 1) }
                })
            }
            // Same-type tweaks get past the JSON shape check and exercise validation.
            value is JSONValue.Integer && rng.below(4) != 0 ->
                JSONValue.Integer(listOf(0, 1, 2, 3, 5, 7, 9, 10, 40, 41, 99, 1439, 1440, 2001, -1, Long.MAX_VALUE)[rng.below(16)])
            value is JSONValue.Text && rng.below(4) != 0 ->
                if (rng.nextBoolean()) hostile(rng) else JSONValue.Text(StringBuilder(value.value).reverse().toString())
            else -> hostile(rng)
        }
    }

    private fun hostile(rng: TestRNG): JSONValue {
        val strings = listOf(
            "", "x", "\u0000", "\u202Eevil", "A".repeat(5000), "08:00", "23:59", "24:00", "2026-02-29", "2028-02-29", "9999-12-31", "#FFFFFF",
            "#GGGGGG", "palette.classic.color.red", "lecture", "zz-future", "w", "b", "f", "iso", "ref", "d", "strict", "compact", "\uFFFF", "👩‍🔬",
            "1.AAAA",
        )
        return when (rng.below(9)) {
            0 -> JSONValue.Null
            1 -> JSONValue.Bool(rng.nextBoolean())
            2 -> JSONValue.Integer(listOf(0, 1, 2, 7, -1, 1439, 1440, 2001, Long.MAX_VALUE, Long.MIN_VALUE)[rng.below(10)])
            3 -> JSONValue.Real(listOf(0.5, -0.0, 1e300, 3.0)[rng.below(4)])
            4, 5 -> JSONValue.Text(strings[rng.below(strings.size)])
            6 -> JSONValue.Array(List(rng.below(4)) { JSONValue.Integer(rng.below(10).toLong()) })
            7 -> JSONValue.Object(mapOf("k" to JSONValue.Text(listOf("w", "d", "n", "b", "f", "iso", "ref")[rng.below(7)]), "n" to JSONValue.Integer(2)))
            else -> JSONValue.Array(emptyList())
        }
    }
}

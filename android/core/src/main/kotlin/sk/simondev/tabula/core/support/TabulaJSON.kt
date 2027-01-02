package sk.simondev.tabula.core.support

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.Instant
import kotlin.math.abs
import kotlin.math.floor

/**
 * The single place that reads and writes JSON bytes for everything Tabula persists or exchanges. The bytes equal those
 * of the iOS app (Foundation's `JSONEncoder` with `.sortedKeys` and `.withoutEscapingSlashes`).
 *
 * - Keys are sorted by UTF-8 bytes, slashes are not escaped, so equal values always produce identical bytes.
 * - Instants are an **integer** number of milliseconds since 1970 (rounded to the nearest). Decoding also accepts
 *   fractional numbers inside [millisecondsRange]; anything else is a [DecodingError]. Encoding an instant outside the
 *   range throws [EncodingError], so the store never writes what it cannot read.
 */
object TabulaJSON {
    /**
     * 0001-01-02T00:00:00.000Z … 9999-12-30T23:59:59.999Z. One day inside `LocalDate`'s years on each side, so every
     * persisted instant has a wall-clock date in every time zone.
     */
    val millisecondsRange: LongRange = -62_135_510_400_000..253_402_214_399_999

    /**
     * Deepest array/object nesting accepted. Real databases need ≤ 8 levels; 64 leaves room for nested unknown fields
     * of newer versions. The parser and the tree codecs recurse per level, so deeper (hostile) input is refused by the
     * iterative [nestingDepth] first.
     */
    const val maxNestingDepth = 64

    /** Canonical bytes. [pretty] writes the indented form of backups. */
    fun encode(value: JSONEncodable, pretty: Boolean = false): ByteArray = encodeToString(value, pretty).toByteArray()

    fun encodeToString(value: JSONEncodable, pretty: Boolean = false): String =
        StringBuilder(1024).also { write(value.toJSON(), it, if (pretty) 0 else -1) }.toString()

    /** Decodes [data] as [type]. Safe for untrusted bytes: depth is checked before anything recurses. */
    fun <T> decode(type: JSONDecodable<T>, data: ByteArray): T = type.fromJSON(parse(data))

    /** The tree of [data] with the leniency of Foundation's decoder: the first of duplicate keys wins, trailing commas pass. */
    fun parse(data: ByteArray): JSONValue = parse(data, strict = false)

    /**
     * [strict]: the rules of iOS `SyncJSONParser` (the last duplicate key wins, no trailing commas). [lastKeyWins] alone: `JSONSerialization`.
     * [keepsNumberForm]: as `SyncJSONParser`, "5.0" and "1e3" stay `Real`, and forms like "007" or ".5" are numbers.
     * [marksBroken]: Foundation's decoder reads a number or string only when asked for it, so a broken one ("007", an invalid escape) spoils
     * only its own field, or the object whose key it is. Here that is [broken], which no decoder accepts.
     */
    internal fun parse(
        data: ByteArray, strict: Boolean, lastKeyWins: Boolean = strict, keepsNumberForm: Boolean = false, marksBroken: Boolean = false,
    ): JSONValue {
        checkNestingDepth(data)
        val text = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString()
        } catch (_: CharacterCodingException) {
            throw DecodingError("Invalid UTF-8")
        }
        return Parser(text, strict, lastKeyWins, keepsNumberForm, marksBroken).document()
    }

    /** See `marksBroken` in [parse]. */
    internal val broken = JSONValue.Real(Double.NaN)

    // Dates

    /** Whole milliseconds since 1970 (nearest, ties away from zero), or null outside [millisecondsRange]. */
    fun checkedMilliseconds(date: Instant): Long? {
        if (date.epochSecond !in -100_000_000_000..300_000_000_000) return null
        val rest = date.nano % 1_000_000
        val up = if (date.epochSecond >= 0) rest >= 500_000 else rest > 500_000
        return (date.epochSecond * 1000 + date.nano / 1_000_000 + if (up) 1 else 0).takeIf { it in millisecondsRange }
    }

    /** Like [checkedMilliseconds], clamped to [millisecondsRange]. */
    fun milliseconds(date: Instant): Long = checkedMilliseconds(date)
        ?: if (date.epochSecond > 0) millisecondsRange.last else millisecondsRange.first

    fun date(milliseconds: Long): Instant = Instant.ofEpochMilli(milliseconds)

    /** [value] milliseconds rounded to whole ones (ties away from zero) when finite and in range. */
    internal fun checkedMilliseconds(value: Double): Long? {
        val rounded = floor(abs(value) + 0.5) * if (value < 0) -1 else 1
        return if (rounded >= millisecondsRange.first && rounded <= millisecondsRange.last) rounded.toLong() else null
    }

    // Nesting guard

    /** Maximum nesting of arrays/objects outside strings (iterative); stops early and returns `limit + 1` beyond [limit]. */
    fun nestingDepth(data: ByteArray, limit: Int): Int {
        var depth = 0
        var deepest = 0
        var inString = false
        var escaped = false
        for (byte in data) {
            val char = byte.toInt().toChar()
            if (inString) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> inString = false
                }
                continue
            }
            when (char) {
                '"' -> inString = true
                '[', '{' -> {
                    depth += 1
                    deepest = maxOf(deepest, depth)
                    if (deepest > limit) return limit + 1
                }
                ']', '}' -> depth -= 1
                else -> {}
            }
        }
        return deepest
    }

    /** Throws [DecodingError] when [data] nests deeper than [limit]. */
    fun checkNestingDepth(data: ByteArray, limit: Int = maxNestingDepth) {
        if (nestingDepth(data, limit) > limit) throw DecodingError("JSON nests deeper than $limit levels")
    }

    // Writer. `indent` < 0 = compact.

    private fun write(value: JSONValue, out: StringBuilder, indent: Int) {
        when (value) {
            JSONValue.Null -> out.append("null")
            is JSONValue.Bool -> out.append(value.value)
            is JSONValue.Integer -> out.append(value.value)
            is JSONValue.Real -> out.append(number(value.value))
            is JSONValue.Text -> writeString(value.value, out)
            is JSONValue.Array -> writeItems(value.items, '[', ']', out, indent) { item, inner -> write(item, out, inner) }
            is JSONValue.Object -> {
                val entries = value.members.entries.sortedWith { a, b -> compareScalars(a.key, b.key) }
                writeItems(entries, '{', '}', out, indent) { (key, member), inner ->
                    writeString(key, out)
                    out.append(if (indent < 0) ":" else " : ")
                    write(member, out, inner)
                }
            }
        }
    }

    private inline fun <T> writeItems(
        items: Collection<T>, open: Char, close: Char, out: StringBuilder, indent: Int, item: (T, Int) -> Unit,
    ) {
        out.append(open)
        val inner = if (indent < 0) -1 else indent + 1
        items.forEachIndexed { index, value ->
            if (index > 0) out.append(',')
            newline(out, inner)
            item(value, inner)
        }
        // Foundation leaves an empty line inside empty containers.
        if (items.isEmpty() && indent >= 0) out.append('\n')
        newline(out, indent)
        out.append(close)
    }

    private fun newline(out: StringBuilder, indent: Int) {
        if (indent < 0) return
        out.append('\n')
        repeat(indent) { out.append("  ") }
    }

    private fun writeString(text: String, out: StringBuilder) {
        out.append('"')
        for (char in text) {
            when (char) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (char < ' ') out.append("\\u00").append(char.code.toString(16).padStart(2, '0')) else out.append(char)
            }
        }
        out.append('"')
    }

    /**
     * [value] as Swift writes a `Double` (shortest digits that read back, exponent form below 1e-4 and above 2^53)
     * without a trailing `.0`. Own code because `Double.toString` differs in format and, before JDK 19, in digits.
     */
    internal fun number(value: Double): String {
        if (!value.isFinite()) throw EncodingError("Unable to encode $value")
        val sign = if (1 / value < 0 || value < 0) "-" else ""
        val magnitude = abs(value)
        if (magnitude == 0.0) return sign + "0"
        val exact = BigDecimal(magnitude)
        val shortest = (1..17).firstNotNullOf { precision ->
            listOf(RoundingMode.HALF_EVEN, RoundingMode.DOWN, RoundingMode.UP)
                .map { exact.round(MathContext(precision, it)) }.firstOrNull { it.toDouble() == magnitude }
        }
        val exponent = shortest.precision() - shortest.scale() - 1
        if (exponent >= -4 && magnitude <= 9_007_199_254_740_992.0) return sign + shortest.stripTrailingZeros().toPlainString()
        val digits = shortest.unscaledValue().toString().trimEnd('0')
        val mantissa = digits.take(1) + if (digits.length > 1) "." + digits.drop(1) else ""
        return "$sign${mantissa}e${if (exponent < 0) "-" else "+"}${abs(exponent).toString().padStart(2, '0')}"
    }

    // Parser

    private class Parser(
        private val text: String, private val strict: Boolean, private val lastKeyWins: Boolean, private val keepsNumberForm: Boolean,
        private val marksBroken: Boolean,
    ) {
        private var index = 0

        fun document(): JSONValue {
            if (!strict && text.startsWith('\uFEFF')) index = 1
            skipWhitespace()
            val value = value()
            skipWhitespace()
            if (index != text.length) fail("trailing characters")
            return value
        }

        private fun fail(reason: String): Nothing = throw DecodingError("JSON parse error at character $index: $reason")

        private fun peek(): Char = if (index < text.length) text[index] else fail("unexpected end")

        private fun skipWhitespace() {
            while (index < text.length && text[index] in " \t\n\r") index += 1
        }

        private fun value(): JSONValue = when (peek()) {
            '{' -> objectValue()
            '[' -> arrayValue()
            '"' -> orBroken({ JSONValue.Text(string()) }) { skipString() }
            't' -> literal("true", JSONValue.Bool(true))
            'f' -> literal("false", JSONValue.Bool(false))
            'n' -> literal("null", JSONValue.Null)
            else -> orBroken(::number) { skipNumber() }
        }

        /** [read], or with [marksBroken] the whole token [skip]ped. */
        private inline fun orBroken(read: () -> JSONValue, skip: () -> Unit): JSONValue {
            val start = index
            return try {
                read()
            } catch (error: DecodingError) {
                if (!marksBroken) throw error
                index = start
                skip()
                broken
            }
        }

        private fun skipString() {
            index += 1
            while (peek() != '"') {
                val isCode = text.startsWith("\\u", index)
                if (isCode && '"' in text.substring(index, minOf(index + 6, text.length))) fail("invalid \\u escape")
                index += if (isCode) 6 else if (text[index] == '\\') 2 else 1
            }
            index += 1
        }

        private fun skipNumber() {
            if (peek() != '-' && text[index] !in '0'..'9') fail("unexpected character")
            while (index < text.length && (text[index] in '0'..'9' || text[index] in "+-.eE")) index += 1
        }

        private fun literal(word: String, value: JSONValue): JSONValue {
            if (!text.startsWith(word, index)) fail("invalid literal")
            index += word.length
            return value
        }

        /** After an element: true when another one follows, false when [close] was read. */
        private fun continues(close: Char): Boolean {
            skipWhitespace()
            if (peek() == close) { index += 1; return false }
            if (peek() != ',') fail("expected ',' or '$close'")
            index += 1
            skipWhitespace()
            if (!strict && peek() == close) { index += 1; return false }
            return true
        }

        private fun objectValue(): JSONValue {
            index += 1
            val members = LinkedHashMap<String, JSONValue>()
            var isBroken = false
            skipWhitespace()
            if (peek() == '}') { index += 1; return JSONValue.Object(members) }
            do {
                if (peek() != '"') fail("expected key")
                val key = (orBroken({ JSONValue.Text(string()) }) { skipString() } as? JSONValue.Text)?.value
                skipWhitespace()
                if (peek() != ':') fail("expected ':'")
                index += 1
                skipWhitespace()
                val value = value()
                if (key == null) isBroken = true else if (lastKeyWins || key !in members) members[key] = value
            } while (continues('}'))
            return if (isBroken) broken else JSONValue.Object(members)
        }

        private fun arrayValue(): JSONValue {
            index += 1
            val items = ArrayList<JSONValue>()
            skipWhitespace()
            if (peek() == ']') { index += 1; return JSONValue.Array(items) }
            do items.add(value()) while (continues(']'))
            return JSONValue.Array(items)
        }

        private fun string(): String {
            index += 1
            val start = index
            while (peek() != '"' && text[index] != '\\' && text[index] >= ' ') index += 1
            if (text[index] == '"') return text.substring(start, index++)
            val out = StringBuilder(text.substring(start, index))
            while (true) {
                val char = peek()
                index += 1
                when {
                    char == '"' -> return out.toString()
                    char < ' ' -> fail("control character in string")
                    char != '\\' -> out.append(char)
                    else -> {
                        val escape = peek()
                        index += 1
                        when (escape) {
                            '"', '\\', '/' -> out.append(escape)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                val code = hex4()
                                out.append(code)
                                if (code.isLowSurrogate()) fail("lone surrogate")
                                if (code.isHighSurrogate()) {
                                    if (!text.startsWith("\\u", index)) fail("lone surrogate")
                                    index += 2
                                    out.append(hex4().also { if (!it.isLowSurrogate()) fail("invalid surrogate pair") })
                                }
                            }
                            else -> fail("invalid escape")
                        }
                    }
                }
            }
        }

        private fun hex4(): Char {
            var code = 0
            repeat(4) {
                val digit = when (val char = peek()) {
                    in '0'..'9' -> char - '0'
                    in 'a'..'f' -> char - 'a' + 10
                    in 'A'..'F' -> char - 'A' + 10
                    else -> fail("invalid \\u escape")
                }
                code = code * 16 + digit
                index += 1
            }
            return code.toChar()
        }

        private fun digits(): Int {
            val start = index
            while (index < text.length && text[index] in '0'..'9') index += 1
            return (index - start).also { if (it == 0) fail("invalid value") }
        }

        private fun number(): JSONValue {
            val start = index
            if (keepsNumberForm) {
                while (index < text.length && (text[index] in '0'..'9' || text[index] in ".eE+-")) index += 1
                val token = text.substring(start, index)
                if (token.removePrefix("-").all { it in '0'..'9' }) token.toLongOrNull()?.let { return JSONValue.Integer(it) }
                return JSONValue.Real(token.swiftDouble() ?: fail("invalid number"))
            }
            if (peek() == '-') index += 1
            val leadingZero = peek() == '0'
            if (digits() > 1 && leadingZero) fail("leading zero")
            if (index < text.length && text[index] == '.') { index += 1; digits() }
            if (index < text.length && text[index] in "eE") {
                index += 1
                if (peek() in "+-") index += 1
                digits()
            }
            if (marksBroken && index < text.length && (text[index] in '0'..'9' || text[index] in "+-.eE")) fail("invalid number")
            val token = text.substring(start, index)
            token.toLongOrNull()?.let { return JSONValue.Integer(it) }
            val double = token.toDouble()
            if (!double.isFinite()) fail("number out of range")
            // Foundation reads `5.0` and `5e0` as the integer 5.
            if (double % 1.0 != 0.0 || abs(double) >= 9.2e18) return JSONValue.Real(double)
            val exact = if (token.length <= 40) runCatching { BigDecimal(token).longValueExact() }.getOrNull() else null
            return JSONValue.Integer(exact ?: double.toLong())
        }
    }
}

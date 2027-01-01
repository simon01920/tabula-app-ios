package sk.simondev.tabula.core.support

import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.truncate

/**
 * Orders by Unicode scalar value (= UTF-8 byte order), like Swift's `String <`. Kotlin's `<` compares UTF-16 units,
 * which sorts emoji before U+E000…U+FFFF. Use it wherever the order is persisted, hashed or shared.
 */
fun compareScalars(a: String, b: String): Int {
    fun rank(c: Char): Int = when {
        c.code >= 0xE000 -> c.code - 0x800
        c.code >= 0xD800 -> c.code + 0x2000
        else -> c.code
    }
    for (i in 0 until minOf(a.length, b.length)) {
        if (a[i] != b[i]) return rank(a[i]) - rank(b[i])
    }
    return a.length - b.length
}

/** Strings in Swift `sorted()` order. */
fun Iterable<String>.sortedByScalars(): List<String> = sortedWith(::compareScalars)

/** Swift's `String <` for text that may hold decomposed accents (school sync keeps them as sent): "e´" sorts as "é". */
fun compareCanonical(a: String, b: String): Int = compareScalars(nfc(a), nfc(b))

/** Strings in Swift `sorted()` order, see [compareCanonical]. */
fun Iterable<String>.sortedCanonically(): List<String> = sortedWith(::compareCanonical)

fun <T> Comparator<T>.thenByCanonical(selector: (T) -> String): Comparator<T> =
    thenComparator { a, b -> compareCanonical(selector(a), selector(b)) }

internal fun nfc(text: String): String = if (text.all { it < '\u0300' }) text else Normalizer.normalize(text, Normalizer.Form.NFC)

/**
 * Foundation `a.compare(b, options: [.numeric])`, with [ignoreCase] also `.caseInsensitive`: runs of ASCII digits compare as
 * numbers ("2.A" before "10.A", "02" = "2"), an accented letter comes directly after its plain one.
 */
fun compareNumeric(a: String, b: String, ignoreCase: Boolean = false): Int {
    fun key(text: String): String {
        val folded = if (ignoreCase) text.map { if (it == 'ı') "ı" else it.uppercase().lowercase() }.joinToString("") else text
        return Normalizer.normalize(folded, Normalizer.Form.NFD)
    }
    fun isDigit(c: Char) = c in '0'..'9'
    fun run(text: String, from: Int): Int {
        var end = from
        while (end < text.length && isDigit(text[end])) end += 1
        return end
    }
    val x = key(a)
    val y = key(b)
    var i = 0
    var j = 0
    while (i < x.length && j < y.length) {
        if (isDigit(x[i]) && isDigit(y[j])) {
            val endX = run(x, i)
            val endY = run(y, j)
            val m = x.substring(i, endX).trimStart('0')
            val n = y.substring(j, endY).trimStart('0')
            if (m.length != n.length) return m.length - n.length
            m.compareTo(n).let { if (it != 0) return it }
            i = endX
            j = endY
        } else {
            val p = x.codePointAt(i)
            val q = y.codePointAt(j)
            if (p != q) return p.compareTo(q)
            i += Character.charCount(p)
            j += Character.charCount(q)
        }
    }
    return (x.length - i).compareTo(y.length - j)
}

private val decimal = Regex("[+-]?([0-9]+\\.?[0-9]*|\\.[0-9]+)([eE][+-]?[0-9]+)?")

/** Swift `Double(text)` for decimal numbers; null for everything else (also "nan", "inf" and hexadecimal) and beyond the range. */
fun String.swiftDouble(): Double? = if (matches(decimal)) toDouble().takeIf { it.isFinite() } else null

/** Swift `Int(value.rounded())` (ties away from zero); null where that does not fit. */
fun roundedInt(value: Double): Int? {
    val whole = truncate(value)
    val rounded = if (abs(value - whole) >= 0.5) whole + (if (value < 0) -1 else 1) else whole
    return if (rounded >= Int.MIN_VALUE && rounded <= Int.MAX_VALUE) rounded.toInt() else null
}

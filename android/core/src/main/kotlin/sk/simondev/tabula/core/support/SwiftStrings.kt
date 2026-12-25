package sk.simondev.tabula.core.support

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

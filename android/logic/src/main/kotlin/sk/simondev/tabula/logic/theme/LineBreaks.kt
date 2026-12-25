package sk.simondev.tabula.logic.theme

/** iOS never leaves one short word alone on the last line: it takes the word before along. */
fun keepingLastWords(text: String): String {
    val last = text.lastIndexOf(' ')
    val before = text.lastIndexOf(' ', last - 1)
    return if (last <= 0 || before <= 0 || text.length - before > 24 || text.indexOf(' ') == before) text else text.replaceRange(last, last + 1, "\u00A0")
}

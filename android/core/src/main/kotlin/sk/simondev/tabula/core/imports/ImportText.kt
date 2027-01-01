package sk.simondev.tabula.core.imports

import java.text.Normalizer
import sk.simondev.tabula.core.support.characters
import sk.simondev.tabula.core.support.parts
import sk.simondev.tabula.core.support.trimBlank

object ImportText {
    fun fold(text: String): String = foldCharacters(text).trimBlank()

    /** [folding] plus the letters without a decomposition. */
    private fun foldCharacters(text: String): String {
        val plain = folding(text)
        return if (plain.none { it in manual }) plain else plain.map { manual[it] ?: it }.joinToString("")
    }

    /**
     * Foundation `folding(options: [.caseInsensitive, .diacriticInsensitive])`. It strips marks from Latin, Greek and Cyrillic letters
     * only ("ガ" keeps its own).
     */
    fun folding(text: String): String {
        // Through upper case: "ß" and ligatures fold to two letters. "ı" has no case of its own there, as in Foundation.
        val folded = text.split('ı').joinToString("ı") { it.uppercase().lowercase() }.replace('ς', 'σ').replace("ß", "ss")
        if (folded.all { it < '\u0080' }) return folded
        val out = StringBuilder(folded.length)
        for (c in Normalizer.normalize(folded, Normalizer.Form.NFD)) {
            val isMark = c in '\u0300'..'\u036F' || c in '\u0483'..'\u0487'
            if (!(isMark && out.isNotEmpty() && out.last() < '\u2000')) out.append(c)
        }
        return Normalizer.normalize(out, Normalizer.Form.NFC)
    }

    private val manual = mapOf('ł' to 'l', 'đ' to 'd', 'ı' to 'i', 'ø' to 'o')

    fun singleScript(text: String): String {
        if (text.none { it in '\u0400'..'\u04FF' }) return text
        return text.split(' ').joinToString(" ") { word ->
            if (word.none { it.isLetter() && it.code < 0x250 }) word else word.map { cyrillicLookAlikes[it] ?: it }.joinToString("")
        }
    }

    private val cyrillicLookAlikes = "АВЕКМНОРСТХаеорсух".zip("ABEKMHOPCTXaeopcyx").toMap()

    fun lookAlikeFold(text: String): String = fold(text).map { lookAlikes[it] ?: it }.joinToString("")

    private val lookAlikes = mapOf('o' to '0', 'l' to '1', 'i' to '1')

    private fun foldLookAlikes(character: String): String = foldCharacters(character).map { lookAlikes[it] ?: it }.joinToString("")

    fun verbatimSpan(needle: String, text: String): String? {
        val source = text.characters()
        val folded = ArrayList<String>()
        val owner = ArrayList<Int>()
        source.forEachIndexed { index, character ->
            for (piece in foldLookAlikes(character).characters()) {
                folded += piece
                owner += index
            }
        }
        val target = needle.characters().flatMap { foldLookAlikes(it).characters() }
        if (target.size < 2) return null
        val start = java.util.Collections.indexOfSubList(folded, target)
        if (start < 0) return null
        return source.subList(owner[start], owner[start + target.size - 1] + 1).joinToString("")
    }
}

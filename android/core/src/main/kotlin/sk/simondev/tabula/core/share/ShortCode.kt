package sk.simondev.tabula.core.share

import java.security.SecureRandom
import sk.simondev.tabula.core.support.Decode
import sk.simondev.tabula.core.support.DecodingError
import sk.simondev.tabula.core.support.JSONDecodable
import sk.simondev.tabula.core.support.JSONEncodable
import sk.simondev.tabula.core.support.JSONValue

@JvmInline
value class ShortCode private constructor(val rawValue: String) : Comparable<ShortCode>, JSONEncodable {
    /** `XXXX-XXXX`. */
    val formatted: String get() = "${rawValue.take(4)}-${rawValue.takeLast(4)}"

    override fun toString(): String = rawValue
    override fun compareTo(other: ShortCode): Int = rawValue.compareTo(other.rawValue)
    override fun toJSON() = JSONValue.Text(rawValue)

    companion object : JSONDecodable<ShortCode> {
        /** No 0, 1, I, L, O: nothing that is easily misread. */
        const val alphabet = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
        const val length = 8
        const val maxInputLength = 64

        /** The canonical form only; null for anything else. */
        fun of(rawValue: String): ShortCode? =
            if (rawValue.length == length && rawValue.all { it in alphabet }) ShortCode(rawValue) else null

        /** Reads what a person typed: any case, with spaces and dashes. */
        fun normalize(input: String): ShortCode? {
            if (ShareText.length(input) > maxInputLength) return null
            val code = StringBuilder()
            for (c in input) {
                if (isWhitespace(c) || isDash(c)) continue
                if (c > '\u007F') return null
                code.append(c.uppercaseChar())
                if (code.length > length) return null
            }
            return of(code.toString())
        }

        fun parse(input: String): ShortCode = normalize(input) ?: throw ShareError.InvalidShortCode

        /** [next] returns 64 random bits. Draws that would favour some symbols are skipped. */
        fun random(next: () -> Long = SecureRandom()::nextLong): ShortCode {
            val count = alphabet.length.toULong()
            val limit = ULong.MAX_VALUE - ULong.MAX_VALUE % count
            val code = StringBuilder(length)
            while (code.length < length) {
                val draw = next().toULong()
                if (draw < limit) code.append(alphabet[(draw % count).toInt()])
            }
            return ShortCode(code.toString())
        }

        override fun fromJSON(json: JSONValue): ShortCode =
            of(Decode.string.fromJSON(json)) ?: throw DecodingError("Invalid share code")

        private fun isDash(c: Char): Boolean = c == '-' || c in '\u2010'..'\u2015' || c == '\u2212'
    }
}

/** Unicode `White_Space`. */
internal fun isWhitespace(c: Char): Boolean = Character.isSpaceChar(c) || c in '\t'..'\r' || c == '\u0085'

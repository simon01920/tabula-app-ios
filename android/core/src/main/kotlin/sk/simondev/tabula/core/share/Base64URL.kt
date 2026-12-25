package sk.simondev.tabula.core.share

import java.util.Base64

object Base64URL {
    /** The value of one base64url character, or null. */
    fun value(byte: Byte): Int? = when (val c = byte.toInt().toChar()) {
        in 'A'..'Z' -> c - 'A'
        in 'a'..'z' -> c - 'a' + 26
        in '0'..'9' -> c - '0' + 52
        '-' -> 62
        '_' -> 63
        else -> null
    }

    fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    /** Strict: no padding, no other characters, unused bits zero. Own code because `java.util.Base64` accepts more. */
    fun decode(text: ByteArray): ByteArray? {
        if (text.size % 4 == 1) return null
        val out = ByteArray((text.size.toLong() * 3 / 4).toInt())
        var size = 0
        var accumulator = 0
        var bits = 0
        for (byte in text) {
            accumulator = accumulator shl 6 or (value(byte) ?: return null)
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out[size++] = (accumulator shr bits).toByte()
                accumulator = accumulator and ((1 shl bits) - 1)
            }
        }
        // Leftover bits (2 or 4) must be zero for the encoding to be canonical.
        return if (accumulator == 0) out else null
    }
}

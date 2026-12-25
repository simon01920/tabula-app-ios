package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.support.Decode
import sk.simondev.tabula.core.support.DecodingError
import sk.simondev.tabula.core.support.JSONDecodable
import sk.simondev.tabula.core.support.JSONEncodable
import sk.simondev.tabula.core.support.JSONValue

/**
 * A hybrid-logical-clock timestamp: physical milliseconds, a logical counter and the writing node, ordered
 * lexicographically. The clock algorithm is `HybridLogicalClock`.
 *
 * JSON: a fixed-width string whose byte order equals time order, `PPPPPPPPPPPPPPP-LLLLLLLLLL-NNNNNNNNNNNNNNNN` = 15 decimal
 * digits, 10 decimal digits, 16 lowercase hex digits.
 */
data class HLCTimestamp(val physicalMillis: Long, val logical: UInt, val node: ULong) : Comparable<HLCTimestamp>, JSONEncodable {
    init {
        require(physicalMillis in 0..maxPhysicalMillis) { "HLCTimestamp physicalMillis out of range" }
    }

    /** The fixed-width string form. */
    val stringValue: String
        get() = physicalMillis.toString().padStart(15, '0') + "-" + logical.toString().padStart(10, '0') + "-" +
            node.toString(16).padStart(16, '0')

    override fun compareTo(other: HLCTimestamp): Int {
        val physical = physicalMillis.compareTo(other.physicalMillis)
        if (physical != 0) return physical
        val counter = logical.compareTo(other.logical)
        return if (counter != 0) counter else node.compareTo(other.node)
    }

    override fun toString(): String = stringValue
    override fun toJSON() = JSONValue.Text(stringValue)

    companion object : JSONDecodable<HLCTimestamp> {
        /** Largest physical time representable in the 15-digit encoding. */
        const val maxPhysicalMillis = 999_999_999_999_999L
        /** Sorts before every real timestamp. */
        val zero = HLCTimestamp(0, 0u, 0u)
        const val stringLength = 43

        /** Parses the fixed-width string form; null for any other string. */
        fun parse(string: String): HLCTimestamp? {
            if (string.length != stringLength) return null
            for ((index, char) in string.withIndex()) {
                val valid = when {
                    index == 15 || index == 26 -> char == '-'
                    index < 26 -> char in '0'..'9'
                    else -> char in '0'..'9' || char in 'a'..'f'
                }
                if (!valid) return null
            }
            val logical = string.substring(16, 26).toUIntOrNull() ?: return null
            return HLCTimestamp(string.substring(0, 15).toLong(), logical, string.substring(27).toULong(16))
        }

        override fun fromJSON(json: JSONValue): HLCTimestamp =
            Decode.string.fromJSON(json).let { parse(it) ?: throw DecodingError("Invalid HLCTimestamp '$it'") }
    }
}

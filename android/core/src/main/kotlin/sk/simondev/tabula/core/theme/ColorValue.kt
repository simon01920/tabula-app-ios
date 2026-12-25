package sk.simondev.tabula.core.theme

import sk.simondev.tabula.core.support.Decode
import sk.simondev.tabula.core.support.DecodingError
import sk.simondev.tabula.core.support.JSONDecodable
import sk.simondev.tabula.core.support.JSONEncodable
import sk.simondev.tabula.core.support.JSONValue

/** An sRGB colour with channels 0…255. JSON: `"#RRGGBB"` when opaque, else `"#RRGGBBAA"` (uppercase on encode). */
data class ColorValue(val red: Int, val green: Int, val blue: Int, val alpha: Int = 255) : JSONEncodable {
    init {
        require(listOf(red, green, blue, alpha).all { it in 0..255 }) { "Colour channel out of range" }
    }

    val isOpaque: Boolean get() = alpha == 255

    /** `"#RRGGBB"` or `"#RRGGBBAA"`, uppercase. */
    val hexString: String
        get() = (if (isOpaque) listOf(red, green, blue) else listOf(red, green, blue, alpha))
            .joinToString("", "#") { it.toString(16).padStart(2, '0').uppercase() }

    /** `0xAARRGGBB`, for Android colour APIs. */
    val argb: Int get() = (alpha shl 24) or (red shl 16) or (green shl 8) or blue

    override fun toString(): String = hexString
    override fun toJSON() = JSONValue.Text(hexString)

    /** This colour alpha-composited over an opaque [background] (result is opaque). */
    fun composited(over: ColorValue): ColorValue {
        if (isOpaque) return this
        val a = alpha / 255.0
        fun mix(fg: Int, bg: Int): Int = Math.round(fg * a + bg * (1 - a)).toInt()
        return ColorValue(mix(red, over.red), mix(green, over.green), mix(blue, over.blue))
    }

    companion object : JSONDecodable<ColorValue> {
        val black = ColorValue(0, 0, 0)
        val white = ColorValue(255, 255, 255)

        /** Parses `"#RRGGBB"` or `"#RRGGBBAA"` (case-insensitive); null otherwise. */
        fun of(hex: String): ColorValue? {
            if ((hex.length != 7 && hex.length != 9) || hex[0] != '#') return null
            if (hex.drop(1).any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
            val channels = hex.drop(1).chunked(2) { it.toString().toInt(16) }
            return ColorValue(channels[0], channels[1], channels[2], channels.getOrElse(3) { 255 })
        }

        override fun fromJSON(json: JSONValue): ColorValue =
            Decode.string.fromJSON(json).let { of(it) ?: throw DecodingError("Invalid colour '$it'") }
    }
}

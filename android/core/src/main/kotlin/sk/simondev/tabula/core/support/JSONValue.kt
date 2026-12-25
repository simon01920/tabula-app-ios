package sk.simondev.tabula.core.support

/**
 * An arbitrary JSON value. Preserves what this app version does not understand (for example an unknown
 * `OverrideChange` kind written by a newer version), carries every type's coding, and lets the sync layer diff fields.
 * Integers and floating-point numbers are kept apart so 64-bit integers survive a round trip.
 */
sealed interface JSONValue : JSONEncodable {
    data object Null : JSONValue
    data class Bool(val value: Boolean) : JSONValue
    /** A number that is integral and fits in 64 bits. */
    data class Integer(val value: Long) : JSONValue
    /** Any other number (Swift `.double`). */
    data class Real(val value: Double) : JSONValue
    /** Swift `.string`. */
    data class Text(val value: String) : JSONValue
    data class Array(val items: List<JSONValue>) : JSONValue
    data class Object(val members: Map<String, JSONValue>) : JSONValue

    override fun toJSON(): JSONValue = this

    /** The member for [key] when this is an object, else null. */
    operator fun get(key: String): JSONValue? = (this as? Object)?.members?.get(key)

    /** The string payload when this is a string, else null. */
    val stringValue: String? get() = (this as? Text)?.value

    /** Decodes this tree as [type]. */
    fun <T> decoded(type: JSONDecodable<T>): T = type.fromJSON(this)
}

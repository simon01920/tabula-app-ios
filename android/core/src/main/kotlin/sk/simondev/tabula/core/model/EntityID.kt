package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.support.Decode
import sk.simondev.tabula.core.support.DecodingError
import sk.simondev.tabula.core.support.JSONDecodable
import sk.simondev.tabula.core.support.JSONEncodable
import sk.simondev.tabula.core.support.JSONValue
import java.util.UUID

/**
 * A stable, phantom-typed UUID identifier, so an `EntityID<Lesson>` cannot be passed where an `EntityID<Subject>` is
 * expected. JSON: the uppercase UUID string. Ordering is the byte order of the UUID (= order of the strings).
 */
@JvmInline
value class EntityID<Entity>(val uuid: UUID) : Comparable<EntityID<*>>, JSONEncodable {
    /** The canonical uppercase string (`8-4-4-4-12`). */
    val uuidString: String get() = uuid.uuidString

    /** Re-types the identifier (e.g. for generic storage). Use sparingly. */
    fun <Other> retyped(): EntityID<Other> = EntityID(uuid)

    override fun compareTo(other: EntityID<*>): Int = uuid.compareBytes(other.uuid)
    override fun toString(): String = uuidString
    override fun toJSON() = JSONValue.Text(uuidString)

    companion object {
        /** Parses a UUID string, or null if it is not a valid UUID. */
        fun <Entity> parse(uuidString: String): EntityID<Entity>? = parseUUID(uuidString)?.let { EntityID(it) }

        /** The decoder of the IDs of any entity type. */
        fun <Entity> json(): JSONDecodable<EntityID<Entity>> = JSONDecodable { json ->
            val string = Decode.string.fromJSON(json)
            parse(string) ?: throw DecodingError("Invalid UUID '$string'")
        }
    }
}

/** Swift's `UUID.uuidString`: uppercase. Never use `UUID.toString()` for anything persisted or compared with iOS. */
val UUID.uuidString: String get() = toString().uppercase()

/** Unsigned byte order. `UUID.compareTo` compares signed halves and gives another order. */
fun UUID.compareBytes(other: UUID): Int {
    val high = java.lang.Long.compareUnsigned(mostSignificantBits, other.mostSignificantBits)
    return if (high != 0) high else java.lang.Long.compareUnsigned(leastSignificantBits, other.leastSignificantBits)
}

/** Exactly `8-4-4-4-12` hex digits in either case, else null (`UUID.fromString` accepts shorter groups). */
fun parseUUID(string: String): UUID? {
    if (string.length != 36) return null
    for ((index, char) in string.withIndex()) {
        val valid = if (index == 8 || index == 13 || index == 18 || index == 23) char == '-'
        else char in '0'..'9' || char in 'a'..'f' || char in 'A'..'F'
        if (!valid) return null
    }
    return UUID.fromString(string)
}

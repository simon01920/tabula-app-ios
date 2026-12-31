package sk.simondev.tabula.core.support

import java.time.Instant
import java.util.Base64

// How everything persisted is coded: a type turns itself into a `JSONValue` tree (`toJSON`) and its companion object
// reads it back (`fromJSON`). `TabulaJSON` turns trees into canonical bytes and back.
//
// Conventions for persisted JSON (docs/specs/DOMAIN_MODEL.md):
// - Tagged unions are objects with a `"kind"` discriminator plus named payload keys.
// - Sets are encoded as arrays sorted ascending.
// - null properties are omitted.

/** A value with a JSON form (Swift `Encodable`). */
interface JSONEncodable {
    fun toJSON(): JSONValue
}

/** Reads a [T] from its JSON form (Swift `Decodable`). Companion objects of the model types implement it. */
fun interface JSONDecodable<out T> {
    /** Throws [DecodingError] when [json] is not a valid [T]. */
    fun fromJSON(json: JSONValue): T
}

/** Swift `DecodingError`. */
class DecodingError(message: String) : Exception(message)

/** Swift `EncodingError`. */
class EncodingError(message: String) : Exception(message)

/** Decoders of the primitive types and of collections. */
object Decode {
    val value = JSONDecodable { it }
    val string = JSONDecodable { (it as? JSONValue.Text)?.value ?: mismatch("a string", it) }
    val bool = JSONDecodable { (it as? JSONValue.Bool)?.value ?: mismatch("a Bool", it) }
    val long = JSONDecodable { it.exactLong ?: mismatch("an integer", it) }
    /** Swift's `Int` is 64-bit, ours 32-bit: a larger number is a decoding error, as on the 32-bit watch. */
    val int = JSONDecodable { json ->
        json.exactLong?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt() ?: mismatch("an Int", json)
    }
    val double = JSONDecodable {
        when (it) {
            is JSONValue.Integer -> it.value.toDouble()
            is JSONValue.Real -> it.value
            else -> mismatch("a number", it)
        }
    }
    val instant = JSONDecodable { json ->
        val millis = json.exactLong?.takeIf { it in TabulaJSON.millisecondsRange }
            ?: (json as? JSONValue.Real)?.let { TabulaJSON.checkedMilliseconds(it.value) }
            ?: mismatch("a date in range", json)
        Instant.ofEpochMilli(millis)
    }
    val data = JSONDecodable { json ->
        try {
            Data(Base64.getDecoder().decode(string.fromJSON(json)))
        } catch (error: IllegalArgumentException) {
            throw DecodingError("Invalid base64: ${error.message}")
        }
    }

    fun <T> list(item: JSONDecodable<T>) = JSONDecodable { json ->
        ((json as? JSONValue.Array) ?: mismatch("an array", json)).items.map(item::fromJSON)
    }

    fun <T> set(item: JSONDecodable<T>): JSONDecodable<Set<T>> = JSONDecodable { list(item).fromJSON(it).toSet() }

    fun <T> map(item: JSONDecodable<T>) = JSONDecodable { json ->
        ((json as? JSONValue.Object) ?: mismatch("an object", json)).members.mapValues { item.fromJSON(it.value) }
    }

    /** A closed enum whose raw value is the constant's name. */
    inline fun <reified E : Enum<E>> enumeration(): JSONDecodable<E> = JSONDecodable { json ->
        val raw = string.fromJSON(json)
        enumValues<E>().firstOrNull { it.name == raw } ?: throw DecodingError("Unknown ${E::class.java.simpleName} '$raw'")
    }

    private val JSONValue.exactLong: Long?
        get() = when (this) {
            is JSONValue.Integer -> value
            is JSONValue.Real -> value.toLong().takeIf { value % 1.0 == 0.0 && it.toDouble() == value && it != Long.MAX_VALUE }
            else -> null
        }

    private fun mismatch(expected: String, json: JSONValue): Nothing =
        throw DecodingError("Expected $expected, found ${json::class.simpleName}") // no content: the message can reach the log
}

/** The member [key], required (Swift `container.decode(_:forKey:)`). */
fun <T> JSONValue.need(key: String, type: JSONDecodable<T>): T {
    if (this !is JSONValue.Object) throw DecodingError("Expected an object with '$key'")
    val member = members[key] ?: throw DecodingError("Missing key '$key'")
    try {
        return type.fromJSON(member)
    } catch (error: DecodingError) {
        throw DecodingError("$key: ${error.message}")
    }
}

/** The member [key], or null when it is missing or JSON null (Swift `decodeIfPresent`). */
fun <T : Any> JSONValue.opt(key: String, type: JSONDecodable<T>): T? {
    if (this !is JSONValue.Object) throw DecodingError("Expected an object with '$key'")
    return if (members[key] == null || members[key] == JSONValue.Null) null else need(key, type)
}

/** Error for an unknown discriminator of a *closed* union. */
fun unknownKind(kind: String, type: String): Nothing = throw DecodingError("Unknown $type kind '$kind'")

/** A JSON object of [members]; null values are omitted, the others go through [jsonOf]. */
fun jsonObject(vararg members: Pair<String, Any?>): JSONValue.Object {
    val result = LinkedHashMap<String, JSONValue>(members.size * 2)
    for ((key, value) in members) if (value != null) result[key] = jsonOf(value)
    return JSONValue.Object(result)
}

/** The JSON form of a model value, primitive, closed enum (its name), list, set (sorted) or string-keyed map. */
fun jsonOf(value: Any): JSONValue = when (value) {
    is JSONEncodable -> value.toJSON()
    is String -> JSONValue.Text(value)
    is Boolean -> JSONValue.Bool(value)
    is Int -> JSONValue.Integer(value.toLong())
    is Long -> JSONValue.Integer(value)
    is Double -> JSONValue.Real(value)
    is Instant -> JSONValue.Integer(
        TabulaJSON.checkedMilliseconds(value) ?: throw EncodingError("Date outside the persistable range (years 1…9999): $value"),
    )
    is Data -> JSONValue.Text(Base64.getEncoder().encodeToString(value.bytes))
    is Enum<*> -> JSONValue.Text(value.name)
    is Set<*> -> JSONValue.Array(value.sortedWith(ascending).map { jsonOf(it!!) })
    is Iterable<*> -> JSONValue.Array(value.map { jsonOf(it!!) })
    is Map<*, *> -> JSONValue.Object(value.entries.associate { it.key as String to jsonOf(it.value!!) })
    else -> throw EncodingError("No JSON form for ${value.javaClass.name}")
}

@Suppress("UNCHECKED_CAST")
private val ascending = Comparator<Any?> { a, b ->
    if (a is String && b is String) compareScalars(a, b) else (a as Comparable<Any?>).compareTo(b)
}

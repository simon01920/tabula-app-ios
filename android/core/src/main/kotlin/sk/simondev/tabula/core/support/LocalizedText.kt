package sk.simondev.tabula.core.support

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime

/**
 * A localisable message: a String Catalog key plus typed arguments. Core never contains user-facing strings; the UI
 * renders this. User-entered text is data and is passed as a `Text` argument, never as a key.
 */
data class LocalizedText(val key: String, val args: List<LocalizedArgument> = emptyList()) : JSONEncodable {
    /** Debug rendering, never shown to users. */
    override fun toString(): String = if (args.isEmpty()) key else "$key(${args.joinToString(", ")})"

    override fun toJSON() = jsonObject("key" to key, "args" to args)

    companion object : JSONDecodable<LocalizedText> {
        override fun fromJSON(json: JSONValue) =
            LocalizedText(json.need("key", Decode.string), json.need("args", Decode.list(LocalizedArgument)))
    }
}

/** A typed argument of a [LocalizedText]. Formatting is the UI's job. JSON: `{"kind": …, "value": …}`. */
sealed interface LocalizedArgument : JSONEncodable {
    /** Verbatim text (Swift `.string`). */
    data class Text(val value: String) : LocalizedArgument { override fun toString() = "\"$value\"" }
    /** An integer; plural variations select on it. */
    data class Integer(val value: Int) : LocalizedArgument { override fun toString() = value.toString() }
    data class Date(val value: LocalDate) : LocalizedArgument { override fun toString() = value.toString() }
    data class Time(val value: LocalTime) : LocalizedArgument { override fun toString() = value.toString() }
    /** A nested localised message (Swift `.text`). */
    data class Localized(val value: LocalizedText) : LocalizedArgument { override fun toString() = value.toString() }

    override fun toJSON() = when (this) {
        is Text -> jsonObject("kind" to "string", "value" to value)
        is Integer -> jsonObject("kind" to "integer", "value" to value)
        is Date -> jsonObject("kind" to "date", "value" to value)
        is Time -> jsonObject("kind" to "time", "value" to value)
        is Localized -> jsonObject("kind" to "text", "value" to value)
    }

    companion object : JSONDecodable<LocalizedArgument> {
        override fun fromJSON(json: JSONValue): LocalizedArgument = when (val kind = json.need("kind", Decode.string)) {
            "string" -> Text(json.need("value", Decode.string))
            "integer" -> Integer(json.need("value", Decode.int))
            "date" -> Date(json.need("value", LocalDate))
            "time" -> Time(json.need("value", LocalTime))
            "text" -> Localized(json.need("value", LocalizedText))
            else -> unknownKind(kind, "LocalizedArgument")
        }
    }
}

/**
 * Persisted display text that is either a catalog key (follows the app language) or literal user text, for values the app
 * pre-fills and the user may overwrite. JSON: `{"kind":"key","value":"…"}` or `{"kind":"literal","value":"…"}`.
 */
sealed interface TextValue : JSONEncodable {
    data class Key(val value: String) : TextValue
    data class Literal(val value: String) : TextValue

    override fun toJSON() = when (this) {
        is Key -> jsonObject("kind" to "key", "value" to value)
        is Literal -> jsonObject("kind" to "literal", "value" to value)
    }

    companion object : JSONDecodable<TextValue> {
        override fun fromJSON(json: JSONValue): TextValue {
            val value = json.need("value", Decode.string)
            return when (val kind = json.need("kind", Decode.string)) {
                "key" -> Key(value)
                "literal" -> Literal(value)
                else -> unknownKind(kind, "TextValue")
            }
        }
    }
}

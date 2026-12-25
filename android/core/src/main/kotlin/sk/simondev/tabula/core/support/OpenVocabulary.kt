package sk.simondev.tabula.core.support

/**
 * A string-backed, open set of values that round-trips unknown members unchanged: a value added by a newer app version
 * must not break decoding of the whole database. Conforming types are value classes with a `rawValue`; their companion
 * ([OpenVocabularyType]) holds the known values. Unknown values must be preserved, never rewritten.
 */
interface OpenVocabulary : Comparable<OpenVocabulary>, JSONEncodable {
    val rawValue: String

    /** The values this app version understands, in presentation order. */
    val knownValues: List<OpenVocabulary>

    /** True when this app version understands the value. */
    val isKnown: Boolean get() = knownValues.any { it.rawValue == rawValue }

    /** Orders by raw value (byte order), which keeps sorted encodings deterministic. */
    override fun compareTo(other: OpenVocabulary): Int = compareScalars(rawValue, other.rawValue)

    override fun toJSON(): JSONValue = JSONValue.Text(rawValue)
}

/** Companion of an [OpenVocabulary] type: decodes any string. */
abstract class OpenVocabularyType<V : OpenVocabulary>(private val make: (String) -> V) : JSONDecodable<V> {
    abstract val knownValues: List<V>
    override fun fromJSON(json: JSONValue): V = make(Decode.string.fromJSON(json))
}

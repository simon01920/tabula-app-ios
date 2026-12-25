package sk.simondev.tabula.core.imports

import sk.simondev.tabula.core.model.LessonType
import sk.simondev.tabula.core.support.*

// The language-model seam of the import. Only low-confidence cells go out, as text JSON (never the image).
// Reconciliation never adds lessons and never applies text that is not in the cell (see `ImportReconciliation`).

data class NormalisationCell(
    val id: Int,
    val text: String,
    val subject: String,
    val room: String? = null,
    val teacher: String? = null,
    val lessonType: String? = null,
    val reasons: List<ImportConfidenceReason> = emptyList(),
) : JSONEncodable {
    override fun toJSON() = jsonObject(
        "id" to id, "text" to text, "subject" to subject, "room" to room, "teacher" to teacher, "lessonType" to lessonType,
        "reasons" to reasons,
    )
}

data class NormalisationRequest(
    val cells: List<NormalisationCell>,
    val languages: List<String> = emptyList(),
    val knownSubjects: List<String> = emptyList(),
    val lessonTypes: List<String> = LessonType.knownValues.map { it.rawValue },
) : JSONEncodable {
    override fun toJSON() =
        jsonObject("cells" to cells, "languages" to languages, "knownSubjects" to knownSubjects, "lessonTypes" to lessonTypes)
}

sealed interface NormalisedValue : JSONEncodable {
    data class Value(val value: String) : NormalisedValue
    data class Unknown(val alternatives: List<String>) : NormalisedValue

    override fun toJSON() = when (this) {
        is Value -> jsonObject("kind" to "value", "value" to value)
        is Unknown -> jsonObject("kind" to "unknown", "alternatives" to alternatives)
    }

    companion object : JSONDecodable<NormalisedValue> {
        override fun fromJSON(json: JSONValue): NormalisedValue = when (val kind = json.need("kind", Decode.string)) {
            "value" -> Value(json.need("value", Decode.string))
            "unknown" -> Unknown(json.opt("alternatives", Decode.list(Decode.string)).orEmpty())
            else -> unknownKind(kind, "NormalisedValue")
        }
    }
}

data class NormalisationSuggestion(
    val id: Int,
    val subject: NormalisedValue? = null,
    val room: NormalisedValue? = null,
    val teacher: NormalisedValue? = null,
    val lessonType: NormalisedValue? = null,
) {
    companion object : JSONDecodable<NormalisationSuggestion> {
        override fun fromJSON(json: JSONValue) = NormalisationSuggestion(
            json.need("id", Decode.int), json.opt("subject", NormalisedValue), json.opt("room", NormalisedValue),
            json.opt("teacher", NormalisedValue), json.opt("lessonType", NormalisedValue),
        )
    }
}

fun interface CellNormaliser {
    suspend fun normalise(request: NormalisationRequest): List<NormalisationSuggestion>
}

object DeterministicNormaliser : CellNormaliser {
    override suspend fun normalise(request: NormalisationRequest): List<NormalisationSuggestion> = emptyList()
}

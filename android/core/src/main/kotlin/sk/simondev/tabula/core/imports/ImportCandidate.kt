package sk.simondev.tabula.core.imports

import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.LessonField
import sk.simondev.tabula.core.model.LessonType
import sk.simondev.tabula.core.support.*

// What the deterministic parser makes of a `RecognizedTable`: a candidate timetable that the review screen shows and the
// user approves. Every lesson comes from one cell of the input; nothing is invented.

enum class ImportOrientation { daysAsRows, daysAsColumns }

enum class ImportField {
    subject, room, teacher, building, lessonType, notes;

    val l10nKey: String get() = "import.field.$name"
}

enum class ImportConfidenceReason(val penalty: Double) {
    /** Already in the OCR confidence. */
    ocrLow(1.0),
    ocrConfusion(0.55),
    ambiguousSplit(0.55),
    abbreviation(0.85),
    unknownDay(0.5),
    unknownPeriod(0.7),
    timeConflict(0.5),
    timeInferred(0.95),
    normaliser(0.9);

    val l10nKey: String get() = "import.reason.$name"
}

enum class ImportAlternativeKind { ocrReading, abbreviation, split, normaliser }

data class ImportAlternative(val field: ImportField, val kind: ImportAlternativeKind, val values: List<String>) : JSONEncodable {
    override fun toJSON() = jsonObject("field" to field, "kind" to kind, "values" to values)

    companion object : JSONDecodable<ImportAlternative> {
        override fun fromJSON(json: JSONValue) = ImportAlternative(
            json.need("field", Decode.enumeration()), json.need("kind", Decode.enumeration()), json.need("values", Decode.list(Decode.string)),
        )
    }
}

data class ImportTimes(val start: LocalTime, val end: LocalTime) : JSONEncodable {
    override fun toJSON() = jsonObject("start" to start, "end" to end)

    companion object : JSONDecodable<ImportTimes> {
        override fun fromJSON(json: JSONValue) = ImportTimes(json.need("start", LocalTime), json.need("end", LocalTime))
    }
}

enum class ImportTimeSource { printed, inferredEnd, assumed }

data class ImportPeriod(val number: Int, val start: LocalTime, val end: LocalTime, val timeSource: ImportTimeSource) : JSONEncodable {
    val id: Int get() = number

    override fun toJSON() = jsonObject("number" to number, "start" to start, "end" to end, "timeSource" to timeSource)

    companion object : JSONDecodable<ImportPeriod> {
        override fun fromJSON(json: JSONValue) = ImportPeriod(
            json.need("number", Decode.int), json.need("start", LocalTime), json.need("end", LocalTime),
            json.need("timeSource", Decode.enumeration()),
        )
    }
}

data class ImportLesson(
    val id: Int,
    val day: Weekday,
    val period: Int,
    val span: Int = 1,
    val times: ImportTimes? = null,
    val cycleWeeks: Set<Int>? = null,
    val subject: String,
    val room: String? = null,
    val teacher: String? = null,
    val building: String? = null,
    val lessonType: LessonType? = null,
    val notes: String? = null,
    val sourceText: String,
    val box: NormalizedRect? = null,
    val ocrConfidence: Double = 1.0,
    val confidence: Double = 1.0,
    val reasons: Set<ImportConfidenceReason> = emptySet(),
    val alternatives: List<ImportAlternative> = emptyList(),
) : JSONEncodable {
    operator fun get(field: ImportField): String? = when (field) {
        ImportField.subject -> subject.ifEmpty { null }
        ImportField.room -> room
        ImportField.teacher -> teacher
        ImportField.building -> building
        ImportField.lessonType -> lessonType?.rawValue
        ImportField.notes -> notes
    }

    /** This lesson with [field] set to [value]; blank text clears the field (Swift `lesson[field] = value`). */
    fun with(field: ImportField, value: String?): ImportLesson {
        val text = value?.takeIf { it.trimBlank().isNotEmpty() }
        return when (field) {
            ImportField.subject -> copy(subject = text.orEmpty())
            ImportField.room -> copy(room = text)
            ImportField.teacher -> copy(teacher = text)
            ImportField.building -> copy(building = text)
            ImportField.lessonType -> copy(lessonType = text?.let(::LessonType))
            ImportField.notes -> copy(notes = text)
        }
    }

    val needsReview: Boolean get() = confidence < ImportCandidate.reviewThreshold

    override fun toJSON() = jsonObject(
        "id" to id, "day" to day, "period" to period, "span" to span, "times" to times, "cycleWeeks" to cycleWeeks, "subject" to subject,
        "room" to room, "teacher" to teacher, "building" to building, "lessonType" to lessonType, "notes" to notes,
        "sourceText" to sourceText, "box" to box, "ocrConfidence" to ocrConfidence, "confidence" to confidence, "reasons" to reasons,
        "alternatives" to alternatives,
    )

    companion object : JSONDecodable<ImportLesson> {
        override fun fromJSON(json: JSONValue) = ImportLesson(
            json.need("id", Decode.int), json.need("day", Weekday), json.need("period", Decode.int), json.need("span", Decode.int),
            json.opt("times", ImportTimes), json.opt("cycleWeeks", Decode.set(Decode.int)), json.need("subject", Decode.string),
            json.opt("room", Decode.string), json.opt("teacher", Decode.string), json.opt("building", Decode.string),
            json.opt("lessonType", LessonType), json.opt("notes", Decode.string), json.need("sourceText", Decode.string),
            json.opt("box", NormalizedRect), json.need("ocrConfidence", Decode.double), json.need("confidence", Decode.double),
            json.need("reasons", Decode.set(Decode.enumeration<ImportConfidenceReason>())),
            json.need("alternatives", Decode.list(ImportAlternative)),
        )
    }
}

enum class ImportNotice {
    emptyInput, noDaysFound, timesAssumed, endTimesInferred, weekRotationDetected;

    val l10nKey: String get() = "import.notice.$name"
}

data class ImportCandidate(
    val orientation: ImportOrientation = ImportOrientation.daysAsRows,
    val days: List<Weekday> = emptyList(),
    val periods: List<ImportPeriod> = emptyList(),
    val lessons: List<ImportLesson> = emptyList(),
    val weekCycleLength: Int? = null,
    val notices: List<ImportNotice> = emptyList(),
    val languages: List<String> = emptyList(),
    val isTimed: Boolean = false,
) : JSONEncodable {
    override fun toJSON() = jsonObject(
        "orientation" to orientation, "days" to days, "periods" to periods, "lessons" to lessons, "weekCycleLength" to weekCycleLength,
        "notices" to notices, "languages" to languages, "isTimed" to isTimed,
    )

    companion object : JSONDecodable<ImportCandidate> {
        const val reviewThreshold = 0.6

        override fun fromJSON(json: JSONValue) = ImportCandidate(
            json.need("orientation", Decode.enumeration()), json.need("days", Decode.list(Weekday)),
            json.need("periods", Decode.list(ImportPeriod)), json.need("lessons", Decode.list(ImportLesson)),
            json.opt("weekCycleLength", Decode.int), json.need("notices", Decode.list(Decode.enumeration<ImportNotice>())),
            json.need("languages", Decode.list(Decode.string)), json.need("isTimed", Decode.bool),
        )
    }
}

data class ImportParserOptions(
    val enabledFields: Set<LessonField> =
        setOf(LessonField.room, LessonField.teacher, LessonField.lessonType, LessonField.building, LessonField.notes),
    val knownSubjects: List<String> = emptyList(),
    val language: String? = null,
)

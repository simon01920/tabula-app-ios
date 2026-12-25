package sk.simondev.tabula.core.share

import sk.simondev.tabula.core.support.LocalizedArgument
import sk.simondev.tabula.core.support.LocalizedText

/** Why a share could not be made or read. Without stack traces: most cases are singletons. */
sealed class ShareError : Exception(null, null, false, false) {
    // Links and codes
    data object InvalidLink : ShareError()
    data object InvalidShortCode : ShareError()

    // Envelope and transport
    data object MalformedEnvelope : ShareError()
    data object UnsupportedVersion : ShareError()
    data class NewerVersion(val version: Int) : ShareError()
    data class EnvelopeTooLarge(val byteCount: Int) : ShareError()
    data object InvalidBase64 : ShareError()
    data object DecompressionFailed : ShareError()
    data object DecompressedTooLarge : ShareError()
    data object InvalidUTF8 : ShareError()
    data class MalformedPayload(val path: String) : ShareError()

    // Validation
    data class TooMany(val collection: ShareCollection, val count: Int) : ShareError()
    data class StringTooLong(val path: String, val length: Int) : ShareError()
    data class InvalidCharacters(val path: String) : ShareError()
    data class InvalidValue(val path: String) : ShareError()
    data class DanglingReference(val path: String) : ShareError()
    data class Duplicate(val path: String) : ShareError()
    data class InvalidTimeRange(val path: String) : ShareError()
    data class InvalidDateRange(val path: String) : ShareError()

    // Export and import
    data object TimetableNotFound : ShareError()
    data object CompressionFailed : ShareError()
    data object IdCollision : ShareError()

    val l10nKey: String
        get() = when (this) {
            InvalidLink -> "share.error.invalidLink"
            InvalidShortCode -> "share.error.invalidCode"
            MalformedEnvelope, InvalidBase64, DecompressionFailed, InvalidUTF8, is MalformedPayload -> "share.error.damaged"
            UnsupportedVersion -> "share.error.unsupportedVersion"
            is NewerVersion -> "share.error.newerVersion"
            is EnvelopeTooLarge, DecompressedTooLarge -> "share.error.tooLarge"
            is TooMany -> if (collection.hasOwnLimitMessage) "share.error.tooMany.${collection.name}" else "share.error.invalidContent"
            is StringTooLong, is InvalidCharacters, is InvalidValue, is DanglingReference, is Duplicate, is InvalidTimeRange,
            is InvalidDateRange,
            -> "share.error.invalidContent"
            TimetableNotFound -> "share.error.timetableNotFound"
            CompressionFailed, IdCollision -> "share.error.failed"
        }

    /** What the user reads. */
    val text: LocalizedText
        get() = if (this is TooMany && collection.hasOwnLimitMessage) {
            LocalizedText(l10nKey, listOf(LocalizedArgument.Integer(collection.limit)))
        } else {
            LocalizedText(l10nKey)
        }

    companion object {
        val allL10nKeys: List<String> = listOf(
            "invalidLink", "invalidCode", "damaged", "unsupportedVersion", "newerVersion", "tooLarge", "invalidContent",
            "timetableNotFound", "failed",
        ).map { "share.error.$it" } +
            ShareCollection.entries.filter { it.hasOwnLimitMessage }.map { "share.error.tooMany.${it.name}" }
    }
}

enum class ShareCollection(val limit: Int, val hasOwnLimitMessage: Boolean = true) {
    subjects(ShareLimits.maxSubjects),
    lessons(ShareLimits.maxLessons),
    bellSchedules(ShareLimits.maxBellSchedules),
    periods(ShareLimits.maxPeriodsPerSchedule),
    terms(ShareLimits.maxTerms),
    breaks(ShareLimits.maxBreaks),
    tasks(ShareLimits.maxTasks),
    exams(ShareLimits.maxExams),
    bringList(ShareLimits.maxBringListItems, false),
    subtasks(ShareLimits.maxSubtasks, false),
    topics(ShareLimits.maxTopics, false),
}

/** Something the user should know about an import or export that still worked. */
sealed interface ShareWarning {
    // Import
    data class UnknownValue(val field: String, val value: String) : ShareWarning
    data class UnknownColorName(val subjectIndex: Int) : ShareWarning
    data class OverlappingPeriods(val scheduleIndex: Int) : ShareWarning
    data class LessonsOnDisabledDays(val count: Int) : ShareWarning
    data object NoLessons : ShareWarning

    // Export
    data class TextShortened(val count: Int) : ShareWarning
    data class CharactersRemoved(val count: Int) : ShareWarning
    data class ListsShortened(val count: Int) : ShareWarning
    data class SkippedLessons(val count: Int) : ShareWarning
    data class ValuesDropped(val count: Int) : ShareWarning

    val l10nKey: String get() = "share.warning.$name"

    val message: LocalizedText
        get() {
            val argument = when (this) {
                is UnknownValue -> LocalizedArgument.Text(value)
                is LessonsOnDisabledDays -> LocalizedArgument.Integer(count)
                is TextShortened -> LocalizedArgument.Integer(count)
                is CharactersRemoved -> LocalizedArgument.Integer(count)
                is ListsShortened -> LocalizedArgument.Integer(count)
                is SkippedLessons -> LocalizedArgument.Integer(count)
                is ValuesDropped -> LocalizedArgument.Integer(count)
                is UnknownColorName, is OverlappingPeriods, NoLessons -> null
            }
            return LocalizedText(l10nKey, listOfNotNull(argument))
        }

    private val name: String
        get() = when (this) {
            is UnknownValue -> "unknownValue"
            is UnknownColorName -> "unknownColorName"
            is OverlappingPeriods -> "overlappingPeriods"
            is LessonsOnDisabledDays -> "lessonsOnDisabledDays"
            NoLessons -> "noLessons"
            is TextShortened -> "textShortened"
            is CharactersRemoved -> "charactersRemoved"
            is ListsShortened -> "listsShortened"
            is SkippedLessons -> "skippedLessons"
            is ValuesDropped -> "valuesDropped"
        }

    companion object {
        val allL10nKeys: List<String> = listOf(
            "unknownValue", "unknownColorName", "overlappingPeriods", "lessonsOnDisabledDays", "noLessons",
            "textShortened", "charactersRemoved", "listsShortened", "skippedLessons", "valuesDropped",
        ).map { "share.warning.$it" }
    }
}

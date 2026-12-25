package sk.simondev.tabula.core.imports

import kotlin.coroutines.cancellation.CancellationException
import sk.simondev.tabula.core.model.LessonType
import sk.simondev.tabula.core.support.parts
import sk.simondev.tabula.core.support.trimBlank

object ImportReconciliation {
    fun request(candidate: ImportCandidate, options: ImportParserOptions = ImportParserOptions()): NormalisationRequest =
        NormalisationRequest(
            candidate.lessons.filter { it.needsReview }.map {
                NormalisationCell(it.id, it.sourceText, it.subject, it.room, it.teacher, it.lessonType?.rawValue, it.reasons.sorted())
            },
            candidate.languages, options.knownSubjects,
        )

    suspend fun normalise(
        candidate: ImportCandidate, normaliser: CellNormaliser, options: ImportParserOptions = ImportParserOptions(),
    ): ImportCandidate {
        val request = request(candidate, options)
        if (request.cells.isEmpty()) return candidate
        val suggestions = try {
            normaliser.normalise(request)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return candidate // no model: the parser's reading stands
        }
        return apply(suggestions, candidate)
    }

    fun apply(suggestions: List<NormalisationSuggestion>, to: ImportCandidate): ImportCandidate {
        val lessons = to.lessons.toMutableList()
        val eligible = to.lessons.filter { it.needsReview }.map { it.id }.toSet()
        for (suggestion in suggestions) {
            val index = lessons.indexOfFirst { it.id == suggestion.id }
            if (suggestion.id !in eligible || index < 0) continue
            val before = lessons[index]
            var lesson = before
            val pairs = listOf(
                ImportField.subject to suggestion.subject, ImportField.room to suggestion.room,
                ImportField.teacher to suggestion.teacher, ImportField.lessonType to suggestion.lessonType,
            )
            for ((field, value) in pairs) if (value != null) lesson = merge(value, field, lesson)
            if (lesson !== before) {
                val reasons = lesson.reasons + ImportConfidenceReason.normaliser
                lesson = lesson.copy(reasons = reasons, confidence = ImportScoring.confidence(lesson.ocrConfidence, reasons))
            }
            lessons[index] = lesson
        }
        return to.copy(lessons = lessons)
    }

    /** The very same [lesson] when the value changes nothing. */
    private fun merge(value: NormalisedValue, field: ImportField, lesson: ImportLesson): ImportLesson {
        val current = lesson[field]
        when (value) {
            is NormalisedValue.Value -> {
                val suggested = value.value.trimBlank()
                // The model agrees with the current value (maybe in another spelling): keep it as it is.
                if (current != null && ImportText.lookAlikeFold(current) == ImportText.lookAlikeFold(suggested)) return lesson
                // Applied text is the cell's own spelling of the matched span, never the model's.
                val applied = if (field == ImportField.lessonType) suggested.takeIf { raw -> LessonType.knownValues.any { it.rawValue == raw } }
                else ImportText.verbatimSpan(suggested, lesson.sourceText)?.trimBlank()
                val text = applied ?: suggested
                if (text.isEmpty() || text == current) return lesson
                if (applied == null) return addAlternative(listOf(current.orEmpty(), text), field, lesson)
                var result = lesson.with(field, text)
                var alternatives = result.alternatives.filter { it.field != field }
                var reasons = result.reasons
                if (field != ImportField.lessonType) {
                    reasons = reasons - ImportConfidenceReason.ambiguousSplit
                    // Text the parser parked in notes now has its field.
                    val notes = result.notes
                    if (field != ImportField.subject && notes != null) {
                        val rest = notes.parts('\n').filter { it != text }
                        result = result.copy(notes = if (rest.isEmpty()) null else rest.joinToString("\n"))
                        alternatives = alternatives.filterNot { it.kind == ImportAlternativeKind.split && it.values.any { v -> v.endsWith(" $text") } }
                    }
                }
                if (alternatives.none { it.kind == ImportAlternativeKind.ocrReading }) reasons = reasons - ImportConfidenceReason.ocrConfusion
                return result.copy(alternatives = alternatives, reasons = reasons)
            }
            is NormalisedValue.Unknown -> {
                val values = value.alternatives.map { it.trimBlank() }.filter { it.isNotEmpty() && it != current }
                return if (values.isEmpty()) lesson else addAlternative(listOf(current.orEmpty()) + values, field, lesson)
            }
        }
    }

    private fun addAlternative(values: List<String>, field: ImportField, lesson: ImportLesson): ImportLesson {
        val unique = values.distinct()
        if (unique.size <= 1) return lesson.copy()
        return lesson.copy(
            alternatives = lesson.alternatives.filterNot { it.field == field && it.kind == ImportAlternativeKind.normaliser } +
                ImportAlternative(field, ImportAlternativeKind.normaliser, unique),
        )
    }
}

object ImportScoring {
    const val lowOCR = 0.6

    // Sorted: another order would change the last bits.
    fun confidence(ocr: Double, reasons: Set<ImportConfidenceReason>): Double =
        reasons.sorted().fold(ocr) { result, reason -> result * reason.penalty }.coerceIn(0.0, 1.0)
}

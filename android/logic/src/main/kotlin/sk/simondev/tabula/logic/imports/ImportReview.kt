package sk.simondev.tabula.logic.imports

import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.imports.*
import sk.simondev.tabula.core.share.SharePayloadV1
import sk.simondev.tabula.core.support.LocalizedArgument
import sk.simondev.tabula.core.support.LocalizedText

/** A targeted question about one or more lessons ("Room: “204” or “2O4”?"). Answering picks one of [options]. */
data class ImportQuestion(
    /** Stable while the question is open (kind, field and options). */
    val id: String,
    val kind: Kind,
    val field: ImportField,
    /** The choices, user data shown verbatim; the first is the value currently applied. */
    val options: List<String>,
    /** Every lesson the answer applies to (identical questions are merged). */
    val lessonIDs: List<Int>,
    /** The question text (`ImportL10n`). */
    val prompt: LocalizedText,
) {
    enum class Kind { ocrReading, abbreviation, split, suggestion }
}

/** The numbers the review screen shows. */
data class ImportReviewCounts(
    val lessons: Int,
    /** Lessons below `ImportCandidate.reviewThreshold`. */
    val needsReview: Int,
    val questions: Int,
    /** Distinct subject names. */
    val subjects: Int,
    val days: Int,
    val periods: Int,
)

/**
 * The state behind the import review screen: editable lessons, targeted questions, "apply to identical cells", the counts the UI shows, and
 * [approve], which returns a [SharePayloadV1] for `DatabaseMutation.importShared`. Every edit returns a new state; nothing is saved here.
 */
data class ImportReview(
    val candidate: ImportCandidate,
    /** The new timetable's name (the user can edit it before approving). */
    val timetableName: String,
    val emoji: String? = null,
    /** A weekday was not read (`hasLessonsWithoutDay`): lessons may be missing or on the wrong day. */
    val hasLessonsWithoutDay: Boolean = false,
) {
    // Reading

    val lessons: List<ImportLesson> get() = candidate.lessons
    val periods: List<ImportPeriod> get() = candidate.periods
    val notices: List<ImportNotice> get() = candidate.notices

    fun lesson(id: Int): ImportLesson? = lessons.firstOrNull { it.id == id }

    /** Lessons read from cells with the same text as lesson [id] (including [id] itself), in candidate order. */
    fun identicalLessonIDs(id: Int): List<Int> {
        val text = key(lesson(id)?.sourceText ?: return emptyList())
        // Without a source text it was added by hand.
        return if (text.isEmpty()) listOf(id) else lessons.filter { key(it.sourceText) == text }.map { it.id }
    }

    val counts: ImportReviewCounts
        get() = ImportReviewCounts(
            lessons.size, lessons.count { it.needsReview }, questions.size, lessons.distinctBy { it.subject }.size, lessons.distinctBy { it.day }.size,
            periods.size,
        )

    /** Open questions, one per distinct (kind, field, options), in the order of their first lesson. */
    val questions: List<ImportQuestion>
        get() = lessons.flatMap { lesson -> lesson.alternatives.filter { it.values.size > 1 }.map { it to lesson } }
            .groupBy { it.first }.map { (alternative, matches) ->
                val kind = kind(alternative.kind)
                ImportQuestion(
                    id = (listOf(kind.name, alternative.field.name) + alternative.values).joinToString("\u001F"), kind = kind,
                    field = alternative.field, options = alternative.values, lessonIDs = matches.map { it.second.id },
                    prompt = prompt(kind, alternative, matches[0].second),
                )
            }

    // Editing

    private fun editing(ids: Collection<Int>, edit: (ImportLesson) -> ImportLesson): ImportReview =
        copy(candidate = candidate.copy(lessons = lessons.map { if (it.id in ids) edit(it) else it }))

    private fun ids(id: Int, applyToIdentical: Boolean) = if (applyToIdentical) identicalLessonIDs(id) else listOf(id)

    /**
     * Sets [field] of lesson [id] (and of every identical cell when [applyToIdentical]). The edited lessons count as reviewed: open questions
     * about that field go away and confidence is recomputed.
     */
    fun settingValue(value: String?, field: ImportField, id: Int, applyToIdentical: Boolean = false): ImportReview =
        editing(ids(id, applyToIdentical)) { reviewed(it.with(field, value), field) }

    /** Answers a question: applies [option] to every lesson it lists. An unknown question or option changes nothing. */
    fun answering(questionID: String, option: String): ImportReview {
        val question = questions.firstOrNull { it.id == questionID && option in it.options } ?: return this
        return editing(question.lessonIDs) { reviewed(it.with(question.field, option), question.field) }
    }

    /** Keeps the current value for every lesson the question lists. */
    fun dismissing(questionID: String): ImportReview =
        questions.firstOrNull { it.id == questionID }?.let { answering(questionID, it.options[0]) } ?: this

    /** Marks lesson [id] (or all identical cells) as checked by the user without changing it. */
    fun confirming(id: Int, applyToIdentical: Boolean = false): ImportReview =
        editing(ids(id, applyToIdentical)) { it.copy(alternatives = emptyList(), reasons = emptySet(), ocrConfidence = 1.0, confidence = 1.0) }

    /** Removes lesson [id] (or all identical cells), e.g. a header the parser mistook for a lesson. */
    fun removingLesson(id: Int, applyToIdentical: Boolean = false): ImportReview {
        val ids = ids(id, applyToIdentical)
        return withLessons(lessons.filter { it.id !in ids })
    }

    /** The times of a calendar import are its lessons' own; its periods follow them. */
    private fun withLessons(lessons: List<ImportLesson>): ImportReview =
        candidate.copy(lessons = lessons).let { copy(candidate = if (it.isTimed) it.orderedByTimes() else it) }

    /** Changes the day, first period or span of lesson [id]. Invalid periods are ignored. */
    fun movingLesson(id: Int, day: Weekday, period: Int, span: Int): ImportReview {
        val first = periods.indexOfFirst { it.number == period }
        if (lesson(id) == null || first < 0 || span < 1 || span > periods.size - first) return this
        val solved = setOf(ImportConfidenceReason.unknownDay, ImportConfidenceReason.unknownPeriod, ImportConfidenceReason.timeConflict)
        return editing(listOf(id)) { rescored(it.copy(day = day, period = period, span = span, reasons = it.reasons - solved)) }.showing(day)
    }

    /** Changes the day and the own times of lesson [id] (calendar imports only). Ignored unless [start] < [end]. */
    fun movingLesson(id: Int, day: Weekday, start: LocalTime, end: LocalTime): ImportReview {
        if (!candidate.isTimed || start >= end || lesson(id) == null) return this
        val solved = setOf(ImportConfidenceReason.unknownDay, ImportConfidenceReason.timeInferred, ImportConfidenceReason.timeConflict)
        val moved = editing(listOf(id)) { rescored(it.copy(day = day, times = ImportTimes(start, end), reasons = it.reasons - solved)) }
        return moved.withLessons(moved.lessons).showing(day)
    }

    /** The grid has a row for every day of `candidate.days`. */
    private fun showing(day: Weekday): ImportReview {
        if (day in candidate.days) return this
        val startsOnSunday = candidate.days.firstOrNull() == Weekday.sunday
        return copy(candidate = candidate.copy(days = (candidate.days + day).sortedBy { if (startsOnSunday) it.rawValue % 7 else it.rawValue }))
    }

    /** Adds an empty lesson in the first free slot, for one the import missed; returns the new state and the lesson's ID. */
    fun addingLesson(): Pair<ImportReview, Int>? {
        if (!candidate.isTimed && periods.isEmpty()) return null
        val days = candidate.days.ifEmpty { listOf(Weekday.monday) }
        val id = (lessons.maxOfOrNull { it.id } ?: -1) + 1
        val first = periods.firstOrNull()
        val lesson = ImportLesson(id = id, day = days[0], period = first?.number ?: 1, subject = "", sourceText = "")
        if (candidate.isTimed) {
            val times = ImportTimes(first?.start ?: LocalTime.of(8, 0)!!, first?.end ?: LocalTime.of(9, 0)!!)
            return withLessons(lessons + lesson.copy(times = times)) to id
        }
        val free = days.firstNotNullOfOrNull { day ->
            periods.firstOrNull { slot -> lessons.none { it.day == day && slot.number >= it.period && slot.number < it.period + it.span } }
                ?.let { lesson.copy(day = day, period = it.number) }
        }
        return withLessons(lessons + (free ?: lesson)) to id
    }

    /** Sets the times of period [number]; ignored unless [start] < [end] and the order of periods is kept. */
    fun settingPeriodTimes(number: Int, start: LocalTime, end: LocalTime): ImportReview {
        val index = periods.indexOfFirst { it.number == number }
        if (index < 0 || start >= end) return this
        if (index > 0 && periods[index - 1].end > start) return this
        if (index + 1 < periods.size && periods[index + 1].start < end) return this
        val edited = periods.map { if (it.number == number) it.copy(start = start, end = end, timeSource = ImportTimeSource.printed) else it }
        return copy(candidate = candidate.copy(periods = edited))
    }

    // Approval

    /**
     * The payload for the share import path. [bellScheduleName] is the localised default schedule name. Throws `ShareError` when the result does
     * not validate (shown like a share import error).
     */
    fun approve(bellScheduleName: String): SharePayloadV1 = ImportPayloadBuilder.payload(candidate, timetableName, bellScheduleName, emoji)

    private companion object {
        val whitespace = Regex("[\\s\\p{Z}\\x0B\\x85]+")

        fun key(text: String): String = text.split(whitespace).filter { it.isNotEmpty() }.joinToString(" ").lowercase()

        fun kind(kind: ImportAlternativeKind): ImportQuestion.Kind = when (kind) {
            ImportAlternativeKind.ocrReading -> ImportQuestion.Kind.ocrReading
            ImportAlternativeKind.abbreviation -> ImportQuestion.Kind.abbreviation
            ImportAlternativeKind.split -> ImportQuestion.Kind.split
            ImportAlternativeKind.normaliser -> ImportQuestion.Kind.suggestion
        }

        fun prompt(kind: ImportQuestion.Kind, alternative: ImportAlternative, lesson: ImportLesson): LocalizedText {
            val field = LocalizedArgument.Localized(LocalizedText(alternative.field.l10nKey))
            val (first, second) = alternative.values.map { LocalizedArgument.Text(it) }
            val source = LocalizedArgument.Text(lesson.sourceText)
            return when (kind) {
                ImportQuestion.Kind.ocrReading -> LocalizedText(ImportL10n.questionOCRReading, listOf(field, first, second))
                ImportQuestion.Kind.abbreviation -> LocalizedText(ImportL10n.questionAbbreviation, listOf(first, second))
                ImportQuestion.Kind.split -> LocalizedText(ImportL10n.questionSplit, listOf(source))
                ImportQuestion.Kind.suggestion -> LocalizedText(ImportL10n.questionSuggestion, listOf(field, source))
            }
        }

        fun reviewed(lesson: ImportLesson, field: ImportField): ImportLesson {
            val alternatives = lesson.alternatives.filter { it.field != field }
            val solved = buildSet {
                add(ImportConfidenceReason.ocrLow)
                when (field) {
                    ImportField.subject -> addAll(listOf(ImportConfidenceReason.abbreviation, ImportConfidenceReason.ambiguousSplit))
                    ImportField.room, ImportField.teacher, ImportField.building -> add(ImportConfidenceReason.ambiguousSplit)
                    ImportField.lessonType, ImportField.notes -> Unit
                }
                if (alternatives.none { it.kind == ImportAlternativeKind.ocrReading }) add(ImportConfidenceReason.ocrConfusion)
                if (alternatives.none { it.kind == ImportAlternativeKind.normaliser }) add(ImportConfidenceReason.normaliser)
            }
            // The user has read this cell.
            return rescored(lesson.copy(alternatives = alternatives, reasons = lesson.reasons - solved, ocrConfidence = 1.0))
        }

        fun rescored(lesson: ImportLesson): ImportLesson =
            lesson.copy(confidence = ImportScoring.confidence(lesson.ocrConfidence, lesson.reasons))
    }
}

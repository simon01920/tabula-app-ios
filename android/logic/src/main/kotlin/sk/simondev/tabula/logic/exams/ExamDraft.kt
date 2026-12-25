package sk.simondev.tabula.logic.exams

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.logic.editors.EditorEntities
import sk.simondev.tabula.logic.editors.EditorText
import java.time.Instant

/**
 * Edit state of the exam editor. Title is required; an end needs a start and must be after it; blank room / building / notes are stored as
 * absent; blank topics are dropped. Everything the editor does not show (completion, sync metadata) is preserved.
 *
 * [timeMode] is a view over start / end, never stored: during a lesson = the times of one lesson of that day, custom = start and optional end,
 * all day = no start. Change plain fields with `copy`, the time through the `with…` functions.
 */
data class ExamDraft(
    val examID: EntityID<Exam>,
    val timetableID: EntityID<Timetable>?,
    val subjectID: EntityID<Subject>?,
    val title: String,
    /** `ExamKind.rawValue` (open vocabulary). */
    val kindRaw: String,
    val date: LocalDate,
    val hasStart: Boolean,
    val start: LocalTime,
    val hasEnd: Boolean,
    val end: LocalTime,
    val room: String,
    val building: String,
    val topics: List<Topic>,
    val notes: String,
    val reminderOverride: ReminderOverride?,
    /** How the time is chosen. Derived from the fields on opening. */
    val timeMode: ExamTimeMode,
    /** The lesson chosen while [timeMode] is `lesson`. */
    val chosenLessonID: OccurrenceID? = null,
    internal val base: Exam?,
) {
    /** One topic line; [id] only keeps list rows stable while editing. */
    data class Topic(val id: Int, val text: String)

    /** A problem that blocks saving. */
    enum class Issue {
        noTitle, endNotAfterStart;

        /** Catalog key of the explanation. */
        val l10nKey: String get() = "exams.editor.issue.$name"
    }

    val isNew: Boolean get() = base == null

    /** What counts as an edit: not the topic ids, the time mode, or a time that is switched off. */
    private val edits: List<Any?>
        get() = listOf(
            examID, timetableID, subjectID, title, kindRaw, date, if (hasStart) start else null, hasStart, if (hasEnd) end else null, hasEnd,
            room, building, notes, topics.map { it.text }, reminderOverride,
        )

    override fun equals(other: Any?): Boolean = other is ExamDraft && edits == other.edits
    override fun hashCode(): Int = edits.hashCode()

    // Editing

    /** Kinds the picker offers: the known ones, plus the current value when it is a custom word. */
    val kindChoices: List<ExamKind> get() = (ExamKind.knownValues + ExamKind(kindRaw)).distinct()

    /** Turns the start time on / off. Switching it off also drops the end. */
    fun withHasStart(on: Boolean): ExamDraft = copy(hasStart = on, hasEnd = hasEnd && on)

    /** Turns the end time on / off. Switching it on proposes one hour after the start. */
    fun withHasEnd(on: Boolean): ExamDraft = when {
        on && !hasStart -> this
        on && end <= start -> copy(hasEnd = true, end = start.adding(defaultLength) ?: start)
        else -> copy(hasEnd = on)
    }

    /**
     * The modes to offer for the lessons of the chosen date: "During a lesson" only when there is a lesson (or it is the current mode, so it
     * never vanishes under the user).
     */
    fun availableTimeModes(choices: List<ExamLessonChoice>): List<ExamTimeMode> =
        ExamTimeMode.entries.filter { it != ExamTimeMode.lesson || choices.isNotEmpty() || timeMode == ExamTimeMode.lesson }

    /**
     * Switches the mode. Lesson: the lesson already chosen, else the one with the current times, else the first; custom: keeps the current
     * times; all day: no start, no end.
     */
    fun withTimeMode(mode: ExamTimeMode, choices: List<ExamLessonChoice>): ExamDraft = when (mode) {
        ExamTimeMode.allDay -> withHasStart(false).copy(chosenLessonID = null, timeMode = mode)
        ExamTimeMode.custom -> withHasStart(true).copy(chosenLessonID = null, timeMode = mode)
        ExamTimeMode.lesson ->
            (choices.firstOrNull { it.id == chosenLessonID } ?: matching(choices) ?: choices.firstOrNull())?.let(::choosingLesson) ?: this
    }

    /** Chooses a lesson: its times become the exam's start and end; an exam without a subject gets the lesson's. */
    fun choosingLesson(choice: ExamLessonChoice): ExamDraft = copy(
        timeMode = ExamTimeMode.lesson, chosenLessonID = choice.id, hasStart = true, start = choice.start, hasEnd = true, end = choice.end,
        subjectID = subjectID ?: choice.subject.id,
    )

    /**
     * Re-reads the mode against the lessons of the (possibly changed) date: an exam whose times are exactly one lesson's becomes "During a
     * lesson"; a chosen lesson that is no longer on the date turns into custom time.
     */
    fun syncingTimeMode(choices: List<ExamLessonChoice>): ExamDraft {
        val match = matching(choices)
        return when {
            timeMode == ExamTimeMode.lesson && chosenLessonID != null && choices.none { it.id == chosenLessonID } ->
                copy(chosenLessonID = null, timeMode = ExamTimeMode.custom)
            timeMode == ExamTimeMode.custom && match != null -> copy(chosenLessonID = match.id, timeMode = ExamTimeMode.lesson)
            else -> this
        }
    }

    private fun matching(choices: List<ExamLessonChoice>): ExamLessonChoice? =
        if (hasStart && hasEnd) choices.firstOrNull { it.start == start && it.end == end } else null

    fun addingTopic(): ExamDraft = copy(topics = topics + Topic((topics.maxOfOrNull { it.id } ?: -1) + 1, ""))

    fun removingTopics(offsets: Set<Int>): ExamDraft = copy(topics = topics.filterIndexed { index, _ -> index !in offsets })

    /** Moves the topics at [from] in front of the one that is at [to] now (`topics.size` = the end), like SwiftUI's `move`. */
    fun movingTopics(from: Set<Int>, to: Int): ExamDraft {
        val (moving, rest) = topics.withIndex().partition { it.index in from }
        val target = (to - from.count { it < to }).coerceIn(0, rest.size)
        return copy(topics = (rest.take(target) + moving + rest.drop(target)).map { it.value })
    }

    // Saving

    val issues: List<Issue>
        get() = listOfNotNull(
            if (EditorText.trimmedOrNil(title) == null) Issue.noTitle else null,
            if (hasStart && hasEnd && end <= start) Issue.endNotAfterStart else null,
        )

    val canSave: Boolean get() = issues.isEmpty()

    /** `completedAt` of the exam when the editor opened (the editor never changes it). */
    val openedCompletedAt: Instant? get() = base?.completedAt

    /** The exam to store, or null while [issues] is not empty. `AppModel.apply` stamps the metadata. */
    fun makeExam(): Exam? {
        val cleanTitle = EditorText.trimmedOrNil(title)
        if (!canSave || cleanTitle == null) return null
        return (base ?: Exam(examID, EditorEntities.placeholderMeta, title = cleanTitle, date = date)).copy(
            timetableID = timetableID, subjectID = subjectID, title = cleanTitle, kind = ExamKind(kindRaw), date = date,
            start = if (hasStart) start else null, end = if (hasStart && hasEnd) end else null, room = EditorText.trimmedOrNil(room),
            building = EditorText.trimmedOrNil(building), notes = EditorText.trimmedOrNil(notes),
            topics = EditorText.cleanedList(topics.map { it.text }), reminderOverride = reminderOverride,
        )
    }

    companion object {
        internal val defaultStart: LocalTime = LocalTime.of(8, 0)!!
        /** Minutes. */
        internal const val defaultLength = 60

        /** Edits [exam]. */
        fun of(exam: Exam): ExamDraft = of(exam, base = exam)

        /** A new exam a week from [today], linked to [timetableID]. */
        fun new(
            id: EntityID<Exam>, today: LocalDate, timetableID: EntityID<Timetable>?, subjectID: EntityID<Subject>? = null,
        ): ExamDraft = of(
            Exam(id, EditorEntities.placeholderMeta, timetableID, subjectID, title = "", kind = ExamKind.written, date = today.adding(days = 7)),
            base = null,
        )

        private fun of(exam: Exam, base: Exam?) = ExamDraft(
            examID = exam.id, timetableID = exam.timetableID, subjectID = exam.subjectID, title = exam.title, kindRaw = exam.kind.rawValue,
            date = exam.date, hasStart = exam.start != null, start = exam.start ?: defaultStart,
            hasEnd = exam.start != null && exam.end != null, end = exam.end ?: defaultStart.adding(defaultLength)!!,
            room = exam.room.orEmpty(), building = exam.building.orEmpty(),
            topics = exam.topics.mapIndexed { index, text -> Topic(index, text) }, notes = exam.notes.orEmpty(),
            reminderOverride = exam.reminderOverride, timeMode = if (exam.start == null) ExamTimeMode.allDay else ExamTimeMode.custom, base = base,
        )
    }
}

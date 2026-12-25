package sk.simondev.tabula.logic.exams

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.logic.editors.EditorEntities
import sk.simondev.tabula.logic.editors.EditorText
import java.time.Instant
import java.util.UUID

/**
 * Edit state of the exam editor.
 *
 * Rules: title is required; an end needs a start and must be after it; blank room / building / notes are stored as absent; blank topics are
 * dropped. The editor offers room, building and notes whatever the timetable's field visibility says (visibility shapes summaries only).
 * Everything the editor does not show (completion, sync metadata) is preserved from the exam being edited.
 *
 * "When": [timeMode] is a view over the start / end fields, never stored. During a lesson = the times of one lesson of that day (copied into
 * start / end), Custom time = start and optional end, All day = no start.
 *
 * Change [hasStart], [hasEnd], [timeMode] and [chosenLessonID] only through the functions below: they keep the fields consistent.
 */
class ExamDraft private constructor(private val fields: Fields, private val base: Exam?) {
    /** One topic line; [id] only keeps list rows stable while editing. */
    data class Topic(val id: Int, val text: String)

    /** A problem that blocks saving. */
    enum class Issue {
        noTitle, endNotAfterStart;

        /** Catalog key of the explanation. */
        val l10nKey: String get() = "exams.editor.issue.$name"
    }

    private data class Fields(
        val examID: EntityID<Exam>, val timetableID: EntityID<Timetable>?, val subjectID: EntityID<Subject>?, val title: String,
        val kindRaw: String, val date: LocalDate, val hasStart: Boolean, val start: LocalTime, val hasEnd: Boolean, val end: LocalTime,
        val room: String, val building: String, val topics: List<Topic>, val notes: String, val reminderOverride: ReminderOverride?,
        val timeMode: ExamTimeMode, val chosenLessonID: OccurrenceID?, val nextTopicID: Int,
    )

    val examID get() = fields.examID
    val isNew: Boolean get() = base == null
    val timetableID get() = fields.timetableID
    val subjectID get() = fields.subjectID
    val title get() = fields.title
    /** `ExamKind.rawValue` (open vocabulary). */
    val kindRaw get() = fields.kindRaw
    val date get() = fields.date
    val hasStart get() = fields.hasStart
    val start get() = fields.start
    val hasEnd get() = fields.hasEnd
    val end get() = fields.end
    val room get() = fields.room
    val building get() = fields.building
    val topics get() = fields.topics
    val notes get() = fields.notes
    val reminderOverride get() = fields.reminderOverride
    /** How the time is chosen. Derived from the fields on opening; never stored. */
    val timeMode get() = fields.timeMode
    /** The lesson chosen while [timeMode] is [ExamTimeMode.lesson]. */
    val chosenLessonID get() = fields.chosenLessonID

    private fun with(fields: Fields) = ExamDraft(fields, base)

    /** The draft with independent fields replaced. */
    fun copy(
        timetableID: EntityID<Timetable>? = this.timetableID, subjectID: EntityID<Subject>? = this.subjectID, title: String = this.title,
        kindRaw: String = this.kindRaw, date: LocalDate = this.date, start: LocalTime = this.start, end: LocalTime = this.end,
        room: String = this.room, building: String = this.building, topics: List<Topic> = this.topics, notes: String = this.notes,
        reminderOverride: ReminderOverride? = this.reminderOverride,
    ): ExamDraft = with(fields.copy(
        timetableID = timetableID, subjectID = subjectID, title = title, kindRaw = kindRaw, date = date, start = start, end = end, room = room,
        building = building, topics = topics, notes = notes, reminderOverride = reminderOverride,
    ))

    /** Equal when they would store the same exam: times that are switched off and row ids do not count. */
    override fun equals(other: Any?): Boolean = other is ExamDraft && comparable() == other.comparable()
    override fun hashCode(): Int = comparable().hashCode()

    private fun comparable() = fields.copy(
        start = if (hasStart) start else LocalTime.midnight, end = if (hasEnd) end else LocalTime.midnight,
        topics = topics.map { it.copy(id = 0) }, timeMode = ExamTimeMode.custom, chosenLessonID = null, nextTopicID = 0,
    )

    // Fields

    /** Kinds the picker offers: the known ones, plus the current value when it is a custom word. */
    val kindChoices: List<ExamKind> get() = (ExamKind.knownValues + ExamKind(kindRaw)).distinct()

    /** Turns the start time on / off. Switching it off also drops the end. */
    fun withHasStart(on: Boolean): ExamDraft = with(fields.copy(hasStart = on, hasEnd = hasEnd && on))

    /** Turns the end time on / off. Switching it on proposes one hour after the start. */
    fun withHasEnd(on: Boolean): ExamDraft = when {
        on && !hasStart -> this
        on && end <= start -> with(fields.copy(hasEnd = true, end = start.adding(minutes = defaultLength) ?: start))
        else -> with(fields.copy(hasEnd = on))
    }

    // When

    /**
     * The modes to offer for the lessons of the chosen date: "During a lesson" only when there is a lesson (or it is the current mode, so it
     * never vanishes under the user).
     */
    fun availableTimeModes(choices: List<ExamLessonChoice>): List<ExamTimeMode> =
        ExamTimeMode.entries.filter { it != ExamTimeMode.lesson || choices.isNotEmpty() || timeMode == ExamTimeMode.lesson }

    /**
     * Switches the mode. Lesson: the lesson already chosen, else the one with the current times, else the first; Custom: keeps the current
     * times (a start of 8:00 when there was none); All day: no start, no end.
     */
    fun withTimeMode(mode: ExamTimeMode, choices: List<ExamLessonChoice>): ExamDraft = when (mode) {
        ExamTimeMode.lesson -> {
            val keep = choices.firstOrNull { it.id == chosenLessonID }
                ?: choices.firstOrNull { hasStart && it.start == start && hasEnd && it.end == end } ?: choices.firstOrNull()
            if (keep == null) this else choosingLesson(keep)
        }
        else -> with(withHasStart(mode == ExamTimeMode.custom).fields.copy(chosenLessonID = null, timeMode = mode))
    }

    /** Chooses a lesson: its times become the exam's start and end; an exam without a subject gets the lesson's. */
    fun choosingLesson(choice: ExamLessonChoice): ExamDraft = with(fields.copy(
        timeMode = ExamTimeMode.lesson, chosenLessonID = choice.id, hasStart = true, start = choice.start, hasEnd = true, end = choice.end,
        subjectID = subjectID ?: choice.subject.id,
    ))

    /**
     * Re-reads the mode against the lessons of the (possibly changed) date: a stored exam whose times are exactly one lesson's opens as
     * "During a lesson"; a chosen lesson that is no longer on the date turns into Custom time.
     */
    fun syncingTimeMode(choices: List<ExamLessonChoice>): ExamDraft = when (timeMode) {
        ExamTimeMode.lesson ->
            if (chosenLessonID == null || choices.any { it.id == chosenLessonID }) this
            else with(fields.copy(chosenLessonID = null, timeMode = ExamTimeMode.custom))
        ExamTimeMode.custom -> choices.firstOrNull { hasEnd && it.start == start && it.end == end }
            ?.let { with(fields.copy(chosenLessonID = it.id, timeMode = ExamTimeMode.lesson)) } ?: this
        ExamTimeMode.allDay -> this
    }

    // Topics

    fun addingTopic(): ExamDraft = with(fields.copy(topics = topics + Topic(fields.nextTopicID, ""), nextTopicID = fields.nextTopicID + 1))
    fun removingTopics(indices: Set<Int>): ExamDraft = copy(topics = topics.filterIndexed { index, _ -> index !in indices })
    /** [to] is a position in the list before the move. */
    fun movingTopics(from: Set<Int>, to: Int): ExamDraft {
        val (moving, rest) = topics.withIndex().partition { it.index in from }
        val target = (to - from.count { it < to }).coerceIn(0, rest.size)
        return copy(topics = (rest.take(target) + moving + rest.drop(target)).map { it.value })
    }

    // Saving

    val issues: List<Issue>
        get() = buildList {
            if (EditorText.trimmedOrNil(title) == null) add(Issue.noTitle)
            if (hasStart && hasEnd && end <= start) add(Issue.endNotAfterStart)
        }

    val canSave: Boolean get() = issues.isEmpty()

    /** `completedAt` of the exam when the editor opened (the editor never changes it; `EditorStoreMerge`). */
    val openedCompletedAt: Instant? get() = base?.completedAt

    /** The exam to store (`AppModel.apply(upsert(…))` stamps the metadata), or null while [issues] is not empty. */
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
        internal const val defaultLength = 60

        /** Edits [exam]. */
        fun of(exam: Exam) = ExamDraft(
            Fields(
                exam.id, exam.timetableID, exam.subjectID, exam.title, exam.kind.rawValue, exam.date, hasStart = exam.start != null,
                start = exam.start ?: defaultStart, hasEnd = exam.start != null && exam.end != null,
                end = exam.end ?: defaultStart.adding(minutes = defaultLength)!!, room = exam.room.orEmpty(), building = exam.building.orEmpty(),
                topics = exam.topics.mapIndexed(::Topic), notes = exam.notes.orEmpty(), reminderOverride = exam.reminderOverride,
                timeMode = if (exam.start == null) ExamTimeMode.allDay else ExamTimeMode.custom, chosenLessonID = null,
                nextTopicID = exam.topics.size,
            ),
            exam,
        )

        /** A new exam a week from [today], linked to [timetableID]. */
        fun new(
            today: LocalDate, timetableID: EntityID<Timetable>?, subjectID: EntityID<Subject>? = null, id: EntityID<Exam> = EntityID(UUID.randomUUID()),
        ) = ExamDraft(
            of(Exam(id, EditorEntities.placeholderMeta, timetableID, subjectID, title = "", date = today.adding(days = 7))).fields, base = null,
        )
    }
}

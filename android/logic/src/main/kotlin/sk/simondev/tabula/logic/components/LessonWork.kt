package sk.simondev.tabula.logic.components

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.tasks.dueKey
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.logic.thenByText

// Tasks and exams that belong to a lesson occurrence: the "2 tasks" / "Exam" badges on lesson tiles, grid cells, time blocks and list
// rows, the TalkBack phrases, and the lesson detail's "Homework & tasks" list.
//
// Matching rule (each task / exam is attached to AT MOST ONE occurrence, so nothing is counted twice):
//   1. A task with `linkedLesson` belongs to exactly that occurrence (recurring lesson ID + date), when that occurrence is among the
//      given lessons. A linked task never matches by subject.
//   2. Otherwise (no link, or the linked occurrence no longer exists that day) a task with a subject and a known due date belongs to the
//      subject's *anchor* occurrence on the due date: the first (by start time) non-cancelled occurrence of that subject that day, else the
//      first cancelled one. A date + time due still anchors by date (homework due "Mon 8:00" shows on Monday's first lesson of it).
//   3. An exam (subject + date) belongs to the occurrence of its subject that day whose time range contains the exam's start (non-cancelled
//      first), else to the anchor occurrence.
//   Tasks without subject and date, undated / unknown-due tasks and tombstones never match.
//   Badges count OPEN tasks only (the detail still lists completed ones). Exams show whether completed or not.
// Pass whole days (every occurrence of each shown date), otherwise the anchor of a day may be missed.

/** What belongs to one lesson occurrence. */
data class LessonWork(
    /** Open tasks, in due / priority / title order. */
    val openTaskIDs: List<EntityID<TaskItem>> = emptyList(),
    /** Completed tasks (listed in the lesson detail, never counted in the badge). */
    val completedTaskIDs: List<EntityID<TaskItem>> = emptyList(),
    val examIDs: List<EntityID<Exam>> = emptyList(),
    /** The student marked this occurrence as missed (false while absence tracking is off). */
    val isAbsent: Boolean = false,
) {
    /** The badges this occurrence shows (null when there is nothing to show). */
    val badges: LessonBadges? get() = LessonBadges(openTaskIDs.size, examIDs.isNotEmpty(), isAbsent).takeIf { !it.isEmpty }
}

/** The visible badges of an occurrence: "Absent", "2 tasks" and/or "Exam". Always icon + text (+ a TalkBack phrase). */
data class LessonBadges(val openTasks: Int, val hasExam: Boolean, /** Marked as a missed lesson. */ val isAbsent: Boolean = false) {
    val isEmpty: Boolean get() = openTasks <= 0 && !hasExam && !isAbsent

    /** "Absent", null when not marked. */
    fun absentText(renderer: LocalizedTextRenderer): String? = if (isAbsent) renderer.string("lesson.badge.absent") else null

    /** "2 tasks", null when there are none. */
    fun tasksText(renderer: LocalizedTextRenderer): String? = if (openTasks > 0) renderer.format("lesson.badge.tasks", openTasks) else null

    /** "Exam", null without an exam. */
    fun examText(renderer: LocalizedTextRenderer): String? = if (hasExam) renderer.string("lesson.badge.exam") else null

    /** The TalkBack phrases appended to the lesson sentence ("2 open tasks", "exam"). */
    fun accessibilityParts(renderer: LocalizedTextRenderer): List<String> = listOfNotNull(
        if (isAbsent) renderer.string("a11y.lesson.absent") else null,
        if (openTasks > 0) renderer.format("a11y.lesson.tasks", openTasks) else null,
        if (hasExam) renderer.string("a11y.lesson.exam") else null,
    )

    companion object {
        val absentSymbol = AppSymbol.absent.rawValue
        val taskSymbol = AppSymbol.task.rawValue
        val examSymbol = AppSymbol.exam.rawValue
    }
}

/** Tasks and exams per occurrence for a set of shown days. */
data class LessonWorkIndex(val byOccurrence: Map<OccurrenceID, LessonWork> = emptyMap()) {
    /** The work of [occurrence] (empty when nothing belongs to it). */
    operator fun get(occurrence: OccurrenceID): LessonWork = byOccurrence[occurrence] ?: LessonWork()

    fun badges(occurrence: OccurrenceID): LessonBadges? = byOccurrence[occurrence]?.badges

    private data class DaySubject(val date: LocalDate, val subjectID: EntityID<Subject>)

    companion object {
        /** No work anywhere. */
        val empty = LessonWorkIndex()

        /**
         * The index for [lessons] (whole days) from the database's tasks and exams (tombstones are ignored). [absent]: the occurrences marked
         * as missed (empty when absence tracking is off).
         */
        fun make(
            lessons: List<ResolvedLesson>, tasks: List<TaskItem>, exams: List<Exam>, absent: Set<OccurrenceID> = emptySet(),
        ): LessonWorkIndex {
            if (lessons.isEmpty()) return empty
            val ordered = lessons.sortedWith(compareBy({ it.date }, { it.startTime }, { it.endTime }, { it.id }))
            val byLink = HashMap<LessonLink, OccurrenceID>()
            for (lesson in ordered) {
                (lesson.source as? ResolvedLesson.Source.Lesson)?.let { byLink.putIfAbsent(LessonLink(it.id, lesson.date), lesson.id) }
            }
            val bySubjectDay = ordered.groupBy { DaySubject(it.date, it.subject.id) }
            /** The first occurrence that takes place, else the first cancelled one. */
            fun List<ResolvedLesson>.anchor() = firstOrNull { it.status != ResolvedLesson.Status.cancelled } ?: firstOrNull()
            fun sameDay(date: LocalDate, subjectID: EntityID<Subject>?) = subjectID?.let { bySubjectDay[DaySubject(date, it)] }.orEmpty()

            val result = LinkedHashMap<OccurrenceID, LessonWork>()
            fun add(occurrence: OccurrenceID, change: LessonWork.() -> LessonWork) {
                result[occurrence] = (result[occurrence] ?: LessonWork()).change()
            }
            // Match first, then sort only the matched items: the completed history of other days is never sorted.
            // Revision happens beside the lessons, not for one.
            tasks.filter { !it.isDeleted && it.kind != TaskKind.study }.mapNotNull { task ->
                val occurrence = task.linkedLesson?.let(byLink::get) ?: task.due?.date?.let { sameDay(it, task.subjectID).anchor()?.id }
                occurrence?.let { task to it }
            }.sortedWith(compareBy(taskOrder) { it.first }).forEach { (task, occurrence) ->
                add(occurrence) {
                    if (task.isCompleted) copy(completedTaskIDs = completedTaskIDs + task.id) else copy(openTaskIDs = openTaskIDs + task.id)
                }
            }
            exams.filter { !it.isDeleted }.mapNotNull { exam ->
                val candidates = sameDay(exam.date, exam.subjectID)
                val containing = exam.start?.let { start -> candidates.filter { it.startTime <= start && start < it.endTime } }.orEmpty()
                (containing.anchor() ?: candidates.anchor())?.let { exam to it.id }
            }.sortedWith(compareBy(examOrder) { it.first }).forEach { (exam, occurrence) -> add(occurrence) { copy(examIDs = examIDs + exam.id) } }
            for (lesson in lessons) if (lesson.id in absent) add(lesson.id) { copy(isAbsent = true) }
            return LessonWorkIndex(result)
        }

        /** Due date/time ascending (undated last), then priority (highest first), title, id: as the Tasks tab sorts. */
        internal val taskOrder: Comparator<TaskItem> =
            compareBy<TaskItem> { it.dueKey }.thenByDescending { it.priority }.thenByText { it.title }.thenBy { it.id }

        /** Date, start (untimed first), title, id. */
        internal val examOrder: Comparator<Exam> =
            compareBy<Exam>({ it.date }, { it.start ?: LocalTime.midnight }).thenByText { it.title }.thenBy { it.id }
    }
}

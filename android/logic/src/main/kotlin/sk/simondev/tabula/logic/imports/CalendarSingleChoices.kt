package sk.simondev.tabula.logic.imports

import sk.simondev.tabula.core.imports.ICSSingleChoice
import sk.simondev.tabula.core.imports.ICSSingleEvent
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Timetable

/**
 * State of the "One-Time Events" section of the calendar import preview (STUDENT_TOOLS.md §4.1): the view shows [visibleIndices], changes
 * choices through this model and hands [choices] to `ICSImportResult.payload(choices)`.
 */
data class CalendarSingleChoices(
    val events: List<ICSSingleEvent>,
    /** One per event, the suggestion first. */
    val choices: List<ICSSingleChoice> = events.map { it.suggestion },
    val isShowingAll: Boolean = events.size <= visibleLimit,
) {
    /** Rows to show now. */
    val visibleIndices: IntRange get() = 0 until if (isShowingAll) events.size else minOf(events.size, visibleLimit)
    /** Rows behind "Show All"; 0 = no such button. */
    val hiddenCount: Int get() = events.size - visibleIndices.count()

    fun showingAll() = copy(isShowingAll = true)

    /** A choice the event does not offer (a lesson on a day without a time) is ignored. */
    fun choosing(choice: ICSSingleChoice, at: Int): CalendarSingleChoices =
        if (choice !in events.getOrNull(at)?.choices.orEmpty()) this else copy(choices = choices.mapIndexed { index, old -> if (index == at) choice else old })

    /**
     * The groups of "Choose for All", by suggestion (Exam, then Single Lesson), each only when it has events. A bulk choice never reaches
     * the other group, so "all exams" cannot turn a weekly course listed for its name into exams.
     */
    val groups: List<ICSSingleChoice> get() = listOf(ICSSingleChoice.exam, ICSSingleChoice.lesson).filter { group -> events.any { it.suggestion == group } }

    /** The same choice for every event suggested as [suggested] that offers it; the others keep theirs. */
    fun choosingAll(choice: ICSSingleChoice, suggested: ICSSingleChoice) = copy(
        choices = events.zip(choices) { event, old -> if (event.suggestion == suggested && choice in event.choices) choice else old },
    )

    /** TalkBack's volume keys: the next (`+1`) or previous (`-1`) offered choice, stopping at the ends. */
    fun stepping(at: Int, by: Int): CalendarSingleChoices {
        val offered = events.getOrNull(at)?.choices ?: return this
        return choosing(offered[(offered.indexOf(choices[at]) + by).coerceIn(offered.indices)], at)
    }

    fun count(choice: ICSSingleChoice): Int = choices.count { it == choice }

    /** The choice all events suggested as [suggested] share; null when they differ or there are none (nothing ticked). */
    fun commonChoice(suggested: ICSSingleChoice): ICSSingleChoice? =
        choices.filterIndexed { index, _ -> events[index].suggestion == suggested }.distinct().singleOrNull()

    companion object {
        /** Rows shown before "Show All", so a file with hundreds of one-time events keeps the preview usable. */
        const val visibleLimit = 20
    }
}

/**
 * Where the preview's result goes (STUDENT_TOOLS.md §4.1): exams without lessons go into the active timetable (no empty new timetable, no
 * Replace, no free-limit question); anything else, or no timetable yet, is a new timetable.
 */
sealed interface CalendarImportDestination {
    data object NewTimetable : CalendarImportDestination
    data class ExamsInto(val timetable: EntityID<Timetable>) : CalendarImportDestination

    companion object {
        fun of(lessonCount: Int, examCount: Int, activeTimetable: EntityID<Timetable>?): CalendarImportDestination =
            if (lessonCount == 0 && examCount > 0 && activeTimetable != null) ExamsInto(activeTimetable) else NewTimetable
    }
}

package sk.simondev.tabula.logic.editors

import sk.simondev.tabula.core.support.characterCount

/**
 * How the lesson editor offers the weeks of a week rotation. "Every week" is an explicit, default choice. Storage: `cycleWeeks` is null for
 * every week, else the chosen 1-based weeks; `LessonDraft.cycleWeeks` holds the same set, with empty (or all weeks) meaning every week.
 * - a two-week cycle: a segmented control "Every week | Week A | Week B" ([Segment]);
 * - a longer cycle: a multi-select list whose first row "Every week" is checked by default ([toggling]).
 */
object CycleWeekSelection {
    enum class Style { segmented, list }

    /** One segment of the two-week control. */
    sealed interface Segment {
        data object EveryWeek : Segment
        data class Week(val week: Int) : Segment
    }

    /** How a week is named in the control. */
    sealed interface WeekName {
        /** No name: "Week 2" (catalog `editor.cycleWeek.name`). */
        data class Numbered(val week: Int) : WeekName
        /** A short user name such as "A": "Week A" (catalog `editor.lesson.weeks.named`). */
        data class Named(val label: String) : WeekName
        /** A longer user name such as "Odd" / "Párny": shown as it is. */
        data class Verbatim(val label: String) : WeekName
    }

    /** The control for a cycle of [length] weeks; null when there is nothing to choose. */
    fun style(length: Int): Style? = if (length < 2) null else if (length == 2) Style.segmented else Style.list

    fun allWeeks(length: Int): Set<Int> = (1..maxOf(1, length)).toSet()

    /** True when [weeks] means every week (nothing chosen, or every week of the cycle chosen). */
    fun isEveryWeek(weeks: Set<Int>, length: Int): Boolean = normalized(weeks, length).isEmpty()

    /** The segments of a two-week control, "Every week" first. */
    fun segments(length: Int): List<Segment> = listOf(Segment.EveryWeek) + allWeeks(length).map(Segment::Week)

    /** The segment that shows [weeks] (draft or stored value). */
    fun segment(of: Set<Int>, length: Int): Segment = normalized(of, length).singleOrNull()?.let(Segment::Week) ?: Segment.EveryWeek

    /** The draft value for [segment]. */
    fun weeks(segment: Segment): Set<Int> = if (segment is Segment.Week) setOf(segment.week) else emptySet()

    /** The list's "Every week" row: always resets to every week. */
    fun selectingEveryWeek(): Set<Int> = emptySet()

    /**
     * The draft value after tapping [week] in the list. From "every week", tapping a week chooses only that week; unchecking the last week or
     * checking every week returns to "every week".
     */
    fun toggling(week: Int, weeks: Set<Int>, length: Int): Set<Int> {
        if (week !in allWeeks(length)) return weeks
        val chosen = normalized(weeks, length)
        return normalized(if (week in chosen) chosen - week else chosen + week, length)
    }

    /** True when the list row of [week] shows a checkmark. */
    fun isChecked(week: Int, weeks: Set<Int>, length: Int): Boolean = week in normalized(weeks, length)

    /** The name of week [of] with the rotation's optional labels: one or two characters read as a name ("Week A"), longer ones stand alone. */
    fun name(of: Int, labels: List<String>?): WeekName {
        val label = DayChoices.label(of, labels) ?: return WeekName.Numbered(of)
        return if (label.characterCount <= 2) WeekName.Named(label) else WeekName.Verbatim(label)
    }

    /** The chosen weeks of the cycle, empty for every week. */
    internal fun normalized(weeks: Set<Int>, length: Int): Set<Int> {
        val all = allWeeks(length)
        return weeks.intersect(all).takeIf { it != all }.orEmpty()
    }
}

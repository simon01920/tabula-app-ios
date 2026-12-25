package sk.simondev.tabula.logic.components

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.GridLayout
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.support.characterCount
import sk.simondev.tabula.core.support.isSpaceOrNewline
import sk.simondev.tabula.logic.editors.EditorText
import sk.simondev.tabula.logic.formatting.CatalogArgument
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer

// Navigation state of the Timetable tab. Week arithmetic uses the *display* week start (`CalendarContext.firstWeekday`); rotation
// arithmetic stays with `RotationResolver` (the timetable's own `rotationWeekStart`), as GridLayout does.

/**
 * How a rotation position is shown ("Week A", "Odd week", "Week 2", "Day B", "Day 3"). Every label is one complete catalog phrase
 * ([catalogKey] + optional [argument]); a user label is never glued after "Week " unless it is a short token such as "A", "2" or "II".
 */
sealed interface CycleLabel {
    /** A cycle week named by a short token: the user's "A"/"B"/"2", or a derived letter for A/B weeks. */
    data class NamedWeek(val label: String) : CycleLabel
    /** A numbered cycle week (cycles of 3+ weeks without labels). */
    data class NumberedWeek(val number: Int) : CycleLabel
    /** A two-week cycle counted by the printed ISO week number: "Odd week" / "Even week". */
    data class ParityWeek(val isOdd: Boolean) : CycleLabel
    /** A user label that is a word or phrase ("Párny", "Blue week"): shown as written, never prefixed. */
    data class CustomWeek(val label: String) : CycleLabel
    /** A cycle day named by a short token. */
    data class NamedDay(val label: String) : CycleLabel
    data class NumberedDay(val number: Int) : CycleLabel
    /** A user day label that is a word or phrase: shown as written. */
    data class CustomDay(val label: String) : CycleLabel

    /** Catalog key of the phrase; null for user labels shown as written. */
    val catalogKey: String?
        get() = when (this) {
            is NamedWeek -> "timetable.cycle.namedWeek"
            is NumberedWeek -> "timetable.cycle.numberedWeek"
            is ParityWeek -> if (isOdd) "timetable.cycle.oddWeek" else "timetable.cycle.evenWeek"
            is NamedDay -> "timetable.cycle.namedDay"
            is NumberedDay -> "timetable.cycle.numberedDay"
            is CustomWeek, is CustomDay -> null
        }

    /** The format argument, if the phrase has one. */
    val argument: CatalogArgument?
        get() = when (this) {
            is NamedWeek -> CatalogArgument.Text(label)
            is NamedDay -> CatalogArgument.Text(label)
            is CustomWeek -> CatalogArgument.Text(label)
            is CustomDay -> CatalogArgument.Text(label)
            is NumberedWeek -> CatalogArgument.Integer(number.toLong())
            is NumberedDay -> CatalogArgument.Integer(number.toLong())
            is ParityWeek -> null
        }

    /** The rendered text ("Week A", "Odd week", or the user's own label). */
    fun text(renderer: LocalizedTextRenderer): String = when (this) {
        is CustomWeek -> label
        is CustomDay -> label
        else -> renderer.format(catalogKey!!, listOfNotNull(argument))
    }

    companion object {
        /** Longest non-numeric user label that is still treated as a token after "Week"/"Day" ("A", "B", "A1", "II"). */
        const val maximumTokenLength = 2

        /** True for labels such as "A", "II" or "12" that read as a name after "Week"/"Day"; false for words such as "Odd". */
        fun isToken(label: String): Boolean = label.isNotEmpty() && label.none(::isSpaceOrNewline) &&
            (label.characterCount <= maximumTokenLength || label.all { Character.getType(it).let { type -> type in 9..11 } })

        /**
         * The label of a week-cycle week, or null without a week cycle. Order: the user's label (a short token → "Week A", a word → the word
         * itself); else, for a two-week cycle anchored to the printed (strict) ISO week number, "Odd week" / "Even week"; else "Week A"/"Week B"
         * for two weeks and "Week n" for longer cycles. A continuous parity count can disagree with the printed number after a 53-week year, so
         * it keeps A/B.
         */
        fun week(cycleWeek: Int?, scheme: RotationScheme, userLabel: String?): CycleLabel? {
            val cycle = (scheme as? RotationScheme.WeekCycle)?.cycle ?: return null
            if (cycleWeek == null) return null
            EditorText.trimmedOrNil(userLabel)?.let { return if (isToken(it)) NamedWeek(it) else CustomWeek(it) }
            if (cycle.length != 2 || cycleWeek !in 1..2) return NumberedWeek(cycleWeek)
            val anchor = cycle.anchor
            if (anchor is WeekCycleAnchor.IsoWeekParity && anchor.policy.effective == ISOWeekParityPolicy.strict) {
                // cycle week = (isoWeek - 1 + offset) mod 2 + 1, so the ISO week is odd exactly when (cycleWeek - 1 - offset) is even.
                return ParityWeek(isOdd = Math.floorMod(cycleWeek - 1 - Math.floorMod(anchor.offset, 2), 2) == 0)
            }
            return NamedWeek(if (cycleWeek == 1) "A" else "B")
        }

        /** The label of a day-cycle day, or null unless [dayKey] is a cycle day. */
        fun day(dayKey: DayKey?, userLabel: String?): CycleLabel? {
            val index = (dayKey as? DayKey.CycleDay)?.index ?: return null
            return EditorText.trimmedOrNil(userLabel)?.let { if (isToken(it)) NamedDay(it) else CustomDay(it) } ?: NumberedDay(index)
        }

        /** The label of a resolved day: its cycle day for day cycles, else its cycle week. */
        fun of(day: DaySchedule, scheme: RotationScheme): CycleLabel? = when (scheme) {
            RotationScheme.None -> null
            is RotationScheme.WeekCycle -> week(day.cycleWeek, scheme, day.cycleLabel)
            is RotationScheme.DayCycle -> day(day.dayKey, day.cycleLabel)
        }

        /** Catalog keys of every rotation phrase. */
        val allCatalogKeys = listOf(
            "timetable.cycle.namedWeek", "timetable.cycle.numberedWeek", "timetable.cycle.oddWeek", "timetable.cycle.evenWeek",
            "timetable.cycle.namedDay", "timetable.cycle.numberedDay",
        )
    }
}

/** The views the Timetable tab offers (subset of `TimetableViewKind`). */
object TimetableViewChoice {
    /** Offered views, in menu order. */
    val offered = listOf(TimetableViewKind.grid, TimetableViewKind.timeBlocks, TimetableViewKind.day, TimetableViewKind.tiles)

    /**
     * The view to show for a stored kind: offered kinds as they are, `agenda` (the Today tab covers it) → day, unknown kinds from newer
     * versions → grid (the stored value is left untouched).
     */
    fun resolve(kind: TimetableViewKind): TimetableViewKind = when (kind) {
        in offered -> kind
        TimetableViewKind.agenda -> TimetableViewKind.day
        else -> TimetableViewKind.grid
    }

    fun symbolName(kind: TimetableViewKind): String = when (resolve(kind)) {
        TimetableViewKind.grid -> "square.grid.3x3"
        TimetableViewKind.timeBlocks -> "calendar.day.timeline.left"
        TimetableViewKind.tiles -> "rectangle.grid.1x2"
        else -> "list.bullet.rectangle"
    }

    /** Catalog key of a view kind's name. */
    fun nameKey(kind: TimetableViewKind): String = "timetable.view.${resolve(kind).rawValue}"

    /** True for views that show one day at a time (the week strip selects the day). */
    fun isDayBased(kind: TimetableViewKind): Boolean = resolve(kind).let { it == TimetableViewKind.day || it == TimetableViewKind.tiles }
}

/** The shown week (its first day, display week start) and the selected day inside it. */
data class TimetableSelection(val weekStart: LocalDate, val selectedDate: LocalDate) {
    /** The week [byWeeks] weeks later (negative: earlier), keeping the selected weekday when it is enabled. */
    fun shifted(byWeeks: Int, resolver: ScheduleResolver): TimetableSelection {
        val start = weekStart.adding(days = 7 * byWeeks)
        return TimetableSelection(start, preferredDay(start, near = start.adding(days = weekStart.days(to = selectedDate)), resolver))
    }

    /** Selects [date] (moving the week if it is outside). */
    fun selecting(date: LocalDate, resolver: ScheduleResolver) = TimetableSelection(resolver.context.startOfWeek(date), date)

    companion object {
        /**
         * Where the tab opens: the week from `GridLayout.displayWeekStart` (next week once this week's school days are over) with today selected
         * when it is an enabled day of that week, else the first enabled day after today in that week, else the last one before it.
         */
        fun initial(today: LocalDate, resolver: ScheduleResolver): TimetableSelection {
            val start = GridLayout.displayWeekStart(today, resolver)
            return TimetableSelection(start, preferredDay(start, today, resolver))
        }

        /**
         * The first week on or after the week of [onOrAfter] whose cycle week (as GridLayout labels it: the week's middle day) is
         * [withCycleWeek]; null without a week cycle or for a cycle week outside the cycle.
         */
        fun week(withCycleWeek: Int, onOrAfter: LocalDate, today: LocalDate, resolver: ScheduleResolver): TimetableSelection? {
            val cycle = (resolver.timetable.rotation as? RotationScheme.WeekCycle)?.cycle ?: return null
            if (withCycleWeek !in 1..maxOf(1, cycle.length)) return null
            val first = resolver.context.startOfWeek(onOrAfter)
            return (0..2 * minOf(cycle.length, 1_000) + 2).asSequence().map { first.adding(days = 7 * it) }
                .firstOrNull { resolver.rotation.cycleWeek(on = it.adding(days = 3)) == withCycleWeek }
                ?.let { TimetableSelection(it, preferredDay(it, today, resolver)) }
        }

        /** The enabled days of the shown week, in display order (all seven when none is enabled). */
        fun shownDays(weekStart: LocalDate, resolver: ScheduleResolver): List<LocalDate> {
            val all = (0 until 7).map(weekStart::adding)
            return all.filter { it.weekday in resolver.timetable.enabledDays }.ifEmpty { all }
        }

        /** [near] when it is a shown day of the week starting at [weekStart], else the first shown day after it, else the last before it. */
        internal fun preferredDay(weekStart: LocalDate, near: LocalDate, resolver: ScheduleResolver): LocalDate {
            val days = shownDays(weekStart, resolver)
            return days.firstOrNull { it >= near } ?: days.last()
        }
    }
}

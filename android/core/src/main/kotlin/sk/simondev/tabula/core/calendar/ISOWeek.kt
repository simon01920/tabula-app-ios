package sk.simondev.tabula.core.calendar

/**
 * An ISO-8601 week: weeks start on Monday and week 1 contains the year's first Thursday. The ISO [year] can differ from the
 * calendar year of a date near New Year (2027-01-01 is in 2026-W53).
 */
@ConsistentCopyVisibility
data class ISOWeek internal constructor(val year: Int, val week: Int) : Comparable<ISOWeek> {
    /** The Monday that starts this week. */
    val monday: LocalDate
        get() {
            val january4 = LocalDate.of(year, 1, 4)!! // always in week 1
            return january4.adding(1 - january4.weekday.rawValue + (week - 1) * 7)
        }

    /** The week [weeks] weeks later (earlier when negative), crossing ISO years as needed. */
    fun adding(weeks: Int): ISOWeek = monday.adding(weeks * 7).isoWeek

    override fun compareTo(other: ISOWeek): Int = compareValuesBy(this, other, ISOWeek::year, ISOWeek::week)

    /** `"yyyy-Www"`. */
    override fun toString(): String = "${year.toString().padStart(4, '0')}-W${week.toString().padStart(2, '0')}"

    companion object {
        /** The week, or null if [week] is outside 1…`weeksInYear(year)` or the year is unsupported. */
        fun of(year: Int, week: Int): ISOWeek? =
            if (year in LocalDate.validYears && week in 1..weeksInYear(year)) ISOWeek(year, week) else null

        /** 52 or 53. 28 December always lies in the last week. */
        fun weeksInYear(year: Int): Int = LocalDate.of(year, 12, 28)?.isoWeek?.week ?: 52
    }
}

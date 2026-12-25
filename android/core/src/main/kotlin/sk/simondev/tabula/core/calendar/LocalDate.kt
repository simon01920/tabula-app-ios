package sk.simondev.tabula.core.calendar

import sk.simondev.tabula.core.support.Decode
import sk.simondev.tabula.core.support.DecodingError
import sk.simondev.tabula.core.support.JSONDecodable
import sk.simondev.tabula.core.support.JSONEncodable
import sk.simondev.tabula.core.support.JSONValue
import java.time.DateTimeException
import java.time.temporal.IsoFields

/**
 * A calendar date without time or time zone ("2026-10-06"), years 1…9999. JSON: `"yyyy-MM-dd"`.
 *
 * Wraps `java.time.LocalDate` instead of using it directly because arithmetic must **saturate** at the supported range
 * (hostile persisted values reach it) and parsing must accept exactly `yyyy-MM-dd`.
 */
@JvmInline
value class LocalDate private constructor(
    /** For platform formatters and pickers. */
    val java: java.time.LocalDate,
) : Comparable<LocalDate>, JSONEncodable {
    val year: Int get() = java.year
    /** 1…12. */
    val month: Int get() = java.monthValue
    /** Day of month. */
    val day: Int get() = java.dayOfMonth

    /** Days since 1970-01-01 (negative before). */
    val daysSinceEpoch: Int get() = java.toEpochDay().toInt()
    val weekday: Weekday get() = Weekday.entries[java.dayOfWeek.ordinal]
    /** 1…366. */
    val dayOfYear: Int get() = java.dayOfYear
    /** The ISO-8601 week (weeks start Monday; week 1 contains the year's first Thursday). */
    val isoWeek: ISOWeek get() = ISOWeek(java.get(IsoFields.WEEK_BASED_YEAR), java.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR))
    val isInLeapYear: Boolean get() = java.isLeapYear
    /** `"yyyy-MM-dd"`. */
    val isoString: String get() = java.toString()

    /** The date [days] days later (earlier when negative), **saturating** at [earliest]/[latest]. */
    fun adding(days: Int): LocalDate = addingIfValid(days) ?: if (days < 0) earliest else latest

    /** The date [days] days later, or null when it would leave years 1…9999. */
    fun addingIfValid(days: Int): LocalDate? = ofDays(java.toEpochDay() + days)

    /** Signed number of days from this to [other]. */
    fun days(to: LocalDate): Int = to.daysSinceEpoch - daysSinceEpoch

    override fun compareTo(other: LocalDate): Int = java.compareTo(other.java)
    override fun toString(): String = isoString
    override fun toJSON() = JSONValue.Text(isoString)

    companion object : JSONDecodable<LocalDate> {
        val validYears: IntRange = 1..9999
        val earliest = LocalDate(java.time.LocalDate.of(1, 1, 1))
        val latest = LocalDate(java.time.LocalDate.of(9999, 12, 31))
        val minDaysSinceEpoch: Int = earliest.daysSinceEpoch
        val maxDaysSinceEpoch: Int = latest.daysSinceEpoch

        /** The date, or null when the components do not form a valid one in years 1…9999. */
        fun of(year: Int, month: Int, day: Int): LocalDate? {
            if (year !in validYears) return null
            return try {
                LocalDate(java.time.LocalDate.of(year, month, day))
            } catch (_: DateTimeException) {
                null
            }
        }

        /** The date [daysSinceEpoch] days after 1970-01-01, or null outside years 1…9999. */
        fun ofDays(daysSinceEpoch: Long): LocalDate? =
            if (daysSinceEpoch in minDaysSinceEpoch..maxDaysSinceEpoch) LocalDate(java.time.LocalDate.ofEpochDay(daysSinceEpoch)) else null

        /** Null outside years 1…9999. */
        fun of(date: java.time.LocalDate): LocalDate? = ofDays(date.toEpochDay())

        /** Parses exactly `yyyy-MM-dd` (ASCII digits); null for anything else or an invalid date. */
        fun parse(string: String): LocalDate? {
            if (string.length != 10) return null
            for ((index, char) in string.withIndex()) {
                if (if (index == 4 || index == 7) char != '-' else char !in '0'..'9') return null
            }
            return of(string.substring(0, 4).toInt(), string.substring(5, 7).toInt(), string.substring(8).toInt())
        }

        fun isLeapYear(year: Int): Boolean = java.time.Year.isLeap(year.toLong())

        /** Number of days in [month] of [year] (0 for an invalid month). */
        fun daysInMonth(year: Int, month: Int): Int =
            if (month in 1..12) java.time.Month.of(month).length(isLeapYear(year)) else 0

        override fun fromJSON(json: JSONValue): LocalDate =
            Decode.string.fromJSON(json).let { parse(it) ?: throw DecodingError("Invalid LocalDate '$it'") }
    }
}

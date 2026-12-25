package sk.simondev.tabula.core.calendar

import sk.simondev.tabula.core.support.Decode
import sk.simondev.tabula.core.support.DecodingError
import sk.simondev.tabula.core.support.JSONDecodable
import sk.simondev.tabula.core.support.JSONEncodable
import sk.simondev.tabula.core.support.JSONValue

/** Day of the week with **ISO numbering**: Monday = 1 … Sunday = 7 (as `java.time.DayOfWeek`). JSON: the integer. */
enum class Weekday : JSONEncodable {
    monday, tuesday, wednesday, thursday, friday, saturday, sunday;

    val rawValue: Int get() = ordinal + 1

    /** Foundation / ICU / `java.util.Calendar` numbering (Sunday = 1 … Saturday = 7). Never mix the two numberings. */
    val foundationWeekday: Int get() = rawValue % 7 + 1

    /** The weekday [days] days later (earlier when negative). */
    fun adding(days: Int): Weekday = entries[Math.floorMod(ordinal + days.toLong(), 7)]

    override fun toJSON() = JSONValue.Integer(rawValue.toLong())

    companion object : JSONDecodable<Weekday> {
        /** Monday–Friday. */
        val workweek: Set<Weekday> = setOf(monday, tuesday, wednesday, thursday, friday)

        fun of(rawValue: Int): Weekday? = entries.getOrNull(rawValue - 1)

        fun ofFoundation(foundationWeekday: Int): Weekday? = when (foundationWeekday) {
            1 -> sunday
            in 2..7 -> of(foundationWeekday - 1)
            else -> null
        }

        /** All seven weekdays in order, starting with [first]. */
        fun week(startingAt: Weekday): List<Weekday> = (0 until 7).map(startingAt::adding)

        override fun fromJSON(json: JSONValue): Weekday =
            Decode.int.fromJSON(json).let { of(it) ?: throw DecodingError("Invalid Weekday $it") }
    }
}

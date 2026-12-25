package sk.simondev.tabula.core.calendar

import sk.simondev.tabula.core.support.Decode
import sk.simondev.tabula.core.support.DecodingError
import sk.simondev.tabula.core.support.JSONDecodable
import sk.simondev.tabula.core.support.JSONEncodable
import sk.simondev.tabula.core.support.JSONValue
import java.time.LocalTime as JavaTime

/**
 * A wall-clock time of day with minute precision, 00:00…23:59. JSON: `"HH:mm"`. The instant it denotes depends on the date
 * and the [CalendarContext]. Lessons never span midnight; there is no 24:00.
 */
@JvmInline
value class LocalTime private constructor(
    /** Minutes since local midnight, 0…1439. */
    val minuteOfDay: Int,
) : Comparable<LocalTime>, JSONEncodable {
    val hour: Int get() = minuteOfDay / 60
    val minute: Int get() = minuteOfDay % 60
    /** For platform formatters and pickers. */
    val java: JavaTime get() = JavaTime.of(hour, minute)
    /** `"HH:mm"`. */
    val isoString: String get() = "${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}"

    /** The time [minutes] later on the same day, or null if that crosses midnight in either direction. */
    fun adding(minutes: Int): LocalTime? {
        val sum = minuteOfDay + minutes.toLong()
        return if (sum in 0 until minutesPerDay) LocalTime(sum.toInt()) else null
    }

    /** Signed minutes from this to [other] on the same day. */
    fun minutes(to: LocalTime): Int = to.minuteOfDay - minuteOfDay

    override fun compareTo(other: LocalTime): Int = minuteOfDay.compareTo(other.minuteOfDay)
    override fun toString(): String = isoString
    override fun toJSON() = JSONValue.Text(isoString)

    companion object : JSONDecodable<LocalTime> {
        const val minutesPerDay = 1440
        val midnight = LocalTime(0)

        /** Null outside 0…1439. */
        fun of(minuteOfDay: Int): LocalTime? = if (minuteOfDay in 0 until minutesPerDay) LocalTime(minuteOfDay) else null

        /** Null unless [hour] is 0…23 and [minute] is 0…59. */
        fun of(hour: Int, minute: Int): LocalTime? = if (hour in 0..23 && minute in 0..59) LocalTime(hour * 60 + minute) else null

        /** Parses exactly `HH:mm` (ASCII digits, 24-hour); null otherwise. */
        fun parse(string: String): LocalTime? {
            if (string.length != 5 || string[2] != ':') return null
            if (listOf(0, 1, 3, 4).any { string[it] !in '0'..'9' }) return null
            return of(string.substring(0, 2).toInt(), string.substring(3).toInt())
        }

        override fun fromJSON(json: JSONValue): LocalTime =
            Decode.string.fromJSON(json).let { parse(it) ?: throw DecodingError("Invalid LocalTime '$it'") }
    }
}

/** A wall-clock date and time (minute precision) without a time zone. */
data class LocalDateTime(val date: LocalDate, val time: LocalTime) : Comparable<LocalDateTime> {
    override fun compareTo(other: LocalDateTime): Int = compareValuesBy(this, other, LocalDateTime::date, LocalDateTime::time)

    /** `"yyyy-MM-ddTHH:mm"`. */
    override fun toString(): String = "${date}T$time"
}

package sk.simondev.tabula.core.calendar

import sk.simondev.tabula.core.model.AppSettings
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** A half-open interval of instants (Swift `DateInterval`). */
data class DateInterval(val start: Instant, val end: Instant) {
    /** Seconds. */
    val duration: Double get() = Duration.between(start, end).let { it.seconds + it.nano / 1e9 }
}

/**
 * The explicit calendar environment for all date ↔ instant conversions: a time zone and a week start. Core never reads the
 * device's zone or locale; the app builds a context and passes it in.
 *
 * **DST policy** for wall-clock → instant ([date]):
 * - A *nonexistent* local time (spring-forward gap) is shifted forward by the gap length
 *   (Europe/Bratislava 2026-03-29 02:30 → 03:30 CEST).
 * - An *ambiguous* local time (fall-back overlap) resolves to the **earlier** instant.
 */
data class CalendarContext(val timeZone: ZoneId, val firstWeekday: Weekday) {
    /** The settings' time-zone mode resolved against the device zone, and their week start or else the locale's. */
    constructor(settings: AppSettings, deviceTimeZone: ZoneId, localeFirstWeekday: Weekday) :
        this(settings.timeZoneMode.resolve(deviceTimeZone), settings.weekStartOverride ?: localeFirstWeekday)

    /** How a wall-clock date-time maps to instants in this time zone. */
    sealed interface Resolution {
        /** The instant chosen by the DST policy. */
        val date: Instant

        /** Exactly one instant. */
        data class Unique(override val date: Instant) : Resolution
        /** The local time does not exist (DST gap); [shifted] is moved forward by [gapSeconds]. */
        data class Skipped(val shifted: Instant, val gapSeconds: Int) : Resolution { override val date get() = shifted }
        /** The local time occurs twice (DST overlap); `earlier < later`. */
        data class Repeated(val earlier: Instant, val later: Instant) : Resolution { override val date get() = earlier }
    }

    /** The instant for wall-clock [time] on [date], applying the DST policy. */
    fun date(date: LocalDate, time: LocalTime): Instant = resolve(date, time).date

    /** Classifies how [date] [time] maps to instants. */
    fun resolve(date: LocalDate, time: LocalTime): Resolution {
        val local = date.java.atTime(time.java)
        val offsets = timeZone.rules.getValidOffsets(local)
        return when (offsets.size) {
            1 -> Resolution.Unique(local.toInstant(offsets[0]))
            0 -> {
                val gap = timeZone.rules.getTransition(local)
                Resolution.Skipped(local.toInstant(gap.offsetBefore), gap.duration.seconds.toInt())
            }
            else -> Resolution.Repeated(local.toInstant(offsets[0]), local.toInstant(offsets[1]))
        }
    }

    /**
     * The wall-clock date and time (seconds truncated) of [instant] in this zone. Outside years 1…9999 it saturates at
     * 0001-01-01 00:00 / 9999-12-31 23:59 (hostile reminder offsets can produce such instants).
     */
    fun local(from: Instant): LocalDateTime {
        val localSeconds = from.epochSecond + timeZone.rules.getOffset(from).totalSeconds
        val days = Math.floorDiv(localSeconds, 86_400L)
        if (days < LocalDate.minDaysSinceEpoch) return LocalDateTime(LocalDate.earliest, LocalTime.midnight)
        val date = LocalDate.ofDays(days) ?: return LocalDateTime(LocalDate.latest, LocalTime.of(LocalTime.minutesPerDay - 1)!!)
        return LocalDateTime(date, LocalTime.of((localSeconds - days * 86_400).toInt() / 60)!!)
    }

    /** The calendar date of [instant] in this zone. */
    fun localDate(of: Instant): LocalDate = local(of).date

    /** The first instant of [date] (local midnight, or the first existing minute if midnight is skipped). */
    fun startOfDay(date: LocalDate): Instant = date(date, LocalTime.midnight)

    /** When [localDate] next changes after [instant]. This zone's midnight need not be the device's. */
    fun startOfNextDay(after: Instant): Instant = startOfDay(localDate(after).adding(days = 1))

    /** The half-open interval `[startOfDay(date), startOfDay(date + 1))`; 23 h or 25 h on DST days. */
    fun dayInterval(date: LocalDate): DateInterval = DateInterval(startOfDay(date), startOfDay(date.adding(days = 1)))

    /** Length of [date] in seconds. */
    fun secondsInDay(date: LocalDate): Int = Math.round(dayInterval(date).duration).toInt()

    /** The first day of the week containing [date], honouring [firstWeekday]. */
    fun startOfWeek(containing: LocalDate): LocalDate =
        containing.adding(days = -Math.floorMod(containing.weekday.rawValue - firstWeekday.rawValue, 7))

    /** The seven days of the week containing [date], starting at [firstWeekday]. */
    fun week(containing: LocalDate): List<LocalDate> = startOfWeek(containing).let { start -> (0 until 7).map(start::adding) }

    companion object {
        /** Null when the identifier is unknown. */
        fun of(timeZoneIdentifier: String, firstWeekday: Weekday): CalendarContext? =
            timeZone(timeZoneIdentifier)?.let { CalendarContext(it, firstWeekday) }
    }
}

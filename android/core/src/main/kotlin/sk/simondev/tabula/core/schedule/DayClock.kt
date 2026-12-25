package sk.simondev.tabula.core.schedule

import java.time.Instant
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime

/** Wall-clock times of one date as instants; looks the zone up once on days without an offset change. */
class DayClock(private val context: CalendarContext, private val date: LocalDate) {
    private val localMidnight = date.daysSinceEpoch * 86_400L
    private val fixedOffset: Long?

    init {
        val before = offset(localMidnight - 2 * 86_400)
        fixedOffset = before.takeIf { it == offset(localMidnight + 3 * 86_400) }
    }

    fun instant(time: LocalTime): Instant {
        val offset = fixedOffset ?: return context.date(date, time)
        return Instant.ofEpochSecond(localMidnight + time.minuteOfDay * 60L - offset)
    }

    private fun offset(utcSeconds: Long): Long = context.timeZone.rules.getOffset(Instant.ofEpochSecond(utcSeconds)).totalSeconds.toLong()
}

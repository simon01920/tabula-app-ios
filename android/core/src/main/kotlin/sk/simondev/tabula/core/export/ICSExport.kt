package sk.simondev.tabula.core.export

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.ResolvedLesson
import sk.simondev.tabula.core.model.uuidString

/** An iCalendar file (RFC 5545), one event per lesson. */
object ICSExport {
    /** [timeZone] null writes floating times. */
    fun data(rows: List<ExportRow>, labels: ExportLabels, timeZone: ZoneId?, stamp: Instant, calendarName: String? = null): ByteArray {
        val lines = arrayListOf("BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Tabula//Timetable Export//EN", "CALSCALE:GREGORIAN")
        if (calendarName != null) lines += "X-WR-CALNAME:" + escape(calendarName)
        if (timeZone != null && rows.isNotEmpty()) lines += vtimezone(timeZone, rows.minOf { it.date }, rows.maxOf { it.date })
        val dtstamp = format(stamp.epochSecond) + "Z"
        val tzParam = timeZone?.let { ";TZID=" + it.id }.orEmpty()
        for (row in rows) {
            val day = format(row.date, LocalTime.midnight).substringBefore('T')
            lines += listOf(
                "BEGIN:VEVENT",
                "UID:${row.sourceID.uuidString}-$day@tabula",
                "DTSTAMP:$dtstamp",
                "DTSTART$tzParam:" + format(row.date, row.start),
                "DTEND$tzParam:" + format(row.date, row.end),
                "SUMMARY:" + escape(row.subject),
            )
            if (row.room != null) lines += "LOCATION:" + escape(row.room)
            val description = listOfNotNull(row.teacher?.let { "${labels.teacher}: $it" }, labels.changeText(row).ifEmpty { null })
                .joinToString("\\n", transform = ::escape)
            if (description.isNotEmpty()) lines += "DESCRIPTION:$description"
            if (row.status == ResolvedLesson.Status.cancelled) lines += "STATUS:CANCELLED"
            lines += "END:VEVENT"
        }
        lines += "END:VCALENDAR"
        return lines.joinToString("", transform = ::fold).toByteArray()
    }

    internal fun escape(text: String): String {
        val out = StringBuilder(text.length)
        text.forEachIndexed { index, c ->
            when {
                c == '\\' || c == ';' || c == ',' -> out.append('\\').append(c)
                c == '\n' && index > 0 && text[index - 1] == '\r' -> {} // CR LF is one line break
                isNewline(c) -> out.append("\\n")
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    /** Lines of at most 75 octets, continued with a space; never splits a character's bytes. */
    internal fun fold(line: String): String {
        val out = StringBuilder(line.length + 2)
        var octets = 0
        for (scalar in line.codePoints()) {
            val width = if (scalar < 0x80) 1 else if (scalar < 0x800) 2 else if (scalar < 0x10000) 3 else 4
            if (octets + width > 75) {
                out.append("\r\n ")
                octets = 1
            }
            out.appendCodePoint(scalar)
            octets += width
        }
        return out.append("\r\n").toString()
    }

    /** The zone's offsets from [first] through [last]: the initial one and every change in between. */
    internal fun vtimezone(zone: ZoneId, first: LocalDate, last: LocalDate): List<String> {
        val context = CalendarContext(zone, Weekday.monday)
        val start = context.startOfDay(first)
        val end = context.startOfDay(last.adding(days = 1))
        val lines = arrayListOf("BEGIN:VTIMEZONE", "TZID:" + zone.id)
        fun observance(at: Instant, offsetFrom: Int, offsetTo: Int, onset: String) {
            val kind = if (zone.rules.isDaylightSavings(at)) "DAYLIGHT" else "STANDARD"
            lines += listOf("BEGIN:$kind", "DTSTART:$onset", "TZOFFSETFROM:" + offset(offsetFrom), "TZOFFSETTO:" + offset(offsetTo), "END:$kind")
        }
        val initial = zone.rules.getOffset(start).totalSeconds
        observance(start, initial, initial, format(first, LocalTime.midnight))
        for (change in offsetChanges(zone, start.epochSecond, end.epochSecond)) {
            // Onset is the local time just before the change, i.e. in the old offset (§3.6.5).
            observance(Instant.ofEpochSecond(change.utcSeconds), change.from, change.to, format(change.utcSeconds + change.from))
        }
        return lines + "END:VTIMEZONE"
    }

    data class OffsetChange(val utcSeconds: Long, val from: Int, val to: Int)

    /** Offset changes strictly between the two instants. */
    internal fun offsetChanges(zone: ZoneId, after: Long, before: Long): List<OffsetChange> =
        generateSequence(zone.rules.nextTransition(Instant.ofEpochSecond(after))) { zone.rules.nextTransition(it.instant) }
            .takeWhile { it.toEpochSecond() < before }
            .filter { it.offsetBefore != it.offsetAfter }
            .map { OffsetChange(it.toEpochSecond(), it.offsetBefore.totalSeconds, it.offsetAfter.totalSeconds) }.toList()

    internal fun format(date: LocalDate, time: LocalTime): String = format(date.daysSinceEpoch * 86_400L + time.minuteOfDay * 60L)

    /** `yyyyMMddTHHmmss`. */
    internal fun format(localSeconds: Long): String {
        val days = Math.floorDiv(localSeconds, 86_400L)
        val second = (localSeconds - days * 86_400).toInt()
        val date = LocalDate.ofDays(days) ?: if (days < 0) LocalDate.earliest else LocalDate.latest
        return date.isoString.replace("-", "") + "T" + listOf(second / 3600, second / 60 % 60, second % 60).joinToString("", transform = ::two)
    }

    internal fun offset(seconds: Int): String {
        val magnitude = abs(seconds)
        val text = (if (seconds < 0) "-" else "+") + two(magnitude / 3600) + two(magnitude / 60 % 60)
        return if (magnitude % 60 != 0) text + two(magnitude % 60) else text
    }

    private fun two(value: Int): String = value.toString().padStart(2, '0')
}

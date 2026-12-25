package sk.simondev.tabula.core.export

import java.time.Instant
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Golden
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.ResolvedLesson
import sk.simondev.tabula.core.schedule.ScheduleResolver

class ExportGoldenTests {
    @Test fun filesAreByteIdenticalToSwift() {
        val labels = ExportLabels("Date", "Start", "End", "Subject", "Room", "Teacher", "Change") { row ->
            if (row.status == ResolvedLesson.Status.scheduled) "" else (listOf(row.status.name) + row.reasons.map { it.name }).joinToString(", ")
        }
        for (name in Golden.scenarios) {
            val db = Golden.database(name)
            val (_, zone, now, today, firstWeekday) = Golden.sections("$name.results.json").getValue("scenario")[0].split("|")
            val context = CalendarContext(db.settings, timeZone(zone)!!, Weekday.of(firstWeekday.toInt())!!)
            val resolver = ScheduleResolver.all(db, context)[0]
            val start = context.startOfWeek(LocalDate.parse(today)!!)
            val rows = ExportRows.build(resolver, LocalDateRange(start, start.adding(13)))
            val title = resolver.timetable.name
            assertEquals(Golden.text("$name.csv"), String(CSVExport.data(rows, labels)), name)
            assertEquals(
                Golden.text("$name.ics"), String(ICSExport.data(rows, labels, context.timeZone, Instant.ofEpochMilli(now.toLong()), title)), name,
            )
            assertArrayEquals(Golden.file("$name.xlsx"), XLSXExport.data(rows, labels, title), name)
        }
    }
}

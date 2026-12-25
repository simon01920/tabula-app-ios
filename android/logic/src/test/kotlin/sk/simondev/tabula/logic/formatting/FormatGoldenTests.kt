package sk.simondev.tabula.logic.formatting

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.Fixture.zone
import sk.simondev.tabula.core.Golden
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.HourCycle
import sk.simondev.tabula.logic.state.CalendarEnvironment
import java.time.Instant
import java.util.Locale

/** `android/golden/formats.json`: every text the Swift formatter prints in the 13 app languages (and British English). */
class FormatGoldenTests {
    /** Where Apple's data differs from CLDR and we keep Android's text: "12 KB" / "1 バイト" (Japanese), no spaces around the dash in Polish. */
    private val known = listOf("ja_JP|bytes|", "pl_PL|range|h12|08:55|12:00|")

    @Test fun everyLineEqualsTheSwiftText() {
        val differences = Golden.sections("formats.json").flatMap { (name, lines) ->
            lines.mapNotNull { line ->
                val fields = line.split("|")
                val text = text(Locale.forLanguageTag(name.replace('_', '-')), fields)
                if (text == fields.last() || known.any { "$name|$line".startsWith(it) }) null else "$name ${fields.dropLast(1).joinToString("|")}: Swift «${fields.last()}», here «$text»"
            }
        }
        assertEquals("", differences.joinToString("\n"), "${differences.size} differences")
    }

    private fun text(locale: Locale, f: List<String>): String {
        fun formatter(cycle: String = "auto") = TimetableFormatter(locale, HourCycle(cycle), zone("Europe/Bratislava"), IcuTextFormats)
        val now = Instant.ofEpochSecond(1_791_879_600)
        return when (f[0]) {
            "firstDay" -> CalendarEnvironment.firstWeekday(locale).rawValue.toString()
            "time" -> formatter(f[1]).time(time(f[2]))
            "range" -> formatter(f[1]).timeRange(time(f[2]), time(f[3]))
            "instant" -> formatter(f[1]).time(Instant.ofEpochMilli(f[2].toLong()))
            "dateTime" -> formatter(f[1]).dateTime(Instant.ofEpochMilli(f[2].toLong()), abbreviated = f[3] == "abbreviated")
            "date" -> formatter().date(date(f[2]), TimetableFormatter.DateStyle.valueOf(f[1]))
            "contextual" -> formatter().contextualDate(date(f[2]), date("2026-10-13"), TimetableFormatter.ContextualDateStyle.valueOf(f[1]))
            "weekday" -> formatter().weekdayName(Weekday.of(f[2].toInt())!!, TimetableFormatter.WeekdayWidth.valueOf(f[1]))
            "list" -> formatter().list(listOf("A", "B", "C", "D").take(f[1].toInt()))
            "number" -> formatter().number(f[1].toInt())
            "bytes" -> formatter().fileSize(f[1].toLong())
            "relative" -> formatter().relative(now.plusSeconds(f[1].toLong()), now)
            "language" -> formatter().languageName(f[1])
            else -> error("unknown line ${f[0]}")
        }
    }
}

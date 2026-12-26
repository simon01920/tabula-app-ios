package sk.simondev.tabula.debug

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.HourCycle
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.design.Text
import sk.simondev.tabula.environment.IcuTextFormats
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.logic.state.CalendarEnvironment
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * `FormatGoldenTests` with the ICU of this phone, which differs per Android version: compares `files/formats.json` (`android/golden`) and writes
 * the differences to `files/formats.txt`. See `android/tools/format-check.sh`.
 */
@Composable
internal fun FormatCheck() {
    val context = LocalContext.current
    var status by remember { mutableStateOf("running") }
    LaunchedEffect(Unit) {
        val golden = TabulaJSON.parse(File(context.filesDir, "formats.json").readBytes()) as JSONValue.Object
        var count = 0
        val differences = golden.members.flatMap { (name, lines) ->
            (lines as JSONValue.Array).items.map { (it as JSONValue.Text).value }.mapNotNull { line ->
                count++
                val fields = line.split("|")
                val text = printed(Locale.forLanguageTag(name.replace('_', '-')), fields)
                if (text == fields.last()) null else "$name|${fields.dropLast(1).joinToString("|")}: Swift «${fields.last()}», here «$text»"
            }
        }
        File(context.filesDir, "formats.txt").writeText((differences + "$count lines, ${differences.size} differences").joinToString("\n"))
        status = "done"
    }
    Text(status)
}

private fun printed(locale: Locale, f: List<String>): String {
    fun formatter(cycle: String = "auto") = TimetableFormatter(locale, HourCycle(cycle), ZoneId.of("Europe/Bratislava"), IcuTextFormats)
    fun time(text: String) = LocalTime.parse(text)!!
    fun date(text: String) = LocalDate.parse(text)!!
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

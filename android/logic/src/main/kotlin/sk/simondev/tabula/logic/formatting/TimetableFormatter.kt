package sk.simondev.tabula.logic.formatting

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.AppSettings
import sk.simondev.tabula.core.model.HourCycle
import sk.simondev.tabula.logic.state.CalendarEnvironment
import java.text.DecimalFormatSymbols
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs

/**
 * Formats times and dates for display, with an explicit locale and time zone, honouring the 12/24 h setting. Wall-clock values
 * ([LocalTime], [LocalDate]) are formatted in UTC, so DST never shifts them; instants are formatted in [timeZone].
 *
 * [hourCycle] `auto` (or unknown) follows [locale]; `h12`/`h24` force the clock.
 */
class TimetableFormatter(locale: Locale, hourCycle: HourCycle, val timeZone: ZoneId, val formats: TextFormats) {
    /** The locale with the hour-cycle preference applied. */
    val locale: Locale = applying(hourCycle, to = locale)

    /** The formatter for [settings] in [context] with the device [locale]. */
    constructor(settings: AppSettings, context: CalendarContext, locale: Locale, formats: TextFormats) :
        this(locale, settings.hourCycle, context.timeZone, formats)

    /** Date styles used across the app. The value is the ICU skeleton. */
    enum class DateStyle(internal val skeleton: String) {
        /** "13. 10. 2026" / "10/13/2026". */
        numeric("yMd"),
        /** "13. 10. 2026" / "Oct 13, 2026". */
        abbreviated("yMMMd"),
        /** "utorok, 13. októbra 2026" / "Tuesday, October 13, 2026". */
        full("yMMMMEEEEd"),
        /** "ut 13. 10." / "Tue, Oct 13": weekday + day + month, no year. */
        weekdayDayMonth("MMMEEEd"),
        /** "ut 13." / "Tue 13": abbreviated weekday + day of month (narrow lines). */
        weekdayDay("EEEd"),
        /** "13. 10." / "Oct 13": day + month. */
        dayMonth("MMMd"),
    }

    enum class WeekdayWidth {
        /** "utorok" / "Tuesday". */
        wide,
        /** "ut" / "Tue". */
        abbreviated,
        /** "u" / "T". */
        narrow,
    }

    // Times

    /** "8:55" / "8:55 AM". */
    fun time(time: LocalTime): String = format(timeSkeleton, wallClockInstant(time), ZoneOffset.UTC)

    /** The time of [instant] in [timeZone]. */
    fun time(instant: Instant): String = format(timeSkeleton, instant, timeZone)

    /** "8:55 – 9:40" / "8:55 – 9:40 AM" / "8:55–9:40 Uhr" (the locale's interval pattern). */
    fun timeRange(start: LocalTime, end: LocalTime): String {
        val lower = wallClockInstant(start)
        val range = formats.interval(timeSkeleton, lower, maxOf(lower, wallClockInstant(end)), ZoneOffset.UTC, locale)
        // iOS always writes thin spaces around the dash in these app languages; ICU versions differ.
        return if (locale.language in spacedRanges) range.replace(rangeDash, "\u2009–\u2009") else range
    }

    /** [end] alone, or the range [from] a start (a revision session). */
    fun time(end: LocalTime, from: LocalTime?): String = if (from == null) time(end) else timeRange(from, end)

    // Dates

    fun date(date: LocalDate, style: DateStyle = DateStyle.abbreviated): String = date(date, style.skeleton)

    /** How much of a date [contextualDate] shows (the year is added only when it is not the current year). */
    enum class ContextualDateStyle(internal val skeleton: String) {
        /** "Tuesday, October 13" / "utorok, 13. októbra". */
        full("MMMMEEEEd"),
        /** "Tue, Oct 13" / "ut 13. 10.". */
        abbreviated("MMMEEEd"),
        /** "Oct 13" / "13. 10.". */
        dayMonth("MMMd"),
    }

    /** A date without the year when it falls in [today]'s year, with the year otherwise. */
    fun contextualDate(date: LocalDate, today: LocalDate, style: ContextualDateStyle = ContextualDateStyle.full): String =
        date(date, if (date.year == today.year) style.skeleton else "y" + style.skeleton)

    /** "Dec 23, 2026 – Jan 7, 2027" (the locale's interval pattern). */
    fun dateRange(range: LocalDateRange): String {
        fun midnight(date: LocalDate) = date.java.atStartOfDay(ZoneOffset.UTC).toInstant()
        return formats.interval("yMMMd", midnight(range.start), midnight(maxOf(range.start, range.end)), ZoneOffset.UTC, locale)
    }

    /** Date and time of [instant] in [timeZone]: "October 13, 2026 at 10:20 AM", or "Oct 13, 2026 at …" when [abbreviated]. */
    fun dateTime(instant: Instant, abbreviated: Boolean = false): String =
        format((if (abbreviated) "yMMMd" else "yMMMMd") + timeSkeleton, instant, timeZone)

    /** Stand-alone weekday name (for column headers and pickers). */
    fun weekdayName(weekday: Weekday, width: WeekdayWidth = WeekdayWidth.wide): String =
        formats.weekdayNames(width, locale)[weekday.foundationWeekday - 1]

    // Lists, numbers, names

    /** A list ("A, B, and C" / "A, B a C") for user text such as a bring list. */
    fun list(items: List<String>): String = formats.list(items, locale)

    fun number(value: Int): String = formats.number(value.toLong(), locale)

    /**
     * A number stored in hundredths: "1.5" / "1,5", at least [minimumDigits] decimals. No grouping, so an editor can parse it back
     * (`GradeDraft.hundredths`).
     */
    fun hundredths(value: Int, minimumDigits: Int = 0): String {
        val digits = (value % 100).toString().padStart(2, '0').trimEnd('0').padEnd(minimumDigits, '0')
        return if (digits.isEmpty()) "${value / 100}" else "${value / 100}${DecimalFormatSymbols.getInstance(locale).decimalSeparator}$digits"
    }

    /** An average, always with two decimals: "1.50". */
    fun gradeAverage(value: Int): String = hundredths(value, minimumDigits = 2)

    /** The language's name in the app's language ("Slovak" / "slovenčina"). */
    fun languageName(code: String): String = Locale.forLanguageTag(code).getDisplayLanguage(locale)

    /** A file size as iOS shows it: decimal units, kB without fractions, one digit for MB, two above. */
    fun fileSize(bytes: Long): String {
        if (bytes == 0L) {
            val zero = formats.size(0.0, TextFormats.SizeUnit.kilobyte, 0, locale)
            return spelledZero[locale.language]?.let { zero.replace("0", it) } ?: zero
        }
        // The last size of each unit that does not round up to the next one.
        val index = sizeLimits.indexOfFirst { abs(bytes) < it }.let { if (it < 0) sizeLimits.size else it }
        val unit = TextFormats.SizeUnit.entries[index]
        return formats.size(bytes / sizeDivisors[index], unit, maxOf(0, index - 1).coerceAtMost(2), locale)
    }

    /**
     * How long before (or after) [now] the [instant] is, in the largest fitting unit: "2 hours ago", "yesterday". Hours, minutes and
     * seconds are rounded; days and longer count calendar days, weeks, months and years.
     */
    fun relative(instant: Instant, now: Instant, firstWeekday: Weekday = CalendarEnvironment.firstWeekday(locale)): String {
        val target = instant.atZone(timeZone)
        // Whole seconds apart.
        val start = target.minusSeconds(Math.round(Duration.between(now, instant).toMillis() / 1000.0))
        val (unit, value) = largestUnit(start, target) ?: return formats.relative(0, ChronoUnit.SECONDS, locale)
        val (shownUnit, shown) = if (unit.isTimeBased) rounded(start, target, unit) else aligned(start, target, unit, firstWeekday) ?: (unit to value)
        return formats.relative(shown, shownUnit, locale)
    }

    private fun rounded(start: ZonedDateTime, target: ZonedDateTime, unit: ChronoUnit): Pair<ChronoUnit, Long> {
        val whole = unit.between(start, target)
        val rest = if (unit == ChronoUnit.SECONDS) 0 else relativeUnits[relativeUnits.indexOf(unit) + 1].between(start.plus(whole, unit), target)
        val value = whole + if (abs(rest) >= 30) (if (rest > 0) 1 else -1) else 0
        // Rounding can reach the next unit: 23 h 59 min is "yesterday".
        return largestUnit(target.minus(value, unit), target)?.takeIf { it.first != unit } ?: (unit to value)
    }

    private fun aligned(start: ZonedDateTime, target: ZonedDateTime, unit: ChronoUnit, firstWeekday: Weekday): Pair<ChronoUnit, Long>? {
        val day = start.toLocalDate()
        val first = when (unit) {
            ChronoUnit.YEARS -> day.withDayOfYear(1)
            ChronoUnit.MONTHS -> day.withDayOfMonth(1)
            ChronoUnit.WEEKS -> day.minusDays(Math.floorMod(day.dayOfWeek.value - firstWeekday.rawValue, 7).toLong())
            else -> day
        }
        val from = if (start < target) first else first.plus(1, unit)
        return largestUnit(from.atStartOfDay(timeZone).minusSeconds(if (start < target) 0 else 1), target)
    }

    private fun largestUnit(start: ZonedDateTime, target: ZonedDateTime): Pair<ChronoUnit, Long>? =
        relativeUnits.firstNotNullOfOrNull { unit -> unit.between(start, target).takeIf { it != 0L }?.let { unit to it } }

    private fun format(skeleton: String, instant: Instant, zone: ZoneId): String =
        formats.date(applePattern(skeleton) ?: formats.pattern(skeleton, locale), instant, zone, locale)

    /** What iOS uses in the app's languages, so the texts are the same on every Android version; null for other languages. */
    private fun applePattern(skeleton: String): String? {
        // "sr-Latn" and "sr" (Cyrillic) are two languages; every other has one table.
        val table = ApplePatterns.table.entries.firstOrNull { it.key == "${locale.language}-${locale.script}" }
            ?: ApplePatterns.table.entries.firstOrNull { it.key.substringBefore('-') == locale.language }
        val clock = when (locale.getUnicodeLocaleType("hc")) {
            "h11", "h12" -> "-h12"
            "h23", "h24" -> "-h24"
            else -> ""
        }
        val patterns = table?.value?.value?.let { it[skeleton + clock] ?: it[skeleton] } ?: return null
        val region = locale.country.ifEmpty { "ZZ" }
        return (patterns.firstOrNull { region in it.second.split(' ') } ?: patterns.first()).first
    }

    private fun date(date: LocalDate, skeleton: String): String =
        format(skeleton, Instant.ofEpochSecond(date.daysSinceEpoch * 86_400L), ZoneOffset.UTC)

    private fun wallClockInstant(time: LocalTime): Instant = Instant.ofEpochSecond(time.minuteOfDay * 60L)

    override fun equals(other: Any?): Boolean =
        other is TimetableFormatter && locale == other.locale && timeZone == other.timeZone && formats == other.formats

    override fun hashCode(): Int = locale.hashCode() * 31 + timeZone.hashCode()

    companion object {
        private const val timeSkeleton = "jmm"
        private val spacedRanges = setOf("en", "fr", "sk", "zh")
        private val rangeDash = Regex("[\\s\\u2009\\u202F]*–[\\s\\u2009\\u202F]*")
        private val relativeUnits = listOf(
            ChronoUnit.YEARS, ChronoUnit.MONTHS, ChronoUnit.WEEKS, ChronoUnit.DAYS, ChronoUnit.HOURS, ChronoUnit.MINUTES, ChronoUnit.SECONDS,
        )
        private val sizeLimits = listOf(999L, 999_499L, 999_949_999L, 999_994_999_999L)
        private val sizeDivisors = listOf(1.0, 1e3, 1e6, 1e9, 1e12)
        /** iOS writes the zero out in these app languages. */
        private val spelledZero = mapOf("en" to "Zero", "fr" to "Zéro", "ro" to "Zero")

        /** [to] with [hourCycle] applied (`auto` and unknown values leave the locale's own clock). */
        fun applying(hourCycle: HourCycle, to: Locale): Locale = when (hourCycle.effective) {
            HourCycle.h12 -> to.withClock("h12")
            HourCycle.h24 -> to.withClock("h23")
            else -> to
        }

        private fun Locale.withClock(value: String): Locale =
            Locale.Builder().setLocale(this).setUnicodeLocaleKeyword("hc", value).build()
    }
}

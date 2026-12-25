package sk.simondev.tabula.logic.formatting

import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * The ICU calls behind [TimetableFormatter]: the only place where the app (`android.icu`) and the tests (`icu4j`) differ. Both have the
 * same classes, so the app's implementation is `IcuTextFormats` of the tests with `com.ibm.icu` replaced by `android.icu`.
 *
 * A locale carries the clock as its Unicode extension (`sk-SK-u-hc-h12`); `j` in a skeleton follows it.
 */
interface TextFormats {
    /** The locale's date pattern (order and punctuation) for the fields of [skeleton] ("yMMMMdEEEE", "jmm"). */
    fun pattern(skeleton: String, locale: Locale): String

    /** [instant] written with [pattern] in the Gregorian calendar. */
    fun date(pattern: String, instant: Instant, zone: ZoneId, locale: Locale): String

    /** The interval pattern of the locale ("8:55 – 9:40 AM"). */
    fun interval(skeleton: String, from: Instant, to: Instant, zone: ZoneId, locale: Locale): String

    /** The seven stand-alone weekday names, Sunday first. */
    fun weekdayNames(width: TimetableFormatter.WeekdayWidth, locale: Locale): List<String>

    /** "A, B and C". */
    fun list(items: List<String>, locale: Locale): String

    /** "12,345". */
    fun number(value: Long, locale: Locale): String

    /** "1.2 MB" with at most [maximumFractionDigits]; bytes are written out ("1 byte"). */
    fun size(value: Double, unit: SizeUnit, maximumFractionDigits: Int, locale: Locale): String

    /** "yesterday", "in 5 minutes", "now" for 0 seconds; [value] is negative in the past. */
    fun relative(value: Long, unit: ChronoUnit, locale: Locale): String

    enum class SizeUnit { byte, kilobyte, megabyte, gigabyte, terabyte }
}

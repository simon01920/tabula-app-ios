package sk.simondev.tabula.environment

import android.icu.number.NumberFormatter
import android.icu.number.Precision
import android.icu.text.DateFormatSymbols
import android.icu.text.DateIntervalFormat
import android.icu.text.DateTimePatternGenerator
import android.icu.text.ListFormatter
import android.icu.text.RelativeDateTimeFormatter
import android.icu.text.RelativeDateTimeFormatter.RelativeDateTimeUnit
import android.icu.text.SimpleDateFormat
import android.icu.util.DateInterval
import android.icu.util.GregorianCalendar
import android.icu.util.MeasureUnit
import android.icu.util.TimeZone
import android.icu.util.ULocale
import sk.simondev.tabula.logic.formatting.TextFormats
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.Locale

/** [TextFormats] with the ICU of Android (the same file as in the tests of `:logic`, which use `icu4j`). */
object IcuTextFormats : TextFormats {
    override fun pattern(skeleton: String, locale: Locale): String =
        DateTimePatternGenerator.getInstance(locale).getBestPattern(skeleton, DateTimePatternGenerator.MATCH_ALL_FIELDS_LENGTH)

    override fun date(pattern: String, instant: Instant, zone: ZoneId, locale: Locale): String =
        SimpleDateFormat(pattern, locale).apply { calendar = gregorian(zone, locale) }.format(Date.from(instant))

    override fun interval(skeleton: String, from: Instant, to: Instant, zone: ZoneId, locale: Locale): String =
        DateIntervalFormat.getInstance(skeleton, locale).apply { timeZone = TimeZone.getTimeZone(zone.id) }
            .format(DateInterval(from.toEpochMilli(), to.toEpochMilli()))

    override fun weekdayNames(width: TimetableFormatter.WeekdayWidth, locale: Locale): List<String> =
        DateFormatSymbols(GregorianCalendar::class.java, locale).getWeekdays(
            DateFormatSymbols.STANDALONE,
            when (width) {
                TimetableFormatter.WeekdayWidth.wide -> DateFormatSymbols.WIDE
                TimetableFormatter.WeekdayWidth.abbreviated -> DateFormatSymbols.ABBREVIATED
                TimetableFormatter.WeekdayWidth.narrow -> DateFormatSymbols.NARROW
            },
        ).drop(1)

    override fun list(items: List<String>, locale: Locale): String = ListFormatter.getInstance(locale).format(items)

    override fun number(value: Long, locale: Locale): String = NumberFormatter.withLocale(locale).format(value).toString()

    override fun size(value: Double, unit: TextFormats.SizeUnit, maximumFractionDigits: Int, locale: Locale): String {
        val measure = when (unit) {
            TextFormats.SizeUnit.byte -> MeasureUnit.BYTE
            TextFormats.SizeUnit.kilobyte -> MeasureUnit.KILOBYTE
            TextFormats.SizeUnit.megabyte -> MeasureUnit.MEGABYTE
            TextFormats.SizeUnit.gigabyte -> MeasureUnit.GIGABYTE
            TextFormats.SizeUnit.terabyte -> MeasureUnit.TERABYTE
        }
        val width = if (unit == TextFormats.SizeUnit.byte) NumberFormatter.UnitWidth.FULL_NAME else NumberFormatter.UnitWidth.SHORT
        return NumberFormatter.withLocale(locale).unit(measure).unitWidth(width).precision(Precision.maxFraction(maximumFractionDigits))
            .format(value).toString()
    }

    override fun relative(value: Long, unit: ChronoUnit, locale: Locale): String = RelativeDateTimeFormatter.getInstance(locale).format(
        value.toDouble(),
        when (unit) {
            ChronoUnit.YEARS -> RelativeDateTimeUnit.YEAR
            ChronoUnit.MONTHS -> RelativeDateTimeUnit.MONTH
            ChronoUnit.WEEKS -> RelativeDateTimeUnit.WEEK
            ChronoUnit.DAYS -> RelativeDateTimeUnit.DAY
            ChronoUnit.HOURS -> RelativeDateTimeUnit.HOUR
            ChronoUnit.MINUTES -> RelativeDateTimeUnit.MINUTE
            else -> RelativeDateTimeUnit.SECOND
        },
    )

    private fun gregorian(zone: ZoneId, locale: Locale) = GregorianCalendar(TimeZone.getTimeZone(zone.id), ULocale.forLocale(locale))
}

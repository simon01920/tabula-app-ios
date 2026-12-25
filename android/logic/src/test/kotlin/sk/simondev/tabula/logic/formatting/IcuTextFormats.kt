package sk.simondev.tabula.logic.formatting

import com.ibm.icu.number.NumberFormatter
import com.ibm.icu.number.Precision
import com.ibm.icu.text.DateFormatSymbols
import com.ibm.icu.text.DateIntervalFormat
import com.ibm.icu.text.DateTimePatternGenerator
import com.ibm.icu.text.ListFormatter
import com.ibm.icu.text.RelativeDateTimeFormatter
import com.ibm.icu.text.RelativeDateTimeFormatter.RelativeDateTimeUnit
import com.ibm.icu.text.SimpleDateFormat
import com.ibm.icu.util.DateInterval
import com.ibm.icu.util.GregorianCalendar
import com.ibm.icu.util.MeasureUnit
import com.ibm.icu.util.TimeZone
import com.ibm.icu.util.ULocale
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.Locale

/** [TextFormats] with ICU. The app has the same file with `android.icu` instead of `com.ibm.icu`. */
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

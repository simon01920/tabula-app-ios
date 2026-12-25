package sk.simondev.tabula.core.calendar

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.Fixture.utc
import sk.simondev.tabula.core.Fixture.zone
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import java.time.temporal.IsoFields

class LocalDateTests {
    @Test fun validatesComponents() {
        for ((y, m, d) in listOf(
            Triple(2026, 10, 6), Triple(2028, 2, 29), Triple(2000, 2, 29), Triple(1, 1, 1), Triple(9999, 12, 31),
        )) expect(LocalDate.of(y, m, d) != null, "$y-$m-$d")
        for ((y, m, d) in listOf(
            Triple(2026, 2, 29), Triple(2100, 2, 29), Triple(2026, 4, 31), Triple(2026, 0, 1), Triple(2026, 13, 1), Triple(2026, 1, 0),
            Triple(2026, 1, 32), Triple(0, 1, 1), Triple(10_000, 1, 1),
        )) LocalDate.of(y, m, d) shouldBe null
    }

    @Test fun parsesOnlyStrictISOFormat() {
        LocalDate.parse("2026-10-06") shouldBe LocalDate.of(2026, 10, 6)
        LocalDate.parse("0001-01-01") shouldBe LocalDate.of(1, 1, 1)
        for (bad in listOf(
            "2026-10-6", "2026/10/06", "20261006", "2026-02-30", "0000-01-01", " 2026-10-06", "2026-10-06T00:00", "+026-10-06",
            "２０２６-10-06", "2026-1a-06", "", "2026-10--6",
        )) LocalDate.parse(bad) shouldBe null
    }

    @Test fun codesAsISOString() {
        val date = date("2028-02-29")
        Fixture.json(date) shouldBe "\"2028-02-29\""
        Fixture.decode(LocalDate, "\"2028-02-29\"") shouldBe date
        expectThrows<DecodingError> { Fixture.decode(LocalDate, "\"2027-02-29\"") }
        expectThrows<DecodingError> { Fixture.decode(LocalDate, "20270228") }
    }

    @Test fun epochAndKnownWeekdays() {
        date("1970-01-01").daysSinceEpoch shouldBe 0
        date("1969-12-31").daysSinceEpoch shouldBe -1
        date("2000-03-01").daysSinceEpoch shouldBe 11_017
        date("1970-01-01").weekday shouldBe Weekday.thursday
        date("2000-01-01").weekday shouldBe Weekday.saturday
        date("2026-10-06").weekday shouldBe Weekday.tuesday
        date("2028-02-29").weekday shouldBe Weekday.tuesday
        date("0001-01-01").weekday shouldBe Weekday.monday
    }

    @Test fun leapDayArithmetic() {
        val leap = date("2028-02-29")
        date("2028-02-28").adding(days = 1) shouldBe leap
        leap.adding(days = 1) shouldBe date("2028-03-01")
        date("2027-02-28").adding(days = 1) shouldBe date("2027-03-01")
        leap.adding(days = 365) shouldBe date("2029-02-28")
        leap.adding(days = -366) shouldBe date("2027-02-28")
        date("2028-12-31").dayOfYear shouldBe 366
        date("2027-12-31").dayOfYear shouldBe 365
        expect(leap.isInLeapYear && !date("2027-01-01").isInLeapYear)
        LocalDate.daysInMonth(2028, 2) shouldBe 29
        LocalDate.daysInMonth(2027, 2) shouldBe 28
        LocalDate.daysInMonth(2027, 13) shouldBe 0
    }

    @Test fun monthAndYearRollover() {
        date("2026-12-31").adding(days = 1) shouldBe date("2027-01-01")
        date("2026-01-01").adding(days = -1) shouldBe date("2025-12-31")
        date("2026-04-30").adding(days = 1) shouldBe date("2026-05-01")
        date("2026-01-01").days(to = date("2027-01-01")) shouldBe 365
        date("2028-01-01").days(to = date("2029-01-01")) shouldBe 366
    }

    @Test fun comparableAndStrideable() {
        val a = date("2026-10-06")
        val b = date("2026-10-07")
        val c = date("2027-01-01")
        expect(a < b && b < c && c >= a)
        listOf(c, a, b).sorted() shouldBe listOf(a, b, c)
        LocalDateRange(a, date("2026-10-09")).days.count() shouldBe 4
        a.days(to = c) shouldBe 87
        a.adding(days = 87) shouldBe c
        setOf(a, date("2026-10-06")).size shouldBe 1
    }

    @Test fun civilConversionRoundTripsAcrossSupportedRange() {
        val budget = FailureBudget()
        var previous: LocalDate? = null
        var day = LocalDate.minDaysSinceEpoch
        while (day <= LocalDate.maxDaysSinceEpoch) {
            val date = LocalDate.ofDays(day.toLong())!!
            if (date.daysSinceEpoch != day) budget.record("round trip failed for $date")
            if (previous != null && previous >= date) budget.record("ordering broke at $date")
            if (LocalDate.parse(date.isoString) != date) budget.record("string round trip failed for $date")
            previous = date
            day += if (day in -25_567..47_847) 1 else 97 // Every day in 1900…2100, sparse elsewhere.
        }
        LocalDate.ofDays(LocalDate.minDaysSinceEpoch - 1L) shouldBe null
        LocalDate.ofDays(LocalDate.maxDaysSinceEpoch + 1L) shouldBe null
        LocalDate.ofDays(LocalDate.minDaysSinceEpoch.toLong()) shouldBe date("0001-01-01")
        LocalDate.ofDays(LocalDate.maxDaysSinceEpoch.toLong()) shouldBe date("9999-12-31")
        budget.verify()
    }

    /** Our type wraps `java.time`, so the independent reference here is the iOS arithmetic (Hinnant's days-from-civil). */
    @Test fun agreesWithFoundationGregorianEveryDay2020To2040() {
        val budget = FailureBudget()
        for (date in LocalDateRange(date("2020-01-01"), date("2040-12-31")).days) {
            val y = if (date.month <= 2) date.year - 1 else date.year
            val era = y / 400
            val yoe = y - era * 400
            val doy = (153 * ((date.month + 9) % 12) + 2) / 5 + date.day - 1
            val days = era * 146_097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719_468
            if (date.daysSinceEpoch != days) budget.record("days differ for $date")
            if (date.weekday.rawValue != Math.floorMod(days + 3, 7) + 1) budget.record("weekday differs for $date")
            if (date.adding(days = 1).daysSinceEpoch != days + 1) budget.record("adding(1) differs for $date")
        }
        budget.verify()
    }
}

class ISOWeekTests {
    @Test fun matchesFoundationISO8601EveryDay2020To2040() {
        val budget = FailureBudget()
        var checked = 0
        for (date in LocalDateRange(date("2020-01-01"), date("2040-12-31")).days) {
            val mine = date.isoWeek
            // The iOS derivation: the week of the date's Thursday.
            val thursday = date.adding(days = Weekday.thursday.rawValue - date.weekday.rawValue)
            if (mine.year != thursday.year || mine.week != (thursday.dayOfYear - 1) / 7 + 1) budget.record("$date: $mine")
            if (mine.week != date.java.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)) budget.record("$date: $mine")
            if (mine.monday != date.adding(days = 1 - date.weekday.rawValue)) budget.record("monday wrong for $date")
            checked += 1
        }
        checked shouldBe 7_671
        budget.verify()
    }

    @Test fun fiftyThreeWeekYears() {
        (2020..2040).filter { ISOWeek.weeksInYear(it) == 53 } shouldBe listOf(2020, 2026, 2032, 2037)
        for (year in listOf(2025, 2027, 2028)) ISOWeek.weeksInYear(year) shouldBe 52
    }

    @Test fun weeksAroundNewYear() {
        for ((day, week) in listOf(
            "2026-12-28" to ISOWeek.of(2026, 53), "2026-12-31" to ISOWeek.of(2026, 53), "2027-01-01" to ISOWeek.of(2026, 53),
            "2027-01-03" to ISOWeek.of(2026, 53), "2027-01-04" to ISOWeek.of(2027, 1), "2032-12-31" to ISOWeek.of(2032, 53),
            "2033-01-02" to ISOWeek.of(2032, 53), "2033-01-03" to ISOWeek.of(2033, 1), "2024-12-30" to ISOWeek.of(2025, 1),
            "2026-01-01" to ISOWeek.of(2026, 1), "2025-12-29" to ISOWeek.of(2026, 1),
        )) date(day).isoWeek shouldBe week!!
    }

    @Test fun validationMondayAndAddition() {
        ISOWeek.of(2027, 53) shouldBe null
        ISOWeek.of(2026, 0) shouldBe null
        ISOWeek.of(2026, 53)!!.monday shouldBe date("2026-12-28")
        ISOWeek.of(2026, 1)!!.monday shouldBe date("2025-12-29")
        ISOWeek.of(2026, 53)!!.adding(weeks = 1) shouldBe ISOWeek.of(2027, 1)
        ISOWeek.of(2027, 1)!!.adding(weeks = -1) shouldBe ISOWeek.of(2026, 53)
        ISOWeek.of(2026, 53).toString() shouldBe "2026-W53"
        expect(ISOWeek.of(2026, 52)!! < ISOWeek.of(2026, 53)!! && ISOWeek.of(2026, 53)!! < ISOWeek.of(2027, 1)!!)
    }
}

class LocalTimeTests {
    @Test fun validatesAndParses() {
        LocalTime.of(0, 0) shouldBe LocalTime.midnight
        LocalTime.of(23, 59)?.minuteOfDay shouldBe 1439
        LocalTime.of(24, 0) shouldBe null
        LocalTime.of(8, 60) shouldBe null
        LocalTime.of(1440) shouldBe null
        LocalTime.of(-1) shouldBe null
        LocalTime.parse("08:05") shouldBe LocalTime.of(8, 5)
        for (bad in listOf("24:00", "8:00", "08:60", "08-00", "0800", "08:00:00", "", "ab:cd", " 8:00")) LocalTime.parse(bad) shouldBe null
    }

    @Test fun codesAsHHmm() {
        Fixture.json(time("07:30")) shouldBe "\"07:30\""
        Fixture.decode(LocalTime, "\"23:59\"") shouldBe time("23:59")
        expectThrows<DecodingError> { Fixture.decode(LocalTime, "\"24:00\"") }
    }

    @Test fun arithmeticNeverCrossesMidnight() {
        val t = time("23:30")
        expect(t.hour == 23 && t.minute == 30)
        t.adding(minutes = 29) shouldBe time("23:59")
        t.adding(minutes = 30) shouldBe null
        time("00:10").adding(minutes = -11) shouldBe null
        t.adding(minutes = Int.MAX_VALUE) shouldBe null
        time("08:00").minutes(to = time("09:30")) shouldBe 90
        time("09:30").minutes(to = time("08:00")) shouldBe -90
        expect(time("08:00") < time("08:01"))
        expect(LocalDateTime(date("2026-10-06"), time("23:59")) < LocalDateTime(date("2026-10-07"), LocalTime.midnight))
    }
}

class WeekdayTests {
    @Test fun isoNumberingAndFoundationConversion() {
        expect(Weekday.monday.rawValue == 1 && Weekday.sunday.rawValue == 7)
        for ((index, day) in Weekday.week(startingAt = Weekday.sunday).withIndex()) {
            day.foundationWeekday shouldBe index + 1
            Weekday.ofFoundation(index + 1) shouldBe day
        }
        Weekday.ofFoundation(0) shouldBe null
        Weekday.ofFoundation(8) shouldBe null
    }

    @Test fun arithmeticAndWeekOrder() {
        Weekday.sunday.adding(1) shouldBe Weekday.monday
        Weekday.monday.adding(-1) shouldBe Weekday.sunday
        Weekday.wednesday.adding(14) shouldBe Weekday.wednesday
        val days = Weekday.entries
        Weekday.week(startingAt = Weekday.monday) shouldBe days.toList()
        Weekday.week(startingAt = Weekday.sunday) shouldBe days.takeLast(1) + days.take(6)
        Weekday.week(startingAt = Weekday.saturday) shouldBe days.takeLast(2) + days.take(5)
        expect(Weekday.workweek.size == 5 && Weekday.saturday !in Weekday.workweek)
    }

    @Test fun codesAsISOInteger() {
        Fixture.json(Weekday.monday) shouldBe "1"
        Fixture.json(Weekday.sunday) shouldBe "7"
        Fixture.decode(Weekday, "5") shouldBe Weekday.friday
        expectThrows<DecodingError> { Fixture.decode(Weekday, "0") }
    }
}

class LocalDateRangeTests {
    @Test fun inclusiveBoundsAndDays() {
        val range = LocalDateRange(date("2026-12-30"), date("2027-01-02"))
        expect(date("2026-12-30") in range && date("2027-01-02") in range)
        expect(date("2026-12-29") !in range && date("2027-01-03") !in range)
        range.dayCount shouldBe 4
        range.days.toList() shouldBe listOf("2026-12-30", "2026-12-31", "2027-01-01", "2027-01-02").map(::date)
        LocalDateRange(date("2028-02-29")).dayCount shouldBe 1
    }

    @Test fun invertedRangeIsEmptyNotFatal() {
        val inverted = LocalDateRange(date("2026-10-10"), date("2026-10-01"))
        expect(inverted.isEmpty && inverted.dayCount == 0 && inverted.days.none())
        expect(date("2026-10-05") !in inverted)
        Fixture.roundTrip(LocalDateRange, inverted) shouldBe inverted
    }

    @Test fun overlaps() {
        val a = LocalDateRange(date("2026-10-01"), date("2026-10-10"))
        expect(a.overlaps(LocalDateRange(date("2026-10-10"))))
        expect(!a.overlaps(LocalDateRange(date("2026-10-11"))))
        expect(!a.overlaps(LocalDateRange(date("2026-10-05"), date("2026-10-04"))))
    }

    @Test fun jsonShape() {
        Fixture.json(LocalDateRange(date("2026-09-01"), date("2027-01-31"))) shouldBe """{"end":"2027-01-31","start":"2026-09-01"}"""
    }
}

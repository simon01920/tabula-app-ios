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
import sk.simondev.tabula.core.calendar.CalendarContext.Resolution
import java.time.Instant
import java.time.ZoneId

/** `resolve` (java.time rules) equals the full offset search of the iOS engine around every transition. */
class CalendarContextResolveFastPathTests {
    private fun offset(zone: ZoneId, seconds: Long) = zone.rules.getOffset(Instant.ofEpochSecond(seconds)).totalSeconds.toLong()

    private fun referenceResolve(zone: ZoneId, localSeconds: Long): Resolution {
        val window = 2 * 86_400L
        val before = offset(zone, localSeconds - window)
        val after = offset(zone, localSeconds + window)
        val instants = setOf(before, after, offset(zone, localSeconds)).map { it to localSeconds - it }
            .filter { (candidate, instant) -> offset(zone, instant) == candidate }.map { Instant.ofEpochSecond(it.second) }.sorted()
        return when (instants.size) {
            0 -> Resolution.Skipped(Instant.ofEpochSecond(localSeconds - before), (after - before).toInt())
            1 -> Resolution.Unique(instants[0])
            else -> Resolution.Repeated(instants.first(), instants.last())
        }
    }

    private fun datesAroundTransitions(zone: ZoneId, years: IntRange): List<LocalDate> {
        val first = LocalDate.of(years.first, 1, 1)!!.adding(-4)
        val last = LocalDate.of(years.last, 12, 31)!!.adding(4)
        val dates = HashSet<LocalDate>()
        for (day in LocalDateRange(first, last.adding(-1)).days) {
            if (offset(zone, day.adding(1).daysSinceEpoch * 86_400L) != offset(zone, day.daysSinceEpoch * 86_400L)) {
                (-3..4).forEach { dates += day.adding(it) }
            }
        }
        return dates.sorted()
    }

    /** Returns how many of the compared local times are not unique. */
    private fun compare(zoneID: String, dates: List<LocalDate>): Int {
        val context = CalendarContext(zone(zoneID), Weekday.monday)
        val failures = FailureBudget()
        var nonUnique = 0
        for (date in dates) for (minute in 0 until LocalTime.minutesPerDay step 15) {
            val time = LocalTime.of(minute)!!
            val expected = referenceResolve(zone(zoneID), date.daysSinceEpoch * 86_400L + minute * 60L)
            val actual = context.resolve(date, time)
            if (actual != expected) failures.record("$zoneID $date $time: $actual ≠ reference $expected")
            if (expected !is Resolution.Unique) nonUnique += 1
        }
        failures.verify()
        return nonUnique
    }

    @Test fun equalsReferenceAroundEveryTransition() {
        for (zoneID in listOf("Europe/Bratislava", "America/New_York", "Australia/Lord_Howe", "Pacific/Apia", "America/Santiago", "Asia/Gaza")) {
            var dates = datesAroundTransitions(zone(zoneID), 2020..2030)
            if (zoneID == "Pacific/Apia") dates = dates + datesAroundTransitions(zone(zoneID), 2011..2011)
            expect(dates.isNotEmpty(), "no offset change found for $zoneID")
            expect(compare(zoneID, dates) > 0, "the sample contains gaps and overlaps")
        }
    }

    @Test fun samoaSkippedDayIsCovered() {
        expect(date("2011-12-30") in datesAroundTransitions(zone("Pacific/Apia"), 2011..2011))
        CalendarContext(zone("Pacific/Apia"), Weekday.monday).resolve(date("2011-12-30"), time("00:00")) shouldBe
            referenceResolve(zone("Pacific/Apia"), date("2011-12-30").daysSinceEpoch * 86_400L)
    }

    @Test fun equalsReferenceWithoutDST() {
        for (zoneID in listOf("Asia/Tokyo", "UTC")) {
            expect(datesAroundTransitions(zone(zoneID), 2020..2030).isEmpty())
            compare(zoneID, (2020..2030).flatMap { year -> (1..12).map { LocalDate.of(year, it, 1 + it)!! } }) shouldBe 0
        }
    }
}

class CalendarContextTests {
    private val bratislava = CalendarContext(zone("Europe/Bratislava"), Weekday.monday)
    private val newYork = CalendarContext(zone("America/New_York"), Weekday.sunday)
    private val utc = CalendarContext(zone("UTC"), Weekday.monday)

    @Test fun bratislavaSpringForwardGapShiftsForward() {
        val day = date("2026-03-29") // 02:00 CET → 03:00 CEST
        bratislava.resolve(day, time("01:59")) shouldBe Resolution.Unique(utc("2026-03-29", "00:59"))
        bratislava.resolve(day, time("02:30")) shouldBe Resolution.Skipped(utc("2026-03-29", "01:30"), 3600)
        bratislava.resolve(day, time("02:00")) shouldBe Resolution.Skipped(utc("2026-03-29", "01:00"), 3600)
        bratislava.resolve(day, time("03:00")) shouldBe Resolution.Unique(utc("2026-03-29", "01:00"))
        bratislava.local(bratislava.date(day, time("02:30"))) shouldBe LocalDateTime(day, time("03:30"))
    }

    @Test fun bratislavaFallBackOverlapTakesEarlier() {
        val day = date("2026-10-25") // 03:00 CEST → 02:00 CET
        bratislava.resolve(day, time("02:30")) shouldBe Resolution.Repeated(utc("2026-10-25", "00:30"), utc("2026-10-25", "01:30"))
        bratislava.date(day, time("02:30")) shouldBe utc("2026-10-25", "00:30")
        bratislava.resolve(day, time("02:00")) shouldBe Resolution.Repeated(utc("2026-10-25", "00:00"), utc("2026-10-25", "01:00"))
        bratislava.resolve(day, time("01:59")) shouldBe Resolution.Unique(utc("2026-10-24", "23:59"))
        bratislava.resolve(day, time("03:00")) shouldBe Resolution.Unique(utc("2026-10-25", "02:00"))
        // Both instants of the repeated hour read back as the same wall-clock time.
        bratislava.local(utc("2026-10-25", "00:30")).time shouldBe time("02:30")
        bratislava.local(utc("2026-10-25", "01:30")).time shouldBe time("02:30")
    }

    @Test fun bratislava23And25HourDays() {
        bratislava.secondsInDay(date("2026-03-29")) shouldBe 23 * 3600
        bratislava.secondsInDay(date("2026-10-25")) shouldBe 25 * 3600
        bratislava.secondsInDay(date("2026-10-06")) shouldBe 24 * 3600
        bratislava.startOfDay(date("2026-10-25")) shouldBe utc("2026-10-24", "22:00")
        bratislava.dayInterval(date("2026-10-25")).end shouldBe utc("2026-10-25", "23:00")
    }

    @Test fun newYorkSpringForwardAndFallBack() {
        newYork.resolve(date("2026-03-08"), time("02:30")) shouldBe Resolution.Skipped(utc("2026-03-08", "07:30"), 3600)
        newYork.local(newYork.date(date("2026-03-08"), time("02:30"))).time shouldBe time("03:30")
        newYork.resolve(date("2026-03-08"), time("01:59")) shouldBe Resolution.Unique(utc("2026-03-08", "06:59"))
        newYork.resolve(date("2026-03-08"), time("03:00")) shouldBe Resolution.Unique(utc("2026-03-08", "07:00"))
        newYork.resolve(date("2026-11-01"), time("01:30")) shouldBe Resolution.Repeated(utc("2026-11-01", "05:30"), utc("2026-11-01", "06:30"))
        newYork.resolve(date("2026-11-01"), time("00:30")) shouldBe Resolution.Unique(utc("2026-11-01", "04:30"))
        newYork.resolve(date("2026-11-01"), time("02:00")) shouldBe Resolution.Unique(utc("2026-11-01", "07:00"))
        newYork.secondsInDay(date("2026-03-08")) shouldBe 23 * 3600
        newYork.secondsInDay(date("2026-11-01")) shouldBe 25 * 3600
    }

    @Test fun dstDayRoundTrips() {
        val budget = FailureBudget()
        for ((zone, day) in listOf(
            "Europe/Bratislava" to "2026-03-29", "Europe/Bratislava" to "2026-10-25", "America/New_York" to "2026-03-08",
            "America/New_York" to "2026-11-01",
        )) {
            val context = CalendarContext(zone(zone), Weekday.monday)
            val date = date(day)
            for (minute in 0 until 1440 step 5) {
                val time = LocalTime.of(minute)!!
                val resolution = context.resolve(date, time)
                val back = context.local(resolution.date)
                val expected = if (resolution is Resolution.Skipped) time.adding(resolution.gapSeconds / 60)!! else time
                if (back != LocalDateTime(date, expected)) budget.record("$zone $day $time → $back")
            }
            val interval = context.dayInterval(date)
            var instant = interval.start
            while (instant < interval.end) {
                val local = context.local(instant)
                val again = context.date(local.date, local.time)
                val resolution = context.resolve(local.date, local.time)
                if (resolution is Resolution.Repeated) {
                    if (again != resolution.earlier || instant != resolution.earlier && instant != resolution.later) budget.record("overlap $instant")
                } else if (again != instant) {
                    budget.record("$zone instant $instant → $local → $again")
                }
                instant = instant.plusSeconds(300)
            }
        }
        budget.verify()
    }

    @Test fun midnightTransitionStartsDayAtFirstExistingMinute() {
        // Brazil 2018-11-04: clocks jumped from 00:00 to 01:00 (historic tz data).
        val saoPaulo = CalendarContext(zone("America/Sao_Paulo"), Weekday.monday)
        val day = date("2018-11-04")
        saoPaulo.resolve(day, LocalTime.midnight) shouldBe Resolution.Skipped(utc("2018-11-04", "03:00"), 3600)
        saoPaulo.local(saoPaulo.startOfDay(day)) shouldBe LocalDateTime(day, time("01:00"))
        saoPaulo.secondsInDay(day) shouldBe 23 * 3600
    }

    @Test fun startOfNextDayFollowsTheZoneAcrossDST() {
        bratislava.startOfNextDay(utc("2026-10-24", "21:30")) shouldBe utc("2026-10-24", "22:00")
        bratislava.startOfNextDay(utc("2026-10-24", "22:00")) shouldBe utc("2026-10-25", "23:00")
        CalendarContext(zone("America/Sao_Paulo"), Weekday.monday).startOfNextDay(utc("2018-11-03", "15:00")) shouldBe utc("2018-11-04", "03:00")
    }

    @Test fun skippedCalendarDayShiftsByTwentyFourHours() {
        // Samoa skipped 2011-12-30 entirely (UTC−10 → UTC+14).
        val apia = CalendarContext(zone("Pacific/Apia"), Weekday.monday)
        val resolution = apia.resolve(date("2011-12-30"), time("12:00")) as Resolution.Skipped
        resolution.gapSeconds shouldBe 86_400
        apia.local(resolution.shifted) shouldBe LocalDateTime(date("2011-12-31"), time("12:00"))
    }

    @Test fun halfHourDSTShift() {
        val lordHowe = CalendarContext(zone("Australia/Lord_Howe"), Weekday.monday)
        lordHowe.resolve(date("2026-10-04"), time("02:15")) shouldBe Resolution.Skipped(utc("2026-10-03", "15:45"), 1800)
        lordHowe.local(lordHowe.date(date("2026-10-04"), time("02:15"))).time shouldBe time("02:45")
        lordHowe.resolve(date("2026-04-05"), time("01:45")) shouldBe Resolution.Repeated(utc("2026-04-04", "14:45"), utc("2026-04-04", "15:15"))
        lordHowe.secondsInDay(date("2026-10-04")) shouldBe 86_400 - 1800
    }

    @Test fun randomInstantsRoundTripInManyZones() {
        val zones = listOf(
            "Europe/Bratislava", "America/New_York", "America/Santiago", "Australia/Lord_Howe", "Asia/Kathmandu", "Pacific/Chatham",
            "America/St_Johns", "Asia/Tehran", "Africa/Casablanca", "UTC",
        )
        val rng = TestRNG(1_234)
        val budget = FailureBudget()
        val start = utc("2020-01-01", "00:00").epochSecond / 60
        val end = utc("2040-12-31", "00:00").epochSecond / 60
        repeat(5_000) {
            val zone = zones.random(rng)
            val context = CalendarContext(zone(zone), Weekday.monday)
            val instant = Instant.ofEpochSecond(rng.nextLong(start, end) * 60)
            val local = context.local(instant)
            val matches = when (val resolution = context.resolve(local.date, local.time)) {
                is Resolution.Unique -> resolution.date == instant
                is Resolution.Repeated -> instant == resolution.earlier || instant == resolution.later
                is Resolution.Skipped -> false
            }
            if (!matches) budget.record("$zone $instant → $local")
        }
        budget.verify()
    }

    @Test fun startOfWeekHonoursFirstWeekday() {
        fun start(first: Weekday, day: String) = CalendarContext(zone("UTC"), first).startOfWeek(date(day))
        start(Weekday.monday, "2026-10-07") shouldBe date("2026-10-05")
        start(Weekday.sunday, "2026-10-07") shouldBe date("2026-10-04")
        start(Weekday.saturday, "2026-10-07") shouldBe date("2026-10-03")
        start(Weekday.saturday, "2026-10-09") shouldBe date("2026-10-03")
        start(Weekday.saturday, "2026-10-10") shouldBe date("2026-10-10")
        start(Weekday.sunday, "2026-10-04") shouldBe date("2026-10-04")
        start(Weekday.monday, "2027-01-01") shouldBe date("2026-12-28")
        CalendarContext(zone("UTC"), Weekday.sunday).week(date("2026-10-07")).map { it.weekday } shouldBe Weekday.week(Weekday.sunday)
    }

    /** Swift compares with Foundation's calendar; here `java.time.temporal.WeekFields` is the independent reference. */
    @Test fun startOfWeekMatchesFoundationForAllFirstWeekdays() {
        val budget = FailureBudget()
        for (first in Weekday.entries) {
            val context = CalendarContext(zone("UTC"), first)
            val field = java.time.temporal.WeekFields.of(java.time.DayOfWeek.of(first.rawValue), 1).dayOfWeek()
            for (date in LocalDateRange(date("2026-01-01"), date("2027-12-31")).days) {
                if (context.startOfWeek(date).java != date.java.with(field, 1)) budget.record("first $first $date")
            }
        }
        budget.verify()
    }

    @Test fun calendarIsConfigured() {
        newYork.firstWeekday.foundationWeekday shouldBe 1
        bratislava.firstWeekday.foundationWeekday shouldBe 2
        bratislava.timeZone.id shouldBe "Europe/Bratislava"
        CalendarContext.of("Not/AZone", Weekday.monday) shouldBe null
        CalendarContext.of("Europe/Bratislava", Weekday.monday) shouldBe bratislava
        for (identifier in listOf("", "Z", "+02:00", "-01:00", "Europe/bratislava")) timeZone(identifier) shouldBe null
    }

    @Test fun midnightRollover() {
        val lastMinute = utc.date(date("2026-12-31"), time("23:59"))
        utc.local(lastMinute.plusSeconds(60)) shouldBe LocalDateTime(date("2027-01-01"), LocalTime.midnight)
        utc.local(lastMinute.plusMillis(59_999)) shouldBe LocalDateTime(date("2026-12-31"), time("23:59"))
        utc.dayInterval(date("2026-12-31")).end shouldBe utc.startOfDay(date("2027-01-01"))
        utc.local(Instant.ofEpochSecond(-1)) shouldBe LocalDateTime(date("1969-12-31"), time("23:59"))
        utc.local(Instant.ofEpochMilli(-500)).date shouldBe date("1969-12-31")
        bratislava.date(date("2026-07-01"), time("00:30")) shouldBe utc("2026-06-30", "22:30")
        bratislava.localDate(utc("2026-06-30", "22:30")) shouldBe date("2026-07-01")
        newYork.localDate(utc("2026-07-01", "03:59")) shouldBe date("2026-06-30")
    }

    @Test fun instantsAfter2038DoNotOverflow() {
        val late = date("2100-06-15")
        bratislava.local(bratislava.date(late, time("12:00"))) shouldBe LocalDateTime(late, time("12:00"))
    }

    @Test fun timeZoneChangeBetweenSchedulingAndFiring() {
        val lessonDay = date("2026-10-06")
        val lessonTime = time("08:00")
        val scheduledInBratislava = bratislava.date(lessonDay, lessonTime)
        scheduledInBratislava shouldBe utc("2026-10-06", "06:00")
        // The user flies to London; the wall-clock lesson is now an hour later in UTC, so reminders must be re-planned.
        val london = CalendarContext(zone("Europe/London"), Weekday.monday)
        london.date(lessonDay, lessonTime) shouldBe utc("2026-10-06", "07:00")
        london.local(scheduledInBratislava).time shouldBe time("07:00")
        newYork.date(lessonDay, lessonTime) shouldBe utc("2026-10-06", "12:00")
        // With a fixed zone the instant does not move when the device zone changes.
        val settings = AppSettings(meta = Fixture.meta(), timeZoneMode = TimeZoneMode.Fixed("Europe/Bratislava"))
        val fixedAbroad = CalendarContext(settings, zone("America/New_York"), Weekday.sunday)
        fixedAbroad.date(lessonDay, lessonTime) shouldBe scheduledInBratislava
        fixedAbroad.firstWeekday shouldBe Weekday.sunday
        val following = CalendarContext(
            settings.copy(timeZoneMode = TimeZoneMode.FollowDevice, weekStartOverride = Weekday.saturday), zone("Europe/London"), Weekday.monday,
        )
        following.timeZone.id shouldBe "Europe/London"
        following.firstWeekday shouldBe Weekday.saturday
    }
}

class TimeZoneModeTests {
    @Test fun resolvesAndFallsBack() {
        val device = zone("Europe/Prague")
        TimeZoneMode.FollowDevice.resolve(device).id shouldBe "Europe/Prague"
        TimeZoneMode.Fixed("Asia/Tokyo").resolve(device).id shouldBe "Asia/Tokyo"
        TimeZoneMode.Fixed("Mars/Olympus").resolve(device).id shouldBe "Europe/Prague"
    }

    @Test fun jsonShape() {
        Fixture.json(TimeZoneMode.FollowDevice) shouldBe """{"kind":"followDevice"}"""
        Fixture.json(TimeZoneMode.Fixed("Europe/Bratislava")) shouldBe """{"identifier":"Europe/Bratislava","kind":"fixed"}"""
        Fixture.roundTrip(TimeZoneMode, TimeZoneMode.Fixed("Asia/Tokyo")) shouldBe TimeZoneMode.Fixed("Asia/Tokyo")
        expectThrows<DecodingError> { Fixture.decode(TimeZoneMode, """{"kind":"lunar"}""") }
    }
}

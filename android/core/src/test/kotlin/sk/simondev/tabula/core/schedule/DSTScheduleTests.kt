package sk.simondev.tabula.core.schedule

import java.time.Instant
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.export.*
import sk.simondev.tabula.core.imports.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.*
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.share.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.theme.*

/** DST, time zones and midnight through the resolver. Instants follow the Stage 1 DST policy */
/** (`CalendarContext.date`): a nonexistent local time moves forward by the gap; an ambiguous one takes the */
/** earlier instant. Wall-clock times never change. */
class DSTScheduleTests {
    private fun utc(date: String, time: String, seconds: Long = 0): Instant =
        Fixture.utc(date, time, seconds = seconds)
    private fun t(string: String) = Fixture.time(string)

    private fun everyDayWorld(zone: String): ScheduleWorld =
        ScheduleWorld(enabledDays = Weekday.entries.toSet(), zone = zone)

    private fun times(entry: ResolvedLesson?): Pair<Instant, Instant>? =
        entry?.let { Pair(it.start, it.end) }

    @Test fun bratislavaSpringForwardGap() {
        var world = everyDayWorld("Europe/Bratislava")
        val across = world.lesson(world.math, DayKey.Weekday(Weekday.sunday), LessonSlot.Time(start = t("01:30"), end = t("03:30")))
        val inside = world.lesson(world.physics, DayKey.Weekday(Weekday.sunday), LessonSlot.Time(start = t("02:15"), end = t("02:45")))
        val fromGap = world.lesson(world.english, DayKey.Weekday(Weekday.sunday), LessonSlot.Time(start = t("02:30"), end = t("04:00")))
        val morning = world.lesson(world.math, DayKey.Weekday(Weekday.sunday), LessonSlot.Time(start = t("08:00"), end = t("08:45")))
        val day = world.day("2026-03-29")
        expect(day.entries.size == 4, "lessons in the gap are kept; wall-clock times are unchanged")
        times(day.entry(across))!! shouldBe Pair(utc("2026-03-29", "00:30"), utc("2026-03-29", "01:30")) // 01:30 CET → 03:30 CEST
        times(day.entry(inside))!! shouldBe Pair(utc("2026-03-29", "01:15"), utc("2026-03-29", "01:45")) // shifted +1 h
        times(day.entry(fromGap))!! shouldBe Pair(utc("2026-03-29", "01:30"), utc("2026-03-29", "02:00"))
        times(day.entry(morning))!! shouldBe Pair(utc("2026-03-29", "06:00"), utc("2026-03-29", "06:45"))
        day.entry(inside)?.let { "${it.startTime}-${it.endTime}" } shouldBe "02:15-02:45"
        for (entry in day.entries) {
            entry.start shouldBe world.context.date(entry.date, entry.startTime)
            entry.end shouldBe world.context.date(entry.date, entry.endTime)
        }
        // In progress across the gap: remaining time is real elapsed time.
        val now = world.resolver.nowAndNext(at = utc("2026-03-29", "00:45")) // 01:45 CET
        now.current?.id shouldBe day.entry(across)?.id
        now.remaining shouldBe (45 * 60) * 1.0
        now.state shouldBe NowNext.State.InLesson
    }

    @Test fun bratislavaFallBackOverlap() {
        var world = everyDayWorld("Europe/Bratislava")
        val ambiguousStart = world.lesson(world.math, DayKey.Weekday(Weekday.sunday), LessonSlot.Time(start = t("02:30"), end = t("03:30")))
        val ambiguousEnd = world.lesson(world.physics, DayKey.Weekday(Weekday.sunday), LessonSlot.Time(start = t("01:00"), end = t("02:00")))
        val day = world.day("2026-10-25")
        times(day.entry(ambiguousStart))!! shouldBe Pair(utc("2026-10-25", "00:30"), utc("2026-10-25", "02:30")) // 2 h of real time
        times(day.entry(ambiguousEnd))!! shouldBe Pair(utc("2026-10-24", "23:00"), utc("2026-10-25", "00:00"))
        day.entry(ambiguousStart)!!.interval.duration shouldBe 7200 * 1.0
    }

    @Test fun newYorkTransitions() {
        var world = everyDayWorld("America/New_York")
        val zeroLength = world.lesson(world.math, DayKey.Weekday(Weekday.sunday), LessonSlot.Time(start = t("02:30"), end = t("03:30")))
        val short = world.lesson(world.physics, DayKey.Weekday(Weekday.sunday), LessonSlot.Time(start = t("01:30"), end = t("03:00")))
        world.lesson(world.english, DayKey.Weekday(Weekday.sunday), LessonSlot.Time(start = t("08:00"), end = t("08:45")))
        val spring = world.day("2026-03-08")
        times(spring.entry(zeroLength))!! shouldBe Pair(utc("2026-03-08", "07:30"), utc("2026-03-08", "07:30"))
        times(spring.entry(short))!! shouldBe Pair(utc("2026-03-08", "06:30"), utc("2026-03-08", "07:00"))
        spring.entries.lastOrNull()?.start shouldBe utc("2026-03-08", "12:00")
        // A zero-length occurrence is never "current" but is found by interval queries.
        val resolver = world.resolver
        resolver.nowAndNext(at = utc("2026-03-08", "07:30")).current shouldBe null
        val window = DateInterval(start = utc("2026-03-08", "07:00"), end = utc("2026-03-08", "08:00"))
        resolver.occurrences(window).map { it.id } shouldBe listOf(spring.entry(zeroLength)!!.id)
        val fall = world.day("2026-11-01")
        val overlap = fall.entries.firstOrNull { "${it.startTime}" == "01:30" }!!
        overlap.start shouldBe utc("2026-11-01", "05:30")
        overlap.end shouldBe utc("2026-11-01", "08:00") // 01:30 EDT → 03:00 EST
        expect(overlap.interval.duration == 150 * 60.0, "90 wall-clock minutes + the repeated hour")
    }

    @Test fun weeklyLessonsKeepWallClockTimeAcrossDST() {
        val world = ScheduleWorld()
        world.lesson(world.math, Weekday.monday, period = 1)
        world.day("2026-03-23").entries[0].start shouldBe utc("2026-03-23", "07:00") // CET
        world.day("2026-03-30").entries[0].start shouldBe utc("2026-03-30", "06:00") // CEST
        world.day("2026-10-19").entries[0].start shouldBe utc("2026-10-19", "06:00")
        world.day("2026-10-26").entries[0].start shouldBe utc("2026-10-26", "07:00")
        val newYork = ScheduleWorld(zone = "America/New_York")
        newYork.lesson(newYork.math, Weekday.monday, period = 1)
        newYork.day("2026-03-02").entries[0].start shouldBe utc("2026-03-02", "13:00") // EST
        newYork.day("2026-03-09").entries[0].start shouldBe utc("2026-03-09", "12:00") // EDT
        // Week cycles and day cycles are calendar arithmetic, unaffected by 23/25-hour days.
        val rotation = RotationResolver(scheme = RotationScheme.WeekCycle(WeekCycle(length = 2, anchor = WeekCycleAnchor.ReferenceWeek(date = Fixture.date("2026-03-23"), cycleWeek = 1))),
                                        firstWeekday = Weekday.monday)
        rotation.cycleWeek(on = Fixture.date("2026-03-29")) shouldBe 1
        rotation.cycleWeek(on = Fixture.date("2026-03-30")) shouldBe 2
    }

    @Test fun timeZoneChangeMovesInstantsNotWallClock() {
        val world = ScheduleWorld()
        world.lesson(world.math, Weekday.tuesday, period = 1)
        val bratislava = world.day("2026-10-06").entries[0]
        val newYork = world.resolver(context = CalendarContext(timeZone = Fixture.zone("America/New_York"), firstWeekday = Weekday.monday))
            .day(Fixture.date("2026-10-06")).entries[0]
        bratislava.startTime shouldBe newYork.startTime
        bratislava.id shouldBe newYork.id
        java.time.Duration.between(bratislava.start, newYork.start).toHours() shouldBe 6L
        newYork.start shouldBe utc("2026-10-06", "12:00")
    }

    @Test fun dayClockFastPathEqualsCalendarContext() {
        for (zone in listOf("Europe/Bratislava", "America/New_York", "America/Sao_Paulo", "Australia/Lord_Howe", "Asia/Kathmandu", "UTC")) dayClockFastPathEqualsCalendarContext(zone)
    }

    private fun dayClockFastPathEqualsCalendarContext(zone: String) {
        val context = CalendarContext(timeZone = Fixture.zone(zone), firstWeekday = Weekday.monday)
        val failures = FailureBudget()
        for (date in LocalDateRange(start = Fixture.date("2026-01-01"), end = Fixture.date("2027-12-31")).days) {
            val clock = DayClock(context = context, date = date)
            for (minute in (0 until 1440 step 15)) {
                val time = LocalTime.of(minute)!!
                if (clock.instant(time) != context.date(date, time)) { failures.record("${zone} ${date} ${time}") }
            }
        }
        failures.verify()
    }

    @Test fun skippedMidnightAndDayBoundaries() {
        // São Paulo 2018-11-04: 00:00 did not exist (clocks jumped to 01:00, UTC−2).
        var world = everyDayWorld("America/Sao_Paulo")
        world.lesson(world.math, DayKey.Weekday(Weekday.sunday), LessonSlot.Time(start = t("00:00"), end = t("00:45")))
        world.lesson(world.physics, DayKey.Weekday(Weekday.saturday), LessonSlot.Time(start = t("23:00"), end = t("23:59")))
        val sunday = world.day("2018-11-04")
        times(sunday.entries.firstOrNull())!! shouldBe Pair(utc("2018-11-04", "03:00"), utc("2018-11-04", "03:45"))
        val interval = world.context.dayInterval(Fixture.date("2018-11-04"))
        world.resolver.occurrences(interval).map { it.date } shouldBe listOf(Fixture.date("2018-11-04"))
        // 23:00–23:59 on Saturday ends one minute before the (skipped) midnight.
        val saturday = world.day("2018-11-03").entries[0]
        saturday.end shouldBe utc("2018-11-04", "02:59")
        val lastSecond = world.resolver.nowAndNext(at = utc("2018-11-04", "02:59", seconds = 59))
        lastSecond.state shouldBe NowNext.State.AfterLastLesson
        lastSecond.next?.date shouldBe Fixture.date("2018-11-04")
        lastSecond.untilNext shouldBe 1 * 1.0
    }
}

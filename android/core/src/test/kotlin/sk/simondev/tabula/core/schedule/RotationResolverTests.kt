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

class RotationResolverTests {
    private fun d(string: String) = Fixture.date(string)

    private fun weekCycle(anchor: WeekCycleAnchor, length: Int = 2, labels: List<String>? = null, firstWeekday: Weekday = Weekday.monday): RotationResolver =
        RotationResolver(scheme = RotationScheme.WeekCycle(WeekCycle(length = length, anchor = anchor, labels = labels)), firstWeekday = firstWeekday)

    private fun dayCycle(length: Int = 6, anchor: String = "2026-09-01", index: Int = 1, schoolDays: Set<Weekday> = Weekday.workweek, skipsBreaks: Boolean = true, breaks: List<LocalDateRange> = emptyList(), labels: List<String>? = null): RotationResolver =
        RotationResolver(scheme = RotationScheme.DayCycle(DayCycle(length = length, anchorDate = d(anchor), anchorIndex = index,
                                                    schoolDays = schoolDays, skipsBreaks = skipsBreaks, labels = labels)),
                         firstWeekday = Weekday.monday, breaks = breaks)

    // MARK: Week cycles

    @Test fun referenceWeekCountsInBothDirections() {
        val rotation = weekCycle(WeekCycleAnchor.ReferenceWeek(date = d("2026-09-01"), cycleWeek = 1))
        rotation.cycleWeek(on = d("2026-08-31")) shouldBe 1 // Monday of the reference week
        rotation.cycleWeek(on = d("2026-09-06")) shouldBe 1 // Sunday of it
        rotation.cycleWeek(on = d("2026-09-07")) shouldBe 2
        rotation.cycleWeek(on = d("2026-09-14")) shouldBe 1
        rotation.cycleWeek(on = d("2026-08-30")) shouldBe 2 // previous week
        rotation.cycleWeek(on = d("2025-09-01")) shouldBe 1 // exactly 52 weeks earlier
        rotation.cycleWeek(on = d("2025-09-08")) shouldBe 2 // 51 weeks earlier
        val three = weekCycle(WeekCycleAnchor.ReferenceWeek(date = d("2026-09-01"), cycleWeek = 2), length = 3)
        listOf(0, 7, 14, 21, -7).map { three.cycleWeek(on = d("2026-09-02").adding(days = it)) } shouldBe listOf(2, 3, 1, 2, 1)
    }

    @Test fun referenceWeekHonoursTheWeekStart() {
        val anchor = WeekCycleAnchor.ReferenceWeek(date = d("2026-09-01"), cycleWeek = 1)
        val sundayStart = weekCycle(anchor, firstWeekday = Weekday.sunday)
        val mondayStart = weekCycle(anchor, firstWeekday = Weekday.monday)
        val saturdayStart = weekCycle(anchor, firstWeekday = Weekday.saturday)
        // Sun 2026-09-06: with a Monday start it closes week 1; with a Sunday start it opens week 2
        // (a Sun–Thu school must use a Sunday week start, see RotationResolver docs).
        mondayStart.cycleWeek(on = d("2026-09-06")) shouldBe 1
        sundayStart.cycleWeek(on = d("2026-09-06")) shouldBe 2
        sundayStart.cycleWeek(on = d("2026-08-30")) shouldBe 1
        saturdayStart.cycleWeek(on = d("2026-08-29")) shouldBe 1
        saturdayStart.cycleWeek(on = d("2026-09-05")) shouldBe 2
        sundayStart.startOfWeek(containing = d("2026-09-01")) shouldBe d("2026-08-30")
        saturdayStart.startOfWeek(containing = d("2026-09-01")) shouldBe d("2026-08-29")
    }

    @Test fun isoParityGivesTheWholeUserWeekOneCycleWeek() {
        val anchor = WeekCycleAnchor.IsoWeekParity(policy = ISOWeekParityPolicy.strict, offset = 0)
        for (firstWeekday in listOf(Weekday.monday, Weekday.sunday, Weekday.saturday)) {
            val rotation = weekCycle(anchor, firstWeekday = firstWeekday)
            var start = rotation.startOfWeek(containing = d("2026-01-01"))
            while (start < d("2028-01-01")) {
                val weeks = ((0 until 7).map { rotation.cycleWeek(on = start.adding(days = it)) }).toSet()
                expect(weeks.size == 1, "${firstWeekday} week of ${start}")
                start = start.adding(days = 7)
            }
        }
        // Sunday 2026-10-04 is ISO W40 (even) but belongs to the W41 school week when weeks start on Sunday.
        weekCycle(anchor, firstWeekday = Weekday.monday).cycleWeek(on = d("2026-10-04")) shouldBe 2
        weekCycle(anchor, firstWeekday = Weekday.sunday).cycleWeek(on = d("2026-10-04")) shouldBe 1
    }

    @Test fun weekCycleLabelsAndJumping() {
        val rotation = weekCycle(WeekCycleAnchor.IsoWeekParity(policy = ISOWeekParityPolicy.strict, offset = 0), labels = listOf("A", "B"))
        rotation.labelForCycleWeek(1) shouldBe "A"
        rotation.labelForCycleWeek(2) shouldBe "B"
        rotation.labelForCycleWeek(3) shouldBe null
        rotation.startOfWeek(withCycleWeek = 2, onOrAfter = d("2026-10-07")) shouldBe d("2026-10-12") // W41 odd → W42
        rotation.startOfWeek(withCycleWeek = 1, onOrAfter = d("2026-10-07")) shouldBe d("2026-10-05")
        rotation.startOfWeek(withCycleWeek = 3, onOrAfter = d("2026-10-07")) shouldBe null
        // Across the strict W53 → W01 repeat, week 2 is two weeks away.
        rotation.startOfWeek(withCycleWeek = 2, onOrAfter = d("2026-12-28")) shouldBe d("2027-01-11")
        dayCycle().startOfWeek(withCycleWeek = 1, onOrAfter = d("2026-10-07")) shouldBe null
        RotationResolver(scheme = RotationScheme.None, firstWeekday = Weekday.monday).cycleWeek(on = d("2026-10-07")) shouldBe null
        rotation.dayKey(on = d("2026-10-07")) shouldBe DayKey.Weekday(Weekday.wednesday)
        rotation.label(DayKey.Weekday(Weekday.wednesday), cycleWeek = 2) shouldBe "B"
    }

    // MARK: Day cycles

    @Test fun dayCycleCountsSchoolDaysOnly() {
        val rotation = dayCycle()
        val expected: List<Pair<String, Int?>> = listOf(
            Pair("2026-09-01", 1), Pair("2026-09-02", 2), Pair("2026-09-03", 3), Pair("2026-09-04", 4), Pair("2026-09-05", null),
            Pair("2026-09-06", null), Pair("2026-09-07", 5), Pair("2026-09-08", 6), Pair("2026-09-09", 1),
            Pair("2026-08-31", 6), Pair("2026-08-28", 5), Pair("2026-08-24", 1), Pair("2026-08-21", 6))
        for ((date, index) in expected) {
            expect(rotation.cycleDay(on = d(date)) == index, "${date}")
        }
        rotation.dayKey(on = d("2026-09-09")) shouldBe DayKey.CycleDay(1)
        rotation.dayKey(on = d("2026-09-05")) shouldBe null
        rotation.cycleWeek(on = d("2026-09-09")) shouldBe null
    }

    @Test fun anchorOnANonSchoolDayBelongsToTheNextSchoolDay() {
        val rotation = dayCycle(length = 4, anchor = "2026-09-05", index = 3) // a Saturday
        rotation.cycleDay(on = d("2026-09-07")) shouldBe 3
        rotation.cycleDay(on = d("2026-09-08")) shouldBe 4
        rotation.cycleDay(on = d("2026-09-04")) shouldBe 2
        rotation.cycleDay(on = d("2026-09-05")) shouldBe null
    }

    @Test fun breaksPauseTheCycleOnlyWhenConfigured() {
        val autumn = LocalDateRange(start = d("2026-10-26"), end = d("2026-10-30"))
        val skipping = dayCycle(length = 2, skipsBreaks = true, breaks = listOf(autumn))
        val running = dayCycle(length = 2, skipsBreaks = false, breaks = listOf(autumn))
        val friday = d("2026-10-23")
        val monday = d("2026-11-02")
        skipping.cycleDay(on = d("2026-10-27")) shouldBe null
        expect(running.cycleDay(on = d("2026-10-27")) != null)
        // Five break days are skipped (odd): with skipping the cycle continues from Friday; running flips it.
        val afterSkipping = skipping.cycleDay(on = monday)!!
        val afterRunning = running.cycleDay(on = monday)!!
        afterSkipping shouldBe skipping.cycleDay(on = friday)!! % 2 + 1
        afterRunning shouldBe skipping.cycleDay(on = friday)!! // 6 steps later with length 2
        skipping.countedDays(from = friday, through = monday) shouldBe 2
        running.countedDays(from = friday, through = monday) shouldBe 7
        skipping.pausingRanges shouldBe listOf(autumn)
        expect(running.pausingRanges.isEmpty())
    }

    @Test fun overlappingBreaksAreMerged() {
        val ranges = listOf(LocalDateRange(start = d("2026-12-21"), end = d("2027-01-03")),
                      LocalDateRange(start = d("2026-12-28"), end = d("2027-01-08")),
                      LocalDateRange(start = d("2027-01-09"), end = d("2027-01-10")), // adjacent
                      LocalDateRange(start = d("2027-02-10"), end = d("2027-02-01"))) // empty → ignored
        val rotation = dayCycle(breaks = ranges)
        rotation.pausingRanges shouldBe listOf(LocalDateRange(start = d("2026-12-21"), end = d("2027-01-10")))
        val cycle = DayCycle(length = 6, anchorDate = d("2026-09-01"))
        rotation.countedDays(from = d("2026-12-01"), through = d("2027-01-31")) shouldBe ScheduleOracle.countedDays(cycle, breaks = ranges, from = d("2026-12-01"), through = d("2027-01-31"))
    }

    @Test fun labelsAndSearch() {
        val rotation = dayCycle(length = 3, labels = listOf("Red", "Green", "Blue"))
        rotation.labelForCycleDay(2) shouldBe "Green"
        rotation.label(DayKey.CycleDay(3), cycleWeek = null) shouldBe "Blue"
        rotation.label(null, cycleWeek = null) shouldBe null
        rotation.firstDate(withCycleDay = 1, onOrAfter = d("2026-09-02")) shouldBe d("2026-09-04")
        weekCycle(WeekCycleAnchor.IsoWeekParity(policy = ISOWeekParityPolicy.strict, offset = 0)).firstDate(withCycleDay = 1, onOrAfter = d("2026-09-02")) shouldBe null
        RotationResolver(scheme = RotationScheme.None, firstWeekday = Weekday.monday).label(DayKey.Weekday(Weekday.monday), cycleWeek = null) shouldBe null
    }

    @Test fun degenerateParametersNeverTrap() {
        dayCycle(length = 0).cycleDay(on = d("2026-09-01")) shouldBe null
        dayCycle(schoolDays = emptySet()).cycleDay(on = d("2026-09-01")) shouldBe null
        dayCycle(schoolDays = emptySet()).countedDays(from = d("2026-09-01"), through = d("2027-09-01")) shouldBe 0
        dayCycle(index = 99).cycleDay(on = d("2026-09-01")) shouldBe 3 // (99 - 1) mod 6 + 1
        weekCycle(WeekCycleAnchor.ReferenceWeek(date = d("2026-09-01"), cycleWeek = 7)).cycleWeek(on = d("2026-09-01")) shouldBe 1
        weekCycle(WeekCycleAnchor.IsoWeekParity(policy = ISOWeekParityPolicy.strict, offset = 0), length = 0).cycleWeek(on = d("2026-09-01")) shouldBe 1
        dayCycle().countedDays(from = d("2026-09-10"), through = d("2026-09-01")) shouldBe 0
    }

    @Test fun weekdayCountMatchesBruteForce() {
        val rng = TestRNG(seed = 0x2B01)
        repeat(500) {
            val days = ScheduleOracle.randomWeekdays(rng)
            val start = ScheduleOracle.randomDate(rng, from = d("2020-01-01"), days = 4000)
            val end = start.adding(days = rng.nextInt(-3, 800 + 1))
            val brute = LocalDateRange(start, end).days.count { it.weekday in days }
            RotationResolver.weekdayCount(from = start, through = end, days) shouldBe brute
        }
    }
}

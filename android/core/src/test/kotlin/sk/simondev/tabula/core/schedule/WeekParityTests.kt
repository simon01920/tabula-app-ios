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

class WeekParityTests {
    private fun week(year: Int, number: Int): ISOWeek =
        ISOWeek.of(year, week = number)!!

    @Test fun strictMapsOddWeeksToWeekOneAndOffsetSwaps() {
        WeekParity.cycleWeek(week(2026, 41), policy = ISOWeekParityPolicy.strict, offset = 0) shouldBe 1
        WeekParity.cycleWeek(week(2026, 42), policy = ISOWeekParityPolicy.strict, offset = 0) shouldBe 2
        WeekParity.cycleWeek(week(2026, 41), policy = ISOWeekParityPolicy.strict, offset = 1) shouldBe 2
        WeekParity.cycleWeek(week(2026, 42), policy = ISOWeekParityPolicy.strict, offset = 1) shouldBe 1
        WeekParity.cycleWeek(week(2026, 41), policy = ISOWeekParityPolicy.strict, offset = -1) shouldBe 2
        WeekParity.cycleWeek(week(2026, 41), policy = ISOWeekParityPolicy.strict, offset = 3) shouldBe 2
        // Length 3: W01 → 1, W02 → 2, W03 → 3, W04 → 1.
        listOf(1, 2, 3, 4).map { WeekParity.cycleWeek(week(2027, it), policy = ISOWeekParityPolicy.strict, offset = 0, length = 3) } shouldBe listOf(1, 2, 3, 1)
    }

    @Test fun strictRepeatsAWeekAfterA53WeekYear() {
        ISOWeek.weeksInYear(2026) shouldBe 53
        ISOWeek.weeksInYear(2032) shouldBe 53
        for (year in listOf(2026, 2032)) {
            WeekParity.cycleWeek(week(year, 52), policy = ISOWeekParityPolicy.strict, offset = 0) shouldBe 2
            WeekParity.cycleWeek(week(year, 53), policy = ISOWeekParityPolicy.strict, offset = 0) shouldBe 1
            expect(WeekParity.cycleWeek(week(year + 1, 1), policy = ISOWeekParityPolicy.strict, offset = 0) == 1, "W53 and W01 are both odd")
            WeekParity.cycleWeek(week(year + 1, 2), policy = ISOWeekParityPolicy.strict, offset = 0) shouldBe 2
        }
    }

    @Test fun continuousAlternatesAcrossA53WeekNewYear() {
        // School year 2026/27 starts in 2026-W36 (1 Sep 2026 is a Tuesday); 2032/33 in 2032-W36.
        WeekParity.schoolYearStartWeek(week(2027, 1)) shouldBe week(2026, 36)
        WeekParity.schoolYearStartWeek(week(2033, 1)) shouldBe week(2032, 36)
        for (year in listOf(2026, 2032)) {
            val sequence = listOf(week(year, 52), week(year, 53), week(year + 1, 1), week(year + 1, 2), week(year + 1, 3))
                .map { WeekParity.cycleWeek(it, policy = ISOWeekParityPolicy.continuous, offset = 0) }
            expect(sequence == listOf(2, 1, 2, 1, 2), "${year}: ${sequence}")
            // From W01 to the summer, continuous is the opposite of strict.
            for (number in 1..30) {
                val w = week(year + 1, number)
                expect(WeekParity.cycleWeek(w, policy = ISOWeekParityPolicy.continuous, offset = 0)
                        != WeekParity.cycleWeek(w, policy = ISOWeekParityPolicy.strict, offset = 0))
            }
        }
    }

    @Test fun continuousEqualsStrictWhenTheSchoolYearHasNo53rdWeek() {
        // School year 2027/28: ISO 2027 has 52 weeks → identical for length 2 over the whole school year.
        val start = WeekParity.schoolYearStartWeek(week(2027, 40))!!
        start shouldBe week(2027, 35) // 1 Sep 2027 is a Wednesday
        var current = start
        val nextStart = week(2028, 35) // 1 Sep 2028 is a Friday → 2028-W35
        WeekParity.schoolYearStartWeek(nextStart) shouldBe nextStart
        while (current < nextStart) {
            expect(WeekParity.cycleWeek(current, policy = ISOWeekParityPolicy.continuous, offset = 0)
                    == WeekParity.cycleWeek(current, policy = ISOWeekParityPolicy.strict, offset = 0), "${current}")
            current = current.adding(weeks = 1)
        }
    }

    @Test fun continuousReanchorsAtTheSchoolYearStart() {
        // The re-anchoring repeats a cycle week in the summer: 2027-W34 (old year) and 2027-W35 (new year).
        WeekParity.schoolYearStartWeek(week(2027, 34)) shouldBe week(2026, 36)
        WeekParity.schoolYearStartWeek(week(2027, 35)) shouldBe week(2027, 35)
        WeekParity.cycleWeek(week(2027, 34), policy = ISOWeekParityPolicy.continuous, offset = 0) shouldBe 1
        WeekParity.cycleWeek(week(2027, 35), policy = ISOWeekParityPolicy.continuous, offset = 0) shouldBe 1
        // The week containing 1 September belongs to the new school year even if it starts in August.
        WeekParity.schoolYearStartWeek(LocalDate.of(2026, month = 8, day = 31)!!.isoWeek) shouldBe week(2026, 36)
        WeekParity.schoolYearStartWeek(LocalDate.of(2026, month = 8, day = 30)!!.isoWeek) shouldBe week(2025, 36)
    }

    @Test fun continuousNeverRepeatsInsideASchoolYearForAnyLength() {
        var failures = FailureBudget()
        for (length in 2..6) {
            var current = week(2019, 30)
            while (current < week(2041, 1)) {
                val next = current.adding(weeks = 1)
                if (WeekParity.schoolYearStartWeek(next) == WeekParity.schoolYearStartWeek(current)) {
                    val a = WeekParity.cycleWeek(current, policy = ISOWeekParityPolicy.continuous, offset = 2, length = length)
                    val b = WeekParity.cycleWeek(next, policy = ISOWeekParityPolicy.continuous, offset = 2, length = length)
                    if (b != a % length + 1) { failures.record("length ${length}: ${current} → ${next}: ${a} → ${b}") }
                }
                current = next
            }
        }
        failures.verify()
    }

    @Test fun representativeWeekUsesTheMiddleOfTheUsersWeek() {
        val sunday = Fixture.date("2026-10-04")
        sunday.isoWeek shouldBe week(2026, 40)
        WeekParity.representativeISOWeek(containing = sunday, firstWeekday = Weekday.monday) shouldBe week(2026, 40)
        WeekParity.representativeISOWeek(containing = sunday, firstWeekday = Weekday.sunday) shouldBe week(2026, 41)
        WeekParity.representativeISOWeek(containing = Fixture.date("2026-10-03"), firstWeekday = Weekday.saturday) shouldBe week(2026, 41)
        // Monday start: identical to the date's own ISO week, every day of several years.
        for (date in LocalDateRange(start = Fixture.date("2025-12-01"), end = Fixture.date("2028-01-31")).days) {
            WeekParity.representativeISOWeek(containing = date, firstWeekday = Weekday.monday) shouldBe date.isoWeek
        }
    }

    @Test fun defaultPolicyIsStrictAndLengthIsClamped() {
        for (profile in listOf(UserProfile.elementary, UserProfile.secondary, UserProfile.university, UserProfile.other)) {
            WeekParity.defaultPolicy(profile, regionCode = "SK") shouldBe ISOWeekParityPolicy.strict
            WeekParity.defaultPolicy(profile, regionCode = null) shouldBe ISOWeekParityPolicy.strict
        }
        WeekParity.cycleWeek(week(2026, 41), policy = ISOWeekParityPolicy.strict, offset = 0, length = 0) shouldBe 1
        WeekParity.cycleWeek(week(1, 5), policy = ISOWeekParityPolicy.continuous, offset = 0) shouldBe 1 // no previous school year
    }
}

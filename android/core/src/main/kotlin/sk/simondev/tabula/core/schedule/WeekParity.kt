package sk.simondev.tabula.core.schedule

import sk.simondev.tabula.core.calendar.ISOWeek
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.ISOWeekParityPolicy
import sk.simondev.tabula.core.model.UserProfile

object WeekParity {
    @Suppress("UNUSED_PARAMETER")
    fun defaultPolicy(profile: UserProfile, regionCode: String?): ISOWeekParityPolicy = ISOWeekParityPolicy.strict

    fun cycleWeek(week: ISOWeek, policy: ISOWeekParityPolicy, offset: Int, length: Int = 2): Int {
        val cycleLength = maxOf(1, length)
        // An unknown policy (newer app version) is applied as `strict` (`ISOWeekParityPolicy.effective`).
        val start = if (policy.effective == ISOWeekParityPolicy.continuous) schoolYearStartWeek(week) else null
        val index = if (start != null) start.week - 1 + start.monday.days(week.monday) / 7
        else week.week - 1 // strict; also `continuous` before year 1 (no previous school year)
        // `offset` is persisted data: reduce it first so that a hostile value cannot overflow the sum.
        return Math.floorMod(index + Math.floorMod(offset, cycleLength), cycleLength) + 1
    }

    fun schoolYearStartWeek(week: ISOWeek): ISOWeek? {
        val year = week.monday.year
        LocalDate.of(year, 9, 1)?.isoWeek?.let { if (it <= week) return it }
        return LocalDate.of(year - 1, 9, 1)?.isoWeek
    }

    fun representativeISOWeek(containing: LocalDate, firstWeekday: Weekday): ISOWeek {
        val offsetInWeek = Math.floorMod(containing.weekday.rawValue - firstWeekday.rawValue, 7)
        return containing.adding(days = 3 - offsetInWeek).isoWeek
    }
}

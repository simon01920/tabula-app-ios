package sk.simondev.tabula.core.schedule

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*

/**
 * Seeded property tests over ten years (2026-01-01 … 2035-12-31, which includes the 53-week ISO years 2026 and 2032).
 * Every failure message names the seed so a run can be reproduced.
 */
class SchedulePropertyTests {
    private val start = Fixture.date("2026-01-01")
    private val end = Fixture.date("2035-12-31")
    private val tenYears = LocalDateRange(start, end)
    private val totalDays = start.days(end) + 1

    private fun randomDate(rng: TestRNG) = ScheduleOracle.randomDate(rng, start, totalDays)

    private fun randomRotation(rng: TestRNG): RotationScheme = when (rng.nextInt(3)) {
        0 -> RotationScheme.None
        1 -> {
            val length = rng.nextInt(2, 7)
            val anchor = if (rng.nextBoolean()) {
                WeekCycleAnchor.IsoWeekParity(
                    if (rng.nextBoolean()) ISOWeekParityPolicy.strict else ISOWeekParityPolicy.continuous, rng.nextInt(-3, 4),
                )
            } else {
                WeekCycleAnchor.ReferenceWeek(randomDate(rng), rng.nextInt(1, length + 1))
            }
            RotationScheme.WeekCycle(WeekCycle(length, anchor))
        }
        else -> RotationScheme.DayCycle(DayCycle(
            rng.nextInt(2, 11), randomDate(rng), rng.nextInt(1, 11), ScheduleOracle.randomWeekdays(rng), rng.nextBoolean(),
        ))
    }

    private fun randomWorld(rng: TestRNG, breaks: Int): ScheduleWorld {
        val world = ScheduleWorld(randomRotation(rng), ScheduleOracle.randomWeekdays(rng), firstWeekday = Weekday.entries.random(rng))
        for (range in ScheduleOracle.randomBreaks(rng, breaks, start, totalDays)) world.holiday(range.start.isoString, range.end.isoString)
        return world
    }

    @Test fun everySchoolDayGetsExactlyOneDayKey() {
        for (seed in listOf<Long>(0xA1, 0xB2, 0xC3, 0xD4, 0xE5, 0xF6)) {
            val world = randomWorld(TestRNG(seed), breaks = 12)
            val resolver = world.resolver
            val breaks = world.breaks.map { it.range }
            val rotation = world.timetable.rotation
            val failures = FailureBudget()
            for (date in tenYears.days) {
                val day = resolver.day(date)
                val runs = date.weekday in world.timetable.enabledDays && breaks.none { date in it }
                val expectedKey = when (rotation) {
                    RotationScheme.None, is RotationScheme.WeekCycle -> if (runs) DayKey.Weekday(date.weekday) else null
                    is RotationScheme.DayCycle -> {
                        val index = resolver.rotation.cycleDay(date)
                        val counted = ScheduleOracle.advances(rotation.cycle, breaks, date)
                        if (runs && counted && index !in 1..rotation.cycle.length) failures.record("seed $seed $date: cycle day $index out of range")
                        if (runs && counted) DayKey.CycleDay(index!!) else null
                    }
                }
                if (day.dayKey != expectedKey || day.isSchoolDay != (expectedKey != null)) {
                    failures.record("seed $seed $date: key ${day.dayKey} expected $expectedKey")
                }
                if (rotation is RotationScheme.WeekCycle && day.cycleWeek !in 1..rotation.cycle.length) {
                    failures.record("seed $seed $date: cycle week ${day.cycleWeek}")
                }
            }
            failures.verify()
        }
    }

    @Test fun dayCyclesAdvanceByOnePerSchoolDay() {
        for (seed in 1L..8L) {
            val rng = TestRNG(seed)
            val cycle = DayCycle(
                rng.nextInt(2, 11), randomDate(rng), rng.nextInt(1, 11), ScheduleOracle.randomWeekdays(rng), skipsBreaks = seed % 2 == 1L,
            )
            val breaks = ScheduleOracle.randomBreaks(rng, 15, start, totalDays)
            val rotation = RotationResolver(RotationScheme.DayCycle(cycle), Weekday.monday, breaks)
            val failures = FailureBudget()
            var previous: Int? = null
            var anchorSeen = false
            for (date in tenYears.days) {
                val index = rotation.cycleDay(date)
                val counted = ScheduleOracle.advances(cycle, breaks, date)
                if (counted != (index != null)) failures.record("seed $seed $date: counted $counted index $index")
                if (index == null) continue
                if (previous != null && index != previous % cycle.length + 1) failures.record("seed $seed $date: $previous → $index")
                if (!anchorSeen && date >= cycle.anchorDate) {
                    anchorSeen = true
                    if (index != (cycle.anchorIndex - 1) % cycle.length + 1) failures.record("seed $seed: anchor day $date is $index")
                }
                previous = index
            }
            // Closed-form counting equals day-by-day counting on random ranges, in both directions.
            repeat(200) {
                val a = randomDate(rng)
                val b = a.adding(days = rng.nextInt(-30, 901))
                rotation.countedDays(a, b) shouldBe ScheduleOracle.countedDays(cycle, breaks, a, b)
            }
            failures.verify()
        }
    }

    @Test fun weekCyclesAdvanceOncePerWeek() {
        for (firstWeekday in listOf(Weekday.monday, Weekday.sunday, Weekday.saturday)) {
            val rng = TestRNG(firstWeekday.rawValue.toLong())
            val failures = FailureBudget()
            for (length in 2..6) {
                fun rotation(anchor: WeekCycleAnchor) = RotationResolver(RotationScheme.WeekCycle(WeekCycle(length, anchor)), firstWeekday)
                val reference = rotation(WeekCycleAnchor.ReferenceWeek(randomDate(rng), rng.nextInt(1, length + 1)))
                val strict = rotation(WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.strict, 1))
                val continuous = rotation(WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.continuous, 0))
                var weekStart = reference.startOfWeek(start)
                while (weekStart < end) {
                    val next = weekStart.adding(days = 7)
                    for (rotation in listOf(reference, strict, continuous)) {
                        val days = (0 until 7).map { rotation.cycleWeek(weekStart.adding(days = it)) }.toSet()
                        if (days.size != 1) failures.record("$firstWeekday $weekStart: mixed weeks $days")
                    }
                    fun advances(rotation: RotationResolver) = rotation.cycleWeek(next)!! == rotation.cycleWeek(weekStart)!! % length + 1
                    if (!advances(reference)) failures.record("reference $length $weekStart")
                    val representative = WeekParity.representativeISOWeek(next, firstWeekday)
                    if (representative.week != 1 && !advances(strict)) failures.record("strict $length $weekStart")
                    val previousRepresentative = WeekParity.representativeISOWeek(weekStart, firstWeekday)
                    if (WeekParity.schoolYearStartWeek(representative) == WeekParity.schoolYearStartWeek(previousRepresentative) && !advances(continuous)) {
                        failures.record("continuous $length $weekStart")
                    }
                    weekStart = next
                }
            }
            failures.verify()
        }
    }

    @Test fun lessonsAppearExactlyWhenRotationValidityAndBreaksAllow() {
        for (seed in listOf<Long>(0x51, 0x52, 0x53)) {
            val rng = TestRNG(seed)
            val world = randomWorld(rng, breaks = 8)
            // Guarantees real lessons whatever the random rotation.
            world.timetable = world.timetable.copy(enabledDays = Weekday.entries.toSet())
            val termIDs = List(4) {
                val first = randomDate(rng)
                world.term(first.isoString, first.adding(days = rng.nextInt(30, 301)).isoString)
            }
            world.terms[3] = world.terms[3].let { it.copy(meta = it.meta.copy(isDeleted = true)) }
            val rotation = world.timetable.rotation
            val cycleLength = (rotation as? RotationScheme.WeekCycle)?.cycle?.length ?: 1
            val dayKeys: List<DayKey> =
                if (rotation is RotationScheme.DayCycle) (1..rotation.cycle.length).map(DayKey::CycleDay) else Weekday.entries.map(DayKey::Weekday)
            repeat(30) {
                val validity = when (rng.nextInt(3)) {
                    0 -> LessonValidity.Always
                    1 -> randomDate(rng).let { LessonValidity.Range(LocalDateRange(it, it.adding(days = rng.nextInt(-10, 401)))) }
                    else -> LessonValidity.Terms(termIDs.filter { rng.nextBoolean() }.toSet())
                }
                val weeks = if (rng.nextBoolean()) null else (1..cycleLength).filter { rng.nextBoolean() }.toSet()
                val startMinute = rng.nextInt(420, 1001)
                val slot = if (rng.nextBoolean()) {
                    LessonSlot.Time(LocalTime.of(startMinute)!!, LocalTime.of(startMinute + rng.nextInt(30, 121))!!)
                } else {
                    LessonSlot.Period(world.p[rng.nextInt(6)], rng.nextInt(1, 3))
                }
                world.lesson(listOf(world.math, world.physics, world.english).random(rng), dayKeys.random(rng), slot, weeks, validity)
            }
            val resolver = world.resolver
            val liveTerms = world.terms.filter { !it.isDeleted }
            fun valid(validity: LessonValidity, date: LocalDate): Boolean = when (validity) {
                LessonValidity.Always -> true
                is LessonValidity.Range -> date in validity.range
                is LessonValidity.Terms -> liveTerms.any { it.id in validity.termIDs && date in it.range }
                is LessonValidity.Unknown -> false
            }
            val failures = FailureBudget()
            var seen = 0
            for (date in tenYears.days) {
                val day = resolver.day(date)
                val expected = world.lessons.filter { lesson ->
                    val weeks = lesson.occurrence.cycleWeeks
                    lesson.occurrence.day == day.dayKey && valid(lesson.validity, date) &&
                        (rotation !is RotationScheme.WeekCycle || weeks == null || day.cycleWeek in weeks)
                }.map { it.id }.toSet()
                val actual = day.entries.mapNotNull { (it.source as? ResolvedLesson.Source.Lesson)?.id }.toSet()
                seen += actual.size
                if (actual != expected) failures.record("seed $seed $date: ${actual.size} entries, expected ${expected.size}")
                for (entry in day.entries) {
                    val id = (entry.source as ResolvedLesson.Source.Lesson).id
                    if (!valid(world.lessons.first { it.id == id }.validity, date)) failures.record("seed $seed $date: lesson outside validity")
                    if (entry.start != world.context.date(date, entry.startTime) || entry.id != OccurrenceID.lesson(id, on = date)) {
                        failures.record("seed $seed $date: instant or ID mismatch")
                    }
                }
                if (day.entries != day.entries.sortedWith(ScheduleResolver.wallClockOrder)) failures.record("seed $seed $date: unsorted")
            }
            expect(seen > 1000, "the random timetable must produce real lessons ($seen)")
            failures.verify()
        }
    }

    @Test fun overrideOrderInTheDatabaseDoesNotMatter() {
        for (seed in listOf<Long>(0x77, 0x78)) {
            val rng = TestRNG(seed)
            val world = ScheduleWorld(RotationScheme.WeekCycle(WeekCycle(2, WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.strict, 0))))
            val subjects = listOf(world.math, world.physics, world.english)
            val lessonIDs = Weekday.workweek.sorted().flatMap { weekday ->
                (1..4).map { period -> world.lesson(subjects[period % 3], weekday, period, weeks = if (period == 4) setOf(2) else null) }
            }
            val october = (0 until 31).map { Fixture.date("2026-10-01").adding(days = it) }
            for (index in 0 until 120) {
                val lesson = lessonIDs.random(rng)
                val change = when (rng.nextInt(7)) {
                    0 -> OverrideChange.CancelLesson(lesson)
                    1 -> OverrideChange.ModifyLesson(lesson, LessonPatch(room = "R$index", teacher = if (rng.nextBoolean()) "" else null))
                    2 -> OverrideChange.AddLesson(OneOffLesson(world.physics, LessonSlot.Period(world.p[rng.nextInt(6)], 1)))
                    3 -> OverrideChange.CancelDay()
                    4 -> OverrideChange.UseBellSchedule(if (rng.nextBoolean()) world.shortID else world.normalID)
                    5 -> OverrideChange.FollowDay(DayKey.Weekday(Weekday.workweek.random(rng)), if (rng.nextBoolean()) 2 else null)
                    else -> OverrideChange.ModifyLesson(lesson, LessonPatch(slot = LessonSlot.Period(world.p[5], 1)))
                }
                world.override(october.random(rng).isoString, change, updatedAt = ScheduleWorld.baseMillis + rng.nextInt(5) * 1000L)
            }
            val a = october.map(world.resolver::resolution)
            world.overrides.shuffle(rng)
            world.lessons.shuffle(rng)
            october.map(world.resolver::resolution) shouldBe a
            expect(a.any { it.warnings.isNotEmpty() } && a.any { r -> r.schedule.entries.any { it.status == ResolvedLesson.Status.modified } })
            for (resolution in a) {
                val ids = resolution.schedule.entries.map { it.id }
                expect(ids.toSet().size == ids.size, "occurrence IDs are unique per day")
            }
        }
    }
}

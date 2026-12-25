package sk.simondev.tabula.core.schedule

import java.time.Duration
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Fixture
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.shouldBe

/** Performance sanity. The Swift debug budget of 5 s: tests run in parallel on a loaded machine. */
class SchedulePerformanceTests {
    private val budget = Duration.ofSeconds(5)

    private fun fortyLessonWorld(rotation: RotationScheme): ScheduleWorld {
        val world = ScheduleWorld(rotation)
        val subjects = listOf(world.math, world.physics, world.english)
        for (weekday in Weekday.workweek.sorted()) {
            for (period in 1..6) {
                world.lesson(subjects[(period + weekday.rawValue) % 3], weekday, period, weeks = if (period == 6) setOf(2) else null)
            }
            world.lesson(world.math, DayKey.Weekday(weekday), LessonSlot.Time(Fixture.time("14:30"), Fixture.time("15:15")))
            world.lesson(world.physics, DayKey.Weekday(weekday), LessonSlot.Time(Fixture.time("15:30"), Fixture.time("16:15")))
        }
        // Day-cycle variant: give lessons cycle-day keys instead.
        if (rotation is RotationScheme.DayCycle) {
            for ((index, lesson) in world.lessons.toList().withIndex()) {
                world.lessons[index] = lesson.copy(occurrence = LessonOccurrenceRule(DayKey.CycleDay(index % rotation.cycle.length + 1)))
            }
        }
        val start = Fixture.date("2026-09-01")
        repeat(30) { // 30 breaks over five years
            world.holiday(start.adding(61 * it + 50).isoString, start.adding(61 * it + 56).isoString)
        }
        for (offset in 3 until 1800 step 37) { // ~50 overrides
            world.override(start.adding(offset).isoString, OverrideChange.UseBellSchedule(world.shortID))
        }
        return world
    }

    private fun <T> measured(name: String, body: () -> T): T {
        val start = System.nanoTime()
        val result = body()
        val duration = Duration.ofNanos(System.nanoTime() - start)
        println("[perf] $name: $result in ${duration.toMillis()} ms")
        expect(duration < budget)
        return result
    }

    private fun fiveYears(world: ScheduleWorld): Int =
        world.resolver.days(LocalDateRange(Fixture.date("2026-09-01"), Fixture.date("2031-08-31"))).sumOf { it.entries.size }

    @Test fun fiveYearsOfAFortyLessonWeekCycleTimetable() {
        val world = fortyLessonWorld(
            RotationScheme.WeekCycle(WeekCycle(2, WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.continuous, 0))),
        )
        world.lessons.size shouldBe 40
        expect(measured("week cycle, 1826 days") { fiveYears(world) } > 7_000) // 40 lessons per week ≈ 8 per school day, minus breaks
    }

    @Test fun fiveYearsOfAFortyLessonDayCycleTimetable() {
        val world = fortyLessonWorld(RotationScheme.DayCycle(DayCycle(6, Fixture.date("2026-09-01"))))
        expect(measured("day cycle (30 breaks), 1826 days") { fiveYears(world) } > 6_000)
    }

    @Test fun widgetQueriesAreCheap() {
        val world = fortyLessonWorld(RotationScheme.None)
        val resolver = world.resolver
        val now = world.instant("2026-10-06", "10:10")
        expect(measured("100 × nowAndNext + 14-day occurrences") {
            (0 until 100).count { resolver.nowAndNext(now.plusSeconds(it * 600L)).current != null } +
                resolver.occurrences(DateInterval(now, now.plusSeconds(14 * 86_400))).size
        } > 0)
    }
}

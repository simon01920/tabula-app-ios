package sk.simondev.tabula.core.schedule

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.SequentialIDGenerator
import sk.simondev.tabula.core.support.next

/** Overrides sorted once and `DayResolution.reasons`: identical to a per-date sort and a linear search. */
class ScheduleResolverPhase10Tests {
    private val dates = (5..9).map { Fixture.date("2026-10-0$it") }

    /**
     * A week with three lessons and 4…24 random overrides of every kind; `updatedAt` takes only three values,
     * so ties are decided by the ID, and one override is a tombstone.
     */
    private fun randomWorld(rng: TestRNG): ScheduleWorld {
        val world = ScheduleWorld()
        val targets = listOf(
            world.lesson(world.math, Weekday.monday, period = 1), world.lesson(world.english, Weekday.tuesday, period = 2),
            world.lesson(world.physics, Weekday.wednesday, period = 3), world.lesson(world.math, Weekday.friday, period = 2),
        )
        for (index in 0 until rng.nextInt(4, 25)) {
            val date = dates.random(rng)
            val millis = ScheduleWorld.baseMillis + rng.nextInt(3)
            val target = targets.random(rng)
            val change = when (rng.nextInt(6)) {
                0 -> OverrideChange.FollowDay(DayKey.Weekday(Weekday.workweek.random(rng)))
                1 -> OverrideChange.UseBellSchedule(if (rng.nextBoolean()) world.normalID else world.shortID)
                2 -> OverrideChange.CancelDay()
                3 -> OverrideChange.CancelLesson(target)
                4 -> OverrideChange.ModifyLesson(target, LessonPatch(room = "R${index % 3}"))
                else -> OverrideChange.AddLesson(OneOffLesson(world.physics, LessonSlot.Period(world.p[index % 6], 1)))
            }
            world.override(date.isoString, change, updatedAt = millis)
        }
        world.overrides += ScheduleOverride(
            world.ids.next(), ScheduleWorld.meta().copy(isDeleted = true), world.timetable.id, dates[0], OverrideChange.CancelDay(),
        )
        return world
    }

    @Test fun overridesAreSortedOnceInPrecedenceOrder() {
        val rng = TestRNG(0xC8)
        repeat(60) {
            val world = randomWorld(rng)
            val resolver = world.resolver
            for (date in dates) {
                val live = world.overrides.filter { !it.isDeleted && it.timetableID == world.timetable.id && it.date == date }
                val expected = live.sortedWith(compareBy({ it.meta.updatedAt }, { it.id }))
                resolver.overridesByDate[date].orEmpty().map { it.id } shouldBe expected.map { it.id }
            }
        }
    }

    @Test fun resolutionsDoNotDependOnInputOrder() {
        val rng = TestRNG(0xC80)
        repeat(40) {
            val world = randomWorld(rng)
            val before = dates.map(world.resolver::resolution)
            world.overrides.shuffle(rng)
            dates.map(world.resolver::resolution) shouldBe before
        }
    }

    @Test fun reasonsLookupEqualsLinearSearch() {
        val rng = TestRNG(0xC5)
        var withReasons = 0
        repeat(60) {
            val world = randomWorld(rng)
            for (date in dates) {
                val resolution = world.resolver.resolution(date)
                val ids = resolution.schedule.entries.map { it.id } + resolution.changes.map { it.occurrenceID } +
                    OccurrenceID.lesson(world.lessons[0].id, on = date.adding(days = 30))
                for (id in ids) {
                    resolution.reasons(id) shouldBe (resolution.changes.firstOrNull { it.occurrenceID == id }?.reasons ?: emptyList())
                    if (resolution.reasons(id).isNotEmpty()) withReasons += 1
                }
            }
        }
        expect(withReasons > 0)
    }

    @Test fun reasonsIndexFollowsMutationsAndKeepsTheFirstRecord() {
        val world = ScheduleWorld()
        val date = dates[0]
        val ids = SequentialIDGenerator(namespace = 0xC5)
        val a = OccurrenceID.lesson(ids.next(), on = date)
        val b = OccurrenceID.lesson(ids.next(), on = date)
        fun changes(id: OccurrenceID, reason: ModificationReason) = OccurrenceChanges.of(id, listOf(reason))
        var resolution = DayResolution(
            world.day(date.isoString), changes = listOf(changes(a, ModificationReason.roomChanged), changes(a, ModificationReason.timeChanged)),
        )
        resolution.reasons(a) shouldBe listOf(ModificationReason.roomChanged)
        resolution.reasons(b) shouldBe emptyList()
        resolution = resolution.copy(changes = resolution.changes + changes(b, ModificationReason.teacherChanged))
        resolution.reasons(b) shouldBe listOf(ModificationReason.teacherChanged)
        resolution = resolution.copy(changes = resolution.changes.with(0) { changes(a, ModificationReason.notesChanged) })
        resolution.reasons(a) shouldBe listOf(ModificationReason.notesChanged)
        resolution = resolution.copy(changes = emptyList())
        resolution.reasons(a) shouldBe emptyList()
        resolution.reasons(b) shouldBe emptyList()
        // Equality, hashing and coding.
        val original = DayResolution(
            world.day(date.isoString), DayKey.Weekday(Weekday.monday), changes = listOf(changes(a, ModificationReason.roomChanged)),
        )
        val rebuilt = DayResolution(world.day(date.isoString), DayKey.Weekday(Weekday.monday)).copy(changes = original.changes)
        rebuilt shouldBe original
        rebuilt.hashCode() shouldBe original.hashCode()
        val decoded = Fixture.roundTrip(DayResolution, original)
        decoded shouldBe original
        decoded.reasons(a) shouldBe listOf(ModificationReason.roomChanged)
        val json = Fixture.json(original)
        expect("reasonsByOccurrence" !in json && "\"changes\"" in json && "\"naturalDayKey\"" in json)
        expect("\"followDayOverrideID\"" !in json, "null optionals stay absent")
    }
}

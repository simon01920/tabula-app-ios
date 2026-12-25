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

/** Orchestrator decisions 1 and 2: period lookup by ID, ordinal fallback, omission with a warning; span counts */
/** lesson periods only and includes inner breaks. */
class PeriodMappingTests {
    private fun d(string: String) = Fixture.date(string)

    @Test fun aVariantWithOtherIDsMapsByLessonOrdinal() {
        val world = ScheduleWorld()
        val lesson = world.lesson(world.math, Weekday.tuesday, period = 2)
        val v: List<EntityID<Period>> = (0 until 4).map { _ -> world.ids.next() }
        val variant = world.bellSchedule(listOf(
            world.period(v[0], "07:30", "08:00"), world.period(world.ids.next(), "08:00", "08:05", kind = PeriodKind.breakTime),
            world.period(v[1], "08:05", "08:35"), world.period(v[2], "08:40", "09:10"), world.period(v[3], "09:15", "09:45")))
        world.override("2026-10-06", OverrideChange.UseBellSchedule(variant))
        val resolution = world.resolution("2026-10-06")
        val entry = resolution.schedule.entries[0]
        "${entry.startTime}-${entry.endTime}" shouldBe "08:05-08:35"
        entry.periodID shouldBe v[1]
        entry.periodNumber shouldBe 2
        entry.status shouldBe ResolvedLesson.Status.modified
        resolution.reasons(entry.id) shouldBe listOf(ModificationReason.timeChanged)
        resolution.warnings shouldBe listOf(ResolutionWarning(kind = ResolutionWarning.Kind.periodMappedByOrdinal, date = d("2026-10-06"),
                                                          occurrenceID = OccurrenceID.lesson(lesson, on = d("2026-10-06")), lessonID = lesson,
                                                          periodID = world.p[1]))
        expect(resolution.schedule.conflicts.isEmpty())
    }

    @Test fun aShorterVariantOmitsOrTruncates() {
        val world = ScheduleWorld()
        val late = world.lesson(world.math, Weekday.tuesday, period = 5)
        val long = world.lesson(world.physics, Weekday.tuesday, period = 3, span = 2)
        val variant = world.bellSchedule(listOf(world.period(world.ids.next(), "08:00", "08:40"),
                                          world.period(world.ids.next(), "08:45", "09:25"),
                                          world.period(world.ids.next(), "09:30", "10:10")))
        world.override("2026-10-06", OverrideChange.UseBellSchedule(variant))
        val resolution = world.resolution("2026-10-06")
        val date = d("2026-10-06")
        resolution.schedule.entries.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(long))
        resolution.schedule.scheduleTimes shouldBe listOf("09:30-10:10")
        resolution.schedule.entries[0].periodSpan shouldBe 1
        resolution.schedule.conflicts shouldBe listOf(
            Conflict.of(kind = Conflict.Kind.periodNotInSchedule, date = date, occurrenceIDs = listOf(OccurrenceID.lesson(late, on = date))),
            Conflict.of(kind = Conflict.Kind.spanExceedsSchedule, date = date, occurrenceIDs = listOf(OccurrenceID.lesson(long, on = date))))
        resolution.warnings.map { it.kind }.toSet() shouldBe setOf(ResolutionWarning.Kind.periodNotInSchedule, ResolutionWarning.Kind.periodMappedByOrdinal, ResolutionWarning.Kind.spanExceedsSchedule)
        resolution.warnings.firstOrNull { it.kind == ResolutionWarning.Kind.periodNotInSchedule }?.lessonID shouldBe late
    }

    @Test fun idLookupBeatsTheOrdinal() {
        val world = ScheduleWorld()
        val zero: EntityID<Period> = world.ids.next()
        world.bellSchedules[0] = world.bellSchedules[0].let { it.copy(periods = it.periods + world.period(zero, "07:10", "07:55")) } // zero hour, default schedule only
        val first = world.lesson(world.math, Weekday.tuesday, period = 1)
        val early = world.lesson(world.physics, DayKey.Weekday(Weekday.tuesday), LessonSlot.Period(zero, span = 1))
        world.day("2026-10-06").scheduleTimes shouldBe listOf("07:10-07:55", "08:00-08:45")
        expect(world.day("2026-10-06").entry(first)?.periodNumber == 2, "the zero hour is lesson period 1")
        world.override("2026-10-06", OverrideChange.UseBellSchedule(world.shortID))
        val resolution = world.resolution("2026-10-06")
        // P1 exists in "Short" by ID → its own slot; the zero hour falls back to the first lesson period.
        resolution.schedule.entry(first)?.let { "${it.startTime}" } shouldBe "08:00"
        resolution.schedule.entry(early)?.let { "${it.startTime}" } shouldBe "08:00"
        resolution.warnings.map { it.kind } shouldBe listOf(ResolutionWarning.Kind.periodMappedByOrdinal)
        resolution.warnings[0].lessonID shouldBe early
        resolution.schedule.conflicts.map { it.kind } shouldBe listOf(Conflict.Kind.overlap)
    }

    @Test fun theWeekdaysNaturalScheduleIsAnOrdinalSource() {
        val world = ScheduleWorld()
        val f: List<EntityID<Period>> = (0 until 3).map { _ -> world.ids.next() }
        val fridayOnly = world.bellSchedule(listOf(world.period(f[0], "08:00", "08:40"), world.period(f[1], "08:50", "09:30"),
                                             world.period(f[2], "09:40", "10:20")))
        world.timetable = world.timetable.copy(timeStructure = TimeStructure.BellSchedule(defaultID = world.normalID, perWeekday = mapOf(Weekday.friday to fridayOnly)))
        val lesson = world.lesson(world.math, DayKey.Weekday(Weekday.friday), LessonSlot.Period(f[1], span = 1))
        world.day("2026-10-09").scheduleTimes shouldBe listOf("08:50-09:30")
        world.override("2026-10-09", OverrideChange.UseBellSchedule(world.normalID))
        val resolution = world.resolution("2026-10-09")
        resolution.schedule.scheduleTimes shouldBe listOf("08:55-09:40")
        resolution.schedule.entries[0].periodID shouldBe world.p[1]
        resolution.warnings.map { it.kind } shouldBe listOf(ResolutionWarning.Kind.periodMappedByOrdinal)
        resolution.warnings[0].lessonID shouldBe lesson
    }

    @Test fun spanCountsLessonPeriodsAndIncludesInnerBreaks() {
        val world = ScheduleWorld()
        world.lesson(world.math, Weekday.tuesday, period = 2, span = 2)   // P2 + B2 + P3
        world.lesson(world.physics, Weekday.tuesday, period = 4, span = 3) // P4 + lunch + P5 + P6
        world.lesson(world.english, Weekday.monday, period = 1, span = 0)  // invalid span → one period
        val tuesday = world.day("2026-10-06")
        tuesday.scheduleTimes shouldBe listOf("08:55-10:45", "10:55-14:00")
        tuesday.entries.map { it.periodSpan } shouldBe listOf(2, 3)
        world.day("2026-10-05").scheduleTimes shouldBe listOf("08:00-08:45")
    }

    @Test fun lessonsInNonLessonPeriods() {
        val world = ScheduleWorld()
        val club = world.lesson(world.english, DayKey.Weekday(Weekday.tuesday), LessonSlot.Period(world.lunch, span = 1))
        val long = world.lesson(world.math, DayKey.Weekday(Weekday.wednesday), LessonSlot.Period(world.lunch, span = 2))
        val tuesday = world.day("2026-10-06")
        tuesday.scheduleTimes shouldBe listOf("11:40-12:20")
        tuesday.entry(club)?.periodNumber shouldBe null
        tuesday.entry(club)?.periodID shouldBe world.lunch
        tuesday.entry(club)?.periodSpan shouldBe 1
        world.day("2026-10-07").entry(long)?.let { "${it.startTime}-${it.endTime}" } shouldBe "11:40-13:05"
        // "Short" has no lunch period: no ordinal match → omitted.
        world.override("2026-10-06", OverrideChange.UseBellSchedule(world.shortID))
        val resolution = world.resolution("2026-10-06")
        expect(resolution.schedule.entries.isEmpty())
        resolution.warnings.map { it.kind } shouldBe listOf(ResolutionWarning.Kind.periodNotInSchedule)
    }

    @Test fun slotPlacementUnit() {
        val world = ScheduleWorld()
        val normal = BellScheduleIndex(world.bellSchedules[0])
        val short = BellScheduleIndex(world.bellSchedules[1])
        expect(normal.periods.map { it.start } == normal.periods.map { it.start }.sorted(), "periods are sorted by start")
        normal.lessonPositions.size shouldBe 6
        normal.ordinal(world.lunch)?.first shouldBe PeriodKind.lunch
        normal.ordinal(world.lunch)?.second shouldBe 0
        normal.ordinal(world.p[3])?.first shouldBe PeriodKind.lesson
        normal.ordinal(world.p[3])?.second shouldBe 3
        val placed = (SlotPlacement.place(LessonSlot.Period(world.p[5], span = 1), short, ordinalSources = listOf(normal)) as Placement.Placed).slot
        placed.startTime shouldBe Fixture.time("11:20")
        placed.periodNumber shouldBe 6
        expect(!placed.mappedByOrdinal)
        val failure = SlotPlacement.place(LessonSlot.Period(world.p[0], span = 1), null, ordinalSources = listOf(normal))
        failure shouldBe Placement.Failed(SlotFailure.noBellSchedule)
        val backwards = SlotPlacement.place(LessonSlot.Time(start = Fixture.time("09:00"), end = Fixture.time("09:00")), null, ordinalSources = emptyList())
        backwards shouldBe Placement.Failed(SlotFailure.invalidTimeRange)
        val unknown: EntityID<Period> = EntityID.parse("00000000-0000-4000-8000-0000000000AA")!!
        SlotPlacement.place(LessonSlot.Period(unknown, span = 1), short, ordinalSources = listOf(normal)) shouldBe Placement.Failed(SlotFailure.periodNotInSchedule)
    }
}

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

class ConflictDetectorTests {
    private fun d(string: String) = Fixture.date(string)
    private fun t(string: String) = Fixture.time(string)

    @Test fun overlapsFormConnectedGroupsAndIgnoreCancelled() {
        val world = ScheduleWorld()
        val a = world.lesson(world.math, DayKey.Weekday(Weekday.tuesday), LessonSlot.Time(start = t("08:00"), end = t("09:00")))
        val b = world.lesson(world.physics, DayKey.Weekday(Weekday.tuesday), LessonSlot.Time(start = t("08:30"), end = t("09:30")))
        val c = world.lesson(world.english, DayKey.Weekday(Weekday.tuesday), LessonSlot.Time(start = t("09:15"), end = t("10:00")))
        world.lesson(world.math, DayKey.Weekday(Weekday.tuesday), LessonSlot.Time(start = t("10:00"), end = t("10:45"))) // touches c: no overlap
        val cancelled = world.lesson(world.physics, DayKey.Weekday(Weekday.tuesday), LessonSlot.Time(start = t("07:00"), end = t("12:00")))
        world.override("2026-10-06", OverrideChange.CancelLesson(cancelled))
        val date = d("2026-10-06")
        val day = world.day("2026-10-06")
        val expected = Conflict.of(kind = Conflict.Kind.overlap, date = date, occurrenceIDs = listOf(a, b, c).map { OccurrenceID.lesson(it, on = date) })
        day.conflicts shouldBe listOf(expected)
        day.conflicts[0].message shouldBe LocalizedText(key = "conflict.overlap", args = listOf(LocalizedArgument.Integer(3)))
        ConflictDetector.overlaps(day.entries, date) shouldBe listOf(expected)
        expect(ConflictDetector.overlaps(emptyList(), date).isEmpty())
        // Two separate groups.
        world.lesson(world.math, DayKey.Weekday(Weekday.tuesday), LessonSlot.Time(start = t("10:30"), end = t("11:00")))
        world.day("2026-10-06").conflicts.size shouldBe 2
    }

    @Test fun onlyTheSameCycleWeekConflicts() {
        val world = ScheduleWorld(rotation = RotationScheme.WeekCycle(WeekCycle(length = 2, anchor = WeekCycleAnchor.IsoWeekParity(policy = ISOWeekParityPolicy.strict, offset = 0))))
        val weekA = world.lesson(world.math, Weekday.monday, period = 1, weeks = setOf(1))
        val weekB = world.lesson(world.physics, Weekday.monday, period = 1, weeks = setOf(2))
        expect(world.day("2026-10-05").conflicts.isEmpty())
        expect(world.day("2026-10-12").conflicts.isEmpty())
        expect(ConflictDetector.templateConflicts(world.resolver).isEmpty())
        val every = world.lesson(world.english, Weekday.monday, period = 1)
        val date = d("2026-10-05")
        world.day("2026-10-05").conflicts shouldBe listOf(Conflict.of(kind = Conflict.Kind.overlap, date = date,
                                                               occurrenceIDs = listOf(OccurrenceID.lesson(weekA, on = date), OccurrenceID.lesson(every, on = date))))
        ConflictDetector.templateConflicts(world.resolver) shouldBe listOf(
            TemplateConflict(dayKey = DayKey.Weekday(Weekday.monday), cycleWeek = 1, lessonIDs = listOf(weekA, every)),
            TemplateConflict(dayKey = DayKey.Weekday(Weekday.monday), cycleWeek = 2, lessonIDs = listOf(weekB, every)))
    }

    @Test fun templateConflictsRespectValidityAndBellSchedules() {
        val world = ScheduleWorld()
        val winter = world.term("2026-09-01", "2027-01-31")
        val summer = world.term("2027-02-01", "2027-06-30")
        val gone = world.term("2026-09-01", "2027-06-30")
        world.terms[2] = world.terms[2].copy(meta = world.terms[2].meta.copy(isDeleted = true))
        val w1 = world.lesson(world.math, Weekday.monday, period = 1, validity = LessonValidity.Terms(setOf(winter)))
        world.lesson(world.physics, Weekday.monday, period = 1, validity = LessonValidity.Terms(setOf(summer)))
        world.lesson(world.english, Weekday.monday, period = 1, validity = LessonValidity.Terms(setOf(gone)))
        val r1 = world.lesson(world.math, Weekday.monday, period = 1,
                              validity = LessonValidity.Range(LocalDateRange(start = d("2026-12-01"), end = d("2027-03-01"))))
        // Friday "Short": P1 ends 08:30, so a 08:35 lesson does not overlap it; on Monday it would.
        world.lesson(world.math, Weekday.friday, period = 1)
        world.lesson(world.physics, DayKey.Weekday(Weekday.friday), LessonSlot.Time(start = t("08:35"), end = t("09:00")))
        val tuesdayP1 = world.lesson(world.math, Weekday.tuesday, period = 1)
        val tuesdayLate = world.lesson(world.physics, DayKey.Weekday(Weekday.tuesday), LessonSlot.Time(start = t("08:35"), end = t("09:00")))
        val conflicts = ConflictDetector.templateConflicts(world.resolver)
        expect(conflicts.size == 2, "Monday group + Tuesday pair; the Friday pair fits the short schedule")
        // winter ∩ range and summer ∩ range overlap → all three connected (winter and summer never meet directly);
        // the lesson in a deleted term never runs.
        conflicts[0].dayKey shouldBe DayKey.Weekday(Weekday.monday)
        conflicts[0].cycleWeek shouldBe null
        expect(conflicts[0].lessonIDs.contains(w1))
        expect(conflicts[0].lessonIDs.contains(r1))
        conflicts[0].lessonIDs.size shouldBe 3
        conflicts[1] shouldBe TemplateConflict(dayKey = DayKey.Weekday(Weekday.tuesday), cycleWeek = null, lessonIDs = listOf(tuesdayP1, tuesdayLate))
        expect(!conflicts.any { it.dayKey == DayKey.Weekday(Weekday.friday) })
        conflicts[0].message.key shouldBe "conflict.overlap"
    }

    @Test fun validitiesMeet() {
        val world = ScheduleWorld()
        val winter = world.term("2026-09-01", "2027-01-31")
        val summer = world.term("2027-02-01", "2027-06-30")
        val terms = world.terms.associateBy { it.id }
        val october = LessonValidity.Range(LocalDateRange(start = d("2026-10-01"), end = d("2026-10-31")))
        val empty = LessonValidity.Range(LocalDateRange(start = d("2026-10-31"), end = d("2026-10-01")))
        expect(ConflictDetector.validitiesMeet(LessonValidity.Always, LessonValidity.Always, terms = terms))
        expect(ConflictDetector.validitiesMeet(LessonValidity.Always, october, terms = terms))
        expect(!ConflictDetector.validitiesMeet(LessonValidity.Always, empty, terms = terms))
        expect(ConflictDetector.validitiesMeet(LessonValidity.Terms(setOf(winter)), october, terms = terms))
        expect(!ConflictDetector.validitiesMeet(LessonValidity.Terms(setOf(summer)), october, terms = terms))
        expect(!ConflictDetector.validitiesMeet(LessonValidity.Terms(setOf(winter)), LessonValidity.Terms(setOf(summer)), terms = terms))
        expect(ConflictDetector.validitiesMeet(LessonValidity.Terms(setOf(winter, summer)), LessonValidity.Terms(setOf(summer)), terms = terms))
        expect(!ConflictDetector.validitiesMeet(LessonValidity.Terms(emptySet()), LessonValidity.Always, terms = terms))
    }
}

class LayoutTests {
    private fun d(string: String) = Fixture.date(string)
    private fun t(string: String) = Fixture.time(string)

    /** Mon P1×2 Math, Mon P4 Physics, Tue P3 English, Wed 12:30–13:00 English, Thu 18:00–19:00 Physics, */
    /** Fri P3 Math (short Friday). */
    private fun gridWorld(): Pair<ScheduleWorld, EntityID<Lesson>> {
        val world = ScheduleWorld()
        world.lesson(world.math, Weekday.monday, period = 1, span = 2)
        world.lesson(world.physics, Weekday.monday, period = 4)
        world.lesson(world.english, Weekday.tuesday, period = 3)
        world.lesson(world.english, DayKey.Weekday(Weekday.wednesday), LessonSlot.Time(start = t("12:30"), end = t("13:00")))
        val late = world.lesson(world.physics, DayKey.Weekday(Weekday.thursday), LessonSlot.Time(start = t("18:00"), end = t("19:00")))
        world.lesson(world.math, Weekday.friday, period = 3)
        return Pair(world, late)
    }

    @Test fun weekGridRowsCellsSpansAndEmptySlots() {
        val (world, late) = gridWorld()
        val grid = GridLayout.week(containing = d("2026-10-07"), resolver = world.resolver)
        grid.weekStart shouldBe d("2026-10-05")
        grid.cycleWeek shouldBe null
        grid.referenceBellScheduleID shouldBe world.normalID
        grid.columns.map { it.date } shouldBe (5..9).map { d("2026-10-0${it}") }
        grid.columns.map { it.weekday } shouldBe listOf(Weekday.monday, Weekday.tuesday, Weekday.wednesday, Weekday.thursday, Weekday.friday)
        grid.rows.map { it.kind } shouldBe listOf(PeriodKind.lesson, PeriodKind.breakTime, PeriodKind.lesson, PeriodKind.breakTime, PeriodKind.lesson, PeriodKind.lesson, PeriodKind.lunch, PeriodKind.lesson, PeriodKind.lesson)
        grid.rows.map { it.lessonNumber } shouldBe listOf(1, null, 2, null, 3, 4, null, 5, 6)
        grid.rows[4].label shouldBe "3rd"
        grid.rows[0].start shouldBe t("08:00")
        grid.rows[8].end shouldBe t("14:00")
        val positions = grid.cells.map { listOf(it.column, it.row, it.rowSpan) }
        positions shouldBe listOf(listOf(0, 0, 3), listOf(0, 5, 1), listOf(1, 4, 1), listOf(2, 7, 1), listOf(4, 4, 1))
        expect(grid.cells[4].entry.startTime == t("09:20"), "short Friday's P3 sits in row P3")
        grid.unplaced.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(late))
        grid.emptySlots.size shouldBe 24
        grid.emptySlots.filter { it.column == 0 }.map { it.row } shouldBe listOf(4, 7, 8)
        expect(!grid.cells.any { it.isInConflict })

        val compact = GridLayout.week(containing = d("2026-10-07"), resolver = world.resolver, includeBreakRows = false)
        compact.rows.size shouldBe 6
        expect(compact.rows.all { it.isLessonRow })
        compact.cells.map { listOf(it.column, it.row, it.rowSpan) } shouldBe listOf(listOf(0, 0, 2), listOf(0, 3, 1), listOf(1, 2, 1), listOf(2, 4, 1), listOf(4, 2, 1))
        val onlyTwo = GridLayout.week(containing = d("2026-10-07"), resolver = world.resolver, weekdays = setOf(Weekday.friday, Weekday.monday))
        onlyTwo.columns.map { it.weekday } shouldBe listOf(Weekday.monday, Weekday.friday)
    }

    @Test fun splitClassCellsGetSideBySideLanes() {
        // Tuesday: a P2–P3 double overlaps a P3 group lesson (split class); P4 overlaps nothing.
        val world = ScheduleWorld()
        val double = world.lesson(world.math, Weekday.tuesday, period = 2, span = 2)
        val group = world.lesson(world.english, Weekday.tuesday, period = 3)
        val after = world.lesson(world.physics, Weekday.tuesday, period = 4)
        val monday = world.lesson(world.math, Weekday.monday, period = 3)
        val grid = GridLayout.week(containing = d("2026-10-07"), resolver = world.resolver)
        val lanes = grid.cellLanes
        fun lane(id: EntityID<Lesson>, date: String): GridLayout.Lane? =
        lanes[OccurrenceID.lesson(id, on = d(date))]
        lanes.size shouldBe grid.cells.size
        lane(double, "2026-10-06") shouldBe GridLayout.Lane(lane = 0, count = 2)
        lane(group, "2026-10-06") shouldBe GridLayout.Lane(lane = 1, count = 2)
        lane(after, "2026-10-06") shouldBe GridLayout.Lane(lane = 0, count = 1)
        expect(lane(monday, "2026-10-05") == GridLayout.Lane(lane = 0, count = 1), "same row, other column")
    }

    @Test fun gridShowsTheCycleWeekAndCanJumpToTheOther() {
        val world = ScheduleWorld(rotation = RotationScheme.WeekCycle(WeekCycle(length = 2, anchor = WeekCycleAnchor.IsoWeekParity(policy = ISOWeekParityPolicy.strict, offset = 0),
                                                                 labels = listOf("A", "B"))))
        val a = world.lesson(world.math, Weekday.monday, period = 1, weeks = setOf(1))
        val b = world.lesson(world.physics, Weekday.monday, period = 1, weeks = setOf(2))
        val resolver = world.resolver
        val weekA = GridLayout.week(containing = d("2026-10-07"), resolver = resolver)
        weekA.cycleWeek shouldBe 1
        weekA.cycleLabel shouldBe "A"
        weekA.cells.map { it.entry.source } shouldBe listOf(ResolvedLesson.Source.Lesson(a))
        val start = resolver.rotation.startOfWeek(withCycleWeek = 2, onOrAfter = d("2026-10-07"))!!
        val weekB = GridLayout.week(containing = start, resolver = resolver, options = ResolutionOptions.regular)
        weekB.cycleWeek shouldBe 2
        weekB.cycleLabel shouldBe "B"
        weekB.cells.map { it.entry.source } shouldBe listOf(ResolvedLesson.Source.Lesson(b))
        expect(weekB.columns.all { it.cycleWeek == 2 && it.cycleLabel == "B" })
    }

    @Test fun weekStartAndDefaultWeek() {
        val sundayWorld = ScheduleWorld(enabledDays = setOf(Weekday.sunday, Weekday.monday, Weekday.tuesday, Weekday.wednesday, Weekday.thursday), firstWeekday = Weekday.sunday)
        sundayWorld.lesson(sundayWorld.math, Weekday.sunday, period = 1)
        val grid = GridLayout.week(containing = d("2026-10-07"), resolver = sundayWorld.resolver)
        grid.weekStart shouldBe d("2026-10-04")
        grid.columns.map { it.weekday } shouldBe listOf(Weekday.sunday, Weekday.monday, Weekday.tuesday, Weekday.wednesday, Weekday.thursday)
        grid.cells.size shouldBe 1
        grid.cells[0].column shouldBe 0
        GridLayout.displayWeekStart(today = d("2026-10-08"), resolver = sundayWorld.resolver) shouldBe d("2026-10-04")
        GridLayout.displayWeekStart(today = d("2026-10-09"), resolver = sundayWorld.resolver) shouldBe d("2026-10-11")
        val saturdayWorld = ScheduleWorld(enabledDays = Weekday.entries.toSet(), firstWeekday = Weekday.saturday)
        GridLayout.week(containing = d("2026-10-07"), resolver = saturdayWorld.resolver).columns.firstOrNull()?.weekday shouldBe Weekday.saturday
        val monday = ScheduleWorld().resolver
        GridLayout.displayWeekStart(today = d("2026-10-07"), resolver = monday) shouldBe d("2026-10-05")
        GridLayout.displayWeekStart(today = d("2026-10-09"), resolver = monday) shouldBe d("2026-10-05")
        GridLayout.displayWeekStart(today = d("2026-10-10"), resolver = monday) shouldBe d("2026-10-12")
        GridLayout.displayWeekStart(today = d("2026-10-11"), resolver = monday) shouldBe d("2026-10-12")
    }

    @Test fun holidaysCancellationsConflictsAndVariantsInTheGrid() {
        var (world, _) = gridWorld()
        val autumn = world.holiday("2026-10-07", "2026-10-07")
        world.override("2026-10-06", OverrideChange.CancelDay(note = null))
        world.lesson(world.english, Weekday.monday, period = 4) // overlaps Physics P4 on Monday
        val v: List<EntityID<Period>> = (0 until 6).map { _ -> world.ids.next() }
        val variant = world.bellSchedule(v.mapIndexed { index, id ->
            Period(id = id, start = LocalTime.of(7 + index, minute = 0)!!, end = LocalTime.of(7 + index, minute = 40)!!)
        })
        world.override("2026-10-08", OverrideChange.UseBellSchedule(variant))
        world.lesson(world.math, Weekday.thursday, period = 2)
        val grid = GridLayout.week(containing = d("2026-10-07"), resolver = world.resolver)
        expect(!grid.columns[1].isSchoolDay)
        expect(grid.columns[1].cancellingOverrideID != null)
        grid.cells.filter { it.column == 1 }.map { it.entry.status } shouldBe listOf(ResolvedLesson.Status.cancelled)
        grid.columns[2].activeBreakID shouldBe autumn
        expect(grid.cells.filter { it.column == 2 }.isEmpty())
        expect(!grid.emptySlots.any { it.column == 1 || it.column == 2 })
        val mondayP4 = grid.cells.filter { it.column == 0 && it.row == 5 }
        mondayP4.size shouldBe 2
        expect(mondayP4.all { it.isInConflict })
        val thursday = grid.cells.firstOrNull { it.column == 3 }!!
        thursday.row shouldBe 2
        thursday.entry.periodID shouldBe v[1]
        thursday.entry.startTime shouldBe t("08:00")
        grid.columns[3].bellScheduleID shouldBe variant
    }

    @Test fun freeFormAndDayCycleGrids() {
        val free = ScheduleWorld(freeForm = true)
        free.lesson(free.math, DayKey.Weekday(Weekday.monday), LessonSlot.Time(start = t("09:00"), end = t("10:30")))
        free.lesson(free.physics, DayKey.Weekday(Weekday.tuesday), LessonSlot.Time(start = t("09:00"), end = t("10:30")))
        free.lesson(free.english, DayKey.Weekday(Weekday.tuesday), LessonSlot.Time(start = t("11:00"), end = t("12:30")))
        free.lesson(free.math, DayKey.Weekday(Weekday.wednesday), LessonSlot.Time(start = t("08:00"), end = t("09:00")))
        val grid = GridLayout.week(containing = d("2026-10-07"), resolver = free.resolver)
        grid.referenceBellScheduleID shouldBe null
        grid.rows.map { it.start } shouldBe listOf(t("08:00"), t("09:00"), t("11:00"))
        grid.rows.map { it.lessonNumber } shouldBe listOf(1, 2, 3)
        expect(grid.rows.all { it.periodID == null })
        grid.cells.map { listOf(it.column, it.row) } shouldBe listOf(listOf(0, 1), listOf(1, 1), listOf(1, 2), listOf(2, 0))
        grid.emptySlots.size shouldBe 11
        expect(grid.unplaced.isEmpty())

        val cycle = ScheduleWorld(rotation = RotationScheme.DayCycle(DayCycle(length = 3, anchorDate = d("2026-09-01"))))
        cycle.lesson(cycle.math, DayKey.CycleDay(1), LessonSlot.Period(cycle.p[0], span = 1))
        cycle.lesson(cycle.physics, DayKey.CycleDay(2), LessonSlot.Period(cycle.p[1], span = 1))
        cycle.lesson(cycle.english, DayKey.CycleDay(3), LessonSlot.Period(cycle.p[2], span = 1))
        cycle.holiday("2026-09-04", "2026-09-04")
        val days = GridLayout.dayCycle(startingOnOrAfter = d("2026-09-02"), resolver = cycle.resolver)!!
        // Sep 4 is a holiday (paused), so cycle day 1 next falls on Monday Sep 7.
        days.columns.map { it.date } shouldBe listOf(d("2026-09-07"), d("2026-09-08"), d("2026-09-09"))
        days.columns.map { it.dayKey } shouldBe listOf(DayKey.CycleDay(1), DayKey.CycleDay(2), DayKey.CycleDay(3))
        days.cells.map { listOf(it.column, it.row) } shouldBe listOf(listOf(0, 0), listOf(1, 2), listOf(2, 4))
        GridLayout.dayCycle(startingOnOrAfter = d("2026-09-02"), resolver = free.resolver) shouldBe null
    }

    // MARK: Time blocks

    @Test fun timeBlocksUseProportionalWallClockPositions() {
        val world = ScheduleWorld()
        world.lesson(world.math, Weekday.tuesday, period = 1)
        world.lesson(world.physics, Weekday.tuesday, period = 6)
        world.lesson(world.english, DayKey.Weekday(Weekday.wednesday), LessonSlot.Time(start = t("09:10"), end = t("10:20")))
        val layout = TimeBlockLayout.week(containing = d("2026-10-07"), resolver = world.resolver, weekdays = setOf(Weekday.tuesday, Weekday.wednesday))
        layout.startMinute shouldBe 480
        layout.endMinute shouldBe 840
        layout.columns.map { it.date } shouldBe listOf(d("2026-10-06"), d("2026-10-07"))
        val tops: List<Double> = listOf(0.0, 315.0 / 360, 70.0 / 360)
        val heights: List<Double> = listOf(45.0 / 360, 45.0 / 360, 70.0 / 360)
        layout.blocks.map { it.top } shouldBe tops
        layout.blocks.map { it.height } shouldBe heights
        expect(layout.blocks.all { it.laneCount == 1 && it.lane == 0 && !it.isClippedAtStart && !it.isClippedAtEnd })
        layout.hourMarks.map { it.minuteOfDay } shouldBe listOf(480, 540, 600, 660, 720, 780, 840)
        layout.hourMarks.firstOrNull()?.position shouldBe 0.0
        layout.hourMarks.lastOrNull()?.position shouldBe 1.0
        layout.position(of = t("11:00")) shouldBe 0.5
        expect(layout.outOfBounds.isEmpty())
        val exact = TimeBlockLayout.week(containing = d("2026-10-07"), resolver = world.resolver,
                                         bounds = TimeBlockLayout.Bounds.Automatic(snapMinutes = 0, fallbackStart = t("08:00"), fallbackEnd = t("16:00")))
        exact.startMinute shouldBe 480
        exact.endMinute shouldBe 840
        val snapped = TimeBlockLayout.week(containing = d("2026-10-07"), resolver = world.resolver,
                                           bounds = TimeBlockLayout.Bounds.Automatic(snapMinutes = 90, fallbackStart = t("08:00"), fallbackEnd = t("16:00")))
        snapped.startMinute shouldBe 450
        snapped.endMinute shouldBe 900
    }

    @Test fun fixedBoundsClipAndExclude() {
        val world = ScheduleWorld()
        val early = world.lesson(world.math, Weekday.tuesday, period = 1)
        world.lesson(world.physics, Weekday.tuesday, period = 6)
        val layout = TimeBlockLayout.week(containing = d("2026-10-07"), resolver = world.resolver, weekdays = setOf(Weekday.tuesday),
                                          bounds = TimeBlockLayout.Bounds.Fixed(start = t("09:00"), end = t("13:30")))
        layout.startMinute shouldBe 540
        layout.endMinute shouldBe 810
        layout.outOfBounds.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(early))
        layout.blocks.size shouldBe 1
        val clipped = layout.blocks[0]
        expect(clipped.isClippedAtEnd)
        expect(!clipped.isClippedAtStart)
        clipped.top shouldBe (255.0 / 270)
        clipped.height shouldBe (15.0 / 270)
        val degenerate = TimeBlockLayout.make(days = emptyList(), bounds = TimeBlockLayout.Bounds.Fixed(start = t("10:00"), end = t("10:00")))
        degenerate.startMinute shouldBe 600
        degenerate.endMinute shouldBe 660
        val late = TimeBlockLayout.make(days = emptyList(), bounds = TimeBlockLayout.Bounds.Fixed(start = t("23:30"), end = t("23:00")))
        late.endMinute shouldBe 1440
        expect(late.startMinute < late.endMinute)
        val empty = TimeBlockLayout.make(days = listOf(world.day("2026-10-10")))
        empty.startMinute shouldBe 480
        empty.endMinute shouldBe 960
        expect(empty.blocks.isEmpty())
        empty.columns.size shouldBe 1
    }

    @Test fun overlappingBlocksGetLanes() {
        val world = ScheduleWorld()
        world.lesson(world.math, DayKey.Weekday(Weekday.tuesday), LessonSlot.Time(start = t("08:00"), end = t("09:00")))
        world.lesson(world.physics, DayKey.Weekday(Weekday.tuesday), LessonSlot.Time(start = t("08:30"), end = t("09:30")))
        world.lesson(world.english, DayKey.Weekday(Weekday.tuesday), LessonSlot.Time(start = t("09:00"), end = t("10:00")))
        val solo = world.lesson(world.math, DayKey.Weekday(Weekday.tuesday), LessonSlot.Time(start = t("11:00"), end = t("11:45")))
        val cancelled = world.lesson(world.physics, DayKey.Weekday(Weekday.tuesday), LessonSlot.Time(start = t("12:00"), end = t("13:00")))
        world.override("2026-10-06", OverrideChange.CancelLesson(cancelled))
        val layout = TimeBlockLayout.make(days = listOf(world.day("2026-10-06")))
        layout.blocks.map { it.lane } shouldBe listOf(0, 1, 0, 0, 0)
        layout.blocks.map { it.laneCount } shouldBe listOf(2, 2, 2, 1, 1)
        layout.blocks.map { it.isInConflict } shouldBe listOf(true, true, true, false, false)
        layout.blocks[3].entry.source shouldBe ResolvedLesson.Source.Lesson(solo)
        val withoutCancelled = TimeBlockLayout.make(days = listOf(world.day("2026-10-06")), includeCancelled = false)
        withoutCancelled.blocks.size shouldBe 4
        withoutCancelled.endMinute shouldBe 720
    }

    @Test fun blockHeightsIgnoreDSTDayLength() {
        val world = ScheduleWorld(enabledDays = Weekday.entries.toSet())
        world.lesson(world.math, DayKey.Weekday(Weekday.sunday), LessonSlot.Time(start = t("08:00"), end = t("08:45")))
        val normal = TimeBlockLayout.make(days = listOf(world.day("2026-03-22")))
        val shortDay = TimeBlockLayout.make(days = listOf(world.day("2026-03-29"))) // 23-hour day
        world.context.secondsInDay(d("2026-03-29")) shouldBe 82_800
        normal.blocks.map { it.height } shouldBe shortDay.blocks.map { it.height }
        normal.blocks.map { it.top } shouldBe shortDay.blocks.map { it.top }
    }
}

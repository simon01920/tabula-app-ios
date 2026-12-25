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

class OverrideStackingTests {
    private fun d(string: String) = Fixture.date(string)
    val t0 = ScheduleWorld.baseMillis

    @Test fun cancelLessonKeepsTheOccurrenceStruckThrough() {
        val world = ScheduleWorld()
        val math = world.lesson(world.math, Weekday.tuesday, period = 1)
        val physics = world.lesson(world.physics, Weekday.tuesday, period = 2)
        val cancel = world.override("2026-10-06", OverrideChange.CancelLesson(math))
        val day = world.day("2026-10-06")
        expect(day.isSchoolDay)
        day.entries.map { it.status } shouldBe listOf(ResolvedLesson.Status.cancelled, ResolvedLesson.Status.scheduled)
        day.entry(math)?.appliedOverrideIDs shouldBe listOf(cancel)
        day.entry(physics)?.appliedOverrideIDs shouldBe emptyList()
        day.entry(math)?.id shouldBe OccurrenceID.lesson(math, on = d("2026-10-06"))
        expect(world.day("2026-10-13").entries.map { it.status } == listOf(ResolvedLesson.Status.scheduled, ResolvedLesson.Status.scheduled), "one date only")
    }

    @Test fun modifyLessonPatchesFieldsAndReportsReasons() {
        val world = ScheduleWorld()
        val math = world.lesson(world.math, Weekday.tuesday, period = 1, teacher = "Kováč")
        val patch = LessonPatch(room = "305", building = "B", teacher = "", lessonType = LessonType.seminar, notes = "Test today",
                                bringList = listOf("Calculator", " "))
        val modify = world.override("2026-10-06", OverrideChange.ModifyLesson(math, patch))
        val resolution = world.resolution("2026-10-06")
        val entry = resolution.schedule.entries[0]
        entry.status shouldBe ResolvedLesson.Status.modified
        entry.appliedOverrideIDs shouldBe listOf(modify)
        entry.id shouldBe OccurrenceID.lesson(math, on = d("2026-10-06"))
        expect(entry.room == "305" && entry.building == "B" && entry.teacher == null, "empty patch value clears, no subject fallback")
        entry.lessonType shouldBe LessonType.seminar
        entry.notes shouldBe "Test today"
        entry.bringList shouldBe listOf("Calculator")
        resolution.reasons(entry.id) shouldBe listOf(ModificationReason.roomChanged, ModificationReason.buildingChanged, ModificationReason.teacherChanged, ModificationReason.lessonTypeChanged,
                                                      ModificationReason.notesChanged, ModificationReason.bringListChanged)
        resolution.changes.size shouldBe 1
    }

    @Test fun aPatchThatChangesNothingKeepsScheduled() {
        val world = ScheduleWorld()
        val math = world.lesson(world.math, Weekday.tuesday, period = 1)
        val modify = world.override("2026-10-06", OverrideChange.ModifyLesson(math, LessonPatch(slot = LessonSlot.Period(world.p[0], span = 1), room = "101")))
        val resolution = world.resolution("2026-10-06")
        resolution.schedule.entries[0].status shouldBe ResolvedLesson.Status.scheduled
        expect(resolution.changes.isEmpty())
        resolution.schedule.entries[0].appliedOverrideIDs shouldBe listOf(modify)
    }

    @Test fun laterPatchesWinFieldByField() {
        val world = ScheduleWorld()
        val math = world.lesson(world.math, Weekday.tuesday, period = 1)
        // Inserted newest first: the engine must order by updatedAt, not by array order.
        val newer = world.override("2026-10-06", OverrideChange.ModifyLesson(math, LessonPatch(room = "A1", teacher = "T1")), updatedAt = t0 + 2000)
        val older = world.override("2026-10-06", OverrideChange.ModifyLesson(math, LessonPatch(room = "B1", notes = "N")), updatedAt = t0 + 1000)
        val entry = world.day("2026-10-06").entries[0]
        entry.room shouldBe "A1"
        entry.teacher shouldBe "T1"
        entry.notes shouldBe "N"
        entry.appliedOverrideIDs shouldBe listOf(newer, older).sorted()
    }

    @Test fun cancelAndModifyReplayInUpdatedAtOrder() {
        val revived = ScheduleWorld()
        val lesson = revived.lesson(revived.math, Weekday.tuesday, period = 1)
        revived.override("2026-10-06", OverrideChange.CancelLesson(lesson), updatedAt = t0 + 1000)
        revived.override("2026-10-06", OverrideChange.ModifyLesson(lesson, LessonPatch(room = "9")), updatedAt = t0 + 2000)
        expect(revived.day("2026-10-06").entries[0].status == ResolvedLesson.Status.modified, "a later modify revives an earlier cancel")

        val cancelled = ScheduleWorld()
        val other = cancelled.lesson(cancelled.math, Weekday.tuesday, period = 1)
        cancelled.override("2026-10-06", OverrideChange.CancelLesson(other), updatedAt = t0 + 2000)
        cancelled.override("2026-10-06", OverrideChange.ModifyLesson(other, LessonPatch(room = "9")), updatedAt = t0 + 1000)
        val resolution = cancelled.resolution("2026-10-06")
        val entry = resolution.schedule.entries[0]
        entry.status shouldBe ResolvedLesson.Status.cancelled
        entry.room shouldBe "9"
        expect(resolution.reasons(entry.id) == listOf(ModificationReason.roomChanged), "reasons are kept for a cancelled, patched occurrence")
        expect(resolution.schedule.conflicts.isEmpty())
    }

    @Test fun cancelDayCancelsRegularLessonsButNotAddedOnes() {
        val world = ScheduleWorld()
        val math = world.lesson(world.math, Weekday.tuesday, period = 1)
        val physics = world.lesson(world.physics, Weekday.tuesday, period = 2)
        val first = world.override("2026-10-06", OverrideChange.CancelDay(note = "Sports day"), updatedAt = t0 + 1000)
        val second = world.override("2026-10-06", OverrideChange.CancelDay(note = null), updatedAt = t0 + 3000)
        world.override("2026-10-06", OverrideChange.ModifyLesson(physics, LessonPatch(room = "Gym")), updatedAt = t0 + 5000)
        val event = world.override("2026-10-06", OverrideChange.AddLesson(OneOffLesson(
            subjectID = world.english, slot = LessonSlot.Time(start = Fixture.time("08:00"), end = Fixture.time("12:00")), notes = "Sports day")))
        val day = world.day("2026-10-06")
        expect(!day.isSchoolDay)
        day.cancellingOverrideID shouldBe second
        day.dayKey shouldBe DayKey.Weekday(Weekday.tuesday)
        expect(day.entry(math)?.status == ResolvedLesson.Status.cancelled && day.entry(physics)?.status == ResolvedLesson.Status.cancelled, "cancelDay wins over a later modify")
        day.entry(math)?.appliedOverrideIDs shouldBe listOf(first, second).sorted()
        day.entryOneOff(event)?.status shouldBe ResolvedLesson.Status.added
        day.entryOneOff(event)?.room shouldBe "201"
        day.entryOneOff(event)?.appliedOverrideIDs shouldBe listOf(event)
        day.entryOneOff(event)?.id shouldBe OccurrenceID.oneOff(event)
        expect(day.conflicts.isEmpty(), "cancelled occurrences do not overlap the added event")
    }

    @Test fun useBellScheduleMovesPeriodLessonsOnly() {
        val world = ScheduleWorld()
        val math = world.lesson(world.math, Weekday.monday, period = 2)
        val club = world.lesson(world.physics, DayKey.Weekday(Weekday.monday), LessonSlot.Time(start = Fixture.time("15:00"), end = Fixture.time("16:00")))
        val use = world.override("2026-10-05", OverrideChange.UseBellSchedule(world.shortID))
        val resolution = world.resolution("2026-10-05")
        resolution.schedule.bellScheduleID shouldBe world.shortID
        resolution.bellScheduleOverrideID shouldBe use
        val moved = resolution.schedule.entry(math)!!
        "${moved.startTime}-${moved.endTime}" shouldBe "08:40-09:10"
        moved.status shouldBe ResolvedLesson.Status.modified
        moved.appliedOverrideIDs shouldBe listOf(use)
        resolution.reasons(moved.id) shouldBe listOf(ModificationReason.timeChanged)
        val kept = resolution.schedule.entry(club)!!
        kept.status shouldBe ResolvedLesson.Status.scheduled
        expect(kept.appliedOverrideIDs.isEmpty())
    }

    @Test fun useBellScheduleWithIdenticalTimesKeepsScheduled() {
        val world = ScheduleWorld()
        world.lesson(world.math, Weekday.monday, period = 3)
        val copy = world.bellSchedule(world.bellSchedules[0].periods)
        val use = world.override("2026-10-05", OverrideChange.UseBellSchedule(copy))
        val entry = world.day("2026-10-05").entries[0]
        entry.status shouldBe ResolvedLesson.Status.scheduled
        entry.appliedOverrideIDs shouldBe listOf(use)
    }

    @Test fun aMissingBellScheduleOverrideFallsBackToTheNaturalOne() {
        val world = ScheduleWorld()
        world.lesson(world.math, Weekday.monday, period = 1)
        val missing: EntityID<BellSchedule> = world.ids.next()
        val use = world.override("2026-10-05", OverrideChange.UseBellSchedule(missing))
        val resolution = world.resolution("2026-10-05")
        resolution.schedule.bellScheduleID shouldBe world.normalID
        resolution.bellScheduleOverrideID shouldBe null
        resolution.schedule.scheduleTimes shouldBe listOf("08:00-08:45")
        resolution.schedule.entries[0].status shouldBe ResolvedLesson.Status.scheduled
        resolution.warnings shouldBe listOf(ResolutionWarning(kind = ResolutionWarning.Kind.missingBellSchedule, date = d("2026-10-05"), overrideID = use,
                                                          bellScheduleID = missing))
    }

    @Test fun followDayRunsAnotherDaysLessonsWithTheDatesBells() {
        val world = ScheduleWorld()
        world.lesson(world.math, Weekday.wednesday, period = 1)
        val friday = world.lesson(world.physics, Weekday.friday, period = 3)
        val follow = world.override("2026-10-07", OverrideChange.FollowDay(DayKey.Weekday(Weekday.friday), cycleWeek = null))
        val resolution = world.resolution("2026-10-07")
        val day = resolution.schedule
        day.dayKey shouldBe DayKey.Weekday(Weekday.friday)
        resolution.naturalDayKey shouldBe DayKey.Weekday(Weekday.wednesday)
        resolution.followDayOverrideID shouldBe follow
        day.bellScheduleID shouldBe world.normalID
        day.entries.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(friday))
        day.scheduleTimes shouldBe listOf("10:00-10:45")
        day.entries[0].status shouldBe ResolvedLesson.Status.scheduled
        day.entries[0].appliedOverrideIDs shouldBe listOf(follow)
        day.entries[0].id shouldBe OccurrenceID.lesson(friday, on = d("2026-10-07"))
        // Stacking useBellSchedule gives the followed day's times as well.
        val use = world.override("2026-10-07", OverrideChange.UseBellSchedule(world.shortID))
        val stacked = world.resolution("2026-10-07")
        stacked.schedule.scheduleTimes shouldBe listOf("09:20-09:50")
        stacked.schedule.entries[0].status shouldBe ResolvedLesson.Status.modified
        stacked.schedule.entries[0].appliedOverrideIDs shouldBe listOf(follow, use).sorted()
    }

    @Test fun followDayPicksTheCycleWeek() {
        val world = ScheduleWorld(rotation = RotationScheme.WeekCycle(WeekCycle(length = 2, anchor = WeekCycleAnchor.IsoWeekParity(policy = ISOWeekParityPolicy.strict, offset = 0),
                                                                 labels = listOf("A", "B"))))
        val weekA = world.lesson(world.math, Weekday.monday, period = 1, weeks = setOf(1))
        val weekB = world.lesson(world.physics, Weekday.monday, period = 1, weeks = setOf(2))
        world.override("2026-10-05", OverrideChange.FollowDay(DayKey.Weekday(Weekday.monday), cycleWeek = 2))
        val resolution = world.resolution("2026-10-05")
        resolution.schedule.cycleWeek shouldBe 2
        resolution.schedule.cycleLabel shouldBe "B"
        resolution.naturalCycleWeek shouldBe 1
        resolution.schedule.entries.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(weekB))
        world.override("2026-10-19", OverrideChange.FollowDay(DayKey.Weekday(Weekday.monday), cycleWeek = 5)) // out of range → own week
        world.day("2026-10-19").entries.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(weekA))
        world.day("2026-10-19").cycleWeek shouldBe 1
    }

    @Test fun followDayMakesMakeUpDaysEvenInBreaks() {
        val world = ScheduleWorld()
        val monday = world.lesson(world.math, Weekday.monday, period = 1)
        world.override("2026-10-10", OverrideChange.FollowDay(DayKey.Weekday(Weekday.monday), cycleWeek = null)) // Saturday
        val saturday = world.day("2026-10-10")
        expect(saturday.isSchoolDay)
        saturday.entries.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(monday))
        val autumn = world.holiday("2026-10-26", "2026-10-30")
        world.override("2026-10-28", OverrideChange.FollowDay(DayKey.Weekday(Weekday.monday), cycleWeek = null))
        val inBreak = world.day("2026-10-28")
        expect(inBreak.isSchoolDay)
        inBreak.activeBreakID shouldBe autumn
        inBreak.entries.size shouldBe 1
    }

    @Test fun theLatestFollowDayWins() {
        val world = ScheduleWorld()
        world.lesson(world.math, Weekday.monday, period = 1)
        val friday = world.lesson(world.physics, Weekday.friday, period = 1)
        val late = world.override("2026-10-07", OverrideChange.FollowDay(DayKey.Weekday(Weekday.friday), cycleWeek = null), updatedAt = t0 + 2000)
        val early = world.override("2026-10-07", OverrideChange.FollowDay(DayKey.Weekday(Weekday.monday), cycleWeek = null), updatedAt = t0 + 1000)
        val resolution = world.resolution("2026-10-07")
        resolution.schedule.entries.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(friday))
        resolution.followDayOverrideID shouldBe late
        resolution.warnings shouldBe listOf(ResolutionWarning(kind = ResolutionWarning.Kind.supersededOverride, date = d("2026-10-07"), overrideID = early,
                                                          supersededByID = late))
        // Equal timestamps: the larger ID wins (deterministic).
        val tie = ScheduleWorld()
        tie.lesson(tie.math, Weekday.monday, period = 1)
        tie.lesson(tie.physics, Weekday.friday, period = 1)
        val a = tie.override("2026-10-07", OverrideChange.FollowDay(DayKey.Weekday(Weekday.friday), cycleWeek = null))
        val b = tie.override("2026-10-07", OverrideChange.FollowDay(DayKey.Weekday(Weekday.monday), cycleWeek = null))
        tie.resolution("2026-10-07").followDayOverrideID shouldBe maxOf(a, b)
        // Same rule for bell schedules.
        val bellLate = world.override("2026-10-08", OverrideChange.UseBellSchedule(world.shortID), updatedAt = t0 + 9000)
        world.override("2026-10-08", OverrideChange.UseBellSchedule(world.normalID), updatedAt = t0 + 8000)
        world.resolution("2026-10-08").bellScheduleOverrideID shouldBe bellLate
    }

    @Test fun mismatchedUnknownAndStrayOverridesAreReported() {
        val world = ScheduleWorld()
        val monday = world.lesson(world.math, Weekday.monday, period = 1)
        world.lesson(world.math, Weekday.tuesday, period = 1)
        val mismatch = world.override("2026-10-07", OverrideChange.FollowDay(DayKey.CycleDay(1), cycleWeek = null))
        val unknown = world.override("2026-10-06", OverrideChange.Unknown(JSONValue.Object(mapOf("kind" to JSONValue.Text("swapRooms")))))
        val stray = world.override("2026-10-06", OverrideChange.CancelLesson(monday))
        val wednesday = world.resolution("2026-10-07")
        expect(wednesday.schedule.entries.isEmpty())
        expect(wednesday.schedule.isSchoolDay)
        wednesday.warnings shouldBe listOf(ResolutionWarning(kind = ResolutionWarning.Kind.followDayKindMismatch, date = d("2026-10-07"), overrideID = mismatch))
        val tuesday = world.resolution("2026-10-06")
        tuesday.schedule.entries.map { it.status } shouldBe listOf(ResolvedLesson.Status.scheduled)
        tuesday.warnings shouldBe listOf(
            ResolutionWarning(kind = ResolutionWarning.Kind.unknownOverride, date = d("2026-10-06"), overrideID = unknown),
            ResolutionWarning(kind = ResolutionWarning.Kind.overrideTargetNotScheduled, date = d("2026-10-06"), lessonID = monday, overrideID = stray))
        tuesday.warnings.map { it.message.key } shouldBe listOf("schedule.warning.unknownOverride", "schedule.warning.overrideTargetNotScheduled")
    }

    @Test fun patchedSlotAndSubstituteSubject() {
        val world = ScheduleWorld()
        val math = world.lesson(world.math, Weekday.tuesday, period = 1)
        world.override("2026-10-06", OverrideChange.ModifyLesson(math, LessonPatch(subjectID = world.english, slot = LessonSlot.Period(world.p[4], span = 1))))
        val resolution = world.resolution("2026-10-06")
        val entry = resolution.schedule.entries[0]
        entry.subject.id shouldBe world.english
        "${entry.startTime}" shouldBe "12:20"
        entry.periodNumber shouldBe 5
        expect(entry.room == "201" && entry.teacher == null && entry.building == null, "the substitute subject's defaults apply")
        resolution.reasons(entry.id) shouldBe listOf(ModificationReason.timeChanged, ModificationReason.subjectChanged, ModificationReason.roomChanged, ModificationReason.buildingChanged, ModificationReason.teacherChanged)

        val missing = ScheduleWorld()
        val lesson = missing.lesson(missing.math, Weekday.tuesday, period = 1)
        val ghost: EntityID<Subject> = missing.ids.next()
        missing.override("2026-10-06", OverrideChange.ModifyLesson(lesson, LessonPatch(subjectID = ghost, room = "7")))
        val fallback = missing.resolution("2026-10-06")
        val kept = fallback.schedule.entries[0]
        kept.subject.id shouldBe missing.math
        kept.room shouldBe "7"
        kept.status shouldBe ResolvedLesson.Status.modified
        fallback.schedule.conflicts.map { it.kind } shouldBe listOf(Conflict.Kind.missingSubject)
        fallback.warnings.map { it.kind } shouldBe listOf(ResolutionWarning.Kind.missingSubject)
        fallback.warnings[0].subjectID shouldBe ghost
    }

    @Test fun oneOffLessonsUseTheEffectiveSchedule() {
        val world = ScheduleWorld()
        val use = world.override("2026-10-05", OverrideChange.UseBellSchedule(world.shortID))
        val extra = world.override("2026-10-05", OverrideChange.AddLesson(OneOffLesson(subjectID = world.physics, slot = LessonSlot.Period(world.p[1], span = 2),
                                                                          room = "Aula", bringList = listOf("Lab coat"))))
        val ghost: EntityID<Subject> = world.ids.next()
        val broken = world.override("2026-10-05", OverrideChange.AddLesson(OneOffLesson(subjectID = ghost, slot = LessonSlot.Period(world.p[0], span = 1))))
        val resolution = world.resolution("2026-10-05")
        val entry = resolution.schedule.entryOneOff(extra)!!
        "${entry.startTime}-${entry.endTime}" shouldBe "08:40-09:50"
        entry.periodSpan shouldBe 2
        entry.status shouldBe ResolvedLesson.Status.added
        entry.appliedOverrideIDs shouldBe listOf(use, extra).sorted()
        entry.bringList shouldBe listOf("Lab coat")
        entry.room shouldBe "Aula"
        resolution.schedule.entryOneOff(broken) shouldBe null
        resolution.schedule.conflicts shouldBe listOf(Conflict.of(kind = Conflict.Kind.missingSubject, date = d("2026-10-05"), occurrenceIDs = listOf(OccurrenceID.oneOff(broken))))
        // An added lesson on a weekend appears, but the day stays a non-school day.
        val saturdayEvent = world.override("2026-10-10", OverrideChange.AddLesson(OneOffLesson(subjectID = world.math,
                                                                                 slot = LessonSlot.Time(start = Fixture.time("09:00"), end = Fixture.time("11:00")))))
        val saturday = world.day("2026-10-10")
        expect(!saturday.isSchoolDay)
        saturday.entries.map { it.id } shouldBe listOf(OccurrenceID.oneOff(saturdayEvent))
    }

    @Test fun regularOptionsAndForeignOrDeletedOverridesAreIgnored() {
        val world = ScheduleWorld()
        val math = world.lesson(world.math, Weekday.tuesday, period = 1)
        world.override("2026-10-06", OverrideChange.CancelDay(note = null))
        world.day("2026-10-06", options = ResolutionOptions.regular).entries.map { it.status } shouldBe listOf(ResolvedLesson.Status.scheduled)
        expect(world.day("2026-10-06", options = ResolutionOptions.regular).isSchoolDay)
        world.overrides[0] = world.overrides[0].copy(meta = world.overrides[0].meta.copy(isDeleted = true))
        expect(world.day("2026-10-06").isSchoolDay)
        world.overrides.add(ScheduleOverride(id = world.ids.next(), meta = ScheduleWorld.meta(), timetableID = world.ids.next(),
                                                date = d("2026-10-06"), change = OverrideChange.CancelLesson(math)))
        expect(world.day("2026-10-06").entries.map { it.status } == listOf(ResolvedLesson.Status.scheduled), "another timetable's override")
    }

    @Test fun fullStackOnOneDate() {
        val world = ScheduleWorld()
        world.lesson(world.math, Weekday.wednesday, period = 1) // replaced by Friday's lessons
        val fri1 = world.lesson(world.math, Weekday.friday, period = 1)
        val fri2 = world.lesson(world.physics, Weekday.friday, period = 2)
        val fri3 = world.lesson(world.english, Weekday.friday, period = 3)
        val follow = world.override("2026-10-07", OverrideChange.FollowDay(DayKey.Weekday(Weekday.friday), cycleWeek = null))
        val use = world.override("2026-10-07", OverrideChange.UseBellSchedule(world.shortID))
        val cancel = world.override("2026-10-07", OverrideChange.CancelLesson(fri2))
        val modify = world.override("2026-10-07", OverrideChange.ModifyLesson(fri3, LessonPatch(room = "Library")))
        val add = world.override("2026-10-07", OverrideChange.AddLesson(OneOffLesson(subjectID = world.physics, slot = LessonSlot.Period(world.p[3], span = 1))))
        val resolution = world.resolution("2026-10-07")
        val day = resolution.schedule
        day.dayKey shouldBe DayKey.Weekday(Weekday.friday)
        day.bellScheduleID shouldBe world.shortID
        expect(day.isSchoolDay)
        day.scheduleTimes shouldBe listOf("08:00-08:30", "08:40-09:10", "09:20-09:50", "10:00-10:30")
        day.entries.map { it.status } shouldBe listOf(ResolvedLesson.Status.modified, ResolvedLesson.Status.cancelled, ResolvedLesson.Status.modified, ResolvedLesson.Status.added)
        day.entry(fri1)?.appliedOverrideIDs shouldBe listOf(follow, use).sorted()
        day.entry(fri2)?.appliedOverrideIDs shouldBe listOf(follow, use, cancel).sorted()
        day.entry(fri3)?.appliedOverrideIDs shouldBe listOf(follow, use, modify).sorted()
        day.entry(fri3)?.room shouldBe "Library"
        day.entryOneOff(add)?.appliedOverrideIDs shouldBe listOf(use, add).sorted()
        resolution.reasons(OccurrenceID.lesson(fri3, on = d("2026-10-07"))) shouldBe listOf(ModificationReason.timeChanged, ModificationReason.roomChanged)
        expect(resolution.warnings.isEmpty())
        expect(day.conflicts.isEmpty())
    }
}

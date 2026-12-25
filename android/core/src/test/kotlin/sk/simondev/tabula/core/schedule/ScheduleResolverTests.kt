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

class ScheduleResolverTests {
    private fun d(string: String) = Fixture.date(string)

    @Test fun periodLessonsUseBellTimesAndInstants() {
        val world = ScheduleWorld()
        val math = world.lesson(world.math, Weekday.tuesday, period = 1)
        val physics = world.lesson(world.physics, Weekday.tuesday, period = 3)
        val english = world.lesson(world.english, DayKey.Weekday(Weekday.tuesday), LessonSlot.Time(start = Fixture.time("14:30"), end = Fixture.time("15:15")))
        val day = world.day("2026-10-06")
        day.dayKey shouldBe DayKey.Weekday(Weekday.tuesday)
        expect(day.isSchoolDay)
        day.cycleWeek shouldBe null
        day.cycleLabel shouldBe null
        day.bellScheduleID shouldBe world.normalID
        day.termID shouldBe null
        day.activeBreakID shouldBe null
        day.scheduleTimes shouldBe listOf("08:00-08:45", "10:00-10:45", "14:30-15:15")
        day.entries.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(math), ResolvedLesson.Source.Lesson(physics), ResolvedLesson.Source.Lesson(english))
        val first = day.entries[0]
        first.id shouldBe OccurrenceID.lesson(math, on = d("2026-10-06"))
        first.start shouldBe Fixture.utc("2026-10-06", "06:00")
        first.end shouldBe Fixture.utc("2026-10-06", "06:45") // CEST
        first.periodID shouldBe world.p[0]
        first.periodNumber shouldBe 1
        first.periodSpan shouldBe 1
        first.periodLabel shouldBe null
        first.status shouldBe ResolvedLesson.Status.scheduled
        expect(first.appliedOverrideIDs.isEmpty())
        first.subject.name shouldBe "Math"
        day.entries[1].periodLabel shouldBe "3rd"
        day.entries[1].periodNumber shouldBe 3
        day.entries[2].periodID shouldBe null
        day.entries[2].periodNumber shouldBe null
        day.entries[2].periodSpan shouldBe null
        expect(day.conflicts.isEmpty())
    }

    @Test fun spanCoversInnerBreaksAndIsTruncatedAtTheEnd() {
        val world = ScheduleWorld()
        world.lesson(world.math, Weekday.wednesday, period = 1, span = 2)
        world.lesson(world.physics, Weekday.wednesday, period = 4, span = 2)
        val english = world.lesson(world.english, Weekday.wednesday, period = 6, span = 3)
        val resolution = world.resolution("2026-10-07")
        val day = resolution.schedule
        day.scheduleTimes shouldBe listOf("08:00-09:40", "10:55-13:05", "13:15-14:00")
        day.entries.map { it.periodSpan } shouldBe listOf(2, 2, 1)
        val occurrence = OccurrenceID.lesson(english, on = d("2026-10-07"))
        day.conflicts shouldBe listOf(Conflict.of(kind = Conflict.Kind.spanExceedsSchedule, date = d("2026-10-07"), occurrenceIDs = listOf(occurrence)))
        resolution.warnings.map { it.kind } shouldBe listOf(ResolutionWarning.Kind.spanExceedsSchedule)
        resolution.warnings[0].occurrenceID shouldBe occurrence
        resolution.warnings[0].periodID shouldBe world.p[5]
    }

    @Test fun weekendsAndDisabledDaysHaveNoLessons() {
        val world = ScheduleWorld()
        world.lesson(world.math, Weekday.saturday, period = 1)
        val saturday = world.resolution("2026-10-10")
        expect(!saturday.schedule.isSchoolDay)
        saturday.schedule.dayKey shouldBe null
        expect(saturday.schedule.entries.isEmpty())
        saturday.naturalDayKey shouldBe null
        world.timetable = world.timetable.let { it.copy(enabledDays = it.enabledDays + Weekday.saturday) }
        world.day("2026-10-10").scheduleTimes shouldBe listOf("08:00-08:45")
        world.timetable = world.timetable.copy(enabledDays = emptySet())
        expect(!world.day("2026-10-06").isSchoolDay)
    }

    @Test fun perWeekdayScheduleIsTheRegularFridaySchedule() {
        val world = ScheduleWorld()
        world.lesson(world.math, Weekday.friday, period = 3)
        val resolution = world.resolution("2026-10-09")
        resolution.schedule.bellScheduleID shouldBe world.shortID
        resolution.schedule.scheduleTimes shouldBe listOf("09:20-09:50")
        resolution.schedule.entries[0].status shouldBe ResolvedLesson.Status.scheduled
        expect(resolution.changes.isEmpty())
        expect(resolution.warnings.isEmpty())
    }

    @Test fun breaksRemoveRegularLessonsUnlessIgnored() {
        val world = ScheduleWorld()
        world.lesson(world.math, Weekday.tuesday, period = 1)
        val autumn = world.holiday("2026-10-26", "2026-10-30")
        val foreign = CalendarBreak(id = world.ids.next(), meta = ScheduleWorld.meta(), timetableID = world.ids.next(),
                                    name = "Other", range = LocalDateRange(day = d("2026-11-03")))
        world.breaks.add(foreign)
        val inBreak = world.day("2026-10-27")
        expect(!inBreak.isSchoolDay)
        inBreak.dayKey shouldBe null
        expect(inBreak.entries.isEmpty())
        inBreak.activeBreakID shouldBe autumn
        val regular = world.day("2026-10-27", options = ResolutionOptions.regular)
        expect(regular.isSchoolDay)
        regular.scheduleTimes shouldBe listOf("08:00-08:45")
        regular.activeBreakID shouldBe autumn
        expect(world.day("2026-11-03").isSchoolDay, "another timetable's break does not apply")
        val ownBreak = world.holiday("2026-11-10", "2026-11-10", ownTimetable = true)
        world.day("2026-11-10").activeBreakID shouldBe ownBreak
        // A tombstoned break is ignored.
        world.breaks[0] = world.breaks[0].copy(meta = world.breaks[0].meta.copy(isDeleted = true))
        expect(world.day("2026-10-27").isSchoolDay)
    }

    @Test fun termsAndValidityRestrictLessons() {
        val world = ScheduleWorld()
        val winter = world.term("2026-09-01", "2027-01-31")
        val summer = world.term("2027-02-01", "2027-06-30")
        val gone = world.term("2026-09-01", "2027-06-30")
        world.terms[2] = world.terms[2].copy(meta = world.terms[2].meta.copy(isDeleted = true))
        val a = world.lesson(world.math, Weekday.tuesday, period = 1, validity = LessonValidity.Terms(setOf(winter)))
        val b = world.lesson(world.physics, Weekday.tuesday, period = 2,
                             validity = LessonValidity.Range(LocalDateRange(start = d("2026-10-01"), end = d("2026-10-31"))))
        val c = world.lesson(world.english, Weekday.tuesday, period = 3, validity = LessonValidity.Terms(setOf(gone)))
        val e = world.lesson(world.english, Weekday.tuesday, period = 4, validity = LessonValidity.Terms(setOf(summer, winter)))
        world.day("2026-10-06").entries.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(a), ResolvedLesson.Source.Lesson(b), ResolvedLesson.Source.Lesson(e))
        world.day("2026-10-06").termID shouldBe winter
        world.day("2026-11-03").entries.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(a), ResolvedLesson.Source.Lesson(e))
        world.day("2027-02-02").entries.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(e))
        world.day("2027-02-02").termID shouldBe summer
        expect(world.day("2027-07-06").entries.isEmpty())
        world.day("2027-07-06").termID shouldBe null
        world.day("2027-07-06", options = ResolutionOptions.allLessons).entries.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(a), ResolvedLesson.Source.Lesson(b), ResolvedLesson.Source.Lesson(c), ResolvedLesson.Source.Lesson(e))
    }

    @Test fun cycleWeeksFollowTheWeekCycle() {
        val world = ScheduleWorld(rotation = RotationScheme.WeekCycle(WeekCycle(length = 2, anchor = WeekCycleAnchor.IsoWeekParity(policy = ISOWeekParityPolicy.strict, offset = 0),
                                                                 labels = listOf("A", "B"))))
        val weekA = world.lesson(world.math, Weekday.monday, period = 1, weeks = setOf(1))
        val weekB = world.lesson(world.physics, Weekday.monday, period = 1, weeks = setOf(2))
        val every = world.lesson(world.english, Weekday.monday, period = 2)
        world.lesson(world.english, Weekday.monday, period = 3, weeks = emptySet())
        val odd = world.day("2026-10-05") // W41
        odd.cycleWeek shouldBe 1
        odd.cycleLabel shouldBe "A"
        odd.entries.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(weekA), ResolvedLesson.Source.Lesson(every))
        val even = world.day("2026-10-12") // W42
        even.cycleWeek shouldBe 2
        even.cycleLabel shouldBe "B"
        even.entries.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(weekB), ResolvedLesson.Source.Lesson(every))
        expect(world.day("2026-10-10").cycleWeek == 1 && world.day("2026-10-10").cycleLabel == "A", "weekends keep the week")
        // Without a week cycle `cycleWeeks` is ignored, so A and B both appear (and overlap).
        world.timetable = world.timetable.copy(rotation = RotationScheme.None)
        val flat = world.day("2026-10-05")
        flat.entries.size shouldBe 4
        flat.cycleWeek shouldBe null
        flat.conflicts.map { it.kind } shouldBe listOf(Conflict.Kind.overlap)
    }

    @Test fun effectiveFieldsFollowTheFieldRule() {
        val world = ScheduleWorld()
        world.lesson(world.math, DayKey.Weekday(Weekday.tuesday), LessonSlot.Period(world.p[0], span = 1), lessonType = LessonType.lab, bringList = listOf("Ruler", " ", ""))
        world.lesson(world.math, DayKey.Weekday(Weekday.tuesday), LessonSlot.Period(world.p[1], span = 1), room = "  ", lessonType = LessonType(""))
        world.lesson(world.math, DayKey.Weekday(Weekday.tuesday), LessonSlot.Period(world.p[2], span = 1), room = "Lab", teacher = "Kováč", notes = "Bring tablet")
        world.lesson(world.physics, DayKey.Weekday(Weekday.tuesday), LessonSlot.Period(world.p[3], span = 1))
        val entries = world.day("2026-10-06").entries
        entries[0].room shouldBe "101"
        entries[0].building shouldBe "A"
        entries[0].teacher shouldBe "Novák"
        expect(entries[0].notes == null, "subject notes are not lesson notes")
        entries[0].lessonType shouldBe LessonType.lab
        entries[0].bringList shouldBe listOf("Ruler")
        entries[1].room shouldBe "101"
        entries[1].lessonType shouldBe null
        entries[2].room shouldBe "Lab"
        entries[2].teacher shouldBe "Kováč"
        entries[2].notes shouldBe "Bring tablet"
        entries[3].room shouldBe null
        entries[3].building shouldBe null
        entries[3].teacher shouldBe null
        expect(entries[3].bringList.isEmpty())
        entries[0].subject shouldBe SubjectSummary(world.subjects[0])
    }

    @Test fun singleFieldRule() {
        EffectiveFields.resolve(own = "A", subjectDefault = "B", patch = null) shouldBe "A"
        EffectiveFields.resolve(own = null, subjectDefault = "B", patch = null) shouldBe "B"
        EffectiveFields.resolve(own = " \n", subjectDefault = "B", patch = null) shouldBe "B"
        EffectiveFields.resolve(own = null, subjectDefault = " ", patch = null) shouldBe null
        EffectiveFields.resolve(own = "A", subjectDefault = "B", patch = "C") shouldBe "C"
        expect(EffectiveFields.resolve(own = "A", subjectDefault = "B", patch = "") == null, "empty patch clears, no fallback")
        EffectiveFields.resolve(own = null, subjectDefault = "B", patch = "   ") shouldBe null
        expect(EffectiveFields.resolve(own = " A ", subjectDefault = null, patch = null) == " A ", "values are verbatim")
        expect(EffectiveFields.isBlank(""))
        expect(EffectiveFields.isBlank(" \t\n"))
        expect(!EffectiveFields.isBlank("x"))
    }

    @Test fun missingAndDeletedEntitiesAreReportedNotFatal() {
        val world = ScheduleWorld()
        val orphan = world.lesson(world.physics, Weekday.tuesday, period = 1)
        world.subjects[1] = world.subjects[1].copy(meta = world.subjects[1].meta.copy(isDeleted = true))
        val deleted = world.lesson(world.math, Weekday.tuesday, period = 2)
        world.lessons[1] = world.lessons[1].copy(meta = world.lessons[1].meta.copy(isDeleted = true))
        world.lesson(world.math, Weekday.tuesday, period = 3)
        val resolution = world.resolution("2026-10-06")
        val occurrence = OccurrenceID.lesson(orphan, on = d("2026-10-06"))
        resolution.schedule.scheduleTimes shouldBe listOf("10:00-10:45")
        expect(!resolution.schedule.entries.any { it.source == ResolvedLesson.Source.Lesson(deleted) })
        resolution.schedule.conflicts shouldBe listOf(Conflict.of(kind = Conflict.Kind.missingSubject, date = d("2026-10-06"), occurrenceIDs = listOf(occurrence)))
        resolution.warnings shouldBe listOf(ResolutionWarning(kind = ResolutionWarning.Kind.missingSubject, date = d("2026-10-06"), occurrenceID = occurrence,
                                                          lessonID = orphan, subjectID = world.physics))
    }

    @Test fun missingBellScheduleAndFreeFormPeriods() {
        val world = ScheduleWorld()
        val lesson = world.lesson(world.math, Weekday.tuesday, period = 1)
        world.lesson(world.math, DayKey.Weekday(Weekday.tuesday), LessonSlot.Time(start = Fixture.time("15:00"), end = Fixture.time("15:45")))
        world.bellSchedules[0] = world.bellSchedules[0].copy(meta = world.bellSchedules[0].meta.copy(isDeleted = true)) // the default "Normal"
        val resolution = world.resolution("2026-10-06")
        val occurrence = OccurrenceID.lesson(lesson, on = d("2026-10-06"))
        resolution.schedule.scheduleTimes shouldBe listOf("15:00-15:45")
        resolution.schedule.bellScheduleID shouldBe null
        resolution.warnings.map { it.kind } shouldBe listOf(ResolutionWarning.Kind.missingBellSchedule, ResolutionWarning.Kind.periodNotInSchedule)
        resolution.warnings[0].bellScheduleID shouldBe world.normalID
        resolution.schedule.conflicts shouldBe listOf(Conflict.of(kind = Conflict.Kind.periodNotInSchedule, date = d("2026-10-06"), occurrenceIDs = listOf(occurrence)))
        expect(world.resolution("2026-10-10").warnings.isEmpty(), "no warning on days without lessons")

        val freeForm = ScheduleWorld(freeForm = true)
        freeForm.lesson(freeForm.math, Weekday.tuesday, period = 1)
        freeForm.lesson(freeForm.math, DayKey.Weekday(Weekday.tuesday), LessonSlot.Time(start = Fixture.time("09:00"), end = Fixture.time("10:30")))
        val free = freeForm.resolution("2026-10-06")
        free.schedule.scheduleTimes shouldBe listOf("09:00-10:30")
        free.warnings.map { it.kind } shouldBe listOf(ResolutionWarning.Kind.periodNotInSchedule)
        free.schedule.conflicts.map { it.kind } shouldBe listOf(Conflict.Kind.periodNotInSchedule)

        val invalid = ScheduleWorld()
        invalid.lesson(invalid.math, DayKey.Weekday(Weekday.tuesday), LessonSlot.Time(start = Fixture.time("10:00"), end = Fixture.time("09:00")))
        val bad = invalid.resolution("2026-10-06")
        expect(bad.schedule.entries.isEmpty())
        bad.warnings.map { it.kind } shouldBe listOf(ResolutionWarning.Kind.invalidTimeRange)
        bad.schedule.conflicts.map { it.kind } shouldBe listOf(Conflict.Kind.invalidTimeRange)
    }

    @Test fun dayCycleTimetables() {
        val world = ScheduleWorld(rotation = RotationScheme.DayCycle(DayCycle(length = 2, anchorDate = d("2026-09-01"), labels = listOf("A", "B"))),
                                  enabledDays = setOf(Weekday.monday, Weekday.tuesday, Weekday.wednesday, Weekday.thursday))
        val dayA = world.lesson(world.math, DayKey.CycleDay(1), LessonSlot.Period(world.p[0], span = 1))
        val dayB = world.lesson(world.physics, DayKey.CycleDay(2), LessonSlot.Period(world.p[0], span = 1))
        world.lesson(world.english, DayKey.Weekday(Weekday.monday), LessonSlot.Period(world.p[1], span = 1)) // wrong key kind: never runs
        world.day("2026-09-01").entries.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(dayA))
        world.day("2026-09-02").entries.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(dayB))
        val october6 = world.day("2026-10-06") // 26th school day → cycle day 2
        october6.dayKey shouldBe DayKey.CycleDay(2)
        october6.cycleLabel shouldBe "B"
        october6.cycleWeek shouldBe null
        october6.entries.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(dayB))
        // Friday advances the cycle (schoolDays Mon–Fri) but is not an enabled day of this timetable.
        val friday = world.resolution("2026-10-09")
        expect(!friday.schedule.isSchoolDay)
        expect(friday.schedule.entries.isEmpty())
        friday.naturalDayKey shouldBe null
        expect(world.resolver.rotation.cycleDay(on = d("2026-10-09")) != null)
    }

    @Test fun fullDatabaseIntegration() {
        val db = Fixture.fullDatabase()
        val context = CalendarContext(timeZone = Fixture.zone("Europe/Bratislava"), firstWeekday = Weekday.monday)
        val school = ScheduleResolver.of(db, timetableID = db.timetables[0].id, context = context)!!
        val college = ScheduleResolver.of(db, timetableID = db.timetables[1].id, context = context)!!
        val lessons = db.lessons
        val overrides = db.overrides

        val monday = school.day(d("2026-10-12"))
        monday.cycleWeek shouldBe 2
        monday.cycleLabel shouldBe "B"
        expect(monday.isSchoolDay)
        monday.entries.map { it.status } shouldBe listOf(ResolvedLesson.Status.cancelled)
        monday.entries[0].appliedOverrideIDs shouldBe listOf(overrides[0].id)

        val tuesday = school.resolution(d("2026-10-13"))
        val patched = tuesday.schedule.entries.first()
        patched.source shouldBe ResolvedLesson.Source.Lesson(lessons[1].id)
        patched.status shouldBe ResolvedLesson.Status.modified
        patched.room shouldBe "204"
        patched.teacher shouldBe null
        patched.building shouldBe "A"
        expect(patched.bringList.isEmpty())
        tuesday.reasons(patched.id) shouldBe listOf(ModificationReason.roomChanged, ModificationReason.teacherChanged)

        val wednesday = school.day(d("2026-10-14"))
        wednesday.scheduleTimes shouldBe listOf("10:00-10:45", "12:00-12:45")
        wednesday.entries[0].status shouldBe ResolvedLesson.Status.added
        wednesday.entries[0].room shouldBe "Aula"
        wednesday.entries[0].id shouldBe OccurrenceID.oneOff(overrides[2].id)

        val thursday = school.day(d("2026-10-15"))
        expect(!thursday.isSchoolDay)
        thursday.cancellingOverrideID shouldBe overrides[3].id
        thursday.scheduleTimes shouldBe listOf("08:00-09:40")
        thursday.entries[0].status shouldBe ResolvedLesson.Status.cancelled

        val shortMonday = school.resolution(d("2026-10-19"))
        shortMonday.schedule.scheduleTimes shouldBe listOf("08:00-08:30")
        shortMonday.schedule.entries[0].status shouldBe ResolvedLesson.Status.modified
        shortMonday.reasons(shortMonday.schedule.entries[0].id) shouldBe listOf(ModificationReason.timeChanged)
        shortMonday.bellScheduleOverrideID shouldBe overrides[5].id

        val following = school.resolution(d("2026-10-21"))
        following.schedule.dayKey shouldBe DayKey.Weekday(Weekday.friday)
        following.naturalDayKey shouldBe DayKey.Weekday(Weekday.wednesday)
        following.schedule.cycleWeek shouldBe 2
        following.schedule.cycleLabel shouldBe "B"
        following.schedule.entries.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(lessons[4].id))
        expect(following.schedule.scheduleTimes == listOf("08:00-08:45"), "Wednesday keeps its own bell schedule")
        following.schedule.entries[0].status shouldBe ResolvedLesson.Status.scheduled
        following.followDayOverrideID shouldBe overrides[6].id

        expect(school.day(d("2027-01-15")).entries.isEmpty())
        school.day(d("2027-01-15")).activeBreakID shouldBe db.breaks[1].id
        school.day(d("2026-12-24")).activeBreakID shouldBe db.breaks[0].id

        college.day(d("2026-09-02")).scheduleTimes shouldBe listOf("09:00-10:30")
        val collegeThursday = college.day(d("2026-10-22"))
        expect(collegeThursday.isSchoolDay)
        collegeThursday.dayKey shouldBe DayKey.CycleDay(2)
        collegeThursday.scheduleTimes shouldBe listOf("11:00-12:30")

        ScheduleResolver.of(db, timetableID = EntityID.parse("00000000-0000-4000-8000-0000000000FF")!!,
                                 context = context) shouldBe null
        var deleted = db
        deleted = deleted.copy(timetables = deleted.timetables.with(0) { copy(meta = meta.copy(isDeleted = true)) })
        ScheduleResolver.of(deleted, timetableID = db.timetables[0].id, context = context) shouldBe null
        ScheduleResolver.all(database = db, context = context).map { it.timetable.id } shouldBe listOf(db.timetables[0].id, db.timetables[1].id)
        ScheduleResolver.all(database = deleted, context = context).map { it.timetable.id } shouldBe listOf(db.timetables[1].id)
    }

    @Test fun resultsAreDeterministicAndCodable() {
        val world = ScheduleWorld()
        world.lesson(world.math, Weekday.tuesday, period = 1, span = 2)
        world.lesson(world.physics, Weekday.tuesday, period = 2)
        world.override("2026-10-06", OverrideChange.AddLesson(OneOffLesson(subjectID = world.english, slot = LessonSlot.Period(world.p[4], span = 1))))
        val first = world.resolution("2026-10-06")
        first shouldBe world.resolution("2026-10-06")
        Fixture.roundTrip(DayResolution, first) shouldBe first
        val range = LocalDateRange(start = d("2026-10-01"), end = d("2026-10-31"))
        val days = world.resolver.days(range)
        days.size shouldBe 31
        days.map { it.date } shouldBe range.days.toList()
        expect(world.resolver.days(LocalDateRange(start = d("2026-10-02"), end = d("2026-10-01"))).isEmpty())
        // Input order does not matter.
        var reversed = world
        reversed.lessons.reverse()
        reversed.subjects.reverse()
        reversed.bellSchedules.reverse()
        reversed.resolution("2026-10-06") shouldBe first
    }

    @Test fun occurrencesInAnInterval() {
        val world = ScheduleWorld()
        val math = world.lesson(world.math, Weekday.tuesday, period = 1)
        val physics = world.lesson(world.physics, Weekday.tuesday, period = 2)
        val english = world.lesson(world.english, Weekday.wednesday, period = 1)
        world.override("2026-10-06", OverrideChange.CancelLesson(physics))
        val resolver = world.resolver
        val twoDays = DateInterval(start = world.instant("2026-10-06", "00:00"), end = world.instant("2026-10-08", "00:00"))
        resolver.occurrences(twoDays).map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(math), ResolvedLesson.Source.Lesson(english))
        resolver.occurrences(twoDays, includeCancelled = true).map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(math), ResolvedLesson.Source.Lesson(physics), ResolvedLesson.Source.Lesson(english))
        val instant = world.instant("2026-10-06", "08:30")
        resolver.occurrences(DateInterval(instant, (instant).plusSeconds(0))).map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(math))
        val gap = DateInterval(start = world.instant("2026-10-06", "08:45"), end = world.instant("2026-10-06", "08:55"))
        expect(resolver.occurrences(gap, includeCancelled = true).isEmpty(), "half-open on both sides")
        val overlapStart = DateInterval(start = world.instant("2026-10-06", "08:44"), end = world.instant("2026-10-06", "08:56"))
        resolver.occurrences(overlapStart, includeCancelled = true).map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(math), ResolvedLesson.Source.Lesson(physics))
        resolver.occurrences(twoDays, options = ResolutionOptions.regular).size shouldBe 3
    }

    @Test fun nextSchoolDay() {
        val world = ScheduleWorld()
        world.lesson(world.math, Weekday.monday, period = 1, bringList = listOf("Gym bag"))
        world.holiday("2026-10-26", "2026-10-30")
        val resolver = world.resolver
        resolver.nextSchoolDay(after = d("2026-10-09"))?.date shouldBe d("2026-10-12")
        resolver.nextSchoolDay(after = d("2026-10-09"))?.entries?.firstOrNull()?.bringList shouldBe listOf("Gym bag")
        resolver.nextSchoolDay(after = d("2026-10-23"))?.date shouldBe d("2026-11-02")
        resolver.nextSchoolDay(after = d("2026-10-23"), horizonDays = 5) shouldBe null
        resolver.nextSchoolDay(after = d("2026-10-23"), horizonDays = 0) shouldBe null
    }
}

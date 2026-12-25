package sk.simondev.tabula.core.model

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.json
import sk.simondev.tabula.core.Fixture.roundTrip
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.core.model.ValidationIssue.Code
import sk.simondev.tabula.core.model.ValidationIssue.Severity

class ValidationTests {
    private val base = Fixture.fullDatabase()
    private val school = base.timetables[0]
    private val college = base.timetables[1]
    private val firstPeriod = base.bellSchedules[0].periods[0]

    private fun issues(db: TabulaDatabase, code: Code) = db.validate().filter { it.code == code }
    private fun TabulaDatabase.lesson(day: Weekday, change: Lesson.() -> Lesson) =
        copy(lessons = lessons.withFirst({ it.occurrence.day == DayKey.Weekday(day) }, change))
    private fun <T> ghost(n: Int): EntityID<T> = SequentialIDGenerator(0xBAD, n.toLong()).next()

    @Test fun fixtureIsClean() {
        base.validate() shouldBe emptyList()
        expect(base.isValid)
    }

    @Test fun deterministicOrderAndMessages() {
        val db = base.lesson(Weekday.monday) { copy(subjectID = ghost(1)) }
            .copy(terms = base.terms.with(0) { copy(range = LocalDateRange(date("2027-01-01"), date("2026-01-01"))) })
        val rng = TestRNG(3)
        db.validate() shouldBe db.copy(lessons = db.lessons.shuffled(rng), timetables = db.timetables.shuffled(rng)).validate()
        val issue = db.validate().first { it.code == Code.danglingReference }
        issue.message shouldBe LocalizedText("validation.danglingReference") // neutral phrasing: no inserted noun
        issue.entityTypeName shouldBe LocalizedText("entityType.lesson")
        expect("danglingReference lesson" in issue.toString())
        expect(Severity.info < Severity.warning && Severity.warning < Severity.error)
    }

    @Test fun unsupportedSchemaVersion() {
        val found = issues(base.copy(schemaVersion = 2), Code.unsupportedSchemaVersion).single()
        expect(found.severity == Severity.error && found.value == "2")
    }

    @Test fun duplicateID() {
        val db = base.copy(
            lessons = base.lessons + base.lessons[0], // same entity twice
            subjects = base.subjects + base.subjects[0].copy(id = base.lessons[1].id.retyped()), // UUID reused across types
            tasks = base.tasks.withFirst({ it.subtasks.isNotEmpty() }) { copy(subtasks = subtasks.with(1) { copy(id = subtasks[0].id) }) },
            bellSchedules = base.bellSchedules.with(0) { copy(periods = periods.with(1) { copy(id = firstPeriod.id) }) },
        )
        val found = issues(db, Code.duplicateID)
        found.size shouldBe 4
        expect(found.all { it.severity == Severity.error })
        expect(found.any { it.entityType == EntityType.task && it.childID != null })
        expect(found.any { it.entityType == EntityType.bellSchedule && it.field == "periods" })
        // Subjects are listed before lessons, so the later lesson is the one reported for the cross-type clash.
        for (index in 0..1) expect(found.any { it.entityType == EntityType.lesson && it.entityID == db.lessons[index].id.uuid })
    }

    @Test fun danglingReference() {
        val missing = ghost<Subject>(1)
        val period = ghost<Period>(5)
        val db = base.lesson(Weekday.monday) { copy(subjectID = missing) }.lesson(Weekday.thursday) { copy(slot = LessonSlot.Period(period, 1)) }.copy(
            settings = base.settings.copy(activeTimetableID = ghost(2)),
            tasks = base.tasks.with(0) { copy(linkedLesson = LessonLink(ghost(3), date("2026-10-07"))) },
            overrides = base.overrides.withFirst({ it.change is OverrideChange.CancelLesson }) { copy(change = OverrideChange.CancelLesson(ghost(4))) },
            timetables = base.timetables.with(0) { copy(timeStructure = TimeStructure.BellSchedule(ghost(6))) },
        )
        val found = issues(db, Code.danglingReference)
        expect(found.all { it.severity == Severity.error })
        fun has(type: EntityType, field: String) = found.any { it.entityType == type && it.field == field }
        expect(found.any { it.entityType == EntityType.lesson && it.field == "subjectID" && it.relatedID == missing.uuid })
        expect(has(EntityType.settings, "activeTimetableID") && has(EntityType.task, "linkedLesson") && has(EntityType.scheduleOverride, "change"))
        expect(found.any { it.entityType == EntityType.lesson && it.field == "slot" && it.relatedID == period.uuid })
        expect(has(EntityType.timetable, "timeStructure") && !db.isValid)
    }

    @Test fun referencesDeletedEntity() {
        val db = base.copy(subjects = base.subjects.withFirst({ it.name == "Matematika" }) { copy(meta = meta.copy(isDeleted = true)) })
        val found = issues(db, Code.referencesDeletedEntity)
        // Lessons, the homework and the exam all point at the deleted subject.
        expect(found.size >= 3 && found.all { it.severity == Severity.warning && it.field == "subjectID" })
        found.map { it.entityType }.toSet() shouldBe setOf(EntityType.lesson, EntityType.task, EntityType.exam)
        expect(db.isValid) // warnings only
    }

    @Test fun deletedEntitiesAreNotValidated() {
        val db = base.lesson(Weekday.monday) { copy(subjectID = ghost(1), meta = meta.copy(isDeleted = true)) }
        issues(db, Code.danglingReference) shouldBe emptyList()
    }

    @Test fun crossTimetableReference() {
        val algebra = base.subjects.first { it.timetableID == college.id }
        val found = issues(base.lesson(Weekday.monday) { copy(subjectID = algebra.id) }, Code.crossTimetableReference).single()
        expect(found.severity == Severity.warning && found.relatedID == algebra.id.uuid)
    }

    @Test fun invalidTimeRange() {
        val db = base.lesson(Weekday.wednesday) { copy(slot = LessonSlot.Time(time("12:00"), time("11:00"))) }.copy(
            bellSchedules = base.bellSchedules.with(0) { copy(periods = periods.with(0) { copy(end = start) }) },
            exams = base.exams.withFirst({ it.start != null }) { copy(end = time("07:00")) },
            reminderRules = base.reminderRules.with(0) { copy(quietHours = QuietHours(time("22:00"), time("22:00"))) },
            settings = base.settings.copy(globalQuietHours = QuietHours(time("06:00"), time("06:00"))),
        )
        val found = issues(db, Code.invalidTimeRange)
        found.count { it.severity == Severity.error } shouldBe 3
        found.count { it.severity == Severity.warning } shouldBe 2
        expect(found.any { it.entityType == EntityType.bellSchedule && it.childID != null })
    }

    @Test fun invalidDateRange() {
        val inverted = LocalDateRange(date("2027-01-01"), date("2026-01-01"))
        val db = base.lesson(Weekday.friday) { copy(validity = LessonValidity.Range(inverted)) }
            .copy(terms = base.terms.with(0) { copy(range = inverted) }, breaks = base.breaks.with(0) { copy(range = inverted) })
        val found = issues(db, Code.invalidDateRange)
        expect(found.size == 3 && found.all { it.severity == Severity.error })
    }

    @Test fun overlappingPeriods() {
        val db = base.copy(
            bellSchedules = base.bellSchedules.with(0) {
                copy(periods = periods.withFirst({ it.start == time("08:55") }) { copy(start = time("08:30")) })
            },
        )
        val found = issues(db, Code.overlappingPeriods)
        // 08:30–09:40 overlaps 08:00–08:45 and the 08:45–08:55 break.
        expect(found.size == 2 && found.all { it.severity == Severity.warning } && found.any { it.relatedID == firstPeriod.id.uuid })
        expect(db.isValid)
    }

    @Test fun invalidValue() {
        val db = base.lesson(Weekday.tuesday) { copy(occurrence = LessonOccurrenceRule(DayKey.CycleDay(1))) }
            .lesson(Weekday.thursday) { copy(slot = LessonSlot.Period(firstPeriod.id, 0)) }.copy(
                timetables = listOf(
                    school.copy(rotation = RotationScheme.WeekCycle(WeekCycle(7, WeekCycleAnchor.ReferenceWeek(date("2026-09-01"), 9)))),
                    college.copy(rotation = RotationScheme.DayCycle(DayCycle(2, date("2026-09-01"), 0, emptySet(), labels = listOf("A")))),
                ),
                tasks = base.tasks.with(0) { copy(repeatRule = repeatRule!!.copy(interval = 0)) },
                reminderRules = base.reminderRules.with(0) { copy(offsets = listOf(ReminderOffset.MinutesBefore(-5))) }
                    .with(1) { copy(followUp = FollowUp.AfterMinutes(0)) }
                    .with(2) { copy(tier = DeliveryTier.alarm) }, // preset rule with alarm tier
                settings = base.settings.copy(
                    id = EntityID.parse("00000000-0000-4000-8000-0000000000CC")!!, timeZoneMode = TimeZoneMode.Fixed("Nowhere/Nothing"),
                    meta = base.settings.meta.copy(updatedAt = HLCTimestamp.zero), // before createdAt
                ),
            )
        val found = issues(db, Code.invalidValue).map { Triple(it.entityType, it.field, it.severity) }
        for (expected in listOf(
            Triple(EntityType.timetable, "rotation", Severity.error),
            Triple(EntityType.timetable, "rotation.anchor", Severity.error),
            Triple(EntityType.timetable, "rotation.anchorIndex", Severity.error),
            Triple(EntityType.timetable, "rotation.schoolDays", Severity.error),
            Triple(EntityType.timetable, "rotation.labels", Severity.warning),
            Triple(EntityType.lesson, "occurrence", Severity.error),
            Triple(EntityType.lesson, "slot", Severity.error),
            Triple(EntityType.task, "repeatRule", Severity.error),
            Triple(EntityType.reminderRule, "offsets", Severity.error),
            Triple(EntityType.reminderRule, "followUp", Severity.error),
            Triple(EntityType.reminderRule, "tier", Severity.warning),
            Triple(EntityType.settings, "id", Severity.warning),
            Triple(EntityType.settings, "timeZoneMode", Severity.warning),
            Triple(EntityType.settings, "meta.updatedAt", Severity.warning),
        )) expect(expected in found, expected)
    }

    @Test fun invalidValueForCycleWeeksSpanAndDisabledDay() {
        val db = base.lesson(Weekday.tuesday) { copy(occurrence = occurrence.copy(cycleWeeks = setOf(3))) }
            .lesson(Weekday.thursday) { copy(slot = LessonSlot.Period(firstPeriod.id, 4)) } // only 3 lesson periods
            .copy(timetables = base.timetables.with(0) { copy(enabledDays = enabledDays - Weekday.friday) })
        expect(issues(db, Code.cycleWeekOutOfRange).any { it.field == "occurrence.cycleWeeks" && it.severity == Severity.error && it.value == "3" })
        val found = issues(db, Code.invalidValue)
        expect(found.any { it.field == "slot" && it.severity == Severity.warning && it.value == "4" })
        expect(found.any { it.field == "occurrence" && it.severity == Severity.warning && it.value == "5" })
    }

    @Test fun followDayCycleWeekOutOfRange() {
        fun follow(db: TabulaDatabase, week: Int) = db.copy(
            overrides = db.overrides.withFirst({ it.change == OverrideChange.FollowDay(DayKey.Weekday(Weekday.friday), 2) }) {
                copy(change = OverrideChange.FollowDay(DayKey.Weekday(Weekday.friday), week))
            },
        )
        issues(base, Code.cycleWeekOutOfRange) shouldBe emptyList()
        for (week in listOf(0, 3, -1, Int.MAX_VALUE)) {
            val db = follow(base, week)
            val found = issues(db, Code.cycleWeekOutOfRange).single()
            expect(found.severity == Severity.error && found.field == "change.cycleWeek", week)
            expect(found.entityType == EntityType.scheduleOverride && found.value == "$week" && !db.isValid)
        }
        val fourWeeks = RotationScheme.WeekCycle(WeekCycle(4, WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.strict, 0)))
        val inside = follow(base, 4).copy(timetables = base.timetables.with(0) { copy(rotation = fourWeeks) })
        issues(inside, Code.cycleWeekOutOfRange) shouldBe emptyList()
        val none = inside.copy(
            timetables = base.timetables.with(0) { copy(rotation = RotationScheme.None) },
            lessons = base.lessons.map { it.copy(occurrence = it.occurrence.copy(cycleWeeks = null)) },
        )
        issues(none, Code.cycleWeekOutOfRange) shouldBe emptyList()
        expect(issues(none, Code.invalidValue).any { it.field == "change.cycleWeek" && it.severity == Severity.warning })
    }

    @Test fun schoolDaysMismatch() {
        issues(base, Code.schoolDaysMismatch) shouldBe emptyList()
        fun college(days: Set<Weekday>) = base.copy(
            timetables = base.timetables.with(1) {
                copy(
                    enabledDays = setOf(Weekday.monday, Weekday.tuesday, Weekday.wednesday),
                    rotation = RotationScheme.DayCycle(DayCycle(2, date("2026-09-01"), 1, days, true, listOf("A", "B"))),
                )
            },
        )
        val db = college(setOf(Weekday.monday, Weekday.wednesday, Weekday.saturday))
        val found = issues(db, Code.schoolDaysMismatch)
        expect(found.size == 2 && found.all { it.severity == Severity.warning && it.entityID == college.id.uuid })
        expect(found.any { it.field == "rotation.schoolDays" && it.value == "6" }, "Saturday advances the cycle unseen")
        expect(found.any { it.field == "enabledDays" && it.value == "2" }, "Tuesday is shown but never a cycle day")
        expect(db.isValid)
        issues(college(emptySet()), Code.schoolDaysMismatch) shouldBe emptyList() // reported by `invalidValue` only
    }

    @Test fun unknownValue() {
        val db = base.copy(
            breaks = base.breaks.with(0) { copy(kind = BreakKind("strike")) },
            settings = base.settings.copy(palettePackID = PalettePackID("neon")),
            exams = base.exams.with(0) { copy(kind = ExamKind("viva")) },
        )
        val found = issues(db, Code.unknownValue)
        expect(found.size == 3 && found.all { it.severity == Severity.info } && db.isValid)
        found.mapNotNull { it.value }.toSet() shouldBe setOf("strike", "neon", "viva")
    }

    @Test fun emptyScheduleDay() {
        val db = base.copy(lessons = base.lessons.filter { it.occurrence.day != DayKey.Weekday(Weekday.friday) && it.occurrence.day != DayKey.CycleDay(2) })
        val found = issues(db, Code.emptyScheduleDay)
        expect(found.size == 2 && found.all { it.severity == Severity.info })
        expect(found.any { it.entityID == school.id.uuid && it.field == "enabledDays" && it.value == "5" })
        expect(found.any { it.entityID == college.id.uuid && it.field == "rotation" && it.value == "2" })
    }
}

/** `validate()` sorts with keys built once per issue; the order equals the comparator sort. */
class ValidationOrderTests {
    private fun referenceKey(issue: ValidationIssue) = listOf(
        issue.entityType.rawValue, issue.entityID.uuidString, issue.field ?: "", issue.code.name, issue.childID?.uuidString ?: "",
        issue.relatedID?.uuidString ?: "", issue.value ?: "",
    )

    private fun referenceOrder(issues: List<ValidationIssue>) = issues.sortedWith { a, b ->
        referenceKey(a).zip(referenceKey(b)).map { (x, y) -> compareScalars(x, y) }.firstOrNull { it != 0 } ?: 0
    }

    @Test fun canonicalOrderEqualsComparatorSort() {
        val rng = TestRNG(0x13)
        val pool = SequentialIDGenerator(0x913).let { ids -> List(4) { ids.nextUUID() } }
        for (trial in 0 until 40) {
            val issues = List(trial * 7) {
                ValidationIssue(
                    Severity.entries.random(rng), listOf(Code.duplicateID, Code.danglingReference, Code.invalidValue).random(rng),
                    listOf(EntityType.lesson, EntityType.subject, EntityType.timetable).random(rng), pool.random(rng),
                    if (rng.nextBoolean()) pool.random(rng) else null, listOf(null, "slot", "subjectID", "").random(rng),
                    if (rng.nextBoolean()) pool.random(rng) else null, listOf(null, "x", "\u00e9", "e\u0301", "10", "9").random(rng),
                )
            }
            ValidationIssue.canonicallyOrdered(issues) shouldBe referenceOrder(issues)
        }
    }

    @Test fun validateIsSortedByTheKey() {
        val base = Fixture.fullDatabase()
        val ghost = EntityID.parse<Subject>("00000000-0000-4000-8000-0000000000AA")!!
        val issues = base.copy(lessons = base.lessons.map { it.copy(subjectID = ghost) }, bellSchedules = emptyList()).validate()
        expect(issues.size > 5)
        issues shouldBe referenceOrder(issues)
    }
}

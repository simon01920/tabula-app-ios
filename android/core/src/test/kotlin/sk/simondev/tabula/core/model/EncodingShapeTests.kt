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

/** Pins the persisted JSON shape of every tagged union and set-bearing type (DOMAIN_MODEL.md examples). */
class EncodingShapeTests {
    private val id = "00000000-0000-4000-8000-000000000001"
    private val id2 = "00000000-0000-4000-8000-000000000002"
    private fun <T> entityID(string: String = id): EntityID<T> = EntityID.parse(string)!!

    private fun <T : JSONEncodable> check(type: JSONDecodable<T>, value: T, expected: String) {
        json(value) shouldBe expected
        Fixture.decode(type, expected) shouldBe value
    }

    @Test fun timeStructure() {
        val schedule = entityID<BellSchedule>()
        val other = entityID<BellSchedule>(id2)
        val value = TimeStructure.BellSchedule(schedule, mapOf(Weekday.friday to other, Weekday.monday to schedule))
        check(TimeStructure, value, """{"defaultID":"$id","kind":"bellSchedule","perWeekday":{"1":"$id","5":"$id2"}}""")
        check(TimeStructure, TimeStructure.FreeForm(90), """{"defaultDurationMinutes":90,"kind":"freeForm"}""")
        expectThrows<DecodingError> { Fixture.decode(TimeStructure, """{"defaultID":"$id","kind":"bellSchedule","perWeekday":{"8":"$id"}}""") }
        expect(value.bellScheduleID(Weekday.friday) == other && value.bellScheduleID(Weekday.tuesday) == schedule)
        value.referencedBellScheduleIDs shouldBe listOf(schedule, schedule, other)
    }

    @Test fun slotsValidityAndOccurrence() {
        check(LessonSlot, LessonSlot.Period(entityID(), 2), """{"kind":"period","periodID":"$id","span":2}""")
        check(LessonSlot, LessonSlot.Time(time("08:00"), time("09:30")), """{"end":"09:30","kind":"time","start":"08:00"}""")
        expectThrows<DecodingError> { Fixture.decode(LessonSlot, """{"kind":"floating"}""") }
        val nine = "00000000-0000-4000-8000-000000000009"
        check(LessonValidity, LessonValidity.Terms(setOf(entityID(nine), entityID())), """{"kind":"terms","termIDs":["$id","$nine"]}""")
        check(LessonValidity, LessonValidity.Always, """{"kind":"always"}""")
        check(
            LessonValidity, LessonValidity.Range(LocalDateRange(date("2026-10-06"))),
            """{"kind":"range","range":{"end":"2026-10-06","start":"2026-10-06"}}""",
        )
        check(
            LessonOccurrenceRule, LessonOccurrenceRule(DayKey.Weekday(Weekday.monday), setOf(3, 1)),
            """{"cycleWeeks":[1,3],"day":{"kind":"weekday","weekday":1}}""",
        )
        check(LessonOccurrenceRule, LessonOccurrenceRule(DayKey.CycleDay(4)), """{"day":{"index":4,"kind":"cycleDay"}}""")
        LessonOccurrenceRule.every(Weekday.friday) shouldBe LessonOccurrenceRule(DayKey.Weekday(Weekday.friday))
        expect(DayKey.Weekday(Weekday.sunday) < DayKey.CycleDay(1) && DayKey.CycleDay(1) < DayKey.CycleDay(2))
    }

    @Test fun rotation() {
        check(
            RotationScheme, RotationScheme.WeekCycle(WeekCycle(2, WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.continuous, 1))),
            """{"kind":"weekCycle","weekCycle":{"anchor":{"kind":"isoWeekParity","offset":1,"policy":"continuous"},"length":2}}""",
        )
        check(
            WeekCycleAnchor, WeekCycleAnchor.ReferenceWeek(date("2026-09-01"), 1), """{"cycleWeek":1,"date":"2026-09-01","kind":"referenceWeek"}""",
        )
        check(
            RotationScheme,
            RotationScheme.DayCycle(DayCycle(6, date("2026-09-01"), 2, setOf(Weekday.friday, Weekday.monday, Weekday.wednesday), false)),
            """{"dayCycle":{"anchorDate":"2026-09-01","anchorIndex":2,"length":6,"schoolDays":[1,3,5],"skipsBreaks":false},"kind":"dayCycle"}""",
        )
        check(RotationScheme, RotationScheme.None, """{"kind":"none"}""")
        // Missing offset decodes as 0.
        Fixture.decode(WeekCycleAnchor, """{"kind":"isoWeekParity","policy":"strict"}""") shouldBe
            WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.strict, 0)
        expectThrows<DecodingError> { Fixture.decode(RotationScheme, """{"kind":"lunar"}""") }
    }

    @Test fun overrideChanges() {
        val lessonID = entityID<Lesson>()
        check(OverrideChange, OverrideChange.CancelLesson(lessonID), """{"kind":"cancelLesson","lessonID":"$id"}""")
        check(
            OverrideChange, OverrideChange.ModifyLesson(lessonID, LessonPatch(room = "204", teacher = "")),
            """{"kind":"modifyLesson","lessonID":"$id","patch":{"room":"204","teacher":""}}""",
        )
        check(
            OverrideChange, OverrideChange.AddLesson(OneOffLesson(entityID(), LessonSlot.Period(entityID(), 1))),
            """{"kind":"addLesson","lesson":{"bringList":[],"slot":{"kind":"period","periodID":"$id","span":1},"subjectID":"$id"}}""",
        )
        check(OverrideChange, OverrideChange.CancelDay("Trip"), """{"kind":"cancelDay","note":"Trip"}""")
        check(OverrideChange, OverrideChange.CancelDay(null), """{"kind":"cancelDay"}""")
        check(OverrideChange, OverrideChange.UseBellSchedule(entityID()), """{"bellScheduleID":"$id","kind":"useBellSchedule"}""")
        check(
            OverrideChange, OverrideChange.FollowDay(DayKey.Weekday(Weekday.friday), 2),
            """{"cycleWeek":2,"day":{"kind":"weekday","weekday":5},"kind":"followDay"}""",
        )
        check(OverrideChange, OverrideChange.FollowDay(DayKey.CycleDay(3), null), """{"day":{"index":3,"kind":"cycleDay"},"kind":"followDay"}""")
        expect(LessonPatch().isEmpty && !LessonPatch(room = "").isEmpty)
    }

    @Test fun unknownOverrideChangesArePreserved() {
        for (json in listOf("""{"kind":"swapRooms","with":"B2","x":[1,2.5,true,null]}""", """{"note":"no kind"}""", "\"legacy\"", "42")) {
            val value = Fixture.decode(OverrideChange, json)
            expect(value.isUnknown, json)
            json(value) shouldBe json
        }
        // A known kind with a broken payload is an error, not silently "unknown".
        expectThrows<DecodingError> { Fixture.decode(OverrideChange, """{"kind":"cancelLesson"}""") }
    }

    @Test fun remindersAndTasks() {
        check(ReminderOffset, ReminderOffset.MinutesBefore(15), """{"kind":"minutesBefore","minutes":15}""")
        check(ReminderOffset, ReminderOffset.DaysBefore(1, time("19:00")), """{"at":"19:00","days":1,"kind":"daysBefore"}""")
        check(
            ReminderOffset, ReminderOffset.Unknown(jsonObject("kind" to "weekdayBefore", "weekday" to 3)), """{"kind":"weekdayBefore","weekday":3}""",
        )
        check(FollowUp, FollowUp.AfterMinutes(120), """{"kind":"afterMinutes","minutes":120}""")
        check(FollowUp, FollowUp.NextMorning(time("07:00")), """{"at":"07:00","kind":"nextMorning"}""")
        check(FollowUpOverride, FollowUpOverride.Inherit, """{"kind":"inherit"}""")
        check(FollowUpOverride, FollowUpOverride.None, """{"kind":"none"}""")
        check(FollowUpOverride, FollowUpOverride.Custom(FollowUp.AfterMinutes(5)), """{"followUp":{"kind":"afterMinutes","minutes":5},"kind":"custom"}""")
        check(ReminderOverride, ReminderOverride(), """{"followUp":{"kind":"inherit"},"isEnabled":true}""")
        check(QuietHours, QuietHours(time("22:00"), time("07:00")), """{"end":"07:00","start":"22:00"}""")
        check(FollowUp, FollowUp.Unknown(jsonObject("after" to "lesson", "kind" to "never")), """{"after":"lesson","kind":"never"}""")
        expectThrows<DecodingError> { Fixture.decode(FollowUp, """{"kind":"afterMinutes"}""") }

        check(TaskDue, TaskDue.Date(date("2026-10-08")), """{"date":"2026-10-08","kind":"date"}""")
        val dateTime = TaskDue.DateTime(date("2026-10-08"), time("08:00"))
        check(TaskDue, dateTime, """{"date":"2026-10-08","kind":"dateTime","time":"08:00"}""")
        dateTime.time shouldBe time("08:00")
        TaskDue.Date(date("2026-10-08")).time shouldBe null
        check(
            RepeatRule, RepeatRule(RepeatFrequency.weekly, weekdays = setOf(Weekday.friday, Weekday.monday)),
            """{"frequency":"weekly","interval":1,"weekdays":[1,5]}""",
        )
        check(LessonLink, LessonLink(entityID(), date("2026-10-07")), """{"date":"2026-10-07","lessonID":"$id"}""")
    }

    @Test fun quietHoursContainment() {
        val overnight = QuietHours(time("22:00"), time("07:00"))
        expect(overnight.spansMidnight)
        expect(time("23:30") in overnight && time("00:00") in overnight && time("06:59") in overnight)
        expect(time("07:00") !in overnight && time("21:59") !in overnight)
        val daytime = QuietHours(time("12:00"), time("13:00"))
        expect(time("12:00") in daytime && time("13:00") !in daytime)
        expect(time("12:00") !in QuietHours(time("12:00"), time("12:00")))
    }

    @Test fun subjectAndTimetableFields() {
        check(SubjectSymbol, SubjectSymbol.Emoji("📐"), """{"kind":"emoji","value":"📐"}""")
        check(SubjectSymbol, SubjectSymbol.SystemImage("function"), """{"kind":"systemImage","value":"function"}""")
        check(
            FieldVisibility, FieldVisibility(setOf(LessonField.teacher, LessonField.room, LessonField("onlineLink"))), """["onlineLink","room","teacher"]""",
        )
        FieldVisibility.all.visibleFields.size shouldBe LessonField.knownValues.size
        val room = FieldVisibility(setOf(LessonField.room))
        expect(room.isVisible(LessonField.room) && !room.isVisible(LessonField.notes))
        val timetable = Timetable(
            entityID(), Fixture.meta(), "T", enabledDays = linkedSetOf(Weekday.sunday, Weekday.wednesday, Weekday.monday),
            timeStructure = TimeStructure.FreeForm(45),
        )
        expect(""""enabledDays":[1,3,7]""" in json(timetable))
        roundTrip(Timetable, timetable) shouldBe timetable
        // Data written before the field existed.
        val old = json(timetable).replace(""""rotationWeekStart":1,""", "")
        Fixture.decode(Timetable, old).rotationWeekStart shouldBe Weekday.monday
    }
}

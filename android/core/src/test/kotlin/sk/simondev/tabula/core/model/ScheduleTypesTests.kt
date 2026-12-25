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

class ScheduleTypesTests {
    private val lessonID = EntityID.parse<Lesson>("00000000-0000-4000-8000-000000000001")!!
    private val overrideID = EntityID.parse<ScheduleOverride>("00000000-0000-4000-8000-000000000002")!!

    @Test fun occurrenceIDsAreDeterministic() {
        val a = OccurrenceID.lesson(lessonID, on = date("2026-10-06"))
        a.rawValue shouldBe "lesson:00000000-0000-4000-8000-000000000001:2026-10-06"
        expect(a != OccurrenceID.lesson(lessonID, on = date("2026-10-07")) && a < OccurrenceID.lesson(lessonID, on = date("2026-10-07")))
        OccurrenceID.oneOff(overrideID).rawValue shouldBe "override:00000000-0000-4000-8000-000000000002"
        json(a) shouldBe "\"lesson:00000000-0000-4000-8000-000000000001:2026-10-06\""
        roundTrip(OccurrenceID, a) shouldBe a
    }

    private fun resolved(status: ResolvedLesson.Status = ResolvedLesson.Status.scheduled): ResolvedLesson {
        val db = Fixture.fullDatabase()
        val context = CalendarContext(Fixture.zone("Europe/Bratislava"), Weekday.monday)
        val date = date("2026-10-06")
        return ResolvedLesson(
            OccurrenceID.lesson(lessonID, on = date), ResolvedLesson.Source.Lesson(lessonID), db.timetables[0].id, date,
            SubjectSummary(db.subjects[0]), time("08:00"), time("08:45"), context.date(date, time("08:00")), context.date(date, time("08:45")),
            db.bellSchedules[0].periods[0].id, "1", 1, 1, "101", "A", "Novák", LessonType.lab, null, listOf("Goggles"), status, listOf(overrideID),
        )
    }

    @Test fun resolvedLessonCodableAndInterval() {
        val lesson = resolved(ResolvedLesson.Status.modified)
        roundTrip(ResolvedLesson, lesson) shouldBe lesson
        // The shape Swift synthesises for enums with payloads.
        expect("""{"lesson":{"_0":"00000000-0000-4000-8000-000000000001"}}""" in json(lesson))
        lesson.interval.duration shouldBe 45 * 60.0
        expect(lesson.subject.name == "Matematika" && lesson.subject.shortName == "MAT")
        ResolvedLesson.Status.entries.map { it.name } shouldBe listOf("scheduled", "modified", "added", "cancelled")
        val oneOff = lesson.copy(source = ResolvedLesson.Source.OneOff(overrideID))
        roundTrip(ResolvedLesson, oneOff) shouldBe oneOff
    }

    @Test fun conflictsSortOccurrencesAndLocalise() {
        val b = OccurrenceID.lesson(lessonID, on = date("2026-10-07"))
        val a = OccurrenceID.oneOff(overrideID)
        val conflict = Conflict.of(Conflict.Kind.overlap, date("2026-10-07"), listOf(a, b))
        conflict.occurrenceIDs shouldBe listOf(b, a)
        conflict.message shouldBe LocalizedText("conflict.overlap", listOf(LocalizedArgument.Integer(2)))
        roundTrip(Conflict, conflict) shouldBe conflict
        Conflict.Kind.entries.map { it.l10nKey }.toSet().size shouldBe Conflict.Kind.entries.size
    }

    @Test fun dayScheduleAndNowNextCodable() {
        val lesson = resolved()
        val day = DaySchedule(
            lesson.date, lesson.timetableID, DayKey.Weekday(Weekday.tuesday), 2, "B", isSchoolDay = true,
            bellScheduleID = Fixture.fullDatabase().bellSchedules[0].id, entries = listOf(lesson),
        )
        roundTrip(DaySchedule, day) shouldBe day
        val nowNext = NowNext(lesson.start.plusSeconds(600), lesson, 35 * 60.0, state = NowNext.State.InLesson)
        roundTrip(NowNext, nowNext) shouldBe nowNext
        expect(""""remaining":2100,"state":{"inLesson":{}}""" in json(nowNext))
        val holiday = NowNext(lesson.start, state = NowNext.State.InBreak(Fixture.fullDatabase().breaks[0].id))
        roundTrip(NowNext, holiday) shouldBe holiday
        expectThrows<DecodingError> { Fixture.decode(NowNext.State, """{"asleep":{}}""") }
    }
}

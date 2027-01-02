package sk.simondev.tabula.logic.imports

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Fixture
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.failsWith
import sk.simondev.tabula.core.imports.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.share.ShareExam
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.core.sync.HybridLogicalClock
import sk.simondev.tabula.core.sync.latestTimestamp
import sk.simondev.tabula.logic.launch.SeedKind
import sk.simondev.tabula.logic.newID
import sk.simondev.tabula.logic.samples.SampleScenarios
import sk.simondev.tabula.logic.sharing.addCalendarExams
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.MutationError
import java.time.Instant

private val exam = ICSSingleChoice.exam
private val lesson = ICSSingleChoice.lesson
private val leaveOut = ICSSingleChoice.leaveOut

private fun event(summary: String, start: String, end: String?, extra: String? = null) =
    listOfNotNull("BEGIN:VEVENT", "UID:$summary$start", "SUMMARY:$summary", "DTSTART$start", end?.let { "DTEND$it" }, extra, "END:VEVENT").joinToString("\r\n")

private fun result(events: List<String>) = ICSImport.result(
    (listOf("BEGIN:VCALENDAR", "VERSION:2.0") + events + "END:VCALENDAR").joinToString("\r\n").toByteArray(),
    Fixture.zone("Europe/Bratislava"), Fixture.date("2026-12-28"), listOf("sk"), "Rozvrh", "Bez vyučovania",
)

/** The route fixture's shape: weekly lessons, two exams, a "zápočet", a one-off lecture, an exam day. */
private val semester = result(listOf(
    event("Matematika", ":20270104T080000", ":20270104T093000", "RRULE:FREQ=WEEKLY;COUNT=12"),
    event("Fyzika", ":20270105T100000", ":20270105T113000", "RRULE:FREQ=WEEKLY;COUNT=12"),
    event("Matematika – skúška", ":20270201T090000", ":20270201T110000"),
    event("Fyzika skúška", ":20270203T090000", ":20270203T110000"),
    event("Zápočet z fyziky", ":20270122T100000", ":20270122T113000"),
    event("Beseda o robotike", ":20270114T140000", ":20270114T153000"),
    event("Skúška z chémie", ";VALUE=DATE:20270205", null),
))

class CalendarSingleChoicesTests {
    @Test fun suggestionsAreChosenAndChangeable() {
        var model = CalendarSingleChoices(semester.singles)
        semester.singles.map { it.subject } shouldBe listOf("Beseda o robotike", "Zápočet z fyziky", "Matematika – skúška", "Fyzika skúška", "Skúška z chémie")
        model.choices shouldBe listOf(lesson, exam, exam, exam, exam)
        model.hiddenCount shouldBe 0
        model.groups shouldBe listOf(exam, lesson)
        expect(model.commonChoice(exam) == exam && model.commonChoice(lesson) == lesson)
        expect(model.count(exam) == 4 && model.count(lesson) == 1)

        model = model.choosing(lesson, 4) // a day without a time is no lesson
        model.choices[4] shouldBe exam
        model = model.choosing(leaveOut, 1)
        model.choices[1] shouldBe leaveOut
        model.choosing(exam, 99) shouldBe model // out of range: nothing

        val payload = semester.payload(model.choices)
        payload.exams.map { it.title } shouldBe listOf("Matematika – skúška", "Fyzika skúška", "Skúška z chémie")
        payload.exams.map { found -> found.subject?.let { payload.subjects[it].name } } shouldBe listOf("Matematika", "Fyzika", null)
        payload.lessons.size shouldBe 3 // the two weekly lessons and the one-off lecture
    }

    @Test fun bulkChoiceStaysInItsGroupAndSkipsWhatAnEventCannotBe() {
        var model = CalendarSingleChoices(semester.singles).choosingAll(lesson, suggested = exam)
        model.choices shouldBe listOf(lesson, lesson, lesson, lesson, exam)
        model.commonChoice(exam) shouldBe null
        model = model.choosingAll(leaveOut, suggested = exam)
        expect(model.commonChoice(exam) == leaveOut && model.choices[0] == lesson) // the lecture is not touched
        model.choosingAll(exam, suggested = lesson).choices shouldBe listOf(exam, leaveOut, leaveOut, leaveOut, leaveOut)
    }

    /** A weekly course named like an exam is listed as lessons; "all exams" does not reach it. */
    @Test fun aWeeklyCourseWithAnExamWordIsNotInTheExamGroup() {
        val result = result(listOf(
            event("Kvíz", ":20270106T150000", ":20270106T160000", "RRULE:FREQ=WEEKLY;COUNT=13"),
            event("Skúška z chémie", ";VALUE=DATE:20270205", null),
        ))
        var model = CalendarSingleChoices(result.singles)
        expect(model.count(lesson) == 13 && model.count(exam) == 1)
        model.groups shouldBe listOf(exam, lesson)
        model = model.choosingAll(leaveOut, suggested = exam)
        expect(model.count(lesson) == 13 && model.count(leaveOut) == 1)
        result.payload(model.choices) shouldBe result.payload
    }

    @Test fun adjustableStepsThroughTheOfferedChoices() {
        val model = CalendarSingleChoices(semester.singles)
        model.stepping(0, 1).choices[0] shouldBe leaveOut
        model.stepping(0, 1).stepping(0, 1).choices[0] shouldBe leaveOut // stays at the end
        model.stepping(0, 1).stepping(0, -2).choices[0] shouldBe exam
        // The exam day: exam → leave out, never a lesson.
        model.stepping(4, 1).choices[4] shouldBe leaveOut
        model.stepping(4, 1).stepping(4, -1).choices[4] shouldBe exam
    }

    @Test fun manyEventsShowALimitFirst() {
        val result = result(List(1000) { index ->
            val day = Fixture.date("2027-01-04").adding(days = index / 2).isoString.replace("-", "")
            val hour = if (index % 2 == 0) "08" else "10"
            event("Skúška", ":${day}T${hour}0000", ":${day}T${hour}3000")
        })
        val model = CalendarSingleChoices(result.singles)
        expect(model.visibleIndices == 0 until CalendarSingleChoices.visibleLimit && model.hiddenCount == 980)
        model.showingAll().let { expect(it.visibleIndices == 0 until 1000 && it.hiddenCount == 0) }
        model.groups shouldBe listOf(exam) // each event happens once: suggested as exams
        val none = model.choosingAll(leaveOut, suggested = exam)
        none.commonChoice(exam) shouldBe leaveOut
        failsWith(ICSImportError.NoLessons) { result.payload(none.choices) }
        result.payload(none.choosingAll(exam, suggested = exam).choices).exams.size shouldBe 1000
    }

    @Test fun noSinglesNoSection() {
        val result = result(listOf(event("Matematika", ":20270104T080000", ":20270104T093000", "RRULE:FREQ=WEEKLY;COUNT=12")))
        val model = CalendarSingleChoices(result.singles)
        expect(model.events.isEmpty() && model.visibleIndices.isEmpty() && model.hiddenCount == 0)
        result.payload(model.choices) shouldBe result.payload
    }

    @Test fun examsWithoutLessonsGoIntoTheActiveTimetable() {
        val active = newID<Timetable>()
        CalendarImportDestination.of(0, 3, active) shouldBe CalendarImportDestination.ExamsInto(active)
        CalendarImportDestination.of(0, 3, null) shouldBe CalendarImportDestination.NewTimetable // no timetable yet
        CalendarImportDestination.of(5, 3, active) shouldBe CalendarImportDestination.NewTimetable
        CalendarImportDestination.of(0, 0, active) shouldBe CalendarImportDestination.NewTimetable
    }

    @Test fun addCalendarExamsChangesOnlyTheExams() {
        val before = SampleScenarios.make(SeedKind.secondary).database!!
        val timetable = before.settings.activeTimetableID!!
        val subject = before.subjects.first { it.timetableID == timetable && !it.isDeleted }
        val shared = listOf(
            ShareExam(subject.name + " test", ExamKind.test, date = Fixture.date("2027-02-01"), start = Fixture.time("08:00")),
            ShareExam("Nothing like a subject", date = Fixture.date("2027-02-02")),
        )
        val now = Instant.ofEpochSecond(1_800_000_000)
        val clock = HybridLogicalClock(0xE4u).apply { receive(before.latestTimestamp, now) }
        val after = DatabaseMutation.addCalendarExams(shared, timetable).apply(before, clock, now).database
        val added = after.exams.filter { new -> before.exams.none { it.id == new.id } }
        added.map { it.title } shouldBe listOf(subject.name + " test", "Nothing like a subject")
        added.map { it.subjectID } shouldBe listOf(subject.id, null)
        expect(added.all { it.timetableID == timetable })
        after.copy(exams = before.exams) shouldBe before // nothing else of the database changed
        // Again: already there, nothing added.
        DatabaseMutation.addCalendarExams(shared, timetable).apply(after, clock, now.plusSeconds(1)).database.exams.size shouldBe after.exams.size
        // A missing timetable is refused.
        val missing = newID<Timetable>()
        failsWith(MutationError.NotFound(EntityType.timetable, missing.uuid)) {
            DatabaseMutation.addCalendarExams(shared, missing).apply(before, clock, now.plusSeconds(2))
        }
    }
}

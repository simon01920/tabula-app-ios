package sk.simondev.tabula.logic.imports

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.expectThrows
import sk.simondev.tabula.core.imports.*
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.share.ShareError
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.core.support.LocalizedArgument
import sk.simondev.tabula.core.support.LocalizedText
import sk.simondev.tabula.core.sync.HybridLogicalClock
import sk.simondev.tabula.logic.launch.SeedKind
import sk.simondev.tabula.logic.samples.SampleScenarios
import sk.simondev.tabula.logic.sharing.importShared
import sk.simondev.tabula.logic.state.DatabaseMutation
import java.time.Instant

class ImportReviewTests {
    private fun cell(text: String, row: Int, column: Int, span: Int = 1, confidence: Double = 0.95) =
        RecognizedCell(text, row, column, columnSpan = span, confidence = confidence)

    /** Po: "MAT 2O4" (look-alike), "Bio" (known subject Biológia); Ut: the same "MAT 2O4" again, "SAL" over two periods. */
    private val review = ImportReview(
        TimetableImportParser.parse(
            RecognizedTable(languages = listOf("sk"), cells = listOf(
                cell("1\n8:00-8:45", 0, 1), cell("2\n8:55-9:40", 0, 2), cell("3\n9:50-10:35", 0, 3), cell("Po", 1, 0),
                cell("MAT\n2O4", 1, 1, confidence = 0.5), cell("Bio\n105", 1, 2), cell("Ut", 2, 0), cell("MAT\n2O4", 2, 1, confidence = 0.5),
                cell("SAL\n3S1", 2, 2, span = 2),
            )),
            ImportParserOptions(knownSubjects = listOf("Biológia")),
        ),
        "Rozvrh 3.A",
    )
    private val ImportReview.questionKinds get() = questions.map { it.kind }

    @Test fun countsAndQuestions() {
        review.counts shouldBe ImportReviewCounts(lessons = 4, needsReview = 2, questions = 2, subjects = 3, days = 2, periods = 3)
        val (reading, abbreviation) = review.questions
        fun text(value: String) = LocalizedArgument.Text(value)
        reading.kind shouldBe ImportQuestion.Kind.ocrReading
        reading.lessonIDs shouldBe listOf(0, 2) // identical cells share one question
        reading.options shouldBe listOf("204", "2O4")
        reading.prompt shouldBe LocalizedText(
            ImportL10n.questionOCRReading, listOf(LocalizedArgument.Localized(LocalizedText("import.field.room")), text("204"), text("2O4")),
        )
        abbreviation.kind shouldBe ImportQuestion.Kind.abbreviation
        abbreviation.prompt shouldBe LocalizedText(ImportL10n.questionAbbreviation, listOf(text("Bio"), text("Biológia")))
    }

    @Test fun answeringAppliesToEveryListedLessonAndClearsTheFlag() {
        val reading = review.questions[0].id
        var model = review.answering(reading, "2O4")
        for (id in listOf(0, 2)) expect(model.lesson(id)!!.let { it.room == "2O4" && !it.needsReview && it.reasons.isEmpty() })
        model.questionKinds shouldBe listOf(ImportQuestion.Kind.abbreviation)
        model = model.answering(model.questions[0].id, "Biológia")
        model.lesson(1)!!.subject shouldBe "Biológia"
        expect(model.questions.isEmpty() && model.counts.needsReview == 0)
        model.answering("no such question", "x") shouldBe model
        review.answering(reading, "not an option") shouldBe review
    }

    @Test fun addAndMoveLessons() {
        val (added, id) = review.addingLesson()!!
        added.lesson(id)!!.let { listOf(it.day.rawValue, it.period, it.span) } shouldBe listOf(1, 3, 1) // the first free slot
        added.identicalLessonIDs(id) shouldBe listOf(id)
        val moved = added.movingLesson(id, Weekday.saturday, period = 1, span = 2)
        moved.candidate.days shouldBe listOf(Weekday.monday, Weekday.tuesday, Weekday.saturday)

        fun lesson(id: Int, start: String, end: String, subject: String) =
            ImportLesson(id, Weekday.monday, 1, times = ImportTimes(time(start), time(end)), subject = subject, sourceText = subject)
        val timed = ImportCandidate(
            days = listOf(Weekday.monday), lessons = listOf(lesson(0, "08:00", "09:40", "A"), lesson(1, "09:00", "10:00", "B")), isTimed = true,
        ).orderedByTimes()
        var week = ImportReview(timed, "Week")
        week.lessons.map { it.span } shouldBe listOf(2, 1)
        week = week.movingLesson(0, Weekday.friday, time("10:00"), time("11:00"))
        week.periods.map { it.start } shouldBe listOf(time("09:00"), time("10:00"))
        week.lessons.map { it.period } shouldBe listOf(2, 1)
        week.movingLesson(0, Weekday.friday, time("11:00"), time("10:00")) shouldBe week // ignored
        // Emptied and filled again it is still a calendar, and it can be approved.
        week = week.removingLesson(0).removingLesson(1)
        expect(week.periods.isEmpty())
        val (again, againID) = week.addingLesson()!!
        again.settingValue("C", ImportField.subject, againID).approve("Bells").bellSchedules shouldBe emptyList()
        // A period import has no own times to set.
        moved.movingLesson(id, Weekday.monday, time("08:00"), time("09:00")) shouldBe moved
    }

    @Test fun dismissKeepsTheCurrentValue() {
        val model = review.dismissing(review.questions[0].id)
        listOf(0, 2).map { model.lesson(it)!!.room } shouldBe listOf("204", "204")
        model.questions.size shouldBe 1
    }

    @Test fun editWithApplyToIdenticalCells() {
        review.identicalLessonIDs(0) shouldBe listOf(0, 2)
        var model = review.settingValue("Matematika", ImportField.subject, 0, applyToIdentical = true)
        listOf(0, 2).map { model.lesson(it)!!.subject } shouldBe listOf("Matematika", "Matematika")
        model = model.settingValue("Sálová", ImportField.subject, 3)
        model.lesson(3)!!.subject shouldBe "Sálová"
        model = model.settingValue("  ", ImportField.room, 3) // blank clears the field
        model.lesson(3)!!.room shouldBe null
        model.removingLesson(0, applyToIdentical = true).lessons.map { it.id } shouldBe listOf(1, 3)
    }

    @Test fun confirmMoveAndPeriodTimes() {
        var model = review.confirming(0, applyToIdentical = true)
        model.counts.needsReview shouldBe 0
        model.questionKinds shouldBe listOf(ImportQuestion.Kind.abbreviation)
        model = model.movingLesson(3, Weekday.friday, period = 2, span = 2)
        model.lesson(3)!!.let { Triple(it.day, it.period, it.span) } shouldBe Triple(Weekday.friday, 2, 2)
        model.movingLesson(3, Weekday.friday, period = 3, span = 2) shouldBe model // past the last period: ignored
        model.movingLesson(3, Weekday.friday, period = 2, span = Int.MAX_VALUE) shouldBe model
        model = model.settingPeriodTimes(2, time("08:50"), time("09:35"))
        model.periods[1].start shouldBe time("08:50")
        model.settingPeriodTimes(2, time("08:30"), time("09:35")) shouldBe model // overlaps period 1: ignored
    }

    @Test fun approveCreatesANewTimetableThroughTheSharePath() {
        fun apply(mutation: DatabaseMutation, to: TabulaDatabase) =
            mutation.apply(to, HybridLogicalClock(0x19u), Instant.ofEpochSecond(1_790_000_000)).database
        val payload = review.answering(review.questions[1].id, "Biológia").approve("Zvonenie")
        val before = SampleScenarios.make(SeedKind.secondary).database!!
        val after = apply(DatabaseMutation.importShared(payload), before)
        val added = after.timetables.single { it.name == "Rozvrh 3.A" }
        after.timetables.size shouldBe before.timetables.size + 1
        after.settings.activeTimetableID shouldBe added.id
        after.lessons.count { it.timetableID == added.id } shouldBe 4
        after.subjects.filter { it.timetableID == added.id }.map { it.name }.sorted() shouldBe listOf("Biológia", "MAT", "SAL")
        // Replace keeps the backup decision in the app: here only that the old one is gone and the new one is in.
        val replaced = apply(DatabaseMutation.importShared(payload, replacing = added.id), after)
        replaced.timetables.count { it.name == "Rozvrh 3.A" && !it.isDeleted } shouldBe 1
    }

    @Test fun approveRejectsInvalidNames() {
        expectThrows<ShareError> { review.copy(timetableName = "x".repeat(500)).approve("Zvonenie") }
    }
}

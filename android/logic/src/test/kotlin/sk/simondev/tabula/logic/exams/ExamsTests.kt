package sk.simondev.tabula.logic.exams

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.core.sync.HybridLogicalClock
import sk.simondev.tabula.logic.renderer
import sk.simondev.tabula.logic.EnglishCatalog
import sk.simondev.tabula.logic.editors.EditorEntities
import sk.simondev.tabula.logic.newID
import sk.simondev.tabula.logic.samples.SampleScenarios
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.completeExam
import java.time.Instant

private val monday = CalendarContext(SampleScenarios.timeZone, Weekday.monday)
private val sunday = CalendarContext(SampleScenarios.timeZone, Weekday.sunday)
private val today = date("2026-10-14") // a Wednesday

private fun exam(
    title: String, date: String = "2026-10-14", start: String? = null, end: String? = null, completed: Boolean = false,
    timetable: EntityID<Timetable>? = null,
) = Exam(
    newID(), EditorEntities.placeholderMeta, timetable, title = title, date = date(date), start = start?.let(::time), end = end?.let(::time),
    completedAt = if (completed) Instant.EPOCH else null,
)

private fun period(name: String, start: String, end: String, timetable: EntityID<Timetable>? = null) =
    CalendarBreak(newID(), EditorEntities.placeholderMeta, timetable, name, LocalDateRange(date(start), date(end)), BreakKind.examPeriod)

private fun database(exams: List<Exam>, breaks: List<CalendarBreak> = emptyList(), profile: UserProfile = UserProfile.secondary) =
    DatabaseMutation.emptyBase.let { it.copy(exams = exams, breaks = breaks, settings = it.settings.copy(profile = profile)) }

class ExamListModelTests {
    private fun make(vararg exams: Exam, breaks: List<CalendarBreak> = emptyList(), profile: UserProfile = UserProfile.secondary) =
        ExamListModel.make(database(exams.toList(), breaks, profile), today, monday)

    private val List<ExamRow>.titles get() = map { it.exam.title }

    @Test fun emptyDatabaseIsEmpty() {
        expect(make().isEmpty && !make().hasUpcoming)
    }

    @Test fun nextExamIsTheEarliestUpcomingAndNotRepeated() {
        val model = make(
            exam("Later", "2026-10-30"), exam("Soon", "2026-10-15", "09:00"), exam("TodayLate", start = "14:00"), exam("TodayEarly", start = "08:00"),
        )
        model.next!!.exam.title shouldBe "TodayEarly"
        model.weeks.flatMap { it.rows }.titles shouldBe listOf("TodayLate", "Soon", "Later")
    }

    @Test fun pastAndCompletedGoToHistoryNewestFirst() {
        val model = make(
            exam("Past", "2026-10-01"), exam("DoneFuture", "2026-10-20", completed = true), exam("Yesterday", "2026-10-13"), exam("Open", "2026-10-16"),
        )
        model.history.titles shouldBe listOf("DoneFuture", "Yesterday", "Past")
        expect(model.history.all { it.urgency == ExamUrgency.past })
        model.next!!.exam.title shouldBe "Open"
    }

    @Test fun deletedExamsAreIgnored() {
        expect(make(exam("Gone", "2026-10-15").let { it.copy(meta = it.meta.copy(isDeleted = true)) }).isEmpty)
    }

    @Test fun weeksHonourFirstWeekday() {
        // Sunday 2026-10-18: with Monday-first it belongs to the current week (12–18), with Sunday-first to the next.
        val database = database(listOf(exam("A"), exam("B", "2026-10-18")))
        ExamListModel.make(database, today, monday).weeks.map { it.label } shouldBe listOf(ExamWeekGroup.Label.ThisWeek)
        ExamListModel.make(database, today, sunday).weeks.map { it.label } shouldBe listOf(ExamWeekGroup.Label.NextWeek)
    }

    @Test fun weekLabels() {
        make(exam("A"), exam("B", "2026-10-21"), exam("C", "2026-11-04")).weeks.map { it.label } shouldBe
            listOf(ExamWeekGroup.Label.NextWeek, ExamWeekGroup.Label.WeekOf(date("2026-11-02")))
    }

    @Test fun examPeriodGroupsExamsAndExcludesFeatured() {
        val model = make(
            exam("Before", "2026-10-16"), exam("Inside1", "2026-11-03"), exam("Inside2", "2026-11-10"),
            breaks = listOf(period("Winter exams", "2026-11-02", "2026-11-13")),
        )
        model.next!!.exam.title shouldBe "Before"
        model.next.periodName shouldBe null
        val section = model.periods.single()
        section.name shouldBe "Winter exams"
        section.examCount shouldBe 2
        section.rows.titles shouldBe listOf("Inside1", "Inside2")
        model.weeks shouldBe emptyList()
    }

    @Test fun featuredExamInsideAPeriodNamesIt() {
        val model = make(exam("A", "2026-10-15"), exam("B", "2026-10-20"), breaks = listOf(period("Finals", "2026-10-14", "2026-10-30")))
        model.next!!.periodName shouldBe "Finals"
        val section = model.periods.single()
        expect(section.isCurrent && section.examCount == 2 && section.rows.size == 1)
    }

    @Test fun periodOfAnotherTimetableDoesNotClaimTheExam() {
        val model = make(
            exam("N"), exam("E", "2026-11-03", timetable = newID()), breaks = listOf(period("Other", "2026-11-02", "2026-11-13", newID())),
        )
        model.periods[0].examCount shouldBe 0
        model.weeks.flatMap { it.rows }.titles shouldBe listOf("E")
    }

    @Test fun pastExamPeriodIsNotShown() {
        make(exam("N"), breaks = listOf(period("Old", "2026-09-01", "2026-09-12"))).periods shouldBe emptyList()
    }

    @Test fun universityWithoutBreaksDerivesAPeriod() {
        val exams = arrayOf(exam("A", "2026-10-20"), exam("B", "2026-11-03"), exam("C", "2026-11-05"))
        val section = make(*exams, profile = UserProfile.university).periods.single()
        expect(section.isDerived && section.rows.size == 2)
        section.range shouldBe LocalDateRange(date("2026-10-20"), date("2026-11-05"))
        make(*exams).periods shouldBe emptyList()
    }

    @Test fun urgencyEscalates() {
        listOf(0, 1, 3, 7, 8, -1).map(ExamUrgency::of) shouldBe
            listOf(ExamUrgency.today, ExamUrgency.tomorrow, ExamUrgency.soon, ExamUrgency.thisWeek, ExamUrgency.later, ExamUrgency.past)
        listOf(5, -3, -1).map(ExamWhen::of) shouldBe listOf(ExamWhen.InDays(5), ExamWhen.DaysAgo(3), ExamWhen.Yesterday)
    }
}

class ExamTextTests {
    private val texts = ExamTexts(renderer(java.util.Locale.US))

    @Test fun hiddenFieldsAreAbsentAndEmptyOnesToo() {
        val e = exam("Test").copy(room = "A214", building = "  ", notes = "Bring calculator", topics = listOf("limits", " ", "series"))
        val all = ExamFacts.of(e, FieldVisibility.all)
        all shouldBe ExamFacts("A214", null, "Bring calculator", listOf("limits", "series"))
        all.location(", ") shouldBe "A214"
        val none = ExamFacts.of(e, FieldVisibility())
        expect(none.room == null && none.notes == null && none.location(", ") == null)
    }

    @Test fun timeShowsStartOrRangeAndIgnoresLoneEnd() {
        texts.time(exam("a")) shouldBe null
        texts.time(exam("b", start = "08:00")) shouldBe "08:00"
        expect("09:30" in texts.time(exam("c", start = "08:00", end = "09:30"))!!)
        texts.time(exam("d", end = "09:00")) shouldBe null
    }

    @Test fun whenAndKindTexts() {
        texts.`when`(ExamWhen.Today) shouldBe "Today"
        texts.`when`(ExamWhen.InDays(5)) shouldBe "in 5 days"
        texts.kind(ExamKind.midterm) shouldBe "Midterm"
        texts.kind(ExamKind("viva")) shouldBe "viva"
    }

    @Test fun accessibilityLabelNamesCountdownAndOmitsAbsentFields() {
        val e = exam("Algebra", "2026-10-15", "09:00").copy(room = "B1")
        val label = texts.accessibilityLabel(ExamRow(e, null, today), ExamFacts.of(e, FieldVisibility.all))
        for (part in listOf("Algebra", "Tomorrow", "Room B1")) expect(part in label, label)
        for (part in listOf("Building", "Completed")) expect(part !in label, label)
    }

    @Test fun topicsPreviewTruncates() {
        texts.topicsPreview(emptyList()) shouldBe null
        texts.topicsPreview(listOf("a", "b")) shouldBe "a and b"
        expect(texts.topicsPreview(listOf("a", "b", "c", "d"))!!.endsWith("…"))
    }
}

class ExamDraftTests {
    private val new = ExamDraft.new(newID(), today, null)

    @Test fun newDraftNeedsATitleAndDefaultsToNextWeek() {
        new.date shouldBe date("2026-10-21")
        new.issues shouldBe listOf(ExamDraft.Issue.noTitle)
        expect(new.isNew && !new.canSave && new.makeExam() == null)
        new.copy(title = "  Chemistry  ").makeExam()!!.title shouldBe "Chemistry"
    }

    @Test fun endMustBeAfterStartAndNeedsStart() {
        var draft = new.copy(title = "X").withHasEnd(true)
        expect(!draft.hasEnd) // no start yet
        draft = draft.withHasStart(true).copy(start = time("10:00")).withHasEnd(true)
        expect(draft.end > draft.start)
        draft.copy(end = time("09:00")).issues shouldBe listOf(ExamDraft.Issue.endNotAfterStart)
        draft = draft.copy(end = time("11:00"))
        draft.makeExam()!!.let { it.start to it.end } shouldBe (time("10:00") to time("11:00"))
        draft.withHasStart(false).makeExam()!!.let { it.start to it.end } shouldBe (null to null)
    }

    @Test fun blankOptionalsAreAbsentAndEveryFieldIsEditable() {
        val original = exam("Orig").copy(room = "A1", building = "Main", notes = "N", completedAt = Instant.ofEpochSecond(5))
        // Field visibility only shapes summaries, so blank room, building and notes are saved as absent; the rest is kept.
        ExamDraft.of(original).copy(room = "", building = "", notes = "").makeExam() shouldBe original.copy(room = null, building = null, notes = null)
    }

    @Test fun topicsAddRemoveMoveAndClean() {
        var draft = new.copy(title = "T")
        for (text in listOf("a", "b", "c", "")) {
            draft = draft.addingTopic()
            draft = draft.copy(topics = draft.topics.dropLast(1) + draft.topics.last().copy(text = text))
        }
        draft = draft.movingTopics(setOf(0), 3)
        draft.topics.map { it.text } shouldBe listOf("b", "c", "a", "")
        draft = draft.movingTopics(setOf(3), 0)
        draft.topics.map { it.text } shouldBe listOf("", "b", "c", "a")
        draft.topics.map { it.id }.toSet().size shouldBe 4
        draft.removingTopics(setOf(1)).makeExam()!!.topics shouldBe listOf("c", "a")
    }

    @Test fun dirtyComparisonIgnoresTopicIdsAndCounter() {
        val edited = new.addingTopic().removingTopics(setOf(0))
        edited shouldBe new
        expect(edited.copy(title = "x") != new)
    }

    @Test fun customKindIsOfferedAndPreserved() {
        val draft = ExamDraft.of(exam("Viva").copy(kind = ExamKind("viva")))
        draft.kindChoices.last().rawValue shouldBe "viva"
        draft.makeExam()!!.kind.rawValue shouldBe "viva"
    }

    @Test fun overrideIsKept() {
        new.copy(title = "R", reminderOverride = ReminderOverride(isEnabled = false)).makeExam()!!.reminderOverride!!.isEnabled shouldBe false
    }

    @Test fun completeExamMutationMarksDone() {
        val e = exam("Done soon")
        val at = Instant.ofEpochSecond(100)
        expect(DatabaseMutation.completeExam(e.id, at).apply(database(listOf(e)), HybridLogicalClock(0xB2u), at).database.exams[0].isCompleted)
    }
}

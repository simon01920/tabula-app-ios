package sk.simondev.tabula.logic.tasks

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.logic.renderer
import sk.simondev.tabula.logic.EnglishCatalog
import sk.simondev.tabula.logic.editors.EditorEntities
import sk.simondev.tabula.logic.exams.*
import sk.simondev.tabula.logic.newID
import sk.simondev.tabula.logic.samples.SampleScenarios
import sk.simondev.tabula.logic.tasks.TaskDraft.DueMode
import java.time.Instant

// The grouped Tasks list, the quick-entry defaults, the exam "When" mapping and the exam actions by date.

private val context = CalendarContext(SampleScenarios.timeZone, Weekday.monday)

// Tuesday 13 Oct 2026, 10:20. The calendar week (Monday first) ends on Sunday 18 Oct.
private val today = date("2026-10-13")
private val now = LocalDateTime(today, time("10:20"))
private val lastDay = date("2026-10-18")
private val renderer = renderer()

private fun day(date: String): TaskDue = TaskDue.Date(date(date))
private fun task(
    title: String, due: TaskDue? = null, kind: TaskKind = TaskKind.homework, completed: Instant? = null, subject: EntityID<Subject>? = null,
) = TaskItem(newID(), EditorEntities.placeholderMeta, title, kind, subject, due = due, completedAt = completed)

class TaskSectionTests {
    private fun section(due: TaskDue?, at: LocalDateTime = now, last: LocalDate = lastDay) = TaskListModel.section(task("t", due), at, last)

    @Test fun everyOpenTaskLandsInExactlyOneSection() {
        section(day("2026-10-12")) shouldBe TaskSection.overdue
        section(TaskDue.DateTime(today, time("08:00"))) shouldBe TaskSection.overdue // overdue today: the time has passed
        section(TaskDue.DateTime(today, time("23:59"))) shouldBe TaskSection.today
        section(TaskDue.Date(today)) shouldBe TaskSection.today
        section(day("2026-10-14")) shouldBe TaskSection.tomorrow
        section(day("2026-10-15")) shouldBe TaskSection.thisWeek
        section(TaskDue.Date(lastDay)) shouldBe TaskSection.thisWeek // the last day of the week is still this week
        section(day("2026-10-19")) shouldBe TaskSection.later
        section(null) shouldBe TaskSection.noDate
        section(TaskDue.Unknown(JSONValue.Null)) shouldBe TaskSection.noDate
        TaskListModel.section(task("done", TaskDue.Date(today), completed = Instant.EPOCH), now, lastDay) shouldBe null
        val deleted = task("gone", TaskDue.Date(today)).let { it.copy(meta = it.meta.copy(isDeleted = true)) }
        TaskListModel.section(deleted, now, lastDay) shouldBe null
    }

    @Test fun tomorrowIsThisWeekOnlyBeforeTheWeekEnds() {
        // On the last day of the week, tomorrow is next week: it is "Tomorrow", and the day after is "Later".
        val sunday = LocalDateTime(lastDay, time("09:00"))
        section(day("2026-10-19"), sunday) shouldBe TaskSection.tomorrow
        section(day("2026-10-20"), sunday) shouldBe TaskSection.later
        TaskListModel.lastDayOfWeek(today, context) shouldBe lastDay
        TaskListModel.lastDayOfWeek(today, CalendarContext(SampleScenarios.timeZone, Weekday.sunday)) shouldBe date("2026-10-17")
    }

    @Test fun midnightRolloverAndDSTMoveTasksByCalendarDay() {
        // 25 Oct 2026: clocks go back at 03:00 (a 25-hour day). A task due Mon 26 Oct is "Tomorrow" at 00:30 CEST on the 25th and "Today"
        // at 00:30 on the 26th: the section follows the wall-clock date.
        fun local(iso: String) = context.local(Instant.parse(iso))
        val before = local("2026-10-24T22:30:00Z")
        val lateOn25th = local("2026-10-25T22:30:00Z")
        val after = local("2026-10-25T23:30:00Z")
        listOf(before, lateOn25th, after).map { it.date } shouldBe listOf("2026-10-25", "2026-10-25", "2026-10-26").map(::date)
        section(day("2026-10-26"), before, date("2026-10-25")) shouldBe TaskSection.tomorrow
        section(day("2026-10-26"), lateOn25th, date("2026-10-25")) shouldBe TaskSection.tomorrow
        section(day("2026-10-26"), after, date("2026-11-01")) shouldBe TaskSection.today
        // Spring forward (29 Mar 2026): the same holds across the 23-hour day (23:30 CEST on the 29th).
        section(day("2026-03-30"), local("2026-03-29T21:30:00Z"), date("2026-03-29")) shouldBe TaskSection.tomorrow
    }

    @Test fun groupsAreOrderedSortedAndFiltered() {
        val maths = newID<Subject>()
        val list = listOf(
            task("later", day("2026-11-02")), task("none"), task("late-today", TaskDue.Date(today), subject = maths), task("mon", day("2026-10-12")),
            task("tomorrow", day("2026-10-14"), TaskKind.todo), task("week-b", day("2026-10-16")), task("week-a", day("2026-10-15")),
            task("done", completed = Instant.EPOCH),
        )
        val groups = TaskListModel.sections(list, now, lastDay)
        groups.map { it.section } shouldBe TaskSection.entries
        groups[3].tasks.map { it.title } shouldBe listOf("week-a", "week-b")
        TaskListModel.sections(list, now, lastDay, subjectFilter = maths).map { it.section } shouldBe listOf(TaskSection.today)
        TaskListModel.sections(list, now, lastDay, kindFilter = TaskKind.todo).map { it.section } shouldBe listOf(TaskSection.tomorrow)
        TaskListModel.sections(emptyList(), now, lastDay) shouldBe emptyList()
        TaskListModel.completedTasks(list, now).map { it.title } shouldBe listOf("done")
        TaskListModel.completedTasks(list, now, kindFilter = TaskKind.todo) shouldBe emptyList()
    }

    @Test fun segmentsMapToAnchors() {
        val groups = TaskListModel.sections(listOf(task("o", day("2026-10-12")), task("l", day("2026-11-02"))), now, lastDay)
        TaskListModel.anchor(TaskSegment.overdue, groups) shouldBe TaskListAnchor.Section(TaskSection.overdue)
        TaskListModel.anchor(TaskSegment.today, groups) shouldBe null // empty: stay at the top
        TaskListModel.anchor(TaskSegment.upcoming, groups) shouldBe TaskListAnchor.Section(TaskSection.later)
        TaskListModel.anchor(TaskSegment.completed, groups) shouldBe TaskListAnchor.Completed
    }

    @Test fun dueLabelIsHiddenWhenItEqualsTheSection() {
        fun describe(due: TaskDue) = TaskDueDescription.make(due, today)!!
        val todayPlain = describe(TaskDue.Date(today))
        val tomorrow = describe(day("2026-10-14"))
        val overdue = describe(day("2026-10-11"))
        todayPlain.line(TaskSection.today) shouldBe null
        describe(TaskDue.DateTime(today, time("23:30"))).line(TaskSection.today) shouldBe TaskDueDescription.Line.TimeOnly(time("23:30"))
        tomorrow.line(TaskSection.tomorrow) shouldBe null
        todayPlain.line(TaskSection.overdue) shouldBe TaskDueDescription.Line.Full(todayPlain) // overdue today keeps "Today, 8:00"
        overdue.line(TaskSection.overdue) shouldBe TaskDueDescription.Line.Full(overdue)
        tomorrow.line(null) shouldBe TaskDueDescription.Line.Full(tomorrow)
    }

    @Test fun repeatIsOneLine() {
        fun line(rule: RepeatRule) = TaskRepeatSummary.of(rule)!!.line(renderer)
        line(RepeatRule(RepeatFrequency.weekly, 1, setOf(Weekday.tuesday))) shouldBe "Weekly on Tuesday"
        val biweekly = RepeatRule(RepeatFrequency.weekly, 2, setOf(Weekday.wednesday, Weekday.monday), date("2027-01-31"))
        line(biweekly) shouldBe "Every 2 weeks on Monday and Wednesday"
        TaskRepeatSummary.of(biweekly)!!.untilText(renderer) shouldBe "Until 31 Jan 2027"
        line(RepeatRule(RepeatFrequency.daily)) shouldBe "Every day"
        line(RepeatRule(RepeatFrequency.weekly, 3)) shouldBe "Every 3 weeks"
    }
}

class TaskQuickEntryTests {
    private val maths = newID<Subject>()
    private val next = NextLesson(date("2026-10-16"), time("09:00"), newID())
    private val tomorrow = date("2026-10-14")
    private fun draft(subject: EntityID<Subject>?, lesson: NextLesson?) = TaskQuickEntry.initialDraft(newID(), today, newID(), subject, lesson)

    private fun assert(draft: TaskDraft, kind: TaskKind, mode: DueMode, date: LocalDate) =
        Triple(draft.kind, draft.dueMode, draft.dueDate) shouldBe Triple(kind, mode, date)

    @Test fun homeworkWithASubjectDefaultsToTheNextLesson() {
        val made = draft(maths, next)
        assert(made, TaskKind.homework, DueMode.nextLesson, next.date)
        made.nextLesson shouldBe next
        TaskQuickEntry.choice(made, today) shouldBe QuickDue.nextLesson
        made.issues shouldBe listOf(TaskDraft.Issue.titleEmpty) // Add stays disabled without a title
        val task = made.copy(title = "  Ex. 4  ").makeTask(Instant.EPOCH)!!
        task.title shouldBe "Ex. 4"
        task.due shouldBe day("2026-10-16")
        task.linkedLesson?.lessonID shouldBe next.lessonID
    }

    @Test fun withoutASubjectItIsATodoDueTomorrow() {
        val made = draft(null, next) // a lesson without a subject is ignored
        assert(made, TaskKind.todo, DueMode.date, tomorrow)
        TaskQuickEntry.choice(made, today) shouldBe QuickDue.tomorrow
        TaskQuickEntry.options(null) shouldBe listOf(QuickDue.tomorrow, QuickDue.date)
        TaskQuickEntry.options(next) shouldBe listOf(QuickDue.nextLesson, QuickDue.tomorrow, QuickDue.date)
    }

    @Test fun untouchedTypeAndDueFollowTheSubject() {
        val made = draft(null, null).quickChoosingSubject(maths, next, today, followKind = true, followDue = true)
        assert(made, TaskKind.homework, DueMode.nextLesson, next.date)
        made.nextLesson shouldBe next
        val without = made.quickChoosingSubject(null, null, today, followKind = true, followDue = true)
        assert(without, TaskKind.todo, DueMode.date, tomorrow)
        without.subjectID shouldBe null
    }

    @Test fun chosenTypeAndDueAreKept() {
        var made = draft(maths, next).quickChoosingKind(TaskKind.assignment, next, today, followDue = false)
        assert(made, TaskKind.assignment, DueMode.nextLesson, next.date) // the user chose the due: it stays
        made = made.quickChoosingKind(TaskKind.todo, next, today, followDue = true)
        assert(made, TaskKind.todo, DueMode.date, tomorrow)
        made = made.quickApplying(QuickDue.date, next, today).copy(dueDate = date("2026-10-30"))
        TaskQuickEntry.choice(made, today) shouldBe QuickDue.date
        // A chosen "next lesson" follows a new subject; when that subject has none it falls back to tomorrow.
        val follow = draft(maths, next).quickChoosingSubject(newID(), null, today, followKind = false, followDue = false)
        assert(follow, TaskKind.homework, DueMode.date, tomorrow)
        TaskQuickEntry.kinds shouldBe listOf(TaskKind.homework, TaskKind.todo, TaskKind.assignment)
    }
}

class ExamWhenTests {
    private val examDay = date("2026-10-20")

    private fun lesson(name: String, start: String, end: String, status: ResolvedLesson.Status = ResolvedLesson.Status.scheduled): ResolvedLesson {
        val id = newID<Lesson>()
        return ResolvedLesson(
            OccurrenceID.lesson(id, on = examDay), ResolvedLesson.Source.Lesson(id), newID(), examDay,
            SubjectSummary(newID(), name, color = ColorValue.white), time(start), time(end), context.date(examDay, time(start)),
            context.date(examDay, time(end)), status = status,
        )
    }

    private val choices = ExamLessonChoice.choices(listOf(
        lesson("B", "09:55", "10:40"), lesson("A", "08:00", "08:45"), lesson("C", "11:00", "11:45", ResolvedLesson.Status.cancelled),
    ))
    private fun exam(date: LocalDate = examDay) = Exam(newID(), EditorEntities.placeholderMeta, title = "T", date = date)

    @Test fun choicesSkipCancelledLessonsAndSortByStart() {
        choices.map { it.subject.name } shouldBe listOf("A", "B")
    }

    @Test fun modesMapOntoTheExistingFields() {
        var draft = ExamDraft.new(newID(), today, null)
        expect(draft.timeMode == ExamTimeMode.allDay && !draft.hasStart)
        draft = draft.withTimeMode(ExamTimeMode.custom, choices)
        expect(draft.timeMode == ExamTimeMode.custom && draft.hasStart)
        draft = draft.withTimeMode(ExamTimeMode.lesson, choices)
        expect(draft.timeMode == ExamTimeMode.lesson && draft.start == time("08:00") && draft.end == time("08:45") && draft.hasEnd)
        draft.subjectID shouldBe choices[0].subject.id // an exam without a subject takes the lesson's
        draft = draft.copy(title = "Maths")
        draft.makeExam()!!.let { it.start to it.end } shouldBe (time("08:00") to time("08:45"))
        draft = draft.choosingLesson(choices[1])
        expect(draft.start == time("09:55") && draft.end == time("10:40") && draft.subjectID == choices[0].subject.id)
        draft = draft.withTimeMode(ExamTimeMode.allDay, choices)
        draft.makeExam()!!.let { it.start to it.end } shouldBe (null to null)
        expect(!draft.hasEnd)
    }

    @Test fun lessonModeIsOnlyOfferedWithLessons() {
        val draft = ExamDraft.new(newID(), today, null)
        draft.availableTimeModes(emptyList()) shouldBe listOf(ExamTimeMode.custom, ExamTimeMode.allDay)
        draft.availableTimeModes(choices) shouldBe ExamTimeMode.entries
        draft.withTimeMode(ExamTimeMode.lesson, emptyList()).timeMode shouldBe ExamTimeMode.allDay // nothing to take times from: unchanged
        expect(ExamTimeMode.lesson in draft.choosingLesson(choices[0]).availableTimeModes(emptyList())) // never vanishes under the user
    }

    @Test fun aStoredExamOpensOnTheLessonItMatchesAndAChangedDateFallsBackToCustom() {
        var draft = ExamDraft.of(exam().copy(start = time("09:55"), end = time("10:40")))
        draft.timeMode shouldBe ExamTimeMode.custom
        draft = draft.syncingTimeMode(choices)
        draft.timeMode shouldBe ExamTimeMode.lesson
        draft.chosenLessonID shouldBe choices[1].id
        draft = draft.syncingTimeMode(emptyList()) // the date changed to a day without that lesson
        expect(draft.timeMode == ExamTimeMode.custom && draft.start == time("09:55") && draft.end == time("10:40"))
        ExamDraft.of(exam()).syncingTimeMode(choices).timeMode shouldBe ExamTimeMode.allDay
    }

    @Test fun doneActionDependsOnTheExamDate() {
        ExamCompletionAction.of(examDay, date("2026-10-19")) shouldBe ExamCompletionAction.moveToHistory
        ExamCompletionAction.of(examDay, examDay) shouldBe ExamCompletionAction.takenIt
        ExamCompletionAction.of(examDay, date("2026-10-21")) shouldBe ExamCompletionAction.takenIt
        expect(ExamCompletionAction.takenIt.isPrimaryButton && !ExamCompletionAction.moveToHistory.isPrimaryButton)
        ExamCompletionAction.allKeys shouldBe listOf("exams.action.takenIt", "exams.action.moveToHistory")
        EnglishCatalog.missing(ExamCompletionAction.allKeys + ExamTimeMode.entries.map { it.l10nKey } + ExamWhen.allKeys +
            ExamDraft.Issue.entries.map { it.l10nKey } + ExamKind.knownValues.map { "exams.kind.$it" }) shouldBe emptyList()
    }

    @Test fun relativeTimeIsOnlyShownWithinTwoWeeks() {
        fun shows(days: Int) = ExamRow(exam(today.adding(days = days)), null, today).showsRelativeTime
        listOf(14, 15, 91, 0, -3, -40).map(::shows) shouldBe listOf(true, false, false, true, true, false)
        ExamUrgency.entries.filter { it.emphasisSymbolName != null } shouldBe listOf(ExamUrgency.soon, ExamUrgency.tomorrow, ExamUrgency.today)
    }

    @Test fun roomBuildingAndNotesAreSavedWhateverTheVisibilitySays() {
        val saved = ExamDraft.of(exam(today).copy(room = "A1")).copy(building = " Main ", notes = "Bring ID").makeExam()!!
        Triple(saved.room, saved.building, saved.notes) shouldBe Triple("A1", "Main", "Bring ID")
    }
}

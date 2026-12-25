package sk.simondev.tabula.logic.tasks

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.logic.renderer
import sk.simondev.tabula.logic.EnglishCatalog
import sk.simondev.tabula.logic.editors.EditorEntities
import sk.simondev.tabula.logic.launch.SeedKind
import sk.simondev.tabula.logic.newID
import sk.simondev.tabula.logic.samples.SampleScenarios
import sk.simondev.tabula.logic.tasks.TaskDraft.DueMode
import sk.simondev.tabula.logic.tasks.TaskDraft.Issue
import sk.simondev.tabula.logic.tasks.TaskDraft.RepeatMode
import java.time.Instant
import java.util.Locale

private val today = date("2026-10-13")
private val now = LocalDateTime(today, time("10:20"))
private val renderer = renderer()
private val meta = EditorEntities.placeholderMeta
private val someInstant = Instant.ofEpochSecond(1_000)

private fun due(date: String, time: String? = null): TaskDue =
    if (time == null) TaskDue.Date(date(date)) else TaskDue.DateTime(date(date), time(time))

private fun task(
    title: String, due: TaskDue? = null, priority: TaskPriority = TaskPriority.normal, completed: Instant? = null,
    subject: EntityID<Subject>? = null, subtasks: List<Subtask> = emptyList(), repeatRule: RepeatRule? = null,
) = TaskItem(
    newID(), meta, title, subjectID = subject, due = due, priority = priority, repeatRule = repeatRule, completedAt = completed, subtasks = subtasks,
)

class TaskListModelTests {
    private val unknown = TaskDue.Unknown(JSONValue.Null)

    @Test fun classifiesIntoDisjointSegments() {
        val cases = listOf(
            due("2026-10-12") to TaskSegment.overdue, due("2026-10-13") to TaskSegment.today, due("2026-10-13", "08:00") to TaskSegment.overdue,
            due("2026-10-13", "23:59") to TaskSegment.today, due("2026-10-14") to TaskSegment.upcoming, null to TaskSegment.upcoming,
            unknown to TaskSegment.upcoming,
        )
        for ((due, segment) in cases) expect(TaskListModel.segment(task("a", due), now) == segment, "$due")
        TaskListModel.segment(task("a", due("2026-10-01"), completed = someInstant), now) shouldBe TaskSegment.completed
    }

    @Test fun tombstonesAreSkippedAndCountsFollowTheFilter() {
        val maths = newID<Subject>()
        val list = listOf(
            task("a", due("2026-10-13"), subject = maths), task("b", due("2026-10-13")),
            task("gone", due("2026-10-13")).copy(meta = meta.copy(isDeleted = true)), task("c", due("2026-10-01")), task("d", completed = someInstant),
        )
        val all = TaskListModel.counts(list, now)
        all shouldBe TaskSegmentCounts(today = 2, upcoming = 0, overdue = 1, completed = 1)
        listOf(all.open, all.total, all[TaskSegment.overdue]) shouldBe listOf(3, 4, 1)
        TaskListModel.counts(list, now, subjectFilter = maths) shouldBe TaskSegmentCounts(today = 1)
    }

    @Test fun sortsByDueOrPriorityWithUndatedLast() {
        val list = listOf(
            task("undated", priority = TaskPriority.high), task("late", due("2026-10-20"), TaskPriority.urgent),
            task("early", due("2026-10-14"), TaskPriority.low),
        )
        TaskListModel.tasks(TaskSegment.upcoming, list, now, sort = TaskSort.due).map { it.title } shouldBe listOf("early", "late", "undated")
        TaskListModel.tasks(TaskSegment.upcoming, list, now, sort = TaskSort.priority).map { it.title } shouldBe listOf("late", "undated", "early")
    }

    @Test fun completedAreNewestFirstAndFilterSubjectsAreUsedOnly() {
        val old = task("old", completed = Instant.ofEpochSecond(100))
        val new = task("new", completed = Instant.ofEpochSecond(200))
        TaskListModel.tasks(TaskSegment.completed, listOf(old, new), now).map { it.title } shouldBe listOf("new", "old")
        val used = Subject(newID(), meta, newID(), "Maths", color = ColorValue.white)
        val unused = used.copy(id = newID(), name = "Art")
        TaskListModel.filterSubjects(listOf(task("x", subject = used.id)), listOf(unused, used), listOf(used.timetableID), Locale.US)
            .map { it.name } shouldBe listOf("Maths")
    }
}

class TaskRowModelTests {
    @Test fun dueDescriptions() {
        fun make(due: TaskDue?) = TaskDueDescription.make(due, today)
        make(null) shouldBe null
        make(TaskDue.Unknown(JSONValue.Null)) shouldBe null
        make(due("2026-10-13"))!!.kind shouldBe TaskDueDescription.Kind.Today
        make(due("2026-10-14", "08:00"))!!.catalogKey shouldBe "tasks.due.tomorrowAt"
        make(due("2026-10-16"))!!.kind shouldBe TaskDueDescription.Kind.InDays(3)
        make(due("2026-10-30"))!!.kind shouldBe TaskDueDescription.Kind.OnDate(date("2026-10-30"))
        val overdue = make(due("2026-10-10", "08:00"))!!
        overdue.kind shouldBe TaskDueDescription.Kind.OverdueDays(3)
        overdue.time shouldBe null
        overdue.catalogKey shouldBe "tasks.due.overdueDays"
        make(due("2026-10-13", "08:05"))!!.text(renderer) shouldBe "Today, 8:05"
        make(due("2026-10-14"))!!.text(renderer) shouldBe "Tomorrow"
        // A far date of this year has no year; next year's keeps it.
        val thisYear = make(due("2026-10-30"))!!.text(renderer)
        expect("30" in thisYear && "2026" !in thisYear, thisYear)
        expect("2027" in make(due("2027-01-05"))!!.text(renderer))
    }

    @Test fun absentFieldsAndBadges() {
        val plain = TaskRowModel.of(task("plain"), emptyMap(), now)
        expect(plain.subject == null && plain.due == null && !plain.showsPriorityBadge && plain.subtasksTotal == 0)
        expect(plain.attachmentCount == 0 && !plain.repeats && !plain.isOverdue)
        val subtasks = listOf(
            Subtask(newID(), meta, "s", completedAt = someInstant), Subtask(newID(), meta, "t"), Subtask(newID(), meta.copy(isDeleted = true), "dead"),
        )
        val busy = TaskRowModel.of(
            task("busy", due("2026-10-12"), TaskPriority.urgent, subtasks = subtasks, repeatRule = RepeatRule(RepeatFrequency.daily)), emptyMap(), now,
        )
        expect(busy.subtasksDone == 1 && busy.subtasksTotal == 2 && busy.repeats && busy.isOverdue)
        busy.priorityBadgeKey shouldBe "tasks.priority.urgent"
    }

    @Test fun oneSentenceAccessibilityLabel() {
        fun label(task: TaskItem) = TaskRowModel.of(task, emptyMap(), now).accessibilityLabel(renderer)
        label(task("Essay", due("2026-10-14"), TaskPriority.high)) shouldBe "Essay, due Tomorrow, high priority"
        label(task("Late", due("2026-10-10"))) shouldBe "Late, 3 days overdue"
        label(task("Done", completed = someInstant)) shouldBe "Done, completed"
    }

    @Test fun everyKeyIsInTheCatalog() {
        EnglishCatalog.missing(TaskL10nKeys.allKeys) shouldBe emptyList()
        TaskL10nKeys.kind(TaskKind("fromTheFuture")) shouldBe null
    }
}

class TaskDraftTests {
    private fun newDraft(title: String = "x") = TaskDraft.new(newID(), today, null).copy(title = title)

    @Test fun newDraftDefaultsToTomorrowAndNeedsATitle() {
        val draft = newDraft("")
        expect(draft.isNew && draft.dueMode == DueMode.date && draft.dueDate == date("2026-10-14") && draft.kind == TaskKind.todo)
        draft.issues shouldBe listOf(Issue.titleEmpty)
        expect(!draft.canSave && draft.makeTask(someInstant) == null)
        val made = draft.copy(title = "  Read chapter 3  ").makeTask(someInstant)!!
        made.title shouldBe "Read chapter 3"
        made.due shouldBe due("2026-10-14")
        made.notes shouldBe null
    }

    @Test fun nextLessonDueNeedsASubjectAndAResolvedLesson() {
        var draft = newDraft().withDueMode(DueMode.nextLesson)
        draft.issues shouldBe listOf(Issue.nextLessonNeedsSubject)
        draft = draft.withSubject(newID())
        draft.issues shouldBe listOf(Issue.nextLessonNotFound)
        val lessonID = newID<Lesson>()
        draft = draft.copy(nextLesson = NextLesson(date("2026-10-15"), time("08:55"), lessonID))
        draft.issues shouldBe emptyList()
        val made = draft.makeTask(someInstant)!!
        made.due shouldBe due("2026-10-15")
        made.linkedLesson shouldBe LessonLink(lessonID, date("2026-10-15"))
        // Changing the subject drops the resolved lesson again.
        draft = draft.withSubject(newID())
        draft.nextLesson shouldBe null
        // Switching to a plain date clears the link.
        draft.withDueMode(DueMode.date).makeTask(someInstant)!!.linkedLesson shouldBe null
    }

    @Test fun repeatValidationAndRule() {
        var draft = newDraft().withRepeatMode(RepeatMode.weekly).togglingWeekday(Weekday.monday).togglingWeekday(Weekday.wednesday)
            .copy(repeatInterval = 2, hasUntil = true, until = date("2026-10-01"))
        draft.issues shouldBe listOf(Issue.untilBeforeDue)
        draft = draft.copy(until = date("2027-01-31"))
        draft.makeTask(someInstant)!!.repeatRule shouldBe
            RepeatRule(RepeatFrequency.weekly, 2, setOf(Weekday.monday, Weekday.wednesday), date("2027-01-31"))
        draft = draft.withDueMode(DueMode.none)
        draft.issues shouldBe listOf(Issue.repeatNeedsDue)
        draft = draft.withRepeatMode(RepeatMode.daily)
        draft.repeatWeekdays.size shouldBe 2 // kept in the draft…
        draft = draft.withDueMode(DueMode.date).copy(hasUntil = false)
        draft.makeTask(someInstant)!!.repeatRule shouldBe RepeatRule(RepeatFrequency.daily, 2) // …but not stored
    }

    @Test fun subtasksAddReorderDeleteAndTombstonesStayOut() {
        var draft = newDraft()
        draft.addingSubtask("   ", newID()) shouldBe draft
        for (name in listOf("a", "b", "c")) draft = draft.addingSubtask(name, newID())
        draft = draft.movingSubtasks(setOf(0), 3)
        draft.subtasks.map { it.title } shouldBe listOf("b", "c", "a")
        draft = draft.movingSubtasks(setOf(2), 0)
        draft.subtasks.map { it.title } shouldBe listOf("a", "b", "c")
        draft = draft.removingSubtasks(setOf(1))
        draft = draft.copy(subtasks = draft.subtasks.mapIndexed { index, subtask -> if (index == 0) subtask.copy(isDone = true) else subtask })
        val made = draft.makeTask(someInstant)!!.subtasks
        made.map { it.title } shouldBe listOf("a", "c")
        made.map { it.sortIndex } shouldBe listOf(0, 1)
        made.map { it.completedAt } shouldBe listOf(someInstant, null)
    }

    @Test fun editingKeepsUnknownValuesAndExistingChildren() {
        val completed = Instant.ofEpochSecond(50)
        val original = task(
            "Old", TaskDue.Unknown(JSONValue.Text("future")), repeatRule = RepeatRule(RepeatFrequency("yearly")),
            subtasks = listOf(Subtask(newID(), meta, "s", completedAt = completed)),
        ).copy(notes = "n")
        val draft = TaskDraft.of(original, today).copy(title = "New")
        expect(!draft.isNew && draft.dueMode == DueMode.none && draft.repeatMode == RepeatMode.none && draft.canSave)
        val made = draft.makeTask(someInstant)!!
        made shouldBe original.copy(title = "New") // the completion instant of an untouched subtask is kept, too
        draft.withDueMode(DueMode.date).makeTask(someInstant)!!.due shouldBe TaskDue.Date(draft.dueDate)
    }

    @Test fun existingNextLessonLinkRoundTrips() {
        val link = LessonLink(newID(), date("2026-10-15"))
        val original = task("Linked", due("2026-10-15")).copy(linkedLesson = link)
        val draft = TaskDraft.of(original, today)
        draft.dueMode shouldBe DueMode.nextLesson
        draft.issues shouldBe listOf(Issue.nextLessonNeedsSubject)
        val withSubject = TaskDraft.of(original.copy(subjectID = newID()), today)
        withSubject.issues shouldBe emptyList()
        withSubject.makeTask(someInstant)!!.linkedLesson shouldBe link
    }
}

class TaskNextLessonTests {
    @Test fun findsTheNextNonCancelledLessonOfASubject() {
        val database = SampleScenarios.make(SeedKind.secondary).database!!
        val context = CalendarContext(SampleScenarios.timeZone, Weekday.monday)
        val resolver = ScheduleResolver.of(database, database.timetables[0].id, context)!!
        val subject = database.subjects.first { it.shortName == "MAT" }
        val found = NextLessonResolver.find(subject.id, resolver, SampleScenarios.referenceNow)!!
        fun entries(date: LocalDate) =
            resolver.day(date).entries.filter { it.subject.id == subject.id && it.status != ResolvedLesson.Status.cancelled }
        expect(found.date >= today && found.startTime != null)
        expect(entries(found.date).any { it.startTime == found.startTime })
        // Nothing earlier than `found` qualifies.
        for (offset in 0..<today.days(to = found.date)) {
            expect(entries(today.adding(days = offset)).none { it.start > SampleScenarios.referenceNow })
        }
        NextLessonResolver.find(newID(), resolver, SampleScenarios.referenceNow) shouldBe null
    }

    @Test fun subtaskToggleAndRepeatSummary() {
        val sub = Subtask(newID(), meta, "s")
        val base = task("t", subtasks = listOf(sub))
        val done = TaskEdits.togglingSubtask(sub.id, base, someInstant)!!
        done.subtasks[0].completedAt shouldBe someInstant
        TaskEdits.togglingSubtask(sub.id, done, someInstant)!!.subtasks[0].completedAt shouldBe null
        TaskEdits.togglingSubtask(newID(), base, someInstant) shouldBe null
        val summary = TaskRepeatSummary.of(RepeatRule(RepeatFrequency.weekly, 2, setOf(Weekday.wednesday, Weekday.monday), date("2027-01-31")))!!
        summary.line(renderer) shouldBe "Every 2 weeks on Monday and Wednesday"
        summary.untilText(renderer) shouldBe "Until 31 Jan 2027"
        TaskRepeatSummary.of(RepeatRule(RepeatFrequency("yearly"))) shouldBe null
        TaskRepeatSummary.of(null) shouldBe null
    }
}

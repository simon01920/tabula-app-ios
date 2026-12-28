package sk.simondev.tabula.logic.state

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.PlannedNotification
import sk.simondev.tabula.core.reminders.ReminderPlanner
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.study.StudySession
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.logic.*
import sk.simondev.tabula.logic.components.LessonWorkIndex
import sk.simondev.tabula.logic.editors.*
import sk.simondev.tabula.logic.exams.*
import sk.simondev.tabula.logic.grades.*
import sk.simondev.tabula.logic.onboarding.SampleContent
import sk.simondev.tabula.logic.reminders.*
import sk.simondev.tabula.logic.samples.*
import sk.simondev.tabula.logic.tasks.*
import sk.simondev.tabula.logic.widgets.*
import java.time.Instant
import java.util.Locale

// Student tools above core: deletions, the plan sheet, session texts, the grade pages and the grade editor.

private val today = SampleScenarios.today // Tue 2026-10-13
private val now = LocalDateTime(today, time("10:20"))
private val database = SampleScenarios.secondary().database

private fun subject(short: String) = database.subjects.first { it.shortName == short }
private val chemistryTest = database.exams.first { it.subjectID == subject("CHE").id }
private fun apply(mutation: DatabaseMutation, to: TabulaDatabase) = Store(to, 0xAB).apply(mutation)
private fun errors(database: TabulaDatabase) = database.validate().filter { it.severity == ValidationIssue.Severity.error }
private fun tag(name: String): Locale = Locale.forLanguageTag(name)

class StudyPlanUITests {
    private fun draft(exam: Exam) = StudyPlanDraft.of(exam, database, ScheduleResolver.all(database, sampleContext), now)

    @Test fun changingThePlanReplacesOpenSessionsOnly() {
        StudySessions.open(chemistryTest.id, database).size shouldBe 3
        val first = draft(chemistryTest)
        expect(first.replacesPlan && first.options.sessionCount == 3 && first.options.minutes == 45)
        val draft = first.copy(options = first.options.copy(sessionCount = 5, minutes = 60))
        expect(draft.plan.sessions.size == 5 && draft.plan.sessions.last().date == date("2026-10-21"))
        val changed = apply(draft.mutation!!, database)
        val (done, open) = StudySessions.tasks(chemistryTest.id, changed).partition { it.isCompleted }
        expect(done.size == 1 && open.size == 5)
        expect(open.all { it.durationMinutes == 60 && it.title.startsWith("alk") })
        errors(changed) shouldBe emptyList()
        expectThrows<MutationError> { apply(DatabaseMutation.setStudyPlan(newID(), emptyList()), database) }
    }

    @Test fun aNewPlanHasOneSessionPerTopic() {
        val biology = database.exams.first { it.subjectID == subject("BIO").id }
        val first = draft(biology)
        expect(!first.replacesPlan && first.options.sessionCount == 5) // no topics
        StudySessions.rows(first.plan, renderer()).first().title shouldBe "Whole exam"
        draft(biology.copy(date = today)).mutation shouldBe null
    }

    @Test fun deletingTheExamDeletesOpenSessionsAndUnlinksTheRest() {
        val linked = database.grades.first { it.subjectID == chemistryTest.subjectID }.copy(examID = chemistryTest.id)
        val deleted = apply(DatabaseMutation.deleteExam(chemistryTest.id), apply(DatabaseMutation.upsert(linked), database))
        StudySessions.tasks(chemistryTest.id, deleted) shouldBe emptyList()
        deleted.tasks.filter { it.kind == TaskKind.study && !it.isDeleted }.map { it.isCompleted } shouldBe listOf(true)
        expect(deleted.grades.first { it.id == linked.id }.let { it.examID == null && !it.isDeleted })
        expect(deleted.validate().none { it.field == "examID" })
    }

    @Test fun finishingTheExamDeletesItsOpenSessionsOnly() {
        val done = apply(DatabaseMutation.completeExam(chemistryTest.id, Instant.ofEpochSecond(1_792_000_000)), database)
        StudySessions.tasks(chemistryTest.id, done).map { it.isCompleted } shouldBe listOf(true)
        expect(done.exams.first { it.id == chemistryTest.id }.isCompleted)
    }

    @Test fun aSessionShowsItsRangeEverywhereAndIsNotOverdueBeforeItsEnd() {
        val session = StudySession(today, time("10:00"), time("10:45"), "alkány").task(newID(), EditorEntities.placeholderMeta, chemistryTest)
        fun segment(clock: String) = TaskListModel.segment(session, LocalDateTime(today, time(clock)))
        segment("10:20") shouldBe TaskSegment.today
        segment("10:45") shouldBe TaskSegment.today
        segment("10:46") shouldBe TaskSegment.overdue

        val renderer = renderer()
        val range = renderer.formatter.timeRange(time("10:00"), time("10:45"))
        val row = TaskRowModel.of(session, emptyMap(), now)
        row.due?.text(renderer) shouldBe "Today, $range"
        row.dueLine(TaskSection.today) shouldBe TaskDueDescription.Line.TimeOnly(time("10:45"), from = time("10:00"))
        row.accessibilityParts(renderer) shouldBe listOf("alkány", "Today, $range") // no "due"
        val detail = TaskDetailModel.of(session, emptyMap(), now)
        expect(detail.kindKey == "tasks.kind.study" && detail.row.due?.start == time("10:00"))

        val db = database.copy(tasks = database.tasks + session)
        val snapshot = W.build(db)
        val due = snapshot.tasks.first { it.id == session.id.uuid }
        val line = HomeworkPresenter(renderer, sampleContext).taskLine(due, isOverdue = false, today = today)
        expect(line.dueText == "Today, $range" && "due" !in line.accessibilityLabel)
        TabulaJSON.decode(WidgetSnapshot.DueTask, TabulaJSON.encode(due)) shouldBe due
        // Revision is no work "for" the lesson of that subject and day.
        LessonWorkIndex.make(resolver(db).day(today).entries, listOf(session), emptyList()) shouldBe LessonWorkIndex.empty
    }

    @Test fun rowsNameTopicDateAndState() {
        val rows = StudySessions.rows(chemistryTest.id, database, now, renderer())
        rows.map { it.title } shouldBe listOf("alkány", "alkény", "alkány", "alkény")
        expect(rows.map { it.isCompleted } == listOf(true, false, false, false) && rows.none { it.isOverdue })
        expect(rows[0].accessibilityLabel.endsWith("completed") && rows[0].taskID != null)
    }

    @Test fun theEditorKeepsKindLinkAndLength() {
        val session = StudySessions.tasks(chemistryTest.id, database)[1]
        val saved = TaskDraft.of(session, today).copy(title = "alkény a alkíny").makeTask(SampleScenarios.referenceNow)!!
        expect(saved.kind == TaskKind.study && saved.examID == session.examID && saved.studyStart == session.studyStart)
        expect(TaskKind.study !in TaskQuickEntry.kinds && TaskL10nKeys.kindHint(TaskKind.study) == null)
    }
}

class GradeUITests {
    private val id = database.timetables[0].id

    @Test fun pageAndSubjectPage() {
        val model = GradesModel.make(database, id, today, renderer())
        expect(model.period == GradePeriod.term && model.periods == GradePeriod.entries.toList() && model.hasAnyGrade)
        model.rows.map { it.subject.shortName } shouldBe listOf("ANJ", "BIO", "CHE", "DEJ", "FYZ", "MAT", "SJL")
        model.rows.map { it.averageText } shouldBe listOf("1.00", "1.00", "2.33", "1.00", "2.33", "1.33", "1.67")
        model.overallText shouldBe "1.52" // (5/3 + 4/3 + 1 + 7/3 + 7/3 + 1 + 1) / 7
        model.rows[5].accessibilityLabel shouldBe "Matematika, average 1.33, 2 grades"
        val german = GradesModel.make(database, id, today, renderer(tag("de-DE")), GradePeriod.all)
        expect(german.overallText == "1,52" && german.period == GradePeriod.all)

        val page = SubjectGradesModel.make(database, subject("MAT"), GradePeriod.term, today, renderer())
        expect(page.averageText == "1.33" && page.rows.map { it.title } == listOf("Ústna odpoveď", "Písomka 1"))
        expect(page.rows.map { it.valueText } == listOf("2", "1") && page.rows.map { it.weightText } == listOf(null, "Weight 2"))
        // After the term: no "This Term", and nothing in the new school year.
        val later = GradesModel.make(database, id, date("2027-09-10"), renderer(), GradePeriod.term)
        expect(later.period == GradePeriod.schoolYear && later.rows.isEmpty() && later.overallText == null && later.hasAnyGrade)
    }

    @Test fun numbersParseWithCommaAndPoint() {
        val good = mapOf("1" to 100, "1.5" to 150, "1,25" to 125, " 92 " to 9200, "0" to 0, "1000" to 100_000, "１，５" to 150)
        for ((text, value) in good) GradeDraft.hundredths(text) shouldBe value
        for (text in listOf("", " ", "a", "1.", ".5", "1.234", "1,000.5", "-1", "1 5", "99999999999999999999", "½")) GradeDraft.hundredths(text) shouldBe null
        for (locale in listOf("en-GB", "sk-SK", "de-CH", "fr-FR", "ja-JP")) for (value in listOf(0, 5, 150, 125, 9150, 100_000)) {
            GradeDraft.hundredths(renderer(tag(locale)).formatter.hundredths(value)) shouldBe value
        }
    }

    @Test fun draftValidatesAndSaves() {
        val empty = GradeDraft.new(today)
        expect(empty.issues == listOf(GradeDraft.Issue.noSubject, GradeDraft.Issue.value) && empty.makeGrade() == null)
        val draft = empty.withSubject(subject("MAT")).copy(valueText = "1,5", weightText = "0")
        draft.issues shouldBe listOf(GradeDraft.Issue.weight)
        val grade = draft.copy(weightText = "0.5").makeGrade()!!
        expect(grade.valueHundredths == 150 && grade.weightHundredths == 50 && grade.title.isEmpty() && grade.date == today)
        val stored = apply(DatabaseMutation.upsert(grade), database)
        expect(stored.grades.size == database.grades.size + 1 && errors(stored).isEmpty())

        // From a finished exam: its title, date and link.
        val exam = database.exams.first { it.date < today }
        val fromExam = GradeDraft.new(today, subject("DEJ"), exam)
        expect(fromExam.title == exam.title && fromExam.date == exam.date && fromExam.examID == exam.id)

        // Edit: numbers in the language's format; deleted meanwhile is not resurrected.
        val opened = GradeDraft.of(grade.copy(examID = exam.id), renderer(tag("sk-SK")).formatter)
        expect(opened.valueText == "1,5" && opened.canSave && !opened.isNew)
        val edit = opened.copy(title = " Ústna ")
        val merged = (edit.gradeForSave(stored = grade) as EditorSaveMerge.Save).entity
        expect(merged.title == "Ústna" && merged.examID == null) // the exam was deleted meanwhile
        edit.gradeForSave(stored = grade.copy(meta = grade.meta.copy(isDeleted = true))) shouldBe EditorSaveMerge.DeletedMeanwhile
        edit.gradeForSave(stored = null) shouldBe EditorSaveMerge.DeletedMeanwhile
    }

    @Test fun subjectAndTimetableDeletionTakeTheGrades() {
        val maths = subject("MAT").id
        TimetableManagement.subjectImpact(maths, database).grades shouldBe 2
        val noMaths = apply(TimetableManagement.deleteSubjectMutation(maths, database), database)
        expect(noMaths.grades.count { it.isDeleted } == 2 && noMaths.grades.size == database.grades.size)

        val two = database.copy(timetables = database.timetables + database.timetables[0].copy(id = newID()))
        TimetableManagement.impact(id, two).grades shouldBe database.grades.size
        val deleted = apply(TimetableManagement.deleteMutation(id, two)!!, two)
        expect(deleted.grades.all { it.isDeleted } && errors(deleted).isEmpty())
    }

    /** One device deletes the subject while another adds a grade to it. */
    @Test fun syncCleansUpGradesOfADeletedSubject() {
        val maths = subject("MAT")
        val remote = apply(TimetableManagement.deleteSubjectMutation(maths.id, database), database)
        val grade = Grade(newID(), EditorEntities.placeholderMeta, maths.timetableID, maths.id, valueHundredths = 100, date = today)
        val merged = apply(DatabaseMutation.mergeRemote(remote), apply(DatabaseMutation.upsert(grade), database))
        expect(merged.grades.first { it.id == grade.id }.isDeleted)
        apply(DatabaseMutation.mergeRemote(remote), merged) shouldBe merged
    }

    @Test fun removingTheSampleTakesGradesAndSessions() {
        val bare = database.copy(grades = emptyList(), tasks = database.tasks.filter { it.kind != TaskKind.study })
        val record = SampleContent.record(id, bare)
        val impact = SampleContent.impact(record, database)
        // 11 grades and 3 open sessions go; the finished one stays without its links.
        expect(impact.addedByUser == database.grades.size + 3 && impact.unlinkedItems == 1)
        val removed = apply(SampleContent.removalMutation(record, database)!!, database)
        expect(removed.grades.all { it.isDeleted })
        val left = removed.tasks.filter { !it.isDeleted }
        expect(left.size == 1 && left[0].isCompleted && left[0].examID == null && left[0].subjectID == null)
    }
}

class ReminderTargetTests {
    @Test fun requestsAndSnoozesCarryTheTarget() {
        val plan = ReminderPlanner.plan(
            ReminderInputBuilder.input(database, sampleContext, SampleScenarios.referenceNow, ReminderPlanningOptions(canScheduleAlarms = false)),
        )
        val builder = ReminderRequestBuilder(renderer())
        val requests = plan.notifications.map(builder::request)
        expect(requests.all { it.filterCriteria != null } && requests.map { it.filterCriteria }.containsAll(listOf("exam", "study")))
        val study = requests.first { it.filterCriteria == "study" }
        expect(study.title == "alkény" && study.body.startsWith("Revision from 15:00 to 15:45"))
        builder.snooze(DeliveredNotification(study), SampleScenarios.referenceNow).filterCriteria shouldBe "study"
        builder.testNotification(SampleScenarios.referenceNow).filterCriteria shouldBe null
        // A plan applied by an older version has no target.
        val old = plan.notifications[0].copy(target = null)
        val json = TabulaJSON.encode(old)
        expect("target" !in String(json))
        TabulaJSON.decode(PlannedNotification, json) shouldBe old
    }
}

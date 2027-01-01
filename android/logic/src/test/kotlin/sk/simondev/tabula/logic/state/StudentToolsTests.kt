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
import sk.simondev.tabula.core.study.studySessionReminder
import sk.simondev.tabula.core.sync.latestTimestamp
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
private fun apply(mutation: DatabaseMutation, to: TabulaDatabase, now: Instant = SampleScenarios.referenceNow, node: Long = 0xAB) =
    Store(to, node, now).apply(mutation)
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
        val changed = apply(DatabaseMutation.setStudyPlan(draft.examID, draft.plan.sessions), database)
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
        draft(biology.copy(date = today)).plan.sessions shouldBe emptyList()
    }

    @Test fun deletingTheExamDeletesOpenSessionsAndUnlinksTheRest() {
        val linked = database.grades.first { it.subjectID == chemistryTest.subjectID }.copy(examID = chemistryTest.id)
        val deleted = apply(DatabaseMutation.deleteExam(chemistryTest.id), apply(DatabaseMutation.upsert(linked), database))
        StudySessions.tasks(chemistryTest.id, deleted) shouldBe emptyList()
        deleted.tasks.filter { it.kind == TaskKind.study && !it.isDeleted }.map { it.isCompleted } shouldBe listOf(true)
        expect(deleted.grades.first { it.id == linked.id }.let { it.examID == null && !it.isDeleted })
        expect(deleted.validate().none { it.field == "examID" })
    }

    /** The seed with a fixed zone, so "today" does not depend on the machine. */
    private val zoned = database.copy(settings = database.settings.copy(timeZoneMode = TimeZoneMode.Fixed(SampleScenarios.timeZoneIdentifier)))
    private fun openCount(exam: Exam, database: TabulaDatabase) = StudySessions.open(exam.id, database).size

    @Test fun finishingTheExamEarlyKeepsThePlanOnItsDayDeletesIt() {
        val exam = chemistryTest // Thu 22 Oct
        fun reopened(database: TabulaDatabase, now: Instant) =
            apply(DatabaseMutation.upsert(database.exams.first { it.id == exam.id }.copy(completedAt = null)), database, now)
        val early = instant(date("2026-10-21"), "23:59")
        val kept = apply(DatabaseMutation.completeExam(exam.id, early), zoned, early)
        openCount(exam, kept) shouldBe 3
        openCount(exam, reopened(kept, early)) shouldBe 3

        val onTheDay = instant(date("2026-10-22"), "00:00")
        val done = apply(DatabaseMutation.completeExam(exam.id, onTheDay), zoned, onTheDay)
        StudySessions.tasks(exam.id, done).map { it.isCompleted } shouldBe listOf(true)
        expect(done.exams.first { it.id == exam.id }.isCompleted)
        openCount(exam, reopened(done, onTheDay)) shouldBe 0
    }

    /** Finished early: the plan goes when the exam's day comes, without a sync. */
    @Test fun theCleanUpRunsOnlyWhenTheDayHasCome() {
        val exam = chemistryTest
        val early = instant(date("2026-10-20"), "12:00")
        val day = instant(date("2026-10-22"), "00:00")
        val kept = apply(DatabaseMutation.completeExam(exam.id, early), zoned, early)
        DatabaseMutation.sessionCleanUp(kept, instant(date("2026-10-21"), "23:59")) shouldBe null
        val cleaned = apply(DatabaseMutation.sessionCleanUp(kept, day)!!, kept, day)
        StudySessions.tasks(exam.id, cleaned).map { it.isCompleted } shouldBe listOf(true)
        expect(cleaned.latestTimestamp > kept.latestTimestamp) // a stamped change, so it syncs
        DatabaseMutation.sessionCleanUp(cleaned, day) shouldBe null
        DatabaseMutation.sessionCleanUp(zoned, day) shouldBe null // not finished
    }

    /** Planning the same slot again changes date, length and topic only. */
    @Test fun aSessionPlannedAgainKeepsWhatTheUserAdded() {
        val exam = chemistryTest
        fun plan(end: String, topic: String) =
            DatabaseMutation.setStudyPlan(exam.id, listOf(StudySession(date("2026-10-20"), time("15:00"), time(end), topic)))
        val first = apply(plan("15:45", "alkány"), database)
        fun edited(change: (TaskItem) -> TaskItem): TaskItem {
            val task = StudySessions.open(exam.id, first).single().copy(
                notes = "Chapter 3", priority = TaskPriority.high, subtasks = listOf(Subtask(newID(), EditorEntities.placeholderMeta, "Read")),
                attachments = listOf(AttachmentRef(newID(), EditorEntities.placeholderMeta, AttachmentKind.link, url = "https://example.org")),
            )
            return StudySessions.open(exam.id, apply(plan("16:00", "alkény"), apply(DatabaseMutation.upsert(change(task)), first))).single()
        }
        val task = edited { it }
        expect(task.title == "alkény" && task.studyStart == time("15:00") && task.durationMinutes == 60)
        expect(task.notes == "Chapter 3" && task.priority == TaskPriority.high && task.reminderOverride == studySessionReminder(60))
        expect(task.subtasks.map { it.title } == listOf("Read") && task.attachments.map { it.url } == listOf("https://example.org"))
        expect((task.subtasks + task.attachments).none { it.meta.isDeleted })
        val own = edited { it.copy(title = "With Anna", reminderOverride = ReminderOverride(isEnabled = false)) }
        expect(own.title == "With Anna" && own.reminderOverride?.isEnabled == false && own.durationMinutes == 60)
    }

    @Test fun addHomeworkStartsAsHomework() {
        TaskDraft.new(newID(), today, null, kind = TaskKind.homework).kind shouldBe TaskKind.homework
        TaskDraft.new(newID(), today, null).kind shouldBe TaskKind.todo
    }

    /** One device deletes or finishes the exam while another plans for it. */
    @Test fun syncDeletesOpenSessionsOfADeletedOrFinishedExam() {
        val exam = chemistryTest
        val planned = apply(DatabaseMutation.setStudyPlan(exam.id, draft(exam).plan.sessions), zoned)
        val bare = zoned.copy(tasks = zoned.tasks.filter { it.kind != TaskKind.study })
        fun openAfter(remote: TabulaDatabase, now: Instant): Int {
            val merged = apply(DatabaseMutation.mergeRemote(remote), planned, now)
            apply(DatabaseMutation.mergeRemote(remote), merged, now) shouldBe merged
            return merged.tasks.count { it.kind == TaskKind.study && !it.isDeleted && !it.isCompleted }
        }
        val day = instant(date("2026-10-22"), "12:00")
        val before = instant(date("2026-10-20"), "12:00")
        openAfter(apply(DatabaseMutation.deleteExam(exam.id), bare, before), before) shouldBe 0
        openAfter(apply(DatabaseMutation.completeExam(exam.id, before), bare, before), before) shouldBe 3
        openAfter(apply(DatabaseMutation.completeExam(exam.id, day), bare, day), day) shouldBe 0
        openAfter(bare, day) shouldBe 3 // not finished: stays
    }

    private val biologyTest = database.exams.first { it.subjectID == subject("BIO").id }

    @Test fun equalPlansOfTwoDevicesAreOnePlan() {
        val exam = biologyTest
        val sessions = draft(exam).plan.sessions
        val plan = DatabaseMutation.setStudyPlan(exam.id, sessions)
        val a = apply(plan, database, node = 1)
        val b = apply(plan, database, node = 2)
        openCount(exam, apply(DatabaseMutation.mergeRemote(b), a)) shouldBe sessions.size
        apply(plan, a) shouldBe a // the same plan again changes nothing
        // Removed and planned again: the tombstones come back.
        val again = apply(plan, apply(DatabaseMutation.setStudyPlan(exam.id, emptyList()), a))
        expect(openCount(exam, again) == sessions.size && again.tasks.size == a.tasks.size)
    }

    /** A finished session that was moved away from its slot is not overwritten when the slot is planned again. */
    @Test fun aFinishedSessionKeepsItsID() {
        val exam = biologyTest
        val plan = DatabaseMutation.setStudyPlan(exam.id, listOf(StudySession(date("2026-10-20"), time("15:00"), time("15:45"))))
        val first = apply(plan, database)
        val moved = StudySessions.tasks(exam.id, first)[0]
            .copy(due = TaskDue.DateTime(date("2026-10-14"), time("18:00")), completedAt = SampleScenarios.referenceNow)
        val again = apply(plan, apply(DatabaseMutation.upsert(moved), first))
        StudySessions.tasks(exam.id, again).map { it.isCompleted } shouldBe listOf(true, false)
        apply(plan, again) shouldBe again
    }

    @Test fun savingTheExamKeepsItsSessionsInStep() {
        val exam = chemistryTest
        val maths = subject("MAT").id
        // Sessions 16 (whole exam), 19 (renamed by hand, another subject), 21 (topic).
        val sessions = StudySessions.tasks(exam.id, database)
        val start = database.copy(tasks = database.tasks.map {
            when (it.id) {
                sessions[1].id -> it.copy(title = exam.title)
                sessions[2].id -> it.copy(title = "My own title", subjectID = maths)
                else -> it
            }
        })
        val edited = exam.copy(title = "Organic chemistry", subjectID = subject("BIO").id)
        fun open(exam: Exam) = StudySessions.open(exam.id, apply(DatabaseMutation.saveExam(exam), start))
        open(edited).map { it.title } shouldBe listOf("Organic chemistry", "My own title", "alkény")
        open(edited).map { it.subjectID } shouldBe listOf(edited.subjectID, maths, edited.subjectID)
        // Earlier: the sessions of the 19th and 21st go.
        open(edited.copy(date = date("2026-10-19"))).map { it.due?.date } shouldBe listOf(date("2026-10-16"))
        open(edited.copy(date = date("2026-10-30"))).size shouldBe 3
        // A new exam is just stored; the finished session never changes.
        val stored = apply(DatabaseMutation.saveExam(exam.copy(id = newID())), start)
        expect(stored.exams.size == start.exams.size + 1 && stored.tasks == start.tasks)
        expect(sessions[0] in apply(DatabaseMutation.saveExam(edited), start).tasks)
    }

    @Test fun theEditorOffersOneReminderChoiceForASession() {
        val session = StudySessions.tasks(chemistryTest.id, database)[1]
        val draft = TaskDraft.of(session, today)
        expect(draft.remindsAtSessionStart)
        val off = draft.withReminderAtSessionStart(false)
        expect(!off.remindsAtSessionStart && off.makeTask(SampleScenarios.referenceNow)?.reminderOverride?.isEnabled == false)
        off.withReminderAtSessionStart(true).makeTask(SampleScenarios.referenceNow) shouldBe session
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
        row.accessibilityParts(renderer) shouldBe listOf("alkány", "Revision", "Today, $range") // no "due"
        row.subtitle(renderer) shouldBe "Revision"
        val chemistry = subject("CHE")
        val withSubject = TaskRowModel.of(session, mapOf(chemistry.id to chemistry), now)
        withSubject.subtitle(renderer) shouldBe "${chemistry.name} · Revision"
        withSubject.accessibilityParts(renderer).take(3) shouldBe listOf("alkány", chemistry.name, "Revision")
        TaskRowModel.of(database.tasks.first { it.kind == TaskKind.homework }, emptyMap(), now).subtitle(renderer) shouldBe null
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

/** Credits on the grade pages. */
class CreditsUITests {
    private val university = SampleScenarios.university()
    private fun subject(short: String) = university.subjects.first { it.shortName == short }

    @Test fun cardAverageAndRows() {
        val id = university.timetables[0].id
        val model = GradesModel.make(university, id, today, renderer(), GradePeriod.all)
        // 6 + 5 + 6 + 5 + 3 credits, PROG and AP earned; PS has grades but no credits.
        model.credits shouldBe GradesModel.Credits("9 of 25", 9.0 / 25.0)
        // (6 × 78 + 5 × 91.5 + 6 × 92.67 + 5 × 84) / 22 = 86.43; the normal average is unchanged.
        model.creditAverageText to model.creditAverageLeavesOut shouldBe ("86.43" to true)
        val plain = GradesModel.make(database, database.timetables[0].id, today, renderer())
        expect(plain.credits == null && plain.creditAverageText == null && !plain.creditAverageLeavesOut && plain.rows.all { it.creditsText == null })
        val prog = model.rows.first { it.subject.shortName == "PROG" }
        expect(prog.creditsText == "6 credits" && prog.creditsEarned && prog.accessibilityLabel.endsWith("6 credits, Earned"))
        val ma = model.rows.first { it.subject.shortName == "MA" }
        expect(ma.creditsText == "6 credits" && !ma.creditsEarned)
        val page = SubjectGradesModel.make(university, subject("PROG"), GradePeriod.all, today, renderer(tag("de-DE")))
        page.creditsText to page.creditsEarned shouldBe ("6 credits" to true) // English catalog; the number format is German
        // Only credits, no grades: the card still shows.
        expect(GradesModel.make(university.copy(grades = emptyList()), id, today, renderer()).showsList)
    }

    @Test fun decimalCreditsAndTheEditorRow() {
        val math = subject("MA").withCredits(SubjectCredits(750))
        fun text(locale: Locale) = SubjectGradesModel.make(university, math, GradePeriod.all, today, renderer(locale)).creditsText
        listOf("en-GB", "de-DE").map { text(tag(it)) } shouldBe listOf("7.5 credits", "7,5 credits")
        val draft = SubjectDraft.of(math, renderer(tag("de-DE")).formatter)
        expect(draft.creditsText == "7,5" && draft.hasCredits && !draft.creditsEarned && draft.issues.isEmpty())
        draft.copy(creditsEarned = true).makeSubject()?.credits shouldBe SubjectCredits(750, true)
        draft.copy(creditsText = "7.5").makeSubject()?.credits shouldBe SubjectCredits(750) // comma and point
        draft.copy(creditsText = "61").let { it.issues to it.canSave } shouldBe (listOf(SubjectDraft.Issue.badCredits) to false)
        draft.copy(creditsText = " ", creditsEarned = true).let { empty ->
            expect(empty.issues.isEmpty())
            empty.makeSubject()!!.let { it.creditsHundredths to it.creditsEarned } shouldBe (null to null)
        }
        SubjectDraft.of(subject("PS")).creditsText shouldBe ""
        SubjectDraft.of(math).makeSubject()?.credits shouldBe SubjectCredits(750) // without a formatter nothing is lost
    }
}

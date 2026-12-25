package sk.simondev.tabula.logic.components

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.*
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.core.theme.*
import sk.simondev.tabula.logic.*
import sk.simondev.tabula.logic.attachments.*
import sk.simondev.tabula.logic.components.*
import sk.simondev.tabula.logic.editors.*
import sk.simondev.tabula.logic.exams.*
import sk.simondev.tabula.logic.formatting.*
import sk.simondev.tabula.logic.launch.*
import sk.simondev.tabula.logic.onboarding.*
import sk.simondev.tabula.logic.reminders.*
import sk.simondev.tabula.logic.routing.*
import sk.simondev.tabula.logic.samples.*
import sk.simondev.tabula.logic.settings.*
import sk.simondev.tabula.logic.state.*
import sk.simondev.tabula.logic.tasks.*
import sk.simondev.tabula.logic.theme.*
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

private val today = SampleScenarios.today // Tue 2026-10-13, ISO week 42 = week B in the secondary scenario
private val renderer = renderer()
private val hero = TodayHeroText(renderer, SampleScenarios.secondary().timetable.fieldVisibility)
private val scheduled = ResolvedLesson.Status.scheduled
private val modified = ResolvedLesson.Status.modified
private val cancelled = ResolvedLesson.Status.cancelled
private val red = PalettePack.classic.colors[0].value

private fun subject(name: String, short: String? = null) = SubjectSummary(newID(), name, short, red)

/** A lesson of [subject]; [oneOff] makes it an extra lesson. */
private fun lesson(
    subject: SubjectSummary = subject("Matematika", "MAT"), day: LocalDate = today, start: String = "10:00", end: String = "10:45",
    status: ResolvedLesson.Status = scheduled, lessonID: EntityID<Lesson> = newID(), oneOff: EntityID<ScheduleOverride>? = null,
) = ResolvedLesson(
    if (oneOff == null) OccurrenceID.lesson(lessonID, day) else OccurrenceID.oneOff(oneOff),
    if (oneOff == null) ResolvedLesson.Source.Lesson(lessonID) else ResolvedLesson.Source.OneOff(oneOff),
    newID(), day, subject, time(start), time(end), instant(day, start), instant(day, end), status = status,
)
private fun task(
    title: String, subject: SubjectSummary?, due: TaskDue?, link: LessonLink? = null, completed: Boolean = false, priority: TaskPriority = TaskPriority.normal,
) = TaskItem(
    newID(), ReminderFixture.meta, title, subjectID = subject?.id, due = due, linkedLesson = link, priority = priority,
    completedAt = if (completed) Instant.EPOCH else null,
)
private fun state(now: Instant, database: TabulaDatabase = SampleScenarios.secondary().database) = TodayState.make(now, resolver(database), database)

class AbsencePresentationTests {
    private val database = SampleScenarios.university()

    @Test fun linesNameTheStateWithoutNegativeRemaining() {
        fun line(used: Int, allowance: Int?) = AbsencePresentation.line(used, allowance, renderer)
        line(1, 2) shouldBe "1 of 2 absences used · 1 remaining"
        line(2, 2) shouldBe "2 of 2 · allowance reached"
        line(3, 2) shouldBe "3 of 2 · 1 over"
        line(0, 0) shouldBe "0 of 0 · allowance reached"
        line(2, null) shouldBe "2 absences"
        AbsencePresentation.total(4, renderer) shouldBe "4 missed lessons"
        AbsencePresentation.symbol(AbsenceState.Reached) shouldBe AppSymbol.absenceLimitReached
        AbsencePresentation.symbol(AbsenceState.Exceeded(1)) shouldBe AppSymbol.absenceLimitExceeded
        AbsencePresentation.symbol(AbsenceState.Under(1)) shouldBe null
        AbsencePresentation.rejectionKey(AbsenceRecorder.Reason.notStarted) shouldBe "absences.error.notStarted"
        EnglishCatalog.missing(AbsenceRecorder.Reason.entries.map(AbsencePresentation::rejectionKey)) shouldBe emptyList()
    }

    @Test fun urgencyPutsOverFirstThenReachedThenFewestRemaining() {
        val summary = AbsenceCounter.summary(database.timetables[0].id, database, today, sampleContext)
        val subjects = AbsencePresentation.subjectsByID(database.subjects)
        val sorted = AbsencePresentation.sortedByUrgency(summary.groups, subjects, enGB)
        sorted.take(4).map { it.count } shouldBe listOf(3, 2, 1, 1)
        sorted.take(2).map { it.state } shouldBe listOf(AbsenceState.Exceeded(1), AbsenceState.Reached)
        expect(sorted.drop(4).all { it.count == 0 })
        sorted.take(2).map { AbsencePresentation.groupName(it.group, subjects, renderer) } shouldBe
            listOf("Lineárna algebra · Seminar", "Matematická analýza · Seminar")
    }

    @Test fun periodNamesAndGroupNames() {
        val terms = database.terms
        fun name(period: AbsencePeriod) = AbsencePresentation.periodName(period, period.dateRange(today, terms), terms, renderer)
        name(AbsencePeriod.CurrentTerm) shouldBe terms.first().name
        name(AbsencePeriod.SchoolYear) shouldBe "School year 2026/27"
        AbsencePresentation.periodFooter("X", renderer) shouldBe "Period: X"
        val subject = database.subjects.first()
        AbsencePresentation.groupName(AbsenceGroup.of(subject.id, LessonType.seminar), mapOf(subject.id to subject), renderer) shouldBe "${subject.name} · Seminar"
        AbsencePresentation.groupName(AbsenceGroup.of(subject.id, null), mapOf(subject.id to subject), renderer) shouldBe subject.name
    }

    @Test fun deletedSubjectKeepsItsCourseName() {
        val live = database.subjects[0].copy(name = "Live")
        val deleted = database.subjects[0].let { it.copy(meta = it.meta.copy(isDeleted = true)) }
        AbsencePresentation.groupName(AbsenceGroup.of(deleted.id, null), AbsencePresentation.subjectsByID(listOf(deleted)), renderer) shouldBe deleted.name
        for (order in listOf(listOf(deleted, live), listOf(live, deleted))) AbsencePresentation.subjectsByID(order)[live.id]?.name shouldBe "Live"
    }

    @Test fun marksFollowTheTrackingSwitch() {
        val id = database.timetables[0].id
        val live = database.absences.count { !it.isDeleted }
        expect(live > 0)
        AbsencePresentation.markedOccurrences(database, id).size shouldBe live
        val settings = database.settings
        val off = database.copy(settings = settings.withAbsenceSettings(settings.absenceSettings.copy(isEnabled = false)))
        AbsencePresentation.markedOccurrences(off, id) shouldBe emptySet()
    }
}

class LessonPresentationTests {
    private val base = lesson(start = "08:55", end = "09:40").copy(periodNumber = 2, room = "214", teacher = "Mgr. Horváth", notes = "  ")
    private fun fields(first: LessonField? = null, second: LessonField? = null, third: LessonField? = null) =
        FieldVisibility(listOfNotNull(first, second, third).toSet())

    @Test fun fieldRuleHidesDisabledAndEmptyFields() {
        val shown = VisibleLessonFields.of(base.copy(bringList = listOf("kit", " ")), fields(LessonField.room, LessonField.notes, LessonField.bringList))
        shown.room shouldBe "214"
        shown.teacher shouldBe null // disabled
        shown.notes shouldBe null // enabled but blank
        shown.bringList shouldBe listOf("kit")
        expect(VisibleLessonFields.of(base.copy(room = null, notes = null), fields()).isEmpty)
    }

    @Test fun statusBadges() {
        fun badge(status: ResolvedLesson.Status, vararg reasons: ModificationReason) = LessonStatusBadgeModel.make(status, reasons.toList())
        badge(scheduled) shouldBe null
        badge(cancelled)?.titleKey shouldBe "lesson.status.cancelled"
        badge(cancelled)?.symbolName shouldBe AppSymbol.cancelled.rawValue
        badge(ResolvedLesson.Status.added)?.symbolName shouldBe "plus.circle.fill"
        badge(modified, ModificationReason.roomChanged)?.titleKey shouldBe "schedule.change.roomChanged"
        badge(modified, ModificationReason.timeChanged)?.symbolName shouldBe AppSymbol.timeChanged.rawValue
        val several = badge(modified, ModificationReason.teacherChanged, ModificationReason.timeChanged)
        several?.titleKey shouldBe "lesson.status.modified"
        several?.symbolName shouldBe AppSymbol.changed.rawValue
    }

    @Test fun spokenSentence() {
        LessonAccessibilityLabel.make(
            base.copy(status = modified, bringList = listOf("kit", "water")), fields(LessonField.room, LessonField.teacher, LessonField.bringList),
            listOf(ModificationReason.roomChanged), renderer = renderer(hourCycle = HourCycle.auto),
        ) shouldBe "Matematika, period 2, 8:55 to 9:40, room 214, teacher Mgr. Horváth, bring kit and water, changed: Room changed"
        LessonAccessibilityLabel.make(base.copy(status = cancelled, periodNumber = null), fields(), emptyList(), renderer = renderer) shouldBe
            "Matematika, 8:55 to 9:40, canceled"
        LessonAccessibilityLabel.parts(base.copy(lessonType = LessonType.lecture), fields(LessonField.lessonType), emptyList(), renderer = renderer)
            .last() shouldBe "Lecture"
    }

    @Test fun fieldLinesFollowTheFieldRule() {
        val lab = base.copy(room = "Lab", building = " ", teacher = "RNDr. Tóth", lessonType = LessonType.lab, bringList = listOf("kalkulačka", ""))
        LessonFieldLines.make(lab, FieldVisibility.all) shouldBe listOf(
            LessonFieldLine.Room("Lab"), LessonFieldLine.Teacher("RNDr. Tóth"), LessonFieldLine.LessonType(LessonType.lab), LessonFieldLine.Bring(listOf("kalkulačka")),
        )
        LessonFieldLines.make(lab, fields(LessonField.room)) shouldBe listOf(LessonFieldLine.Room("Lab"))
        LessonFieldLines.make(lab, FieldVisibility.all, only = setOf(LessonField.teacher, LessonField.notes)) shouldBe listOf(LessonFieldLine.Teacher("RNDr. Tóth"))
        LessonFieldLines.make(lab, fields()) shouldBe emptyList()
        LessonFieldLine.LessonType(LessonType.lab).text(renderer) shouldBe "Lab"
        LessonFieldLine.Bring(listOf("a", "b")).text(renderer) shouldBe "a and b"
        LessonFieldLine.Room("214").symbolName shouldBe "mappin.and.ellipse"
    }
}

class LessonWorkIndexTests {
    private val maths = subject("Matematika")
    private val physics = subject("Fyzika")
    private val first = lesson(maths, start = "08:00", end = "08:45")
    private val second = lesson(maths, start = "11:00", end = "11:45")
    private val dueToday = TaskDue.Date(today)

    private fun index(lessons: List<ResolvedLesson>, tasks: List<TaskItem> = emptyList(), exams: List<Exam> = emptyList(), absent: Set<OccurrenceID> = emptySet()) =
        LessonWorkIndex.make(lessons, tasks, exams, absent)
    private fun LessonWorkIndex.open(lesson: ResolvedLesson) = byOccurrence[lesson.id]?.openTaskIDs.orEmpty()

    @Test fun unlinkedTaskCountsOnceOnTheFirstLessonOfItsSubject() {
        val homework = task("Worksheet", maths, dueToday)
        val index = index(listOf(second, first), listOf(homework))
        index.open(first) shouldBe listOf(homework.id)
        index.badges(second.id) shouldBe null
    }

    @Test fun aCancelledFirstLessonPassesTheTaskToTheNextOne() {
        val gone = first.copy(status = cancelled)
        val homework = task("Worksheet", maths, TaskDue.DateTime(today, time("07:00")))
        index(listOf(gone, second), listOf(homework)).open(second) shouldBe listOf(homework.id)
        // Every occurrence cancelled: the first one keeps it (the user still sees the homework).
        index(listOf(gone), listOf(homework)).open(gone) shouldBe listOf(homework.id)
    }

    @Test fun aLinkedTaskBelongsToItsOccurrenceOnly() {
        val linkedID = (second.source as ResolvedLesson.Source.Lesson).id
        val linked = task("Proof", maths, dueToday, LessonLink(linkedID, today))
        val index = index(listOf(first, second), listOf(linked))
        index.open(second) shouldBe listOf(linked.id)
        index.open(first) shouldBe emptyList()
        val dangling = task("Proof", maths, dueToday, LessonLink(newID(), today))
        index(listOf(first), listOf(dangling)).open(first) shouldBe listOf(dangling.id) // falls back to the subject rule
    }

    @Test fun completedTombstonedUndatedAndOtherSubjectsDoNotCount() {
        val done = task("Done", maths, dueToday, completed = true)
        val others = listOf(
            task("Deleted", maths, dueToday).copy(meta = ReminderFixture.meta.copy(isDeleted = true)), task("Someday", maths, null),
            task("Newer", maths, TaskDue.Unknown(JSONValue.Text("x"))), task("Pack", null, dueToday), task("Physics", physics, dueToday),
            task("Tomorrow", maths, TaskDue.Date(today.adding(days = 1))),
        )
        val index = index(listOf(first), others + done)
        index.open(first) shouldBe emptyList()
        index.byOccurrence.getValue(first.id).completedTaskIDs shouldBe listOf(done.id)
        index.badges(first.id) shouldBe null // a completed task alone shows no badge
    }

    @Test fun openTasksAreOrderedLikeTheTasksTab() {
        val low = task("B low", maths, dueToday)
        val high = task("A high", maths, dueToday, priority = TaskPriority.high)
        val timed = task("C timed", maths, TaskDue.DateTime(today, time("07:00")))
        val index = index(listOf(first), listOf(low, high, timed))
        index.open(first) shouldBe listOf(timed.id, high.id, low.id)
        index.badges(first.id) shouldBe LessonBadges(3, false)
    }

    @Test fun examsGoToTheLessonContainingTheirStartElseTheAnchor() {
        val atEleven = Exam(newID(), ReminderFixture.meta, subjectID = maths.id, title = "Test", date = today, start = time("11:05"))
        val noTime = Exam(newID(), ReminderFixture.meta, subjectID = maths.id, title = "Oral", date = today)
        val index = index(listOf(first, second), exams = listOf(atEleven, noTime))
        index.byOccurrence.getValue(second.id).examIDs shouldBe listOf(atEleven.id)
        index.byOccurrence.getValue(first.id).examIDs shouldBe listOf(noTime.id)
        index.badges(second.id) shouldBe LessonBadges(0, true)
        // A completed exam still marks its lesson (it is an event on that date).
        index(listOf(second), exams = listOf(atEleven.copy(completedAt = Instant.EPOCH))).badges(second.id)?.hasExam shouldBe true
    }

    @Test fun oneOffLessonsMatchBySubjectAndAbsencesByOccurrence() {
        val oneOff = lesson(maths, start = "14:00", end = "14:45", oneOff = newID())
        val homework = task("For the extra lesson", maths, dueToday)
        index(listOf(oneOff), listOf(homework)).open(oneOff) shouldBe listOf(homework.id)
        index(listOf(first), absent = setOf(first.id)).badges(first.id) shouldBe LessonBadges(0, false, isAbsent = true)
        index(listOf(first)).badges(first.id) shouldBe null
    }

    @Test fun badgeTextsAndSpokenPhrases() {
        val badges = LessonBadges(2, true)
        badges.tasksText(renderer) shouldBe "2 tasks"
        badges.examText(renderer) shouldBe "Exam"
        badges.accessibilityParts(renderer) shouldBe listOf("2 open tasks", "exam on this day")
        LessonBadges(0, true).tasksText(renderer) shouldBe null
        expect(LessonBadges(0, false).isEmpty && !LessonBadges(0, false, isAbsent = true).isEmpty)
        LessonAccessibilityLabel.make(first, FieldVisibility(), emptyList(), badges, renderer) shouldBe
            "Matematika, 8:00 to 8:45, 2 open tasks, exam on this day"
    }

    /** Matching before sorting gives the same index as the old "sort every live item, then match" (written out here). */
    @Test fun manyTasksIncludingHistoryGiveTheSameIndex() {
        val database = SampleScenarios.secondary().database
        val resolver = resolver(database)
        val lessons = (-1 until 6).flatMap { resolver.day(today.adding(days = it)).entries }
        val subjects = database.subjects.map { it.id }
        val links = lessons.mapNotNull { lesson -> (lesson.source as? ResolvedLesson.Source.Lesson)?.let { LessonLink(it.id, lesson.date) } }
        val tasks = database.tasks + List(240) { i ->
            val day = today.adding(days = i % 40 - 30)
            TaskItem(
                EntityID(ReminderFixture.uuid(1_000 + i)), ReminderFixture.meta.copy(isDeleted = i % 17 == 0), "T${i % 7}", subjectID = if (i % 11 == 0) null else subjects[i % subjects.size],
                due = if (i % 13 == 0) null else if (i % 2 == 0) TaskDue.Date(day) else TaskDue.DateTime(day, LocalTime.of(7 + i % 9, 0)!!),
                linkedLesson = if (i % 5 == 0) links[i % links.size] else null, priority = TaskPriority.entries[i % 4],
                completedAt = if (i % 3 == 0) Instant.EPOCH else null,
            )
        }
        val exams = database.exams + List(40) { i ->
            Exam(
                EntityID(ReminderFixture.uuid(5_000 + i)), ReminderFixture.meta.copy(isDeleted = i % 9 == 0), subjectID = if (i % 7 == 0) null else subjects[i % subjects.size],
                title = "E${i % 3}", date = today.adding(days = i % 12 - 4), start = if (i % 2 == 0) LocalTime.of(8 + i % 6, 15) else null,
            )
        }
        val made = index(lessons, tasks, exams)
        expect(made.byOccurrence.isNotEmpty())
        made shouldBe reference(lessons, tasks, exams)
        index(lessons.reversed(), tasks.reversed(), exams.reversed()) shouldBe made
    }

    private fun reference(lessons: List<ResolvedLesson>, tasks: List<TaskItem>, exams: List<Exam>): LessonWorkIndex {
        val ordered = lessons.sortedWith(compareBy({ it.date }, { it.startTime }, { it.endTime }, { it.id }))
        fun anchor(date: LocalDate, subject: EntityID<Subject>) = ordered.filter { it.date == date && it.subject.id == subject }
            .let { day -> (day.firstOrNull { it.status != cancelled } ?: day.firstOrNull())?.id }
        val result = HashMap<OccurrenceID, LessonWork>()
        for (task in tasks.filter { !it.isDeleted }.sortedWith(LessonWorkIndex.taskOrder)) {
            val linked = task.linkedLesson?.let { link -> ordered.firstOrNull { it.date == link.date && it.source == ResolvedLesson.Source.Lesson(link.lessonID) }?.id }
            val target = linked ?: task.due?.date?.let { date -> task.subjectID?.let { anchor(date, it) } } ?: continue
            result.compute(target) { _, old ->
                val work = old ?: LessonWork()
                if (task.isCompleted) work.copy(completedTaskIDs = work.completedTaskIDs + task.id) else work.copy(openTaskIDs = work.openTaskIDs + task.id)
            }
        }
        for (exam in exams.filter { !it.isDeleted }.sortedWith(LessonWorkIndex.examOrder)) {
            val subject = exam.subjectID ?: continue
            val containing = ordered.filter { it.date == exam.date && it.subject.id == subject && exam.start.let { s -> s != null && it.startTime <= s && s < it.endTime } }
            val target = (containing.firstOrNull { it.status != cancelled } ?: containing.firstOrNull())?.id ?: anchor(exam.date, subject) ?: continue
            result.compute(target) { _, old -> (old ?: LessonWork()).let { it.copy(examIDs = it.examIDs + exam.id) } }
        }
        return LessonWorkIndex(result)
    }
}

class CrossFeatureSeedTests {
    private val scenario = SampleScenarios.secondary()
    private val resolver = resolver(scenario.database)

    private fun badges(monday: String): Map<String, LessonBadges> {
        val lessons = (0 until 5).flatMap { resolver.day(date(monday).adding(days = it)).entries }
        val index = LessonWorkIndex.make(lessons, scenario.database.tasks, scenario.database.exams)
        return lessons.mapNotNull { lesson -> index.badges(lesson.id)?.let { "${lesson.date.weekday.rawValue}-${lesson.subject.shortName}" to it } }.toMap()
    }

    @Test fun sampleWeekBadges() {
        badges("2026-10-12") shouldBe mapOf(
            "1-FYZ" to LessonBadges(1, false), "1-DEJ" to LessonBadges(0, true), "2-NEJ" to LessonBadges(1, false), "3-ANJ" to LessonBadges(1, false),
            "4-MAT" to LessonBadges(1, false),
        )
        badges("2026-10-19") shouldBe mapOf("1-SJL" to LessonBadges(1, false), "3-INF" to LessonBadges(1, false), "4-CHE" to LessonBadges(0, true))
        val day = resolver.day(today).entries
        LessonWorkIndex.make(day, scenario.database.tasks, scenario.database.exams).byOccurrence
            .getValue(day.first { it.subject.shortName == "BIO" }.id).completedTaskIDs.size shouldBe 1
    }

    @Test fun seedShapes() {
        val tasks = scenario.database.tasks
        TaskListModel.counts(tasks, LocalDateTime(today, time("10:20"))) shouldBe TaskSegmentCounts(today = 1, upcoming = 4, overdue = 1, completed = 2)
        val repeating = tasks.first { it.repeatRule != null }
        expect(repeating.subtasks.size == 5 && repeating.subtasks.count { it.completedAt != null } == 2)
        expect(tasks.any { it.linkedLesson != null && it.priority == TaskPriority.high && it.kind == TaskKind.assignment })
        ExamListModel.make(scenario.database, today, scenario.context).history.map { it.subject?.shortName } shouldBe listOf("DEJ")
        val university = SampleScenarios.university()
        val period = ExamListModel.make(university, today, sampleContext).periods.first()
        expect(!period.isDerived && period.examCount == 2 && university.breaks.count { it.kind == BreakKind.examPeriod } == 1)
    }

    @Test fun todayWork() {
        val database = scenario.database
        val work = TodayWork.make(database, LocalDateTime(today, time("10:20")), scenario.context)
        work.dueToday.map { it.title } shouldBe listOf("Nemčina – Lektion 3")
        expect(work.overdueCount == 1 && work.showsTasks)
        work.nextExam?.subject?.shortName shouldBe "CHE"
        work.nextExam?.daysUntil shouldBe 9
        hero.examWhen(work.nextExam!!) shouldBe "Thu 22 Oct · in 9 days"
        hero.overdue(3) shouldBe "3 overdue tasks"
        // Completing it moves Today to the next open exam, still within 14 days.
        val done = database.copy(exams = database.exams.withFirst({ it.id == work.nextExam!!.id }) { copy(completedAt = SampleScenarios.referenceNow) })
        val after = TodayWork.make(done, LocalDateTime(today, time("10:20")), scenario.context).nextExam!!
        expect(after.id != work.nextExam!!.id && after.daysUntil in 9..TodayWork.examHorizonDays)
        // 20 days away: beyond the horizon; exactly 14 days: shown.
        val only = database.copy(tasks = emptyList(), exams = database.exams.filter { it.title.startsWith("Písomka – organická") })
        val far = TodayWork.make(only, LocalDateTime(date("2026-10-02"), time("09:00")), scenario.context)
        expect(far.nextExam == null && !far.showsTasks)
        TodayWork.make(only, LocalDateTime(date("2026-10-08"), time("09:00")), scenario.context).nextExam?.daysUntil shouldBe 14
    }

    @Test fun prefillFromALessonLinksTheOccurrence() {
        val wednesday = date("2026-10-21")
        val entries = resolver.day(wednesday).entries
        val lesson = entries.first { it.subject.shortName == "INF" }
        val draft = TaskPrefill(lesson).draft(newID(), today, lesson.timetableID)
        expect(draft.dueMode == TaskDraft.DueMode.nextLesson && draft.effectiveDueDate == wednesday && draft.kind == TaskKind.homework && !draft.canSave)
        val made = draft.copy(title = "Read chapter 4").makeTask(Instant.EPOCH)!!
        made.subjectID shouldBe lesson.subject.id
        made.due shouldBe TaskDue.Date(wednesday)
        made.linkedLesson shouldBe LessonLink((lesson.source as ResolvedLesson.Source.Lesson).id, wednesday)
        // The new task then shows on exactly that occurrence.
        expect(made.id in LessonWorkIndex.make(entries, scenario.database.tasks + made, emptyList()).byOccurrence.getValue(lesson.id).openTaskIDs)
    }

    @Test fun prefillFromAOneOffLessonHasNoLink() {
        val added = resolver.day(scenario.overrideDate).entries.first { it.status == ResolvedLesson.Status.added }
        val made = TaskPrefill(added).draft(newID(), today, added.timetableID).copy(title = "Bring the project").makeTask(Instant.EPOCH)!!
        made.linkedLesson shouldBe null
        made.due shouldBe TaskDue.Date(scenario.overrideDate)
    }
}

class CellBadgeTests {
    private val room = listOf(ModificationReason.roomChanged)

    @Test fun priorityIsCancelledThenAbsentThenExamThenTasksThenChange() {
        val absent = LessonBadges(1, true, isAbsent = true)
        LessonCellBadge.make(cancelled, emptyList(), absent) shouldBe LessonCellBadge.Cancelled
        LessonCellBadge.make(modified, room, absent) shouldBe LessonCellBadge.Absent
        LessonCellBadge.make(modified, room, LessonBadges(2, true)) shouldBe LessonCellBadge.Exam
        LessonCellBadge.make(modified, room, LessonBadges(2, false)) shouldBe LessonCellBadge.Tasks(2)
        LessonCellBadge.make(modified, room, null) shouldBe LessonCellBadge.Change(AppSymbol.roomChanged.rawValue)
        LessonCellBadge.make(ResolvedLesson.Status.added, emptyList(), LessonBadges(0, false)) shouldBe LessonCellBadge.Change(AppSymbol.extraLesson.rawValue)
        LessonCellBadge.make(scheduled, emptyList(), null) shouldBe null
        LessonCellBadge.Cancelled.symbolName shouldBe "xmark.circle.fill"
        expect(!LessonCellBadge.Exam.isChange && !LessonCellBadge.Absent.isChange && LessonCellBadge.Cancelled.isChange)
    }
}

class RotationPhraseTests {
    private fun cycle(length: Int, policy: ISOWeekParityPolicy, offset: Int) = RotationScheme.WeekCycle(WeekCycle(length, WeekCycleAnchor.IsoWeekParity(policy, offset)))
    private val strict = cycle(2, ISOWeekParityPolicy.strict, 0)
    private fun week(number: Int?, scheme: RotationScheme = strict, label: String? = null) = CycleLabel.week(number, scheme, label)

    @Test fun parityWeeksUseFullPhrasesAndHonourTheOffset() {
        week(1) shouldBe CycleLabel.ParityWeek(isOdd = true)
        week(2) shouldBe CycleLabel.ParityWeek(isOdd = false)
        week(1, cycle(2, ISOWeekParityPolicy.strict, 1)) shouldBe CycleLabel.ParityWeek(isOdd = false)
        week(1, cycle(2, ISOWeekParityPolicy.strict, Int.MIN_VALUE)) shouldBe CycleLabel.ParityWeek(isOdd = true)
        // A continuous count can disagree with the printed week number: it keeps A/B.
        week(2, cycle(2, ISOWeekParityPolicy.continuous, 0)) shouldBe CycleLabel.NamedWeek("B")
        week(1, RotationScheme.WeekCycle(WeekCycle(2, WeekCycleAnchor.ReferenceWeek(today, 1)))) shouldBe CycleLabel.NamedWeek("A")
        week(3, cycle(4, ISOWeekParityPolicy.strict, 0)) shouldBe CycleLabel.NumberedWeek(3)
        week(1, RotationScheme.None, "A") shouldBe null
        CycleLabel.ParityWeek(true).text(renderer) shouldBe "Odd week"
        CycleLabel.ParityWeek(false).text(renderer) shouldBe "Even week"
        CycleLabel.NumberedWeek(3).text(renderer) shouldBe "Week 3"
        CycleLabel.NumberedDay(4).text(renderer) shouldBe "Day 4"
    }

    @Test fun wordLabelsAreNeverPrefixedWithWeek() {
        for (word in listOf("Párny", "Nepárny", "Odd", "Blue week", "Lichý")) {
            week(1, label = " $word ") shouldBe CycleLabel.CustomWeek(word)
            CycleLabel.CustomWeek(word).text(renderer) shouldBe word
        }
        for (token in listOf("A", " B ", "II", "12")) week(1, label = token)?.text(renderer) shouldBe "Week ${token.trim()}"
        CycleLabel.day(DayKey.CycleDay(1), "Monday-ish") shouldBe CycleLabel.CustomDay("Monday-ish")
        CycleLabel.day(DayKey.CycleDay(1), "B")?.text(renderer) shouldBe "Day B"
        CycleLabel.day(DayKey.Weekday(Weekday.monday), null) shouldBe null
        EnglishCatalog.missing(CycleLabel.allCatalogKeys) shouldBe emptyList()
    }

    @Test fun universitySampleShowsOddAndEvenWeeks() {
        val resolver = resolver(SampleScenarios.university())
        fun label(day: LocalDate) = WeekStripModel.make(TimetableSelection(sampleContext.startOfWeek(day), day), today, resolver).cycleWeek?.text(renderer)
        label(today) shouldBe "Even week" // ISO week 42
        label(date("2026-10-19")) shouldBe "Odd week"
    }
}

class TimetableNavigationTests {
    private val resolver = resolver(SampleScenarios.secondary().database)
    private fun selection(week: String, day: String) = TimetableSelection(date(week), date(day))

    @Test fun initialSelectionOnASchoolDayAndAtTheWeekend() {
        TimetableSelection.initial(today, resolver) shouldBe selection("2026-10-12", "2026-10-13")
        // Saturday: this week's school days are over → next week, its first school day.
        TimetableSelection.initial(date("2026-10-17"), resolver) shouldBe selection("2026-10-19", "2026-10-19")
    }

    @Test fun weekShiftKeepsTheWeekdayAndCycleJumpFindsWeekA() {
        val start = TimetableSelection.initial(today, resolver)
        start.shifted(1, resolver) shouldBe selection("2026-10-19", "2026-10-20")
        start.shifted(-2, resolver).weekStart shouldBe date("2026-09-28")
        fun jump(week: Int, resolver: ScheduleResolver = this.resolver) = TimetableSelection.week(week, today, today, resolver)?.weekStart
        jump(1) shouldBe date("2026-10-19")
        jump(2) shouldBe date("2026-10-12")
        jump(3) shouldBe null
        jump(1, resolver(SampleScenarios.elementary())) shouldBe null // no rotation
    }

    @Test fun viewChoice() {
        TimetableViewChoice.resolve(TimetableViewKind.tiles) shouldBe TimetableViewKind.tiles
        TimetableViewChoice.resolve(TimetableViewKind.agenda) shouldBe TimetableViewKind.day
        TimetableViewChoice.resolve(TimetableViewKind("fromTheFuture")) shouldBe TimetableViewKind.grid
        TimetableViewChoice.nameKey(TimetableViewKind.timeBlocks) shouldBe "timetable.view.timeBlocks"
        EnglishCatalog.missing(TimetableViewChoice.offered.map(TimetableViewChoice::nameKey)) shouldBe emptyList()
        expect(TimetableViewChoice.isDayBased(TimetableViewKind.tiles) && !TimetableViewChoice.isDayBased(TimetableViewKind.grid))
    }

    @Test fun weekStrip() {
        val strip = WeekStripModel.make(TimetableSelection.initial(today, resolver), today, resolver)
        strip.days.map { it.date } shouldBe (12..16).map { date("2026-10-$it") }
        strip.days.map { it.isToday } shouldBe listOf(false, true, false, false, false)
        strip.days.map { it.isSelected } shouldBe listOf(false, true, false, false, false)
        strip.days.map { it.hasChanges } shouldBe listOf(false, false, false, true, false) // Thursday: short day + changes
        strip.cycleWeek shouldBe CycleLabel.NamedWeek("B") // the sample's own labels
        expect(strip.containsToday)
        WeekStripModel.accessibilityLabel(strip.days[1], renderer) shouldBe
            renderer.formatter.date(today, TimetableFormatter.DateStyle.full) + ", today, 7 lessons"
        expect("change" in WeekStripModel.accessibilityLabel(strip.days[3], renderer))

        val holiday = WeekStripModel.make(selection("2026-10-26", "2026-10-29"), today, resolver)
        holiday.days.map { it.isInBreak } shouldBe listOf(false, false, false, true, true)
        expect(holiday.days[3].lessonCount == 0 && !holiday.days[3].isSchoolDay && !holiday.containsToday)
        expect(WeekStripModel.accessibilityLabel(holiday.days[3], renderer).endsWith("holiday"))
    }

    /** One resolution per pass gives the same as every factory on its own. */
    @Test fun resolvedWeekEqualsThePerCallFactories() {
        val scenario = SampleScenarios.secondary()
        val database = scenario.database
        val initial = TimetableSelection.initial(today, resolver)
        fun reasons(dates: List<LocalDate>) = dates.flatMap { resolver.resolution(it).changes }.associate { it.occurrenceID to it.reasons }
        for (selection in listOf(
            initial, initial.shifted(1, resolver), initial.shifted(-3, resolver), TimetableSelection.initial(scenario.overrideDate, resolver),
            // A selected day outside the shown week and a week start that is not the display week start.
            initial.copy(selectedDate = initial.weekStart.adding(days = 12)),
            TimetableSelection(initial.weekStart.adding(days = 2), initial.weekStart.adding(days = 3)),
        )) {
            val week = ResolvedWeek(selection, resolver)
            week.strip(today) shouldBe WeekStripModel.make(selection, today, resolver)
            val grid = GridLayout.week(selection.weekStart, resolver)
            week.gridLayout() shouldBe grid
            week.timeBlockWeekLayout() shouldBe TimeBlockLayout.week(selection.weekStart, resolver)
            for (dates in listOf(grid.columns.map { it.date }, listOf(selection.selectedDate))) week.reasons(dates) shouldBe reasons(dates)
            for (day in listOf(selection.selectedDate, today.adding(days = 40))) week.resolution(day) shouldBe resolver.resolution(day)
            val lessons = ((0 until 7).map { selection.weekStart.adding(days = it) } + selection.selectedDate).distinct().flatMap { resolver.day(it).entries }
            week.lessonWork(database) shouldBe LessonWorkIndex.make(lessons, database.tasks, database.exams)
            week.lessonWork(null) shouldBe LessonWorkIndex.empty
        }
    }
}

class TodayStateTests {
    private val now = SampleScenarios.referenceNow // 10:20 in the 10:00–10:45 lesson

    @Test fun inLessonWithTimelineAndGaps() {
        val state = state(now)
        val header = state.header as TodayState.Header.Current
        expect(header.lesson.start <= now && now < header.lesson.end && header.next!!.start >= header.lesson.end)
        val timings = state.items.mapNotNull { it.timing }
        expect(timings.size == 7 && timings.count { it == TodayItem.Timing.current } == 1)
        expect(timings.first() == TodayItem.Timing.past && timings.last() == TodayItem.Timing.upcoming)
        // Separators only between lessons, never first or last, never zero-length.
        expect(state.items.first() is TodayItem.Lesson && state.items.last() is TodayItem.Lesson)
        expect(state.items.filterIsInstance<TodayItem.Gap>().all { it.gapMinutes > 0 })
        expect(state.upcomingDay == null && state.upcomingItems.isEmpty())
    }

    @Test fun beforeFirstLessonAndAfterTheLast() {
        val early = state(instant(today, "06:30")).header as TodayState.Header.Upcoming
        expect(early.isFirstOfDay && early.lesson.date == today)
        val evening = state(instant(today, "20:00"))
        (evening.header as TodayState.Header.DayOver).next?.date shouldBe date("2026-10-14")
        evening.upcomingDay?.date shouldBe date("2026-10-14")
        expect(evening.upcomingItems.isNotEmpty() && evening.items.mapNotNull { it.timing }.all { it == TodayItem.Timing.past })
    }

    @Test fun weekendHolidayAndCancelledDay() {
        val saturday = state(instant(date("2026-10-17"), "11:00"))
        (saturday.header as TodayState.Header.Free).next?.date shouldBe date("2026-10-19")
        expect(saturday.items.isEmpty() && saturday.upcomingDay?.date == date("2026-10-19"))
        val holiday = state(instant(date("2026-10-29"), "09:00")).header as TodayState.Header.Holiday
        holiday.name shouldBe "Jesenné prázdniny"
        holiday.next?.date shouldBe date("2026-11-02")
        val elementary = SampleScenarios.elementary()
        val trip = ScheduleOverride(newID(), ReminderFixture.meta, elementary.timetables[0].id, date("2026-10-14"), OverrideChange.CancelDay("  Výlet  "))
        val cancelled = state(instant(date("2026-10-14"), "09:00"), elementary.copy(overrides = elementary.overrides + trip))
        (cancelled.header as TodayState.Header.DayCancelled).note shouldBe "Výlet"
        (state(now, SampleScenarios.university()).header as TodayState.Header.Current).lesson.subject.shortName shouldBe "DBS"
    }

    @Test fun gapKindsFromTheBellSchedule() {
        val bell = SampleScenarios.secondary().database.bellSchedules.first()
        val (first, second, third) = bell.lessonPeriods
        TodayState.gapKind(first.end, second.start, bell) shouldBe TodayItem.GapKind.breakTime
        TodayState.gapKind(first.end, third.start, bell) shouldBe TodayItem.GapKind.freePeriod // lesson 2 skipped
        TodayState.gapKind(time("09:00"), time("10:00"), null) shouldBe TodayItem.GapKind.breakTime
    }
}

class TodayHeroTests {
    private val now = SampleScenarios.referenceNow

    @Test fun momentsAndHoliday() {
        val clocks = SampleScenarios.TodayMomentClocks
        listOf(now, clocks.beforeSchool, clocks.breakTime, clocks.afterSchool, clocks.holiday, instant(date("2026-10-17"), "11:00"))
            .map { state(it).header.moment } shouldBe listOf(
            TodayMoment.inLesson, TodayMoment.beforeSchool, TodayMoment.breakTime, TodayMoment.afterSchool, TodayMoment.dayOff, TodayMoment.dayOff,
        )
        val holiday = state(clocks.holiday)
        holiday.holidayEnd shouldBe date("2026-10-30")
        val off = hero.dayOff(holiday.header, holiday.holidayEnd, holiday.date)
        (off.title to off.detail) shouldBe ("Jesenné prázdniny" to "until Fri 30 Oct")
    }

    @Test fun inLessonTexts() {
        val state = state(now)
        val (lesson, next) = state.header as TodayState.Header.Current
        hero.until(lesson.endTime) shouldBe "until 10:45"
        hero.left(lesson.end, now) shouldBe "25 min left"
        expect(hero.line(next!!, today).startsWith("10:55 · ${next.subject.name}"))
        val spoken = hero.accessibilityLabel(state, now, emptyList())
        expect(spoken.startsWith("Now, ${lesson.subject.name}") && "25 min left, ends at 10:45, Next, 10:55 · " in spoken, spoken)
        TodayHeroText.bringItems(state, hero.visibility) shouldBe emptyList()
        hero.subtitle(state) shouldBe "Tue 13 Oct · Week B"
    }

    @Test fun breakAndBeforeSchool() {
        val at = instant(today, "08:53")
        val header = state(at).header as TodayState.Header.Upcoming
        expect(!header.isFirstOfDay && header.lesson.startTime == time("08:55"))
        hero.startsIn(header.lesson.start, at) shouldBe "in 2 min"
        state(instant(today, "08:45")).header.moment shouldBe TodayMoment.breakTime // lessons are half-open
        val early = instant(today, "06:30")
        hero.startsIn(state(early).header.next!!.start, early) shouldBe "in 1 h 30 min"
    }

    @Test fun lastLessonEndingAndMidnight() {
        val last = state(now).items.filterIsInstance<TodayItem.Lesson>().last { it.lesson.status != cancelled }.lesson
        val at = last.end.minusSeconds(20)
        state(at).header.moment shouldBe TodayMoment.inLesson
        hero.left(last.end, at) shouldBe "1 min left"
        val over = state(last.end)
        expect(over.header.moment == TodayMoment.afterSchool && over.header.next?.date == date("2026-10-14"))
        expect(over.remainingItems.isEmpty() && over.earlierItems.isNotEmpty())
        val late = state(instant(today, "23:59"))
        expect(late.date == today && late.header.moment == TodayMoment.afterSchool)
        expect(hero.line(late.header.next!!, today).startsWith("Tomorrow, 8:00 · "))
        val midnight = state(instant(date("2026-10-14"), "00:00"))
        expect(midnight.date == date("2026-10-14") && midnight.header.moment == TodayMoment.beforeSchool)
        expect(midnight.earlierItems.isEmpty() && midnight.upcomingItems.isEmpty())
    }

    /** Sun 2026-10-25 03:00 CEST → 02:00 CET: Monday's wall-clock bell must not shift by an hour. */
    @Test fun daylightSavingTimeEnded() {
        val monday = date("2026-10-26")
        val early = state(instant(monday, "07:20")).header
        expect(early.moment == TodayMoment.beforeSchool && early.next?.startTime == time("08:00"))
        hero.startsIn(early.next!!.start, instant(monday, "07:20")) shouldBe "in 40 min"
        hero.left((state(instant(monday, "10:20")).header as TodayState.Header.Current).lesson.end, instant(monday, "10:20")) shouldBe "25 min left"
        // Saturday evening before the change: Monday's first lesson is 34 h away in real time.
        val saturday = instant(date("2026-10-24"), "23:00")
        val next = state(saturday).header.next!!
        next.date shouldBe monday
        Duration.between(saturday, next.start) shouldBe Duration.ofHours(34)
    }

    @Test fun minutesLeftRoundsUp() {
        val end = Instant.ofEpochSecond(100_000)
        for ((seconds, minutes) in listOf(25L * 60 to 25, 24L * 60 + 1 to 25, 20L to 1, 0L to 0, -30L to 0)) {
            TodayHeroText.minutesLeft(end, end.minusSeconds(seconds)) shouldBe minutes
        }
        hero.left(end, end.minusSeconds(65 * 60)) shouldBe "1 h 5 min left"
        hero.left(end, end.minusSeconds(60 * 60)) shouldBe "1 h left"
    }

    @Test fun restOfTodayNeverRepeatsTheHeroLessons() {
        val state = state(now)
        val (current, next) = state.header as TodayState.Header.Current
        val remaining = state.remainingItems.map { (it as TodayItem.Lesson).lesson }
        expect(remaining.all { it.start > now } && remaining.none { it.id == current.id || it.id == next!!.id })
        // Two earlier, the current one and the hero's "Next" are not in the rest of today.
        expect(state.earlierItems.size == 2 && remaining.size == state.items.count { it.timing != null } - 4)
        for (clock in listOf("06:30", "08:53")) {
            val before = state(instant(today, clock))
            val coming = (before.header as TodayState.Header.Upcoming).lesson
            expect(before.remainingItems.all { it is TodayItem.Lesson && it.lesson.id != coming.id && it.lesson.start >= coming.start })
        }
    }

    @Test fun bringListMergesVisibleItemsOnce() {
        val lessons = listOf(
            lesson().copy(bringList = listOf("Atlas", " ruler ")), lesson().copy(bringList = listOf("atlas", "Sports kit", "")),
            lesson(status = cancelled).copy(bringList = listOf("Cancelled item")),
        ).map { TodayItem.Lesson(it, emptyList(), TodayItem.Timing.upcoming) }
        TodayState.bringList(lessons, FieldVisibility.all) shouldBe listOf("Atlas", "ruler", "Sports kit")
        TodayState.bringList(lessons, FieldVisibility(setOf(LessonField.room))) shouldBe emptyList()
        hero.bring(listOf("Atlas", "ruler")) shouldBe "What to bring: Atlas and ruler"
        hero.bring(emptyList()) shouldBe null
    }
}

class GridPresentationTests {
    private val resolver = resolver(SampleScenarios.secondary().database)
    private val layout = GridLayout.week(today, resolver)

    @Test fun modeSwitchesToListAtAccessibilitySizesAndWhenTooNarrow() {
        fun mode(columns: Int, width: Double, period: Double = 44.0, large: Boolean = false) = GridMode.choose(large, columns, width, period)
        mode(5, 402.0) shouldBe GridMode.grid
        mode(7, 375.0) shouldBe GridMode.grid
        mode(5, 440.0, large = true) shouldBe GridMode.list
        mode(7, 300.0) shouldBe GridMode.list
        // Day columns are at least 44 dp wide (tap target).
        mode(7, 359.0, 46.0) shouldBe GridMode.grid
        mode(7, 340.0, 46.0) shouldBe GridMode.list
        mode(7, 360.0, 60.0) shouldBe GridMode.list
        expect(GridMode.minimumColumnWidth >= 44)
        TapTarget.hitArea(22.0) shouldBe TapTarget.HitArea(44.0, 11.0)
        TapTarget.hitArea(80.0) shouldBe TapTarget.HitArea(80.0, 0.0)
    }

    @Test fun listSectionsKeepOrderSpansAndInnerBreaksOnly() {
        val sections = GridPresentation.listSections(layout)
        sections.size shouldBe 5
        for (section in sections) {
            expect(section.items.first() !is GridListItem.BreakRow && section.items.last() !is GridListItem.BreakRow)
            section.items.count { it is GridListItem.Lesson } shouldBe layout.cells.count { it.column == section.column.index }
        }
        sections[1].items.filterIsInstance<GridListItem.Lesson>().map { it.cell.entry.subject.shortName } shouldBe
            resolver.day(today).entries.map { it.subject.shortName }
        sections.flatMap { it.items }.count { it is GridListItem.Free } shouldBe layout.emptySlots.size
    }

    @Test fun cellTextsAndSpokenLabels() {
        fun full(day: LocalDate) = renderer.formatter.date(day, TimetableFormatter.DateStyle.full)
        val cell = layout.cells.first { it.column == 1 }
        GridPresentation.cellTitle(cell.entry.subject) shouldBe cell.entry.subject.shortName
        expect(GridPresentation.emoji(cell.entry.subject) != null)
        val label = GridPresentation.cellAccessibilityLabel(cell, emptyList(), resolver.timetable.fieldVisibility, renderer = renderer)
        expect(label.startsWith("${full(today)}: ${cell.entry.subject.name}, period 1, "), label)
        val row = layout.rows.first { it.isLessonRow }
        val free = GridPresentation.freeSlotAccessibilityLabel(layout.columns[0], row, renderer)
        expect(free.startsWith("${full(date("2026-10-12"))}, period 1, ") && free.endsWith("free"), free)
        GridPresentation.rowLabel(row) shouldBe "1"
    }

    @Test fun nowLine() {
        val blocks = TimeBlockLayout.week(today, resolver)
        val marker = GridPresentation.nowMarker(blocks, today, 10 * 60 + 20)!!
        expect(marker.column == 1 && marker.position > 0 && marker.position < 1)
        GridPresentation.nowMarker(blocks, today, 2 * 60) shouldBe null
        GridPresentation.nowMarker(blocks, date("2026-10-17"), 600) shouldBe null
        // Start inclusive, end exclusive, never cancelled, only today.
        fun current(lesson: ResolvedLesson, minute: Int) = NowLinePresentation.isCurrent(lesson, today, minute)
        expect(current(lesson(), 600) && current(lesson(), 644) && !current(lesson(), 645) && !current(lesson(), 599))
        expect(!current(lesson(status = cancelled), 620) && !current(lesson(day = date("2026-10-14")), 620))
        fun hidden(now: Int?) = NowLinePresentation.hiddenHourMarks(listOf(480, 540, 600, 660), now, 12)
        listOf(620, 605, 652, null).map(::hidden) shouldBe listOf(emptySet(), setOf(600), setOf(660), emptySet())
        NowLinePresentation.clearanceMinutes(16.0, 93.6) shouldBe 11
        NowLinePresentation.clearanceMinutes(16.0, 0.0) shouldBe 0
    }
}

class QuickAddTests {
    private val database = SampleScenarios.secondary().database

    @Test fun emptySlotBecomesALessonInThatCycleWeekOnly() {
        val resolver = resolver(database)
        val layout = GridLayout.week(today, resolver)
        val slot = layout.emptySlots.first()
        val target = QuickAddTarget.make(layout, slot.column, slot.row, resolver.timetable)!!
        expect(target.cycleWeek == 2 && target.periodID != null)
        val subject = QuickAddSubjects.list(database, resolver.timetable.id, Locale.forLanguageTag("sk-SK")).first()
        val lesson = target.makeLesson(newID(), subject.id)
        lesson.occurrence shouldBe LessonOccurrenceRule(DayKey.Weekday(target.date.weekday), setOf(2))
        val stored = Store(database).apply(DatabaseMutation.upsert(lesson))
        expect(stored.validate().none { it.severity == ValidationIssue.Severity.error })
        val after = GridLayout.week(today, resolver(stored))
        expect(slot !in after.emptySlots && after.cells.any { it.column == slot.column && it.row == slot.row && it.entry.subject.id == subject.id })
        val nextWeek = GridLayout.week(today.adding(days = 7), resolver(stored))
        expect(nextWeek.cells.none { it.entry.source == ResolvedLesson.Source.Lesson(lesson.id) })
    }

    @Test fun noRotationGivesEveryWeekAndFreeFormUsesTimes() {
        val resolver = resolver(SampleScenarios.elementary())
        val layout = GridLayout.week(today, resolver)
        val slot = layout.emptySlots.first()
        val target = QuickAddTarget.make(layout, slot.column, slot.row, resolver.timetable)!!
        target.occurrence.cycleWeeks shouldBe null
        (target.slot as LessonSlot.Period).span shouldBe 1
        target.copy(periodID = null, start = time("09:00"), end = time("10:30")).slot shouldBe LessonSlot.Time(time("09:00"), time("10:30"))
        layout.rows.firstOrNull { !it.isLessonRow }?.let { QuickAddTarget.make(layout, 0, it.index, resolver.timetable) shouldBe null }
    }

    @Test fun headerNamesTheWeeklyScope() {
        val resolver = resolver(database)
        val timetable = resolver.timetable
        val layout = GridLayout.week(today, resolver)
        val slot = layout.emptySlots.first { layout.rows[it.row].lessonNumber == 7 && it.column == 0 }
        val target = QuickAddTarget.make(layout, slot.column, slot.row, timetable)!!
        val week = CycleLabel.week(target.cycleWeek, timetable.rotation, target.cycleWeek?.let(resolver.rotation::labelForCycleWeek))
        val range = renderer.formatter.timeRange(target.start, target.end)
        QuickAddScope.text(target, week, null, renderer) shouldBe "Every Monday · Week B · Period 7 ($range)"
        QuickAddScope.text(target, null, null, renderer) shouldBe "Every Monday · Period 7 ($range)"
        QuickAddScope.slot(target.copy(periodID = null), renderer) shouldBe range
        QuickAddScope.every(DayKey.CycleDay(3), null, renderer) shouldBe "Every Day 3"
        EnglishCatalog.missing(QuickAddScope.allCatalogKeys) shouldBe emptyList()
        TimetableSubtitle.text("12 Oct", "16 Oct", CycleLabel.ParityWeek(false), renderer) shouldBe "12 Oct – 16 Oct · Even week"
        TimetableSubtitle.text("12 Oct", "16 Oct", null, renderer) shouldBe "12 Oct – 16 Oct"
        // "Add Lesson" picks the first free period of the shown day, else of the week.
        val friday = date("2026-10-16")
        val picked = AddLessonSlot.pick(layout, friday, timetable)!!
        val column = layout.columns.first { it.date == friday }.index
        picked.date shouldBe friday
        picked.start shouldBe layout.rows[layout.emptySlots.filter { it.column == column }.minOf { it.row }].start
        expect(AddLessonSlot.pick(layout, date("2027-01-01"), timetable) != null)
    }
}

class LessonDetailTests {
    private val scenario = SampleScenarios.secondary()
    private val resolver = resolver(scenario.database)
    private val entries = resolver.day(scenario.overrideDate).entries
    private fun detail(id: OccurrenceID) = LessonDetailModel.make(id, scenario.overrideDate, resolver, scenario.database, renderer.formatter)

    @Test fun modifiedLessonShowsUsualValues() {
        val detail = detail(entries.first { it.subject.shortName == "MAT" && it.status == modified }.id)!!
        expect(detail.lessonID != null)
        detail.changes.first { it.reason == ModificationReason.roomChanged }.usualValue shouldBe "214"
        detail.fields.first() shouldBe LessonFieldLine.Room("Aula")
        expect(detail.changes.first { it.reason == ModificationReason.timeChanged }.usualValue != null)
        detail(OccurrenceID("lesson:nope")) shouldBe null
    }

    @Test fun oneOffLessonHasNoRecurringLesson() {
        val detail = detail(entries.first { it.status == ResolvedLesson.Status.added }.id)!!
        expect(detail.lessonID == null && detail.cycleWeeks.isEmpty())
    }
}

class GridTransposeTests {
    private fun grid(database: TabulaDatabase, week: LocalDate = today) = DayPeriodGrid.of(GridLayout.week(week, resolver(database)))
    private val secondary = SampleScenarios.secondary().database
    /** An explicit lunch period between periods 4 and 5 (the sample's own schedule has only gaps). */
    private val lunch = secondary.bellSchedules[0].periods.let { Period(newID(), null, it[3].end, it[4].start, PeriodKind.lunch) }
    private val withLunch = secondary.copy(bellSchedules = secondary.bellSchedules.with(0) { copy(periods = periods.take(4) + lunch + periods.drop(4)) })

    @Test fun periodColumnsComeFromTheBellScheduleWithoutBreaks() {
        val grid = grid(withLunch)
        expect(GridLayout.week(today, resolver(withLunch)).rows.any { !it.isLessonRow } && grid.periods.all { it.isLessonRow })
        grid.periods.map { it.lessonNumber } shouldBe (1..withLunch.bellSchedules[0].lessonPeriods.size).toList()
        grid.days.map { it.date } shouldBe (12..16).map { date("2026-10-$it") }
        grid.unplaced shouldBe emptyList()
        // Every cell and free period sits inside the grid; no free period is covered by a cell.
        val covered = grid.cells.flatMap { cell -> (cell.period until cell.period + cell.span).map { cell.day to it } }
        val free = grid.free.map { it.day to it.period }
        (covered + free).sortedWith(compareBy({ it.first }, { it.second })) shouldBe grid.days.indices.flatMap { day -> grid.periods.indices.map { day to it } }
    }

    @Test fun doublePeriodSpansTwoColumnsAcrossTheBreak() {
        val wednesday = grid(withLunch).cells.filter { it.day == 2 }
        val inf = wednesday.first { it.cell.entry.subject.shortName == "INF" }
        expect(inf.period == 3 && inf.span == 2 && inf.cell.rowSpan > 2)
        wednesday.first { it.cell.entry.subject.shortName == "DEJ" }.period shouldBe 5
        wednesday.count { it.span == 1 } shouldBe wednesday.size - 1
    }

    @Test fun rotationWeeksShowTheirOwnLessons() {
        fun tuesdayPeriod7(week: LocalDate) = grid(secondary, week).cells.first { it.day == 1 && it.period == 6 }.cell.entry.subject.shortName
        tuesdayPeriod7(today) shouldBe "ETV"
        tuesdayPeriod7(date("2026-10-19")) shouldBe "INF"
    }

    @Test fun holidayDaysHaveNoCellsAndNoFreePeriods() {
        val grid = grid(secondary, date("2026-10-26"))
        grid.days.filter { it.activeBreakID != null }.map { it.index } shouldBe listOf(3, 4)
        expect(grid.cells.none { it.day >= 3 } && grid.free.none { it.day >= 3 } && grid.cells.any { it.day == 0 })
    }

    @Test fun lessonsOutsideThePeriodsAreUnplaced() {
        val monday = secondary.lessons[0]
        val extra = listOf(monday.copy(id = newID(), slot = LessonSlot.Time(time("19:00"), time("19:45"))), monday.copy(id = newID(), slot = LessonSlot.Period(lunch.id, 1)))
        val grid = grid(withLunch.copy(lessons = withLunch.lessons + extra))
        grid.unplaced.map { it.date } shouldBe List(2) { date("2026-10-12") }
        grid.unplaced.last().startTime shouldBe time("19:00")
        expect(grid.cells.none { cell -> grid.unplaced.any { it.id == cell.cell.entry.id } })
    }

    @Test fun freeFormColumnsAreTheWeeksTimeSlotsAndOverlapsAreNotFree() {
        val grid = grid(SampleScenarios.university())
        grid.periods.map { it.start } shouldBe listOf("08:00", "09:00", "10:00", "11:00", "13:00", "14:00").map(::time)
        expect(grid.periods.all { it.periodID == null } && grid.cells.all { it.span == 1 } && grid.unplaced.isEmpty())
        // Monday 9:00 and 11:00 fall inside a lecture, so only 13:00 is offered as free.
        grid.free.filter { it.day == 0 }.map { it.period } shouldBe listOf(4)
        val label = GridPresentation.freeSlotAccessibilityLabel(grid.days[0], grid.periods[4], renderer)
        expect("period" !in label && label.endsWith("13:00 to 14:30, free"), label)
    }

    @Test fun currentPeriodOnlyWhenTodayIsShown() {
        val grid = grid(secondary)
        val minute = grid.periods[2].start.minuteOfDay + 5
        expect(grid.isCurrent(2, today, minute))
        expect(!grid.isCurrent(1, today, minute) && !grid.isCurrent(2, date("2026-10-20"), minute) && !grid.isCurrent(99, today, minute))
    }

    @Test fun widthsShareFitScrollAndExport() {
        fun columns(count: Int, width: Double, minimum: Double = DayPeriodMetrics.minimumPeriodColumnWidth, fitAll: Boolean = false) =
            DayPeriodMetrics.periodColumnWidth(count, width, 36.0, minimum, fitAll)
        columns(7, 359.0) shouldBe DayPeriodMetrics.PeriodColumns(323.0 / 7, false)
        expect(!columns(7, 424.0).scrolls && !columns(13, 900.0).scrolls && !columns(0, 424.0).scrolls)
        columns(13, 424.0) shouldBe DayPeriodMetrics.PeriodColumns(DayPeriodMetrics.minimumPeriodColumnWidth, true)
        columns(13, 424.0, fitAll = true) shouldBe DayPeriodMetrics.PeriodColumns(388.0 / 13, false)
        expect(columns(7, 359.0, minimum = 60.0).scrolls) // larger text scrolls earlier
    }

    @Test fun modeAndRowHeights() {
        val three = 3 * DayPeriodMetrics.minimumPeriodColumnWidth
        fun mode(width: Double, large: Boolean = false) = DayPeriodMetrics.choose(large, width, 36.0)
        expect(DayPeriodMetrics.minimumPeriodColumnWidth >= TapTarget.minimum)
        listOf(mode(36 + three), mode(35 + three), mode(359.0), mode(900.0, large = true), mode(160.0)) shouldBe
            listOf(GridMode.grid, GridMode.list, GridMode.grid, GridMode.list, GridMode.list)
        fun height(count: Int, available: Double) = DayPeriodMetrics.dayRowHeight(count, available, 50.0, 96.0)
        listOf(height(5, 400.0), height(5, 900.0), height(7, 250.0), height(0, 250.0)) shouldBe listOf(80.0, 96.0, 50.0, 50.0)
    }
}

class LayoutWidthTests {
    private fun width(width: Double, h: Boolean, v: Boolean, large: Boolean = false) = LayoutWidth.of(width, h, v, large)

    @Test fun breakpoints() {
        // Phones (both orientations) and any compact-width window stay compact.
        for ((w, h, v) in listOf(Triple(440.0, false, true), Triple(375.0, false, true), Triple(852.0, false, false), Triple(956.0, true, false), Triple(900.0, false, true))) {
            width(w, h, v) shouldBe LayoutWidth.compact
        }
        listOf(599.0, 600.0, 699.0, 700.0, 1376.0).map { width(it, true, true) } shouldBe
            listOf(LayoutWidth.compact, LayoutWidth.medium, LayoutWidth.medium, LayoutWidth.expanded, LayoutWidth.expanded)
        LayoutWidth.entries.map { it.showsSplit } shouldBe listOf(false, false, true)
        // Accessibility text never splits.
        width(1376.0, true, true, large = true) shouldBe LayoutWidth.medium
        width(440.0, false, true, large = true) shouldBe LayoutWidth.compact
    }

    @Test fun columnsAndInsets() {
        expect(LayoutWidth.ListColumn.min + 380 <= LayoutWidth.expandedMinimum)
        expect(LayoutWidth.ListColumn.min <= LayoutWidth.ListColumn.ideal && LayoutWidth.ListColumn.ideal <= LayoutWidth.ListColumn.max)
        listOf(1032.0, 834.0, 960.0, 959.0).map(LayoutWidth.expanded::fitsSidePanel) shouldBe listOf(true, false, true, false)
        expect(!LayoutWidth.medium.fitsSidePanel(1200.0) && !LayoutWidth.compact.fitsSidePanel(956.0))
        LayoutWidth.expanded.readableInset(1032.0, false) shouldBe 180.0
        LayoutWidth.medium.readableInset(673.0, false) shouldBe 0.0
        LayoutWidth.medium.readableInset(650.0, false) shouldBe 0.0
        LayoutWidth.compact.readableInset(956.0, false) shouldBe 0.0
        LayoutWidth.expanded.readableInset(1376.0, true) shouldBe 0.0
    }
}

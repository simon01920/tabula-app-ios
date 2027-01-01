import Foundation
import Testing
import TimetableCore
@testable import TimetableUI

// STUDENT_TOOLS §2, §3, §5 above core: deletions, the plan sheet, session texts, the grade pages and the grade editor.

private func renderer(_ locale: String = "en_GB") -> LocalizedTextRenderer {
    LocalizedTextRenderer(formatter: TimetableFormatter(locale: Locale(identifier: locale), hourCycle: .h24,
                                                        timeZone: SampleScenarios.timeZone), lookup: EnglishCatalog.lookup)
}

private let context = CalendarContext(timeZone: SampleScenarios.timeZone, firstWeekday: .monday)
private let today = SampleScenarios.today   // Tue 2026-10-13
private let now = LocalDateTime(date: today, time: LocalTime("10:20")!)

private func apply(_ mutation: DatabaseMutation, to database: TabulaDatabase, now: Date = SampleScenarios.referenceNow,
                   node: UInt64 = 0xAB) throws -> TabulaDatabase {
    var clock = HybridLogicalClock(node: node)
    clock.receive(database.latestTimestamp, now: now)
    return try mutation.apply(to: database, clock: &clock, now: now)
}

private func subject(_ short: String, _ database: TabulaDatabase) -> Subject { database.subjects.first { $0.shortName == short }! }
private func chemistryTest(_ database: TabulaDatabase) -> Exam {
    database.exams.first { $0.subjectID == subject("CHE", database).id }!
}

@Suite("Revision plan")
struct StudyPlanUITests {
    let database = SampleScenarios.secondary().database

    private func draft(_ exam: Exam, _ database: TabulaDatabase) -> StudyPlanDraft {
        StudyPlanDraft(exam: exam, database: database, resolvers: ScheduleResolver.all(database: database, context: context), now: now)
    }

    @Test func changingThePlanReplacesOpenSessionsOnly() throws {
        let exam = chemistryTest(database)
        #expect(StudySessions.openCount(of: exam.id, in: database) == 3)
        var draft = draft(exam, database)
        #expect(draft.replacesPlan && draft.options.sessionCount == 3 && draft.options.minutes == 45)
        draft.options.sessionCount = 5
        draft.options.minutes = 60
        let plan = draft.plan
        #expect(plan.sessions.count == 5 && plan.sessions.last?.date == LocalDate("2026-10-21"))
        let changed = try apply(.setStudyPlan(draft.examID, sessions: draft.plan.sessions), to: database)
        let sessions = StudySessions.tasks(of: exam.id, in: changed)
        #expect(sessions.filter(\.isCompleted).count == 1 && sessions.filter { !$0.isCompleted }.count == 5)
        #expect(sessions.filter { !$0.isCompleted }.allSatisfy { $0.durationMinutes == 60 && $0.title.hasPrefix("alk") })
        #expect(!changed.validate().contains { $0.severity == .error })
        #expect(throws: MutationError.self) { try apply(.setStudyPlan(Exam.ID(UUID()), sessions: []), to: database) }
    }

    @Test func aNewPlanHasOneSessionPerTopic() {
        let biology = database.exams.first { $0.subjectID == subject("BIO", database).id }!
        let first = draft(biology, database)
        #expect(!first.replacesPlan && first.options.sessionCount == 5)   // no topics
        #expect(StudySessions.rows(of: first.plan, renderer: renderer()).first?.title == "Whole exam")
        var history = biology
        history.date = today
        #expect(draft(history, database).plan.sessions.isEmpty)
    }

    @Test func deletingTheExamDeletesOpenSessionsAndUnlinksTheRest() throws {
        let exam = chemistryTest(database)
        var linked = database.grades.first { $0.subjectID == exam.subjectID }!
        linked.examID = exam.id
        let start = try apply(.upsert(linked), to: database)
        let deleted = try apply(.deleteExam(exam.id), to: start)
        #expect(StudySessions.tasks(of: exam.id, in: deleted).isEmpty)
        #expect(deleted.tasks.filter { $0.kind == .study && !$0.isDeleted }.map(\.isCompleted) == [true])
        #expect(deleted.grades.first { $0.id == linked.id }.map { $0.examID == nil && !$0.isDeleted } == true)
        #expect(deleted.validate().allSatisfy { $0.field != "examID" })
    }

    /// The seed with a fixed zone, so "today" does not depend on the machine.
    private var zoned: TabulaDatabase {
        var copy = database
        copy.settings.timeZoneMode = .fixed(identifier: SampleScenarios.timeZoneIdentifier)
        return copy
    }

    private func moment(_ date: String, _ time: String) -> Date { context.date(LocalDate(date)!, LocalTime(time)!) }

    private func reopened(_ id: Exam.ID, _ database: TabulaDatabase, now: Date) throws -> TabulaDatabase {
        var exam = database.exams.first { $0.id == id }!
        exam.completedAt = nil
        return try apply(.upsert(exam), to: database, now: now)
    }

    @Test func finishingTheExamEarlyKeepsThePlanOnItsDayDeletesIt() throws {
        let exam = chemistryTest(database)   // Thu 22 Oct
        let early = moment("2026-10-21", "23:59")
        let kept = try apply(.completeExam(exam.id, at: early), to: zoned, now: early)
        #expect(StudySessions.openCount(of: exam.id, in: kept) == 3)
        #expect(StudySessions.openCount(of: exam.id, in: try reopened(exam.id, kept, now: early)) == 3)

        let onTheDay = moment("2026-10-22", "00:00")
        let done = try apply(.completeExam(exam.id, at: onTheDay), to: zoned, now: onTheDay)
        #expect(StudySessions.tasks(of: exam.id, in: done).map(\.isCompleted) == [true])
        #expect(done.exams.first { $0.id == exam.id }?.isCompleted == true)
        #expect(StudySessions.openCount(of: exam.id, in: try reopened(exam.id, done, now: onTheDay)) == 0)
    }

    /// Finished early: the plan goes when the exam's day comes, without a sync.
    @Test func theCleanUpRunsOnlyWhenTheDayHasCome() throws {
        let exam = chemistryTest(database)
        let early = moment("2026-10-20", "12:00"), day = moment("2026-10-22", "00:00")
        let kept = try apply(.completeExam(exam.id, at: early), to: zoned, now: early)
        #expect(DatabaseMutation.sessionCleanUp(in: kept, now: moment("2026-10-21", "23:59")) == nil)
        let cleaned = try apply(try #require(DatabaseMutation.sessionCleanUp(in: kept, now: day)), to: kept, now: day)
        #expect(StudySessions.tasks(of: exam.id, in: cleaned).map(\.isCompleted) == [true])
        #expect(cleaned.latestTimestamp > kept.latestTimestamp)   // a stamped change, so it syncs
        #expect(DatabaseMutation.sessionCleanUp(in: cleaned, now: day) == nil)
        #expect(DatabaseMutation.sessionCleanUp(in: zoned, now: day) == nil)   // not finished
    }

    /// Planning the same slot again changes date, length and topic only.
    @Test func aSessionPlannedAgainKeepsWhatTheUserAdded() throws {
        let exam = chemistryTest(database)
        func session(_ end: String, _ topic: String?) -> StudySession {
            StudySession(date: LocalDate("2026-10-20")!, start: LocalTime("15:00")!, end: LocalTime(end)!, topic: topic)
        }
        let first = try apply(.setStudyPlan(exam.id, sessions: [session("15:45", "alkány")]), to: database)
        func edited(_ change: (inout TaskItem) -> Void) throws -> TaskItem {
            var task = StudySessions.tasks(of: exam.id, in: first).first { !$0.isCompleted }!
            task.notes = "Chapter 3"
            task.priority = .high
            task.subtasks = [Subtask(id: Subtask.ID(UUID()), meta: EditorEntities.placeholderMeta, title: "Read")]
            task.attachments = [AttachmentRef(id: AttachmentRef.ID(UUID()), meta: EditorEntities.placeholderMeta, kind: .link, url: "https://example.org")]
            change(&task)
            let start = try apply(.upsert(task), to: first)
            let again = try apply(.setStudyPlan(exam.id, sessions: [session("16:00", "alkény")]), to: start)
            return StudySessions.tasks(of: exam.id, in: again).first { !$0.isCompleted }!
        }
        let task = try edited { _ in }
        #expect(task.title == "alkény" && task.studyStart == LocalTime("15:00") && task.durationMinutes == 60)
        #expect(task.notes == "Chapter 3" && task.priority == .high && task.reminderOverride == .studySession(minutes: 60))
        #expect(task.subtasks.map(\.title) == ["Read"] && task.attachments.map(\.url) == ["https://example.org"])
        #expect(task.subtasks.allSatisfy { !$0.meta.isDeleted } && task.attachments.allSatisfy { !$0.meta.isDeleted })
        let own = try edited { $0.title = "With Anna"; $0.reminderOverride = ReminderOverride(isEnabled: false) }
        #expect(own.title == "With Anna" && own.reminderOverride?.isEnabled == false && own.durationMinutes == 60)
    }

    @Test func addHomeworkStartsAsHomework() {
        let id = TaskItem.ID(UUID())
        #expect(TaskDraft(newWithID: id, today: today, timetableID: nil, kind: .homework).kind == .homework)
        #expect(TaskDraft(newWithID: id, today: today, timetableID: nil).kind == .todo)
    }

    /// One device deletes or finishes the exam while another plans for it.
    @Test func syncDeletesOpenSessionsOfADeletedOrFinishedExam() throws {
        let exam = chemistryTest(database)
        let planned = try apply(.setStudyPlan(exam.id, sessions: draft(exam, zoned).plan.sessions), to: zoned)
        var bare = zoned
        bare.tasks.removeAll { $0.kind == .study }
        func openAfter(_ remote: TabulaDatabase, at now: Date) throws -> Int {
            let merged = try apply(.mergeRemote(remote), to: planned, now: now)
            #expect(try apply(.mergeRemote(remote), to: merged, now: now) == merged)
            return merged.tasks.filter { $0.kind == .study && !$0.isDeleted && !$0.isCompleted }.count
        }
        let day = moment("2026-10-22", "12:00"), before = moment("2026-10-20", "12:00")
        #expect(try openAfter(apply(.deleteExam(exam.id), to: bare, now: before), at: before) == 0)
        #expect(try openAfter(apply(.completeExam(exam.id, at: before), to: bare, now: before), at: before) == 3)
        #expect(try openAfter(apply(.completeExam(exam.id, at: day), to: bare, now: day), at: day) == 0)
        #expect(try openAfter(bare, at: day) == 3)   // not finished: stays
    }

    @Test func equalPlansOfTwoDevicesAreOnePlan() throws {
        let exam = database.exams.first { $0.subjectID == subject("BIO", database).id }!
        let sessions = draft(exam, database).plan.sessions
        let a = try apply(.setStudyPlan(exam.id, sessions: sessions), to: database, node: 1)
        let b = try apply(.setStudyPlan(exam.id, sessions: sessions), to: database, node: 2)
        let merged = try apply(.mergeRemote(b), to: a)
        #expect(StudySessions.openCount(of: exam.id, in: merged) == sessions.count)
        #expect(try apply(.setStudyPlan(exam.id, sessions: sessions), to: a) == a)   // the same plan again changes nothing
        // Removed and planned again: the tombstones come back.
        let none = try apply(.setStudyPlan(exam.id, sessions: []), to: a)
        let again = try apply(.setStudyPlan(exam.id, sessions: sessions), to: none)
        #expect(StudySessions.openCount(of: exam.id, in: again) == sessions.count && again.tasks.count == a.tasks.count)
    }

    /// A finished session that was moved away from its slot is not overwritten when the slot is planned again.
    @Test func aFinishedSessionKeepsItsID() throws {
        let exam = database.exams.first { $0.subjectID == subject("BIO", database).id }!
        let session = StudySession(date: LocalDate("2026-10-20")!, start: LocalTime("15:00")!, end: LocalTime("15:45")!)
        var done = try apply(.setStudyPlan(exam.id, sessions: [session]), to: database)
        var moved = StudySessions.tasks(of: exam.id, in: done)[0]
        moved.due = .dateTime(LocalDate("2026-10-14")!, LocalTime("18:00")!)
        moved.completedAt = SampleScenarios.referenceNow
        done = try apply(.upsert(moved), to: done)
        let again = try apply(.setStudyPlan(exam.id, sessions: [session]), to: done)
        #expect(StudySessions.tasks(of: exam.id, in: again).map(\.isCompleted) == [true, false])
        #expect(try apply(.setStudyPlan(exam.id, sessions: [session]), to: again) == again)
    }

    @Test func savingTheExamKeepsItsSessionsInStep() throws {
        let exam = chemistryTest(database)
        // Sessions 16 (whole exam), 19 (renamed by hand, another subject), 21 (topic).
        var start = database
        for (index, title) in [(1, exam.title), (2, "My own title")] {
            let id = StudySessions.tasks(of: exam.id, in: database)[index].id
            let at = start.tasks.firstIndex { $0.id == id }!
            start.tasks[at].title = title
            if index == 2 { start.tasks[at].subjectID = subject("MAT", database).id }
        }
        var edited = exam
        edited.title = "Organic chemistry"
        edited.subjectID = subject("BIO", database).id
        func open(_ exam: Exam) throws -> [TaskItem] {
            StudySessions.tasks(of: exam.id, in: try apply(.saveExam(exam), to: start)).filter { !$0.isCompleted }
        }
        let same = try open(edited)
        #expect(same.map(\.title) == ["Organic chemistry", "My own title", "alkény"])
        #expect(same.map(\.subjectID) == [edited.subjectID, subject("MAT", database).id, edited.subjectID])
        edited.date = LocalDate("2026-10-19")!   // earlier: the sessions of the 19th and 21st go
        #expect(try open(edited).map { $0.due?.date } == [LocalDate("2026-10-16")])
        edited.date = LocalDate("2026-10-30")!
        #expect(try open(edited).count == 3)
        // A new exam is just stored; the finished session never changes.
        var new = exam
        new.id = Exam.ID(UUID())
        let stored = try apply(.saveExam(new), to: start)
        #expect(stored.exams.count == start.exams.count + 1 && stored.tasks == start.tasks)
        let finished = StudySessions.tasks(of: exam.id, in: start)[0]
        #expect(try apply(.saveExam(edited), to: start).tasks.contains(finished))
    }

    @Test func theEditorOffersOneReminderChoiceForASession() throws {
        let session = StudySessions.tasks(of: chemistryTest(database).id, in: database)[1]
        var draft = TaskDraft(task: session, today: today)
        #expect(draft.remindsAtSessionStart)
        draft.remindsAtSessionStart = false
        #expect(!draft.remindsAtSessionStart && draft.makeTask(now: SampleScenarios.referenceNow)?.reminderOverride?.isEnabled == false)
        draft.remindsAtSessionStart = true
        #expect(draft.makeTask(now: SampleScenarios.referenceNow) == session)
    }

    @Test func aSessionShowsItsRangeEverywhereAndIsNotOverdueBeforeItsEnd() throws {
        let exam = chemistryTest(database)
        let session = StudySession(date: today, start: LocalTime("10:00")!, end: LocalTime("10:45")!, topic: "alkány")
            .task(id: TaskItem.ID(UUID()), meta: EditorEntities.placeholderMeta, exam: exam)
        func at(_ time: String) -> LocalDateTime { LocalDateTime(date: today, time: LocalTime(time)!) }
        #expect(TaskListModel.segment(of: session, now: at("10:20")) == .today)
        #expect(TaskListModel.segment(of: session, now: at("10:45")) == .today)
        #expect(TaskListModel.segment(of: session, now: at("10:46")) == .overdue)

        let range = renderer().formatter.timeRange(LocalTime("10:00")!, LocalTime("10:45")!)
        let row = TaskRowModel(task: session, subjects: [:], now: now)
        #expect(row.due?.text(renderer: renderer()) == "Today, \(range)")
        #expect(row.dueLine(in: .today) == .timeOnly(LocalTime("10:45")!, from: LocalTime("10:00")!))
        #expect(row.accessibilityParts(renderer: renderer()) == ["alkány", "Revision", "Today, \(range)"])   // no "due"
        #expect(row.subtitle(renderer: renderer()) == "Revision")
        let subject = try #require(database.subjects.first { $0.id == session.subjectID })
        let withSubject = TaskRowModel(task: session, subjects: [subject.id: subject], now: now)
        #expect(withSubject.subtitle(renderer: renderer()) == "\(subject.name) · Revision")
        #expect(withSubject.accessibilityParts(renderer: renderer()).prefix(3) == ["alkány", subject.name, "Revision"])
        let homework = try #require(database.tasks.first { $0.kind == .homework && $0.subjectID == subject.id } ?? database.tasks.first { $0.kind == .homework })
        #expect(TaskRowModel(task: homework, subjects: [:], now: now).subtitle(renderer: renderer()) == nil)
        let detail = TaskDetailModel(task: session, subjects: [:], now: now)
        #expect(detail.kindKey == "tasks.kind.study" && detail.row.due?.start == LocalTime("10:00"))

        var db = database
        db.tasks.append(session)
        let snapshot = WidgetSnapshotBuilder.build(database: db, now: SampleScenarios.referenceNow, context: context, tier: .free,
                                                   locale: Locale(identifier: "en_GB"), languageCode: "en").snapshot
        let due = try #require(snapshot.tasks.first { $0.id == session.id.uuid })
        let line = HomeworkPresenter(renderer: renderer(), context: context).taskLine(due, isOverdue: false, today: today)
        #expect(line.dueText == "Today, \(range)" && !line.accessibilityLabel.contains("due"))
        #expect(try JSONDecoder().decode(WidgetSnapshot.DueTask.self, from: JSONEncoder().encode(due)) == due)
        // Revision is no work "for" the lesson of that subject and day.
        let lessons = try #require(ScheduleResolver(database: db, timetableID: db.timetables[0].id, context: context)).day(today).entries
        #expect(LessonWorkIndex.make(lessons: lessons, tasks: [session], exams: []) == .empty)
    }

    @Test func rowsNameTopicDateAndState() {
        let rows = StudySessions.rows(of: chemistryTest(database).id, in: database, now: now, renderer: renderer())
        #expect(rows.map(\.title) == ["alkány", "alkény", "alkány", "alkény"])
        #expect(rows.map(\.isCompleted) == [true, false, false, false] && rows.allSatisfy { !$0.isOverdue })
        #expect(rows[0].accessibilityLabel.hasSuffix("completed") && rows[0].taskID != nil)
    }

    @Test func theEditorKeepsKindLinkAndLength() throws {
        let session = StudySessions.tasks(of: chemistryTest(database).id, in: database)[1]
        var draft = TaskDraft(task: session, today: today)
        draft.title = "alkény a alkíny"
        let saved = try #require(draft.makeTask(now: SampleScenarios.referenceNow))
        #expect(saved.kind == .study && saved.examID == session.examID && saved.studyStart == session.studyStart)
        #expect(!TaskQuickEntry.kinds.contains(.study) && TaskL10nKeys.kindHint(.study) == nil)
    }
}

@Suite("Grades")
struct GradeUITests {
    let database = SampleScenarios.secondary().database

    @Test func pageAndSubjectPage() throws {
        let id = database.timetables[0].id
        let model = GradesModel.make(database: database, timetableID: id, today: today, renderer: renderer())
        #expect(model.period == .term && model.periods == GradePeriod.allCases && model.hasAnyGrade)
        #expect(model.rows.map { $0.subject.shortName } == ["ANJ", "BIO", "CHE", "DEJ", "FYZ", "MAT", "SJL"])
        #expect(model.rows.map(\.averageText) == ["1.00", "1.00", "2.33", "1.00", "2.33", "1.33", "1.67"])
        #expect(model.overallText == "1.52")   // (5/3 + 4/3 + 1 + 7/3 + 7/3 + 1 + 1) / 7
        #expect(model.rows[5].accessibilityLabel == "Matematika, average 1.33, 2 grades")
        let german = GradesModel.make(database: database, timetableID: id, period: .all, today: today, renderer: renderer("de_DE"))
        #expect(german.overallText == "1,52" && german.period == .all)

        let page = SubjectGradesModel.make(database: database, subject: subject("MAT", database), period: .term, today: today,
                                           renderer: renderer())
        #expect(page.averageText == "1.33" && page.rows.map(\.title) == ["Ústna odpoveď", "Písomka 1"])
        #expect(page.rows.map(\.valueText) == ["2", "1"] && page.rows.map(\.weightText) == [nil, "Weight 2"])
        // After the term: no "This Term", and nothing in the new school year.
        let later = GradesModel.make(database: database, timetableID: id, period: .term, today: LocalDate("2027-09-10")!, renderer: renderer())
        #expect(later.period == .schoolYear && later.rows.isEmpty && later.overallText == nil && later.hasAnyGrade)
    }

    @Test func numbersParseWithCommaAndPoint() {
        let good: [(String, Int)] = [("1", 100), ("1.5", 150), ("1,25", 125), (" 92 ", 9200), ("0", 0), ("1000", 100_000), ("１，５", 150)]
        for (text, value) in good { #expect(GradeDraft.hundredths(from: text) == value, "\(text)") }
        for text in ["", " ", "a", "1.", ".5", "1.234", "1,000.5", "-1", "1 5", "99999999999999999999", "½"] {
            #expect(GradeDraft.hundredths(from: text) == nil, "\(text)")
        }
        for locale in ["en_GB", "sk_SK", "de_CH", "fr_FR", "ja_JP"] {
            for value in [0, 5, 150, 125, 9150, 100_000] {
                #expect(GradeDraft.hundredths(from: renderer(locale).formatter.hundredths(value)) == value, "\(locale) \(value)")
            }
        }
    }

    @Test func draftValidatesAndSaves() throws {
        var draft = GradeDraft(newOn: today)
        #expect(draft.issues == [.noSubject, .value] && draft.makeGrade() == nil)
        draft.setSubject(subject("MAT", database))
        draft.valueText = "1,5"
        draft.weightText = "0"
        #expect(draft.issues == [.weight])
        draft.weightText = "0.5"
        let grade = try #require(draft.makeGrade())
        #expect(grade.valueHundredths == 150 && grade.weightHundredths == 50 && grade.title.isEmpty && grade.date == today)
        let stored = try apply(.upsert(grade), to: database)
        #expect(stored.grades.count == database.grades.count + 1 && !stored.validate().contains { $0.severity == .error })

        // From a finished exam: its title, date and link.
        let exam = database.exams.first { $0.date < today }!
        let fromExam = GradeDraft(newOn: today, subject: subject("DEJ", database), exam: exam)
        #expect(fromExam.title == exam.title && fromExam.date == exam.date && fromExam.examID == exam.id)

        // Edit: numbers in the language's format; deleted meanwhile is not resurrected.
        var linked = grade
        linked.examID = exam.id
        var edit = GradeDraft(grade: linked, formatter: renderer("sk_SK").formatter)
        #expect(edit.valueText == "1,5" && edit.canSave && !edit.isNew)
        edit.title = " Ústna "
        guard case .save(let merged)? = edit.gradeForSave(stored: grade) else { Issue.record("save"); return }
        #expect(merged.title == "Ústna" && merged.examID == nil)   // the exam was deleted meanwhile
        var gone = grade
        gone.meta.isDeleted = true
        #expect(edit.gradeForSave(stored: gone) == .deletedMeanwhile && edit.gradeForSave(stored: nil) == .deletedMeanwhile)
    }

    @Test func subjectAndTimetableDeletionTakeTheGrades() throws {
        let maths = subject("MAT", database)
        #expect(TimetableManagement.subjectImpact(of: maths.id, in: database).grades == 2)
        let noMaths = try apply(TimetableManagement.deleteSubjectMutation(maths.id, in: database), to: database)
        #expect(noMaths.grades.filter(\.isDeleted).count == 2 && noMaths.grades.count == database.grades.count)

        var two = database
        var second = database.timetables[0]
        second.id = Timetable.ID(UUID())
        two.timetables.append(second)
        let id = database.timetables[0].id
        #expect(TimetableManagement.impact(of: id, in: two).grades == database.grades.count)
        let deleted = try apply(try #require(TimetableManagement.deleteMutation(id, in: two)), to: two)
        #expect(deleted.grades.allSatisfy(\.isDeleted) && !deleted.validate().contains { $0.severity == .error })
    }

    /// One device deletes the subject while another adds a grade to it.
    @Test func syncCleansUpGradesOfADeletedSubject() throws {
        let maths = subject("MAT", database)
        let remote = try apply(TimetableManagement.deleteSubjectMutation(maths.id, in: database), to: database)
        let grade = Grade(id: Grade.ID(UUID()), meta: EditorEntities.placeholderMeta, timetableID: maths.timetableID, subjectID: maths.id,
                          valueHundredths: 100, date: today)
        let local = try apply(.upsert(grade), to: database)
        let merged = try apply(.mergeRemote(remote), to: local)
        #expect(merged.grades.first { $0.id == grade.id }?.isDeleted == true)
        #expect(try apply(.mergeRemote(remote), to: merged) == merged)
    }

    @Test func removingTheSampleTakesGradesAndSessions() throws {
        let id = database.timetables[0].id
        var bare = database
        bare.grades = []
        bare.tasks.removeAll { $0.kind == .study }
        let record = SampleContent.record(for: id, in: bare)
        let impact = SampleContent.impact(of: record, in: database)
        // 11 grades and 3 open sessions go; the finished one stays without its links.
        #expect(impact.addedByUser == database.grades.count + 3 && impact.unlinkedItems == 1)
        let removed = try apply(try #require(SampleContent.removalMutation(record, in: database)), to: database)
        #expect(!removed.grades.contains { !$0.isDeleted })
        let left = removed.tasks.filter { !$0.isDeleted }
        #expect(left.count == 1 && left[0].isCompleted && left[0].examID == nil && left[0].subjectID == nil)
    }
}

@Suite("Focus filter target")
struct ReminderTargetTests {
    @Test func requestsAndSnoozesCarryTheTarget() throws {
        let database = SampleScenarios.secondary().database
        let plan = ReminderPlanner.plan(ReminderInputBuilder.input(database: database, context: context, now: SampleScenarios.referenceNow,
                                                                   options: ReminderPlanningOptions(canScheduleAlarms: false)))
        let builder = ReminderRequestBuilder(renderer: renderer(), context: context)
        let requests = plan.notifications.map { builder.request(for: $0) }
        #expect(requests.allSatisfy { $0.filterCriteria != nil } && Set(requests.map(\.filterCriteria)).isSuperset(of: ["exam", "study"]))
        let study = try #require(requests.first { $0.filterCriteria == "study" })
        #expect(study.title == "alkény" && study.body.hasPrefix("Revision from 15:00 to 15:45"))
        let delivered = DeliveredNotification(requestID: study.id, title: study.title, subtitle: nil, body: study.body, interruption: .active,
                                              threadID: study.threadID, categoryID: study.categoryID, userInfo: study.userInfo)
        #expect(builder.snooze(delivered, until: SampleScenarios.referenceNow).filterCriteria == "study")
        #expect(builder.testNotification(now: SampleScenarios.referenceNow).filterCriteria == nil)
        // A plan applied by an older version has no target.
        var old = plan.notifications[0]
        old.target = nil
        let json = try TabulaJSON.makeEncoder().encode(old)
        #expect(!String(decoding: json, as: UTF8.self).contains("target"))
        #expect(try TabulaJSON.makeDecoder().decode(PlannedNotification.self, from: json) == old)
    }
}

@Suite("Credits on the grade pages")
struct CreditsUITests {
    let database = SampleScenarios.university()

    @Test func cardAverageAndRows() throws {
        let id = database.timetables[0].id
        let model = GradesModel.make(database: database, timetableID: id, period: .all, today: today, renderer: renderer())
        // 6 + 5 + 6 + 5 + 3 credits, PROG and AP earned; PS has grades but no credits.
        #expect(model.credits == GradesModel.Credits(valueText: "9 of 25", fraction: 9.0 / 25.0))
        // (6 × 78 + 5 × 91.5 + 6 × 92.67 + 5 × 84) / 22 = 86.43; the normal average is unchanged.
        #expect(model.creditAverageText == "86.43" && model.creditAverageLeavesOut)
        let plain = GradesModel.make(database: SampleScenarios.secondary().database, timetableID: SampleScenarios.secondary().database.timetables[0].id,
                                     today: today, renderer: renderer())
        #expect(plain.credits == nil && plain.creditAverageText == nil && !plain.creditAverageLeavesOut)
        #expect(plain.rows.allSatisfy { $0.creditsText == nil })
        let prog = try #require(model.rows.first { $0.subject.shortName == "PROG" })
        #expect(prog.creditsText == "6 credits" && prog.creditsEarned && prog.accessibilityLabel.hasSuffix("6 credits, Earned"))
        let ma = try #require(model.rows.first { $0.subject.shortName == "MA" })
        #expect(ma.creditsText == "6 credits" && !ma.creditsEarned)
        let page = SubjectGradesModel.make(database: database, subject: subject("PROG", database), period: .all, today: today,
                                           renderer: renderer("de_DE"))
        #expect(page.creditsEarned)
        #expect(page.creditsText == "6 credits")   // English catalog; the number format is German
        // Only credits, no grades: the card still shows.
        var onlyCredits = database
        onlyCredits.grades = []
        #expect(GradesModel.make(database: onlyCredits, timetableID: id, today: today, renderer: renderer()).showsList)
    }

    @Test func decimalCreditsAndTheEditorRow() throws {
        var math = subject("MA", database)
        math.credits = SubjectCredits(hundredths: 750)
        #expect(SubjectGradesModel.make(database: database, subject: math, period: .all, today: today, renderer: renderer()).creditsText
                == "7.5 credits")
        #expect(SubjectGradesModel.make(database: database, subject: math, period: .all, today: today, renderer: renderer("de_DE")).creditsText
                == "7,5 credits")
        var draft = SubjectDraft(subject: math, formatter: renderer("de_DE").formatter)
        #expect(draft.creditsText == "7,5" && draft.hasCredits && !draft.creditsEarned && draft.issues.isEmpty)
        draft.creditsEarned = true
        #expect(draft.makeSubject()?.credits == SubjectCredits(hundredths: 750, earned: true))
        draft.creditsText = "61"
        #expect(draft.issues == [.badCredits] && !draft.canSave)
        draft.creditsText = " "
        #expect(draft.issues.isEmpty && draft.makeSubject()?.creditsHundredths == nil && draft.makeSubject()?.creditsEarned == nil)
        #expect(SubjectDraft(subject: subject("PS", database)).creditsText.isEmpty)
    }
}

@Suite("Credits-only school subjects and connecting again")
struct CreditsConnectionTests {
    typealias C = OwnTimetableConnectionTests

    /// Sign Out with Delete removes a subject the sync made only for its credits; connecting again brings it back, with them.
    @Test func comesBackOnConnectingAgain() throws {
        var current = C.snapshot
        current.subjects.append(SchoolSubject(externalID: "code:KX/ONL", name: "Len kredity", credits: SubjectCredits(hundredths: 300)))
        let made: Subject.ID = C.id("subject", "code:KX/ONL")
        let connected = try C.sync(nil, current, into: C.a, in: C.database)
        #expect(connected.subjects.first { $0.id == made }?.credits == SubjectCredits(hundredths: 300))
        let deleted = try C.sync(current, C.removal, into: C.a, in: connected)
        #expect(deleted.subjects.first { $0.id == made }?.isDeleted == true)
        let again = try C.apply(.applySchoolSync(previous: nil, current: current, into: C.a, connecting: true, confirmed: true,
                                                 today: C.today), to: deleted)
        let back = try #require(again.subjects.first { $0.id == made })
        #expect(!back.isDeleted && back.credits == SubjectCredits(hundredths: 300))
    }
}

import Foundation
import Testing
import TimetableCore
@testable import TimetableUI

// SCHOOL_SYNC §2–§4 above core: `DatabaseMutation.applySchoolSync` (validated, one mutation) and the EduPage flow state.

private func fixture(_ name: String) throws -> Data {
    var url = URL(fileURLWithPath: #filePath)
    for _ in 0..<4 { url.deleteLastPathComponent() }
    return try Data(contentsOf: url.appendingPathComponent("TimetableCore/Tests/Fixtures/edupage/\(name).json"))
}

private func apply(_ mutation: DatabaseMutation, to database: TabulaDatabase) throws -> TabulaDatabase {
    var clock = HybridLogicalClock(node: 0x5C)
    clock.receive(database.latestTimestamp, now: SampleScenarios.referenceNow)
    let result = try mutation.apply(to: database, clock: &clock, now: SampleScenarios.referenceNow)
    let verdict = MutationValidation.verdict(for: mutation, before: database.validate(), after: result.validate())
    guard case .accepted = verdict else { Issue.record("rejected: \(verdict)"); return result }
    return result
}

private let today = SyncSample.today

private enum SyncSample {
    static let today = LocalDate("2026-12-14")!

    static func lesson(_ id: String, _ subject: String, _ day: Weekday, _ period: String) -> SchoolLesson {
        SchoolLesson(externalID: id, subjectID: subject, weekday: day, periodID: period, room: "R1")
    }

    static func snapshot(_ lessons: [SchoolLesson], changes: [SchoolChange] = []) -> SchoolSnapshot {
        SchoolSnapshot(source: "edupage", scope: "school-a|class:c1", name: "1.A",
                       subjects: [SchoolSubject(externalID: "m", name: "Maths"), SchoolSubject(externalID: "p", name: "Physics")],
                       timetable: SchoolTimetable(periods: [SchoolPeriod(externalID: "1", label: "1", start: LocalTime("08:00")!, end: LocalTime("08:45")!),
                                                            SchoolPeriod(externalID: "2", label: "2", start: LocalTime("08:55")!, end: LocalTime("09:40")!)],
                                                  days: Weekday.workweek, lessons: lessons),
                       changes: SchoolPart(items: changes, range: LocalDateRange(start: today, end: today.adding(days: 13))))
    }

    static let first = snapshot([lesson("a", "m", .monday, "1"), lesson("b", "p", .monday, "2"), lesson("c", "m", .tuesday, "1")],
                                changes: [SchoolChange(externalID: "x", date: today, kind: .cancel, lessonID: "b")])
}

@Suite("School sync mutation")
struct SchoolSyncMutationTests {
    let database = SampleScenarios.secondary().database

    /// The preview counts what the apply does, with the same `today`: a lesson that ended last week and is gone from the answer,
    /// and one the school lists only for last week, take part in neither (without `today` the preview counted one removed and
    /// one added that the apply then left alone).
    @Test func thePreviewCountsWhatTheApplyDoesWithPastOnlyLessons() throws {
        func lastWeek(_ id: String, _ subject: String) -> SchoolLesson {
            SchoolLesson(externalID: id, subjectID: subject, weekday: .monday, periodID: "2",
                         validity: LocalDateRange(start: today.adding(days: -14), end: today.adding(days: -7)), room: "R1")
        }
        let a = SyncSample.lesson("a", "m", .monday, "1")
        let first = SyncSample.snapshot([a, lastWeek("old", "p")]), second = SyncSample.snapshot([a, lastWeek("late", "m")])
        let connected = try apply(.applySchoolSync(previous: nil, current: first, today: today.adding(days: -14)), to: database)
        let counts = try EduPageFlow.preview(second, previous: first, database: connected, today: today).get()
        let planned = try SchoolSyncPlanner.plan(previous: first, current: second, database: connected,
                                                 timetableID: SchoolSyncPlanner.timetableID(source: first.source, scope: first.scope),
                                                 confirmed: true, today: today).counts
        #expect(counts == planned && counts[.lessons]?.isEmpty != false)
        let applied = try apply(.applySchoolSync(previous: first, current: second, confirmed: true, today: today), to: connected)
        #expect(applied.lessons.filter { !$0.isDeleted }.count == connected.lessons.filter { !$0.isDeleted }.count)
    }

    @Test func addsAsANewActiveTimetableAndRefreshes() throws {
        let added = try apply(.applySchoolSync(previous: nil, current: SyncSample.first), to: database)
        let id = SchoolSyncPlanner.timetableID(source: "edupage", scope: "school-a|class:c1")
        #expect(added.settings.activeTimetableID == id)
        let timetable = try #require(added.timetables.first { $0.id == id })
        #expect(timetable.sortIndex == (database.timetables.filter { !$0.isDeleted }.map(\.sortIndex).max() ?? 0) + 1)
        #expect(added.lessons.filter { $0.timetableID == id && !$0.isDeleted }.count == 3)
        #expect(added.overrides.filter { $0.timetableID == id && !$0.isDeleted }.count == 1)
        // The user links a task to lesson b; the school then drops b: the lesson, its change and the link go.
        let lessonB: Lesson.ID = SchoolSyncPlanner.id("lesson", "b", source: "edupage", scope: "school-a|class:c1")
        let task = TaskItem(id: TaskItem.ID(UUID()), meta: EditorEntities.placeholderMeta, title: "Bring ruler", timetableID: id,
                            linkedLesson: LessonLink(lessonID: lessonB, date: today))
        let linked = try apply(.upsert(task), to: added)
        let second = SyncSample.snapshot([SyncSample.lesson("a", "m", .monday, "1"), SyncSample.lesson("c", "m", .tuesday, "1")])
        let refreshed = try apply(.applySchoolSync(previous: SyncSample.first, current: second), to: linked)
        #expect(refreshed.lessons.first { $0.id == lessonB }?.isDeleted == true)
        #expect(refreshed.overrides.filter { $0.timetableID == id && !$0.isDeleted }.isEmpty)
        #expect(refreshed.tasks.first { $0.id == task.id }?.linkedLesson == nil)
        #expect(refreshed.settings.activeTimetableID == id)
        // Nothing changed: the same answer again is a no-op.
        let again = try apply(.applySchoolSync(previous: second, current: second), to: refreshed)
        #expect(again == refreshed)
    }

    @Test func replacesTheCurrentTimetable() throws {
        let old = try #require(database.timetables.first { !$0.isDeleted })
        let replaced = try apply(.applySchoolSync(previous: nil, current: SyncSample.first, replacing: old.id), to: database)
        let id = SchoolSyncPlanner.timetableID(source: "edupage", scope: "school-a|class:c1")
        #expect(replaced.timetables.first { $0.id == old.id }?.isDeleted == true)
        #expect(replaced.timetables.first { $0.id == id }?.sortIndex == old.sortIndex)
        #expect(replaced.settings.activeTimetableID == id)
        #expect(throws: MutationError.notFound(.timetable, UUID(uuidString: "00000000-0000-4000-8000-000000000001")!)) {
            try apply(.applySchoolSync(previous: nil, current: SyncSample.first,
                                       replacing: Timetable.ID(UUID(uuidString: "00000000-0000-4000-8000-000000000001")!)), to: database)
        }
    }

    @Test func removedGradesAndHomeworkKeepNoText() throws {
        var first = SyncSample.first
        first.grades = SchoolPart(items: [SchoolGrade(externalID: "g", subjectID: "m", title: "CANARY-grade", valueHundredths: 100, date: today)])
        first.tasks = SchoolPart(items: [SchoolTask(externalID: "h", subjectID: "m", title: "CANARY-task", kind: .homework, due: today,
                                                    notes: "CANARY-notes")])
        first.exams = SchoolPart(items: [SchoolExam(externalID: "e", subjectID: "m", title: "CANARY-exam", kind: .test, date: today)])
        let added = try apply(.applySchoolSync(previous: nil, current: first), to: database)
        var second = first
        second.grades?.items = []
        second.tasks?.items = []
        second.exams?.items = []
        let removed = try apply(.applySchoolSync(previous: first, current: second, confirmed: true), to: added)
        let text = String(decoding: try removed.encoded(), as: UTF8.self)
        #expect(!text.contains("CANARY"))
        #expect(removed.grades.contains { $0.isDeleted } && removed.tasks.contains { $0.isDeleted && $0.title.isEmpty })
    }

    @Test func replacingTheSyncedTimetableIsARefresh() throws {
        let added = try apply(.applySchoolSync(previous: nil, current: SyncSample.first), to: database)
        let id = SchoolSyncPlanner.timetableID(source: "edupage", scope: "school-a|class:c1")
        let again = try apply(.applySchoolSync(previous: SyncSample.first, current: SyncSample.first, replacing: id), to: added)
        #expect(again.timetables.first { $0.id == id }?.isDeleted == false && again == added)
    }

    @Test func replacingMovesGradesAbsencesAndHomeworkBySubjectName() throws {
        // The old timetable has "Maths" (moves) and "History" (no namesake: its grade and absence would go).
        let old = try #require(database.timetables.first { !$0.isDeleted })
        var db = database
        let maths = Subject(id: Subject.ID(UUID()), meta: EditorEntities.placeholderMeta, timetableID: old.id, name: " maths ",
                            color: ColorValue(hex: "#112233")!)
        let history = Subject(id: Subject.ID(UUID()), meta: EditorEntities.placeholderMeta, timetableID: old.id, name: "History",
                              color: ColorValue(hex: "#445566")!)
        db = try apply(.batch([.upsert(maths), .upsert(history)]), to: db)
        let lesson = try #require(db.lessons.first { !$0.isDeleted && $0.timetableID == old.id })
        let grades = [Grade(id: Grade.ID(UUID()), meta: EditorEntities.placeholderMeta, timetableID: old.id, subjectID: maths.id, title: "Typed",
                            valueHundredths: 100, date: today),
                      Grade(id: Grade.ID(UUID()), meta: EditorEntities.placeholderMeta, timetableID: old.id, subjectID: history.id, title: "Gone",
                            valueHundredths: 200, date: today)]
        let absence = Absence(meta: EditorEntities.placeholderMeta, timetableID: old.id, lessonID: lesson.id, date: today, subjectID: maths.id)
        let task = TaskItem(id: TaskItem.ID(UUID()), meta: EditorEntities.placeholderMeta, title: "Revise", subjectID: maths.id, timetableID: old.id)
        db = try apply(.batch(grades.map { .upsert($0) } + [.upsert(absence), .upsert(task)]), to: db)
        let impact = DatabaseMutation.schoolSyncReplaceImpact(SyncSample.first, replacing: old.id, in: db)
        #expect(impact.grades == db.grades.filter { !$0.isDeleted && $0.timetableID == old.id && $0.subjectID != maths.id }.count)
        let replaced = try apply(.applySchoolSync(previous: nil, current: SyncSample.first, replacing: old.id), to: db)
        let id = SchoolSyncPlanner.timetableID(source: "edupage", scope: "school-a|class:c1")
        let newMaths = try #require(replaced.subjects.first { $0.timetableID == id && $0.name == "Maths" })
        #expect(replaced.grades.first { $0.id == grades[0].id }.map { ($0.timetableID, $0.subjectID, $0.isDeleted) } ?? (old.id, maths.id, true)
                    == (id, newMaths.id, false))
        #expect(replaced.grades.first { $0.id == grades[1].id }?.isDeleted == true)
        #expect(replaced.absences.first { $0.id == absence.id }.map { !$0.isDeleted && $0.timetableID == id && $0.subjectID == newMaths.id } == true)
        #expect(replaced.tasks.first { $0.id == task.id }.map { $0.timetableID == id && $0.subjectID == newMaths.id } == true)
    }

    @Test func suspiciousAnswersAreRefusedUntilConfirmed() throws {
        let added = try apply(.applySchoolSync(previous: nil, current: SyncSample.first), to: database)
        let empty = SyncSample.snapshot([])
        #expect(throws: MutationError.schoolSync(.suspiciousAnswer)) {
            try apply(.applySchoolSync(previous: SyncSample.first, current: empty), to: added)
        }
        let confirmed = try apply(.applySchoolSync(previous: SyncSample.first, current: empty, confirmed: true), to: added)
        let id = SchoolSyncPlanner.timetableID(source: "edupage", scope: "school-a|class:c1")
        #expect(confirmed.lessons.filter { $0.timetableID == id && !$0.isDeleted }.isEmpty)
        #expect(throws: MutationError.schoolSync(.noLessons)) { try apply(.applySchoolSync(previous: nil, current: empty), to: database) }
    }
}

@Suite("EduPage flow")
struct EduPageFlowTests {
    @Test func publishedSchoolToPreview() throws {
        var flow = EduPageFlow()
        flow.schoolInput = "not a school!"
        #expect(flow.submitSchool() == nil && flow.error == .invalidSchool)
        flow.schoolInput = "school-a.edupage.org"
        #expect(flow.submitSchool() == .timetablePage && flow.error == nil)
        #expect(flow.listRequest(today: today) == .timetableList(year: 2026))
        #expect(flow.received(list: try fixture("school-a-list"), today: today) == .timetable(number: "280"))
        flow.received(timetable: try fixture("school-a-tt"))
        #expect(flow.step == .chooseClass && flow.classes.map(\.name) == ["1.A", "1.B"])
        flow.classSearch = "b"
        #expect(flow.classes.map(\.name) == ["1.B"])
        flow.chooseClass("c1")
        #expect(flow.step == .chooseGroups && flow.divisions.count == 5)
        for division in flow.divisions { flow.setGroup(division.groups[0].id, in: division) }
        flow.setGroup(nil, in: flow.divisions[2]) // "None" in one division
        #expect(flow.group(in: flow.divisions[2]) == nil && flow.group(in: flow.divisions[0]) == flow.divisions[0].groups[0].id)
        #expect(flow.confirmGroups(today: today).isEmpty && flow.step == .preview)
        let requests = flow.datedRequests(today: today)
        #expect(requests.count == 2) // 14–20 and 21–27 December
        let (snapshot, leftOut) = try flow.snapshot(today: today, dated: [try fixture("school-a-cur")])
        #expect(leftOut.unplaced == 0 && snapshot.changes?.items.isEmpty == false)
        #expect(flow.selection?.className == "1.A" && flow.selection?.groups["1.skupina|2.skupina"] == "1.skupina")
        // A week that could not be read: no changes this time (nothing is deleted for days that were not read).
        let (partial, partialLeft) = try flow.snapshot(today: today, dated: [try fixture("school-a-cur"), Data("<html>".utf8)])
        #expect(partial.changes == nil && partialLeft.unreadableChanges == 1)
        let counts = try EduPageFlow.preview(snapshot, database: SampleScenarios.secondary().database, today: today).get()
        #expect(counts[.lessons]?.added == snapshot.timetable?.lessons.count)
    }

    /// A later read whose chosen group is gone asks for the groups again (never silently fewer lessons); equal group names in
    /// two divisions are kept apart by the division key.
    @Test func goneGroupsAreAskedAgain() throws {
        var flow = EduPageFlow()
        flow.schoolInput = "school-a"
        _ = flow.submitSchool()
        _ = flow.received(list: try fixture("school-a-list"), today: today)
        let answer = try fixture("school-a-tt")
        flow.received(timetable: answer)
        flow.chooseClass("c1")
        let first = flow.divisions[0]
        flow.setGroup(first.groups[0].id, in: first)
        #expect(flow.group(in: first) == first.groups[0].id && flow.group(in: flow.divisions[1]) == nil)
        let renamed = Data(String(decoding: answer, as: UTF8.self).replacingOccurrences(of: "\"1.skupina\"", with: "\"Group I\"").utf8)
        flow.received(timetable: renamed)
        #expect(flow.step == .chooseGroups && flow.error == .groupsChanged && flow.selection?.groups.isEmpty == true)
    }

    @Test func privateAndNothingPublished() throws {
        var flow = EduPageFlow()
        flow.schoolInput = "school-b"
        _ = flow.submitSchool()
        #expect(flow.received(list: try fixture("private-list"), today: today) == nil && flow.step == .signInRequired)
        var hidden = EduPageFlow()
        hidden.schoolInput = "school-c"
        _ = hidden.submitSchool()
        #expect(hidden.received(list: try fixture("hidden-list"), today: today) == nil && hidden.step == .nothingPublished)
        #expect(hidden.received(list: Data("<html>".utf8), today: today) == nil && hidden.error == .unreadable)
    }

    @Test func weekCycleIsDetectedOrAsked() throws {
        let base: [String: Any] = ["r": ["dbiAccessorRes": ["tables": [
            ["id": "periods", "data_rows": [["period": "1", "starttime": "08:00", "endtime": "08:45"]]],
            ["id": "weeks", "data_rows": [["id": "0", "name": "Week A", "short": "A"], ["id": "1", "name": "Week B", "short": "B"]]],
            ["id": "classes", "data_rows": [["id": "7", "name": "2.B"]]],
            ["id": "subjects", "data_rows": [["id": "m", "name": "Maths"], ["id": "p", "name": "Physics"]]],
            ["id": "lessons", "data_rows": [["id": "L1", "subjectid": "m", "classids": ["7"]], ["id": "L2", "subjectid": "p", "classids": ["7"]]]],
            ["id": "cards", "data_rows": [["id": "a", "lessonid": "L1", "period": "1", "days": "1", "weeks": "10"],
                                          ["id": "b", "lessonid": "L2", "period": "1", "days": "1", "weeks": "01"]]],
        ]]]]
        let list: [String: Any] = ["r": ["current": ["allow": true], "regular": ["default_num": "1", "timetables": [["tt_num": "1", "hidden": false]]]]]
        var flow = EduPageFlow()
        flow.schoolInput = "school-d"
        _ = flow.submitSchool()
        _ = flow.received(list: try JSONSerialization.data(withJSONObject: list), today: today)
        flow.received(timetable: try JSONSerialization.data(withJSONObject: base))
        flow.chooseClass("7")
        #expect(flow.step == .preview || flow.step == .chooseGroups)
        #expect(flow.confirmGroups(today: today).count == 2)
        let monday: [String: Any] = ["r": ["ttitems": [["type": "card", "date": "2026-12-14", "uniperiod": "1", "subjectid": "p", "classids": ["7"]]]]]
        flow.received(dated: [try JSONSerialization.data(withJSONObject: monday)], today: today)
        #expect(flow.step == .preview && flow.selection?.weekAnchor == .init(date: today, week: 2))
        // Nothing dated: the user is asked, and answers.
        var asked = flow
        asked.received(dated: [], today: today)
        #expect(asked.step == .chooseWeek && asked.weekNames == ["A", "B"])
        asked.chooseWeek(1, containing: today)
        let (snapshot, _) = try asked.snapshot(today: today)
        #expect(snapshot.timetable?.weekCycle?.anchorWeek == 1 && asked.step == .preview)
    }

    @Test func signInWithSecondFactorAndParts() throws {
        var flow = EduPageFlow()
        flow.schoolInput = "school-a"
        flow.startSignIn()
        let request = flow.signIn(name: "pupil", password: EduPageSecret("CANARY-password-1"))
        let login = try #require(request)
        #expect(login.path == "/login/mauth" && flow.step == .signIn)
        let two = #"{"users":[{"userid":"Student1","edupage":"school-a","esid":"s1","typ":"Student","need2fa":"1"},{"userid":"Student2","edupage":"school-b","esid":"s2","typ":"Student"}]}"#
        flow.received(login: Data(two.utf8))
        #expect(flow.step == .chooseAccount && flow.accounts.count == 2)
        flow.chooseAccount(flow.accounts[0])
        guard case .secondFactor = flow.step else { Issue.record("no second factor"); return }
        flow.received(secondFactorPage: Data(#"<script>var props = {"deviceNames":["Phone"],"email":"p***@x.sk"};</script>"#.utf8))
        #expect(flow.step == .secondFactor(EduPageSignIn.SecondFactor(deviceNames: ["Phone"], email: "p***@x.sk")))
        #expect(flow.received(poll: Data(#"{"status":"wait"}"#.utf8)) == nil)
        #expect(flow.received(poll: Data(#"{"status":"ok","data":"sec"}"#.utf8)) == .twoFactorComplete(secret: EduPageSecret("sec")))
        flow.received(secondFactorDone: Data(#"{"status":"ok","session":"CANARY-session-9"}"#.utf8))
        #expect(flow.step == .chooseParts && flow.session?.value == "CANARY-session-9" && flow.parts == Set(EduPageFlow.Part.allCases))
        // S12: neither the session nor the password shows when the flow or the account is printed or encoded.
        let printed = "\(flow) \(String(reflecting: flow)) \(Mirror(reflecting: flow).children.map { "\($0.value)" })"
        #expect(!printed.contains("CANARY"))
        #expect(!String(decoding: try JSONEncoder().encode(flow.account), as: UTF8.self).contains("CANARY"))
        flow.parts = [.grades, .homework]
        let requests = flow.confirmParts(today: today)
        #expect(requests.map(\.path) == ["/znamky/?barNoSkin=1&nadobdobie=P1", "/znamky/?barNoSkin=1&nadobdobie=P2",
                                         "/exam/?datefrom=2026-11-14&dateto=2027-04-13"])
        let grades = Data(#"znamkyStudentViewer({"predmety":{"m":{"p_meno":"Maths"}},"vsetkyUdalosti":{"edupage":{"e":{"p_typ_udalosti":"1"}}},"vsetkyZnamky":[{"znamkaid":"1","data":"2","datum":"2026-12-01","predmetid":"m","udalostid":"e"}]})"#.utf8)
        let homework = Data(#"homeworklist({"homeworks":[{"homeworkid":"h","typ":"hw","name":"Read","predmetid":"m","predmet_meno":"Maths","dateto":"2026-12-20"},{"homeworkid":"t","typ":"test","name":"Test","dateto":"2026-12-21"}]})"#.utf8)
        let base = SchoolSnapshot(source: "edupage", scope: "school-a|class:c1", name: "1.A")
        let (snapshot, leftOut) = try flow.adding(gradePages: [grades], homeworkPage: homework, to: base, today: today)
        #expect(leftOut == 0 && snapshot.grades?.items.count == 1 && snapshot.tasks?.items.count == 1)
        #expect(snapshot.exams == nil) // not asked for
        #expect(snapshot.subjects.map(\.name) == ["Maths"])
        flow.received(login: Data(#"{"users":[],"needEdupage":true}"#.utf8))
        #expect(flow.error == .wrongName)
    }
}

@Suite("School sync into the own timetable (mutation)")
struct SchoolSyncOwnTimetableMutationTests {
    /// Grades and exams go into the student's own timetable, onto the subject of the same name; the timetable, its lessons and
    /// the student's subjects stay as they are; an answer with a timetable is refused.
    @Test func gradesGoIntoTheOwnTimetable() throws {
        let database = SampleScenarios.secondary().database
        let own = try #require(database.settings.activeTimetableID)
        let mine = try #require(database.subjects.first { $0.timetableID == own && !$0.isDeleted })
        let current = SchoolSnapshot(source: "mais", scope: "truni|c1|student", name: "MAIS",
                                     subjects: [SchoolSubject(externalID: "code:X/1", name: mine.name.uppercased()),
                                                SchoolSubject(externalID: "code:X/2", name: "Úplne nový predmet")],
                                     grades: SchoolPart(items: [SchoolGrade(externalID: "g1", subjectID: "code:X/1", title: "B", valueHundredths: 150,
                                                                            weightHundredths: 500, date: today),
                                                                SchoolGrade(externalID: "g2", subjectID: "code:X/2", title: "A", valueHundredths: 100,
                                                                            weightHundredths: 300, date: today)],
                                                        range: LocalDateRange(start: today, end: today)))
        let after = try apply(.applySchoolSync(previous: nil, current: current, into: own), to: database)
        let grades = after.grades.filter { $0.id == SchoolSyncPlanner.id("grade", "g1", source: "mais", scope: "truni|c1|student") }
        #expect(grades.map(\.subjectID) == [mine.id] && grades.map(\.timetableID) == [own])
        #expect(after.subjects.first { $0.id == mine.id } == mine)
        #expect(after.timetables == database.timetables && after.lessons == database.lessons)
        #expect(after.subjects.filter { !$0.isDeleted }.count == database.subjects.filter { !$0.isDeleted }.count + 1)
        var withLessons = current
        withLessons.timetable = SchoolTimetable(periods: [], days: Weekday.workweek, lessons: [])
        #expect(throws: MutationError.schoolSync(.ownTimetable)) {
            try DatabaseMutation.applySchoolSync(previous: nil, current: withLessons, into: own).apply(to: database, clock: &Self.clock, now: SampleScenarios.referenceNow)
        }
    }

    nonisolated(unsafe) static var clock = HybridLogicalClock(node: 0x5D)
}

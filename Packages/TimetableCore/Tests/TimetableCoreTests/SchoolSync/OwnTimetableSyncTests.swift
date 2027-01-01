import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC §2 "Into your own timetable": grades and exams of a university that publishes no timetable go into the timetable
/// the student made (typed or from a photo), onto the student's subjects. All names and codes are invented.
@Suite("School sync into the own timetable")
struct OwnTimetableSyncTests {
    static let own = Timetable.ID(UUID(uuidString: "00000000-0000-0000-0000-0000000000A1")!)
    static let scope = "truni|c1|student"

    static func subject(_ n: Int, _ name: String, short: String? = nil, color: String = "#3366CC") -> Subject {
        Subject(id: Subject.ID(UUID(uuidString: String(format: "00000000-0000-0000-0000-%012d", n))!), meta: Fixture.meta(),
                timetableID: own, name: name, shortName: short, color: ColorValue(hex: color)!, defaultTeacher: "Moja poznámka")
    }

    static let algebra = subject(1, "Algebra 1", short: "ALG")
    static let chemistry = subject(2, "Chémia (KX/CHE)")
    static let history1 = subject(3, "Dejiny")
    static let history2 = subject(4, "dejiny ")
    static let sport = subject(5, "Šport", short: "KZ/TV1")

    static var database: TabulaDatabase {
        var db = SchoolSyncPlannerTests.empty
        db.timetables = [Timetable(id: own, meta: Fixture.meta(), name: "Môj rozvrh", timeStructure: .freeForm(defaultDurationMinutes: 90))]
        db.subjects = [algebra, chemistry, history1, history2, sport]
        return db
    }

    static func grade(_ code: String, _ n: Int, value: Int = 150, date: String = "2027-01-08") -> SchoolGrade {
        SchoolGrade(externalID: "code:\(code)|term:5001|final#\(n)", subjectID: "code:" + code, title: "B", valueHundredths: value,
                    weightHundredths: 500, date: Fixture.date(date))
    }

    static func snapshot(_ grades: [SchoolGrade], exams: [SchoolExam] = [], names: [String: String] = [:]) -> SchoolSnapshot {
        let defaults = ["KX/ALG1": "Algebra 1", "KX/CHE": "Chemistry", "KY/DEJ": "Dejiny", "KX/NEW": "Nový predmet", "KZ/TV1": "Telesná výchova"]
        let codes = Set(grades.map(\.subjectID) + exams.compactMap(\.subjectID)).sorted()
        let subjects = codes.map { SchoolSubject(externalID: $0, name: names[String($0.dropFirst(5))] ?? defaults[String($0.dropFirst(5))] ?? $0) }
        return SchoolSnapshot(source: "mais", scope: scope, name: "MAIS", subjects: subjects,
                              grades: grades.isEmpty ? SchoolPart(items: []) : SchoolPart(items: grades,
                                  range: LocalDateRange(start: grades.map(\.date).min()!, end: grades.map(\.date).max()!)),
                              exams: SchoolPart(items: exams, range: LocalDateRange(start: Fixture.date("2027-01-10"), end: Fixture.date("2029-01-09"))))
    }

    static let first = snapshot([grade("KX/ALG1", 1), grade("KX/CHE", 1), grade("KY/DEJ", 1), grade("KX/NEW", 1), grade("KZ/TV1", 1)],
                                exams: [SchoolExam(externalID: "e1", subjectID: "code:KX/ALG1", title: "Algebra 1", kind: .final,
                                                   date: Fixture.date("2027-01-20"))])

    /// Plans and applies like the app; returns the database and the plan.
    static func sync(_ previous: SchoolSnapshot?, _ current: SchoolSnapshot, into db: TabulaDatabase, matches: [String: Subject.ID] = [:],
                     corrected: Set<String> = [],
                     confirmed: Bool = true) throws -> (TabulaDatabase, SchoolSyncPlan) {
        let plan = try SchoolSyncPlanner.plan(previous: previous, current: current, database: db, into: own, matches: matches, corrected: corrected,
                                              confirmed: confirmed, today: Fixture.date("2027-01-10"))
        var clock = TestClock()
        let result = try SchoolSyncPlannerTests.apply(plan, to: db, clock: &clock)
        #expect(result.validate().filter { $0.severity == .error }.isEmpty)
        return (result, plan)
    }

    static func subjectOf(_ code: String, in db: TabulaDatabase) -> Subject? {
        let grade = db.grades.first { !$0.isDeleted && $0.id == SchoolSyncPlanner.id("grade", "code:\(code)|term:5001|final#1", source: "mais", scope: scope) }
        return grade.flatMap { grade in db.subjects.first { $0.id == grade.subjectID } }
    }

    // MARK: Connect

    @Test func gradesAndExamsLandOnTheStudentsSubjects() throws {
        let (db, plan) = try Self.sync(nil, Self.first, into: Self.database)
        #expect(Self.subjectOf("KX/ALG1", in: db)?.id == Self.algebra.id)            // by name
        #expect(Self.subjectOf("KX/CHE", in: db)?.id == Self.chemistry.id)           // by the code in the name
        #expect(Self.subjectOf("KZ/TV1", in: db)?.id == Self.sport.id)               // by the code as the short name
        // "Dejiny" twice in the timetable: no match; "Nový predmet": none. Each gets a subject of its own.
        #expect(plan.unmatchedSubjects.map(\.externalID) == ["code:KX/NEW", "code:KY/DEJ"])
        #expect(Self.subjectOf("KY/DEJ", in: db).map { [Self.history1.id, Self.history2.id].contains($0.id) } == false)
        #expect(plan.subjectMatches == ["code:KX/ALG1": Self.algebra.id, "code:KX/CHE": Self.chemistry.id, "code:KZ/TV1": Self.sport.id])
        #expect(db.exams.first?.subjectID == Self.algebra.id && db.exams.first?.timetableID == Self.own)
        // The timetable and the student's subjects are as they were; no lesson, bell schedule or second timetable.
        #expect(db.timetables == Self.database.timetables && db.lessons.isEmpty && db.bellSchedules.isEmpty)
        for subject in Self.database.subjects { #expect(db.subjects.first { $0.id == subject.id } == subject) }
        #expect(db.subjects.filter { !$0.isDeleted }.count == 7)
    }

    @Test func anAnswerWithATimetableOrChangesIsRefused() throws {
        var withTimetable = Self.first
        withTimetable.timetable = SchoolTimetable(periods: [], days: Weekday.workweek, lessons: [])
        #expect(throws: SchoolSyncError.ownTimetable) {
            try SchoolSyncPlanner.plan(previous: nil, current: withTimetable, database: Self.database, into: Self.own)
        }
        var withChanges = Self.first
        withChanges.changes = SchoolPart(items: [], range: LocalDateRange(start: Fixture.date("2027-01-10"), end: Fixture.date("2027-01-10")))
        #expect(throws: SchoolSyncError.ownTimetable) {
            try SchoolSyncPlanner.plan(previous: nil, current: withChanges, database: Self.database, into: Self.own)
        }
        var deleted = Self.database
        deleted.timetables[0].meta.isDeleted = true
        #expect(throws: SchoolSyncError.timetableDeleted) { try SchoolSyncPlanner.plan(previous: nil, current: Self.first, database: deleted, into: Self.own) }
    }

    // MARK: Refresh

    @Test func theMatchSurvivesARenameAndANewNamesake() throws {
        var (db, plan) = try Self.sync(nil, Self.first, into: Self.database)
        // The student renames Algebra and later adds another "Algebra 1".
        let index = try #require(db.subjects.firstIndex { $0.id == Self.algebra.id })
        db.subjects[index].name = "Lineárna algebra"
        db.subjects.append(Self.subject(9, "Algebra 1"))
        let next = Self.snapshot(Self.first.grades!.items + [Self.grade("KX/ALG1", 2, value: 100, date: "2027-01-09")])
        for matches in [plan.subjectMatches, [:]] {   // with the kept map, and on a phone without it (found from the stored grades)
            let (after, again) = try Self.sync(Self.first, next, into: db, matches: matches)
            let second = try #require(after.grades.first { $0.id == SchoolSyncPlanner.id("grade", "code:KX/ALG1|term:5001|final#2", source: "mais", scope: Self.scope) })
            #expect(second.subjectID == Self.algebra.id)
            #expect(again.subjectMatches["code:KX/ALG1"] == Self.algebra.id)
            #expect(after.subjects.first { $0.id == Self.algebra.id }?.name == "Lineárna algebra")
        }
        plan = try Self.sync(Self.first, next, into: db, matches: plan.subjectMatches).1
        #expect(plan.unmatchedSubjects.map(\.externalID) == ["code:KX/NEW", "code:KY/DEJ"])
    }

    @Test func theStudentsChoiceMovesTheGradesAndTheOwnSubjectGoes() throws {
        let (db, plan) = try Self.sync(nil, Self.first, into: Self.database)
        let made = try #require(Self.subjectOf("KY/DEJ", in: db))
        var matches = plan.subjectMatches
        matches["code:KY/DEJ"] = Self.history2.id
        let (after, again) = try Self.sync(Self.first, Self.first, into: db, matches: matches)
        #expect(Self.subjectOf("KY/DEJ", in: after)?.id == Self.history2.id)
        #expect(after.subjects.first { $0.id == made.id }?.isDeleted == true)
        #expect(again.unmatchedSubjects.map(\.externalID) == ["code:KX/NEW"])
        #expect(after.subjects.first { $0.id == Self.history2.id } == Self.history2)
        // A second phone (no map) finds the same subject from the moved grade.
        let phone = try SchoolSyncPlanner.plan(previous: nil, current: Self.first, database: after, into: Self.own, today: Fixture.date("2027-01-10"))
        #expect(phone.subjectMatches == again.subjectMatches && phone.grades.isEmpty && phone.subjects.isEmpty && phone.deletedSubjects.isEmpty)
    }

    @Test func theStudentsSubjectIsNeverDeletedByTheSync() throws {
        let (db, _) = try Self.sync(nil, Self.first, into: Self.database)
        // The last school grade of Algebra leaves; later the connection is removed with its data.
        let fewer = Self.snapshot(Self.first.grades!.items.filter { $0.subjectID != "code:KX/ALG1" }, exams: Self.first.exams!.items)
        let (after, _) = try Self.sync(Self.first, fewer, into: db)
        #expect(after.subjects.first { $0.id == Self.algebra.id } == Self.algebra)
        var emptied = fewer
        emptied.subjects = []
        emptied.grades = SchoolPart(items: [])
        emptied.exams = SchoolPart(items: [])
        let (gone, _) = try Self.sync(fewer, emptied, into: after)
        #expect(gone.grades.allSatisfy(\.isDeleted) && gone.exams.allSatisfy(\.isDeleted))
        for subject in Self.database.subjects { #expect(gone.subjects.first { $0.id == subject.id } == subject) }
        #expect(gone.subjects.filter { !$0.isDeleted }.count == Self.database.subjects.count)
        #expect(gone.timetables == Self.database.timetables)
    }

    @Test func aSubjectOrGradeTheStudentDeletedStaysDeleted() throws {
        var (db, plan) = try Self.sync(nil, Self.first, into: Self.database)
        let made = try #require(Self.subjectOf("KX/NEW", in: db))
        let index = try #require(db.subjects.firstIndex { $0.id == made.id })
        db.subjects[index].meta.isDeleted = true
        // The app deletes a subject's grades with it.
        for i in db.grades.indices where db.grades[i].subjectID == made.id { db.grades[i].meta.isDeleted = true }
        let gradeIndex = try #require(db.grades.firstIndex { $0.subjectID == Self.chemistry.id })
        db.grades[gradeIndex].meta.isDeleted = true
        (db, plan) = try Self.sync(Self.first, Self.first, into: db, matches: plan.subjectMatches)
        #expect(db.subjects.first { $0.id == made.id }?.isDeleted == true && db.grades[gradeIndex].isDeleted)
        #expect(plan.grades.isEmpty && plan.subjects.isEmpty)
    }

    /// SCHOOL_SYNC §2 credits: a subject made only for its credits stays while the school lists it (a blank cell clears the
    /// credits); after Skip deleted it, only an explicit "Add as New" brings it back.
    @Test func aCreditsOnlySubjectSurvivesABlankCellAndComesBackOnAddAsNew() throws {
        let external = "code:KX/ONL"
        var first = Self.first
        first.subjects.append(SchoolSubject(externalID: external, name: "Len kredity", credits: SubjectCredits(hundredths: 300)))
        let made: Subject.ID = SchoolSyncPlanner.id("subject", external, source: "mais", scope: Self.scope)
        func stored(_ db: TabulaDatabase) -> Subject? { db.subjects.first { $0.id == made } }
        let (db, _) = try Self.sync(nil, first, into: Self.database)
        #expect(stored(db)?.credits == SubjectCredits(hundredths: 300))
        // (a) The cell is blank once: nothing changes (credits and subject stay), also at the next refresh.
        var blank = first
        blank.subjects[blank.subjects.count - 1].credits = nil
        let (cleared, _) = try Self.sync(first, blank, into: db)
        #expect(stored(cleared)?.isDeleted == false && stored(cleared)?.credits == SubjectCredits(hundredths: 300))
        #expect(try stored(Self.sync(blank, blank, into: cleared).0)?.isDeleted == false)
        // (b) Skip (left out of the answer) deletes it; listed again without a pick it stays deleted.
        var skipped = first
        skipped.subjects.removeLast()
        let (gone, _) = try Self.sync(first, skipped, into: db)
        #expect(stored(gone)?.isDeleted == true)
        #expect(try stored(Self.sync(skipped, first, into: gone).0)?.isDeleted == true)
        // "Add as New": the derived ID picked just now brings it back with its credits.
        let (back, _) = try Self.sync(skipped, first, into: gone, matches: [external: made], corrected: [external])
        #expect(stored(back)?.isDeleted == false && stored(back)?.credits == SubjectCredits(hundredths: 300))
    }

    @Test func suspiciousAnswersAskFirst() throws {
        let (db, _) = try Self.sync(nil, Self.first, into: Self.database)
        #expect(throws: SchoolSyncError.suspiciousAnswer) {
            try SchoolSyncPlanner.plan(previous: Self.first, current: Self.snapshot([Self.grade("KX/ALG1", 1)]), database: db, into: Self.own)
        }
    }


    // MARK: Review 2027-01-02

    /// The student corrects a wrong automatic match: the imported items move to the chosen subject (items the student moved one
    /// by one stay), and a second phone without the map finds the chosen one.
    @Test func aCorrectedMatchMovesTheImportedItems() throws {
        let twoGrades = Self.snapshot(Self.first.grades!.items + [Self.grade("KX/ALG1", 2)], exams: Self.first.exams!.items)
        var (db, plan) = try Self.sync(nil, twoGrades, into: Self.database)
        #expect(plan.subjectMatches["code:KX/ALG1"] == Self.algebra.id)
        // The student moves one grade by hand, then says Algebra is another subject of theirs.
        let right = Self.subject(9, "Lineárna algebra")
        db.subjects.append(right)
        let moved = try #require(db.grades.firstIndex { $0.id == SchoolSyncPlanner.id("grade", "code:KX/ALG1|term:5001|final#2", source: "mais", scope: Self.scope) })
        db.grades[moved].subjectID = Self.history1.id
        var matches = plan.subjectMatches
        matches["code:KX/ALG1"] = right.id
        (db, plan) = try Self.sync(twoGrades, twoGrades, into: db, matches: matches, corrected: ["code:KX/ALG1"])
        #expect(Self.subjectOf("KX/ALG1", in: db)?.id == right.id)
        #expect(db.grades[moved].subjectID == Self.history1.id)
        #expect(db.exams.first { !$0.isDeleted }?.subjectID == right.id)
        #expect(plan.subjectMatches["code:KX/ALG1"] == right.id)
        let phone = try SchoolSyncPlanner.plan(previous: nil, current: twoGrades, database: db, into: Self.own, today: Fixture.date("2027-01-10"))
        #expect(phone.subjectMatches["code:KX/ALG1"] == right.id)
    }

    /// "None of mine": the derived ID as the choice keeps the school subject apart, also when its own subject does not exist yet.
    @Test func noneOfMineIsTheDerivedID() throws {
        let own: Subject.ID = SchoolSyncPlanner.id("subject", "code:KX/ALG1", source: "mais", scope: Self.scope)
        let (db, plan) = try Self.sync(nil, Self.first, into: Self.database, matches: ["code:KX/ALG1": own])
        #expect(Self.subjectOf("KX/ALG1", in: db)?.id == own && plan.subjectMatches["code:KX/ALG1"] == own)
        #expect(db.subjects.first { $0.id == Self.algebra.id } == Self.algebra)
    }

    /// A subject the sync made and the student deleted is not asked about again.
    @Test func aDeletedOwnSubjectIsNotAskedAboutAgain() throws {
        var (db, _) = try Self.sync(nil, Self.first, into: Self.database)
        let made = try #require(Self.subjectOf("KX/NEW", in: db))
        let index = try #require(db.subjects.firstIndex { $0.id == made.id })
        db.subjects[index].meta.isDeleted = true
        for i in db.grades.indices where db.grades[i].subjectID == made.id { db.grades[i].meta.isDeleted = true }
        let plan = try Self.sync(Self.first, Self.first, into: db).1
        #expect(plan.unmatchedSubjects.map(\.externalID) == ["code:KY/DEJ"])
    }

    /// Items or subjects of this connection in another timetable: refused until a move step exists (no references across
    /// timetables); a refresh in the same timetable is not affected.
    @Test func itemsInAnotherTimetableAreRefused() throws {
        let (db, _) = try Self.sync(nil, Self.first, into: Self.database)
        var other = db
        let second = Timetable.ID(UUID())
        other.timetables.append(Timetable(id: second, meta: Fixture.meta(), name: "Druhý", timeStructure: .freeForm(defaultDurationMinutes: 45)))
        #expect(throws: SchoolSyncError.connectedElsewhere) {
            try SchoolSyncPlanner.plan(previous: Self.first, current: Self.first, database: other, into: second, confirmed: true)
        }
        #expect(throws: Never.self) { try SchoolSyncPlanner.plan(previous: Self.first, current: Self.first, database: other, into: Self.own, confirmed: true) }
    }

    /// The student deleted the timetable the connection went into (its subjects and grades stay live rows of a dead timetable)
    /// and connects again into another one: that is not "elsewhere", and everything lands in the new timetable.
    @Test func aDeletedTargetTimetableDoesNotBlockConnectingElsewhere() throws {
        var (db, _) = try Self.sync(nil, Self.first, into: Self.database)
        db.timetables[0].meta.isDeleted = true
        let second = Timetable.ID(UUID())
        db.timetables.append(Timetable(id: second, meta: Fixture.meta(), name: "Nový", timeStructure: .freeForm(defaultDurationMinutes: 45)))
        let plan = try SchoolSyncPlanner.plan(previous: nil, current: Self.first, database: db, into: second, confirmed: true,
                                              today: Fixture.date("2027-01-10"))
        var clock = TestClock()
        let result = try SchoolSyncPlannerTests.apply(plan, to: db, clock: &clock)
        #expect(result.validate().filter { $0.severity == .error }.isEmpty)
        let live = result.grades.filter { !$0.isDeleted }
        #expect(live.count == Self.first.grades?.items.count && live.allSatisfy { $0.timetableID == second })
        let subjects = Dictionary(result.subjects.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        #expect(live.allSatisfy { subjects[$0.subjectID].map { !$0.isDeleted && $0.timetableID == second } == true })
        #expect(result.exams.filter { !$0.isDeleted }.allSatisfy { $0.timetableID == second })
    }

    // MARK: Two phones, removal, where the connection is

    /// Two phones with different choices for one school subject: the last explicit pick moves the items once, then both phones
    /// settle on where the items are and write nothing more (both orders).
    @Test func twoPhonesWithDifferentChoicesSettle() throws {
        let seminar = Self.subject(6, "Seminár"), ethics = Self.subject(7, "Etika")
        for (firstPick, lastPick) in [(seminar.id, ethics.id), (ethics.id, seminar.id)] {
            var db = Self.database
            db.subjects += [seminar, ethics]
            var plan: SchoolSyncPlan
            (db, plan) = try Self.sync(nil, Self.first, into: db)
            var one = plan.subjectMatches, two = plan.subjectMatches
            one["code:KX/NEW"] = firstPick
            (db, plan) = try Self.sync(Self.first, Self.first, into: db, matches: one, corrected: ["code:KX/NEW"])
            one = plan.subjectMatches
            two["code:KX/NEW"] = lastPick
            (db, plan) = try Self.sync(Self.first, Self.first, into: db, matches: two, corrected: ["code:KX/NEW"])
            two = plan.subjectMatches
            #expect(Self.subjectOf("KX/NEW", in: db)?.id == lastPick)
            for round in 0..<3 {
                for phone in 0..<2 {
                    (db, plan) = try Self.sync(Self.first, Self.first, into: db, matches: phone == 0 ? one : two)
                    #expect(plan.isEmpty, "round \(round) phone \(phone)")
                    if phone == 0 { one = plan.subjectMatches } else { two = plan.subjectMatches }
                }
            }
            #expect(one["code:KX/NEW"] == lastPick && two["code:KX/NEW"] == lastPick)
            #expect(Self.subjectOf("KX/NEW", in: db)?.id == lastPick)
        }
    }

    /// The student changes their mind several times: each explicit pick moves the items (A → B → C → A), and the refresh after
    /// it writes nothing.
    @Test func eachExplicitPickMovesTheItems() throws {
        let b = Self.subject(6, "Seminár"), c = Self.subject(7, "Etika")
        var db = Self.database
        db.subjects += [b, c]
        var plan: SchoolSyncPlan
        (db, plan) = try Self.sync(nil, Self.first, into: db)
        let a = try #require(plan.subjectMatches["code:KX/ALG1"])
        for pick in [b.id, c.id, a] {
            var matches = plan.subjectMatches
            matches["code:KX/ALG1"] = pick
            (db, plan) = try Self.sync(Self.first, Self.first, into: db, matches: matches, corrected: ["code:KX/ALG1"])
            #expect(Self.subjectOf("KX/ALG1", in: db)?.id == pick && db.exams.first { !$0.isDeleted }?.subjectID == pick)
            #expect(plan.subjectMatches["code:KX/ALG1"] == pick)
            (db, plan) = try Self.sync(Self.first, Self.first, into: db, matches: plan.subjectMatches)
            #expect(plan.isEmpty)
        }
    }

    /// Removing the connection with its data works from any live timetable: the items go by ID wherever they are, and so do the
    /// subjects the sync made there; the student's subjects stay. A refresh with items is still refused there.
    @Test func aRemovalIsNotStoppedByAnotherTimetable() throws {
        var (db, _) = try Self.sync(nil, Self.first, into: Self.database)
        let other = Timetable.ID(UUID())
        db.timetables.append(Timetable(id: other, meta: Fixture.meta(), name: "Druhý", timeStructure: .freeForm(defaultDurationMinutes: 45)))
        let made = try #require(Self.subjectOf("KX/NEW", in: db))
        let empty = SchoolSnapshot(source: "mais", scope: Self.scope, name: "MAIS", subjects: [], grades: SchoolPart(items: []),
                                   exams: SchoolPart(items: []))
        #expect(throws: SchoolSyncError.connectedElsewhere) {
            try SchoolSyncPlanner.plan(previous: Self.first, current: Self.first, database: db, into: other, confirmed: true)
        }
        let plan = try SchoolSyncPlanner.plan(previous: Self.first, current: empty, database: db, into: other, confirmed: true,
                                              today: Fixture.date("2027-01-10"))
        var clock = TestClock()
        let result = try SchoolSyncPlannerTests.apply(plan, to: db, clock: &clock)
        #expect(result.validate().filter { $0.severity == .error }.isEmpty)
        #expect(result.grades.allSatisfy(\.isDeleted) && result.exams.allSatisfy(\.isDeleted))
        #expect(result.subjects.first { $0.id == made.id }?.isDeleted == true)
        for subject in Self.database.subjects { #expect(result.subjects.first { $0.id == subject.id } == subject) }
        #expect(SchoolSyncPlanner.connectedTimetable(previous: Self.first, current: empty, database: result) == nil)
    }

    /// Where the connection is: the live timetable with the most of its live items, then the smallest ID; a deleted one never.
    @Test func theConnectedTimetableIsWhereMostItemsAre() throws {
        #expect(SchoolSyncPlanner.connectedTimetable(previous: nil, current: Self.first, database: Self.database) == nil)
        var (db, _) = try Self.sync(nil, Self.first, into: Self.database)
        #expect(SchoolSyncPlanner.connectedTimetable(previous: nil, current: Self.first, database: db) == Self.own)
        let low = Timetable.ID(UUID(uuidString: "00000000-0000-0000-0000-000000000001")!)
        db.timetables.append(Timetable(id: low, meta: Fixture.meta(), name: "Druhý", timeStructure: .freeForm(defaultDurationMinutes: 45)))
        // Own holds two made subjects (KY/DEJ, KX/NEW), five grades and an exam: eight. Four grades move: a tie, the smaller ID.
        #expect(db.subjects.filter { !$0.isDeleted && $0.timetableID == Self.own }.count == Self.database.subjects.count + 2)
        for index in db.grades.indices.prefix(4) { db.grades[index].timetableID = low }
        #expect(SchoolSyncPlanner.connectedTimetable(previous: nil, current: Self.first, database: db) == low)
        // A deleted grade does not count: three against four.
        db.grades[db.grades.startIndex].meta.isDeleted = true
        #expect(SchoolSyncPlanner.connectedTimetable(previous: nil, current: Self.first, database: db) == Self.own)
        db.grades[db.grades.startIndex].meta.isDeleted = false
        db.grades[db.grades.startIndex + 4].timetableID = low
        #expect(SchoolSyncPlanner.connectedTimetable(previous: nil, current: Self.first, database: db) == low)
        db.timetables[1].meta.isDeleted = true
        #expect(SchoolSyncPlanner.connectedTimetable(previous: nil, current: Self.first, database: db) == Self.own)
    }

    // MARK: Property

    /// Random own timetables with similar names, refreshes, renames, deletions and a second phone: the sync never changes or
    /// deletes a subject of the student, never touches the timetable, every live school grade sits on a live subject of that
    /// timetable, a match once made stays, and a second phone without the map comes to the same matches.
    @Test func randomTimetablesRefreshesRenamesAndASecondPhone() throws {
        let pool = ["Algebra", "algebra", "Álgebra", "Fyzika", "Fyzika (KX/F)", "Dejiny", "Chémia", "Seminár", "Seminár 1", "Etika"]
        let codes = ["KX/ALG", "KX/F", "KY/DEJ", "KX/CHE", "KZ/SEM", "KZ/ETI", "KX/NEW"]
        let names = ["KX/ALG": "Algebra", "KX/F": "Fyzika", "KY/DEJ": "Dejiny", "KX/CHE": "Chemistry", "KZ/SEM": "Seminár",
                     "KZ/ETI": "Etika", "KX/NEW": "Nový"]
        for seed in 1...40 {
            var rng = TestRNG(seed: UInt64(seed) &* 0x5EED)
            var db = SchoolSyncPlannerTests.empty
            db.timetables = [Timetable(id: Self.own, meta: Fixture.meta(), name: "Môj", timeStructure: .freeForm(defaultDurationMinutes: 90))]
            for n in 0..<Int.random(in: 2...6, using: &rng) {
                db.subjects.append(Self.subject(100 + n, pool.randomElement(using: &rng)!, short: Bool.random(using: &rng) ? codes.randomElement(using: &rng) : nil))
            }
            let userIDs = Set(db.subjects.map(\.id))
            var expected = Dictionary(db.subjects.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
            var previous: SchoolSnapshot?
            var matches: [String: Subject.ID] = [:]
            var seen: [String: Subject.ID] = [:]
            for round in 0..<6 {
                let grades = codes.shuffled(using: &rng).prefix(Int.random(in: 1...codes.count, using: &rng)).flatMap { code in
                    (1...Int.random(in: 1...2, using: &rng)).map { Self.grade(code, $0, date: "2027-01-05") }
                }
                let current = Self.snapshot(Array(grades), names: names)
                let (after, plan) = try Self.sync(previous, current, into: db, matches: matches)
                db = after
                // The student's subjects: exactly as the student left them.
                for (id, subject) in expected { #expect(db.subjects.first { $0.id == id } == subject, "seed \(seed) round \(round)") }
                #expect(db.timetables.count == 1 && db.lessons.isEmpty && db.bellSchedules.isEmpty)
                let live = Set(db.subjects.filter { !$0.isDeleted && $0.timetableID == Self.own }.map(\.id))
                for grade in db.grades where !grade.isDeleted { #expect(live.contains(grade.subjectID), "seed \(seed)") }
                // A match once made to a subject of the student stays (renames, namesakes).
                for (external, id) in plan.subjectMatches where userIDs.contains(id) {
                    if let before = seen[external], db.subjects.first(where: { $0.id == before })?.isDeleted == false {
                        #expect(before == id, "seed \(seed) \(external)")
                    }
                    seen[external] = id
                }
                // A second phone: same matches for every school subject with a stored grade, nothing added twice.
                let phone = try SchoolSyncPlanner.plan(previous: nil, current: current, database: db, into: Self.own, confirmed: true,
                                                       today: Fixture.date("2027-01-10"))
                #expect(phone.grades.isEmpty && phone.subjects.isEmpty, "seed \(seed)")
                for (external, id) in plan.subjectMatches where db.grades.contains(where: { $0.subjectID == id && !$0.isDeleted
                    && $0.id == SchoolSyncPlanner.id("grade", "\(external)|term:5001|final#1", source: "mais", scope: Self.scope) }) {
                    #expect(phone.subjectMatches[external] == id, "seed \(seed) \(external)")
                }
                previous = current.keepingUnread(from: previous)
                matches = plan.subjectMatches
                // The student edits: renames one of theirs, adds a namesake, sometimes deletes one.
                if let index = db.subjects.indices.filter({ userIDs.contains(db.subjects[$0].id) && !db.subjects[$0].isDeleted }).randomElement(using: &rng) {
                    switch Int.random(in: 0...2, using: &rng) {
                    case 0: db.subjects[index].name += " (nové)"
                    case 1:
                        db.subjects[index].meta.isDeleted = true
                        let gone = db.subjects[index].id
                        for i in db.grades.indices where db.grades[i].subjectID == gone { db.grades[i].meta.isDeleted = true }
                    default: break
                    }
                    expected[db.subjects[index].id] = db.subjects[index]
                }
                if Bool.random(using: &rng) {
                    let namesake = Self.subject(200 + round, pool.randomElement(using: &rng)!)
                    db.subjects.append(namesake)
                    expected[namesake.id] = namesake
                }
            }
        }
    }

    /// New subjects of their own take the palette in order (not every second colour), also after a subject with a negative sortIndex.
    @Test func newSubjectsTakeThePaletteInOrder() throws {
        var db = Self.database
        db.subjects = db.subjects.map { subject in
            var subject = subject
            subject.sortIndex = -5
            return subject
        }
        let current = Self.snapshot([Self.grade("KX/NEW", 1), Self.grade("KQ/ONE", 1), Self.grade("KQ/TWO", 1)])
        let (_, plan) = try Self.sync(nil, current, into: db)
        let made = plan.subjects.sorted { ($0.sortIndex ?? 0) < ($1.sortIndex ?? 0) }
        let palette = PalettePack.classic.colors.map(\.value)
        #expect(made.map(\.sortIndex) == [-4, -3, -2])
        #expect(made.map(\.color) == [-4, -3, -2].map { palette[LocalDate.floorMod($0, palette.count)] })
        #expect(Set(made.map(\.color)).count == 3)
    }
}

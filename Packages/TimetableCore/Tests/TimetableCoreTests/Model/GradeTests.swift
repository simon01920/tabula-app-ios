import Foundation
import Testing
@testable import TimetableCore

/// Student tools (DOMAIN_MODEL Appendix D): grades, revision sessions and the quiet switch in the stored data.
@Suite("Student tools: stored data")
struct StudentToolsModelTests {
    typealias F = AbsenceFixture

    static func grade(_ n: UInt64, _ value: Int, weight: Int = 100, subject: Subject.ID = F.math, date: String = "2026-10-05",
                      exam: Exam.ID? = nil, meta: EntityMeta = Fixture.meta()) -> Grade {
        Grade(id: SyncFixture.id(n, namespace: 0x6D), meta: meta, timetableID: F.tt, subjectID: subject, title: "Test \(n)",
              valueHundredths: value, weightHundredths: weight, date: Fixture.date(date), examID: exam)
    }

    static func session(_ n: UInt64, exam: Exam.ID, due: String = "2026-10-08", end: String = "15:45", minutes: Int? = 45,
                        done: Bool = false) -> TaskItem {
        TaskItem(id: SyncFixture.id(n, namespace: 0x6E), meta: Fixture.meta(), title: "Topic", kind: .study, subjectID: F.math,
                 timetableID: F.tt, due: .dateTime(Fixture.date(due), Fixture.time(end)),
                 completedAt: done ? Fixture.now : nil, examID: exam, durationMinutes: minutes)
    }

    static let exam = Exam(id: SyncFixture.id(1, namespace: 0x6F), meta: Fixture.meta(), timetableID: F.tt, subjectID: F.math,
                           title: "Algebra", date: Fixture.date("2026-10-20"))

    static func filled() -> TabulaDatabase {
        var db = F.database()
        db.exams = [exam]
        db.grades = [grade(2, 150, weight: 200), grade(1, 300, exam: exam.id)]
        db.tasks = [session(1, exam: exam.id)]
        db.settings.quietDuringLessons = true
        return db
    }

    @Test func oldStoresKeepTheirBytes() throws {
        let bytes = try Fixture.fullDatabase().encoded()
        let text = String(decoding: bytes, as: UTF8.self)
        for key in ["grades", "examID", "durationMinutes", "quietDuringLessons"] { #expect(!text.contains(key), "\(key)") }
        #expect(try TabulaDatabase.decode(from: bytes).encoded() == bytes)
    }

    @Test func everythingRoundTripsWithUnknownFields() throws {
        var db = Self.filled()
        db.unknownFields.setFields(EntityUnknownFields(fields: ["colour": .string("blue")]), for: .grade, id: db.grades[0].id.uuid)
        let bytes = try db.encoded()
        let text = String(decoding: bytes, as: UTF8.self)
        #expect(text.contains(#""colour":"blue""#) && text.contains(#""quietDuringLessons":true"#))
        #expect(text.contains(#""valueHundredths":150,"weightHundredths":200"#))
        let decoded = try TabulaDatabase.decode(from: bytes)
        #expect(decoded == db.canonicalized() && decoded.grades.map(\.valueHundredths) == [300, 150])
        #expect(try decoded.encoded() == bytes)
        #expect(!db.validate().contains { $0.severity != .info })
    }

    @Test func recordsTravelThroughBackupAndCloud() throws {
        let db = Self.filled()
        #expect(BackupRestoreCounts.of(db)["grade"] == 2)
        let batch = CloudRecordBatch(try db.cloudRecords())
        #expect(batch.rejected.isEmpty && batch.database.grades.count == 2)
        #expect(batch.database.tasks.first?.examID == Self.exam.id)
        var clock = HybridLogicalClock(node: 9)
        clock.receive(db.latestTimestamp, now: Fixture.now)
        let replaced = try BackupRestore.apply(F.database(), to: db, mode: .replace, clock: &clock, now: Fixture.now)
        #expect(replaced.grades.count == 2 && replaced.grades.allSatisfy(\.isDeleted))
    }

    @Test func gradesOfTwoDevicesMerge() throws {
        let base = Self.filled()
        var a = base, b = base
        var clockA = HybridLogicalClock(node: 1), clockB = HybridLogicalClock(node: 2)
        clockA.receive(base.latestTimestamp, now: Fixture.now)
        clockB.receive(base.latestTimestamp, now: Fixture.now)
        // A changes the value and adds one, B changes the weight of the same grade and adds another.
        var value = a.grades[0]; value.valueHundredths = 100
        a.grades[0] = try MutationStamper.stamp(old: a.grades[0], new: value, clock: &clockA, now: Fixture.now)
        a.grades.append(Self.grade(3, 200, meta: .created(at: clockA.tick(now: Fixture.now))))
        var weight = b.grades[0]; weight.weightHundredths = 300
        b.grades[0] = try MutationStamper.stamp(old: b.grades[0], new: weight, clock: &clockB, now: Fixture.now)
        b.grades.append(Self.grade(4, 250, meta: .created(at: clockB.tick(now: Fixture.now))))
        let merged = try SyncMerge.merge(local: a, remote: b)
        #expect(merged == (try SyncMerge.merge(local: b, remote: a)))
        #expect(merged.grades.count == 4)
        let edited = try #require(merged.grades.first { $0.id == value.id })
        #expect(edited.valueHundredths == 100 && edited.weightHundredths == 300)
    }

    @Test func validationReportsBadValues() {
        var db = Self.filled()
        db.grades = [Self.grade(1, -1), Self.grade(2, 100, weight: 0), Self.grade(3, 100, subject: SyncFixture.id(99)),
                     Self.grade(4, 100, exam: SyncFixture.id(98))]
        db.tasks = [Self.session(1, exam: SyncFixture.id(98), minutes: 601)]
        let issues = db.validate()
        func severity(_ type: EntityType, _ field: String) -> ValidationIssue.Severity? {
            issues.first { $0.entityType == type && $0.field == field }?.severity
        }
        #expect(severity(.grade, "valueHundredths") == .error && severity(.grade, "weightHundredths") == .error)
        // Soft: a record that syncs before its subject or exam must not make the merge fail.
        #expect(severity(.grade, "subjectID") == .warning && severity(.grade, "examID") == .warning)
        #expect(severity(.task, "examID") == .warning && severity(.task, "durationMinutes") == .error)
    }

    @Test func sessionsAreNeverSharedAndStartBeforeTheirEnd() throws {
        var db = Self.filled()
        db.tasks.append(TaskItem(id: SyncFixture.id(7), meta: Fixture.meta(), title: "Essay", timetableID: F.tt))
        let payload = try ShareExport.makePayload(from: db, timetableID: F.tt, includeTasks: true).payload
        #expect(payload.tasks.map(\.title) == ["Essay"])
        #expect(!String(decoding: try TabulaJSON.makeEncoder().encode(payload), as: UTF8.self).contains("Test 1"))
        let session = db.tasks[0]
        #expect(session.studyStart == Fixture.time("15:00"))
        #expect(Self.session(2, exam: Self.exam.id, end: "00:20").studyStart == nil)   // would start the day before
        #expect(Self.session(3, exam: Self.exam.id, minutes: nil).studyStart == nil)
        #expect(!TaskKind.selectableValues.contains(.study) && TaskKind.study.isKnown)
        var repeating = session
        repeating.repeatRule = RepeatRule(frequency: .weekly)
        let next = try #require(repeating.nextOccurrence(createdAt: .zero))
        #expect(next.studyStart == Fixture.time("15:00") && next.examID == Self.exam.id)
    }
}

/// `BackupArchive.liveCounts` under a short name.
private enum BackupRestoreCounts {
    static func of(_ database: TabulaDatabase) -> [String: Int] { BackupArchive.liveCounts(database) }
}

@Suite("Grade averages")
struct GradeAverageTests {
    typealias F = AbsenceFixture
    typealias M = StudentToolsModelTests

    @Test func weightedMeanRoundsHalfUp() {
        #expect(GradeAverage.weighted([]) == nil)
        #expect(GradeAverage.weighted([M.grade(1, 100, weight: 200), M.grade(2, 300)]) == 167)   // 5/3
        #expect(GradeAverage.weighted([M.grade(1, 100), M.grade(2, 101)]) == 101)                 // 1.005 → 1.01
        #expect(GradeAverage.weighted([M.grade(1, 100, weight: 300), M.grade(2, 101)]) == 100)    // 1.0025
        #expect(GradeAverage.weighted([M.grade(1, 100_000, weight: 10_000), M.grade(2, 100_000)]) == 100_000)
        #expect(GradeAverage.weighted([M.grade(1, .max, weight: .max), M.grade(2, 250)]) == 250)  // damaged data left out
    }

    @Test func overallIsTheMeanOfUnroundedSubjectMeans() {
        // Math 1/3, Physics 1/6 (hundredths): 0.25 → 0; rounding first (0 + 0) would hide the next case.
        let math = [M.grade(1, 0), M.grade(2, 0), M.grade(3, 1)]
        let physics = [0, 0, 0, 0, 0, 1].enumerated().map { M.grade(UInt64(10 + $0.offset), $0.element, subject: F.physics) }
        #expect(GradeAverage.summary(of: math + physics).overallHundredths == 0)
        // 4/3 and 5/3 → exactly 1.5 → 2.
        let thirds = [M.grade(1, 1), M.grade(2, 1), M.grade(3, 2), M.grade(4, 2, subject: F.physics),
                      M.grade(5, 2, subject: F.physics), M.grade(6, 1, subject: F.physics)]
        let summary = GradeAverage.summary(of: thirds)
        #expect(summary.overallHundredths == 2 && summary.subjects.map(\.averageHundredths) == [1, 2])
        #expect(summary.subjects.map(\.count) == [3, 3])
        #expect(GradeAverage.summary(of: []) == GradeAverage.Summary(overallHundredths: nil, subjects: []))
    }

    @Test func periodsSelectTheGrades() {
        var db = F.database()   // Winter term 2026-09-21…2027-01-31
        db.grades = [M.grade(1, 100, date: "2026-09-10"), M.grade(2, 200, date: "2026-10-05"), M.grade(3, 300, date: "2026-06-01"),
                     M.grade(4, 400, subject: SyncFixture.id(99))]
        func values(_ period: GradePeriod, _ today: String = "2026-10-06") -> [Int] {
            GradeAverage.grades(of: F.tt, in: db, period: period, today: Fixture.date(today)).map(\.valueHundredths)
        }
        #expect(values(.term) == [200] && values(.schoolYear) == [200, 100] && values(.all) == [200, 100, 300])
        #expect(GradePeriod.initial(today: Fixture.date("2026-10-06"), terms: db.terms) == .term)
        #expect(GradePeriod.available(today: Fixture.date("2026-09-10"), terms: db.terms) == [.schoolYear, .all])
        #expect(values(.term, "2026-09-10") == [200, 100])   // no current term: the school year
    }

    @Test func gradesOfDeletedOwnersAreOrphans() {
        var db = F.database()
        db.grades = [M.grade(1, 100), M.grade(2, 200, subject: F.physics)]
        #expect(GradeAverage.orphanedRecordIDs(in: db).isEmpty)
        db.subjects[1].meta.isDeleted = true
        #expect(GradeAverage.orphanedRecordIDs(in: db) == [db.grades[1].id])
        db.timetables[0].meta.isDeleted = true
        #expect(GradeAverage.orphanedRecordIDs(in: db).count == 2)
    }

    /// Reference: exact fractions with a common denominator.
    @Test func randomAveragesMatchExactArithmetic() {
        var rng = TestRNG(seed: 0x6EAD)
        for _ in 0..<500 {
            let grades = (0..<Int.random(in: 1...8, using: &rng)).map {
                M.grade(UInt64($0), Int.random(in: 0...1000, using: &rng), weight: Int.random(in: 1...6, using: &rng),
                        subject: [F.math, F.physics, F.chemistry][Int.random(in: 0...2, using: &rng)])
            }
            var numerator = 0, denominator = 1
            let groups = Dictionary(grouping: grades, by: \.subjectID)
            for own in groups.values {
                let points = own.reduce(0) { $0 + $1.valueHundredths * $1.weightHundredths }
                let weight = own.reduce(0) { $0 + $1.weightHundredths }
                (numerator, denominator) = (numerator * weight + points * denominator, denominator * weight)
            }
            denominator *= groups.count
            #expect(GradeAverage.summary(of: grades.shuffled(using: &rng)).overallHundredths
                    == (2 * numerator + denominator) / (2 * denominator))
        }
    }
}

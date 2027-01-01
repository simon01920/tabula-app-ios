import Foundation
import Testing
@testable import TimetableCore

/// Credits (STUDENT_TOOLS §7): the two optional subject fields, totals, the credit-weighted average, and what school sync writes.
@Suite("Credits")
struct CreditsTests {
    typealias F = AbsenceFixture
    typealias M = StudentToolsModelTests
    typealias O = OwnTimetableSyncTests

    static func credited(_ db: TabulaDatabase, _ values: [Subject.ID: SubjectCredits?]) -> TabulaDatabase {
        var db = db
        for index in db.subjects.indices { if let value = values[db.subjects[index].id] { db.subjects[index].credits = value } }
        return db
    }

    // MARK: Stored data

    @Test func oldDataDecodesAndNewKeysRoundTrip() throws {
        let bytes = try Fixture.fullDatabase().encoded()
        #expect(!String(decoding: bytes, as: UTF8.self).contains("credits"))
        let db = Self.credited(F.database(), [F.math: SubjectCredits(hundredths: 750, earned: true), F.physics: SubjectCredits(hundredths: 500)])
        let text = String(decoding: try db.encoded(), as: UTF8.self)
        #expect(text.contains(#""creditsEarned":true,"creditsHundredths":750"#) || text.contains(#""creditsHundredths":750"#))
        #expect(!text.contains(#""creditsEarned":false"#))   // not earned is stored as no key
        let decoded = try TabulaDatabase.decode(from: try db.encoded())
        #expect(decoded == db.canonicalized() && decoded.subjects.map(\.credits?.hundredths) == [750, 500, nil])
        #expect(!db.validate().contains { $0.severity == .error })
        // Backup and iCloud records carry them.
        let batch = CloudRecordBatch(try db.cloudRecords())
        #expect(batch.rejected.isEmpty && batch.database.subjects.first { $0.id == F.math }?.credits == SubjectCredits(hundredths: 750, earned: true))
    }

    /// An older build does not know the keys: kept as unknown fields and written back (simulated with names this build does not
    /// know either), so a second device on an older version never wipes them.
    @Test func olderBuildsKeepTheKeys() throws {
        let db = Self.credited(F.database(), [F.math: SubjectCredits(hundredths: 600, earned: true)])
        guard case .object(var root) = try SyncJSONParser.parse(db.encoded()), case .array(var subjects)? = root["subjects"],
              case .object(var math)? = subjects.first else { Issue.record("unexpected JSON shape"); return }
        math["creditsHundredthsNext"] = math.removeValue(forKey: "creditsHundredths")
        math["creditsEarnedNext"] = math.removeValue(forKey: "creditsEarned")
        subjects[0] = .object(math)
        root["subjects"] = .array(subjects)
        let older = try TabulaDatabase.decode(from: TabulaJSON.makeEncoder().encode(JSONValue.object(root)))
        let resaved = String(decoding: try older.encoded(), as: UTF8.self)
        #expect(resaved.contains(#""creditsEarnedNext":true"#) && resaved.contains(#""creditsHundredthsNext":600"#))
        #expect(EntityFieldCatalog.fieldKeys(for: .subject).isSuperset(of: ["creditsHundredths", "creditsEarned"]))
    }

    @Test func twoDevicesMergeFieldByField() throws {
        let base = F.database()
        var a = base, b = base
        var clockA = HybridLogicalClock(node: 1), clockB = HybridLogicalClock(node: 2)
        clockA.receive(base.latestTimestamp, now: Fixture.now)
        clockB.receive(base.latestTimestamp, now: Fixture.now)
        var credited = a.subjects[0]; credited.credits = SubjectCredits(hundredths: 600, earned: true)
        a.subjects[0] = try MutationStamper.stamp(old: a.subjects[0], new: credited, clock: &clockA, now: Fixture.now)
        var renamed = b.subjects[0]; renamed.name = "Mathematics"
        b.subjects[0] = try MutationStamper.stamp(old: b.subjects[0], new: renamed, clock: &clockB, now: Fixture.now)
        let merged = try SyncMerge.merge(local: a, remote: b)
        #expect(merged == (try SyncMerge.merge(local: b, remote: a)))
        #expect(merged.subjects[0].name == "Mathematics" && merged.subjects[0].credits == SubjectCredits(hundredths: 600, earned: true))
    }

    @Test func damagedValuesAreReportedAndLeftOut() {
        var db = F.database()
        db.subjects[0].creditsHundredths = 6001
        db.subjects[1].creditsHundredths = -1
        db.subjects[2].creditsEarned = true   // earned without credits: nothing
        #expect(db.validate().filter { $0.field == "creditsHundredths" && $0.severity == .error }.count == 2)
        #expect(db.subjects.allSatisfy { $0.credits == nil } && CreditSummary.totals(of: F.tt, in: db) == nil)
    }

    /// Credits may be shared (a course property), whether they are earned never.
    @Test func shareCarriesCreditsButNeverEarned() throws {
        let db = Self.credited(F.database(), [F.math: SubjectCredits(hundredths: 750, earned: true)])
        let payload = try ShareExport.makePayload(from: db, timetableID: F.tt, includeTasks: false).payload
        #expect(payload.subjects.map(\.creditsHundredths).contains(750))
        let json = String(decoding: try ShareCodec.canonicalJSON(payload), as: UTF8.self)
        #expect(json.contains(#""cr":750"#) && !json.contains("arned"))
        var ids = SequentialIDGenerator(namespace: 0x5C)
        var clock = HybridLogicalClock(node: 3)
        let imported = try ShareImport.materialize(try ShareCodec.decode(ShareFixture.envelope(json: json)), ids: &ids, clock: &clock,
                                                   now: Fixture.now)
        let math = try #require(imported.subjects.first { $0.name == "Math" })
        #expect(math.credits == SubjectCredits(hundredths: 750, earned: false) && math.creditsEarned == nil)
        // Out of range is refused; a payload without the key (older apps) imports without credits.
        #expect(throws: ShareError.self) {
            try ShareCodec.decode(ShareFixture.envelope(json: json.replacingOccurrences(of: #""cr":750"#, with: #""cr":6001"#)))
        }
        let old = try ShareCodec.decode(ShareFixture.envelope(json: json.replacingOccurrences(of: #","cr":750"#, with: "")))
        #expect(old.subjects.allSatisfy { $0.creditsHundredths == nil })
    }

    // MARK: Totals and average

    @Test func totalsCountEveryLiveSubjectWhateverThePeriod() {
        var db = Self.credited(F.database(), [F.math: SubjectCredits(hundredths: 600, earned: true), F.physics: SubjectCredits(hundredths: 450),
                                              F.chemistry: SubjectCredits(hundredths: 0, earned: true)])
        #expect(CreditSummary.totals(of: F.tt, in: db) == CreditSummary.Totals(earnedHundredths: 600, totalHundredths: 1050))
        #expect(CreditSummary.totals(of: F.other, in: db) == nil)
        db.subjects[0].meta.isDeleted = true
        #expect(CreditSummary.totals(of: F.tt, in: db) == CreditSummary.Totals(earnedHundredths: 0, totalHundredths: 450))
        // Huge: every subject at the maximum.
        db.subjects = (0..<500).map { Subject(id: SyncFixture.id(UInt64(100 + $0)), meta: Fixture.meta(), timetableID: F.tt, name: "S", color: .black) }
        for index in db.subjects.indices { db.subjects[index].credits = SubjectCredits(hundredths: 6000, earned: true) }
        #expect(CreditSummary.totals(of: F.tt, in: db)?.totalHundredths == 3_000_000)
    }

    @Test func weightedAverageUsesUnroundedMeansAndLeavesSubjectsWithoutCreditsOut() {
        let db = Self.credited(F.database(), [F.math: SubjectCredits(hundredths: 600), F.physics: SubjectCredits(hundredths: 300),
                                              F.chemistry: SubjectCredits(hundredths: 0)])
        // Math 1/3 (unrounded 0.333…), Physics 2 → (6 × 1/3 + 3 × 2) / 9 = 8/9 = 0.888… → 0.89.
        let grades = [M.grade(1, 0), M.grade(2, 0), M.grade(3, 1), M.grade(4, 2, subject: F.physics)]
        #expect(CreditSummary.weightedAverage(of: grades, subjects: db.subjects) == .init(averageHundredths: 1, leftOut: 0))
        let more = [M.grade(1, 100), M.grade(2, 200, weight: 300), M.grade(3, 300, subject: F.physics), M.grade(4, 100, subject: F.chemistry),
                    M.grade(5, 100, subject: SyncFixture.id(99))]
        // Math 1.75 × 6 + Physics 3 × 3 = 19.5 / 9 = 2.1666… → 2.17; Chemistry (0 credits) and the unknown subject are left out.
        #expect(CreditSummary.weightedAverage(of: more, subjects: db.subjects) == .init(averageHundredths: 217, leftOut: 2))
        // No grades, or grades only where there are no credits: no average.
        #expect(CreditSummary.weightedAverage(of: [], subjects: db.subjects) == .init(averageHundredths: nil, leftOut: 0))
        #expect(CreditSummary.weightedAverage(of: [M.grade(1, 100, subject: F.chemistry)], subjects: db.subjects)
                == .init(averageHundredths: nil, leftOut: 1))
        // An exact half rounds up: (1 × 1 + 1 × 2) / 2 hundredths = 1.5 → 2.
        let halves = Self.credited(db, [F.math: SubjectCredits(hundredths: 100), F.physics: SubjectCredits(hundredths: 100)])
        #expect(CreditSummary.weightedAverage(of: [M.grade(1, 1), M.grade(2, 2, subject: F.physics)], subjects: halves.subjects).averageHundredths == 2)
        // Huge values and damaged grades.
        let huge = Self.credited(db, [F.math: SubjectCredits(hundredths: 6000), F.physics: SubjectCredits(hundredths: 6000)])
        #expect(CreditSummary.weightedAverage(of: [M.grade(1, 100_000, weight: 10_000), M.grade(2, 100_000, subject: F.physics),
                                                   M.grade(3, .max, weight: .max)], subjects: huge.subjects).averageHundredths == 100_000)
    }

    // MARK: School sync

    @Test func fillRule() {
        let six = SubjectCredits(hundredths: 600), sixEarned = SubjectCredits(hundredths: 600, earned: true)
        let five = SubjectCredits(hundredths: 500)
        #expect(SchoolSyncPlanner.credits(stored: nil, written: nil, school: six) == .some(six))          // empty: filled
        #expect(SchoolSyncPlanner.credits(stored: six, written: six, school: sixEarned) == .some(sixEarned))  // as written: updated
        #expect(SchoolSyncPlanner.credits(stored: five, written: six, school: sixEarned) == nil)          // typed: stays
        #expect(SchoolSyncPlanner.credits(stored: six, written: nil, school: sixEarned) == .some(sixEarned))  // no last answer, same number
        #expect(SchoolSyncPlanner.credits(stored: five, written: nil, school: sixEarned) == nil)
        #expect(SchoolSyncPlanner.credits(stored: six, written: six, school: nil) == nil)                  // not read: nothing
        #expect(SchoolSyncPlanner.credits(stored: six, written: five, school: six) == nil)                 // nothing to do
    }

    static func withCredits(_ snapshot: SchoolSnapshot, _ values: [String: SubjectCredits]) -> SchoolSnapshot {
        var snapshot = snapshot
        for index in snapshot.subjects.indices { snapshot.subjects[index].credits = values[snapshot.subjects[index].externalID] }
        return snapshot
    }

    static let alg = "code:KX/ALG1", new = "code:KX/NEW"

    @Test func syncFillsUpdatesAndKeepsTypedCredits() throws {
        let first = Self.withCredits(O.first, [Self.alg: SubjectCredits(hundredths: 600), Self.new: SubjectCredits(hundredths: 400)])
        var (db, _) = try O.sync(nil, first, into: O.database)
        func algebra(_ db: TabulaDatabase) -> SubjectCredits? { db.subjects.first { $0.id == O.algebra.id }?.credits }
        #expect(algebra(db) == SubjectCredits(hundredths: 600))                   // the student's subject, filled
        #expect(O.subjectOf("KX/NEW", in: db)?.credits == SubjectCredits(hundredths: 400))   // made by the sync: directly
        #expect(db.subjects.first { $0.id == O.algebra.id }?.name == O.algebra.name)      // nothing else written
        // The school marks it earned: still as the sync wrote it, so it follows.
        let passed = Self.withCredits(O.first, [Self.alg: SubjectCredits(hundredths: 600, earned: true)])
        (db, _) = try O.sync(first.keepingUnread(from: nil), passed, into: db)
        #expect(algebra(db) == SubjectCredits(hundredths: 600, earned: true))
        // Not read this time: keepingUnread keeps the last credits, nothing changes.
        let unread = Self.withCredits(O.first, [:]).keepingUnread(from: passed)
        #expect(unread.subjects.first { $0.externalID == Self.alg }?.credits == SubjectCredits(hundredths: 600, earned: true))
        // The student types another number: the school never changes it again.
        db.subjects[db.subjects.firstIndex { $0.id == O.algebra.id }!].credits = SubjectCredits(hundredths: 500)
        let changed = Self.withCredits(O.first, [Self.alg: SubjectCredits(hundredths: 700, earned: true)])
        (db, _) = try O.sync(passed, changed, into: db)
        #expect(algebra(db) == SubjectCredits(hundredths: 500))
    }

    @Test func secondDeviceReinstallAndDelete() throws {
        let first = Self.withCredits(O.first, [Self.alg: SubjectCredits(hundredths: 600)])
        let (synced, _) = try O.sync(nil, first, into: O.database)
        // A second phone or a reinstall (no last answer): the same number counts as the sync's, so "earned" follows.
        let passed = Self.withCredits(O.first, [Self.alg: SubjectCredits(hundredths: 600, earned: true)])
        let (second, _) = try O.sync(nil, passed, into: synced)
        #expect(second.subjects.first { $0.id == O.algebra.id }?.credits == SubjectCredits(hundredths: 600, earned: true))
        // Sign Out with Delete clears them only while unchanged.
        let removal = SchoolSnapshot(source: "mais", scope: O.scope, name: "MAIS", subjects: [], grades: SchoolPart(items: []),
                                     exams: SchoolPart(items: []))
        let (deleted, _) = try O.sync(passed, removal, into: second)
        #expect(deleted.subjects.first { $0.id == O.algebra.id }?.credits == nil)
        var typed = second
        typed.subjects[typed.subjects.firstIndex { $0.id == O.algebra.id }!].credits = SubjectCredits(hundredths: 500, earned: true)
        let (kept, _) = try O.sync(passed, removal, into: typed)
        #expect(kept.subjects.first { $0.id == O.algebra.id }?.credits == SubjectCredits(hundredths: 500, earned: true))
        // Connecting again after Delete fills them again.
        let (again, _) = try O.sync(nil, passed, into: deleted)
        #expect(again.subjects.first { $0.id == O.algebra.id }?.credits == SubjectCredits(hundredths: 600, earned: true))
    }

    /// A school subject with credits but no grade and no match (enrolled, or completed without a letter) is made, so the total
    /// is right; one with neither credits nor items is not. It stays at the next refresh, goes with Skip and with Sign Out with
    /// Delete when nothing of the student's uses it.
    @Test func creditsOnlySubjectsAreMadeKeptAndRemoved() throws {
        var first = Self.withCredits(O.first, [Self.alg: SubjectCredits(hundredths: 600)])
        first.subjects += [SchoolSubject(externalID: "code:KX/ONL", name: "Len kredity", credits: SubjectCredits(hundredths: 300)),
                           SchoolSubject(externalID: "code:KX/NON", name: "Nič")]
        let made: Subject.ID = SchoolSyncPlanner.id("subject", "code:KX/ONL", source: "mais", scope: O.scope)
        let none: Subject.ID = SchoolSyncPlanner.id("subject", "code:KX/NON", source: "mais", scope: O.scope)
        let (db, plan) = try O.sync(nil, first, into: O.database)
        #expect(db.subjects.first { $0.id == made }?.credits == SubjectCredits(hundredths: 300))
        #expect(plan.unmatchedSubjects.map(\.externalID).contains("code:KX/ONL") && !db.subjects.contains { $0.id == none })
        #expect(CreditSummary.totals(of: O.own, in: db)?.totalHundredths == 900)
        // The next refresh keeps it.
        let stored = first.keepingUnread(from: nil)
        let (again, refresh) = try O.sync(stored, first, into: db)
        #expect(again.subjects.first { $0.id == made }?.isDeleted == false && refresh.deletedSubjects.isEmpty)
        // Skip (the app leaves a skipped subject out of the answer): never made, or gone when nothing uses it.
        var skipped = first
        skipped.subjects.removeAll { $0.externalID == "code:KX/ONL" }
        #expect(try !O.sync(nil, skipped, into: O.database).0.subjects.contains { $0.id == made })
        #expect(try O.sync(stored, skipped, into: again).0.subjects.first { $0.id == made }?.isDeleted == true)
        // Sign Out with Delete: it goes, unless something of the student's is on it.
        let removal = SchoolSnapshot(source: "mais", scope: O.scope, name: "MAIS", subjects: [], grades: SchoolPart(items: []),
                                     exams: SchoolPart(items: []))
        #expect(try O.sync(stored, removal, into: again).0.subjects.first { $0.id == made }?.isDeleted == true)
        var own = again
        own.tasks.append(TaskItem(id: SyncFixture.id(70), meta: Fixture.meta(), title: "Esej", subjectID: made, timetableID: O.own))
        let kept = try O.sync(stored, removal, into: own).0.subjects.first { $0.id == made }
        #expect(kept?.isDeleted == false && kept?.credits == nil)   // the credits it wrote go, the subject stays
    }

    // MARK: A corrected match (review F1): the last answer's credits count where they were written

    static func credits(_ id: Subject.ID, _ db: TabulaDatabase) -> SubjectCredits? { db.subjects.first { $0.id == id && !$0.isDeleted }?.credits }
    static let che = "code:KX/CHE"
    static let removal = SchoolSnapshot(source: "mais", scope: O.scope, name: "MAIS", subjects: [], grades: SchoolPart(items: []),
                                        exams: SchoolPart(items: []))

    /// R1: ALG1 (600) on Algebra, corrected to Sport: Sport has them, Algebra no more; Delete then clears Sport.
    @Test func r1CorrectedMatchMovesTheCredits() throws {
        let first = Self.withCredits(O.first, [Self.alg: SubjectCredits(hundredths: 600)])
        var (db, plan) = try O.sync(nil, first, into: O.database)
        let stored = first.keepingUnread(from: nil)
        var matches = plan.subjectMatches
        matches[Self.alg] = O.sport.id
        (db, plan) = try O.sync(stored, first, into: db, matches: matches, corrected: [Self.alg])
        #expect(Self.credits(O.algebra.id, db) == nil)
        #expect(Self.credits(O.sport.id, db) == SubjectCredits(hundredths: 600))
        #expect(CreditSummary.totals(of: O.own, in: db)?.totalHundredths == 600)
        let (deleted, _) = try O.sync(stored, Self.removal, into: db, matches: plan.subjectMatches)
        #expect(Self.credits(O.sport.id, deleted) == nil && Self.credits(O.algebra.id, deleted) == nil)
    }

    /// R2: ALG1 600 on Algebra, CHE 500 on Chemistry, CHE corrected onto Algebra: Algebra 1100, Chemistry none.
    @Test func r2TwoSchoolSubjectsOnOne() throws {
        let first = Self.withCredits(O.first, [Self.alg: SubjectCredits(hundredths: 600), Self.che: SubjectCredits(hundredths: 500)])
        var (db, plan) = try O.sync(nil, first, into: O.database)
        #expect(Self.credits(O.chemistry.id, db) == SubjectCredits(hundredths: 500))
        var matches = plan.subjectMatches
        matches[Self.che] = O.algebra.id
        (db, plan) = try O.sync(first.keepingUnread(from: nil), first, into: db, matches: matches, corrected: [Self.che])
        #expect(Self.credits(O.algebra.id, db) == SubjectCredits(hundredths: 1100))
        #expect(Self.credits(O.chemistry.id, db) == nil)
        // Nothing is frozen: the school marks CHE earned, Algebra follows (earned when both are).
        let later = Self.withCredits(O.first, [Self.alg: SubjectCredits(hundredths: 600, earned: true), Self.che: SubjectCredits(hundredths: 500, earned: true)])
        (db, _) = try O.sync(first, later, into: db, matches: plan.subjectMatches)
        #expect(Self.credits(O.algebra.id, db) == SubjectCredits(hundredths: 1100, earned: true))
    }

    /// R4: a subject made by Add as New, later matched to the student's own one: its credits move there, the made one goes.
    @Test func r4MadeSubjectMatchedLater() throws {
        let first = Self.withCredits(O.first, [Self.new: SubjectCredits(hundredths: 400)])
        let made: Subject.ID = SchoolSyncPlanner.id("subject", Self.new, source: "mais", scope: O.scope)
        var (db, plan) = try O.sync(nil, first, into: O.database)
        #expect(Self.credits(made, db) == SubjectCredits(hundredths: 400))
        var matches = plan.subjectMatches
        matches[Self.new] = O.history1.id
        (db, plan) = try O.sync(first.keepingUnread(from: nil), first, into: db, matches: matches, corrected: [Self.new])
        #expect(Self.credits(O.history1.id, db) == SubjectCredits(hundredths: 400) && Self.credits(made, db) == nil)
        #expect(CreditSummary.totals(of: O.own, in: db)?.totalHundredths == 400)
    }

    /// R5: device A corrects ALG1 to Sport; device B still has the old match (Algebra) and refreshes after A's data arrived.
    @Test func r5SecondDeviceWithTheOldMatch() throws {
        let first = Self.withCredits(O.first, [Self.alg: SubjectCredits(hundredths: 600)])
        let (base, basePlan) = try O.sync(nil, first, into: O.database)
        let stored = first.keepingUnread(from: nil)
        var matches = basePlan.subjectMatches
        matches[Self.alg] = O.sport.id
        let (a, _) = try O.sync(stored, first, into: base, matches: matches, corrected: [Self.alg])
        // B: A's data (iCloud), its own last answer and its old map.
        let (b, bPlan) = try O.sync(stored, first, into: a, matches: basePlan.subjectMatches)
        #expect(Self.credits(O.algebra.id, b) == nil && Self.credits(O.sport.id, b) == SubjectCredits(hundredths: 600))
        #expect(bPlan.subjectMatches[Self.alg] == O.sport.id)
        // B had not received A's clearing yet: it clears Algebra itself.
        var stale = a
        stale.subjects[stale.subjects.firstIndex { $0.id == O.algebra.id }!].credits = SubjectCredits(hundredths: 600)
        let (b2, _) = try O.sync(stored, first, into: stale, matches: basePlan.subjectMatches)
        #expect(Self.credits(O.algebra.id, b2) == nil && CreditSummary.totals(of: O.own, in: b2)?.totalHundredths == 600)
    }

    // MARK: Connectors

    @Test func maisRowsGiveCreditsAlsoWithoutAGrade() throws {
        let rows = try MAISStudentReader.gradesPage(MAISStudentTests.winter, owner: MAISStudentTests.owner).rows
        let result = MAISStudentReader.result(rows: rows, details: [:], previous: [], today: MAISStudentTests.today)
        let credits = Dictionary(uniqueKeysWithValues: result.subjects.map { ($0.name, $0.credits) })
        #expect(credits["Algebra 1"] == SubjectCredits(hundredths: 600, earned: true))           // B
        #expect(credits["Fyzika 1"] == SubjectCredits(hundredths: 500, earned: false))           // FX
        #expect(credits["Dejiny vedy"] == SubjectCredits(hundredths: 300, earned: false))        // no result yet
        #expect(credits["Telesná výchova 1"] == SubjectCredits(hundredths: 100, earned: true))   // completed, no letter
        #expect(credits["Seminár"] == SubjectCredits(hundredths: 200, earned: true))             // "Z"
        // A subject repeated in a later term is one subject, earned once a row earned it.
        let failed = MAISGradeRow(term: "5002", subject: rows[0].subject, credits: 600, letter: "FX", value: 400, withoutLetter: false)
        let repeated = MAISStudentReader.result(rows: [failed, rows[0]], details: [:], previous: [], today: MAISStudentTests.today)
        #expect(repeated.subjects.map(\.credits) == [SubjectCredits(hundredths: 600, earned: true)])
    }

    /// RISKS #157: credits of a term not read stay. A subject "completed without a letter" in a fourth term (no grade to carry
    /// it) is carried once; with every term of the picker read, a subject the student was deregistered from goes.
    @Test func creditsOfTermsNotReadStay() throws {
        typealias T = MAISStudentTests
        let four = [("4001", "2025/2026 ZS"), ("4002", "2025/2026 LS"), ("5001", "2026/2027 ZS"), ("5002", "2026/2027 LS")]
        func server(_ options: [(String, String)]) -> T.Server {
            var server = T.Server.standard
            server.pages["GET mojePredmetyStudia.mais"] = T.Server.ok("mojePredmetyStudia.mais", T.grades(term: "5001", rows: [
                T.row("(KX) Algebra 1 (KX/ALG1/21)", credits: "6", ch: "B (1.5)", id: nil)], options: options))
            server.pages["POST mojePredmetyStudia.mais oarksId=5002"] = T.Server.ok("mojePredmetyStudia.mais", T.grades(term: "5002", rows: [], options: options))
            server.pages["POST mojePredmetyStudia.mais oarksId=4002"] = T.Server.ok("mojePredmetyStudia.mais", T.grades(term: "4002", rows: [], options: options))
            return server
        }
        let old = SchoolSubject(externalID: "code:KZ/TV1/20", name: "Telesná výchova", credits: SubjectCredits(hundredths: 100, earned: true))
        let algebra = SchoolSubject(externalID: "code:KX/ALG1/21", name: "Algebra 1", credits: SubjectCredits(hundredths: 600))
        let previous = SchoolSnapshot(source: "mais", scope: "s", name: "M", subjects: [old, algebra], grades: SchoolPart(items: []))
        var notAll = server(four)
        let carried = try T.run(&notAll, previous: previous).snapshot(scope: "s", name: "M")
        #expect(carried.subjects.filter { $0.externalID == old.externalID } == [old])
        #expect(carried.subjects.filter { $0.externalID == algebra.externalID }.count == 1)
        #expect(carried.subjects.first { $0.externalID == algebra.externalID }?.credits == SubjectCredits(hundredths: 600, earned: true))
        var all = server(Array(four.suffix(3)))
        let read = try T.run(&all, previous: previous).snapshot(scope: "s", name: "M")
        #expect(!read.subjects.contains { $0.externalID == old.externalID })
    }

    @Test func ais2GivesCreditsAlsoWithoutAGrade() throws {
        let read = try AiS2.decodeGrades(AiS2DecoderTests.answer(
            #"[{"predmetSkratka":"A","kredit":5,"hodnotenieKod":"E","hodnotenieDatum":"05.02.2027"},"#
            + #"{"predmetSkratka":"B","kredit":6,"hodnotenieKod":"FX","hodnotenieDatum":"05.02.2027"},"#
            + #"{"predmetSkratka":"C","kredit":4,"hodnotenieKod":null},{"predmetSkratka":"D","kredit":2,"hodnotenieKod":"Z"}]"#),
            sheet: AISReviewFix2Tests.sheet("2026/2027"))
        #expect(read.subjects.count == 4 && read.part.items.count == 2)
        #expect(Set(read.subjects.compactMap(\.credits)) == [SubjectCredits(hundredths: 500, earned: true), SubjectCredits(hundredths: 600),
                                                              SubjectCredits(hundredths: 400), SubjectCredits(hundredths: 200, earned: true)])
    }
}


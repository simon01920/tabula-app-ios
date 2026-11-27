import Foundation
import Testing
@testable import TimetableCore

/// QA follow-ups on `wip/absences-core` (2026-11-27).
@Suite("Absences: QA follow-ups")
struct AbsenceQAFollowUpTests {
    typealias F = AbsenceFixture

    private func reject(_ lessonID: Lesson.ID, _ date: String, now: Date, in db: TabulaDatabase,
                        context: CalendarContext = AbsenceFixture.context) -> AbsenceRecorder.Rejection? {
        do {
            _ = try AbsenceRecorder.markedRecord(lessonID: lessonID, date: Fixture.date(date), in: db, context: context, now: now)
            return nil
        } catch {
            return error
        }
    }

    @Test func malformedPeriodPayloadDecodesAsUnknown() throws {
        for json in [#"{"kind":"range","range":"soon"}"#, #"{"kind":"term","termID":5}"#, #"{"kind":"range"}"#, #""weekly""#] {
            let period = try Fixture.decode(AbsencePeriod.self, json)
            guard case .unknown = period else { Issue.record("\(json) decoded as \(period)"); continue }
            #expect(try Fixture.json(period) == json)   // kept verbatim
        }
        // The whole store still decodes (settings are its root), and validation reports the value.
        var db = F.database()
        db.settings.absencePeriod = .unknown(.object(["kind": .string("term"), "termID": .integer(5)]))
        let decoded = try TabulaDatabase.decode(from: db.encoded())
        #expect(decoded.settings.absencePeriod == db.settings.absencePeriod)
        #expect(decoded.validate().contains { $0.code == .unknownValue && $0.field == "absencePeriod" })
        #expect(decoded.settings.absenceSettings.period.dateRange(today: Fixture.date("2026-11-02"), terms: [])
                == AbsencePeriod.schoolYear(containing: Fixture.date("2026-11-02")))
    }

    @Test func clearingAlsoRemovesForeignRecordsOfTheOccurrence() throws {
        var db = F.database()
        var clock = HybridLogicalClock(node: 1)
        try F.mark(F.seminar, "2026-10-05", in: &db, clock: &clock)
        var foreign = db.absences[0]
        foreign.id = SyncFixture.id(88)
        db.absences.append(foreign)
        #expect(AbsenceCounter.record(lessonID: F.seminar, date: Fixture.date("2026-10-05"), in: db)?.hasDerivedID == true)
        try F.clear(F.seminar, "2026-10-05", in: &db, clock: &clock)
        #expect(db.absences.count == 2 && db.absences.allSatisfy(\.isDeleted) && F.summary(db).total == 0)
        // A foreign record alone also counts as marked (no second record is created) and is cleared.
        db.absences = [foreign]
        #expect(try AbsenceRecorder.markedRecord(lessonID: F.seminar, date: Fixture.date("2026-10-05"), in: db,
                                                 context: F.context, now: F.at("2026-10-06", "00:00")) == nil)
        #expect(AbsenceRecorder.clearedRecordIDs(lessonID: F.seminar, date: Fixture.date("2026-10-05"), in: db) == [foreign.id])
    }

    /// Marked on device B while device A deleted the timetable: the merged record is reported and listed for clean-up.
    @Test func recordsOfADeletedTimetableAreWarnedAndListed() throws {
        var db = F.database()
        var clock = HybridLogicalClock(node: 1)
        try F.mark(F.seminar, "2026-10-05", in: &db, clock: &clock)
        #expect(AbsenceCounter.orphanedRecordIDs(in: db).isEmpty)
        db.timetables[0].meta.isDeleted = true
        #expect(AbsenceCounter.orphanedRecordIDs(in: db) == [db.absences[0].id])
        #expect(db.validate().contains { $0.code == .referencesDeletedEntity && $0.entityType == .absence && $0.field == "timetableID" })
    }

    @Test func validationFlagsMissingLessonAndSnapshotSubject() {
        var db = F.database()
        let date = Fixture.date("2026-10-05")
        db.absences = [Absence(meta: Fixture.meta(), timetableID: F.tt, lessonID: SyncFixture.id(404), date: date,
                               subjectID: SyncFixture.id(405)),
                       Absence(meta: Fixture.meta(), timetableID: F.tt, lessonID: F.seminar, date: date, subjectID: F.math)]
        db.subjects[0].timetableID = F.other   // the snapshot subject now belongs to another timetable
        let issues = db.validate().filter { $0.entityType == .absence }
        func has(_ code: ValidationIssue.Code, _ field: String) -> Bool {
            issues.contains { $0.code == code && $0.field == field && $0.severity == .warning }
        }
        #expect(has(.danglingReference, "lessonID") && has(.danglingReference, "subjectID"))
        #expect(has(.crossTimetableReference, "subjectID"))
        // A lesson whose subject changed after marking is normal (the count moves), so it is not flagged.
        var edited = F.database()
        edited.absences = [db.absences[1]]
        edited.lessons[0].subjectID = F.physics
        #expect(!edited.validate().contains { $0.entityType == .absence })
    }

    @Test func deletedPeriodTermWarnsAndFallsBack() {
        var db = F.database()
        var settings = db.settings.absenceSettings
        settings.period = .term(F.winter)
        db.settings.setAbsenceSettings(settings)
        db.terms[0].meta.isDeleted = true
        let issue = db.validate().first { $0.field == "absencePeriod" }
        #expect(issue?.code == .referencesDeletedEntity && issue?.severity == .warning)
        // Fallback: current term → none left → the school year.
        #expect(F.summary(db).period == AbsencePeriod.schoolYear(containing: Fixture.date("2026-11-02")))
    }

    /// A timetable in a fixed zone (Bratislava) on a device in New York: "started" is judged in the timetable's zone.
    @Test func fixedZoneDiffersFromTheDeviceZone() {
        var db = F.database()
        db.settings.timeZoneMode = .fixed(identifier: "Europe/Bratislava")
        let newYork = Fixture.zone("America/New_York")
        let context = CalendarContext(settings: db.settings, deviceTimeZone: newYork, localeFirstWeekday: .sunday)
        #expect(context.timeZone.identifier == "Europe/Bratislava")
        let start = Fixture.utc("2026-10-05", "06:00")   // 08:00 CEST = 02:00 in New York
        #expect(reject(F.seminar, "2026-10-05", now: start, in: db, context: context) == nil)
        #expect(reject(F.seminar, "2026-10-05", now: start.addingTimeInterval(-60), in: db, context: context) == .notStarted)
        // The device's own zone would place the lesson six hours later: the settings context is what the app passes.
        let deviceContext = CalendarContext(timeZone: newYork, firstWeekday: .sunday)
        #expect(reject(F.seminar, "2026-10-05", now: start, in: db, context: deviceContext) == .notStarted)
    }

    /// Lessons at 02:30 on the spring-forward night (the hour does not exist) and the fall-back night (it exists twice):
    /// marking uses exactly the start instant the resolver shows.
    @Test func lessonsInTheDSTGapAndTheRepeatedHour() throws {
        var db = F.database()
        db.timetables[0].enabledDays = Set(Weekday.allCases)
        let night: Lesson.ID = SyncFixture.id(25, namespace: 0xAB)
        db.lessons.append(F.lesson(night, F.physics, .sunday, "02:30", "03:15", nil))
        let resolver = try #require(ScheduleResolver(database: db, timetableID: F.tt, context: F.context))
        for date in ["2026-03-29", "2026-10-25"] {
            let entry = try #require(resolver.day(Fixture.date(date)).entries.first { $0.source == .lesson(night) })
            #expect(entry.start == F.context.date(Fixture.date(date), Fixture.time("02:30")))
            #expect(reject(night, date, now: entry.start.addingTimeInterval(-1), in: db) == .notStarted)
            #expect(reject(night, date, now: entry.start, in: db) == nil)
        }
        // Spring forward: 02:30 does not exist and resolves to 03:30 CEST = 01:30Z; fall back: the first 02:30 (CEST) = 00:30Z.
        #expect(F.context.date(Fixture.date("2026-03-29"), Fixture.time("02:30")) == Fixture.utc("2026-03-29", "01:30"))
        #expect(F.context.date(Fixture.date("2026-10-25"), Fixture.time("02:30")) == Fixture.utc("2026-10-25", "00:30"))
    }

    /// A hostile share payload that carries absences and allowances: the keys are ignored, nothing is imported.
    @Test func hostileShareJSONCannotImportAbsences() throws {
        let payload = try ShareExport.makePayload(from: F.database(), timetableID: F.tt, includeTasks: true).payload
        let json = try SyncJSONParser.parse(Data(try ShareCodec.canonicalJSON(payload)))
        let absence: JSONValue = .object(["id": .string(Absence.id(lessonID: F.seminar, date: Fixture.date("2026-10-05")).uuidString),
                                          "lessonID": .string(F.seminar.uuidString), "date": .string("2026-10-05"),
                                          "subjectID": .string(F.math.uuidString), "timetableID": .string(F.tt.uuidString)])
        func poisoned(_ value: JSONValue) -> JSONValue {
            switch value {
            case .object(var members):
                for (key, child) in members { members[key] = poisoned(child) }
                members["absenceAllowances"] = .object(["seminar": .integer(-5), "": .integer(1_000_000)])
                members["absences"] = .array([absence])
                members["absenceMode"] = .string("overall")
                return .object(members)
            case .array(let items): return .array(items.map(poisoned))
            default: return value
            }
        }
        let hostile = String(decoding: try TabulaJSON.makeEncoder().encode(poisoned(json)), as: UTF8.self)
        let decoded = try ShareCodec.decode(ShareFixture.envelope(json: hostile))
        #expect(decoded == payload)
        var ids = SequentialIDGenerator(namespace: 0x5B)
        var clock = HybridLogicalClock(node: 3)
        let imported = try ShareImport.materialize(decoded, ids: &ids, clock: &clock, now: F.at("2026-11-01", "12:00"))
        let db = try imported.inserted(into: TabulaDatabase(settings: .untouchedDefaults))
        #expect(db.absences.isEmpty && db.subjects.allSatisfy { $0.absenceAllowances == nil })
        #expect(db.settings.absenceMode == nil)
    }
}

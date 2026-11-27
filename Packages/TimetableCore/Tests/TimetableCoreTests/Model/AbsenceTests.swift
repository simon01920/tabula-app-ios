import Foundation
import Testing
@testable import TimetableCore

/// A university timetable in Bratislava (DST ends 2026-10-25): Math seminar Mon 08:00, Math lecture Mon 10:00, Physics
/// (no type) Tue 08:00, Chemistry lab Wed 08:00. Winter term 2026-09-21…2027-01-31.
enum AbsenceFixture {
    static let context = CalendarContext(timeZone: Fixture.zone("Europe/Bratislava"), firstWeekday: .monday)
    static let tt: Timetable.ID = SyncFixture.id(1, namespace: 0xAB)
    static let other: Timetable.ID = SyncFixture.id(2, namespace: 0xAB)
    static let math: Subject.ID = SyncFixture.id(10, namespace: 0xAB)
    static let physics: Subject.ID = SyncFixture.id(11, namespace: 0xAB)
    static let chemistry: Subject.ID = SyncFixture.id(12, namespace: 0xAB)
    static let seminar: Lesson.ID = SyncFixture.id(20, namespace: 0xAB)
    static let lecture: Lesson.ID = SyncFixture.id(21, namespace: 0xAB)
    static let physicsLesson: Lesson.ID = SyncFixture.id(22, namespace: 0xAB)
    static let lab: Lesson.ID = SyncFixture.id(23, namespace: 0xAB)
    static let winter: Term.ID = SyncFixture.id(30, namespace: 0xAB)

    static func lesson(_ id: Lesson.ID, _ subject: Subject.ID, _ day: Weekday, _ start: String, _ end: String,
                       _ type: LessonType?, timetable: Timetable.ID = tt) -> Lesson {
        Lesson(id: id, meta: Fixture.meta(), timetableID: timetable, subjectID: subject, occurrence: .every(day),
               slot: .time(start: Fixture.time(start), end: Fixture.time(end)), lessonType: type)
    }

    static func database(profile: UserProfile = .university) -> TabulaDatabase {
        let color = ColorValue(red: 40, green: 90, blue: 160)
        func subject(_ id: Subject.ID, _ name: String) -> Subject {
            Subject(id: id, meta: Fixture.meta(), timetableID: tt, name: name, color: color)
        }
        return TabulaDatabase(
            settings: AppSettings(meta: .untouchedSingleton, profile: profile, activeTimetableID: tt),
            timetables: [Timetable(id: tt, meta: Fixture.meta(), name: "Uni", timeStructure: .freeForm(defaultDurationMinutes: 90)),
                         Timetable(id: other, meta: Fixture.meta(), name: "Other", timeStructure: .freeForm(defaultDurationMinutes: 45),
                                   sortIndex: 1)],
            subjects: [subject(math, "Math"), subject(physics, "Physics"), subject(chemistry, "Chemistry")],
            lessons: [lesson(seminar, math, .monday, "08:00", "09:30", .seminar),
                      lesson(lecture, math, .monday, "10:00", "11:30", .lecture),
                      lesson(physicsLesson, physics, .tuesday, "08:00", "09:00", nil),
                      lesson(lab, chemistry, .wednesday, "08:00", "09:30", .lab)],
            terms: [Term(id: winter, meta: Fixture.meta(), timetableID: tt, name: "Winter",
                         range: LocalDateRange(start: Fixture.date("2026-09-21"), end: Fixture.date("2027-01-31")))])
    }

    /// The instant of a Bratislava wall-clock time.
    static func at(_ date: String, _ time: String) -> Date { context.date(Fixture.date(date), Fixture.time(time)) }

    /// Marks through the recorder and stamps like `DatabaseMutation.upsert`.
    static func mark(_ lessonID: Lesson.ID, _ date: String, in db: inout TabulaDatabase, clock: inout HybridLogicalClock,
                     now: Date = at("2027-06-30", "23:00")) throws {
        guard let record = try AbsenceRecorder.markedRecord(lessonID: lessonID, date: Fixture.date(date), in: db,
                                                            context: context, now: now) else { return }
        let index = db.absences.firstIndex { $0.id == record.id }
        let stamped = try MutationStamper.stamp(old: index.map { db.absences[$0] }, new: record, clock: &clock, now: now)
        if let index { db.absences[index] = stamped } else { db.absences.append(stamped) }
    }

    static func clear(_ lessonID: Lesson.ID, _ date: String, in db: inout TabulaDatabase,
                      clock: inout HybridLogicalClock, now: Date = at("2027-06-30", "23:00")) throws {
        for id in AbsenceRecorder.clearedRecordIDs(lessonID: lessonID, date: Fixture.date(date), in: db) {
            guard let index = db.absences.firstIndex(where: { $0.id == id }) else { continue }
            db.absences[index] = try MutationStamper.delete(db.absences[index], clock: &clock, now: now)
        }
    }

    static func summary(_ db: TabulaDatabase, today: String = "2026-11-02") -> AbsenceSummary {
        AbsenceCounter.summary(of: tt, in: db, today: Fixture.date(today), context: context)
    }
}

@Suite("Absences: model, settings and coding")
struct AbsenceModelTests {
    typealias F = AbsenceFixture

    @Test func idDerivesFromTheOccurrence() {
        let date = Fixture.date("2026-10-05")
        let id = Absence.id(lessonID: F.seminar, date: date)
        #expect(id == Absence.id(lessonID: F.seminar, date: date))
        #expect(id != Absence.id(lessonID: F.seminar, date: date.adding(days: 7)))
        #expect(id != Absence.id(lessonID: F.lecture, date: date))
        let record = Absence(meta: Fixture.meta(), timetableID: F.tt, lessonID: F.seminar, date: date, subjectID: F.math)
        #expect(record.id == id && record.hasDerivedID)
        #expect(record.occurrenceID == .lesson(F.seminar, on: date))
        // Frozen derivation: a change would duplicate every synced record.
        #expect(Absence.id(lessonID: SyncFixture.id(1), date: Fixture.date("2026-01-01")).uuidString
                == EntityID<Absence>(DerivedUUID.make("tabula.absence.v1|\(SyncFixture.id(1) as Lesson.ID)|2026-01-01")).uuidString)
    }

    @Test func oldStoresDecodeUnchangedAndUnsetFieldsAreNotWritten() throws {
        let db = Fixture.fullDatabase()
        let bytes = try db.encoded()
        let text = String(decoding: bytes, as: UTF8.self)
        #expect(!text.contains("absence"))   // no empty array, no settings keys, no subject maps
        let decoded = try TabulaDatabase.decode(from: bytes)
        #expect(decoded.absences.isEmpty && decoded.settings.absenceSettingsCustomized == nil)
        #expect(try decoded.encoded() == bytes)
    }

    @Test func everythingRoundTrips() throws {
        var db = F.database()
        var clock = HybridLogicalClock(node: 1)
        try F.mark(F.seminar, "2026-10-05", in: &db, clock: &clock)
        db.subjects[0].setAbsenceAllowance(3, for: .seminar)
        db.subjects[0].setAbsenceAllowance(0, for: nil)
        var settings = db.settings.absenceSettings
        settings.mode = .overall
        settings.period = .range(LocalDateRange(start: Fixture.date("2026-10-01"), end: Fixture.date("2026-12-31")))
        settings.setTypeAllowance(4, for: .lab)
        settings.setTracked(false, for: .lecture)
        db.settings.setAbsenceSettings(settings)
        let bytes = try db.encoded()
        let text = String(decoding: bytes, as: UTF8.self)
        #expect(text.contains(#""absenceAllowances":{"":0,"seminar":3}"#))
        #expect(text.contains(#""absenceUntrackedTypes":["lecture"]"#))
        #expect(text.contains(#""absenceTypeAllowances":{"lab":4}"#))
        let decoded = try TabulaDatabase.decode(from: bytes)
        #expect(decoded == db.canonicalized())
        #expect(decoded.settings.absenceSettings == settings)
        #expect(try decoded.encoded() == bytes)
        for period in [AbsencePeriod.currentTerm, .schoolYear, .term(F.winter),
                       .unknown(.object(["kind": .string("rolling"), "days": .integer(30)]))] {
            #expect(try Fixture.roundTrip(period) == period)
        }
        #expect(!db.validate().contains { $0.severity == .error })
    }

    /// An older build treats the new keys like any unknown key: kept and written back (simulated with names this build
    /// does not know either, as in `GridLayoutSettingTests`).
    @Test func olderBuildsKeepTheNewKeys() throws {
        var db = F.database()
        var clock = HybridLogicalClock(node: 1)
        try F.mark(F.seminar, "2026-10-05", in: &db, clock: &clock)
        db.subjects[0].setAbsenceAllowance(3, for: .seminar)
        db.settings.setAbsenceSettings(db.settings.absenceSettings)
        guard case .object(var root) = try SyncJSONParser.parse(db.encoded()),
              case .object(var settings)? = root["settings"], case .array(var subjects)? = root["subjects"],
              case .object(var math)? = subjects.first else {
            Issue.record("unexpected JSON shape")
            return
        }
        root["absencesNext"] = root.removeValue(forKey: "absences")
        settings["absenceModeNext"] = settings.removeValue(forKey: "absenceMode")
        math["absenceAllowancesNext"] = math.removeValue(forKey: "absenceAllowances")
        subjects[0] = .object(math)
        root["settings"] = .object(settings)
        root["subjects"] = .array(subjects)
        let older = try TabulaDatabase.decode(from: TabulaJSON.makeEncoder().encode(JSONValue.object(root)))
        let resaved = String(decoding: try older.encoded(), as: UTF8.self)
        #expect(resaved.contains(#""absencesNext":[{"#))
        #expect(resaved.contains(#""absenceModeNext":"perCourse""#))
        #expect(resaved.contains(#""absenceAllowancesNext":{"seminar":3}"#))
        for key in ["absenceTrackingEnabled", "absenceMode", "absenceDefaultAllowance", "absencePeriod",
                    "absenceTypeAllowances", "absenceUntrackedTypes", "absenceSettingsCustomized"] {
            #expect(EntityFieldCatalog.fieldKeys(for: .settings).contains(key))
        }
        #expect(EntityFieldCatalog.fieldKeys(for: .subject).contains("absenceAllowances"))
    }

    @Test func validationReportsBadValues() {
        var db = F.database()
        db.subjects[0].absenceAllowances = ["seminar": -1]
        db.settings.absenceTypeAllowances = ["lab": 1000]
        db.settings.absencePeriod = .term(SyncFixture.id(99))
        db.settings.absenceMode = AbsenceMode(rawValue: "weekly")
        var foreign = Absence(meta: Fixture.meta(), timetableID: F.tt, lessonID: F.seminar, date: Fixture.date("2026-10-05"),
                              subjectID: F.math)
        foreign.id = SyncFixture.id(77)
        let dangling = Absence(meta: Fixture.meta(), timetableID: SyncFixture.id(98), lessonID: F.lab,
                               date: Fixture.date("2026-10-07"), subjectID: F.chemistry)
        db.absences = [foreign, dangling]
        let issues = db.validate()
        func has(_ code: ValidationIssue.Code, _ type: EntityType, _ field: String) -> Bool {
            issues.contains { $0.code == code && $0.entityType == type && $0.field == field }
        }
        #expect(has(.invalidValue, .subject, "absenceAllowances"))
        #expect(has(.invalidValue, .settings, "absenceTypeAllowances"))
        #expect(has(.danglingReference, .settings, "absencePeriod"))
        #expect(has(.unknownValue, .settings, "absenceMode"))
        #expect(has(.invalidValue, .absence, "id"))
        #expect(has(.danglingReference, .absence, "timetableID"))
        #expect(has(.crossTimetableReference, .absence, "lessonID"))
        db.settings.absencePeriod = .range(LocalDateRange(start: Fixture.date("2026-10-02"), end: Fixture.date("2026-10-01")))
        #expect(db.validate().contains { $0.code == .invalidDateRange && $0.field == "absencePeriod" })
    }

    @Test func profileDefaultsApplyUntilTheUserChooses() {
        #expect(AbsenceSettings.defaults(for: .university)
                == AbsenceSettings(isEnabled: true, mode: .perCourse, defaultAllowance: 2, period: .currentTerm))
        for profile in [UserProfile.elementary, .secondary] {
            #expect(AbsenceSettings.defaults(for: profile)
                    == AbsenceSettings(isEnabled: false, mode: .overall, defaultAllowance: nil, period: .schoolYear))
        }
        for profile in [UserProfile.other, UserProfile(rawValue: "postdoc")] {
            #expect(!AbsenceSettings.defaults(for: profile).isEnabled)
        }
        // Existing users after the update: nothing stored, so the university defaults apply.
        var settings = AppSettings(meta: .untouchedSingleton, profile: .university)
        #expect(settings.absenceSettings == .defaults(for: .university))
        settings.profile = .secondary
        #expect(settings.absenceSettings == .defaults(for: .secondary))
        // Once chosen, a later profile change keeps every value, including an explicitly unset allowance.
        settings.profile = .university
        var choice = settings.absenceSettings
        choice.defaultAllowance = nil
        choice.setTypeAllowance(3, for: .seminar)
        settings.setAbsenceSettings(choice)
        settings.profile = .elementary
        #expect(settings.absenceSettings == choice)
        #expect(settings.absenceSettings.isEnabled && settings.absenceSettings.defaultAllowance == nil)
    }

    @Test func periodsResolveToDateRanges() {
        let winter = Term(id: F.winter, meta: Fixture.meta(), timetableID: F.tt, name: "W",
                          range: LocalDateRange(start: Fixture.date("2026-09-21"), end: Fixture.date("2027-01-31")))
        var deleted = winter
        deleted.meta.isDeleted = true
        let inWinter = Fixture.date("2026-11-02"), between = Fixture.date("2027-02-10")
        #expect(AbsencePeriod.currentTerm.dateRange(today: inWinter, terms: [winter]) == winter.range)
        let year2026 = LocalDateRange(start: Fixture.date("2026-09-01"), end: Fixture.date("2027-08-31"))
        #expect(AbsencePeriod.currentTerm.dateRange(today: between, terms: [winter]) == year2026)
        #expect(AbsencePeriod.currentTerm.dateRange(today: inWinter, terms: [deleted]) == year2026)
        #expect(AbsencePeriod.term(F.winter).dateRange(today: between, terms: [winter]) == winter.range)
        #expect(AbsencePeriod.term(SyncFixture.id(5)).dateRange(today: inWinter, terms: [winter]) == winter.range)
        #expect(AbsencePeriod.unknown(.null).dateRange(today: inWinter, terms: [winter]) == year2026)
        // School year boundaries: 31 August belongs to the year that started the September before.
        #expect(AbsencePeriod.schoolYear(containing: Fixture.date("2027-08-31")) == year2026)
        #expect(AbsencePeriod.schoolYear(containing: Fixture.date("2026-09-01")) == year2026)
        #expect(AbsencePeriod.schoolYear(containing: Fixture.date("2026-08-31")).start == Fixture.date("2025-09-01"))
        #expect(AbsencePeriod.schoolYear(containing: Fixture.date("2024-02-29")).end == Fixture.date("2024-08-31"))
        // Overlapping terms: the earliest start wins, deterministically.
        let block = Term(id: SyncFixture.id(31, namespace: 0xAB), meta: Fixture.meta(), timetableID: F.tt, name: "Block",
                         range: LocalDateRange(start: Fixture.date("2026-10-15"), end: Fixture.date("2026-11-15")))
        #expect(AbsencePeriod.currentTerm.dateRange(today: inWinter, terms: [block, winter]) == winter.range)
    }
}

@Suite("Absences: allowances and states")
struct AbsenceAllowanceTests {
    typealias F = AbsenceFixture

    @Test func statesWithAnAllowanceOfTwo() {
        #expect(AbsenceState(count: 0, allowance: 2) == .under(remaining: 2))
        #expect(AbsenceState(count: 1, allowance: 2) == .under(remaining: 1))
        #expect(AbsenceState(count: 2, allowance: 2) == .reached)
        #expect(AbsenceState(count: 3, allowance: 2) == .exceeded(by: 1))
        #expect(AbsenceState(count: 0, allowance: 0) == .reached)
        #expect(AbsenceState(count: 1, allowance: 0) == .exceeded(by: 1))
        #expect(AbsenceState(count: 5, allowance: nil) == .noAllowance)
    }

    /// Property-style: the state always reconstructs `count`, and never carries a negative or zero amount.
    @Test func stateIsConsistentForAllSmallInputs() {
        for allowance in 0...12 {
            for count in 0...30 {
                switch AbsenceState(count: count, allowance: allowance) {
                case .under(let remaining): #expect(remaining >= 1 && count + remaining == allowance)
                case .reached: #expect(count == allowance)
                case .exceeded(let by): #expect(by >= 1 && count - by == allowance)
                case .noAllowance: Issue.record("allowance \(allowance) gave noAllowance")
                }
            }
        }
    }

    @Test func resolutionOrder() {
        var math = F.database().subjects[0]
        var settings = AbsenceSettings(isEnabled: true, mode: .perCourse, defaultAllowance: nil, period: .currentTerm)
        #expect(settings.allowance(for: .seminar, subject: math) == .unset)
        settings.defaultAllowance = 2
        #expect(settings.allowance(for: .seminar, subject: math) == .limit(2))
        settings.setTypeAllowance(4, for: .seminar)
        #expect(settings.allowance(for: .seminar, subject: math) == .limit(4))
        #expect(settings.allowance(for: .lab, subject: math) == .limit(2))
        settings.setTracked(false, for: .seminar)
        #expect(settings.allowance(for: .seminar, subject: math) == .untracked)
        math.setAbsenceAllowance(1, for: .seminar)
        #expect(settings.allowance(for: .seminar, subject: math) == .limit(1))   // the subject's own value wins
        math.setAbsenceAllowance(0, for: nil)
        #expect(settings.allowance(for: nil, subject: math) == .limit(0))
        #expect(settings.allowance(for: LessonType(rawValue: ""), subject: math) == .limit(0))  // "" = no type
        math.setAbsenceAllowance(nil, for: .seminar)
        math.setAbsenceAllowance(nil, for: nil)
        #expect(math.absenceAllowances == nil)
        settings.setTracked(true, for: .seminar)
        #expect(settings.untrackedTypes.isEmpty)
    }
}

@Suite("Absences: recording rules")
struct AbsenceRecordingTests {
    typealias F = AbsenceFixture

    private func reject(_ lessonID: Lesson.ID, _ date: String, now: Date, in db: TabulaDatabase) -> AbsenceRecorder.Rejection? {
        do {
            _ = try AbsenceRecorder.markedRecord(lessonID: lessonID, date: Fixture.date(date), in: db,
                                                 context: F.context, now: now)
            return nil
        } catch {
            return error
        }
    }

    @Test func onlyStartedOccurrencesCanBeMarked() {
        let db = F.database()
        // Monday 2026-10-26 is the first day after the DST change (CET, UTC+1): 08:00 local = 07:00Z.
        #expect(F.at("2026-10-26", "08:00") == Fixture.utc("2026-10-26", "07:00"))
        #expect(reject(F.seminar, "2026-10-26", now: F.at("2026-10-26", "07:59"), in: db) == .notStarted)
        #expect(reject(F.seminar, "2026-10-26", now: F.at("2026-10-26", "08:00"), in: db) == nil)   // start == now
        #expect(reject(F.lecture, "2026-10-26", now: F.at("2026-10-26", "09:00"), in: db) == .notStarted)  // later today
        #expect(reject(F.seminar, "2026-10-19", now: F.at("2026-10-26", "07:00"), in: db) == nil)   // last week
        #expect(reject(F.seminar, "2026-10-27", now: F.at("2026-10-28", "12:00"), in: db) == .notScheduled)  // a Tuesday
        #expect(reject(SyncFixture.id(404), "2026-10-26", now: F.at("2026-10-27", "12:00"), in: db) == .lessonNotFound)
        var deleted = db
        deleted.lessons[0].meta.isDeleted = true
        #expect(reject(F.seminar, "2026-10-19", now: F.at("2026-10-27", "12:00"), in: deleted) == .lessonNotFound)
    }

    @Test func cancelledOccurrencesCannotBeNewlyMarked() {
        var db = F.database()
        db.overrides = [ScheduleOverride(id: SyncFixture.id(60), meta: Fixture.meta(), timetableID: F.tt,
                                         date: Fixture.date("2026-10-19"), change: .cancelLesson(F.seminar))]
        #expect(reject(F.seminar, "2026-10-19", now: F.at("2026-10-20", "12:00"), in: db) == .cancelled)
        db.overrides = [ScheduleOverride(id: SyncFixture.id(61), meta: Fixture.meta(), timetableID: F.tt,
                                         date: Fixture.date("2026-10-19"), change: .cancelDay(note: nil))]
        #expect(reject(F.lecture, "2026-10-19", now: F.at("2026-10-20", "12:00"), in: db) == .cancelled)
    }

    @Test func canMarkMatchesTheRecorder() throws {
        let db = F.database()
        let resolver = try #require(ScheduleResolver(database: db, timetableID: F.tt, context: F.context))
        let monday = resolver.day(Fixture.date("2026-10-26")).entries
        let now = F.at("2026-10-26", "09:00")
        #expect(monday.map { AbsenceRecorder.canMark($0, now: now) } == [true, false])
        var oneOff = monday[0]
        oneOff.source = .oneOff(SyncFixture.id(70))
        #expect(!AbsenceRecorder.canMark(oneOff, now: now))
        var cancelled = monday[0]
        cancelled.status = .cancelled
        #expect(!AbsenceRecorder.canMark(cancelled, now: now))
    }

    @Test func markingIsIdempotentAndClearingTombstones() throws {
        var db = F.database()
        var clock = HybridLogicalClock(node: 1)
        try F.mark(F.seminar, "2026-10-05", in: &db, clock: &clock)
        let first = db
        try F.mark(F.seminar, "2026-10-05", in: &db, clock: &clock)
        #expect(db == first && db.absences.count == 1)
        #expect(try AbsenceRecorder.markedRecord(lessonID: F.seminar, date: Fixture.date("2026-10-05"), in: db,
                                                 context: F.context, now: F.at("2026-10-06", "00:00")) == nil)
        try F.clear(F.seminar, "2026-10-05", in: &db, clock: &clock)
        #expect(db.absences.count == 1 && db.absences[0].isDeleted)
        #expect(AbsenceRecorder.clearedRecordIDs(lessonID: F.seminar, date: Fixture.date("2026-10-05"), in: db).isEmpty)
        #expect(F.summary(db).total == 0)
        // Marking again restores the same record with a fresh snapshot.
        db.lessons[0].lessonType = .tutorial
        try F.mark(F.seminar, "2026-10-05", in: &db, clock: &clock)
        #expect(db.absences.count == 1 && !db.absences[0].isDeleted && db.absences[0].lessonType == .tutorial)
        #expect(db.absences[0].meta.updatedAt > first.absences[0].meta.updatedAt)
    }

    /// Clearing a record whose occurrence is now in the future, cancelled or gone is always possible.
    @Test func clearingIgnoresTheMarkingRules() throws {
        var db = F.database()
        var clock = HybridLogicalClock(node: 1)
        try F.mark(F.seminar, "2026-10-05", in: &db, clock: &clock)
        db.lessons[0].meta.isDeleted = true
        try F.clear(F.seminar, "2026-10-05", in: &db, clock: &clock)
        #expect(db.absences[0].isDeleted)
    }
}

@Suite("Absences: counting")
struct AbsenceCountingTests {
    typealias F = AbsenceFixture

    private func marked(_ marks: [(Lesson.ID, String)], in base: TabulaDatabase = F.database()) throws -> TabulaDatabase {
        var db = base
        var clock = HybridLogicalClock(node: 1)
        for (lesson, date) in marks { try F.mark(lesson, date, in: &db, clock: &clock) }
        return db
    }

    @Test func perGroupCountsAllowancesAndTotal() throws {
        let db = try marked([(F.seminar, "2026-10-05"), (F.seminar, "2026-10-12"), (F.seminar, "2026-10-19"),
                             (F.lecture, "2026-10-05"), (F.physicsLesson, "2026-10-06")])
        let summary = F.summary(db)
        #expect(summary.period == LocalDateRange(start: Fixture.date("2026-09-21"), end: Fixture.date("2027-01-31")))
        #expect(summary.total == 5 && summary.untrackedTotal == 0)
        let seminar = try #require(summary.count(for: AbsenceGroup(subjectID: F.math, lessonType: .seminar)))
        #expect(seminar.count == 3 && seminar.allowance == 2 && seminar.state == .exceeded(by: 1))
        let lecture = try #require(summary.count(for: AbsenceGroup(subjectID: F.math, lessonType: .lecture)))
        #expect(lecture.count == 1 && lecture.state == .under(remaining: 1))
        let physics = try #require(summary.count(for: AbsenceGroup(subjectID: F.physics, lessonType: nil)))
        #expect(physics.count == 1 && physics.state == .under(remaining: 1))
        // Zero-count groups of live lessons are listed too, so the UI can show "2 left".
        let lab = try #require(summary.count(for: AbsenceGroup(subjectID: F.chemistry, lessonType: .lab)))
        #expect(lab.count == 0 && lab.state == .under(remaining: 2))
        // Each record once in its group and once in the total.
        #expect(summary.groups.map(\.count).reduce(0, +) == summary.total)
        #expect(summary.groups == summary.groups.sorted { $0.group < $1.group })
    }

    @Test func onlyRecordsInsideThePeriodAndTimetableCount() throws {
        var db = try marked([(F.seminar, "2026-09-14"), (F.seminar, "2026-09-21"), (F.seminar, "2027-02-01"),
                             (F.seminar, "2026-10-05")])
        // 2026-09-14 is before the term, 2027-02-01 after it.
        #expect(F.summary(db).total == 2)
        db.settings.setAbsenceSettings(AbsenceSettings(isEnabled: true, mode: .overall, defaultAllowance: nil,
                                                       period: .schoolYear))
        #expect(F.summary(db).total == 4)
        let dates = AbsenceCounter.records(of: F.tt, in: db, period: AbsencePeriod.schoolYear(containing: Fixture.date("2026-11-02")))
            .map(\.date.isoString)
        #expect(dates == ["2026-09-14", "2026-09-21", "2026-10-05", "2027-02-01"])
        // A record of another timetable is never counted here.
        db.lessons.append(F.lesson(SyncFixture.id(24, namespace: 0xAB), F.math, .thursday, "08:00", "09:00", nil, timetable: F.other))
        db = try marked([(SyncFixture.id(24, namespace: 0xAB), "2026-10-08")], in: db)
        #expect(F.summary(db).total == 4)
        #expect(AbsenceCounter.summary(of: F.other, in: db, today: Fixture.date("2026-11-02"), context: F.context).total == 1)
    }

    /// Lectures not tracked: no comparison and not listed, but the missed lecture is still a missed lesson in the total.
    @Test func untrackedTypesStayInTheTotalOnly() throws {
        var db = try marked([(F.lecture, "2026-10-05"), (F.lecture, "2026-10-12"), (F.seminar, "2026-10-05")])
        var settings = db.settings.absenceSettings
        settings.setTracked(false, for: .lecture)
        db.settings.setAbsenceSettings(settings)
        let summary = F.summary(db)
        #expect(summary.total == 3 && summary.untrackedTotal == 2)
        #expect(summary.count(for: AbsenceGroup(subjectID: F.math, lessonType: .lecture)) == nil)
        #expect(summary.count(for: AbsenceGroup(subjectID: F.math, lessonType: .seminar))?.count == 1)
        // The subject's own allowance tracks the group again for that subject.
        db.subjects[0].setAbsenceAllowance(3, for: .lecture)
        let tracked = F.summary(db)
        #expect(tracked.untrackedTotal == 0)
        #expect(tracked.count(for: AbsenceGroup(subjectID: F.math, lessonType: .lecture))?.state == .under(remaining: 1))
    }

    @Test func invalidDuplicatesNeverCountTwice() throws {
        var db = try marked([(F.seminar, "2026-10-05")])
        var copy = db.absences[0]
        copy.id = SyncFixture.id(88)   // a foreign writer that ignored the derived ID
        db.absences.append(copy)
        #expect(F.summary(db).total == 1)
    }

    @Test func termValidityDecidesWhichEmptyGroupsAreListed() throws {
        var db = F.database()
        db.lessons[3].validity = .range(LocalDateRange(start: Fixture.date("2027-02-15"), end: Fixture.date("2027-06-30")))
        #expect(F.summary(db).count(for: AbsenceGroup(subjectID: F.chemistry, lessonType: .lab)) == nil)
        db.lessons[3].validity = .terms([F.winter])
        #expect(F.summary(db).count(for: AbsenceGroup(subjectID: F.chemistry, lessonType: .lab)) != nil)
    }
}

/// Timetable edits never lose or duplicate absences (the UI-level deletions are tested in TimetableUI).
@Suite("Absences: timetable edits")
struct AbsenceEditTests {
    typealias F = AbsenceFixture

    private func base() throws -> TabulaDatabase {
        var db = F.database()
        var clock = HybridLogicalClock(node: 1)
        for date in ["2026-10-05", "2026-10-12"] { try F.mark(F.seminar, date, in: &db, clock: &clock) }
        return db
    }

    private let seminarGroup = AbsenceGroup(subjectID: AbsenceFixture.math, lessonType: .seminar)

    @Test func renameRoomAndTimeChangesKeepRecords() throws {
        var db = try base()
        db.subjects[0].name = "Mathematics"
        db.lessons[0].room = "B204"
        db.lessons[0].slot = .time(start: Fixture.time("12:00"), end: Fixture.time("13:30"))
        #expect(F.summary(db).count(for: seminarGroup)?.count == 2)
        #expect(db.absences.count == 2)
    }

    /// A one-day move to another time (`modifyLesson` with a slot) keeps the occurrence identity and its mark.
    @Test func movedOccurrenceKeepsItsAbsence() throws {
        var db = try base()
        db.overrides = [ScheduleOverride(id: SyncFixture.id(62), meta: Fixture.meta(), timetableID: F.tt,
                                         date: Fixture.date("2026-10-12"),
                                         change: .modifyLesson(F.seminar, LessonPatch(slot: .time(start: Fixture.time("15:00"),
                                                                                              end: Fixture.time("16:30")))))]
        let resolver = try #require(ScheduleResolver(database: db, timetableID: F.tt, context: F.context))
        let moved = try #require(resolver.day(Fixture.date("2026-10-12")).entries.first { $0.startTime == Fixture.time("15:00") })
        #expect(moved.id == db.absences.first { $0.date == Fixture.date("2026-10-12") }?.occurrenceID)
        #expect(AbsenceCounter.record(lessonID: F.seminar, date: moved.date, in: db) != nil)
        #expect(F.summary(db).count(for: seminarGroup)?.count == 2 && F.summary(db).cancelledRecordIDs.isEmpty)
    }

    @Test func recurrenceChangeKeepsRecords() throws {
        var db = try base()
        db.lessons[0].occurrence = .every(.friday)
        #expect(F.summary(db).count(for: seminarGroup)?.count == 2)
    }

    @Test func typeAndSubjectChangesMoveTheCount() throws {
        var db = try base()
        db.lessons[0].lessonType = .lab
        var summary = F.summary(db)
        #expect(summary.count(for: seminarGroup) == nil)
        #expect(summary.count(for: AbsenceGroup(subjectID: F.math, lessonType: .lab))?.count == 2)
        db.lessons[0].subjectID = F.physics
        summary = F.summary(db)
        #expect(summary.count(for: AbsenceGroup(subjectID: F.physics, lessonType: .lab))?.count == 2)
        #expect(summary.total == 2 && db.absences.allSatisfy { $0.subjectID == F.math && $0.lessonType == .seminar })
    }

    @Test func deletedLessonCountsUnderTheSnapshot() throws {
        var db = try base()
        db.lessons[0].lessonType = .lab       // edited after marking…
        db.lessons[0].meta.isDeleted = true   // …then deleted: the snapshot taken when marking decides
        let summary = F.summary(db)
        #expect(summary.count(for: seminarGroup)?.count == 2 && summary.total == 2)
        db.lessons.removeAll { $0.id == F.seminar }   // even when the lesson is gone entirely
        #expect(F.summary(db).count(for: seminarGroup)?.count == 2)
    }

    @Test func deletedSubjectKeepsItsGroupAndAllowance() throws {
        var db = try base()
        db.subjects[0].setAbsenceAllowance(5, for: .seminar)
        db.subjects[0].meta.isDeleted = true
        db.lessons[0].meta.isDeleted = true
        db.lessons[1].meta.isDeleted = true
        let group = try #require(F.summary(db).count(for: seminarGroup))
        #expect(group.count == 2 && group.allowance == 5)
    }

    @Test func laterCancellationKeepsAndSurfacesTheRecord() throws {
        var db = try base()
        db.overrides = [ScheduleOverride(id: SyncFixture.id(63), meta: Fixture.meta(), timetableID: F.tt,
                                         date: Fixture.date("2026-10-05"), change: .cancelLesson(F.seminar))]
        let summary = F.summary(db)
        #expect(summary.total == 2 && db.absences.allSatisfy { !$0.isDeleted })
        #expect(summary.cancelledRecordIDs == [Absence.id(lessonID: F.seminar, date: Fixture.date("2026-10-05"))])
    }
}

@Suite("Absences: sync, backup and share exclusion")
struct AbsenceSyncTests {
    typealias F = AbsenceFixture

    @Test func twoDevicesMarkingOneOccurrenceConverge() throws {
        var a = F.database(), b = F.database()
        var clockA = HybridLogicalClock(node: 1), clockB = HybridLogicalClock(node: 2)
        try F.mark(F.seminar, "2026-10-05", in: &a, clock: &clockA, now: F.at("2026-10-05", "12:00"))
        try F.mark(F.seminar, "2026-10-05", in: &b, clock: &clockB, now: F.at("2026-10-05", "12:05"))
        let ab = try SyncMerge.merge(local: a, remote: b), ba = try SyncMerge.merge(local: b, remote: a)
        #expect(ab == ba && ab.absences.count == 1 && F.summary(ab).total == 1)
        #expect(!ab.validate().contains { $0.severity == .error })
    }

    @Test func clearAndReMarkFollowTheTombstoneRule() throws {
        var a = F.database()
        var clockA = HybridLogicalClock(node: 1), clockB = HybridLogicalClock(node: 2)
        try F.mark(F.seminar, "2026-10-05", in: &a, clock: &clockA, now: F.at("2026-10-05", "12:00"))
        var b = a
        try F.clear(F.seminar, "2026-10-05", in: &a, clock: &clockA, now: F.at("2026-10-05", "13:00"))
        #expect(F.summary(try SyncMerge.merge(local: a, remote: b)).total == 0)   // the clear wins over the older mark
        clockB.receive(a.latestTimestamp, now: F.at("2026-10-05", "14:00"))
        b = try SyncMerge.merge(local: b, remote: a)
        try F.mark(F.seminar, "2026-10-05", in: &b, clock: &clockB, now: F.at("2026-10-05", "14:00"))
        let merged = try SyncMerge.merge(local: a, remote: b)
        #expect(F.summary(merged).total == 1 && merged.absences.count == 1)   // a later re-mark restores it
    }

    @Test func backupsCarryAbsences() throws {
        var db = F.database()
        var clock = HybridLogicalClock(node: 1)
        try F.mark(F.seminar, "2026-10-05", in: &db, clock: &clock)
        let restored = try BackupRestore.apply(db, to: F.database(), mode: .replace, clock: &clock, now: F.at("2026-11-01", "12:00"))
        #expect(restored.absences.map(\.id) == db.absences.map(\.id) && F.summary(restored).total == 1)
        let merged = try BackupRestore.apply(db, to: F.database(), mode: .merge, clock: &clock, now: F.at("2026-11-01", "12:00"))
        #expect(F.summary(merged).total == 1)
        #expect(BackupArchive.liveCounts(db)[EntityType.absence.rawValue] == 1)
        // CloudKit records include the absence and read back into the same entity.
        let records = try db.cloudRecords().filter { $0.type == .absence }
        #expect(records.count == 1 && records[0].name == db.absences[0].id.uuidString)
    }

    /// Absences, allowances and absence settings never leave the device through a share code or an export.
    @Test func shareAndExportExcludeAbsences() throws {
        let plain = F.database()
        var db = plain
        var clock = HybridLogicalClock(node: 1)
        try F.mark(F.seminar, "2026-10-05", in: &db, clock: &clock)
        db.subjects[0].setAbsenceAllowance(4, for: .seminar)
        db.settings.setAbsenceSettings(db.settings.absenceSettings)
        let withAbsences = try ShareExport.makePayload(from: db, timetableID: F.tt, includeTasks: true).payload
        #expect(withAbsences == (try ShareExport.makePayload(from: plain, timetableID: F.tt, includeTasks: true).payload))
        let envelope = try ShareExport.encode(from: db, timetableID: F.tt, includeTasks: true).envelope
        var ids = SequentialIDGenerator(namespace: 0x5A)
        let imported = try ShareImport.materialize(try ShareImport.decode(envelope.text), ids: &ids, clock: &clock,
                                                   now: F.at("2026-11-01", "12:00"))
        let inserted = try imported.inserted(into: TabulaDatabase(settings: .untouchedDefaults))
        #expect(inserted.absences.isEmpty && inserted.subjects.allSatisfy { $0.absenceAllowances == nil })
        let range = LocalDateRange(start: Fixture.date("2026-10-01"), end: Fixture.date("2026-10-31"))
        let rows = ExportRows.build(database: db, timetableID: F.tt, range: range, context: F.context)
        #expect(rows == ExportRows.build(database: plain, timetableID: F.tt, range: range, context: F.context))
        #expect(!rows.isEmpty)
    }
}

import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC_SKOLAONLINE §4: dated lessons as a snapshot and the one entry point `SkolaOnlineTimetable.plan`: round trips across
/// the March clock change and midnight in Prague, cancelled lessons, weeks not asked for, empty answers and holidays, requests
/// for another pupil. The invented pupil of class 4.A; today is Wednesday 24 March 2027 (summer time starts on Sunday 28 March at
/// 02:00 in Prague).
@Suite("Škola OnLine timetable")
struct SkolaOnlineTimetableTests {
    static let today = Fixture.date("2027-03-24")
    static let now = Fixture.utc("2027-03-24", "10:00")
    static let selection = SkolaOnlineTimetable.Selection(pupilID: "OS-4A-17", className: "4.A")
    static let context = CalendarContext(timeZone: SkolaOnline.timeZone, firstWeekday: .monday)
    static let range = SkolaOnlineRequest.defaultRange(today: today)
    static let timetableID = SchoolSyncPlanner.timetableID(source: "skolaonline", scope: "aplikace.skolaonline.cz|person:OS-4A-17")

    static func sync(_ answer: SkolaOnlineLessons, stored: SchoolSnapshot?, db: TabulaDatabase, at now: Date, range: LocalDateRange? = nil,
                     confirmed: Bool = false) throws -> SkolaOnlineTimetable.Sync {
        let request = try SkolaOnlineRequest.timetable(accessToken: EduPageSecret("A"), pupilID: selection.pupilID,
                                                       range: range ?? SkolaOnlineRequest.defaultRange(today: SkolaOnline.today(at: now)))
        return try SkolaOnlineTimetable.plan(stored: stored, answer: answer, request: request, selection: selection, now: now, database: db,
                                             timetableID: timetableID, confirmed: confirmed)
    }

    static func apply(_ sync: SkolaOnlineTimetable.Sync, to db: TabulaDatabase, clock: inout TestClock) throws -> (TabulaDatabase, SchoolSnapshot) {
        let applied = try SchoolSyncPlannerTests.apply(sync.plan, to: db, clock: &clock)
        #expect(applied.validate().filter { $0.severity == .error }.isEmpty)
        return (applied, sync.snapshot)
    }

    static func connected(clock: inout TestClock) throws -> (TabulaDatabase, SchoolSnapshot) {
        try apply(try sync(try SkolaOnlineDecodeTests.lessons(), stored: nil, db: SchoolSyncPlannerTests.empty, at: now), to: SchoolSyncPlannerTests.empty, clock: &clock)
    }

    static func lessonID(_ snapshot: SchoolSnapshot, _ date: String, _ subject: String) throws -> Lesson.ID {
        let lesson = try #require(snapshot.timetable?.lessons.first {
            $0.validity?.start == Fixture.date(date) && $0.subjectID == "name:" + ImportText.fold(subject)
        })
        return SchoolSyncPlanner.id("lesson", lesson.externalID, source: snapshot.source, scope: snapshot.scope)
    }

    static func day(_ db: TabulaDatabase, _ date: String, cancelled: Bool = false) throws -> [String] {
        let resolver = try #require(ScheduleResolver(database: db, timetableID: timetableID, context: context))
        return resolver.day(Fixture.date(date)).entries.filter { ($0.status == .cancelled) == cancelled }.map { "\($0.startTime) \($0.subject.name)" }
    }

    static func note(_ text: String, on id: Lesson.ID, in db: inout TabulaDatabase) throws {
        db.lessons[try #require(db.lessons.firstIndex { $0.id == id })].notes = text
    }

    @Test func datedLessonsBecomeOneDayLessons() throws {
        let (snapshot, leftOut) = SkolaOnlineTimetable.snapshot(Self.selection, lessons: try SkolaOnlineDecodeTests.lessons(), range: Self.range, today: Self.today)
        #expect(snapshot.source == "skolaonline" && snapshot.scope == "aplikace.skolaonline.cz|person:OS-4A-17" && snapshot.name == "4.A")
        let timetable = try #require(snapshot.timetable)
        #expect(timetable.periods.isEmpty && timetable.weekCycle == nil && timetable.range == Self.range)
        #expect(timetable.lessons.allSatisfy { $0.validity?.start == $0.validity?.end && $0.validity?.start.weekday == $0.weekday && $0.periodID == nil })
        #expect(Set(timetable.lessons.map(\.externalID)).count == timetable.lessons.count && timetable.lessons.count == 10)
        #expect(snapshot.subjects.map(\.name) == ["Anglický jazyk", "Chemie", "Dějepis", "Exkurze do muzea", "Fyzika", "Matematika", "Tělesná výchova"])
        #expect(snapshot.subjects.first { $0.name == "Matematika" }?.shortName == "M")
        let cancelled = try #require(timetable.lessons.first { $0.subjectID == "name:" + ImportText.fold("Fyzika") })
        #expect(snapshot.changes == SchoolPart(items: [SchoolChange(externalID: "2027-03-26|" + cancelled.externalID, date: Fixture.date("2027-03-26"),
                                                                    kind: .cancel, lessonID: cancelled.externalID)], range: Self.range))
        #expect(timetable.lessons.first { $0.subjectID == "name:" + ImportText.fold("Dějepis") }?.teacher == "Náhradní Karel")
        #expect(leftOut.noTime == 2 && leftOut.unreadable == 2 && leftOut.cancelled == 1 && leftOut.outsideRange == 0)
        #expect(leftOut.texts == [LocalizedText(key: "skolaonline.notice.noTime", args: [.integer(2)]),
                                  LocalizedText(key: "skolaonline.notice.leftOut", args: [.integer(2)]),
                                  LocalizedText(key: "skolaonline.notice.cancelledGuessed", args: [.integer(1)])])
        // The server's order changes nothing for rows that differ.
        var shuffled = try SkolaOnlineDecodeTests.lessons()
        var generator = TestRNG(seed: 5)
        for _ in 0..<20 {
            shuffled.lessons.shuffle(using: &generator)
            #expect(SkolaOnlineTimetable.snapshot(Self.selection, lessons: shuffled, range: Self.range, today: Self.today).0 == snapshot)
        }
        // Twins (two identical whole-class lessons in one slot) are numbered by their place in the answer: a substitute on the
        // first one, whose name sorts after the other teacher's, keeps both IDs and so both notes where they were.
        var twins = try SkolaOnlineDecodeTests.lessons()
        twins.lessons = [twins.lessons[1], twins.lessons[1]]
        twins.lessons[0].teacher = "Aaa Prvá"
        twins.lessons[1].teacher = "Bbb Druhá"
        func teachers(_ answer: SkolaOnlineLessons) -> [String: String] {
            Dictionary(uniqueKeysWithValues: SkolaOnlineTimetable.snapshot(Self.selection, lessons: answer, range: Self.range, today: Self.today).0
                .timetable!.lessons.map { ($0.externalID, $0.teacher ?? "") })
        }
        let before = teachers(twins)
        let base = try #require(before.keys.min())
        #expect(before == [base: "Aaa Prvá", base + "#2": "Bbb Druhá"])
        twins.lessons[0].teacher = "Zzz Náhradní"
        twins.lessons[0].substitution = true
        #expect(teachers(twins) == [base: "Zzz Náhradní", base + "#2": "Bbb Druhá"])
        // Without a class name the timetable is named after the system, never after the pupil.
        #expect(SkolaOnlineTimetable.snapshot(.init(pupilID: "OS-4A-17", className: nil), lessons: shuffled, range: Self.range, today: Self.today).0.name == "Škola OnLine")
    }

    /// Connect on Wednesday 24 March, refresh on Monday 29 March (after the clock change): times stay local, the user's note and
    /// deletion stay, the school's room change and removal arrive, the same answer again changes nothing, nor does the next day.
    @Test func roundTripAcrossTheClockChange() throws {
        var clock = TestClock()
        var (db, stored) = try Self.connected(clock: &clock)
        #expect(try Self.day(db, "2027-03-26") == ["08:00 Matematika", "08:55 Anglický jazyk", "08:55 Anglický jazyk", "10:55 Dějepis"])
        #expect(try Self.day(db, "2027-03-26", cancelled: true) == ["10:00 Fyzika"])
        #expect(try Self.day(db, "2027-03-29") == ["08:00 Matematika", "08:55 Chemie", "10:00 Exkurze do muzea"])
        #expect(try Self.day(db, "2027-03-27").isEmpty && Self.day(db, "2027-04-02").isEmpty && Self.day(db, "2027-03-19").isEmpty) // dated, not weekly
        // 08:00 in Prague is 07:00 UTC before the change and 06:00 UTC after it.
        let resolver = try #require(ScheduleResolver(database: db, timetableID: Self.timetableID, context: Self.context))
        #expect(resolver.day(Fixture.date("2027-03-26")).entries.first?.start == Fixture.utc("2027-03-26", "07:00"))
        #expect(resolver.day(Fixture.date("2027-03-29")).entries.first?.start == Fixture.utc("2027-03-29", "06:00"))

        // The pupil writes a note on Monday's maths and deletes the excursion.
        let maths = try Self.lessonID(stored, "2027-03-29", "Matematika")
        let trip = try Self.lessonID(stored, "2027-03-29", "Exkurze do muzea")
        try Self.note("vzít kružítko", on: maths, in: &db)
        let index = try #require(db.lessons.firstIndex { $0.id == trip })
        db.lessons[index] = try MutationStamper.delete(db.lessons[index], clock: &clock, now: Fixture.now)

        // Monday: maths moves to another room, chemistry is dropped, a lesson appears on Thursday 1 April.
        let monday = Fixture.utc("2027-03-29", "05:00")
        var answer = try SkolaOnlineDecodeTests.lessons()
        answer.lessons[6].room = "U14"
        answer.lessons.remove(at: 7)
        var added = answer.lessons[0]
        added.date = Fixture.date("2027-04-01")
        answer.lessons.append(added)
        let refresh = try Self.sync(answer, stored: stored, db: db, at: monday)
        #expect(refresh.today == Fixture.date("2027-03-29") && !refresh.noLessonsInPeriod)
        #expect(refresh.plan.counts[.lessons] == SchoolSyncCount(added: 1, changed: 1, removed: 1))
        (db, stored) = try Self.apply(refresh, to: db, clock: &clock)
        let noted = try #require(db.lessons.first { $0.id == maths })
        #expect(noted.room == "U14" && noted.notes == "vzít kružítko" && !noted.isDeleted)
        #expect(db.lessons.first { $0.id == trip }?.isDeleted == true)
        #expect(try Self.day(db, "2027-03-29") == ["08:00 Matematika"])
        #expect(try Self.day(db, "2027-04-01") == ["08:00 Matematika"])
        // Last week stays as it was (the past is frozen).
        #expect(try Self.day(db, "2027-03-17") == ["08:00 Matematika"])
        #expect(try Self.day(db, "2027-03-26", cancelled: true) == ["10:00 Fyzika"])
        #expect(try Self.sync(answer, stored: stored, db: db, at: monday).plan.isEmpty)
        #expect(try Self.sync(answer, stored: stored, db: db, at: Fixture.utc("2027-03-30", "05:00")).plan.isEmpty)
    }

    /// Today is Prague's day, whatever the phone's zone: at 23:59 in Prague (21:59 UTC in summer) a change to today's lesson is
    /// still written; at 00:01 (22:01 UTC) that lesson is past and frozen.
    @Test func todayIsCountedInPragueAtMidnight() throws {
        var clock = TestClock()
        let (db, stored) = try Self.connected(clock: &clock)
        var answer = try SkolaOnlineDecodeTests.lessons()
        answer.lessons[6].room = "U14" // 29 March, maths
        let late = try Self.sync(answer, stored: stored, db: db, at: Fixture.utc("2027-03-29", "21:59"))
        #expect(late.today == Fixture.date("2027-03-29") && late.plan.counts[.lessons]?.changed == 1)
        let after = try Self.sync(answer, stored: stored, db: db, at: Fixture.utc("2027-03-29", "22:01"))
        #expect(after.today == Fixture.date("2027-03-30") && after.plan.isEmpty)
    }

    /// A future lesson the school cancels keeps the user's note and shows as cancelled; taken back, it is held again.
    @Test func aCancelledLessonKeepsTheUsersNote() throws {
        var clock = TestClock()
        var (db, stored) = try Self.connected(clock: &clock)
        let maths = try Self.lessonID(stored, "2027-03-29", "Matematika")
        try Self.note("vzít kružítko", on: maths, in: &db)
        var answer = try SkolaOnlineDecodeTests.lessons()
        answer.lessons[6].cancelled = true
        (db, stored) = try Self.apply(try Self.sync(answer, stored: stored, db: db, at: Fixture.utc("2027-03-25", "07:00")), to: db, clock: &clock)
        #expect(db.lessons.first { $0.id == maths }.map { !$0.isDeleted && $0.notes == "vzít kružítko" } == true)
        #expect(try Self.day(db, "2027-03-29", cancelled: true) == ["08:00 Matematika"])
        let back = try Self.sync(try SkolaOnlineDecodeTests.lessons(), stored: stored, db: db, at: Fixture.utc("2027-03-26", "07:00"), confirmed: true)
        (db, stored) = try Self.apply(back, to: db, clock: &clock)
        #expect(try Self.day(db, "2027-03-29", cancelled: true).isEmpty && db.lessons.first { $0.id == maths }?.notes == "vzít kružítko")
    }

    /// Last week's cancellation is still in every answer (the range starts a week back). The past is left alone: it stays when
    /// nothing changes, and when the user removed it, it stays removed through the next refreshes.
    @Test func aPastCancellationTheUserRemovedStaysRemoved() throws {
        var clock = TestClock()
        var (db, stored) = try Self.connected(clock: &clock)
        #expect(try Self.day(db, "2027-03-26", cancelled: true) == ["10:00 Fyzika"])
        for date in ["2027-03-29", "2027-03-30"] {
            #expect(try Self.sync(try SkolaOnlineDecodeTests.lessons(), stored: stored, db: db, at: Fixture.utc(date, "05:00")).plan.isEmpty, "\(date)")
        }
        let change = try #require(stored.changes?.items.first)
        let overrideID: ScheduleOverride.ID = SchoolSyncPlanner.id("change", change.externalID, source: stored.source, scope: stored.scope)
        let index = try #require(db.overrides.firstIndex { $0.id == overrideID })
        db.overrides[index] = try MutationStamper.delete(db.overrides[index], clock: &clock, now: Fixture.now)
        for date in ["2027-03-29", "2027-03-30", "2027-04-01"] {
            let sync = try Self.sync(try SkolaOnlineDecodeTests.lessons(), stored: stored, db: db, at: Fixture.utc(date, "05:00"))
            #expect(sync.plan.overrides.isEmpty, "\(date)")
            (db, stored) = try Self.apply(sync, to: db, clock: &clock)
            #expect(try Self.day(db, "2027-03-26", cancelled: true).isEmpty, "\(date)")
        }
    }

    /// The school publishes a cancellation for a day that has passed before the phone refreshed: it is added to that past day
    /// (the owner's rule, 2027-01-02), and the lessons of that day stay as they were.
    @Test func aLatePastChangeIsAdded() throws {
        var clock = TestClock()
        var (db, stored) = try Self.connected(clock: &clock)
        var answer = try SkolaOnlineDecodeTests.lessons()
        answer.lessons[5].cancelled = true // history on Friday 26 March, seen only on Monday
        let sync = try Self.sync(answer, stored: stored, db: db, at: Fixture.utc("2027-03-29", "05:00"))
        #expect(sync.plan.counts[.lessons] == nil || sync.plan.counts[.lessons]?.removed == 0)
        (db, stored) = try Self.apply(sync, to: db, clock: &clock)
        #expect(try Self.day(db, "2027-03-26", cancelled: true) == ["10:00 Fyzika", "10:55 Dějepis"])
        #expect(try Self.day(db, "2027-03-26") == ["08:00 Matematika", "08:55 Anglický jazyk", "08:55 Anglický jazyk"])
        #expect(try Self.sync(answer, stored: stored, db: db, at: Fixture.utc("2027-03-30", "05:00")).plan.isEmpty)
    }

    /// A request for fewer weeks keeps what the last answer had in the weeks it did not ask for.
    @Test func weeksNotAskedForKeepTheirLessons() throws {
        var full = try SkolaOnlineDecodeTests.lessons()
        var later = full.lessons[0]
        later.date = Fixture.date("2027-04-15")
        full.lessons.append(later)
        var clock = TestClock()
        var (db, stored) = try Self.apply(try Self.sync(full, stored: nil, db: SchoolSyncPlannerTests.empty, at: Self.now), to: SchoolSyncPlannerTests.empty, clock: &clock)
        let week = LocalDateRange(start: Fixture.date("2027-03-22"), end: Fixture.date("2027-03-28"))
        var answer = try SkolaOnlineDecodeTests.lessons()
        answer.lessons.removeAll { !week.contains($0.date) }
        let sync = try Self.sync(answer, stored: stored, db: db, at: Self.now, range: week)
        let kept = try Self.lessonID(sync.snapshot, "2027-04-15", "Matematika")
        (db, stored) = try Self.apply(sync, to: db, clock: &clock)
        #expect(try db.lessons.first { $0.id == kept }?.isDeleted == false && Self.day(db, "2027-03-29").count == 3)
        // Another pupil's stored snapshot never leaks in.
        let other = SkolaOnlineTimetable.snapshot(.init(pupilID: "OS-2B-05", className: "2.B"), lessons: answer, range: week, today: Self.today, previous: stored).0
        #expect(other.timetable?.lessons.allSatisfy { week.contains($0.validity!.start) } == true)
    }

    /// An empty answer in term time is a question (the much-smaller-answer rule), on a first connect "no lessons"; in the
    /// holidays, once nothing is stored from today on, it writes nothing and says so.
    @Test func emptyAnswersAndHolidays() throws {
        var clock = TestClock()
        let (db, stored) = try Self.connected(clock: &clock)
        let nothing = try SkolaOnlineLessons(answer: Data(#"{"days":[],"lessons":[]}"#.utf8))
        #expect(throws: SchoolSyncError.suspiciousAnswer) { try Self.sync(nothing, stored: stored, db: db, at: Fixture.utc("2027-03-25", "07:00")) }
        let applied = try Self.sync(nothing, stored: stored, db: db, at: Fixture.utc("2027-03-25", "07:00"), confirmed: true)
        #expect(applied.plan.counts[.lessons]?.removed == 9 && !applied.noLessonsInPeriod)
        #expect(throws: SchoolSyncError.noLessons) { try Self.sync(nothing, stored: nil, db: SchoolSyncPlannerTests.empty, at: Self.now) }
        for date in ["2027-04-05", "2027-04-06", "2027-04-20"] {
            let holiday = try Self.sync(nothing, stored: stored, db: db, at: Fixture.utc(date, "07:00"))
            #expect(holiday.noLessonsInPeriod && holiday.plan.isEmpty && holiday.snapshot == stored, "\(date)")
        }
        var after = try SkolaOnlineDecodeTests.lessons()
        after.lessons = [after.lessons[0]]
        after.lessons[0].date = Fixture.date("2027-04-21")
        let back = try Self.sync(after, stored: stored, db: db, at: Fixture.utc("2027-04-20", "07:00"))
        #expect(!back.noLessonsInPeriod && back.plan.counts[.lessons]?.added == 1)
    }

    /// A request for another pupil, a stored snapshot of another pupil, or a request that is no timetable request: nothing is
    /// planned.
    @Test func aRequestForAnotherPupilIsRefused() throws {
        var clock = TestClock()
        let (db, stored) = try Self.connected(clock: &clock)
        let answer = try SkolaOnlineDecodeTests.lessons()
        let other = try SkolaOnlineRequest.timetable(accessToken: EduPageSecret("A"), pupilID: "OS-2B-05", range: Self.range)
        #expect(throws: SkolaOnlineTimetable.Misuse.requestDoesNotMatch) {
            try SkolaOnlineTimetable.plan(stored: stored, answer: answer, request: other, selection: Self.selection, now: Self.now, database: db, timetableID: Self.timetableID)
        }
        #expect(throws: SkolaOnlineTimetable.Misuse.requestDoesNotMatch) {
            try SkolaOnlineTimetable.plan(stored: stored, answer: answer, request: other, selection: .init(pupilID: "OS-2B-05", className: "2.B"), now: Self.now,
                                          database: db, timetableID: Self.timetableID)
        }
        #expect(throws: SkolaOnlineError.unreadable) {
            try SkolaOnlineTimetable.plan(stored: stored, answer: answer, request: .user(accessToken: EduPageSecret("A")), selection: Self.selection,
                                          now: Self.now, database: db, timetableID: Self.timetableID)
        }
    }

    /// The app hands the session's answer to `plan` as it is: body and request travel together. Pupil A's answer with pupil B's
    /// selection, or the answer to the user read, writes nothing.
    @Test func anAnswerIsPlannedOnlyForItsOwnRequest() throws {
        var clock = TestClock()
        let (db, stored) = try Self.connected(clock: &clock)
        func answer(_ read: SkolaOnlineSession.Read, _ body: Data) throws -> SkolaOnlineAnswer {
            var session = SkolaOnlineSession(tokens: SkolaOnlineSessionTests.old, savedLogin: nil, autoSignIn: .allowed)
            _ = session.start(read)
            guard case .answer(let answer) = session.next(.http(status: 200, location: nil, body: body)) else { throw SkolaOnlineError.unreadable }
            return answer
        }
        let body = try SkolaOnlineDecodeTests.fixture("timetable.json")
        let own = try answer(.timetable(pupilID: "OS-4A-17", range: Self.range), body)
        let sync = try SkolaOnlineTimetable.plan(stored: stored, answer: own, selection: Self.selection, now: Self.now, database: db, timetableID: Self.timetableID)
        #expect(sync.plan.isEmpty && sync.snapshot.scope == Self.selection.scope)
        let otherPupils = try answer(.timetable(pupilID: "OS-2B-05", range: Self.range), body)
        for (selection, previous) in [(Self.selection, stored), (Self.selection, nil), (SkolaOnlineTimetable.Selection(pupilID: "OS-2B-05", className: "2.B"), stored)] as [(SkolaOnlineTimetable.Selection, SchoolSnapshot?)] {
            #expect(throws: SkolaOnlineTimetable.Misuse.requestDoesNotMatch) {
                try SkolaOnlineTimetable.plan(stored: previous, answer: otherPupils, selection: selection, now: Self.now, database: db, timetableID: Self.timetableID)
            }
        }
        #expect(throws: SkolaOnlineError.unreadable) {
            try SkolaOnlineTimetable.plan(stored: stored, answer: try answer(.user, body), selection: Self.selection, now: Self.now, database: db,
                                          timetableID: Self.timetableID)
        }
        #expect(throws: SkolaOnlineError.unreadable) {
            try SkolaOnlineTimetable.plan(stored: stored, answer: try answer(.timetable(pupilID: "OS-4A-17", range: Self.range), Data("<html/>".utf8)),
                                          selection: Self.selection, now: Self.now, database: db, timetableID: Self.timetableID)
        }
    }

    @Test func storedSelectionsAreCheckedAgain() throws {
        #expect(try Fixture.roundTrip(Self.selection) == Self.selection)
        for bad in [#"{"pupilID":"OS 17"}"#, #"{"pupilID":""}"#, #"{"pupilID":"1&StudentId=2"}"#, #"{"pupilID":"P1","className":"4.A\n"}"#] {
            #expect(throws: DecodingError.self, "\(bad)") { try Fixture.decode(SkolaOnlineTimetable.Selection.self, bad) }
        }
    }

    /// Only what `SchoolSnapshot` names leaves the decoder: no marks, colours, school-year or server IDs, no pupil name.
    @Test func onlyWhatTheSnapshotNamesIsKept() throws {
        let text = try Fixture.json(SkolaOnlineTimetable.snapshot(Self.selection, lessons: try SkolaOnlineDecodeTests.lessons(), range: Self.range, today: Self.today).0)
        for hidden in ["Písemka", "valueToDisplay", "#FFFFFF", "SR2026", "P-MAT", "Z-1", "Žák", "Vymyšlen", "Učebna 12"] {
            #expect(!text.contains(hidden), "\(hidden)")
        }
    }

    /// Every message the core can give has an English value and all 12 translations in the catalog (needs_review until a native
    /// speaker checks them).
    @Test func messagesAreInTheCatalog() throws {
        let catalog = try #require(try JSONSerialization.jsonObject(with: Data(RepositoryFile.text("Resources/Localizable.xcstrings").utf8)) as? [String: Any])
        let strings = try #require(catalog["strings"] as? [String: Any])
        let keys = SkolaOnlineTimetable.allL10nKeys
        #expect(Set(keys).count == keys.count && keys.count == 18)
        for key in keys {
            let entry = strings[key] as? [String: Any]
            let languages = (entry?["localizations"] as? [String: Any])?.keys.sorted() ?? []
            #expect(languages == ["cs", "de", "en", "fr", "hu", "ja", "pl", "ro", "sk", "sr", "sr-Latn", "uk", "zh-Hans"], "\(key)")
        }
    }
}

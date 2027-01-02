import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC_ROZKLAD §3, §4: dated lessons as a snapshot and the one entry point `RozkladTimetable.plan`: round trips across
/// the March clock change, the year end and midnight in Kyiv, cancelled and moved lessons, borrowed times, weeks not asked for,
/// empty answers and holidays, a renamed group. Group КН-21 of the invented "Прикладний університет"; today is Wednesday
/// 24 March 2027 (summer time starts on Sunday 28 March at 03:00 in Kyiv).
@Suite("ПС-Розклад timetable")
struct RozkladTimetableTests {
    static let today = Fixture.date("2027-03-24")
    static let now = Fixture.utc("2027-03-24", "10:00")
    static let university = RozkladRequestTests.university
    static let selection = RozkladTimetable.Selection(groupID: "-1021", groupName: "КН-21")
    static let context = CalendarContext(timeZone: RozkladRequest.timeZone, firstWeekday: .monday)
    static let range = RozkladRequest.defaultRange(today: today)
    static let timetableID = SchoolSyncPlanner.timetableID(source: "psrozklad", scope: "dekanat.example|group:-1021")

    static func snapshot(_ answer: RozkladLessons, selection: RozkladTimetable.Selection = selection, range: LocalDateRange = range,
                         today: LocalDate = today, previous: SchoolSnapshot? = nil) throws -> (SchoolSnapshot, RozkladTimetable.LeftOut) {
        try RozkladTimetable.snapshot(university, selection: selection, lessons: answer, range: range, today: today, previous: previous)
    }

    /// The app's refresh: the default range of the day at `now`, through the one entry point.
    static func sync(_ answer: RozkladLessons, stored: SchoolSnapshot?, db: TabulaDatabase, at now: Date, range: LocalDateRange? = nil,
                     confirmed: Bool = false) throws -> RozkladTimetable.Sync {
        let request = try RozkladRequest.lessons(university, groupID: selection.groupID,
                                                 range: range ?? RozkladRequest.defaultRange(today: RozkladRequest.today(at: now)))
        return try RozkladTimetable.plan(stored: stored, answer: answer, request: request, selection: selection, now: now, database: db,
                                         timetableID: timetableID, confirmed: confirmed)
    }

    /// A sync applied: the new database and the snapshot to store.
    static func apply(_ sync: RozkladTimetable.Sync, to db: TabulaDatabase, clock: inout TestClock) throws -> (TabulaDatabase, SchoolSnapshot) {
        let applied = try SchoolSyncPlannerTests.apply(sync.plan, to: db, clock: &clock)
        #expect(applied.validate().filter { $0.severity == .error }.isEmpty)
        return (applied, sync.snapshot)
    }

    /// Connected on 24 March with the fixture.
    static func connected(clock: inout TestClock) throws -> (TabulaDatabase, SchoolSnapshot) {
        try apply(try sync(try RozkladDecodeTests.lessons(), stored: nil, db: SchoolSyncPlannerTests.empty, at: now), to: SchoolSyncPlannerTests.empty, clock: &clock)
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
        let (snapshot, leftOut) = try Self.snapshot(try RozkladDecodeTests.lessons())
        #expect(snapshot.source == "psrozklad" && snapshot.scope == "dekanat.example|group:-1021" && snapshot.name == "КН-21")
        let timetable = try #require(snapshot.timetable)
        #expect(timetable.periods.isEmpty && timetable.weekCycle == nil && timetable.range == Self.range)
        #expect(timetable.lessons.allSatisfy { $0.validity?.start == $0.validity?.end && $0.validity?.start.weekday == $0.weekday && $0.periodID == nil })
        #expect(Set(timetable.lessons.map(\.externalID)).count == timetable.lessons.count)
        func line(_ lesson: SchoolLesson) -> String {
            let subject = snapshot.subjects.first { $0.externalID == lesson.subjectID }?.name ?? "?"
            return "\(lesson.validity!.start) \(lesson.start!)-\(lesson.end!) \(subject) \(lesson.lessonType?.rawValue ?? "-") \(lesson.room ?? "-") \(lesson.groups ?? "")"
        }
        #expect(timetable.lessons.map(line) == [
            "2027-03-17 08:30-09:50 Вища математика lecture ауд. 101 ",
            "2027-03-26 08:30-09:50 Вища математика lecture ауд. 101 ",
            "2027-03-26 10:00-11:20 Програмування lab лаб. 7 підгр. 1",
            "2027-03-26 10:00-11:20 Програмування lab лаб. 8 підгр. 2",
            "2027-03-26 11:40-13:00 Дискретна математика tutorial ауд. 101 ", // cancelled: kept, with a change
            "2027-03-29 08:30-09:50 Вища математика lecture ауд. 101 ",
            // 00:00-00:00: pair 2 on 29 March has one time (the other subgroup's 10:00-11:20), so the lesson takes it.
            "2027-03-29 10:00-11:20 Англійська мова tutorial корп. 2 / 204 підгр. 1",
            "2027-03-29 10:00-11:20 Англійська мова tutorial ауд. 205 підгр. 2",
            "2027-03-29 11:40-13:00 Філософія seminar - Збірна група КН-21, КН-22",
            "2027-03-29 13:30-14:50 Практика - - ",
            "2027-03-30 15:00-15:40 Фізичне виховання tutorial ауд. 12 ",
        ])
        let cancelled = try #require(timetable.lessons.first { $0.subjectID == "name:" + ImportText.fold("Дискретна математика") })
        #expect(snapshot.changes == SchoolPart(items: [SchoolChange(externalID: "2027-03-26|" + cancelled.externalID, date: Fixture.date("2027-03-26"),
                                                                    kind: .cancel, lessonID: cancelled.externalID)], range: Self.range))
        #expect(timetable.lessons.first { $0.validity?.start == Fixture.date("2027-03-29") }?.teacher == "Тестовий В.М.")
        // Pair 7 has no time anywhere, the second half-pair never takes a whole pair's time.
        #expect(leftOut.noTime == 2 && leftOut.borrowedTimes == 1 && leftOut.unreadable == 1 && leftOut.outsideRange == 0 && leftOut.cancelled == 1
            && leftOut.hidden == 0)
        #expect(leftOut.texts == [LocalizedText(key: "rozklad.notice.noTime", args: [.integer(2)]),
                                  LocalizedText(key: "rozklad.notice.borrowedTimes", args: [.integer(1)]),
                                  LocalizedText(key: "rozklad.notice.leftOut", args: [.integer(1)])])
        #expect(RozkladTimetable.groupTexts(try RozkladDecodeTests.lessons()) == ["Збірна група КН-21, КН-22", "підгр. 1", "підгр. 2"])
        // Texts equal up to case or leading zeros keep one order, whatever the Set gives.
        var tied = try RozkladDecodeTests.lessons()
        for (index, text) in ["підгр. 1", "Підгр. 1", "підгр. 01", "підгр. 2"].enumerated() where index < tied.lessons.count { tied.lessons[index].group = text }
        for _ in 0..<100 {
            tied.lessons.shuffle()
            #expect(RozkladTimetable.groupTexts(tied).filter { $0.contains("гр. ") } == ["Підгр. 1", "підгр. 01", "підгр. 1", "підгр. 2"])
        }
        // The user hides the other subgroup.
        let own = try Self.snapshot(try RozkladDecodeTests.lessons(), selection: .init(groupID: "-1021", groupName: "КН-21", hiddenGroups: ["підгр. 2"]))
        #expect(own.1.hidden == 2 && !own.0.timetable!.lessons.contains { $0.groups == "підгр. 2" })
        // The server's order changes nothing (IDs come from content, a counter only for identical rows).
        var shuffled = try RozkladDecodeTests.lessons()
        var generator = TestRNG(seed: 7)
        for _ in 0..<20 {
            shuffled.lessons.shuffle(using: &generator)
            #expect(try Self.snapshot(shuffled).0 == snapshot)
        }
    }

    /// A time is borrowed only from the same pair on the same date, and only when that date gives the pair one time.
    @Test func timesAreBorrowedOnlyFromTheSameDate() throws {
        func row(_ date: String, _ number: Int, _ time: String, half: String = "", group: String = "") -> String {
            #"{"object":"КН-21","date":"\#(date)","lesson_number":"\#(number)","lesson_time":"\#(time)","half":"\#(half)","group":"\#(group)","title":"Мова","type":"Пр"}"#
        }
        func leftOut(_ rows: [String]) throws -> (RozkladTimetable.LeftOut, [String]) {
            let answer = try RozkladLessons(answer: RozkladDecodeTests.answer(#"{"psrozklad_export":{"roz_items":["# + rows.joined(separator: ",") + #"],"code":"0"}}"#))
            let (snapshot, leftOut) = try Self.snapshot(answer)
            return (leftOut, snapshot.timetable!.lessons.map { "\($0.validity!.start) \($0.start!)" })
        }
        // Only another date has pair 2 timed: not borrowed.
        var (out, lessons) = try leftOut([row("25.03.2027", 2, "10:00-11:20"), row("26.03.2027", 2, "00:00-00:00")])
        #expect(out.noTime == 1 && out.borrowedTimes == 0 && lessons == ["2027-03-25 10:00"])
        // The same date gives two different times for pair 2: not borrowed.
        (out, lessons) = try leftOut([row("26.03.2027", 2, "10:00-11:20", group: "а"), row("26.03.2027", 2, "10:10-11:30", group: "б"), row("26.03.2027", 2, "00:00-00:00")])
        #expect(out.noTime == 1 && out.borrowedTimes == 0)
        // A half pair neither gives nor takes a whole pair's time.
        (out, lessons) = try leftOut([row("26.03.2027", 2, "10:00-10:40", half: "1 півпара"), row("26.03.2027", 2, "00:00-00:00")])
        #expect(out.noTime == 1 && out.borrowedTimes == 0)
        (out, lessons) = try leftOut([row("26.03.2027", 2, "10:00-11:20", group: "а"), row("26.03.2027", 2, "00:00-00:00", half: "2 півпара")])
        #expect(out.noTime == 1 && out.borrowedTimes == 0)
        // A row whose own time crosses midnight never takes another's: left out and counted.
        (out, lessons) = try leftOut([row("26.03.2027", 2, "10:00-11:20", group: "а"), row("26.03.2027", 2, "23:00-01:00", group: "б")])
        #expect(out.noTime == 1 && out.borrowedTimes == 0 && lessons == ["2027-03-26 10:00"])
        #expect(RozkladLessons.isBadTime("23:00-01:00") && RozkladLessons.isBadTime("10:00-09:00") && !RozkladLessons.isBadTime("00:00-00:00")
            && !RozkladLessons.isBadTime("") && !RozkladLessons.isBadTime("08:30-09:50"))
        // The same date, one time: borrowed and counted.
        (out, lessons) = try leftOut([row("26.03.2027", 2, "10:00-11:20", group: "а"), row("26.03.2027", 2, "00:00-00:00", group: "б")])
        #expect(out.noTime == 0 && out.borrowedTimes == 1 && lessons == ["2027-03-26 10:00", "2027-03-26 10:00"])
    }

    /// Identical rows get "#2" by their place in the answer; a substitution on one of them never swaps the two.
    @Test func identicalRowsKeepTheirCounterThroughASubstitution() throws {
        var answer = try RozkladDecodeTests.lessons()
        answer.lessons = [answer.lessons[0], answer.lessons[0]]
        answer.lessons[0].teacher = "Перша Особа"
        answer.lessons[1].teacher = "Друга Особа"
        func lessons(_ answer: RozkladLessons) throws -> [String: String] {
            Dictionary(uniqueKeysWithValues: try Self.snapshot(answer).0.timetable!.lessons.map { ($0.externalID, $0.teacher ?? "") })
        }
        let before = try lessons(answer)
        let base = try #require(before.keys.min())
        #expect(before == [base: "Перша Особа", base + "#2": "Друга Особа"])
        // The first one gets a substitute whose name sorts after the second teacher's.
        answer.lessons[0].teacher = "Яковенко Я.Я."
        #expect(try lessons(answer) == [base: "Яковенко Я.Я.", base + "#2": "Друга Особа"])
        // Spellings that fold alike are one subject, named the same whatever the order.
        var spelled = try RozkladDecodeTests.lessons()
        spelled.lessons = [spelled.lessons[0], spelled.lessons[1]]
        spelled.lessons[1].subject = "вища математика"
        let names = try Self.snapshot(spelled).0.subjects.map(\.name)
        spelled.lessons.reverse()
        let reversed = try Self.snapshot(spelled).0.subjects.map(\.name)
        #expect(names == ["Вища математика"] && reversed == names)
    }

    /// Connect on Wednesday 24 March, refresh on Monday 29 March (after the clock change): times stay local, the user's note and
    /// deletion stay, the school's room change and removal arrive, the same answer again changes nothing, and neither does the
    /// next day.
    @Test func roundTripAcrossTheClockChange() throws {
        var clock = TestClock()
        var (db, stored) = try Self.connected(clock: &clock)
        #expect(try Self.day(db, "2027-03-26") == ["08:30 Вища математика", "10:00 Програмування", "10:00 Програмування"])
        #expect(try Self.day(db, "2027-03-26", cancelled: true) == ["11:40 Дискретна математика"])
        #expect(try Self.day(db, "2027-03-29") == ["08:30 Вища математика", "10:00 Англійська мова", "10:00 Англійська мова", "11:40 Філософія", "13:30 Практика"])
        #expect(try Self.day(db, "2027-03-27").isEmpty && Self.day(db, "2027-04-02").isEmpty && Self.day(db, "2027-03-19").isEmpty) // dated, not weekly
        // 08:30 in Kyiv is 06:30 UTC before the change and 05:30 UTC after it.
        let resolver = try #require(ScheduleResolver(database: db, timetableID: Self.timetableID, context: Self.context))
        #expect(resolver.day(Fixture.date("2027-03-26")).entries.first?.start == Fixture.utc("2027-03-26", "06:30"))
        #expect(resolver.day(Fixture.date("2027-03-29")).entries.first?.start == Fixture.utc("2027-03-29", "05:30"))

        // The student writes a note on Monday's maths and deletes the practice slot.
        let maths = try Self.lessonID(stored, "2027-03-29", "Вища математика")
        let practice = try Self.lessonID(stored, "2027-03-29", "Практика")
        try Self.note("взяти зошит", on: maths, in: &db)
        let index = try #require(db.lessons.firstIndex { $0.id == practice })
        db.lessons[index] = try MutationStamper.delete(db.lessons[index], clock: &clock, now: Fixture.now)

        // Monday: maths moves to another room, philosophy is dropped, a new lesson appears on Thursday 1 April.
        let monday = Fixture.utc("2027-03-29", "07:00")
        var answer = try RozkladDecodeTests.lessons()
        answer.lessons[5].room = "ауд. 305"
        answer.lessons.remove(at: 7)
        var added = answer.lessons[0]
        added.date = Fixture.date("2027-04-01")
        answer.lessons.append(added)
        let refresh = try Self.sync(answer, stored: stored, db: db, at: monday)
        #expect(refresh.today == Fixture.date("2027-03-29") && !refresh.noLessonsInPeriod)
        #expect(refresh.plan.counts[.lessons] == SchoolSyncCount(added: 1, changed: 1, removed: 1)) // 1 April; the room; philosophy
        (db, stored) = try Self.apply(refresh, to: db, clock: &clock)
        let noted = try #require(db.lessons.first { $0.id == maths })
        #expect(noted.room == "ауд. 305" && noted.notes == "взяти зошит" && !noted.isDeleted)
        #expect(db.lessons.first { $0.id == practice }?.isDeleted == true)
        #expect(try Self.day(db, "2027-03-29") == ["08:30 Вища математика", "10:00 Англійська мова", "10:00 Англійська мова"])
        #expect(try Self.day(db, "2027-04-01") == ["08:30 Вища математика"])
        // Last week stays as it was (the past is frozen), although the new window starts on 22 March.
        #expect(try Self.day(db, "2027-03-17") == ["08:30 Вища математика"])
        #expect(try Self.sync(answer, stored: stored, db: db, at: monday).plan.isEmpty)
        // A day later nothing changed at the university: yesterday's lessons are not "removed", their notes stay where they are.
        #expect(try Self.sync(answer, stored: stored, db: db, at: Fixture.utc("2027-03-30", "07:00")).plan.isEmpty)
    }

    /// Today is Kyiv's day, whatever the phone's zone: at 23:59 in Kyiv (20:59 UTC in summer; already the next morning in Tokyo)
    /// a change to today's lesson is still written; at 00:01 (21:01 UTC; still the afternoon before in New York) that lesson is
    /// past and frozen.
    @Test func todayIsCountedInKyivAtMidnight() throws {
        var clock = TestClock()
        let (db, stored) = try Self.connected(clock: &clock)
        var answer = try RozkladDecodeTests.lessons()
        answer.lessons[5].room = "ауд. 305" // 29 March, maths
        let late = try Self.sync(answer, stored: stored, db: db, at: Fixture.utc("2027-03-29", "20:59"))
        #expect(late.today == Fixture.date("2027-03-29") && late.plan.counts[.lessons]?.changed == 1)
        let after = try Self.sync(answer, stored: stored, db: db, at: Fixture.utc("2027-03-29", "21:01"))
        #expect(after.today == Fixture.date("2027-03-30") && after.plan.isEmpty)
    }

    /// A future lesson the university cancels keeps the user's note and shows as cancelled; lessons it moves to another pair or
    /// another date keep theirs.
    @Test func cancelledAndMovedLessonsKeepTheUsersNotes() throws {
        var clock = TestClock()
        var (db, stored) = try Self.connected(clock: &clock)
        let maths = try Self.lessonID(stored, "2027-03-29", "Вища математика")
        try Self.note("взяти зошит", on: maths, in: &db)
        try Self.note("есе", on: try Self.lessonID(stored, "2027-03-29", "Філософія"), in: &db)
        try Self.note("форма", on: try Self.lessonID(stored, "2027-03-29", "Практика"), in: &db)
        var answer = try RozkladDecodeTests.lessons()
        answer.lessons[5].cancelled = true // maths on 29 March
        answer.lessons[7].date = Fixture.date("2027-03-31") // philosophy: another date
        answer.lessons[8].number = 6 // practice: another pair the same day
        answer.lessons[8].start = Fixture.time("16:30")
        answer.lessons[8].end = Fixture.time("17:50")
        let refresh = try Self.sync(answer, stored: stored, db: db, at: Fixture.utc("2027-03-25", "07:00"))
        (db, stored) = try Self.apply(refresh, to: db, clock: &clock)
        let cancelled = try #require(db.lessons.first { $0.id == maths })
        #expect(!cancelled.isDeleted && cancelled.notes == "взяти зошит")
        #expect(try Self.day(db, "2027-03-29", cancelled: true) == ["08:30 Вища математика"])
        let resolver = try #require(ScheduleResolver(database: db, timetableID: Self.timetableID, context: Self.context))
        #expect(resolver.day(Fixture.date("2027-03-31")).entries.first { $0.subject.name == "Філософія" }?.notes == "есе")
        let practice = try #require(resolver.day(Fixture.date("2027-03-29")).entries.first { $0.subject.name == "Практика" })
        #expect(practice.startTime == Fixture.time("16:30") && practice.notes == "форма")
        // The university takes the cancellation back: the lesson is held again, with its note.
        let back = try Self.sync(try RozkladDecodeTests.lessons(), stored: stored, db: db, at: Fixture.utc("2027-03-26", "07:00"), confirmed: true)
        (db, stored) = try Self.apply(back, to: db, clock: &clock)
        #expect(try Self.day(db, "2027-03-29", cancelled: true).isEmpty && db.lessons.first { $0.id == maths }?.notes == "взяти зошит")
    }

    /// Last week's cancellation is still in every answer (the range starts a week back). Once past it is frozen: it stays when
    /// nothing changes, and when the user removed it, it stays removed through the next refreshes.
    @Test func aPastCancellationTheUserRemovedStaysRemoved() throws {
        var clock = TestClock()
        var (db, stored) = try Self.connected(clock: &clock)
        #expect(try Self.day(db, "2027-03-26", cancelled: true) == ["11:40 Дискретна математика"])
        // Untouched: refreshes after the day change nothing and keep it cancelled.
        for date in ["2027-03-29", "2027-03-30"] {
            #expect(try Self.sync(try RozkladDecodeTests.lessons(), stored: stored, db: db, at: Fixture.utc(date, "07:00")).plan.isEmpty, "\(date)")
        }
        // The user removes the school's cancellation of Friday 26 March.
        let change = try #require(stored.changes?.items.first)
        let overrideID: ScheduleOverride.ID = SchoolSyncPlanner.id("change", change.externalID, source: stored.source, scope: stored.scope)
        let index = try #require(db.overrides.firstIndex { $0.id == overrideID })
        db.overrides[index] = try MutationStamper.delete(db.overrides[index], clock: &clock, now: Fixture.now)
        #expect(try Self.day(db, "2027-03-26", cancelled: true).isEmpty)
        for date in ["2027-03-29", "2027-03-30", "2027-04-01"] {
            let sync = try Self.sync(try RozkladDecodeTests.lessons(), stored: stored, db: db, at: Fixture.utc(date, "07:00"))
            #expect(sync.plan.overrides.isEmpty, "\(date)")
            (db, stored) = try Self.apply(sync, to: db, clock: &clock)
            #expect(try Self.day(db, "2027-03-26", cancelled: true).isEmpty, "\(date)")
        }
    }

    /// The year end: 30 December 2027 (Thursday) and 3 January 2028 (Monday) in one request.
    @Test func aRequestAcrossTheYearEnd() throws {
        let json = #"{"psrozklad_export":{"roz_items":[{"object":"КН-21","date":"30.12.2027","lesson_number":"1","lesson_time":"08:30-09:50","title":"Вища математика","type":"Л"},"#
            + #"{"object":"КН-21","date":"03.01.2028","lesson_number":"1","lesson_time":"08:30-09:50","title":"Вища математика","type":"Л"}],"code":"0"}}"#
        let sync = try Self.sync(try RozkladLessons(answer: RozkladDecodeTests.answer(json)), stored: nil, db: SchoolSyncPlannerTests.empty,
                                 at: Fixture.utc("2027-12-29", "08:00"))
        #expect(sync.snapshot.timetable?.lessons.map(\.weekday) == [.thursday, .monday])
        var clock = TestClock()
        let db = try Self.apply(sync, to: SchoolSyncPlannerTests.empty, clock: &clock).0
        let resolver = try #require(ScheduleResolver(database: db, timetableID: Self.timetableID, context: Self.context))
        for (date, count) in [("2027-12-30", 1), ("2027-12-31", 0), ("2028-01-03", 1), ("2028-01-10", 0), ("2026-12-31", 0)] {
            #expect(resolver.day(Fixture.date(date)).entries.count == count, "\(date)")
        }
        #expect(resolver.day(Fixture.date("2028-01-03")).entries.first?.start == Fixture.utc("2028-01-03", "06:30"))
    }

    /// 03:30 on Sunday 28 March 2027 does not exist in Kyiv (03:00 → 04:00): the lesson starts at 04:30 summer time (01:30 UTC),
    /// the calendar's rule for a skipped time; its end, 05:00, is 02:00 UTC.
    @Test func aLessonInTheSkippedHour() throws {
        let json = #"{"psrozklad_export":{"roz_items":[{"object":"КН-21","date":"28.03.2027","lesson_number":"1","lesson_time":"03:30-05:00","title":"Нічна зміна","type":"Пр"}],"code":"0"}}"#
        let sync = try Self.sync(try RozkladLessons(answer: RozkladDecodeTests.answer(json)), stored: nil, db: SchoolSyncPlannerTests.empty, at: Self.now)
        var clock = TestClock()
        let db = try Self.apply(sync, to: SchoolSyncPlannerTests.empty, clock: &clock).0
        let resolver = try #require(ScheduleResolver(database: db, timetableID: Self.timetableID, context: Self.context))
        let entry = try #require(resolver.day(Fixture.date("2027-03-28")).entries.first)
        #expect(entry.startTime == Fixture.time("03:30") && entry.start == Fixture.utc("2027-03-28", "01:30") && entry.end == Fixture.utc("2027-03-28", "02:00"))
    }

    /// A request for fewer weeks keeps what the last answer had in the weeks it did not ask for; the planner deletes nothing there.
    @Test func weeksNotAskedForKeepTheirLessons() throws {
        var full = try RozkladDecodeTests.lessons()
        var later = full.lessons[0]
        later.date = Fixture.date("2027-04-20")
        full.lessons.append(later)
        var clock = TestClock()
        var (db, stored) = try Self.apply(try Self.sync(full, stored: nil, db: SchoolSyncPlannerTests.empty, at: Self.now), to: SchoolSyncPlannerTests.empty, clock: &clock)
        // Only this week is asked; its answer lacks 20 April, which lies outside.
        let week = LocalDateRange(start: Fixture.date("2027-03-22"), end: Fixture.date("2027-03-28"))
        var answer = try RozkladDecodeTests.lessons()
        answer.lessons.removeAll { !week.contains($0.date) }
        let sync = try Self.sync(answer, stored: stored, db: db, at: Self.now, range: week)
        let kept = try Self.lessonID(sync.snapshot, "2027-04-20", "Вища математика")
        (db, stored) = try Self.apply(sync, to: db, clock: &clock)
        #expect(db.lessons.first { $0.id == kept }?.isDeleted == false)
        #expect(try Self.day(db, "2027-03-29").count == 5) // 29 March: from the last answer
        // Another group's stored snapshot never leaks in.
        let other = try Self.snapshot(answer, selection: .init(groupID: "-1022", groupName: "КН-21"), range: week, previous: stored).0
        #expect(other.timetable?.lessons.allSatisfy { week.contains($0.validity!.start) } == true)
    }

    /// A server that ignores the dates and sends a whole semester: what lies outside the asked dates is counted, not read, and
    /// shown to nobody.
    @Test func aWholeSemesterAnswerReadsOnlyTheAskedDates() throws {
        var answer = try RozkladDecodeTests.lessons()
        for date in ["2027-02-01", "2027-05-10", "2027-06-30"] {
            var lesson = answer.lessons[0]
            lesson.date = Fixture.date(date)
            answer.lessons.append(lesson)
        }
        let sync = try Self.sync(answer, stored: nil, db: SchoolSyncPlannerTests.empty, at: Self.now)
        #expect(sync.leftOut.outsideRange == 3 && sync.leftOut.unreadable == 1 && !sync.leftOut.texts.contains { $0.args == [.integer(4)] })
        #expect(sync.snapshot.timetable!.lessons.allSatisfy { Self.range.contains($0.validity!.start) })
        #expect(sync.plan.lessons.count == 11)
    }

    /// An empty answer ("nothing found") is a question while stored lessons from today on are gone (term time, or a holiday that
    /// starts within the asked weeks) and on a first connect; once nothing is stored from today on (the holidays), it writes
    /// nothing, says so, and refreshing goes on.
    @Test func emptyAnswersAndHolidays() throws {
        var clock = TestClock()
        let (db, stored) = try Self.connected(clock: &clock)
        let nothing = try RozkladLessons(answer: RozkladAnswer(body: RozkladDecodeTests.fixture("nothing-found.json")))
        #expect(throws: SchoolSyncError.suspiciousAnswer) { try Self.sync(nothing, stored: stored, db: db, at: Fixture.utc("2027-03-25", "07:00")) }
        // Half of the weeks gone (the rest still there) is asked too.
        var half = try RozkladDecodeTests.lessons()
        half.lessons.removeAll { $0.date >= Fixture.date("2027-03-29") }
        #expect(throws: SchoolSyncError.suspiciousAnswer) { try Self.sync(half, stored: stored, db: db, at: Fixture.utc("2027-03-25", "07:00")) }
        // The user applies anyway: the future lessons go, the past stays.
        let applied = try Self.sync(nothing, stored: stored, db: db, at: Fixture.utc("2027-03-25", "07:00"), confirmed: true)
        #expect(applied.plan.counts[.lessons]?.removed == 10 && !applied.noLessonsInPeriod)
        // First connect without lessons: nothing to add, say so.
        #expect(throws: SchoolSyncError.noLessons) { try Self.sync(nothing, stored: nil, db: SchoolSyncPlannerTests.empty, at: Self.now) }
        // The holidays: every stored lesson lies before today. Nothing is written, every day, until lessons come again.
        for date in ["2027-04-05", "2027-04-06", "2027-04-20"] {
            let holiday = try Self.sync(nothing, stored: stored, db: db, at: Fixture.utc(date, "07:00"))
            #expect(holiday.noLessonsInPeriod && holiday.plan.isEmpty && holiday.snapshot == stored, "\(date)")
        }
        // An answer with only last week's lessons is the same.
        var lastWeek = try RozkladDecodeTests.lessons()
        lastWeek.lessons.removeAll { $0.date > Fixture.date("2027-03-30") }
        #expect(try Self.sync(lastWeek, stored: stored, db: db, at: Fixture.utc("2027-04-05", "07:00")).noLessonsInPeriod)
        // Lessons come again after the holidays: written as usual.
        var after = try RozkladDecodeTests.lessons()
        after.lessons = [after.lessons[0]]
        after.lessons[0].date = Fixture.date("2027-04-21")
        let back = try Self.sync(after, stored: stored, db: db, at: Fixture.utc("2027-04-20", "07:00"))
        #expect(!back.noLessonsInPeriod && back.plan.counts[.lessons]?.added == 1)
        #expect(RozkladTimetable.LeftOut().texts.isEmpty && RozkladTimetable.noLessonsInPeriodKey == "rozklad.status.noLessons")
    }

    /// A group the server names differently, or no longer has: nothing is written, the user is asked. A group-list request is no
    /// lessons request.
    @Test func aRenamedOrMissingGroupIsAQuestion() throws {
        var renamed = try RozkladDecodeTests.lessons()
        renamed.object = "КН-31"
        #expect(throws: RozkladError.groupRenamed) { try Self.sync(renamed, stored: nil, db: SchoolSyncPlannerTests.empty, at: Self.now) }
        renamed.object = "кн-21" // case only: the same group
        #expect(try Self.snapshot(renamed).0.timetable?.lessons.isEmpty == false)
        let gone = #" {"psrozklad_export": { "error": { "error_message": "Об`єкт не знайдено", "errorcode": "-90"} ,  "code" : "-90"}}"#
        #expect(throws: RozkladError.groupNotFound) { try RozkladLessons(answer: RozkladDecodeTests.answer(gone)) }
        #expect(RozkladTimetable.Selection(RozkladGroup(id: "-1021", name: "КН-21", department: "Ф")) == Self.selection)
        #expect(throws: RozkladError.unreadable) {
            try RozkladTimetable.plan(stored: nil, answer: renamed, request: .groupList(Self.university), selection: Self.selection, now: Self.now,
                                      database: SchoolSyncPlannerTests.empty, timetableID: Self.timetableID)
        }
    }

    /// A request built for another group or another university than the selection and the stored snapshot is refused before
    /// anything is planned.
    @Test func aRequestForAnotherGroupOrUniversityIsRefused() throws {
        var clock = TestClock()
        let (db, stored) = try Self.connected(clock: &clock)
        let answer = try RozkladDecodeTests.lessons()
        let other = try RozkladUniversity(address: "rozklad.example")
        for request in [try RozkladRequest.lessons(Self.university, groupID: "-1022", range: Self.range),
                        try RozkladRequest.lessons(other, groupID: "-1021", range: Self.range)] {
            #expect(throws: RozkladTimetable.Misuse.requestDoesNotMatch) {
                try RozkladTimetable.plan(stored: stored, answer: answer, request: request, selection: Self.selection, now: Self.now,
                                          database: db, timetableID: Self.timetableID)
            }
        }
        // Without a stored snapshot the group is still checked.
        #expect(throws: RozkladTimetable.Misuse.requestDoesNotMatch) {
            try RozkladTimetable.plan(stored: nil, answer: answer, request: try RozkladRequest.lessons(Self.university, groupID: "-1022", range: Self.range),
                                      selection: Self.selection, now: Self.now, database: db, timetableID: Self.timetableID)
        }
        #expect(try RozkladRequest.lessons(Self.university, groupID: "-1021", range: Self.range).groupID == "-1021" && RozkladRequest.groupList(other).groupID == nil)
    }

    /// Only what `SchoolSnapshot` names leaves the decoder: the https link (since 2027-01-02), but no meeting code, no comment.
    @Test func onlyWhatTheSnapshotNamesIsKept() throws {
        let text = try Fixture.json(try Self.snapshot(try RozkladDecodeTests.lessons()).0)
        #expect(text.contains("meet.example\\/j\\/123") || text.contains("meet.example/j/123"))
        #expect(!text.contains("meet.example\\/plain") && !text.contains("meet.example/plain"))   // http is dropped
        for secret in ["Ідентифікатор", "Код", "замість", "Увага"] { #expect(!text.contains(secret), "\(secret)") }
    }

    /// End to end: the fixture's online seminar carries its https link onto the stored lesson; the http one is dropped, and no
    /// other lesson gets a link.
    @Test func theOnlineLinkReachesItsLesson() throws {
        var clock = TestClock()
        let (db, snapshot) = try Self.connected(clock: &clock)
        let philosophy = try Self.lessonID(snapshot, "2027-03-29", "Філософія"), practice = try Self.lessonID(snapshot, "2027-03-29", "Практика")
        #expect(db.lessons.first { $0.id == philosophy }?.link == "https://meet.example/j/123?pwd=invented")
        #expect(db.lessons.first { $0.id == practice }.map { $0.link == nil } == true)
        #expect(db.lessons.filter { $0.link != nil }.map(\.id) == [philosophy])
    }

    @Test func lessonKinds() {
        let kinds = ["Л": "lecture", "Лк": "lecture", "лаб.": "lab", "Лб": "lab", "Пр": "tutorial", "Пз": "tutorial", "ПрС": "tutorial", "Сем": "seminar",
                     "лекція": "lecture", "Екз": "Екз", "ІЗн": "ІЗн"]
        for (text, raw) in kinds { #expect(RozkladTimetable.lessonType(text).rawValue == raw, "\(text)") }
    }

    /// Every message the core can give has an English value and all 12 translations in the catalog (needs_review until a native
    /// speaker checks them).
    @Test func messagesAreInTheCatalog() throws {
        let catalog = try #require(try JSONSerialization.jsonObject(with: Data(RepositoryFile.text("Resources/Localizable.xcstrings").utf8)) as? [String: Any])
        let strings = try #require(catalog["strings"] as? [String: Any])
        let keys = RozkladTimetable.allL10nKeys
        #expect(Set(keys).count == keys.count && keys.count == 17)
        for key in keys {
            let entry = strings[key] as? [String: Any]
            let languages = (entry?["localizations"] as? [String: Any])?.keys.sorted() ?? []
            #expect(languages == ["cs", "de", "en", "fr", "hu", "ja", "pl", "ro", "sk", "sr", "sr-Latn", "uk", "zh-Hans"], "\(key)")
        }
    }
}

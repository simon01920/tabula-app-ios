import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC_BAKALARI §3–§4: the public page, the permanent week → weekly lessons, groups, week cycles, this and next week →
/// changes, dates without a year, the Czech school year, and the planner round trip. Fixtures: an invented class 2.A of an invented
/// "Gymnázium Vzorové" (Tests/Fixtures/bakalari); this week is 11.–15. 1. 2027 (calendar week 2, "S"), next week 18.–22. 1. ("L").
@Suite("Bakaláři timetable")
struct BakalariTimetableTests {
    static let today = Fixture.date("2027-01-11")
    static let school = try! BakalariSchool(address: "https://bakalari.gymnazium-vzorove.example/")
    static let context = CalendarContext(timeZone: Fixture.zone("Europe/Prague"), firstWeekday: .monday)
    static let a1 = BakalariTimetable.Selection(classID: "ZB", className: "2.A", groups: ["A1|A2": "A1"])

    static func text(_ name: String) throws -> String {
        try RepositoryFile.text("Packages/TimetableCore/Tests/Fixtures/bakalari/\(name)")
    }

    static func page(_ name: String, _ kind: BakalariWeekKind?, today: LocalDate = today) throws -> BakalariPage {
        try BakalariPage(answer: Data(text(name).utf8), kind: kind, today: today)
    }

    static func permanent() throws -> BakalariTimetable { try BakalariTimetable(permanent: page("permanent.html", .permanent)) }
    static func dated(today: LocalDate = today) throws -> [BakalariPage] {
        [try page("actual.html", .actual, today: today), try page("next.html", .next, today: today)]
    }

    /// A page with the days of `source` moved to the week starting `monday`.
    static func moved(_ source: BakalariPage, to monday: LocalDate) -> BakalariPage {
        var page = source
        for index in page.week!.days.indices { page.week!.days[index].date = monday.adding(days: page.week!.days[index].weekday.rawValue - 1) }
        return page
    }

    static func describe(_ change: SchoolChange) -> String {
        "\(change.date) \(change.kind.rawValue) \(change.lessonID ?? "-") s:\(change.subjectID ?? "-") t:\(change.teacher ?? "-") "
            + "r:\(change.room ?? "-") p:\(change.periodID ?? "-") n:\(change.note ?? "-")"
    }

    // MARK: Page

    @Test func classListViewsAndSignIn() throws {
        let list = try Self.page("class-list.html", nil)
        #expect(list.classes.map(\.name) == ["1.A", "2.A", "2.B", "10.A"] && list.classes.map(\.id) == ["ZA", "ZB", "ZC", "ZD"])
        #expect(list.selectedClassID == nil && list.week == nil)
        #expect(list.offeredWeeks == [.permanent, .actual, .next])
        let permanent = try Self.page("permanent.html", .permanent)
        #expect(permanent.selectedClassName == "2.A" && permanent.classID(named: "2.B") == "ZC")
        // A school that hides its timetable answers with its sign-in page.
        #expect(throws: BakalariError.signInRequired) { try Self.page("sign-in.html", nil) }
        #expect(throws: BakalariError.signInRequired) { try Self.page("sign-in.html", .permanent) }
        for field in ["<input TYPE='password'>", "<input type = password name=p>", "<input\ntype=\"PASSWORD\">"] {
            #expect(throws: BakalariError.signInRequired, "\(field)") { try BakalariPage(answer: Data(field.utf8), today: Self.today) }
        }
        #expect(!BakalariPage.hasPasswordField("type=\"text\" password type= passwor"))
        // A class page that marks no class cannot be tied to the asked one; option values that could steer a path are dropped.
        #expect(throws: BakalariError.unreadable) { try Self.page("class-list.html", .permanent) }
        let values = try Self.text("class-list.html").replacingOccurrences(of: "value=\"ZA\"", with: "value=\"..\"")
            .replacingOccurrences(of: "value=\"ZC\"", with: "value=\"&#47;x\"").replacingOccurrences(of: "value=\"ZD\"", with: "value=\"%2e%2e\"")
        #expect(try BakalariPage(answer: Data(values.utf8), today: Self.today).classes.map(\.id) == ["ZB"])
    }

    @Test func permanentWeekPeriodsDaysAndLessons() throws {
        let week = try #require(try Self.page("permanent.html", .permanent).week)
        // Period 7 (13:10) overlaps period 6 (12:45–13:30): not a bell period; its lessons keep their own times.
        #expect(week.periods.map(\.caption) == ["0", "1", "2", "3", "4", "5", "6", "8"])
        #expect(week.periods.first?.start == Fixture.time("07:10") && week.periods.last?.end == Fixture.time("14:50"))
        #expect(week.days.map(\.weekday) == [.monday, .tuesday, .wednesday, .thursday, .friday])
        #expect(week.days.allSatisfy { $0.date == nil && $0.offName == nil } && week.unreadable == 0)
        let monday = week.days[0].atoms
        #expect(monday.count == 6)
        let czech = try #require(monday.first)
        #expect(czech.subject == "Český jazyk a literatura" && czech.subjectShort == "Čj" && czech.teacher == "Mgr. Jana Vzorová")
        #expect(czech.room == "U12" && czech.groups.isEmpty && czech.cycles.isEmpty && !czech.cancelled)
        #expect(monday.filter { $0.subject == "Anglický jazyk" }.map(\.groups) == [["A1"], ["A2"]])
        #expect(monday.filter { !$0.cycles.isEmpty }.map(\.cycles) == [["L"], ["S"]])
    }

    @Test func groupsAndWeeklyLessons() throws {
        let timetable = try Self.permanent()
        #expect(timetable.divisions == [.init(key: "A1|A2", groups: ["A1", "A2"], subjects: ["Anglický jazyk"])])
        #expect(timetable.cycleLabels == ["L", "S"])
        let (snapshot, leftOut) = try timetable.snapshot(school: Self.school, selection: Self.a1, today: Self.today)
        #expect(leftOut.total == 0)
        #expect(snapshot.source == "bakalari" && snapshot.scope == "bakalari.gymnazium-vzorove.example/|classID:ZB" && snapshot.name == "2.A")
        #expect(snapshot.changes == nil)
        let tt = try #require(snapshot.timetable)
        #expect(tt.days == Weekday.workweek && tt.periods.map(\.externalID) == ["0", "1", "2", "3", "4", "5", "6", "8"])
        #expect(tt.lessons.count == 15)
        let lessons = Dictionary(uniqueKeysWithValues: tt.lessons.map { ($0.externalID, $0) })
        // Group A1 only; a lesson in both cycles is every week; a double lesson spans two periods; a lesson in an overlapping
        // period keeps its times.
        #expect(lessons["Anglický jazyk|A1|1|3|*"]?.teacher == "Mgr. Petr Ukázka" && lessons.keys.allSatisfy { !$0.contains("A2") })
        #expect(lessons["Fyzika||1|4|1"]?.cycleWeeks == [1] && lessons["Chemie||1|4|2"]?.cycleWeeks == [2])
        #expect(lessons["Seminář||3|8|*"]?.cycleWeeks == nil && lessons["Fyzika||5|1|*"] != nil)
        #expect(lessons["Dějepis||2|2|*"]?.span == 2 && lessons["Dějepis||2|2|*"]?.periodID == "2")
        let pe = try #require(lessons["Tělesná výchova||2|t790-835|*"])
        #expect(pe.periodID == nil && pe.start == Fixture.time("13:10") && pe.end == Fixture.time("13:55"))
        #expect(tt.weekCycle?.length == 2 && tt.weekCycle?.labels == ["L", "S"])
        #expect(Set(snapshot.subjects.map(\.externalID)) == Set(tt.lessons.map(\.subjectID)))
        #expect(snapshot.subjects.first { $0.name == "Matematika" }?.shortName == "M")
        // Group A2; a split not named is none of its groups; a group that is gone is asked again.
        let a2 = BakalariTimetable.Selection(classID: "ZB", className: "2.A", groups: ["A1|A2": "A2"])
        let other = try timetable.snapshot(school: Self.school, selection: a2, today: Self.today).0.timetable!.lessons
        #expect(other.first { $0.externalID == "Anglický jazyk|A2|1|3|*" }?.room == "U14")
        let none = try timetable.snapshot(school: Self.school, selection: .init(classID: "ZB", className: "2.A"), today: Self.today)
        #expect(none.0.timetable?.lessons.count == 12)
        #expect(throws: BakalariError.groupsChanged) { try timetable.check(.init(classID: "ZB", className: "2.A", groups: ["A1|A2": "A3"])) }
        #expect(throws: BakalariError.groupsChanged) { try timetable.check(.init(classID: "ZB", className: "2.A", groups: ["A1|A2|A3": "A1"])) }
        // The page shows another class: look it up again by name.
        #expect(throws: BakalariError.classNotFound) {
            try timetable.snapshot(school: Self.school, selection: .init(classID: "ZC", className: "2.B"), today: Self.today)
        }
    }

    // MARK: Week cycle

    @Test func weekCycleFoundInThisAndNextWeek() throws {
        let timetable = try Self.permanent()
        #expect(timetable.needsWeekCycle(Self.a1))
        let found = timetable.detectWeek(try Self.dated(), selection: Self.a1)
        #expect(found == .found(.init(date: Self.today, week: 2)))
        // Without cycle lessons there is nothing to find; without dated weeks it is unclear.
        #expect(timetable.detectWeek([], selection: Self.a1) == .unclear)
        var plain = try Self.page("permanent.html", .permanent)
        for day in plain.week!.days.indices { plain.week!.days[day].atoms.removeAll { !$0.cycles.isEmpty && $0.cycles.count < 2 } }
        let weekly = try BakalariTimetable(permanent: plain)
        let dated = try Self.dated()
        #expect(!weekly.needsWeekCycle(Self.a1) && weekly.detectWeek(dated, selection: Self.a1) == .notNeeded)
        #expect(try weekly.snapshot(school: Self.school, selection: Self.a1, today: Self.today).0.timetable?.weekCycle == nil)
    }

    /// A school going by odd/even calendar weeks: ISO week 53 of 2026 and week 1 of 2027 are both odd ("L").
    @Test func oddEvenCalendarWeeksAcrossWeek53() throws {
        let timetable = try Self.permanent()
        let lWeek = try Self.page("next.html", .next)
        let dated = [Self.moved(lWeek, to: Fixture.date("2026-12-28")), Self.moved(lWeek, to: Fixture.date("2027-01-04"))]
        guard case .found(let anchor) = timetable.detectWeek(dated, selection: Self.a1) else { Issue.record("not found"); return }
        #expect(anchor.isoWeekParityOffset == 0)
        var selection = Self.a1
        selection.weekAnchor = anchor
        let cycle = try #require(try timetable.snapshot(school: Self.school, selection: selection, today: Self.today).0.timetable?.weekCycle)
        let resolver = RotationResolver(scheme: .weekCycle(WeekCycle(length: 2, anchor: cycle.anchor)), firstWeekday: .monday)
        #expect(["2026-12-28", "2027-01-04", "2027-01-18"].map { resolver.cycleWeek(on: Fixture.date($0)) } == [1, 1, 1])
        #expect(resolver.cycleWeek(on: Self.today) == 2)
    }

    /// The school restarts its count: the found week moves the lessons from today on (new IDs), never the cycle.
    @Test func aRestartedCountBecomesAShift() throws {
        let timetable = try Self.permanent()
        var selection = Self.a1
        selection.weekAnchor = .init(date: Self.today, week: 2)
        let swapped = [Self.moved(try Self.page("next.html", .next), to: Self.today),
                       Self.moved(try Self.page("actual.html", .actual), to: Fixture.date("2027-01-18"))]
        let refreshed = timetable.refreshed(selection, dated: swapped)
        #expect(refreshed.weekAnchor == selection.weekAnchor && refreshed.weekShift == 1)
        #expect(timetable.refreshed(selection, dated: try Self.dated()) == selection)
        let tt = try #require(try timetable.snapshot(school: Self.school, selection: refreshed, today: Self.today).0.timetable)
        #expect(tt.lessons.first { $0.subjectID == "Fyzika" && $0.weekday == .monday }?.externalID == "Fyzika||1|4|2")
        #expect(tt.weekCycle?.labels == ["S", "L"] && tt.weekCycle?.anchorWeek == 2)
        var fresh = Self.a1
        fresh = timetable.refreshed(fresh, dated: try Self.dated())
        #expect(fresh.weekAnchor == .init(date: Self.today, week: 2) && fresh.weekShift == nil)
    }

    // MARK: Changes

    @Test func changesOfThisAndNextWeek() throws {
        let timetable = try Self.permanent()
        var selection = Self.a1
        selection.weekAnchor = .init(date: Self.today, week: 2)
        let (snapshot, leftOut) = try timetable.snapshot(school: Self.school, selection: selection, dated: try Self.dated(), today: Self.today)
        #expect(leftOut.total == 0)
        let changes = try #require(snapshot.changes)
        #expect(changes.items.map(Self.describe) == [
            "2027-01-11 modify Matematika||1|2|* s:- t:Mgr. Jana Vzorová r:- p:- n:-", // substitution
            "2027-01-12 modify Matematika||2|1|* s:- t:- r:U14 p:- n:-", // another room
            "2027-01-12 cancel Dějepis||2|2|* s:- t:- r:- p:- n:-", // cancelled
            "2027-01-13 cancel Český jazyk a literatura||3|1|* s:- t:- r:- p:- n:-", // moved: from period 1 …
            "2027-01-13 add - s:Český jazyk a literatura t:Mgr. Jana Vzorová r:U12 p:5 n:-", // … to period 5
            "2027-01-15 cancelDay - s:- t:- r:- p:- n:ředitelské volno", // a day off the school names
            "2027-01-20 add - s:Exkurze t:PaedDr. Karel Testovací r:- p:6 n:-", // an extra lesson next week
        ])
        #expect(changes.range == LocalDateRange(start: Self.today, end: Fixture.date("2027-01-22")))
        #expect(changes.dates == Set((0..<12).map { Self.today.adding(days: $0) }.filter { $0.weekday.rawValue <= 5 }))
        #expect(snapshot.subjects.contains { $0.externalID == "Exkurze" && $0.shortName == "Exk" })
        // The weekly lessons do not depend on the dated weeks: IDs are stable across weeks.
        #expect(snapshot.timetable == (try timetable.snapshot(school: Self.school, selection: selection, today: Self.today)).0.timetable)
        // Days before today are not read.
        let wednesday = Fixture.date("2027-01-13")
        let later = try timetable.snapshot(school: Self.school, selection: selection, dated: try Self.dated(), today: wednesday).0.changes
        #expect(later?.items.allSatisfy { $0.date >= wednesday } == true && later?.range.map(\.start) == wednesday)
        // Pages of another class are refused.
        var other = try Self.page("actual.html", .actual)
        other.selectedClassID = "ZC"
        #expect(throws: BakalariError.classNotFound) {
            try timetable.snapshot(school: Self.school, selection: selection, dated: [other], today: Self.today)
        }
        #expect(throws: BakalariError.unreadable) {
            try timetable.snapshot(school: Self.school, selection: selection, dated: [try Self.page("permanent.html", .permanent)], today: Self.today)
        }
    }

    // MARK: Dates, holidays, school year

    @Test func datesWithoutAYearAndWeekBoundaries() throws {
        let cases: [(String, String, String?)] = [
            ("28.12.", "2026-12-31", "2026-12-28"), ("1.1.", "2026-12-31", "2027-01-01"), ("4.1.", "2027-01-07", "2027-01-04"),
            ("31.12.", "2027-01-03", "2026-12-31"), ("11.1.", "2027-01-17", "2027-01-11"), ("18.1.", "2027-01-24", "2027-01-18"),
            ("29.2.", "2028-02-27", "2028-02-29"), ("29.2.", "2027-02-27", nil), ("15.3.", "2027-01-05", nil), ("1.13.", "2027-01-05", nil),
            ("x.1.", "2027-01-05", nil), ("", "2027-01-05", nil), ("4.1.2027", "2027-01-05", "2027-01-04"), ("4.1.2031", "2027-01-05", nil),
        ]
        for (text, near, expected) in cases {
            #expect(BakalariWeek.date(text, near: Fixture.date(near)) == expected.map(Fixture.date), "\(text) near \(near)")
        }
        #expect(BakalariWeek.time("8:00") == Fixture.time("08:00") && BakalariWeek.time("08:05:00") == Fixture.time("08:05"))
        for bad in ["", "8", "24:00", "8:60", "08:00:00:00", "٨:٠٠", "+8:00", "008:00"] { #expect(BakalariWeek.time(bad) == nil, "\(bad)") }
        // Actual and Next asked on a Sunday still land on their weeks.
        let sunday = Fixture.date("2027-01-17")
        #expect(try Self.dated(today: sunday).map { $0.week!.days[0].date } == [Self.today, Fixture.date("2027-01-18")])
        // A day name that does not match its date is not the asked week.
        let wrong = try Self.text("actual.html").replacingOccurrences(of: "\"DayAbbrev\":\"po\",\"Date\":\"11.1.\"", with: "\"DayAbbrev\":\"po\",\"Date\":\"12.1.\"")
        #expect(throws: BakalariError.unreadable) { try BakalariPage(answer: Data(wrong.utf8), kind: .actual, today: Self.today) }
        // Asked a month later, the page's dates are not this week.
        #expect(throws: BakalariError.unreadable) { try Self.page("actual.html", .actual, today: Fixture.date("2027-02-15")) }
    }

    /// The Christmas holidays (23 Dec – 2 Jan in 2026/27): the permanent page may be empty, which must never delete lessons; a
    /// dated week across New Year cancels its days with the school's name for them.
    @Test func christmasHolidaysAcrossNewYear() throws {
        #expect(throws: BakalariError.empty) { try BakalariTimetable(permanent: Self.page("holiday-permanent.html", .permanent)) }
        var holiday = try Self.text("holiday-permanent.html")
        for (abbrev, date) in zip(["po", "út", "st", "čt", "pá"], ["28.12.", "29.12.", "30.12.", "31.12.", "1.1."]) {
            holiday = holiday.replacingOccurrences(of: "\"DayAbbrev\":\"\(abbrev)\",\"Date\":\"\"", with: "\"DayAbbrev\":\"\(abbrev)\",\"Date\":\"\(date)\"")
        }
        let monday = Fixture.date("2026-12-28")
        let page = try BakalariPage(answer: Data(holiday.utf8), kind: .actual, today: monday)
        #expect(page.week?.days.compactMap(\.date) == (0..<5).map { monday.adding(days: $0) })
        let (snapshot, _) = try Self.permanent().snapshot(school: Self.school, selection: Self.a1, dated: [page], today: monday)
        #expect(snapshot.timetable?.lessons.count == 15)
        #expect(snapshot.changes?.items.map { "\($0.date) \($0.kind.rawValue) \($0.note ?? "")" }
            == (0..<5).map { "\(monday.adding(days: $0)) cancelDay vánoční prázdniny" })
    }

    // MARK: Into the database

    /// Connect, a refresh with a changed room and a removed lesson, the student's note kept, and a second identical refresh that
    /// changes nothing. Also: lessons keep local time across the switch to summer time (28 March 2027) and the cycle goes on.
    @Test func plannerRoundTrip() throws {
        let timetable = try Self.permanent()
        var selection = Self.a1
        selection.weekAnchor = .init(date: Self.today, week: 2)
        let first = try timetable.snapshot(school: Self.school, selection: selection, dated: try Self.dated(), today: Self.today).0
        let id = SchoolSyncPlanner.timetableID(source: first.source, scope: first.scope)
        var clock = TestClock()
        let connect = try SchoolSyncPlanner.plan(previous: nil, current: first, database: SchoolSyncPlannerTests.empty, timetableID: id, today: Self.today)
        var db = try SchoolSyncPlannerTests.apply(connect, to: SchoolSyncPlannerTests.empty, clock: &clock)
        #expect(db.validate().filter { $0.severity == .error }.isEmpty)
        var resolver = try #require(ScheduleResolver(database: db, timetableID: id, context: Self.context))
        func names(_ date: String, cancelled: Bool = false) -> [String] {
            resolver.day(Fixture.date(date)).entries.filter { ($0.status == .cancelled) == cancelled }.map { "\($0.startTime) \($0.subject.name)" }
        }
        #expect(names("2027-01-11") == ["08:00 Český jazyk a literatura", "08:55 Matematika", "10:00 Anglický jazyk", "10:55 Chemie"])
        #expect(names("2027-01-12", cancelled: true) == ["08:55 Dějepis"])
        #expect(resolver.day(Fixture.date("2027-01-12")).entries.first { $0.subject.name == "Matematika" }?.room == "U14")
        #expect(names("2027-01-13") == ["08:55 Anglický jazyk", "11:50 Český jazyk a literatura", "14:05 Seminář"])
        #expect(names("2027-01-15").isEmpty)
        #expect(names("2027-01-18").contains("10:55 Fyzika") && !names("2027-01-18").contains("10:55 Chemie"))
        // Summer time starts on Sunday 28 March: 10:55 stays 10:55 local, and the cycle goes on (22nd: S, 29th: L).
        let before = try #require(resolver.day(Fixture.date("2027-03-22")).entries.first { $0.startTime == Fixture.time("10:55") })
        let after = try #require(resolver.day(Fixture.date("2027-03-29")).entries.first { $0.startTime == Fixture.time("10:55") })
        #expect(before.subject.name == "Chemie" && before.start == Fixture.utc("2027-03-22", "09:55"))
        #expect(after.subject.name == "Fyzika" && after.start == Fixture.utc("2027-03-29", "08:55"))
        // The student writes a note on Monday's Czech lesson.
        let czechID: Lesson.ID = SchoolSyncPlanner.id("lesson", "Český jazyk a literatura||1|1|*", source: first.source, scope: first.scope)
        let noted = try #require(db.lessons.firstIndex { $0.id == czechID })
        db.lessons[noted].notes = "přinést sešit"
        // A day later the school moves Monday's Czech lesson to another room and drops Thursday's Czech lesson (every view shows it).
        let tuesday = Fixture.date("2027-01-12")
        func changed(_ page: BakalariPage) -> BakalariPage {
            var page = page
            page.week!.days[0].atoms[0].room = "U15"
            page.week!.days[3].atoms.removeAll { $0.subject == "Český jazyk a literatura" }
            return page
        }
        let second = try BakalariTimetable(permanent: changed(Self.page("permanent.html", .permanent)))
            .snapshot(school: Self.school, selection: selection, dated: try Self.dated(today: tuesday).map(changed), today: tuesday).0
        let previous = first.keepingUnread(from: nil)
        let refresh = try SchoolSyncPlanner.plan(previous: previous, current: second, database: db, timetableID: id, today: tuesday)
        db = try SchoolSyncPlannerTests.apply(refresh, to: db, clock: &clock)
        #expect(db.validate().filter { $0.severity == .error }.isEmpty)
        let czech = try #require(db.lessons.first { $0.id == czechID })
        #expect(czech.room == "U15" && czech.notes == "přinést sešit" && !czech.isDeleted)
        resolver = try #require(ScheduleResolver(database: db, timetableID: id, context: Self.context))
        #expect(names("2027-01-14") == ["08:00 Matematika"] && names("2027-01-21") == ["08:00 Matematika"])
        #expect(resolver.day(Fixture.date("2027-01-18")).entries.first { $0.subject.name == "Český jazyk a literatura" }?.room == "U15")
        // The same answer again changes nothing.
        let stored = second.keepingUnread(from: previous)
        #expect(try SchoolSyncPlanner.plan(previous: stored, current: second, database: db, timetableID: id, today: tuesday).isEmpty)
        // A permanent page with only Monday left: the planner refuses it (the user confirms first); nothing is deleted.
        var partial = try Self.page("permanent.html", .permanent)
        for day in 1..<5 { partial.week!.days[day].atoms = [] }
        let thin = try BakalariTimetable(permanent: partial).snapshot(school: Self.school, selection: selection, today: tuesday).0
        #expect(throws: SchoolSyncError.suspiciousAnswer) {
            try SchoolSyncPlanner.plan(previous: stored, current: thin, database: db, timetableID: id, today: tuesday)
        }
    }

    /// A refresh in which a day of this week comes back without lessons and without a name: that day was not read, so its
    /// earlier changes stay in the stored snapshot.
    @Test func anUnreadDayKeepsItsChanges() throws {
        let timetable = try Self.permanent()
        var selection = Self.a1
        selection.weekAnchor = .init(date: Self.today, week: 2)
        let first = try timetable.snapshot(school: Self.school, selection: selection, dated: try Self.dated(), today: Self.today).0
        var dated = try Self.dated()
        dated[0].week!.days[1].atoms = []
        let second = try timetable.snapshot(school: Self.school, selection: selection, dated: dated, today: Self.today).0
        let tuesday = Fixture.date("2027-01-12")
        #expect(second.changes?.dates?.contains(tuesday) == false && second.changes?.items.contains { $0.date == tuesday } == false)
        let stored = second.keepingUnread(from: first)
        #expect(stored.changes?.items.filter { $0.date == tuesday } == first.changes?.items.filter { $0.date == tuesday })
        #expect(stored.changes?.items.filter { $0.date == tuesday }.count == 2)
    }

    /// Stored numbers are checked on load and taken modulo the cycle: no value traps or moves the cycle wrongly.
    @Test func storedSelectionNumbersAreSafe() throws {
        let timetable = try Self.permanent()
        let json = #"{"classID":"ZB","className":"2.A","groups":{"A1|A2":"A1"},"weekShift":9223372036854775807,"#
            + #""weekAnchor":{"date":"2027-01-11","week":-9223372036854775808,"isoWeekParityOffset":9223372036854775807}}"#
        let loaded = try JSONDecoder().decode(BakalariTimetable.Selection.self, from: Data(json.utf8))
        #expect(loaded.weekShift == nil)
        var huge = loaded
        huge.weekShift = .min
        let (snapshot, _) = try timetable.snapshot(school: Self.school, selection: huge, dated: try Self.dated(), today: Self.today)
        var plain = loaded
        plain.weekShift = 0
        plain.weekAnchor?.isoWeekParityOffset = 1
        #expect(snapshot == (try timetable.snapshot(school: Self.school, selection: plain, dated: try Self.dated(), today: Self.today)).0)
        #expect(timetable.refreshed(huge, dated: try Self.dated()).weekShift.map { (-6...6).contains($0) } ?? true)
    }

    /// S15: only what `SchoolSnapshot` names is kept (no notices, themes, homework or absence fields of the page).
    @Test func onlyWhatTheSnapshotNamesIsKept() throws {
        var text = try Self.text("permanent.html")
        for field in ["Notice", "Theme", "AtomAbsenceText", "IdentCode", "SubjectColor"] {
            text = text.replacingOccurrences(of: "\"\(field)\":\"", with: "\"\(field)\":\"CANARY-")
        }
        text = text.replacingOccurrences(of: "\"Homeworks\":null", with: "\"Homeworks\":[\"CANARY-homework\"]")
        let timetable = try BakalariTimetable(permanent: BakalariPage(answer: Data(text.utf8), kind: .permanent, today: Self.today))
        let (snapshot, _) = try timetable.snapshot(school: Self.school, selection: Self.a1, dated: try Self.dated(), today: Self.today)
        let encoded = String(decoding: try TabulaJSON.makeEncoder().encode(snapshot), as: UTF8.self)
        #expect(!encoded.contains("CANARY") && encoded.contains("Mgr. Jana Vzorov"))
        #expect(!"\(timetable)".contains("CANARY"))
    }
}

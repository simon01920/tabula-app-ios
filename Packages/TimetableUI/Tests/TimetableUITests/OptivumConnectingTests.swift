import Foundation
import Testing
import TimetableCore
@testable import TimetableUI

// SCHOOL_SYNC_OPTIVUM §4, §4a, §5a: the transport rules, the connect steps, the refresh (class by name, group questions) and the
// connection's state, with the invented plan of `OptivumFixtureWire` ("Liceum Przykładowe", `plan.example`). No network, no clock.

private let now = ISO8601DateFormatter().date(from: "2027-01-11T07:00:00Z")!
private let school = try! OptivumSchool(address: OptivumFixtureWire.address)
/// The pupil's answers for 2A: English group 1, PE group 2, religion, not the PE group across classes.
private let answers = ["j.angielski": "1/2", "wf": "2/2", "religia": "r", "wf dz.": ""]

/// Answers with `respond` and records every request.
private final class FakeWire: OptivumWire, @unchecked Sendable {
    private let lock = NSLock()
    private var log: [OptivumRequest] = []
    private let respond: @Sendable (OptivumRequest) async throws -> OptivumReply

    init(_ respond: @escaping @Sendable (OptivumRequest) async throws -> OptivumReply) { self.respond = respond }

    var requests: [OptivumRequest] { lock.withLock { log } }

    func send(_ request: OptivumRequest) async throws -> OptivumReply {
        lock.withLock { log.append(request) }
        try Task.checkCancellation()
        return try await respond(request)
    }
}

private func fixture(_ mode: OptivumFixtureWire.Mode = .published) -> OptivumFixtureWire { OptivumFixtureWire(mode: mode, delay: .zero) }

/// The fixture, with the class list replaced by `list` (links to the fixture's class pages).
private func listing(_ list: [(String, Int)], mode: OptivumFixtureWire.Mode = .published) -> FakeWire {
    FakeWire { request in
        guard request.url.lastPathComponent == "lista.html" else { return try await fixture(mode).send(request) }
        return OptivumFixtureWire.html(OptivumFixtureWire.head("Lista") + list.map { "<a href=\"plany/o\($0.1).html\">\($0.0)</a>" }.joined())
    }
}

/// Address → class 2A → the pupil's answers → preview.
private func connecting(_ wire: any OptivumWire = fixture()) async throws -> OptivumConnecting {
    var steps = OptivumConnecting(wire: wire)
    steps.address = "plan.example/plan/index.html"
    try await steps.openAddress()
    let entry = try #require(steps.classes.first { $0.name == OptivumFixtureWire.className })
    try await steps.chooseClass(entry)
    let divisions = try #require(steps.timetable?.divisions)
    for division in divisions { steps.setGroup(answers[division.key], in: division) }
    steps.confirmGroups()
    return steps
}

private func connection(_ steps: OptivumConnecting) throws -> OptivumConnection {
    let preview = try steps.preview()
    return OptivumConnection(school: school, selection: try #require(steps.selection), previous: preview.snapshot, plan: preview.plan, at: now)
}

@Suite("Optivum app layer")
struct OptivumConnectingTests {
    // MARK: Transport

    @Test func redirectsStayInThePlanFolderAndAtMostTwice() async throws {
        let request = OptivumRequest.list(school)
        let list = OptivumFixtureWire.html(OptivumFixtureWire.head("L") + "<a href=\"plany/o3.html\">2A</a>")
        let hop = FakeWire { $0.url.path.hasSuffix("/plan/new/lista.html") ? list : OptivumReply(status: 302, location: "new/lista.html") }
        #expect(try OptivumClassList(answer: try await OptivumClient.send(request, wire: hop)).classes.map(\.name) == ["2A"])
        #expect(hop.requests.count == 2 && hop.requests[1].headers == request.headers)
        let loop = FakeWire { _ in OptivumReply(status: 302, location: "lista.html") }
        await #expect(throws: OptivumError.unreadable) { try await OptivumClient.send(request, wire: loop) }
        #expect(loop.requests.count == 3)
        for target in ["https://other.example/plan/lista.html", "/lista.html", "http://plan.example/plan/lista.html", "../x/lista.html"] {
            let away = FakeWire { _ in OptivumReply(status: 301, location: target) }
            await #expect(throws: OptivumError.moved, "\(target)") { try await OptivumClient.send(request, wire: away) }
            #expect(away.requests.count == 1, "\(target)")
        }
    }

    @Test func transportFailuresAreOptivumErrors() async throws {
        let request = OptivumRequest.list(school)
        let cases: [(any Error, OptivumError)] = [(URLError(.serverCertificateUntrusted), .certificate), (URLError(.timedOut), .unreachable),
                                                  (URLError(.dataLengthExceedsMaximum), .tooLarge), (LocalAddressRefused(), .invalidAddress)]
        for (thrown, expected) in cases {
            await #expect(throws: expected) { try await OptivumClient.send(request, wire: FakeWire { _ in throw thrown }) }
        }
        let huge = FakeWire { _ in OptivumReply(status: 200, body: Data(count: request.maxBytes + 1)) }
        await #expect(throws: OptivumError.tooLarge) { try await OptivumClient.send(request, wire: huge) }
        for (status, expected) in [(403, OptivumError.refused), (404, .notPublished), (503, .unreachable)] {
            await #expect(throws: expected) { try await OptivumClient.send(request, wire: FakeWire { _ in OptivumReply(status: status) }) }
        }
        await #expect(throws: CancellationError.self) { try await OptivumClient.send(request, wire: FakeWire { _ in throw URLError(.cancelled) }) }
    }

    // MARK: Connect

    @Test func addressClassGroupsAndPreview() async throws {
        var steps = OptivumConnecting(wire: fixture())
        steps.address = "https://plan.example/plan/plany/o6.html"   // a page address is cut to the plan's folder
        try await steps.openAddress()
        #expect(steps.step == .chooseClass && steps.school == school && steps.classes.count == 7)
        steps.classSearch = "4ta"
        #expect(steps.shownClasses.map(\.name) == ["4A 4TA"])
        try await steps.chooseClass(try #require(steps.classes.first { $0.name == "2A" }))
        #expect(steps.step == .chooseGroups)
        let divisions = try #require(steps.timetable?.divisions)
        #expect(divisions.map(\.key) == ["j.angielski", "religia", "wf", "wf dz."])
        // Every divided subject needs an answer; "" (none of them) is one.
        #expect(!steps.hasAllGroups)
        for division in divisions { steps.setGroup(answers[division.key], in: division) }
        steps.setGroup("9/9", in: divisions[0])   // not a group of the subject: no answer
        #expect(!steps.hasAllGroups)
        steps.setGroup("1/2", in: divisions[0])
        #expect(steps.hasAllGroups)
        steps.confirmGroups()
        #expect(steps.step == .preview)
        let preview = try steps.preview()
        #expect(preview.lessonsPerDay.map(\.day) == [.monday, .tuesday, .wednesday, .thursday, .friday])
        #expect(preview.lessonsPerDay.first?.count == 6)   // English and PE of the other groups left out
        #expect(preview.leftOut.sharedPeriod == 2 && preview.leftOut.unplaced == 0)   // religion beside ethics
        #expect(preview.plan.validityText == "11.01.2027 r." && preview.plan.generated == LocalDate(year: 2027, month: 1, day: 8))
        #expect(preview.snapshot.source == OptivumConnection.source && preview.snapshot.name == "2A")
    }

    @Test func addressesThatAreNotThisWay() async throws {
        let wire = FakeWire { try await fixture().send($0) }
        var steps = OptivumConnecting(wire: wire)
        steps.address = "https://demo-school.edupage.org/timetable/"
        try await steps.openAddress()
        #expect(steps.step == .eduPage && steps.eduPageHost == "demo-school.edupage.org" && wire.requests.isEmpty)
        // Whatever the scheme: an EduPage host is never "not secure" here.
        for typed in ["http://Other-School.EduPage.org/", " other-school.edupage.org "] {
            var plain = OptivumConnecting(wire: wire)
            plain.address = typed
            try await plain.openAddress()
            #expect(plain.step == .eduPage && plain.eduPageHost == "other-school.edupage.org" && plain.error == nil, "\(typed)")
        }
        #expect(wire.requests.isEmpty)
        for (address, expected) in [("http://plan.example/plan/", OptivumError.notSecure), ("https://192.168.1.5/plan/", .invalidAddress)] {
            steps.address = address
            try await steps.openAddress()
            #expect(steps.error == expected, "\(address)")
        }
        #expect(steps.step == .problem(.notSecure) && wire.requests.isEmpty)   // invalidAddress is an alert, not a page
        var website = OptivumConnecting(wire: fixture(.notOptivum))
        website.address = "plan.example"
        try await website.openAddress()
        #expect(website.step == .problem(.notOptivum))
        var offline = OptivumConnecting(wire: fixture(.offline))
        offline.address = "plan.example/plan"
        try await offline.openAddress()
        #expect(offline.step == .address && offline.error == .unreachable)
    }

    /// No `lista.html` (404), but the start page carries the list: read from there. A start page that is not Optivum's keeps
    /// the answer "no plan here".
    @Test func theStartPageCarriesTheListWhenThereIsNoListPage() async throws {
        let wire = FakeWire { request in
            switch request.url.lastPathComponent {
            case "lista.html": return OptivumReply(status: 404)
            case "index.html": return OptivumFixtureWire.html(OptivumFixtureWire.head("Plan") + "<select name=\"oddzialy\"><option value=\"3\">2A</option></select>")
            default: return try await fixture().send(request)
            }
        }
        var steps = OptivumConnecting(wire: wire)
        steps.address = "plan.example/plan/"
        try await steps.openAddress()
        #expect(steps.classes == [.init(name: "2A", number: 3)] && wire.requests.map(\.url.lastPathComponent) == ["lista.html", "index.html"])
        let bare = FakeWire { $0.url.lastPathComponent == "lista.html" ? OptivumReply(status: 404) : OptivumFixtureWire.html("<html>Szkoła</html>") }
        var none = OptivumConnecting(wire: bare)
        none.address = "plan.example/plan/"
        try await none.openAddress()
        #expect(none.step == .problem(.notPublished))
    }

    /// Choose Groups: the class is looked up by name again and the answers still valid stay.
    @Test func chooseGroupsKeepsTheAnswersThatStillFit() async throws {
        var steps = OptivumConnecting(wire: fixture(), school: school, selection: .init(className: "2A", groups: answers.merging(["gone": "1/2"]) { $1 }))
        try await steps.resume()
        #expect(steps.step == .chooseGroups && steps.selection?.groups == answers && steps.hasAllGroups)
        var changeClass = OptivumConnecting(wire: fixture(), school: school, selection: nil)
        try await changeClass.resume()
        #expect(changeClass.step == .chooseClass && changeClass.classes.count == 7)
    }

    // MARK: Refresh

    @Test func refreshLooksTheClassUpByName() async throws {
        let made = try connection(try await connecting())
        let same = try await OptivumRefresh.run(made, wire: fixture())
        #expect(same.snapshot == made.previous && same.plan == made.plan)
        // The school renumbers its classes: 2A is page 9 now, and page 3 is another class. Same lessons, same IDs.
        let renumbered = FakeWire { request in
            switch request.url.lastPathComponent {
            case "lista.html": return OptivumFixtureWire.html(OptivumFixtureWire.head("Lista") + "<a href=\"plany/o3.html\">1A</a><a href=\"plany/o9.html\">2A</a>")
            case "o9.html": return OptivumFixtureWire.html(fixture().classPage("2A"))
            default: return OptivumReply(status: 404)
            }
        }
        #expect(try await OptivumRefresh.run(made, wire: renumbered).snapshot == made.previous)
        #expect(renumbered.requests.map(\.url.lastPathComponent) == ["lista.html", "o9.html"])
        // Gone, or listed twice under two numbers: a question, nothing is applied.
        for list in [[("1A", 1), ("2B", 4)], [("2A", 3), ("2A", 4)]] {
            await #expect(throws: OptivumConnection.Problem.classNotFound) { try await OptivumRefresh.run(made, wire: listing(list)) }
        }
        // The list names 2A, but the page shows another class.
        await #expect(throws: OptivumConnection.Problem.classNotFound) { try await OptivumRefresh.run(made, wire: listing([("2A", 4)])) }
        // A newly divided subject asks again; so does a group the pupil chose that is gone.
        await #expect(throws: OptivumConnection.Problem.groupsChanged) { try await OptivumRefresh.run(made, wire: fixture(.newlyDivided)) }
        var gone = made
        gone.selection.groups["wf"] = "3/3"
        await #expect(throws: OptivumConnection.Problem.groupsChanged) { try await OptivumRefresh.run(gone, wire: fixture()) }
        await #expect(throws: OptivumConnection.Problem.notOptivum) { try await OptivumRefresh.run(made, wire: fixture(.notOptivum)) }
    }

    @Test func questionsPauseAndStayUntilAnswered() throws {
        var made = OptivumConnection(school: school, selection: .init(className: "2A"), previous: nil, plan: .init(try OptivumClassPage(
            answer: Data(OptivumFixtureWire(delay: .zero).classPage("2A").utf8))), at: now)
        let asked = made.recordFailure(.groupsChanged, appActive: false, at: now)
        #expect(asked)
        #expect(made.status.isPaused && made.status.failures == 0)
        // A failed manual refresh meanwhile keeps the question; another question replaces it.
        let noted = made.recordFailure(.unreachable, appActive: true, at: now.addingTimeInterval(60))
        #expect(noted)
        #expect(made.status.problem == .groupsChanged && made.status.lastAttempt == now.addingTimeInterval(60))
        let suspended = made.recordFailure(.unreachable, appActive: false, at: now)
        #expect(!suspended)
        made.recordFailure(.classNotFound, appActive: true, at: now)
        #expect(made.status.problem == .classNotFound)
        // An empty plan between versions is shown, never counted, never paused.
        var empty = OptivumConnection(school: school, selection: .init(className: "2A"), previous: nil, plan: made.plan, at: now)
        for _ in 0..<5 { empty.recordFailure(.empty, appActive: true, at: now) }
        #expect(empty.status.problem == .empty && !empty.status.isPaused)
        #expect(Set(OptivumConnection.Problem.allCases.filter(\.pausesRefresh)) == [.invalidAddress, .notSecure, .moved, .refused, .notPublished,
                                                                                    .classNotFound, .groupsChanged, .timetableDeleted])
    }

    @Test func aNewPlanVersionIsNoted() async throws {
        var made = try connection(try await connecting())
        var result = try await OptivumRefresh.run(made, wire: fixture())
        _ = made.recordRefresh(result, applied: .applied, at: now)
        #expect(!made.isNewPlan)
        result.plan.generated = LocalDate(year: 2027, month: 2, day: 1)
        _ = made.recordRefresh(result, applied: .applied, at: now)
        #expect(made.isNewPlan && made.plan.generated == LocalDate(year: 2027, month: 2, day: 1))
        let smaller = made.recordRefresh(result, applied: .suspicious, at: now)
        #expect(smaller)   // a much smaller answer: asked, nothing recorded
        _ = made.recordRefresh(result, applied: .refused, at: now)
        #expect(made.status.problem == .notApplied)
    }

    /// Stored values are checked again when read: a connection file naming a local host or a page number cannot steer a request.
    @Test func theConnectionFileRoundTripsAndIsChecked() async throws {
        let made = try connection(try await connecting())
        let data = try JSONEncoder().encode(made)
        #expect(try JSONDecoder().decode(OptivumConnection.self, from: data) == made)
        let local = String(decoding: data, as: UTF8.self).replacingOccurrences(of: "\"plan.example\"", with: "\"192.168.0.1\"")
        #expect(throws: (any Error).self) { try JSONDecoder().decode(OptivumConnection.self, from: Data(local.utf8)) }
    }

    /// OPT-4: a plan that says it starts later is applied at once, and only then the pupil is told it is shown from now. Today's
    /// lessons become the new plan's; the days before stay the old plan's (the planner freezes the past).
    @Test func aPlanThatStartsLaterIsShownFromNowAndSaysSo() async throws {
        let connectDay = LocalDate(year: 2027, month: 1, day: 11)!, today = LocalDate(year: 2027, month: 1, day: 18)!
        var plan = try connection(try await connecting()).plan   // "Obowiązuje od: 11.01.2027 r."
        #expect(plan.validFrom == connectDay && !plan.startsLater(than: connectDay) && !plan.startsLater(than: today))
        plan.validFrom = today.adding(days: 1)
        #expect(plan.startsLater(than: today) && !plan.startsLater(than: today.adding(days: 1)))
        plan.validFrom = nil
        #expect(!plan.startsLater(than: today) && EnglishCatalog.values[OptivumConnection.Plan.startsLaterKey] != nil)

        var db = SampleScenarios.secondary().database
        var clock = HybridLogicalClock(node: 0x5F)
        func apply(_ mutation: DatabaseMutation) throws {
            clock.receive(db.latestTimestamp, now: SampleScenarios.referenceNow)
            db = try mutation.apply(to: db, clock: &clock, now: SampleScenarios.referenceNow)
        }
        let made = try connection(try await connecting())
        let first = try #require(made.previous)
        try apply(.applySchoolSync(previous: nil, current: first, confirmed: true, today: connectDay))
        // The school posts next term's plan early: Monday's first lesson is physics from 1 February.
        var text = OptivumFixtureWire(delay: .zero).classPage("2A").replacingOccurrences(of: "Obowiązuje od: 11.01.2027", with: "Obowiązuje od: 1.02.2027")
        let math = try #require(text.range(of: "<span class=\"p\">matematyka</span>"))
        text.replaceSubrange(math, with: "<span class=\"p\">fizyka</span>")
        let early = try OptivumTimetable(page: OptivumClassPage(answer: Data(text.utf8)))
        #expect(OptivumConnection.Plan(early.page).startsLater(than: today))
        let next = try early.snapshot(school: school, selection: made.selection).0
        try apply(.applySchoolSync(previous: first, current: next, today: today))
        var resolver = try #require(ScheduleResolver(database: db, timetableID: made.timetableID,
                                                     context: CalendarContext(timeZone: TimeZone(identifier: "Europe/Warsaw")!, firstWeekday: .monday)))
        func firstLesson(_ day: LocalDate) -> String? { resolver.day(day).entries.first?.subject.name }
        #expect(firstLesson(connectDay) == "matematyka")            // last week: the old plan
        #expect(firstLesson(today) == "fizyka")                      // today: already the new plan
        #expect(firstLesson(today.adding(days: 7)) == "fizyka")
    }

    /// The shared planner's `departed` (the school's last version of a lesson that left the plan) travels in the stored
    /// connection: kept by a refresh, untouched by a question and a much smaller answer, gone once the lesson is back.
    @Test func departedTravelsWithTheConnection() async throws {
        var made = try connection(try await connecting())
        let full = try await OptivumRefresh.run(made, wire: fixture())
        var without = full
        let art = try #require(without.snapshot.timetable?.lessons.firstIndex { $0.subjectID == "plastyka" })
        let gone = try #require(without.snapshot.timetable?.lessons[art])
        without.snapshot.timetable?.lessons.remove(at: art)
        _ = made.recordRefresh(without, applied: .applied, at: now)
        #expect(made.previous?.departed?.lessons.map(\.externalID) == [gone.externalID])
        made.recordFailure(.groupsChanged, appActive: true, at: now)
        _ = made.recordRefresh(full, applied: .suspicious, at: now)
        #expect(made.previous?.departed?.lessons.map(\.externalID) == [gone.externalID])
        let stored = try JSONDecoder().decode(OptivumConnection.self, from: try JSONEncoder().encode(made))
        #expect(stored.previous?.departed == made.previous?.departed)
        _ = made.recordRefresh(full, applied: .applied, at: now)   // Apply Anyway or the next refresh: it is back
        #expect(made.previous?.departed?.lessons.isEmpty ?? true)
    }

    /// Every problem, closing page title and notice the app can show has its English text.
    @Test func everyKeyIsInTheCatalog() {
        let keys = OptivumConnection.Problem.allCases.map(\.l10nKey) + OptivumConnecting.closing.map(OptivumConnecting.problemTitleKey)
            + OptivumNotice.allCases.map(\.l10nKey) + ["optivum.problem.title.eduPage", "optivum.eduPage.message", "optivum.offer", "optivum.name"]
        #expect(keys.filter { EnglishCatalog.values[$0] == nil }.isEmpty, "\(keys.filter { EnglishCatalog.values[$0] == nil })")
    }

    /// Find Your School › Poland offers the one Optivum row (the plan's address is typed in its sheet); nowhere else.
    @Test func polandOffersOptivum() {
        let poland = CalendarLinkGuide.connectors(in: .pl)
        #expect(poland.map(\.system) == [.optivum] && poland[0].offerKey == "optivum.offer")
        #expect(CalendarLinkGuide.connectors(in: .pl, matching: "plan lekcji").count == 1)
        #expect(CalendarLinkGuide.connectors(in: .pl, matching: "szkoła").count == 1)
        #expect(!CalendarLinkGuide.connectors(in: .sk).contains { $0.system == .optivum })
    }

    /// Connect applies into the sample database; the same page again changes nothing; a much smaller page is asked.
    @Test func connectAndRefreshThroughThePlanner() async throws {
        var db = SampleScenarios.secondary().database
        let steps = try await connecting()
        let preview = try steps.preview()
        let today = LocalDate(year: 2027, month: 1, day: 11)
        var backups = 0
        let mutation = try #require(DatabaseMutation.connecting(replacing: nil, writeBackup: { backups += 1; return true }) {
            .applySchoolSync(previous: nil, current: preview.snapshot, confirmed: true, today: today)
        })
        var clock = HybridLogicalClock(node: 0x5E)
        clock.receive(db.latestTimestamp, now: SampleScenarios.referenceNow)
        db = try mutation.apply(to: db, clock: &clock, now: SampleScenarios.referenceNow)
        #expect(backups == 0)   // Add writes no copy
        let made = try connection(steps)
        #expect(db.timetables.contains { $0.id == made.timetableID && !$0.isDeleted })
        #expect(db.lessons.filter { $0.timetableID == made.timetableID && !$0.isDeleted }.count == preview.snapshot.timetable?.lessons.count)
        let again = try await OptivumRefresh.run(made, wire: fixture())
        #expect(try SchoolSyncPlanner.plan(previous: made.previous, current: again.snapshot, database: db, timetableID: made.timetableID,
                                           today: today).isEmpty)
        var thin = again.snapshot
        let two = Array(thin.timetable?.lessons.prefix(2) ?? [])
        thin.timetable?.lessons = two
        #expect(throws: SchoolSyncError.suspiciousAnswer) {
            try SchoolSyncPlanner.plan(previous: made.previous, current: thin, database: db, timetableID: made.timetableID, today: today)
        }
    }
}

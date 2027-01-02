import Foundation
import Testing
import TimetableCore
@testable import TimetableUI

// SCHOOL_SYNC_MAIS app layer, SECURITY_REQUIREMENTS S2–S7, S12, S13: the connect steps, the refresh, the web-view policy, the
// connection file, subject matches and problems, on the made-up university of `MAISFixtureWire`. No network.

private let today = LocalDate("2027-01-13")!
private let demo = MAISFixtureWire.university

private func wire(_ mode: MAISFixtureWire.Mode = .normal) -> MAISFixtureWire { MAISFixtureWire(mode: mode, today: today, delay: .zero) }

/// Records every request the wire gets (the paths, and whether a session went along).
private final class Recording: EduPageWire, @unchecked Sendable {
    private let lock = NSLock()
    private var log: [EduPageWireRequest] = []
    let inner: any EduPageWire

    init(_ inner: any EduPageWire) { self.inner = inner }
    var requests: [EduPageWireRequest] { lock.withLock { log } }

    func send(_ request: EduPageWireRequest, maxBytes: Int) async throws -> EduPageAnswer {
        lock.withLock { log.append(request) }
        return try await inner.send(request, maxBytes: maxBytes)
    }
}

private func walk(_ wire: any EduPageWire = wire()) async throws -> MAISTimetableConnecting {
    var steps = MAISTimetableConnecting(university: demo, wire: wire, pause: .zero)
    try await steps.start()
    #expect(steps.page == .step(.faculty))
    try await steps.choose(.faculty, ["1"])
    #expect(steps.page == .step(.term) && steps.selected[.term] == ["105"])
    try await steps.choose(.term, ["105"])
    #expect(steps.page == .step(.programme))
    try await steps.choose(.programme, ["777"])
    #expect(steps.page == .step(.year))
    try await steps.choose(.year, ["PRVY"])
    #expect(steps.page == .step(.groups) && steps.options[.groups]?.count == 2)
    try await steps.choose(.groups, [])
    return steps
}

private func ownDatabase() -> (TabulaDatabase, Timetable.ID, Subject.ID) {
    let own: Timetable.ID = SchoolSyncPlanner.id("timetable", "own", source: "test", scope: "t"),
        algebra: Subject.ID = SchoolSyncPlanner.id("subject", "algebra", source: "test", scope: "t")
    let meta = EntityMeta.created(at: HLCTimestamp(physicalMillis: 1_767_000_000_000, logical: 0, node: 1))
    let database = TabulaDatabase(
        settings: AppSettings(meta: .untouchedSingleton, profile: .university, activeTimetableID: own),
        timetables: [Timetable(id: own, meta: meta, name: "Moje", timeStructure: .freeForm(defaultDurationMinutes: 90))],
        subjects: [Subject(id: algebra, meta: meta, timetableID: own, name: "Algebra 1", color: ColorValue(red: 40, green: 90, blue: 160))])
    return (database, own, algebra)
}

private func apply(_ mutation: DatabaseMutation, to database: TabulaDatabase) throws -> TabulaDatabase {
    let now = Date(timeIntervalSince1970: 1_768_300_000)
    var clock = HybridLogicalClock(node: 0xAB)
    clock.receive(database.latestTimestamp, now: now)
    return try mutation.apply(to: database, clock: &clock, now: now)
}

@Suite("MAIS app layer")
struct MAISAppTests {
    // MARK: A: timetable without sign-in

    @Test func theTimetableStepsWalkThePortalToTheFileGroupsAndThePreview() async throws {
        var steps = try await walk()
        #expect(steps.page == .fileGroups)
        #expect(steps.levels?.subgroups == ["1. skupina", "2. skupina"] && steps.levels?.studyGroups == [])
        #expect(!steps.hasFileGroups)
        steps.confirmFileGroups()
        #expect(steps.page == .fileGroups)   // one group per level first
        steps.fileGroups = ["1. skupina"]
        steps.confirmFileGroups()
        #expect(steps.page == .preview)
        #expect(steps.name == "Aplikovaná informatika (Bc.) · ZS 2026/2027")
        let result = try steps.preview(name: steps.name, today: today)
        #expect(result.snapshot.source == "mais" && result.snapshot.scope == "demo|main|term:105")
        #expect(result.snapshot.timetable?.lessons.count == 5 && result.otherGroups == 1)
        #expect(steps.choice == MAISChoice(faculty: "1", term: "105", programme: "777", year: "PRVY", groups: [], fileGroups: ["1. skupina"]))
    }

    @Test func choosingOnAnEarlierPageStartsAgainFromThere() async throws {
        let recording = Recording(wire())
        var steps = MAISTimetableConnecting(university: demo, wire: recording, pause: .zero)
        try await steps.start()
        try await steps.choose(.faculty, ["1"])
        try await steps.choose(.term, ["105"])
        #expect(steps.page == .step(.programme))
        // Back to the faculty page: a new session walks to the next missing value.
        let before = recording.requests.count
        try await steps.choose(.faculty, ["2"])
        #expect(steps.page == .step(.term) && steps.flow.choice.faculty == "2" && steps.flow.choice.programme == nil)
        #expect(recording.requests[before].method == "GET" && recording.requests[before].headers["Cookie"] == nil)
        #expect(steps.labels[.faculty] == "Filozofická fakulta (FF)" && steps.labels[.term] == nil)
    }

    @Test func aRefreshWalksTheSavedChoiceAndKeepsTheIDs() async throws {
        var steps = try await walk()
        steps.fileGroups = ["1. skupina"]
        let first = try steps.preview(name: "X", today: today)
        let part = MAISConnection.TimetablePart(university: demo, choice: steps.choice, labels: [], name: "X",
                                                previous: first.snapshot, at: .now)
        let recording = Recording(wire())
        let again = try await MAISRefresh.timetable(part, wire: recording, today: today, database: nil, pause: .zero)
        #expect(again.snapshot.timetable?.lessons.map(\.externalID).sorted() == first.snapshot.timetable?.lessons.map(\.externalID).sorted())
        #expect(recording.requests.count <= 12 && recording.requests.allSatisfy { $0.url.host == "mais.demo-univerzita.example" })

        var gone = part
        gone.choice.term = "999"
        await #expect(throws: MAISProblem.choiceGone) { try await MAISRefresh.timetable(gone, wire: wire(), today: today, database: nil, pause: .zero) }
        var noGroup = part
        noGroup.choice.fileGroups = nil
        await #expect(throws: MAISProblem.groupNeeded) { try await MAISRefresh.timetable(noGroup, wire: wire(), today: today, database: nil, pause: .zero) }
        await #expect(throws: MAISProblem.noTimetable) { try await MAISRefresh.timetable(part, wire: wire(.noTimetable), today: today, database: nil, pause: .zero) }
        await #expect(throws: MAISProblem.unreachable) { try await MAISRefresh.timetable(part, wire: wire(.offline), today: today, database: nil, pause: .zero) }
    }

    // MARK: Transport and web view (S2, S3, S7)

    @Test func theClientAsksOnlyItsHostAndFollowsNoRedirect() async throws {
        let recording = Recording(wire())
        let client = MAISClient(base: demo.student!, wire: recording, session: EduPageSecret("CANARY-session-1"), pause: .zero)
        for bad in ["https://evil.example/student/home.mais", "http://mais.demo-univerzita.example/student/home.mais",
                    "https://mais.demo-univerzita.example:8443/student/home.mais", "https://u@mais.demo-univerzita.example/student/home.mais",
                    "https://mais.demo-univerzita.example.evil.example/student/home.mais"] {
            await #expect(throws: MAISProblem.notAllowed) { try await client.send(MAISRequest(method: "GET", url: URL(string: bad)!)) }
        }
        #expect(recording.requests.isEmpty)
        // A redirect comes back as it is; the cookie went only to the university.
        let answer = try await client.send(MAISRequest(method: "GET", url: URL(string: "https://mais.demo-univerzita.example/student/home.mais")!))
        #expect(answer.status == 302 && answer.location == "/student/login.mais" && recording.requests.count == 1)
        #expect(recording.requests[0].headers["Cookie"] == "JSESSIONID=CANARY-session-1")
    }

    @Test func theWebViewStaysOnTheStudentHostAndTakesOnlyItsCookie() {
        let allowed = ["https://mais.demo-univerzita.example/student/login.mais", "https://mais.demo-univerzita.example/student/home.mais"]
        for url in allowed { #expect(MAISSignInPolicy.allows(URL(string: url), university: demo)) }
        for url in ["http://mais.demo-univerzita.example/student/login.mais", "https://sso.demo-univerzita.example/login",
                    "https://mais.demo-univerzita.example:444/student/", "file:///etc/hosts", "about:blank", "javascript:alert(1)"] {
            #expect(!MAISSignInPolicy.allows(URL(string: url), university: demo), "\(url)")
        }
        // A same-page "#" link stays on the page; links elsewhere are not opened, and only the sign-in itself going elsewhere
        // says "signs in on another site".
        #expect(MAISSignInPolicy.allows(URL(string: "https://mais.demo-univerzita.example/student/login.mais#obsah"), university: demo))
        func go(_ url: String, main: Bool = true, link: Bool) -> MAISSignInPolicy.Navigation {
            MAISSignInPolicy.navigation(to: URL(string: url), isMainFrame: main, isLinkTap: link, university: demo)
        }
        #expect(go("https://mais.demo-univerzita.example/student/home.mais#top", link: true) == .allow)
        #expect(go("https://www.iternal.example/", link: true) == .linkElsewhere)
        #expect(go("https://sso.demo-univerzita.example/login", link: false) == .signInElsewhere)
        #expect(go("https://ads.example/frame", main: false, link: false) == .ignore)
        #expect(go("about:blank", link: false) == .ignore)
        #expect(!MAISSignInPolicy.mayBeSignedIn(URL(string: allowed[0]), university: demo))
        #expect(!MAISSignInPolicy.mayBeSignedIn(URL(string: "https://mais.demo-univerzita.example/student/login/authenticate.mais"), university: demo))
        #expect(MAISSignInPolicy.mayBeSignedIn(URL(string: allowed[1]), university: demo))
        #expect(!MAISSignInPolicy.mayBeSignedIn(URL(string: "https://mais.demo-univerzita.example/maisportal/rozvrhy.mais"), university: demo))

        let good = MAISFixtureWire.cookie
        func cookie(_ change: (inout MAISSignInPolicy.Cookie) -> Void) -> MAISSignInPolicy.Cookie {
            var copy = good
            change(&copy)
            return copy
        }
        #expect(MAISSignInPolicy.session(in: [good], university: demo)?.value == MAISFixtureWire.session)
        #expect(MAISSignInPolicy.session(in: [cookie { $0.domain = ".demo-univerzita.example" }], university: demo) == nil)
        #expect(MAISSignInPolicy.session(in: [cookie { $0.domain = "evil.example" }], university: demo) == nil)
        #expect(MAISSignInPolicy.session(in: [cookie { $0.isSecure = false }], university: demo) == nil)
        #expect(MAISSignInPolicy.session(in: [cookie { $0.path = "/maisportal" }], university: demo) == nil)
        #expect(MAISSignInPolicy.session(in: [cookie { $0.name = "OTHER" }], university: demo) == nil)
        #expect(MAISSignInPolicy.session(in: [good, cookie { $0.path = "/" }], university: demo) != nil)   // the same value twice
        #expect(MAISSignInPolicy.session(in: [good, cookie { $0.value = "second" }], university: demo) == nil)
    }

    // MARK: B: grades and exam dates

    @Test func signInIsProvedByTheNameOnTheHomePageAndTheRefreshReadsGradesAndExams() async throws {
        var steps = MAISStudentConnecting(university: demo, wire: wire(), pause: .zero)
        #expect(try await !steps.signedIn(cookies: []))
        #expect(try await steps.signedIn(cookies: [MAISFixtureWire.cookie]))
        #expect(steps.owner == "Bc. Alex Vzorový" && steps.session?.value == MAISFixtureWire.session)

        var ended = MAISStudentConnecting(university: demo, wire: wire(.sessionEnded), pause: .zero)
        #expect(try await !ended.signedIn(cookies: [MAISFixtureWire.cookie]))
        // Signed in, but the page names nobody: a clear problem, never a sign-in that waits for ever.
        var nameless = MAISStudentConnecting(university: demo, wire: wire(.noName), pause: .zero)
        await #expect(throws: MAISProblem.pageChanged) { try await nameless.signedIn(cookies: [MAISFixtureWire.cookie]) }

        let recording = Recording(wire())
        let read = try await MAISRefresh.student(university: demo, owner: steps.owner!, previous: nil, wire: recording, session: steps.session,
                                                 today: today, pause: .zero)
        #expect(read.snapshot.scope == MAISConnection.StudentPart.scope(demo, owner: "Bc. Alex Vzorový") && read.snapshot.source == "mais")
        #expect(read.snapshot.scope.hasPrefix("demo|student|") && !read.snapshot.scope.lowercased().contains("vzor"))
        #expect(read.snapshot.grades?.items.count == 3 && read.snapshot.exams?.items.count == 2)
        #expect(read.texts.map(\.key).contains("mais.notice.withoutLetter"))
        // Read only (S4): every request passed the core's list; nothing signs up or off.
        let forbidden = ["prihlas", "odhlas", "zapis", "logout"]
        #expect(recording.requests.allSatisfy { request in !forbidden.contains { request.url.absoluteString.lowercased().contains($0) } })

        await #expect(throws: MAISProblem.sessionExpired) {
            try await MAISRefresh.student(university: demo, owner: "Alex Vzorový", previous: nil, wire: wire(.sessionEnded),
                                          session: EduPageSecret("fixture-session"), today: today, pause: .zero)
        }
        // No session (the Keychain item is gone, or it ended before): no request at all.
        let idle = Recording(wire())
        await #expect(throws: MAISProblem.sessionExpired) {
            try await MAISRefresh.student(university: demo, owner: "Alex Vzorový", previous: nil, wire: idle, session: nil, today: today, pause: .zero)
        }
        #expect(idle.requests.isEmpty)
        await #expect(throws: MAISProblem.notYourData) {
            try await MAISRefresh.student(university: demo, owner: "Iná Osoba", previous: nil, wire: wire(), session: steps.session,
                                          today: today, pause: .zero)
        }
    }

    @Test func gradesGoIntoTheOwnTimetableWithMatchesSkipsAndRemoval() async throws {
        let read = try await MAISRefresh.student(university: demo, owner: MAISFixtureWire.owner, previous: nil, wire: wire(),
                                                 session: EduPageSecret(MAISFixtureWire.session), today: today, pause: .zero)
        let (database, own, algebra) = ownDatabase()
        var part = MAISConnection.StudentPart(university: demo, owner: MAISFixtureWire.owner, parts: Set(MAISConnection.Part.allCases),
                                              staySignedIn: false, into: own, matches: [:], skipped: [], previous: nil, at: .now)
        let plan = try SchoolSyncPlanner.plan(previous: nil, current: part.filtered(read.snapshot), database: database, into: own,
                                              confirmed: true, today: today)
        #expect(plan.subjectMatches["code:KM/ALG1/24"] == algebra)   // found by name
        let unmatched = Set(plan.unmatchedSubjects.map(\.externalID))
        #expect(unmatched.contains("code:KI/PRG1/24") && unmatched.contains("code:KF/DEJ/24"))

        // The student skips one subject and applies: its grades and exams stay out; the own subject is untouched.
        part.skipped = ["code:KF/DEJ/24"]
        part.matches = plan.subjectMatches
        let current = part.filtered(read.snapshot)
        #expect(!current.subjects.contains { $0.externalID == "code:KF/DEJ/24" })
        #expect(current.exams?.items.contains { $0.subjectID == "code:KF/DEJ/24" } == false)
        let applied = try apply(.applySchoolSync(previous: nil, current: current, into: own, matches: part.matches, confirmed: true,
                                                 today: today), to: database)
        #expect(applied.grades.filter { !$0.isDeleted && $0.subjectID == algebra }.count == 1)
        #expect(applied.subjects.first { $0.id == algebra }?.name == "Algebra 1")

        // "Add as New" for a subject that was found by name: the derived ID goes into the matches, so it is never matched again.
        var choices = MAISSubjectChoice.initial(matches: plan.subjectMatches, skipped: [], scope: part.scope)
        #expect(choices["code:KM/ALG1/24"] == .mine(algebra))
        choices["code:KM/ALG1/24"] = .new
        choices["code:KF/DEJ/24"] = .skip
        let chosen = MAISSubjectChoice.matches(choices, scope: part.scope)
        #expect(MAISSubjectChoice.skipped(choices) == ["code:KF/DEJ/24"] && chosen["code:KF/DEJ/24"] == nil)
        let apart = try apply(.applySchoolSync(previous: nil, current: part.filtered(read.snapshot), into: own, matches: chosen,
                                               confirmed: true, today: today), to: database)
        #expect(apart.grades.filter { !$0.isDeleted && $0.subjectID == algebra }.isEmpty)
        #expect(MAISSubjectChoice.initial(matches: chosen, skipped: [], scope: part.scope)["code:KM/ALG1/24"] == .new)
        // The matched subject was deleted: the page shows Add as New, and Save stores exactly that.
        let gone = MAISSubjectChoice.initial(matches: ["code:KM/ALG1/24": algebra], skipped: [], scope: part.scope, own: [])
        #expect(gone["code:KM/ALG1/24"] == .new && MAISSubjectChoice.matches(gone, scope: part.scope)["code:KM/ALG1/24"] != algebra)
        #expect(MAISSubjectChoice.ownSubjects(in: apart, timetable: own, school: read.snapshot.subjects, scope: part.scope).map(\.id) == [algebra])

        // A part switched off is not read: nothing of it changes.
        var noExams = part
        noExams.parts = [.grades]
        #expect(noExams.filtered(read.snapshot).exams == nil)

        // Sign Out with Delete: the school's grades and exams go, the student's subject stays.
        let removed = try apply(.applySchoolSync(previous: current, current: MAISConnection.StudentPart.emptied(current), into: own,
                                                 matches: part.matches, confirmed: true, today: today), to: applied)
        #expect(removed.grades.allSatisfy(\.isDeleted) && removed.exams.allSatisfy(\.isDeleted))
        #expect(removed.subjects.first { $0.id == algebra }?.isDeleted == false)
    }

    // MARK: File, problems, canaries (S12, S13)

    @Test func theConnectionFileHoldsNoSessionAndKeepsItsKeys() async throws {
        var connection = MAISConnection(timetable: .init(university: demo, choice: MAISChoice(faculty: "1", term: "105"), labels: ["FPV"],
                                                         name: "X", previous: nil, at: .now),
                                        student: .init(university: demo, owner: "Alex Vzorový", parts: [.grades], staySignedIn: true,
                                                       into: ownDatabase().1, matches: [:], skipped: [], previous: nil, at: .now))
        connection.student?.status.failed(.sessionExpired, at: .now)
        let data = try JSONEncoder().encode(connection)
        let text = String(decoding: data, as: UTF8.self)
        #expect(!text.contains("CANARY") && !text.contains("JSESSIONID"))
        #expect(try JSONDecoder().decode(MAISConnection.self, from: data) == connection)
        let object = try JSONSerialization.jsonObject(with: data) as? [String: Any]
        let student = object?["student"] as? [String: Any]
        #expect(Set(student?.keys.map { $0 } ?? []) == ["university", "owner", "parts", "staySignedIn", "into", "matches", "skipped",
                                                          "unmatched", "corrected", "status"])   // `previous` is nil here
        // The secret prints as dots wherever it goes.
        var steps = MAISStudentConnecting(university: demo, wire: wire(), pause: .zero)
        _ = try await steps.signedIn(cookies: [MAISSignInPolicy.Cookie(name: "JSESSIONID", value: "CANARY-session-1",
                                                                      domain: "mais.demo-univerzita.example", path: "/student", isSecure: true)])
        let client = MAISClient(base: demo.student!, wire: wire(), session: EduPageSecret("CANARY-session-1"))
        #expect(!String(describing: client).contains("CANARY") && !String(reflecting: steps).contains("CANARY"))
        #expect(!"\(EduPageSecret("CANARY-session-1"))".contains("CANARY"))
    }

    @Test func problemsPauseOnlyWhatTheUserMustFix() {
        var status = MAISConnection.Status(at: Date(timeIntervalSince1970: 0))
        let later = Date(timeIntervalSince1970: 7 * 3600)
        #expect(status.isDue(now: later))
        #expect(!status.failed(.unreachable, appActive: false, at: later) && status.failures == 0)
        status.failed(.sessionExpired, at: later)
        #expect(status.isPaused && !status.isDue(now: later.addingTimeInterval(24 * 3600)))
        status.succeeded(at: later)
        #expect(!status.isPaused && status.problem == nil)
        for _ in 0..<CalendarLinkPolicy.maxFailures { status.failed(.pageChanged, at: later) }
        #expect(status.isPaused)
        #expect(MAISProblem(.maintenance) == .maintenance && MAISProblem.unreachable.l10nKey == "edupage.error.unreachable")
        #expect(MAISProblem.sessionExpired.l10nKey == MAISError.sessionExpired.l10nKey)
        let missing = MAISProblem.allCases.map(\.l10nKey).filter { EnglishCatalog.values[$0] == nil }
        #expect(missing.isEmpty, "\(missing)")
    }

    @Test func findYourUniversityListsTheMAISUniversitiesUnderSlovakia() {
        let all = CalendarLinkGuide.connectors(in: .sk)
        #expect(all.contains { $0.universityID == "dti" && !$0.hasPublicTimetable && $0.offerKey == "mais.offer.grades" })
        #expect(all.contains { $0.universityID == "tuke" && $0.hasPublicTimetable })
        #expect(!all.contains { $0.universityID == "vsbm" })   // neither a portal nor a sign-in page is known
        #expect(CalendarLinkGuide.connectors(in: .cz).map(\.system) == [.bakalari])   // Czechia: only Bakaláři (schools)
        #expect(CalendarLinkGuide.connectors(in: .sk, matching: "dti").map(\.universityID) == ["dti"])
        #expect(all.first { $0.universityID == "aos" }?.offerKey == "mais.offer.timetable")
    }

    @Test func bothSwitchesOffAsksNothing() async throws {
        let (_, own, _) = ownDatabase()
        let part = MAISConnection.StudentPart(university: demo, owner: MAISFixtureWire.owner, parts: [], staySignedIn: false, into: own,
                                              matches: [:], skipped: [], previous: nil, at: .now)
        let recording = Recording(wire())
        let read = try await MAISRefresh.student(part, wire: recording, session: EduPageSecret("CANARY-session-1"), today: today, pause: .zero)
        #expect(read == nil && recording.requests.isEmpty)
    }

    @Test func twoStudentsOfOneUniversityNeverShareAnItem() async throws {
        let read = try await MAISRefresh.student(university: demo, owner: MAISFixtureWire.owner, previous: nil, wire: wire(),
                                                 session: EduPageSecret(MAISFixtureWire.session), today: today, pause: .zero)
        let (database, own, algebra) = ownDatabase()
        var other = read.snapshot
        other.scope = MAISConnection.StudentPart.scope(demo, owner: "Bea Iná")
        #expect(other.scope != read.snapshot.scope)
        #expect(MAISConnection.StudentPart.scope(demo, owner: "Vzorový Alex, PhD.") == read.snapshot.scope)   // titles and order
        let first = try apply(.applySchoolSync(previous: nil, current: read.snapshot, into: own, confirmed: true, today: today), to: database)
        let firstGrades = Set(first.grades.filter { !$0.isDeleted }.map(\.id))
        let both = try apply(.applySchoolSync(previous: nil, current: other, into: own, confirmed: true, today: today), to: first)
        let bothGrades = Set(both.grades.filter { !$0.isDeleted }.map(\.id))
        #expect(firstGrades.isSubset(of: bothGrades) && bothGrades.count == 2 * firstGrades.count)   // nothing taken over
        // The second student signs out with Delete: the first one's grades and the own subject stay.
        let removed = try apply(.applySchoolSync(previous: other, current: MAISConnection.StudentPart.emptied(other), into: own,
                                                 confirmed: true, today: today), to: both)
        #expect(Set(removed.grades.filter { !$0.isDeleted }.map(\.id)) == firstGrades)
        #expect(removed.subjects.first { $0.id == algebra }?.isDeleted == false)
    }

    /// Sign Out with Delete, then signing in again: the grades, exam dates and made subjects come back. With Keep (or another
    /// phone still connected) a grade deleted by hand stays deleted, and a grade the student changed is not written over.
    @Test func connectingAgainAfterDeleteBringsTheGradesBack() async throws {
        let read = try await MAISRefresh.student(university: demo, owner: MAISFixtureWire.owner, previous: nil, wire: wire(),
                                                 session: EduPageSecret(MAISFixtureWire.session), today: today, pause: .zero).snapshot
        let (database, own, _) = ownDatabase()
        func live(_ db: TabulaDatabase) -> [Int] {
            [db.grades.filter { !$0.isDeleted && $0.timetableID == own }.count, db.exams.filter { !$0.isDeleted && $0.timetableID == own }.count,
             db.subjects.filter { !$0.isDeleted && $0.timetableID == own }.count]
        }
        func connect(_ db: TabulaDatabase) throws -> TabulaDatabase {
            try apply(.applySchoolSync(previous: nil, current: read, into: own, connecting: true, confirmed: true, today: today), to: db)
        }
        let connected = try connect(database)
        #expect(live(connected)[0] == read.grades?.items.count && live(connected)[1] > 0)
        let deleted = try apply(.applySchoolSync(previous: read, current: MAISConnection.StudentPart.emptied(read), into: own,
                                                 confirmed: true, today: today), to: connected)
        #expect(live(deleted) == live(database))
        #expect(try live(connect(deleted)) == live(connected))

        // The student changed one grade: Delete leaves it, and connecting again does not write over it.
        var changed = try #require(connected.grades.first { !$0.isDeleted && $0.timetableID == own })
        changed.valueHundredths += 50
        let kept = try apply(.applySchoolSync(previous: read, current: MAISConnection.StudentPart.emptied(read), into: own, confirmed: true,
                                              today: today), to: apply(.upsert(changed), to: connected))
        let again = try connect(kept)
        #expect(live(again) == live(connected) && again.grades.first { $0.id == changed.id }?.valueHundredths == changed.valueHundredths)

        // Keep: a grade deleted by hand stays deleted.
        let byHand = try apply(.delete(changed.id), to: connected)
        #expect(try live(connect(byHand)) == live(byHand))
    }

    @Test func aPickStaysUntilARunWithItWasApplied() async throws {
        let read = try await MAISRefresh.student(university: demo, owner: MAISFixtureWire.owner, previous: nil, wire: wire(),
                                                 session: EduPageSecret(MAISFixtureWire.session), today: today, pause: .zero)
        let (database, own, algebra) = ownDatabase()
        var part = MAISConnection.StudentPart(university: demo, owner: MAISFixtureWire.owner, parts: Set(MAISConnection.Part.allCases),
                                              staySignedIn: false, into: own, matches: [:], skipped: [], previous: nil, at: .now)
        let first = try SchoolSyncPlanner.plan(previous: nil, current: read.snapshot, database: database, into: own, confirmed: true, today: today)
        let connected = try apply(.applySchoolSync(previous: nil, current: read.snapshot, into: own, confirmed: true, today: today), to: database)
        part.previous = read.snapshot
        part.applied(first)
        #expect(part.corrected.isEmpty && part.matches["code:KM/ALG1/24"] == algebra)

        // The student moves Algebra to a new subject of its own; the run right after it fails (nothing applied).
        var matches = part.matches
        matches["code:KM/ALG1/24"] = MAISSubjectChoice.matches(["code:KM/ALG1/24": .new], scope: part.scope)["code:KM/ALG1/24"]
        part.picked(matches: matches, skipped: [])
        #expect(part.corrected == ["code:KM/ALG1/24"])
        let file = try JSONDecoder().decode(MAISConnection.StudentPart.self, from: JSONEncoder().encode(part))
        #expect(file.corrected == ["code:KM/ALG1/24"])   // survives in the connection file

        // The next run carries it: the grade moves off the student's Algebra; then the pick is done.
        let later = try apply(.applySchoolSync(previous: part.previous, current: read.snapshot, into: own, matches: file.matches,
                                               corrected: file.corrected, confirmed: true, today: today), to: connected)
        #expect(later.grades.filter { !$0.isDeleted && $0.subjectID == algebra }.isEmpty)
        var done = file
        done.applied(try SchoolSyncPlanner.plan(previous: part.previous, current: read.snapshot, database: later, into: own,
                                                matches: file.matches, confirmed: true, today: today))
        #expect(done.corrected.isEmpty && done.matches["code:KM/ALG1/24"] != algebra)
    }

    /// SCHOOL_SYNC §5 for the MAIS timetable part: Delete removes every school lesson, the past too; a lesson with a note of the
    /// student's ends yesterday; connecting again brings the lessons back (not an empty timetable).
    @Test func deleteTakesThePastTooAndConnectingAgainBringsTheLessonsBack() async throws {
        var steps = try await walk()
        steps.fileGroups = ["1. skupina"]
        steps.confirmFileGroups()
        let (database, _, _) = ownDatabase()
        let first = try steps.preview(name: "X", today: today, database: database)
        let timetable = SchoolSyncPlanner.timetableID(source: "mais", scope: first.snapshot.scope)
        func school(_ db: TabulaDatabase) -> [Lesson] { db.lessons.filter { $0.timetableID == timetable && !$0.isDeleted } }
        let known = SchoolSnapshot.previousForConnecting(known: first.plannerPrevious, current: first.snapshot, database: database, today: today)
        var connected = try apply(.applySchoolSync(previous: known, current: first.snapshot, confirmed: true, today: today), to: database)
        #expect(school(connected).count == 5)
        var touched = school(connected)[0]
        touched.notes = "Bring the notebook"
        connected = try apply(.upsert(touched), to: connected)

        let later = today.adding(days: 7)   // every lesson started weeks before: all of them have a past
        let deleted = try apply(.deleteSchoolData(previous: first.snapshot, today: later), to: connected)
        #expect(school(deleted).map(\.id) == [touched.id])
        if case .range(let range)? = school(deleted).first?.validity { #expect(range.end < later) } else { Issue.record("touched lesson not ended") }

        let again = try steps.preview(name: "X", today: later, database: deleted)
        let knownAgain = SchoolSnapshot.previousForConnecting(known: again.plannerPrevious, current: again.snapshot, database: deleted, today: later)
        let back = try apply(.applySchoolSync(previous: knownAgain, current: again.snapshot, confirmed: true, today: later), to: deleted)
        #expect(school(back).count >= 5)
    }

    /// A second phone, or Keep and connecting again: one lesson the student deleted by hand stays deleted.
    @Test func aHandDeletedLessonStaysDeletedOnConnectingAgain() async throws {
        var steps = try await walk()
        steps.fileGroups = ["1. skupina"]
        steps.confirmFileGroups()
        let (database, _, _) = ownDatabase()
        let first = try steps.preview(name: "X", today: today, database: database)
        let timetable = SchoolSyncPlanner.timetableID(source: "mais", scope: first.snapshot.scope)
        func school(_ db: TabulaDatabase) -> Set<Lesson.ID> { Set(db.lessons.filter { $0.timetableID == timetable && !$0.isDeleted }.map(\.id)) }
        var connected = try apply(.applySchoolSync(previous: first.plannerPrevious, current: first.snapshot, confirmed: true, today: today), to: database)
        connected = try apply(.delete(#require(school(connected).first)), to: connected)
        let before = school(connected)

        let again = try steps.preview(name: "X", today: today, database: connected)
        let known = SchoolSnapshot.previousForConnecting(known: again.plannerPrevious, current: again.snapshot, database: connected, today: today)
        let back = try apply(.applySchoolSync(previous: known, current: again.snapshot, confirmed: true, today: today), to: connected)
        #expect(before.count == 4 && school(back) == before)
    }
}

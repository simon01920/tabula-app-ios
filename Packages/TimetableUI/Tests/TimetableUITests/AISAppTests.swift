import Foundation
import Testing
import TimetableCore
@testable import TimetableUI

// SCHOOL_SYNC_AIS app layer, SECURITY_REQUIREMENTS S2–S7, S12, S13, S15: the connect steps, the refresh, pacing, the web-view
// policy, the connection file, subject matches, problems, refusals and the Report text, on the made-up universities of
// `AISFixtureWire`. No network; time is a fake clock (no wall-clock assertions).

private let today = LocalDate("2027-01-13")!
private let ais2 = AISFixtureWire.ais2
private let uis = AISFixtureWire.uis

/// A clock that moves only when the client sleeps.
private final class FakeClock: @unchecked Sendable {
    private let lock = NSLock()
    private var current = Date(timeIntervalSince1970: 1_768_300_000)
    private(set) var slept: [Duration] = []

    var now: Date { lock.withLock { current } }
    func advance(_ seconds: TimeInterval) { lock.withLock { current += seconds } }
    func sleep(_ duration: Duration) {
        lock.withLock {
            slept.append(duration)
            current += Double(duration.components.seconds) + Double(duration.components.attoseconds) / 1e18
        }
    }
}

/// Records every request the wire gets.
private final class Recording: EduPageWire, @unchecked Sendable {
    private let lock = NSLock()
    private var log: [EduPageWireRequest] = []
    let inner: any EduPageWire

    init(_ inner: any EduPageWire) { self.inner = inner }
    var requests: [EduPageWireRequest] { lock.withLock { log } }
    var paths: [String] { requests.map(\.url.path) }

    func send(_ request: EduPageWireRequest, maxBytes: Int) async throws -> EduPageAnswer {
        lock.withLock { log.append(request) }
        return try await inner.send(request, maxBytes: maxBytes)
    }
}

private func client(_ university: AISUniversity, _ mode: AISFixtureWire.Mode = .normal, clock: FakeClock = FakeClock(),
                    wire: (any EduPageWire)? = nil) -> AISClient {
    AISClient(university: university, wire: wire ?? AISFixtureWire(mode: mode, today: today, delay: .zero), now: { clock.now },
              sleep: { clock.sleep($0) })
}

private func signedIn(_ university: AISUniversity, _ mode: AISFixtureWire.Mode = .normal, clock: FakeClock = FakeClock(),
                      wire: (any EduPageWire)? = nil) async throws -> AISConnecting {
    var steps = AISConnecting(client: client(university, mode, clock: clock, wire: wire))
    let proved = try await steps.signedIn(cookies: [AISFixtureWire.cookie(university)])
    #expect(proved)
    return steps
}

private func ownDatabase() -> (TabulaDatabase, Timetable.ID, Subject.ID) {
    let own: Timetable.ID = SchoolSyncPlanner.id("timetable", "own", source: "test", scope: "t"),
        programming: Subject.ID = SchoolSyncPlanner.id("subject", "prog", source: "test", scope: "t")
    let meta = EntityMeta.created(at: HLCTimestamp(physicalMillis: 1_767_000_000_000, logical: 0, node: 1))
    let database = TabulaDatabase(
        settings: AppSettings(meta: .untouchedSingleton, profile: .university, activeTimetableID: own),
        timetables: [Timetable(id: own, meta: meta, name: "Moje", timeStructure: .freeForm(defaultDurationMinutes: 90))],
        subjects: [Subject(id: programming, meta: meta, timetableID: own, name: "Programovanie 1", color: ColorValue(red: 40, green: 90, blue: 160))])
    return (database, own, programming)
}

private func apply(_ mutation: DatabaseMutation, to database: TabulaDatabase) throws -> TabulaDatabase {
    let now = Date(timeIntervalSince1970: 1_768_300_000)
    var clock = HybridLogicalClock(node: 0xAB)
    clock.receive(database.latestTimestamp, now: now)
    return try mutation.apply(to: database, clock: &clock, now: now)
}

private func failure(_ body: () async throws -> Void) async -> AISFailure? {
    do { try await body() } catch let failure as AISFailure { return failure } catch { return nil }
    return nil
}

@Suite("AIS app layer")
struct AISAppTests {
    @Test func ais2SignsInReadsAndDecodesEveryPart() async throws {
        let recording = Recording(AISFixtureWire(today: today, delay: .zero))
        var steps = try await signedIn(ais2, wire: recording)
        #expect(steps.studies.count == 1 && steps.chosen == AISFixtureWire.study && steps.name == "Aplikovaná informatika")
        #expect(recording.paths == ["/ais/apps/student/sk/main.js", "/ais/rest/apps/get-access-token", "/ais/rest/portal/student-predmety/studia"])
        try await steps.read(Set(AISPart.allCases), today: today)
        let result = try steps.result(parts: Set(AISPart.allCases), weeks: nil, today: today)
        #expect(result.timetable?.timetable?.lessons.count == 4 && result.timetable?.subjects.count == 3)
        #expect(result.student?.grades?.items.map(\.title) == ["B"] && result.student?.exams?.items.map(\.externalID) == ["T901"])
        // The person's study ID is in no scope: a hash is.
        for snapshot in [result.timetable, result.student].compactMap(\.self) {
            #expect(!snapshot.scope.contains(AISFixtureWire.study) && snapshot.scope.hasPrefix(ais2.host + "|person:"))
        }
        #expect(result.student?.scope == AISConnection.studentScope(ais2, person: AISFixtureWire.study))
        // Nothing twice: a second read of the same parts asks nothing; only a part switched on later is read.
        let before = recording.requests.count
        try await steps.read(Set(AISPart.allCases), today: today)
        #expect(recording.requests.count == before)
        // The token went along on every read after the hand-over, and the fixed header only to get-access-token.
        #expect(recording.requests.dropFirst(2).allSatisfy { $0.headers["AISAuth"] == AISFixtureWire.token && $0.headers["X-Demo-Key"] == nil })
    }

    @Test func uisSignsInAndReadsTheWeekAndItsDatedDays() async throws {
        var steps = try await signedIn(uis)
        #expect(steps.studies.map(\.id) == [AISFixtureWire.student] && steps.name == uis.name)
        try await steps.read([.timetable, .grades, .exams], today: today)   // UIS: grades and exams are not read yet
        let result = try steps.result(parts: Set(AISPart.allCases), weeks: nil, today: today)
        #expect(result.timetable?.timetable?.lessons.count == 3 && result.student == nil)
        #expect(result.timetable?.changes?.items.map(\.kind) == [.cancelDay])
        #expect(AISPart.offered(by: .uis) == [.timetable])
    }

    @Test func aSignInPageIsNotASession() async throws {
        var steps = AISConnecting(client: client(ais2, .sessionEnded))
        let ended1 = try await steps.signedIn(cookies: [AISFixtureWire.cookie(ais2)])
        let noCookie = try await steps.signedIn(cookies: [])   // no cookie: nothing is asked
        var uisSteps = AISConnecting(client: client(uis, .sessionEnded))
        let ended2 = try await uisSteps.signedIn(cookies: [AISFixtureWire.cookie(uis)])
        #expect(!ended1 && !noCookie && !ended2)
        // A refresh with an ended session says so (Sign In is offered), never signs in by itself.
        let connection = AISConnection(university: ais2, person: AISFixtureWire.study, studyName: nil, name: "x", staySignedIn: false,
                                       parts: [.timetable], weeks: nil, timetable: nil, student: nil, at: .now)
        let ended = client(ais2, .sessionEnded)
        await ended.use(EduPageSecret(AISFixtureWire.ais2Session))
        #expect(await failure { _ = try await AISRefresh.read(connection, client: ended, today: today) }?.problem == .sessionExpired)
    }

    @Test func twoStudiesArePickedByTheStudentAndANewStudyIsAnotherPerson() async throws {
        var steps = try await signedIn(ais2, .twoStudies)
        #expect(steps.studies.map(\.id) == [AISFixtureWire.study, AISFixtureWire.secondStudy] && steps.chosen == nil)
        #expect(steps.studies.map(\.name) == ["Aplikovaná informatika", "Učiteľstvo matematiky"])
        steps.chosen = AISFixtureWire.secondStudy
        #expect(steps.study?.sheet?.id == "ZL2027")
        // Bc. → Mgr.: the stored study is gone, the refresh says wrongPerson and reads nothing else.
        let recording = Recording(AISFixtureWire(mode: .newStudy, today: today, delay: .zero))
        let newStudy = client(ais2, wire: recording)
        await newStudy.use(EduPageSecret(AISFixtureWire.ais2Session))
        let connection = AISConnection(university: ais2, person: AISFixtureWire.study, studyName: nil, name: "x", staySignedIn: false,
                                       parts: Set(AISPart.allCases), weeks: nil, timetable: nil, student: nil, at: .now)
        #expect(await failure { _ = try await AISRefresh.read(connection, client: newStudy, today: today) }?.problem == .wrongPerson)
        #expect(!recording.paths.contains("/ais/rest/apps/rozvrh/data"))
    }

    @Test func unknownAnswersAreRefusedWithTheirFieldNamesAndDoubtsAreListed() async throws {
        var steps = try await signedIn(ais2, .unknownField)
        try await steps.read([.timetable], today: today)
        #expect(throws: AISFailure(.unexpectedAnswer, fields: ["(root).novyZoznam"])) {
            try steps.result(parts: [.timetable], weeks: nil, today: today)
        }
        var doubtful = try await signedIn(ais2, .uncertain)
        try await doubtful.read([.timetable], today: today)
        let result = try doubtful.result(parts: [.timetable], weeks: nil, today: today)
        #expect(result.uncertainFields == ["data[].skupina"] && result.timetable?.timetable?.lessons.count == 4)
    }

    @Test func oddWeeksAskOnceAndAgainForAnotherTerm() async throws {
        var steps = try await signedIn(ais2, .oddWeeks)
        try await steps.read([.timetable], today: today)
        #expect(throws: AISFailure(.weekParityNeeded)) { try steps.result(parts: [.timetable], weeks: nil, today: today) }
        // Answered without a new request (the answers are kept in memory).
        let answered = try steps.result(parts: [.timetable], weeks: AISWeeks(oddWeek: today).anchor, today: today)
        let term = try #require(answered.weekTerm)
        #expect(answered.timetable?.timetable?.weekCycle?.length == 2)
        #expect(throws: Never.self) { try steps.result(parts: [.timetable], weeks: AISWeeks(oddWeek: today, term: term).anchor, today: today) }
        #expect(throws: AISFailure(.weekParityNeeded)) {
            try steps.result(parts: [.timetable], weeks: AISWeeks(oddWeek: today, term: "another term").anchor, today: today)
        }
        #expect(throws: Never.self) { try steps.result(parts: [.timetable], weeks: AISWeeks(oddWeek: nil).anchor, today: today) }
    }

    @Test func theTimetableIsReadAtMostEveryFifteenMinutes() async throws {
        let clock = FakeClock()
        let recording = Recording(AISFixtureWire(today: today, delay: .zero))
        var steps = try await signedIn(ais2, clock: clock, wire: recording)
        try await steps.read([.timetable], today: today)
        // Requests are spaced by the core's pacing (the fake clock moved only by the client's sleeps).
        #expect(clock.slept.count >= 3)
        // The connect sheet says tooSoon; a refresh leaves the timetable out and reads the rest.
        clock.advance(60)
        #expect(await failure { _ = try await steps.client.fetch(steps.study!, parts: [.timetable], today: today, skipsEarlyTimetable: false) }?
            .problem == .tooSoon)
        let refreshed = try await steps.client.fetch(steps.study!, parts: [.timetable, .grades], today: today, skipsEarlyTimetable: true)
        #expect(refreshed.timetable == nil && refreshed.grades != nil)
        clock.advance(15 * 60)
        #expect(try await steps.client.fetch(steps.study!, parts: [.timetable], today: today, skipsEarlyTimetable: false).timetable != nil)
        #expect(recording.paths.filter { $0 == "/ais/rest/apps/rozvrh/data" }.count == 2)
    }

    @Test func theClientAsksOnlyTheListedAddressesOfItsOwnHost() async throws {
        // A request the core built for another university never leaves this client.
        let recording = Recording(AISFixtureWire(today: today, delay: .zero))
        let other = client(uis, wire: recording)
        let foreign = try AiS2.mainScriptRequest(ais2)
        #expect(await failure { _ = try await other.send(foreign) }?.problem == .notAllowed)
        #expect(recording.requests.isEmpty)
        // No session: nothing is sent.
        let empty = client(ais2, wire: recording)
        #expect(await failure { _ = try await empty.prove(stored: nil) }?.problem == .sessionExpired)
        #expect(recording.requests.isEmpty)
        // Offline is unreachable, never an empty answer.
        var offline = AISConnecting(client: client(ais2, .offline))
        #expect(await failure { _ = try await offline.signedIn(cookies: [AISFixtureWire.cookie(ais2)]) }?.problem == .unreachable)
    }

    @Test func theWebViewStaysOnTheUniversityAndTakesOnlyItsSessionCookie() {
        let comenius = AISUniversity.named("uniba")!
        #expect(AISSignInPolicy.allows(URL(string: "https://ais2.uniba.sk/ais/start.do"), university: comenius))
        #expect(AISSignInPolicy.allows(URL(string: "https://idp.uniba.sk/idp/profile/SAML2"), university: comenius))   // listed sign-in host
        for refused in ["http://ais2.uniba.sk/ais/start.do", "https://ais2.uniba.sk:8443/", "https://user@ais2.uniba.sk/",
                        "https://ais2.uniba.sk.evil.example/", "https://evil.example/#ais2.uniba.sk", "https://idp.upjs.sk/"] {
            #expect(!AISSignInPolicy.allows(URL(string: refused), university: comenius), "\(refused)")
        }
        let upjs = AISUniversity.named("upjs")!
        #expect(!AISSignInPolicy.allows(URL(string: "https://idp.uniba.sk/"), university: upjs))   // no sign-in host listed there
        #expect(AISSignInPolicy.navigation(to: URL(string: "https://www.upjs.sk/"), isMainFrame: true, isLinkTap: true, university: upjs) == .linkElsewhere)
        #expect(AISSignInPolicy.navigation(to: URL(string: "https://sso.example/"), isMainFrame: true, isLinkTap: false, university: upjs) == .signInElsewhere)
        #expect(AISSignInPolicy.navigation(to: URL(string: "https://ads.example/"), isMainFrame: false, isLinkTap: false, university: upjs) == .ignore)
        #expect(AISSignInPolicy.mayBeSignedIn(URL(string: "https://ais2.upjs.sk/ais/portal/index.do"), university: upjs))
        #expect(!AISSignInPolicy.mayBeSignedIn(URL(string: "https://ais2.upjs.sk/ais/login.do"), university: upjs))
        #expect(!AISSignInPolicy.mayBeSignedIn(URL(string: "https://idp.uniba.sk/ais/portal"), university: comenius))   // never the sign-in host
        let stuba = AISUniversity.named("stuba")!
        #expect(AISSignInPolicy.mayBeSignedIn(URL(string: "https://is.stuba.sk/auth/"), university: stuba))
        #expect(!AISSignInPolicy.mayBeSignedIn(URL(string: "https://is.stuba.sk/system/login.pl"), university: stuba))
        func cookie(_ name: String, _ value: String, _ domain: String) -> MAISSignInPolicy.Cookie {
            MAISSignInPolicy.Cookie(name: name, value: value, domain: domain, path: "/", isSecure: true)
        }
        #expect(AISSignInPolicy.session(in: [cookie("UISAuth", "a", "is.stuba.sk"), cookie("JSESSIONID", "x", "is.stuba.sk")], university: stuba)?.value == "a")
        #expect(AISSignInPolicy.session(in: [cookie("UISAuth", "a", ".is.stuba.sk")], university: stuba)?.value == "a")
        #expect(AISSignInPolicy.session(in: [cookie("UISAuth", "a", ".stuba.sk")], university: stuba) == nil)   // parent domain
        #expect(AISSignInPolicy.session(in: [cookie("JSESSIONID", "a", "idp.uniba.sk")], university: comenius) == nil)   // sign-in host
        #expect(AISSignInPolicy.session(in: [cookie("UISAuth", "a", "is.stuba.sk"), cookie("UISAuth", "b", "is.stuba.sk")], university: stuba) == nil)
    }

    @Test func theConnectionFileHoldsNoSessionAndKeepsItsKeys() throws {
        var connection = AISConnection(university: ais2, person: "CANARY-person-1", studyName: "Štúdium", name: "Rozvrh", staySignedIn: true,
                                       parts: Set(AISPart.allCases), weeks: AISWeeks(oddWeek: today, term: "t"), timetable: nil,
                                       student: .init(into: ownDatabase().1, matches: [:], skipped: [], previous: nil), at: .now)
        connection.reportFields = ["data[].x"]
        let data = try JSONEncoder().encode(connection)
        let keys = try #require(try JSONSerialization.jsonObject(with: data) as? [String: Any]).keys.sorted()
        #expect(keys == ["name", "parts", "person", "reportFields", "status", "staySignedIn", "student", "studyName", "universityID", "weeks"])
        #expect(try JSONDecoder().decode(AISConnection.self, from: data) == connection)
        #expect(connection.university == ais2 && AISConnection.masked("CANARY-person-1") == "•••n-1" && AISConnection.masked("1234") == "•••")
        // The scope holds a hash; two people never share one; the same person always gets the same.
        #expect(!AISConnection.scope(ais2, person: "CANARY-person-1").contains("CANARY"))
        #expect(AISConnection.scope(ais2, person: "a") != AISConnection.scope(ais2, person: "b"))
        #expect(AISConnection.scope(ais2, person: "a") == AISConnection.scope(ais2, person: "a"))
        #expect(connection.readParts == [.grades, .exams])   // the timetable was not connected
    }

    @Test func secretsAndPeopleNeverPrint() async throws {
        let steps = try await signedIn(ais2)
        let study = try #require(steps.study)
        let answers = AISAnswers(study: study)
        let printed = [String(describing: study), String(reflecting: study), String(describing: answers), String(reflecting: answers),
                       String(describing: EduPageAnswer(status: 200, headers: ["AISAuth": "CANARY-token-1"], body: Data("CANARY".utf8))),
                       String(reflecting: steps.client), String(reflecting: steps)]
        #expect(printed.allSatisfy { !$0.contains(AISFixtureWire.study) && !$0.contains("CANARY") && !$0.contains(AISFixtureWire.token) })
    }

    @Test func theReportNamesTheUniversityAndFieldsOnly() {
        let text = AISReportText.make(university: ais2, fields: ["data[].pravidelnost", "(root).x", "CANARY value 104711", "a\nb"],
                                      uncertain: ["data[].skupina"], version: "1.0-42")
        #expect(text.contains(ais2.name) && text.contains("AiS2") && text.contains("data[].pravidelnost") && text.contains("data[].skupina"))
        #expect(!text.contains("CANARY") && !text.contains("104711") && !text.contains("a\nb") && !text.contains(ais2.host))
        #expect(AISReportText.make(university: uis, fields: [], version: "1").contains("UIS"))
        #expect(AISReportText.clean("data[].104711") == "?" && AISReportText.clean("(root).12") == "?" && AISReportText.clean("data[].x2") == "data[].x2")
    }

    @Test func gradesGoIntoTheStudentsOwnTimetableWithTheSameMatching() async throws {
        var steps = try await signedIn(ais2)
        try await steps.read([.grades, .exams], today: today)
        let result = try steps.result(parts: [.grades, .exams], weeks: nil, today: today)
        let snapshot = try #require(result.student)
        let (database, own, programming) = ownDatabase()
        let plan = try SchoolSyncPlanner.plan(previous: nil, current: snapshot, database: database, into: own, confirmed: true, today: today)
        #expect(plan.subjectMatches["KI/PROG1"] == programming)   // by name, as for MAIS
        #expect(plan.unmatchedSubjects.map(\.externalID) == ["KM/MAT1"])
        let choices = MAISSubjectChoice.initial(matches: plan.subjectMatches, skipped: [], scope: snapshot.scope, source: snapshot.source)
        #expect(choices["KI/PROG1"] == .mine(programming) && choices["KM/MAT1"] == nil)   // nil shows as Add as New
        let matches = MAISSubjectChoice.matches(choices, scope: snapshot.scope, source: snapshot.source)
        let applied = try apply(.applySchoolSync(previous: nil, current: snapshot, into: own, matches: matches, confirmed: true, today: today),
                                to: database)
        #expect(applied.grades.filter { !$0.isDeleted }.map(\.subjectID) == [programming])
        #expect(applied.subjects.filter { !$0.isDeleted && $0.timetableID == own }.count == 2)
        // A skipped subject is left out; a part switched off is not read at all (nil: changes nothing).
        let filtered = AISConnection.filtered(snapshot, parts: [.grades], skipped: ["KM/MAT1"])
        #expect(filtered.exams == nil && !filtered.subjects.contains { $0.externalID == "KM/MAT1" })
    }

    /// Sign Out with Delete with lessons and grades in the university's timetable: nothing of the university stays, its subjects too.
    @Test func signOutWithDeleteLeavesNoSubjectOfTheUniversity() async throws {
        var steps = try await signedIn(ais2)
        try await steps.read(Set(AISPart.allCases), today: today)
        let result = try steps.result(parts: Set(AISPart.allCases), weeks: nil, today: today)
        let lessons = try #require(result.timetable), grades = try #require(result.student)
        var connection = AISConnection(university: ais2, person: AISFixtureWire.study, studyName: nil, name: "AIS", staySignedIn: false,
                                       parts: Set(AISPart.allCases), weeks: nil, timetable: lessons, student: nil, at: Date(timeIntervalSince1970: 0))
        let timetable = connection.timetableID(ais2)
        var database = try apply(.applySchoolSync(previous: nil, current: lessons, confirmed: true, today: today), to: ownDatabase().0)
        let plan = try SchoolSyncPlanner.plan(previous: nil, current: grades, database: database, into: timetable, confirmed: true, today: today)
        database = try apply(.applySchoolSync(previous: nil, current: grades, into: timetable, matches: plan.subjectMatches, confirmed: true,
                                              today: today), to: database)
        #expect(database.grades.contains { !$0.isDeleted && $0.timetableID == timetable })
        connection.student = AISConnection.StudentPart(into: timetable, matches: plan.subjectMatches, skipped: [], previous: grades)
        for step in connection.deletions(today: today) { database = try apply(step, to: database) }
        #expect(!database.grades.contains { !$0.isDeleted } && !database.lessons.contains { !$0.isDeleted })
        #expect(!database.subjects.contains { !$0.isDeleted && $0.timetableID == timetable })
    }

    @Test func creditsOfEarlierYearsAreCarriedBecauseAiS2ReadsOneYear() async throws {
        var steps = try await signedIn(ais2)
        try await steps.read([.grades], today: today)
        let current = try #require(try steps.result(parts: [.grades], weeks: nil, today: today).student)
        #expect(current.subjects.first { $0.externalID == "KI/PROG1" }?.credits == SubjectCredits(hundredths: 600, earned: true))
        var last = current
        last.subjects.append(SchoolSubject(externalID: "KX/OLD", name: "Úvod", credits: SubjectCredits(hundredths: 300, earned: true)))
        last.subjects.append(SchoolSubject(externalID: "KX/NOCR", name: "Bez kreditov"))
        let carried = AISConnection.carryingCredits(current, from: last)
        #expect(carried.subjects.map(\.externalID).contains("KX/OLD") && !carried.subjects.map(\.externalID).contains("KX/NOCR"))
        var examsOnly = current   // Grades off: only exam dates were read, the older credits still stay
        examsOnly.grades = nil
        #expect(AISConnection.carryingCredits(examsOnly, from: last).subjects.map(\.externalID).contains("KX/OLD"))
        var other = last
        other.scope = "another"
        #expect(AISConnection.carryingCredits(current, from: other) == current)   // another person's answer carries nothing
    }

    @Test func afterOneFailedCheckTheWebViewAsksNothingMore() async throws {
        let recording = Recording(AISFixtureWire(mode: .unavailable, today: today, delay: .zero))
        var steps = AISConnecting(client: client(ais2, wire: recording))
        var gate = AISSignInGate()
        // The sign-in page as it opens is never checked.
        let opening = gate.pageFinished(ais2.signInURL, university: ais2)
        let portal = gate.pageFinished(URL(string: "https://" + ais2.host + "/ais/portal/index.do"), university: ais2)
        #expect(!opening && portal)
        #expect(await failure { _ = try await steps.signedIn(cookies: [AISFixtureWire.cookie(ais2)]) }?.problem == .unavailable)
        gate.failed()
        let asked = recording.requests.count
        #expect(asked == 1)   // main.js, answered 503
        var later: [Bool] = []
        for page in ["/ais/start.do", "/ais/portal/index.do", "/ais/apps/student/"] {
            later.append(gate.pageFinished(URL(string: "https://" + ais2.host + page), university: ais2))
        }
        #expect(later == [false, false, false] && recording.requests.count == asked)
        // "Not signed in yet" is no failure: after the opening page, the next one is checked (AiS2's start page after signing in).
        var fresh = AISSignInGate()
        _ = fresh.pageFinished(ais2.signInURL, university: ais2)
        let again = fresh.pageFinished(ais2.signInURL, university: ais2)
        #expect(again)
    }

    @Test func problemsPauseOnlyWhatTheUserMustFix() {
        var status = AISConnection.Status(at: Date(timeIntervalSince1970: 0))
        let later = Date(timeIntervalSince1970: 7 * 3600)
        #expect(status.isDue(now: later))
        status.failed(.unexpectedAnswer, at: later)
        #expect(!status.isPaused && status.failures == 1)
        status.failed(.wrongPerson, at: later)
        #expect(status.isPaused)
        // Signed in again, a much smaller answer: the question is asked, the old problem goes, it is no success.
        let asked = later.addingTimeInterval(60)
        status.asked(at: asked)
        #expect(status.problem == nil && status.failures == 0 && !status.isPaused && status.lastAttempt == asked
            && status.lastSuccess == Date(timeIntervalSince1970: 0))
        #expect(AISFailure(.unexpectedAnswer(fields: ["a"])) == AISFailure(.unexpectedAnswer, fields: ["a"]))
        // After a sign-in that worked, only a problem about the sign-in keeps the sheet on Sign In Again.
        #expect(AISProblem.allCases.filter(\.needsSignIn) == [.sessionExpired, .wrongPerson, .otherSignInSite])
        #expect(AISFailure(AISError.weekParityNeeded).problem == .weekParityNeeded && AISProblem.wrongPerson.l10nKey == AISError.wrongPerson.l10nKey)
        let missing = (AISProblem.allCases.map(\.l10nKey) + AISPart.allCases.map(\.l10nKey)).filter { EnglishCatalog.values[$0] == nil }
        #expect(missing.isEmpty, "\(missing)")
    }

    @Test func findYourUniversityListsTheAISUniversitiesWithoutTheProduct() {
        let all = CalendarLinkGuide.connectors(in: .sk)
        #expect(all.first { $0.id == "ais|stuba" }?.offerKey == "ais.offer.uis")
        #expect(all.first { $0.id == "ais|upjs" }?.offerKey == "ais.offer.ais2")
        #expect(CalendarLinkGuide.connectors(in: .sk, matching: "zvolen").map(\.universityID) == ["tuzvo"])
        #expect(!all.contains { AISFixtureWire.universities.map(\.id).contains($0.universityID) })   // the made-up ones never
    }
}

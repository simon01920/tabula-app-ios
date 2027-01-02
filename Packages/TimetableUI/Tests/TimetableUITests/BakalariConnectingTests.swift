import Foundation
import Testing
import TimetableCore
@testable import TimetableUI

// SCHOOL_SYNC_BAKALARI §2–§5a: the transport rules, which request follows which answer, the refresh and its state, with the core's
// invented fixtures (this week 11.–15. 1. 2027, "S"; next week "L"). No network.

private let today = LocalDate("2027-01-11")!
private let school = try! BakalariSchool(address: "https://bakalari.gymnazium-vzorove.example/")

private func fixture(_ name: String) throws -> Data {
    var url = URL(fileURLWithPath: #filePath)
    for _ in 0..<4 { url.deleteLastPathComponent() }
    return try Data(contentsOf: url.appendingPathComponent("TimetableCore/Tests/Fixtures/bakalari/\(name)"))
}

/// Answers by path and records every request.
private final class FakeWire: BakalariWire, @unchecked Sendable {
    private let lock = NSLock()
    private var log: [BakalariRequest] = []
    private let respond: @Sendable (BakalariRequest) throws -> BakalariAnswer

    init(_ respond: @escaping @Sendable (BakalariRequest) throws -> BakalariAnswer) { self.respond = respond }

    var requests: [BakalariRequest] { lock.withLock { log } }
    var paths: [String] { requests.map(\.url.path) }

    func send(_ request: BakalariRequest) async throws -> BakalariAnswer {
        lock.withLock { log.append(request) }
        try Task.checkCancellation()
        return try respond(request)
    }

    /// The finder and the invented school, `override` first.
    static func school(_ override: @escaping @Sendable (String) throws -> BakalariAnswer? = { _ in nil }) throws -> FakeWire {
        let files = try ["municipality.json", "town.json", "class-list.html", "permanent.html", "actual.html", "next.html"].map(fixture)
        return FakeWire { request in
            let path = request.url.path
            if let answer = try override(path) { return answer }
            let body: Data
            switch true {
            case path.hasSuffix("/municipality"): body = files[0]
            case path.contains("/municipality/"): body = files[1]
            case path.hasSuffix("/Timetable/Public"): body = files[2]
            case path.contains("/Permanent/"): body = files[3]
            case path.contains("/Actual/"): body = files[4]
            case path.contains("/Next/"): body = files[5]
            default: return BakalariAnswer(status: 404)
            }
            return BakalariAnswer(status: 200, body: body)
        }
    }
}

@Suite("Bakaláři app layer")
struct BakalariConnectingTests {
    // MARK: Transport

    @Test func redirectsOnlyInsideTheSchoolAndAtMostTwice() async throws {
        let page = try BakalariRequest.timetable(school, .permanent, classID: "ZB")
        let body = Data("ok".utf8)
        // Inside the folder: followed as a GET with the same headers.
        let hops = FakeWire { request in
            request.url.absoluteString.hasSuffix("/ZB") ? BakalariAnswer(status: 302, location: "ZB/") : BakalariAnswer(status: 200, body: body)
        }
        #expect(try await BakalariClient.send(page, wire: hops) == body)
        #expect(hops.requests.count == 2 && hops.requests[1].headers == page.headers && hops.requests[1].url.absoluteString.hasSuffix("/ZB/"))
        // A third redirect is never sent.
        let loop = FakeWire { request in BakalariAnswer(status: 302, location: request.url.path + "x") }
        await #expect(throws: BakalariError.unreadable) { try await BakalariClient.send(page, wire: loop) }
        #expect(loop.requests.count == 3)
        // Another server, port or scheme: never asked.
        for target in ["https://elsewhere.example/Timetable/Public", "https://bakalari.gymnazium-vzorove.example:8443/", "http://bakalari.gymnazium-vzorove.example/"] {
            let away = FakeWire { _ in BakalariAnswer(status: 301, location: target) }
            await #expect(throws: BakalariError.self, "\(target)") { try await BakalariClient.send(page, wire: away) }
            #expect(away.requests.count == 1, "\(target)")
        }
        let login = FakeWire { _ in BakalariAnswer(status: 302, location: "/Login") }
        await #expect(throws: BakalariError.signInRequired) { try await BakalariClient.send(page, wire: login) }
    }

    @Test func transportErrorsAndCaps() async throws {
        let page = BakalariRequest.classList(school)
        let cases: [(URLError.Code, BakalariError)] = [(.serverCertificateHasBadDate, .certificate), (.serverCertificateUntrusted, .certificate),
                                                        (.secureConnectionFailed, .certificate), (.timedOut, .unreachable),
                                                        (.notConnectedToInternet, .unreachable), (.dataLengthExceedsMaximum, .tooLarge)]
        for (code, expected) in cases {
            await #expect(throws: expected, "\(code)") { try await BakalariClient.send(page, wire: FakeWire { _ in throw URLError(code) }) }
        }
        await #expect(throws: CancellationError.self) { try await BakalariClient.send(page, wire: FakeWire { _ in throw URLError(.cancelled) }) }
        await #expect(throws: BakalariError.invalidAddress) { try await BakalariClient.send(page, wire: FakeWire { _ in throw BakalariLocalAddress() }) }
        // A wire that ignored the cap: the answer is still refused.
        let big = Data(count: BakalariRequest.towns.maxBytes + 1)
        await #expect(throws: BakalariError.tooLarge) { try await BakalariClient.send(.towns, wire: FakeWire { _ in BakalariAnswer(status: 200, body: big) }) }
        for (status, expected) in [(404, BakalariError.notPublished), (403, .signInRequired), (503, .unreachable), (429, .unreachable)] {
            await #expect(throws: expected) { try await BakalariClient.send(page, wire: FakeWire { _ in BakalariAnswer(status: status) }) }
        }
    }

    @Test func resolvedAddresses() async {
        // A lookup that failed, timed out or found nothing never lets a request out; one local address among public ones neither.
        #expect(!PublicAddress.mayConnect(resolved: nil) && !PublicAddress.mayConnect(resolved: []))
        #expect(!PublicAddress.mayConnect(resolved: [[93, 184, 216, 34], [10, 0, 0, 1]]))
        #expect(PublicAddress.mayConnect(resolved: [[93, 184, 216, 34], [0x20, 0x01, 0x48, 0x60, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x88, 0x88]]))
        await #expect(throws: BakalariError.unreachable) {
            try await BakalariClient.send(.towns, wire: FakeWire { _ in throw URLError(.cannotFindHost) })
        }
        for good: [UInt8] in [[93, 184, 216, 34], [1, 1, 1, 1], [172, 32, 0, 1], [100, 128, 0, 1],
                              [0x20, 0x01, 0x48, 0x60, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x88, 0x88],
                              [0, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0, 93, 184, 216, 34],
                              [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 93, 184, 216, 34], [192, 0, 2, 1], [192, 1, 0, 1]] {
            #expect(PublicAddress.isPublic(good), "\(good)")
        }
        for bad: [UInt8] in [[127, 0, 0, 1], [10, 1, 2, 3], [192, 168, 0, 10], [172, 16, 0, 1], [169, 254, 1, 1], [100, 64, 0, 1], [0, 0, 0, 0],
                             [224, 0, 0, 1], [255, 255, 255, 255], [1, 2, 3],
                             [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1], [UInt8](repeating: 0, count: 16),
                             [0xfe, 0x80, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1], [0xfd, 0x12, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1],
                             [0xfc, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1], [0xff, 0x02, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1],
                             [0xfe, 0xc0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1],
                             [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 192, 168, 1, 1], [0, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0, 10, 0, 0, 1],
                             // Shared with ПС-Розклад (SCHOOL_SYNC_ROZKLAD §4a): IETF protocol assignments and local-use NAT64.
                             [192, 0, 0, 8], [192, 0, 0, 170], [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 192, 0, 0, 1],
                             [0, 0x64, 0xff, 0x9b, 0, 1, 0, 0, 0, 0, 0, 0, 93, 184, 216, 34]] {
            #expect(!PublicAddress.isPublic(bad), "\(bad)")
        }
    }

    // MARK: Connect steps

    /// Town → school → class 2.A → groups (A1) → the week found from this and next week → preview.
    @Test func connectFlowToPreview() async throws {
        let wire = try FakeWire.school()
        var steps = BakalariConnecting(wire: wire)
        try await steps.loadTowns()
        #expect(steps.towns.map(\.name) == ["Dolní Vzorovice", "Příkladná Lhota", "Ukázkov n. Vltavou", "Vzorov"])
        steps.townSearch = "vzor"
        #expect(steps.shownTowns.map(\.name) == ["Vzorov", "Dolní Vzorovice"])
        try await steps.chooseTown("Vzorov")
        #expect(steps.step == .school && steps.schools.count == 3)   // the row without an address is left out
        // A row with an http address says so and stays on the list.
        try await steps.chooseSchool(steps.schools.first { $0.address.hasPrefix("http:") }!, today: today)
        #expect(steps.error == .notSecure && steps.step == .school)
        try await steps.chooseSchool(steps.schools.first { $0.name.hasPrefix("Gymnázium") }!, today: today)
        #expect(steps.step == .chooseClass && steps.classes.map(\.name) == ["1.A", "2.A", "2.B", "10.A"] && steps.error == nil)
        try await steps.chooseClass("ZB", today: today)
        #expect(steps.step == .chooseGroups && steps.timetable?.divisions.map(\.key) == ["A1|A2"])
        let division = try #require(steps.timetable?.divisions.first)
        steps.setGroup("A9", in: division)   // not a group of the split: none
        #expect(steps.group(in: division) == nil)
        steps.setGroup("A1", in: division)
        steps.confirmGroups()
        #expect(steps.step == .preview && steps.selection?.weekAnchor != nil)
        let preview = try steps.preview(today: today)
        #expect(preview.snapshot.source == "bakalari" && preview.snapshot.name == "2.A" && preview.snapshot.timetable?.weekCycle?.length == 2)
        #expect(!(preview.snapshot.changes?.items.isEmpty ?? true))
        #expect(preview.lessonsPerDay.map(\.count).reduce(0, +) == preview.snapshot.timetable?.lessons.count)
        // Only GETs of BakalariRequest builders, in this order; one request per step.
        #expect(wire.paths == ["/api/v1/municipality", "/api/v1/municipality/Vzorov", "/Timetable/Public",
                               "/Timetable/Public/Permanent/Class/ZB", "/Timetable/Public/Actual/Class/ZB", "/Timetable/Public/Next/Class/ZB"])
        #expect(wire.requests.allSatisfy { $0.school == nil || $0.school == school })
    }

    @Test func typedAddressAndClosingProblems() async throws {
        var steps = BakalariConnecting(wire: try FakeWire.school())
        steps.address = "http://skola.example"
        try await steps.openAddress(today: today)
        #expect(steps.error == .notSecure && steps.step == .town)
        steps.address = "https://192.168.1.2/"
        try await steps.openAddress(today: today)
        #expect(steps.error == .invalidAddress)
        // A school that shows its timetable only after sign-in, or publishes none: a page of its own.
        let signIn = try fixture("sign-in.html")
        var hidden = BakalariConnecting(wire: try FakeWire.school { _ in BakalariAnswer(status: 200, body: signIn) })
        hidden.address = "bakalari.gymnazium-vzorove.example"
        try await hidden.openAddress(today: today)
        #expect(hidden.step == .problem(.signInRequired))
        var none = BakalariConnecting(wire: try FakeWire.school { _ in BakalariAnswer(status: 404) })
        none.address = "bakalari.gymnazium-vzorove.example"
        try await none.openAddress(today: today)
        #expect(none.step == .problem(.notPublished))
        // Holidays: an empty permanent week.
        let holiday = try fixture("holiday-permanent.html")
        var empty = BakalariConnecting(wire: try FakeWire.school { $0.contains("/Permanent/") ? BakalariAnswer(status: 200, body: holiday) : nil })
        empty.address = "bakalari.gymnazium-vzorove.example"
        try await empty.openAddress(today: today)
        try await empty.chooseClass("ZB", today: today)
        #expect(empty.step == .problem(.empty))
        // Offline: an alert, the step stays.
        var offline = BakalariConnecting(wire: FakeWire { _ in throw URLError(.notConnectedToInternet) })
        try await offline.loadTowns()
        #expect(offline.error == .unreachable && offline.step == .town)
    }

    @Test func cancelStopsAStepWithoutChangingIt() async throws {
        var steps = BakalariConnecting(wire: FakeWire { _ in throw CancellationError() })
        await #expect(throws: CancellationError.self) { try await steps.chooseTown("Vzorov") }
        #expect(steps.step == .town && steps.town == nil && steps.error == nil)
    }

    @Test func datedWeeksThatFailLeaveTheChangesOut() async throws {
        let wire = try FakeWire.school { $0.contains("/Actual/") || $0.contains("/Next/") ? BakalariAnswer(status: 404) : nil }
        var steps = BakalariConnecting(wire: wire, school: school, name: "Gymnázium", selection: nil)
        try await steps.resume(today: today)
        try await steps.chooseClass("ZB", today: today)
        steps.setGroup("A1", in: try #require(steps.timetable?.divisions.first))
        steps.confirmGroups()
        // Nothing says which week is which: the week question.
        #expect(steps.step == .chooseWeek && steps.weekNames == ["L", "S"])
        steps.chooseWeek(2, containing: today)
        let preview = try steps.preview(today: today)
        #expect(steps.step == .preview && preview.snapshot.changes == nil)
    }

    // MARK: Refresh

    private func connected() async throws -> BakalariConnection {
        var steps = BakalariConnecting(wire: try FakeWire.school(), school: school, name: "Gymnázium", selection: nil)
        try await steps.resume(today: today)
        try await steps.chooseClass("ZB", today: today)
        steps.setGroup("A1", in: try #require(steps.timetable?.divisions.first))
        steps.confirmGroups()
        let preview = try steps.preview(today: today)
        return BakalariConnection(school: school, schoolName: "Gymnázium", selection: try #require(steps.selection),
                                  previous: preview.snapshot, at: Date(timeIntervalSince1970: 0))
    }

    /// The user deleted the class's timetable, then chooses the same class again: the connect plans without `previous` (the
    /// timetable is made afresh) instead of the planner's `timetableDeleted` (the shared `previousForConnecting(stored:…)`).
    @Test func deletedTimetableConnectsAgain() async throws {
        let connection = try await connected()
        let snapshot = try #require(connection.previous)
        var db = SampleScenarios.secondary().database
        var clock = HybridLogicalClock(node: 0x5E)
        func apply(_ m: DatabaseMutation) throws {
            clock.receive(db.latestTimestamp, now: SampleScenarios.referenceNow)
            db = try m.apply(to: db, clock: &clock, now: SampleScenarios.referenceNow)
        }
        try apply(.applySchoolSync(previous: nil, current: snapshot, confirmed: true, today: today))
        #expect(SchoolSnapshot.previousForConnecting(stored: snapshot, current: snapshot, database: db, today: today) == snapshot)
        try apply(try #require(TimetableManagement.deleteMutation(connection.timetableID, in: db)))
        #expect(throws: MutationError.self) { try apply(.applySchoolSync(previous: snapshot, current: snapshot, confirmed: true, today: today)) }
        let previous = SchoolSnapshot.previousForConnecting(stored: snapshot, current: snapshot, database: db, today: today)
        #expect(previous == nil)
        try apply(try #require(BakalariConnection.connectMutation(previous: previous, current: snapshot, replacing: nil, today: today) { true }))
        #expect(db.timetables.contains { $0.id == connection.timetableID && !$0.isDeleted })
    }

    @Test func refreshReadsTheSamePages() async throws {
        let connection = try await connected()
        let wire = try FakeWire.school()
        let result = try await BakalariRefresh.run(connection, wire: wire, today: today)
        #expect(result.snapshot.scope == connection.scope && result.selection.classID == "ZB")
        #expect(wire.paths.count == 3)
        // The chosen group is gone: ask again, never silently fewer lessons.
        var gone = connection
        gone.selection.groups = ["A1|A2": "A7"]
        await #expect(throws: BakalariConnection.Problem.groupsChanged) { try await BakalariRefresh.run(gone, wire: try FakeWire.school(), today: today) }
        let holiday = try fixture("holiday-permanent.html")
        let empty = try FakeWire.school { $0.contains("/Permanent/") ? BakalariAnswer(status: 200, body: holiday) : nil }
        await #expect(throws: BakalariConnection.Problem.empty) { try await BakalariRefresh.run(connection, wire: empty, today: today) }
    }

    /// A new school year: (a) the stored ID now shows another class. Nothing is switched: the refresh asks, with the class the ID
    /// shows and the one that now carries the old name.
    @Test func classUnderTheStoredIDRenamedAsksTheUser() async throws {
        let connection = try await connected()   // 2.A = ZB
        let page = String(decoding: try fixture("permanent.html"), as: UTF8.self)
            .replacingOccurrences(of: "2.A", with: "3.A").replacingOccurrences(of: "2.B", with: "2.A")   // ZB = 3.A, ZC = 2.A
        let wire = try FakeWire.school { $0.contains("/Permanent/") ? BakalariAnswer(status: 200, body: Data(page.utf8)) : nil }
        let asked = await #expect(throws: BakalariClassChanged.self) { try await BakalariRefresh.run(connection, wire: wire, today: today) }
        #expect(asked?.suggestions.map(\.id) == ["ZB", "ZC"] && asked?.suggestions.map(\.name) == ["3.A", "2.A"])
        #expect(wire.paths == ["/Timetable/Public/Permanent/Class/ZB"])   // nothing more is read, nothing is applied
    }

    /// (b) the stored ID is gone, the old name is under a new ID: asked, never switched; with no class of that name only
    /// "Choose Another Class" is offered; a school that lists the ID but hides its page is "not published".
    @Test func goneClassIDAsksTheUser() async throws {
        var connection = try await connected()
        connection.selection.classID = "Z9"
        let gone: @Sendable (String) -> BakalariAnswer? = { $0.hasSuffix("/Class/Z9") ? BakalariAnswer(status: 404) : nil }
        let wire = try FakeWire.school(gone)
        let asked = await #expect(throws: BakalariClassChanged.self) { try await BakalariRefresh.run(connection, wire: wire, today: today) }
        #expect(asked?.suggestions.map(\.id) == ["ZB"])
        #expect(wire.paths == ["/Timetable/Public/Permanent/Class/Z9", "/Timetable/Public"])
        connection.selection.className = "9.Z"
        let none = await #expect(throws: BakalariClassChanged.self) { try await BakalariRefresh.run(connection, wire: try FakeWire.school(gone), today: today) }
        #expect(none?.suggestions.isEmpty == true)
        let hidden = try FakeWire.school { $0.contains("/Permanent/") ? BakalariAnswer(status: 404) : nil }
        await #expect(throws: BakalariConnection.Problem.notPublished) { try await BakalariRefresh.run(try await connected(), wire: hidden, today: today) }
    }

    /// Nothing changes before the answer; the answer is the ordinary connect from that class on (groups, preview, Add).
    @Test func classQuestionChangesNothingUntilAnswered() async throws {
        var connection = try await connected()
        let before = connection
        connection.askClass([BakalariPage.SchoolClass(id: "ZC", name: "2.A")], at: Date(timeIntervalSince1970: 2_000))
        #expect(connection.selection == before.selection && connection.previous == before.previous)
        #expect(connection.status.problem == .classChanged && connection.status.isPaused && connection.status.lastSuccess == before.status.lastSuccess)
        #expect(connection.classSuggestions?.map(\.id) == ["ZC"])
        #expect(try JSONDecoder().decode(BakalariConnection.self, from: JSONEncoder().encode(connection)) == connection)
        // The answer: the sheet starts at the class list with the chosen class and goes on as a new connect.
        var answer = BakalariConnecting(wire: try FakeWire.school(), school: school, name: "Gymnázium", selection: connection.selection)
        try await answer.resume(today: today, classID: "ZB")
        #expect(answer.step == .chooseGroups && answer.selection?.classID == "ZB" && answer.selection?.groups == ["A1|A2": "A1"])
        // A later applied refresh clears the question.
        let result = BakalariRefresh.Result(snapshot: try #require(connection.previous), selection: connection.selection)
        _ = connection.recordRefresh(result, applied: .applied, at: Date(timeIntervalSince1970: 3_000))
        #expect(connection.classSuggestions == nil && connection.status.problem == nil)
    }

    /// App-layer safety rules at the level where they are testable (BakalariSync calls exactly these).
    @Test func replaceNeedsTheBackupFirstAndANewerAnswerWithdrawsTheQuestion() async throws {
        let connection = try await connected()
        let snapshot = try #require(connection.previous)
        var copies = 0
        #expect(BakalariConnection.connectMutation(previous: nil, current: snapshot, replacing: nil, today: today) { copies += 1; return false } != nil)
        #expect(copies == 0)   // Add writes no copy
        #expect(BakalariConnection.connectMutation(previous: nil, current: snapshot, replacing: connection.timetableID, today: today) {
            copies += 1; return false } == nil)   // no copy, nothing replaced
        #expect(BakalariConnection.connectMutation(previous: nil, current: snapshot, replacing: connection.timetableID, today: today) {
            copies += 1; return true } != nil && copies == 2)
        // Apply Anyway applies only the answer it asked about, once; a newer answer withdraws the question.
        let first = BakalariRefresh.Result(snapshot: snapshot, selection: connection.selection)
        var pending = BakalariPendingAnswer()
        pending.ask(first)
        let askedFirst = pending.id
        pending.withdraw()
        var second = first
        second.selection.groups = [:]
        pending.ask(second)
        #expect(pending.take(asked: askedFirst) == nil && pending.isWaiting)
        let askedSecond = pending.id
        #expect(pending.take(asked: askedSecond)?.selection.groups == [:] && !pending.isWaiting)
        #expect(pending.take(asked: askedSecond) == nil)
    }

    /// A new school year: the school renames ZB "2.A" to "3.A" and gives "2.A" to ZC. (1) Answering with 3.A (same ID) keeps the one
    /// timetable, its lesson IDs and the user's notes; (2) connecting ZC "2.A" afterwards makes a NEW timetable and leaves the first
    /// untouched (the scope is the class ID, never the name).
    @Test func renamedClassKeepsItsTimetableAndTheOldNameIsAnotherClass() async throws {
        let connection = try await connected()   // ZB "2.A"
        let files = try ["class-list.html", "permanent.html", "actual.html", "next.html"].map { String(decoding: try fixture($0), as: UTF8.self) }
            .map { $0.replacingOccurrences(of: "2.A", with: "3.A").replacingOccurrences(of: "2.B", with: "2.A") }   // ZB 3.A, ZC 2.A
        let zcPage = files[1].replacingOccurrences(of: "selected=\"selected\"", with: "").replacingOccurrences(of: "value=\"ZC\"", with: "value=\"ZC\" selected")
        let newYear = try FakeWire.school { path in
            if path.contains("/Class/ZC") { return path.contains("/Permanent/") ? BakalariAnswer(status: 200, body: Data(zcPage.utf8)) : BakalariAnswer(status: 404) }
            let file = path.hasSuffix("/Timetable/Public") ? 0 : path.contains("/Permanent/") ? 1 : path.contains("/Actual/") ? 2 : path.contains("/Next/") ? 3 : nil
            return file.map { BakalariAnswer(status: 200, body: Data(files[$0].utf8)) }
        }
        let asked = await #expect(throws: BakalariClassChanged.self) { try await BakalariRefresh.run(connection, wire: newYear, today: today) }
        #expect(asked?.suggestions.map(\.id) == ["ZB", "ZC"])

        var db = SampleScenarios.secondary().database
        var clock = HybridLogicalClock(node: 0x5C)
        func apply(_ m: DatabaseMutation) throws {
            clock.receive(db.latestTimestamp, now: SampleScenarios.referenceNow)
            db = try m.apply(to: db, clock: &clock, now: SampleScenarios.referenceNow)
        }
        let first = try #require(connection.previous)
        try apply(.applySchoolSync(previous: nil, current: first, confirmed: true, today: today))
        let timetable = connection.timetableID
        var noted = try #require(db.lessons.first { $0.timetableID == timetable && !$0.isDeleted })
        noted.notes = "Bring the atlas"
        try apply(.upsert(noted))
        let bakalari = { db.timetables.filter { !$0.isDeleted } }

        // (1) The answer 3.A (same ID): same scope, same timetable, same lesson IDs, the note stays.
        var same = BakalariConnecting(wire: newYear, school: school, name: "Gymnázium", selection: connection.selection)
        try await same.resume(today: today, classID: "ZB")
        #expect(same.step == .chooseGroups && same.selection?.groups == connection.selection.groups && same.selection?.className == "3.A")
        same.confirmGroups()
        let renamed = try same.preview(today: today).snapshot
        #expect(renamed.scope == connection.scope && renamed.name == "3.A")
        #expect(renamed.timetable?.lessons.map(\.externalID) == first.timetable?.lessons.map(\.externalID))
        let before = bakalari().count
        try apply(.applySchoolSync(previous: first, current: renamed, confirmed: true, today: today))
        #expect(bakalari().count == before && db.lessons.first { $0.id == noted.id }?.notes == "Bring the atlas")
        let firstLessons = db.lessons.filter { $0.timetableID == timetable }

        // (2) Another class with the old name: another scope, a new timetable; the first is untouched.
        var other = BakalariConnecting(wire: newYear, school: school, name: "Gymnázium", selection: nil)
        try await other.resume(today: today)
        try await other.chooseClass("ZC", today: today)
        other.confirmGroups()
        let second = try other.preview(today: today).snapshot
        #expect(second.name == "2.A" && second.scope != connection.scope && second.scope.hasSuffix("|classID:ZC"))
        try apply(.applySchoolSync(previous: nil, current: second, confirmed: true, today: today))
        let secondID = SchoolSyncPlanner.timetableID(source: BakalariConnection.source, scope: second.scope)
        #expect(secondID != timetable && db.timetables.contains { $0.id == secondID && !$0.isDeleted })
        #expect(db.lessons.filter { $0.timetableID == timetable } == firstLessons)
    }

    /// While "Which class are you in now?" is open, a failed refresh never replaces it (automatic refresh stays paused); a
    /// refresh that reads the stored class again clears it.
    @Test func failedRefreshKeepsTheClassQuestion() async throws {
        var connection = try await connected()
        let start = Date(timeIntervalSince1970: 5_000)
        connection.askClass([BakalariPage.SchoolClass(id: "ZB", name: "3.A")], at: start)
        for problem in [BakalariConnection.Problem.unreachable, .unreadable, .certificate, .notPublished] {
            let recorded = connection.recordFailure(problem, appActive: true, at: start + 60)
            #expect(recorded && connection.status.problem == .classChanged && connection.classSuggestions?.count == 1, "\(problem)")
        }
        #expect(connection.status.isPaused && connection.status.lastAttempt == start + 60)
        let suspended = connection.recordFailure(.unreachable, appActive: false, at: start + 120)
        #expect(!suspended && connection.status.lastAttempt == start + 60)
        let result = BakalariRefresh.Result(snapshot: try #require(connection.previous), selection: connection.selection)
        _ = connection.recordRefresh(result, applied: .applied, at: start + 180)
        #expect(connection.status.problem == nil && connection.classSuggestions == nil && !connection.status.isPaused)
        // A file written with the short-lived `scopeName` still loads (the key is ignored).
        let stored = #"{"classID":"ZB","className":"3.A","scopeName":"2.A","groups":{}}"#
        #expect(try JSONDecoder().decode(BakalariTimetable.Selection.self, from: Data(stored.utf8)).classID == "ZB")
    }

    @Test func refreshStateEmptyNeverPauses() async throws {
        var connection = try await connected()
        let start = Date(timeIntervalSince1970: 1_000_000)
        for hour in 0..<5 {
            let recorded = connection.recordFailure(.empty, appActive: true, at: start + Double(hour) * 21_600)
            #expect(recorded)
        }
        #expect(!connection.status.isPaused && connection.status.failures == 0 && connection.status.problem == .empty)
        // An empty week writes nothing: the last applied snapshot and the choices stay as they were.
        let fresh = try await connected()
        #expect(connection.previous == fresh.previous && connection.selection == fresh.selection)
        #expect(connection.status.isDue(now: start + 5 * 21_600))
        // Offline while the app is not in front: not recorded.
        let suspended = connection.recordFailure(.unreachable, appActive: false, at: start)
        #expect(!suspended)
        for _ in 0..<3 { connection.recordFailure(.unreachable, appActive: true, at: start) }
        #expect(connection.status.isPaused)
        var moved = try await connected()
        moved.recordFailure(.moved, appActive: true, at: start)
        #expect(moved.status.isPaused && moved.status.failures == 0)
        for problem in BakalariConnection.Problem.allCases { #expect(problem.l10nKey.hasPrefix("bakalari.") || problem == .timetableDeleted) }
        // A much smaller answer is asked, not applied; a later success clears everything.
        let result = BakalariRefresh.Result(snapshot: try #require(moved.previous), selection: moved.selection)
        let asks = moved.recordRefresh(result, applied: .suspicious, at: start)
        let asksAgain = moved.recordRefresh(result, applied: .applied, at: start)
        #expect(asks && !asksAgain && moved.status.problem == nil && !moved.status.isPaused)
        #expect(try JSONDecoder().decode(BakalariConnection.self, from: JSONEncoder().encode(moved)) == moved)
    }

    @Test func everyKeyTheAppLayerGivesIsInTheCatalog() {
        let keys = BakalariConnection.Problem.allCases.map(\.l10nKey) + BakalariConnecting.closing.map(BakalariConnecting.problemTitleKey)
            + BakalariError.allCases.map(\.l10nKey)
        let missing = keys.filter { EnglishCatalog.values[$0] == nil }
        #expect(missing.isEmpty, "Missing from Localizable.xcstrings: \(missing)")
    }

    @Test func findYourUniversityOffersBakalariUnderCzechia() {
        let czech = CalendarLinkGuide.connectors(in: .cz)
        #expect(czech.count == 1 && czech[0].system == .bakalari && czech[0].offerKey == "bakalari.offer")
        #expect(CalendarLinkGuide.connectors(in: .cz, matching: "bakalari").count == 1)
        #expect(CalendarLinkGuide.connectors(in: .cz, matching: "škola").count == 1)
        #expect(!CalendarLinkGuide.connectors(in: .sk).contains { $0.system == .bakalari })
        #expect(EnglishCatalog.values["bakalari.offer"] != nil)
    }

    /// The screenshot fixture drives the real steps to every screen (a broken fixture would show an error in CI pictures).
    @Test func fixtureWireReachesEveryScreen() async throws {
        let wire = BakalariFixtureWire(today: today, delay: .zero)
        var steps = BakalariConnecting(wire: wire)
        try await steps.loadTowns()
        try await steps.chooseTown(BakalariFixtureWire.town)
        try await steps.chooseSchool(try #require(steps.schools.first { $0.name == BakalariFixtureWire.schoolName }), today: today)
        try await steps.chooseClass("ZB", today: today)
        #expect(steps.step == .chooseGroups, "\(String(describing: steps.error))")
        steps.setGroup("A1", in: try #require(steps.timetable?.divisions.first))
        steps.confirmGroups()
        #expect(steps.step == .preview)
        let preview = try steps.preview(today: today)
        #expect(preview.lessonsPerDay.count == 5 && preview.leftOut.total == 0 && (preview.snapshot.changes?.items.count ?? 0) >= 2)
        var week = BakalariConnecting(wire: BakalariFixtureWire(mode: .noDatedWeeks, today: today, delay: .zero), school: school, name: "G", selection: nil)
        try await week.resume(today: today)
        try await week.chooseClass("ZB", today: today)
        week.confirmGroups()
        #expect(week.step == .chooseWeek)
        for (mode, expected) in [(BakalariFixtureWire.Mode.signIn, BakalariError.signInRequired), (.notPublished, .notPublished)] {
            var closed = BakalariConnecting(wire: BakalariFixtureWire(mode: mode, today: today, delay: .zero), school: school, name: "G", selection: nil)
            try await closed.resume(today: today)
            #expect(closed.step == .problem(expected))
        }
        // The route's way: town, then a school that publishes nothing ends on its own page, not on a list still loading.
        var hidden = BakalariConnecting(wire: BakalariFixtureWire(mode: .notPublished, today: today, delay: .zero))
        try await hidden.loadTowns()
        try await hidden.chooseTown(BakalariFixtureWire.town)
        #expect(hidden.step == .school && hidden.schools.count == 3)
        try await hidden.chooseSchool(try #require(hidden.schools.first { $0.name == BakalariFixtureWire.schoolName }), today: today)
        #expect(hidden.step == .problem(.notPublished) && hidden.error == .notPublished)
        var empty = BakalariConnecting(wire: BakalariFixtureWire(mode: .empty, today: today, delay: .zero), school: school, name: "G", selection: nil)
        try await empty.resume(today: today)
        try await empty.chooseClass("ZB", today: today)
        #expect(empty.step == .problem(.empty))
    }
}

private extension FakeWire {
    func respondSync(_ request: BakalariRequest) throws -> BakalariAnswer { try respond(request) }
}

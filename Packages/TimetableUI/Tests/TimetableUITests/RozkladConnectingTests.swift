import Foundation
import Testing
import TimetableCore
@testable import TimetableUI

// SCHOOL_SYNC_ROZKLAD §4, §4a, §5a: the transport rules, the connect steps, the refresh decisions and state, with the invented
// server of `RozkladFixtureWire` ("Прикладний університет", `dekanat.example`). No network; `now` is fixed (no wall clock).

private let now = ISO8601DateFormatter().date(from: "2027-03-24T08:00:00Z")!   // Wednesday 24 March 2027, 10:00 in Kyiv
private let university = try! RozkladUniversity(address: RozkladFixtureWire.address)

/// Answers with `respond` and records every request.
private final class FakeWire: RozkladWire, @unchecked Sendable {
    private let lock = NSLock()
    private var log: [RozkladRequest] = []
    private let respond: @Sendable (RozkladRequest) throws -> RozkladReply

    init(_ respond: @escaping @Sendable (RozkladRequest) throws -> RozkladReply) { self.respond = respond }

    var requests: [RozkladRequest] { lock.withLock { log } }

    func send(_ request: RozkladRequest) async throws -> RozkladReply {
        lock.withLock { log.append(request) }
        try Task.checkCancellation()
        return try respond(request)
    }
}

private func fixture(_ mode: RozkladFixtureWire.Mode = .published) -> RozkladFixtureWire { RozkladFixtureWire(mode: mode, delay: .zero) }

private func database() -> TabulaDatabase { SampleScenarios.secondary().database }

private func apply(_ mutation: DatabaseMutation, to db: inout TabulaDatabase) throws {
    var clock = HybridLogicalClock(node: 0x5D)
    clock.receive(db.latestTimestamp, now: SampleScenarios.referenceNow)
    db = try mutation.apply(to: db, clock: &clock, now: SampleScenarios.referenceNow)
}

/// Address → group КН-21 → subgroup 2 hidden → preview.
private func connecting(_ wire: any RozkladWire = fixture()) async throws -> RozkladConnecting {
    var steps = RozkladConnecting(wire: wire)
    steps.address = "https://dekanat.example/cgi-bin/timetable_cgi.php?n=700"
    try await steps.openAddress()
    let group = try #require(steps.groups.first { $0.id == RozkladFixtureWire.groupID })
    try await steps.chooseGroup(group, now: now)
    return steps
}

/// A connection applied into the sample database.
private func connected(_ db: inout TabulaDatabase) async throws -> RozkladConnection {
    var steps = try await connecting()
    steps.setHidden("підгр. 2", true)
    steps.confirmSubgroups()
    let preview = try steps.preview(stored: nil, database: db, now: now)
    let fetched = try #require(steps.fetched), selection = try #require(steps.selection)
    try apply(.applyRozklad(fetched, stored: nil, selection: selection, now: now, confirmed: true), to: &db)
    return RozkladConnection(university: university, selection: selection, previous: preview.snapshot, at: now)
}

@Suite("ПС-Розклад app layer")
struct RozkladConnectingTests {
    // MARK: Transport

    @Test func redirectsOnlyToTheSameRequestAndAtMostTwice() async throws {
        let request = RozkladRequest.groupList(university)
        let query = try #require(request.url.query)
        let reordered = "https://dekanat.example/cgi-bin/timetable_export.cgi?" + query.split(separator: "&").reversed().joined(separator: "&")
        let body = Data(#"{"psrozklad_export":{"departments":[{"name":"Ф","objects":[{"name":"КН-21","ID":"-1021"}]}],"code":"0"}}"#.utf8)
        let hop = FakeWire { $0.url.absoluteString == reordered ? RozkladReply(status: 200, body: body) : RozkladReply(status: 302, location: reordered) }
        #expect(try RozkladGroup.list(answer: try await RozkladClient.send(request, wire: hop)).map(\.id) == ["-1021"])
        #expect(hop.requests.count == 2 && hop.requests[1].headers == request.headers)
        let loop = FakeWire { _ in RozkladReply(status: 302, location: reordered) }
        await #expect(throws: RozkladError.unreadable) { try await RozkladClient.send(request, wire: loop) }
        #expect(loop.requests.count == 3)
        for target in ["https://other.example/cgi-bin/timetable_export.cgi?" + query, "https://dekanat.example/cgi-bin/timetable_export.cgi?req_type=obj_list",
                       "http://dekanat.example/cgi-bin/timetable_export.cgi?" + query] {
            let away = FakeWire { _ in RozkladReply(status: 301, location: target) }
            await #expect(throws: RozkladError.self, "\(target)") { try await RozkladClient.send(request, wire: away) }
            #expect(away.requests.count == 1, "\(target)")
        }
    }

    @Test func transportErrorsAndCaps() async throws {
        let request = RozkladRequest.groupList(university)
        for (code, expected) in [(URLError.Code.serverCertificateHasBadDate, RozkladError.certificate), (.secureConnectionFailed, .certificate),
                                 (.timedOut, .unreachable), (.cannotFindHost, .unreachable), (.dataLengthExceedsMaximum, .tooLarge)] {
            await #expect(throws: expected, "\(code)") { try await RozkladClient.send(request, wire: FakeWire { _ in throw URLError(code) }) }
        }
        await #expect(throws: CancellationError.self) { try await RozkladClient.send(request, wire: FakeWire { _ in throw URLError(.cancelled) }) }
        await #expect(throws: RozkladError.invalidAddress) { try await RozkladClient.send(request, wire: FakeWire { _ in throw LocalAddressRefused() }) }
        let big = Data(count: RozkladAnswer.maxBytes + 1)
        await #expect(throws: RozkladError.tooLarge) { try await RozkladClient.send(request, wire: FakeWire { _ in RozkladReply(status: 200, body: big) }) }
        for (status, expected) in [(404, RozkladError.notPublished), (403, .notPublished), (503, .unreachable), (429, .unreachable)] {
            await #expect(throws: expected) { try await RozkladClient.send(request, wire: FakeWire { _ in RozkladReply(status: status) }) }
        }
    }

    @Test func sharedAddressCheckRefusesTheNewRanges() {
        #expect(!PublicAddress.isPublic([192, 0, 0, 9]) && PublicAddress.isPublic([192, 0, 2, 1]))
        #expect(!PublicAddress.isPublic([0, 0x64, 0xff, 0x9b, 0, 1, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1]))
        #expect(PublicAddress.isPublic([0, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1]))
        #expect(!PublicAddress.mayConnect(resolved: [[1, 1, 1, 1], [192, 0, 0, 1]]))
    }

    // MARK: Connect steps

    @Test func connectFlowToPreview() async throws {
        var steps = try await connecting()
        #expect(steps.university == university && steps.groups.count == 46)
        #expect(steps.step == .chooseSubgroups && steps.subgroups == ["Збірна група КН-21, КН-22", "підгр. 1", "підгр. 2"])
        // The search narrows a long list; no more than `shownLimit` rows are ever shown.
        steps.groupSearch = "ек"
        #expect(steps.shownGroups.total == 40 && steps.shownGroups.groups.count == 40)
        steps.groupSearch = "кн 21"
        #expect(steps.shownGroups.groups.map(\.name) == ["КН-21", "КН-21з"])
        // The names folded once give what the core's plain search gives.
        for text in ["", "ек 1", "КН", "з", "пм-1", "nothing"] {
            steps.groupSearch = text
            #expect(steps.shownGroups.groups == Array(RozkladGroup.search(steps.groups, text: text).prefix(RozkladConnecting.shownLimit)), "\(text)")
        }
        steps.setHidden("підгр. 2", true)
        steps.setHidden("not in the answer", true)
        #expect(steps.isHidden("підгр. 2") && steps.selection?.hiddenGroups == ["підгр. 2"])
        steps.confirmSubgroups()
        #expect(steps.step == .preview)
        let preview = try steps.preview(stored: nil, database: database(), now: now)
        #expect(preview.snapshot.scope == "dekanat.example|group:-1021" && preview.snapshot.name == "КН-21" && !preview.hasNoLessons)
        #expect(preview.sync.leftOut.hidden > 0 && preview.sync.leftOut.noTime > 0 && preview.sync.leftOut.borrowedTimes > 0)
        #expect(preview.sync.leftOut.texts.map(\.key) == [RozkladTimetable.noTimeKey, RozkladTimetable.borrowedTimesKey])
        #expect(!preview.lessonsPerDay.isEmpty && preview.lessonsPerDay.allSatisfy { $0.day >= preview.sync.today })
        #expect(preview.cancelled == 1)
        // Choosing the same group again keeps the hidden subgroup.
        let group = try #require(steps.groups.first { $0.id == RozkladFixtureWire.groupID })
        try await steps.chooseGroup(group, now: now)
        #expect(steps.selection?.hiddenGroups == ["підгр. 2"])
    }

    @Test func problemsGetAPageOrAnAlert() async throws {
        var hidden = RozkladConnecting(wire: fixture(.notPublished))
        hidden.address = RozkladFixtureWire.address
        try await hidden.openAddress()
        #expect(hidden.step == .problem(.notPublished))
        var plain = RozkladConnecting(wire: fixture())
        plain.address = "http://dekanat.example/"
        try await plain.openAddress()
        #expect(plain.step == .problem(.notSecure))
        var local = RozkladConnecting(wire: fixture())
        local.address = "192.168.1.10"
        try await local.openAddress()
        #expect(local.step == .address && local.error == .invalidAddress)
        var offline = RozkladConnecting(wire: fixture(.offline))
        offline.address = RozkladFixtureWire.address
        try await offline.openAddress()
        #expect(offline.step == .address && offline.error == .unreachable)
        // A first connect without lessons says so, and Add applies it anyway.
        var empty = try await connecting(fixture(.empty))
        #expect(empty.step == .preview && empty.subgroups.isEmpty)
        let preview = try empty.preview(stored: nil, database: database(), now: now)
        #expect(preview.hasNoLessons && (preview.snapshot.timetable?.lessons.isEmpty ?? false))
        empty.groupSearch = ""
        for key in RozkladConnecting.closing.map(RozkladConnecting.problemTitleKey) { #expect(EnglishCatalog.values[key] != nil, "\(key)") }
    }

    @Test func cancelStopsAStepWithoutChangingIt() async throws {
        var steps = RozkladConnecting(wire: FakeWire { _ in throw CancellationError() })
        steps.address = RozkladFixtureWire.address
        await #expect(throws: CancellationError.self) { try await steps.openAddress() }
        #expect(steps.step == .address && steps.groups.isEmpty && steps.error == nil)
    }

    // MARK: Refresh

    @Test func refreshAppliesAndKeepsTheTimetable() async throws {
        var db = database()
        var connection = try await connected(&db)
        #expect(db.timetables.contains { $0.id == connection.timetableID && !$0.isDeleted })
        let fetched = try await RozkladRefresh.fetch(university, groupID: connection.selection.groupID, wire: fixture(), now: now + 3_600)
        guard case .apply(let sync) = RozkladRefresh.decide(fetched, connection: connection, database: db, now: now + 3_600) else {
            Issue.record("expected apply"); return
        }
        let before = db.lessons.filter { $0.timetableID == connection.timetableID && !$0.isDeleted }.count
        try apply(.applyRozklad(fetched, stored: connection.previous, selection: connection.selection, now: now + 3_600), to: &db)
        #expect(db.lessons.filter { $0.timetableID == connection.timetableID && !$0.isDeleted }.count == before)
        let asks = connection.recordRefresh(sync, applied: .applied, at: now + 3_600)
        #expect(!asks && connection.previous == sync.snapshot)
        #expect(try JSONDecoder().decode(RozkladConnection.self, from: JSONEncoder().encode(connection)) == connection)
    }

    /// The server renames the group: nothing is applied, the question waits; failures never replace it; only "Use the New Name"
    /// changes the stored name, and the same ID keeps the same timetable.
    @Test func renamedGroupIsAQuestionNeverASwitch() async throws {
        var db = database()
        var connection = try await connected(&db)
        let timetable = connection.timetableID
        let fetched = try await RozkladRefresh.fetch(university, groupID: connection.selection.groupID, wire: fixture(.renamed), now: now)
        guard case .renamed(let name) = RozkladRefresh.decide(fetched, connection: connection, database: db, now: now) else {
            Issue.record("expected the rename question"); return
        }
        #expect(name == RozkladFixtureWire.renamedName)
        connection.askRename(name, at: now)
        #expect(connection.status.isPaused && connection.selection.groupName == RozkladFixtureWire.groupName)
        for problem in [RozkladConnection.Problem.unreachable, .busy, .notPublished] {
            #expect(connection.recordFailure(problem, appActive: true, at: now + 60) && connection.status.problem == .groupRenamed)
        }
        let suspended = connection.recordFailure(.unreachable, appActive: false, at: now + 120)
        #expect(!suspended)
        #expect(connection.acceptRename() && connection.selection.groupName == name && connection.timetableID == timetable)
        let again = connection.acceptRename()
        #expect(!again)
        guard case .apply = RozkladRefresh.decide(fetched, connection: connection, database: db, now: now) else {
            Issue.record("the renamed group reads again"); return
        }
    }

    @Test func muchSmallerAnswerAsksAndHolidaysWriteNothing() async throws {
        var db = database()
        var connection = try await connected(&db)
        // Term time, stored lessons from today on, an empty answer: ask (nothing changes until Apply Anyway).
        let empty = try await RozkladRefresh.fetch(university, groupID: connection.selection.groupID, wire: fixture(.empty), now: now)
        guard case .ask = RozkladRefresh.decide(empty, connection: connection, database: db, now: now) else { Issue.record("expected ask"); return }
        guard case .apply = RozkladRefresh.decide(empty, connection: connection, database: db, now: now, confirmed: true) else {
            Issue.record("Apply Anyway applies"); return
        }
        var pending = RozkladPendingAnswer()
        pending.ask(empty)
        let asked = pending.id
        let stranger = pending.take(asked: UUID()), taken = pending.take(asked: asked)
        #expect(stranger == nil && taken == empty && !pending.isWaiting)
        // Two months later every stored lesson is past: an empty answer is the holidays, nothing is written, refresh goes on.
        let later = now + 60 * 86_400
        let holidays = try await RozkladRefresh.fetch(university, groupID: connection.selection.groupID, wire: fixture(.empty), now: later)
        guard case .holidays = RozkladRefresh.decide(holidays, connection: connection, database: db, now: later) else {
            Issue.record("expected holidays"); return
        }
        let unchanged = db
        try apply(.applyRozklad(holidays, stored: connection.previous, selection: connection.selection, now: later), to: &db)
        #expect(db.lessons == unchanged.lessons && db.timetables == unchanged.timetables)
        connection.recordHolidays(at: later)
        #expect(connection.noLessonsInPeriod && !connection.status.isPaused && connection.status.failures == 0)
        #expect(connection.status.isDue(now: later + 7 * 3_600))
    }

    /// A request for another group than the stored connection is a programming error: nothing is written.
    @Test func mismatchedRequestIsMisuse() async throws {
        var db = database()
        let connection = try await connected(&db)
        let other = try await RozkladRefresh.fetch(university, groupID: "-1022", wire: fixture(), now: now)
        guard case .misuse = RozkladRefresh.decide(other, connection: connection, database: db, now: now) else { Issue.record("expected misuse"); return }
        let before = db
        #expect(throws: MutationError.self) {
            try apply(.applyRozklad(other, stored: connection.previous, selection: connection.selection, now: now), to: &db)
        }
        #expect(db.lessons == before.lessons)
    }

    /// The student's own room and note on a school lesson survive a refresh that brings the same lesson again.
    @Test func studentChangesSurviveARefresh() async throws {
        var db = database()
        let connection = try await connected(&db)
        let today = RozkladRequest.today(at: now)
        var lesson = try #require(db.lessons.first { lesson in
            guard case .range(let days) = lesson.validity else { return false }
            return lesson.timetableID == connection.timetableID && !lesson.isDeleted && days.start > today && lesson.room != nil
        })
        lesson.room = "Моя аудиторія 7"
        lesson.notes = "Взяти ноутбук"
        try apply(.upsert(lesson), to: &db)
        let later = now + 3_600
        let fetched = try await RozkladRefresh.fetch(university, groupID: connection.selection.groupID, wire: fixture(), now: later)
        guard case .apply = RozkladRefresh.decide(fetched, connection: connection, database: db, now: later) else { Issue.record("expected apply"); return }
        try apply(.applyRozklad(fetched, stored: connection.previous, selection: connection.selection, now: later), to: &db)
        let after = try #require(db.lessons.first { $0.id == lesson.id })
        #expect(!after.isDeleted && after.room == "Моя аудиторія 7" && after.notes == "Взяти ноутбук")
    }

    /// Killed between the database save and the connection file save: the next refresh plans with the older snapshot against a
    /// database that already has the newer answer. No lesson twice, none lost: the same as the run that was not interrupted.
    @Test func refreshAfterAKillBetweenTheTwoSavesNeitherDuplicatesNorLoses() async throws {
        var db = database()
        let connection = try await connected(&db)
        let week = now + 7 * 86_400
        let fetched = try await RozkladRefresh.fetch(university, groupID: connection.selection.groupID, wire: fixture(), now: week)
        var clean = db
        guard case .apply(let sync) = RozkladRefresh.decide(fetched, connection: connection, database: clean, now: week) else {
            Issue.record("expected apply"); return
        }
        try apply(.applyRozklad(fetched, stored: connection.previous, selection: connection.selection, now: week), to: &clean)
        var recorded = connection
        _ = recorded.recordRefresh(sync, applied: .applied, at: week)
        // Interrupted: the database has the answer, the file still names the older snapshot; the next refresh repeats it.
        try apply(.applyRozklad(fetched, stored: connection.previous, selection: connection.selection, now: week), to: &db)
        guard case .apply = RozkladRefresh.decide(fetched, connection: connection, database: db, now: week + 60) else {
            Issue.record("the repeat applies"); return
        }
        try apply(.applyRozklad(fetched, stored: connection.previous, selection: connection.selection, now: week + 60), to: &db)
        try apply(.applyRozklad(fetched, stored: recorded.previous, selection: recorded.selection, now: week + 60), to: &clean)
        func live(_ db: TabulaDatabase) -> [Lesson] { db.lessons.filter { $0.timetableID == connection.timetableID && !$0.isDeleted } }
        let lessons = live(db)
        #expect(Set(lessons.map(\.id)).count == lessons.count)
        #expect(Set(lessons.map { "\($0.validity)|\($0.slot)|\($0.subjectID)|\($0.room ?? "")" }).count == lessons.count)
        #expect(Set(lessons.map(\.id)) == Set(live(clean).map(\.id)) && !lessons.isEmpty)
        #expect(db.overrides.filter { !$0.isDeleted }.count == clean.overrides.filter { !$0.isDeleted }.count)
    }

    /// The user deletes the connection's timetable: a refresh says so (pausing, nothing written), and Choose Group with the same
    /// group connects again (no `previous`: the timetable is made afresh), never a planner refusal.
    @Test func deletedTimetableConnectsAgain() async throws {
        var db = database()
        let connection = try await connected(&db)
        try apply(try #require(TimetableManagement.deleteMutation(connection.timetableID, in: db)), to: &db)
        let fetched = try await RozkladRefresh.fetch(university, groupID: connection.selection.groupID, wire: fixture(), now: now)
        guard case .failed(.timetableDeleted) = RozkladRefresh.decide(fetched, connection: connection, database: db, now: now) else {
            Issue.record("expected timetableDeleted"); return
        }
        #expect(RozkladConnection.Problem.timetableDeleted.pausesRefresh)
        var steps = RozkladConnecting(wire: fixture(), university: university, selection: connection.selection)
        try await steps.resume()
        try await steps.chooseGroup(try #require(steps.groups.first { $0.id == connection.selection.groupID }), now: now)
        #expect(steps.selection?.hiddenGroups == connection.selection.hiddenGroups)
        let again = try #require(steps.fetched)
        let stored = RozkladConnecting.stored(forConnecting: again, selection: connection.selection, connection: connection, database: db, now: now)
        #expect(stored == nil)
        let preview = try steps.preview(stored: stored, database: db, now: now)
        try apply(.applyRozklad(again, stored: stored, selection: connection.selection, now: now, confirmed: true), to: &db)
        #expect(db.timetables.contains { $0.id == connection.timetableID && !$0.isDeleted })
        #expect(db.lessons.filter { $0.timetableID == connection.timetableID && !$0.isDeleted }.count == preview.snapshot.timetable?.lessons.count)
        // With the timetable back, the same group's next connect uses the file's snapshot again.
        #expect(RozkladConnecting.stored(forConnecting: again, selection: connection.selection, connection: connection, database: db, now: now)
                == connection.previous)
    }

    @Test func replaceNeedsTheBackupFirst() async throws {
        var db = database()
        let steps = try await connecting()
        let fetched = try #require(steps.fetched), selection = try #require(steps.selection)
        let old = try #require(db.timetables.first { !$0.isDeleted }).id
        var copies = 0
        #expect(DatabaseMutation.connecting(replacing: nil, writeBackup: { copies += 1; return false }) {
            .applyRozklad(fetched, stored: nil, selection: selection, now: now, confirmed: true) } != nil && copies == 0)
        #expect(DatabaseMutation.connecting(replacing: old, writeBackup: { copies += 1; return false }) {
            .applyRozklad(fetched, stored: nil, selection: selection, now: now, replacing: old, confirmed: true) } == nil && copies == 1)
        let replace = try #require(DatabaseMutation.connecting(replacing: old, writeBackup: { copies += 1; return true }) {
            .applyRozklad(fetched, stored: nil, selection: selection, now: now, replacing: old, confirmed: true) })
        try apply(replace, to: &db)
        let id = SchoolSyncPlanner.timetableID(source: RozkladConnection.source, scope: RozkladConnection.scope(university, groupID: selection.groupID))
        #expect(db.settings.activeTimetableID == id && !db.timetables.contains { $0.id == old && !$0.isDeleted })
    }

    @Test func stateKeysAndEntries() {
        for problem in RozkladConnection.Problem.allCases {
            #expect(EnglishCatalog.values[problem.l10nKey] != nil, "\(problem)")
        }
        let paused = RozkladConnection.Problem.allCases.filter(\.pausesRefresh)
        #expect(Set(paused) == [.invalidAddress, .notSecure, .moved, .notPublished, .groupNotFound, .groupRenamed, .timetableDeleted])
        let keys = RozkladTimetable.allL10nKeys + ["rozklad.offer", "rozklad.name"]
        #expect(keys.filter { EnglishCatalog.values[$0] == nil }.isEmpty)
        let ukraine = CalendarLinkGuide.connectors(in: .ua)
        #expect(ukraine.count == 1 && ukraine[0].system == .rozklad && ukraine[0].offerKey == "rozklad.offer")
        #expect(CalendarLinkGuide.connectors(in: .ua, matching: "розклад").count == 1)
        #expect(!CalendarLinkGuide.connectors(in: .sk).contains { $0.system == .rozklad })
        #expect(CalendarLinkGuide.Country.suggested(region: nil, language: "uk") == .ua)
    }
}

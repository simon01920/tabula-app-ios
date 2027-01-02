import Foundation
import Testing
@testable import TimetableCore

/// `Lesson.link` (DOMAIN_MODEL §3.5, SCHOOL_SYNC §2): the trust-boundary check, the store, backups, iCloud records, older
/// builds, the field-level merge, share links (never carried) and what the school-sync planner writes.
@Suite("Lesson link")
struct OnlineLessonLinkTests {
    typealias F = AbsenceFixture
    typealias T = SchoolSyncPlannerTests
    typealias P = PlannerPastPreviousTests

    static let meet = "https://meet.example/j/123?pwd=invented"

    static func linked(_ db: TabulaDatabase, _ link: String?) -> TabulaDatabase {
        var db = db
        db.lessons[db.lessons.firstIndex { $0.id == F.seminar }!].link = link
        return db
    }

    // MARK: Validation

    @Test func onlyAbsoluteHTTPSLinksPass() {
        let path = "https://meet.example/"
        let kept = [Self.meet, "HTTPS://Meet.Example/A", "https://xn--e1afmkfd.xn--j1amh/a", "https://meet.example:8443/x#part",
                    path + String(repeating: "a", count: OnlineLessonLink.maxBytes - path.utf8.count)]
        for text in kept { #expect(OnlineLessonLink.validated(text) == text, "\(text)") }
        let dropped: [String?] = [nil, "", "http://meet.example/a", "javascript:alert(1)", "data:text/html,hi", "ftp://meet.example/a",
                                  "https://meet.example/a b", " https://meet.example/a", "https://meet.example/a\n", "https://meet.example/\u{7}",
                                  "https://meet.example/\u{202E}x", "https://meet.example/\u{00A0}x",
                                  path + String(repeating: "a", count: OnlineLessonLink.maxBytes + 1 - path.utf8.count),
                                  "https://пример.укр/a", "https://user:pw@meet.example/a", "https://user@meet.example/a",
                                  "https:///path", "https://", "https:meet.example", "meet.example/j/1",
                                  // Percent signs and backslashes in the authority (Foundation would decode or re-read them).
                                  "https://good.example%40evil.example/", "https://good.example%2Fevil.example/", "https://good%2eexample/",
                                  "https:/\\meet.example/", "https://evil.example\\@good.example/", "https://meet.example\\path",
                                  // Host shape: trailing dot, empty label, hyphen at a label's edge, 254 bytes, bad ports and brackets.
                                  "https://meet.example./a", "https://meet..example/", "https://-meet.example/", "https://meet-.example/",
                                  "https://" + String(repeating: "a", count: 249) + ".test/", "https://meet.example:/", "https://meet.example:123456/",
                                  "https://meet.example:8x/", "https://[::1", "https://[]/", "https://[::1]x/", "https://[g::1]/"]
        for text in dropped { #expect(OnlineLessonLink.validated(text) == nil, "\(String(describing: text))") }
        #expect(OnlineLessonLink.url(Self.meet)?.absoluteString == Self.meet && OnlineLessonLink.url("http://meet.example") == nil)
        #expect(OnlineLessonLink.host(Self.meet) == "meet.example" && OnlineLessonLink.host("javascript:alert(1)") == nil)
        // The shown host comes from the same parse: lower-cased, IPv6 in brackets, port and path left out, punycode as written.
        let long = String(repeating: "a", count: 248) + ".test"
        let hosts = ["HTTPS://Meet.Example/A": "meet.example", "https://[2001:DB8::1]:8443/x": "[2001:db8::1]", "https://meet.example:443": "meet.example",
                     "https://xn--e1afmkfd.xn--j1amh?x=1": "xn--e1afmkfd.xn--j1amh", "https://\(long)/": long, "https://meet.example#a@b": "meet.example"]
        for (text, host) in hosts { #expect(OnlineLessonLink.validated(text) == text && OnlineLessonLink.host(text) == host, "\(text)") }
    }

    @Test func aDamagedStoredLinkIsOnlyAWarning() {
        let issues = Self.linked(F.database(), "javascript:alert(1)").validate()
        #expect(issues.filter { $0.field == "link" }.map(\.severity) == [.warning])
        #expect(Self.linked(F.database(), Self.meet).validate().allSatisfy { $0.field != "link" })
    }

    // MARK: Stored data

    @Test func oldDataDecodesAndTheKeyRoundTripsThroughStoreBackupAndICloud() throws {
        let old = try Fixture.fullDatabase().encoded()
        #expect(!String(decoding: old, as: UTF8.self).contains(#""link":"#))
        #expect(try TabulaDatabase.decode(from: old).lessons.allSatisfy { $0.link == nil })
        let db = Self.linked(F.database(), Self.meet)
        let text = String(decoding: try db.encoded(), as: UTF8.self)
        #expect(text.contains(#""link":"https:\/\/meet.example\/j\/123?pwd=invented""#) || text.contains(#""link":"https://meet.example/j/123?pwd=invented""#))
        #expect(!String(decoding: try F.database().encoded(), as: UTF8.self).contains(#""link":"#))   // nil = no key
        let decoded = try TabulaDatabase.decode(from: try db.encoded())
        #expect(decoded == db.canonicalized())
        let restored = try BackupArchive.decode(from: try BackupArchive.make(from: db, createdAt: Fixture.now).encoded()).database()
        #expect(restored.lessons.first { $0.id == F.seminar }?.link == Self.meet)
        let batch = CloudRecordBatch(try db.cloudRecords())
        #expect(batch.rejected.isEmpty && batch.database.lessons.first { $0.id == F.seminar }?.link == Self.meet)
    }

    /// An older build does not know the key: kept as an unknown field and written back (simulated with a name this build does
    /// not know either), so a second device on an older version never wipes it.
    @Test func olderBuildsKeepTheKey() throws {
        let db = Self.linked(F.database(), Self.meet)
        guard case .object(var root) = try SyncJSONParser.parse(db.encoded()), case .array(var lessons)? = root["lessons"],
              let index = lessons.firstIndex(where: { $0["link"] != nil }), case .object(var seminar) = lessons[index] else {
            Issue.record("unexpected JSON shape"); return
        }
        seminar["linkNext"] = seminar.removeValue(forKey: "link")
        lessons[index] = .object(seminar)
        root["lessons"] = .array(lessons)
        let older = try TabulaDatabase.decode(from: TabulaJSON.makeEncoder().encode(JSONValue.object(root)))
        #expect(older.lessons.allSatisfy { $0.link == nil })
        let resaved = String(decoding: try older.encoded(), as: UTF8.self)
        #expect(resaved.contains(#""linkNext":"https:"#))
        #expect(EntityFieldCatalog.fieldKeys(for: .lesson).contains("link"))
    }

    /// An older build merges by JSON key, so the key it does not know (here `linkNext`, with its field clock) is merged like any
    /// field: the newer device's link and the older device's note both survive, whichever side merges.
    @Test func anOlderBuildMergesTheUnknownKeyByItsClock() throws {
        let base = F.database()
        var newer = base, older = base
        var clockN = HybridLogicalClock(node: 1), clockO = HybridLogicalClock(node: 2)
        clockN.receive(base.latestTimestamp, now: Fixture.now)
        clockO.receive(base.latestTimestamp, now: Fixture.now)
        let index = base.lessons.firstIndex { $0.id == F.seminar }!
        var linked = newer.lessons[index]; linked.link = Self.meet
        newer.lessons[index] = try MutationStamper.stamp(old: newer.lessons[index], new: linked, clock: &clockN, now: Fixture.now)
        #expect(newer.lessons[index].meta.fieldClocks["link"] != nil)
        var noted = older.lessons[index]; noted.notes = "bring laptop"
        older.lessons[index] = try MutationStamper.stamp(old: older.lessons[index], new: noted, clock: &clockO, now: Fixture.now)
        // The newer device's record as the older build decodes it: `link` (value and clock) under a name it does not know.
        let renamed = String(decoding: try newer.encoded(), as: UTF8.self).replacingOccurrences(of: #""link":"#, with: #""linkNext":"#)
        let remote = try TabulaDatabase.decode(from: Data(renamed.utf8))
        for merged in [try SyncMerge.merge(local: older, remote: remote), try SyncMerge.merge(local: remote, remote: older)] {
            let text = String(decoding: try merged.encoded(), as: UTF8.self)
            #expect(text.contains(#""linkNext":"https:"#) && merged.lessons[index].notes == "bring laptop")
        }
    }

    /// Field-level last writer wins: a link on one device and a note on the other both survive; on the same field the later
    /// clock wins, whichever side merges.
    @Test func twoDevicesMergeFieldByField() throws {
        let base = F.database()
        var a = base, b = base
        var clockA = HybridLogicalClock(node: 1), clockB = HybridLogicalClock(node: 2)
        clockA.receive(base.latestTimestamp, now: Fixture.now)
        clockB.receive(base.latestTimestamp, now: Fixture.now)
        let index = base.lessons.firstIndex { $0.id == F.seminar }!
        var linked = a.lessons[index]; linked.link = Self.meet
        a.lessons[index] = try MutationStamper.stamp(old: a.lessons[index], new: linked, clock: &clockA, now: Fixture.now)
        var noted = b.lessons[index]; noted.notes = "bring laptop"
        b.lessons[index] = try MutationStamper.stamp(old: b.lessons[index], new: noted, clock: &clockB, now: Fixture.now)
        let merged = try SyncMerge.merge(local: a, remote: b)
        #expect(merged == (try SyncMerge.merge(local: b, remote: a)))
        #expect(merged.lessons[index].link == Self.meet && merged.lessons[index].notes == "bring laptop")
        // Same field: B writes after it saw A's write.
        clockB.receive(a.latestTimestamp, now: Fixture.now)
        var other = b.lessons[index]; other.link = "https://other.example/x"
        b.lessons[index] = try MutationStamper.stamp(old: b.lessons[index], new: other, clock: &clockB, now: Fixture.now)
        #expect(try SyncMerge.merge(local: a, remote: b).lessons[index].link == "https://other.example/x")
        #expect(try SyncMerge.merge(local: b, remote: a).lessons[index].link == "https://other.example/x")
    }

    /// A meeting link can be private: share links never carry it.
    @Test func shareLinksNeverCarryIt() throws {
        let db = Self.linked(F.database(), Self.meet)
        let payload = try ShareExport.makePayload(from: db, timetableID: F.tt, includeTasks: false).payload
        let json = String(decoding: try ShareCodec.canonicalJSON(payload), as: UTF8.self)
        #expect(!payload.lessons.isEmpty && !json.contains("meet.example") && !json.contains("pwd"))
    }

    // MARK: School sync

    static func weekly(_ link: String?) -> [SchoolLesson] {
        var first = T.lesson("c1", 0, .monday, period: 0)
        first.link = link
        return [first, T.lesson("c2", 1, .monday, period: 1)]
    }

    @Test func theSyncWritesChangesAndClearsTheSchoolsLink() throws {
        var clock = TestClock()
        let first = T.snapshot(Self.weekly(Self.meet))
        var db = try T.sync(nil, first, into: T.empty, clock: &clock)
        let id = try #require(T.lesson(db, first, "c1")?.id)
        #expect(id == SchoolSyncPlanner.id("lesson", "c1", source: first.source, scope: first.scope))   // not part of the ID
        #expect(T.lesson(db, first, "c1")?.link == Self.meet && T.lesson(db, first, "c2")?.link == nil)
        let second = T.snapshot(Self.weekly("https://meet.example/j/456"))
        let plan = try SchoolSyncPlanner.plan(previous: first, current: second, database: db, timetableID: T.timetableID(second))
        #expect(plan.counts[.lessons] == SchoolSyncCount(changed: 1))
        db = try T.sync(first, second, into: db, clock: &clock)
        #expect(T.lesson(db, second, "c1")?.link == "https://meet.example/j/456" && T.lesson(db, second, "c1")?.id == id)
        let third = T.snapshot(Self.weekly(nil))
        db = try T.sync(second, third, into: db, clock: &clock)
        #expect(T.lesson(db, third, "c1")?.link == nil)
        // Whatever a connector hands over, only a link that passes the check is stored.
        let hostile = T.snapshot(Self.weekly("javascript:alert(1)"))
        db = try T.sync(third, hostile, into: db, clock: &clock)
        #expect(T.lesson(db, hostile, "c1")?.link == nil)
        #expect(T.lesson(try T.sync(nil, hostile, into: T.empty, clock: &clock), hostile, "c1")?.link == nil)
    }

    /// A link the student changed stays while the school's is unchanged or taken away; a new link from the school follows it
    /// (as room and teacher).
    @Test func theStudentsLinkStaysUntilTheSchoolChangesIts() throws {
        var clock = TestClock()
        let first = T.snapshot(Self.weekly(Self.meet))
        var db = try T.sync(nil, first, into: T.empty, clock: &clock)
        try P.edit(&db.lessons, T.lesson(db, first, "c1")?.id, clock: &clock) { $0.link = "https://mine.example/room" }
        db = try T.sync(first, first, into: db, clock: &clock)
        #expect(T.lesson(db, first, "c1")?.link == "https://mine.example/room")
        let removed = T.snapshot(Self.weekly(nil))
        db = try T.sync(first, removed, into: db, clock: &clock)
        #expect(T.lesson(db, removed, "c1")?.link == "https://mine.example/room")
        let changed = T.snapshot(Self.weekly("https://meet.example/new"))
        db = try T.sync(removed, changed, into: db, clock: &clock)
        #expect(T.lesson(db, changed, "c1")?.link == "https://meet.example/new")
        // Cleared by the student: stays cleared while the school keeps its link.
        try P.edit(&db.lessons, T.lesson(db, changed, "c1")?.id, clock: &clock) { $0.link = nil }
        db = try T.sync(changed, changed, into: db, clock: &clock)
        #expect(T.lesson(db, changed, "c1")?.link == nil)
    }

    /// An invalid link from a connector counts as none: it never wipes a link the student set, and it takes the school's own
    /// link away only like a removal would.
    @Test func anInvalidLinkFromAConnectorNeverWipesTheStudentsLink() throws {
        var clock = TestClock()
        let first = T.snapshot(Self.weekly(Self.meet))
        var db = try T.sync(nil, first, into: T.empty, clock: &clock)
        try P.edit(&db.lessons, T.lesson(db, first, "c1")?.id, clock: &clock) { $0.link = "https://mine.example/room" }
        let hostile = T.snapshot(Self.weekly("https://good.example%40evil.example/"))
        db = try T.sync(first, hostile, into: db, clock: &clock)
        #expect(T.lesson(db, hostile, "c1")?.link == "https://mine.example/room")
        // Untouched by the student: the invalid link is a removal of the school's link.
        var other = try T.sync(nil, first, into: T.empty, clock: &clock)
        other = try T.sync(first, hostile, into: other, clock: &clock)
        #expect(T.lesson(other, hostile, "c1")?.link == nil)
        // Two invalid answers in a row change nothing.
        let worse = T.snapshot(Self.weekly("javascript:alert(1)"))
        db = try T.sync(hostile, worse, into: db, clock: &clock)
        #expect(T.lesson(db, worse, "c1")?.link == "https://mine.example/room")
    }

    /// Lessons that leave a feed's window and come back: with the remembered record, the link follows the school where the school
    /// changed it and the student's stays; without one (a snapshot of an older version), a link nobody wrote since the sync made the
    /// lesson follows the school and the student's stays (counted as kept).
    @Test func aReturningLessonWithAndWithoutARecord() throws {
        func dated(_ external: String, _ date: String, _ link: String?) -> SchoolLesson {
            var lesson = P.dated(external, 1, date)
            lesson.link = link
            return lesson
        }
        let a = P.dated("a", 0, "2027-01-11")
        let id = SchoolSyncPlanner.timetableID(source: "calendar", scope: "feed-1")
        for remembered in [true, false] {
            var clock = TestClock()
            let first = P.windowed([a, dated("p", "2027-03-01", "https://meet.example/p"), dated("q", "2027-03-02", "https://meet.example/q")],
                                   Array(T.subjects.prefix(2)), "2027-01-04", "2027-03-31")
            var db = try T.apply(SchoolSyncPlanner.plan(previous: nil, current: first, database: T.empty, timetableID: id,
                                                        today: Fixture.date("2027-01-04")), to: T.empty, clock: &clock)
            try P.edit(&db.lessons, T.lesson(db, first, "q")?.id, clock: &clock) { $0.link = "https://mine.example/q" }
            let second = P.windowed([a], [T.subjects[0]], "2027-01-11", "2027-01-24")
            db = try T.apply(SchoolSyncPlanner.plan(previous: first, current: second, database: db, timetableID: id,
                                                    today: Fixture.date("2027-01-11")), to: db, clock: &clock)
            let stored = remembered ? second.keepingUnread(from: first) : second
            #expect((stored.departed?.lessons.map(\.externalID).sorted() ?? []) == (remembered ? ["p", "q"] : []))
            let third = P.windowed([dated("p", "2027-03-01", "https://meet.example/p2"), dated("q", "2027-03-02", "https://meet.example/q")],
                                   [T.subjects[1]], "2027-02-22", "2027-03-07")
            let plan = try SchoolSyncPlanner.plan(previous: stored, current: third, database: db, timetableID: id, today: Fixture.date("2027-02-22"))
            db = try T.apply(plan, to: db, clock: &clock)
            // p: the school changed its link while it was away, so it follows; q: the school kept its own, so the student's stays.
            #expect(T.lesson(db, third, "p")?.link == "https://meet.example/p2" && T.lesson(db, third, "q")?.link == "https://mine.example/q",
                    "remembered: \(remembered)")
            #expect(plan.counts[.lessons] == (remembered ? SchoolSyncCount(changed: 1) : SchoolSyncCount(changed: 1, kept: 1)))
        }
    }
}

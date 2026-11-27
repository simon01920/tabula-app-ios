import Foundation
import Testing
@testable import TimetableCore

/// Property-style: random marks and clears on two devices always merge to the same database, with at most one record
/// per occurrence and a count equal to the occurrences whose newest operation (by HLC) was a mark.
@Suite("Absences: merge properties")
struct AbsenceMergePropertyTests {
    typealias F = AbsenceFixture

    @Test func randomMarksAndClearsConverge() throws {
        let occurrences: [(Lesson.ID, String)] = [(F.seminar, "2026-10-05"), (F.seminar, "2026-10-12"),
                                                  (F.lecture, "2026-10-05"), (F.physicsLesson, "2026-10-06")]
        var rng = TestRNG(seed: 0xAB5E_17CE)
        for round in 0..<60 {
            var a = F.database(), b = F.database()
            var clockA = HybridLogicalClock(node: 1), clockB = HybridLogicalClock(node: 2)
            var expected: [Int: (HLCTimestamp, Bool)] = [:]   // occurrence → newest (clock, isMark)
            for step in 0..<Int.random(in: 1...12, using: &rng) {
                let index = Int.random(in: 0..<occurrences.count, using: &rng)
                let (lesson, date) = occurrences[index]
                let mark = Bool.random(using: &rng)
                let now = F.at("2026-11-01", "12:00").addingTimeInterval(Double(step))
                let onA = Bool.random(using: &rng)
                let before = onA ? a : b
                if onA {
                    try mark ? F.mark(lesson, date, in: &a, clock: &clockA, now: now) : F.clear(lesson, date, in: &a, clock: &clockA, now: now)
                } else {
                    try mark ? F.mark(lesson, date, in: &b, clock: &clockB, now: now) : F.clear(lesson, date, in: &b, clock: &clockB, now: now)
                }
                let after = onA ? a : b
                if let record = after.absences.first(where: { $0.lessonID == lesson && $0.date == Fixture.date(date) }),
                   record != before.absences.first(where: { $0.id == record.id }) {
                    let current = expected[index]
                    if current == nil || current!.0 <= record.meta.updatedAt { expected[index] = (record.meta.updatedAt, mark) }
                }
                if Int.random(in: 0..<4, using: &rng) == 0 {   // occasional sync in one direction
                    if onA { b = try SyncMerge.merge(local: b, remote: a); clockB.receive(b.latestTimestamp, now: now) }
                    else { a = try SyncMerge.merge(local: a, remote: b); clockA.receive(a.latestTimestamp, now: now) }
                }
            }
            let ab = try SyncMerge.merge(local: a, remote: b), ba = try SyncMerge.merge(local: b, remote: a)
            #expect(ab == ba, "round \(round)")
            #expect(Set(ab.absences.map(\.occurrenceID)).count == ab.absences.count && ab.absences.allSatisfy(\.hasDerivedID))
            #expect(F.summary(ab).total == expected.values.filter(\.1).count, "round \(round)")
        }
    }
}

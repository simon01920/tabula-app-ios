import Foundation
import Testing
@testable import TimetableCore

/// AIS reads through the sync base: the snapshot applies cleanly, and the same answer twice changes nothing (property-style).
@Suite("AIS snapshots")
struct AISSnapshotTests {
    typealias Planner = SchoolSyncPlannerTests

    static func applyTwice(_ snapshot: SchoolSnapshot) throws -> TabulaDatabase {
        var clock = TestClock()
        let db = try Planner.sync(nil, snapshot, into: Planner.empty, clock: &clock, confirmed: true)
        let again = try SchoolSyncPlanner.plan(previous: snapshot, current: snapshot, database: db, timetableID: Planner.timetableID(snapshot),
                                               confirmed: true)
        #expect(again.isEmpty)
        return db
    }

    @Test func ais2TimetableGradesAndExamsApplyAndASecondApplyChangesNothing() throws {
        let upjs = AISUniversity.named("upjs")!
        let snapshot = AISSnapshot.make(person: try AISPerson(university: upjs, id: "101", stored: nil), name: "UPJŠ",
                                        timetable: try AiS2.decodeTimetable(AiS2DecoderTests.answer(AiS2DecoderTests.timetable)),
                                        grades: try AiS2.decodeGrades(AiS2DecoderTests.answer(
                                            #"[{"predmetSkratka":"1-MAT-110","kredit":6,"hodnotenieKod":"B","hodnotenieDatum":"20.01.2027"}]"#), sheet: AiS2DecoderTests.sheet),
                                        exams: try AiS2.decodeExams(AiS2DecoderTests.answer(
                                            #"[{"id":1,"predmetSkratka":"1-MAT-110","datumEn":"2027-01-20","datumPrihlasenia":"x"}]"#), today: AiS2DecoderTests.today)).snapshot
        #expect(snapshot.source == "ais2" && snapshot.scope == AISUniversity.named("upjs")!.scope(person: "101"))
        // The grade's code-only subject joins the timetable's named one.
        #expect(snapshot.subjects.map(\.externalID) == ["1-SEM-01", "1-MAT-110"])
        #expect(snapshot.subjects[1].name == "Matematická analýza")
        let db = try Self.applyTwice(snapshot)
        #expect(db.lessons.filter { !$0.isDeleted }.count == 3)
        #expect(db.grades.map(\.valueHundredths) == [150] && db.grades.map(\.weightHundredths) == [600] && db.grades.map(\.title) == ["B"])
        #expect(db.exams.count == 1)
        let timetable = try #require(db.timetables.first)
        guard case .freeForm = timetable.timeStructure else { Issue.record("expected free-form, got \(timetable.timeStructure)"); return }
    }

    @Test func uisWeeksAndDatedChangesApplyAndASecondApplyChangesNothing() throws {
        let stuba = AISUniversity.named("stuba")!
        let timetable = try UIS.decodeTimetable(UISDecoderTests.answer(UISDecoderTests.periodic), weeks: UISDecoderTests.weeks)
        let range = LocalDateRange(start: Fixture.date("2026-12-14"), end: Fixture.date("2026-12-20"))
        let dated = #"{"periodicLessons":[],"blockLessons":["# + UISDecoderTests.block("2", "20261216", "390001", "10:00", "11:50", room: "PU1")
            + #"],"daysOff":["20261218"]}"#
        let changes = try UIS.decodeDated(UISDecoderTests.answer(dated), range: range, base: timetable.part)
        let snapshot = AISSnapshot.make(person: try AISPerson(university: stuba, id: "91984", stored: nil), name: "STU", timetable: timetable,
                                        changes: changes).snapshot
        #expect(snapshot.source == "uis")
        let db = try Self.applyTwice(snapshot)
        #expect(db.overrides.filter { !$0.isDeleted }.count == 2)
        guard case .weekCycle(let cycle)? = db.timetables.first?.rotation else { Issue.record("expected a week cycle"); return }
        #expect(cycle.length == 2)
    }

    // MARK: Property-style

    /// A random AiS2 timetable answer in the spellings the clients disagree on, with repeated lessons and block teaching.
    static func randomAiS2(_ rng: inout TestRNG) -> [JSONValue] {
        let subjects = ["1-MAT-110": "Matematika", "1-INF-120": "Informatika", "1-FYZ-130": "Fyzika", "1-ANG-1": "Angličtina"]
        let codes = subjects.keys.sorted()
        return (0..<Int.random(in: 0...14, using: &rng)).map { _ in
            let day = Int.random(in: 1...5, using: &rng)
            let start = Int.random(in: 7...17, using: &rng)
            let length = [45, 90, 100, 135].randomElement(using: &rng)!
            let code = codes.randomElement(using: &rng)!
            var item: [String: JSONValue] = [
                Bool.random(using: &rng) ? "den" : "dayOfWeek": Bool.random(using: &rng) ? .integer(Int64(day)) : .string(String(day)),
                Bool.random(using: &rng) ? "casOd" : "od": .string(String(format: "%02d:%02d", start, 0)),
                Bool.random(using: &rng) ? "casDo" : "do": .string(String(format: "%02d:%02d", start + length / 60, length % 60)),
                "predmetSkratka": .string(code), "predmetNazov": .string(subjects[code]!),
                "typ": .string(["RSP", "RSC", "RSS"].randomElement(using: &rng)!),
            ]
            if Bool.random(using: &rng) { item["miestnostNazov"] = .string("R\(Int.random(in: 1...3, using: &rng))") }
            if Bool.random(using: &rng) { item["vyucujuci"] = .array([.string("T\(Int.random(in: 1...3, using: &rng))")]) }
            if Bool.random(using: &rng) { item["pravidelnost"] = .string("TYZ") }
            if Int.random(in: 0..<5, using: &rng) == 0 {
                // Block teaching on the lesson's own day in the week of 2026-10-12 (a Monday).
                let date = Fixture.date("2026-10-12").adding(days: day - 1)
                item["datumOd"] = .string("\(date.day).\(date.month).\(date.year)")
                item["datumDo"] = .string("\(date)")
            }
            return .object(item)
        }
    }

    static func data(_ items: [JSONValue], wrapped: Bool) -> AISAnswer {
        AISAnswer(status: 200, body: SyncJSONParser.serialize(wrapped ? .object(["data": .array(items)]) : .array(items)))
    }

    @Test func propertySameAnswerTwiceOrReorderedGivesTheSameSnapshotAndChangesNothing() throws {
        var rng = TestRNG(seed: 0xA152)
        let person = try AISPerson(university: AISUniversity.named("upjs")!, id: "1", stored: nil)
        var budget = FailureBudget()
        for round in 0..<60 {
            let items = Self.randomAiS2(&rng)
            let first = try AiS2.decodeTimetable(Self.data(items, wrapped: true))
            let again = try AiS2.decodeTimetable(Self.data(items, wrapped: true))
            let shuffled = try AiS2.decodeTimetable(Self.data(items.shuffled(using: &rng), wrapped: false))
            if first != again || first != shuffled { budget.record("round \(round): decoding is not stable") }
            if Set(first.part.lessons.map(\.externalID)).count != items.count { budget.record("round \(round): lost or merged lessons") }
            let snapshot = AISSnapshot.make(person: person, name: "AiS2", timetable: first).snapshot
            guard !first.part.lessons.isEmpty else { continue }
            var clock = TestClock()
            let db = try Planner.sync(nil, snapshot, into: Planner.empty, clock: &clock)
            let next = AISSnapshot.make(person: person, name: "AiS2", timetable: shuffled).snapshot
            let plan = try SchoolSyncPlanner.plan(previous: snapshot, current: next, database: db, timetableID: Planner.timetableID(next))
            if !plan.isEmpty { budget.record("round \(round): second apply not empty") }
        }
        #expect(budget.count == 0)
    }

    /// Random byte damage to valid answers: decoding throws an `AISError` or returns lessons that make sense, never crashes.
    @Test func propertyDamagedAnswersFailCleanly() {
        var rng = TestRNG(seed: 0xDA3A9E)
        var budget = FailureBudget()
        let sources = [Array(AiS2DecoderTests.timetable.utf8), Array(UISDecoderTests.periodic.utf8)]
        for round in 0..<400 {
            var bytes = sources[round % 2]
            for _ in 0..<Int.random(in: 1...6, using: &rng) {
                let index = Int.random(in: 0..<bytes.count, using: &rng)
                switch Int.random(in: 0..<3, using: &rng) {
                case 0: bytes[index] = UInt8.random(in: 0...255, using: &rng)
                case 1: bytes.remove(at: index)
                default: bytes.insert(Array("{}[]\",:0".utf8).randomElement(using: &rng)!, at: index)
                }
            }
            let answer = AISAnswer(status: 200, body: Data(bytes))
            let read: AISRead<SchoolTimetable>?
            do {
                read = round % 2 == 0 ? try AiS2.decodeTimetable(answer) : try UIS.decodeTimetable(answer, weeks: UISDecoderTests.weeks)
            } catch {
                read = nil
            }
            for lesson in read?.part.lessons ?? [] where !(lesson.start! < lesson.end!) || lesson.subjectID.isEmpty {
                budget.record("round \(round): a lesson that makes no sense")
            }
            if let read, Set(read.part.lessons.map(\.externalID)).count != read.part.lessons.count { budget.record("round \(round): duplicate IDs") }
        }
        #expect(budget.count == 0)
    }
}

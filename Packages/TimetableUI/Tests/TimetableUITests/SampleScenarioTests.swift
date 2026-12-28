import Foundation
import Testing
import TimetableCore
@testable import TimetableUI

@Suite("SampleScenarios")
struct SampleScenarioTests {
    @Test(arguments: SeedKind.allCases)
    func deterministicAndValid(kind: SeedKind) throws {
        let first = SampleScenarios.make(kind)
        let second = SampleScenarios.make(kind)
        if kind == .preview || kind == .previewBlank {
            #expect(first.referenceNow == Date(timeIntervalSince1970: 1_794_306_000))   // Tue 2026-11-10 10:20 GMT
            #expect(first.timeZone.identifier == "Europe/London")
        } else {
            #expect(first.referenceNow == Date(timeIntervalSince1970: 1_791_879_600))   // Tue 2026-10-13 10:20 CEST
            #expect(first.timeZone.identifier == "Europe/Bratislava")
        }
        guard let database = first.database else {
            #expect(kind == .empty)
            return
        }
        // Byte-identical across builds (screenshots and the engine report are reproducible).
        #expect(try database.encoded() == second.database?.encoded())
        // No validation errors; the app would refuse to edit otherwise.
        let errors = database.validate().filter { $0.severity == .error }
        #expect(errors.isEmpty, "\(errors)")
        #expect(database.settings.onboardingCompletedAt != nil)
        #expect(ActiveTimetable.resolve(database) != nil)
    }

    @Test func secondaryMatchesTheEngineDemoShape() {
        let scenario = SampleScenarios.secondary()
        #expect(scenario.database.subjects.count == 12)
        #expect(scenario.database.lessons.count == 32)
        #expect(scenario.database.overrides.count == 4)
        #expect(scenario.database.tasks.count == 12)   // 4 original + 4 Phase 3 C1 scenarios + 4 revision sessions
        #expect(scenario.database.exams.count == 3)   // + the past History test (C1)
        #expect(scenario.context == CalendarContext(timeZone: SampleScenarios.timeZone, firstWeekday: .monday))
        // The reference day (docs/checklists/PHASE2_DEVICE.md A5): ISO week 42 = week B → Etická výchova in period 7.
        let resolver = ScheduleResolver(database: scenario.database, timetableID: scenario.timetable.id,
                                        context: scenario.context)
        let day = resolver?.day(SampleScenarios.today)
        #expect(day?.entries.map { $0.subject.shortName ?? "" } == ["MAT", "CHE", "SJL", "BIO", "NEJ", "GEO", "ETV"])
    }

    @Test func elementaryReferenceDayHasChangedLessons() throws {
        let database = SampleScenarios.elementary()
        let context = CalendarContext(timeZone: SampleScenarios.timeZone, firstWeekday: .monday)
        let resolver = try #require(ScheduleResolver(database: database, timetableID: database.timetables[0].id,
                                                     context: context))
        let day = resolver.day(SampleScenarios.today)
        #expect(day.entries.map(\.status) == [.scheduled, .scheduled, .scheduled, .modified, .cancelled])
        let nowNext = resolver.nowAndNext(at: SampleScenarios.referenceNow)
        #expect(nowNext.state == .inLesson)   // 10:20 is in the 3rd lesson (10:00–10:45)
    }

    @Test func universityUsesFreeFormTimesAndBuildings() throws {
        let database = SampleScenarios.university()
        #expect(database.bellSchedules.isEmpty)
        #expect(database.subjects.allSatisfy { $0.defaultBuilding == "FIIT" })
        let context = CalendarContext(timeZone: SampleScenarios.timeZone, firstWeekday: .monday)
        let resolver = try #require(ScheduleResolver(database: database, timetableID: database.timetables[0].id,
                                                     context: context))
        let nowNext = resolver.nowAndNext(at: SampleScenarios.referenceNow)
        #expect(nowNext.current?.subject.shortName == "DBS")   // Tue 09:00–10:30 lecture
        #expect(nowNext.next?.subject.shortName == "PS")
    }

    @Test func previewReferenceMomentIsMathsThenBiology() throws {
        let scenario = SampleScenarios.make(.preview)
        let database = try #require(scenario.database)
        let context = CalendarContext(timeZone: scenario.timeZone, firstWeekday: .monday)
        let resolver = try #require(ScheduleResolver(database: database, timetableID: database.timetables[0].id,
                                                     context: context))
        let nowNext = resolver.nowAndNext(at: scenario.referenceNow)
        #expect(nowNext.current?.subject.name == "Mathematics")
        #expect(nowNext.next?.subject.name == "Biology")
        let maths = try #require(database.subjects.first { $0.name == "Mathematics" })
        let task = try #require(database.tasks.first { $0.title == "Finish algebra exercises" })
        #expect(task.subjectID == maths.id && task.subtasks.count == 2)
        let quiz = try #require(database.exams.first { $0.title == "Biology quiz" })
        #expect(scenario.today.days(to: quiz.date) == 3)
        #expect(quiz.reminderOverride != nil)
    }

    @Test func previewBlankIsEnglishWithTheSameBellGridAndNoContent() throws {
        let database = try #require(SampleScenarios.make(.previewBlank).database)
        let full = try #require(SampleScenarios.make(.preview).database)
        #expect(database.lessons.isEmpty && database.subjects.isEmpty && database.tasks.isEmpty && database.exams.isEmpty)
        #expect(database.timetables[0].name == "Class 11B")
        #expect(database.bellSchedules[0].name == "Regular day")
        #expect(database.terms.map(\.name) == ["Autumn term 2026"])
        let grid = { (db: TabulaDatabase) in db.bellSchedules[0].periods.map { [$0.start, $0.end] } }
        #expect(grid(database).count == 6 && grid(database) == grid(full))
    }

    @Test func blankHasATimetableButNoSubjects() {
        let database = SampleScenarios.blank()
        #expect(database.timetables.count == 1)
        #expect(database.subjects.isEmpty && database.lessons.isEmpty)
    }
}

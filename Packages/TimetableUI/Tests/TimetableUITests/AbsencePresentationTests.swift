import Foundation
import Testing
import TimetableCore
@testable import TimetableUI

// A2: the absence summary lines (never a negative remaining), the urgency order, the period names and the marks the
// timetable views show (none while tracking is off). Counting itself is A1's (AbsenceCounter tests).

private let renderer = LocalizedTextRenderer(
    formatter: TimetableFormatter(locale: Locale(identifier: "en_GB"), hourCycle: .h24, timeZone: SampleScenarios.timeZone),
    lookup: EnglishCatalog.lookup)

@Suite("A2 absence presentation")
struct AbsencePresentationTests {
    @Test func linesNameTheStateWithoutNegativeRemaining() {
        func line(_ used: Int, _ allowance: Int?) -> String {
            AbsencePresentation.line(count: used, allowance: allowance, renderer: renderer)
        }
        #expect(line(1, 2) == "1 of 2 absences used · 1 remaining")
        #expect(line(2, 2) == "2 of 2 · allowance reached")
        #expect(line(3, 2) == "3 of 2 · 1 over")
        #expect(line(0, 0) == "0 of 0 · allowance reached")
        #expect(line(2, nil) == "2 absences")
        #expect(AbsencePresentation.total(4, renderer: renderer) == "4 missed lessons")
        #expect(AbsencePresentation.symbol(.reached) == .absenceLimitReached)
        #expect(AbsencePresentation.symbol(.exceeded(by: 1)) == .absenceLimitExceeded)
        #expect(AbsencePresentation.symbol(.under(remaining: 1)) == nil)
        #expect(AbsencePresentation.rejectionKey(.notStarted) == "absences.error.notStarted")
        #expect(renderer.isMissing(AbsencePresentation.rejectionKey(.lessonNotFound)) == false)
    }

    /// The university sample (allowance 2): LA seminar 3 (1 over), MA seminar 2 (reached), then 1 remaining, then 2.
    @Test func urgencyPutsOverFirstThenReachedThenFewestRemaining() throws {
        let database = try #require(SampleScenarios.make(.university).database)
        let context = CalendarContext(timeZone: SampleScenarios.timeZone, firstWeekday: .monday)
        let summary = AbsenceCounter.summary(of: database.timetables[0].id, in: database, today: SampleScenarios.today,
                                             context: context)
        let subjects = Dictionary(uniqueKeysWithValues: database.subjects.map { ($0.id, $0) })
        let sorted = AbsencePresentation.sortedByUrgency(summary.groups, subjects: subjects, locale: Locale(identifier: "en_GB"))
        #expect(sorted.prefix(4).map(\.count) == [3, 2, 1, 1])
        #expect(sorted.first?.state == .exceeded(by: 1) && sorted.dropFirst().first?.state == .reached)
        #expect(sorted.dropFirst(4).allSatisfy { $0.count == 0 })
        let names = sorted.prefix(2).map { AbsencePresentation.groupName($0.group, subjects: subjects, renderer: renderer) }
        #expect(names == ["Lineárna algebra · Seminar", "Matematická analýza · Seminar"])
    }

    @Test func periodNamesAndGroupNames() throws {
        let database = SampleScenarios.make(.university).database!
        let today = SampleScenarios.today
        let terms = database.terms
        let term = try #require(terms.first)
        let range = AbsencePeriod.currentTerm.dateRange(today: today, terms: terms)
        #expect(AbsencePresentation.periodName(.currentTerm, range: range, terms: terms, today: today, renderer: renderer)
                == term.name)
        let year = AbsencePeriod.schoolYear.dateRange(today: today, terms: terms)
        #expect(AbsencePresentation.periodName(.schoolYear, range: year, terms: terms, today: today, renderer: renderer)
                == "School year 2026/27")
        #expect(AbsencePresentation.periodFooter("X", renderer: renderer) == "Period: X")
        let subject = try #require(database.subjects.first)
        let subjects = [subject.id: subject]
        #expect(AbsencePresentation.groupName(AbsenceGroup(subjectID: subject.id, lessonType: .seminar),
                                              subjects: subjects, renderer: renderer) == "\(subject.name) · Seminar")
        #expect(AbsencePresentation.groupName(AbsenceGroup(subjectID: subject.id, lessonType: nil),
                                              subjects: subjects, renderer: renderer) == subject.name)
    }

    @Test func deletedSubjectKeepsItsCourseName() throws {
        let database = try #require(SampleScenarios.make(.university).database)
        var deleted = database.subjects[0]
        deleted.meta.isDeleted = true
        var renamed = deleted
        renamed.meta.isDeleted = false
        renamed.name = "Live"
        let group = AbsenceGroup(subjectID: deleted.id, lessonType: nil)
        let onlyDeleted = AbsencePresentation.subjectsByID([deleted])
        #expect(AbsencePresentation.groupName(group, subjects: onlyDeleted, renderer: renderer) == deleted.name)
        #expect(!deleted.name.isEmpty)
        #expect(AbsencePresentation.subjectsByID([deleted, renamed])[deleted.id]?.name == "Live")
        #expect(AbsencePresentation.subjectsByID([renamed, deleted])[deleted.id]?.name == "Live")
    }

    @Test func marksFollowTheTrackingSwitch() throws {
        var database = try #require(SampleScenarios.make(.university).database)
        let timetableID = database.timetables[0].id
        let live = database.absences.filter { !$0.isDeleted }.count
        #expect(live > 0)
        #expect(AbsencePresentation.markedOccurrences(in: database, timetableID: timetableID).count == live)
        var off = database.settings.absenceSettings
        off.isEnabled = false
        database.settings.setAbsenceSettings(off)
        #expect(AbsencePresentation.markedOccurrences(in: database, timetableID: timetableID).isEmpty)
    }
}

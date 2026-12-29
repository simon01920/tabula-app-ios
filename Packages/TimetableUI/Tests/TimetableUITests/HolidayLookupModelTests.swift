import Foundation
import Testing
import TimetableCore
@testable import TimetableUI

@Suite("Find Holidays page")
struct HolidayLookupModelTests {
    private let scenario = SampleScenarios.secondary()

    private func model(_ country: String?, existing: [LocalDateRange] = []) -> HolidayLookupModel {
        HolidayLookupModel(deviceRegion: country, language: "en", today: LocalDate("2026-12-28")!, enabledDays: Weekday.workweek, existing: existing)
    }

    private func openHolidays(_ day: String, type: String = "Public", region: String? = nil) -> Data {
        let area = region.map { #""nationwide":false,"subdivisions":[{"code":"\#($0)","shortName":"x"}]"# } ?? #""nationwide":true"#
        return Data(#"[{"startDate":"\#(day)","endDate":"\#(day)","type":"\#(type)","name":[{"language":"EN","text":"\#(type) \#(day)"}],\#(area)}]"#.utf8)
    }

    private func nager(_ day: String) -> Data {
        Data(#"[{"date":"\#(day)","localName":"Day","name":"Day","global":true,"counties":null,"types":["Public"]}]"#.utf8)
    }

    @Test func findsPicksAndAdds() throws {
        var model = model("sk")
        #expect(model.country == "SK" && model.phase == .idle && model.candidates.isEmpty)
        let regions = try #require(model.regionsRequest)
        model.receiveRegions(Data(#"[{"code":"SK-BL","name":[{"language":"EN","text":"Bratislava"}]}]"#.utf8), for: regions)
        #expect(model.regions.map(\.code) == ["SK-BL"])
        let requests = model.find()
        #expect(requests.count == 2 && model.phase == .loading)
        #expect(model.receive([requests[0]: openHolidays("2027-01-06"), requests[1]: openHolidays("2027-03-01", type: "School", region: "SK-BL")],
                              for: requests).isEmpty)
        #expect(model.phase == .loaded && model.notices.isEmpty)
        #expect(model.selected.map(\.kind) == [.holiday] && model.candidates(of: .vacation).count == 1)
        model.select(region: "SK-BL")
        #expect(model.selected.count == 2)
        model.toggle(model.selected[0].id)
        #expect(model.selected.map(\.kind) == [.vacation])

        var draft = TermsDraft(timetableID: scenario.timetable.id, database: scenario.database)
        let before = draft.breaks.count
        draft.addBreaks(model.selected)
        draft.addBreaks(model.selected)
        #expect(draft.breaks.count == before + 1 && draft.breaks.last?.kind == .vacation && draft.canSave)
    }

    @Test func aFailedSourceDoesNotHideTheOther() {
        var model = model("SK")
        let first = model.find()
        // Public holidays fail: Nager.Date is asked, and one of its two years fails too.
        let second = model.receive([first[1]: openHolidays("2027-03-01", type: "School")], for: first)
        #expect(second.map(\.kind) == [.nager, .nager] && model.phase == .loading)
        #expect(model.receive([second[1]: nager("2027-01-06")], for: second).isEmpty)
        #expect(model.phase == .loaded && model.notices == [.publicFailed] && model.candidates.count == 2)

        let third = model.find()
        #expect(model.receive([third[0]: openHolidays("2027-01-06")], for: third).isEmpty)
        #expect(model.phase == .loaded && model.notices == [.schoolFailed] && model.candidates.count == 1)

        let fourth = model.find()
        let last = model.receive([:], for: fourth)
        #expect(model.receive([:], for: last).isEmpty)
        #expect(model.phase == .failed && model.notices == [.publicFailed, .schoolFailed] && model.candidates.isEmpty)
    }

    @Test func emptyAnswers() {
        let empty = Data("[]".utf8)
        var spain = model("ES")
        let first = spain.find()
        let second = spain.receive([first[0]: empty, first[1]: empty], for: first)
        #expect(spain.receive([second[0]: empty, second[1]: nager("2027-01-06")], for: second).isEmpty)
        #expect(spain.phase == .loaded && spain.notices == [.noSchool] && spain.candidates.count == 1)

        var britain = model("GB")
        #expect(britain.regionsRequest == nil)
        let requests = britain.find()
        #expect(britain.receive([requests[0]: empty, requests[1]: empty], for: requests).isEmpty)
        #expect(britain.phase == .loaded && britain.notices == [.noPublic, .noSchool])
    }

    @Test func outdatedAnswersAreIgnored() {
        var model = model("SK")
        let old = model.find(), oldRegions = model.regionsRequest!
        model.select(country: "CZ")
        #expect(model.receive([old[0]: openHolidays("2027-01-06")], for: old).isEmpty)
        model.receiveRegions(Data(#"[{"code":"SK-BL","name":[{"text":"x"}]}]"#.utf8), for: oldRegions)
        #expect(model.phase == .idle && model.candidates.isEmpty && model.regions.isEmpty)
        model.select(country: "XX")
        #expect(model.country == "CZ")
        var unknown = self.model("XK")
        #expect(unknown.country == nil && unknown.find().isEmpty && unknown.phase == .idle)
    }

    @Test func existingBreaksStayUnticked() {
        var model = model("SK", existing: [LocalDateRange(day: LocalDate("2027-01-06")!)])
        let requests = model.find()
        _ = model.receive([requests[0]: openHolidays("2027-01-06"), requests[1]: Data("[]".utf8)], for: requests)
        model.toggle(model.candidates[0].id)
        #expect(model.candidates[0].isAlreadyAdded && model.selected.isEmpty)
    }
}

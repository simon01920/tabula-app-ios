import Foundation
import Testing
@testable import TimetableUI

/// CALENDAR_LINKS §5: the "Find your university" list.
@Suite("Calendar link guide")
struct CalendarLinkGuideTests {
    private func found(_ query: String) -> [String] {
        CalendarLinkGuide.Country.allCases.flatMap { CalendarLinkGuide.universities(in: $0, matching: query) }.map { "\($0.name)|\($0.detail)" }
    }

    @Test func searchIgnoresCaseAndAccentsAndNeedsEveryWord() {
        #expect(found("palackeho") == ["Univerzita Palackého v Olomouci|UPOL · IS/STAG"])
        #expect(found("uniwersytet warszawski") == ["Uniwersytet Warszawski|UW · USOS"])
        #expect(found("zielonogorski") == ["Uniwersytet Zielonogórski|UZ · Plan zajęć UZ"])
        #expect(found("uz plan zajec") == found("zielonogorski") && found("ZIELONOGÓRSKI") == found("zielonogorski"))
        #expect(found("ELTE") == ["Eötvös Loránd Tudományegyetem|ELTE · Neptun"])
        #expect(found("komenskeho fmfi") == ["Univerzita Komenského v Bratislave, FMFI|UK · Candle"])
        #expect(found("karlova") == ["Univerzita Karlova|UK · SIS"])
        #expect(found("ambis") == ["AMBIS|IS MU"])
        #expect(found("warszawski brno").isEmpty)
        // ł has no decomposition: it is folded by hand, in the list and in the query.
        #expect(found("lodzki") == ["Uniwersytet Łódzki|UŁ · USOS"])
        #expect(found("ŁÓDZKI") == found("lodzki") && found("wroclawski") == ["Uniwersytet Wrocławski|UWr · USOS"])
    }

    @Test func aCountryListsEachOfItsUniversitiesOnceByName() {
        #expect(found("").count == CalendarLinkGuide.all.reduce(0) { $0 + $1.universities.count })
        #expect(Set(found("")).count == found("").count)
        for country in CalendarLinkGuide.Country.allCases where country != .ua {   // Ukraine: only the ПС-Розклад connection
            let list = CalendarLinkGuide.universities(in: country)
            #expect(!list.isEmpty && list.allSatisfy { $0.guide.country == country } && Set(list.map(\.id)).count == list.count)
        }
        #expect(CalendarLinkGuide.universities(in: .hu).map(\.name).first == "Budapesti Corvinus Egyetem")
    }

    @Test func zielonaGoraIsAPolishGroupCalendarGuideWithItsOwnSteps() throws {
        let guide = try #require(CalendarLinkGuide.all.first { $0.id == "uz" })
        #expect(guide.country == .pl && guide.system == "Plan zajęć UZ" && guide.help?.host == "plan.uz.zgora.pl")
        #expect(guide.stepKeys.count == 3 && guide.noteKey == nil)
        #expect(CalendarLinkGuide.universities(in: .pl, matching: "zielonogorski").map(\.guide.id) == ["uz"])
        #expect(CalendarLinkGuide.universities(in: .sk, matching: "zielonogorski").isEmpty)
        #expect(Set(guide.stepKeys).isSubset(of: Set(DynamicL10nKeys.allKeys)))
    }

    @Test func theCountryIsSuggestedFromRegionThenLanguage() {
        #expect(CalendarLinkGuide.Country.suggested(region: "CZ", language: "sk") == .cz)
        #expect(CalendarLinkGuide.Country.suggested(region: "AT", language: "hu") == .hu)
        #expect(CalendarLinkGuide.Country.suggested(region: "US", language: "en") == .sk)
        #expect(CalendarLinkGuide.Country.suggested(region: nil, language: nil) == .sk)
    }

    @Test func everyGuideIsComplete() {
        #expect(Set(CalendarLinkGuide.all.map(\.id)).count == CalendarLinkGuide.all.count)
        #expect(Set(CalendarLinkGuide.all.map(\.country)) == Set(CalendarLinkGuide.Country.allCases).subtracting([.ua]))
        #expect(CalendarLinkGuide.universities(in: .ua).isEmpty && CalendarLinkGuide.connectors(in: .ua).count == 1)
        for guide in CalendarLinkGuide.all {
            #expect(!guide.universities.isEmpty && guide.stepKeys.count >= 2)
            if let help = guide.help { #expect(help.scheme == "https" && help.host != nil) }
        }
        // The keys are in the catalog check of DynamicL10nKeyTests.
        #expect(Set(CalendarLinkGuide.allL10nKeys).isSubset(of: Set(DynamicL10nKeys.allKeys)))
    }
}

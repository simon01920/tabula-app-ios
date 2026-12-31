import Foundation
import Testing
@testable import TimetableUI

/// CALENDAR_LINKS §5: the "Find your university" list.
@Suite("Calendar link guide")
struct CalendarLinkGuideTests {
    @Test func searchIgnoresCaseAndAccentsAndNeedsEveryWord() {
        #expect(CalendarLinkGuide.search("").count == CalendarLinkGuide.all.count)
        #expect(CalendarLinkGuide.search("palackeho").map(\.id) == ["stag"])
        #expect(CalendarLinkGuide.search("uniwersytet warszawski").map(\.id) == ["usos"])
        #expect(CalendarLinkGuide.search("ELTE").map(\.id) == ["neptun"])
        #expect(CalendarLinkGuide.search("komenskeho fmfi").map(\.id) == ["candle"])
        #expect(CalendarLinkGuide.search("karlova").map(\.id) == ["sis"])
        #expect(CalendarLinkGuide.search("warszawski brno").isEmpty)
    }

    @Test func everyGuideIsComplete() {
        #expect(Set(CalendarLinkGuide.all.map(\.id)).count == CalendarLinkGuide.all.count)
        #expect(Set(CalendarLinkGuide.all.map(\.country)) == Set(CalendarLinkGuide.Country.allCases))
        for guide in CalendarLinkGuide.all {
            #expect(!guide.universities.isEmpty && guide.stepKeys.count >= 2)
            if let help = guide.help { #expect(help.scheme == "https" && help.host != nil) }
        }
        // The keys are in the catalog check of DynamicL10nKeyTests.
        #expect(Set(CalendarLinkGuide.allL10nKeys).isSubset(of: Set(DynamicL10nKeys.allKeys)))
    }
}

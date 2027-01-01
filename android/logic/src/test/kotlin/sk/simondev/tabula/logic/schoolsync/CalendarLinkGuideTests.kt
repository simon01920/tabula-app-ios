package sk.simondev.tabula.logic.schoolsync

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.logic.formatting.DynamicL10nKeys

/** CALENDAR_LINKS §5: the "Find your university" list. */
class CalendarLinkGuideTests {
    private fun found(query: String) = CalendarLinkGuide.search(query).map { it.id }

    @Test fun searchIgnoresCaseAndAccentsAndNeedsEveryWord() {
        CalendarLinkGuide.search("") shouldBe CalendarLinkGuide.all
        found("palackeho") shouldBe listOf("stag")
        found("uniwersytet warszawski") shouldBe listOf("usos")
        found("ELTE") shouldBe listOf("neptun")
        found("komenskeho fmfi") shouldBe listOf("candle")
        found("karlova") shouldBe listOf("sis")
        found("warszawski brno") shouldBe emptyList()
    }

    @Test fun everyGuideIsComplete() {
        CalendarLinkGuide.all.map { it.id }.toSet().size shouldBe CalendarLinkGuide.all.size
        CalendarLinkGuide.all.map { it.country }.toSet() shouldBe CalendarLinkGuide.Country.entries.toSet()
        for (guide in CalendarLinkGuide.all) {
            expect(guide.universities.isNotEmpty() && guide.stepKeys.size >= 2, guide.id)
            expect(guide.help == null || Regex("https://[a-z.-]+/.*").matches(guide.help), guide.help)
        }
        // The keys are in the catalog check of the dynamic keys.
        expect(DynamicL10nKeys.allKeys.containsAll(CalendarLinkGuide.allL10nKeys))
    }
}

package sk.simondev.tabula.logic.schoolsync

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.logic.formatting.DynamicL10nKeys

/** CALENDAR_LINKS §5: the "Find your university" list. */
class CalendarLinkGuideTests {
    private fun found(query: String) = CalendarLinkGuide.Country.entries.flatMap { CalendarLinkGuide.universities(it, query) }.map { "${it.name}|${it.detail}" }

    @Test fun searchIgnoresCaseAndAccentsAndNeedsEveryWord() {
        found("palackeho") shouldBe listOf("Univerzita Palackého v Olomouci|UPOL · IS/STAG")
        found("uniwersytet warszawski") shouldBe listOf("Uniwersytet Warszawski|UW · USOS")
        found("zielonogorski") shouldBe listOf("Uniwersytet Zielonogórski|UZ · Plan zajęć UZ")
        found("uz plan zajec") shouldBe found("zielonogorski")
        found("ZIELONOGÓRSKI") shouldBe found("zielonogorski")
        found("ELTE") shouldBe listOf("Eötvös Loránd Tudományegyetem|ELTE · Neptun")
        found("komenskeho fmfi") shouldBe listOf("Univerzita Komenského v Bratislave, FMFI|UK · Candle")
        found("karlova") shouldBe listOf("Univerzita Karlova|UK · SIS")
        found("ambis") shouldBe listOf("AMBIS|IS MU")
        found("warszawski brno") shouldBe emptyList()
        // ł has no decomposition: it is folded by hand, in the list and in the query.
        found("lodzki") shouldBe listOf("Uniwersytet Łódzki|UŁ · USOS")
        found("ŁÓDZKI") shouldBe found("lodzki")
        found("wroclawski") shouldBe listOf("Uniwersytet Wrocławski|UWr · USOS")
    }

    @Test fun aCountryListsEachOfItsUniversitiesOnceByName() {
        found("").size shouldBe CalendarLinkGuide.all.sumOf { it.universities.size }
        found("").toSet().size shouldBe found("").size
        for (country in CalendarLinkGuide.Country.entries) {
            val list = CalendarLinkGuide.universities(country)
            expect(list.isNotEmpty() && list.all { it.guide.country == country } && list.map { it.id }.toSet().size == list.size)
        }
        CalendarLinkGuide.universities(CalendarLinkGuide.Country.hu).first().name shouldBe "Budapesti Corvinus Egyetem"
    }

    @Test fun zielonaGoraIsAPolishGroupCalendarGuideWithItsOwnSteps() {
        val guide = CalendarLinkGuide.all.first { it.id == "uz" }
        expect(guide.country == CalendarLinkGuide.Country.pl && guide.system == "Plan zajęć UZ" && guide.help == "https://plan.uz.zgora.pl/")
        expect(guide.stepKeys.size == 3 && guide.noteKey == null)
        CalendarLinkGuide.universities(CalendarLinkGuide.Country.pl, "zielonogorski").map { it.guide.id } shouldBe listOf("uz")
        CalendarLinkGuide.universities(CalendarLinkGuide.Country.sk, "zielonogorski") shouldBe emptyList()
        expect(DynamicL10nKeys.allKeys.containsAll(guide.stepKeys))
    }

    @Test fun theCountryIsSuggestedFromRegionThenLanguage() {
        CalendarLinkGuide.Country.suggested("CZ", "sk") shouldBe CalendarLinkGuide.Country.cz
        CalendarLinkGuide.Country.suggested("AT", "hu") shouldBe CalendarLinkGuide.Country.hu
        CalendarLinkGuide.Country.suggested("US", "en") shouldBe CalendarLinkGuide.Country.sk
        CalendarLinkGuide.Country.suggested(null, null) shouldBe CalendarLinkGuide.Country.sk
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

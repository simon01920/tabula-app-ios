package sk.simondev.tabula.logic.editors

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.holidays.HolidayRequest
import sk.simondev.tabula.core.model.BreakKind
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.logic.editors.HolidayLookupModel.Notice
import sk.simondev.tabula.logic.editors.HolidayLookupModel.Phase
import sk.simondev.tabula.logic.samples.*

/** The "Find Holidays" page. */
class HolidayLookupModelTests {
    private fun model(country: String?, existing: List<LocalDateRange> = emptyList()) =
        HolidayLookupModel.of(country, "en", date("2026-12-28"), Weekday.workweek, existing)

    private fun openHolidays(day: String, type: String = "Public", region: String? = null): ByteArray {
        val area = if (region == null) """"nationwide":true""" else """"nationwide":false,"subdivisions":[{"code":"$region","shortName":"x"}]"""
        return """[{"startDate":"$day","endDate":"$day","type":"$type","name":[{"language":"EN","text":"$type $day"}],$area}]""".toByteArray()
    }

    private fun nager(day: String) =
        """[{"date":"$day","localName":"Day","name":"Day","global":true,"counties":null,"types":["Public"]}]""".toByteArray()

    private fun regions(code: String) = """[{"code":"$code","name":[{"language":"EN","text":"Bratislava"}]}]""".toByteArray()
    private val empty = "[]".toByteArray()

    @Test fun findsPicksAndAdds() {
        var model = model("sk")
        model.country shouldBe "SK"
        model.phase shouldBe Phase.idle
        model = model.receivingRegions(regions("SK-BL"), model.regionsRequest!!)
        model.regions.map { it.code } shouldBe listOf("SK-BL")
        val (loading, requests) = model.finding()
        requests.size shouldBe 2
        loading.phase shouldBe Phase.loading
        val (loaded, more) = loading.receiving(
            mapOf(requests[0] to openHolidays("2027-01-06"), requests[1] to openHolidays("2027-03-01", "School", "SK-BL")), requests,
        )
        more shouldBe emptyList()
        loaded.phase shouldBe Phase.loaded
        loaded.notices shouldBe emptyList()
        loaded.selected.map { it.kind } shouldBe listOf(BreakKind.holiday)
        loaded.candidates(BreakKind.vacation).size shouldBe 1
        model = loaded.selectingRegion("SK-BL")
        model.selected.size shouldBe 2
        model = model.toggling(model.selected[0].id)
        model.selected.map { it.kind } shouldBe listOf(BreakKind.vacation)

        val scenario = SampleScenarios.secondary()
        val before = TermsDraft.of(scenario.timetable.id, scenario.database)
        val draft = before.addingBreaks(model.selected).addingBreaks(model.selected)
        draft.breaks.size shouldBe before.breaks.size + 1
        draft.breaks.last().kind shouldBe BreakKind.vacation
        expect(draft.canSave)
    }

    @Test fun aFailedSourceDoesNotHideTheOther() {
        val (model, first) = model("SK").finding()
        // Public holidays fail: Nager.Date is asked, and one of its two years fails too.
        val (waiting, second) = model.receiving(mapOf(first[1] to openHolidays("2027-03-01", "School")), first)
        second.map { it.kind } shouldBe listOf(HolidayRequest.Kind.Nager, HolidayRequest.Kind.Nager)
        waiting.phase shouldBe Phase.loading
        val (partly, none) = waiting.receiving(mapOf(second[1] to nager("2027-01-06")), second)
        none shouldBe emptyList()
        partly.phase shouldBe Phase.loaded
        partly.notices shouldBe listOf(Notice.publicFailed)
        partly.candidates.size shouldBe 2

        val (again, third) = partly.finding()
        val publicOnly = again.receiving(mapOf(third[0] to openHolidays("2027-01-06")), third).also { it.requests shouldBe emptyList() }.model
        publicOnly.phase shouldBe Phase.loaded
        publicOnly.notices shouldBe listOf(Notice.schoolFailed)
        publicOnly.candidates.size shouldBe 1

        val (offline, fourth) = publicOnly.finding()
        val (still, last) = offline.receiving(emptyMap(), fourth)
        val failed = still.receiving(emptyMap(), last).also { it.requests shouldBe emptyList() }.model
        failed.phase shouldBe Phase.failed
        failed.notices shouldBe listOf(Notice.publicFailed, Notice.schoolFailed)
        failed.candidates shouldBe emptyList()
    }

    @Test fun emptyAnswers() {
        val (spain, first) = model("ES").finding()
        val (waiting, second) = spain.receiving(mapOf(first[0] to empty, first[1] to empty), first)
        val found = waiting.receiving(mapOf(second[0] to empty, second[1] to nager("2027-01-06")), second).model
        found.phase shouldBe Phase.loaded
        found.notices shouldBe listOf(Notice.noSchool)
        found.candidates.size shouldBe 1

        model("GB").regionsRequest shouldBe null
        val (britain, requests) = model("GB").finding()
        val (done, none) = britain.receiving(mapOf(requests[0] to empty, requests[1] to empty), requests)
        none shouldBe emptyList()
        done.phase shouldBe Phase.loaded
        done.notices shouldBe listOf(Notice.noPublic, Notice.noSchool)
    }

    @Test fun outdatedAnswersAreIgnored() {
        val (slovakia, old) = model("SK").finding()
        val czechia = slovakia.selectingCountry("CZ")
        czechia.receiving(mapOf(old[0] to openHolidays("2027-01-06")), old) shouldBe HolidayLookupModel.Step(czechia, emptyList())
        czechia.receivingRegions(regions("SK-BL"), slovakia.regionsRequest!!) shouldBe czechia
        czechia.phase shouldBe Phase.idle
        czechia.candidates shouldBe emptyList()
        czechia.selectingCountry("XX").country shouldBe "CZ"
        val unknown = model("XK")
        unknown.country shouldBe null
        unknown.finding() shouldBe HolidayLookupModel.Step(unknown, emptyList())
        unknown.phase shouldBe Phase.idle
    }

    @Test fun existingBreaksStayUnticked() {
        val (model, requests) = model("SK", listOf(LocalDateRange(date("2027-01-06")))).finding()
        val found = model.receiving(mapOf(requests[0] to openHolidays("2027-01-06"), requests[1] to empty), requests).model
        val toggled = found.toggling(found.candidates[0].id)
        expect(toggled.candidates[0].isAlreadyAdded && toggled.selected.isEmpty())
    }
}

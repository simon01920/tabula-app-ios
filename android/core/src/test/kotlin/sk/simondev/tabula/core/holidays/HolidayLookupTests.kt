package sk.simondev.tabula.core.holidays

import java.time.Instant
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.*
import sk.simondev.tabula.core.schedule.ScheduleWorld
import sk.simondev.tabula.core.share.ShareLimits
import sk.simondev.tabula.core.share.ShareText

/** Fixtures are trimmed answers of the live services (2026-12-28), shared with the Swift tests; no test uses the network. */
class HolidayLookupTests {
    private val today = date("2026-12-28")

    private fun fixture(name: String) = java.io.File(Golden.fixtures, "holidays/$name.json").readBytes()

    private fun entries(country: String): List<HolidayEntry> = HolidayLookup.requests(country, "en", today).flatMap { request ->
        val part = if (request.kind == HolidayRequest.Kind.OpenHolidays(BreakKind.holiday)) "public" else "school"
        HolidayLookup.entries(fixture("$country-$part"), request, "en", today)
    }

    private fun candidates(
        entries: List<HolidayEntry>, region: String? = null, days: Set<Weekday> = Weekday.workweek, existing: List<LocalDateRange> = emptyList(),
    ) = HolidayLookup.candidates(entries, region, days, existing)

    private fun summary(candidates: List<HolidayCandidate>) =
        candidates.map { "${if (it.isSelected) "x" else "-"} ${it.range.start} ${it.range.end} ${it.name}" }

    private fun parse(json: String): List<HolidayEntry> =
        HolidayLookup.entries(json.toByteArray(), HolidayLookup.requests("SK", "en", today)[1], "en", today)

    private fun day(text: String) = LocalDateRange(date(text))

    // Requests

    @Test fun countryLists() {
        HolidayLookup.countries.size shouldBe 204
        HolidayLookup.countries.toSet().size shouldBe 204
        HolidayLookup.openHolidaysCountries.size shouldBe 36
        expect(HolidayLookup.countries.containsAll(HolidayLookup.openHolidaysCountries))
    }

    @Test fun requestURLs() {
        fun urls(country: String, language: String, today: String) = HolidayLookup.requests(country, language, date(today)).map { it.url }
        urls("SK", "sk", "2026-12-28") shouldBe listOf(
            "https://openholidaysapi.org/PublicHolidays?countryIsoCode=SK&languageIsoCode=SK&validFrom=2026-12-28&validTo=2027-12-28",
            "https://openholidaysapi.org/SchoolHolidays?countryIsoCode=SK&languageIsoCode=SK&validFrom=2026-12-28&validTo=2027-12-28",
        )
        urls("GB", "en", "2026-12-28") shouldBe
            listOf("https://date.nager.at/api/v3/PublicHolidays/2026/GB", "https://date.nager.at/api/v3/PublicHolidays/2027/GB")
        expect(urls("DE", "sr-Latn", "2028-02-29")[0].endsWith("languageIsoCode=SR&validFrom=2028-02-29&validTo=2029-02-28"))
        expect("languageIsoCode=EN&" in urls("DE", "&x", "2026-12-28")[0])
        urls("XX", "en", "2026-12-28") + urls("sk", "en", "2026-12-28") shouldBe emptyList()
        HolidayLookup.regionsRequest("GB", "en") shouldBe null
        expect("/Groups?" in HolidayLookup.regionsRequest("BE", "en")!!.url)
        expect("/Subdivisions?" in HolidayLookup.regionsRequest("FR", "fr")!!.url)
    }

    // Countries

    @Test fun slovakiaByRegion() {
        HolidayLookup.regions(fixture("SK-regions"), "sk").map { it.depth } shouldBe List(8) { 0 }
        val entries = entries("SK")
        val spring = candidates(entries, "SK-BL").filter { it.kind == BreakKind.vacation && it.range.start.month <= 3 && "Spring" in it.name }
        spring.map { it.range.start to it.isSelected } shouldBe listOf(date("2027-03-01") to true)
        // Without a region the three spring weeks are offered, none ticked.
        val open = candidates(entries)
        expect(open.filter { it.kind == BreakKind.vacation }.all { !it.isSelected && it.isRegional })
        expect(open.filter { it.kind == BreakKind.holiday }.all { it.isSelected && !it.isRegional })
        // 1 and 8 May 2027 and 26 December 2027 are weekends.
        expect(open.none { it.range == day("2027-05-01") })
        expect(candidates(entries, days = setOf(Weekday.saturday)).any { it.range == day("2027-05-01") })
        open shouldBe open.sortedWith(compareBy({ it.range.start }, { it.range.end }, { it.name }))
    }

    @Test fun germanyKindsOfSchoolAndExceptions() {
        val entries = entries("DE")
        // Two calendars for two kinds of school in one state: named, not ticked.
        val mv = candidates(entries, "DE-MV").filter { it.name.startsWith("Christmas") }
        expect("Christmas Holidays (MV-BBS)" in mv.map { it.name } && mv.none { it.isSelected })
        // The islands' summer holidays are an exception inside Schleswig-Holstein.
        val sh = candidates(entries, "DE-SH").filter { it.name.startsWith("Summer") }
        sh.size shouldBe 2
        sh.filter { it.isSelected }.map { it.name } shouldBe listOf("Summer Holidays")
        // Corpus Christi is a holiday in Bavaria, not in Schleswig-Holstein.
        fun corpus(region: String) = candidates(entries, region).firstOrNull { it.name == "Corpus Christi" }?.isSelected
        listOf(corpus("DE-BY"), corpus("DE-SH")) shouldBe listOf(true, null)
        // Augsburg's own holiday: a part of Bavaria, unticked there, ticked for Augsburg, which also gets Bavaria's.
        fun augsburg(region: String) = candidates(entries, region, setOf(Weekday.sunday)).firstOrNull { "Peace" in it.name }?.isSelected
        listOf(augsburg("DE-BY"), augsburg("DE-BY-AU"), corpus("DE-BY-AU")) shouldBe listOf(false, true, true)
        val regions = HolidayLookup.regions(fixture("DE-regions"), "en")
        regions.map { it.depth } shouldBe listOf(0, 1, 0, 0)
        regions[1].code shouldBe "DE-BY-AU"
    }

    @Test fun franceByZone() {
        val entries = entries("FR")
        fun winter(region: String) = candidates(entries, region).filter { it.name == "Winter Holidays" }.map { it.range.start.isoString }
        // An academy ("FR-ZC-CR") lies in its zone.
        listOf("FR-ZA", "FR-ZB", "FR-ZC", "FR-ZC-CR").map(::winter) shouldBe
            listOf(listOf("2027-02-14"), listOf("2027-02-21"), listOf("2027-02-07"), listOf("2027-02-07"))
        expect(candidates(entries, "FR-ZA").none { "End of lessons" in it.name })
        // Alsace only.
        expect(candidates(entries, "FR-GE").any { it.name == "Good Friday" && !it.isSelected })
    }

    @Test fun britainFromNager() {
        val request = HolidayLookup.requests("GB", "en", today)[1]
        val lines = summary(candidates(HolidayLookup.entries(fixture("GB-nager2027"), request, "en", today)))
        // The last day of the window counts.
        for (line in listOf(
            "x 2027-03-26 2027-03-26 Good Friday", "- 2027-11-30 2027-11-30 Saint Andrew's Day", "x 2027-12-28 2027-12-28 Boxing Day",
        )) expect(line in lines, line)
        HolidayLookup.entries(fixture("GB-nager2027"), request, "en", date("2027-09-01")).map { it.range.start.isoString } shouldBe
            listOf("2027-11-30", "2027-12-27", "2027-12-28")
    }

    // Rules

    @Test fun belgiumByCommunity() {
        val entries = parse(
            """
            [{"startDate":"2027-02-08","endDate":"2027-02-14","type":"School","name":[{"language":"EN","text":"Carnival"}],
              "nationwide":false,"groups":[{"code":"BE-NL","shortName":"NL"}]},
             {"startDate":"2027-02-22","endDate":"2027-03-07","type":"School","name":[{"language":"EN","text":"Carnival"}],
              "nationwide":false,"groups":[{"code":"BE-FR","shortName":"FR"}]}]
            """,
        )
        summary(candidates(entries, "BE-FR")) shouldBe listOf("x 2027-02-22 2027-03-07 Carnival")
        candidates(entries).map { it.isSelected } shouldBe listOf(false, false)
    }

    @Test fun alreadyAddedIsNotTicked() {
        val day = day("2027-01-06")
        val found = candidates(entries("SK"), existing = listOf(day)).first { it.range == day && it.kind == BreakKind.holiday }
        expect(found.isAlreadyAdded && !found.isSelected)
    }

    @Test fun malformedEntriesAreSkipped() {
        val good = """{"startDate":"2027-01-06","endDate":"2027-01-06","type":"Public","name":[{"language":"EN","text":"A\u0007 B"}],"nationwide":true,"comment":7}"""
        val entries = parse(
            """
            [$good, 3, null, {}, {"startDate":"2027-02-30","endDate":"2027-03-01","type":"Public","name":[{"text":"x"}]},
             {"startDate":"2027-03-02","endDate":"2027-03-01","type":"Public","name":[{"text":"x"}]},
             {"startDate":"2027-01-01","endDate":"9999-12-31","type":"Public","name":[{"text":"x"}]},
             {"startDate":"2027-03-02","endDate":"2027-03-02","type":"Public","name":[]}]
            """,
        )
        entries.map { it.name } shouldBe listOf("A B")
        parse("[]") shouldBe emptyList()
        for (bad in listOf("", "{}", "<html>", "[1,2]", """[{"startDate":"soon"}]""", "[".repeat(100_000))) {
            expectThrows<HolidayLookupError>(bad.take(30)) { parse(bad) }
        }
        val long = good.replace("""A\u0007 B""", "é".repeat(300))
        ShareText.length(parse("[$long]")[0].name) shouldBe ShareLimits.maxNameLength
    }

    @Test fun onlyDaysOffAreOffered() {
        fun entry(type: String, scope: String) =
            """{"startDate":"2027-05-03","endDate":"2027-05-03","type":"$type","temporalScope":"$scope","name":[{"language":"EN","text":"$type$scope"}],"nationwide":true}"""
        val entries = parse("[${entry("BackToSchool", "FullDay")},${entry("Optional", "FullDay")},${entry("Public", "HalfDay")}]")
        summary(candidates(entries)) shouldBe listOf("- 2027-05-03 2027-05-03 PublicHalfDay")
    }

    @Test fun nagerNamesFollowTheLanguage() {
        val json = """[{"date":"2027-01-01","localName":"元日","name":"New Year's Day","global":true,"counties":null,"types":["Public"]}]"""
        val request = HolidayLookup.nagerRequests("JP", today)[1]
        listOf("en", "ja").map { HolidayLookup.entries(json.toByteArray(), request, it, today)[0].name } shouldBe listOf("New Year's Day", "元日")
    }

    // Reminders

    /** An added holiday silences lesson and pack-tonight reminders of its days (they read resolved lessons). */
    @Test fun holidaysSilenceLessonAndPackReminders() {
        val world = ScheduleWorld()
        for (day in Weekday.workweek) world.lesson(world.math, day, period = 1, bringList = listOf("Ruler"))
        world.holiday("2026-10-13", "2026-10-14")
        val now: Instant = Fixture.utc("2026-10-11", "10:00")
        val lessons = world.resolver.occurrences(DateInterval(now, now.plusSeconds(6 * 86_400)))
        val plan = ReminderPlanner.plan(PlannerFixture.input(
            now = now, context = world.context,
            rules = listOf(
                PlannerFixture.rule(1, ReminderTarget.lesson, listOf(ReminderOffset.MinutesBefore(10))),
                PlannerFixture.rule(2, ReminderTarget.packTonight, listOf(ReminderOffset.DaysBefore(1, time("19:00")))),
            ),
            lessons = lessons, packTonight = PackTonightDay.days(lessons),
        ))
        fun days(category: ReminderCategory) =
            plan.notifications.filter { it.categoryID == category }.map { world.context.localDate(it.fireDate).isoString }.toSet()
        days(ReminderCategory.lesson) shouldBe setOf("2026-10-12", "2026-10-15", "2026-10-16")
        days(ReminderCategory.packTonight) shouldBe setOf("2026-10-11", "2026-10-14", "2026-10-15")
    }
}

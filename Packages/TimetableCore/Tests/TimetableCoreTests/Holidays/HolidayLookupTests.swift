import Foundation
import Testing
@testable import TimetableCore

/// STUDENT_TOOLS §1. Fixtures are trimmed answers of the live services (2026-12-28); no test uses the network.
@Suite("Holiday lookup")
struct HolidayLookupTests {
    static let today = Fixture.date("2026-12-28")

    static func fixture(_ name: String) throws -> Data {
        try Data(contentsOf: RepositoryFile.url("Packages/TimetableCore/Tests/Fixtures/holidays/\(name).json"))
    }

    static func entries(_ country: String, language: String = "en") throws -> [HolidayEntry] {
        try HolidayLookup.requests(country: country, language: language, today: today).flatMap { request in
            let part = request.kind == .openHolidays(.holiday) ? "public" : "school"
            return try HolidayLookup.entries(from: fixture("\(country)-\(part)"), for: request, language: language, today: today)
        }
    }

    static func candidates(_ entries: [HolidayEntry], region: String? = nil, days: Set<Weekday> = Weekday.workweek,
                           existing: [LocalDateRange] = []) -> [HolidayCandidate] {
        HolidayLookup.candidates(entries, region: region, enabledDays: days, existing: existing)
    }

    static func summary(_ candidates: [HolidayCandidate]) -> [String] {
        candidates.map { "\($0.isSelected ? "x" : "-") \($0.range.start) \($0.range.end) \($0.name)" }
    }

    static func parse(_ json: String, country: String = "SK", request index: Int = 1) throws -> [HolidayEntry] {
        let request = HolidayLookup.requests(country: country, language: "en", today: today)[index]
        return try HolidayLookup.entries(from: Data(json.utf8), for: request, language: "en", today: today)
    }

    // MARK: Requests

    @Test func countryLists() {
        #expect(HolidayLookup.countries.count == 204 && Set(HolidayLookup.countries).count == 204)
        #expect(HolidayLookup.openHolidaysCountries.count == 36)
        #expect(Set(HolidayLookup.openHolidaysCountries).isSubset(of: HolidayLookup.countries))
    }

    @Test func requestURLs() {
        let urls = { (country: String, language: String, today: String) in
            HolidayLookup.requests(country: country, language: language, today: Fixture.date(today)).map(\.url.absoluteString)
        }
        #expect(urls("SK", "sk", "2026-12-28") == [
            "https://openholidaysapi.org/PublicHolidays?countryIsoCode=SK&languageIsoCode=SK&validFrom=2026-12-28&validTo=2027-12-28",
            "https://openholidaysapi.org/SchoolHolidays?countryIsoCode=SK&languageIsoCode=SK&validFrom=2026-12-28&validTo=2027-12-28",
        ])
        #expect(urls("GB", "en", "2026-12-28") == ["https://date.nager.at/api/v3/PublicHolidays/2026/GB",
                                                   "https://date.nager.at/api/v3/PublicHolidays/2027/GB"])
        #expect(urls("DE", "sr-Latn", "2028-02-29")[0].hasSuffix("languageIsoCode=SR&validFrom=2028-02-29&validTo=2029-02-28"))
        #expect(urls("DE", "&x", "2026-12-28")[0].contains("languageIsoCode=EN&"))
        #expect(urls("XX", "en", "2026-12-28").isEmpty && urls("sk", "en", "2026-12-28").isEmpty)
        #expect(HolidayLookup.regionsRequest(country: "GB", language: "en") == nil)
        #expect(HolidayLookup.regionsRequest(country: "BE", language: "en")?.url.path == "/Groups")
        #expect(HolidayLookup.regionsRequest(country: "FR", language: "fr")?.url.path == "/Subdivisions")
    }

    // MARK: Countries

    @Test func slovakiaByRegion() throws {
        let regions = try HolidayLookup.regions(from: Self.fixture("SK-regions"), language: "sk")
        #expect(regions.count == 8 && regions.allSatisfy { $0.depth == 0 })
        let entries = try Self.entries("SK")
        let bratislava = Self.candidates(entries, region: "SK-BL")
        #expect(bratislava.contains { $0.name.contains("Spring") && $0.range.start == Fixture.date("2027-03-01") && $0.isSelected })
        #expect(bratislava.filter { $0.kind == .vacation && $0.range.start.month <= 3 && $0.name.contains("Spring") }.count == 1)
        // Without a region the three spring weeks are offered, none ticked.
        let open = Self.candidates(entries)
        #expect(open.filter { $0.kind == .vacation }.allSatisfy { !$0.isSelected && $0.isRegional })
        #expect(open.filter { $0.kind == .holiday }.allSatisfy { $0.isSelected && !$0.isRegional })
        // 1 and 8 May 2027 and 26 December 2027 are weekends.
        #expect(!open.contains { $0.range == LocalDateRange(day: Fixture.date("2027-05-01")) })
        #expect(Self.candidates(entries, days: [.saturday]).contains { $0.range == LocalDateRange(day: Fixture.date("2027-05-01")) })
        #expect(open == open.sorted { ($0.range.start, $0.range.end, $0.name) < ($1.range.start, $1.range.end, $1.name) })
    }

    @Test func germanyKindsOfSchoolAndExceptions() throws {
        let entries = try Self.entries("DE")
        // Two calendars for two kinds of school in one state: named, not ticked.
        let mv = Self.candidates(entries, region: "DE-MV").filter { $0.name.hasPrefix("Christmas") }
        #expect(mv.map(\.name).contains("Christmas Holidays (MV-BBS)") && mv.allSatisfy { !$0.isSelected })
        // The islands' summer holidays are an exception inside Schleswig-Holstein.
        let sh = Self.candidates(entries, region: "DE-SH").filter { $0.name.hasPrefix("Summer") }
        #expect(sh.count == 2 && sh.filter(\.isSelected).map(\.name) == ["Summer Holidays"])
        // Corpus Christi is a holiday in Bavaria, not in Schleswig-Holstein.
        let corpus = { (region: String) in Self.candidates(entries, region: region).first { $0.name == "Corpus Christi" }?.isSelected }
        #expect(corpus("DE-BY") == true && corpus("DE-SH") == nil)
        // Augsburg's own holiday: a part of Bavaria, unticked there, ticked for Augsburg, which also gets Bavaria's.
        let augsburg = { (region: String) in
            Self.candidates(entries, region: region, days: [.sunday]).first { $0.name.contains("Peace") }?.isSelected
        }
        #expect(augsburg("DE-BY") == false && augsburg("DE-BY-AU") == true && corpus("DE-BY-AU") == true)
        let regions = try HolidayLookup.regions(from: Self.fixture("DE-regions"), language: "en")
        #expect(regions.map(\.depth) == [0, 1, 0, 0] && regions[1].code == "DE-BY-AU")
    }

    @Test func franceByZone() throws {
        let entries = try Self.entries("FR")
        let winter = { (region: String) in
            Self.candidates(entries, region: region).filter { $0.name == "Winter Holidays" }.map(\.range.start.isoString)
        }
        #expect(winter("FR-ZA") == ["2027-02-14"] && winter("FR-ZB") == ["2027-02-21"] && winter("FR-ZC") == ["2027-02-07"])
        #expect(winter("FR-ZC-CR") == ["2027-02-07"], "an academy lies in its zone")
        #expect(!Self.candidates(entries, region: "FR-ZA").contains { $0.name.contains("End of lessons") })
        #expect(Self.candidates(entries, region: "FR-GE").contains { $0.name == "Good Friday" && !$0.isSelected }, "Alsace only")
    }

    @Test func britainFromNager() throws {
        let request = HolidayLookup.requests(country: "GB", language: "en", today: Self.today)[1]
        let entries = try HolidayLookup.entries(from: Self.fixture("GB-nager2027"), for: request, language: "en", today: Self.today)
        let lines = Self.summary(Self.candidates(entries))
        #expect(lines.contains("x 2027-03-26 2027-03-26 Good Friday"))
        #expect(lines.contains("- 2027-11-30 2027-11-30 Saint Andrew's Day"))
        #expect(lines.contains("x 2027-12-28 2027-12-28 Boxing Day"), "the last day of the window counts")
        let later = try HolidayLookup.entries(from: Self.fixture("GB-nager2027"), for: request, language: "en",
                                              today: Fixture.date("2027-09-01"))
        #expect(later.map(\.range.start.isoString) == ["2027-11-30", "2027-12-27", "2027-12-28"])
    }

    // MARK: Rules

    @Test func belgiumByCommunity() throws {
        let entries = try Self.parse("""
            [{"startDate":"2027-02-08","endDate":"2027-02-14","type":"School","name":[{"language":"EN","text":"Carnival"}],
              "nationwide":false,"groups":[{"code":"BE-NL","shortName":"NL"}]},
             {"startDate":"2027-02-22","endDate":"2027-03-07","type":"School","name":[{"language":"EN","text":"Carnival"}],
              "nationwide":false,"groups":[{"code":"BE-FR","shortName":"FR"}]}]
            """)
        #expect(Self.summary(Self.candidates(entries, region: "BE-FR")) == ["x 2027-02-22 2027-03-07 Carnival"])
        #expect(Self.candidates(entries).map(\.isSelected) == [false, false])
    }

    @Test func alreadyAddedIsNotTicked() throws {
        let day = LocalDateRange(day: Fixture.date("2027-01-06"))
        let found = try #require(Self.candidates(Self.entries("SK"), existing: [day]).first { $0.range == day && $0.kind == .holiday })
        #expect(found.isAlreadyAdded && !found.isSelected)
    }

    @Test func malformedEntriesAreSkipped() throws {
        let good = #"{"startDate":"2027-01-06","endDate":"2027-01-06","type":"Public","name":[{"language":"EN","text":"A\u0007 B"}],"nationwide":true,"comment":7}"#
        let entries = try Self.parse("""
            [\(good), 3, null, {}, {"startDate":"2027-02-30","endDate":"2027-03-01","type":"Public","name":[{"text":"x"}]},
             {"startDate":"2027-03-02","endDate":"2027-03-01","type":"Public","name":[{"text":"x"}]},
             {"startDate":"2027-01-01","endDate":"9999-12-31","type":"Public","name":[{"text":"x"}]},
             {"startDate":"2027-03-02","endDate":"2027-03-02","type":"Public","name":[]}]
            """)
        #expect(entries.map(\.name) == ["A B"])
        #expect(try Self.parse("[]").isEmpty)
        for bad in ["", "{}", "<html>", "[1,2]", "[{\"startDate\":\"soon\"}]", String(repeating: "[", count: 100_000)] {
            #expect(throws: HolidayLookupError()) { try Self.parse(bad) }
        }
        let long = good.replacingOccurrences(of: #"A\u0007 B"#, with: String(repeating: "é", count: 300))
        #expect(try Self.parse("[\(long)]")[0].name.unicodeScalars.count == ShareLimits.maxNameLength)
    }

    @Test func onlyDaysOffAreOffered() throws {
        let entry = { (type: String, scope: String) in
            #"{"startDate":"2027-05-03","endDate":"2027-05-03","type":"\#(type)","temporalScope":"\#(scope)","name":[{"language":"EN","text":"\#(type)\#(scope)"}],"nationwide":true}"#
        }
        let entries = try Self.parse("[\(entry("BackToSchool", "FullDay")),\(entry("Optional", "FullDay")),\(entry("Public", "HalfDay"))]")
        #expect(Self.summary(Self.candidates(entries)) == ["- 2027-05-03 2027-05-03 PublicHalfDay"])
    }

    @Test func nagerNamesFollowTheLanguage() throws {
        let json = Data(#"[{"date":"2027-01-01","localName":"元日","name":"New Year's Day","global":true,"counties":null,"types":["Public"]}]"#.utf8)
        let request = HolidayLookup.nagerRequests(country: "JP", today: Self.today)[1]
        let name = { (language: String) in
            try HolidayLookup.entries(from: json, for: request, language: language, today: Self.today)[0].name
        }
        #expect(try name("en") == "New Year's Day" && name("ja") == "元日")
    }

    // MARK: Reminders

    /// An added holiday silences lesson and pack-tonight reminders of its days (they read resolved lessons).
    @Test func holidaysSilenceLessonAndPackReminders() throws {
        var world = ScheduleWorld()
        for day in Weekday.workweek { world.lesson(world.math, day, period: 1, bringList: ["Ruler"]) }
        world.holiday("2026-10-13", "2026-10-14")
        let now = Fixture.utc("2026-10-11", "10:00")
        let lessons = world.resolver.occurrences(in: DateInterval(start: now, duration: 6 * 86_400))
        let plan = ReminderPlanner.plan(PlannerFixture.input(
            now: now, context: world.context,
            rules: [PlannerFixture.rule(1, .lesson, [.minutesBefore(10)]),
                    PlannerFixture.rule(2, .packTonight, [.daysBefore(1, at: Fixture.time("19:00"))])],
            lessons: lessons, packTonight: PackTonightDay.days(from: lessons)))
        let days = { (category: ReminderCategory) in
            Set(plan.notifications.filter { $0.categoryID == category }.map { world.context.localDate(of: $0.fireDate).isoString })
        }
        #expect(days(.lesson) == ["2026-10-12", "2026-10-15", "2026-10-16"])
        #expect(days(.packTonight) == ["2026-10-11", "2026-10-14", "2026-10-15"])
    }
}

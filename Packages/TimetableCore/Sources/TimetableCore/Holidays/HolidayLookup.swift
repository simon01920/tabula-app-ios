import Foundation

// Holidays by country (docs/specs/STUDENT_TOOLS.md §1): request URLs, lenient decoding, region matching, merging.
// Pure: the app sends the requests (HTTPS, ephemeral, 15 s, 2 MB) and hands the bytes back.

/// One GET request of the holiday lookup. Its URL carries country, language and dates, nothing else.
public struct HolidayRequest: Hashable, Sendable {
    public enum Kind: Hashable, Sendable {
        /// The country's regions, for the picker.
        case regions
        /// OpenHolidays: `.holiday` = public holidays, `.vacation` = school holidays.
        case openHolidays(BreakKind)
        /// Nager.Date: the public holidays of one calendar year.
        case nager
    }

    public let kind: Kind
    public let url: URL
}

/// A region (or community) a holiday can be limited to. In tree order; `depth` 0 = top level.
public struct HolidayRegion: Hashable, Sendable, Identifiable {
    public var id: String { code }
    public let code: String
    public let name: String
    public let depth: Int
}

/// One holiday as a service reported it, before region and weekday are applied.
public struct HolidayEntry: Hashable, Sendable {
    public var name: String
    public var range: LocalDateRange
    /// `.holiday` or `.vacation`.
    public var kind: BreakKind
    public var isNationwide: Bool
    /// Region codes it applies to (empty when nationwide or not stated).
    public var codes: [String]
    /// Only some schools of the region, or half a day: offered, never ticked in advance.
    public var isPartial: Bool
    /// From Nager.Date, whose region codes can differ from the picker's.
    public var isNager: Bool
}

/// A holiday offered to the user.
public struct HolidayCandidate: Hashable, Sendable, Identifiable {
    public var id: String { "\(kind.rawValue)|\(range)|\(name)" }
    public let name: String
    public let range: LocalDateRange
    /// `.holiday` (public) or `.vacation` (school).
    public let kind: BreakKind
    /// Not nationwide.
    public let isRegional: Bool
    public var isSelected: Bool
    /// A live break of the timetable or a global one covers the same dates.
    public let isAlreadyAdded: Bool
}

/// The answer was not a holiday list.
public struct HolidayLookupError: Error, Hashable, Sendable {}

public enum HolidayLookup {
    /// Countries of openholidaysapi.org (checked 2026-12-28).
    public static let openHolidaysCountries = codes("""
        AD AL AT BE BG BR BY CH CZ DE EE ES FR HR HU IE IT LI LT LU LV MC MD MT MX NL PL PT RO RS SE SI SK SM VA ZA
        """)
    /// Countries of date.nager.at (checked 2026-12-28); a superset of `openHolidaysCountries`.
    public static let countries = codes("""
        AD AG AI AL AM AO AR AT AU AW AX BA BB BD BE BF BG BH BI BJ BL BM BO BQ BR BS BW BY BZ CA CC CD CF CG CH CI CK CL CM CN
        CO CR CU CV CW CX CY CZ DE DJ DK DM DO DZ EC EE EG ER ES ET FI FK FM FO FR GA GB GD GE GF GG GH GI GL GM GN GP GQ GR GT
        GW GY HK HN HR HT HU ID IE IM IQ IS IT JE JM JP KE KH KI KM KN KR KY KZ LC LI LR LS LT LU LV LY MA MC MD ME MF MG MH MK
        ML MN MP MQ MR MS MT MW MX MZ NA NC NE NF NG NI NL NO NR NU NZ PA PE PF PG PH PL PM PN PR PT PW PY RO RS RU RW SB SC SD
        SE SG SH SI SJ SK SL SM SN SO SR SS ST SV SX SY SZ TC TD TG TK TN TO TR TT TV TZ UA UG US UY VA VC VE VG VI VN VU WF WS
        YE ZA ZM ZW
        """)

    private static func codes(_ list: String) -> [String] { list.split(whereSeparator: \.isWhitespace).map(String.init) }

    // MARK: Requests

    /// The looked-up dates: `today` and the 12 months after it.
    public static func window(today: LocalDate) -> LocalDateRange {
        LocalDateRange(start: today, end: LocalDate(year: today.year + 1, month: today.month, day: today.day)
            ?? today.adding(days: 365))
    }

    /// The region list of `country`; `nil` when no source has regions. Belgium's school holidays go by community.
    public static func regionsRequest(country: String, language: String) -> HolidayRequest? {
        guard openHolidaysCountries.contains(country) else { return nil }
        return HolidayRequest(kind: .regions, url: openHolidays(country == "BE" ? "Groups" : "Subdivisions", country, language))
    }

    /// The requests that answer "Find Holidays"; empty for an unknown country. `language` is the app language ("sk").
    public static func requests(country: String, language: String, today: LocalDate) -> [HolidayRequest] {
        guard openHolidaysCountries.contains(country) else { return nagerRequests(country: country, today: today) }
        let window = window(today: today)
        return [("PublicHolidays", BreakKind.holiday), ("SchoolHolidays", .vacation)].map { path, kind in
            HolidayRequest(kind: .openHolidays(kind), url: openHolidays(path, country, language, window))
        }
    }

    /// Public holidays from Nager.Date. Also the second try when OpenHolidays fails or has no public holidays yet
    /// (Spain had none for 2027 in December 2026).
    public static func nagerRequests(country: String, today: LocalDate) -> [HolidayRequest] {
        guard countries.contains(country) else { return [] }
        let window = window(today: today)
        return (window.start.year...window.end.year).map { year in
            HolidayRequest(kind: .nager, url: URL(string: "https://date.nager.at/api/v3/PublicHolidays/\(year)/\(country)")!)
        }
    }

    private static func openHolidays(_ path: String, _ country: String, _ language: String,
                                     _ window: LocalDateRange? = nil) -> URL {
        let letters = language.prefix(2).uppercased()
        let code = letters.utf8.count == 2 && letters.utf8.allSatisfy { (65...90).contains($0) } ? letters : "EN"
        let dates = window.map { "&validFrom=\($0.start)&validTo=\($0.end)" } ?? ""
        return URL(string: "https://openholidaysapi.org/\(path)?countryIsoCode=\(country)&languageIsoCode=\(code)\(dates)")!
    }

    // MARK: Decoding

    /// The regions of a `.regions` answer, two levels deep, by name.
    public static func regions(from data: Data, language: String) throws(HolidayLookupError) -> [HolidayRegion] {
        func flatten(_ items: [JSONValue], depth: Int) -> [HolidayRegion] {
            items.compactMap { item -> (HolidayRegion, [JSONValue])? in
                guard let code = item["code"]?.stringValue, let name = text(item["name"], language) else { return nil }
                return (HolidayRegion(code: code, name: name, depth: depth), list(item["children"]))
            }
            .sorted { (ImportText.fold($0.0.name), $0.0.code) < (ImportText.fold($1.0.name), $1.0.code) }
            .flatMap { region, children in [region] + (depth == 0 ? flatten(children, depth: 1) : []) }
        }
        return flatten(try items(data), depth: 0)
    }

    /// The holidays of one answer. Malformed entries are skipped; an answer without a single readable one is an error.
    public static func entries(from data: Data, for request: HolidayRequest, language: String,
                               today: LocalDate) throws(HolidayLookupError) -> [HolidayEntry] {
        let items = try items(data)
        let window = window(today: today)
        var readable = 0
        var result: [HolidayEntry] = []
        for item in items {
            let parsed: (entry: HolidayEntry, isDayOff: Bool)?
            switch request.kind {
            case .regions: parsed = nil
            case .openHolidays(let kind): parsed = openHolidaysEntry(item, kind: kind, language: language)
            case .nager: parsed = nagerEntry(item, language: language)
            }
            guard let parsed else { continue }
            readable += 1
            if parsed.isDayOff, parsed.entry.range.overlaps(window) { result.append(parsed.entry) }
        }
        guard readable > 0 || items.isEmpty else { throw HolidayLookupError() }
        return result
    }

    private static func openHolidaysEntry(_ item: JSONValue, kind: BreakKind, language: String) -> (HolidayEntry, Bool)? {
        guard let start = date(item["startDate"]), let end = date(item["endDate"]), start <= end, start.days(to: end) <= 366,
              let name = text(item["name"], language) else { return nil }
        let isNationwide = item["nationwide"] == .bool(true)
        let groups = list(item["groups"])
        // "DE-MV-BBS" is a kind of school inside a region; "BE-FR" and "NL-NO" are places.
        let isPlace = { (group: JSONValue) in (group["code"]?.stringValue ?? "").split(separator: "-").count < 3 }
        let schools = groups.filter { !isPlace($0) }
        let isHalfDay = item["temporalScope"]?.stringValue == "HalfDay"
        let comment = isNationwide ? nil : text(item["comment"], language)
        let detail = comment ?? (schools.isEmpty ? nil : schools.compactMap { $0["shortName"]?.stringValue }.joined(separator: ", "))
        let entry = HolidayEntry(
            name: clean(detail.map { "\(name) (\($0))" } ?? name), range: LocalDateRange(start: start, end: end), kind: kind,
            isNationwide: isNationwide,
            codes: isNationwide ? [] : (list(item["subdivisions"]) + groups.filter(isPlace)).compactMap { $0["code"]?.stringValue },
            isPartial: isHalfDay || comment != nil || !schools.isEmpty, isNager: false)
        // Not "Optional", "EndOfLessons" (a last school day) or "BackToSchool".
        return (entry, ["Public", "School"].contains(item["type"]?.stringValue))
    }

    private static func nagerEntry(_ item: JSONValue, language: String) -> (HolidayEntry, Bool)? {
        guard let day = date(item["date"]) else { return nil }
        let local = item["localName"]?.stringValue.flatMap(nonEmpty)
        let english = item["name"]?.stringValue.flatMap(nonEmpty)
        // The local name is what the school calendar says; an English reader gets English unless it is plain Latin.
        let preferred = language.hasPrefix("en") && local?.allSatisfy(\.isASCII) == false ? english ?? local : local ?? english
        guard let name = preferred else { return nil }
        let isNationwide = item["global"] == .bool(true)
        let types = list(item["types"]).compactMap(\.stringValue)
        let entry = HolidayEntry(name: name, range: LocalDateRange(day: day), kind: .holiday, isNationwide: isNationwide,
                                 codes: list(item["counties"]).compactMap(\.stringValue), isPartial: false, isNager: true)
        return (entry, types.contains("Public") || types.contains("School"))
    }

    private static func items(_ data: Data) throws(HolidayLookupError) -> [JSONValue] {
        guard case .array(let items)? = try? SyncJSONParser.parse(data) else { throw HolidayLookupError() }
        return items
    }

    private static func list(_ value: JSONValue?) -> [JSONValue] {
        if case .array(let items)? = value { return items }
        return []
    }

    private static func date(_ value: JSONValue?) -> LocalDate? {
        value?.stringValue.flatMap { LocalDate($0) }.flatMap { ShareValidator.validYears.contains($0.year) ? $0 : nil }
    }

    /// `[{"language":"SK","text":"…"}]`: the asked language, else English, else the first.
    private static func text(_ value: JSONValue?, _ language: String) -> String? {
        let texts = list(value).compactMap { item in
            item["text"]?.stringValue.flatMap(nonEmpty).map { (language: item["language"]?.stringValue?.uppercased(), text: $0) }
        }
        let wanted = language.prefix(2).uppercased()
        return (texts.first { $0.language == wanted } ?? texts.first { $0.language == "EN" } ?? texts.first)?.text
    }

    private static func nonEmpty(_ text: String) -> String? {
        let cleaned = clean(text)
        return cleaned.isEmpty ? nil : cleaned
    }

    private static func clean(_ text: String) -> String {
        ShareText.sanitize(text.trimmingCharacters(in: .whitespacesAndNewlines), limit: ShareLimits.maxNameLength).text
    }

    // MARK: Candidates

    /// What the user can tick, by start, end and name. `existing` are the ranges of the breaks that already apply.
    ///
    /// Ticked in advance: nationwide holidays, and with a chosen `region` those of the region or an area around it.
    /// Holidays of only a part of the region, or of some of its schools, are listed unticked; those of other regions
    /// are left out. Without a region every regional holiday is listed unticked.
    public static func candidates(_ entries: [HolidayEntry], region: String?, enabledDays: Set<Weekday>,
                                  existing: [LocalDateRange]) -> [HolidayCandidate] {
        let existing = Set(existing)
        var byID: [String: HolidayCandidate] = [:]
        for entry in entries where entry.range.dayCount >= 7 || entry.range.days.contains(where: { enabledDays.contains($0.weekday) }) {
            var isSelected = entry.isNationwide
            if !entry.isNationwide, let region {
                isSelected = entry.codes.contains { region == $0 || region.hasPrefix($0 + "-") }
                let isInside = entry.codes.contains { $0.hasPrefix(region + "-") }
                guard isSelected || isInside || entry.codes.isEmpty || entry.isNager else { continue }
            }
            let isAdded = existing.contains(entry.range)
            let candidate = HolidayCandidate(name: entry.name, range: entry.range, kind: entry.kind,
                                             isRegional: !entry.isNationwide,
                                             isSelected: isSelected && !entry.isPartial && !isAdded, isAlreadyAdded: isAdded)
            if byID[candidate.id].map({ !$0.isSelected && candidate.isSelected }) ?? true { byID[candidate.id] = candidate }
        }
        return byID.values.sorted { ($0.range.start, $0.range.end, $0.name, $0.kind.rawValue)
            < ($1.range.start, $1.range.end, $1.name, $1.kind.rawValue) }
    }
}

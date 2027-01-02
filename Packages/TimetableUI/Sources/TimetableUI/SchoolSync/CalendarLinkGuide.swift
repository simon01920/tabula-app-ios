// "Find your university" (docs/specs/CALENDAR_LINKS.md §5): where a student finds the calendar link in their university's system.
// Only systems whose steps the research files document (school_timetable-research: cz-unis.md, pl-unis.md, hu.md, ais.md); a help
// page only where the research found one. Menu names stay in the system's own words inside the translated steps.
import Foundation
import TimetableCore

public struct CalendarLinkGuide: Hashable, Sendable, Identifiable {
    /// Region codes; the screen names them with `Locale.localizedString(forRegionCode:)`.
    public enum Country: String, CaseIterable, Sendable {
        case sk = "SK", cz = "CZ", pl = "PL", hu = "HU", ua = "UA"

        /// The country shown first: the device's region, else the country of the app's language, else Slovakia.
        public static func suggested(region: String?, language: String?) -> Country {
            region.flatMap { Country(rawValue: $0.uppercased()) }
                ?? ["sk": .sk, "cs": .cz, "pl": .pl, "hu": .hu, "uk": .ua][language?.lowercased() ?? ""]
                ?? .sk
        }
    }

    public let id: String
    public let country: Country
    /// The system's own name, shown as written.
    public let system: String
    /// Universities named in the research, as written there (abbreviation and name), for the search.
    public let universities: [String]
    let stepCount: Int
    let hasNote: Bool
    public let help: URL?

    public var stepKeys: [String] { (1...stepCount).map { "calendarLink.guide.\(id).step\($0)" } }
    public var noteKey: String? { hasNote ? "calendarLink.guide.\(id).note" : nil }

    /// One row of the list: a university and the guide of its system.
    public struct University: Hashable, Sendable, Identifiable {
        /// Without the abbreviation ("Uniwersytet Warszawski"); a name known only by its abbreviation stays as it is.
        public let name: String
        public let abbreviation: String?
        public let guide: CalendarLinkGuide

        public var id: String { guide.id + "|" + name }
        /// "UW · USOS"
        public var detail: String { [abbreviation, guide.system].compactMap(\.self).joined(separator: " · ") }
    }

    /// Case and accents ignored; letters without a decomposition ("Łódzki") folded by hand, as the import does.
    static func fold(_ text: String) -> String {
        let manual: [Character: Character] = ["ł": "l", "đ": "d", "ı": "i", "ø": "o"]
        return String(text.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil).map { manual[$0] ?? $0 })
    }

    /// The universities of `country` by name; with a `query` those with every word of it in their name, abbreviation or system
    /// (case and accents ignored).
    public static func universities(in country: Country, matching query: String = "") -> [University] {
        let words = fold(query).split(separator: " ")
        let locale = Locale(identifier: country == .cz ? "cs" : country.rawValue.lowercased())
        return all.filter { $0.country == country }.flatMap { guide in
            guide.universities.map { entry in
                let parts = entry.components(separatedBy: " – ")
                return University(name: parts.last ?? entry, abbreviation: parts.count > 1 ? parts.first : nil, guide: guide)
            }
        }
        .filter { university in
            let text = fold(university.name + " " + university.detail)
            return words.allSatisfy { text.contains($0) }
        }
        .sorted { $0.name.compare($1.name, options: .caseInsensitive, locale: locale) == .orderedAscending }
    }

    /// A university Tabula connects to itself (no calendar link needed): listed by name beside the guides; its row opens that
    /// connection with the university chosen: MAIS, and AiS2 and UIS (one "AIS" connection, the student never picks the product).
    /// Bakaláři is one row for every Czech school on it (the school is chosen in its own sheet); ПС-Розклад one row for every
    /// Ukrainian university on it (its address is typed in its own sheet); Optivum one row for every Polish school that publishes
    /// its plan with it (the plan's address is typed in its own sheet; a school on EduPage uses the EduPage connection instead).
    public struct Connector: Hashable, Sendable, Identifiable {
        public enum System: String, Sendable { case mais, ais, bakalari, rozklad, optivum }
        public let system: System
        /// The university's ID in its system's list (`MAISUniversity.id`, `AISUniversity.id`).
        public let universityID: String
        public let name: String
        public let country: Country
        /// Offers a timetable without sign-in.
        public let hasPublicTimetable: Bool
        /// Offers grades and exam dates with sign-in.
        public let hasSignIn: Bool

        /// What it offers, in one short line.
        public var offerKey: String {
            if system == .bakalari { return "bakalari.offer" }
            if system == .rozklad { return "rozklad.offer" }
            if system == .optivum { return "optivum.offer" }
            if system == .ais { return AISUniversity.named(universityID)?.product == .uis ? "ais.offer.uis" : "ais.offer.ais2" }
            return hasPublicTimetable ? (hasSignIn ? "mais.offer.both" : "mais.offer.timetable") : "mais.offer.grades"
        }

        public var id: String { system.rawValue + "|" + universityID }
    }

    /// The connector universities of `country` by name, filtered like `universities(in:matching:)`.
    public static func connectors(in country: Country, matching query: String = "") -> [Connector] {
        let words = fold(query).split(separator: " ")
        let mais = MAISUniversity.all.filter { $0.student != nil || $0.hasPublicTimetable }.map {
            Connector(system: .mais, universityID: $0.id, name: $0.name, country: .sk, hasPublicTimetable: $0.hasPublicTimetable,
                      hasSignIn: $0.student != nil)
        }
        // Every AiS2 and UIS university, also those whose address did not answer when checked (their page says so).
        let ais = AISUniversity.all.map {
            Connector(system: .ais, universityID: $0.id, name: $0.name, country: .sk, hasPublicTimetable: false, hasSignIn: true)
        }
        let bakalari = Connector(system: .bakalari, universityID: "", name: "Bakaláři", country: .cz, hasPublicTimetable: true, hasSignIn: false)
        let rozklad = Connector(system: .rozklad, universityID: "", name: "ПС-Розклад", country: .ua, hasPublicTimetable: true, hasSignIn: false)
        let optivum = Connector(system: .optivum, universityID: "", name: "Optivum", country: .pl, hasPublicTimetable: true, hasSignIn: false)
        return (mais + ais + [bakalari, rozklad, optivum]).filter { connector in
            let system: [Connector.System: String] = [.mais: " MAIS", .ais: " AIS", .bakalari: " skola school",
                                                       .rozklad: " PS-Rozklad rozklad університет university",
                                                       .optivum: " VULCAN plan lekcji szkola school"]
            let text = fold(connector.name + (system[connector.system] ?? ""))
            return connector.country == country && words.allSatisfy { text.contains($0) }
        }
            .sorted { $0.name.compare($1.name, options: .caseInsensitive, locale: Locale(identifier: "sk")) == .orderedAscending }
    }

    public static var allL10nKeys: [String] { all.flatMap { $0.stepKeys + ($0.noteKey.map { [$0] } ?? []) } }

    public static let all: [CalendarLinkGuide] = [
        // ais.md §3: Candle's group calendars are public .ics links (1BIN.ics opened, text/calendar).
        CalendarLinkGuide(id: "candle", country: .sk, system: "Candle",
                          universities: ["UK – Univerzita Komenského v Bratislave, FMFI"], stepCount: 2, hasNote: false,
                          help: URL(string: "https://candle.fmph.uniba.sk/kruzky")),
        // cz-unis.md §3: official STAG help, current to 31.12.2026; the ten universities it names.
        CalendarLinkGuide(id: "stag", country: .cz, system: "IS/STAG", universities: [
            "ZČU – Západočeská univerzita v Plzni", "UPOL – Univerzita Palackého v Olomouci",
            "JČU – Jihočeská univerzita v Českých Budějovicích", "OSU – Ostravská univerzita", "UHK – Univerzita Hradec Králové",
            "VFU – Veterinární univerzita Brno", "UJEP – Univerzita Jana Evangelisty Purkyně v Ústí nad Labem",
            "TUL – Technická univerzita v Liberci", "UPCE – Univerzita Pardubice", "UTB – Univerzita Tomáše Bati ve Zlíně",
        ], stepCount: 3, hasNote: false,
                          help: URL(string: "https://is-stag.zcu.cz/opencms/napoveda/stag-v-portalu/portal-doplnujici_kalendar.html")),
        // cz-unis.md §3: Rozvrh NG › Můj rozvrh › Export, confirmed by the Matfyz wiki (30.12.2026).
        // Note: SIS is reported to challenge requests that do not come from a person; phone requests are untested (RISKS).
        CalendarLinkGuide(id: "sis", country: .cz, system: "SIS", universities: ["UK – Univerzita Karlova"], stepCount: 3,
                          hasNote: true, help: URL(string: "https://wiki.matfyz.cz/SIS")),
        // cz-unis.md §2, §3: IS MU family, help seen (as search excerpts) for each of these.
        CalendarLinkGuide(id: "ismu", country: .cz, system: "IS MU", universities: [
            "MU – Masarykova univerzita", "AMBIS", "SU – Slezská univerzita v Opavě", "VŠEM", "VŠTE – Vysoká škola technická a ekonomická",
            "VŠFS – Vysoká škola finanční a správní", "NEWTON", "JAMU – Janáčkova akademie múzických umění", "MVŠO", "UCP", "JABOK",
        ], stepCount: 2, hasNote: true, help: nil),   // note: is.muni.cz answers plain requests with a check page (RISKS)
        // cz-unis.md §3: timetable.fit.cvut.cz/new › calendar icon.
        CalendarLinkGuide(id: "fit", country: .cz, system: "ČVUT FIT", universities: ["ČVUT – České vysoké učení technické v Praze, FIT"],
                          stepCount: 2, hasNote: false, help: URL(string: "https://timetable.fit.cvut.cz/new")),
        // pl-unis.md §3: Mój USOSweb › Plan zajęć › eksportuj, confirmed by the PANS Chełm guide and at Vistula (usos-widget);
        // the other USOS members are listed because they run USOSweb, where the menu is usually the same. Only the coming weeks.
        CalendarLinkGuide(id: "usos", country: .pl, system: "USOS", universities: [
            "UW – Uniwersytet Warszawski", "UJ – Uniwersytet Jagielloński", "UAM – Uniwersytet im. Adama Mickiewicza w Poznaniu",
            "UŁ – Uniwersytet Łódzki", "UWr – Uniwersytet Wrocławski", "PW – Politechnika Warszawska", "PWr – Politechnika Wrocławska",
            "UKEN – Uniwersytet Komisji Edukacji Narodowej", "UMK – Uniwersytet Mikołaja Kopernika", "UŚ – Uniwersytet Śląski",
            "PolSl – Politechnika Śląska", "UMCS – Uniwersytet Marii Curie-Skłodowskiej", "UWM – Uniwersytet Warmińsko-Mazurski",
            "UEK – Uniwersytet Ekonomiczny w Krakowie", "PP – Politechnika Poznańska", "SGH – Szkoła Główna Handlowa",
            "UEP – Uniwersytet Ekonomiczny w Poznaniu", "UPWr – Uniwersytet Przyrodniczy we Wrocławiu",
            "WAT – Wojskowa Akademia Techniczna", "AGH – Akademia Górniczo-Hutnicza", "ZUT – Zachodniopomorski Uniwersytet Technologiczny",
            "PANS – Państwowa Akademia Nauk Stosowanych w Chełmie", "Vistula – Akademia Finansów i Biznesu Vistula",
        ], stepCount: 3, hasNote: true, help: nil),
        // pl-unis.md (pl-unis-pages/p_uzp, p_uzk): the public page plan.uz.zgora.pl offers a group's calendar as an .ics address
        // ("Pobierz dane" › "Google (ICS)", with a copy icon). UZ is not a USOS member. A group calendar, no sign-in.
        CalendarLinkGuide(id: "uz", country: .pl, system: "Plan zajęć UZ", universities: ["UZ – Uniwersytet Zielonogórski"],
                          stepCount: 3, hasNote: false, help: URL(string: "https://plan.uz.zgora.pl/")),
        // hu.md §3: the vendor's documentation (2026.1 Hungarian, 2026.3 English) and the old web's menu.
        CalendarLinkGuide(id: "neptun", country: .hu, system: "Neptun", universities: [
            "ELTE – Eötvös Loránd Tudományegyetem", "BME – Budapesti Műszaki és Gazdaságtudományi Egyetem", "DE – Debreceni Egyetem",
            "Corvinus – Budapesti Corvinus Egyetem", "ÓE – Óbudai Egyetem", "NJE – Neumann János Egyetem",
        ], stepCount: 3, hasNote: true,
                          help: URL(string: "https://campuscodeworks.atlassian.net/wiki/spaces/NHDHU20261/pages/51085747")),
    ]
}

// State of the "Find Holidays" page (STUDENT_TOOLS.md §1). Pure, Linux-tested. The view sends the requests this model
// asks for and hands the answers back; an answer to an outdated question is ignored.
import Foundation
import TimetableCore

public struct HolidayLookupModel: Equatable, Sendable {
    public enum Phase: Equatable, Sendable { case idle, loading, loaded, failed }

    /// What the page says above the list, besides the holidays that did arrive.
    public enum Notice: String, CaseIterable, Sendable {
        case publicFailed, schoolFailed, noPublic
        /// Argument: the country's name.
        case noSchool

        public var l10nKey: String { "holidays.notice." + rawValue }
    }

    public let today: LocalDate
    /// The app language ("sk", "sr-Latn").
    public let language: String
    public let enabledDays: Set<Weekday>
    public let existing: [LocalDateRange]

    /// ISO country code, or `nil` when the device region has no source.
    public private(set) var country: String?
    /// Regions of the picker; empty = no picker.
    public private(set) var regions: [HolidayRegion] = []
    public private(set) var region: String?
    public private(set) var phase = Phase.idle
    public private(set) var candidates: [HolidayCandidate] = []
    public private(set) var notices: [Notice] = []

    private var entries: [HolidayEntry] = []
    private var pending: [HolidayRequest] = []

    /// `existing`: the ranges of the draft's breaks and of the global breaks.
    public init(deviceRegion: String?, language: String, today: LocalDate, enabledDays: Set<Weekday>, existing: [LocalDateRange]) {
        self.today = today
        self.language = language
        self.enabledDays = enabledDays
        self.existing = existing
        country = deviceRegion.map { $0.uppercased() }.flatMap { HolidayLookup.countries.contains($0) ? $0 : nil }
    }

    // MARK: Choices

    /// Changes the country and clears everything that belonged to the old one.
    public mutating func select(country: String) {
        guard country != self.country, HolidayLookup.countries.contains(country) else { return }
        self.country = country
        (regions, region, phase, candidates, notices, entries, pending) = ([], nil, .idle, [], [], [], [])
    }

    /// Changes the region; holidays already found are matched again (ticks start over).
    public mutating func select(region: String?) {
        guard region != self.region else { return }
        self.region = region
        match()
    }

    /// The request for the region picker, or `nil` when the country has none. Sent only after the user opened the page's
    /// lookup, like every request here.
    public var regionsRequest: HolidayRequest? {
        country.flatMap { HolidayLookup.regionsRequest(country: $0, language: language) }
    }

    /// Takes the answer to `request` (`nil` = failed: the page works without a region picker).
    public mutating func receiveRegions(_ data: Data?, for request: HolidayRequest) {
        guard request == regionsRequest, let data else { return }
        regions = (try? HolidayLookup.regions(from: data, language: language)) ?? []
    }

    // MARK: Lookup

    /// Starts a lookup and returns the requests to send.
    public mutating func find() -> [HolidayRequest] {
        guard let country else { return [] }
        (phase, candidates, notices, entries) = (.loading, [], [], [])
        pending = HolidayLookup.requests(country: country, language: language, today: today)
        return pending
    }

    /// Takes the answers to `requests` (a missing one failed). Returns more requests to send, or `[]` when done.
    public mutating func receive(_ answers: [HolidayRequest: Data], for requests: [HolidayRequest]) -> [HolidayRequest] {
        guard phase == .loading, requests == pending, let country else { return [] }
        var hasFailedPublic = false
        for request in requests {
            let found = answers[request].flatMap {
                try? HolidayLookup.entries(from: $0, for: request, language: language, today: today)
            }
            entries += found ?? []
            if found == nil {
                if request.kind == .openHolidays(.vacation) { notices.append(.schoolFailed) } else { hasFailedPublic = true }
            }
        }
        if requests.first?.kind != .nager, !entries.contains(where: { $0.kind == .holiday }) {
            pending = HolidayLookup.nagerRequests(country: country, today: today)
            return pending
        }
        pending = []
        let hasPublic = entries.contains { $0.kind == .holiday }
        if hasFailedPublic { notices.insert(.publicFailed, at: 0) } else if !hasPublic { notices.insert(.noPublic, at: 0) }
        if !notices.contains(.schoolFailed), !entries.contains(where: { $0.kind == .vacation }) { notices.append(.noSchool) }
        phase = entries.isEmpty && notices.contains(where: { $0 == .publicFailed || $0 == .schoolFailed }) ? .failed : .loaded
        match()
        return []
    }

    private mutating func match() {
        candidates = HolidayLookup.candidates(entries, region: region, enabledDays: enabledDays, existing: existing)
    }

    // MARK: Ticks

    /// Ticks or unticks a holiday; one that is already in the timetable stays as it is.
    public mutating func toggle(_ id: HolidayCandidate.ID) {
        guard let index = candidates.firstIndex(where: { $0.id == id }), !candidates[index].isAlreadyAdded else { return }
        candidates[index].isSelected.toggle()
    }

    /// The candidates of one group of the list.
    public func candidates(of kind: BreakKind) -> [HolidayCandidate] { candidates.filter { $0.kind == kind } }

    /// What "Add N Holidays" adds.
    public var selected: [HolidayCandidate] { candidates.filter(\.isSelected) }
}

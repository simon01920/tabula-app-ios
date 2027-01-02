import Foundation

// ПС-Розклад (Політек-СОФТ) without sign-in (docs/specs/SCHOOL_SYNC_ROZKLAD.md): the public export of a Ukrainian university's
// timetable server, `/cgi-bin/timetable_export.cgi`. Everything about it lives in this folder, so it can be repaired or removed
// alone. Request values only: the app's transport sends them, follows no redirect by itself (`RozkladRequest.outcome` says which
// one it may follow), never weakens TLS and caps time and size. Facts come from public answers saved on 2026-12-31; fixtures are
// invented.

/// Why reading a university timetable did not work. `l10nKey` is the catalog key of the message; none of them means "delete".
public enum RozkladError: String, Error, Hashable, Sendable, CaseIterable {
    /// The text is not a server address (or points to a local network).
    case invalidAddress
    /// The address is not https; Tabula does not read it.
    case notSecure
    /// The server's certificate is expired or not trusted (the app maps the TLS error to this; TLS is never weakened).
    case certificate
    /// Offline, a timeout or a server error. Try again later.
    case unreachable
    /// The address sends the app to another server or page: check the address.
    case moved
    /// No public export at this address, or the server refuses apps (404, 401/403, no group list).
    case notPublished
    /// The university has not released this timetable yet (codes -1, -2, -3: "being prepared"). Try again later.
    case notReady
    /// Maintenance or an overloaded server (codes -5, -7, -8, -100, -200). Try again later.
    case busy
    /// The answer is not what ПС-Розклад sends (a web page, a changed format, cut off, an unknown code).
    case unreadable
    /// The answer is larger than allowed.
    case tooLarge
    /// The group is not on the server any more (code -90, or a stored ID that is not an ID): choose it again.
    case groupNotFound
    /// The server now gives the group another name: nothing was changed; the user confirms the new name or chooses again.
    case groupRenamed

    public var l10nKey: String { "rozklad.error." + rawValue }
}

/// A university's ПС-Розклад server: https, its host and a port when it is not 443. The path is always the export's own
/// (`/cgi-bin/timetable_export.cgi`) and the query is built by the core, so a typed or stored value can steer neither.
public struct RozkladUniversity: Codable, Hashable, Sendable {
    public static let exportPath = "/cgi-bin/timetable_export.cgi"

    public let host: String
    public let port: Int?

    /// Reads what the user typed or copied ("dekanat.example", a link to the timetable page or to the export). Only the host and
    /// port are kept. http is `notSecure`; a user, a password, a local or private address, or odd characters are `invalidAddress`.
    public init(address: String) throws(RozkladError) {
        var text = address.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, text.utf8.count <= 300, text.unicodeScalars.allSatisfy({ $0.isASCII && $0.value > 32 }) else {
            throw .invalidAddress
        }
        if !text.contains("://") { text = "https://" + text }
        guard let parts = URLComponents(string: text), let scheme = parts.scheme?.lowercased() else { throw .invalidAddress }
        guard scheme == "https" else { throw scheme == "http" ? .notSecure : .invalidAddress }
        guard parts.user == nil, parts.password == nil, let host = parts.host?.lowercased(), SchoolAddress.isPublicHost(host) else {
            throw .invalidAddress
        }
        if let port = parts.port, !(1...65535).contains(port) { throw .invalidAddress }
        self.host = host
        self.port = parts.port == 443 ? nil : parts.port
    }

    enum CodingKeys: String, CodingKey { case host, port }

    /// A stored server is checked again like a typed one (the connection file is outside the core's control).
    public init(from decoder: any Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        let host = try values.decode(String.self, forKey: .host)
        let port = try values.decodeIfPresent(Int.self, forKey: .port)
        guard let university = try? RozkladUniversity(address: "https://" + host + (port.map { ":\($0)" } ?? "")), university.host == host,
              university.port == port else {
            throw DecodingError.dataCorrupted(.init(codingPath: decoder.codingPath, debugDescription: "not a server address"))
        }
        self = university
    }

    /// "host[:port]": the server part of the connection's scope.
    public var key: String { host + (port.map { ":\($0)" } ?? "") }

    /// `true` only for the export on exactly this host and port over https, without user, password or fragment (S2, S3).
    public func owns(_ url: URL) -> Bool {
        guard let parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return false }
        return parts.scheme?.lowercased() == "https" && parts.host?.lowercased() == host && (parts.port == 443 ? nil : parts.port) == port
            && parts.user == nil && parts.password == nil && parts.fragment == nil && parts.percentEncodedPath == Self.exportPath
    }
}

/// One GET request, without any networking. Only the builders below make one, so the transport can send nothing else (S4).
/// It prints without its query.
public struct RozkladRequest: Hashable, Sendable, CustomStringConvertible {
    /// Most days one request may ask for (6 weeks).
    public static let maxDays = 42

    public let url: URL
    public let headers: [String: String]
    public let university: RozkladUniversity
    /// The dates asked for (lesson requests only): the snapshot's window.
    public let range: LocalDateRange?
    /// The group asked for (lesson requests only).
    public let groupID: String?

    public var description: String { "GET " + university.key + RozkladUniversity.exportPath }

    static let headers = ["Accept": "application/json"]

    /// Every group, by department, with its ID.
    public static func groupList(_ university: RozkladUniversity) -> RozkladRequest {
        make(university, [("req_type", "obj_list"), ("req_mode", "group"), ("show_ID", "yes")], range: nil, groupID: nil)
    }

    /// The dated lessons of one group. `range` longer than `maxDays` is cut to its first `maxDays` days; use `defaultRange` for a
    /// refresh. A group ID that is not `isGroupID` is refused (`groupNotFound`: choose the group again), so no answer or stored
    /// value can add a parameter.
    public static func lessons(_ university: RozkladUniversity, groupID: String, range: LocalDateRange) throws(RozkladError) -> RozkladRequest {
        guard isGroupID(groupID) else { throw .groupNotFound }
        let cut = LocalDateRange(start: range.start, end: min(range.end, range.start.adding(days: maxDays - 1)))
        return make(university, [("req_type", "rozklad"), ("req_mode", "group"), ("OBJ_ID", groupID), ("ros_text", "separated"),
                                 ("begin_date", date(cut.start)), ("end_date", date(cut.end))], range: cut, groupID: groupID)
    }

    /// Last week and the next five: past lessons of a week ago stay readable, and six weeks fit one request.
    public static func defaultRange(today: LocalDate) -> LocalDateRange {
        LocalDateRange(start: today.adding(days: -7), end: today.adding(days: maxDays - 8))
    }

    /// ПС-Розклад IDs as the servers give them: an optional "-" and 1…12 digits ("-3722").
    public static func isGroupID(_ id: String) -> Bool {
        let digits = id.hasPrefix("-") ? id.utf8.dropFirst() : id.utf8[...]
        return (1...12).contains(digits.count) && digits.allSatisfy { (48...57).contains($0) }
    }

    /// The universities' clock (the feeds' own zone). Older zone data only knows the old name.
    public static let timeZone = TimeZone(identifier: "Europe/Kyiv") ?? TimeZone(identifier: "Europe/Kiev")!

    /// Today at the university (the default range is counted from it, whatever the phone's zone).
    public static func today(at instant: Date) -> LocalDate {
        CalendarContext(timeZone: timeZone, firstWeekday: .monday).localDate(of: instant)
    }

    /// "dd.mm.yyyy".
    static func date(_ day: LocalDate) -> String {
        PaddedNumber.decimal(day.day, width: 2) + "." + PaddedNumber.decimal(day.month, width: 2) + "." + PaddedNumber.decimal(day.year, width: 4)
    }

    /// The query in a fixed order from fixed names; values are digits, dates or fixed words, escaped anyway.
    private static func make(_ university: RozkladUniversity, _ items: [(String, String)], range: LocalDateRange?, groupID: String?) -> RozkladRequest {
        let query = (items + [("req_format", "json"), ("coding_mode", "UTF8")]).map { $0.0 + "=" + BakalariRequest.escape($0.1) }
        let url = URL(string: "https://" + university.key + RozkladUniversity.exportPath + "?" + query.joined(separator: "&"))!
        return RozkladRequest(url: url, headers: headers, university: university, range: range, groupID: groupID)
    }

    /// The query's "name=value" pairs, sorted; `nil` when it cannot be read.
    static func query(_ url: URL) -> [String]? {
        URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems.map { $0.map { $0.name + "=" + ($0.value ?? "") }.sorted() }
    }

    // MARK: Answers

    public enum Outcome: Hashable, Sendable {
        /// Read the body.
        case answer
        /// A redirect to the same export on the same server with the same query: the app may follow it as a GET, at most twice.
        case redirect(URL)
        case failure(RozkladError)
    }

    /// What an HTTP status means for this request. The core follows nothing: a redirect to http is `notSecure`; anywhere but the
    /// same export with the same parameters and values (in any order) is `moved`, so a redirect cannot change what is asked.
    public func outcome(status: Int, location: String?) -> Outcome {
        switch status {
        case 200..<300: return .answer
        case 300..<400:
            guard let location, let target = URL(string: location, relativeTo: url)?.absoluteURL else { return .failure(.unreadable) }
            if target.scheme?.lowercased() == "http" { return .failure(.notSecure) }
            return university.owns(target) && Self.query(target) == Self.query(url) ? .redirect(target) : .failure(.moved)
        case 401, 403, 404, 410: return .failure(.notPublished)
        case 408, 429, 500..<600: return .failure(.unreachable)
        default: return .failure(.unreadable)
        }
    }

    /// The GET to a redirect target that `outcome` allowed (`.redirect`): the same export, server and parameters, else `nil`.
    /// The only way a transport gets a second request from an answer (S3, S4).
    public func following(_ target: URL) -> RozkladRequest? {
        guard university.owns(target), Self.query(target) == Self.query(url) else { return nil }
        return RozkladRequest(url: target, headers: headers, university: university, range: range, groupID: groupID)
    }
}

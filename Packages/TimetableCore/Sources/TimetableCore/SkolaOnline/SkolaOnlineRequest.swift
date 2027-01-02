import Foundation

// Škola OnLine (Czech schools), BETA (docs/specs/SCHOOL_SYNC_SKOLAONLINE.md): the API of the vendor's own mobile app, read with the
// pupil's sign-in. Built only from the vendor's public API description (OpenAPI "SOL API 1.0") and the sign-in facts of the saved
// research; never tested with a real account. Everything about it lives in this folder, so it can be repaired or removed alone.
// Request values only: the app's transport sends them, follows no redirect by itself (`SkolaOnlineRequest.outcome` says which one
// it may follow), never weakens TLS and caps time and size. Read-only: the timetable and the signed-in user, nothing else.

/// Why reading Škola OnLine did not work. `l10nKey` is the catalog key of the message; none of them means "delete".
public enum SkolaOnlineError: String, Error, Hashable, Sendable, CaseIterable {
    /// Sign-in: Škola OnLine refused the name or password (`invalid_grant` on the password grant).
    case wrongPassword
    /// The sign-in ended (the saved refresh token was refused, or a fresh sign-in did not work) and no automatic sign-in may
    /// follow: the user signs in by hand.
    case signInAgain
    /// Škola OnLine refused the app itself (`invalid_client` and similar): the vendor changed its sign-in, the Beta may have
    /// stopped working.
    case clientRejected
    /// 403: the school or the account does not allow this (e.g. the timetable module is off).
    case forbidden
    /// 404: the address is not on the server any more (the API changed).
    case notFound
    /// The account has no pupil Tabula can read (a teacher's or staff account, a parent without children).
    case notPupil
    /// The pupil chosen before is not on this account any more: nothing was changed; choose again.
    case wrongPupil
    /// The server sent the app to another server or page, which it never follows.
    case moved
    /// Offline, a timeout or a server error. Try again later.
    case unreachable
    /// The answer is not what Škola OnLine sends (an error object, a web page, a changed format, cut off).
    case unreadable
    /// The answer is larger than allowed.
    case tooLarge

    public var l10nKey: String { "skolaonline.error." + rawValue }
}

/// The one server and the fixed parts of the sign-in. The host is never taken from the user, an answer or a stored value.
public enum SkolaOnline {
    /// Every request goes here, over https only; shown to the user where they type the password.
    public static let host = "aplikace.skolaonline.cz"
    /// The API's base path (the description's `servers`).
    static let basePath = "/solapi/"
    static let tokenPath = "/solapi/api/connect/token"
    /// shortcut: the client id of the vendor's own app flow, known only from third-party code (research cz-schools.md §4, seen
    /// 2026-12-31). It is a public identifier, not a secret; the vendor may change or switch it off any day (RISKS). No client
    /// secret exists in this flow. Upgrade: the vendor's paid connector, with an agreement.
    static let clientID = "test_client"
    static let scope = "openid offline_access profile sol_api"

    /// The schools' clock: dates and times without an offset are Prague wall-clock times.
    public static let timeZone = TimeZone(identifier: "Europe/Prague")!

    /// Today at the school, whatever the phone's zone.
    public static func today(at instant: Date) -> LocalDate {
        CalendarContext(timeZone: timeZone, firstWeekday: .monday).localDate(of: instant)
    }

    /// `true` only for https on exactly this host (no port, user, password or fragment), inside `/solapi/`, without dot or
    /// encoded-slash segments: the check before every request and for a redirect target (S2, S3).
    public static func owns(_ url: URL) -> Bool { SchoolAddress.owns(url, host: host, port: nil, folder: basePath) }
}

/// One HTTP request, without any networking. Only the builders below (and `SkolaOnlineSession`) make one, so the transport can
/// send nothing else (S4). The password is only in the body of the password grant, a token only in that body or in the
/// `Authorization` header; the request prints, mirrors and dumps as method and path without query, headers or body.
public struct SkolaOnlineRequest: Sendable, CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public enum Method: String, Hashable, Sendable { case get = "GET", post = "POST" }

    /// What the request asks for, for the entry points that check an answer against its request.
    public enum Kind: Hashable, Sendable {
        case signIn, refresh, user
        /// The pupil and the dates asked for.
        case timetable(pupilID: String, range: LocalDateRange)
    }

    /// Most days one timetable request may ask for (5 weeks).
    public static let maxDays = 35
    /// The transport stops receiving there: 256 KB for the sign-in and the user, 4 MB for a timetable.
    public var maxBytes: Int { if case .timetable = kind { 4 * 1024 * 1024 } else { 256 * 1024 } }

    public let method: Method
    public let url: URL
    public let headers: [String: String]
    public let body: Data?
    public let kind: Kind

    public var description: String { method.rawValue + " " + SkolaOnline.host + url.path }
    public var debugDescription: String { description }
    public var customMirror: Mirror { Mirror(self, children: ["request": description]) }

    static let acceptJSON = ["Accept": "application/json"]

    // MARK: Sign-in (OAuth 2 token endpoint, form body)

    /// The password grant. `name` and `password` go only into this body (never the address), to the fixed host.
    public static func signIn(name: String, password: EduPageSecret) -> SkolaOnlineRequest {
        token([("grant_type", "password"), ("username", name), ("password", password.value), ("client_id", SkolaOnline.clientID),
               ("scope", SkolaOnline.scope)], kind: .signIn)
    }

    /// The refresh grant: the refresh token goes only into this body.
    public static func refresh(_ refreshToken: EduPageSecret) -> SkolaOnlineRequest {
        token([("grant_type", "refresh_token"), ("refresh_token", refreshToken.value), ("client_id", SkolaOnline.clientID)], kind: .refresh)
    }

    private static func token(_ fields: [(String, String)], kind: Kind) -> SkolaOnlineRequest {
        SkolaOnlineRequest(method: .post, url: URL(string: "https://" + SkolaOnline.host + SkolaOnline.tokenPath)!,
                           headers: acceptJSON.merging(["Content-Type": "application/x-www-form-urlencoded"]) { $1 },
                           body: Data(fields.map { escape($0.0) + "=" + escape($0.1) }.joined(separator: "&").utf8), kind: kind)
    }

    // MARK: Data (bearer token, GET, no cookies, no identifiers of the device)

    /// The signed-in user: who it is, the pupil or the children of a parent.
    public static func user(accessToken: EduPageSecret) -> SkolaOnlineRequest {
        data("api/v1/user", [], accessToken: accessToken, kind: .user)
    }

    /// The dated timetable of one pupil. `range` longer than `maxDays` is cut to its first `maxDays` days; use `defaultRange`
    /// for a refresh. A pupil ID that is not `isID` is refused (`wrongPupil`: choose again), so no answer or stored value can add
    /// a parameter or steer the path.
    public static func timetable(accessToken: EduPageSecret, pupilID: String, range: LocalDateRange) throws(SkolaOnlineError) -> SkolaOnlineRequest {
        guard isID(pupilID) else { throw .wrongPupil }
        let cut = LocalDateRange(start: range.start, end: min(range.end, range.start.adding(days: maxDays - 1)))
        // UNVERIFIED: the exact date-time form the server expects; the start of the first and the end of the last day.
        return data("api/v1/timeTable", [("StudentId", pupilID), ("DateFrom", cut.start.isoString + "T00:00:00"),
                                         ("DateTo", cut.end.isoString + "T23:59:59")],
                    accessToken: accessToken, kind: .timetable(pupilID: pupilID, range: cut))
    }

    /// Last week and the next four: past lessons of a week ago stay readable, and five weeks fit one request.
    public static func defaultRange(today: LocalDate) -> LocalDateRange {
        LocalDateRange(start: today.adding(days: -7), end: today.adding(days: maxDays - 8))
    }

    /// Škola OnLine IDs as the answers give them (their form is not in the description): 1…100 unreserved characters.
    public static func isID(_ id: String) -> Bool {
        (1...100).contains(id.utf8.count) && id.utf8.allSatisfy(SchoolAddress.isUnreserved)
    }

    private static func data(_ path: String, _ query: [(String, String)], accessToken: EduPageSecret, kind: Kind) -> SkolaOnlineRequest {
        let tail = query.isEmpty ? "" : "?" + query.map { $0.0 + "=" + escape($0.1) }.joined(separator: "&")
        return SkolaOnlineRequest(method: .get, url: URL(string: "https://" + SkolaOnline.host + SkolaOnline.basePath + path + tail)!,
                                  headers: acceptJSON.merging(["Authorization": "Bearer " + accessToken.value]) { $1 }, body: nil, kind: kind)
    }

    /// The same request with another access token (after a refresh or a sign-in); sign-in requests stay as they are.
    func withToken(_ accessToken: EduPageSecret) -> SkolaOnlineRequest {
        guard method == .get else { return self }
        return SkolaOnlineRequest(method: method, url: url, headers: headers.merging(["Authorization": "Bearer " + accessToken.value]) { $1 },
                                  body: nil, kind: kind)
    }

    // MARK: Answers

    public enum Outcome: Hashable, Sendable {
        /// Read the body (for a sign-in also a 400 or 401: it says why).
        case answer
        /// 401 on a data request: refresh once, then sign in again (`SkolaOnlineSession` decides).
        case unauthorized
        /// A redirect to the same address on the same host: the app may follow it as a GET, at most twice.
        case redirect(URL)
        case failure(SkolaOnlineError)
    }

    /// What an HTTP status means for this request. The core follows nothing: a sign-in is never redirected (its body would go
    /// along), a data request only to exactly the same address (path and query, in any order) on the fixed host; anywhere else
    /// is `moved`. `length`: the announced or received size, over `maxBytes` is `tooLarge`.
    public func outcome(status: Int, location: String?, length: Int? = nil) -> Outcome {
        if let length, length > maxBytes { return .failure(.tooLarge) }
        let isToken = method == .post
        switch status {
        case 200..<300: return .answer
        case 400 where isToken, 401 where isToken: return .answer
        case 300..<400:
            guard !isToken, let location, let target = URL(string: location, relativeTo: url)?.absoluteURL else { return .failure(.moved) }
            return SkolaOnline.owns(target) && target.path == url.path && Self.query(target) == Self.query(url) ? .redirect(target) : .failure(.moved)
        case 401: return .unauthorized
        case 403: return .failure(.forbidden)
        case 404, 410: return .failure(.notFound)
        case 413: return .failure(.tooLarge)
        case 408, 429, 500..<600: return .failure(.unreachable)
        default: return .failure(.unreadable)
        }
    }

    /// The GET to a redirect target that `outcome` allowed: the same headers and kind, else `nil`. The only way a transport gets
    /// a second request from an answer (S3, S4).
    public func following(_ target: URL) -> SkolaOnlineRequest? {
        guard method == .get, outcome(status: 302, location: target.absoluteString) == .redirect(target) else { return nil }
        return SkolaOnlineRequest(method: .get, url: target, headers: headers, body: nil, kind: kind)
    }

    /// The query's "name=value" pairs, sorted (none for an address without a query).
    static func query(_ url: URL) -> [String] {
        URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems.map { $0.map { $0.name + "=" + ($0.value ?? "") }.sorted() } ?? []
    }

    /// Percent-encoding of a form or query value: everything but RFC 3986 unreserved characters.
    static func escape(_ text: String) -> String { BakalariRequest.escape(text) }
}

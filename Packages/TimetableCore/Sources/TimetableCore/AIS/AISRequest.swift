import Foundation

// Request values for the fixed read-only list (SCHOOL_SYNC_AIS.md §3), the check that refuses every other address, the answer as the
// transport hands it back, and pacing as pure state. No networking here. Both products have plain GET addresses that change state
// (ais-euba guard.js: `slavnosti/odhlasit`, `termin/{id}/student/{zl}` with DELETE in ais2-exam-watcher; UIS: `posta/slozka.pl?fid=`
// in ais-mobile, `email.pl` marks mail read), so the list names exact addresses and never refuses by method alone.

/// One HTTP request to the university's host, without any networking.
public struct AISRequest: Hashable, Sendable {
    public enum Method: String, Hashable, Sendable { case get = "GET", post = "POST" }

    /// Which read of the fixed list this is (also the pacing class).
    public enum Kind: String, Hashable, Sendable, CaseIterable {
        /// AiS2 `/ais/apps/student/sk/main.js`: public, holds the fixed header of the token hand-over.
        case mainScript
        /// AiS2 `POST /ais/rest/apps/get-access-token` → response header `AISAuth`.
        case accessToken
        /// AiS2 studies and enrolment sheets.
        case studies
        /// The weekly timetable (both products).
        case timetable
        /// UIS dated lessons and days off for a date range.
        case datedTimetable
        case grades
        case exams
        /// AiS2 term dates (`upozornenia`); decoded later.
        case termDates
        /// UIS `/auth/`: proves the session and carries the student number link.
        case home
    }

    public let kind: Kind
    public let method: Method
    public let url: URL
    /// Complete header set, cookie included (the transport adds nothing and stores no cookie).
    public let headers: [String: String]

    init(_ kind: Kind, _ method: Method, _ university: AISUniversity, _ pathAndQuery: String, headers: [String: String])
        throws(AISError) {
        guard let url = URL(string: "https://" + university.host + pathAndQuery) else { throw .notAllowed }
        guard try AISAllowList.check(method, url, university: university) == kind else { throw .notAllowed }
        self.kind = kind
        self.method = method
        self.url = url
        self.headers = headers
    }

    /// `Cookie` header for a session cookie value; refuses values that could split a header (RFC 6265 cookie-octets only).
    static func cookieHeader(_ name: String, _ value: String) throws(AISError) -> [String: String] {
        guard (1...4096).contains(value.utf8.count), value.utf8.allSatisfy(isCookieOctet) else { throw .notAllowed }
        return ["Cookie": name + "=" + value]
    }

    static func isCookieOctet(_ byte: UInt8) -> Bool {
        byte == 0x21 || (0x23...0x2B).contains(byte) || (0x2D...0x3A).contains(byte) || (0x3C...0x5B).contains(byte)
            || (0x5D...0x7E).contains(byte)
    }

    /// A header value that cannot break the request: printable ASCII, no CR/LF, bounded.
    static func isSafeHeaderValue(_ value: String) -> Bool {
        (1...1024).contains(value.utf8.count) && value.utf8.allSatisfy { (0x20...0x7E).contains($0) }
    }
}

// Logs, crash texts and debugger output never show a cookie, token, header value, query (UIS: the student number) or body.
extension AISRequest: CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public var description: String { "AISRequest(\(kind.rawValue), \(method.rawValue) \(url.host ?? "?"))" }
    public var debugDescription: String { description }
    public var customMirror: Mirror { Mirror(self, children: ["kind": kind, "method": method.rawValue, "host": url.host ?? "?"]) }
}

extension AISAnswer: CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public var description: String { "AISAnswer(status: \(status), \(headers.count) headers, \(body.count) bytes)" }
    public var debugDescription: String { description }
    public var customMirror: Mirror { Mirror(self, children: ["status": status, "headers": headers.count, "bytes": body.count]) }
}

/// The fixed read-only list. The app's transport checks every request against it before sending and refuses every redirect.
public enum AISAllowList {
    /// The kind of an allowed read, or `.notAllowed`. Only `https://<the university's host>/` written exactly so (no user, port, empty
    /// port, escaped or look-alike host), no fragment, no percent escapes in the path (so `znamky/..%2F..%2Frozvrh-odhlasit/9` cannot
    /// pass as a grades read), exact paths and queries.
    public static func check(_ method: AISRequest.Method, _ url: URL, university: AISUniversity) throws(AISError) -> AISRequest.Kind {
        guard url.absoluteString.hasPrefix("https://" + university.host + "/"),
              let parts = URLComponents(url: url, resolvingAgainstBaseURL: false), parts.percentEncodedHost == university.host,
              parts.user == nil, parts.password == nil, parts.port == nil, parts.fragment == nil,
              !parts.percentEncodedPath.contains("%") else { throw .notAllowed }
        let path = parts.percentEncodedPath
        let query = parts.percentEncodedQuery
        let kind: AISRequest.Kind? = switch university.product {
        case .ais2: ais2Kind(method, path, query)
        case .uis: uisKind(method, path, query)
        }
        guard let kind else { throw .notAllowed }
        return kind
    }

    static let ais2Rest = "/ais/rest/"
    static let ais2Subjects = "/ais/rest/portal/student-predmety/"

    private static func ais2Kind(_ method: AISRequest.Method, _ path: String, _ query: String?) -> AISRequest.Kind? {
        switch (method, path, query) {
        case (.get, "/ais/apps/student/sk/main.js", nil): return .mainScript
        case (.post, "/ais/rest/apps/get-access-token", nil): return .accessToken
        case (.get, ais2Subjects + "studia", "lng=SK"): return .studies
        case (.get, ais2Rest + "apps/rozvrh/data", "lng=SK"): return .timetable
        case (.get, _, "lng=SK") where path.hasPrefix(ais2Subjects):
            let rest = path.dropFirst(ais2Subjects.count).split(separator: "/", omittingEmptySubsequences: false).map(String.init)
            switch rest.count {
            case 2 where rest[0] == "znamky" && isSheetID(rest[1]): return .grades
            case 2 where rest[0] == "upozornenia" && isSheetID(rest[1]): return .termDates
            case 3 where rest[0] == "skusky" && isSheetID(rest[1]) && rest[2] == "v2": return .exams
            default: return nil
            }
        default: return nil
        }
    }

    private static func uisKind(_ method: AISRequest.Method, _ path: String, _ query: String?) -> AISRequest.Kind? {
        guard method == .get else { return nil }
        if path == "/auth/", query == nil || query.map(isLanguageOnly) == true { return .home }
        guard path == "/auth/katalog/rozvrhy_view.pl", let query else { return nil }
        // UIS separates parameters with ';'. Every name once, and only these.
        var values: [String: String] = [:]
        for pair in query.split(separator: ";", omittingEmptySubsequences: false) {
            let parts = pair.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
            guard parts.count == 2, values.updateValue(parts[1], forKey: parts[0]) == nil else { return nil }
        }
        guard let student = values["rozvrh_student"], isStudentNumber(student), values["zobraz"] == "1", values["format"] == "json",
              values["lang"].map(isLanguage) == true else { return nil }
        let dated = ["typ_vypisu", "konani_od", "konani_do"]
        if values.count == 4 { return .timetable }
        guard values.count == 7, values["typ_vypisu"] == "konani", dated.dropFirst().allSatisfy({ values[$0].flatMap(UISDate.parse) != nil })
        else { return nil }
        return .datedTimetable
    }

    /// An AiS2 enrolment sheet ID as a path part.
    static func isSheetID(_ text: String) -> Bool {
        (1...40).contains(text.utf8.count) && text.utf8.allSatisfy { isASCIIAlphanumeric($0) || $0 == 0x5F || $0 == 0x2D }
    }

    /// A UIS student number (`rozvrh_student`).
    static func isStudentNumber(_ text: String) -> Bool { (1...12).contains(text.utf8.count) && text.utf8.allSatisfy { (0x30...0x39).contains($0) } }

    private static func isLanguage(_ text: String) -> Bool { text.utf8.count == 2 && text.utf8.allSatisfy { (0x61...0x7A).contains($0) } }

    private static func isLanguageOnly(_ query: String) -> Bool { query.hasPrefix("lang=") && isLanguage(String(query.dropFirst(5))) }

    private static func isASCIIAlphanumeric(_ byte: UInt8) -> Bool {
        (0x30...0x39).contains(byte) || (0x41...0x5A).contains(byte) || (0x61...0x7A).contains(byte)
    }
}

/// UIS dates in addresses: `D.M.YYYY` (bohous04/mendelu-is-extension `toIsDate`).
enum UISDate {
    static func format(_ date: LocalDate) -> String { "\(date.day).\(date.month).\(date.year)" }

    static func parse(_ text: String) -> LocalDate? {
        let parts = text.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 3, parts.allSatisfy({ !$0.isEmpty && $0.utf8.count <= 4 && $0.utf8.allSatisfy { (0x30...0x39).contains($0) } }),
              let day = Int(parts[0]), let month = Int(parts[1]), let year = Int(parts[2]), parts[2].count == 4 else { return nil }
        return LocalDate(year: year, month: month, day: day)
    }
}

/// What the transport got back. Redirects are never followed: a 3xx arrives here with its `Location`.
public struct AISAnswer: Hashable, Sendable {
    public var status: Int
    /// Response headers; names in any case.
    public var headers: [String: String]
    public var body: Data

    public init(status: Int, headers: [String: String] = [:], body: Data = Data()) {
        self.status = status
        self.headers = headers
        self.body = body
    }

    /// A header by name, ignoring case; `nil` when missing or empty.
    public func header(_ name: String) -> String? {
        let wanted = name.lowercased()
        return headers.first { $0.key.lowercased() == wanted }.map(\.value).flatMap { $0.isEmpty ? nil : $0 }
    }

    /// The parsed JSON body, after the dead-session and availability checks of `product`.
    func json(_ product: AISProduct) throws(AISError) -> JSONValue {
        switch try content(product) {
        case .json(let value): return value
        case .page: throw .unexpectedAnswer(fields: ["(page)"])
        }
    }

    enum Content { case json(JSONValue), page(String) }

    /// JSON, or a page that is not a sign-in form for the caller to recognise (UIS's "no lessons" page).
    func content(_ product: AISProduct) throws(AISError) -> Content {
        try checkStatus()
        let start = body.first { ![0x20, 0x09, 0x0A, 0x0D, 0xEF, 0xBB, 0xBF].contains($0) }
        if start == UInt8(ascii: "{") || start == UInt8(ascii: "[") {
            let trimmed = body.starts(with: [0xEF, 0xBB, 0xBF]) ? body.dropFirst(3) : body[...]
            guard let value = try? SyncJSONParser.parse(Data(trimmed)) else { throw .unexpectedAnswer(fields: ["(json)"]) }
            return .json(value)
        }
        let text = String(decoding: body.prefix(2_000_000), as: UTF8.self)
        // A sign-in form instead of data (mendelu-is-extension: `action="/system/login.pl"`, `name="credential_1"`; AiS2's form posts
        // to /ais/login.do, Comenius hands over to SAML). A signed-in UIS page links only to /system/logout.pl.
        let markers = switch product {
        case .uis: ["action=\"/system/login.pl\"", "name=\"credential_1\""]
        case .ais2: ["/ais/login.do", "SAMLRequest"]
        }
        if markers.contains(where: text.contains) { throw .sessionExpired }
        return .page(text)
    }

    /// Dead session, unavailable system or an unknown status.
    func checkStatus() throws(AISError) {
        switch status {
        case 200...299: break
        // ais-euba, votr, ais2-exam-watcher: AiS2 says 401. mendelu-is-extension: UIS says 403 with the login form.
        case 401, 403: throw .sessionExpired
        case 300...399:
            // Kpyruy/Takt: UIS sends a dead session to /system/login.pl; AiS2 to its login, start page or SAML (votr).
            let location = header("Location")?.lowercased() ?? ""
            let signIn = ["/system/login.pl", "/ais/login.do", "/ais/start.do", "/ais/sso/", "saml", "idp."]
            if signIn.contains(where: location.contains) { throw .sessionExpired }
            throw .unexpectedAnswer(fields: ["Location"])
        case 429, 500...599: throw .unavailable
        default: throw .unexpectedAnswer(fields: ["(status)"])
        }
    }
}

/// Pacing of one connection as pure state (SCHOOL_SYNC_AIS.md §3, after ais-euba guard.js): one request at a time, at least 350 ms
/// apart, at most 40 a minute, the timetable at most every 15 minutes.
public struct AISPacing: Hashable, Sendable {
    public static let perMinute = 40
    public static let minimumGap: TimeInterval = 0.35
    public static let timetableInterval: TimeInterval = 15 * 60

    /// Start times of the requests of the last minute, oldest first.
    public private(set) var sent: [Date] = []
    /// Last start of each timetable read (`timetable`, `datedTimetable`).
    public private(set) var lastTimetable: [AISRequest.Kind: Date] = [:]
    public private(set) var isBusy = false

    public init() {}

    /// When `kind` may be sent; `nil` while a request is running (wait for `didFinish`). A time after `now` (the clock was set back)
    /// counts as no limit, so a wrong clock never blocks reads until it comes round again.
    public func nextAllowed(_ kind: AISRequest.Kind, now: Date) -> Date? {
        guard !isBusy else { return nil }
        let recent = Self.lastMinute(sent, now: now)
        var next = now
        if let last = recent.last { next = max(next, last.addingTimeInterval(Self.minimumGap)) }
        if recent.count >= Self.perMinute { next = max(next, recent[recent.count - Self.perMinute].addingTimeInterval(60)) }
        if let last = lastTimetable[kind], last <= now { next = max(next, last.addingTimeInterval(Self.timetableInterval)) }
        return next
    }

    /// Records a request that starts now. Call only when `nextAllowed` is `≤ now`.
    public mutating func didStart(_ kind: AISRequest.Kind, at now: Date) {
        sent = Self.lastMinute(sent, now: now) + [now]
        if kind == .timetable || kind == .datedTimetable { lastTimetable[kind] = now }
        isBusy = true
    }

    public mutating func didFinish() { isBusy = false }

    /// Starts of the last 60 seconds; later ones (a clock set back) are dropped.
    private static func lastMinute(_ dates: [Date], now: Date) -> [Date] {
        dates.filter { (0..<60).contains(now.timeIntervalSince($0)) }
    }
}

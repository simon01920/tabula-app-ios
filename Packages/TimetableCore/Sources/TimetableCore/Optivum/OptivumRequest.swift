import Foundation

// VULCAN "Plan lekcji Optivum" pages without sign-in (docs/specs/SCHOOL_SYNC_OPTIVUM.md): plain HTML that a Polish school exports
// from the timetable program and puts on its own website (`index.html`, `lista.html`, `plany/o1.html`). Everything about it lives
// in this folder, so it can be repaired or removed alone. Request values only: the app's transport sends them, follows no redirect
// by itself (`OptivumRequest.outcome` says which one it may follow), never weakens TLS and caps time and size. Facts come from
// public pages of real schools saved on 2026-12-31; fixtures are invented.

/// Why reading an Optivum plan did not work. `l10nKey` is the catalog key of the message.
public enum OptivumError: String, Error, Hashable, Sendable, CaseIterable {
    /// The text is not a web address (or points to a local network).
    case invalidAddress
    /// The plan's address is http, not https; Tabula does not read it.
    case notSecure
    /// The school's server certificate is expired or not trusted (the app maps the TLS error to this; TLS is never weakened).
    case certificate
    /// Offline, a timeout or a server error. Try again later.
    case unreachable
    /// The address sends the app to another server or outside the plan's folder.
    case moved
    /// The website refused the request (401, 403): it may block apps or need a password.
    case refused
    /// The page is there but is not an Optivum plan.
    case notOptivum
    /// No plan at this address (404), or an Optivum page without any class.
    case notPublished
    /// The class page has no lessons at all (a plan between school years): try again later. Never a reason to delete lessons.
    case empty
    /// The page is not what Optivum writes (changed layout, cut off, unknown day names).
    case unreadable
    /// The page is larger than allowed.
    case tooLarge
    /// The class is not in the school's list, or two classes have its name: choose the class again.
    case classNotFound
    /// A group the user chose is not in the plan any more: choose the groups again.
    case groupsChanged

    public var l10nKey: String { "optivum.error." + rawValue }
}

/// The folder of a school's Optivum plan: https, its host, a port when it is not 443, and the folder that holds `index.html`,
/// `lista.html` and `plany/` ("/plan/"). The only place the app reads the plan from.
public struct OptivumSchool: Codable, Hashable, Sendable {
    public let host: String
    public let port: Int?
    /// Starts and ends with "/".
    public let path: String

    /// Reads what the user typed or copied: the plan's folder ("szkola.example/plan"), or the address of one of its pages
    /// (`…/index.html`, `…/lista.html`, `…/plany/o6.html`, also with a trailing "/"), which is cut to the plan's folder. `plany/`
    /// is dropped only above a class, teacher or room page: a school's own folder may be called so. http is `notSecure`; a user,
    /// a password, a local or private address, or odd characters are `invalidAddress`.
    public init(address: String) throws(OptivumError) {
        let parts: (host: String, port: Int?, path: String)
        do { parts = try SchoolAddress.parse(address) } catch { throw error == .notSecure ? .notSecure : .invalidAddress }
        var segments = parts.path.split(separator: "/", omittingEmptySubsequences: false).map(String.init)
        if segments.count > 1, segments.last == "" { segments.removeLast() }
        if let last = segments.last?.lowercased(), last.hasSuffix(".html") || last.hasSuffix(".htm") {
            segments.removeLast()
            if OptivumClassList.page("plany/" + last) != nil, segments.last?.lowercased() == "plany" { segments.removeLast() }
        }
        guard let folder = SchoolAddress.folder(segments.joined(separator: "/")) else { throw .invalidAddress }
        self.init(host: parts.host, port: parts.port, path: folder)
    }

    init(host: String, port: Int?, path: String) {
        self.host = host
        self.port = port
        self.path = path
    }

    enum CodingKeys: String, CodingKey { case host, port, path }

    /// A stored school is checked again like a typed one (the connection file is outside the core's control), but never cut
    /// again: the folder read back is the folder stored.
    public init(from decoder: any Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        let host = try values.decode(String.self, forKey: .host), port = try values.decodeIfPresent(Int.self, forKey: .port)
        let path = try values.decode(String.self, forKey: .path)
        guard let parts = try? SchoolAddress.parse("https://" + host + (port.map { ":\($0)" } ?? "")), parts.path.isEmpty,
              parts.host == host, parts.port == port, SchoolAddress.folder(path) == path else {
            throw DecodingError.dataCorrupted(.init(codingPath: decoder.codingPath, debugDescription: "not a plan address"))
        }
        self.init(host: host, port: port, path: path)
    }

    /// "host[:port]/path/": the school part of the connection's scope.
    public var key: String { host + (port.map { ":\($0)" } ?? "") + path }

    func url(_ relative: String) -> URL { URL(string: "https://" + key + relative)! }

    /// `true` only for an https address on exactly this host and port, inside the plan's folder, without user, password,
    /// fragment or a dot or encoded-separator segment: the check before every request and for a redirect target (S2, S3).
    public func owns(_ url: URL) -> Bool { SchoolAddress.owns(url, host: host, port: port, folder: path) }
}

/// One GET request, without any networking. Only the builders below make one, so the transport can send nothing else (S4).
public struct OptivumRequest: Hashable, Sendable, CustomStringConvertible {
    public let url: URL
    public let headers: [String: String]
    public let school: OptivumSchool

    public var description: String { "GET " + (url.host ?? "") + url.path }

    static let headers = ["Accept": "text/html"]

    /// The plan's start page: a frameset whose list frame is `lista.html` (some exports put the list on it).
    public static func index(_ school: OptivumSchool) -> OptivumRequest {
        OptivumRequest(url: school.url("index.html"), headers: headers, school: school)
    }

    /// The list of classes, teachers and rooms.
    public static func list(_ school: OptivumSchool) -> OptivumRequest {
        OptivumRequest(url: school.url("lista.html"), headers: headers, school: school)
    }

    /// The page of a class taken from the list (`plany/o<number>.html`). A number outside 1…99999 is refused (`classNotFound`):
    /// no page or stored value can steer the path.
    public static func classPage(_ school: OptivumSchool, _ entry: OptivumClassList.Entry) throws(OptivumError) -> OptivumRequest {
        guard OptivumClassList.Entry.numbers.contains(entry.number) else { throw .classNotFound }
        return OptivumRequest(url: school.url("plany/o\(entry.number).html"), headers: headers, school: school)
    }

    public enum Outcome: Hashable, Sendable {
        /// Read the body.
        case answer
        /// A redirect inside the same plan folder: the app may follow it as a GET, at most twice.
        case redirect(URL)
        case failure(OptivumError)
    }

    /// What an HTTP status means for this request. The core follows nothing: a redirect the plan may give (`allows`) is
    /// `redirect` (the app decides), any other is `moved`.
    public func outcome(status: Int, location: String?) -> Outcome {
        switch status {
        case 200..<300: return .answer
        case 300..<400:
            guard let location, let target = URL(string: location, relativeTo: url)?.absoluteURL else { return .failure(.unreadable) }
            return allows(target) ? .redirect(target) : .failure(.moved)
        case 401, 403: return .failure(.refused)
        case 404, 410: return .failure(.notPublished)
        case 408, 429, 500..<600: return .failure(.unreachable)
        default: return .failure(.unreadable)
        }
    }

    /// A redirect target inside the plan's folder; for a plan at the host root only one of its pages (`index.html`,
    /// `lista.html`, `plany/[ons]N.html`), not anywhere on the school's website.
    func allows(_ target: URL) -> Bool {
        guard school.owns(target) else { return false }
        guard school.path == "/" else { return true }
        let page = String((URLComponents(url: target, resolvingAgainstBaseURL: false)?.percentEncodedPath ?? "").dropFirst())
        return ["index.html", "lista.html"].contains(page.lowercased()) || OptivumClassList.page(page) != nil
    }

    /// The largest answer this request may have (the transport stops receiving there).
    public var maxBytes: Int { OptivumHTML.maxBytes }

    /// The GET to a redirect target that `outcome` allowed (`.redirect`): the same headers, else `nil`. The only way a transport
    /// gets a second request from an answer (S3, S4).
    public func following(_ target: URL) -> OptivumRequest? {
        allows(target) ? OptivumRequest(url: target, headers: headers, school: school) : nil
    }
}

/// The other texts the app shows around an Optivum connection (catalog keys; `leftOut` and `sharedPeriod` are plurals on the
/// count, `validFrom` and `generated` take the date as the app formats it).
public enum OptivumNotice: String, CaseIterable, Sendable {
    /// "Tabula is not connected with VULCAN": shown once where the connection is made.
    case notAffiliated = "optivum.notAffiliated"
    /// `OptivumTimetable.LeftOut.unplaced`.
    case leftOut = "optivum.preview.leftOut"
    /// `OptivumTimetable.LeftOut.sharedPeriod`: the school may alternate weeks; ask the user to check those periods.
    case sharedPeriod = "optivum.preview.sharedPeriod"
    /// `OptivumClassPage.validFrom`: shown, never used to date lessons.
    case validFrom = "optivum.preview.validFrom"
    /// `OptivumClassPage.generated`.
    case generated = "optivum.preview.generated"

    public var l10nKey: String { rawValue }
}

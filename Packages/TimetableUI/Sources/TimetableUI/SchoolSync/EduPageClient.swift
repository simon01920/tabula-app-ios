// The EduPage transport rules (docs/specs/SCHOOL_SYNC.md §5, SECURITY_REQUIREMENTS S2–S6), pure so they are tested on Linux with
// fake answers. The app's `EduPageWire` only sends bytes: an ephemeral session without cookie store or cache that follows no
// redirect and stops a body at `maxBytes`. Everything else is decided here:
// - only `EduPageRequest`s go out (S4), and only to an address the school `owns` (S2);
// - a redirect is followed only to an address the school owns, as a GET without body, at most twice; another host is never
//   asked (S3), so no password, cookie or token can leave the school's host;
// - cookies are kept per client (one per connection or sign-in), in memory, as `EduPageSecret` (S6, S12);
// - a dead session (a redirect to the login page, `notlogged`) is `sessionExpired`: the caller asks to sign in again (S5);
// - one request at a time: callers await each request, and a short pause keeps the school's server calm (S5).
// Nothing here logs; `EduPageWireRequest` prints without query and body.
import Foundation
import TimetableCore

/// What the wire sends: a request the client built.
public struct EduPageWireRequest: Sendable, CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public let url: URL
    public let method: String
    public let headers: [String: String]
    public let body: Data?

    public var description: String { method + " " + url.path }
    public var debugDescription: String { description }
    public var customMirror: Mirror { Mirror(self, children: ["request": description]) }
}

/// What the wire got back. `cookies`: the `Set-Cookie` values for the requested host, by name. `headers`: the other response
/// headers (AiS2 hands its token over in one); printing shows neither them nor the body.
public struct EduPageAnswer: Sendable, CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public var status: Int
    public var location: String?
    public var cookies: [String: EduPageSecret]
    public var headers: [String: String]
    public var body: Data

    public init(status: Int, location: String? = nil, cookies: [String: EduPageSecret] = [:], headers: [String: String] = [:],
                body: Data = Data()) {
        self.status = status
        self.location = location
        self.cookies = cookies
        self.headers = headers
        self.body = body
    }

    public var description: String { "EduPageAnswer(\(status), \(body.count) bytes)" }
    public var debugDescription: String { description }
    public var customMirror: Mirror { Mirror(self, children: ["status": status, "bytes": body.count]) }
}

/// Sends bytes and nothing else. Throws `URLError` (`.dataLengthExceedsMaximum` for a body over `maxBytes`, `.cancelled`).
public protocol EduPageWire: Sendable {
    func send(_ request: EduPageWireRequest, maxBytes: Int) async throws -> EduPageAnswer
}

/// One school's conversation: its cookies and the rules above.
public actor EduPageClient {
    public static let maxBytes = 8 * 1024 * 1024
    /// The session cookie of EduPage.
    public static let sessionCookie = "PHPSESSID"

    public nonisolated let school: EduPageSchool
    private let wire: any EduPageWire
    private let pause: Duration
    private var cookies: [String: EduPageSecret] = [:]
    /// Signed in: a redirect to the login page means the session ended.
    private var signedIn: Bool
    private var sent = 0

    /// `session`: a signed-in session (from the Keychain or a sign-in); `nil` reads only what the school publishes.
    public init(school: EduPageSchool, wire: any EduPageWire, session: EduPageSecret? = nil, pause: Duration = .milliseconds(250)) {
        self.school = school
        self.wire = wire
        self.pause = pause
        signedIn = session != nil
        if let session { cookies[Self.sessionCookie] = session }
    }

    /// The current session cookie (for the Keychain after a sign-in).
    public var session: EduPageSecret? { cookies[Self.sessionCookie] }

    /// A sign-in step answered: its session (when the answer names one; else the cookie it set stays) and, from now on, a dead
    /// session is reported as `sessionExpired`.
    public func setSession(_ session: EduPageSecret?) {
        if let session { cookies[Self.sessionCookie] = session }
        signedIn = true
    }

    /// Requests sent so far (tests: "exactly one request").
    public var requestCount: Int { sent }

    /// Sends `request` and returns the body of the 200 answer. Throws `EduPageError` or `CancellationError`.
    public func send(_ request: EduPageRequest) async throws -> Data {
        var url = request.url(for: school), method = request.method.rawValue, headers = request.headers, body = request.body
        for hop in 0...2 {
            // S2: also for the first address (a path can never move the host, but the check costs nothing).
            guard school.owns(url) else { throw EduPageError.unreadable }
            if sent > 0, pause > .zero { try await Task.sleep(for: pause) }
            var all = headers
            if !cookies.isEmpty {
                all["Cookie"] = cookies.sorted { $0.key < $1.key }.map { $0.key + "=" + $0.value.value }.joined(separator: "; ")
            }
            let answer: EduPageAnswer
            sent += 1
            do {
                answer = try await wire.send(EduPageWireRequest(url: url, method: method, headers: all, body: body), maxBytes: Self.maxBytes)
            } catch let error as URLError {
                throw try Self.failure(error, firstContact: request == .timetablePage)
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                throw EduPageError.unreachable
            }
            for (name, value) in answer.cookies { cookies[name] = value }
            guard answer.body.count <= Self.maxBytes else { throw EduPageError.tooLarge }
            // Without a session a login page is just a page (a private school's timetable list says `asklogin` itself).
            if signedIn, EduPageSignIn.isSignedOut(status: answer.status, location: answer.location, body: answer.body) {
                throw EduPageError.sessionExpired
            }
            if (300..<400).contains(answer.status) {
                // S3: the target is asked only when it is on the school's own host; never with the body.
                guard hop < 2, let location = answer.location, let target = URL(string: location, relativeTo: url)?.absoluteURL,
                      school.owns(target) else {
                    throw request == .timetablePage ? EduPageError.schoolNotFound : EduPageError.unreadable
                }
                url = target
                method = "GET"
                headers = [:]
                body = nil
                continue
            }
            switch answer.status {
            case 200: return answer.body
            case 404 where request == .timetablePage: throw EduPageError.schoolNotFound
            case 500..<600, 408, 429: throw EduPageError.unreachable
            default: throw EduPageError.unreadable
            }
        }
        throw EduPageError.unreadable
    }

    /// Sends the requests one after the other.
    public func send(_ requests: [EduPageRequest]) async throws -> [Data] {
        var answers: [Data] = []
        for request in requests { answers.append(try await send(request)) }
        return answers
    }

    /// A transport error: cancelled stays a cancellation (not a failure); a name that does not resolve on the first contact is
    /// "no such school".
    static func failure(_ error: URLError, firstContact: Bool) throws -> EduPageError {
        switch error.code {
        case .cancelled: throw CancellationError()
        case .dataLengthExceedsMaximum: return .tooLarge
        case .cannotFindHost, .dnsLookupFailed: return firstContact ? .schoolNotFound : .unreachable
        default: return .unreachable
        }
    }
}

// The MAIS transport rules and the sign-in web view's policy (docs/specs/SCHOOL_SYNC_MAIS.md, SECURITY_REQUIREMENTS S2–S7), pure
// so they are tested on Linux. The bytes go through the same `EduPageWire` as EduPage (an ephemeral session that follows no
// redirect and stops a body at `maxBytes`); which request follows which answer is decided by the core's `MAISTimetableFlow` and
// `MAISStudentFlow` (the student one checks every request with `MAISStudentAccess.check`). Nothing here logs.
import Foundation
import TimetableCore

/// Why a MAIS step or refresh did not arrive: the core's `MAISError`s, plus what only the app sees.
public enum MAISProblem: String, Codable, Hashable, Sendable, CaseIterable, Error, SchoolRefreshProblem {
    case noTimetable, emptyAnswer, pageChanged, nothingOffered, choiceGone, groupNeeded, emptyTimetable, notACalendar, damaged,
         tooLarge, unavailable, notAllowed, sessionExpired, maintenance, notYourData, notSupportedYet
    /// Offline, a timeout, a dead connection.
    case unreachable
    /// The data was read but the database refused the change.
    case refused
    case timetableDeleted
    /// Grades of this connection are in another live timetable: keep syncing there, or sign out with Delete and connect again.
    case connectedElsewhere
    /// The university signs in on another site, which Tabula does not open (no single sign-on host is listed).
    case otherSignInSite

    public init(_ error: MAISError) { self = MAISProblem(rawValue: error.rawValue) ?? .pageChanged }

    public var l10nKey: String {
        if let error = MAISError(rawValue: rawValue) { return error.l10nKey }
        switch self {
        case .unreachable: return "edupage.error.unreachable"
        case .timetableDeleted: return SchoolSyncError.timetableDeleted.l10nKey
        case .connectedElsewhere: return SchoolSyncError.connectedElsewhere.l10nKey
        default: return "mais.problem." + rawValue
        }
    }

    /// Automatic refresh stops: only the user can fix these (S5: an ended session is never tried again by itself).
    public var pausesRefresh: Bool {
        [.sessionExpired, .notYourData, .choiceGone, .groupNeeded, .noTimetable, .timetableDeleted, .notSupportedYet, .notAllowed,
         .otherSignInSite, .connectedElsewhere].contains(self)
    }

    /// Runs `body`, turning the core's typed errors into problems; a cancellation stays one.
    static func mapping<T>(_ body: () throws(MAISError) -> T) throws(MAISProblem) -> T {
        do { return try body() } catch { throw MAISProblem(error) }
    }
}

/// One university's conversation: its cookies (in memory, S6) and the rules above.
public actor MAISClient {
    public static let maxBytes = 8 * 1024 * 1024
    public static let sessionCookie = "JSESSIONID"

    /// The portal or the student address; only its host is ever asked (S2).
    public nonisolated let base: URL
    private let wire: any EduPageWire
    private let pause: Duration
    private var cookies: [String: EduPageSecret] = [:]
    private var sent = 0

    public init(base: URL, wire: any EduPageWire, session: EduPageSecret? = nil, pause: Duration = .milliseconds(250)) {
        self.base = base
        self.wire = wire
        self.pause = pause
        if let session { cookies[Self.sessionCookie] = session }
    }

    /// The current session cookie (the server may renew it).
    public var session: EduPageSecret? { cookies[Self.sessionCookie] }
    public var requestCount: Int { sent }

    static func isOnHost(_ url: URL, of base: URL) -> Bool {
        url.scheme?.lowercased() == "https" && url.host?.lowercased() == base.host?.lowercased() && base.host != nil
            && url.user == nil && url.password == nil && url.port == nil && url.fragment == nil
    }

    /// Sends one request and hands back the answer as it came (a 3xx with its `Location`, never followed here: S3).
    /// Throws `MAISProblem` or `CancellationError`.
    public func send(_ request: MAISRequest) async throws -> MAISResponse {
        guard Self.isOnHost(request.url, of: base) else { throw MAISProblem.notAllowed }
        if sent > 0, pause > .zero { try await Task.sleep(for: pause) }
        var headers = request.headers
        if !cookies.isEmpty {
            headers["Cookie"] = cookies.sorted { $0.key < $1.key }.map { $0.key + "=" + $0.value.value }.joined(separator: "; ")
        }
        sent += 1
        let answer: EduPageAnswer
        do {
            answer = try await wire.send(EduPageWireRequest(url: request.url, method: request.method, headers: headers, body: request.body),
                                         maxBytes: Self.maxBytes)
        } catch let error as URLError {
            switch error.code {
            case .cancelled: throw CancellationError()
            case .dataLengthExceedsMaximum: throw MAISProblem.tooLarge
            default: throw MAISProblem.unreachable
            }
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            throw MAISProblem.unreachable
        }
        for (name, value) in answer.cookies { cookies[name] = value }
        guard answer.body.count <= Self.maxBytes else { throw MAISProblem.tooLarge }
        return MAISResponse(status: answer.status, url: request.url, location: answer.location, body: answer.body)
    }
}

/// What the sign-in web view may do (S7), pure. The web view itself (App) has a non-persistent store, no script of ours, no
/// reading of the form; it only asks these questions.
public enum MAISSignInPolicy {
    /// A cookie as the web view's store hands it over.
    public struct Cookie: Sendable {
        public var name: String
        public var value: String
        public var domain: String
        public var path: String
        public var isSecure: Bool

        public init(name: String, value: String, domain: String, path: String, isSecure: Bool) {
            self.name = name
            self.value = value
            self.domain = domain
            self.path = path
            self.isSecure = isSecure
        }
    }

    /// Only https pages on the university's student host; a same-page "#…" part does not matter. Sign-in by another host
    /// (single sign-on) would need that host in the core's university list; none is listed yet.
    public static func allows(_ url: URL?, university: MAISUniversity) -> Bool {
        guard let url, let student = university.student else { return false }
        var components = URLComponents(url: url, resolvingAgainstBaseURL: false)
        components?.fragment = nil
        return components?.url.map { MAISClient.isOnHost($0, of: student) } ?? false
    }

    /// What the web view does with a navigation.
    public enum Navigation: Hashable, Sendable {
        case allow
        /// Not opened, without a word (a frame inside the page, `about:blank`).
        case ignore
        /// A link the student tapped to another site (footer, vendor): not opened, with a short neutral line.
        case linkElsewhere
        /// The sign-in itself went to another host (a redirect, the form): `otherSignInSite`.
        case signInElsewhere
    }

    public static func navigation(to url: URL?, isMainFrame: Bool, isLinkTap: Bool, university: MAISUniversity) -> Navigation {
        if allows(url, university: university) { return .allow }
        guard isMainFrame, let scheme = url?.scheme?.lowercased(), scheme == "https" || scheme == "http" else { return .ignore }
        return isLinkTap ? .linkElsewhere : .signInElsewhere
    }

    /// A page the web view finished loading after which the cookie is worth a try: the student pages, not the sign-in page.
    public static func mayBeSignedIn(_ url: URL?, university: MAISUniversity) -> Bool {
        guard let url, allows(url, university: university), let student = university.student else { return false }
        // `allows` ignores "#…"; the path decides.
        let path = url.path.lowercased(), base = student.path.lowercased()
        return path.hasPrefix(base.hasSuffix("/") ? base : base + "/") && !path.hasSuffix("/login.mais") && !path.contains("/login/")
    }

    /// The session cookie of exactly the student host (no parent domain, no other host), secure, for the student path; `nil`
    /// when there is none or two different ones.
    public static func session(in cookies: [Cookie], university: MAISUniversity) -> EduPageSecret? {
        guard let student = university.student, let host = student.host?.lowercased() else { return nil }
        let path = student.path.hasSuffix("/") ? student.path : student.path + "/"
        let found = Set(cookies.filter {
            $0.name == MAISClient.sessionCookie && $0.domain.lowercased() == host && $0.isSecure && !$0.value.isEmpty
                && path.hasPrefix($0.path.hasSuffix("/") ? $0.path : $0.path + "/")
        }.map(\.value))
        return found.count == 1 ? found.first.map(EduPageSecret.init) : nil
    }
}

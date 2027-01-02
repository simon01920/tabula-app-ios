// The AIS transport, pacing and sign-in rules (docs/specs/SCHOOL_SYNC_AIS.md, SECURITY_REQUIREMENTS S2–S7), pure so they are
// tested on Linux. Bytes go through the same `EduPageWire` as EduPage and MAIS (an ephemeral session that follows no redirect and
// stops a body at `maxBytes`). Every request is built by the core (`AiS2`, `UIS`) and checked again here against `AISAllowList`;
// `AISPacing` spaces them (one at a time, 40 a minute, the timetable at most every 15 minutes). The session cookie and AiS2's
// `AISAuth` token live in memory here; the app keeps the cookie in the Keychain only with Stay Signed In. Nothing here logs.
import Foundation
import TimetableCore

/// Why an AIS step or refresh did not arrive: the core's `AISError`s, plus what only the app sees.
public enum AISProblem: String, Codable, Hashable, Sendable, CaseIterable, SchoolRefreshProblem {
    case notAllowed, sessionExpired, unavailable, unexpectedAnswer, weekParityNeeded, wrongPerson
    /// Offline, a timeout, a dead connection.
    case unreachable
    case tooLarge
    /// The timetable was read less than 15 minutes ago (the core's pacing).
    case tooSoon
    /// The data was read but the database refused the change.
    case refused
    case timetableDeleted
    /// Grades of this connection are in another live timetable: keep syncing there.
    case connectedElsewhere
    /// The sign-in went to a site the core does not list for this university.
    case otherSignInSite

    public var l10nKey: String {
        switch self {
        case .notAllowed, .sessionExpired, .unavailable, .unexpectedAnswer, .weekParityNeeded, .wrongPerson: "ais.error." + rawValue
        case .unreachable: "edupage.error.unreachable"
        case .refused: MAISProblem.refused.l10nKey
        case .timetableDeleted: SchoolSyncError.timetableDeleted.l10nKey
        case .connectedElsewhere: SchoolSyncError.connectedElsewhere.l10nKey
        case .tooLarge, .tooSoon, .otherSignInSite: "ais.problem." + rawValue
        }
    }

    /// Automatic refresh stops: only the user can fix these (S5: an ended session is never tried again by itself).
    public var pausesRefresh: Bool {
        [.sessionExpired, .wrongPerson, .weekParityNeeded, .notAllowed, .otherSignInSite, .connectedElsewhere, .timetableDeleted]
            .contains(self)
    }

    /// About the sign-in itself: only signing in (again, or with the right account) fixes it. After a sign-in that worked, the
    /// other problems are shown on the connection's page with their own way out (the odd week, the Report).
    public var needsSignIn: Bool { [.sessionExpired, .wrongPerson, .otherSignInSite].contains(self) }
}

/// A problem, with the names of the fields behind an `unexpectedAnswer` (names, never values) for the Report.
public struct AISFailure: Error, Hashable, Sendable {
    public let problem: AISProblem
    public let fields: [String]

    public init(_ problem: AISProblem, fields: [String] = []) {
        self.problem = problem
        self.fields = fields
    }

    public init(_ error: AISError) {
        switch error {
        case .notAllowed: self.init(AISProblem.notAllowed)   // spelled out: `.notAllowed` alone would call this init again
        case .sessionExpired: self.init(AISProblem.sessionExpired)
        case .unavailable: self.init(AISProblem.unavailable)
        case .unexpectedAnswer(let fields): self.init(AISProblem.unexpectedAnswer, fields: fields)
        case .weekParityNeeded: self.init(AISProblem.weekParityNeeded)
        case .wrongPerson: self.init(AISProblem.wrongPerson)
        }
    }

    /// Runs `body`, turning the core's typed errors into failures.
    static func mapping<T>(_ body: () throws(AISError) -> T) throws(AISFailure) -> T {
        do { return try body() } catch { throw AISFailure(error) }
    }
}

extension AISUniversity {
    /// The university of a connection file: only from the app's own list (the host never comes from a file or an answer, S2).
    public static func known(_ id: String) -> AISUniversity? {
        #if DEBUG
        if let made = AISFixtureWire.universities.first(where: { $0.id == id }) { return made }
        #endif
        return named(id)
    }
}

/// What a connection can read. UIS grades and exam dates are HTML pages the core does not read yet.
public enum AISPart: String, Codable, Hashable, Sendable, CaseIterable {
    case timetable, grades, exams

    public var l10nKey: String { self == .timetable ? "ais.part.timetable" : "mais.part." + rawValue }

    /// The parts `product` offers today.
    public static func offered(by product: AISProduct) -> [AISPart] { product == .ais2 ? allCases : [.timetable] }
}

/// One study of the signed-in student (AiS2: one per study of the newest year; UIS: the one student). Only from `prove`.
public struct AISStudy: Hashable, Sendable, Identifiable, CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public let person: AISPerson
    /// The study's name as AiS2 writes it ("Aplikovaná informatika"); UIS has none.
    public let name: String?
    /// AiS2: the enrolment sheet whose grades and exams are read.
    public let sheet: AiS2Sheet?

    public var id: String { person.id }

    public var description: String { "AISStudy(…)" }
    public var debugDescription: String { description }
    public var customMirror: Mirror { Mirror(self, children: [:]) }
}

/// The answers of one read, kept in memory only (the odd-week question decodes them again instead of asking the university).
public struct AISAnswers: Sendable, CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public var study: AISStudy
    public var timetable: AISAnswer?
    /// UIS dated lessons and days off, for `datedRange`.
    public var dated: AISAnswer?
    public var datedRange: LocalDateRange?
    public var grades: AISAnswer?
    public var exams: AISAnswer?

    public init(study: AISStudy) { self.study = study }

    /// `self` with the answers `newer` has.
    func merging(_ newer: AISAnswers) -> AISAnswers {
        var merged = self
        merged.timetable = newer.timetable ?? timetable
        if newer.dated != nil {
            merged.dated = newer.dated
            merged.datedRange = newer.datedRange
        }
        merged.grades = newer.grades ?? grades
        merged.exams = newer.exams ?? exams
        return merged
    }

    public var description: String { "AISAnswers(…)" }
    public var debugDescription: String { description }
    public var customMirror: Mirror { Mirror(self, children: [:]) }
}

/// One university's conversation: its session and pacing (in memory, S6), the core's requests and nothing else.
public actor AISClient {
    public static let maxBytes = 8 * 1024 * 1024
    /// UIS dated lessons: the coming eight weeks.
    static let datedDays = 56

    public nonisolated let university: AISUniversity
    private let wire: any EduPageWire
    private let now: @Sendable () -> Date
    private let sleep: @Sendable (Duration) async throws -> Void
    private var pacing = AISPacing()
    /// The session cookie (`JSESSIONID` or `UISAuth`).
    public private(set) var cookie: EduPageSecret?
    /// AiS2's `AISAuth`: memory only, never stored anywhere.
    private var token: String?
    public private(set) var requestCount = 0

    public init(university: AISUniversity, wire: any EduPageWire, now: @escaping @Sendable () -> Date = { Date() },
                sleep: @escaping @Sendable (Duration) async throws -> Void = { try await Task.sleep(for: $0) }) {
        self.university = university
        self.wire = wire
        self.now = now
        self.sleep = sleep
    }

    /// Another session (a sign-in, the Keychain's) or none: the token of the old one goes.
    public func use(_ cookie: EduPageSecret?) {
        guard cookie?.value != self.cookie?.value || cookie == nil else { return }
        self.cookie = cookie
        token = nil
    }

    /// `kind` can go out within a minute (not while the timetable's 15 minutes run).
    public func isReady(_ kind: AISRequest.Kind) -> Bool {
        let now = now()
        return (pacing.nextAllowed(kind, now: now) ?? now).timeIntervalSince(now) <= 60
    }

    /// Sends one request of the fixed list and hands back the answer as it came (a 3xx with its `Location`, never followed: S3).
    /// Throws `AISFailure` or `CancellationError`.
    func send(_ request: AISRequest) async throws -> AISAnswer {
        // S2, S4: built by the core for this university, and still exactly on the list.
        guard (try? AISAllowList.check(request.method, request.url, university: university)) == request.kind else {
            throw AISFailure(.notAllowed)
        }
        while true {
            let current = now()
            guard let next = pacing.nextAllowed(request.kind, now: current) else {
                try await sleep(.milliseconds(50))   // another request is running
                continue
            }
            let wait = next.timeIntervalSince(current)
            guard wait > 0 else { break }
            guard wait <= 60 else { throw AISFailure(.tooSoon) }
            try await sleep(.milliseconds(Int((wait * 1000).rounded(.up))))
        }
        pacing.didStart(request.kind, at: now())
        defer { pacing.didFinish() }
        requestCount += 1
        let answer: EduPageAnswer
        do {
            answer = try await wire.send(EduPageWireRequest(url: request.url, method: request.method.rawValue, headers: request.headers,
                                                            body: request.method == .post ? Data() : nil), maxBytes: Self.maxBytes)
        } catch let error as URLError {
            switch error.code {
            case .cancelled: throw CancellationError()
            case .dataLengthExceedsMaximum: throw AISFailure(.tooLarge)
            default: throw AISFailure(.unreachable)
            }
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            throw AISFailure(.unreachable)
        }
        guard answer.body.count <= Self.maxBytes else { throw AISFailure(.tooLarge) }
        var headers = answer.headers
        if let location = answer.location { headers["Location"] = location }
        let result = AISAnswer(status: answer.status, headers: headers, body: answer.body)
        if (200..<300).contains(answer.status) {
            // A renewed session stays with the connection; an anonymous one on a dead-session answer does not.
            if let renewed = answer.cookies[university.product.sessionCookie], !renewed.value.isEmpty { cookie = renewed }
            if university.product == .ais2 {
                let renewed = AiS2Session(cookie: "", aisAuth: token ?? "").updated(by: result).aisAuth
                if !renewed.isEmpty { token = renewed }
            }
        }
        return result
    }

    /// AiS2's session values; the token hand-over first when none is in memory (main.js → get-access-token, C1–C3).
    private func ais2Session() async throws -> AiS2Session {
        guard let cookie else { throw AISFailure(.sessionExpired) }
        if let token { return AiS2Session(cookie: cookie.value, aisAuth: token) }
        let university = university
        let script = try await send(try AISFailure.mapping { () throws(AISError) in try AiS2.mainScriptRequest(university) })
        guard (200..<300).contains(script.status) else {
            throw script.status == 429 || script.status >= 500 ? AISFailure(.unavailable) : AISFailure(.unexpectedAnswer, fields: ["main.js"])
        }
        let header = try AISFailure.mapping { () throws(AISError) in
            try AiS2.tokenHeader(inMainScript: String(decoding: script.body, as: UTF8.self))
        }
        let request = try AISFailure.mapping { () throws(AISError) in try AiS2.accessTokenRequest(university, header: header, cookie: cookie.value) }
        let answer = try await send(request)
        let session = try AISFailure.mapping { () throws(AISError) in try AiS2.session(fromTokenAnswer: answer, cookie: cookie.value) }
        token = session.aisAuth
        return AiS2Session(cookie: (self.cookie ?? cookie).value, aisAuth: session.aisAuth)
    }

    /// Proves the session with the core's own read and says whose it is: AiS2 the studies of the newest year (the student picks
    /// when there are several), UIS the one student. `stored`: the connection's person; another one is `wrongPerson` (a new study
    /// after Bc., or another account). A dead session is `sessionExpired`: the sign-in sheet keeps its web view.
    public func prove(stored: String?) async throws -> [AISStudy] {
        let university = university
        switch university.product {
        case .ais2:
            var fresh = token == nil
            var read: AISRead<[AiS2Study]>
            while true {
                let session = try await ais2Session()
                let request = try AISFailure.mapping { () throws(AISError) in try AiS2.studiesRequest(university, session: session) }
                let answer = try await send(request)
                do {
                    read = try AISFailure.mapping { () throws(AISError) in try AiS2.decodeStudies(answer) }
                } catch where error.problem == .sessionExpired && !fresh {
                    token = nil   // a token from earlier in this run may have ended while the session lives: one new hand-over
                    fresh = true
                    continue
                }
                break
            }
            let names = Dictionary(read.part.map { ($0.id, $0.name) }, uniquingKeysWith: { first, _ in first })
            var seen = Set<String>()
            let sheets = AiS2.latestSheets(in: read.part).filter { seen.insert($0.studyID).inserted }
            guard !sheets.isEmpty else { throw AISFailure(.unexpectedAnswer, fields: ["data[].zapisneListy"]) }
            let wanted = stored.map { id in [sheets.first { $0.studyID == id } ?? sheets[0]] } ?? sheets
            return try wanted.map { sheet in
                let person = try AISFailure.mapping { () throws(AISError) in try AiS2.person(of: sheet, at: university, stored: stored) }
                return AISStudy(person: person, name: names[sheet.studyID] ?? nil, sheet: sheet)
            }
        case .uis:
            guard let cookie else { throw AISFailure(.sessionExpired) }
            let request = try AISFailure.mapping { () throws(AISError) in try UIS.homeRequest(university, cookie: cookie.value) }
            let answer = try await send(request)
            try AISFailure.mapping { () throws(AISError) in try UIS.checkSignedIn(answer) }
            let person = try AISFailure.mapping { () throws(AISError) in
                try UIS.person(inPage: String(decoding: answer.body, as: UTF8.self), at: university, stored: stored)
            }
            return [AISStudy(person: person, name: nil, sheet: nil)]
        }
    }

    /// Reads `parts` of `study`: the timetable (UIS also its dated lessons of the coming eight weeks) and AiS2's grades and exam
    /// dates of the study's sheet. `skipsEarlyTimetable`: a refresh leaves the timetable out (`nil`, unchanged) while its
    /// 15 minutes run; the connect sheet gets `tooSoon`.
    public func fetch(_ study: AISStudy, parts: Set<AISPart>, today: LocalDate, skipsEarlyTimetable: Bool) async throws -> AISAnswers {
        let university = university
        var answers = AISAnswers(study: study)
        if parts.contains(.timetable) {
            if isReady(.timetable) {
                switch university.product {
                case .ais2:
                    let session = try await ais2Session()
                    answers.timetable = try await send(try AISFailure.mapping { () throws(AISError) in
                        try AiS2.timetableRequest(university, session: session)
                    })
                case .uis:
                    guard let cookie else { throw AISFailure(.sessionExpired) }
                    answers.timetable = try await send(try AISFailure.mapping { () throws(AISError) in
                        try UIS.timetableRequest(university, student: study.id, cookie: cookie.value)
                    })
                    if isReady(.datedTimetable) {
                        let range = LocalDateRange(start: today, end: today.adding(days: Self.datedDays - 1))
                        let cookie = self.cookie ?? cookie
                        answers.dated = try await send(try AISFailure.mapping { () throws(AISError) in
                            try UIS.datedTimetableRequest(university, student: study.id, range: range, cookie: cookie.value)
                        })
                        answers.datedRange = range
                    }
                }
            } else if !skipsEarlyTimetable {
                throw AISFailure(.tooSoon)
            }
        }
        if university.product == .ais2, let sheet = study.sheet {
            if parts.contains(.grades) {
                let session = try await ais2Session()
                answers.grades = try await send(try AISFailure.mapping { () throws(AISError) in
                    try AiS2.gradesRequest(university, sheet: sheet.id, session: session)
                })
            }
            if parts.contains(.exams) {
                let session = try await ais2Session()
                answers.exams = try await send(try AISFailure.mapping { () throws(AISError) in
                    try AiS2.examsRequest(university, sheet: sheet.id, session: session)
                })
            }
        }
        return answers
    }
}

/// What the sign-in web view may do (S7), pure. The web view itself (App) has a non-persistent store, no script of ours and no
/// reading of the form; it only asks these questions.
public enum AISSignInPolicy {
    /// Only https pages on the university's host or on a sign-in host the core lists for it (single sign-on, e.g. a SAML identity
    /// provider); a university without one signs in on its own host only.
    public static func allows(_ url: URL?, university: AISUniversity) -> Bool {
        guard let url, url.scheme?.lowercased() == "https", url.user == nil, url.password == nil, url.port == nil,
              let host = url.host?.lowercased() else { return false }
        return host == university.host || university.signInHosts.contains(host)
    }

    public static func navigation(to url: URL?, isMainFrame: Bool, isLinkTap: Bool, university: AISUniversity) -> MAISSignInPolicy.Navigation {
        if allows(url, university: university) { return .allow }
        guard isMainFrame, let scheme = url?.scheme?.lowercased(), scheme == "https" || scheme == "http" else { return .ignore }
        return isLinkTap ? .linkElsewhere : .signInElsewhere
    }

    /// A page after which the session is worth proving: on the university's own host (never the sign-in host), not the form's
    /// own address. AiS2's start page may be the signed-in portal too, so it is tried (one failed proof costs three reads).
    public static func mayBeSignedIn(_ url: URL?, university: AISUniversity) -> Bool {
        guard let url, allows(url, university: university), url.host?.lowercased() == university.host else { return false }
        let path = url.path.lowercased()
        switch university.product {
        case .ais2: return path.hasPrefix("/ais/") && path != "/ais/login.do" && !path.hasPrefix("/ais/sso/")
        case .uis: return path.hasPrefix("/auth")
        }
    }

    /// The product's session cookie of exactly the university's host (host-only, or with a `Domain` of that host itself); `nil`
    /// when there is none or two different ones. A cookie of the sign-in host or of a parent domain is never taken.
    public static func session(in cookies: [MAISSignInPolicy.Cookie], university: AISUniversity) -> EduPageSecret? {
        let host = university.host, name = university.product.sessionCookie
        let found = Set(cookies.filter {
            $0.name == name && [host, "." + host].contains($0.domain.lowercased()) && !$0.value.isEmpty
        }.map(\.value))
        return found.count == 1 ? found.first.map(EduPageSecret.init) : nil
    }
}

/// When a finished page in the sign-in web view may be checked (S5: no request the student did not cause). The first page, the
/// university's sign-in page as it opens, is never checked; a page that is not signed in yet (`sessionExpired`) keeps the
/// checks going; any other failure stops them until the student taps Sign In Again (a new gate and web view).
public struct AISSignInGate: Sendable {
    public private(set) var isStopped = false
    private var pages = 0

    public init() {}

    /// A page finished loading: `true` when its cookies should be proved now.
    public mutating func pageFinished(_ url: URL?, university: AISUniversity) -> Bool {
        pages += 1
        guard !isStopped, AISSignInPolicy.mayBeSignedIn(url, university: university) else { return false }
        return pages > 1 || url?.path.lowercased() != university.signInURL.path.lowercased()
    }

    /// A check failed for another reason than "not signed in yet": nothing more is asked in this web view.
    public mutating func failed() { isStopped = true }
}

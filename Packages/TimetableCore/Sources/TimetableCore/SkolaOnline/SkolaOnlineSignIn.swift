import Foundation

/// The tokens of one sign-in. Secrets (`EduPageSecret`: not `Codable`, not `Hashable`, prints "•••"), and the value itself prints,
/// mirrors and dumps without them. The core never stores them: the app keeps them in the Keychain.
public struct SkolaOnlineTokens: Sendable, CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public var access: EduPageSecret
    /// `nil` when the server gave none (then only a new sign-in renews the access).
    public var refresh: EduPageSecret?
    /// How long the access token lives, in seconds, as the server says (`nil` = not said). The core refreshes only after a 401.
    public var expiresIn: Int?

    public init(access: EduPageSecret, refresh: EduPageSecret?, expiresIn: Int? = nil) {
        self.access = access
        self.refresh = refresh
        self.expiresIn = expiresIn
    }

    public var description: String { "SkolaOnlineTokens(•••)" }
    public var debugDescription: String { description }
    public var customMirror: Mirror { Mirror(self, children: []) }
}

/// The name and password the user typed or saved with "Stay signed in". Prints without either.
public struct SkolaOnlineLogin: Sendable, CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public var name: String
    public var password: EduPageSecret

    public init(name: String, password: EduPageSecret) {
        self.name = name
        self.password = password
    }

    public var description: String { "SkolaOnlineLogin(•••)" }
    public var debugDescription: String { description }
    public var customMirror: Mirror { Mirror(self, children: []) }
}

/// Answers of the token endpoint (OAuth 2: `access_token`, `refresh_token`, `expires_in`; an error as `{"error": …}`).
public enum SkolaOnlineSignIn {
    /// The tokens of a 200 answer; a 400 or 401 says why not: `invalid_grant` is `wrongPassword` for the password grant and
    /// `signInAgain` for a refresh; the client or grant refused is `clientRejected`; anything else `unreadable`.
    public static func tokens(status: Int, body: Data, for request: SkolaOnlineRequest) throws(SkolaOnlineError) -> SkolaOnlineTokens {
        struct Answer: Decodable { var access_token, refresh_token, token_type, expires_in, error: Loose? }
        guard body.count <= request.maxBytes else { throw .tooLarge }
        guard request.kind == .signIn || request.kind == .refresh,
              let answer = try? TabulaJSON.decodeUntrusted(Answer.self, from: body) else { throw .unreadable }
        if (200..<300).contains(status) {
            guard let access = answer.access_token?.text.flatMap(token), answer.token_type?.text.map({ $0.lowercased() == "bearer" }) ?? true else {
                throw .unreadable
            }
            let expires = answer.expires_in?.text.flatMap { Int($0) }.flatMap { (1...31_536_000).contains($0) ? $0 : nil }
            return SkolaOnlineTokens(access: access, refresh: answer.refresh_token?.text.flatMap(token), expiresIn: expires)
        }
        switch answer.error?.text?.lowercased() {
        case "invalid_grant": throw request.kind == .signIn ? .wrongPassword : .signInAgain
        case "invalid_client", "unauthorized_client", "unsupported_grant_type", "invalid_scope": throw .clientRejected
        default: throw .unreadable
        }
    }

    /// A token as a secret: 1…8192 visible ASCII characters, so it can never break the `Authorization` header or a form body.
    static func token(_ text: String) -> EduPageSecret? {
        guard (1...8192).contains(text.utf8.count), text.utf8.allSatisfy({ (0x21...0x7E).contains($0) }) else { return nil }
        return EduPageSecret(text)
    }
}

/// One refresh or sign-in, step by step, without any networking (docs/specs/SCHOOL_SYNC_SKOLAONLINE.md §3). The app sends each
/// `.send` request (`.recordAttemptThenSend`: first store `autoSignIn`, which is now `.attempting`, durably) and hands the reply to
/// `next(_:)`, until `.answer` or `.stop`. One session per refresh; afterwards the app stores `tokens` when `tokensChanged` (also
/// after a stop), stores `autoSignIn`, and deletes the saved password when `passwordRefused`.
///
/// Rules (the owner's, as for EduPage): a 401 gets at most one refresh; a refused refresh token means sign in again; at most one
/// automatic sign-in with the saved login per session, and none unless `autoSignIn` is `.allowed`; whatever follows an automatic sign-in
/// that did not bring a working token (refused, no answer, unreadable, a fresh token refused) blocks the automatic sign-in until the
/// user signs in by hand, and so does an attempt whose outcome was never stored (the app was killed while it was on the way).
/// No step is ever repeated, so there is no loop.
public struct SkolaOnlineSession: Sendable {
    /// What the app stores about the automatic sign-in, durably (the connection file).
    public enum AutoSignIn: String, Codable, Hashable, Sendable {
        case allowed
        /// An automatic sign-in was sent and its outcome is not stored: counted as `blocked` at the next start.
        case attempting
        /// Until the user signs in by hand.
        case blocked
    }

    public enum Read: Hashable, Sendable {
        /// `GET /api/v1/user`.
        case user
        /// `GET /api/v1/timeTable` for one pupil and dates.
        case timetable(pupilID: String, range: LocalDateRange)
    }

    public enum Reply: Sendable {
        case http(status: Int, location: String?, body: Data)
        /// Offline, a timeout, a refused certificate: no HTTP answer.
        case noAnswer
    }

    public enum Step: Sendable {
        case send(SkolaOnlineRequest)
        /// The one automatic sign-in: store `autoSignIn` (`.attempting`) durably **before** sending it, so a killed app never
        /// sends the password again at the next wake-up.
        case recordAttemptThenSend(SkolaOnlineRequest)
        /// The answer to the read, tied to its request: hand it to the decoder or `SkolaOnlineTimetable.plan` as it is.
        case answer(SkolaOnlineAnswer)
        case stop(SkolaOnlineError)
    }

    public private(set) var tokens: SkolaOnlineTokens?
    /// New tokens arrived: store them, whatever the last step was (a refresh token is used only once).
    public private(set) var tokensChanged = false
    /// Store it in the connection; only the user's own sign-in brings `.blocked` back to `.allowed`.
    public private(set) var autoSignIn: AutoSignIn
    public var autoSignInBlocked: Bool { autoSignIn != .allowed }
    /// The saved password was refused: delete it.
    public private(set) var passwordRefused = false

    private let savedLogin: SkolaOnlineLogin?
    private var refreshed = false, signedInAutomatically = false, redirects = 0
    private var pending: Pending?

    private enum Pending {
        case data(SkolaOnlineRequest, read: Read, freshToken: Bool)
        case token(SkolaOnlineRequest, then: Read, automatic: Bool)
    }

    /// `tokens` from the Keychain (`nil` when there are none), `savedLogin` only with "Stay signed in", `autoSignIn` as the
    /// connection stored it (`.attempting` is taken as `.blocked`).
    public init(tokens: SkolaOnlineTokens?, savedLogin: SkolaOnlineLogin?, autoSignIn: AutoSignIn) {
        self.tokens = tokens
        self.savedLogin = savedLogin
        self.autoSignIn = autoSignIn == .allowed ? .allowed : .blocked
    }

    /// Starts a read with the tokens there are (without any: the one automatic sign-in, if allowed).
    public mutating func start(_ read: Read) -> Step {
        guard let access = tokens?.access else { return automaticSignIn(then: read) }
        return send(read, with: access, freshToken: false)
    }

    /// The user's own sign-in, then `read` (usually `.user`). Lifts `autoSignInBlocked` once it brings a token.
    public mutating func signIn(_ login: SkolaOnlineLogin, then read: Read) -> Step {
        let request = SkolaOnlineRequest.signIn(name: login.name, password: login.password)
        pending = .token(request, then: read, automatic: false)
        return .send(request)
    }

    public mutating func next(_ reply: Reply) -> Step {
        guard let current = pending else { return .stop(.unreadable) }
        pending = nil
        guard case .http(let status, let location, let body) = reply else {
            if case .token(_, _, true) = current { autoSignIn = .blocked }
            return .stop(.unreachable)
        }
        switch current {
        case .data(let request, let read, let fresh):
            switch request.outcome(status: status, location: location, length: body.count) {
            case .answer: return .answer(SkolaOnlineAnswer(body: body, request: request))
            case .redirect(let target):
                guard redirects < 2, let next = request.following(target) else { return .stop(.moved) }
                redirects += 1
                pending = .data(next, read: read, freshToken: fresh)
                return .send(next)
            case .unauthorized:
                // A token that was just issued (by a sign-in or a refresh) and is refused at once: signing in again would only
                // repeat it. Deliberately stricter after a refresh too: the password is not sent, the user signs in once by hand.
                if fresh { autoSignIn = .blocked; return .stop(.signInAgain) }
                if !refreshed, let refresh = tokens?.refresh {
                    refreshed = true
                    let request = SkolaOnlineRequest.refresh(refresh)
                    pending = .token(request, then: read, automatic: false)
                    return .send(request)
                }
                return automaticSignIn(then: read)
            case .failure(let error): return .stop(error)
            }
        case .token(let request, let read, let automatic):
            let step = tokenStep(request, status: status, location: location, body: body, then: read)
            switch (step, request.kind) {
            case (.stop(.signInAgain), .refresh): return automaticSignIn(then: read)
            case (.stop(let error), _) where automatic:
                autoSignIn = .blocked
                passwordRefused = error == .wrongPassword
            case (.send, .signIn): autoSignIn = .allowed // a token from the automatic or the user's own sign-in
            default: break
            }
            return step
        }
    }

    /// A token answer: new tokens (kept whole, or not at all) and the read with them, or why not.
    private mutating func tokenStep(_ request: SkolaOnlineRequest, status: Int, location: String?, body: Data, then read: Read) -> Step {
        switch request.outcome(status: status, location: location, length: body.count) {
        case .answer: break
        case .failure(let error): return .stop(error)
        case .redirect, .unauthorized: return .stop(.moved)
        }
        do throws(SkolaOnlineError) {
            var fresh = try SkolaOnlineSignIn.tokens(status: status, body: body, for: request)
            // A refresh answer without a new refresh token leaves the old one valid (OAuth 2).
            if request.kind == .refresh, fresh.refresh == nil { fresh.refresh = tokens?.refresh }
            tokens = fresh
            tokensChanged = true
            return send(read, with: fresh.access, freshToken: true)
        } catch {
            return .stop(error)
        }
    }

    private mutating func automaticSignIn(then read: Read) -> Step {
        guard autoSignIn == .allowed, !signedInAutomatically, let login = savedLogin else { return .stop(.signInAgain) }
        signedInAutomatically = true
        autoSignIn = .attempting
        let request = SkolaOnlineRequest.signIn(name: login.name, password: login.password)
        pending = .token(request, then: read, automatic: true)
        return .recordAttemptThenSend(request)
    }

    private mutating func send(_ read: Read, with access: EduPageSecret, freshToken: Bool) -> Step {
        let request: SkolaOnlineRequest
        switch read {
        case .user: request = .user(accessToken: access)
        case .timetable(let pupilID, let range):
            do { request = try .timetable(accessToken: access, pupilID: pupilID, range: range) } catch { return .stop(error) }
        }
        redirects = 0
        pending = .data(request, read: read, freshToken: freshToken)
        return .send(request)
    }
}

/// The answer to a read, only made by `SkolaOnlineSession`: the body and the request it answers travel together, so an answer
/// cannot be planned for another pupil's or another read's request.
public struct SkolaOnlineAnswer: Sendable {
    public let body: Data
    public let request: SkolaOnlineRequest

    init(body: Data, request: SkolaOnlineRequest) {
        self.body = body
        self.request = request
    }
}

/// A pupil the signed-in account can read: the pupil themself, or a child of a parent. `id` is Škola OnLine's person ID (the
/// request's `StudentId` and the connection's scope); the name is only for the picker and is never part of a snapshot.
public struct SkolaOnlinePupil: Codable, Hashable, Sendable {
    public var id: String
    public var name: String
    public var className: String?

    public init(id: String, name: String, className: String?) {
        self.id = id
        self.name = name
        self.className = className
    }
}

/// `GET /api/v1/user` (`UserInfoResponse`): who is signed in.
public struct SkolaOnlineUser: Hashable, Sendable {
    public static let maxChildren = 20

    /// A pupil's own account: one; a parent: the children with a readable ID. Never empty.
    public var pupils: [SkolaOnlinePupil]

    public init(pupils: [SkolaOnlinePupil]) { self.pupils = pupils }

    /// `userType` "student" is the pupil (`personID`, `fullName`, `class.name`); "parent" the `children`; a teacher, staff or
    /// system account, or a parent without a readable child, is `notPupil`. An error object or a page is `unreadable`.
    public init(answer body: Data) throws(SkolaOnlineError) {
        struct Named: Decodable { var id, name, abbrev: Loose? }
        struct Child: Decodable { var id, displayName, firstName, lastName, className: Loose? }
        struct Answer: Decodable {
            var userType, personID, fullName: Loose?
            var `class`: Named?
            var children: [Child]?
        }
        guard body.count <= 256 * 1024 else { throw .tooLarge }
        guard let answer = try? TabulaJSON.decodeUntrusted(Answer.self, from: body), let type = answer.userType?.text?.lowercased() else {
            throw .unreadable
        }
        var pupils: [SkolaOnlinePupil] = []
        switch type {
        case "student":
            guard let id = answer.personID?.text, SkolaOnlineRequest.isID(id) else { throw .unreadable }
            pupils = [SkolaOnlinePupil(id: id, name: SkolaOnlineLessons.clean(answer.fullName?.text) ?? "",
                                       className: SkolaOnlineLessons.clean(answer.class?.name?.text ?? answer.class?.abbrev?.text))]
        case "parent":
            let children = answer.children ?? []
            guard children.count <= Self.maxChildren else { throw .tooLarge }
            var seen = Set<String>()
            pupils = children.compactMap { child in
                guard let id = child.id?.text, SkolaOnlineRequest.isID(id), seen.insert(id).inserted else { return nil }
                let name = SkolaOnlineLessons.clean(child.displayName?.text)
                    ?? SkolaOnlineLessons.clean([child.firstName?.text, child.lastName?.text].compactMap { $0 }.joined(separator: " ")) ?? ""
                return SkolaOnlinePupil(id: id, name: name, className: SkolaOnlineLessons.clean(child.className?.text))
            }
        default: throw .notPupil
        }
        guard !pupils.isEmpty else { throw .notPupil }
        self.pupils = pupils
    }

    /// The pupil chosen before, or `wrongPupil` when this account no longer reaches them (another account signed in).
    public func pupil(_ id: String) throws(SkolaOnlineError) -> SkolaOnlinePupil {
        guard let pupil = pupils.first(where: { $0.id == id }) else { throw .wrongPupil }
        return pupil
    }
}

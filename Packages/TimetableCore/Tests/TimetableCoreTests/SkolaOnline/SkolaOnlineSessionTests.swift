import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC_SKOLAONLINE §3: the sign-in flow step by step against a scripted server. One refresh per 401, a refused refresh
/// token means sign in again, at most one automatic sign-in whatever follows, never a loop, and new tokens survive a stop.
@Suite("Škola OnLine session")
struct SkolaOnlineSessionTests {
    static let login = SkolaOnlineLogin(name: "zak.vymysleny", password: EduPageSecret("heslo-1"))
    static let old = SkolaOnlineTokens(access: EduPageSecret("A-OLD"), refresh: EduPageSecret("R-OLD"), expiresIn: 3600)
    static let timetable = SkolaOnlineSession.Read.timetable(pupilID: "OS-4A-17", range: SkolaOnlineRequestTests.range)

    static func tokens(_ access: String, _ refresh: String? = nil) -> Data {
        Data(("{\"access_token\":\"\(access)\",\"token_type\":\"Bearer\",\"expires_in\":3600"
              + (refresh.map { ",\"refresh_token\":\"\($0)\"" } ?? "") + ",\"scope\":\"openid offline_access profile sol_api\"}").utf8)
    }
    static let invalidGrant = Data(#"{"error":"invalid_grant","error_description":"invalid_username_or_password"}"#.utf8)
    static let ok = Data(#"{"days":[]}"#.utf8)

    /// What the server answers, by what the request is: a closure per step, so each test scripts its own story.
    struct Server {
        var answers: [(SkolaOnlineRequest) -> SkolaOnlineSession.Reply]
        var sent: [String] = []

        /// Runs the session to its end; returns the last step and the requests in order ("signIn", "refresh:R-OLD", …). An
        /// automatic sign-in must come as `.recordAttemptThenSend` with `.attempting` to store.
        mutating func run(_ session: inout SkolaOnlineSession, _ first: SkolaOnlineSession.Step) -> SkolaOnlineSession.Step {
            var step = first
            while let request = SkolaOnlineSessionTests.request(step) {
                if case .recordAttemptThenSend = step { #expect(session.autoSignIn == .attempting && request.kind == .signIn) }
                sent.append(Self.name(request))
                guard !answers.isEmpty else { Issue.record("unexpected \(request)"); return step }
                step = session.next(answers.removeFirst()(request))
            }
            return step
        }

        static func name(_ request: SkolaOnlineRequest) -> String {
            switch request.kind {
            case .signIn: "signIn"
            case .refresh: "refresh:" + (SkolaOnlineRequestTests.form(request)["refresh_token"] ?? "")
            case .user: "user:" + (request.headers["Authorization"] ?? "")
            case .timetable: "timetable:" + (request.headers["Authorization"] ?? "")
            }
        }
    }

    static func http(_ status: Int, _ body: Data = Data(), location: String? = nil) -> (SkolaOnlineRequest) -> SkolaOnlineSession.Reply {
        { _ in .http(status: status, location: location, body: body) }
    }

    /// The request a step hands out, whether it is to be recorded first or not.
    static func request(_ step: SkolaOnlineSession.Step) -> SkolaOnlineRequest? {
        switch step {
        case .send(let request), .recordAttemptThenSend(let request): request
        case .answer, .stop: nil
        }
    }

    static func isAnswer(_ step: SkolaOnlineSession.Step) -> Bool { if case .answer = step { true } else { false } }
    static func stop(_ step: SkolaOnlineSession.Step) -> SkolaOnlineError? { if case .stop(let error) = step { error } else { nil } }

    @Test func aValidTokenReadsAtOnce() {
        var session = SkolaOnlineSession(tokens: Self.old, savedLogin: Self.login, autoSignIn: .allowed)
        var server = Server(answers: [Self.http(200, Self.ok)])
        let end = server.run(&session, session.start(Self.timetable))
        guard case .answer(let answer) = end else { Issue.record("\(end)"); return }
        #expect(answer.body == Self.ok && answer.request.kind == .timetable(pupilID: "OS-4A-17", range: SkolaOnlineRequestTests.range))
        #expect(server.sent == ["timetable:Bearer A-OLD"] && !session.tokensChanged && !session.autoSignInBlocked)
    }

    /// 401 → one refresh → the read again with the new token. The old refresh token is used once; the new pair is kept.
    @Test func anExpiredTokenIsRefreshedOnce() {
        var session = SkolaOnlineSession(tokens: Self.old, savedLogin: nil, autoSignIn: .allowed)
        var server = Server(answers: [Self.http(401), Self.http(200, Self.tokens("A-NEW", "R-NEW")), Self.http(200, Self.ok)])
        #expect(Self.isAnswer(server.run(&session, session.start(Self.timetable))))
        #expect(server.sent == ["timetable:Bearer A-OLD", "refresh:R-OLD", "timetable:Bearer A-NEW"])
        #expect(session.tokensChanged && session.tokens?.access.value == "A-NEW" && session.tokens?.refresh?.value == "R-NEW")
        // A refresh answer without a new refresh token keeps the old one.
        var keep = SkolaOnlineSession(tokens: Self.old, savedLogin: nil, autoSignIn: .allowed)
        var again = Server(answers: [Self.http(401), Self.http(200, Self.tokens("A-NEW")), Self.http(200, Self.ok)])
        #expect(Self.isAnswer(again.run(&keep, keep.start(.user))))
        #expect(keep.tokens?.refresh?.value == "R-OLD" && keep.tokens?.access.value == "A-NEW")
    }

    /// A refused refresh token = sign in again: without a saved login, or with the automatic sign-in blocked, the session stops
    /// and sends no password.
    @Test func aRefusedRefreshTokenMeansSignInAgain() {
        for (login, blocked) in [(nil, false), (Self.login, true)] as [(SkolaOnlineLogin?, Bool)] {
            var session = SkolaOnlineSession(tokens: Self.old, savedLogin: login, autoSignIn: blocked ? .blocked : .allowed)
            var server = Server(answers: [Self.http(401), Self.http(400, Self.invalidGrant)])
            #expect(Self.stop(server.run(&session, session.start(.user))) == .signInAgain)
            #expect(server.sent == ["user:Bearer A-OLD", "refresh:R-OLD"] && !session.tokensChanged && !session.passwordRefused)
        }
    }

    /// With "Stay signed in": the refused refresh token is followed by one automatic sign-in, then the read.
    @Test func oneAutomaticSignInAfterARefusedRefresh() {
        var session = SkolaOnlineSession(tokens: Self.old, savedLogin: Self.login, autoSignIn: .allowed)
        var server = Server(answers: [Self.http(401), Self.http(400, Self.invalidGrant), Self.http(200, Self.tokens("A-2", "R-2")), Self.http(200, Self.ok)])
        #expect(Self.isAnswer(server.run(&session, session.start(Self.timetable))))
        #expect(server.sent == ["timetable:Bearer A-OLD", "refresh:R-OLD", "signIn", "timetable:Bearer A-2"])
        #expect(session.tokensChanged && session.tokens?.refresh?.value == "R-2" && !session.autoSignInBlocked)
    }

    /// Whatever follows the automatic sign-in that is not a working token stops it until the user signs in by hand: a refused
    /// password (deleted), no answer, a server error, an unreadable answer, the app refused, a fresh token refused at once.
    @Test func whateverFollowsTheAutomaticSignInBlocksTheNext() {
        let cases: [(String, [(SkolaOnlineRequest) -> SkolaOnlineSession.Reply], SkolaOnlineError, Bool)] = [
            ("wrong password", [Self.http(400, Self.invalidGrant)], .wrongPassword, true),
            ("no answer", [{ _ in .noAnswer }], .unreachable, false),
            ("server error", [Self.http(503)], .unreachable, false),
            ("a web page", [Self.http(200, Data("<html>Údržba</html>".utf8))], .unreadable, false),
            ("client refused", [Self.http(401, Data(#"{"error":"invalid_client"}"#.utf8))], .clientRejected, false),
            ("redirected", [Self.http(302, location: "https://aplikace.skolaonline.cz/solapi/api/connect/token")], .moved, false),
            ("fresh token refused", [Self.http(200, Self.tokens("A-2", "R-2")), Self.http(401)], .signInAgain, false),
        ]
        for (name, answers, error, refused) in cases {
            // No stored tokens at all (the Keychain item is gone): the one automatic sign-in comes first.
            var session = SkolaOnlineSession(tokens: nil, savedLogin: Self.login, autoSignIn: .allowed)
            var server = Server(answers: answers)
            #expect(Self.stop(server.run(&session, session.start(.user))) == error, "\(name)")
            #expect(session.autoSignInBlocked && session.passwordRefused == refused, "\(name)")
            #expect(server.sent.filter { $0 == "signIn" }.count == 1, "\(name)")
            // The next read in the same session, and a new session with the recorded block, send no password.
            var later = Server(answers: [Self.http(401), Self.http(400, Self.invalidGrant)])
            #expect(Self.stop(later.run(&session, session.start(.user))) == .signInAgain, "\(name)")
            var next = SkolaOnlineSession(tokens: session.tokens, savedLogin: Self.login, autoSignIn: session.autoSignIn)
            var third = Server(answers: [Self.http(401), Self.http(400, Self.invalidGrant)])
            _ = third.run(&next, next.start(.user))
            #expect(!later.sent.contains("signIn") && !third.sent.contains("signIn"), "\(name)")
        }
    }

    /// One automatic sign-in per session even when it worked: a second 401 later in the same refresh stops.
    @Test func neverASecondAutomaticSignInInOneSession() {
        var session = SkolaOnlineSession(tokens: nil, savedLogin: Self.login, autoSignIn: .allowed)
        var server = Server(answers: [Self.http(200, Self.tokens("A-2")), Self.http(200, Data("{}".utf8))])
        #expect(Self.isAnswer(server.run(&session, session.start(.user))))
        // The token dies before the timetable: no refresh token, the one sign-in is used.
        var second = Server(answers: [Self.http(401)])
        #expect(Self.stop(second.run(&session, session.start(Self.timetable))) == .signInAgain)
        #expect(server.sent == ["signIn", "user:Bearer A-2"] && second.sent == ["timetable:Bearer A-2"])
    }

    /// The user's own sign-in lifts the block; its wrong password does not delete the saved one (it was not sent by itself).
    @Test func theUsersOwnSignIn() {
        var session = SkolaOnlineSession(tokens: nil, savedLogin: nil, autoSignIn: .blocked)
        var server = Server(answers: [Self.http(200, Self.tokens("A-3", "R-3")), Self.http(200, Data("{}".utf8))])
        #expect(Self.isAnswer(server.run(&session, session.signIn(Self.login, then: .user))))
        #expect(!session.autoSignInBlocked && session.tokensChanged && server.sent == ["signIn", "user:Bearer A-3"])
        var wrong = SkolaOnlineSession(tokens: nil, savedLogin: nil, autoSignIn: .blocked)
        var refused = Server(answers: [Self.http(400, Self.invalidGrant)])
        #expect(Self.stop(refused.run(&wrong, wrong.signIn(Self.login, then: .user))) == .wrongPassword)
        #expect(wrong.autoSignInBlocked && !wrong.passwordRefused && !wrong.tokensChanged)
    }

    /// Unauthorized in the middle of a refresh (the user read, then the timetable): the refreshed tokens are kept for the app to
    /// store, the old refresh token is not used again, no answer comes out, and the session says stop, so nothing is planned.
    @Test func unauthorizedMidRefreshLeavesNothingHalfWritten() throws {
        var session = SkolaOnlineSession(tokens: Self.old, savedLogin: nil, autoSignIn: .allowed)
        var first = Server(answers: [Self.http(200, Data("{}".utf8))])
        #expect(Self.isAnswer(first.run(&session, session.start(.user))))
        var second = Server(answers: [Self.http(401), Self.http(200, Self.tokens("A-NEW", "R-NEW")), Self.http(401)])
        let end = second.run(&session, session.start(Self.timetable))
        #expect(Self.stop(end) == .signInAgain && second.sent == ["timetable:Bearer A-OLD", "refresh:R-OLD", "timetable:Bearer A-NEW"])
        #expect(session.tokensChanged && session.tokens?.refresh?.value == "R-NEW")
        // A token answer that cannot be read replaces nothing: the stored pair stays whole.
        var broken = SkolaOnlineSession(tokens: Self.old, savedLogin: nil, autoSignIn: .allowed)
        var third = Server(answers: [Self.http(401), Self.http(200, Data(#"{"access_token":"A\nB","refresh_token":"R-NEW"}"#.utf8))])
        #expect(Self.stop(third.run(&broken, broken.start(.user))) == .unreadable)
        #expect(!broken.tokensChanged && broken.tokens?.access.value == "A-OLD" && broken.tokens?.refresh?.value == "R-OLD")
        // A 401's problem object handed to the decoder by mistake is no empty timetable: nothing to plan, nothing written.
        #expect(throws: SkolaOnlineError.unreadable) { try SkolaOnlineLessons(answer: Data(#"{"type":"about:blank","title":"Unauthorized","status":401}"#.utf8)) }
    }

    /// Data errors stop without touching the tokens or the block; a redirect is followed twice at most.
    @Test func dataErrorsAndRedirects() throws {
        for (status, error) in [(403, SkolaOnlineError.forbidden), (404, .notFound), (500, .unreachable), (302, .moved)] {
            var session = SkolaOnlineSession(tokens: Self.old, savedLogin: Self.login, autoSignIn: .allowed)
            var server = Server(answers: [Self.http(status, location: status == 302 ? "https://evil.example/" : nil)])
            #expect(Self.stop(server.run(&session, session.start(.user))) == error)
            #expect(!session.autoSignInBlocked && !session.tokensChanged && server.sent.count == 1)
        }
        let same = "https://aplikace.skolaonline.cz/solapi/api/v1/user"
        var session = SkolaOnlineSession(tokens: Self.old, savedLogin: nil, autoSignIn: .allowed)
        var loop = Server(answers: [Self.http(302, location: same), Self.http(302, location: same), Self.http(302, location: same)])
        #expect(Self.stop(loop.run(&session, session.start(.user))) == .moved && loop.sent.count == 3)
        var once = SkolaOnlineSession(tokens: Self.old, savedLogin: nil, autoSignIn: .allowed)
        var followed = Server(answers: [Self.http(302, location: same), Self.http(200, Data("{}".utf8))])
        #expect(Self.isAnswer(followed.run(&once, once.start(.user))))
        // A reply without a request the session sent is refused.
        var idle = SkolaOnlineSession(tokens: Self.old, savedLogin: nil, autoSignIn: .allowed)
        #expect(Self.stop(idle.next(.http(status: 200, location: nil, body: Data()))) == .unreadable)
        // A stored pupil ID that is not an ID stops before anything is sent.
        var bad = SkolaOnlineSession(tokens: Self.old, savedLogin: nil, autoSignIn: .allowed)
        #expect(Self.stop(bad.start(.timetable(pupilID: "1&x=2", range: SkolaOnlineRequestTests.range))) == .wrongPupil)
    }

    /// The app is killed while the automatic sign-in is on the way: the attempt was stored before the request went out, no
    /// outcome was. The next session counts it as blocked and sends no password; only the user's own sign-in allows it again.
    @Test func aKilledAttemptIsNeverRepeated() {
        var session = SkolaOnlineSession(tokens: nil, savedLogin: Self.login, autoSignIn: .allowed)
        guard case .recordAttemptThenSend(let request) = session.start(.user) else { Issue.record("no attempt to record"); return }
        #expect(request.kind == .signIn && session.autoSignIn == .attempting)
        let stored = session.autoSignIn // written to the connection file, then the process dies: no reply, no outcome
        var next = SkolaOnlineSession(tokens: nil, savedLogin: Self.login, autoSignIn: stored)
        #expect(next.autoSignIn == .blocked && Self.request(next.start(.user)) == nil)
        var refreshing = SkolaOnlineSession(tokens: Self.old, savedLogin: Self.login, autoSignIn: stored)
        var server = Server(answers: [Self.http(401), Self.http(400, Self.invalidGrant)])
        #expect(Self.stop(server.run(&refreshing, refreshing.start(.user))) == .signInAgain && !server.sent.contains("signIn"))
        var byHand = Server(answers: [Self.http(200, Self.tokens("A-4", "R-4")), Self.http(200, Data("{}".utf8))])
        #expect(Self.isAnswer(byHand.run(&next, next.signIn(Self.login, then: .user))) && next.autoSignIn == .allowed)
        // A stored attempt that did finish well: `.allowed` is what the app stores then.
        var fine = SkolaOnlineSession(tokens: nil, savedLogin: Self.login, autoSignIn: .allowed)
        var ok = Server(answers: [Self.http(200, Self.tokens("A-5")), Self.http(200, Data("{}".utf8))])
        #expect(Self.isAnswer(ok.run(&fine, fine.start(.user))) && fine.autoSignIn == .allowed)
    }

    /// Property-style: random server stories (timeouts, refusals, the app refused, 403, 429, pages, redirects), starting with a
    /// user read, a timetable read or the user's own sign-in. Per story: at most 1 automatic sign-in, 1 refresh, 8 requests;
    /// none while blocked; blocked after a failed automatic sign-in; `tokensChanged` exactly when a token answer was accepted;
    /// `passwordRefused` only for `invalid_grant` on the automatic password grant.
    @Test func randomStoriesNeverLoop() {
        var generator = TestRNG(seed: 11)
        let accepted = SkolaOnlineSession.Reply.http(status: 200, location: nil, body: Self.tokens("A-R", "R-R"))
        let refused = SkolaOnlineSession.Reply.http(status: 400, location: nil, body: Self.invalidGrant)
        let replies: [SkolaOnlineSession.Reply] = [
            .noAnswer, .http(status: 200, location: nil, body: Data("{}".utf8)), accepted, .http(status: 401, location: nil, body: Data()), refused,
            .http(status: 401, location: nil, body: Data(#"{"error":"invalid_client"}"#.utf8)), .http(status: 403, location: nil, body: Data()),
            .http(status: 429, location: nil, body: Data()), .http(status: 500, location: nil, body: Data()),
            .http(status: 302, location: "https://aplikace.skolaonline.cz/solapi/api/v1/user", body: Data()),
            .http(status: 200, location: nil, body: Data("<html><body>Přihlášení</body></html>".utf8)),
        ]
        for round in 0..<1_000 {
            let start = [SkolaOnlineSession.AutoSignIn.allowed, .attempting, .blocked][round % 3]
            var session = SkolaOnlineSession(tokens: round % 2 == 0 ? Self.old : nil, savedLogin: Self.login, autoSignIn: start)
            var step: SkolaOnlineSession.Step
            switch round % 5 {
            case 0: step = session.signIn(Self.login, then: .user)
            case 1, 2: step = session.start(Self.timetable)
            default: step = session.start(.user)
            }
            var automatic = 0, refreshes = 0, requests = 0, anyAccepted = false, automaticFailed = false, automaticRefused = false
            while let request = Self.request(step), requests < 20 {
                requests += 1
                let isAutomatic: Bool
                if case .recordAttemptThenSend = step { isAutomatic = true; automatic += 1 } else { isAutomatic = false }
                if request.kind == .refresh { refreshes += 1 }
                let reply = replies.randomElement(using: &generator)!
                if request.kind == .signIn || request.kind == .refresh, case .http(200, _, let body) = reply, body == Self.tokens("A-R", "R-R") {
                    anyAccepted = true
                } else if isAutomatic {
                    automaticFailed = true
                    if case .http(400, _, let body) = reply, body == Self.invalidGrant { automaticRefused = true }
                }
                step = session.next(reply)
            }
            let story = "round \(round)"
            #expect(requests <= 8 && automatic <= (start == .allowed ? 1 : 0) && refreshes <= 1, "\(story)")
            #expect(session.tokensChanged == anyAccepted && session.passwordRefused == automaticRefused, "\(story)")
            if automaticFailed { #expect(session.autoSignIn == .blocked, "\(story)") }
            #expect(session.autoSignIn != .attempting, "\(story)") // every story ends with an outcome to store
        }
    }
}

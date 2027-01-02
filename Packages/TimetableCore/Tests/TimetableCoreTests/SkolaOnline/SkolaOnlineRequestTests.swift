import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC_SKOLAONLINE §2, §5: the only requests the core makes, where the password and the tokens go, redirects, and a
/// canary password that must never show up anywhere but the token request's body.
@Suite("Škola OnLine requests")
struct SkolaOnlineRequestTests {
    static let canary = "Kanárek-🐤 Heslo+50%&grant_type=x\n42"
    static let access = EduPageSecret("ACCESS.tok-1")
    static let range = LocalDateRange(start: Fixture.date("2027-03-17"), end: Fixture.date("2027-04-20"))
    static let timetableRead = SkolaOnlineSession.Read.timetable(pupilID: "P1", range: range)

    static func form(_ request: SkolaOnlineRequest) -> [String: String] {
        var fields: [String: String] = [:]
        for pair in String(decoding: request.body ?? Data(), as: UTF8.self).split(separator: "&") {
            let parts = pair.split(separator: "=", maxSplits: 1).map { String($0).removingPercentEncoding ?? "" }
            fields[parts[0]] = parts.count > 1 ? parts[1] : ""
        }
        return fields
    }

    @Test func tokenRequestsCarryThePasswordOnlyInTheirBody() throws {
        let signIn = SkolaOnlineRequest.signIn(name: "zak.vymysleny", password: EduPageSecret(Self.canary))
        #expect(signIn.method == .post && signIn.url.absoluteString == "https://aplikace.skolaonline.cz/solapi/api/connect/token")
        #expect(signIn.headers == ["Accept": "application/json", "Content-Type": "application/x-www-form-urlencoded"])
        #expect(Self.form(signIn) == ["grant_type": "password", "username": "zak.vymysleny", "password": Self.canary, "client_id": "test_client",
                                      "scope": "openid offline_access profile sol_api"])
        #expect(signIn.kind == .signIn && signIn.maxBytes == 256 * 1024)
        let refresh = SkolaOnlineRequest.refresh(EduPageSecret("REFRESH-1"))
        #expect(refresh.url == signIn.url && Self.form(refresh) == ["grant_type": "refresh_token", "refresh_token": "REFRESH-1", "client_id": "test_client"])
        #expect(refresh.kind == .refresh)
        // The password escapes cleanly: no field of its own, never in the address.
        #expect(Self.form(signIn).count == 5 && !signIn.url.absoluteString.contains("Kan"))
    }

    @Test func dataRequestsGoOnlyToTheFixedHostWithABearerToken() throws {
        let user = SkolaOnlineRequest.user(accessToken: Self.access)
        #expect(user.url.absoluteString == "https://aplikace.skolaonline.cz/solapi/api/v1/user" && user.method == .get && user.body == nil)
        #expect(user.headers == ["Accept": "application/json", "Authorization": "Bearer ACCESS.tok-1"])
        let timetable = try SkolaOnlineRequest.timetable(accessToken: Self.access, pupilID: "OS-4A-17", range: Self.range)
        #expect(timetable.url.absoluteString
            == "https://aplikace.skolaonline.cz/solapi/api/v1/timeTable?StudentId=OS-4A-17&DateFrom=2027-03-17T00%3A00%3A00&DateTo=2027-04-20T23%3A59%3A59")
        #expect(timetable.kind == .timetable(pupilID: "OS-4A-17", range: Self.range) && timetable.maxBytes == 4 * 1024 * 1024)
        // No cookie, no device or app identifier: only these two headers.
        for request in [user, timetable, SkolaOnlineRequest.signIn(name: "a", password: EduPageSecret("b")), .refresh(EduPageSecret("c"))] {
            #expect(SkolaOnline.owns(request.url) && request.url.host == "aplikace.skolaonline.cz" && request.url.port == nil)
            #expect(Set(request.headers.keys).isSubset(of: ["Accept", "Authorization", "Content-Type"]))
        }
        // No pupil ID from an answer or a stored selection can change the path, add a parameter or leave the host.
        for bad in ["", "OS 17", "17&StudentId=1", "17#", "../user", "17/../../x", "%2e%2e", "17?x=1", "a\nHost: evil.example", "ž17",
                    "@evil.example", String(repeating: "1", count: 101)] {
            #expect(throws: SkolaOnlineError.wrongPupil, "\(bad)") { try SkolaOnlineRequest.timetable(accessToken: Self.access, pupilID: bad, range: Self.range) }
        }
        #expect(SkolaOnlineRequest.isID("OS-4A-17") && SkolaOnlineRequest.isID("3fa85f64-5717-4562-b3fc-2c963f66afa6") && SkolaOnlineRequest.isID("a.b_c~1"))
    }

    @Test func rangesAreFiveWeeksAtMost() throws {
        let today = Fixture.date("2027-03-24")
        let range = SkolaOnlineRequest.defaultRange(today: today)
        #expect(range == Self.range && range.start.days(to: range.end) + 1 == 35)
        let long = try SkolaOnlineRequest.timetable(accessToken: Self.access, pupilID: "P1", range: LocalDateRange(start: today, end: today.adding(days: 300)))
        #expect(long.kind == .timetable(pupilID: "P1", range: LocalDateRange(start: today, end: today.adding(days: 34))))
        let winter = try SkolaOnlineRequest.timetable(accessToken: Self.access, pupilID: "P1", range: .init(start: Fixture.date("2027-12-27"), end: Fixture.date("2028-01-05")))
        #expect(winter.url.query == "StudentId=P1&DateFrom=2027-12-27T00%3A00%3A00&DateTo=2028-01-05T23%3A59%3A59")
    }

    @Test func theSchoolsDayIsPragues() {
        #expect(SkolaOnline.timeZone.identifier == "Europe/Prague")
        // Winter (UTC+1): 22:59 UTC is still Saturday 27 March; summer (UTC+2) from Sunday 28 March: 21:59 / 22:00 UTC.
        #expect(SkolaOnline.today(at: Fixture.utc("2027-03-27", "22:59")) == Fixture.date("2027-03-27"))
        #expect(SkolaOnline.today(at: Fixture.utc("2027-03-27", "23:00")) == Fixture.date("2027-03-28"))
        #expect(SkolaOnline.today(at: Fixture.utc("2027-03-29", "21:59")) == Fixture.date("2027-03-29"))
        #expect(SkolaOnline.today(at: Fixture.utc("2027-03-29", "22:00")) == Fixture.date("2027-03-30"))
        #expect(SkolaOnline.today(at: Fixture.utc("2027-10-31", "22:59")) == Fixture.date("2027-10-31"))
        #expect(SkolaOnline.today(at: Fixture.utc("2027-10-31", "23:00")) == Fixture.date("2027-11-01"))
    }

    @Test func outcomes() throws {
        let data = try SkolaOnlineRequest.timetable(accessToken: Self.access, pupilID: "P1", range: Self.range)
        let token = SkolaOnlineRequest.signIn(name: "a", password: EduPageSecret("b"))
        #expect(data.outcome(status: 200, location: nil) == .answer && token.outcome(status: 200, location: nil) == .answer)
        // OAuth errors come as 400/401 with a body that says why; on a data request 401 is "refresh, then sign in".
        #expect(token.outcome(status: 400, location: nil) == .answer && token.outcome(status: 401, location: nil) == .answer)
        #expect(data.outcome(status: 401, location: nil) == .unauthorized && data.outcome(status: 400, location: nil) == .failure(.unreadable))
        #expect(data.outcome(status: 403, location: nil) == .failure(.forbidden) && data.outcome(status: 404, location: nil) == .failure(.notFound))
        for status in [408, 429, 500, 502, 503] { #expect(data.outcome(status: status, location: nil) == .failure(.unreachable)) }
        #expect(data.outcome(status: 200, location: nil, length: data.maxBytes + 1) == .failure(.tooLarge))
        #expect(token.outcome(status: 200, location: nil, length: token.maxBytes + 1) == .failure(.tooLarge))
        #expect(data.outcome(status: 413, location: nil) == .failure(.tooLarge) && data.outcome(status: 418, location: nil) == .failure(.unreadable))
    }

    /// A redirect is followed only to the very same address on the fixed host; never for a token request (its body would go
    /// along); never to http, another host, a port, another path or other parameters.
    @Test func redirectsNeverLeaveTheRequest() throws {
        let data = try SkolaOnlineRequest.timetable(accessToken: Self.access, pupilID: "P1", range: Self.range)
        let same = "https://aplikace.skolaonline.cz/solapi/api/v1/timeTable?DateTo=2027-04-20T23:59:59&StudentId=P1&DateFrom=2027-03-17T00:00:00"
        let target = try #require(URL(string: same))
        #expect(data.outcome(status: 302, location: same) == .redirect(target))
        let followed = try #require(data.following(target))
        #expect(followed.headers == data.headers && followed.kind == data.kind && followed.method == .get)
        for bad in ["http://aplikace.skolaonline.cz/solapi/api/v1/timeTable?StudentId=P1", "https://evil.example/solapi/api/v1/timeTable",
                    "https://aplikace.skolaonline.cz:8443/solapi/api/v1/timeTable", "https://aplikace.skolaonline.cz/solapi/api/v1/user",
                    "https://aplikace.skolaonline.cz/solapi/api/v1/timeTable?StudentId=P2&DateFrom=2027-03-17T00:00:00&DateTo=2027-04-20T23:59:59",
                    "https://aplikace.skolaonline.cz/login", "https://user:pw@aplikace.skolaonline.cz/solapi/api/v1/timeTable",
                    "//evil.example/x", "/solapi/%2e%2e/api/v1/timeTable"] {
            #expect(data.outcome(status: 302, location: bad) == .failure(.moved), "\(bad)")
            #expect(data.following(URL(string: bad, relativeTo: data.url)!.absoluteURL) == nil, "\(bad)")
        }
        #expect(data.outcome(status: 301, location: nil) == .failure(.moved))
        let token = SkolaOnlineRequest.signIn(name: "a", password: EduPageSecret("b"))
        #expect(token.outcome(status: 307, location: token.url.absoluteString) == .failure(.moved) && token.following(token.url) == nil)
    }

    /// The canary password and the tokens are only in the token body and the `Authorization` header: never in an address, a
    /// description, a mirror, a dump, an error or anything the core can encode.
    @Test func theCanaryPasswordAppearsNowhereElse() throws {
        let password = EduPageSecret(Self.canary)
        let login = SkolaOnlineLogin(name: "zak.vymysleny", password: password)
        let tokens = SkolaOnlineTokens(access: EduPageSecret("CANARY-ACCESS"), refresh: EduPageSecret("CANARY-REFRESH"), expiresIn: 3600)
        let signIn = SkolaOnlineRequest.signIn(name: login.name, password: login.password)
        var session = SkolaOnlineSession(tokens: tokens, savedLogin: login, autoSignIn: .allowed)
        _ = session.start(Self.timetableRead)
        let refresh = session.next(.http(status: 401, location: nil, body: Data()))
        let refused = session.next(.http(status: 400, location: nil, body: SkolaOnlineSessionTests.invalidGrant))
        let reply = SkolaOnlineSession.Reply.http(status: 200, location: nil, body: SkolaOnlineSessionTests.tokens("CANARY-ACCESS-2", "CANARY-REFRESH-2"))
        let signedIn = session.next(reply)
        let body = try SkolaOnlineDecodeTests.fixture("timetable.json")
        let answer = session.next(.http(status: 200, location: nil, body: body))
        guard case .answer(let tied) = answer else { Issue.record("no answer"); return }
        let sync = try SkolaOnlineTimetable.plan(stored: nil, answer: tied, selection: .init(pupilID: "P1", className: "4.A"), now: Fixture.utc("2027-03-24", "10:00"),
                                                 database: SchoolSyncPlannerTests.empty, timetableID: SchoolSyncPlanner.timetableID(source: "skolaonline", scope: "x"))
        let data = try SkolaOnlineRequest.timetable(accessToken: tokens.access, pupilID: "P1", range: Self.range)
        var texts: [String] = []
        for value in [password, login, tokens, signIn, data, session, refresh, refused, reply, signedIn, answer, tied, sync] as [Any] {
            var dumped = ""
            dump(value, to: &dumped)
            texts += [String(describing: value), String(reflecting: value), dumped, "\(value)"]
            texts += Mirror(reflecting: value).children.map { String(describing: $0.value) }
        }
        texts += [signIn.url.absoluteString, data.url.absoluteString, String(describing: signIn.headers)]
        texts += SkolaOnlineError.allCases.flatMap { [String(describing: $0), $0.l10nKey, $0.localizedDescription] }
        let selection = SkolaOnlineTimetable.Selection(pupilID: "P1", className: "4.A")
        texts.append(try Fixture.json(selection))
        texts.append(try Fixture.json(SkolaOnlineTimetable.snapshot(selection, lessons: try SkolaOnlineDecodeTests.lessons(), range: Self.range,
                                                                     today: Fixture.date("2027-03-24")).0))
        for text in texts {
            for secret in ["Kanárek", "🐤", "Kan%C3%A1rek", "Heslo", "50%", "CANARY", "zak.vymysleny"] { #expect(!text.contains(secret), "\(secret) in \(text.prefix(80))") }
        }
        // Where they belong: the body of the token request and the header of a data request.
        #expect(String(decoding: signIn.body!, as: UTF8.self).contains("Kan%C3%A1rek") && data.headers["Authorization"] == "Bearer CANARY-ACCESS")
        #expect(String(decoding: SkolaOnlineRequest.refresh(tokens.refresh!).body!, as: UTF8.self).contains("CANARY-REFRESH"))
    }
}

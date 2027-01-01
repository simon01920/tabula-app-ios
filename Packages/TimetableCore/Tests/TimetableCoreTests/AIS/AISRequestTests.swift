import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC_AIS.md §1–3: the university list, the fixed read-only list, sessions, dead-session answers and pacing.
@Suite("AIS requests")
struct AISRequestTests {
    static let upjs = AISUniversity.named("upjs")!
    static let stuba = AISUniversity.named("stuba")!
    static let session = AiS2Session(cookie: "ABC123.node1", aisAuth: "tok-1")

    static func refusal<T>(_ run: () throws -> T) -> [String]? {
        do {
            _ = try run()
            return nil
        } catch let error as AISError {
            if case .unexpectedAnswer(let fields) = error { return fields }
            return ["error: \(error)"]
        } catch {
            return ["error: \(error)"]
        }
    }

    @Test func universitiesHaveOneHostEachAndTheirProductsSignInPage() {
        let all = AISUniversity.all
        #expect(Set(all.map(\.id)).count == all.count)
        #expect(Set(all.map(\.host)).count == all.count)
        #expect(all.filter { $0.product == .ais2 }.count == 13)
        #expect(all.filter { $0.product == .uis }.map(\.id) == ["stuba", "uniag", "tuzvo", "paneurouni"])
        for university in all {
            #expect(university.host.hasPrefix(university.product == .ais2 ? "ais2." : "is."))
            #expect(university.signInURL.scheme == "https" && university.signInURL.host == university.host)
        }
        #expect(AISUniversity.named("uniba")?.signInHosts == ["idp.uniba.sk"])
        #expect(AISUniversity.all.filter { !$0.isConfirmed }.map(\.id) == ["tnuni", "ku", "vsmu"])
        #expect(AISProduct.ais2.sessionCookie == "JSESSIONID" && AISProduct.uis.sessionCookie == "UISAuth")
        #expect(Self.upjs.scope(person: "123").hasPrefix("ais2.upjs.sk|person:") && !Self.upjs.scope(person: "123").contains("123"))
        #expect(Self.upjs.scope(person: "123").count == "ais2.upjs.sk|person:".count + 16 && Self.upjs.scope(person: "124") != Self.upjs.scope(person: "123"))
    }

    @Test func ais2ReadsCarryTheCookieTheTokenAndSlovakLanguage() throws {
        let studies = try AiS2.studiesRequest(Self.upjs, session: Self.session)
        #expect(studies.url.absoluteString == "https://ais2.upjs.sk/ais/rest/portal/student-predmety/studia?lng=SK")
        #expect(studies.method == .get && studies.kind == .studies)
        #expect(studies.headers == ["Cookie": "JSESSIONID=ABC123.node1", "AISAuth": "tok-1", "Accept": "application/json"])
        #expect(try AiS2.timetableRequest(Self.upjs, session: Self.session).url.path == "/ais/rest/apps/rozvrh/data")
        #expect(try AiS2.gradesRequest(Self.upjs, sheet: "4711", session: Self.session).url.absoluteString
            == "https://ais2.upjs.sk/ais/rest/portal/student-predmety/znamky/4711?lng=SK")
        #expect(try AiS2.examsRequest(Self.upjs, sheet: "4711", session: Self.session).url.path == "/ais/rest/portal/student-predmety/skusky/4711/v2")
        #expect(try AiS2.termDatesRequest(Self.upjs, sheet: "4711", session: Self.session).kind == .termDates)
        let script = try AiS2.mainScriptRequest(Self.upjs)
        #expect(script.url.absoluteString == "https://ais2.upjs.sk/ais/apps/student/sk/main.js" && script.headers.isEmpty)
        let token = try AiS2.accessTokenRequest(Self.upjs, header: AiS2TokenHeader(name: "1lWgbIBjRKNgrgH", value: "2llVM1Fl3M"), cookie: "ABC")
        #expect(token.method == .post && token.headers == ["Cookie": "JSESSIONID=ABC", "1lWgbIBjRKNgrgH": "2llVM1Fl3M"])
    }

    @Test func uisReadsUseSemicolonsAndTheDateRange() throws {
        let weekly = try UIS.timetableRequest(Self.stuba, student: "91984", cookie: "u1")
        #expect(weekly.url.absoluteString == "https://is.stuba.sk/auth/katalog/rozvrhy_view.pl?rozvrh_student=91984;zobraz=1;format=json;lang=sk")
        #expect(weekly.headers == ["Cookie": "UISAuth=u1"])
        let range = LocalDateRange(start: Fixture.date("2026-12-07"), end: Fixture.date("2026-12-20"))
        let dated = try UIS.datedTimetableRequest(Self.stuba, student: "91984", range: range, cookie: "u1")
        #expect(dated.url.query == "rozvrh_student=91984;zobraz=1;format=json;typ_vypisu=konani;konani_od=7.12.2026;konani_do=20.12.2026;lang=sk")
        #expect(dated.kind == .datedTimetable)
        #expect(try UIS.homeRequest(Self.stuba, cookie: "u1").url.absoluteString == "https://is.stuba.sk/auth/?lang=sk")
        let year = LocalDateRange(start: Fixture.date("2026-09-01"), end: Fixture.date("2027-09-02"))  // 367 days
        #expect(throws: AISError.notAllowed) { try UIS.datedTimetableRequest(Self.stuba, student: "91984", range: year, cookie: "u1") }
        #expect(throws: AISError.notAllowed) { try UIS.timetableRequest(Self.stuba, student: "91984;smazat=1", cookie: "u1") }
        #expect(throws: AISError.notAllowed) { try UIS.timetableRequest(Self.upjs, student: "1", cookie: "u1") }
        #expect(throws: AISError.notAllowed) { try AiS2.studiesRequest(Self.stuba, session: Self.session) }
    }

    @Test func hostileIDsAndCookieValuesAreRefusedBeforeARequestExists() {
        for sheet in ["../../rozvrh-odhlasit/9", "1/../2", "1;x", "a b", "", "%2e%2e", String(repeating: "1", count: 41), "1?lng=EN"] {
            #expect(throws: AISError.notAllowed) { try AiS2.gradesRequest(Self.upjs, sheet: sheet, session: Self.session) }
        }
        for cookie in ["a;b", "a\r\nX-Evil: 1", "a b", "", "a\"b", "a,b"] {
            #expect(throws: AISError.notAllowed) { try AiS2.studiesRequest(Self.upjs, session: AiS2Session(cookie: cookie, aisAuth: "t")) }
            #expect(throws: AISError.notAllowed) { try UIS.homeRequest(Self.stuba, cookie: cookie) }
        }
        #expect(throws: AISError.notAllowed) { try AiS2.studiesRequest(Self.upjs, session: AiS2Session(cookie: "a", aisAuth: "t\r\nX: 1")) }
        #expect(throws: AISError.notAllowed) {
            try AiS2.accessTokenRequest(Self.upjs, header: AiS2TokenHeader(name: "X Bad", value: "v"), cookie: "a")
        }
    }

    @Test func theAllowListRefusesEveryOtherAddress() throws {
        func kind(_ method: AISRequest.Method, _ address: String, _ university: AISUniversity = AISRequestTests.upjs) -> AISRequest.Kind? {
            try? AISAllowList.check(method, URL(string: address)!, university: university)
        }
        let base = "https://ais2.upjs.sk/ais/rest/portal/student-predmety/"
        #expect(kind(.get, base + "znamky/12?lng=SK") == .grades)
        // Other hosts, schemes, ports, users, fragments, encodings and paths.
        for address in ["https://ais2.uniba.sk/ais/rest/portal/student-predmety/znamky/12?lng=SK", "http://ais2.upjs.sk/ais/rest/apps/rozvrh/data?lng=SK",
                        "https://ais2.upjs.sk:8443/ais/rest/apps/rozvrh/data?lng=SK", "https://x@ais2.upjs.sk/ais/rest/apps/rozvrh/data?lng=SK",
                        "https://ais2.upjs.sk/ais/rest/apps/rozvrh/data?lng=SK#x", base + "znamky/..%2F..%2Frozvrh-odhlasit%2F9?lng=SK",
                        base + "znamky/12/../../rozvrh-odhlasit/9?lng=SK", base + "znamky/12?lng=SK&x=1", base + "znamky/12?lng=EN",
                        base + "znamky/12", base + "znamky/?lng=SK", base + "termin/1/student/2?lng=SK", base + "skusky/12?lng=SK",
                        "https://ais2.upjs.sk/ais/rest/portal/slavnosti/odhlasit?lng=SK", "https://ais2.upjs.sk/ais/rest/apps/check-session/check-light",
                        "https://ais2.upjs.sk/ais/login.do", "https://ais2.upjs.sk.evil.example/ais/rest/apps/rozvrh/data?lng=SK"] {
            #expect(kind(.get, address) == nil, "\(address)")
        }
        // Methods: reads are GET only, the token hand-over POST only.
        #expect(kind(.post, "https://ais2.upjs.sk/ais/rest/apps/rozvrh/data?lng=SK") == nil)
        #expect(kind(.get, "https://ais2.upjs.sk/ais/rest/apps/get-access-token") == nil)
        #expect(kind(.post, "https://ais2.upjs.sk/ais/rest/apps/get-access-token") == .accessToken)
        // UIS: one script, its parameters exactly, nothing that writes (mail, sign-out, exam registration).
        let uis = "https://is.stuba.sk/auth/katalog/rozvrhy_view.pl?"
        #expect(kind(.get, uis + "rozvrh_student=1;zobraz=1;format=json;lang=sk", Self.stuba) == .timetable)
        #expect(kind(.get, "https://is.stuba.sk/auth/", Self.stuba) == .home)
        for address in [uis + "rozvrh_student=1;zobraz=1;format=html;lang=sk", uis + "rozvrh_student=1;zobraz=1;format=json;lang=sk;smazat=1",
                        uis + "rozvrh_student=1;rozvrh_student=2;zobraz=1;format=json", uis + "rozvrh_student=x;zobraz=1;format=json;lang=sk",
                        uis + "rozvrh_student=1;zobraz=1;format=json;typ_vypisu=konani;konani_od=1.1.2027;lang=sk",
                        uis + "rozvrh_student=1;zobraz=1;format=json;typ_vypisu=souhrn;konani_od=1.1.2027;konani_do=2.1.2027;lang=sk",
                        "https://is.stuba.sk/auth/posta/slozka.pl?fid=1", "https://is.stuba.sk/system/logout.pl",
                        "https://is.stuba.sk/auth/student/terminy_prihlaseni.pl?prihlasit_ihned=1", "https://is.stuba.sk/auth/?lang=sk;logout=1"] {
            #expect(kind(.get, address, Self.stuba) == nil, "\(address)")
        }
    }

    @Test func theTokenHeaderIsReadFromMainScript() throws {
        // votr's test fragment, and the shape of a minified bundle.
        #expect(try AiS2.tokenHeader(inMainScript: #"x retrieveAccessToken() { setRequestHeader("foo", "bar"); } y"#)
            == AiS2TokenHeader(name: "foo", value: "bar"))
        let minified = #"a(){return 1}retrieveAccessToken(){const e=new XMLHttpRequest;e.open("POST",this.u+"/ais/rest/apps/get-access-token",!1),"#
            + #"e.setRequestHeader("1lWgbIBjRKNgrgH","2llVM1Fl3M"),e.send()}b(){}"#
        #expect(try AiS2.tokenHeader(inMainScript: minified) == AiS2TokenHeader(name: "1lWgbIBjRKNgrgH", value: "2llVM1Fl3M"))
        // A later definition is found when the first has no header; a brace in between ends the search like votr's [^{}]*.
        #expect(try AiS2.tokenHeader(inMainScript: #"retrieveAccessToken(){x()}retrieveAccessToken(){setRequestHeader("a","b")}"#).name == "a")
        for script in ["", "retrieveAccessToken(){if(x){setRequestHeader(\"a\",\"b\")}}", #"retrieveAccessToken(){setRequestHeader("Cookie","x")}"#,
                       #"retrieveAccessToken(){setRequestHeader("a b","x")}"#, #"retrieveAccessToken(){setRequestHeader("a\"b","x")}"#,
                       "retrieveAccessToken(){setRequestHeader(\"a\",\"x\ny\")}", #"retrieveAccessToken(){setRequestHeader("a",v)}"#,
                       "retrieveAccessToken(){setRequestHeader(\"a\",\"b\""] {
            #expect(Self.refusal { try AiS2.tokenHeader(inMainScript: script) } == ["main.js"], "\(script)")
        }
    }

    @Test func theTokenAnswerStartsTheSessionAndAnyAnswerMayRenewIt() throws {
        let ok = AISAnswer(status: 200, headers: ["aisauth": "T-1"])
        #expect(try AiS2.session(fromTokenAnswer: ok, cookie: "C") == AiS2Session(cookie: "C", aisAuth: "T-1"))
        #expect(throws: AISError.sessionExpired) { try AiS2.session(fromTokenAnswer: AISAnswer(status: 401), cookie: "C") }
        #expect(Self.refusal { try AiS2.session(fromTokenAnswer: AISAnswer(status: 200), cookie: "C") } == ["AISAuth"])
        let session = AiS2Session(cookie: "C", aisAuth: "T-1")
        #expect(session.updated(by: AISAnswer(status: 200, headers: ["AISAuth": "T-2"])).aisAuth == "T-2")
        #expect(session.updated(by: AISAnswer(status: 200, headers: ["AISAuth": "bad\r\nX: 1"])).aisAuth == "T-1")
        #expect(session.updated(by: AISAnswer(status: 200, headers: ["AISAuth": ""])).aisAuth == "T-1")
    }

    @Test func deadSessionsAndUnavailableSystemsAreTold() {
        let json = Data("[]".utf8)
        let cases: [(AISAnswer, AISError)] = [
            (AISAnswer(status: 401, body: json), .sessionExpired),
            (AISAnswer(status: 403), .sessionExpired),
            (AISAnswer(status: 302, headers: ["Location": "https://idp.uniba.sk/idp/profile/SAML2/Redirect/SSO"]), .sessionExpired),
            (AISAnswer(status: 302, headers: ["location": "/ais/login.do"]), .sessionExpired),
            (AISAnswer(status: 302, headers: ["Location": "https://is.stuba.sk/system/login.pl?destination=/auth/"]), .sessionExpired),
            (AISAnswer(status: 302, headers: ["Location": "https://example.com/"]), .unexpectedAnswer(fields: ["Location"])),
            (AISAnswer(status: 503, body: Data("Prestávka".utf8)), .unavailable),
            (AISAnswer(status: 429), .unavailable),
            (AISAnswer(status: 404), .unexpectedAnswer(fields: ["(status)"])),
            (AISAnswer(status: 200, body: Data("<html><form action=\"/ais/login.do\">".utf8)), .sessionExpired),
            (AISAnswer(status: 200, body: Data("<html><form><input name=\"SAMLRequest\">".utf8)), .sessionExpired),
            (AISAnswer(status: 200, body: Data("<html>Údržba</html>".utf8)), .unexpectedAnswer(fields: ["(page)"])),
            (AISAnswer(status: 200, body: Data("{\"data\":[".utf8)), .unexpectedAnswer(fields: ["(json)"])),
        ]
        for (answer, error) in cases {
            #expect(throws: error) { try AiS2.decodeStudies(answer) }
        }
        #expect(throws: AISError.sessionExpired) {
            try UIS.checkSignedIn(AISAnswer(status: 200, body: Data("<form method=post action=\"/system/login.pl\"><input name=\"credential_1\">".utf8)))
        }
        #expect(throws: Never.self) { try UIS.checkSignedIn(AISAnswer(status: 200, body: Data("<a href=\"/system/logout.pl\">Odhlásiť</a>".utf8))) }
    }

    @Test func pacingAllowsFortyAMinuteOneAtATimeAndTheTimetableEveryFifteenMinutes() {
        var pacing = AISPacing()
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        #expect(pacing.nextAllowed(.timetable, now: start) == start)
        pacing.didStart(.timetable, at: start)
        #expect(pacing.nextAllowed(.grades, now: start) == nil)
        pacing.didFinish()
        #expect(pacing.nextAllowed(.grades, now: start) == start.addingTimeInterval(0.35))
        #expect(pacing.nextAllowed(.datedTimetable, now: start.addingTimeInterval(1)) == start.addingTimeInterval(1))
        #expect(pacing.nextAllowed(.timetable, now: start.addingTimeInterval(60)) == start.addingTimeInterval(900))
        var now = start.addingTimeInterval(1)
        for _ in 0..<39 {
            pacing.didStart(.grades, at: now)
            pacing.didFinish()
            now = now.addingTimeInterval(0.5)
        }
        // 40 in the last minute: the 41st waits until the oldest is a minute old.
        #expect(pacing.sent.count == 40)
        #expect(pacing.nextAllowed(.grades, now: now) == start.addingTimeInterval(60))
        #expect(pacing.nextAllowed(.grades, now: start.addingTimeInterval(120)) == start.addingTimeInterval(120))
        pacing.didStart(.exams, at: start.addingTimeInterval(120))
        #expect(pacing.sent.count == 1)
    }
}

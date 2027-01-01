import Foundation
import Testing
import TimetableCore
@testable import TimetableUI

// Schools whose EduPage runs under their own domain: the EduPage name found from the school's website (EduPageSiteLookup).
// Only invented names (the repository is public).

private let today = LocalDate("2026-12-14")!

/// Records the requests of a lookup; answers by host and path.
private final class SiteWire: EduPageWire, @unchecked Sendable {
    private let lock = NSLock()
    private var log: [EduPageWireRequest] = []
    private let respond: @Sendable (String, String) throws -> EduPageAnswer

    init(_ respond: @escaping @Sendable (_ host: String, _ path: String) throws -> EduPageAnswer) { self.respond = respond }

    var requests: [EduPageWireRequest] { lock.withLock { log } }

    func send(_ request: EduPageWireRequest, maxBytes: Int) async throws -> EduPageAnswer {
        lock.withLock { log.append(request) }
        let parts = URLComponents(url: request.url, resolvingAgainstBaseURL: false)
        return try respond(request.url.host ?? "", parts?.percentEncodedPath ?? "")
    }
}

private func page(_ html: String) -> EduPageAnswer { EduPageAnswer(status: 200, body: Data(html.utf8)) }

@Suite("EduPage name from a school's website")
struct EduPageSiteLookupTests {
    @Test func whatTheFieldAccepts() {
        #expect(EduPageSiteLookup.site("skolka.sk")?.host == "skolka.sk")
        #expect(EduPageSiteLookup.site(" https://www.Skolka.sk/rozvrh?x=1#a ")?.host == "www.skolka.sk")
        #expect(EduPageSiteLookup.site("gymnazium.mesto.edu.sk")?.host == "gymnazium.mesto.edu.sk")
        // EduPage names and addresses are not websites (they connect directly).
        #expect(EduPageSiteLookup.site("skolka") == nil && EduPageSiteLookup.site("skolka.edupage.org") == nil)
        // Never an IP address, a local name, a port, a user, another scheme or a non-ASCII host.
        for hostile in ["192.168.1.1", "10.0.0.1/x", "[::1]", "localhost", "printer.local", "nas.lan", "skolka.sk:8443", "user@skolka.sk",
                        "ftp://skolka.sk", "file:///etc/passwd", "škola.sk", "-bad.sk", "a..sk", "skolka.s", "skolka.123"] {
            #expect(EduPageSiteLookup.site(hostile) == nil, "\(hostile)")
        }
    }

    @Test func guessesFromTheHost() {
        func guesses(_ input: String) -> [String] { EduPageSiteLookup.guesses(EduPageSiteLookup.site(input)!) }
        #expect(guesses("www.spos-nove.sk") == ["spos-nove"])
        #expect(guesses("gymnazium.edu.sk") == ["gymnazium"])   // generic second levels are skipped
        #expect(guesses("zs.obec.sk") == ["obec", "zs"])          // at most two, closest to the top-level domain first
        #expect(guesses("www.edupage.example") == [])              // EduPage's own name is never a school
    }

    @Test func namesInAPage() {
        let html = #"""
        <a href="https://skolka.edupage.org/timetable/">Rozvrh</a> <a href="//SKOLKA.EduPage.org">again</a>
        <script src="https://static.edupage.org/x.js"></script><img src="https://cloud-7.edupage.org/y.png">
        <a href="https://www.edupage.org/">EduPage</a> <a href="https://login1.edupage.org">login</a>
        text x.y-z.edupage.org and druhaskola.edupage.org. ".edupage.org" -.edupage.org
        """#
        #expect(EduPageSiteLookup.names(inPage: Data(html.utf8)) == ["skolka", "y-z", "druhaskola"])
        // Hostile: 10 names at most, binary garbage, a huge page cut at 2 MB.
        let many = (0..<50).map { "n\($0).edupage.org " }.joined()
        #expect(EduPageSiteLookup.names(inPage: Data(many.utf8)).count == 10)
        #expect(EduPageSiteLookup.names(inPage: Data((0..<4096).map { UInt8($0 % 256) })).isEmpty)
        let huge = Data(count: EduPageSiteLookup.maxBytes) + Data("late.edupage.org".utf8)
        #expect(EduPageSiteLookup.names(inPage: huge).isEmpty)
    }

    /// The guess is confirmed by EduPage's own redirect to the school's site: one request, nothing else fetched.
    @Test func guessConfirmedByTheRedirect() async throws {
        let wire = SiteWire { host, path in
            host == "skolka.edupage.org" && path == "/" ? EduPageAnswer(status: 302, location: "https://www.skolka.sk/") : EduPageAnswer(status: 404)
        }
        let found = try await EduPageSiteLookup.find(EduPageSiteLookup.site("skolka.sk")!, wire: wire)
        #expect(found.map(\.subdomain) == ["skolka"] && wire.requests.count == 1)
        #expect(wire.requests.allSatisfy { $0.method == "GET" && $0.body == nil && $0.headers.isEmpty && $0.url.scheme == "https" })
    }

    /// No guess works: the home page names two schools; only those EduPage confirms are offered, or the only one.
    @Test func fromTheHomePage() async throws {
        let two = SiteWire { host, path in
            switch (host, path) {
            case ("www.skupina.sk", "/"): page(#"<a href="https://prva.edupage.org">1</a> <a href="https://druha.edupage.org">2</a> tretia.edupage.org"#)
            case ("prva.edupage.org", "/"), ("druha.edupage.org", "/"): EduPageAnswer(status: 302, location: "https://skupina.sk/")
            default: EduPageAnswer(status: 404)
            }
        }
        let found = try await EduPageSiteLookup.find(EduPageSiteLookup.site("www.skupina.sk")!, wire: two)
        #expect(found.map(\.subdomain) == ["prva", "druha"])
        let one = SiteWire { host, path in
            host == "www.jedna.sk" ? page(#"<a href="https://inemeno.edupage.org">Rozvrh</a>"#) : EduPageAnswer(status: 404)
        }
        #expect(try await EduPageSiteLookup.find(EduPageSiteLookup.site("www.jedna.sk")!, wire: one).map(\.subdomain) == ["inemeno"])
        let unconfirmed = SiteWire { host, _ in
            host == "www.dve.sk" ? page("a.edupage.org b.edupage.org") : EduPageAnswer(status: 404)
        }
        #expect(try await EduPageSiteLookup.find(EduPageSiteLookup.site("www.dve.sk")!, wire: unconfirmed).isEmpty)
    }

    /// Redirects of the school's site: https public hosts only, at most three; anything else reads as "no page".
    @Test func homePageRedirects() async throws {
        for location in ["http://www.skolka.sk/", "https://127.0.0.1/", "https://router.local/", "https://skolka.sk:8443/", "https://u@skolka.sk/"] {
            let wire = SiteWire { host, _ in
                host.hasSuffix(".edupage.org") ? EduPageAnswer(status: 404)
                    : (host == "www.skolka.sk" ? EduPageAnswer(status: 302, location: location) : page("evil.edupage.org"))
            }
            #expect(try await EduPageSiteLookup.find(EduPageSiteLookup.site("www.skolka.sk")!, wire: wire).isEmpty, "\(location)")
        }
        let loop = SiteWire { host, _ in host.hasSuffix(".edupage.org") ? EduPageAnswer(status: 404) : EduPageAnswer(status: 302, location: "/again") }
        #expect(try await EduPageSiteLookup.find(EduPageSiteLookup.site("www.skolka.sk")!, wire: loop).isEmpty)
        #expect(loop.requests.filter { !($0.url.host ?? "").hasSuffix(".edupage.org") }.count == 4)
        let offline = SiteWire { host, _ in
            if host.hasSuffix(".edupage.org") { return EduPageAnswer(status: 404) }
            throw URLError(.notConnectedToInternet)
        }
        await #expect(throws: EduPageError.unreachable) { try await EduPageSiteLookup.find(EduPageSiteLookup.site("www.skolka.sk")!, wire: offline) }
    }

    /// The whole connect flow with a school whose EduPage home page redirects to its own site: nothing of ours uses "/", so it
    /// works like any other; the password never goes to the website.
    @Test func connectingASchoolWithItsOwnWebsite() async throws {
        var steps = EduPageConnecting(wire: EduPageFixtureWire(mode: .ownSite, delay: .zero), pause: .zero)
        steps.flow.schoolInput = EduPageFixtureWire.ownSite
        try await steps.openSchool(today: today)
        #expect(steps.found?.map(\.subdomain) == [EduPageFixtureWire.school] && steps.flow.step == .school)
        try await steps.choose(steps.found![0], today: today)
        #expect(steps.flow.step == .chooseClass && steps.flow.school?.subdomain == EduPageFixtureWire.school && steps.found == nil)
        var two = EduPageConnecting(wire: EduPageFixtureWire(mode: .ownSiteTwo, delay: .zero), pause: .zero)
        two.flow.schoolInput = EduPageFixtureWire.groupSite
        try await two.openSchool(today: today)
        #expect(two.found?.map(\.subdomain) == [EduPageFixtureWire.school, "demo-college"])
        var none = EduPageConnecting(wire: EduPageFixtureWire(mode: .ownSiteNone, delay: .zero), pause: .zero)
        none.flow.schoolInput = EduPageFixtureWire.plainSite
        try await none.openSchool(today: today)
        #expect(none.found == [] && none.error == nil)
        // Sign-in with a website in the school field: first the name is confirmed; no login request yet.
        var signIn = EduPageConnecting(wire: EduPageFixtureWire(mode: .ownSite, delay: .zero), pause: .zero)
        signIn.flow.schoolInput = EduPageFixtureWire.ownSite
        try await signIn.signIn(name: "alex", password: EduPageSecret("CANARY-password-1"))
        #expect(signIn.found?.count == 1 && signIn.flow.step == .school && signIn.takeLogin() == nil)
    }

    /// A private school redirects /timetable/ to /login/ on its own host: followed (no session), and the list says sign-in.
    @Test func privateSchoolRedirectsToItsLoginPage() async throws {
        let privateList = #"{"r":{"current":{"allow":false},"regular":{"timetables":[]},"asklogin":true}}"#
        let wire = SiteWire { host, path in
            switch path {
            case "/timetable/": EduPageAnswer(status: 302, location: "https://\(host)/login/")
            case "/login/": page("<html>login</html>")
            case "/timetable/server/ttviewer.js": page(privateList)
            default: EduPageAnswer(status: 404)
            }
        }
        var steps = EduPageConnecting(wire: wire, pause: .zero)
        steps.flow.schoolInput = "skolka"
        try await steps.openSchool(today: today)
        #expect(steps.flow.step == .signInRequired && steps.error == nil)
        #expect(wire.requests.allSatisfy { $0.url.host == "skolka.edupage.org" } && !wire.requests.contains { $0.url.path == "/" })
    }
}

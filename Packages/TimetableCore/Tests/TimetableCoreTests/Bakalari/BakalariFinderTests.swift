import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC_BAKALARI §1–§2: school addresses, the request allow list, what an HTTP status means, the school finder and its
/// folded search. Fixtures in Tests/Fixtures/bakalari are invented in the shape of the public answers (no real school or person).
@Suite("Bakaláři finder and requests")
struct BakalariFinderTests {
    static func fixture(_ name: String) throws -> Data {
        try Data(contentsOf: RepositoryFile.url("Packages/TimetableCore/Tests/Fixtures/bakalari/\(name)"))
    }

    @Test func schoolAddresses() throws {
        let cases: [(String, String)] = [
            ("https://bakalari.gymnazium-vzorove.example/", "bakalari.gymnazium-vzorove.example/"),
            ("https://zs-vzorov.example:4443/bakaweb/", "zs-vzorov.example:4443/bakaweb/"),
            ("zs-vzorov.example:4443/bakaweb", "zs-vzorov.example:4443/bakaweb/"),
            ("  HTTPS://Skola.Example:443  ", "skola.example/"),
            // A copied page address keeps only the web app's folder.
            ("https://skola.example/bakaweb/Timetable/Public/Actual/Class/ZB?x=1#top", "skola.example/bakaweb/"),
            ("https://skola.example/login", "skola.example/"),
            ("https://skola.example/bakaweb/login/next/", "skola.example/bakaweb/"),
            ("https://skola.example/next/zmeny.aspx", "skola.example/"),
            ("https://185.12.34.56/bakaweb/", "185.12.34.56/bakaweb/"),
        ]
        for (input, key) in cases { #expect(try BakalariSchool(address: input).key == key, "\(input)") }
        #expect(throws: BakalariError.notSecure) { try BakalariSchool(address: "http://sos-vzorov.example/") }
        for bad in ["", "skola", "ftp://skola.example/", "https://user:pw@skola.example/", "https://localhost/", "https://x.localhost/",
                    "https://127.0.0.1/", "https://10.0.0.8/", "https://192.168.1.1/bakaweb/", "https://172.20.0.1/", "https://169.254.1.1/",
                    "https://[::1]/", "https://1.2.3/", "https://škola.example/", "https://skola.example:99999/", "https://skola.example/a b/",
                    "https://skola.example/../etc/", "https://skola.example/%2e%2e/", "https://-skola.example/", "https://skola..example/",
                    "javascript:alert(1)", String(repeating: "a", count: 400) + ".example", "https://0177.0.0.1/", "https://010.1.2.3/",
                    "https://skola.local/", "https://bakalari.lan/", "https://x.internal/", "https://router.home.arpa/",
                    "https://home.arpa/", "https://nas.localdomain/", "https://localhost.localdomain/",
                    // A port whose digits do not parse is not "no port"; punycode names are not supported (same on Darwin and Linux).
                    "https://skola.example:99999999999999999999/", "https://skola.example:4443999999999999999999/bakaweb/",
                    "https://xn--kola-9na.example/", "https://bakalari.xn--skola-abc.example/"] {
            #expect(throws: BakalariError.self, "\(bad)") { try BakalariSchool(address: bad) }
        }
        // Before every request and for redirects: https, exactly this host and port, inside the folder.
        let school = try BakalariSchool(address: "https://zs-vzorov.example:4443/bakaweb/")
        for good in ["https://zs-vzorov.example:4443/bakaweb/Timetable/Public", "https://ZS-VZOROV.example:4443/Bakaweb/x?y=1"] {
            #expect(school.owns(URL(string: good)!), "\(good)")
        }
        for bad in ["http://zs-vzorov.example:4443/bakaweb/", "https://zs-vzorov.example/bakaweb/", "https://zs-vzorov.example:4443/other/",
                    "https://zs-vzorov.example.evil.example:4443/bakaweb/", "https://u@zs-vzorov.example:4443/bakaweb/",
                    "https://zs-vzorov.example:4443/bakaweb/#x", "https://sluzby.bakalari.cz/api/v1/municipality",
                    "https://zs-vzorov.example:4443/bakaweb/../admin", "https://zs-vzorov.example:4443/bakaweb/%2E%2E/admin",
                    "https://zs-vzorov.example:4443/bakaweb/.%2e/admin", "https://zs-vzorov.example:4443/bakaweb/a%2Fb",
                    "https://zs-vzorov.example:4443/bakaweb/a%5cb", "https://zs-vzorov.example:4443/bakaweb/./x"] {
            #expect(!school.owns(URL(string: bad)!), "\(bad)")
        }
        let plain = try BakalariSchool(address: "skola.example")
        #expect(plain.owns(URL(string: "https://skola.example:443/Timetable/Public")!))
        // A stored school is checked again when read.
        #expect(try Fixture.roundTrip(school) == school)
        for stored in [#"{"host":"localhost","path":"/"}"#, #"{"host":"skola.example","path":"/../"}"#, #"{"host":"skola.example","port":0,"path":"/"}"#] {
            #expect(throws: DecodingError.self, "\(stored)") { try JSONDecoder().decode(BakalariSchool.self, from: Data(stored.utf8)) }
        }
    }

    /// Names that compare equal numerically ("1", "01") keep one order whatever order a Set hands them in: split keys, cycle weeks
    /// and lesson IDs never change between app starts (a changed key would be a false `groupsChanged`).
    @Test func nameOrderHasNoTies() {
        let expected = ["01", "1", "2", "A1", "A01", "A2", "A10", "L", "S"].sorted(by: BakalariFinder.byName)
        #expect(Array(expected.prefix(3)) == ["01", "1", "2"] && expected.firstIndex(of: "A01")! < expected.firstIndex(of: "A1")!)
        #expect(expected.firstIndex(of: "A2")! < expected.firstIndex(of: "A10")!)
        for _ in 0..<500 { #expect(expected.shuffled().sorted(by: BakalariFinder.byName) == expected) }
        #expect(["1", "01"].sorted(by: BakalariFinder.byName) == ["01", "1"] && ["01", "1"].sorted(by: BakalariFinder.byName) == ["01", "1"])
        #expect(!BakalariFinder.byName("1", "1"))
    }

    @Test func requestsAreGETsToTheAllowedHostsOnly() throws {
        let school = try BakalariSchool(address: "https://zs-vzorov.example:4443/bakaweb/")
        #expect(BakalariRequest.towns.url.absoluteString == "https://sluzby.bakalari.cz/api/v1/municipality")
        #expect(BakalariRequest.towns.headers["Accept"] == "application/json")
        // Only the part before a dot; names are percent-encoded.
        #expect(BakalariRequest.schools(inTown: "Ukázkov n. Vltavou").url.absoluteString
            == "https://sluzby.bakalari.cz/api/v1/municipality/Uk%C3%A1zkov%20n")
        #expect(BakalariRequest.schools(inTown: "../x?y#z").url.absoluteString == "https://sluzby.bakalari.cz/api/v1/municipality/")
        #expect(BakalariRequest.schools(inTown: "a/b?c").url.absoluteString.hasSuffix("/municipality/a%2Fb%3Fc"))
        #expect(BakalariRequest.classList(school).url.absoluteString == "https://zs-vzorov.example:4443/bakaweb/Timetable/Public")
        #expect(try BakalariRequest.timetable(school, .next, classID: "ZB").url.absoluteString
            == "https://zs-vzorov.example:4443/bakaweb/Timetable/Public/Next/Class/ZB")
        #expect(try BakalariRequest.timetable(school, .permanent, classID: "1Q_a-9").url.path.hasSuffix("/Class/1Q_a-9"))
        // No page or stored value can steer the path: only A-Z a-z 0-9 _ -, 1…64 characters.
        for bad in ["..", ".", "a/b", "&#47;", "/", "%2e%2e", "a b", "a?b", "", String(repeating: "Z", count: 65), "Ž"] {
            #expect(throws: BakalariError.classNotFound, "\(bad)") { try BakalariRequest.timetable(school, .actual, classID: bad) }
        }
        #expect(try BakalariRequest.timetable(school, .actual, classID: "ZB").headers["Accept-Language"]?.hasPrefix("cs") == true)
        for request in [BakalariRequest.towns, .schools(inTown: "Vzorov")] { #expect(BakalariFinder.owns(request.url) && request.school == nil) }
        for request in [BakalariRequest.classList(school), try .timetable(school, .actual, classID: "ZB")] { #expect(school.owns(request.url)) }
        #expect("\(try BakalariRequest.timetable(school, .actual, classID: "ZB"))" == "GET zs-vzorov.example/bakaweb/Timetable/Public/Actual/Class/ZB")
    }

    @Test func statusAndRedirects() throws {
        let school = try BakalariSchool(address: "https://skola.example/bakaweb/")
        let page = try BakalariRequest.timetable(school, .permanent, classID: "ZB")
        #expect(page.outcome(status: 200, location: nil) == .answer)
        // A school that hides its timetable sends the visitor to its sign-in page.
        #expect(page.outcome(status: 302, location: "/bakaweb/Login") == .failure(.signInRequired))
        #expect(page.outcome(status: 302, location: "https://login.example/oauth") == .failure(.signInRequired))
        #expect(page.outcome(status: 301, location: "ZB/") == .redirect(URL(string: "https://skola.example/bakaweb/Timetable/Public/Permanent/Class/ZB/")!))
        #expect(page.outcome(status: 302, location: "/Timetable/Public") == .failure(.moved)) // outside the web app's folder
        #expect(page.outcome(status: 302, location: "https://new-skola.example/bakaweb/Timetable/Public") == .failure(.moved))
        #expect(page.outcome(status: 302, location: "http://skola.example/bakaweb/Timetable/Public") == .failure(.moved))
        #expect(page.outcome(status: 302, location: nil) == .failure(.unreadable))
        #expect(page.outcome(status: 403, location: nil) == .failure(.signInRequired))
        #expect(page.outcome(status: 404, location: nil) == .failure(.notPublished))
        #expect(page.outcome(status: 503, location: nil) == .failure(.unreachable))
        #expect(page.outcome(status: 418, location: nil) == .failure(.unreadable))
        #expect(BakalariRequest.towns.outcome(status: 404, location: nil) == .failure(.unreachable))
        #expect(BakalariRequest.towns.outcome(status: 302, location: "https://evil.example/") == .failure(.moved))
        // A transport gets a second request only for an allowed target, with the same headers and school.
        let next = try #require(page.following(URL(string: "https://skola.example/bakaweb/Timetable/Public/Permanent/Class/ZB/")!))
        #expect(next.headers == page.headers && next.school == page.school && page.maxBytes == 4 * 1024 * 1024)
        #expect(page.following(URL(string: "https://new-skola.example/bakaweb/")!) == nil)
        #expect(page.following(URL(string: "https://sluzby.bakalari.cz/api/v1/municipality")!) == nil)
        #expect(BakalariRequest.towns.following(URL(string: "https://evil.example/")!) == nil)
        #expect(BakalariRequest.towns.maxBytes == 2 * 1024 * 1024)
    }

    @Test func finderTownsSchoolsAndSearch() throws {
        let towns = try BakalariFinder.towns(answer: Self.fixture("municipality.json"))
        // The nameless entry cannot be asked for; names in Czech order with numbers as numbers.
        #expect(towns.map(\.name) == ["Dolní Vzorovice", "Příkladná Lhota", "Ukázkov n. Vltavou", "Vzorov"])
        #expect(towns.last?.schoolCount == 4)
        let schools = try BakalariFinder.schools(answer: Self.fixture("town.json"))
        #expect(schools.count == 3 && schools.allSatisfy { $0.town == "Vzorov" })
        let gym = try #require(schools.first { $0.id == "ZZVZOR0001" })
        #expect(try gym.school().key == "bakalari.gymnazium-vzorove.example/")
        #expect(throws: BakalariError.notSecure) { try schools.first { $0.id == "ZZVZOR0003" }!.school() }
        // Folded search: case and diacritics do not matter, every word must be there, starts first.
        #expect(BakalariFinder.search("vzorov", in: towns, text: \.name).map(\.name) == ["Vzorov", "Dolní Vzorovice"])
        #expect(BakalariFinder.search("PRIKLADNA lhota", in: towns, text: \.name).map(\.name) == ["Příkladná Lhota"])
        #expect(BakalariFinder.search("  ", in: towns, text: \.name).count == towns.count)
        #expect(BakalariFinder.search("gymnazium vzor", in: schools, text: { $0.name + " " + $0.town }).map(\.id) == ["ZZVZOR0001"])
        #expect(BakalariFinder.search("zakladni skola", in: schools, text: \.name).map(\.id) == ["ZZVZOR0002"])
        #expect(BakalariFinder.search("xyz", in: schools, text: \.name).isEmpty)
    }

    @Test func damagedFinderAnswers() throws {
        for bad in [Data(), Data("null".utf8), Data("{}".utf8), Data("<html>".utf8), Data("[{\"name\": 5}]".utf8),
                    Data((String(repeating: "[", count: 200) + String(repeating: "]", count: 200)).utf8)] {
            #expect(throws: BakalariError.unreadable) { try BakalariFinder.towns(answer: bad) }
            #expect(throws: BakalariError.unreadable) { try BakalariFinder.schools(answer: bad) }
        }
        #expect(throws: BakalariError.tooLarge) { try BakalariFinder.towns(answer: Data(count: BakalariFinder.maxBytes + 1)) }
        let many = Data(("[" + Array(repeating: "{\"name\":\"a\",\"schoolCount\":1}", count: BakalariFinder.maxRows + 1).joined(separator: ",") + "]").utf8)
        #expect(throws: BakalariError.tooLarge) { try BakalariFinder.towns(answer: many) }
        // Control and direction characters are cleaned from names; an address stays as given for `school()` to check.
        let hostile = Data(#"{"name":"Vzorov","schools":[{"id":"1","name":"Škola\u202e\u0000 Vzorová","schoolUrl":"https://skola.example/"},{"name":"No URL"}]}"#.utf8)
        let schools = try BakalariFinder.schools(answer: hostile)
        #expect(schools.map(\.name) == ["Škola Vzorová"])
    }
    /// Every message the core can give has an English value and all 12 translations in the catalog (needs_review until a native
    /// speaker checks them).
    @Test func messagesAreInTheCatalog() throws {
        let catalog = try #require(try JSONSerialization.jsonObject(with: Data(RepositoryFile.text("Resources/Localizable.xcstrings").utf8)) as? [String: Any])
        let strings = try #require(catalog["strings"] as? [String: Any])
        let keys = BakalariError.allCases.map(\.l10nKey) + ["bakalari.notAffiliated", "bakalari.preview.leftOut"]
        #expect(Set(keys).count == keys.count)
        for key in keys {
            let entry = strings[key] as? [String: Any]
            let languages = (entry?["localizations"] as? [String: Any])?.keys.sorted() ?? []
            #expect(languages == ["cs", "de", "en", "fr", "hu", "ja", "pl", "ro", "sk", "sr", "sr-Latn", "uk", "zh-Hans"], "\(key)")
        }
    }
}

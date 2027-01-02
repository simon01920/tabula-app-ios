package sk.simondev.tabula.core.bakalari

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.support.*

/**
 * SCHOOL_SYNC_BAKALARI §1–§2: school addresses, the request allow list, what an HTTP status means, the school finder and its folded search.
 * Fixtures in Tests/Fixtures/bakalari are invented in the shape of the public answers (no real school or person).
 */
class BakalariFinderTests {
    private fun fixture(name: String) = java.io.File(Golden.fixtures, "bakalari/$name").readBytes()

    @Test fun schoolAddresses() {
        val cases = listOf(
            "https://bakalari.gymnazium-vzorove.example/" to "bakalari.gymnazium-vzorove.example/",
            "https://zs-vzorov.example:4443/bakaweb/" to "zs-vzorov.example:4443/bakaweb/",
            "zs-vzorov.example:4443/bakaweb" to "zs-vzorov.example:4443/bakaweb/",
            "  HTTPS://Skola.Example:443  " to "skola.example/",
            // A copied page address keeps only the web app's folder.
            "https://skola.example/bakaweb/Timetable/Public/Actual/Class/ZB?x=1#top" to "skola.example/bakaweb/",
            "https://skola.example/login" to "skola.example/",
            "https://skola.example/bakaweb/login/next/" to "skola.example/bakaweb/",
            "https://skola.example/next/zmeny.aspx" to "skola.example/",
            "https://185.12.34.56/bakaweb/" to "185.12.34.56/bakaweb/",
        )
        for ((input, key) in cases) BakalariSchool.of(input).key shouldBe key
        failsWith(BakalariError.NotSecure) { BakalariSchool.of("http://sos-vzorov.example/") }
        for (bad in listOf(
            "", "skola", "ftp://skola.example/", "https://user:pw@skola.example/", "https://localhost/", "https://x.localhost/",
            "https://127.0.0.1/", "https://10.0.0.8/", "https://192.168.1.1/bakaweb/", "https://172.20.0.1/", "https://169.254.1.1/",
            "https://[::1]/", "https://1.2.3/", "https://škola.example/", "https://skola.example:99999/", "https://skola.example/a b/",
            "https://skola.example/../etc/", "https://skola.example/%2e%2e/", "https://-skola.example/", "https://skola..example/",
            "javascript:alert(1)", "a".repeat(400) + ".example", "https://0177.0.0.1/", "https://010.1.2.3/",
            "https://skola.local/", "https://bakalari.lan/", "https://x.internal/", "https://router.home.arpa/",
            "https://home.arpa/", "https://nas.localdomain/", "https://localhost.localdomain/",
            // A port whose digits do not parse is not "no port"; international names are not supported.
            "https://skola.example:99999999999999999999/", "https://skola.example:4443999999999999999999/bakaweb/",
            "https://xn--kola-9na.example/", "https://bakalari.xn--skola-abc.example/",
        )) expectThrows<BakalariError>(bad) { BakalariSchool.of(bad) }
        // Before every request and for redirects: https, exactly this host and port, inside the folder.
        val school = BakalariSchool.of("https://zs-vzorov.example:4443/bakaweb/")
        for (good in listOf("https://zs-vzorov.example:4443/bakaweb/Timetable/Public", "https://ZS-VZOROV.example:4443/Bakaweb/x?y=1")) {
            expect(school.owns(good), good)
        }
        for (bad in listOf(
            "http://zs-vzorov.example:4443/bakaweb/", "https://zs-vzorov.example/bakaweb/", "https://zs-vzorov.example:4443/other/",
            "https://zs-vzorov.example.evil.example:4443/bakaweb/", "https://u@zs-vzorov.example:4443/bakaweb/",
            "https://zs-vzorov.example:4443/bakaweb/#x", "https://sluzby.bakalari.cz/api/v1/municipality",
            "https://zs-vzorov.example:4443/bakaweb/../admin", "https://zs-vzorov.example:4443/bakaweb/%2E%2E/admin",
            "https://zs-vzorov.example:4443/bakaweb/.%2e/admin", "https://zs-vzorov.example:4443/bakaweb/a%2Fb",
            "https://zs-vzorov.example:4443/bakaweb/a%5cb", "https://zs-vzorov.example:4443/bakaweb/./x",
        )) expect(!school.owns(bad), bad)
        expect(BakalariSchool.of("skola.example").owns("https://skola.example:443/Timetable/Public"))
        // A stored school is checked again when read.
        Fixture.roundTrip(BakalariSchool, school) shouldBe school
        for (stored in listOf("""{"host":"localhost","path":"/"}""", """{"host":"skola.example","path":"/../"}""", """{"host":"skola.example","port":0,"path":"/"}""")) {
            expectThrows<DecodingError>(stored) { Fixture.decode(BakalariSchool, stored) }
        }
    }

    /** Names that are equal as numbers ("1", "01") keep one order, so split keys, cycle weeks and lesson IDs never change between starts. */
    @Test fun nameOrderHasNoTies() {
        val expected = listOf("01", "1", "2", "A1", "A01", "A2", "A10", "L", "S").sortedWith(BakalariFinder.byName)
        expect(expected.take(3) == listOf("01", "1", "2") && expected.indexOf("A01") < expected.indexOf("A1") && expected.indexOf("A2") < expected.indexOf("A10"))
        repeat(500) { expected.shuffled().sortedWith(BakalariFinder.byName) shouldBe expected }
    }

    @Test fun requestsAreGETsToTheAllowedHostsOnly() {
        val school = BakalariSchool.of("https://zs-vzorov.example:4443/bakaweb/")
        BakalariRequest.towns.url shouldBe "https://sluzby.bakalari.cz/api/v1/municipality"
        BakalariRequest.towns.headers["Accept"] shouldBe "application/json"
        // Only the part before a dot; names are percent-encoded.
        BakalariRequest.schools(inTown = "Ukázkov n. Vltavou").url shouldBe "https://sluzby.bakalari.cz/api/v1/municipality/Uk%C3%A1zkov%20n"
        BakalariRequest.schools(inTown = "../x?y#z").url shouldBe "https://sluzby.bakalari.cz/api/v1/municipality/"
        expect(BakalariRequest.schools(inTown = "a/b?c").url.endsWith("/municipality/a%2Fb%3Fc"))
        BakalariRequest.classList(school).url shouldBe "https://zs-vzorov.example:4443/bakaweb/Timetable/Public"
        BakalariRequest.timetable(school, BakalariWeekKind.next, "ZB").url shouldBe "https://zs-vzorov.example:4443/bakaweb/Timetable/Public/Next/Class/ZB"
        expect(BakalariRequest.timetable(school, BakalariWeekKind.permanent, "1Q_a-9").url.endsWith("/Class/1Q_a-9"))
        // No page or stored value can steer the path: only A-Z a-z 0-9 _ -, 1…64 characters.
        for (bad in listOf("..", ".", "a/b", "&#47;", "/", "%2e%2e", "a b", "a?b", "", "Z".repeat(65), "Ž")) {
            failsWith(BakalariError.ClassNotFound) { BakalariRequest.timetable(school, BakalariWeekKind.actual, bad) }
        }
        val actual = BakalariRequest.timetable(school, BakalariWeekKind.actual, "ZB")
        expect(actual.headers["Accept-Language"]!!.startsWith("cs"))
        for (request in listOf(BakalariRequest.towns, BakalariRequest.schools(inTown = "Vzorov"))) expect(BakalariFinder.owns(request.url) && request.school == null)
        for (request in listOf(BakalariRequest.classList(school), actual)) expect(school.owns(request.url))
        "$actual" shouldBe "GET zs-vzorov.example/bakaweb/Timetable/Public/Actual/Class/ZB"
    }

    @Test fun statusAndRedirects() {
        val school = BakalariSchool.of("https://skola.example/bakaweb/")
        val page = BakalariRequest.timetable(school, BakalariWeekKind.permanent, "ZB")
        fun BakalariRequest.fails(status: Int, location: String?, error: BakalariError) = outcome(status, location) shouldBe BakalariRequest.Outcome.Failure(error)
        page.outcome(200, null) shouldBe BakalariRequest.Outcome.Answer
        // A school that hides its timetable sends the visitor to its sign-in page.
        page.fails(302, "/bakaweb/Login", BakalariError.SignInRequired)
        page.fails(302, "https://login.example/oauth", BakalariError.SignInRequired)
        page.outcome(301, "ZB/") shouldBe BakalariRequest.Outcome.Redirect("https://skola.example/bakaweb/Timetable/Public/Permanent/Class/ZB/")
        page.fails(302, "/Timetable/Public", BakalariError.Moved) // outside the web app's folder
        page.fails(302, "https://new-skola.example/bakaweb/Timetable/Public", BakalariError.Moved)
        page.fails(302, "http://skola.example/bakaweb/Timetable/Public", BakalariError.Moved)
        page.fails(302, null, BakalariError.Unreadable)
        page.fails(403, null, BakalariError.SignInRequired)
        page.fails(404, null, BakalariError.NotPublished)
        page.fails(503, null, BakalariError.Unreachable)
        page.fails(418, null, BakalariError.Unreadable)
        BakalariRequest.towns.fails(404, null, BakalariError.Unreachable)
        BakalariRequest.towns.fails(302, "https://evil.example/", BakalariError.Moved)
        // A transport gets a second request only for an allowed target, with the same headers and school.
        fun BakalariRequest.to(url: String) = following(BakalariRequest.Outcome.Redirect(url))
        val next = page.to("https://skola.example/bakaweb/Timetable/Public/Permanent/Class/ZB/")!!
        expect(next.headers == page.headers && next.school == page.school && page.maxBytes == 4 * 1024 * 1024)
        expect(page.to("https://new-skola.example/bakaweb/") == null && page.to("https://sluzby.bakalari.cz/api/v1/municipality") == null)
        expect(BakalariRequest.towns.to("https://evil.example/") == null && BakalariRequest.towns.maxBytes == 2 * 1024 * 1024)
    }

    @Test fun finderTownsSchoolsAndSearch() {
        val towns = BakalariFinder.towns(fixture("municipality.json"))
        // The nameless entry cannot be asked for; names in Czech order with numbers as numbers.
        towns.map { it.name } shouldBe listOf("Dolní Vzorovice", "Příkladná Lhota", "Ukázkov n. Vltavou", "Vzorov")
        towns.last().schoolCount shouldBe 4L
        val schools = BakalariFinder.schools(fixture("town.json"))
        expect(schools.size == 3 && schools.all { it.town == "Vzorov" })
        schools.first { it.id == "ZZVZOR0001" }.school().key shouldBe "bakalari.gymnazium-vzorove.example/"
        failsWith(BakalariError.NotSecure) { schools.first { it.id == "ZZVZOR0003" }.school() }
        // Folded search: case and diacritics do not matter, every word must be there, starts first.
        fun townNames(query: String) = BakalariFinder.search(query, towns) { it.name }.map { it.name }
        townNames("vzorov") shouldBe listOf("Vzorov", "Dolní Vzorovice")
        townNames("PRIKLADNA lhota") shouldBe listOf("Příkladná Lhota")
        townNames("  ").size shouldBe towns.size
        BakalariFinder.search("gymnazium vzor", schools) { it.name + " " + it.town }.map { it.id } shouldBe listOf("ZZVZOR0001")
        BakalariFinder.search("zakladni skola", schools) { it.name }.map { it.id } shouldBe listOf("ZZVZOR0002")
        BakalariFinder.search("xyz", schools) { it.name } shouldBe emptyList()
        // The app caches both lists (Swift: `Codable`).
        for (town in towns) Fixture.roundTrip(BakalariFinder.Town, town) shouldBe town
        for (school in schools) Fixture.roundTrip(BakalariFinder.School, school) shouldBe school
    }

    @Test fun damagedFinderAnswers() {
        for (bad in listOf("", "null", "{}", "<html>", "[{\"name\": 5}]", "[".repeat(200) + "]".repeat(200))) {
            failsWith(BakalariError.Unreadable) { BakalariFinder.towns(bad.toByteArray()) }
            failsWith(BakalariError.Unreadable) { BakalariFinder.schools(bad.toByteArray()) }
        }
        failsWith(BakalariError.TooLarge) { BakalariFinder.towns(ByteArray(BakalariFinder.maxBytes + 1)) }
        val many = List(BakalariFinder.maxRows + 1) { """{"name":"a","schoolCount":1}""" }.joinToString(",", "[", "]")
        failsWith(BakalariError.TooLarge) { BakalariFinder.towns(many.toByteArray()) }
        // Control and direction characters are cleaned from names; an address stays as given for `school()` to check.
        val hostile = """{"name":"Vzorov","schools":[{"id":"1","name":"Škola\u202e\u0000 Vzorová","schoolUrl":"https://skola.example/"},{"name":"No URL"}]}"""
        BakalariFinder.schools(hostile.toByteArray()).map { it.name } shouldBe listOf("Škola Vzorová")
    }

    /** Every message the core can give has an English value and all 12 translations in the catalog (needs_review until a native speaker checks them). */
    @Test fun messagesAreInTheCatalog() {
        val strings = TabulaJSON.parse(RepositoryFile.file("Resources/Localizable.xcstrings").readBytes(), strict = false)["strings"]!!
        val keys = BakalariError.allCases.map { it.l10nKey } + listOf("bakalari.notAffiliated", "bakalari.preview.leftOut")
        keys.toSet().size shouldBe keys.size
        for (key in keys) {
            val languages = (strings[key]?.get("localizations") as? JSONValue.Object)?.members.orEmpty().keys.sorted()
            languages shouldBe listOf("cs", "de", "en", "fr", "hu", "ja", "pl", "ro", "sk", "sr", "sr-Latn", "uk", "zh-Hans")
        }
    }
}

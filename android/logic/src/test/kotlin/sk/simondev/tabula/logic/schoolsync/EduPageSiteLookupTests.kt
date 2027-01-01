package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeoutPreemptively
import sk.simondev.tabula.core.edupage.EduPageError
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.logic.schoolsync.EduPageFixtureWire.Mode
import sk.simondev.tabula.logic.schoolsync.EduPageFlow.Step
import java.io.IOException
import java.time.Duration.ofSeconds
import kotlin.time.Duration

/** Schools whose EduPage runs under their own domain: the EduPage name found from the school's website (SCHOOL_SYNC §3a). */
class EduPageSiteLookupTests {
    private fun site(input: String) = EduPageSiteLookup.site(input)
    /** Answers by host and path. */
    private fun sites(respond: (host: String, path: String) -> EduPageAnswer) = FakeWire { respond(it.host, it.route) }
    private suspend fun find(input: String, wire: EduPageWire) = EduPageSiteLookup.find(site(input)!!, wire)
    private val EduPageSiteLookup.Found.names get() = schools.map { it.subdomain }
    private val String.isEduPage get() = endsWith(".edupage.org")

    @Test fun whatTheFieldAccepts() {
        site("skolka.example")?.host shouldBe "skolka.example"
        site(" https://www.Skolka.example/rozvrh?x=1#a ")?.host shouldBe "www.skolka.example"
        site("gymnazium.mesto.edu.example")?.host shouldBe "gymnazium.mesto.edu.example"
        // EduPage names and addresses are not websites (they connect directly).
        for (direct in listOf("skolka", "skolka.edupage.org", "edupage.org", "https://skolka.edupage.org/x")) site(direct) shouldBe null
        // Never an IP address, a local name, a port, a user, another scheme or a non-ASCII host.
        for (hostile in listOf(
            "192.168.1.1", "10.0.0.1/x", "[::1]", "https://[::1]/", "localhost", "printer.local", "nas.lan", "skolka.example:8443", "user@skolka.example", "ftp://skolka.example",
            "file:///etc/passwd", "škola.example", "ѕkolka.example", "-bad.example", "bad-.example", "a..sk", "skolka.s", "skolka.123", "skol ka.example", "", "a".repeat(64) + ".sk",
        )) expect(site(hostile) == null, hostile)
    }

    @Test fun guessesFromTheHost() {
        fun guesses(input: String) = EduPageSiteLookup.guesses(site(input)!!).map { it.subdomain }
        guesses("www.skola-nova.example") shouldBe listOf("skola-nova")
        guesses("gymnazium.edu.example") shouldBe listOf("gymnazium")   // generic second levels are skipped
        guesses("zs.obec.example") shouldBe listOf("obec", "zs")   // at most two, closest to the top-level domain first
        guesses("www.edupage.example") shouldBe emptyList()   // EduPage's own name is never a school
    }

    private fun names(page: ByteArray) = runBlocking { EduPageSiteLookup.names(page) }.map { it.subdomain }

    @Test fun namesInAPage() {
        names(
            """
            <a href="https://skolka.edupage.org/timetable/">Rozvrh</a> <a href="//SKOLKA.EduPage.org">again</a>
            <script src="https://static.edupage.org/x.js"></script><img src="https://cloud-7.edupage.org/y.png">
            <a href="https://www.edupage.org/">EduPage</a> <a href="https://login1.edupage.org">login</a>
            text x.y-z.edupage.org and druhaskola.edupage.org. ".edupage.org" -.edupage.org škola.edupage.org
            """.toByteArray(),
        ) shouldBe listOf("skolka", "y-z", "druhaskola", "kola")
        // Hostile: 10 names at most, binary garbage, a page cut at 2 MB.
        names((0 until 50).joinToString("") { "n$it.edupage.org " }.toByteArray()).size shouldBe 10
        names(ByteArray(4096) { it.toByte() }) shouldBe emptyList()
        names(ByteArray(EduPageSiteLookup.maxBytes) + "late.edupage.org".toByteArray()) shouldBe emptyList()
        names("end.edupage.or".toByteArray()) shouldBe emptyList()
    }

    /** A hostile page is read in one pass (a scan that looked back would take hours here) and only to its 200th hit. */
    @Test fun hostilePagesAreBounded() {
        for (unit in listOf("www.edupage.org ", "a", ".", ".edupage.or", "-")) assertTimeoutPreemptively(ofSeconds(60)) {
            names(unit.repeat(EduPageSiteLookup.maxBytes / unit.length).toByteArray()) shouldBe emptyList()
        }
        names(("www.edupage.org ".repeat(250) + "late.edupage.org").toByteArray()) shouldBe emptyList()
        names(("www.edupage.org ".repeat(150) + "late.edupage.org").toByteArray()) shouldBe listOf("late")
    }

    /** The guess is confirmed by EduPage's own redirect to the school's site: one request, nothing else fetched. */
    @Test fun guessConfirmedByTheRedirect() = runTest {
        val wire = sites { host, path -> if (host == "skolka.edupage.org" && path == "/") status(302, "https://www.skolka.example/") else status(404) }
        find("skolka.example", wire).let { expect(it.names == listOf("skolka") && it.isConfirmed) }
        wire.requests.size shouldBe 1
        expect(wire.requests.all { it.method == "GET" && it.body == null && it.headers.isEmpty() && it.url.startsWith("https://") })
    }

    /** No guess works: the home page names two schools; only those EduPage confirms are offered, or the only one. */
    @Test fun fromTheHomePage() = runTest {
        val two = sites { host, _ ->
            when (host) {
                "www.skupina.example" -> answer("""<a href="https://prva.edupage.org">1</a> <a href="https://druha.edupage.org">2</a> tretia.edupage.org""")
                "prva.edupage.org", "druha.edupage.org" -> status(302, "https://skupina.example/")
                else -> status(404)
            }
        }
        find("www.skupina.example", two).names shouldBe listOf("prva", "druha")
        val one = sites { host, _ -> if (host == "www.jedna.example") answer("""<a href="https://inemeno.edupage.org">Rozvrh</a>""") else status(404) }
        find("www.jedna.example", one).let { expect(it.names == listOf("inemeno") && !it.isConfirmed) }
        val unconfirmed = sites { host, _ -> if (host == "www.dve.example") answer("a.edupage.org b.edupage.org") else status(404) }
        find("www.dve.example", unconfirmed).names shouldBe emptyList()
        // The website's cookies never travel.
        val cookies = sites { host, _ -> if (host == "www.jedna.example") answer("inemeno.edupage.org", "id" to "x") else status(404) }
        find("www.jedna.example", cookies)
        expect(cookies.requests.all { it.headers.isEmpty() })
    }

    /** Redirects of the school's site: https, only within the typed domain (with or without www), at most three. */
    @Test fun homePageRedirectsStayOnTheSite() = runTest {
        val within = sites { host, path ->
            if (host == "skolka.example" && path == "/") status(301, "https://www.skolka.example/home") else if (path == "/home") answer("inemeno.edupage.org") else status(404)
        }
        find("skolka.example", within).names shouldBe listOf("inemeno")
        for (location in listOf(
            "http://www.skolka.example/", "https://127.0.0.1/", "https://router.local/", "https://skolka.example:8443/", "https://u@skolka.example/", "https://192.168.1.1.nip.io/",
            "https://other.example/", "https://sub.skolka.example/", "https://edupage.org.evil.example/", "file:///etc/passwd", "mailto:a@skolka.example", "::", null,
        )) {
            val away = sites { host, _ -> if (host.isEduPage) status(404) else if (host == "www.skolka.example") status(302, location) else answer("evil.edupage.org") }
            expect(find("www.skolka.example", away).schools.isEmpty(), location)
            expect(away.requests.all { it.host == "www.skolka.example" || it.host.isEduPage }, location)
        }
        val loop = sites { host, _ -> if (host.isEduPage) status(404) else status(302, "/again") }
        find("www.skolka.example", loop).names shouldBe emptyList()
        loop.requests.count { !it.host.isEduPage } shouldBe 4
        // To its EduPage: that names the school, and is not followed.
        val toEduPage = sites { host, _ -> if (host == "www.skolka.example") status(302, "https://inemeno.edupage.org/login/?x=1") else status(404) }
        find("www.skolka.example", toEduPage).let { expect(it.names == listOf("inemeno") && !it.isConfirmed) }
        toEduPage.requests.filter { it.host == "inemeno.edupage.org" }.map { it.route } shouldBe listOf("/")
    }

    @Test fun aSiteThatCannotBeReadOrNeverAnswers() = runTest {
        val offline = sites { host, _ -> if (host.isEduPage) status(404) else throw IOException() }
        runCatching { find("www.skolka.example", offline) }.exceptionOrNull() shouldBe EduPageError.Unreachable
        val silent = FakeWire { awaitCancellation() }
        runCatching { find("www.skolka.example", silent) }.exceptionOrNull() shouldBe EduPageError.Unreachable
        currentTime shouldBe 30_000   // the limit for everything together
        var error: Throwable? = null
        val search = launch { error = runCatching { find("www.skolka.example", silent) }.exceptionOrNull() }
        testScheduler.runCurrent()
        search.cancelAndJoin()
        expect(error is CancellationException && currentTime == 30_000L)
    }

    /** The whole connect flow with a school whose EduPage home page redirects to its own site; the password never goes to the website. */
    @Test fun connectingASchoolWithItsOwnWebsite() = runTest {
        fun steps(mode: Mode, site: String) = connecting(EduPageFixtureWire(mode, Duration.ZERO), site)
        val own = steps(Mode.ownSite, EduPageFixtureWire.ownSite)
        own.openSchool(monday)
        expect(own.found?.names == listOf(EduPageFixtureWire.school) && own.flow.step == Step.School)
        own.choose(own.found!!.schools[0], monday)
        expect(own.flow.step == Step.ChooseClass && own.flow.school?.subdomain == EduPageFixtureWire.school && own.found == null)
        steps(Mode.ownSiteTwo, EduPageFixtureWire.groupSite).also { it.openSchool(monday) }.found?.names shouldBe listOf(EduPageFixtureWire.school, "demo-college")
        steps(Mode.ownSiteNone, EduPageFixtureWire.plainSite).also { it.openSchool(monday) }.let { expect(it.found?.schools == emptyList<Any>() && it.error == null) }
        steps(Mode.published, EduPageFixtureWire.unconfirmedSite).also { it.openSchool(monday) }.found shouldBe
            EduPageSiteLookup.Found(listOf(sk.simondev.tabula.core.edupage.EduPageSchool.of(EduPageFixtureWire.school)), false)
        // Sign-in with a website in the school field: first the name is confirmed; no login request yet.
        val wire = sites { host, _ -> if (host == "skolka.edupage.org") status(302, "https://www.skolka.example/") else status(404) }
        val signIn = connecting(wire, "www.skolka.example")
        signIn.keepsLogin = true
        signIn.signIn("alex", EduPageSecret("CANARY-password-1"))
        expect(signIn.found?.schools?.size == 1 && signIn.flow.step == Step.School && signIn.login == null)
        expect(wire.requests.all { it.method == "GET" && it.body == null })
    }

    /** A private school redirects /timetable/ to /login/ on its own host: followed (no session), and the list says sign-in. */
    @Test fun privateSchoolRedirectsToItsLoginPage() = runTest {
        val wire = sites { host, path ->
            when {
                path == "/timetable/" -> status(302, "https://$host/login/")
                path == "/login/" -> answer("<html>login</html>")
                "ttviewer.js" in path -> answer("""{"r":{"current":{"allow":false},"regular":{"timetables":[]},"asklogin":true}}""")
                else -> status(404)
            }
        }
        val steps = connecting(wire, "skolka")
        steps.openSchool(monday)
        expect(steps.flow.step == Step.SignInRequired && steps.error == null)
        expect(wire.requests.all { it.host == "skolka.edupage.org" && it.route != "/" })
    }
}

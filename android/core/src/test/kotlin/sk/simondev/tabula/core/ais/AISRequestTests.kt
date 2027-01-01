package sk.simondev.tabula.core.ais

import java.net.URI
import java.time.Instant
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.support.Data

internal val upjs = AISUniversity.named("upjs")!!
internal val stuba = AISUniversity.named("stuba")!!

/** The fields an answer is refused for; null when it is read. */
internal fun refusal(run: () -> Any?): List<String>? = try {
    run()
    null
} catch (error: AISError) {
    if (error is AISError.UnexpectedAnswer) error.fields else listOf("error: $error")
}

internal fun answer(json: String) = AISAnswer(200, mapOf("Content-Type" to "application/json"), Data(json.toByteArray()))

/** SCHOOL_SYNC_AIS.md §1–3: the university list, the fixed read-only list, sessions, dead-session answers and pacing. */
class AISRequestTests {
    private val session = AiS2Session(cookie = "ABC123.node1", aisAuth = "tok-1")

    @Test fun universitiesHaveOneHostEachAndTheirProductsSignInPage() {
        val all = AISUniversity.all
        all.map { it.id }.toSet().size shouldBe all.size
        all.map { it.host }.toSet().size shouldBe all.size
        all.count { it.product == AISProduct.ais2 } shouldBe 13
        all.filter { it.product == AISProduct.uis }.map { it.id } shouldBe listOf("stuba", "uniag", "tuzvo", "paneurouni")
        for (university in all) {
            expect(university.host.startsWith(if (university.product == AISProduct.ais2) "ais2." else "is."))
            URI(university.signInURL).let { it.scheme to it.host } shouldBe ("https" to university.host)
        }
        AISUniversity.named("uniba")?.signInHosts shouldBe listOf("idp.uniba.sk")
        all.filter { !it.isConfirmed }.map { it.id } shouldBe listOf("tnuni", "ku", "vsmu")
        AISProduct.entries.map { it.sessionCookie } shouldBe listOf("JSESSIONID", "UISAuth")
        // 8 bytes of SHA-256 of "tabula.ais.person.v1|ais2.upjs.sk|123", computed elsewhere: both apps must derive the same IDs.
        upjs.scope(person = "123") shouldBe "ais2.upjs.sk|person:0a9035964d78397d"
        expect(upjs.scope(person = "124") != upjs.scope(person = "123"))
    }

    @Test fun ais2ReadsCarryTheCookieTheTokenAndSlovakLanguage() {
        val studies = AiS2.studiesRequest(upjs, session)
        studies.url shouldBe "https://ais2.upjs.sk/ais/rest/portal/student-predmety/studia?lng=SK"
        studies.method to studies.kind shouldBe (AISRequest.Method.GET to AISRequest.Kind.studies)
        studies.headers shouldBe mapOf("Cookie" to "JSESSIONID=ABC123.node1", "AISAuth" to "tok-1", "Accept" to "application/json")
        AiS2.timetableRequest(upjs, session).url shouldBe "https://ais2.upjs.sk/ais/rest/apps/rozvrh/data?lng=SK"
        AiS2.gradesRequest(upjs, "4711", session).url shouldBe "https://ais2.upjs.sk/ais/rest/portal/student-predmety/znamky/4711?lng=SK"
        AiS2.examsRequest(upjs, "4711", session).url shouldBe "https://ais2.upjs.sk/ais/rest/portal/student-predmety/skusky/4711/v2?lng=SK"
        AiS2.termDatesRequest(upjs, "4711", session).kind shouldBe AISRequest.Kind.termDates
        AiS2.mainScriptRequest(upjs).let { it.url to it.headers } shouldBe ("https://ais2.upjs.sk/ais/apps/student/sk/main.js" to emptyMap())
        val token = AiS2.accessTokenRequest(upjs, AiS2TokenHeader("1lWgbIBjRKNgrgH", "2llVM1Fl3M"), cookie = "ABC")
        token.method to token.headers shouldBe (AISRequest.Method.POST to mapOf("Cookie" to "JSESSIONID=ABC", "1lWgbIBjRKNgrgH" to "2llVM1Fl3M"))
    }

    @Test fun uisReadsUseSemicolonsAndTheDateRange() {
        val weekly = UIS.timetableRequest(stuba, "91984", "u1")
        weekly.url shouldBe "https://is.stuba.sk/auth/katalog/rozvrhy_view.pl?rozvrh_student=91984;zobraz=1;format=json;lang=sk"
        weekly.headers shouldBe mapOf("Cookie" to "UISAuth=u1")
        val dated = UIS.datedTimetableRequest(stuba, "91984", LocalDateRange(date("2026-12-07"), date("2026-12-20")), "u1")
        dated.url.substringAfter('?') shouldBe "rozvrh_student=91984;zobraz=1;format=json;typ_vypisu=konani;konani_od=7.12.2026;konani_do=20.12.2026;lang=sk"
        dated.kind shouldBe AISRequest.Kind.datedTimetable
        UIS.homeRequest(stuba, "u1").url shouldBe "https://is.stuba.sk/auth/?lang=sk"
        val year = LocalDateRange(date("2026-09-01"), date("2027-09-02")) // 367 days
        failsWith(AISError.NotAllowed) { UIS.datedTimetableRequest(stuba, "91984", year, "u1") }
        failsWith(AISError.NotAllowed) { UIS.timetableRequest(stuba, "91984;smazat=1", "u1") }
        failsWith(AISError.NotAllowed) { UIS.timetableRequest(upjs, "1", "u1") }
        failsWith(AISError.NotAllowed) { AiS2.studiesRequest(stuba, session) }
    }

    @Test fun hostileIDsAndCookieValuesAreRefusedBeforeARequestExists() {
        for (sheet in listOf("../../rozvrh-odhlasit/9", "1/../2", "1;x", "a b", "", "%2e%2e", "1".repeat(41), "1?lng=EN", "١")) {
            failsWith(AISError.NotAllowed) { AiS2.gradesRequest(upjs, sheet, session) }
        }
        for (cookie in listOf("a;b", "a\r\nX-Evil: 1", "a b", "", "a\"b", "a,b", "a\\b", "á")) {
            failsWith(AISError.NotAllowed) { AiS2.studiesRequest(upjs, AiS2Session(cookie, "t")) }
            failsWith(AISError.NotAllowed) { UIS.homeRequest(stuba, cookie) }
        }
        failsWith(AISError.NotAllowed) { AiS2.studiesRequest(upjs, AiS2Session("a", "t\r\nX: 1")) }
        failsWith(AISError.NotAllowed) { AiS2.accessTokenRequest(upjs, AiS2TokenHeader("X Bad", "v"), cookie = "a") }
    }

    private fun kind(method: AISRequest.Method, address: String, university: AISUniversity = upjs) =
        try { AISAllowList.check(method, address, university) } catch (_: AISError) { null }
    private fun get(address: String, university: AISUniversity = upjs) = kind(AISRequest.Method.GET, address, university)

    @Test fun theAllowListRefusesEveryOtherAddress() {
        val base = "https://ais2.upjs.sk/ais/rest/portal/student-predmety/"
        get(base + "znamky/12?lng=SK") shouldBe AISRequest.Kind.grades
        // Other hosts, schemes, ports, users, fragments, encodings and paths.
        listOf(
            "https://ais2.uniba.sk/ais/rest/portal/student-predmety/znamky/12?lng=SK", "http://ais2.upjs.sk/ais/rest/apps/rozvrh/data?lng=SK",
            "https://ais2.upjs.sk:8443/ais/rest/apps/rozvrh/data?lng=SK", "https://x@ais2.upjs.sk/ais/rest/apps/rozvrh/data?lng=SK",
            "https://ais2.upjs.sk/ais/rest/apps/rozvrh/data?lng=SK#x", base + "znamky/..%2F..%2Frozvrh-odhlasit%2F9?lng=SK",
            base + "znamky/12/../../rozvrh-odhlasit/9?lng=SK", base + "znamky/12?lng=SK&x=1", base + "znamky/12?lng=EN", base + "znamky/12", base + "znamky/?lng=SK",
            base + "termin/1/student/2?lng=SK", base + "skusky/12?lng=SK", "https://ais2.upjs.sk/ais/rest/portal/slavnosti/odhlasit?lng=SK",
            "https://ais2.upjs.sk/ais/rest/apps/check-session/check-light", "https://ais2.upjs.sk/ais/login.do",
            "https://ais2.upjs.sk.evil.example/ais/rest/apps/rozvrh/data?lng=SK", "https://ais2.upjs.sk/ais/rest/apps/rozvrh/data?", "",
        ).filter { get(it) != null } shouldBe emptyList()
        // Methods: reads are GET only, the token hand-over POST only.
        val token = "https://ais2.upjs.sk/ais/rest/apps/get-access-token"
        kind(AISRequest.Method.POST, "https://ais2.upjs.sk/ais/rest/apps/rozvrh/data?lng=SK") shouldBe null
        get(token) shouldBe null
        kind(AISRequest.Method.POST, token) shouldBe AISRequest.Kind.accessToken
        // UIS: one script, its parameters exactly, nothing that writes (mail, sign-out, exam registration).
        val uis = "https://is.stuba.sk/auth/katalog/rozvrhy_view.pl?"
        get(uis + "rozvrh_student=1;zobraz=1;format=json;lang=sk", stuba) shouldBe AISRequest.Kind.timetable
        get("https://is.stuba.sk/auth/", stuba) shouldBe AISRequest.Kind.home
        listOf(
            uis + "rozvrh_student=1;zobraz=1;format=html;lang=sk", uis + "rozvrh_student=1;zobraz=1;format=json;lang=sk;smazat=1",
            uis + "rozvrh_student=1;rozvrh_student=2;zobraz=1;format=json", uis + "rozvrh_student=x;zobraz=1;format=json;lang=sk",
            uis + "rozvrh_student=1;zobraz=1;format=json;typ_vypisu=konani;konani_od=1.1.2027;lang=sk",
            uis + "rozvrh_student=1;zobraz=1;format=json;typ_vypisu=souhrn;konani_od=1.1.2027;konani_do=2.1.2027;lang=sk",
            "https://is.stuba.sk/auth/posta/slozka.pl?fid=1", "https://is.stuba.sk/system/logout.pl",
            "https://is.stuba.sk/auth/student/terminy_prihlaseni.pl?prihlasit_ihned=1", "https://is.stuba.sk/auth/?lang=sk;logout=1",
        ).filter { get(it, stuba) != null } shouldBe emptyList()
    }

    @Test fun theTokenHeaderIsReadFromMainScript() {
        // votr's test fragment, and the shape of a minified bundle.
        AiS2.tokenHeader("""x retrieveAccessToken() { setRequestHeader("foo", "bar"); } y""") shouldBe AiS2TokenHeader("foo", "bar")
        AiS2.tokenHeader(
            """a(){return 1}retrieveAccessToken(){const e=new XMLHttpRequest;e.open("POST",this.u+"/ais/rest/apps/get-access-token",!1),""" +
                """e.setRequestHeader("1lWgbIBjRKNgrgH","2llVM1Fl3M"),e.send()}b(){}""",
        ) shouldBe AiS2TokenHeader("1lWgbIBjRKNgrgH", "2llVM1Fl3M")
        // A later definition is found when the first has no header; a brace in between ends the search like votr's [^{}]*.
        AiS2.tokenHeader("""retrieveAccessToken(){x()}retrieveAccessToken(){setRequestHeader("a","b")}""").name shouldBe "a"
        for (script in listOf(
            "", """retrieveAccessToken(){if(x){setRequestHeader("a","b")}}""", """retrieveAccessToken(){setRequestHeader("Cookie","x")}""",
            """retrieveAccessToken(){setRequestHeader("a b","x")}""", """retrieveAccessToken(){setRequestHeader("a\"b","x")}""",
            "retrieveAccessToken(){setRequestHeader(\"a\",\"x\ny\")}", """retrieveAccessToken(){setRequestHeader("a",v)}""",
            """retrieveAccessToken(){setRequestHeader("a","b"""", "retrieveAccessToken()", """retrieveAccessToken(){setRequestHeader("""",
        )) expect(refusal { AiS2.tokenHeader(script) } == listOf("main.js"), script)
    }

    @Test fun theTokenAnswerStartsTheSessionAndAnyAnswerMayRenewIt() {
        AiS2.session(AISAnswer(200, mapOf("aisauth" to "T-1")), cookie = "C") shouldBe AiS2Session("C", "T-1")
        failsWith(AISError.SessionExpired) { AiS2.session(AISAnswer(401), cookie = "C") }
        refusal { AiS2.session(AISAnswer(200), cookie = "C") } shouldBe listOf("AISAuth")
        fun updated(token: String) = AiS2Session("C", "T-1").updated(AISAnswer(200, mapOf("AISAuth" to token))).aisAuth
        listOf("T-2", "bad\r\nX: 1", "").map(::updated) shouldBe listOf("T-2", "T-1", "T-1")
    }

    @Test fun deadSessionsAndUnavailableSystemsAreTold() {
        fun page(text: String, status: Int = 200) = AISAnswer(status, body = Data(text.toByteArray()))
        fun redirect(location: String, name: String = "Location") = AISAnswer(302, mapOf(name to location))
        for ((answer, error) in listOf(
            page("[]", 401) to AISError.SessionExpired, AISAnswer(403) to AISError.SessionExpired,
            redirect("https://idp.uniba.sk/idp/profile/SAML2/Redirect/SSO") to AISError.SessionExpired,
            redirect("/ais/login.do", "location") to AISError.SessionExpired,
            redirect("https://is.stuba.sk/system/login.pl?destination=/auth/") to AISError.SessionExpired,
            redirect("https://example.com/") to AISError.UnexpectedAnswer(listOf("Location")),
            page("Prestávka", 503) to AISError.Unavailable, AISAnswer(429) to AISError.Unavailable, AISAnswer(404) to AISError.UnexpectedAnswer(listOf("(status)")),
            page("<html><form action=\"/ais/login.do\">") to AISError.SessionExpired, page("<html><form><input name=\"SAMLRequest\">") to AISError.SessionExpired,
            page("<html>Údržba</html>") to AISError.UnexpectedAnswer(listOf("(page)")), page("{\"data\":[") to AISError.UnexpectedAnswer(listOf("(json)")),
        )) failsWith(error) { AiS2.decodeStudies(answer) }
        failsWith(AISError.SessionExpired) { UIS.checkSignedIn(page("<form method=post action=\"/system/login.pl\"><input name=\"credential_1\">")) }
        UIS.checkSignedIn(page("<a href=\"/system/logout.pl\">Odhlásiť</a>"))
    }

    @Test fun pacingAllowsFortyAMinuteOneAtATimeAndTheTimetableEveryFifteenMinutes() {
        val start = Instant.ofEpochSecond(1_800_000_000)
        fun at(seconds: Double): Instant = start.plusMillis((seconds * 1000).toLong())
        var pacing = AISPacing()
        fun next(kind: AISRequest.Kind, seconds: Double) = pacing.nextAllowed(kind, at(seconds))
        next(AISRequest.Kind.timetable, 0.0) shouldBe start
        pacing = pacing.didStart(AISRequest.Kind.timetable, start)
        next(AISRequest.Kind.grades, 0.0) shouldBe null
        pacing = pacing.didFinish()
        next(AISRequest.Kind.grades, 0.0) shouldBe at(0.35)
        next(AISRequest.Kind.datedTimetable, 1.0) shouldBe at(1.0)
        next(AISRequest.Kind.timetable, 60.0) shouldBe at(900.0)
        repeat(39) { pacing = pacing.didStart(AISRequest.Kind.grades, at(1 + it * 0.5)).didFinish() }
        // 40 in the last minute: the 41st waits until the oldest is a minute old.
        pacing.sent.size shouldBe 40
        next(AISRequest.Kind.grades, 20.5) shouldBe at(60.0)
        next(AISRequest.Kind.grades, 120.0) shouldBe at(120.0)
        pacing.didStart(AISRequest.Kind.exams, at(120.0)).sent.size shouldBe 1
    }
}

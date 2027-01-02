package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.edupage.EduPageBase
import sk.simondev.tabula.core.edupage.EduPageError
import sk.simondev.tabula.core.edupage.EduPageRequest
import sk.simondev.tabula.core.edupage.EduPageSchool
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.edupage.EduPageSignIn
import sk.simondev.tabula.core.model.ScheduleOverride
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.logic.EnglishCatalog
import sk.simondev.tabula.logic.samples.SampleScenarios
import sk.simondev.tabula.logic.samples.secondary
import sk.simondev.tabula.logic.schoolsync.EduPageConnection.Problem
import sk.simondev.tabula.logic.schoolsync.EduPageFixtureWire.Mode
import sk.simondev.tabula.logic.schoolsync.EduPageFlow.Part
import sk.simondev.tabula.logic.schoolsync.EduPageFlow.Step
import sk.simondev.tabula.logic.state.DatabaseMutation
import java.io.IOException
import java.net.UnknownHostException
import java.time.Instant
import kotlin.time.Duration

// SCHOOL_SYNC §3–§5, SECURITY_REQUIREMENTS S2–S6, S10, S12, S13, S15: the EduPage transport rules and which request follows which answer, with fake
// answers. No network, and no real time passes.

private val school = EduPageSchool.of("school-a")
private val password = EduPageSecret("CANARY-password-1")
private val start = Instant.EPOCH
private fun hours(hours: Double) = start.plusSeconds((hours * 3600).toLong())
private suspend fun error(body: suspend () -> Unit): Throwable? = runCatching { body() }.exceptionOrNull()
private suspend fun problem(body: suspend () -> Unit): Problem? = (error(body) as EduPageRefresh.Failed).problem
private fun client(wire: EduPageWire, session: String? = null) = EduPageClient(school, wire, session?.let(::EduPageSecret), Duration.ZERO)

class EduPageClientTests {
    @Test fun cookiesStayWithTheirClientAndGoOnlyToTheSchool() = runTest {
        val wire = FakeWire.published()
        val client = client(wire)
        client.send(EduPageRequest.timetablePage)
        client.send(EduPageRequest.timetableList(2026))
        expect(wire.requests.all { it.url.startsWith("https://school-a.edupage.org/") })
        wire.requests.map { it.cookie } shouldBe listOf(null, "PHPSESSID=CANARY-visitor")
        // Another client (another feature, another connection) starts without it (S6).
        client(wire).send(EduPageRequest.timetableList(2026))
        wire.requests[2].cookie shouldBe null
        // The request prints without query and body (S12, S16).
        wire.requests[1].toString() shouldBe "POST /timetable/server/ttviewer.js"
    }

    @Test fun redirectsGoOnlyToTheSchoolsOwnHost() = runTest {
        for (target in listOf(
            "https://evil.example/timetable/", "http://school-a.edupage.org/timetable/", "https://school-a.edupage.org.evil.example/",
            "https://user@school-a.edupage.org/", "https://school-a.edupage.org:8443/", "//evil.example/x", "https://school-a.edupage.org/#x", "not an address", "",
        )) {
            val wire = FakeWire { status(302, target) }
            val expected = if (target.isEmpty()) 3 else 1   // empty = the same page again
            error { client(wire).send(EduPageRequest.timetablePage) } shouldBe EduPageError.SchoolNotFound
            expect(wire.requests.size == expected, "followed $target")
            error { client(wire).send(EduPageRequest.mobileLogin(school, "n", password)) } shouldBe EduPageError.Unreadable
            wire.requests.size shouldBe 2 * expected
        }
        // Its own host: followed as a GET without the body (the password of a login never travels twice).
        val wire = FakeWire { if (it.route == "/login/mauth") status(302, "/login/done") else answer("{}") }
        client(wire).send(EduPageRequest.mobileLogin(school, "n", password))
        wire.requests.map { it.method } shouldBe listOf("POST", "GET")
        expect(wire.requests[1].let { it.body == null && it.headers.isEmpty() && it.route == "/login/done" })
        // Endless redirects on the own host stop.
        val loop = FakeWire { status(302, "/timetable/") }
        error { client(loop).send(EduPageRequest.timetablePage) } shouldBe EduPageError.SchoolNotFound
        loop.requests.size shouldBe 3
    }

    @Test fun sizeTimeAndStatusFailures() = runTest {
        val big = FakeWire { EduPageAnswer(200, body = ByteArray(EduPageClient.maxBytes + 1)) }
        error { client(big).send(EduPageRequest.timetablePage) } shouldBe EduPageError.TooLarge
        // EduPage answers 404 for an unknown school; a name that does not resolve is the phone's network.
        for (failure in listOf(IOException("timeout"), UnknownHostException("x"))) for (request in listOf(EduPageRequest.timetablePage, EduPageRequest.timetableList(2026)))
            error { client(FakeWire { throw failure }).send(request) } shouldBe EduPageError.Unreachable
        for ((status, first, later) in listOf(
            Triple(404, EduPageError.SchoolNotFound, EduPageError.Unreadable), Triple(503, EduPageError.Unreachable, EduPageError.Unreachable),
            Triple(429, EduPageError.Unreachable, EduPageError.Unreachable), Triple(403, EduPageError.Unreadable, EduPageError.Unreadable),
        )) {
            val wire = FakeWire { status(status) }
            error { client(wire).send(EduPageRequest.timetablePage) } shouldBe first
            error { client(wire).send(EduPageRequest.timetableList(2026)) } shouldBe later
        }
        expect(error { client(FakeWire { throw CancellationException() }).send(EduPageRequest.timetablePage) } is CancellationException)
    }

    @Test fun aDeadSessionIsReportedOnlyWhenSignedIn() = runTest {
        val toLogin = FakeWire { status(302, "https://school-a.edupage.org/login/") }
        error { client(toLogin, "CANARY-session-1").send(EduPageRequest.grades("P1")) } shouldBe EduPageError.SessionExpired
        toLogin.requests.size shouldBe 1
        error { client(FakeWire { answer("notlogged") }, "s").send(EduPageRequest.timetableList(2026)) } shouldBe EduPageError.SessionExpired
        client(FakeWire { answer("notlogged") }).send(EduPageRequest.timetableList(2026))
    }

    @Test fun requestsKeepAPause() = runTest {
        val client = EduPageClient(school, FakeWire.published())
        client.send(listOf(EduPageRequest.timetablePage, EduPageRequest.timetableList(2026), EduPageRequest.timetableList(2026)))
        currentTime shouldBe 500
        client.requestCount shouldBe 3
    }
}

class EduPageConnectingTests {
    @Test fun publishedSchoolToPreviewWithChanges() = runTest {
        val wire = FakeWire.published()
        val steps = connecting(wire)
        steps.openSchool(monday)
        expect(steps.flow.step == Step.ChooseClass && steps.error == null)
        expect(wire.requests.size == 3 && wire.routes[0] == "/timetable/")
        val (done, preview) = previewed()
        expect(done.flow.step == Step.Preview && preview.snapshot.timetable!!.lessons.isNotEmpty())
        expect(preview.snapshot.changes != null && preview.snapshot.grades == null && preview.leftOutSignedIn == 0)
    }

    @Test fun invalidUnknownPrivateAndNothingPublished() = runTest {
        suspend fun opened(wire: FakeWire, school: String = "school-a") = connecting(wire, school).also { it.openSchool(monday) }
        opened(FakeWire.published(), "not a school!").error shouldBe EduPageError.InvalidSchool
        val missing = FakeWire { status(302, "https://www.edupage.org/") }
        opened(missing, "nope").error shouldBe EduPageError.SchoolNotFound
        missing.requests.size shouldBe 1
        opened(FakeWire.published("private-list")).let { expect(it.flow.step == Step.SignInRequired && it.error == null) }
        opened(FakeWire.published("hidden-list")).flow.step shouldBe Step.NothingPublished
    }

    @Test fun aBrokenWeekOfChangesLeavesOnlyTheChangesOut() = runTest {
        val (_, preview) = previewed(FakeWire.published { if ("curentttGetData" in it.route) status(503) else null })
        expect(preview.snapshot.changes == null && preview.snapshot.timetable!!.lessons.isNotEmpty())
    }

    @Test fun wrongPasswordSendsOneRequestAndForgetsIt() = runTest {
        for ((body, expected) in listOf("""{"users":[]}""" to EduPageError.WrongPassword, """{"captcha":true}""" to EduPageError.Captcha)) {
            val wire = FakeWire { answer(body) }
            val steps = connecting(wire).also { it.keepsLogin = true }
            steps.signIn("pupil", password)
            expect(steps.error == expected && wire.requests.size == 1 && steps.login == null, steps.error)
        }
    }

    /** What an unexpected answer trips inside a reader is an error on the screen, never a crash. */
    @Test fun aStrangeFailureIsUnreadable() = runTest {
        val steps = connecting(FakeWire { throw IllegalStateException("CANARY") })
        steps.openSchool(monday)
        steps.error shouldBe EduPageError.Unreadable
    }

    @Test fun signInWithSecondFactorConfirmedInTheApp() = runTest {
        var polls = 0
        val wire = FakeWire { request ->
            val path = request.route
            when {
                path == "/login/mauth" -> answer(users("CANARY-session-1", factor = true))
                "akcia=getToken" in path -> answer("""{"token":"CANARY-token-1"}""")
                "akcia=login" in path && polls == 0 -> answer("""{"status":"OK","need2fa":"1"}""", "PHPSESSID" to "CANARY-session-2")
                path == "/login/twofactor" -> answer("""<script>var props = {"deviceNames":["Phone"],"email":"p***@x.example"};</script>""")
                "sendEmail" in path -> answer("""{"status":"OK"}""")
                "checkIfConfirmed" in path -> answer(if (++polls < 3) """{"status":"wait"}""" else """{"status":"ok","data":"CANARY-2fa-1"}""")
                "akcia=login" in path -> answer("""{"status":"OK"}""")
                else -> status(404)
            }
        }
        val steps = connecting(wire)
        steps.keepsLogin = true   // "Stay signed in" on: the password is handed over at the end
        steps.signIn("pupil", password)
        steps.flow.step shouldBe Step.SecondFactor(EduPageSignIn.SecondFactor(listOf("Phone"), "p***@x.example"))
        wire.requests[1].cookie shouldBe null   // the web login starts without the mobile login's session
        // The code was asked, then Back and a new sign-in: the new page has no code field and waits for the app again.
        expect(steps.sendEmailCode() == null && steps.emailCodeSent && steps.copy().emailCodeSent)
        steps.signIn("pupil", password)
        expect(!steps.emailCodeSent && steps.waitsForApp)
        steps.waitForConfirmation()
        expect(steps.flow.step == Step.ChooseParts && polls == 3 && steps.error == null)
        currentTime shouldBe 9000
        steps.session?.value shouldBe "CANARY-session-2"
        // The confirmation secret went only into the finishing request.
        wire.requests.map { "CANARY-2fa-1" in String(it.body ?: ByteArray(0)) } shouldBe List(wire.requests.size - 1) { false } + true
        "$steps ${steps.flow} ${steps.account} ${wire.requests}".let { expect("CANARY" !in it && "PERSON" !in it) }
        val login = steps.login!!
        expect(login.password.value == "CANARY-password-1" && "CANARY" !in "$login ${login.password}")
    }

    @Test fun secondFactorByEmailAndExpiry() = runTest {
        val wire = FakeWire {
            when {
                "sendEmail" in it.route -> answer("""{"status":"wait","data":{"retryInSeconds":30}}""")
                "checkIfConfirmed" in it.route -> answer("""{"status":"wait"}""")
                "akcia=login" in it.route -> answer("""{"status":"OK","session":"CANARY-session-3"}""")
                else -> status(404)
            }
        }
        val steps = EduPageConnecting(wire, EduPageFlow(school, null, emptySet()), pause = Duration.ZERO)
        expect(steps.sendEmailCode() == 30 && !steps.emailCodeSent)
        steps.waitForConfirmation()
        expect(steps.error == EduPageError.SecondFactorExpired && wire.routes.count { "checkIfConfirmed" in it } == 100)
        steps.confirm(" 123456 ")
        expect("%22t2fasec%22%3A%22123456%22" in String(wire.requests.last().body!!))
    }

    /** The code field shows only after the code was really sent: not when the request failed. */
    @Test fun emailCodeFieldOnlyAfterTheCodeWasSent() = runTest {
        var tries = 0   // the first answer is broken, the second sends the code
        val wire = FakeWire { if ("sendEmail" in it.route) answer(if (++tries == 1) """{"status":"error"}""" else """{"status":"OK"}""") else status(404) }
        val steps = EduPageConnecting(wire, EduPageFlow(school, null, emptySet()), pause = Duration.ZERO)
        expect(steps.sendEmailCode() == null && steps.error != null && !steps.emailCodeSent)
        expect(steps.sendEmailCode() == null && steps.error == null && steps.emailCodeSent)
    }

    /** EduPage asks to wait before it sends the e-mail code; the confirmation in the EduPage app still counts. Without the app there is nothing to wait for. */
    @Test fun afterAWaitTheAppConfirmationStillCounts() = runTest {
        for (devices in listOf("\"Phone\"", "")) {
            var polls = 0
            val steps = connecting(FakeWire {
                val path = it.route
                when {
                    path == "/login/mauth" -> answer(users("CANARY-session-1", factor = true))
                    "akcia=getToken" in path -> answer("""{"token":"CANARY-token-1"}""")
                    "akcia=login" in path && polls == 0 -> answer("""{"status":"OK","need2fa":"1"}""", "PHPSESSID" to "CANARY-session-2")
                    path == "/login/twofactor" -> answer("""<script>var props = {"deviceNames":[$devices],"email":"p***@x.example"};</script>""")
                    "sendEmail" in path -> answer("""{"status":"wait","data":{"retryInSeconds":30}}""")
                    "checkIfConfirmed" in path -> answer(if (++polls < 2) """{"status":"wait"}""" else """{"status":"ok","data":"CANARY-2fa-1"}""")
                    "akcia=login" in path -> answer("""{"status":"OK"}""")
                    else -> status(404)
                }
            })
            steps.waitsForApp shouldBe false
            steps.signIn("pupil", password)
            steps.sendEmailCode() shouldBe 30
            steps.waitsForApp shouldBe devices.isNotEmpty()   // still the page that waits for the app
            if (devices.isEmpty()) continue
            steps.waitForConfirmation()
            expect(steps.error == null && steps.flow.step == Step.ChooseParts && !steps.waitsForApp)
        }
    }

    /** A wrong code keeps the sign-in: with the right one "Stay signed in" still works. */
    @Test fun aWrongCodeCanBeTypedAgain() = runTest {
        val wire = FakeWire {
            when {
                it.route == "/login/mauth" -> answer(users("CANARY-session-1", factor = true))
                "akcia=getToken" in it.route -> answer("""{"token":"t"}""")
                it.route == "/login/twofactor" -> answer("""var props = {"deviceNames":[],"email":"p***@x.example"};""")
                "akcia=login" in it.route -> String(it.body!!).let { body ->
                    if ("t2fasec" !in body) answer("""{"status":"OK","need2fa":"1"}""")
                    else if ("111111" in body) answer("""{"status":"error","error":"wrong password"}""") else answer("""{"status":"OK","session":"CANARY-session-3"}""")
                }
                else -> status(404)
            }
        }
        val steps = connecting(wire).also { it.keepsLogin = true }
        steps.signIn("pupil", password)
        steps.confirm("111111")
        expect(steps.error != null && steps.flow.step is Step.SecondFactor)
        steps.confirm("222222")
        expect(steps.error == null && steps.flow.step == Step.ChooseParts && steps.session?.value == "CANARY-session-3" && steps.login != null)
    }

    /** Back and Cancel: the caller works on a copy, which goes with it. */
    @Test fun cancellingStopsEveryStepAndChangesNothing() = runTest {
        val silent = FakeWire { awaitCancellation() }
        val before = connecting(silent)
        val steps = listOf<suspend (EduPageConnecting) -> Unit>(
            { it.openSchool(monday) }, { it.signIn("n", password) },
            { it.flow = it.flow.withSchoolInput("www.skolka.example"); it.openSchool(monday) },
        )
        for (step in steps) {
            val copy = before.copy()
            val job = launch { step(copy) }
            runCurrent()
            val sent = silent.requests.size
            expect(sent > 0)
            job.cancelAndJoin()
            expect(silent.requests.size == sent && before.error == null && before.flow.school == null && before.login == null)
        }
    }

    /** The same for the steps after the school is open: cut in the middle, when the copy has already changed, the original is as before and can go on. */
    @Test fun cancellingALaterStepLeavesTheOriginalUnchanged() = runTest {
        var hangsAt: String? = null
        val wire = FakeWire.published { request ->
            if (hangsAt?.let { it in request.route } == true) awaitCancellation()
            when {
                "checkIfConfirmed" in request.route -> answer("""{"status":"ok","data":"CANARY-2fa-1"}""")
                "akcia=login" in request.route -> answer("""{"status":"OK","session":"CANARY-session-3"}""")
                else -> null
            }
        }
        val factor = EduPageConnecting(wire, EduPageFlow(school, null, emptySet()), pause = Duration.ZERO)
        val opened = previewed(wire).first
        opened.flow = opened.flow.withParts(opened.flow.parts + Part.changes)
        for ((route, original, step) in listOf<Triple<String, EduPageConnecting, suspend (EduPageConnecting) -> Unit>>(
            Triple("akcia=login", factor) { it.waitForConfirmation() },   // confirmed in the app, the finishing request is cut
            Triple("regularttGetData", opened) { it.readTimetable(monday) },   // the list arrived, the timetable is cut
            Triple("curentttGetData", opened) { it.preview(monday) },
        )) {
            fun state() = listOf(original.flow, original.error, original.account, original.login, original.found, original.session)
            val before = state()
            hangsAt = route
            val job = launch { step(original.copy()) }
            advanceTimeBy(4000)
            runCurrent()
            val sent = wire.requests.size
            expect(route in wire.routes.last(), "$route ${wire.routes.last()}")
            job.cancelAndJoin()
            expect(job.isCancelled && wire.requests.size == sent && state() == before, route)
            hangsAt = null
            step(original)
            expect(original.error == null, "$route ${original.error}")
        }
    }

    /** A cut request goes on as a cancellation from every step; it is never an error on the screen. */
    @Test fun cancellingStopsEveryStep() = runTest {
        val flow = previewed().first.flow
        val steps = mapOf<String, suspend (EduPageConnecting) -> Unit>(
            "open" to { it.openSchool(monday) }, "sign in" to { it.signIn("n", password) }, "code" to { it.sendEmailCode() }, "confirm" to { it.confirm("1") },
            "read" to { it.readTimetable(monday) }, "wait" to { it.waitForConfirmation() }, "preview" to { it.preview(monday) },
        )
        for ((name, step) in steps) {
            val cut = FakeWire { throw CancellationException() }
            val connecting = EduPageConnecting(cut, flow, pause = Duration.ZERO)
            expect(error { step(connecting) } is CancellationException && connecting.error == null && cut.requests.size == 1, name)
        }
    }

    @Test fun parentAccountsGetOnlyTheTimetable() = runTest {
        val wire = FakeWire.published { if (it.route == "/login/mauth") answer(users("s", "Rodic5", role = "Rodic")) else null }
        val steps = connecting(wire)
        steps.signIn("parent", password)
        expect(steps.isParent && steps.flow.step == Step.ChooseParts)
        steps.confirmParts(monday)
        expect(steps.flow.parts == setOf(Part.timetable, Part.changes) && steps.flow.step == Step.ChooseClass)
        steps.chooseFirstGroups()
        steps.confirmGroups(monday)
        steps.preview(monday)!!.snapshot.grades shouldBe null
        expect(wire.routes.none { it.startsWith("/znamky") || it.startsWith("/exam") || "switchchild" in it })
    }
}

class EduPageRefreshTests {
    private val login = EduPageLogin("pupil", password)
    private suspend fun connection(parts: Set<Part> = setOf(Part.timetable, Part.changes), isSignedIn: Boolean = false): EduPageConnection {
        val (steps, preview) = previewed()
        return EduPageConnection(school, steps.flow.selection!!, account.takeIf { isSignedIn }, parts, isSignedIn, preview.snapshot, start)
    }
    private suspend fun run(connection: EduPageConnection, wire: EduPageWire, session: String? = null, login: EduPageLogin? = null) =
        EduPageRefresh.run(connection, wire, session?.let(::EduPageSecret), login, monday, Duration.ZERO)
    private fun EduPageConnection.applied(result: EduPageRefresh.Result, at: Instant = start) = recorded(result, CalendarLinkApply.applied, at).connection

    @Test fun refreshReadsTheSameScopeAgain() = runTest {
        val connection = connection()
        val result = run(connection, FakeWire.published())
        expect(result.snapshot == connection.previous && result.newSession == null && result.snapshot.scope == connection.scope)
    }

    @Test fun refreshProblems() = runTest {
        val connection = connection()
        problem { run(connection, FakeWire.published("private-list")) } shouldBe Problem.schoolPrivate
        problem { run(connection, FakeWire.published("hidden-list")) } shouldBe Problem.nothingPublished
        problem { run(connection.copy(selection = connection.selection.copy(className = "9.Z")), FakeWire.published()) } shouldBe Problem.classNotFound
        val renamed = connection.selection.copy(groups = connection.selection.groups.mapValues { "Group Z" })
        problem { run(connection.copy(selection = renamed), FakeWire.published()) } shouldBe Problem.groupsChanged
        // Also a name that does not resolve, and a 404: a problem that is retried, not a school that is gone for good.
        for (wire in listOf(FakeWire { throw IOException() }, FakeWire { throw UnknownHostException() }, FakeWire { status(404) }))
            problem { run(connection, wire) } shouldBe Problem.unreachable
        expect(!Problem.unreachable.pausesRefresh)
    }

    /** A dead session: one sign-in with the saved password, never more; none when EduPage refused it before (S5). */
    @Test fun deadSessionSignsInAtMostOnce() = runTest {
        val connection = connection(isSignedIn = true)
        // The first list request finds the session dead; after the new sign-in everything works.
        var isDead = true
        val wire = FakeWire.published {
            if (it.route == "/login/mauth") { isDead = false; answer(users("CANARY-session-new")) }
            else if ("getTTViewerData" in it.route && isDead) status(302, "/login/") else null
        }
        val result = run(connection, wire, "CANARY-session-old", login)
        expect(result.newSession?.value == "CANARY-session-new" && wire.logins == 1 && !result.stopAutoSignIn)
        // Always dead with a session: exactly one sign-in; then the published timetable without it.
        fun always(list: String, login: String) = FakeWire.published(list) {
            if (it.route == "/login/mauth") answer(login) else if ("getTTViewerData" in it.route && it.hasSession) status(302, "/login/") else null
        }
        val dead = always("school-a-list", users("new"))
        val fallback = run(connection, dead, "s", login)
        expect(fallback.partsProblem == Problem.signInForParts && fallback.newSession == null && !fallback.passwordRefused && fallback.stopAutoSignIn)
        dead.logins shouldBe 1
        // A refused password: one request, then nothing until the user signs in; the published timetable still comes.
        val refusing = always("school-a-list", """{"users":[]}""")
        val refused = run(connection, refusing, "s", login)
        expect(refused.passwordRefused && refused.partsProblem == Problem.signInForParts)
        val blocked = connection.applied(refused)
        expect(blocked.autoSignInBlocked && !blocked.isPaused)
        run(blocked, refusing, "s", login)
        refusing.logins shouldBe 1
        // A private school: no published timetable to fall back on, so the refused password (or "sign in again") stands.
        problem { run(connection, always("private-list", """{"users":[]}"""), "s", login) } shouldBe Problem.passwordRefused
        problem { run(connection, always("private-list", users("new")), "s") } shouldBe Problem.sessionExpired
    }

    /** S5: a second factor, an unknown account or a fresh session dead on the grades page: the password goes once, then the app waits for the user. */
    @ParameterizedTest @ValueSource(strings = ["factor", "other", "dead"])
    fun failedAutoSignInIsNotRepeated(case: String) = runTest {
        var connection = connection(Part.entries.toSet(), isSignedIn = true)
        val wire = FakeWire.published {
            if (it.route == "/login/mauth") answer(users("n", id = if (case == "other") "Other" else "Student1", factor = case == "factor"))
            else if (it.route.startsWith("/znamky")) status(302, "/login/") else null   // every session dead there
        }
        for (round in 1..3) {
            val now = hours(7.0 * round)
            expect(connection.isDue(now))
            val result = run(connection, wire, "dead", login)
            expect(result.partsProblem == Problem.signInForParts && result.snapshot.timetable!!.lessons.isNotEmpty())
            connection = connection.applied(result, now)
        }
        expect(wire.logins == 1 && connection.autoSignInBlocked && !connection.isPaused)
        expect(!connection.signedIn(account, true).autoSignInBlocked)
    }

    /** A dead session on the grades page still brings the published timetable; grades stay as they are, and the problem does not pause refreshing. */
    @Test fun deadSessionOnGradesKeepsThePublishedTimetable() = runTest {
        val connection = connection(Part.entries.toSet(), isSignedIn = true)
        val wire = FakeWire.published { if (it.route.startsWith("/znamky")) status(302, "/login/") else null }
        val result = run(connection, wire, "s")
        expect(result.partsProblem == Problem.signInForParts && result.snapshot.grades == null && result.snapshot.tasks == null)
        expect(result.snapshot.timetable!!.lessons.isNotEmpty() && wire.requests.last().cookie != "PHPSESSID=s")
        connection.applied(result).let { expect(it.problem == Problem.signInForParts && !it.isPaused && it.isDue(hours(7.0))) }
    }

    /** A session that is gone from the phone: the same way as a dead one. */
    @Test fun missingSessionKeepsThePublishedTimetable() = runTest {
        val wire = FakeWire.published()
        val result = run(connection(Part.entries.toSet(), isSignedIn = true), wire)
        expect(result.partsProblem == Problem.signInForParts && result.snapshot.grades == null && wire.requests.none { it.hasSession })
        // With a saved password: the one automatic sign-in.
        val renewed = run(connection(isSignedIn = true), FakeWire.published { if (it.route == "/login/mauth") answer(users("CANARY-session-new")) else null }, login = login)
        expect(renewed.newSession?.value == "CANARY-session-new" && renewed.partsProblem == null)
    }

    /** Signed in again and the school still says `asklogin`: this account has no timetable (an own message, no loop). */
    @Test fun signedInButStillPrivate() = runTest {
        val wire = FakeWire.published("private-list") { if (it.route == "/login/mauth") answer(users("new")) else null }
        problem { run(connection(isSignedIn = true), wire, "old", login) } shouldBe Problem.accountNoTimetable
        expect(Problem.accountNoTimetable.pausesRefresh)
    }

    @Test fun policyFileAndCanaries() = runTest {
        val fresh = connection()
        expect(!fresh.isDue(hours(5.0)) && fresh.isDue(hours(6.1)))
        val failed = fresh.failed(Problem.unreachable, hours(7.0))
        expect(!failed.isDue(hours(7.5)) && failed.isDue(hours(8.1)))
        val thrice = failed.failed(Problem.unreachable, start).failed(Problem.unreachable, start)
        expect(thrice.isPaused && !thrice.isDue(hours(100.0)))
        thrice.succeeded(start, thrice.previous!!, thrice.selection).failed(Problem.groupsChanged, start).let { expect(it.isPaused && it.failures == 0) }
        // S13: the file holds its fixed keys and no secret.
        val full = failed.copy(account = account)
        val json = TabulaJSON.encode(full)
        (TabulaJSON.parse(json) as JSONValue.Object).members.keys shouldBe
            setOf("school", "selection", "account", "parts", "staySignedIn", "autoSignInBlocked", "lastSuccess", "lastAttempt", "failures", "problem", "previous")
        TabulaJSON.decode(EduPageConnection, json) shouldBe full
        expect("PERSON" !in full.toString() && "school-a" !in full.toString())
        // Delete: nothing from EduPage stays in the snapshot that removes it.
        val graded = full.previous!!.copy(grades = SchoolPart(listOf(SchoolGrade("g", "Maths", "CANARY-grade", 100, 100, monday))))
        val emptied = EduPageConnection.emptied(graded)
        expect(emptied.timetable!!.lessons.isEmpty() && emptied.changes!!.items.isEmpty() && emptied.grades!!.items.isEmpty())
        EduPageConnection.withoutSignedInParts(graded).grades!!.items shouldBe emptyList()
        EnglishCatalog.missing(Problem.entries.map { it.l10nKey }) shouldBe emptyList()
    }

    @Test fun whatIsRecorded() = runTest {
        val connection = connection()
        val result = EduPageRefresh.Result(connection.previous!!, connection.selection)
        val failed = connection.failed(Problem.unreachable, hours(1.0))
        failed.recorded(result, CalendarLinkApply.suspicious, hours(2.0)).let { expect(it.asksUser && it.connection.failures == 1 && it.connection.lastSuccess == start) }
        failed.recorded(result, CalendarLinkApply.applied, hours(2.0)).let { expect(!it.asksUser && it.connection.failures == 0 && it.connection.problem == null) }
        val refused = EduPageRefresh.Result(connection.previous, connection.selection, passwordRefused = true)
        for (applied in CalendarLinkApply.entries) expect(connection.recorded(refused, applied, start).connection.autoSignInBlocked, applied)
    }

    /** Sign Out with Keep: the grades, homework and tests are the user's own from then on, so the snapshot forgets them. */
    @Test fun signOutKeepForgetsTheSignedInParts() = runTest {
        val connection = connection(Part.entries.toSet(), isSignedIn = true)
        val out = connection.copy(previous = connection.previous!!.copy(grades = SchoolPart(emptyList()), tasks = SchoolPart(emptyList()), exams = SchoolPart(emptyList()))).signedOut()
        expect(out.previous!!.let { it.grades == null && it.tasks == null && it.exams == null && it.timetable != null })
        expect(out.account == null && !out.staySignedIn && out.parts == setOf(Part.timetable, Part.changes))
    }

    /**
     * A refresh that could not read a part (a week of changes failed) keeps that part of `previous`, so a school change the user deleted does not come back
     * at the next full read.
     */
    @Test fun aDeletedChangeStaysDeletedAcrossAnUnreadRefresh() {
        val full = snapshot("school-a|class:1.A").copy(
            changes = SchoolPart(listOf(SchoolChange("x", monday.adding(days = 1), SchoolChange.Kind.cancel, lessonID = "a")), LocalDateRange(monday, monday.adding(days = 13))),
        )
        val unread = full.copy(changes = null)
        val changeID = SchoolSyncPlanner.id<ScheduleOverride>("change", "x", "edupage", full.scope)
        var db = apply(DatabaseMutation.applySchoolSync(null, full, today = monday), SampleScenarios.secondary().database)
        db = apply(DatabaseMutation.delete(changeID), db)
        db = apply(DatabaseMutation.applySchoolSync(full, unread, today = monday), db)
        val connection = EduPageConnection(school, EduPageBase.Selection("1.A"), null, setOf(Part.timetable, Part.changes), false, full, start)
            .succeeded(start, unread, EduPageBase.Selection("1.A"))
        connection.previous!!.changes shouldBe full.changes
        db = apply(DatabaseMutation.applySchoolSync(connection.previous, full, today = monday), db)
        db.overrides.first { it.id == changeID }.isDeleted shouldBe true
    }
}

/** One Tuesday lesson, and [grades] as "Test g1", "Test g2" …; null = not read. */
private fun snapshot(scope: String, grades: List<String>? = null) = SchoolSnapshot(
    "edupage", scope, scope, listOf(SchoolSubject("m", "Maths")),
    SchoolTimetable(listOf(SchoolPeriod("1", "1", time("08:00"), time("08:45"))), Weekday.workweek, lessons = listOf(SchoolLesson("a", "m", Weekday.tuesday, periodID = "1", room = "R1"))),
    grades = grades?.let { ids -> SchoolPart(ids.map { SchoolGrade(it, "m", "Test $it", 100, date = monday) }) },
)

/** Change Class (`applySchoolSync` with `retiring`). */
class EduPageChangeClassTests {
    private val a = snapshot("school-a|class:1.A", listOf("g1", "g2"))
    private val first = apply(DatabaseMutation.applySchoolSync(null, a, today = monday), SampleScenarios.secondary().database)
    private val old = SchoolSyncPlanner.timetableID("edupage", a.scope)
    private fun sk.simondev.tabula.core.model.TabulaDatabase.tests() = grades.filter { !it.isDeleted && it.title.startsWith("Test") }

    /** The same pupil's grades are never imported twice; a grade the user touched stays. */
    @Test fun changeClassRetiresTheOldGrades() {
        first.tests().size shouldBe 2
        val touched = apply(DatabaseMutation.upsert(first.tests().first { it.title == "Test g2" }.copy(weightHundredths = 200)), first)
        val b = snapshot("school-a|class:1.B", listOf("g1", "g2"))
        apply(DatabaseMutation.applySchoolSync(null, b, retiring = a, replacing = old, confirmed = true, today = monday), touched).tests().size shouldBe 3
        // The old timetable was deleted by the user: nothing left to retire, the new class comes all the same.
        val deleted = apply(DatabaseMutation.delete(old), first)
        val added = apply(DatabaseMutation.applySchoolSync(null, b, retiring = a, confirmed = true, today = monday), deleted)
        expect(added.timetables.any { it.id == SchoolSyncPlanner.timetableID("edupage", b.scope) && !it.isDeleted })
    }

    /** Only what the new connection reads is retired: grades it does not read (not signed in, a parent, the part off) stay. */
    @Test fun changeClassKeepsGradesItDoesNotRead() {
        val b = snapshot("school-a|class:1.B")
        apply(DatabaseMutation.applySchoolSync(null, b, retiring = a, confirmed = true, today = monday), first).tests().size shouldBe 2
    }
}

/** The review's findings about the connect steps. */
class EduPageReviewTests {
    /** Another school after Back starts from the class list again; nothing of the old school stays. */
    @Test fun newSchoolStartsAgain() = runTest {
        val steps = connecting(FakeWire.published { if (it.route == "/login/mauth") answer(users("CANARY-session-1")) else null })
        steps.keepsLogin = true
        steps.signIn("pupil", password)
        steps.confirmParts(monday)
        steps.chooseFirstGroups()
        steps.flow = steps.flow.withSchoolInput("school-b")
        steps.openSchool(monday)
        expect(steps.flow.step == Step.ChooseClass && steps.flow.selection == null && steps.flow.school?.subdomain == "school-b")
        expect(!steps.isSignedIn && steps.session?.value == "CANARY-visitor" && steps.login == null)
    }

    /** Back from a school that was opened, another one typed, and straight to Sign In: the password goes only to the one typed last. */
    @Test fun signInGoesToTheSchoolTypedLast() = runTest {
        val wire = FakeWire.published { if (it.route == "/login/mauth") answer(users("s", school = "school-b")) else null }
        val steps = connecting(wire)
        steps.openSchool(monday)
        steps.chooseFirstGroups()
        steps.flow = steps.flow.withSchoolInput("school-b")
        expect(steps.flow.school == null)
        steps.signIn("pupil", password)
        wire.requests.filter { it.method == "POST" && "login" in it.route }.map { it.host } shouldBe listOf("school-b.edupage.org")
        expect(steps.flow.step == Step.ChooseParts && steps.flow.selection == null)
    }

    /** The same with a website (it is looked up first) or nonsense typed over the opened school: no password goes out. */
    @Test fun signInWithAWebsiteTypedOverAnOpenedSchoolSendsNoPassword() = runTest {
        val wire = FakeWire.published()
        val steps = connecting(wire)
        steps.openSchool(monday)
        for (typed in listOf("www.demo-site.example", "not a school", "")) {
            steps.flow = steps.flow.withSchoolInput(typed)
            steps.signIn("pupil", password)
            expect(wire.requests.none { "login" in it.route || "CANARY" in String(it.body ?: ByteArray(0)) }, typed)
        }
    }

    /** A login answer for another school than the one typed is confirmed by the user before anything goes there. */
    @Test fun anotherSchoolIsConfirmedFirst() = runTest {
        val wire = FakeWire { answer(users("s", school = "school-z", factor = true)) }
        val steps = connecting(wire)
        steps.signIn("pupil", password)
        expect(steps.flow.step == Step.ChooseAccount && wire.requests.size == 1)
    }

    /** Without "Stay signed in" the password is gone as soon as the sign-in no longer needs it. */
    @Test fun passwordGoesAfterUse() = runTest {
        val steps = connecting(FakeWire { answer(users("s")) })
        steps.signIn("pupil", password)
        expect(steps.flow.step == Step.ChooseParts && steps.login == null)
    }
}

/** The made-up school of the screenshot routes reaches every screen they show. */
class EduPageFixtureTests {
    private fun steps(mode: Mode, school: String = EduPageFixtureWire.school) = connecting(EduPageFixtureWire(mode, Duration.ZERO), school)

    @Test fun publishedToPreview() = runTest {
        // A pasted full address works as well as the name alone.
        val pasted = steps(Mode.published, " https://${EduPageFixtureWire.school}.edupage.org/timetable/view.php?num=1#x ")
        pasted.openSchool(monday)
        expect(pasted.flow.step == Step.ChooseClass && pasted.flow.school?.subdomain == EduPageFixtureWire.school)
        val steps = steps(Mode.published)
        steps.openSchool(monday)
        expect(steps.flow.step == Step.ChooseClass && steps.flow.classes.size == 6)
        steps.flow = steps.flow.chooseClass("c1")
        expect(steps.flow.step == Step.ChooseGroups && steps.flow.divisions.size == 2)
        // Section titles: the subjects each split is about.
        steps.flow.divisions.map(steps.flow::subjects) shouldBe listOf(listOf("Chemistry"), listOf("English"))
        steps.chooseFirstGroups()
        steps.confirmGroups(monday)
        expect(steps.flow.step == Step.Preview && steps.flow.selection?.weekAnchor != null && steps.error == null)
        val preview = steps.preview(monday)!!
        expect(preview.snapshot.timetable!!.lessons.size > 20 && preview.snapshot.changes!!.items.isNotEmpty())
        val week = steps(Mode.noDatedWeeks)
        week.openSchool(monday)
        week.flow = week.flow.chooseClass("c1")
        week.confirmGroups(monday)
        week.flow.step shouldBe Step.ChooseWeek
    }

    @Test fun closedErrorsAndSignIn() = runTest {
        for ((mode, step) in listOf(Mode.privateSchool to Step.SignInRequired, Mode.nothingPublished to Step.NothingPublished))
            steps(mode).also { it.openSchool(monday) }.flow.step shouldBe step
        for ((mode, error) in listOf(Mode.notFound to EduPageError.SchoolNotFound, Mode.offline to EduPageError.Unreachable))
            steps(mode).also { it.openSchool(monday) }.error shouldBe error
        suspend fun signedIn(mode: Mode) = steps(mode).also { it.signIn("alex", password) }
        signedIn(Mode.wrongPassword).error shouldBe EduPageError.WrongPassword
        signedIn(Mode.captcha).error shouldBe EduPageError.Captcha
        signedIn(Mode.secondFactor).flow.step shouldBe Step.SecondFactor(EduPageSignIn.SecondFactor(listOf("Pixel"), "a***@example.org"))
        signedIn(Mode.twoAccounts).let { expect(it.flow.step == Step.ChooseAccount && it.flow.accounts.size == 2) }
        val one = signedIn(Mode.published)
        one.flow.step shouldBe Step.ChooseParts
        one.confirmParts(monday)
        one.flow = one.flow.chooseClass("c2")
        val snapshot = one.preview(monday)!!.snapshot
        listOf(snapshot.grades, snapshot.tasks, snapshot.exams).map { it!!.items.size } shouldBe listOf(1, 1, 1)
    }
}

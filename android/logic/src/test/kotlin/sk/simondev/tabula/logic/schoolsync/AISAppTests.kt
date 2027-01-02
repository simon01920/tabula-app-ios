package sk.simondev.tabula.logic.schoolsync

import java.time.Instant
import kotlin.time.Duration
import kotlin.time.toJavaDuration
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.ais.*
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.schedule.SubjectCredits
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.logic.EnglishCatalog
import sk.simondev.tabula.logic.state.DatabaseMutation

/**
 * SCHOOL_SYNC_AIS app layer, SECURITY_REQUIREMENTS S2–S7, S12, S13, S15: the connect steps, the refresh, pacing, the web-view policy and gate, the connection
 * file, subject matches, problems, refusals and the Report text, on the made-up universities of [AISFixtureWire]. No network; time is a fake clock.
 */
class AISAppTests {
    private val today = date("2027-01-13")
    private val ais2 = AISFixtureWire.ais2
    private val uis = AISFixtureWire.uis
    private val all = AISPart.entries.toSet()
    private val now: Instant = Fixture.utc("2027-01-13", "08:00")

    /** A clock that moves only when the client sleeps. */
    private class FakeClock {
        var now: Instant = Instant.ofEpochSecond(1_768_300_000)
        val slept = ArrayList<Duration>()
        fun sleep(duration: Duration) {
            slept += duration
            now += duration.toJavaDuration()
        }
    }

    private fun wire(mode: AISFixtureWire.Mode = AISFixtureWire.Mode.normal): FakeWire = AISFixtureWire(today, mode, Duration.ZERO).let { made -> FakeWire { made.send(it, AISClient.maxBytes) } }
    private fun client(university: AISUniversity, wire: EduPageWire = wire(), clock: FakeClock = FakeClock()) = AISClient(university, wire, now = { clock.now }, sleep = clock::sleep)
    private suspend fun signedIn(university: AISUniversity, wire: EduPageWire = wire(), clock: FakeClock = FakeClock()) =
        AISConnecting(client(university, wire, clock)).also { it.signedIn(listOf(AISFixtureWire.cookie(university))) shouldBe true }
    private fun connection(staySignedIn: Boolean = false, student: AISConnection.StudentPart? = null) =
        AISConnection(ais2.id, AISFixtureWire.study, null, "x", staySignedIn, all, null, SchoolSnapshot("ais2", "s", "x"), student, AISConnection.Status(now))
    private fun fails(problem: AISProblem, fields: List<String> = emptyList(), body: suspend () -> Unit) = failsWith(AISFailure(problem, fields)) { runBlocking { body() } }
    private val FakeWire.paths get() = routes.map { it.substringBefore('?') }

    private val own: EntityID<Timetable> = SchoolSyncPlanner.id("timetable", "own", "test", "t")
    private val programming: EntityID<Subject> = SchoolSyncPlanner.id("subject", "prog", "test", "t")
    private val meta = EntityMeta.created(at = HLCTimestamp(1_750_000_000_000, 0u, 1u))
    private val database = TabulaDatabase(
        settings = AppSettings(meta = EntityMeta.untouchedSingleton, profile = UserProfile.university, activeTimetableID = own),
        timetables = listOf(Timetable(own, meta, "Moje", timeStructure = TimeStructure.FreeForm(90))),
        subjects = listOf(Subject(programming, meta, own, "Programovanie 1", color = ColorValue(red = 40, green = 90, blue = 160))),
    )

    @Test fun ais2SignsInReadsAndDecodesEveryPart() = runBlocking<Unit> {
        val wire = wire()
        val steps = signedIn(ais2, wire)
        expect(steps.studies.size == 1 && steps.chosen == AISFixtureWire.study && steps.name == "Aplikovaná informatika")
        wire.paths shouldBe listOf("/ais/apps/student/sk/main.js", "/ais/rest/apps/get-access-token", "/ais/rest/portal/student-predmety/studia")
        steps.read(all, today)
        val result = steps.result(all, null, today)
        expect(result.timetable?.timetable?.lessons?.size == 4 && result.timetable.subjects.size == 3)
        result.student?.grades?.items?.map { it.title } shouldBe listOf("B")
        result.student?.exams?.items?.map { it.externalID } shouldBe listOf("T901")
        // The person's study ID is in no scope: a hash is.
        for (snapshot in listOf(result.timetable, result.student!!)) expect(AISFixtureWire.study !in snapshot!!.scope && snapshot.scope.startsWith(ais2.host + "|person:"))
        result.student.scope shouldBe AISConnection.studentScope(ais2, AISFixtureWire.study)
        // Nothing twice: a second read of the same parts asks nothing.
        val before = wire.requests.size
        steps.read(all, today)
        wire.requests.size shouldBe before
        // The token went along on every read after the hand-over, and the fixed header only to get-access-token.
        expect(wire.requests.drop(2).all { it.headers["AISAuth"] == AISFixtureWire.token && "X-Demo-Key" !in it.headers })
    }

    @Test fun uisSignsInAndReadsTheWeekAndItsDatedDays() = runBlocking<Unit> {
        val steps = signedIn(uis)
        expect(steps.studies.map { it.id } == listOf(AISFixtureWire.student) && steps.name == uis.name)
        steps.read(all, today)   // UIS: grades and exams are not read yet
        val result = steps.result(all, null, today)
        expect(result.timetable?.timetable?.lessons?.size == 3 && result.student == null)
        result.timetable?.changes?.items?.map { it.kind } shouldBe listOf(SchoolChange.Kind.cancelDay)
        AISPart.offered(AISProduct.uis) shouldBe listOf(AISPart.timetable)
    }

    @Test fun aSignInPageIsNotASession() = runBlocking<Unit> {
        val ended = wire(AISFixtureWire.Mode.sessionEnded)
        for (university in listOf(ais2, uis)) AISConnecting(client(university, ended)).signedIn(listOf(AISFixtureWire.cookie(university))) shouldBe false
        ended.requests.clear()
        AISConnecting(client(ais2, ended)).signedIn(emptyList()) shouldBe false   // no cookie: nothing is asked
        expect(ended.requests.isEmpty())
        // A refresh with an ended session says so (Sign In is offered), never signs in by itself.
        val client = client(ais2, ended).also { it.use(EduPageSecret(AISFixtureWire.ais2Session)) }
        fails(AISProblem.sessionExpired) { AISRefresh.read(connection(), client, today) }
    }

    @Test fun twoStudiesArePickedByTheStudentAndANewStudyIsAnotherPerson() = runBlocking<Unit> {
        val steps = signedIn(ais2, wire(AISFixtureWire.Mode.twoStudies))
        expect(steps.studies.map { it.id } == listOf(AISFixtureWire.study, AISFixtureWire.secondStudy) && steps.chosen == null)
        steps.studies.map { it.name } shouldBe listOf("Aplikovaná informatika", "Učiteľstvo matematiky")
        steps.chosen = AISFixtureWire.secondStudy
        steps.study?.sheet?.id shouldBe "ZL2027"
        // Bc. → Mgr.: the stored study is gone, the refresh says wrongPerson and reads nothing else.
        val wire = wire(AISFixtureWire.Mode.newStudy)
        val client = client(ais2, wire).also { it.use(EduPageSecret(AISFixtureWire.ais2Session)) }
        fails(AISProblem.wrongPerson) { AISRefresh.read(connection(), client, today) }
        expect("/ais/rest/apps/rozvrh/data" !in wire.paths)
    }

    @Test fun unknownAnswersAreRefusedWithTheirFieldNamesAndDoubtsAreListed() = runBlocking<Unit> {
        val steps = signedIn(ais2, wire(AISFixtureWire.Mode.unknownField))
        steps.read(setOf(AISPart.timetable), today)
        fails(AISProblem.unexpectedAnswer, listOf("(root).novyZoznam")) { steps.result(setOf(AISPart.timetable), null, today) }
        val doubtful = signedIn(ais2, wire(AISFixtureWire.Mode.uncertain))
        doubtful.read(setOf(AISPart.timetable), today)
        val result = doubtful.result(setOf(AISPart.timetable), null, today)
        expect(result.uncertainFields == listOf("data[].skupina") && result.timetable?.timetable?.lessons?.size == 4)
    }

    @Test fun oddWeeksAskOnceAndAgainForAnotherTerm() = runBlocking<Unit> {
        val steps = signedIn(ais2, wire(AISFixtureWire.Mode.oddWeeks))
        val parts = setOf(AISPart.timetable)
        steps.read(parts, today)
        fails(AISProblem.weekParityNeeded) { steps.result(parts, null, today) }
        // Answered without a new request (the answers are kept in memory).
        val answered = steps.result(parts, AISWeeks(today).anchor, today)
        answered.timetable?.timetable?.weekCycle?.length shouldBe 2
        val kept = AISWeeks(today).kept(answered.weekTerm)
        expect(kept.term != null && kept.kept("other") == kept && AISWeeks(null).kept("t").term == null)
        steps.result(parts, kept.anchor, today)
        fails(AISProblem.weekParityNeeded) { steps.result(parts, AISWeeks(today, "another term").anchor, today) }
        steps.result(parts, AISWeeks(null).anchor, today)
    }

    @Test fun theTimetableIsReadAtMostEveryFifteenMinutes() = runBlocking<Unit> {
        val clock = FakeClock()
        val wire = wire()
        val steps = signedIn(ais2, wire, clock)
        steps.read(setOf(AISPart.timetable), today)
        // Requests are spaced by the core's pacing (the fake clock moved only by the client's sleeps).
        expect(clock.slept.size >= 3)
        // The connect sheet says tooSoon; a refresh leaves the timetable out and reads the rest.
        clock.now = clock.now.plusSeconds(60)
        fails(AISProblem.tooSoon) { steps.client.fetch(steps.study!!, setOf(AISPart.timetable), today, skipsEarlyTimetable = false) }
        val refreshed = steps.client.fetch(steps.study!!, setOf(AISPart.timetable, AISPart.grades), today, skipsEarlyTimetable = true)
        expect(refreshed.timetable == null && refreshed.grades != null)
        clock.now = clock.now.plusSeconds(15 * 60)
        expect(steps.client.fetch(steps.study!!, setOf(AISPart.timetable), today, skipsEarlyTimetable = false).timetable != null)
        wire.paths.count { it == "/ais/rest/apps/rozvrh/data" } shouldBe 2
    }

    @Test fun theClientAsksOnlyTheListedAddressesOfItsOwnHost() {
        // A request the core built for another university never leaves this client.
        val wire = wire()
        fails(AISProblem.notAllowed) { client(uis, wire).send(AiS2.mainScriptRequest(ais2)) }
        // No session: nothing is sent.
        fails(AISProblem.sessionExpired) { client(ais2, wire).prove(stored = null) }
        fails(AISProblem.sessionExpired) { client(uis, wire).prove(stored = null) }
        expect(wire.requests.isEmpty())
        // Offline is unreachable, never an empty answer.
        fails(AISProblem.unreachable) { AISConnecting(client(ais2, wire(AISFixtureWire.Mode.offline))).signedIn(listOf(AISFixtureWire.cookie(ais2))) }
    }

    @Test fun theWebViewStaysOnTheUniversityAndTakesOnlyItsSessionCookie() {
        val comenius = AISUniversity.named("uniba")!!
        val upjs = AISUniversity.named("upjs")!!
        val stuba = AISUniversity.named("stuba")!!
        expect(AISSignInPolicy.allows("https://ais2.uniba.sk/ais/start.do", comenius))
        expect(AISSignInPolicy.allows("https://idp.uniba.sk/idp/profile/SAML2?a=b|c#x", comenius))   // listed sign-in host
        listOf(
            "http://ais2.uniba.sk/ais/start.do", "https://ais2.uniba.sk:8443/", "https://user@ais2.uniba.sk/", "https://ais2.uniba.sk.evil.example/",
            "https://evil.example/#ais2.uniba.sk", "https://idp.upjs.sk/", "https://uniba.sk/", "https://x.idp.uniba.sk/", "file:///etc/hosts", "about:blank", "", null,
        ).filter { AISSignInPolicy.allows(it, comenius) } shouldBe emptyList()
        AISSignInPolicy.allows("https://idp.uniba.sk/", upjs) shouldBe false   // no sign-in host listed there
        fun go(url: String, main: Boolean = true, link: Boolean = false) = AISSignInPolicy.navigation(url, main, link, upjs)
        go("https://www.upjs.sk/", link = true) shouldBe MAISSignInPolicy.Navigation.linkElsewhere
        go("https://sso.example/") shouldBe MAISSignInPolicy.Navigation.signInElsewhere
        go("https://ads.example/", main = false) shouldBe MAISSignInPolicy.Navigation.ignore
        expect(AISSignInPolicy.mayBeSignedIn("https://ais2.upjs.sk/ais/portal/index.do", upjs) && !AISSignInPolicy.mayBeSignedIn("https://ais2.upjs.sk/ais/login.do", upjs))
        AISSignInPolicy.mayBeSignedIn("https://idp.uniba.sk/ais/portal", comenius) shouldBe false   // never the sign-in host
        expect(AISSignInPolicy.mayBeSignedIn("https://is.stuba.sk/auth/", stuba) && !AISSignInPolicy.mayBeSignedIn("https://is.stuba.sk/system/login.pl", stuba))

        fun cookie(name: String, value: String, domain: String) = MAISSignInPolicy.Cookie(name, value, domain, "/", isSecure = true)
        fun session(university: AISUniversity, vararg cookies: MAISSignInPolicy.Cookie) = AISSignInPolicy.session(cookies.asList(), university)?.value
        session(stuba, cookie("UISAuth", "a", "is.stuba.sk"), cookie("JSESSIONID", "x", "is.stuba.sk")) shouldBe "a"
        session(stuba, cookie("UISAuth", "a", ".is.stuba.sk")) shouldBe "a"
        session(stuba, cookie("UISAuth", "a", ".stuba.sk")) shouldBe null   // parent domain
        session(comenius, cookie("JSESSIONID", "a", "idp.uniba.sk")) shouldBe null   // sign-in host
        session(stuba, cookie("UISAuth", "a", "is.stuba.sk"), cookie("UISAuth", "b", "is.stuba.sk")) shouldBe null
    }

    /** Android's cookie store only answers "name=value; …" for an address. What the policy learns from it, without a request. */
    @Test fun whatTheCookieStoreDoesNotSayIsFoundOut() {
        class Stored(val value: String, val domain: String = "", val path: String = "/", val name: String = "JSESSIONID")
        val comenius = AISUniversity.named("uniba")!!
        fun session(vararg stored: Stored): String? = AISSignInPolicy.session(
            AISSignInPolicy.cookies(comenius) { address ->
                val host = address.substringAfter("://").substringBefore('/')
                val path = "/" + address.substringAfter("://").substringAfter('/')
                stored.filter {
                    (if (it.domain.isEmpty()) host == comenius.host else host == it.domain || host.endsWith("." + it.domain)) &&
                        (path == it.path || path.startsWith(it.path.removeSuffix("/") + "/"))
                }.joinToString("; ") { "${it.name}=${it.value}" }.ifEmpty { null }
            },
            comenius,
        )?.value
        session() shouldBe null
        session(Stored("x", name = "OTHER"), Stored("good", path = "/ais")) shouldBe "good"
        session(Stored("good", domain = "ais2.uniba.sk")) shouldBe "good"   // the host itself
        session(Stored("bad", domain = "uniba.sk")) shouldBe null
        session(Stored("bad", path = "/elsewhere")) shouldBe null
        session(Stored("good"), Stored("idp", domain = "idp.uniba.sk")) shouldBe "good"
        session(Stored("a"), Stored("b", path = "/ais")) shouldBe null
    }

    @Test fun theConnectionFileHoldsNoSessionAndKeepsItsKeys() {
        val connection = connection(staySignedIn = true, student = AISConnection.StudentPart(own, mapOf("a" to programming), setOf("b"), null)).copy(
            person = "CANARY-person-1", studyName = "Štúdium", weeks = AISWeeks(today, "t"), timetable = null, reportFields = listOf("data[].x"),
        )
        Fixture.roundTrip(AISConnection, connection) shouldBe connection
        val tree = TabulaJSON.parse(TabulaJSON.encode(connection)) as JSONValue.Object
        tree.members.keys shouldBe setOf("name", "parts", "person", "reportFields", "status", "staySignedIn", "student", "studyName", "universityID", "weeks")
        (tree.members["student"] as JSONValue.Object).members.keys shouldBe setOf("into", "matches", "skipped", "unmatched", "corrected")
        expect(AISConnection.masked("CANARY-person-1") == "•••n-1" && AISConnection.masked("1234") == "•••")
        // The scope holds a hash; two people never share one.
        expect("CANARY" !in ais2.scope("CANARY-person-1") && ais2.scope("a") != ais2.scope("b"))
        connection.readParts shouldBe setOf(AISPart.grades, AISPart.exams)   // the timetable was not connected
    }

    @Test fun secretsAndPeopleNeverPrint() = runBlocking<Unit> {
        val steps = signedIn(ais2)
        steps.read(all, today)
        val printed = listOf(
            steps, steps.client, steps.study, steps.session, AISAnswers(steps.study!!), connection().copy(person = AISFixtureWire.study, studyName = "CANARY"),
            EduPageAnswer(200, headers = mapOf("AISAuth" to "CANARY-token-1"), body = "CANARY".toByteArray()), AISRefresh.read(connection(), steps.client, today),
        ).map { it.toString() }
        printed.filter { AISFixtureWire.study in it || "CANARY" in it || AISFixtureWire.token in it || AISFixtureWire.ais2Session in it } shouldBe emptyList()
    }

    @Test fun theReportNamesTheUniversityAndFieldsOnly() {
        AISReportText.make(ais2, listOf("data[].pravidelnost", "(root).x", "CANARY value 104711", "a\nb"), listOf("data[].skupina"), "1.0-42") shouldBe
            "Tabula AIS report\nUniversity: Univerzita Ukážková v Demove\nSystem: AiS2\nApp: 1.0-42\n" +
            "Not understood: data[].pravidelnost, (root).x, ?, ?\nMaybe not the student's: data[].skupina"
        AISReportText.make(uis, emptyList(), version = "1") shouldBe "Tabula AIS report\nUniversity: ${uis.name}\nSystem: UIS\nApp: 1"
        listOf("data[].104711", "(root).12", "data[].x2", "á", "a".repeat(81), "main.js").map(AISReportText::clean) shouldBe listOf("?", "?", "data[].x2", "?", "?", "main.js")
    }

    @Test fun gradesGoIntoTheStudentsOwnTimetableWithTheSameMatching() = runBlocking<Unit> {
        val steps = signedIn(ais2)
        val parts = setOf(AISPart.grades, AISPart.exams)
        steps.read(parts, today)
        val snapshot = steps.result(parts, null, today).student!!
        val plan = SchoolSyncPlanner.planInto(own, null, snapshot, database, confirmed = true, today = today)
        plan.subjectMatches["KI/PROG1"] shouldBe programming   // by name, as for MAIS
        plan.unmatchedSubjects.map { it.externalID } shouldBe listOf("KM/MAT1")
        val choices = MAISSubjectChoice.initial(plan.subjectMatches, emptySet(), snapshot.scope, snapshot.source)
        expect(choices["KI/PROG1"] == MAISSubjectChoice.Mine(programming) && choices["KM/MAT1"] == null)   // null shows as Add as New
        val matches = MAISSubjectChoice.matches(choices, snapshot.scope, snapshot.source)
        val applied = apply(DatabaseMutation.applySchoolSyncInto(own, null, snapshot, matches, confirmed = true, today = today), database)
        applied.grades.filter { !it.isDeleted }.map { it.subjectID } shouldBe listOf(programming)
        applied.subjects.count { !it.isDeleted && it.timetableID == own } shouldBe 2
        // A skipped subject is left out; a part switched off is not read at all (null: changes nothing).
        val filtered = AISConnection.filtered(snapshot, setOf(AISPart.grades), setOf("KM/MAT1"))
        expect(filtered.exams == null && filtered.subjects.none { it.externalID == "KM/MAT1" })
    }

    @Test fun creditsOfEarlierYearsAreCarriedBecauseAiS2ReadsOneYear() = runBlocking<Unit> {
        val steps = signedIn(ais2)
        steps.read(setOf(AISPart.grades), today)
        val current = steps.result(setOf(AISPart.grades), null, today).student!!
        current.subjects.first { it.externalID == "KI/PROG1" }.credits shouldBe SubjectCredits(600, earned = true)
        val last = current.copy(subjects = current.subjects + SchoolSubject("KX/OLD", "Úvod", credits = SubjectCredits(300, earned = true)) + SchoolSubject("KX/NOCR", "Bez kreditov"))
        val carried = AISSnapshot.carryingCredits(current, last).subjects.map { it.externalID }
        expect("KX/OLD" in carried && "KX/NOCR" !in carried)
        expect("KX/OLD" in AISSnapshot.carryingCredits(current.copy(grades = null), last).subjects.map { it.externalID })   // only exam dates read
        AISSnapshot.carryingCredits(current, last.copy(scope = "another")) shouldBe current   // another person's answer carries nothing
    }

    @Test fun afterOneFailedCheckTheWebViewAsksNothingMore() {
        val wire = wire(AISFixtureWire.Mode.unavailable)
        val gate = AISSignInGate()
        fun page(path: String) = gate.pageFinished("https://${ais2.host}$path", ais2)
        // The sign-in page as it opens is never checked.
        gate.pageFinished(ais2.signInURL, ais2) shouldBe false
        page("/ais/portal/index.do") shouldBe true
        fails(AISProblem.unavailable) { AISConnecting(client(ais2, wire)).signedIn(listOf(AISFixtureWire.cookie(ais2))) }
        gate.failed()
        wire.requests.size shouldBe 1   // main.js, answered 503
        listOf("/ais/start.do", "/ais/portal/index.do", "/ais/apps/student/").filter(::page) shouldBe emptyList()
        // "Not signed in yet" is no failure: after the opening page, the next one is checked (AiS2's start page after signing in).
        val fresh = AISSignInGate()
        listOf(fresh.pageFinished(ais2.signInURL + "?x#y", ais2), fresh.pageFinished(ais2.signInURL, ais2)) shouldBe listOf(false, true)
    }

    @Test fun problemsPauseOnlyWhatTheUserMustFix() {
        val later = Instant.EPOCH.plusSeconds(7 * 3600)
        val start = AISConnection.Status(Instant.EPOCH)
        start.isDue(later) shouldBe true
        start.failed(AISProblem.unreachable, later, isAppActive = false) shouldBe null
        val once = start.failed(AISProblem.unexpectedAnswer, later)!!
        expect(!once.isPaused && once.failures == 1)
        val wrong = once.failed(AISProblem.wrongPerson, later)!!
        wrong.isPaused shouldBe true
        // Signed in again, a much smaller answer: the question is asked, the old problem goes, it is no success.
        wrong.asked(later.plusSeconds(60)) shouldBe AISConnection.Status(lastSuccess = Instant.EPOCH, lastAttempt = later.plusSeconds(60))
        AISFailure.of(AISError.UnexpectedAnswer(listOf("a"))) shouldBe AISFailure(AISProblem.unexpectedAnswer, listOf("a"))
        for (error in listOf(AISError.NotAllowed, AISError.SessionExpired, AISError.Unavailable, AISError.WeekParityNeeded, AISError.WrongPerson))
            AISFailure.of(error).problem.l10nKey shouldBe error.l10nKey
        EnglishCatalog.missing(AISProblem.entries.map { it.l10nKey } + AISPart.entries.map { it.l10nKey } + CalendarLinkGuide.offerKeys) shouldBe emptyList()
    }

    @Test fun findYourUniversityListsTheAISUniversitiesWithoutTheProduct() {
        val all = CalendarLinkGuide.connectors(CalendarLinkGuide.Country.sk)
        fun offer(id: String) = all.firstOrNull { it.id == id }?.offerKey
        listOf("ais|stuba", "ais|upjs").map(::offer) shouldBe listOf("ais.offer.uis", "ais.offer.ais2")
        CalendarLinkGuide.connectors(CalendarLinkGuide.Country.sk, "zvolen").map { it.id } shouldBe listOf("ais|tuzvo")
        expect(all.none { it.name == ais2.name || it.name == uis.name })   // the made-up ones never
    }
}

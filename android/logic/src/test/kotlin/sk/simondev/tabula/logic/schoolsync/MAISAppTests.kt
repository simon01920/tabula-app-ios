package sk.simondev.tabula.logic.schoolsync

import java.time.Instant
import kotlin.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.mais.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.logic.EnglishCatalog
import sk.simondev.tabula.logic.schoolsync.MAISConnection.Part
import sk.simondev.tabula.logic.schoolsync.MAISConnection.StudentPart
import sk.simondev.tabula.logic.schoolsync.MAISConnection.TimetablePart
import sk.simondev.tabula.logic.schoolsync.MAISTimetableConnecting.Page
import sk.simondev.tabula.logic.state.DatabaseMutation

/**
 * SCHOOL_SYNC_MAIS app layer, SECURITY_REQUIREMENTS S2–S7, S12, S13: the connect steps, the refresh, the web-view policy, the connection file, subject
 * matches and problems, on the made-up university of `MAISFixtureWire`. No network.
 */
class MAISAppTests {
    private val today = date("2027-01-13")
    private val demo = MAISFixtureWire.university
    private val now: Instant = Fixture.utc("2027-01-13", "08:00")
    private val none = Duration.ZERO

    private fun wire(mode: MAISFixtureWire.Mode = MAISFixtureWire.Mode.normal) = MAISFixtureWire(today, mode, none)
    /** Records every request the wire gets. */
    private fun recording(inner: EduPageWire = wire()) = FakeWire { inner.send(it, MAISClient.maxBytes) }
    private fun fails(problem: MAISProblem, body: suspend () -> Unit) = failsWith(MAISProblem.Failed(problem)) { runBlocking { body() } }

    private suspend fun walk(wire: EduPageWire = wire()): MAISTimetableConnecting {
        val steps = MAISTimetableConnecting(demo, wire = wire, pause = none)
        steps.start()
        steps.page shouldBe Page.Step(MAISStep.faculty)
        steps.choose(MAISStep.faculty, listOf("1"))
        steps.page shouldBe Page.Step(MAISStep.term)
        steps.selected[MAISStep.term] shouldBe listOf("105")
        steps.choose(MAISStep.term, listOf("105"))
        steps.page shouldBe Page.Step(MAISStep.programme)
        steps.choose(MAISStep.programme, listOf("777"))
        steps.page shouldBe Page.Step(MAISStep.year)
        steps.choose(MAISStep.year, listOf("PRVY"))
        steps.page shouldBe Page.Step(MAISStep.groups)
        steps.options[MAISStep.groups]?.size shouldBe 2
        steps.choose(MAISStep.groups, emptyList())
        return steps
    }

    private val own: EntityID<Timetable> = SchoolSyncPlanner.id("timetable", "own", "test", "t")
    private val algebra: EntityID<Subject> = SchoolSyncPlanner.id("subject", "algebra", "test", "t")
    private val meta = EntityMeta.created(at = HLCTimestamp(1_750_000_000_000, 0u, 1u))
    private val database = TabulaDatabase(
        settings = AppSettings(meta = EntityMeta.untouchedSingleton, profile = UserProfile.university, activeTimetableID = own),
        timetables = listOf(Timetable(own, meta, "Moje", timeStructure = TimeStructure.FreeForm(90))),
        subjects = listOf(Subject(algebra, meta, own, "Algebra 1", color = ColorValue(red = 40, green = 90, blue = 160))),
    )
    private fun into(
        previous: SchoolSnapshot?, current: SchoolSnapshot, db: TabulaDatabase, matches: Map<String, EntityID<Subject>> = emptyMap(), corrected: Set<String> = emptySet(),
    ) = apply(DatabaseMutation.applySchoolSyncInto(own, previous, current, matches, corrected, confirmed = true, today), db)
    private fun plan(previous: SchoolSnapshot?, current: SchoolSnapshot, db: TabulaDatabase, matches: Map<String, EntityID<Subject>> = emptyMap()) =
        SchoolSyncPlanner.planInto(own, previous, current, db, matches, confirmed = true, today = today)

    private suspend fun read(wire: EduPageWire = wire(), owner: String = MAISFixtureWire.owner, session: EduPageSecret? = EduPageSecret(MAISFixtureWire.session)) =
        MAISRefresh.student(demo, owner, null, wire, session, today, none)
    private fun student(parts: Set<Part> = Part.entries.toSet(), skipped: Set<String> = emptySet(), matches: Map<String, EntityID<Subject>> = emptyMap(), previous: SchoolSnapshot? = null) =
        StudentPart(demo, MAISFixtureWire.owner, parts, staySignedIn = false, own, matches, skipped, previous, MAISStatus(now))

    private val TabulaDatabase.liveGrades get() = grades.filter { !it.isDeleted }

    // A: timetable without sign-in

    @Test fun theTimetableStepsWalkThePortalToTheFileGroupsAndThePreview() = runBlocking {
        val steps = walk()
        steps.page shouldBe Page.FileGroups
        steps.levels shouldBe MAISGroupLevels(emptyList(), listOf("1. skupina", "2. skupina"))
        steps.hasFileGroups shouldBe false
        steps.confirmFileGroups()
        steps.page shouldBe Page.FileGroups   // one group per level first
        steps.fileGroups = setOf("1. skupina")
        steps.confirmFileGroups()
        steps.page shouldBe Page.Preview
        steps.name shouldBe "Aplikovaná informatika (Bc.) · ZS 2026/2027"
        val result = steps.preview(steps.name, today)
        (result.snapshot.source to result.snapshot.scope) shouldBe ("mais" to "demo|main|term:105")
        (result.snapshot.timetable?.lessons?.size to result.otherGroups) shouldBe (5 to 1)
        steps.choice shouldBe MAISChoice("1", "105", "777", "PRVY", emptyList(), listOf("1. skupina"))
    }

    @Test fun choosingOnAnEarlierPageStartsAgainFromThere() = runBlocking {
        val recording = recording()
        val steps = MAISTimetableConnecting(demo, wire = recording, pause = none)
        steps.start()
        steps.choose(MAISStep.faculty, listOf("1"))
        steps.choose(MAISStep.term, listOf("105"))
        steps.page shouldBe Page.Step(MAISStep.programme)
        // Back to the faculty page: a new session walks to the next missing value. A copy that was dropped (Back, Cancel) changes nothing.
        val copy = steps.copy().also { it.choose(MAISStep.programme, listOf("777")) }
        copy.page shouldBe Page.Step(MAISStep.year)
        steps.page shouldBe Page.Step(MAISStep.programme)
        val before = recording.requests.size
        steps.choose(MAISStep.faculty, listOf("2"))
        steps.page shouldBe Page.Step(MAISStep.term)
        (steps.choice.faculty to steps.choice.programme) shouldBe ("2" to null)
        (recording.requests[before].method to recording.requests[before].cookie) shouldBe ("GET" to null)
        steps.labels shouldBe mapOf(MAISStep.faculty to "Filozofická fakulta (FF)")
    }

    @Test fun aRefreshWalksTheSavedChoiceAndKeepsTheIDs() = runBlocking {
        val steps = walk()
        steps.fileGroups = setOf("1. skupina")
        val first = steps.preview("X", today)
        val part = TimetablePart(demo, steps.choice, emptyList(), "X", first.snapshot, MAISStatus(now))
        val recording = recording()
        suspend fun refresh(part: TimetablePart, wire: EduPageWire = wire()) = MAISRefresh.timetable(part, wire, today, null, none)
        refresh(part, recording).snapshot.timetable?.lessons?.map { it.externalID }?.sorted() shouldBe first.snapshot.timetable?.lessons?.map { it.externalID }?.sorted()
        expect(recording.requests.size <= 12 && recording.requests.all { it.host == "mais.demo-univerzita.example" })
        fails(MAISProblem.choiceGone) { refresh(part.copy(choice = part.choice.copy(term = "999"))) }
        fails(MAISProblem.groupNeeded) { refresh(part.copy(choice = part.choice.copy(fileGroups = null))) }
        fails(MAISProblem.noTimetable) { refresh(part, wire(MAISFixtureWire.Mode.noTimetable)) }
        fails(MAISProblem.unreachable) { refresh(part, wire(MAISFixtureWire.Mode.offline)) }
    }

    // Transport and web view (S2, S3, S7)

    @Test fun theClientAsksOnlyItsHostAndFollowsNoRedirect() = runBlocking {
        val recording = recording()
        val client = MAISClient(demo.student!!, recording, EduPageSecret("CANARY-session-1"), none)
        for (bad in listOf(
            "https://evil.example/student/home.mais", "http://mais.demo-univerzita.example/student/home.mais", "https://mais.demo-univerzita.example:8443/student/home.mais",
            "https://u@mais.demo-univerzita.example/student/home.mais", "https://mais.demo-univerzita.example.evil.example/student/home.mais",
            "https://mais.demo-univerzita.example/student/home.mais#x", "https://evil.example\\@mais.demo-univerzita.example/student/home.mais",
        )) fails(MAISProblem.notAllowed) { client.send(MAISRequest("GET", bad)) }
        expect(recording.requests.isEmpty())
        // A redirect comes back as it is; the cookie went only to the university.
        val answer = client.send(MAISRequest("GET", "https://mais.demo-univerzita.example/student/home.mais"))
        (answer.status to answer.location) shouldBe (302 to "/student/login.mais")
        recording.requests.map { it.cookie } shouldBe listOf("JSESSIONID=CANARY-session-1")
    }

    @Test fun theWebViewStaysOnTheStudentHostAndTakesOnlyItsCookie() {
        val login = "https://mais.demo-univerzita.example/student/login.mais"
        val home = "https://mais.demo-univerzita.example/student/home.mais"
        listOf(login, home, "$login#obsah", "$home?a=b|c&d={e}#x y").filter { !MAISSignInPolicy.allows(it, demo) } shouldBe emptyList()
        listOf(
            "http://mais.demo-univerzita.example/student/login.mais", "https://sso.demo-univerzita.example/login", "https://mais.demo-univerzita.example:444/student/",
            "https://mais.demo-univerzita.example@evil.example/", "https://evil.example?https://mais.demo-univerzita.example/", "https://evil.example#@mais.demo-univerzita.example/",
            "https:mais.demo-univerzita.example/", "file:///etc/hosts", "content://x", "about:blank", "javascript:alert(1)", "data:text/html,x", "blob:$login", "", null,
        ).filter { MAISSignInPolicy.allows(it, demo) } shouldBe emptyList()
        // A same-page "#" link stays on the page; links elsewhere are not opened, and only the sign-in itself going elsewhere says "signs in on another site".
        fun go(url: String, main: Boolean = true, link: Boolean) = MAISSignInPolicy.navigation(url, main, link, demo)
        go("$home#top", link = true) shouldBe MAISSignInPolicy.Navigation.allow
        go("https://www.iternal.example/", link = true) shouldBe MAISSignInPolicy.Navigation.linkElsewhere
        go("https://sso.demo-univerzita.example/login", link = false) shouldBe MAISSignInPolicy.Navigation.signInElsewhere
        go("https://ads.example/frame", main = false, link = false) shouldBe MAISSignInPolicy.Navigation.ignore
        for (url in listOf("about:blank", "mailto:a@b.example", "intent://x#Intent;end", "tel:1")) go(url, link = true) shouldBe MAISSignInPolicy.Navigation.ignore
        listOf(login, "https://mais.demo-univerzita.example/student/login/authenticate.mais", "https://mais.demo-univerzita.example/maisportal/rozvrhy.mais", null, "about:blank")
            .filter { MAISSignInPolicy.mayBeSignedIn(it, demo) } shouldBe emptyList()
        expect(MAISSignInPolicy.mayBeSignedIn(home, demo) && MAISSignInPolicy.mayBeSignedIn("$home?x#y", demo))

        fun session(vararg cookies: MAISSignInPolicy.Cookie) = MAISSignInPolicy.session(cookies.asList(), demo)?.value
        fun cookie(name: String = "JSESSIONID", value: String = MAISFixtureWire.session, domain: String = "mais.demo-univerzita.example", path: String = "/student", isSecure: Boolean = true) =
            MAISSignInPolicy.Cookie(name, value, domain, path, isSecure)
        session(MAISFixtureWire.cookie) shouldBe MAISFixtureWire.session
        session(cookie(domain = ".demo-univerzita.example")) shouldBe null
        session(cookie(domain = "evil.example")) shouldBe null
        session(cookie(isSecure = false)) shouldBe null
        session(cookie(path = "/maisportal")) shouldBe null
        session(cookie(name = "OTHER")) shouldBe null
        session(cookie(), cookie(path = "/")) shouldBe MAISFixtureWire.session   // the same value twice
        session(cookie(), cookie(value = "second")) shouldBe null
        expect(MAISFixtureWire.session !in cookie().toString())
    }

    /** What a sign-in page may load from other hosts: what a page is made of, as in a browser; never another page, a frame or something that is sent. */
    @Test fun theSignInPageLoadsOnlyItsPartsFromOtherHosts() {
        fun blocks(url: String, isAllowed: Boolean = false, main: Boolean = false, method: String = "GET", vararg headers: Pair<String, String>) =
            MAISSignInPolicy.blocks(url, isAllowed, main, method, headers.toMap())
        val cdn = "https://cdn.example/a.css"
        listOf(
            blocks("https://mais.demo-univerzita.example/x", isAllowed = true, main = true, method = "POST"), blocks(cdn), blocks(cdn, headers = arrayOf("Accept" to "text/css,*/*;q=0.1")),
            blocks(cdn, headers = arrayOf("Accept" to "*/*")), blocks("data:image/png;base64,x"), blocks("blob:https://cdn.example/1"),
        ).filter { it } shouldBe emptyList()
        listOf(
            blocks(cdn, main = true), blocks("http://cdn.example/a.css"), blocks(cdn, method = "POST"), blocks(cdn, method = "PUT"), blocks(cdn, method = "OPTIONS"),
            blocks(cdn, headers = arrayOf("accept" to "TEXT/HTML,application/xhtml+xml")), blocks("ftp://cdn.example/a"), blocks("file:///etc/hosts"), blocks("content://x"),
            blocks("data:text/html,x", main = true), blocks(""),
        ).filter { !it } shouldBe emptyList()
    }

    /** Android's cookie store only answers "name=value; …" for an address (RFC 6265 rules). What the policy learns from it, without a request. */
    @Test fun whatTheCookieStoreDoesNotSayIsFoundOut() {
        class Stored(val value: String, val domain: String = "", val path: String = "/student", val isSecure: Boolean = true, val name: String = "JSESSIONID")
        val host = "mais.demo-univerzita.example"
        fun session(vararg stored: Stored): String? {
            val asked = ArrayList<String>()
            val found = MAISSignInPolicy.cookies(demo) { address ->
                asked += address
                val asksHost = address.substringAfter("://").substringBefore('/')
                val path = "/" + address.substringAfter("://").substringAfter('/')
                stored.filter {
                    (if (it.domain.isEmpty()) asksHost == host else asksHost == it.domain || asksHost.endsWith("." + it.domain)) &&
                        (path == it.path || path.startsWith(it.path.removeSuffix("/") + "/")) && (!it.isSecure || address.startsWith("https:"))
                }.joinToString("; ") { "${it.name}=${it.value}" }.ifEmpty { null }
            }
            expect(asked.all { it.substringAfter("://").substringBefore('/').endsWith(host) }, asked)
            return MAISSignInPolicy.session(found, demo)?.value
        }
        session() shouldBe null
        session(Stored("good")) shouldBe "good"
        session(Stored("a=b==")) shouldBe "a=b=="
        session(Stored("good", path = "/")) shouldBe "good"
        session(Stored("x", name = "OTHER"), Stored("good"), Stored("y", name = "XJSESSIONID")) shouldBe "good"
        session(Stored("bad", domain = host)) shouldBe null
        session(Stored("bad", domain = "demo-univerzita.example")) shouldBe null
        session(Stored("bad", isSecure = false)) shouldBe null
        session(Stored("bad", path = "/maisportal")) shouldBe null
        session(Stored("good"), Stored("other", domain = "demo-univerzita.example")) shouldBe "good"   // another page of the university
        session(Stored("good"), Stored("second", path = "/")) shouldBe null
        session(Stored("")) shouldBe null
    }

    // B: grades and exam dates

    @Test fun signInIsProvedByTheNameOnTheHomePageAndTheRefreshReadsGradesAndExams() = runBlocking {
        suspend fun signIn(mode: MAISFixtureWire.Mode, steps: MAISStudentConnecting = MAISStudentConnecting(demo, wire(mode), none)) =
            steps to steps.signedIn(listOf(MAISFixtureWire.cookie))
        MAISStudentConnecting(demo, wire(), none).signedIn(emptyList()) shouldBe false
        val (steps, isSignedIn) = signIn(MAISFixtureWire.Mode.normal)
        isSignedIn shouldBe true
        (steps.owner to steps.session?.value) shouldBe ("Bc. Alex Vzorový" to MAISFixtureWire.session)
        signIn(MAISFixtureWire.Mode.sessionEnded).second shouldBe false
        // Signed in, but the page names nobody: a clear problem, never a sign-in that waits for ever.
        fails(MAISProblem.pageChanged) { signIn(MAISFixtureWire.Mode.noName) }

        val recording = recording()
        val read = read(recording, steps.owner!!, steps.session)
        read.snapshot.scope shouldBe StudentPart.scope(demo, "Bc. Alex Vzorový")
        expect(read.snapshot.source == "mais" && read.snapshot.scope.startsWith("demo|student|") && "vzor" !in read.snapshot.scope.lowercase())
        (read.snapshot.grades?.items?.size to read.snapshot.exams?.items?.size) shouldBe (3 to 2)
        expect("mais.notice.withoutLetter" in read.texts.map { it.key })
        // Read only (S4): every request passed the core's list; nothing signs up or off.
        expect(recording.requests.none { request -> listOf("prihlas", "odhlas", "zapis", "logout").any { it in request.url.lowercase() } })

        fails(MAISProblem.sessionExpired) { read(wire(MAISFixtureWire.Mode.sessionEnded)) }
        // No session (the key is gone, or it ended before): no request at all.
        val idle = recording()
        fails(MAISProblem.sessionExpired) { read(idle, session = null) }
        expect(idle.requests.isEmpty())
        fails(MAISProblem.notYourData) { read(owner = "Iná Osoba") }
    }

    @Test fun gradesGoIntoTheOwnTimetableWithMatchesSkipsAndRemoval() = runBlocking {
        val read = read()
        val plan = plan(null, student().filtered(read.snapshot), database)
        plan.subjectMatches["code:KM/ALG1/24"] shouldBe algebra   // found by name
        expect(plan.unmatchedSubjects.map { it.externalID }.containsAll(listOf("code:KI/PRG1/24", "code:KF/DEJ/24")))

        // The student skips one subject and applies: its grades and exams stay out; the own subject is untouched.
        val part = student(skipped = setOf("code:KF/DEJ/24"), matches = plan.subjectMatches)
        val current = part.filtered(read.snapshot)
        expect(current.subjects.none { it.externalID == "code:KF/DEJ/24" } && current.exams!!.items.none { it.subjectID == "code:KF/DEJ/24" })
        val applied = into(null, current, database, part.matches)
        applied.liveGrades.count { it.subjectID == algebra } shouldBe 1
        applied.subjects.first { it.id == algebra }.name shouldBe "Algebra 1"

        // "Add as New" for a subject that was found by name: the derived ID goes into the matches, so it is never matched again.
        val initial = MAISSubjectChoice.initial(plan.subjectMatches, emptySet(), part.scope)
        initial["code:KM/ALG1/24"] shouldBe MAISSubjectChoice.Mine(algebra)
        val choices = initial + mapOf("code:KM/ALG1/24" to MAISSubjectChoice.New, "code:KF/DEJ/24" to MAISSubjectChoice.Skip)
        val chosen = MAISSubjectChoice.matches(choices, part.scope)
        MAISSubjectChoice.skipped(choices) shouldBe setOf("code:KF/DEJ/24")
        chosen["code:KF/DEJ/24"] shouldBe null
        val apart = into(null, part.filtered(read.snapshot), database, chosen)
        apart.liveGrades.count { it.subjectID == algebra } shouldBe 0
        MAISSubjectChoice.initial(chosen, emptySet(), part.scope)["code:KM/ALG1/24"] shouldBe MAISSubjectChoice.New
        MAISSubjectChoice.ownSubjects(apart, own, read.snapshot.subjects, part.scope).map { it.id } shouldBe listOf(algebra)
        // The matched subject was deleted: the page shows Add as New, and Save stores exactly that.
        MAISSubjectChoice.shown(MAISSubjectChoice.Mine(algebra), own = database.subjects) shouldBe MAISSubjectChoice.Mine(algebra)
        val gone = initial.mapValues { MAISSubjectChoice.shown(it.value, own = emptyList()) }
        gone["code:KM/ALG1/24"] shouldBe MAISSubjectChoice.New
        expect(MAISSubjectChoice.matches(gone, part.scope)["code:KM/ALG1/24"] != algebra)

        // A part switched off is not read: nothing of it changes.
        student(parts = setOf(Part.grades)).filtered(read.snapshot).exams shouldBe null

        // Sign Out with Delete: the school's grades and exams go, the student's subject stays.
        val removed = into(current, StudentPart.emptied(current), applied, part.matches)
        expect(removed.grades.all { it.isDeleted } && removed.exams.all { it.isDeleted })
        removed.subjects.first { it.id == algebra }.isDeleted shouldBe false
    }

    // File, problems, canaries (S12, S13)

    @Test fun theConnectionFileHoldsNoSessionAndKeepsItsKeys() = runBlocking {
        val student = student(parts = setOf(Part.grades))
        val connection = MAISConnection(
            TimetablePart(demo, MAISChoice("1", "105"), listOf("FPV"), "X", null, MAISStatus(now)),
            student.copy(staySignedIn = true, status = student.status.failed(MAISProblem.sessionExpired, now)!!),
        )
        Fixture.roundTrip(MAISConnection, connection) shouldBe connection
        val tree = TabulaJSON.parse(TabulaJSON.encode(connection))
        // `previous` is null here.
        (tree["student"] as JSONValue.Object).members.keys shouldBe
            setOf("university", "owner", "parts", "staySignedIn", "into", "matches", "skipped", "unmatched", "corrected", "status")
        (tree["timetable"] as JSONValue.Object).members.keys shouldBe setOf("university", "choice", "labels", "name", "status")
        // Nothing prints a secret or the student's name.
        val steps = MAISStudentConnecting(demo, recording { answer("<div id=\"loggedIn\"><strong>CANARY Name</strong></div>") }, none)
        steps.signedIn(listOf(MAISSignInPolicy.Cookie("JSESSIONID", "CANARY-session-1", "mais.demo-univerzita.example", "/student", isSecure = true))) shouldBe true
        val named = connection.copy(student = connection.student!!.copy(owner = steps.owner!!))
        listOf(MAISClient(demo.student!!, wire(), EduPageSecret("CANARY-session-1")), steps, steps.session, named, MAISRefresh.StudentResult(SchoolSnapshot("mais", "CANARY", ""), emptyList(), steps.session))
            .filter { "CANARY" in it.toString() } shouldBe emptyList()
    }

    private fun recording(respond: suspend (EduPageWireRequest) -> EduPageAnswer) = FakeWire(respond)

    @Test fun problemsPauseOnlyWhatTheUserMustFix() {
        val start = MAISStatus(Instant.EPOCH)
        val later = Instant.EPOCH.plusSeconds(7 * 3600)
        start.isDue(later) shouldBe true
        start.failed(MAISProblem.unreachable, later, isAppActive = false) shouldBe null
        val ended = start.failed(MAISProblem.sessionExpired, later)!!
        expect(ended.isPaused && !ended.isDue(later.plusSeconds(24 * 3600)))
        (1..CalendarLinkPolicy.maxFailures).fold(start) { status, _ -> status.failed(MAISProblem.pageChanged, later)!! }.isPaused shouldBe true
        MAISProblem.of(MAISError.Maintenance) shouldBe MAISProblem.maintenance
        MAISError.allCases.map { MAISProblem.of(it).name to MAISProblem.of(it).l10nKey } shouldBe MAISError.allCases.map { it.rawValue to it.l10nKey }
        MAISProblem.unreachable.l10nKey shouldBe "edupage.error.unreachable"
        EnglishCatalog.missing(MAISProblem.entries.map { it.l10nKey }) shouldBe emptyList()
    }

    @Test fun findYourUniversityListsTheMAISUniversitiesUnderSlovakia() {
        val all = CalendarLinkGuide.connectors(CalendarLinkGuide.Country.sk)
        fun offer(id: String) = all.firstOrNull { it.id == "mais|$id" }?.offerKey
        listOf("dti", "tuke", "aos", "vsbm").map(::offer) shouldBe listOf("mais.offer.grades", "mais.offer.both", "mais.offer.timetable", null)   // vsbm: neither a portal nor a sign-in page is known
        CalendarLinkGuide.connectors(CalendarLinkGuide.Country.cz) shouldBe listOf(CalendarLinkGuide.Connector.Bakalari)   // Czechia: only Bakaláři (schools)
        CalendarLinkGuide.connectors(CalendarLinkGuide.Country.sk, "dti").map { it.id } shouldBe listOf("mais|dti")
        CalendarLinkGuide.connectors(CalendarLinkGuide.Country.sk, "mais") shouldBe all.filterIsInstance<CalendarLinkGuide.Connector.OfMAIS>()
    }

    @Test fun bothSwitchesOffAsksNothing() = runBlocking {
        val recording = recording()
        MAISRefresh.student(student(parts = emptySet()), recording, EduPageSecret("CANARY-session-1"), today, none) shouldBe null
        expect(recording.requests.isEmpty())
    }

    /** The same invented names as in the golden file, with the scopes the Swift code gave on 2027-01-01: two phones of one student, an iPhone too, must agree. */
    @ParameterizedTest @CsvSource(
        "truni, Jana Vzorová, 1c289701bdeeeca0", "truni, Bc. Jana Vzorová, 1c289701bdeeeca0", "truni, 'VZOROVÁ Jana, PhD.', 1c289701bdeeeca0", "tuke, Jana Vzorová, 9dba6ba8cac0eecd",
        "truni, Ján Vzorový, a20030f928ee6622", "truni, 'doc. Ing. Ľubomír Ťažký-Ďalší, CSc.', 72cdd8482af3a8a7", "truni, Олена Їжак, 977f76104a450e3f",
    )
    fun thePersonInTheScopeIsTheHashTheIPhoneMakes(university: String, owner: String, hash: String) =
        StudentPart.scope(MAISUniversity.all.first { it.id == university }, owner) shouldBe "$university|student|$hash"

    @Test fun twoStudentsOfOneUniversityNeverShareAnItem() = runBlocking {
        val first = read().snapshot
        val second = first.copy(scope = StudentPart.scope(demo, "Bea Iná"))
        expect(second.scope != first.scope)
        StudentPart.scope(demo, "Vzorový Alex, PhD.") shouldBe first.scope   // titles and order
        val one = into(null, first, database)
        val both = into(null, second, one)
        val firstGrades = one.liveGrades.map { it.id }.toSet()
        expect(both.liveGrades.map { it.id }.containsAll(firstGrades) && both.liveGrades.size == 2 * firstGrades.size)   // nothing taken over
        // The second student signs out with Delete: the first one's grades and the own subject stay.
        val removed = into(second, StudentPart.emptied(second), both)
        removed.liveGrades.map { it.id }.toSet() shouldBe firstGrades
        removed.subjects.first { it.id == algebra }.isDeleted shouldBe false
    }

    @Test fun aPickStaysUntilARunWithItWasApplied() = runBlocking {
        val code = "code:KM/ALG1/24"
        val read = read().snapshot
        val connected = into(null, read, database)
        val part = student(previous = read).applied(plan(null, read, database))
        expect(part.corrected.isEmpty() && part.matches[code] == algebra)

        // The student moves Algebra to a new subject of its own; the run right after it fails (nothing applied).
        val picked = part.picked(part.matches + MAISSubjectChoice.matches(mapOf(code to MAISSubjectChoice.New), part.scope), emptySet())
        picked.corrected shouldBe setOf(code)
        val file = Fixture.roundTrip(StudentPart, picked)
        file.corrected shouldBe setOf(code)   // survives in the connection file

        // The next run carries it: the grade moves off the student's Algebra; then the pick is done.
        val later = into(read, read, connected, file.matches, file.corrected)
        later.liveGrades.count { it.subjectID == algebra } shouldBe 0
        val done = file.applied(plan(read, read, later, file.matches))
        expect(done.corrected.isEmpty() && done.matches[code] != algebra)
    }

    /** SCHOOL_SYNC §5 for the timetable part: Delete takes the past too, a lesson with a note ends yesterday; connecting again brings the lessons back. */
    @Test fun deleteTakesThePastTooAndConnectingAgainBringsTheLessonsBack() = runBlocking {
        val steps = walk().also { it.fileGroups = setOf("1. skupina") }
        val first = steps.preview("X", today, database = database)
        val timetable = SchoolSyncPlanner.timetableID("mais", first.snapshot.scope)
        fun school(db: TabulaDatabase) = db.lessons.filter { it.timetableID == timetable && !it.isDeleted }
        val connected = apply(DatabaseMutation.applySchoolSync(previousForConnecting(first.plannerPrevious, first.snapshot, database, today), first.snapshot, confirmed = true, today = today), database)
        school(connected).size shouldBe 5
        val touched = school(connected)[0].copy(notes = "Bring the notebook")
        val noted = apply(DatabaseMutation.upsert(touched), connected)

        val later = today.adding(days = 7)   // every lesson started weeks before: all of them have a past
        val deleted = apply(DatabaseMutation.deleteSchoolData(first.snapshot, later), noted)
        school(deleted).map { it.id } shouldBe listOf(touched.id)
        expect((school(deleted)[0].validity as LessonValidity.Range).range.end < later)

        val again = steps.preview("X", later, database = deleted)
        val back = apply(DatabaseMutation.applySchoolSync(previousForConnecting(again.plannerPrevious, again.snapshot, deleted, later), again.snapshot, confirmed = true, today = later), deleted)
        expect(school(back).size >= 5)
    }

    /** A second phone, or Keep and connecting again: one lesson the student deleted by hand stays deleted. */
    @Test fun aHandDeletedLessonStaysDeletedOnConnectingAgain() = runBlocking {
        val steps = walk().also { it.fileGroups = setOf("1. skupina") }
        val first = steps.preview("X", today, database = database)
        val timetable = SchoolSyncPlanner.timetableID("mais", first.snapshot.scope)
        fun school(db: TabulaDatabase) = db.lessons.filter { it.timetableID == timetable && !it.isDeleted }.map { it.id }.toSet()
        val all = apply(DatabaseMutation.applySchoolSync(first.plannerPrevious, first.snapshot, confirmed = true, today = today), database)
        val connected = apply(DatabaseMutation.delete(school(all).first()), all)
        val again = steps.preview("X", today, database = connected)
        val back = apply(DatabaseMutation.applySchoolSync(previousForConnecting(again.plannerPrevious, again.snapshot, connected, today), again.snapshot, confirmed = true, today = today), connected)
        school(connected).size shouldBe 4
        school(back) shouldBe school(connected)
    }
}

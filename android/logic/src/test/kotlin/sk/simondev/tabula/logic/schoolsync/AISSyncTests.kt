package sk.simondev.tabula.logic.schoolsync

import java.io.File
import java.io.IOException
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.toJavaDuration
import kotlinx.coroutines.*
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.schedule.credits
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schoolsync.CalendarLinkApply
import sk.simondev.tabula.core.schoolsync.SchoolSyncPlanner
import sk.simondev.tabula.core.sync.RepositoryFileSystem
import sk.simondev.tabula.logic.editors.TimetableManagement
import sk.simondev.tabula.logic.schoolsync.AISFixtureWire.Mode
import sk.simondev.tabula.logic.state.DatabaseMutation

/**
 * SCHOOL_SYNC_AIS §6 and S5, S9–S13, S15, S22, S23 on a phone: the session, order of writes, kills, one operation at a time, the questions, two people, leaving.
 * The universities are the made-up ones; no network, and no real time is measured.
 */
class AISSyncTests {
    private val kit = SchoolPhoneKit("ais")
    private val events = kit.events
    private val own = kit.database.settings.activeTimetableID!!
    private val all = AISPart.entries.toSet()
    private val cookie = "CANARY-session-1"

    @AfterEach fun clean() = kit.clean()

    private inner class Phone(files: RepositoryFileSystem = kit.Files(), killAtFlush: Boolean = false) : SchoolPhoneKit.Phone(kit, killAtFlush) {
        var mode = Mode.normal
        /** Answers before the made-up university does. */
        var special: suspend (EduPageWireRequest) -> EduPageAnswer? = { null }
        var goodSession = cookie
        /** The ID of the signed-in study. */
        var person = AISFixtureWire.study
        private var clock: Instant = now
        val wire = FakeWire { request ->
            special(request) ?: run {
                val headers = request.headers.mapValues { (name, value) -> if (name == "Cookie") value.replace(goodSession, AISFixtureWire.ais2Session) else value }
                val answer = AISFixtureWire(today, mode, Duration.ZERO).send(EduPageWireRequest(request.url, request.method, headers, request.body), AISClient.maxBytes)
                EduPageAnswer(answer.status, answer.location, answer.cookies, String(answer.body).replace(AISFixtureWire.study, person).toByteArray(), answer.headers)
            }
        }
        val store = SchoolConnectionStore(kit.directory, AISConnection, kit.keys, files)
        val sync = AISSync(
            this, store, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), { id -> AISFixtureWire.ais2.takeIf { it.id == id } }, Dispatchers.Unconfined, Dispatchers.Unconfined,
        ) { university, pacer -> AISClient(university, wire, pacer, { maxOf(clock, now).also { later -> clock = later } }, { pause -> clock += pause.toJavaDuration() }) }
        val connection get() = sync.connection.value!!
        /** The next changes are refused. */
        var refusals = 0
        override fun apply(mutation: DatabaseMutation) = if (refusals-- > 0) CalendarLinkApply.refused else super.apply(mutation)

        suspend fun sheet(parts: Set<AISPart> = all, stays: Boolean = true, into: EntityID<Timetable>? = null, replacing: EntityID<Timetable>? = null, weeks: AISWeeks? = null): AISSync.Connected {
            val steps = AISConnecting(sync.sheetClient(AISFixtureWire.ais2))
            steps.signedIn(listOf(MAISSignInPolicy.Cookie("JSESSIONID", goodSession, AISFixtureWire.ais2.host, "/", isSecure = true))) shouldBe true
            if (steps.chosen == null) steps.chosen = steps.studies[0].id
            steps.read(parts, today)
            val result = steps.result(parts, weeks?.anchor, today)
            return AISSync.Connected(
                steps.university, steps.study!!, steps.name, stays, parts, weeks?.kept(result.weekTerm), result.timetable, replacing,
                result.student?.let { AISConnection.filtered(it, parts, emptySet()) }, into, emptyMap(), emptySet(), emptySet(), steps.session!!,
            )
        }

        fun connect(parts: Set<AISPart> = all, stays: Boolean = true, into: EntityID<Timetable>? = null, replacing: EntityID<Timetable>? = null, weeks: AISWeeks? = null) = runBlocking {
            sync.connect(sheet(parts, stays, into, replacing, weeks)).also { later(); wire.requests.clear() }
        }
        /** The timetable's 15 minutes are over. */
        fun later() { now = maxOf(now, clock).plusSeconds(16 * 60) }
        /** The student deletes the own timetable (never the only one). */
        fun deleteOwn() {
            val timetable = database!!.timetables.first { it.id == own }
            apply(DatabaseMutation.upsert(timetable.copy(id = SchoolSyncPlanner.id("timetable", "another", "test", "t"), sortIndex = 9)))
            apply(TimetableManagement.deleteMutation(own, database!!)!!)
        }
        fun refresh(manual: Boolean = true) = runBlocking { sync.refresh(manual) }
        fun signOut(deleteData: Boolean) = runBlocking { sync.signOut(deleteData) }

        val grades get() = database!!.grades.filter { !it.isDeleted && it.title == "B" && it.weightHundredths == 600 }
        val exams get() = database!!.exams.filter { !it.isDeleted && it.title == "Matematika 1" }
        val lessons get() = database!!.lessons.filter { lesson -> !lesson.isDeleted && database!!.timetables.any { !it.isDeleted && it.id == lesson.timetableID && it.name == "Aplikovaná informatika" } }
        val reads get() = wire.routes.map { it.substringBefore('?').substringAfterLast('/') }
    }

    private fun expectNoLeak(phone: Phone) {
        for (file in kit.directory.listFiles().orEmpty()) String(file.readBytes(), Charsets.ISO_8859_1).let { expect("CANARY" !in it && AISFixtureWire.token !in it, file.name) }
        expect("CANARY" !in String(kit.database.encoded()) && AISFixtureWire.study !in String(kit.database.encoded()) && "CANARY" !in "${phone.connection} ${phone.wire.requests}")
    }

    // Connect

    @Test fun oneSignInBringsLessonsGradesAndExams() {
        val phone = Phone()
        phone.connect() shouldBe null
        events shouldBe listOf("apply", "apply", "database", "session.secret", "connection.json")
        expect(phone.lessons.size == 4 && phone.grades.size == 1 && phone.exams.size == 1)
        // "This timetable": the grades are beside the lessons, on the lessons' subjects.
        phone.connection.student!!.into shouldBe phone.connection.timetableID
        expect(phone.grades[0].timetableID == phone.connection.timetableID && phone.lessons.any { it.subjectID == phone.grades[0].subjectID })
        phone.store.secret("session") shouldBe cookie
        expectNoLeak(phone)
        // The next start refreshes with the stored session: proof first, then the parts.
        Phone().run {
            hours(7)
            refresh(manual = false) shouldBe null
            reads shouldBe listOf("main.js", "get-access-token", "studia", "data", "ZL2026", "v2")
            expect(connection.status.lastSuccess == now && lessons.size == 4 && grades.size == 1)
            wire.requests.clear()
            refresh(manual = false) shouldBe null
            expect(wire.requests.isEmpty())
            // Again within the 15 minutes: everything but the timetable, and no new token.
            refresh() shouldBe null
            reads shouldBe listOf("studia", "ZL2026", "v2")
        }
    }

    @Test fun gradesGoIntoTheStudentsTimetableOrAlone() {
        val phone = Phone()
        phone.connect(setOf(AISPart.grades, AISPart.exams), into = own) shouldBe null
        expect(phone.connection.timetable == null && phone.lessons.isEmpty() && phone.grades[0].timetableID == own && phone.exams[0].timetableID == own)
        phone.refresh() shouldBe null
        expect("data" !in phone.reads && phone.grades.size == 1)
    }

    /** The grades step fails (their timetable is gone): the lessons stay connected, and the problem is said. */
    @Test fun aFailedGradesStepKeepsTheTimetable() = runBlocking<Unit> {
        val phone = Phone()
        val sheet = phone.sheet(into = own)
        phone.deleteOwn()
        phone.sync.connect(sheet) shouldBe "schoolSync.error.timetableDeleted"
        expect(phone.connection.timetable != null && phone.connection.student == null && phone.lessons.size == 4 && phone.grades.isEmpty() && phone.sync.hasSession.value)
        phone.later()
        phone.sync.refresh(manual = true) shouldBe null
        phone.reads.takeLast(1) shouldBe listOf("data")
        // Only grades, and nowhere to put them (deleted above): no connection at all.
        val alone = Phone()
        val grades = alone.sheet(setOf(AISPart.grades), into = own)
        kit.directory.deleteRecursively()
        alone.sync.connect(grades) shouldBe "schoolSync.error.timetableDeleted"
        alone.sync.connection.value shouldBe null
    }

    @ParameterizedTest @ValueSource(strings = ["database", "session.secret", "connection.json"])
    fun aKillWhileConnectingLeavesNoSession(at: String) {
        kit.killed { (if (at == "database") Phone(killAtFlush = true) else Phone(kit.Files(killAt = at))).connect() }
        Phone().run {
            refresh(manual = false) shouldBe null
            expect(sync.connection.value == null && kit.files().isEmpty() && kit.keys.key() == null && wire.requests.isEmpty(), kit.files())
            connect() shouldBe null
            expect(lessons.size == 4 && grades.size == 1 && exams.size == 1)
        }
    }

    @Test fun whatCannotBeKeptIsSaid() = runBlocking<Unit> {
        Phone(kit.Files(failAt = "session.secret")).run {
            connect() shouldBe "mais.error.keychain"
            expect(!connection.staySignedIn && sync.hasSession.value && grades.size == 1)
            runBlocking { sync.setStaySignedIn(true) } shouldBe "mais.error.keychainStay"
        }
        Phone(kit.Files(failAt = "connection.json")).connect() shouldBe "mais.error.save"
        Phone().run { flushes = false; connect() shouldBe "mais.error.save" }
        val phone = Phone()
        phone.backsUp = false
        phone.connect(replacing = own) shouldBe "settings.backup.error.copyFailed"
        // Cancelled while it waited: nothing happens.
        val sheet = phone.sheet(setOf(AISPart.grades), into = own)
        events.clear()
        val gate = CompletableDeferred<Unit>()
        val busy = launch(Dispatchers.Unconfined) { phone.sync.steps { gate.await() } }
        launch(Dispatchers.Unconfined) { phone.sync.connect(sheet) }.cancelAndJoin()
        gate.complete(Unit)
        busy.join()
        phone.sync.refresh(manual = true)
        expect("apply" !in events, events)
    }

    /** Without "Stay signed in": one clear message at the next start, no request, no further try by itself. */
    @Test fun theSessionStaysInMemoryUnlessAsked() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect(stays = false) shouldBe null
        kit.files() shouldBe listOf("connection.json")
        phone.sync.refresh(manual = true) shouldBe null
        phone.sync.setStaySignedIn(true) shouldBe null
        kit.files() shouldBe listOf("connection.json", "session.secret")
        phone.sync.setStaySignedIn(false) shouldBe null
        expect(kit.files() == listOf("connection.json") && phone.sync.hasSession.value)
        Phone().run {
            sync.refresh(manual = true) shouldBe "ais.error.sessionExpired"
            hours(200)
            sync.refresh(manual = false) shouldBe null
            expect(wire.requests.isEmpty() && !sync.hasSession.value && grades.size == 1)
        }
    }

    /**
     * A refresh between two steps of the sheet keeps the connection's session, and the sheet keeps its own: nobody's timetable comes with another's sign-in.
     * The pacing stays one for both.
     */
    @Test fun theSheetAndARefreshNeverShareASession() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect()
        val other = "CANARY-other"
        phone.special = { request ->
            if (other !in request.cookie.orEmpty()) null else AISFixtureWire(phone.today, Mode.newStudy, Duration.ZERO).send(
                EduPageWireRequest(request.url, request.method, request.headers + ("Cookie" to "JSESSIONID=${AISFixtureWire.ais2Session}"), request.body), AISClient.maxBytes,
            )
        }
        val steps = AISConnecting(phone.sync.sheetClient(AISFixtureWire.ais2))
        steps.signedIn(listOf(MAISSignInPolicy.Cookie("JSESSIONID", other, AISFixtureWire.ais2.host, "/", isSecure = true))) shouldBe true
        phone.wire.requests.clear()
        phone.sync.refresh(manual = true) shouldBe null
        expect(phone.wire.requests.isNotEmpty() && phone.wire.requests.none { other in it.cookie.orEmpty() })
        phone.wire.requests.clear()
        steps.read(setOf(AISPart.grades), phone.today)
        phone.wire.requests.map { it.cookie } shouldBe listOf("JSESSIONID=$other")
        steps.session?.value shouldBe other
        failsWith(AISFailure(AISProblem.tooSoon)) { runBlocking { steps.read(setOf(AISPart.timetable), phone.today) } }   // the refresh read it just now
        phone.store.secret("session") shouldBe cookie
    }

    /** A sign-in that failed leaves no session in the connection's client. */
    @Test fun aFailedSignInLeavesNoSession() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect()
        phone.goodSession = "CANARY-session-2"
        phone.sync.refresh(manual = true)
        phone.mode = Mode.unavailable
        phone.sync.signedInAgain(EduPageSecret("CANARY-session-2")) shouldBe "ais.error.unavailable"
        expect(phone.sync.client(AISFixtureWire.ais2).cookie == null && !phone.sync.hasSession.value)
    }

    /** Delete in two steps: when the grades step is refused, the lessons are still there, and Delete can be tried again. */
    @Test fun aRefusedGradesStepDeletesNoLessons() {
        val phone = Phone()
        phone.connect()
        phone.refusals = 1
        phone.signOut(deleteData = true) shouldBe "share.preview.error.apply"
        expect(phone.lessons.size == 4 && phone.grades.size == 1 && phone.sync.connection.value != null)
        phone.signOut(deleteData = true) shouldBe null
        expect(phone.lessons.isEmpty() && phone.grades.isEmpty() && phone.sync.connection.value == null)
    }

    // Sign in again, another person

    @Test fun anEndedSessionIsSaidOnceAndSignInGoesOn() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect()
        phone.goodSession = "CANARY-session-2"   // the old one is dead
        phone.sync.refresh(manual = true) shouldBe "ais.error.sessionExpired"
        expect(kit.files() == listOf("connection.json") && !phone.sync.hasSession.value && phone.sync.client(AISFixtureWire.ais2).cookie == null)
        phone.wire.requests.clear()
        phone.hours(50)
        phone.sync.refresh(manual = false) shouldBe null
        expect(phone.wire.requests.isEmpty())
        phone.sync.signedInAgain(EduPageSecret("CANARY-session-2")) shouldBe null
        expect(phone.connection.status.problem == null && phone.store.secret("session") == "CANARY-session-2")
        expectNoLeak(phone)
    }

    /** A much smaller answer right after signing in: the session works, so "sign in again" goes and only the question stays. */
    @Test fun signingInWithAQuestionIsNoEndedSession() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect()
        phone.goodSession = "CANARY-session-2"
        phone.sync.refresh(manual = true)
        phone.special = { if (it.route.startsWith("/ais/rest/apps/rozvrh/data")) EduPageAnswer(200, body = """{"data":[]}""".toByteArray()) else null }
        phone.sync.signedInAgain(EduPageSecret("CANARY-session-2")) shouldBe null
        expect(phone.sync.pending.value is AISSync.Pending.OfTimetable && phone.connection.status.problem == null && phone.lessons.size == 4)
        // A newer, normal answer: the old question is never applied over it.
        phone.special = { null }
        phone.later()
        phone.sync.refresh(manual = true) shouldBe null
        phone.sync.pending.value shouldBe null
        phone.sync.applyPending() shouldBe null
        phone.lessons.size shouldBe 4
    }

    @Test fun applyAnywayAppliesOnlyTheAnswerThatWasAsked() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect()
        phone.special = { if (it.route.startsWith("/ais/rest/apps/rozvrh/data")) EduPageAnswer(200, body = """{"data":[]}""".toByteArray()) else null }
        phone.sync.refresh(manual = true) shouldBe null
        phone.sync.dismissPending()
        phone.sync.applyPending() shouldBe null
        phone.lessons.size shouldBe 4
        phone.later()
        phone.sync.refresh(manual = true)
        phone.sync.applyPending() shouldBe null
        expect(phone.sync.pending.value == null && phone.lessons.none { lesson -> (lesson.validity as? LessonValidity.Range)?.range?.end?.let { it >= phone.today } != false } && phone.grades.size == 1)
    }

    /** A refresh within the timetable's 15 minutes does not read it: the open question stays, and it is no success. */
    @Test fun aQuestionStaysWhileItsTimetableIsNotRead() {
        val phone = Phone()
        phone.connect()
        val connected = phone.connection.status.lastSuccess
        phone.special = { if (it.route.startsWith("/ais/rest/apps/rozvrh/data")) EduPageAnswer(200, body = """{"data":[]}""".toByteArray()) else null }
        phone.refresh() shouldBe null
        val asked = phone.sync.pending.value
        phone.wire.requests.clear()
        phone.refresh() shouldBe null
        expect("data" !in phone.reads && phone.reads.isNotEmpty())
        expect(asked is AISSync.Pending.OfTimetable && phone.sync.pending.value === asked && phone.connection.status.lastSuccess == connected)
    }

    /** One question at a time: much smaller grades do not replace the open question about the timetable; once it is answered they ask themselves. */
    @Test fun aGradesQuestionDoesNotReplaceATimetableQuestion() {
        val phone = Phone()
        fun grades(count: Int) = EduPageAnswer(200, body = (1..count).joinToString(",", "{\"znamky\":[", "]}") {
            """{"predmetSkratka":"KI/P$it","predmetNazov":"Predmet $it","kredit":6,"kodSemesterSK":"Z","hodnotenieKod":"B","hodnotenieDatum":"${phone.today.adding(days = -5).isoString}"}"""
        }.toByteArray())
        phone.special = { if ("/znamky/" in it.route) grades(4) else null }
        phone.connect() shouldBe null
        phone.grades.size shouldBe 4
        phone.special = { if (it.route.startsWith("/ais/rest/apps/rozvrh/data")) EduPageAnswer(200, body = """{"data":[]}""".toByteArray()) else if ("/znamky/" in it.route) grades(4) else null }
        phone.refresh() shouldBe null
        val asked = phone.sync.pending.value
        expect(asked is AISSync.Pending.OfTimetable)
        phone.special = { if ("/znamky/" in it.route) grades(1) else null }
        phone.wire.requests.clear()
        phone.refresh() shouldBe null   // within the timetable's 15 minutes: only grades and exams are read
        expect("data" !in phone.reads && "ZL2026" in phone.reads && phone.sync.pending.value === asked && phone.grades.size == 4)
        phone.sync.dismissPending()
        phone.refresh() shouldBe null
        expect(phone.sync.pending.value is AISSync.Pending.OfStudent && phone.grades.size == 4)
    }

    /** As iOS: the field names for the report go only with a full success, not with a question or a refused write. */
    @Test fun theReportFieldsStayUntilARefreshSucceeds() {
        val phone = Phone()
        phone.connect()
        phone.mode = Mode.unknownField
        phone.refresh() shouldBe "ais.error.unexpectedAnswer"
        val fields = listOf("(root).novyZoznam")
        phone.mode = Mode.normal
        phone.special = { if (it.route.startsWith("/ais/rest/apps/rozvrh/data")) EduPageAnswer(200, body = """{"data":[]}""".toByteArray()) else null }
        phone.later()
        phone.refresh() shouldBe null
        expect(phone.sync.pending.value != null && phone.connection.reportFields == fields)
        phone.special = { null }
        phone.later()
        phone.refusals = 1
        phone.refresh() shouldBe AISProblem.refused.l10nKey
        phone.connection.reportFields shouldBe fields
        phone.later()
        phone.refresh() shouldBe null
        phone.connection.reportFields shouldBe emptyList()
    }

    /** Bc. → Mgr., or another account: nothing is read into the old connection; connecting the new study makes a second timetable and leaves the old one. */
    @Test fun aNewStudyIsConnectedBesideTheOldOne() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect()
        val old = phone.connection.timetableID!!
        phone.mode = Mode.newStudy
        phone.sync.refresh(manual = true) shouldBe "ais.error.wrongPerson"
        expect("data" !in phone.reads && phone.connection.status.isPaused && !phone.sync.hasSession.value && phone.lessons.size == 4)
        phone.later()
        phone.connect() shouldBe null
        expect(phone.connection.person == AISFixtureWire.newStudy && phone.connection.timetableID != old && phone.connection.status.problem == null)
        expect(phone.lessons.count { it.timetableID == old } == 4 && phone.grades.size == 2)
        // Delete takes only the new study's data.
        phone.sync.signOut(deleteData = true) shouldBe null
        expect(phone.lessons.size == 4 && phone.grades.size == 1)
    }

    /** Two people on one phone: each has an own timetable and grades; each Delete takes only its own. */
    @Test fun twoPeopleOnOnePhone() {
        val phone = Phone()
        phone.connect(into = own)
        phone.signOut(deleteData = false) shouldBe null
        phone.person = "S9999"
        phone.connect(into = own) shouldBe null
        expect(phone.grades.size == 2 && phone.exams.size == 2 && phone.lessons.size == 8)
        phone.signOut(deleteData = true) shouldBe null
        expect(phone.grades.size == 1 && phone.exams.size == 1 && phone.lessons.size == 4)
        phone.person = AISFixtureWire.study   // the first one again: nothing twice
        phone.connect(into = own) shouldBe null
        expect(phone.grades.size == 1 && phone.exams.size == 1 && phone.lessons.size == 4)
    }

    // Answers

    @Test fun anAnswerNobodyUnderstandsChangesNothingAndKeepsTheFieldNames() {
        val phone = Phone()
        phone.connect()
        val before = phone.database
        phone.mode = Mode.unknownField
        phone.refresh() shouldBe "ais.error.unexpectedAnswer"
        expect(phone.connection.reportFields == listOf("(root).novyZoznam") && phone.database === before && phone.sync.hasSession.value)
        Phone().run { refresh(manual = false); connection.reportFields shouldBe listOf("(root).novyZoznam") }
        phone.mode = Mode.normal
        phone.later()
        phone.refresh() shouldBe null
        phone.connection.reportFields shouldBe emptyList()
        // Offline in the background is no failure.
        phone.special = { throw IOException("offline") }
        phone.isAppActive = false
        phone.refresh() shouldBe null
        phone.connection.status.failures shouldBe 0
    }

    /** The timetable starts to run in odd weeks: the question, then the same answers decoded again without a request. */
    @Test fun theOddWeekQuestionNeedsNoNewRequest() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect()
        phone.mode = Mode.oddWeeks
        phone.sync.refresh(manual = true) shouldBe "ais.error.weekParityNeeded"
        expect(phone.connection.status.isPaused && phone.lessons.size == 4)
        phone.wire.requests.clear()
        phone.sync.answerWeeks(AISWeeks(phone.today)) shouldBe null
        expect(phone.wire.requests.isEmpty() && phone.lessons.size == 5 && phone.connection.status.problem == null && phone.connection.weeks?.term != null)
        phone.later()
        phone.sync.refresh(manual = true) shouldBe null   // not asked again
        // After a restart the held answers are gone: the university is asked.
        Phone().run {
            mode = Mode.oddWeeks
            later()
            sync.refresh(manual = false)
            sync.answerWeeks(AISWeeks(null)) shouldBe null
            expect("data" in reads && lessons.size == 5)
        }
    }

    /** AiS2 reads one year: in the next one the credits of passed subjects stay. */
    @Test fun creditsOfLastYearStay() {
        val phone = Phone()
        phone.connect(into = own)
        fun credits() = phone.database!!.subjects.filter { !it.isDeleted && it.timetableID == own && it.name == "Programovanie 1" }.map { it.credits?.hundredths }
        credits() shouldBe listOf(600)
        phone.special = { request ->
            when {
                "/znamky/" in request.route -> EduPageAnswer(200, body = """{"znamky":[{"predmetSkratka":"KI/PROG2","predmetNazov":"Programovanie 2","kredit":5,"kodSemesterSK":"Z","hodnotenieKod":null}]}""".toByteArray())
                else -> null
            }
        }
        phone.refresh()
        if (phone.sync.pending.value != null) runBlocking { phone.sync.applyPending() } shouldBe null
        credits() shouldBe listOf(600)
    }

    @Test fun switchesAndSubjectsFromSettings() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect(into = own)
        phone.sync.setPart(AISPart.timetable, isOn = false)
        phone.sync.refresh(manual = true) shouldBe null
        expect("data" !in phone.reads && phone.lessons.size == 4)
        for (part in AISPart.entries) phone.sync.setPart(part, isOn = false)
        phone.wire.requests.clear()
        phone.sync.refresh(manual = true) shouldBe null
        expect(phone.wire.requests.isEmpty())
        // The grade moves to another subject of the student at once, without a request; a failed run is carried on.
        val mine = phone.database!!.subjects.first { !it.isDeleted && it.timetableID == own && it.name != "Programovanie 1" }
        phone.isReadOnly = true
        phone.sync.setSubjects(mapOf("KI/PROG1" to mine.id), emptySet()) shouldBe "mais.problem.refused"
        phone.connection.student!!.corrected shouldBe setOf("KI/PROG1")
        phone.isReadOnly = false
        phone.sync.setSubjects(mapOf("KI/PROG1" to mine.id), emptySet()) shouldBe null
        expect(phone.grades[0].subjectID == mine.id && phone.connection.student!!.corrected.isEmpty())
        phone.sync.setSubjects(emptyMap(), setOf("KI/PROG1")) shouldBe null
        expect(phone.grades.isEmpty() && phone.wire.requests.isEmpty())
        // Add as New brings them back.
        val snapshot = phone.connection.student!!.previous!!
        val matches = MAISSubjectChoice.matches(mapOf("KI/PROG1" to MAISSubjectChoice.New), snapshot.scope, snapshot.source)
        phone.sync.setSubjects(matches, emptySet())
        phone.sync.setPart(AISPart.grades, isOn = true)
        phone.sync.refresh(manual = true) shouldBe null
        phone.grades.size shouldBe 1
    }

    @Test fun keepSyncingThereIsFoundAgainAfterARestart() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect(into = own)
        val school = phone.connection.timetableID!!
        phone.apply(TimetableManagement.deleteMutation(own, phone.database!!)!!)
        // Another phone connected the same student's grades to the other timetable.
        phone.apply(DatabaseMutation.applySchoolSyncInto(school, null, phone.connection.student!!.previous!!, confirmed = true, today = phone.today))
        phone.sync.refresh(manual = true) shouldBe "schoolSync.error.timetableDeleted"
        phone.sync.elsewhere.value shouldBe school
        kit.database = phone.database!!
        Phone().run {
            later()
            sync.refresh(manual = false)
            sync.elsewhere.value shouldBe null
            sync.locateElsewhere()
            sync.elsewhere.value shouldBe school
            sync.keepSyncing(school) shouldBe null
            expect(connection.student!!.into == school && connection.status.problem == null && sync.elsewhere.value == null && grades.size == 1)
        }
    }

    // Leaving

    @Test fun signOutWorksOfflineAndDeletesWhatTheUniversityBrought() = runBlocking<Unit> {
        val before = kit.database
        val phone = Phone()
        phone.connect()
        val made = phone.database!!.subjects.filter { subject -> !subject.isDeleted && before.subjects.none { it.id == subject.id } }.map { it.id }.toSet()
        expect(made.isNotEmpty())
        phone.special = { awaitCancellation() }
        val refresh = async(Dispatchers.Unconfined) { phone.sync.refresh(manual = true) }
        phone.sync.signOut(deleteData = true) shouldBe null
        refresh.await()
        expect(phone.sync.connection.value == null && kit.files().isEmpty() && phone.sync.client(AISFixtureWire.ais2).cookie == null)
        expect(phone.lessons.isEmpty() && phone.grades.isEmpty() && phone.exams.isEmpty())
        phone.database!!.subjects.filter { !it.isDeleted && it.id in made }.map { it.name } shouldBe emptyList()
        for (subject in before.subjects.filter { !it.isDeleted }) expect(phone.database!!.subjects.first { it.id == subject.id } == subject)
        // Connected again: everything is back.
        phone.special = { null }
        phone.later()
        phone.connect() shouldBe null
        expect(phone.lessons.size == 4 && phone.grades.size == 1 && phone.exams.size == 1)
        // Full storage at Delete: the connection stays and says so; the session is gone all the same.
        phone.flushes = false
        phone.sync.signOut(deleteData = true) shouldBe "school.delete.error.save"
        expect(phone.sync.connection.value != null && "session.secret" !in kit.files() && !phone.sync.hasSession.value)
        phone.flushes = true
        phone.sync.signOut(deleteData = true) shouldBe null
        phone.sync.connection.value shouldBe null
    }

    @Test fun anUnknownUniversityInTheFileIsNeverAsked() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect()
        File(kit.directory, "connection.json").let { it.writeText(it.readText().replace("demo-ais2", "evil.example")) }
        Phone().run {
            sync.refresh(manual = true) shouldBe null
            expect(wire.requests.isEmpty())
            sync.signOut(deleteData = false) shouldBe null
        }
    }
}

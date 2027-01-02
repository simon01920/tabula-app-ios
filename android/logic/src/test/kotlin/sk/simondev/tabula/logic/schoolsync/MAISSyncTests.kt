package sk.simondev.tabula.logic.schoolsync

import java.io.IOException
import kotlin.time.Duration
import kotlinx.coroutines.*
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.mais.MAISStep
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.sync.RepositoryFileSystem
import sk.simondev.tabula.logic.editors.TimetableManagement
import sk.simondev.tabula.logic.schoolsync.MAISConnection.Part
import sk.simondev.tabula.logic.schoolsync.MAISConnection.StudentPart
import sk.simondev.tabula.logic.state.DatabaseMutation

/**
 * SCHOOL_SYNC_MAIS §4 and S5, S9–S13, S15, S22, S23 on a phone: the session, order of writes, kills, one operation at a time, two people, leaving. The
 * university is the made-up one; no network, and no real time is measured.
 */
class MAISSyncTests {
    private val kit = SchoolPhoneKit("mais")
    private val events = kit.events
    private val own = kit.database.settings.activeTimetableID!!

    @AfterEach fun clean() = kit.clean()

    private inner class Phone(files: RepositoryFileSystem = kit.Files(), killAtFlush: Boolean = false, keys: SecretKeys = kit.keys) : SchoolPhoneKit.Phone(kit, killAtFlush) {
        /** Answers before the made-up university does. */
        var special: suspend (EduPageWireRequest) -> EduPageAnswer? = { null }
        private val demo = MAISFixtureWire(today, delay = Duration.ZERO)
        /** The good session has this name; the made-up university knows only its own. */
        var goodSession = "CANARY-session-1"
        /** The name on every signed-in page. */
        var person = MAISFixtureWire.owner
        val wire = FakeWire { request ->
            special(request) ?: run {
                val headers = request.headers.mapValues { (name, value) -> if (name == "Cookie") value.replace(goodSession, MAISFixtureWire.session) else value }
                val answer = demo.send(EduPageWireRequest(request.url, request.method, headers, request.body), MAISClient.maxBytes)
                EduPageAnswer(answer.status, answer.location, answer.cookies, String(answer.body).replace(MAISFixtureWire.owner, person).toByteArray())
            }
        }
        val store = SchoolConnectionStore(kit.directory, MAISConnection, keys, files)
        val sync = MAISSync(this, store, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), wire, Dispatchers.Unconfined, Dispatchers.Unconfined, Duration.ZERO)
        val student get() = sync.connection.value.student!!
        val timetable get() = sync.connection.value.timetable!!

        suspend fun timetableSheet(): MAISSync.TimetableConnected {
            val steps = MAISTimetableConnecting(MAISFixtureWire.university, wire = wire, pause = Duration.ZERO)
            steps.start()
            for ((step, values) in listOf(
                MAISStep.faculty to listOf("1"), MAISStep.term to listOf("105"), MAISStep.programme to listOf("777"), MAISStep.year to listOf("PRVY"), MAISStep.groups to emptyList(),
            )) steps.choose(step, values)
            steps.fileGroups = setOf("1. skupina")
            val preview = steps.preview(steps.name, today, database = database)
            return MAISSync.TimetableConnected(steps.university, steps.choice, steps.labels.values.toList(), steps.name, preview.snapshot, preview.plannerPrevious)
        }
        fun connectTimetable(replacing: EntityID<Timetable>? = null) = runBlocking { sync.connectTimetable(timetableSheet(), replacing).also { wire.requests.clear() } }

        suspend fun studentSheet(stays: Boolean, into: EntityID<Timetable>, parts: Set<Part> = Part.entries.toSet()): MAISSync.StudentConnected {
            val session = EduPageSecret(goodSession)
            val read = MAISRefresh.student(MAISFixtureWire.university, person, null, wire, session, today, Duration.ZERO)
            return MAISSync.StudentConnected(
                MAISFixtureWire.university, person, parts, stays, into, emptyMap(), emptySet(), emptySet(), StudentPart.filtered(read.snapshot, parts, emptySet()), session,
            )
        }
        fun connectStudent(stays: Boolean = false, into: EntityID<Timetable> = own) = runBlocking { sync.connectStudent(studentSheet(stays, into)).also { wire.requests.clear() } }

        fun refresh(manual: Boolean = true) = runBlocking { sync.refresh(manual) }
        fun signOut(deleteData: Boolean) = runBlocking { sync.signOut(deleteData) }
        fun removeTimetable(deleteLessons: Boolean) = runBlocking { sync.removeTimetable(deleteLessons) }
        val signedInRequests get() = wire.requests.filter { it.route.startsWith("/student/") }

        /** The live grades of the made-up university: a final one and a partial one, and Algebra's. */
        val grades get() = database!!.grades.filter { !it.isDeleted && it.title in setOf("A", "B", "A · Priebežný test") }
        val exams get() = database!!.exams.filter { !it.isDeleted && it.title in setOf("Dejiny vedy", "Algebra 2") }
        val lessons get() = database!!.lessons.count { lesson -> !lesson.isDeleted && database!!.timetables.any { it.id == lesson.timetableID && "informatika" in it.name } }
    }

    /** No secret is in any file of the phone, in the database or in what prints. */
    private fun expectNoLeak(phone: Phone) {
        for (file in kit.directory.listFiles().orEmpty()) expect("CANARY" !in String(file.readBytes(), Charsets.ISO_8859_1), file.name)
        expect("CANARY" !in String(kit.database.encoded()) && "CANARY" !in "${phone.sync.connection.value} ${phone.sync.pending.value} ${phone.wire.requests}")
    }

    // Connect

    @Test fun theTwoPartsAreIndependent() {
        val phone = Phone()
        phone.connectTimetable() shouldBe null
        events shouldBe listOf("apply", "database", "connection.json")
        expect(phone.lessons == 5 && phone.grades.isEmpty() && kit.files() == listOf("connection.json") && kit.keys.key() == null)
        phone.connectStudent() shouldBe null
        expect(phone.grades.size == 3 && phone.exams.size == 2 && phone.lessons == 5)
        phone.grades.map { it.timetableID }.toSet() shouldBe setOf(own)
        phone.timetable.labels shouldBe listOf("Fakulta prírodných vied (FPV)", "ZS 2026/2027", "Aplikovaná informatika (Bc.)", "Prvý")
        phone.signOut(deleteData = true) shouldBe null
        expect(phone.sync.connection.value.student == null && phone.lessons == 5 && phone.grades.isEmpty() && phone.exams.isEmpty())
        phone.refresh() shouldBe null
        phone.removeTimetable(deleteLessons = true) shouldBe null
        expect(phone.sync.connection.value.isEmpty && phone.lessons == 0 && kit.files().isEmpty())
    }

    @Test fun theSessionStaysInMemoryUnlessAsked() {
        val phone = Phone()
        phone.connectStudent(stays = false) shouldBe null
        events shouldBe listOf("apply", "database", "connection.json")
        expect(kit.files() == listOf("connection.json") && phone.sync.hasSession.value && !phone.student.staySignedIn)
        phone.refresh() shouldBe null
        expect(phone.signedInRequests.isNotEmpty())
        expectNoLeak(phone)
        // The next start: the sign-in is gone, which is said once; nothing is asked, and no further try comes by itself.
        Phone().run {
            refresh() shouldBe "mais.error.sessionExpired"
            expect(signedInRequests.isEmpty() && !sync.hasSession.value && student.status.isPaused)
            hours(200)
            refresh(manual = false) shouldBe null
            expect(wire.requests.isEmpty() && grades.size == 3)
        }
    }

    @Test fun staySignedInKeepsAnEncryptedSession() {
        val phone = Phone()
        phone.connectStudent(stays = true) shouldBe null
        events shouldBe listOf("apply", "database", "session.secret", "connection.json")
        phone.store.secret("session") shouldBe "CANARY-session-1"
        expectNoLeak(phone)
        Phone().run {
            refresh() shouldBe null
            expect(signedInRequests.all { it.cookie == "JSESSIONID=CANARY-session-1" } && signedInRequests.size > 5)
            // Turned off: gone from the store at once, kept in memory; on again: back.
            runBlocking { sync.setStaySignedIn(false) } shouldBe null
            expect(kit.files() == listOf("connection.json") && sync.hasSession.value && !student.staySignedIn)
            refresh() shouldBe null
            runBlocking { sync.setStaySignedIn(true) } shouldBe null
            expect(kit.files() == listOf("connection.json", "session.secret") && student.staySignedIn)
        }
    }

    /** MAIS gives a new session on the way: that one is kept, where the switch says. */
    @Test fun aRenewedSessionIsKept() {
        val phone = Phone()
        phone.connectStudent(stays = true)
        phone.special = { if (it.route.startsWith("/student/home.mais")) EduPageAnswer(200, cookies = mapOf("JSESSIONID" to EduPageSecret(MAISFixtureWire.session)), body =
            MAISFixtureWire(phone.today, delay = Duration.ZERO).send(EduPageWireRequest(it.url, headers = mapOf("Cookie" to "JSESSIONID=${MAISFixtureWire.session}")), 1 shl 20).body) else null }
        phone.refresh() shouldBe null
        phone.store.secret("session") shouldBe MAISFixtureWire.session
    }

    /** Killed between any two writes: the next start keeps no session nobody wants, and connecting again doubles nothing. */
    @ParameterizedTest @ValueSource(strings = ["database", "session.secret", "connection.json"])
    fun aKillWhileConnectingLeavesNoSession(at: String) {
        for (hasTimetable in listOf(false, true)) {
            if (hasTimetable) Phone().connectTimetable() shouldBe null
            kit.killed { (if (at == "database") Phone(killAtFlush = true) else Phone(kit.Files(killAt = at))).run { refresh(manual = false); connectStudent(stays = true) } }
            Phone().run {
                refresh(manual = false) shouldBe null
                expect(sync.connection.value.student == null && "session.secret" !in kit.files() && signedInRequests.isEmpty(), kit.files())
                expect(hasTimetable || kit.files().isEmpty() && kit.keys.key() == null)
                connectStudent(stays = true) shouldBe null
                expect(grades.size == 3 && exams.size == 2, grades.map { it.title })
                signOut(deleteData = true) shouldBe null
            }
        }
    }

    @Test fun whatCannotBeKeptIsSaid() {
        // The store refuses the session: everything is in, and the switch says so.
        Phone(kit.Files(failAt = "session.secret")).run {
            connectStudent(stays = true) shouldBe "mais.error.keychain"
            expect(!student.staySignedIn && sync.hasSession.value && grades.size == 3)
            refresh() shouldBe null
            runBlocking { sync.setStaySignedIn(true) } shouldBe "mais.error.keychainStay"
            expect(!student.staySignedIn && sync.hasSession.value)
        }
        Phone(kit.Files(failAt = "connection.json")).run { connectTimetable() shouldBe "mais.error.save" }
        Phone().run { flushes = false; connectStudent() shouldBe "mais.error.save" }
    }

    @Test fun cancelCountsUntilTheChange() = runBlocking<Unit> {
        val phone = Phone()
        val timetable = phone.timetableSheet()
        val student = phone.studentSheet(stays = true, own)
        phone.backsUp = false
        phone.sync.connectTimetable(timetable, own) shouldBe "settings.backup.error.copyFailed"
        phone.backsUp = true
        events.clear()
        val gate = CompletableDeferred<Unit>()
        val busy = launch(Dispatchers.Unconfined) { phone.sync.steps { gate.await() } }
        val cancelled = listOf(
            launch(Dispatchers.Unconfined) { phone.sync.connectTimetable(timetable, own) }, launch(Dispatchers.Unconfined) { phone.sync.connectStudent(student) },
        )
        cancelled.forEach { it.cancelAndJoin() }
        gate.complete(Unit)
        busy.join()
        phone.sync.refresh(manual = true)   // after everything that waited
        expect(events.isEmpty() && phone.sync.connection.value.isEmpty && kit.files().isEmpty(), events)
    }

    // An ended session, another person

    @Test fun anEndedSessionIsSaidOnceAndTheTimetableGoesOn() {
        val phone = Phone()
        phone.connectTimetable()
        phone.connectStudent(stays = true)
        phone.goodSession = "CANARY-session-2"   // the old one is dead
        phone.refresh() shouldBe "mais.error.sessionExpired"
        expect("session.secret" !in kit.files() && !phone.sync.hasSession.value && phone.timetable.status.problem == null && phone.grades.size == 3)
        phone.wire.requests.clear()
        phone.hours(7)
        phone.refresh(manual = false) shouldBe null
        expect(phone.signedInRequests.isEmpty() && phone.wire.requests.isNotEmpty() && phone.timetable.status.lastSuccess == phone.now)

        // Sign In: the grades part only, and the switch still counts.
        phone.wire.requests.clear()
        runBlocking { phone.sync.signedInAgain(EduPageSecret("CANARY-session-2")) } shouldBe null
        expect(phone.wire.requests.all { it.route.startsWith("/student/") } && phone.student.status.problem == null && phone.store.secret("session") == "CANARY-session-2")
        expectNoLeak(phone)
    }

    /** A much smaller answer right after signing in: the session works, so "sign in again" goes and only the question stays. */
    @Test fun signingInWithAQuestionIsNoEndedSession() = runBlocking<Unit> {
        val phone = Phone()
        phone.special = { if (it.isGrades) answer(more(it, phone)) else null }
        phone.sync.connectStudent(phone.studentSheet(stays = true, own)) shouldBe null
        phone.special = { null }
        phone.goodSession = "CANARY-session-2"
        phone.sync.refresh(manual = true) shouldBe "mais.error.sessionExpired"
        phone.sync.signedInAgain(EduPageSecret("CANARY-session-2")) shouldBe null
        expect(phone.sync.pending.value is MAISSync.Pending.OfStudent && phone.student.status.problem == null && phone.grades.size == 9)
    }

    @Test fun anotherPersonsSessionIsDropped() {
        val phone = Phone()
        phone.connectStudent(stays = true)
        phone.person = "Bea Iná"
        runBlocking { phone.sync.signedInAgain(EduPageSecret("CANARY-session-1")) } shouldBe "mais.error.notYourData"
        expect("session.secret" !in kit.files() && !phone.sync.hasSession.value && phone.grades.size == 3 && phone.student.owner == MAISFixtureWire.owner)
    }

    @Test fun cancellingSignInAgainStopsItsRequestsAndKeepsNothing() = runBlocking<Unit> {
        val phone = Phone()
        phone.connectStudent(stays = false)
        val before = phone.sync.connection.value
        phone.special = { if ("mojeStudium" in it.route) awaitCancellation() else null }
        val signIn = launch(Dispatchers.Unconfined) { phone.sync.signedInAgain(EduPageSecret("CANARY-session-1")) }
        signIn.cancelAndJoin()
        phone.special = { null }
        phone.sync.connection.value shouldBe before
        phone.wire.requests.size shouldBe 2
        phone.sync.refresh(manual = true) shouldBe null   // nothing is stuck
    }

    /**
     * Sign Out with Delete and signing in again brings everything back, also the subjects the sync had made, into the same or another timetable; a grade the
     * student had changed stays as it is. With Keep, or while another phone is connected, one deleted by hand stays deleted.
     */
    @Test fun connectingAgainAfterDeleteBringsTheGradesBack() {
        val phone = Phone()
        phone.connectStudent()
        val all = phone.grades.map { it.id }.toSet()
        val changed = phone.grades.first { it.title == "B" }.copy(weightHundredths = 777)
        phone.apply(DatabaseMutation.upsert(changed))
        phone.signOut(deleteData = true) shouldBe null
        phone.grades.map { it.id } shouldBe listOf(changed.id)
        phone.connectStudent() shouldBe null
        expect(phone.grades.map { it.id }.toSet() == all && phone.exams.size == 2 && phone.grades.first { it.id == changed.id }.weightHundredths == 777)
        phone.refresh() shouldBe null
        phone.grades.size shouldBe 3

        // Deleted by hand: stays so after Keep.
        val gone = phone.grades.first { it.title == "A" }
        phone.apply(DatabaseMutation.delete(gone.id))
        phone.signOut(deleteData = false) shouldBe null
        phone.connectStudent() shouldBe null
        phone.grades.map { it.id }.toSet() shouldBe all - gone.id

        // Delete, then into another timetable.
        phone.apply(DatabaseMutation.delete(changed.id))
        phone.signOut(deleteData = true) shouldBe null
        phone.connectTimetable() shouldBe null
        phone.connectStudent(into = phone.timetable.timetableID) shouldBe null
        expect(phone.grades.map { it.id }.toSet() == all && phone.grades.all { it.timetableID == phone.timetable.timetableID } && phone.exams.size == 2)
        phone.database!!.validate().filter { it.severity == ValidationIssue.Severity.error } shouldBe emptyList()
    }

    /** Two people on one phone: one signs out and keeps the grades, the other connects; each Delete takes only its own. */
    @Test fun twoPeopleOnOnePhone() {
        val phone = Phone()
        phone.connectStudent()
        val first = phone.grades.map { it.id }.toSet()
        phone.signOut(deleteData = false) shouldBe null
        phone.person = "Bea Iná"
        phone.connectStudent() shouldBe null
        expect(phone.grades.size == 6 && phone.student.owner == "Bea Iná")
        phone.refresh() shouldBe null
        phone.grades.size shouldBe 6
        phone.signOut(deleteData = true) shouldBe null
        phone.grades.map { it.id }.toSet() shouldBe first
        // The first one again: nothing twice.
        phone.person = MAISFixtureWire.owner
        phone.connectStudent() shouldBe null
        phone.grades.map { it.id }.toSet() shouldBe first
    }

    // Refresh

    @Test fun refreshesOnlyWhenDueAndWithoutParts() {
        val phone = Phone()
        phone.connectTimetable()
        phone.connectStudent(stays = true)
        phone.hours(5)
        phone.refresh(manual = false) shouldBe null
        expect(phone.wire.requests.isEmpty())
        phone.hours(2)
        phone.refresh(manual = false) shouldBe null
        expect(phone.signedInRequests.isNotEmpty() && phone.signedInRequests.size < phone.wire.requests.size)
        // Both switches off: no session goes anywhere, nothing changes.
        runBlocking { for (part in Part.entries) phone.sync.setPart(part, isOn = false) }
        phone.wire.requests.clear()
        phone.refresh() shouldBe null
        expect(phone.signedInRequests.isEmpty() && phone.grades.size == 3)
    }

    @Test fun offlineCountsOnlyInFrontAndThreeFailuresPause() {
        val phone = Phone()
        phone.connectTimetable()
        phone.special = { throw IOException("offline") }
        phone.isAppActive = false
        phone.refresh() shouldBe null
        phone.timetable.status.failures shouldBe 0
        phone.isAppActive = true
        repeat(3) { phone.refresh() shouldBe "edupage.error.unreachable" }
        expect(phone.timetable.status.isPaused && phone.lessons == 5)
        phone.special = { null }
        phone.refresh() shouldBe null
        expect(!phone.timetable.status.isPaused)
    }

    @Test fun aKillBeforeTheFileRepeatsTheRefresh() {
        Phone().connectStudent(stays = true)
        kit.killed { Phone(kit.Files(killAt = "connection.json")).refresh() }
        Phone().run {
            refresh() shouldBe null
            expect(grades.size == 3 && exams.size == 2)
        }
    }

    /** Apply Anyway applies only the answer that waited at the tap, and a newer answer of one part leaves the other part's question alone. */
    @Test fun aMuchSmallerAnswerAsks() = runBlocking<Unit> {
        val phone = Phone()
        phone.special = { if (it.isGrades) answer(more(it, phone)) else null }
        phone.sync.connectStudent(phone.studentSheet(stays = false, own)) shouldBe null
        phone.grades.size shouldBe 9
        phone.special = { null }
        phone.sync.refresh(manual = true) shouldBe null
        expect(phone.sync.pending.value is MAISSync.Pending.OfStudent && phone.grades.size == 9)
        phone.sync.dismissPending()
        phone.sync.applyPending() shouldBe null
        phone.grades.size shouldBe 9
        phone.sync.refresh(manual = true)
        // Tapped while a refresh runs that brings another answer: nothing happens, the newer question stays.
        val gate = CompletableDeferred<Unit>()
        phone.special = { if (it.isGrades) gate.await(); null }
        val refresh = launch(Dispatchers.Unconfined) { phone.sync.refresh(manual = true) }
        val old = phone.sync.pending.value
        val tap = async(Dispatchers.Unconfined) { phone.sync.applyPending() }
        gate.complete(Unit)
        refresh.join()
        tap.await() shouldBe null
        expect(phone.sync.pending.value != null && phone.sync.pending.value !== old && phone.grades.size == 9)
        phone.sync.applyPending() shouldBe null
        expect(phone.sync.pending.value == null && phone.grades.size == 3)
    }

    /** A much smaller timetable after failures: the university answered, so the old problem and the pause go and only the question stays. */
    @Test fun aMuchSmallerTimetableEndsTheOldProblem() {
        val phone = Phone()
        phone.connectTimetable()
        val connected = phone.timetable.status.lastSuccess
        phone.special = { throw IOException("offline") }
        repeat(3) { phone.refresh() shouldBe "edupage.error.unreachable" }
        // Only the exercise in two groups is left.
        phone.special = {
            if (!it.route.startsWith("/maisportal/report.htm")) null
            else String(MAISFixtureWire(phone.today, delay = Duration.ZERO).send(it, 1 shl 20).body).split("BEGIN:VEVENT").let { parts ->
                answer((listOf(parts[0]) + parts.subList(2, 4)).joinToString("BEGIN:VEVENT") + "END:VCALENDAR\r\n")
            }
        }
        phone.refresh() shouldBe null
        expect(phone.sync.pending.value is MAISSync.Pending.OfTimetable && phone.lessons == 5)
        phone.timetable.status shouldBe MAISConnection.Status(connected, lastAttempt = phone.now)
    }

    private val EduPageWireRequest.isGrades get() = route == "/student/mojePredmetyStudia.mais" && method == "GET"

    /** The grades page with six more subjects. */
    private suspend fun more(request: EduPageWireRequest, phone: Phone): String {
        val page = String(MAISFixtureWire(phone.today, delay = Duration.ZERO).send(EduPageWireRequest(request.url, request.method, mapOf("Cookie" to "JSESSIONID=${MAISFixtureWire.session}"), request.body), 1 shl 20).body)
        return page.substringBeforeLast("</table>") + (1..6).joinToString("") {
            "<tr><td>Predmet $it (KX/P$it)</td>${"<td></td>".repeat(3)}<td>3</td>${"<td></td>".repeat(3)}<td>B (1.5)</td><td><input onclick=\"ukazHodnotenie(${900 + it})\"></td></tr>"
        } + "</table></div></body></html>"
    }

    // Where it goes

    @Test fun aDeletedOrAnotherTimetableIsSaidAndKeepSyncingThereWorks() = runBlocking<Unit> {
        val phone = Phone()
        phone.connectTimetable()
        phone.connectStudent(stays = true)
        val school = phone.timetable.timetableID
        // The student's timetable is deleted; the homework and exams lose it, the grades go with it. Nothing is left anywhere: no way out is offered.
        phone.apply(TimetableManagement.deleteMutation(own, phone.database!!)!!)
        phone.sync.refresh(manual = true) shouldBe "schoolSync.error.timetableDeleted"
        expect(phone.student.status.isPaused && phone.sync.elsewhere.value == null && phone.sync.hasSession.value)
        // Another phone connected the same student to the other timetable: that one is offered, and one tap goes on there.
        val other = MAISRefresh.student(phone.student.copy(into = school), phone.wire, EduPageSecret(phone.goodSession), phone.today, Duration.ZERO)!!
        phone.apply(DatabaseMutation.applySchoolSyncInto(school, null, other.snapshot, confirmed = true, today = phone.today))
        phone.sync.refresh(manual = true) shouldBe "schoolSync.error.timetableDeleted"
        phone.sync.elsewhere.value shouldBe school
        // After a restart the way out is found again from the last answer, when the page opens.
        kit.database = phone.database!!
        Phone().run {
            sync.refresh(manual = false)
            expect(sync.elsewhere.value == null && student.status.problem == MAISProblem.timetableDeleted)
            sync.locateElsewhere()
            sync.elsewhere.value shouldBe school
        }
        phone.wire.requests.clear()
        phone.sync.keepSyncing(school) shouldBe null
        expect(phone.student.into == school && phone.student.status.problem == null && phone.sync.elsewhere.value == null)
        expect(phone.wire.requests.all { it.route.startsWith("/student/") } && phone.grades.size == 3)
    }

    @Test fun replacingTheGradesTimetableSaysWhereTheyAre() {
        val phone = Phone()
        phone.connectStudent(stays = true)
        phone.connectTimetable(replacing = own) shouldBe null
        // The grades moved with "Replace" to the subjects of the same name or went; the part says what the student can do.
        expect(phone.student.status.problem == MAISProblem.timetableDeleted && events.contains("backup mais"))
    }

    @Test fun aChangedSubjectMovesTheGradesAtOnceAndSurvivesAFailedRun() = runBlocking<Unit> {
        val phone = Phone()
        phone.connectStudent()
        val code = "code:KM/ALG1/24"
        val mine = phone.database!!.subjects.first { !it.isDeleted && it.timetableID == own && it.name != "Algebra 1" }
        val grade = phone.grades.first { it.title == "B" }
        phone.isReadOnly = true   // the run right after the pick fails
        phone.sync.setSubjects(phone.student.matches + (code to mine.id), emptySet()) shouldBe "mais.problem.refused"
        phone.student.corrected shouldBe setOf(code)
        phone.isReadOnly = false
        phone.sync.refresh(manual = true) shouldBe null
        phone.database!!.grades.first { it.id == grade.id }.subjectID shouldBe mine.id
        expect(phone.student.corrected.isEmpty() && phone.student.matches[code] == mine.id)
        // Skipped: its grades go, without a request.
        phone.wire.requests.clear()
        phone.sync.setSubjects(phone.student.matches - code, setOf(code)) shouldBe null
        expect(phone.grades.none { it.title == "B" } && phone.wire.requests.isEmpty() && phone.student.skipped == setOf(code))
        phone.sync.refresh(manual = true) shouldBe null
        expect(phone.grades.none { it.title == "B" })
    }

    // Leaving

    @Test fun leavingWorksOfflineAtOnceAndCutsARunningRefresh() = runBlocking<Unit> {
        val phone = Phone()
        phone.connectTimetable()
        phone.connectStudent(stays = true)
        phone.special = { if (it.route.startsWith("/student/")) awaitCancellation() else throw IOException("offline") }
        val refresh = async(Dispatchers.Unconfined) { phone.sync.refresh(manual = true) }
        phone.sync.signOut(deleteData = false) shouldBe null
        refresh.await()
        expect(phone.sync.connection.value.student == null && "session.secret" !in kit.files() && phone.grades.size == 3 && phone.sync.connection.value.timetable != null)
        // What a later sign-out with Delete of nobody would do: nothing.
        phone.sync.signOut(deleteData = true) shouldBe null
        phone.grades.size shouldBe 3
    }

    /** Full storage at Delete: the connection stays and says so, and Delete can be tried again. The session is gone all the same. */
    @Test fun aDeleteThatIsNotOnTheDiskKeepsTheConnection() {
        val phone = Phone()
        phone.connectTimetable()
        phone.connectStudent(stays = true)
        phone.flushes = false
        phone.signOut(deleteData = true) shouldBe "school.delete.error.save"
        phone.removeTimetable(deleteLessons = true) shouldBe "school.delete.error.save"
        expect(phone.sync.connection.value.run { student != null && timetable != null } && "session.secret" !in kit.files() && !phone.sync.hasSession.value)
        phone.flushes = true
        phone.signOut(deleteData = true) shouldBe null
        phone.removeTimetable(deleteLessons = true) shouldBe null
        expect(kit.files().isEmpty() && phone.grades.isEmpty() && phone.lessons == 0)
    }
}

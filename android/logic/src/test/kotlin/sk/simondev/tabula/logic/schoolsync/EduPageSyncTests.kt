package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.*
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.LessonValidity
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.schoolsync.SchoolSyncPlanner
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.core.sync.RepositoryFileSystem
import sk.simondev.tabula.logic.samples.SampleScenarios
import sk.simondev.tabula.logic.samples.secondary
import sk.simondev.tabula.logic.schoolsync.EduPageConnection.Problem
import sk.simondev.tabula.logic.schoolsync.EduPageFlow.Part
import sk.simondev.tabula.logic.state.DatabaseMutation
import java.io.File
import java.io.IOException
import java.security.InvalidKeyException
import javax.crypto.SecretKey
import kotlin.time.Duration

/**
 * SCHOOL_SYNC §5 and S5, S9–S13, S22, S23 on a phone: secrets, order of writes, kills, one operation at a time, leaving. The school is the made-up
 * `demo-school`; no network, and no real time is measured.
 */
class EduPageSyncTests {
    private val kit = SchoolPhoneKit("edupage")
    private val events = kit.events
    private val secretFiles = listOf("name.secret", "password.secret", "session.secret")

    @AfterEach fun clean() = kit.clean()

    private inner class Phone(
        files: RepositoryFileSystem = kit.Files(), killAtFlush: Boolean = false, keys: SecretKeys = kit.keys,
    ) : SchoolPhoneKit.Phone(kit, killAtFlush) {
        /** Answers before the demo school does. */
        var special: suspend (EduPageWireRequest) -> EduPageAnswer? = { null }
        private val demo = EduPageFixtureWire(delay = Duration.ZERO)
        val wire = FakeWire { request ->
            special(request) ?: if (request.route == "/login/mauth") answer(users("CANARY-session-1", school = EduPageFixtureWire.school))
            else demo.send(request, EduPageClient.maxBytes)
        }
        val store = SchoolConnectionStore(kit.directory, EduPageConnection, keys, files)
        val sync = EduPageSync(this, store, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), wire, Dispatchers.Unconfined, Dispatchers.Unconfined, Duration.ZERO)
        val connection get() = sync.connection.value!!

        /** The connect sheet up to its preview. [signsIn]: with "Stay signed in" or not; null = the published timetable, or the [resumed] connection's account. */
        suspend fun sheet(signsIn: Boolean? = null, classID: String = "c1", resumed: EduPageConnection? = null): EduPageSync.Connected {
            val flow = if (resumed == null) EduPageFlow().withSchoolInput(EduPageFixtureWire.school) else EduPageFlow(resumed.school, null, resumed.parts)
            val steps = EduPageConnecting(wire, flow, if (resumed == null) null else sync.session(), resumed?.account, Duration.ZERO)
            if (signsIn != null) {
                steps.keepsLogin = signsIn
                steps.signIn("CANARY-name", sk.simondev.tabula.core.edupage.EduPageSecret("CANARY-password"))
                steps.confirmParts(today)
            } else steps.openSchool(today)
            steps.chooseFirstGroups(classID)
            steps.confirmGroups(today)
            return steps.connected(steps.preview(today)!!.snapshot)!!
        }
        fun connect(signsIn: Boolean? = null, classID: String = "c1", resumed: EduPageConnection? = null, replacing: EntityID<Timetable>? = null) =
            runBlocking { sync.connect(sheet(signsIn, classID, resumed), replacing).also { wire.requests.clear() } }
        fun refresh(manual: Boolean = true) = runBlocking { sync.refresh(manual) }
        fun signOut(deleteData: Boolean) = runBlocking { sync.signOut(deleteData) }
        fun remove(deleteLessons: Boolean) = runBlocking { sync.remove(deleteLessons) }

        /** The session is no longer good; a new sign-in gives a good one, or [login] answers it. */
        fun sessionEnds(login: String = users("CANARY-session-2", school = EduPageFixtureWire.school)) {
            special = {
                if (it.route == "/login/mauth") answer(login)
                else if (it.cookie == "PHPSESSID=CANARY-session-1" || it.cookie == "PHPSESSID=dead") status(302, "/login/") else null
            }
        }
        /** The school shows only a few lessons. */
        fun shrinks() { special = { if ("regularttGetData" in it.route) fewer(demo.send(it, EduPageClient.maxBytes)) else null } }

        private val timetableID = SchoolSyncPlanner.timetableID("edupage", "${EduPageFixtureWire.school}|class:1.A")
        private val all get() = database!!.lessons.filter { !it.isDeleted && it.timetableID == timetableID }
        /** The lessons of today's timetable. */
        val lessons: Int get() = all.count { (it.validity as? LessonValidity.Range)?.range?.contains(today) != false }
        val pastLessons: Int get() = all.size - lessons
        val grades: Int get() = database!!.grades.count { !it.isDeleted && it.title == "Test" }
        val homework: Int get() = database!!.tasks.count { !it.isDeleted && it.title == "Exercise 4" }
    }

    private fun fewer(answer: EduPageAnswer): EduPageAnswer {
        fun JSONValue.with(key: String, change: (JSONValue) -> JSONValue) = JSONValue.Object((this as JSONValue.Object).members.mapValues { if (it.key == key) change(it.value) else it.value })
        val cut = TabulaJSON.parse(answer.body).with("r") { r ->
            r.with("dbiAccessorRes") { db ->
                db.with("tables") { tables ->
                    JSONValue.Array((tables as JSONValue.Array).items.map { table ->
                        if (table["id"]?.stringValue != "cards") table else table.with("data_rows") { JSONValue.Array((it as JSONValue.Array).items.take(4)) }
                    })
                }
            }
        }
        return EduPageAnswer(200, body = TabulaJSON.encode(cut))
    }

    /** No secret is in any file of the phone, in the database or in what prints. */
    private fun expectNoLeak(phone: Phone) {
        for (file in kit.directory.listFiles().orEmpty()) expect("CANARY" !in String(file.readBytes(), Charsets.ISO_8859_1), file.name)
        expect("CANARY" !in String(kit.database.encoded()) && "CANARY" !in "${phone.sync.connection.value} ${phone.sync.pending.value} ${phone.wire.requests}")
    }

    // Connect

    @Test fun aPublishedTimetableNeedsNoSecret() {
        val phone = Phone()
        phone.connect() shouldBe null
        events shouldBe listOf("apply", "database", "connection.json")
        expect(phone.lessons > 20 && phone.grades == 0 && kit.files() == listOf("connection.json") && kit.keys.key() == null)
        // The next start.
        val next = Phone()
        next.refresh() shouldBe null
        expect(next.connection.selection == phone.connection.selection && next.wire.requests.none { it.route.startsWith("/login") || it.route.startsWith("/znamky") })
    }

    @Test fun signingInKeepsTheSessionAndThePasswordOnlyWhenAsked() {
        val phone = Phone()
        phone.connect(signsIn = false) shouldBe null
        events shouldBe listOf("apply", "database", "session.secret", "connection.json")
        expect(phone.grades == 1 && phone.homework == 1 && !phone.connection.staySignedIn && phone.store.secret("session") == "CANARY-session-1")
        expectNoLeak(phone)
        phone.remove(deleteLessons = true)
        expect(kit.files().isEmpty() && kit.keys.key() == null)
    }

    @Test fun staySignedInKeepsAnEncryptedPassword() {
        val phone = Phone()
        phone.connect(signsIn = true) shouldBe null
        events shouldBe listOf("apply", "database", "session.secret", "name.secret", "password.secret", "connection.json")
        kit.files() shouldBe listOf("connection.json") + secretFiles
        expect(phone.connection.staySignedIn && phone.store.secret("password") == "CANARY-password")
        expectNoLeak(phone)
        // Turned off in Settings: gone at once; the session stays until it ends.
        runBlocking { phone.sync.stopStayingSignedIn() }
        kit.files() shouldBe listOf("connection.json", "session.secret")
        Phone().run { refresh(); expect(!connection.staySignedIn && connection.account != null) }
    }

    /** Killed between any two writes: the next start has no secret without a connection, and connecting again doubles nothing. */
    @ParameterizedTest @ValueSource(strings = ["database", "session.secret", "name.secret", "password.secret", "connection.json"])
    fun aKillWhileConnectingLeavesNoSecret(at: String) {
        kit.killed { (if (at == "database") Phone(killAtFlush = true) else Phone(kit.Files(killAt = at))).connect(signsIn = true) }
        expect("connection.json" !in kit.files())
        Phone().run {
            refresh(manual = false) shouldBe null
            expect(sync.connection.value == null && kit.files().isEmpty() && kit.keys.key() == null && wire.requests.isEmpty())
            lessons shouldBe if (at == "database") 0 else lessons
            val before = lessons
            connect(signsIn = true) shouldBe null
            expect(at == "database" || lessons == before, "$before $lessons")
            expect(grades == 1 && homework == 1)
        }
    }

    @Test fun replacingCopiesFirstAndCancelCountsUntilTheChange() = runBlocking<Unit> {
        val target = kit.database.timetables.first { !it.isDeleted }.id
        val phone = Phone()
        val result = phone.sheet()
        phone.backsUp = false
        phone.sync.connect(result, target) shouldBe "settings.backup.error.copyFailed"
        expect(phone.database === kit.database && kit.files().isEmpty())
        phone.backsUp = true

        // Cancelled while another operation still runs: nothing happens afterwards.
        events.clear()
        val gate = CompletableDeferred<Unit>()
        val busy = launch(Dispatchers.Unconfined) { phone.sync.steps { gate.await() } }
        val cancelled = launch(Dispatchers.Unconfined) { phone.sync.connect(result, target) }
        cancelled.cancelAndJoin()
        gate.complete(Unit)
        busy.join()
        phone.sync.refresh(manual = true)   // after everything that waited
        expect(events == listOf("backup edupage") && phone.sync.connection.value == null && kit.files().isEmpty(), events)

        // Cancelled once the change is applied: it is finished.
        events.clear()
        val saving = CompletableDeferred<Unit>()
        phone.onFlush = { saving.await() }
        val late = launch(Dispatchers.Unconfined) { phone.sync.connect(result, target) }
        late.cancelAndJoin()
        saving.complete(Unit)
        phone.sync.refresh(manual = false)
        events shouldBe listOf("backup edupage", "apply", "database", "connection.json")
        expect(phone.database!!.timetables.first { it.id == target }.isDeleted && phone.connection.selection.className == "1.A")
    }

    @Test fun whatCannotBeKeptIsSaid() {
        Phone(kit.Files(failAt = "session.secret")).run {
            connect(signsIn = true) shouldBe "edupage.error.keychain"
            expect(sync.connection.value == null)
        }
        Phone().run { refresh(); expect(kit.files().isEmpty()) }
        // The password cannot be kept: signed in all the same, and the switch says so.
        Phone(kit.Files(failAt = "password.secret")).run {
            connect(signsIn = true) shouldBe null
            expect(!connection.staySignedIn && kit.files() == listOf("connection.json", "session.secret"))
            remove(deleteLessons = true)
        }
        Phone().run { flushes = false; connect() shouldBe "edupage.error.flush"; expect(sync.connection.value == null) }
        Phone().run { isReadOnly = true; connect() shouldBe "share.preview.error.apply" }
        Phone(kit.Files(failAt = "connection.json")).connect() shouldBe "edupage.error.save"
    }

    /** Add failed once: the second Add still has the name and password for "Stay signed in". */
    @Test fun aSecondAddKeepsStaySignedIn() = runBlocking<Unit> {
        val phone = Phone()
        val sheet = phone.sheet(signsIn = true)
        phone.flushes = false
        phone.sync.connect(sheet, null) shouldBe "edupage.error.flush"
        phone.flushes = true
        phone.sync.connect(sheet, null) shouldBe null
        expect(phone.connection.staySignedIn && phone.store.secret("password") == "CANARY-password")
    }

    // Refresh

    @Test fun aRefreshWritesTheDatabaseFirstAndRepeatsAfterAKill() {
        Phone().connect(signsIn = true)
        events.clear()
        // The attempt is noted before the saved password goes (S5): killed right after the sign-in, the next one waits 6 hours.
        kit.killed { Phone(kit.Files(killAt = "connection.json", skips = 1)).run { hours(1); sessionEnds(); refresh() } }
        events shouldBe listOf("connection.json", "session.secret", "apply", "database")
        Phone().run { hours(6); refresh(manual = false); expect(wire.requests.isEmpty() && connection.lastAttempt != connection.lastSuccess) }
        Phone().run {
            expect(store.secret("session") == "CANARY-session-2")
            refresh() shouldBe null
            expect(grades == 1 && connection.problem == null)
        }
    }

    @Test fun automaticOnlyWhenDueAndFailuresPause() {
        val phone = Phone()
        phone.connect()
        phone.refresh(manual = false)
        expect(phone.wire.requests.isEmpty())
        phone.hours(7)
        phone.refresh(manual = false) shouldBe null
        expect(phone.wire.requests.isNotEmpty() && phone.connection.lastSuccess == phone.now)
        phone.special = { throw IOException("offline") }
        phone.isAppActive = false   // the background work: the system may have cut the network
        phone.hours(7)
        phone.refresh(manual = false) shouldBe null
        phone.connection.failures shouldBe 0
        phone.isAppActive = true
        for (failures in 1..3) { phone.refresh() shouldBe "edupage.error.unreachable"; phone.connection.failures shouldBe failures }
        phone.hours(1000)
        phone.wire.requests.clear()
        phone.refresh(manual = false)
        Phone().run { hours(1000); refresh(manual = false); expect(wire.requests.isEmpty()) }
        expect(phone.wire.requests.isEmpty() && phone.lessons > 20)
        phone.special = { null }
        phone.refresh() shouldBe null
        expect(!phone.connection.isPaused)
    }

    /** What a strange answer trips is a problem on the screen, never a crash at every start. */
    @Test fun aStrangeAnswerIsNoCrash() {
        val phone = Phone()
        phone.connect()
        for (body in listOf("", "null", "[]", "{\"r\":[]}", "{".repeat(5000), "<html>")) {
            phone.special = { if (it.route == "/timetable/") null else answer(body) }
            phone.refresh() shouldBe "edupage.error.unreadable"
        }
        phone.special = { throw IllegalStateException("CANARY") }
        phone.refresh() shouldBe "edupage.error.unreadable"
    }

    @Test fun anEndedSessionIsRenewedOnceWithTheSavedPassword() {
        val phone = Phone()
        phone.connect(signsIn = true)
        phone.sessionEnds()
        phone.refresh() shouldBe null
        expect(phone.wire.logins == 1 && phone.store.secret("session") == "CANARY-session-2" && phone.connection.problem == null)
        expectNoLeak(phone)
    }

    /** One wrong saved password, or a second factor: one sign-in, then none until the user signs in, also after a restart (S5). */
    @ParameterizedTest @ValueSource(strings = ["refused", "factor"])
    fun afterOneFailedAutomaticSignInTheUserIsAsked(case: String) {
        val login = if (case == "refused") """{"users":[]}""" else users("x", school = EduPageFixtureWire.school, factor = true)
        var logins = 0
        Phone().connect(signsIn = true)
        for (round in 1..4) Phone().run {
            hours(7L * round)
            sessionEnds(login)
            refresh(manual = round % 2 == 0)
            logins += wire.logins
            expect(connection.problem == Problem.signInForParts && connection.autoSignInBlocked && !connection.isPaused && lessons > 20 && grades == 1)
            expect((store.secret("password") == null) == (case == "refused"))
        }
        logins shouldBe 1
        // Change Class does not unblock it; signing in does.
        Phone().run {
            refresh()
            connect(classID = "c2", resumed = connection) shouldBe null
            expect(connection.autoSignInBlocked && connection.selection.className == "1.B")
            connect(signsIn = true) shouldBe null
            expect(!connection.autoSignInBlocked && connection.problem == null && store.secret("password") == "CANARY-password")
        }
    }

    /** The password signs in, then the school stops answering: every wake-up goes on with the session of that one sign-in. */
    @ParameterizedTest @ValueSource(strings = ["503", "429", "timeout", "strange"])
    fun anAnswerLostAfterTheSignInDoesNotSignInAgain(failure: String) {
        Phone().connect(signsIn = true)
        var logins = 0
        var isDown = true
        for (round in 1..5) Phone().run {
            isAppActive = false
            hours(7L * round)
            special = {
                when {
                    it.route == "/login/mauth" -> answer(users("CANARY-session-2", school = EduPageFixtureWire.school))
                    it.cookie == "PHPSESSID=CANARY-session-1" -> status(302, "/login/")
                    !isDown -> null
                    failure == "timeout" -> throw IOException("timeout")
                    failure == "strange" -> answer("{")
                    else -> status(failure.toInt())
                }
            }
            if (round == 5) isDown = false
            refresh(manual = round == 5)
            logins += wire.logins
            expect(store.secret("session") == "CANARY-session-2" && store.secret("password") == "CANARY-password" && !connection.autoSignInBlocked)
            if (round == 1) expect(connection.lastAttempt == now && connection.failures == 1)   // also in the background
        }
        logins shouldBe 1
        Phone().run { refresh(); expect(connection.problem == null && grades == 1 && wire.logins == 0) }
    }

    /** The sign-in itself gets no answer: the password may have arrived, so it is not sent again either (S5). */
    @ParameterizedTest @ValueSource(strings = ["login", "everything"])
    fun anUnansweredSignInIsNotRepeated(down: String) {
        Phone().connect(signsIn = true)
        var logins = 0
        for (round in 1..4) Phone().run {
            isAppActive = false
            hours(7L * round)
            special = {
                if (it.cookie == "PHPSESSID=CANARY-session-1") status(302, "/login/")
                else if (down == "everything" || it.route == "/login/mauth") throw IOException("timeout") else null
            }
            refresh(manual = false)
            logins += wire.logins
            expect(connection.autoSignInBlocked && connection.lastAttempt == (if (down == "login") now else connection.lastAttempt))
        }
        logins shouldBe 1
    }

    /** The saved password is refused, and then the published page fails too: the refusal is not lost, no second sign-in follows. */
    @Test fun aRefusedSignInWithAFailingPublishedPageIsNotRepeated() {
        Phone().connect(signsIn = true)
        var logins = 0
        for (round in 1..4) Phone().run {
            isAppActive = false
            hours(7L * round)
            special = {
                if (it.route == "/login/mauth") answer("""{"users":[]}""")
                else if ("getTTViewerData" !in it.route) null else if (it.cookie == "PHPSESSID=CANARY-session-1") status(302, "/login/") else status(503)
            }
            refresh(manual = false)
            logins += wire.logins
            expect(connection.autoSignInBlocked && store.secret("password") == null)
        }
        logins shouldBe 1
    }

    /** A new session that cannot be written down would bring a sign-in every time. */
    @Test fun aSessionThatCannotBeKeptStopsTheAutomaticSignIn() {
        Phone().connect(signsIn = true)
        var logins = 0
        for (round in 1..3) Phone(kit.Files(failAt = "session.secret")).run { hours(7L * round); sessionEnds(); refresh(manual = false); logins += wire.logins }
        logins shouldBe 1
    }

    /** Restored on a new phone, or the system lost the key: the published timetable goes on, and signing in again works. */
    @Test fun aLostKeyIsAnEndedSession() {
        Phone().connect(signsIn = true)
        kit.keys.delete()
        Phone().run {
            refresh() shouldBe "edupage.problem.signInForParts"
            expect(wire.logins == 0 && lessons > 20 && grades == 1 && wire.requests.none { it.cookie == "PHPSESSID=CANARY-session-1" })
            connect(signsIn = true) shouldBe null
            refresh() shouldBe null
            store.secret("session") shouldBe "CANARY-session-1"
        }
        // The key store has trouble now: not a failure in the background, and nothing is signed out.
        val troubled = object : SecretKeys by kit.keys { override fun key(): SecretKey = throw InvalidKeyException() }
        Phone(keys = troubled).run {
            hours(7)
            refresh(manual = false) shouldBe null
            expect(connection.failures == 0 && wire.requests.isEmpty())
            refresh() shouldBe "edupage.error.unreachable"
        }
        Phone().run { refresh() shouldBe null }
    }

    @Test fun aMuchSmallerAnswerAsksAndOnlyTheAskedOneIsApplied() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect(signsIn = false)
        val before = phone.lessons
        phone.shrinks()
        phone.sync.refresh(manual = true) shouldBe null
        expect(phone.sync.pending.value != null && phone.lessons == before)
        // Tapped while a refresh runs that finds the whole timetable again.
        val gate = CompletableDeferred<Unit>()
        phone.special = { gate.await(); null }
        val running = async(Dispatchers.Unconfined) { phone.sync.refresh(true) }
        val tap = async(Dispatchers.Unconfined) { phone.sync.applyPending() }
        gate.complete(Unit)
        expect(running.await() == null && tap.await() == null && phone.lessons == before && phone.sync.pending.value == null)
        // Not Now, then Apply Anyway.
        phone.shrinks()
        phone.sync.refresh(manual = true)
        phone.sync.dismissPending()
        phone.hours(7)
        phone.sync.refresh(manual = false)
        phone.sync.applyPending() shouldBe null
        expect(phone.lessons == 4 && phone.pastLessons > 0)   // the past stays
        // Signed out or removed with a question open: it goes.
        phone.special = { null }
        phone.sync.refresh(manual = true)
        phone.shrinks()
        phone.sync.refresh(manual = true)
        expect(phone.sync.pending.value != null)
        phone.sync.signOut(deleteData = true)
        expect(phone.sync.pending.value == null && phone.sync.applyPending() == null && phone.grades == 0)
        phone.sync.remove(deleteLessons = false)
        phone.sync.applyPending() shouldBe "share.preview.error.apply"
    }

    /** Lessons the school changed on the way ended in the past and are no longer in the last answer: Delete takes them too, and no lesson of the user's. */
    @Test fun deleteAlsoTakesWhatOlderAnswersBrought() {
        val phone = Phone()
        phone.connect()
        phone.shrinks()
        phone.refresh()
        runBlocking { phone.sync.applyPending() }
        phone.hours(24 * 14)
        phone.special = { null }
        phone.refresh() shouldBe null   // all of them again
        val brought = phone.database!!.lessons.first { !it.isDeleted && it.timetableID == phone.connection.timetableID }
        phone.apply(DatabaseMutation.upsert(brought.copy(id = EntityID(java.util.UUID.randomUUID()))))
        expect(phone.pastLessons > 20)
        phone.remove(deleteLessons = true) shouldBe null
        phone.lessons + phone.pastLessons shouldBe 1
    }

    /** Connected again after Remove, with Keep or Delete: everything is there, once. The same after signing out with Delete and in again. */
    @Test fun connectingAgainBringsEverythingOnce() {
        for (deletes in listOf(false, true, true)) Phone().run {
            connect(signsIn = false) shouldBe null
            expect(lessons == 29 && grades == 1 && homework == 1, "$deletes $lessons $grades $homework")
            refresh() shouldBe null
            hours(24)
            signOut(deleteData = true)
            expect(grades == 0 && homework == 0)
            connect(signsIn = false) shouldBe null
            expect(lessons == 29 && grades == 1 && homework == 1, "after signing out: $lessons $grades $homework")
            remove(deleteLessons = deletes) shouldBe null
        }
    }

    /** A switch moved while a refresh runs is not undone by it. */
    @Test fun aSwitchDuringARefreshStays() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect(signsIn = false)
        val gate = CompletableDeferred<Unit>()
        phone.special = { gate.await(); null }
        val refresh = async(Dispatchers.Unconfined) { phone.sync.refresh(true) }
        phone.sync.setPart(Part.grades, false)
        phone.sync.setPart(Part.timetable, false)   // always on
        gate.complete(Unit)
        refresh.await()
        phone.connection.parts shouldBe Part.entries.toSet() - Part.grades
        Phone().run { refresh(); expect(Part.grades !in connection.parts && grades == 1 && wire.requests.none { it.route.startsWith("/znamky") }) }
    }

    // Change class, sign in again

    @Test fun changeClassBringsEachGradeOnceAndKeepsTheSavedSignIn() {
        val phone = Phone()
        phone.connect(signsIn = true)
        val old = phone.connection.timetableID
        phone.connect(classID = "c2", resumed = phone.connection, replacing = old) shouldBe null
        expect(phone.grades == 1 && phone.homework == 1 && phone.connection.selection.className == "1.B" && phone.connection.staySignedIn)
        expect(phone.store.secret("password") == "CANARY-password")
        // Signing in again without "Stay signed in" forgets the older password.
        phone.connect(signsIn = false, classID = "c2") shouldBe null
        expect(!phone.connection.staySignedIn && kit.files() == listOf("connection.json", "session.secret") && phone.grades == 1)
    }

    /** The stored session cannot be read now, or is gone: a change of class or groups does not sign out and keeps the saved sign-in. */
    @Test fun changingTheClassWithoutTheSessionDoesNotSignOut() {
        Phone().connect(signsIn = true)
        val troubled = object : SecretKeys by kit.keys { override fun key(): SecretKey = throw InvalidKeyException() }
        Phone(keys = troubled).run {
            refresh(manual = false)
            expect(runBlocking { runCatching { sync.session() } }.exceptionOrNull() is IOException)   // the screen says so and opens nothing
        }
        Phone().run {
            refresh(manual = false)
            File(kit.directory, "session.secret").writeBytes(ByteArray(40))
            expect(runBlocking { sync.session() } == null)
            connect(classID = "c2", resumed = connection) shouldBe null
            expect(connection.account != null && connection.staySignedIn && connection.selection.className == "1.B" && store.secret("password") == "CANARY-password")
            refresh() shouldBe null   // the one automatic sign-in
            expect(wire.logins == 1 && store.secret("session") == "CANARY-session-1")
            // Another school is another account.
            val other = runBlocking { sheet() }.let { EduPageSync.Connected(sk.simondev.tabula.core.edupage.EduPageSchool.of("school-b"), it.selection, null, it.parts, it.snapshot.copy(scope = "school-b|class:1.A"), null, false, null) }
            runBlocking { sync.connect(other, null) } shouldBe null
            expect(connection.account == null && kit.files() == listOf("connection.json"))
        }
    }

    // One at a time

    @Test fun theSheetsStepsTakeTurnsAndStopWithTheirCaller() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect()
        phone.hours(7)
        phone.special = { awaitCancellation() }   // the school never answers
        val sheet = launch(Dispatchers.Unconfined) { phone.sync.steps { phone.sheet() } }
        expect(phone.sync.isRefreshing.value && phone.wire.requests.size == 1)
        phone.sync.refresh(manual = false)   // never queues
        val waiting = async(Dispatchers.Unconfined) { phone.sync.refresh(manual = true) }
        phone.wire.requests.size shouldBe 1
        phone.special = { null }
        sheet.cancelAndJoin()   // Back
        waiting.await() shouldBe null
        expect(!phone.sync.isRefreshing.value && phone.connection.lastSuccess == phone.now)
        // Remove cuts a step that hangs: null, and its result is dropped.
        phone.special = { awaitCancellation() }
        val step = async(Dispatchers.Unconfined) { phone.sync.steps { phone.sheet() } }
        phone.sync.remove(deleteLessons = false) shouldBe null
        expect(step.await() == null && phone.sync.connection.value == null && !phone.sync.isRefreshing.value)
    }

    // Leaving

    /** Offline, at once, and while a refresh hangs (S22). */
    @Test fun signOutForgetsTheSecretsAndKeepsTheTimetableConnected() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect(signsIn = true)
        phone.special = { awaitCancellation() }
        val stuck = async(Dispatchers.Unconfined) { phone.sync.refresh(true) }
        phone.sync.signOut(deleteData = false) shouldBe null
        stuck.await() shouldBe null
        expect(kit.files() == listOf("connection.json") && kit.keys.key() == null)
        expect(phone.connection.let { it.account == null && !it.staySignedIn && it.problem == null && it.failures == 0 } && phone.grades == 1 && phone.homework == 1)
        // The kept grades are the user's own: no later refresh, sign-in or removal takes them.
        phone.special = { null }
        phone.sync.refresh(true) shouldBe null
        expect(phone.grades == 1 && phone.wire.requests.none { it.hasSession && "fixture" !in it.cookie!! && "CANARY-session-1" !in it.cookie!! })
        phone.sync.remove(deleteLessons = true)
        expect(phone.grades == 1 && phone.lessons + phone.pastLessons == 0)
    }

    @Test fun signOutAndRemoveWithDeleteLeaveNothingOfTheSchool() {
        val phone = Phone()
        phone.connect(signsIn = true)
        phone.signOut(deleteData = true) shouldBe null
        expect(phone.grades == 0 && phone.homework == 0 && phone.lessons > 20)
        expect("Exercise 4" !in String(kit.database.encoded()) && "Exercise 4" !in File(kit.directory, "connection.json").readText())
        phone.remove(deleteLessons = true) shouldBe null
        expect(phone.lessons + phone.pastLessons == 0 && kit.files().isEmpty() && !kit.directory.exists())
        val own = SampleScenarios.secondary().database
        listOf(kit.database.lessons, kit.database.grades, kit.database.tasks, kit.database.exams).map { list -> list.count { !it.isDeleted } } shouldBe
            listOf(own.lessons, own.grades, own.tasks, own.exams).map { list -> list.count { !it.isDeleted } }
        phone.remove(deleteLessons = true) shouldBe null   // already gone
    }

    /** The secrets go first, also when the database refuses; the connection stays so that Remove can be tried again. */
    @Test fun aRefusedRemoveHasForgottenTheSecrets() {
        val phone = Phone()
        phone.connect(signsIn = true)
        phone.isReadOnly = true
        phone.remove(deleteLessons = true) shouldBe "share.preview.error.apply"
        expect(kit.files() == listOf("connection.json") && kit.keys.key() == null && phone.sync.connection.value != null)
        phone.isReadOnly = false
        phone.remove(deleteLessons = true) shouldBe null
        expect(phone.lessons + phone.pastLessons == 0 && kit.files().isEmpty())
    }

    /** Delete did not reach the disk: the connection stays, so that it can be tried again. */
    @Test fun aDeleteThatIsNotSavedKeepsTheConnection() {
        val phone = Phone()
        phone.connect(signsIn = false)
        phone.flushes = false
        phone.signOut(deleteData = true) shouldBe "school.delete.error.save"
        phone.remove(deleteLessons = true) shouldBe "school.delete.error.save"
        expect(phone.sync.connection.value != null && "connection.json" in kit.files())
        phone.flushes = true
        phone.remove(deleteLessons = true) shouldBe null
        expect(phone.lessons + phone.pastLessons + phone.grades == 0 && kit.files().isEmpty())
    }

    @Test fun aDeletedTimetableIsNotBroughtBack() {
        val phone = Phone()
        phone.connect()
        phone.apply(DatabaseMutation.delete(phone.connection.timetableID))
        phone.refresh() shouldBe "schoolSync.error.timetableDeleted"
        expect(phone.connection.isPaused && phone.database!!.timetables.first { it.id == phone.connection.timetableID }.isDeleted)
        phone.remove(deleteLessons = true) shouldBe null
        kit.files() shouldBe emptyList()
    }
}

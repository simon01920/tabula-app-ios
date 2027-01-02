package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.*
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.LessonValidity
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.core.sync.RepositoryFileSystem
import sk.simondev.tabula.logic.schoolsync.BakalariConnection.Problem
import java.io.IOException
import kotlin.time.Duration

/** SCHOOL_SYNC_BAKALARI §4a on a phone: order of writes, kills, one operation at a time, the class question, holidays, leaving. The school is made up. */
class BakalariSyncTests {
    private val kit = SchoolPhoneKit("bakalari")
    private val events = kit.events

    @AfterEach fun clean() = kit.clean()

    private inner class Phone(files: RepositoryFileSystem = kit.Files(), killAtFlush: Boolean = false) : SchoolPhoneKit.Phone(kit, killAtFlush) {
        /** Answers before the made-up school does. */
        var special: suspend (String) -> BakalariAnswer? = { null }
        var mode = BakalariFixtureWire.Mode.published
        val wire = BakalariFakeWire { special(it.url) ?: BakalariFixtureWire(today, mode, Duration.ZERO).send(it) }
        val store = SchoolConnectionStore(kit.directory, BakalariConnection, kit.keys, files)
        val sync = BakalariSync(this, store, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), wire, Dispatchers.Unconfined, Dispatchers.Unconfined)
        val connection get() = sync.connection.value!!

        suspend fun sheet(classID: String = "ZB", steps: BakalariConnecting = BakalariConnecting(wire, bakalariSchool, "Gymnázium")): BakalariSync.Connected {
            if (steps.school != null && steps.classes.isEmpty()) steps.resume(today)
            steps.chooseClass(classID, today)
            for (division in steps.timetable!!.divisions) steps.setGroup(division.groups[0], division)
            steps.confirmGroups()
            return steps.connected(steps.preview(today).snapshot)!!
        }
        fun connect(classID: String = "ZB", replacing: EntityID<Timetable>? = null) =
            runBlocking { sync.connect(sheet(classID), replacing).also { wire.requests.clear() } }
        fun refresh(manual: Boolean = true) = runBlocking { sync.refresh(manual) }
        fun remove(deleteLessons: Boolean) = runBlocking { sync.remove(deleteLessons) }

        /** The school renames its classes: ZB is now 3.A, and ZC 2.A. */
        fun newSchoolYear() {
            special = { url ->
                val answer = BakalariFixtureWire(today, mode, Duration.ZERO).run { send(wire.requests.last()) }
                if ("municipality" in url) null else BakalariAnswer(answer.status, body = String(answer.body).replace(">2.A<", ">3.A<").replace(">2.B<", ">2.A<").toByteArray())
            }
        }
        /** The school shows only its English lessons (the groups stay). */
        fun shrinks() {
            special = { url ->
                if ("/Permanent/" !in url) BakalariAnswer(404)
                else BakalariFixtureWire(today, mode, Duration.ZERO).send(wire.requests.last()).let { answer ->
                    val atom = Regex("\\{[^{}]*\"Type\":\"atom\"[^{}]*\\}")
                    BakalariAnswer(200, body = atom.replace(String(answer.body)) { if ("Anglický" in it.value) it.value else it.value.replace("\"atom\"", "\"gone\"") }.toByteArray())
                }
            }
        }

        /** All lessons of the first connection's timetable. */
        val ownLessons get() = database!!.lessons.filter { !it.isDeleted && it.timetableID == timetableID }
        var timetableID: EntityID<Timetable> = bakalariConnected().timetableID
        /** The lessons of today's timetable. */
        val lessons: Int get() = ownLessons.count { (it.validity as? LessonValidity.Range)?.range?.contains(today) != false }
    }

    // Connect

    @Test fun connectingWritesTheDatabaseFirstAndNoSecret() {
        val phone = Phone()
        phone.connect() shouldBe null
        events shouldBe listOf("apply", "database", "connection.json")
        expect(phone.lessons > 15 && kit.files() == listOf("connection.json") && kit.keys.key() == null)
        // The next start.
        val next = Phone()
        next.refresh() shouldBe null
        expect(next.connection.selection == phone.connection.selection && next.lessons == phone.lessons && next.wire.requests.size == 3)
    }

    @ParameterizedTest @ValueSource(strings = ["database", "connection.json"])
    fun aKillWhileConnectingDoublesNothing(at: String) {
        kit.killed { (if (at == "database") Phone(killAtFlush = true) else Phone(kit.Files(killAt = at))).connect() }
        Phone().run {
            refresh(manual = false) shouldBe null
            expect(sync.connection.value == null && wire.requests.isEmpty())
            val before = lessons
            connect() shouldBe null
            expect(at == "database" || lessons == before, "$before $lessons")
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
        events.clear()
        // Cancelled while another operation still runs: nothing happens afterwards.
        val gate = CompletableDeferred<Unit>()
        val busy = launch(Dispatchers.Unconfined) { phone.sync.steps { gate.await() } }
        val cancelled = launch(Dispatchers.Unconfined) { phone.sync.connect(result, target) }
        cancelled.cancelAndJoin()
        gate.complete(Unit)
        busy.join()
        phone.sync.refresh(manual = true)   // after everything that waited
        expect(events == listOf("backup bakalari") && phone.sync.connection.value == null, events)
        events.clear()
        phone.sync.connect(result, target) shouldBe null
        events shouldBe listOf("backup bakalari", "apply", "database", "connection.json")
        expect(phone.database!!.timetables.first { it.id == target }.isDeleted)
    }

    @Test fun whatCannotBeKeptIsSaid() {
        Phone().run { flushes = false; connect() shouldBe "bakalari.error.flush"; expect(sync.connection.value == null) }
        Phone().run { isReadOnly = true; connect() shouldBe "share.preview.error.apply" }
        Phone(kit.Files(failAt = "connection.json")).connect() shouldBe "bakalari.error.save"
    }

    // Refresh

    @Test fun refreshesWhenDueAndStopsAfterThreeFailures() {
        val phone = Phone()
        phone.connect()
        phone.refresh(manual = false)
        expect(phone.wire.requests.isEmpty())
        phone.hours(6)
        phone.refresh(manual = false)
        phone.wire.requests.size shouldBe 3
        phone.mode = BakalariFixtureWire.Mode.offline
        // Not in front: Android may have cut the request.
        phone.hours(6)
        phone.isAppActive = false
        phone.refresh(manual = false) shouldBe null
        phone.connection.status.problem shouldBe null
        phone.isAppActive = true
        for (wait in listOf(0L, 1, 3)) { phone.hours(wait); phone.refresh(manual = false) shouldBe "bakalari.error.unreachable" }
        phone.hours(100)
        phone.wire.requests.clear()
        phone.refresh(manual = false)
        expect(phone.wire.requests.isEmpty() && phone.connection.status.isPaused)
        phone.mode = BakalariFixtureWire.Mode.published
        phone.refresh() shouldBe null
        expect(!phone.connection.status.isPaused)
    }

    /** Killed between the database and the connection file: the next refresh repeats it and doubles nothing. */
    @Test fun aRefreshWritesTheDatabaseFirstAndRepeatsAfterAKill() {
        Phone().connect()
        kit.killed { Phone(kit.Files(killAt = "connection.json")).refresh() }
        val phone = Phone()
        val before = phone.lessons
        phone.refresh() shouldBe null
        phone.lessons shouldBe before
        phone.flushes = false
        phone.refresh() shouldBe "bakalari.problem.refused"
    }

    /** Holidays: nothing is written, the connection goes on and tries again in 6 hours. */
    @Test fun anEmptyWeekWritesNothingAndIsNoFailure() {
        val phone = Phone()
        phone.connect()
        val database = phone.database
        val previous = phone.connection.previous
        phone.mode = BakalariFixtureWire.Mode.empty
        repeat(5) {
            phone.hours(6)
            phone.refresh(manual = false) shouldBe "bakalari.error.empty"
        }
        expect(phone.database === database && phone.connection.previous == previous && !phone.connection.status.isPaused && phone.connection.status.failures == 0)
        phone.mode = BakalariFixtureWire.Mode.published
        phone.hours(6)
        phone.refresh(manual = false) shouldBe null
    }

    /** A new school year: nothing is written and nothing asked again until the user answers; the answer "still my class" goes on in the same timetable. */
    @Test fun aRenamedClassPausesUntilTheUserAnswers() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect()
        val database = phone.database
        val before = phone.connection
        phone.newSchoolYear()
        phone.hours(6)
        phone.sync.refresh(manual = false) shouldBe "bakalari.problem.classChanged"
        expect(phone.database === database && phone.connection.selection == before.selection && phone.connection.previous == before.previous)
        phone.connection.classSuggestions!!.map { it.name } shouldBe listOf("3.A", "2.A")
        phone.wire.requests.clear()
        phone.hours(100)
        phone.sync.refresh(manual = false)
        expect(phone.wire.requests.isEmpty())
        // The question survives a start.
        phone.store.load().let { expect((it as SchoolConnectionStore.Loaded.Connection).connection == phone.connection) }

        val timetables = phone.database!!.timetables.count { !it.isDeleted }
        val lessons = phone.lessons
        // The user's note on a lesson.
        val noted = phone.ownLessons.first().id
        phone.database = phone.database!!.run { copy(lessons = this.lessons.map { if (it.id == noted) it.copy(notes = "my note") else it }) }
        val steps = BakalariConnecting(phone.wire, bakalariSchool, "Gymnázium", phone.connection.selection)
        steps.resume(phone.today, classID = "ZB")
        phone.sync.connect(phone.sheet(steps = steps), null) shouldBe null
        expect(phone.connection.selection.className == "3.A" && phone.connection.timetableID == before.timetableID && phone.connection.status.problem == null)
        expect(phone.lessons == lessons && phone.database!!.timetables.count { !it.isDeleted } == timetables)
        phone.sync.refresh(manual = true) shouldBe null
        phone.ownLessons.first { it.id == noted }.notes shouldBe "my note"
        // The other suggestion is another class, though it has the old name: a new timetable, the first one is not touched.
        fun first() = phone.ownLessons to phone.database!!.timetables.first { it.id == before.timetableID }
        val untouched = first()
        phone.sync.connect(phone.sheet("ZC"), null) shouldBe null
        expect(phone.connection.selection.className == "2.A" && phone.connection.timetableID != before.timetableID)
        phone.database!!.timetables.count { !it.isDeleted } shouldBe timetables + 1
        first() shouldBe untouched
        phone.sync.refresh(manual = true) shouldBe null
        first() shouldBe untouched
    }

    /** A refresh that fails meanwhile says so, but the question and its suggestions stay; a class that can be read again ends it. */
    @Test fun aFailedRefreshKeepsTheClassQuestion() {
        val phone = Phone()
        phone.connect()
        phone.newSchoolYear()
        phone.refresh() shouldBe "bakalari.problem.classChanged"
        val asked = phone.connection
        phone.special = { null }
        for ((mode, key) in listOf(
            BakalariFixtureWire.Mode.offline to "unreachable", BakalariFixtureWire.Mode.empty to "empty", BakalariFixtureWire.Mode.notPublished to "notPublished",
        )) repeat(3) {
            phone.mode = mode
            phone.refresh() shouldBe "bakalari.error.$key"
            phone.connection.run { expect(status.problem == Problem.classChanged && classSuggestions == asked.classSuggestions && status.failures == 0 && status.isPaused) }
        }
        // Cut in the background: not even the attempt is noted.
        phone.mode = BakalariFixtureWire.Mode.offline
        phone.isAppActive = false
        val noted = phone.connection
        phone.hours(1)
        phone.refresh() shouldBe null
        phone.connection shouldBe noted
        phone.isAppActive = true
        phone.mode = BakalariFixtureWire.Mode.published
        phone.refresh() shouldBe null
        phone.connection.run { expect(status.problem == null && classSuggestions == null && !status.isPaused) }
    }

    @Test fun aMuchSmallerAnswerAsksAndOnlyThatAnswerIsApplied() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect()
        val before = phone.lessons
        phone.shrinks()
        phone.sync.refresh(manual = true)
        val first = phone.sync.pending.value
        expect(first != null && phone.lessons == before && phone.connection.status.problem == null, phone.connection)
        // A newer answer comes in while the user taps: theirs is out of date.
        val gate = CompletableDeferred<Unit>()
        val shrunk = phone.special
        phone.special = { gate.await(); shrunk(it) }
        val refresh = launch(Dispatchers.Unconfined) { phone.sync.refresh(manual = true) }
        val tap = async(Dispatchers.Unconfined) { phone.sync.applyPending() }
        gate.complete(Unit)
        refresh.join()
        tap.await() shouldBe null
        expect(phone.lessons == before && phone.sync.pending.value != null && phone.sync.pending.value !== first)
        phone.sync.applyPending() shouldBe null
        expect(phone.lessons in 1 until before && phone.sync.pending.value == null)
        phone.sync.applyPending() shouldBe null
    }

    /** One operation at a time: an automatic refresh never waits behind another one, a manual one does; Remove cuts the running request. */
    @Test fun removeCutsARunningRequest() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect()
        phone.special = { awaitCancellation() }
        val running = launch(Dispatchers.Unconfined) { phone.sync.refresh(manual = true) }
        phone.hours(6)
        phone.sync.refresh(manual = false) shouldBe null
        phone.wire.requests.size shouldBe 1
        phone.sync.remove(deleteLessons = false) shouldBe null
        running.join()
        expect(phone.sync.connection.value == null && phone.lessons > 15 && kit.files().isEmpty())
    }

    // Leaving

    @Test fun deleteTakesTheLessonsAndARefusedOneKeepsTheConnection() {
        val phone = Phone()
        phone.connect()
        phone.flushes = false
        phone.remove(deleteLessons = true) shouldBe "school.delete.error.save"
        expect(kit.files() == listOf("connection.json"))
        phone.flushes = true
        phone.remove(deleteLessons = true) shouldBe null
        expect(phone.lessons == 0 && kit.files().isEmpty() && phone.sync.connection.value == null)
        phone.remove(deleteLessons = true) shouldBe null
        phone.connect() shouldBe null
        expect(phone.lessons > 15)
    }

    @Test fun aStrangeAnswerNeverCrashesTheRefresh() {
        val phone = Phone()
        phone.connect()
        phone.special = { throw IllegalStateException() }
        phone.refresh() shouldBe "bakalari.error.unreadable"
        phone.special = { throw IOException() }
        phone.refresh() shouldBe "bakalari.error.unreachable"
        expect("Gymn" !in "${phone.connection} ${phone.sync.pending.value} ${phone.wire.requests}" && "2.A" !in "${phone.connection}")
    }
}

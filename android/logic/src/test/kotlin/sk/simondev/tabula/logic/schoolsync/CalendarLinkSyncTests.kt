package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.*
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.sync.DiskFileSystem
import sk.simondev.tabula.core.sync.HybridLogicalClock
import sk.simondev.tabula.core.sync.RepositoryFileSystem
import sk.simondev.tabula.core.sync.latestTimestamp
import sk.simondev.tabula.logic.editors.TimetableManagement
import sk.simondev.tabula.logic.network.HttpsFetch
import sk.simondev.tabula.logic.samples.*
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.MutationError
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.InvalidKeyException
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import java.time.Instant
import java.time.ZoneId
import javax.crypto.SecretKey

/** CALENDAR_LINKS §2, §3, §6, §7 on a phone: store, order of writes, kills, one operation at a time. Feeds and links are invented. */
class CalendarLinkSyncTests {
    private val link = "https://feeds.example.edu/cal/CANARY-link-1.ics?key=CANARY-key-1"
    private val kit = SchoolPhoneKit("calendar-link")
    private val directory = kit.directory
    private val keys = kit.keys
    private val events = kit.events
    private val zone = kit.zone
    private val disk get() = kit.database

    @AfterEach fun clean() = kit.clean()

    private fun Disk(killAt: String? = null, failAt: String? = null): RepositoryFileSystem = kit.Files(killAt, failAt)

    private inner class Phone(files: RepositoryFileSystem = Disk(), killAtFlush: Boolean = false, keys: SecretKeys = this@CalendarLinkSyncTests.keys) : SchoolPhoneKit.Phone(kit, killAtFlush) {
        /** What the university's server answers; every request is noted with its `If-None-Match`. */
        var answer: suspend (String) -> HttpsFetch.Answer = { HttpsFetch.Answer(304, ByteArray(0), null, null) }
        val requests = ArrayList<Pair<String, String?>>()
        val store = SchoolConnectionStore(directory, CalendarLinkConnection, keys, files)
        val sync = CalendarLinkSync(this, store, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined, Dispatchers.Unconfined) { link, etag, _ ->
            requests += link to etag
            answer(link)
        }

        fun serves(vararg events: String, etag: String? = null) { answer = { HttpsFetch.Answer(200, calendar(*events), etag, null) } }
        fun connect(vararg events: String, replacing: EntityID<Timetable>? = null, link: String = this@CalendarLinkSyncTests.link) = runBlocking {
            val result = CalendarLinkFeed.snapshot(
                CalendarLinkFeed.read(calendar(*events), languages), CalendarLinkConnection.scope(link)!!, "Feed", null, timeZone, today,
                database = database!!.forReader(CalendarLinkConnection.scope(link)!!),
            )
            sync.connect(link, result.snapshot, result.plannerPrevious, null, replacing)
        }
        fun refresh(manual: Boolean = true) = runBlocking { sync.refresh(manual) }
        fun remove(deleteLessons: Boolean) = runBlocking { sync.remove(deleteLessons) }
        /** "weekday start subject" of the connection's lessons. */
        val lessons: List<String> get() = database!!.let { db ->
            val id = SchoolSyncPlanner.timetableID("ics", CalendarLinkConnection.scope(link)!!)
            db.lessons.filter { !it.isDeleted && it.timetableID == id }.map { lesson -> db.subjects.first { it.id == lesson.subjectID }.name }.sorted()
        }
    }

    private fun calendar(vararg events: String): ByteArray =
        (listOf("BEGIN:VCALENDAR", "VERSION:2.0", "X-WR-TIMEZONE:Europe/Bratislava") + events + listOf("END:VCALENDAR", "")).joinToString("\r\n").toByteArray()
    private fun weekly(name: String, day: Int, count: Int = 6) =
        "BEGIN:VEVENT\r\nUID:$name\r\nSUMMARY:$name\r\nDTSTART:202701${day}T080000\r\nDTEND:202701${day}T093000\r\nRRULE:FREQ=WEEKLY;COUNT=$count\r\nEND:VEVENT"
    private val algebra = weekly("Algebra", 11)
    private val physics = weekly("Fyzika", 12)
    private val chemistry = weekly("Chémia", 13)
    private val biology = weekly("Biológia", 14)

    private fun files() = kit.files()
    private fun killed(body: () -> Unit) = kit.killed(body)

    // Connect

    @Test fun connectingWritesTheLinkThenTheDatabaseThenTheConnectionAndLeaksNothing() {
        val phone = Phone()
        phone.connect(algebra, physics) shouldBe null
        events shouldBe listOf("link.secret", "apply", "database", "connection.json")
        phone.lessons shouldBe listOf("Algebra", "Fyzika")
        files() shouldBe listOf("connection.json", "link.secret")
        for (file in directory.listFiles()!!) expect("CANARY" !in String(file.readBytes(), Charsets.ISO_8859_1), file.name)
        val stored = String(disk.encoded())
        val scope = CalendarLinkConnection.scope(link)!!
        expect("CANARY" !in stored && scope !in stored && "CANARY" !in phone.sync.connection.value.toString())
        phone.store.secret("link") shouldBe link

        // The next start.
        val next = Phone()
        next.refresh() shouldBe null
        next.requests shouldBe listOf<Pair<String, String?>>(link to null)
        next.sync.connection.value?.host shouldBe "feeds.example.edu"
        // One link per phone.
        next.connect(algebra, link = "https://other.example.edu/b.ics") shouldBe "share.preview.error.apply"
        next.store.secret("link") shouldBe link
    }

    @Test fun replacingCopiesFirstAndWithoutACopyNothingIsReplaced() {
        val target = disk.timetables.first { !it.isDeleted }.id
        val phone = Phone()
        phone.backsUp = false
        phone.connect(algebra, replacing = target) shouldBe "settings.backup.error.copyFailed"
        expect(phone.database === disk && files().isEmpty() && phone.sync.connection.value == null)
        events.clear()
        phone.backsUp = true
        phone.connect(algebra, replacing = target) shouldBe null
        events shouldBe listOf("link.secret", "backup calendar-link", "apply", "database", "connection.json")
        expect(phone.database!!.timetables.first { it.id == target }.isDeleted)
    }

    @Test fun whatCannotBeKeptIsSaidAndLeavesNoLinkBehind() {
        Phone(Disk(failAt = "link.secret")).run {
            connect(algebra) shouldBe "calendarLink.error.keychain"
            expect(lessons.isEmpty() && files().isEmpty())
        }
        Phone().run {
            isReadOnly = true
            connect(algebra) shouldBe "share.preview.error.apply"
            expect(files().isEmpty())
        }
        for (phone in listOf(Phone(Disk(failAt = "connection.json")), Phone().also { it.flushes = false })) {
            phone.connect(algebra) shouldBe "calendarLink.error.save"
            expect(phone.sync.connection.value == null && files().isEmpty())
        }
        keys.key() shouldBe null
    }

    @Test fun aKillWhileConnectingLeavesNoLinkAndASecondTryDoublesNothing() {
        killed { Phone(killAtFlush = true).connect(algebra, physics) }   // the database never reached the disk
        files() shouldBe listOf("link.secret")
        Phone().run {
            refresh() shouldBe null
            expect(requests.isEmpty() && lessons.isEmpty() && files().isEmpty() && keys.key() == null)
        }
        killed { Phone(Disk(killAt = "connection.json")).connect(algebra, physics) }   // the lessons did
        Phone().run {
            refresh(manual = false) shouldBe null
            expect(sync.connection.value == null && files().isEmpty())
            lessons shouldBe listOf("Algebra", "Fyzika")
            connect(algebra, physics) shouldBe null
            lessons shouldBe listOf("Algebra", "Fyzika")
        }
    }

    // Refresh

    @Test fun aRefreshBringsChangesAndSendsTheValidatorsNextTime() {
        val phone = Phone()
        phone.connect(algebra, physics, chemistry)
        events.clear()
        phone.serves(algebra, physics, biology, etag = "\"v2\"")
        phone.refresh() shouldBe null
        phone.lessons shouldBe listOf("Algebra", "Biológia", "Fyzika")
        events shouldBe listOf("apply", "database", "connection.json")   // database first
        phone.refresh()
        phone.requests shouldBe listOf<Pair<String, String?>>(link to null, link to "\"v2\"")

        // Not due: nothing is sent; six hours later, or with a clock that was set back, it is.
        phone.refresh(manual = false)
        phone.requests.size shouldBe 2
        phone.hours(7)
        phone.refresh(manual = false)
        phone.requests.size shouldBe 3
        phone.hours(-48)
        phone.refresh(manual = false)
        phone.requests.size shouldBe 4
        expect(!CalendarLinkPolicy.isDue(phone.sync.connection.value!!, phone.now))
    }

    @Test fun aKillBetweenDatabaseAndConnectionOnlyRepeatsTheRefresh() {
        Phone().connect(algebra, physics, chemistry)
        killed { Phone(Disk(killAt = "connection.json")).run { serves(algebra, physics, biology); refresh() } }
        Phone().run {
            lessons shouldBe listOf("Algebra", "Biológia", "Fyzika")
            serves(algebra, physics, biology)
            refresh() shouldBe null
            lessons shouldBe listOf("Algebra", "Biológia", "Fyzika")
            sync.connection.value?.previous?.subjects?.map { it.name }?.sorted() shouldBe listOf("Algebra", "Biológia", "Fyzika")
        }
        killed { Phone(killAtFlush = true).run { serves(algebra, physics, chemistry); refresh() } }
        Phone().lessons shouldBe listOf("Algebra", "Biológia", "Fyzika")
    }

    @Test fun anUnsavedDatabaseIsNotNamedAsApplied() {
        val phone = Phone()
        phone.connect(algebra, physics, chemistry)
        phone.flushes = false
        phone.serves(algebra, physics, biology)
        phone.refresh() shouldBe CalendarLinkProblem.refused.l10nKey
        (Phone().store.load() as SchoolConnectionStore.Loaded.Connection).connection.previous!!.subjects.map { it.name }.sorted() shouldBe listOf("Algebra", "Chémia", "Fyzika")
    }

    @Test fun floatingTimesStayInTheConnectionsZone() {
        val phone = Phone()
        phone.connect(algebra, physics)
        val before = phone.database
        phone.timeZone = ZoneId.of("America/New_York")
        phone.serves(algebra, physics)
        phone.refresh() shouldBe null
        phone.database!!.lessons.map { it.slot } shouldBe before!!.lessons.map { it.slot }
    }

    @Test fun failuresPauseAfterThreeAndTheBackgroundIsNoFailure() {
        val phone = Phone()
        phone.connect(algebra)
        phone.answer = { throw IOException("offline") }
        phone.isAppActive = false
        phone.hours(7)
        phone.refresh(manual = false) shouldBe null
        phone.sync.connection.value?.failures shouldBe 0

        phone.isAppActive = true
        for (failures in 1..3) {
            phone.refresh() shouldBe "calendarLink.problem.download"
            phone.sync.connection.value?.failures shouldBe failures
        }
        phone.hours(1000)
        val sent = phone.requests.size
        phone.refresh(manual = false)
        phone.requests.size shouldBe sent   // paused, also after a restart
        Phone().run { hours(1000); refresh(manual = false); expect(requests.isEmpty()) }
        phone.serves(algebra)
        phone.refresh() shouldBe null
        expect(phone.sync.connection.value!!.let { it.failures == 0 && it.problem == null })
    }

    @Test fun aGoneLinkALoginPageAndALargeFileKeepTheLessons() {
        val phone = Phone()
        phone.connect(algebra)
        fun refreshed(status: Int, body: String = ""): String? { phone.answer = { HttpsFetch.Answer(status, body.toByteArray(), null, null) }; return phone.refresh() }
        refreshed(200, "<html>Sign in</html>") shouldBe "calendarLink.problem.unreadable"
        refreshed(302) shouldBe "calendarLink.problem.download"   // to http: never followed
        phone.answer = { throw HttpsFetch.TooLarge() }
        phone.refresh() shouldBe "calendarLink.problem.tooLarge"
        refreshed(410) shouldBe "calendarLink.problem.linkGone"
        phone.lessons shouldBe listOf("Algebra")
        expect(phone.sync.connection.value!!.isPaused)

        // Replace Link: one that does not work changes nothing; one that does keeps the IDs.
        val new = "https://new.example.edu/CANARY-2.ics"
        runBlocking { phone.sync.replaceLink(new) } shouldBe "calendarLink.problem.linkGone"
        phone.store.secret("link") shouldBe link
        phone.serves(algebra, physics)
        runBlocking { phone.sync.replaceLink(new) } shouldBe null
        phone.store.secret("link") shouldBe new
        phone.lessons shouldBe listOf("Algebra", "Fyzika")
        expect(phone.sync.connection.value!!.let { it.host == "new.example.edu" && !it.isPaused && it.scope == CalendarLinkConnection.scope(link) })
    }

    @Test fun anEmptyCalendarChangesNothingAndAMuchSmallerOneAsks() {
        val phone = Phone()
        phone.connect(algebra, physics, chemistry, biology)
        phone.serves()
        phone.refresh() shouldBe null
        phone.lessons.size shouldBe 4

        phone.serves(algebra)
        phone.hours(7)
        phone.refresh(manual = false) shouldBe null
        expect(phone.sync.pending.value != null && phone.lessons.size == 4)
        phone.sync.dismissPending()
        phone.refresh(manual = false)
        phone.requests.size shouldBe 2   // Not Now: not asked again at once
        phone.hours(7)
        phone.refresh(manual = false)
        expect(phone.sync.pending.value != null)
        runBlocking { phone.sync.applyPending() } shouldBe null
        phone.lessons shouldBe listOf("Algebra")
        expect(phone.sync.pending.value == null && Phone().lessons == listOf("Algebra"))
        runBlocking { phone.sync.applyPending() } shouldBe null   // nothing waits any more: nothing to apply, nothing to say

        // A later good answer makes the question out of date.
        phone.serves(algebra, physics, chemistry, biology); phone.refresh()
        phone.serves(algebra); phone.refresh()
        phone.serves(algebra, physics, chemistry, biology); phone.refresh()
        phone.sync.pending.value shouldBe null
    }

    /** Apply Anyway is tapped while a refresh still runs, whose answer makes the question out of date. */
    @Test fun applyAnywayOnlyAppliesTheAnswerThatWasAsked() = runBlocking<Unit> {
        for (next in listOf(listOf(algebra, physics, chemistry, biology), listOf(physics))) {
            val phone = Phone()
            phone.connect(algebra, physics, chemistry, biology)
            phone.serves(algebra)
            phone.refresh()
            val gate = CompletableDeferred<Unit>()
            phone.answer = { gate.await(); HttpsFetch.Answer(200, calendar(*next.toTypedArray()), null, null) }
            val running = async(Dispatchers.Unconfined) { phone.sync.refresh(true) }
            val tap = async(Dispatchers.Unconfined) { phone.sync.applyPending() }
            gate.complete(Unit)
            running.await()
            tap.await() shouldBe null
            phone.lessons.size shouldBe 4
            (phone.sync.pending.value != null) shouldBe (next.size == 1)   // the newer question is still to be answered
            phone.remove(deleteLessons = false)
        }
    }

    @Test fun aDeletedTimetableIsNotBroughtBack() {
        val phone = Phone()
        phone.connect(algebra)
        val id = phone.sync.connection.value!!.timetableID
        phone.apply(DatabaseMutation.delete(id))
        phone.serves(algebra, physics)
        phone.refresh() shouldBe "calendarLink.problem.timetableDeleted"
        expect(phone.database!!.timetables.first { it.id == id }.isDeleted)
        phone.remove(deleteLessons = true) shouldBe null
        files() shouldBe emptyList()
    }

    // One at a time, remove

    @Test fun operationsRunOneAfterAnotherAndRemoveCutsTheRequest() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect(algebra)
        val gate = CompletableDeferred<Unit>()
        phone.answer = { gate.await(); HttpsFetch.Answer(200, calendar(algebra, physics), null, null) }
        val first = async(Dispatchers.Unconfined) { phone.sync.refresh(true) }
        phone.sync.refresh(false) shouldBe null   // an automatic one never queues
        val second = async(Dispatchers.Unconfined) { phone.sync.refresh(true) }
        expect(phone.sync.isRefreshing.value && phone.requests.size == 1)
        gate.complete(Unit)
        first.await(); second.await()
        expect(!phone.sync.isRefreshing.value && phone.requests.size == 2 && phone.lessons == listOf("Algebra", "Fyzika"))

        // The server never answers; another operation waits as well.
        phone.answer = { awaitCancellation() }
        val stuck = async(Dispatchers.Unconfined) { phone.sync.refresh(true) }
        val waiting = async(Dispatchers.Unconfined) { phone.sync.replaceLink("https://new.example.edu/b.ics") }
        withTimeout(2000) { phone.sync.remove(deleteLessons = false) } shouldBe null
        expect(stuck.await() == null && waiting.await() == "calendarLink.problem.download")
        expect(phone.sync.connection.value == null && files().isEmpty() && keys.key() == null)
        phone.lessons shouldBe listOf("Algebra", "Fyzika")   // Keep Lessons
        phone.sync.applyPending() shouldBe "share.preview.error.apply"
    }

    @Test fun aScreenThatClosesDoesNotStopAnOperation() = runBlocking<Unit> {
        val phone = Phone()
        phone.connect(algebra)
        val gate = CompletableDeferred<Unit>()
        phone.answer = { gate.await(); HttpsFetch.Answer(200, calendar(algebra, physics), null, null) }
        val screen = launch(Dispatchers.Unconfined) { phone.sync.refresh(true) }
        screen.cancelAndJoin()
        gate.complete(Unit)
        phone.sync.remove(deleteLessons = false)
        phone.lessons shouldBe listOf("Algebra", "Fyzika")
    }

    @Test fun deletingLessonsForgetsOnlyWhenItWorked() {
        val phone = Phone()
        phone.connect(algebra, physics)
        phone.hours(24 * 15)   // lessons already took place: they go too
        phone.isReadOnly = true
        phone.remove(deleteLessons = true) shouldBe "share.preview.error.apply"
        expect(phone.sync.connection.value != null && phone.store.secret("link") == link)
        phone.isReadOnly = false
        phone.flushes = false   // not on the disk: the link stays
        phone.remove(deleteLessons = true) shouldBe "school.delete.error.save"
        expect(phone.sync.connection.value != null && phone.store.secret("link") == link)
        phone.flushes = true
        phone.remove(deleteLessons = true) shouldBe null
        expect(phone.lessons.isEmpty() && files().isEmpty() && !directory.exists())
        disk.lessons.count { !it.isDeleted } shouldBe SampleScenarios.secondary().database.lessons.count { !it.isDeleted }   // the user's own stay
        phone.remove(deleteLessons = true) shouldBe null   // already gone
        // The same link again after Delete: the lessons are back, not an empty timetable.
        phone.hours(-24 * 15)
        phone.connect(algebra, physics) shouldBe null
        phone.lessons shouldBe listOf("Algebra", "Fyzika")
    }

    /** With the real reader: a lesson deleted by hand stays deleted after Keep or on a second phone; after Delete everything is back, beside a kept note. */
    @Test fun connectingTheSameLinkAgain() {
        val phone = Phone()
        phone.connect(algebra, physics, chemistry)
        val id = phone.sync.connection.value!!.timetableID
        fun lesson(name: String) = phone.database!!.let { db -> db.lessons.first { lesson -> !lesson.isDeleted && lesson.timetableID == id && db.subjects.first { it.id == lesson.subjectID }.name == name } }
        phone.apply(TimetableManagement.deleteLessonMutation(lesson("Fyzika").id, phone.database!!))
        phone.hours(24 * 15)
        phone.remove(deleteLessons = false)
        phone.connect(algebra, physics, chemistry) shouldBe null
        phone.lessons shouldBe listOf("Algebra", "Chémia")
        phone.serves(algebra, physics, chemistry)
        phone.refresh() shouldBe null
        phone.lessons shouldBe listOf("Algebra", "Chémia")

        phone.apply(DatabaseMutation.upsert(lesson("Algebra").copy(notes = "mine")))
        phone.remove(deleteLessons = true) shouldBe null
        phone.lessons shouldBe listOf("Algebra")   // ended, for its note
        phone.connect(algebra, physics, chemistry) shouldBe null
        phone.lessons shouldBe listOf("Algebra", "Algebra", "Chémia", "Fyzika")
        phone.database!!.lessons.count { !it.isDeleted && it.timetableID == id && phone.today.adding(days = 7) in (it.validity as LessonValidity.Range).range } shouldBe 3
        phone.refresh() shouldBe null
        phone.lessons shouldBe listOf("Algebra", "Algebra", "Chémia", "Fyzika")
    }

    // Store

    @Test fun aSecretOpensOnlyWithItsKeyAndName() {
        val store = SchoolConnectionStore(directory, CalendarLinkConnection, keys)
        expect(store.saveSecret(link, "link") && store.saveSecret("CANARY-password", "password"))
        val first = File(directory, "link.secret").readBytes()
        store.saveSecret(link, "link")
        expect(!first.contentEquals(File(directory, "link.secret").readBytes()))   // a new IV each time
        // Swapped or changed files, and another phone.
        File(directory, "password.secret").copyTo(File(directory, "link.secret"), overwrite = true)
        store.secret("link") shouldBe null
        store.secret("password") shouldBe "CANARY-password"
        SchoolConnectionStore(directory, CalendarLinkConnection, MemoryKeys().also { it.create() }).secret("password") shouldBe null
        SchoolConnectionStore(directory, CalendarLinkConnection, MemoryKeys()).secret("password") shouldBe null
        File(directory, "password.secret").writeBytes(ByteArray(3))
        store.secret("password") shouldBe null
        store.secret("nothing") shouldBe null
    }

    /** Only the system's word that the key is gone for good asks for a new link; any other trouble with the key store passes. */
    @Test fun aPassingKeyErrorIsNoLostLink() {
        Phone().connect(algebra)
        class Troubled(val error: () -> Exception, val isGone: Boolean) : SecretKeys by keys {
            override fun key(): SecretKey = throw error()
            override fun isLost(error: Exception) = isGone
        }
        for (error in listOf<() -> Exception>({ InvalidKeyException() }, { UnrecoverableKeyException() }, { KeyStoreException() }, { ProviderException() }, { IOException() })) {
            Phone(keys = Troubled(error, isGone = false)).run {
                hours(7)
                refresh(manual = false) shouldBe null
                refresh() shouldBe "calendarLink.problem.download"
                expect(requests.isEmpty())
            }
        }
        // A new secret that cannot be locked now is not kept, and the key of the others stays.
        expect(!SchoolConnectionStore(directory, CalendarLinkConnection, Troubled({ InvalidKeyException() }, isGone = false)).saveSecret("x", "other"))
        expect(keys.key() != null && Phone().store.secret("link") == link)
        Phone(keys = Troubled({ InvalidKeyException() }, isGone = true)).refresh() shouldBe "calendarLink.problem.linkGone"
    }

    @Test fun aLostKeyAsksForANewLinkAndADamagedFileIsForgotten() {
        Phone().connect(algebra)
        keys.delete()
        Phone().run {
            hours(7)
            refresh(manual = false) shouldBe "calendarLink.problem.linkGone"
            expect(requests.isEmpty() && lessons == listOf("Algebra"))
            serves(algebra)
            runBlocking { sync.replaceLink(link) } shouldBe null
            store.secret("link") shouldBe link
        }
        File(directory, "connection.json").writeText("{\"scope\":1")
        Phone().run {
            refresh() shouldBe null
            expect(sync.connection.value == null && files().isEmpty() && keys.key() == null)
        }
    }
}

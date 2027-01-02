package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.bakalari.BakalariError
import sk.simondev.tabula.core.bakalari.BakalariPage.SchoolClass
import sk.simondev.tabula.core.bakalari.BakalariRequest
import sk.simondev.tabula.core.bakalari.BakalariWeekKind
import sk.simondev.tabula.core.schoolsync.CalendarLinkApply
import sk.simondev.tabula.logic.EnglishCatalog
import sk.simondev.tabula.logic.network.HttpsFetch
import sk.simondev.tabula.logic.network.TabulaConnection
import sk.simondev.tabula.logic.schoolsync.BakalariConnecting.Step
import sk.simondev.tabula.logic.schoolsync.BakalariConnection.Problem
import java.io.IOException
import java.time.Instant
import kotlin.time.Duration

/** SCHOOL_SYNC_BAKALARI §2–§5a: the transport rules, which request follows which answer, the refresh and its state. */
class BakalariConnectingTests {
    private val today = bakalariToday
    private val school = bakalariSchool

    private fun failure(body: suspend () -> Unit): Throwable? = runBlocking { runCatching { body() }.exceptionOrNull() }
    private fun sending(request: BakalariRequest, wire: BakalariWire) = failure { BakalariClient.send(request, wire) }
    private fun answers(status: Int = 200, location: String? = null, body: ByteArray = ByteArray(0)) = BakalariFakeWire { BakalariAnswer(status, location, body) }
    private fun throws(error: Exception) = BakalariFakeWire { throw error }
    private fun page(body: ByteArray) = BakalariAnswer(200, body = body)

    // Transport

    @Test fun redirectsOnlyInsideTheSchoolAndAtMostTwice() = runBlocking<Unit> {
        val page = BakalariRequest.timetable(school, BakalariWeekKind.permanent, "ZB")
        // Inside the folder: followed as a GET with the same headers.
        val hops = BakalariFakeWire { if (it.url.endsWith("/ZB")) BakalariAnswer(302, "ZB/") else BakalariAnswer(200, body = "ok".toByteArray()) }
        String(BakalariClient.send(page, hops)) shouldBe "ok"
        expect(hops.requests.size == 2 && hops.requests[1].headers == page.headers && hops.requests[1].url.endsWith("/ZB/"))
        // A third redirect is never sent.
        val loop = BakalariFakeWire { BakalariAnswer(302, it.url.removePrefix("https://${school.host}") + "x") }
        sending(page, loop) shouldBe BakalariError.Unreadable
        loop.requests.size shouldBe 3
        // Another server, port or scheme: never asked.
        for (target in listOf("https://elsewhere.example/Timetable/Public", "https://${school.host}:8443/", "http://${school.host}/")) {
            val away = answers(301, target)
            expect(sending(page, away) is BakalariError, target)
            away.requests.size shouldBe 1
        }
        sending(page, answers(302, "/Login")) shouldBe BakalariError.SignInRequired
        // The core repairs odd addresses as Foundation does; one that Java's parser does not read alike is not sent.
        val odd = answers(302, "https://${school.host}:/x")
        sending(page, odd).let { expect(it is BakalariError) }
        expect(odd.requests.all(BakalariClient::isReadAlike))
    }

    @Test fun transportErrorsAndCaps() {
        val page = BakalariRequest.classList(school)
        for ((error, expected) in listOf(
            TabulaConnection.NotTrusted() to BakalariError.Certificate, IOException("timeout") to BakalariError.Unreachable, HttpsFetch.TooLarge() to BakalariError.TooLarge,
            BakalariLocalAddress() to BakalariError.InvalidAddress,
        )) sending(page, throws(error)) shouldBe expected
        expect(sending(page, throws(CancellationException())) is CancellationException)
        // A wire that ignored the cap: the answer is still refused.
        sending(BakalariRequest.towns, answers(body = ByteArray(BakalariRequest.towns.maxBytes + 1))) shouldBe BakalariError.TooLarge
        for ((status, expected) in listOf(
            404 to BakalariError.NotPublished, 403 to BakalariError.SignInRequired, 503 to BakalariError.Unreachable, 429 to BakalariError.Unreachable,
        )) sending(page, answers(status)) shouldBe expected
    }

    @Test fun resolvedAddresses() {
        fun v4(vararg bytes: Int) = ByteArray(bytes.size) { bytes[it].toByte() }
        fun v6(vararg start: Int, end: List<Int> = listOf(1)) = ByteArray(16) { (start.getOrNull(it) ?: end.getOrNull(it - 16 + end.size) ?: 0).toByte() }
        val public = v4(93, 184, 216, 34)
        val google = v6(0x20, 0x01, 0x48, 0x60, end = listOf(0x88, 0x88))
        // A lookup that failed, timed out or found nothing never lets a request out; one local address among public ones neither.
        expect(!BakalariClient.mayConnect(null) && !BakalariClient.mayConnect(emptyList()))
        expect(!BakalariClient.mayConnect(listOf(public, v4(10, 0, 0, 1))) && BakalariClient.mayConnect(listOf(public, google)))
        sending(BakalariRequest.towns, throws(IOException("no address"))) shouldBe BakalariError.Unreachable
        val nat64 = intArrayOf(0, 0x64, 0xFF, 0x9B)
        val mapped = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xFF, 0xFF)
        for (good in listOf(
            public, v4(1, 1, 1, 1), v4(172, 32, 0, 1), v4(100, 128, 0, 1), google, v6(*nat64, end = listOf(93, 184, 216, 34)), v6(*mapped, end = listOf(93, 184, 216, 34)),
        )) expect(BakalariClient.isPublicAddress(good), good.toList())
        for (bad in listOf(
            v4(127, 0, 0, 1), v4(10, 1, 2, 3), v4(192, 168, 0, 10), v4(172, 16, 0, 1), v4(169, 254, 1, 1), v4(100, 64, 0, 1), v4(0, 0, 0, 0), v4(224, 0, 0, 1),
            v4(255, 255, 255, 255), v4(1, 2, 3), v6(), ByteArray(16), v6(0xFE, 0x80), v6(0xFD, 0x12), v6(0xFC), v6(0xFF, 0x02), v6(0xFE, 0xC0),
            v6(*mapped, end = listOf(192, 168, 1, 1)), v6(*nat64, end = listOf(10, 0, 0, 1)),
        )) expect(!BakalariClient.isPublicAddress(bad), bad.toList())
    }

    // Connect steps

    /** Town → school → class 2.A → groups (A1) → the week found from this and next week → preview. */
    @Test fun connectFlowToPreview() = runBlocking<Unit> {
        val wire = BakalariFakeWire.school()
        val steps = BakalariConnecting(wire)
        steps.loadTowns()
        steps.towns.map { it.name } shouldBe listOf("Dolní Vzorovice", "Příkladná Lhota", "Ukázkov n. Vltavou", "Vzorov")
        steps.townSearch = "vzor"
        steps.shownTowns.map { it.name } shouldBe listOf("Vzorov", "Dolní Vzorovice")
        steps.chooseTown("Vzorov")
        expect(steps.step == Step.School && steps.schools.size == 3)   // the row without an address is left out
        // A row with an http address says so and stays on the list.
        steps.chooseSchool(steps.schools.first { it.address.startsWith("http:") }, today)
        expect(steps.error == BakalariError.NotSecure && steps.step == Step.School)
        steps.chooseSchool(steps.schools.first { it.name.startsWith("Gymnázium") }, today)
        expect(steps.step == Step.ChooseClass && steps.error == null)
        steps.classes.map { it.name } shouldBe listOf("1.A", "2.A", "2.B", "10.A")
        steps.chooseClass("ZB", today)
        steps.step shouldBe Step.ChooseGroups
        val division = steps.timetable!!.divisions.single()
        division.key shouldBe "A1|A2"
        steps.setGroup("A9", division)   // not a group of the split: none
        steps.group(division) shouldBe null
        steps.setGroup("A1", division)
        steps.confirmGroups()
        expect(steps.step == Step.Preview && steps.selection?.weekAnchor != null)
        val preview = steps.preview(today)
        expect(preview.snapshot.source == "bakalari" && preview.snapshot.name == "2.A" && preview.snapshot.timetable?.weekCycle?.length == 2)
        expect(preview.snapshot.changes!!.items.isNotEmpty())
        preview.lessonsPerDay.sumOf { it.second } shouldBe preview.snapshot.timetable!!.lessons.size
        // Only GETs of BakalariRequest builders, in this order; one request per step.
        wire.paths shouldBe listOf(
            "/api/v1/municipality", "/api/v1/municipality/Vzorov", "/Timetable/Public", "/Timetable/Public/Permanent/Class/ZB",
            "/Timetable/Public/Actual/Class/ZB", "/Timetable/Public/Next/Class/ZB",
        )
        expect(wire.requests.all { it.school == null || it.school == school })
    }

    @Test fun typedAddressAndClosingProblems() = runBlocking<Unit> {
        suspend fun opened(address: String, wire: BakalariWire = BakalariFakeWire.school()) = BakalariConnecting(wire).also {
            it.address = address
            it.openAddress(today)
        }
        opened("http://skola.example").let { expect(it.error == BakalariError.NotSecure && it.step == Step.Town) }
        opened("https://192.168.1.2/").error shouldBe BakalariError.InvalidAddress
        // A school that shows its timetable only after sign-in, or publishes none: a page of its own.
        opened(school.host, BakalariFakeWire.school { page(bakalariFixture("sign-in.html")) }).step shouldBe Step.Problem(BakalariError.SignInRequired)
        opened(school.host, BakalariFakeWire.school { BakalariAnswer(404) }).step shouldBe Step.Problem(BakalariError.NotPublished)
        // Holidays: an empty permanent week.
        val empty = opened(school.host, BakalariFakeWire.school { if ("/Permanent/" in it) page(bakalariFixture("holiday-permanent.html")) else null })
        empty.chooseClass("ZB", today)
        empty.step shouldBe Step.Problem(BakalariError.Empty)
        // Offline: an alert, the step stays.
        val offline = BakalariConnecting(throws(IOException("offline")))
        offline.loadTowns()
        expect(offline.error == BakalariError.Unreachable && offline.step == Step.Town)
    }

    @Test fun cancelStopsAStepWithoutChangingIt() {
        val steps = BakalariConnecting(throws(CancellationException()))
        expect(failure { steps.chooseTown("Vzorov") } is CancellationException)
        expect(steps.step == Step.Town && steps.town == null && steps.error == null)
    }

    @Test fun datedWeeksThatFailLeaveTheChangesOut() = runBlocking<Unit> {
        val steps = bakalariPreviewed(BakalariFakeWire.school { if ("/Actual/" in it || "/Next/" in it) BakalariAnswer(404) else null })
        // Nothing says which week is which: the week question.
        expect(steps.step == Step.ChooseWeek && steps.weekNames == listOf("L", "S"))
        steps.chooseWeek(2, today)
        expect(steps.step == Step.Preview && steps.preview(today).snapshot.changes == null)
    }

    // Refresh

    private fun problem(connection: BakalariConnection, wire: BakalariWire) = (failure { BakalariRefresh.run(connection, wire, today) } as BakalariRefresh.Failed).problem
    private fun asked(connection: BakalariConnection, wire: BakalariWire) = (failure { BakalariRefresh.run(connection, wire, today) } as BakalariClassChanged).suggestions

    @Test fun refreshReadsTheSamePages() = runBlocking<Unit> {
        val connection = bakalariConnected()
        val wire = BakalariFakeWire.school()
        val result = BakalariRefresh.run(connection, wire, today)
        expect(result.snapshot.scope == connection.scope && result.selection.classID == "ZB" && wire.paths.size == 3)
        // The chosen group is gone: ask again, never silently fewer lessons.
        problem(connection.copy(selection = connection.selection.copy(groups = mapOf("A1|A2" to "A7"))), BakalariFakeWire.school()) shouldBe Problem.groupsChanged
        problem(connection, BakalariFakeWire.school { if ("/Permanent/" in it) page(bakalariFixture("holiday-permanent.html")) else null }) shouldBe Problem.empty
    }

    /**
     * A new school year: (a) the stored ID now shows another class. Nothing is switched: the refresh asks, with the class the ID shows and the one that now
     * carries the old name.
     */
    @Test fun classUnderTheStoredIDRenamedAsksTheUser() {
        val renamed = String(bakalariFixture("permanent.html")).replace("2.A", "3.A").replace("2.B", "2.A").toByteArray()   // ZB = 3.A, ZC = 2.A
        val wire = BakalariFakeWire.school { if ("/Permanent/" in it) page(renamed) else null }
        asked(bakalariConnected(), wire) shouldBe listOf(SchoolClass("ZB", "3.A"), SchoolClass("ZC", "2.A"))
        wire.paths shouldBe listOf("/Timetable/Public/Permanent/Class/ZB")   // nothing more is read, nothing is applied
    }

    /**
     * (b) the stored ID is gone, the old name is under a new ID: asked, never switched; with no class of that name only "Choose Another Class" is offered; a
     * school that lists the ID but hides its page is "not published".
     */
    @Test fun goneClassIDAsksTheUser() {
        val connection = bakalariConnected().run { copy(selection = selection.copy(classID = "Z9")) }
        fun wire() = BakalariFakeWire.school { if (it.endsWith("/Class/Z9")) BakalariAnswer(404) else null }
        val wire = wire()
        asked(connection, wire).map { it.id } shouldBe listOf("ZB")
        wire.paths shouldBe listOf("/Timetable/Public/Permanent/Class/Z9", "/Timetable/Public")
        asked(connection.copy(selection = connection.selection.copy(className = "9.Z")), wire()) shouldBe emptyList()
        problem(bakalariConnected(), BakalariFakeWire.school { if ("/Permanent/" in it) BakalariAnswer(404) else null }) shouldBe Problem.notPublished
    }

    /** Nothing changes before the answer; the answer is the ordinary connect from that class on (groups, preview, Add). */
    @Test fun classQuestionChangesNothingUntilAnswered() = runBlocking<Unit> {
        val before = bakalariConnected()
        val connection = before.askClass(listOf(SchoolClass("ZC", "2.A")), Instant.ofEpochSecond(2_000))
        expect(connection.selection == before.selection && connection.previous == before.previous)
        expect(connection.status.problem == Problem.classChanged && connection.status.isPaused && connection.status.lastSuccess == before.status.lastSuccess)
        connection.classSuggestions?.map { it.id } shouldBe listOf("ZC")
        Fixture.roundTrip(BakalariConnection, connection) shouldBe connection
        // The answer: the sheet starts at the class list with the chosen class and goes on as a new connect.
        val answer = BakalariConnecting(BakalariFakeWire.school(), school, "Gymnázium", connection.selection)
        answer.resume(today, classID = "ZB")
        expect(answer.step == Step.ChooseGroups && answer.selection?.classID == "ZB" && answer.selection?.groups == mapOf("A1|A2" to "A1"))
        // A later applied refresh clears the question.
        val result = BakalariRefresh.Result(connection.previous!!, connection.selection)
        val after = connection.recordRefresh(result, CalendarLinkApply.applied, Instant.ofEpochSecond(3_000)).connection
        expect(after.classSuggestions == null && after.status.problem == null)
    }

    /**
     * The answer "still the class with my ID", now under another name: timetable, groups and lesson IDs stay, only the name is new, also later. (Another class
     * is a new timetable: `BakalariSyncTests`.)
     */
    @Test fun theSameClassUnderANewNameKeepsItsTimetable() = runBlocking<Unit> {
        fun renamed(text: ByteArray) = String(text).replace("2.A", "3.A").replace("2.B", "2.A").toByteArray()
        val files = mapOf("/Timetable/Public" to "class-list.html", "Permanent" to "permanent.html", "Actual" to "actual.html", "Next" to "next.html")
        fun wire() = BakalariFakeWire.school { path -> files.entries.first { path.endsWith(it.key) || "/${it.key}/" in path }.let { page(renamed(bakalariFixture(it.value))) } }
        val connection = bakalariConnected().askClass(asked(bakalariConnected(), wire()), Instant.EPOCH)
        suspend fun chosen(classID: String, asksClass: Boolean) =
            BakalariConnecting(wire(), school, "Gymnázium", null, connection.selection, asksClass).apply {
                resume(today)
                chooseClass(classID, today)
            }
        // From the suggestion, and from "Choose Another Class".
        val answer = BakalariConnecting(wire(), school, "Gymnázium", connection.selection, connection.selection, asksClass = true)
        answer.resume(today, classID = "ZB")
        for (steps in listOf(answer, chosen("ZB", asksClass = true), answer.copy())) {
            steps.confirmGroups()
            steps.step shouldBe Step.Preview
            steps.selection!!.run { expect(className == "3.A" && groups == connection.selection.groups, groups) }
            val snapshot = steps.preview(today).snapshot
            expect(snapshot.scope == connection.scope && snapshot.name == "3.A", snapshot.scope)
            snapshot.timetable!!.lessons shouldBe connection.previous!!.timetable!!.lessons
        }
        // The next refresh, and choosing the groups again, go on with both names.
        val kept = connection.copy(selection = answer.selection!!)
        expect(kept.scope == connection.scope && Fixture.roundTrip(BakalariConnection, kept) == kept)
        BakalariRefresh.run(kept, wire(), today).let { expect(it.snapshot.scope == connection.scope && it.selection.scopeName == "2.A") }
        val groups = BakalariConnecting(wire(), school, "Gymnázium", kept.selection)
        groups.resume(today)
        groups.selection!!.scopeName shouldBe "2.A"
        // Without the question, Change Class to the new name is a timetable of its own.
        chosen("ZB", asksClass = false).selection!!.run { expect(scopeName == null && scopeClass == "3.A") }
    }

    /** App-layer safety rules at the level where they are testable (BakalariSync calls exactly these). */
    @Test fun replaceNeedsTheBackupFirstAndANewerAnswerWithdrawsTheQuestion() = runBlocking<Unit> {
        val connection = bakalariConnected()
        val snapshot = connection.previous!!
        var copies = 0
        suspend fun mutation(replaces: Boolean, isWritten: Boolean) =
            BakalariConnection.connectMutation(null, snapshot, connection.timetableID.takeIf { replaces }, today) { copies += 1; isWritten }
        expect(mutation(replaces = false, isWritten = false) != null && copies == 0)   // Add writes no copy
        expect(mutation(replaces = true, isWritten = false) == null)   // no copy, nothing replaced
        expect(mutation(replaces = true, isWritten = true) != null && copies == 2)
        // Apply Anyway applies only the answer it asked about, once; a newer answer withdraws the question.
        val pending = BakalariPendingAnswer()
        val first = BakalariRefresh.Result(snapshot, connection.selection)
        val second = BakalariRefresh.Result(snapshot, connection.selection.copy(groups = emptyMap()))
        pending.ask(first)
        pending.withdraw()
        pending.ask(second)
        expect(pending.take(first) == null && pending.answer.value != null)
        expect(pending.take(second)?.selection?.groups == emptyMap<String, String>() && pending.answer.value == null)
        pending.take(second) shouldBe null
    }

    @Test fun refreshStateEmptyNeverPauses() {
        val fresh = bakalariConnected()
        var connection = fresh
        val start = Instant.ofEpochSecond(1_000_000)
        for (hours in 0..4L) connection = connection.recordFailure(Problem.empty, isAppActive = true, start.plusSeconds(hours * 21_600))!!
        expect(!connection.status.isPaused && connection.status.failures == 0 && connection.status.problem == Problem.empty)
        // An empty week writes nothing: the last applied snapshot and the choices stay as they were.
        expect(connection.previous == fresh.previous && connection.selection == fresh.selection)
        expect(connection.status.isDue(start.plusSeconds(5 * 21_600)))
        // Offline while the app is not in front: not recorded.
        connection.recordFailure(Problem.unreachable, isAppActive = false, start) shouldBe null
        repeat(3) { connection = connection.recordFailure(Problem.unreachable, isAppActive = true, start)!! }
        expect(connection.status.isPaused)
        val moved = fresh.recordFailure(Problem.moved, isAppActive = true, start)!!
        expect(moved.status.isPaused && moved.status.failures == 0)
        for (problem in Problem.entries) expect(problem.l10nKey.startsWith("bakalari.") || problem == Problem.timetableDeleted)
        // A much smaller answer is asked, not applied; a later success clears everything.
        val result = BakalariRefresh.Result(moved.previous!!, moved.selection)
        val asked = moved.recordRefresh(result, CalendarLinkApply.suspicious, start)
        val applied = asked.connection.recordRefresh(result, CalendarLinkApply.applied, start)
        expect(asked.asksUser && !applied.asksUser && applied.connection.status.problem == null && !applied.connection.status.isPaused)
        Fixture.roundTrip(BakalariConnection, moved) shouldBe moved
    }

    @Test fun everyKeyTheAppLayerGivesIsInTheCatalog() {
        EnglishCatalog.missing(
            Problem.entries.map { it.l10nKey } + BakalariConnecting.closing.map(BakalariConnecting::problemTitleKey) + BakalariError.allCases.map { it.l10nKey },
        ) shouldBe emptyList()
    }

    @Test fun findYourUniversityOffersBakalariUnderCzechia() {
        val bakalari = listOf(CalendarLinkGuide.Connector.Bakalari)
        for (query in listOf("", "bakalari", "škola")) CalendarLinkGuide.connectors(CalendarLinkGuide.Country.cz, query) shouldBe bakalari
        expect(CalendarLinkGuide.connectors(CalendarLinkGuide.Country.sk).none { it in bakalari })
        expect(bakalari[0].offerKey == "bakalari.offer" && "bakalari.offer" in EnglishCatalog.values)
    }

    /** The screenshot fixture drives the real steps to every screen. */
    @Test fun fixtureWireReachesEveryScreen() = runBlocking<Unit> {
        fun wire(mode: BakalariFixtureWire.Mode = BakalariFixtureWire.Mode.published) = BakalariFixtureWire(today, mode, Duration.ZERO)
        val steps = BakalariConnecting(wire())
        steps.loadTowns()
        steps.chooseTown(BakalariFixtureWire.town)
        steps.chooseSchool(steps.schools.first { it.name == BakalariFixtureWire.schoolName }, today)
        steps.chooseClass("ZB", today)
        expect(steps.step == Step.ChooseGroups, steps.error)
        steps.setGroup("A1", steps.timetable!!.divisions[0])
        steps.confirmGroups()
        steps.step shouldBe Step.Preview
        val preview = steps.preview(today)
        expect(preview.lessonsPerDay.size == 5 && preview.leftOut.total == 0 && preview.snapshot.changes!!.items.size >= 2)
        suspend fun opened(mode: BakalariFixtureWire.Mode) = BakalariConnecting(wire(mode), school, "G").also { it.resume(today) }
        opened(BakalariFixtureWire.Mode.noDatedWeeks).run {
            chooseClass("ZB", today)
            confirmGroups()
            step shouldBe Step.ChooseWeek
        }
        opened(BakalariFixtureWire.Mode.signIn).step shouldBe Step.Problem(BakalariError.SignInRequired)
        opened(BakalariFixtureWire.Mode.notPublished).step shouldBe Step.Problem(BakalariError.NotPublished)
        opened(BakalariFixtureWire.Mode.offline).error shouldBe BakalariError.Unreachable
        opened(BakalariFixtureWire.Mode.empty).run {
            chooseClass("ZB", today)
            step shouldBe Step.Problem(BakalariError.Empty)
        }
    }
}

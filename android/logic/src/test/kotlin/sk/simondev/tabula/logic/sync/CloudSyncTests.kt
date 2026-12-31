package sk.simondev.tabula.logic.sync

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.logic.Store
import sk.simondev.tabula.logic.newID
import sk.simondev.tabula.logic.reminders.ReminderFixture
import sk.simondev.tabula.logic.samples.*
import sk.simondev.tabula.logic.state.*
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import java.time.Instant

/** The part of the Drive REST API the app uses, on localhost: two files per page, tokens that expire, errors on request. */
private class FakeDrive(port: Int = 0) : AutoCloseable {
    class Entry(val name: String, var content: ByteArray)

    val files = LinkedHashMap<String, Entry>()
    var account = "account-1"
    var validToken = "token-1"
    /** Answers sent instead of the real one, first come first served: status and reason. */
    val failures = ArrayDeque<Pair<Int, String>>()
    /** Like [failures], for writes only. */
    val writeFailures = ArrayDeque<Pair<Int, String>>()
    val requests = ArrayList<String>()
    private var nextID = 1
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0).apply {
        createContext("/") { exchange -> synchronized(this@FakeDrive) { handle(exchange) } }
        start()
    }
    val base = "http://127.0.0.1:${server.address.port}"

    override fun close() = server.stop(0)

    private fun handle(exchange: HttpExchange) {
        val method = exchange.requestHeaders.getFirst("X-HTTP-Method-Override") ?: exchange.requestMethod
        val path = exchange.requestURI.path
        val query = exchange.requestURI.query.orEmpty().split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
        val body = exchange.requestBody.readBytes()
        requests += "$method $path"
        val failure = (if (method == "GET") null else writeFailures.removeFirstOrNull()) ?: failures.removeFirstOrNull()
        val id = path.substringAfterLast('/')
        when {
            failure != null -> exchange.error(failure.first, failure.second)
            exchange.requestHeaders.getFirst("Authorization") != "Bearer $validToken" -> exchange.error(401, "authError")
            path == "/drive/v3/about" -> exchange.answer("""{"user":{"permissionId":"$account"}}""")
            path == "/drive/v3/files" -> {
                query["spaces"] shouldBe "appDataFolder"
                val from = query["pageToken"]?.toInt() ?: 0
                val page = files.keys.drop(from).take(2).joinToString(",") { json(it) }
                val next = if (from + 2 < files.size) """"nextPageToken":"${from + 2}",""" else ""
                exchange.answer("""{$next"files":[$page]}""")
            }
            method == "GET" -> files[id]?.let { exchange.answer(it.content) } ?: exchange.error(404, "notFound")
            method == "POST" && path == "/upload/drive/v3/files" -> {
                val boundary = exchange.requestHeaders.getFirst("Content-Type").substringAfter("multipart/related; boundary=")
                val parts = String(body, Charsets.ISO_8859_1).split("--$boundary")
                val metadata = TabulaJSON.parse(parts[1].substringAfter("\r\n\r\n").trim().toByteArray())
                metadata["parents"] shouldBe JSONValue.Array(listOf(JSONValue.Text("appDataFolder")))
                val new = "file-${nextID++}"
                files[new] = Entry(metadata["name"]!!.stringValue!!, parts[2].substringAfter("\r\n\r\n").removeSuffix("\r\n").toByteArray(Charsets.ISO_8859_1))
                exchange.answer(json(new))
            }
            method == "PATCH" -> {
                val entry = files[id] ?: return exchange.error(404, "notFound")
                entry.content = body
                exchange.answer(json(id))
            }
            else -> exchange.error(400, "unexpected")
        }
    }

    private fun json(id: String): String {
        val entry = files.getValue(id)
        val checksum = MessageDigest.getInstance("MD5").digest(entry.content).joinToString("") { "%02x".format(it) }
        return """{"id":"$id","name":"${entry.name}","md5Checksum":"$checksum"}"""
    }
    private fun HttpExchange.answer(text: String) = answer(text.toByteArray())
    private fun HttpExchange.answer(bytes: ByteArray, code: Int = 200) {
        sendResponseHeaders(code, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }
    private fun HttpExchange.error(code: Int, reason: String) = answer("""{"error":{"errors":[{"reason":"$reason"}],"code":$code}}""".toByteArray(), code)
}

/** The fake Drive for a debug build on the emulator (`android/tools/fake-drive.sh`). */
fun main() {
    val drive = FakeDrive(8099)
    while (true) { Thread.sleep(500); synchronized(drive) { drive.requests.forEach(::println); drive.requests.clear() } }
}

private class Tokens(var current: String? = "token-1", var next: String? = null) : AccessTokens {
    val refused = ArrayList<String>()
    override fun token() = current
    override fun invalidate(token: String) { refused += token; current = next }
}

/** One phone: its store, ledger and engine. */
private class Device(drive: FakeDrive, database: TabulaDatabase?, node: Long, val ledger: File) : CloudSyncHost {
    val store = Store(database ?: DatabaseMutation.emptyBase, node)
    private var hasData = database != null
    var savesWork = true
    var acceptsMerges = true
    var isOn = true
    val tokens = Tokens(drive.validToken)
    val waits = ArrayList<Long>()
    private val transport = GoogleDriveTransport(tokens, drive.base) { waits += it }
    var engine = CloudSyncEngine(this, transport, ledger)
        private set

    override val database get() = if (hasData) store.database else null
    override val now: Instant get() = store.now
    override fun merge(mutation: DatabaseMutation): Boolean {
        if (acceptsMerges) { store.apply(mutation); hasData = true }
        return acceptsMerges
    }
    override suspend fun flush() = savesWork
    override fun switchOff() { isOn = false }

    fun sync(): CloudSyncStatus = runBlocking { engine.sync(); engine.status.value }
    fun choose(choice: FirstSyncChoice) = runBlocking { engine.choose(choice) }
    fun edit(mutation: DatabaseMutation) { store.now = store.now.plusSeconds(60); store.apply(mutation) }
    fun restart() { engine = CloudSyncEngine(this, transport, ledger) }
}

class CloudSyncTests {
    private val drive = FakeDrive()
    private val folder = Files.createTempDirectory("tabula-cloud").toFile()
    private val sample = SampleScenarios.secondary().database
    private val synced = CloudSyncStatus.Synced(SampleScenarios.referenceNow)
    private var count = 0

    private fun device(database: TabulaDatabase? = null) = Device(drive, database, 0xD0L + count, File(folder, "cloudsync-${count++}.json"))
    private fun room(device: Device) = device.store.database.lessons[0].room
    private fun setRoom(device: Device, room: String) = device.edit(DatabaseMutation.upsert(device.store.database.lessons[0].copy(room = room)))
    private fun reads() = drive.requests.count { it.startsWith("GET /drive/v3/files/") }
    private fun writes() = drive.requests.count { !it.startsWith("GET") }

    @AfterEach fun tearDown() {
        drive.close()
        folder.deleteRecursively()
    }

    @Test fun aSecondPhoneReceivesEverythingAndNothingIsWrittenTwice() {
        val (a, b) = device(sample) to device()
        a.sync() shouldBe synced
        b.sync() shouldBe synced
        b.store.database shouldBe sample.canonicalized()
        writes() shouldBe 1 // b holds nothing the folder lacks
        val before = drive.requests.size
        a.sync()
        b.sync()
        drive.requests.drop(before) shouldBe List(2) { listOf("GET /drive/v3/about", "GET /drive/v3/files") }.flatten()
    }

    @Test fun editsAndDeletesTravelBothWays() {
        val (a, b) = device(sample) to device()
        a.sync(); b.sync()
        setRoom(b, "B-room")
        val deleted = sample.tasks[0].id
        b.edit(DatabaseMutation.delete(deleted))
        b.sync(); a.sync()
        room(a) shouldBe "B-room"
        expect(a.store.database.tasks.first { it.id == deleted }.isDeleted)
        drive.files.size shouldBe 2 // one file per phone
        writes() shouldBe 2 // a took b's change without writing it again
    }

    /** Both phones edit the same lesson before either syncs: different fields survive, the same field takes the newer edit, on both. */
    @Test fun conflictingEditsConverge() {
        val (a, b) = device(sample) to device()
        a.sync(); b.sync()
        a.edit(DatabaseMutation.upsert(a.store.database.lessons[0].copy(room = "old", notes = "from a")))
        b.store.now = b.store.now.plusSeconds(600)
        b.edit(DatabaseMutation.upsert(b.store.database.lessons[0].copy(room = "new", teacher = "from b")))
        a.sync(); b.sync(); a.sync(); b.sync()
        a.store.database shouldBe b.store.database
        a.store.database.lessons[0].let { listOf(it.room, it.notes, it.teacher) } shouldBe listOf("new", "from a", "from b")
    }

    @Test fun firstSyncAsksWhenBothSidesHoldData() {
        val other = SampleScenarios.university()
        fun live(database: TabulaDatabase) = database.timetables.filter { !it.isDeleted }.map { it.id }.toSet()
        for (choice in FirstSyncChoice.entries) {
            drive.files.clear()
            device(sample).sync()
            val b = device(other)
            b.sync() shouldBe CloudSyncStatus.NotSyncedYet
            expect(b.engine.isAwaitingFirstSyncChoice.value)
            b.store.database shouldBe other // nothing merged and nothing written before the answer
            drive.files.size shouldBe 1
            b.sync()
            drive.files.size shouldBe 1
            // Killed before the answer: asked again.
            b.restart()
            b.sync()
            expect(b.engine.isAwaitingFirstSyncChoice.value, choice)
            b.choose(choice)
            expect(!b.engine.isAwaitingFirstSyncChoice.value && b.engine.status.value == synced, choice)
            live(b.store.database) shouldBe when (choice) {
                FirstSyncChoice.merge -> live(sample) + live(other)
                FirstSyncChoice.keepThisDevice -> live(other)
                FirstSyncChoice.useCloud -> live(sample)
            }
            val c = device()
            c.sync()
            live(c.store.database) shouldBe live(b.store.database) // every other phone ends on the same data
        }
    }

    @Test fun listsEveryPage() {
        repeat(5) { index -> device(ReminderFixture.database(tasks = listOf(ReminderFixture.homework.copy(id = newID())))).also { if (index == 0) it.sync() else { it.sync(); it.choose(FirstSyncChoice.merge) } } }
        drive.files.size shouldBe 5
        val reader = device()
        val before = drive.requests.size
        reader.sync()
        drive.requests.drop(before).count { it == "GET /drive/v3/files" } shouldBe 3
        reader.store.database.tasks.size shouldBe 5
    }

    @Test fun anExpiredTokenIsReplacedOnceAndARevokedOneNeedsTheUser() {
        val a = device(sample)
        drive.validToken = "token-2"
        a.tokens.next = "token-2"
        a.sync() shouldBe synced
        a.tokens.refused shouldBe listOf("token-1")
        drive.validToken = "token-3"
        a.sync() shouldBe CloudSyncStatus.NoAccount // the new token is refused too
        a.tokens.next = null
        a.tokens.current = null
        a.sync() shouldBe CloudSyncStatus.NoAccount
        a.tokens.current = "token-3"
        a.sync() shouldBe synced
    }

    @Test fun limitsAndServerTroubleAreRetriedThenLeftForTheNextSync() {
        val a = device(sample)
        drive.failures += listOf(429 to "rateLimitExceeded", 403 to "userRateLimitExceeded")
        a.sync() shouldBe synced
        a.waits shouldBe listOf(1_000L, 2_000L)
        setRoom(a, "later")
        drive.writeFailures += List(3) { 503 to "backendError" }
        a.sync() shouldBe synced // still the time of the last good sync
        a.restart()
        a.sync()
        val b = device()
        b.sync()
        room(b) shouldBe "later"
    }

    @Test fun aFullDriveIsReportedAndNothingIsLost() {
        val a = device(sample)
        drive.writeFailures += 403 to "storageQuotaExceeded"
        a.sync() shouldBe CloudSyncStatus.QuotaExceeded
        a.sync() shouldBe synced
        drive.files.size shouldBe 1
    }

    /** One of two files cannot be read: nothing is noted, the next sync reads both. */
    @Test fun aPartialFetchIsRepeated() {
        val a = device(sample)
        a.sync()
        val b = device()
        b.sync()
        setRoom(b, "B-room")
        b.sync()
        val c = device()
        drive.requests.clear()
        drive.failures += List(3) { 500 to "x" }
        c.sync() shouldBe CloudSyncStatus.NotSyncedYet
        drive.files.values.last().let { broken ->
            val good = broken.content
            broken.content = "not gzip".toByteArray()
            c.sync() shouldBe synced // a file that is no Tabula data is skipped …
            room(c) shouldBe sample.lessons[0].room
            broken.content = good
            c.sync()
            room(c) shouldBe "B-room" // … and read once it is good again
        }
    }

    /** Data that is not saved, or was refused, is never acknowledged. */
    @Test fun acknowledgesOnlyWhatIsOnDisk() {
        device(sample).sync()
        val unsaved = device()
        unsaved.savesWork = false
        unsaved.sync() shouldBe CloudSyncStatus.NotSyncedYet
        val b = Device(drive, null, 0xBAD, unsaved.ledger) // killed: the merged data was only in memory
        b.acceptsMerges = false
        b.sync() shouldBe CloudSyncStatus.NotSyncedYet
        b.acceptsMerges = true
        b.restart()
        b.sync() shouldBe synced
        reads() shouldBe 3
        setRoom(b, "unsaved")
        b.savesWork = false
        b.sync()
        writes() shouldBe 1 // an edit that is not on disk is not written to the cloud either
    }

    @Test fun deletedCloudDataSwitchesSyncOffAndKeepsTheLocalData() {
        val a = device(sample)
        a.sync()
        drive.files.clear()
        a.sync() shouldBe CloudSyncStatus.CloudDataDeleted
        expect(!a.isOn && drive.files.isEmpty() && a.store.database == sample)
        a.engine.stopped()
        a.engine.status.value shouldBe CloudSyncStatus.CloudDataDeleted // the notice stays
        a.sync() shouldBe synced // switched on again: everything is written again
        drive.files.size shouldBe 1
    }

    /** A phone restored or cloned from another one: with a copied ledger it would write into the other phone's file. */
    @Test fun aClonedPhoneGetsAFileAndANodeOfItsOwn() {
        val a = device(sample)
        a.sync()
        val clone = File(folder, "clone.json")
        a.ledger.copyTo(clone)
        var owner: String? = null
        var node: ULong? = 0xD0uL
        fun claim(phone: String) = DeviceIdentity.claim(phone, owner, { clone.delete(); node = null }) { owner = it }
        val names = listOf("a", "b").map { File(folder, "device-id-$it") }
        val (phoneA, phoneB) = names.map(DeviceIdentity::device)
        expect(phoneA != phoneB && DeviceIdentity.device(names[0]) == phoneA) // random, and the same at the next start
        owner = phoneA
        claim(phoneA)
        expect(clone.exists() && node != null) // the same phone keeps its identity
        claim(phoneB)
        expect(!clone.exists() && node == null && owner == phoneB)
        val fresh = ClockBootstrap.resume(null, a.store.database, a.now)
        expect(fresh.node != 0xD0uL && fresh.last > a.store.database.latestTimestamp!!)
        val b = Device(drive, a.store.database, fresh.node.toLong(), clone)
        b.sync()
        if (b.engine.isAwaitingFirstSyncChoice.value) b.choose(FirstSyncChoice.merge)
        setRoom(b, "B-room")
        b.sync(); a.sync()
        drive.files.size shouldBe 2
        room(a) shouldBe "B-room"
    }

    @Test fun anotherPhonesMissingFileIsMadeUpFor() {
        val (a, b) = device(sample) to device()
        a.sync(); b.sync()
        setRoom(b, "B-room")
        b.sync()
        drive.files.remove(drive.files.keys.first())

        expect(b.sync() is CloudSyncStatus.Synced)
        val c = device()
        c.sync()
        c.store.database.lessons.size shouldBe sample.lessons.size
        room(c) shouldBe "B-room"
    }

    @Test fun anotherAccountIsAFirstSyncAgain() {
        val a = device(sample)
        a.sync()
        drive.files.clear()
        drive.account = "account-2"
        a.sync() shouldBe synced // not mistaken for deleted data
        drive.files.size shouldBe 1
        expect(a.isOn)
    }

    @Test fun recordsOfANewerVersionAreKeptAndReported() {
        device(sample).sync()
        val file = drive.files.values.single()
        val decoded = CloudSnapshot.decode(file.content)
        file.content = CloudSnapshot.encode(decoded.records.mapIndexed { index, it -> if (index == 1) it.copy(schemaVersion = 99) else it })
        val b = device()
        b.sync() shouldBe CloudSyncStatus.NewerAppVersion
        b.sync() shouldBe CloudSyncStatus.NewerAppVersion
        reads() shouldBe 1 // not read again and again by this version …
        file.content = CloudSnapshot.encode(decoded.records)
        b.restart() // … but by the updated app
        b.sync() shouldBe synced
        b.store.database shouldBe sample.canonicalized()
    }

    @Test fun anItemOverTheSizeLimitStaysOnThisPhoneAndTheRestSyncs() {
        val large = ReminderFixture.homework.copy(notes = "x".repeat(1_000_000))
        val a = device(ReminderFixture.database(tasks = listOf(large, ReminderFixture.weekly)))
        a.sync() shouldBe CloudSyncStatus.ItemsTooLarge
        val b = device()
        b.sync()
        b.store.database.tasks.map { it.id } shouldBe listOf(ReminderFixture.weekly.id)
    }

    @Test fun snapshotsAreBoundedAndVersioned() {
        val records = sample.cloudRecords()
        CloudSnapshot.decode(CloudSnapshot.encode(records)).records shouldBe records
        fun packed(text: String) = java.io.ByteArrayOutputStream().also { out -> java.util.zip.GZIPOutputStream(out).use { it.write(text.toByteArray()) } }.toByteArray()
        expect(CloudSnapshot.decode(packed("""{"format":2}""")).isNewerFormat)
        CloudSnapshot.decode(packed("""{"format":1,"records":[{"type":"future","name":"N","schemaVersion":1,"payload":"{}"}]}""")).unknownNames shouldBe listOf("N")
        expectThrows<DecodingError> { CloudSnapshot.decode(packed("""{"format":1}""")) }
        expectThrows<DecodingError> { CloudSnapshot.decode(packed(" ".repeat(65 * 1024 * 1024))) } // a small file that unpacks to too much
    }
}

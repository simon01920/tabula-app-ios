package sk.simondev.tabula.logic.network

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import sk.simondev.tabula.core.*
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/** SECURITY_REQUIREMENTS S3, S5, S6 for calendar links, against a server on this computer (which the app itself refuses: no https). */
class HttpsFetchTests {
    private val seen = CopyOnWriteArrayList<Map<String, List<String>>>()
    private val threads = Executors.newCachedThreadPool()
    private var answer: (HttpExchange) -> Unit = {}
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = threads
        createContext("/") { exchange -> seen += exchange.requestHeaders.toMap(); exchange.use { runCatching { answer(it) } } }
        start()
    }

    @AfterEach fun stop() { server.stop(0); threads.shutdownNow() }

    private suspend fun get(etag: String? = null, lastModified: String? = null, maxBytes: Int = 1000, total: Duration = 5.seconds) =
        HttpsFetch.get("http://127.0.0.1:${server.address.port}/CANARY", etag, lastModified, maxBytes, allowsThisDevice = true, total = total)

    private fun HttpExchange.send(status: Int, body: String, vararg headers: Pair<String, String>) {
        for ((name, value) in headers) responseHeaders.add(name, value)
        sendResponseHeaders(status, body.length.toLong())
        responseBody.write(body.toByteArray())
    }

    @Test fun sendsTheValidatorsAndReadsOnlyA200() = runBlocking {
        answer = { it.send(200, "feed", "ETag" to "\"v1\"", "Last-Modified" to "Mon, 11 Jan 2027 08:00:00 GMT", "Set-Cookie" to "id=canary") }
        val first = get()
        expect(first.status == 200 && String(first.data) == "feed" && first.etag == "\"v1\"" && first.lastModified == "Mon, 11 Jan 2027 08:00:00 GMT")
        expect("If-none-match" !in seen[0])

        answer = { it.sendResponseHeaders(304, -1) }
        val second = get(first.etag, first.lastModified)
        expect(second.status == 304 && second.data.isEmpty() && second.etag == null)
        seen[1]["If-none-match"] shouldBe listOf("\"v1\"")
        seen[1]["If-modified-since"] shouldBe listOf("Mon, 11 Jan 2027 08:00:00 GMT")
        expect("Cookie" !in seen[1])

        answer = { it.send(404, "gone") }
        expect(get().let { it.status == 404 && it.data.isEmpty() })
        // A validator that could not be sent back is dropped.
        answer = { it.send(200, "feed", "ETag" to "\"" + "x".repeat(2000) + "\"") }
        get().etag shouldBe null
    }

    @Test fun refusesWhatIsTooLarge() {
        answer = { it.send(200, "x".repeat(1001)) }
        assertThrows<HttpsFetch.TooLarge> { runBlocking { get() } }
        // Without a length in the answer.
        answer = { it.sendResponseHeaders(200, 0); it.responseBody.write(ByteArray(5000)) }
        assertThrows<HttpsFetch.TooLarge> { runBlocking { get() } }
        answer = { it.send(200, "x".repeat(1000)) }
        runBlocking { get().data.size shouldBe 1000 }
    }

    @Test fun anEndlessAnswerStopsAtTheLimitAndACancelledOneAtOnce() {
        answer = { it.sendResponseHeaders(200, 0); while (true) { it.responseBody.write(1); it.responseBody.flush(); Thread.sleep(20) } }
        val limited = measureTime { assertThrows<IOException> { runBlocking { get(maxBytes = 1_000_000, total = 400.milliseconds) } } }
        expect(limited < 3.seconds, limited)
        runBlocking {
            val request = async { runCatching { get(maxBytes = 1_000_000) } }
            delay(300)
            val cancelled = measureTime { request.cancelAndJoin() }
            expect(cancelled < 2.seconds, cancelled)
        }
    }

    @Test fun theAppRefusesPlainHttpAndErrorsDoNotNameTheAddress() {
        val error = assertThrows<IOException> { runBlocking { HttpsFetch.get("http://127.0.0.1:${server.address.port}/CANARY", maxBytes = 10) } }
        expect(seen.isEmpty() && "CANARY" !in error.toString())
        answer = { it.send(500, "no") }
        val status = assertThrows<IOException> { runBlocking { HttpsFetch.data("https://127.0.0.1:1/CANARY", 10) } }
        expect("CANARY" !in status.toString())
    }
}

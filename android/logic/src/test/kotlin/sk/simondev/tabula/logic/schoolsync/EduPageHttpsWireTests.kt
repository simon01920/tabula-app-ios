package sk.simondev.tabula.logic.schoolsync

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.logic.network.HttpsFetch
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** SECURITY_REQUIREMENTS S3, S5, S6 for everything that carries a password or cookie, against servers on this computer (the app refuses them: no https). */
class EduPageHttpsWireTests {
    private class Seen(val method: String, val path: String, val headers: Map<String, List<String>>, val body: String)

    private val threads = Executors.newCachedThreadPool()
    private inner class Server {
        val seen = CopyOnWriteArrayList<Seen>()
        var answer: (HttpExchange) -> Unit = {}
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = threads
            createContext("/") { exchange ->
                seen += Seen(exchange.requestMethod, exchange.requestURI.toString(), exchange.requestHeaders.toMap(), String(exchange.requestBody.readBytes()))
                exchange.use { runCatching { answer(it) } }
            }
            start()
        }
        val url = "http://127.0.0.1:${server.address.port}"
        fun stop() = server.stop(0)
    }

    private val school = Server()
    private val other = Server()

    @AfterEach fun stop() { school.stop(); other.stop(); threads.shutdownNow() }

    private fun HttpExchange.send(status: Int, body: String, vararg headers: Pair<String, String>) {
        for ((name, value) in headers) responseHeaders.add(name, value)
        sendResponseHeaders(status, if (body.isEmpty()) -1 else body.length.toLong())
        responseBody.write(body.toByteArray())
    }

    private val login = EduPageWireRequest("", "POST", mapOf("Cookie" to "PHPSESSID=CANARY-session", "X-Requested-With" to "XMLHttpRequest"), "h=CANARY-password".toByteArray())
    private suspend fun send(path: String = "/a?b=1", request: EduPageWireRequest = EduPageWireRequest(""), maxBytes: Int = 1000, total: Duration = 30.seconds, url: String = school.url) =
        EduPageHttpsWire(allowsThisDevice = true, total).send(EduPageWireRequest(url + path, request.method, request.headers, request.body), maxBytes)
    private fun failure(body: suspend () -> Unit): Throwable? = runBlocking { runCatching { body() }.exceptionOrNull() }

    @Test fun sendsExactlyWhatItIsGiven() = runBlocking<Unit> {
        school.answer = { it.send(200, "ok", "Set-Cookie" to "PHPSESSID=CANARY-new; path=/; secure; HttpOnly", "Set-Cookie" to "lang=sk") }
        val answer = send("/login/mauth", login)
        expect(answer.status == 200 && String(answer.body) == "ok" && answer.location == null)
        answer.cookies.mapValues { it.value.value } shouldBe mapOf("PHPSESSID" to "CANARY-new", "lang" to "sk")
        school.seen.single().let {
            expect(it.method == "POST" && it.path == "/login/mauth" && it.body == "h=CANARY-password")
            expect(it.headers["Cookie"] == listOf("PHPSESSID=CANARY-session") && it.headers["User-agent"] == listOf("Tabula") && it.headers["X-requested-with"] == listOf("XMLHttpRequest"))
        }
        // No cookie store: the next request carries none, whoever sends it.
        send()
        HttpsFetch.get(school.url + "/x", maxBytes = 10, allowsThisDevice = true)
        expect(school.seen.drop(1).all { "Cookie" !in it.headers && it.method == "GET" && it.body.isEmpty() })
    }

    /** The redirect itself is the answer; neither the other server nor another page of the same one is asked. */
    @Test fun followsNoRedirect() = runBlocking<Unit> {
        for (status in listOf(301, 302, 303, 307, 308)) for (target in listOf(other.url + "/steal", "/elsewhere", "https://evil.example/")) {
            school.seen.clear()
            school.answer = { it.send(status, "", "Location" to target) }
            val answer = send("/login/mauth", login)
            expect(answer.status == status && answer.location == target && answer.body.isEmpty())
            school.seen.size shouldBe 1
        }
        expect(other.seen.isEmpty())
    }

    /** A cookie for another host is dropped; damaged ones break nothing. */
    @Test fun cookiesForOtherHostsAreDropped() = runBlocking<Unit> {
        school.answer = {
            it.send(200, "ok", "Set-Cookie" to "a=1; domain=evil.example", "Set-Cookie" to "b=2; domain=127.0.0.1", "Set-Cookie" to "=;;", "Set-Cookie" to "", "Set-Cookie" to "c=3; domain=.1")
        }
        send().cookies.mapValues { it.value.value } shouldBe mapOf("b" to "2", "c" to "3")
    }

    @Test fun refusesWhatIsTooLarge() {
        school.answer = { it.send(200, "x".repeat(1001)) }
        expect(failure { send() } is HttpsFetch.TooLarge)
        school.answer = { it.sendResponseHeaders(200, 0); it.responseBody.write(ByteArray(5000)) }   // without a length in the answer
        expect(failure { send() } is HttpsFetch.TooLarge)
        school.answer = { it.send(200, "x".repeat(1000)) }
        runBlocking { send().body.size shouldBe 1000 }
        school.answer = { it.send(500, "x".repeat(5000)) }   // an error page is not read
        runBlocking { send().let { expect(it.status == 500 && it.body.isEmpty()) } }
    }

    /** An answer that never ends stops at the limit, a cancelled one with its caller (each test would hang otherwise). */
    @Test fun anEndlessAnswerStops() {
        val running = CompletableDeferred<Unit>()
        school.answer = { it.sendResponseHeaders(200, 0); while (true) { it.responseBody.write(1); it.responseBody.flush(); running.complete(Unit); Thread.sleep(20) } }
        expect(failure { send(total = 500.milliseconds, maxBytes = 1_000_000) } is IOException)
        runBlocking {
            val request = async { runCatching { send(maxBytes = 1_000_000) } }
            running.await()
            request.cancelAndJoin()
        }
    }

    @Test fun theAppRefusesPlainHttpAndErrorsNameNothing() {
        val request = EduPageWireRequest(school.url + "/CANARY", "POST", mapOf("Cookie" to "CANARY"), "CANARY".toByteArray())
        val refused = failure { EduPageHttpsWire().send(request, 10) }
        expect(refused is IOException && school.seen.isEmpty())
        val offline = failure { EduPageHttpsWire().send(EduPageWireRequest("https://127.0.0.1:1/x?CANARY", "POST", request.headers, request.body), 10) }
        expect(offline is IOException && "CANARY" !in "$refused $offline ${EduPageSecret("CANARY")}")
    }

    /** One wrong password is one request, also when the school's server hangs up. */
    @Test fun aLoginIsNeverSentTwiceByTheSystem() {
        school.answer = { throw IllegalStateException() }   // closes the connection without an answer
        expect(failure { send("/login/mauth", login) } is IOException)
        school.seen.size shouldBe 1
    }
}

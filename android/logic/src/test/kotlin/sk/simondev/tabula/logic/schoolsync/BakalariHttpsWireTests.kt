package sk.simondev.tabula.logic.schoolsync

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import sk.simondev.tabula.core.bakalari.BakalariError
import sk.simondev.tabula.core.bakalari.BakalariRequest
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.logic.network.HttpsFetch
import sk.simondev.tabula.logic.network.TabulaConnection
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** SCHOOL_SYNC_BAKALARI §5a on the wire itself, against servers on this computer that stand in for the school. No school is asked. */
class BakalariHttpsWireTests {
    private class Seen(val method: String, val path: String, val headers: Map<String, List<String>>)

    private val seen = CopyOnWriteArrayList<Seen>()
    private var answer: (HttpExchange) -> Unit = { it.send(200, "ok") }
    private val threads = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).also(::start)
    private val public = listOf(byteArrayOf(93, 127, 1, 1))
    private val request = BakalariRequest.classList(bakalariSchool)

    private fun start(server: HttpServer) {
        server.executor = threads
        server.createContext("/") { exchange ->
            seen += Seen(exchange.requestMethod, exchange.requestURI.toString(), exchange.requestHeaders.toMap())
            exchange.use { runCatching { answer(it) } }
        }
        server.start()
    }

    @AfterEach fun stop() { server.stop(0); threads.shutdownNow() }

    private fun HttpExchange.send(status: Int, body: String, vararg headers: Pair<String, String>) {
        for ((name, value) in headers) responseHeaders.add(name, value)
        sendResponseHeaders(status, if (body.isEmpty()) -1 else body.length.toLong())
        responseBody.write(body.toByteArray())
    }

    private fun wire(
        total: Duration = 30.seconds, limit: Duration = 5.seconds, url: String = "http://127.0.0.1:${server.address.port}", resolve: (String) -> List<ByteArray> = { public },
    ) = BakalariHttpsWire(total, limit, url, resolve)
    private fun failure(wire: BakalariWire, request: BakalariRequest = this.request): Throwable? = runBlocking { runCatching { wire.send(request) }.exceptionOrNull() }

    @Test fun sendsExactlyTheRequestAndKeepsNothing() = runBlocking<Unit> {
        answer = { it.send(200, "ok", "Set-Cookie" to "a=1", "Cache-Control" to "max-age=600", "ETag" to "x") }
        val hosts = ArrayList<String>()
        repeat(2) { String(wire { host -> hosts += host; public }.send(request).body) shouldBe "ok" }
        hosts shouldBe List(2) { bakalariSchool.host }
        seen.size shouldBe 2
        for (one in seen) {
            expect(one.method == "GET" && one.path == "/Timetable/Public")
            // Nothing but the request's own headers, our fixed name and what the HTTP client needs.
            one.headers.keys.map { it.lowercase() }.toSet() - setOf("host", "connection", "cache-control", "pragma") shouldBe setOf("accept", "accept-language", "user-agent")
            one.headers["User-agent"] shouldBe listOf("Tabula")
            one.headers["Cache-control"] shouldBe listOf("no-cache")
        }
    }

    @Test fun followsNoRedirect() = runBlocking<Unit> {
        for (status in listOf(301, 302, 303, 307, 308)) for (target in listOf("/elsewhere", "https://evil.example/")) {
            seen.clear()
            answer = { it.send(status, "", "Location" to target) }
            val got = wire().send(request)
            expect(got.status == status && got.location == target && got.body.isEmpty() && seen.size == 1)
        }
    }

    @Test fun receivingStopsAtTheLimit() = runBlocking<Unit> {
        val limit = BakalariRequest.towns.maxBytes
        fun sends(count: Int) { answer = { it.sendResponseHeaders(200, 0); it.responseBody.write(ByteArray(count)) } }   // without a length in the answer
        sends(limit)
        wire().send(BakalariRequest.towns).body.size shouldBe limit
        sends(limit + 1)
        expect(failure(wire(), BakalariRequest.towns) is HttpsFetch.TooLarge)
        answer = { it.sendResponseHeaders(200, limit + 1L) }   // refused by its length, nothing is read
        expect(failure(wire(), BakalariRequest.towns) is HttpsFetch.TooLarge)
        answer = { it.send(404, "x".repeat(5000)) }   // an error page is not read
        wire().send(request).let { expect(it.status == 404 && it.body.isEmpty()) }
    }

    /** One local address among the found ones, no address, an error or no answer in time: nothing is sent. */
    @Test fun aLookupThatIsNotPublicSendsNothing() {
        expect(failure(wire { public + byteArrayOf(10, 0, 0, 1) }) is BakalariLocalAddress)
        for (resolve in listOf<(String) -> List<ByteArray>>({ emptyList() }, { throw UnknownHostException("CANARY") }, { throw SecurityException("CANARY") })) {
            failure(wire(resolve = resolve)).let { expect(it is IOException && it !is BakalariLocalAddress && "CANARY" !in "$it") }
        }
        val never = CountDownLatch(1)
        expect(failure(wire(limit = 50.milliseconds) { never.await(); public }) is IOException)
        never.countDown()
        expect(seen.isEmpty())
    }

    /** Cancel ends the wait at once, in the lookup and in an answer that never ends; the time limit ends that too (each would hang otherwise). */
    @Test fun cancelAndTheTimeLimitStopEverything() = runBlocking<Unit> {
        val never = CountDownLatch(1)
        val looksUp = CompletableDeferred<Unit>()
        val lookup = async { runCatching { wire(limit = 1000.seconds) { looksUp.complete(Unit); never.await(); public }.send(request) } }
        looksUp.await()
        lookup.cancelAndJoin()
        never.countDown()
        expect(seen.isEmpty())
        val running = CompletableDeferred<Unit>()
        answer = { it.sendResponseHeaders(200, 0); while (true) { it.responseBody.write(1); it.responseBody.flush(); running.complete(Unit); Thread.sleep(20) } }
        expect(failure(wire(total = 500.milliseconds)) is IOException)
        running.await()
        val reading = async { runCatching { wire().send(request) } }
        while (seen.size < 2) kotlinx.coroutines.delay(5)
        reading.cancelAndJoin()
    }

    /** Only a certificate makes "not trusted"; a handshake that is reset or times out is an ordinary failure. */
    @Test fun onlyTheCertificateIsNotTrusted() {
        fun handshake(cause: Throwable?) = SSLHandshakeException("x").apply { if (cause != null) initCause(cause) }
        for (error in listOf(handshake(CertificateExpiredException()), handshake(IOException(CertificateException())), SSLPeerUnverifiedException("x")))
            expect(TabulaConnection.isNotTrusted(error), error)
        for (error in listOf(handshake(null), handshake(SocketException("reset")), handshake(EOFException()), SSLException("x"), SocketTimeoutException()))
            expect(!TabulaConnection.isNotTrusted(error), error)
        // A server that hangs up in the handshake.
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { socket ->
            threads.execute { runCatching { while (true) socket.accept().use { it.getInputStream().read(ByteArray(10)) } } }
            val wire = wire(url = "https://127.0.0.1:${socket.localPort}")
            runBlocking { runCatching { BakalariClient.send(request, wire) }.exceptionOrNull() } shouldBe BakalariError.Unreachable
        }
    }

    /** The system's own certificate check: a certificate it does not know is refused before the request goes out. */
    @Test fun anUntrustedCertificateIsRefused(@TempDir folder: File) {
        val store = File(folder, "test.p12")
        val keytool = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "test", "-keyalg", "RSA", "-dname", "CN=127.0.0.1", "-ext", "SAN=ip:127.0.0.1",
            "-storetype", "PKCS12", "-storepass", "testtest", "-keystore", store.path,
        ).redirectErrorStream(true).start()
        keytool.inputStream.readBytes()
        keytool.waitFor() shouldBe 0
        val keys = KeyStore.getInstance("PKCS12").apply { store.inputStream().use { load(it, "testtest".toCharArray()) } }
        val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, "testtest".toCharArray()) }
        val tls = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        tls.httpsConfigurator = HttpsConfigurator(SSLContext.getInstance("TLS").apply { init(factory.keyManagers, null, null) })
        start(tls)
        val wire = wire(url = "https://127.0.0.1:${tls.address.port}")
        expect(failure(wire) is TabulaConnection.NotTrusted && seen.isEmpty())
        runBlocking { runCatching { BakalariClient.send(request, wire) }.exceptionOrNull() } shouldBe BakalariError.Certificate
        tls.stop(0)
    }
}

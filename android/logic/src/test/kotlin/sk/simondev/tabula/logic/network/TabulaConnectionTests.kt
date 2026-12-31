package sk.simondev.tabula.logic.network

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import sk.simondev.tabula.core.*
import java.io.IOException
import java.net.InetSocketAddress

class TabulaConnectionTests {
    @Test fun refusesEverythingButHttps() {
        for (url in listOf("http://openholidaysapi.org/", "http://127.0.0.1:8099/", "ftp://example.org/", "file:///data/x", "webcal://example.org/a.ics"))
            assertThrows<IOException>(url) { TabulaConnection.open(url, 1) }
        for (url in listOf("http://127.0.0.1.example.org/", "http://127.0.0.1@example.org/", "http://localhost/"))
            assertThrows<IOException>(url) { TabulaConnection.open(url, 1, allowsThisDevice = true) }
        TabulaConnection.open("https://openholidaysapi.org/", 1) // connects only when asked for the answer
    }

    @Test fun sendsNoCookiesAndNoDeviceDetails() {
        val seen = ArrayList<Map<String, List<String>>>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") {
                seen += it.requestHeaders.toMap()
                it.responseHeaders.add("Set-Cookie", "id=canary; Path=/")
                it.sendResponseHeaders(200, -1)
                it.close()
            }
            start()
        }
        try {
            repeat(2) { TabulaConnection.open("http://127.0.0.1:${server.address.port}/", 5, allowsThisDevice = true).responseCode shouldBe 200 }
        } finally {
            server.stop(0)
        }
        seen.size shouldBe 2
        for (headers in seen) {
            headers["User-agent"] shouldBe listOf("Tabula")
            expect("Cookie" !in headers)
        }
    }
}

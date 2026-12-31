package sk.simondev.tabula.logic.network

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** The only place that opens a network connection; the build's privacy check refuses any other. */
object TabulaConnection {
    /**
     * An https connection without cache and device details. No cookies: they need a `CookieHandler`, and nothing installs one.
     * Redirects stay on https, because `HttpURLConnection` never follows one to another protocol.
     * [allowsThisDevice]: also plain http to 127.0.0.1, for the fake Drive of the tests and of debug builds (release builds refuse clear text).
     */
    fun open(url: String, connectSeconds: Int, readSeconds: Int = connectSeconds, allowsThisDevice: Boolean = false): HttpURLConnection {
        val address = URL(url)
        if (address.protocol != "https" && !(allowsThisDevice && address.protocol == "http" && address.host == "127.0.0.1")) throw IOException("not https")
        return (address.openConnection() as HttpURLConnection).apply {
            connectTimeout = connectSeconds * 1000
            readTimeout = readSeconds * 1000
            useCaches = false
            setRequestProperty("User-Agent", "Tabula") // the system's names the device
        }
    }
}

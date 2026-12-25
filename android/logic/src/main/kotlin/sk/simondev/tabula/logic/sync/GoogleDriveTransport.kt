package sk.simondev.tabula.logic.sync

import sk.simondev.tabula.core.support.*
import java.io.IOException
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

/** Access tokens for the scope `drive.appdata`. Both functions block; [token] throws an `IOException` when offline. */
interface AccessTokens {
    /** Null when the user has to sign in or grant access first. */
    fun token(): String?
    /** [token] was refused (expired or revoked): do not hand it out again. */
    fun invalidate(token: String)
}

/**
 * The app-data folder of the user's Google Drive (REST v3): hidden, readable only by this app, deleted when the user removes the app's data.
 * Docs: developers.google.com/workspace/drive/api/guides/appdata, /manage-uploads, /handle-errors, /user-info.
 */
class GoogleDriveTransport(
    private val tokens: AccessTokens, private val base: String = "https://www.googleapis.com", private val sleep: (Long) -> Unit = Thread::sleep,
) : CloudSyncTransport {
    override fun account(): String = json("GET", "/drive/v3/about?fields=user(permissionId)") { it.need("user") { user -> user.need("permissionId", Decode.string) } }

    override fun list(): List<CloudFile> {
        val files = ArrayList<CloudFile>()
        var page: String? = null
        do {
            val next = page?.let { "&pageToken=${encoded(it)}" }.orEmpty()
            page = json("GET", "/drive/v3/files?spaces=appDataFolder&pageSize=100&fields=nextPageToken,files($fileFields)$next") {
                files += it.opt("files", Decode.list(::file)).orEmpty()
                it.opt("nextPageToken", Decode.string)
            }
        } while (page != null)
        return files
    }

    override fun read(id: String): ByteArray = request("GET", "/drive/v3/files/${encoded(id)}?alt=media")

    // shortcut: single-request uploads are for up to 5 MB (years of gzipped data); above that use a resumable upload
    override fun create(name: String, content: ByteArray): CloudFile {
        val boundary = "tabula-${UUID.randomUUID()}"
        val metadata = TabulaJSON.encodeToString(jsonObject("name" to name, "parents" to listOf("appDataFolder")))
        val head = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$metadata\r\n--$boundary\r\nContent-Type: $contentType\r\n\r\n"
        val body = head.toByteArray() + content + "\r\n--$boundary--\r\n".toByteArray()
        return json("POST", "/upload/drive/v3/files?uploadType=multipart&fields=$fileFields", "multipart/related; boundary=$boundary", body, ::file)
    }

    override fun update(id: String, content: ByteArray): CloudFile =
        json("PATCH", "/upload/drive/v3/files/${encoded(id)}?uploadType=media&fields=$fileFields", contentType, content, ::file)

    private fun file(json: JSONValue) =
        CloudFile(json.need("id", Decode.string), json.need("name", Decode.string), json.need("md5Checksum", Decode.string))

    private fun <T> json(method: String, path: String, type: String? = null, body: ByteArray? = null, read: (JSONValue) -> T): T {
        val answer = request(method, path, type, body)
        return try {
            read(TabulaJSON.parse(answer))
        } catch (error: DecodingError) {
            throw CloudTransportError.Unavailable("unexpected answer: ${error.message}")
        }
    }

    /** One call with a fresh token when the old one was refused, and up to three attempts (1 s, 2 s) when offline, limited or broken. */
    private fun request(method: String, path: String, type: String? = null, body: ByteArray? = null): ByteArray {
        var refused = false
        var attempt = 1
        while (true) {
            val problem = try {
                val token = tokens.token() ?: throw CloudTransportError.NotAuthorized()
                val (code, answer) = send(method, path, token, type, body)
                if (code in 200..299) return answer
                val reason = reason(answer)
                when {
                    code == 401 -> {
                        tokens.invalidate(token)
                        if (refused) throw CloudTransportError.NotAuthorized()
                        refused = true
                        continue
                    }
                    code == 404 -> throw CloudTransportError.NotFound()
                    code == 403 && reason == "storageQuotaExceeded" -> throw CloudTransportError.QuotaExceeded()
                    code == 403 && reason != null && "ateLimitExceeded" !in reason -> throw CloudTransportError.NotAuthorized()
                    code == 403 || code == 429 || code >= 500 -> "HTTP $code $reason"
                    else -> throw CloudTransportError.Unavailable("HTTP $code $reason")
                }
            } catch (error: IOException) {
                error.toString()
            }
            if (attempt == 3) throw CloudTransportError.Unavailable(problem)
            sleep(attempt * 1_000L)
            attempt += 1
        }
    }

    private fun send(method: String, path: String, token: String, type: String?, body: ByteArray?): Pair<Int, ByteArray> {
        val connection = URL(base + path).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 60_000
            try {
                connection.requestMethod = method
            } catch (_: ProtocolException) {   // desktop Java (tests) knows no PATCH, Android does
                connection.requestMethod = "POST"
                connection.setRequestProperty("X-HTTP-Method-Override", method)
            }
            connection.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.setRequestProperty("Content-Type", type)
                connection.outputStream.use { it.write(body) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            return code to (stream?.use { readLimited(it, maxAnswerBytes) ?: throw CloudTransportError.Unavailable("answer too large") } ?: ByteArray(0))
        } finally {
            connection.disconnect()
        }
    }

    private fun reason(answer: ByteArray): String? = try {
        TabulaJSON.parse(answer)["error"]?.get("errors")?.let { (it as? JSONValue.Array)?.items?.firstOrNull() }?.get("reason")?.stringValue
    } catch (_: DecodingError) {
        null
    }

    private companion object {
        const val fileFields = "id,name,md5Checksum"
        const val contentType = "application/gzip"
        const val maxAnswerBytes = 64 * 1024 * 1024
        fun encoded(text: String): String = URLEncoder.encode(text, "UTF-8")
    }
}

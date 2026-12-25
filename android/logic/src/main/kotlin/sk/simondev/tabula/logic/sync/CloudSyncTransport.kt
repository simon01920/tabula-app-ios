package sk.simondev.tabula.logic.sync

import sk.simondev.tabula.core.model.EntityType
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.CloudRecord
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** One file in the private cloud folder. [version] changes with every new content. */
data class CloudFile(val id: String, val name: String, val version: String)

/** Why a call failed. */
sealed class CloudTransportError(message: String) : Exception(message) {
    /** No account, or access was not granted (any more): the user has to act. */
    class NotAuthorized : CloudTransportError("not authorized")
    class NotFound : CloudTransportError("not found")
    class QuotaExceeded : CloudTransportError("storage full")
    /** Offline, server trouble, rate limits: the next sync tries again. */
    class Unavailable(detail: String) : CloudTransportError(detail)
}

/** The user's private cloud folder. All functions block; failures are [CloudTransportError]s. */
interface CloudSyncTransport {
    /** A stable ID of the signed-in account. */
    fun account(): String
    /** Every file of the folder (all pages). */
    fun list(): List<CloudFile>
    fun read(id: String): ByteArray
    fun create(name: String, content: ByteArray): CloudFile
    fun update(id: String, content: ByteArray): CloudFile
}

/** Reads [input] to its end; null when it holds more than [limit] bytes. */
internal fun readLimited(input: InputStream, limit: Int): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) return out.toByteArray()
        if (out.size() + count > limit) return null
        out.write(buffer, 0, count)
    }
}

/**
 * The content of a device's file: gzipped JSON with every record of that device's database, each payload as its canonical text. Read as
 * untrusted input: bounded, and anything unexpected throws a `DecodingError` or `IOException`; `CloudRecordBatch` checks the records.
 */
object CloudSnapshot {
    const val format = 1
    private const val maxBytes = 64 * 1024 * 1024

    /** [unknownNames]: records of types this build does not know (a newer app version). */
    class Decoded(val records: List<CloudRecord>, val unknownNames: List<String>, val isNewerFormat: Boolean)

    fun encode(records: List<CloudRecord>): ByteArray {
        val json = jsonObject(
            "format" to format,
            "records" to records.map {
                jsonObject("type" to it.type.name, "name" to it.name, "schemaVersion" to it.schemaVersion, "payload" to String(it.payload.bytes))
            },
        )
        return ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(TabulaJSON.encode(json)) } }.toByteArray()
    }

    fun decode(content: ByteArray): Decoded {
        val data = GZIPInputStream(content.inputStream()).use { readLimited(it, maxBytes) } ?: throw DecodingError("snapshot too large")
        val json = TabulaJSON.parse(data)
        if (json.need("format", Decode.int) > format) return Decoded(emptyList(), emptyList(), isNewerFormat = true)
        val unknown = ArrayList<String>()
        val records = json.need("records", Decode.list { it }).mapNotNull { record ->
            val name = record.need("name", Decode.string)
            val type = record.need("type", Decode.string).let { raw -> EntityType.entries.firstOrNull { it.name == raw } }
            if (type == null) { unknown += name; return@mapNotNull null }
            CloudRecord(type, name, Data(record.need("payload", Decode.string).toByteArray()), record.need("schemaVersion", Decode.int))
        }
        return Decoded(records, unknown, isNewerFormat = false)
    }
}

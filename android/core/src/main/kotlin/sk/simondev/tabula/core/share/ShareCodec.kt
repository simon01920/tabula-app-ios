package sk.simondev.tabula.core.share

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import sk.simondev.tabula.core.support.DecodingError
import sk.simondev.tabula.core.support.TabulaJSON

/** How a share travels: inside the link or QR code itself, or behind a code from the server. */
enum class ShareRoute { inline, shortCode }

data class ShareEnvelope(val text: String, val jsonByteCount: Int, val compressedByteCount: Int, val route: ShareRoute)

object ShareCodec {
    const val envelopeVersion = 1

    // Encode

    fun canonicalJSON(payload: SharePayloadV1): ByteArray {
        payload.validate()
        val data = TabulaJSON.encode(payload)
        if (data.size > ShareLimits.maxJSONBytes) throw ShareError.DecompressedTooLarge
        return data
    }

    fun encode(payload: SharePayloadV1): ShareEnvelope {
        val json = canonicalJSON(payload)
        val compressed = ShareDeflate.compress(json)
        val text = "$envelopeVersion." + Base64URL.encode(compressed)
        if (text.length > ShareLimits.maxEnvelopeBytes) throw ShareError.EnvelopeTooLarge(text.length)
        return ShareEnvelope(
            text, json.size, compressed.size,
            if (compressed.size <= ShareLimits.inlineCompressedBytes) ShareRoute.inline else ShareRoute.shortCode,
        )
    }

    // Decode

    fun decode(envelope: String): SharePayloadV1 = decode(envelope.toByteArray())

    fun decode(utf8: ByteArray): SharePayloadV1 {
        if (utf8.isEmpty()) throw ShareError.MalformedEnvelope
        if (utf8.size > ShareLimits.maxEnvelopeBytes) throw ShareError.EnvelopeTooLarge(utf8.size)
        val dot = utf8.indexOf('.'.code.toByte())
        if (dot < 0) throw ShareError.MalformedEnvelope
        val version = envelopeVersion(utf8.copyOf(dot))
        if (version > envelopeVersion) throw ShareError.NewerVersion(version)
        if (version < envelopeVersion) throw ShareError.UnsupportedVersion
        if (dot + 1 == utf8.size) throw ShareError.MalformedEnvelope
        val compressed = Base64URL.decode(utf8.copyOfRange(dot + 1, utf8.size)) ?: throw ShareError.InvalidBase64
        return decodeJSON(ShareDeflate.decompress(compressed, maxOutput = ShareLimits.maxJSONBytes))
    }

    /** 1–3 ASCII digits without a leading zero. */
    fun envelopeVersion(prefix: ByteArray): Int {
        if (prefix.size !in 1..3 || prefix.any { it !in '0'.code..'9'.code } || (prefix.size > 1 && prefix[0].toInt() == '0'.code)) {
            throw ShareError.UnsupportedVersion
        }
        return prefix.fold(0) { value, digit -> value * 10 + (digit - '0'.code) }
    }

    /** Every guard runs before the parser: size, UTF-8, depth. */
    fun decodeJSON(json: ByteArray): SharePayloadV1 {
        if (json.size > ShareLimits.maxJSONBytes) throw ShareError.DecompressedTooLarge
        if (!isValidUTF8(json)) throw ShareError.InvalidUTF8
        if (nestingDepth(json, ShareLimits.maxJSONDepth) > ShareLimits.maxJSONDepth) throw ShareError.MalformedPayload("")
        val tree = try {
            TabulaJSON.parse(json)
        } catch (_: DecodingError) {
            throw ShareError.MalformedPayload("")
        }
        return readPayload(tree).also { it.validate() }
    }

    // Guards

    fun isValidUTF8(bytes: ByteArray): Boolean = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes))
        true
    } catch (_: CharacterCodingException) {
        false
    }

    fun nestingDepth(bytes: ByteArray, limit: Int): Int = TabulaJSON.nestingDepth(bytes, limit)
}

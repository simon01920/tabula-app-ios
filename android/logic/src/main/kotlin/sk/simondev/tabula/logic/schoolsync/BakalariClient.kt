package sk.simondev.tabula.logic.schoolsync

import sk.simondev.tabula.core.bakalari.BakalariError
import sk.simondev.tabula.core.bakalari.BakalariRequest
import sk.simondev.tabula.logic.network.HttpsFetch
import sk.simondev.tabula.logic.network.TabulaConnection
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException

// The Bakaláři transport rules (docs/specs/SCHOOL_SYNC_BAKALARI.md §4, §5a). The wire only sends one `BakalariRequest` as a GET (it cannot be given a
// free address) without cookies or cache, follows no redirect and stops receiving at `maxBytes`. Everything else is decided in `BakalariClient`:
// - a request goes out only when its school (or the finder) owns its address, asked again right before each one (S2);
// - a redirect is followed only when the core's `outcome` says so, through `BakalariRequest.following`, at most twice (S3);
// - a refused certificate is `Certificate`, a name that resolves to a local address `InvalidAddress`, a timeout `Unreachable`;
// - one request at a time: callers await each one, and the sync runs one operation at a time.
// Nothing here logs; errors carry no data.

/** What the wire got back. The body only of a 2xx answer; printing shows neither it nor the address. */
class BakalariAnswer(val status: Int, val location: String? = null, val body: ByteArray = ByteArray(0)) {
    override fun toString(): String = "BakalariAnswer($status, ${body.size} bytes)"
}

/**
 * Sends exactly the GET of [BakalariRequest] and receives at most its `maxBytes`. Throws [BakalariLocalAddress], [HttpsFetch.TooLarge],
 * [TabulaConnection.NotTrusted], or another [IOException] for every other failure.
 */
fun interface BakalariWire {
    suspend fun send(request: BakalariRequest): BakalariAnswer
}

/** The school's name resolves to a private, loopback or link-local address: nothing was sent (spec §5a). */
class BakalariLocalAddress : IOException("local address")

object BakalariClient {
    /** Sends [request], follows what it may follow, and returns the body. Throws [BakalariError]. */
    suspend fun send(request: BakalariRequest, wire: BakalariWire): ByteArray {
        var current = request
        for (hop in 0..2) {
            if (!current.isOwned) throw BakalariError.InvalidAddress
            if (!isReadAlike(current)) throw BakalariError.Unreadable
            val answer = try {
                wire.send(current)
            } catch (_: HttpsFetch.TooLarge) {
                throw BakalariError.TooLarge
            } catch (_: TabulaConnection.NotTrusted) {
                throw BakalariError.Certificate
            } catch (_: BakalariLocalAddress) {
                throw BakalariError.InvalidAddress
            } catch (_: IOException) {
                throw BakalariError.Unreachable
            }
            if (answer.body.size > current.maxBytes) throw BakalariError.TooLarge
            when (val outcome = current.outcome(answer.status, answer.location)) {
                BakalariRequest.Outcome.Answer -> return answer.body
                is BakalariRequest.Outcome.Failure -> throw outcome.error
                is BakalariRequest.Outcome.Redirect -> current = (if (hop < 2) current.following(outcome) else null) ?: throw BakalariError.Unreadable
            }
        }
        throw BakalariError.Unreadable
    }

    /** Java's stricter parser, and the one the connection uses, see the same https host as the core did, so the connection goes where `owns` looked. */
    internal fun isReadAlike(request: BakalariRequest): Boolean = try {
        URI(request.url).run {
            scheme.equals("https", ignoreCase = true) && host.equals(request.host, ignoreCase = true) && rawUserInfo == null && (port == -1 || port in 1..65535)
        } && TabulaConnection.host(request.url).equals(request.host, ignoreCase = true)
    } catch (_: URISyntaxException) {
        false
    }

    /** The wire may send only when the host's lookup found addresses and every one is public. A failed, timed-out or empty lookup sends nothing. */
    fun mayConnect(resolved: List<ByteArray>?): Boolean = !resolved.isNullOrEmpty() && resolved.all(::isPublicAddress)

    /**
     * False for an address the phone must never talk to for a school: unspecified, loopback, private, carrier-grade NAT, link-local, multicast,
     * protocol (192.0.0.0/24) or reserved IPv4 (not 198.18.0.0/15: proxy and VPN apps answer with made-up addresses there); IPv6 loopback, link-local, site-local, unique-local and multicast; IPv4
     * inside IPv6 (mapped, compatible, NAT64 `64:ff9b::/96`) by the IPv4 rule; and NAT64 for local use (`64:ff9b:1::/48`, where the place of the IPv4 address
     * is the network's choice) always. [address]: 4 or 16 bytes in network order.
     */
    fun isPublicAddress(address: ByteArray): Boolean {
        val bytes = address.map { it.toInt() and 0xFF }
        if (bytes.size != 4 && bytes.size != 16) return false
        val (a, b) = bytes
        if (bytes.size == 4) {
            return !(a == 0 || a == 10 || a == 127 || a >= 224 || a == 169 && b == 254 || a == 172 && b in 16..31 || a == 192 && b == 168 || a == 100 && b in 64..127 ||
                a == 192 && b == 0 && bytes[2] == 0)
        }
        val prefix = bytes.take(12)
        val holdsIPv4 = prefix.take(10).all { it == 0 } && (prefix[10] == 0xFF && prefix[11] == 0xFF || prefix[10] == 0 && prefix[11] == 0) ||   // also :: and ::1
            prefix == listOf(0, 0x64, 0xFF, 0x9B, 0, 0, 0, 0, 0, 0, 0, 0)
        if (holdsIPv4) return isPublicAddress(address.copyOfRange(12, 16))
        if (bytes.take(6) == listOf(0, 0x64, 0xFF, 0x9B, 0, 1)) return false
        return !(a == 0xFF || a and 0xFE == 0xFC || a == 0xFE && b and 0x80 == 0x80)   // fe80::/10 and fec0::/10
    }
}

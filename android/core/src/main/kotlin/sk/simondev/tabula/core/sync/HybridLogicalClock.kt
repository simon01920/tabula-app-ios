package sk.simondev.tabula.core.sync

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import java.time.Instant
import kotlin.random.Random

/**
 * A hybrid logical clock (Kulkarni et al., 2014) producing [HLCTimestamp]s for one node (install).
 *
 * - Timestamps are **strictly increasing**, even when the wall clock jumps backwards.
 * - [receive] folds in a timestamp seen from another node, so every later local event sorts after it.
 * - If the counter would exceed `UInt.MAX_VALUE`, the physical part advances by one millisecond.
 * - The node breaks ties between nodes deterministically. Persist it per install and resume [last] from the database
 *   (`TabulaDatabase.latestTimestamp`) so a restarted app never issues a timestamp twice.
 * - A remote timestamp far in the future is accepted: ordering stays correct, only the physical part stops tracking real time
 *   until the wall clock catches up.
 *
 * Mutable and not thread-safe: use it from one thread; [copy] gives an independent clock.
 */
class HybridLogicalClock(
    /** Identifier of this node; written into every timestamp it issues. */
    val node: ULong,
    last: HLCTimestamp = HLCTimestamp.zero,
) : TimestampClock, JSONEncodable {
    /** The latest timestamp issued or observed (zero for a fresh clock). */
    var last: HLCTimestamp = last
        private set

    fun copy() = HybridLogicalClock(node, last)

    /** Strictly greater than every timestamp this clock issued or observed before. */
    override fun tick(now: Instant): HLCTimestamp {
        val wall = wallMillis(now)
        last = if (wall > last.physicalMillis) HLCTimestamp(wall, 0u, node) else successor(last.physicalMillis, last.logical)
        return last
    }

    /** Folds in [remote]; the result is strictly greater than it and every timestamp issued or observed before. */
    fun receive(remote: HLCTimestamp, now: Instant): HLCTimestamp {
        val wall = wallMillis(now)
        val newest = maxOf(last, remote)
        last = if (wall > newest.physicalMillis) HLCTimestamp(wall, 0u, node) else successor(newest.physicalMillis, newest.logical)
        return last
    }

    /**
     * The next timestamp after ([physical], [logical]). At the very end of the representable range (only reachable by receiving a
     * hostile timestamp) it saturates; the clock then stops advancing.
     */
    private fun successor(physical: Long, logical: UInt): HLCTimestamp = when {
        logical < UInt.MAX_VALUE -> HLCTimestamp(physical, logical + 1u, node)
        physical < HLCTimestamp.maxPhysicalMillis -> HLCTimestamp(physical + 1, 0u, node)
        else -> HLCTimestamp(physical, logical, node)
    }

    override fun equals(other: Any?): Boolean = other is HybridLogicalClock && node == other.node && last == other.last
    override fun hashCode(): Int = node.hashCode() * 31 + last.hashCode()
    override fun toString(): String = "HybridLogicalClock($last)"
    override fun toJSON() = jsonObject("node" to node.toString(), "last" to last)

    companion object : JSONDecodable<HybridLogicalClock> {
        /** A clock with a random, non-zero node. */
        fun withRandomNode(random: Random = Random.Default, last: HLCTimestamp = HLCTimestamp.zero): HybridLogicalClock {
            var node = 0L
            while (node == 0L) node = random.nextLong()
            return HybridLogicalClock(node.toULong(), last)
        }

        /** How far [timestamp] is ahead of the wall clock, in milliseconds (negative when behind). */
        fun driftMillis(of: HLCTimestamp, now: Instant): Long = of.physicalMillis - wallMillis(now)

        /** Milliseconds since 1970, clamped to the encodable range. */
        internal fun wallMillis(date: Instant): Long =
            if (date.epochSecond >= HLCTimestamp.maxPhysicalMillis / 1000) HLCTimestamp.maxPhysicalMillis
            else TabulaJSON.milliseconds(date).coerceAtLeast(0)

        // The node is a string: it does not fit a JSON integer.
        override fun fromJSON(json: JSONValue) = HybridLogicalClock(
            json.need("node", Decode.string).toULongOrNull() ?: throw DecodingError("Invalid clock node"),
            json.need("last", HLCTimestamp),
        )
    }
}

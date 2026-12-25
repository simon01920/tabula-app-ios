package sk.simondev.tabula.core.reminders

import java.util.UUID

/** FNV-1a: the same on every device, platform and run. Reminder IDs depend on it, so it must never change. */
object StableHash {
    const val offsetBasis: ULong = 0xCBF2_9CE4_8422_2325uL
    const val prime: ULong = 0x0000_0100_0000_01B3uL

    fun fnv1a64(string: String): ULong =
        string.toByteArray().fold(offsetBasis) { hash, byte -> (hash xor (byte.toULong() and 0xFFuL)) * prime }

    fun hex(value: ULong): String = value.toString(16).padStart(16, '0')

    /** A version 8 UUID from two hashes of [string]. */
    fun uuid(string: String): UUID {
        val high = fnv1a64(string).toLong()
        val low = fnv1a64(string + "\u001Fuuid").toLong()
        return UUID(high and 0xF000L.inv() or 0x8000L, low and (0b11L shl 62).inv() or (0b10L shl 62))
    }
}

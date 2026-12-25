package sk.simondev.tabula.core.sync

import java.security.MessageDigest

/** SHA-256 for checksums (integrity only, nothing security-sensitive). */
object TabulaSHA256 {
    fun digest(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    /** The digest as 64 lowercase hex digits. */
    fun hexDigest(data: ByteArray): String = digest(data).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
}

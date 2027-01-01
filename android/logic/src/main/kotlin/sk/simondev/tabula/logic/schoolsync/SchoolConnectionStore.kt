package sk.simondev.tabula.logic.schoolsync

import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import sk.simondev.tabula.core.support.JSONDecodable
import sk.simondev.tabula.core.support.JSONEncodable
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.core.sync.DiskFileSystem
import sk.simondev.tabula.core.sync.RepositoryFileSystem

/** The AES-256 key of one connection's secrets. In the app it is in the Android Keystore and cannot be read out. */
interface SecretKeys {
    /** Null when there is none. */
    fun key(): SecretKey?
    fun create(): SecretKey
    fun delete()
    /** [error], from [key] or from using it, says that the key is gone for good; any other error passes. */
    fun isLost(error: Exception): Boolean = false
}

/** A key that lives as long as the process: seed runs and tests. */
class MemoryKeys : SecretKeys {
    private var key: SecretKey? = null
    override fun key() = key
    override fun create(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }
    override fun delete() { key = null }
}

/**
 * Where a school connection lives on this phone (CALENDAR_LINKS §6, SECURITY_REQUIREMENTS S9, S13): `connection.json` without any secret, and each
 * secret (a link; later a password or session) in a file of its own, AES-256-GCM. [directory] is in `noBackupFilesDir`, which Android never
 * copies. Every write is atomic; blocking. Nothing here prints or logs a value.
 */
class SchoolConnectionStore<C : JSONEncodable>(
    private val directory: File, private val decoder: JSONDecodable<C>, private val keys: SecretKeys, private val files: RepositoryFileSystem = DiskFileSystem(),
) {
    sealed interface Loaded<out C> {
        /** No connection, or a damaged file: nothing could be refreshed or removed with it, so its secrets need not stay. */
        data object None : Loaded<Nothing>
        class Connection<C>(val connection: C) : Loaded<C>
        /** The file cannot be read now: change nothing. */
        data object Unreadable : Loaded<Nothing>
    }

    private val connectionFile = File(directory, "connection.json")
    private fun secretFile(name: String) = File(directory, "$name.secret")

    fun load(): Loaded<C> {
        val data = try {
            files.contents(connectionFile) ?: return Loaded.None
        } catch (_: IOException) {
            return Loaded.Unreadable
        }
        return try {
            Loaded.Connection(TabulaJSON.decode(decoder, data))
        } catch (_: Exception) {
            Loaded.None
        }
    }

    /** Throws [IOException]. */
    fun save(connection: C) = write(TabulaJSON.encode(connection), connectionFile)

    /** Stores [value] as the secret [name], replacing an older one; false when it could not be kept. */
    fun saveSecret(value: String, name: String): Boolean = try {
        val cipher = Cipher.getInstance(transformation)
        try {
            cipher.init(Cipher.ENCRYPT_MODE, keys.key() ?: keys.create())
        } catch (error: GeneralSecurityException) {
            if (!keys.isLost(error) && error !is UnrecoverableKeyException) throw error
            // The phone lost the key, or cannot read it back (what it locked is lost too): a new one.
            keys.delete()
            cipher.init(Cipher.ENCRYPT_MODE, keys.create())
        }
        cipher.updateAAD(associated(name))
        write(cipher.iv + cipher.doFinal(value.toByteArray()), secretFile(name))
        true
    } catch (_: IOException) {
        false
    } catch (_: GeneralSecurityException) {
        false
    } catch (_: ProviderException) {
        false
    }

    /** Null when there is none or this phone can no longer open it; [IOException] when it cannot be read right now. */
    fun secret(name: String): String? {
        val sealed = files.contents(secretFile(name)) ?: return null
        if (sealed.size < ivBytes) return null
        try {
            val key = keys.key() ?: return null
            val cipher = Cipher.getInstance(transformation)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, ivBytes))
            cipher.updateAAD(associated(name))
            return String(cipher.doFinal(sealed, ivBytes, sealed.size - ivBytes))
        } catch (_: AEADBadTagException) {
            return null
        } catch (error: GeneralSecurityException) {
            if (keys.isLost(error)) return null
            throw IOException("key store")
        } catch (_: ProviderException) {
            throw IOException("key store")
        }
    }

    fun deleteSecret(name: String) { secretFile(name).delete() }

    /** Deletes every secret and the key that opens them; the connection stays. */
    fun deleteSecrets() {
        for (file in directory.listFiles().orEmpty()) if (file != connectionFile) file.delete()
        try {
            keys.delete()
        } catch (_: IOException) {
        } catch (_: GeneralSecurityException) {
        } catch (_: ProviderException) {
        }
    }

    /** Deletes everything. The connection goes first: killed in between, the next start finds none and deletes the secrets. */
    fun forget() {
        if (!directory.exists()) return   // the usual start: nothing to ask the key store for
        connectionFile.delete()
        deleteSecrets()
        directory.delete()
    }

    private fun write(data: ByteArray, to: File) {
        files.createDirectory(directory)
        val new = File(directory, to.name + ".new")
        try {
            files.write(data, new)
            files.replaceItem(to, new)
        } catch (error: IOException) {
            new.delete()
            throw error
        }
    }

    /** A secret opens only as what it was saved as. */
    private fun associated(name: String) = "${directory.name}/$name".toByteArray()

    private companion object {
        const val transformation = "AES/GCM/NoPadding"
        const val ivBytes = 12
    }
}

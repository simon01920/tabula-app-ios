package sk.simondev.tabula.core.sync

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/** The file operations [FileRepository] needs: a seam so tests can simulate crashes between steps. */
interface RepositoryFileSystem {
    /** The file's contents, or null when it does not exist. */
    fun contents(of: File): ByteArray?
    /** Creates or truncates the file, writes [data] and flushes it to storage (`fsync`). */
    fun write(data: ByteArray, to: File)
    /** Atomically renames [withItemAt] onto [at] (same directory), then makes the rename durable (best effort). */
    fun replaceItem(at: File, withItemAt: File)
    /** Deletes the file; no error when it does not exist. */
    fun removeItem(at: File)
    fun fileExists(at: File): Boolean
    /** Creates the directory (and intermediate directories) if needed. */
    fun createDirectory(at: File)
    /**
     * Makes [to] refer to the same file as [at]: a hard link, or a durable copy where links are unsupported. The repository never
     * modifies a file in place, so a link is as good as a copy for the backup.
     */
    fun linkItem(at: File, to: File) = copyItem(at, to)
    /** Copies durably; no-op when [at] does not exist. */
    fun copyItem(at: File, to: File) {
        contents(at)?.let { write(it, to) }
    }
}

/** The production file system. Failures are [IOException]s. */
class DiskFileSystem : RepositoryFileSystem {
    override fun contents(of: File): ByteArray? = if (of.exists()) of.readBytes() else null

    override fun write(data: ByteArray, to: File) = FileOutputStream(to).use {
        it.write(data)
        it.fd.sync()
    }

    override fun replaceItem(at: File, withItemAt: File) {
        Files.move(withItemAt.toPath(), at.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        // The rename only becomes durable once the directory entry is on storage: without this, a power loss right after a
        // "successful" save could bring back the previous file.
        syncDirectory(at)
    }

    override fun removeItem(at: File) {
        Files.deleteIfExists(at.toPath())
    }

    override fun fileExists(at: File): Boolean = at.exists()

    override fun createDirectory(at: File) {
        Files.createDirectories(at.toPath())
    }

    override fun linkItem(at: File, to: File) {
        removeItem(to)
        try {
            Files.createLink(to.toPath(), at.toPath())
        } catch (_: Exception) { // Android forbids hard links to apps on most devices.
            copyItem(at, to)
        }
    }

    companion object {
        /** `fsync`s the directory containing [file]. False (never throws) where the system does not allow it. */
        internal fun syncDirectory(containing: File): Boolean = try {
            FileChannel.open(containing.absoluteFile.parentFile!!.toPath(), StandardOpenOption.READ).use { it.force(true) }
            true
        } catch (_: IOException) {
            false
        }
    }
}

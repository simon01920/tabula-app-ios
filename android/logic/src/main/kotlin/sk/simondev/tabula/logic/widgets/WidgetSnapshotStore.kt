package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.core.support.DecodingError
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.core.sync.DiskFileSystem
import java.io.File
import java.io.IOException

/**
 * Where the widget snapshot lives and how it is (de)serialised: `<files dir>/Widgets/widget-snapshot.json`, apart from the store.
 *
 * Writes are atomic (a temporary file, then a rename), so a reader never sees half a file. Reads never throw: a missing, unreadable, corrupt or
 * newer-version file is null, which the widget shows as "Open Tabula" (never stale or invented data).
 */
object WidgetSnapshotStore {
    /** Refuse files larger than this (a valid snapshot is far smaller; protects the watch's memory). */
    const val maxFileBytes = 512 * 1024

    fun file(container: File): File = File(container, "Widgets/widget-snapshot.json")

    /** The encoded snapshot (stable key order, so unchanged content gives identical bytes). */
    fun encode(snapshot: WidgetSnapshot): ByteArray = TabulaJSON.encode(snapshot)

    /** The snapshot in [data], or null when it is not a snapshot this version can read. */
    fun decode(data: ByteArray): WidgetSnapshot? = try {
        if (data.size > maxFileBytes) null
        else TabulaJSON.decode(WidgetSnapshot, data).takeIf { it.version in 1..WidgetSnapshot.currentVersion }
    } catch (_: DecodingError) {
        null
    }

    /** Writes [data] atomically to the snapshot file in [container], creating the folder. */
    @Throws(IOException::class)
    fun write(data: ByteArray, container: File) {
        val target = file(container)
        val disk = DiskFileSystem()
        disk.createDirectory(target.parentFile!!)
        val temporary = File(target.path + ".tmp")
        disk.write(data, temporary)
        disk.replaceItem(target, temporary)
    }

    /** Reads the snapshot from [container], or null. */
    fun read(container: File): WidgetSnapshot? = try {
        file(container).takeIf { it.length() <= maxFileBytes }?.readBytes()?.let(::decode)
    } catch (_: IOException) {
        null
    }
}

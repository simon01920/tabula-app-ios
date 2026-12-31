package sk.simondev.tabula.logic.state

import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * What makes this phone one of several in sync: the node of its clock and the ledger that says which cloud file is its own. Two phones with
 * the same identity would issue equal timestamps for different edits and overwrite each other's file.
 */
object DeviceIdentity {
    /**
     * A random name for this installation, kept in [file] (in `noBackupFilesDir`: a new phone makes its own). It says nothing about the
     * phone and is never sent. When it cannot be stored (disk full), the next start makes a new identity, which is safe.
     */
    fun device(file: File): String {
        try {
            val stored = file.readText()
            if (stored.isNotEmpty()) return stored
        } catch (_: IOException) { // the first start
        }
        val new = UUID.randomUUID().toString()
        try {
            file.writeText(new)
        } catch (_: IOException) {
        }
        return new
    }

    /**
     * Keeps the identity when it was made on this [device] ([owner] is the device noted with it), else runs [forget] and notes this device.
     * Backups leave the identity out; this also catches tools that copy the preferences all the same. A kill in between only repeats it.
     */
    fun claim(device: String, owner: String?, forget: () -> Unit, note: (String) -> Unit) {
        if (owner == device) return
        forget()
        note(device)
    }
}

package sk.simondev.tabula.logic.state

/**
 * What makes this phone one of several in sync: the node of its clock and the ledger that says which cloud file is its own. Two phones with
 * the same identity would issue equal timestamps for different edits and overwrite each other's file.
 */
object DeviceIdentity {
    /**
     * Keeps the identity when it was made on this [device] ([owner] is the device noted with it), else runs [forget] and notes this device.
     * Backups leave the identity out; this also catches tools that clone a whole phone. A kill in between only repeats it.
     */
    fun claim(device: String, owner: String?, forget: () -> Unit, note: (String) -> Unit) {
        if (owner == device) return
        forget()
        note(device)
    }
}

package sk.simondev.tabula.core

/** The iOS App Group resolution. Android has no App Groups; kept so shared fixtures and texts can name the group. */
object AppGroup {
    const val canonicalIdentifier = "group.sk.simondev.tabula"
    const val xtoolPrefix = "XTL-"

    /** `XTL-<ID>.<rest>` with a non-empty ID gives `group.XTL-<ID>.sk.simondev.tabula`; anything else the canonical group. */
    fun identifier(forBundleIdentifier: String?): String {
        val dot = forBundleIdentifier?.indexOf('.') ?: -1
        if (forBundleIdentifier == null || !forBundleIdentifier.startsWith(xtoolPrefix) || dot <= xtoolPrefix.length) {
            return canonicalIdentifier
        }
        return "group.${forBundleIdentifier.substring(0, dot)}.${canonicalIdentifier.removePrefix("group.")}"
    }

    fun isXtoolSigned(bundleIdentifier: String?): Boolean = bundleIdentifier?.startsWith(xtoolPrefix) ?: false
}

package sk.simondev.tabula.logic

/**
 * Read-only view over the launch arguments, for the screen router (screenshots, manual QA). Form: `-<Name> <value>`; the app builds them
 * from string extras: `adb shell am start -n … --es TabulaScreen debug`.
 */
data class LaunchArguments(val arguments: List<String>) {
    /**
     * The value after the last `-<name>` flag (the last occurrence wins). Null if the flag is absent, is the final argument, or is
     * followed by another `-flag`.
     */
    fun value(name: String): String? {
        val flag = "-$name"
        var result: String? = null
        var index = 0
        while (index < arguments.size) {
            if (arguments[index] == flag) {
                result = arguments.getOrNull(index + 1)?.takeIf { !it.startsWith("-") }
                if (result != null) index += 1
            }
            index += 1
        }
        return result
    }

    companion object {
        /** `-TabulaScreen <route id>` selects the first screen. */
        const val screenKey = "TabulaScreen"
    }
}

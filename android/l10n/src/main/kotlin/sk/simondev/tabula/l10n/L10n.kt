package sk.simondev.tabula.l10n

import android.content.Context

/** The text for an iOS catalog [key]; `null` for unknown keys, so callers can fall back like the iOS renderer does. */
fun Context.catalogText(key: String, vararg args: Any): String? {
    val id = L10nTable.ids[key] ?: return null
    val counted = L10nTable.plurals[key]
    return when {
        counted != null -> resources.getQuantityString(id, (args[counted] as Number).toInt(), *args)
        args.isEmpty() -> getString(id)
        else -> getString(id, *args)
    }
}

/** [catalogText], showing the key itself when it is missing (visible in screenshots, like iOS). */
fun Context.l10n(key: String, vararg args: Any): String = catalogText(key, *args) ?: key

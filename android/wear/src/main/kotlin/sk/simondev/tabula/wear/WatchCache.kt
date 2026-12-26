package sk.simondev.tabula.wear

import android.content.Context
import sk.simondev.tabula.l10n.catalogText
import sk.simondev.tabula.logic.formatting.CatalogArgument
import sk.simondev.tabula.logic.formatting.CatalogLookup
import sk.simondev.tabula.logic.widgets.WatchSnapshotTransfer
import sk.simondev.tabula.logic.widgets.WidgetSnapshot
import sk.simondev.tabula.logic.widgets.WidgetSnapshotStore
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * The watch's offline snapshot cache: the data layer receiver writes it, the screen and the complications read it. Same path and format as the
 * phone widgets ([WidgetSnapshotStore]: atomic writes, reads never throw).
 */
object WatchCache {
    /** The cached snapshot, or null (none yet, unreadable or newer format). */
    fun read(directory: File): WidgetSnapshot? = WidgetSnapshotStore.read(directory)

    /** Stores [data] when it is a snapshot this version reads; false when it is not, or equals the cached file (nothing to redraw). */
    @Synchronized
    @Throws(IOException::class)
    fun store(data: ByteArray?, directory: File): Boolean {
        val bytes = WatchSnapshotTransfer.accepted(data) ?: return false
        val file = WidgetSnapshotStore.file(directory)
        if (file.isFile && file.readBytes().contentEquals(bytes)) return false
        WidgetSnapshotStore.write(bytes, directory)
        return true
    }

    /** Of the data items of several phones, the one built last; unreadable ones never win. */
    fun newest(items: List<ByteArray?>): ByteArray? =
        items.filterNotNull().mapNotNull { data -> WidgetSnapshotStore.decode(data)?.let { it.generatedAt to data } }.maxByOrNull { it.first }?.second

    /** The catalog language of the phone app's UI, as a tag our resources have (Serbian is Latin only); null: the watch's own. */
    fun language(snapshot: WidgetSnapshot?): String? = snapshot?.languageCode?.let { if (it == "sr") "sr-Latn" else it }

    /** The watch's [context] in [language]. */
    fun localized(context: Context, language: String?): Context = if (language == null) context else context.createConfigurationContext(
        android.content.res.Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) },
    )

    /** Catalog texts in the phone app's UI language. */
    fun lookup(context: Context, language: String?): CatalogLookup {
        val strings = localized(context, language)
        return CatalogLookup { key, arguments ->
            strings.catalogText(key, *arguments.map { if (it is CatalogArgument.Integer) it.value else (it as CatalogArgument.Text).value }.toTypedArray<Any>())
        }
    }
}

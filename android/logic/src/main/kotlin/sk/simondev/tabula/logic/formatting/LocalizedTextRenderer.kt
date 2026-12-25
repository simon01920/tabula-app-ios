package sk.simondev.tabula.logic.formatting

import sk.simondev.tabula.core.support.LocalizedArgument
import sk.simondev.tabula.core.support.LocalizedText

/** One formatted argument for a catalog text. */
sealed interface CatalogArgument {
    /** A number; plural variations select on it. */
    data class Integer(val value: Long) : CatalogArgument
    data class Text(val value: String) : CatalogArgument
}

/** The text of a catalog key with its arguments filled in and its plural form chosen; null for an unknown key. */
fun interface CatalogLookup {
    fun text(key: String, arguments: List<CatalogArgument>): String?
}

/**
 * Renders core's [LocalizedText] (catalog key + typed arguments) into a user-facing string. Core never contains user-facing text; this
 * is the one place where its keys meet the catalog. Dates and times honour locale and 12/24 h, nested texts are rendered recursively,
 * user text is inserted verbatim. Nothing is concatenated: the whole sentence comes from one catalog text.
 */
class LocalizedTextRenderer(
    /** Formatter used for date and time arguments. */
    val formatter: TimetableFormatter,
    private val lookup: CatalogLookup,
) {
    /** The catalog text for [key] without arguments; the key itself when it is missing. */
    fun string(key: String): String = format(key, emptyList())

    /** The rendered text. */
    fun string(text: LocalizedText): String = format(text.key, text.args.map(::argument))

    /** Fills already-formatted [arguments] into the text of [key] (for UI-owned keys with arguments). */
    fun format(key: String, arguments: List<CatalogArgument>): String = lookup.text(key, arguments) ?: key

    /** The same with plain values: `format("tasks.due.inDays", 3)`. Whole numbers select the plural form, everything else is text. */
    fun format(key: String, vararg arguments: Any): String = format(
        key,
        arguments.map {
            when (it) {
                is CatalogArgument -> it
                is Int -> CatalogArgument.Integer(it.toLong())
                is Long -> CatalogArgument.Integer(it)
                else -> CatalogArgument.Text(it as String)
            }
        },
    )

    /** Joins complete phrases with the language's separator (", " or "、"), e.g. for one TalkBack sentence. */
    fun joined(phrases: List<String>): String = phrases.joinToString(string("a11y.separator"))

    /** True when the catalog has no text for [key]. */
    fun isMissing(key: String): Boolean = lookup.text(key, emptyList()) == null

    private fun argument(value: LocalizedArgument): CatalogArgument = when (value) {
        is LocalizedArgument.Text -> CatalogArgument.Text(value.value)
        is LocalizedArgument.Integer -> CatalogArgument.Integer(value.value.toLong())
        is LocalizedArgument.Date -> CatalogArgument.Text(formatter.date(value.value))
        is LocalizedArgument.Time -> CatalogArgument.Text(formatter.time(value.value))
        is LocalizedArgument.Localized -> CatalogArgument.Text(string(value.value))
    }
}

/** Fills iOS catalog texts (`%@`, `%lld`) without a platform formatter; used by tests and tools. */
object CatalogFormat {
    private val specifier = Regex("%(?:%|(?:([0-9]+)\\$)?(?:lld|ld|@|d))")

    /**
     * Replaces `%@`, `%lld`, `%ld`, `%d` and their positional forms (`%2$@`) with [arguments]; `%%` → `%`. A missing argument becomes
     * `?` (never crashes on a bad translation).
     */
    fun substitute(pattern: String, arguments: List<CatalogArgument>): String {
        var sequential = 0
        return specifier.replace(pattern) { match ->
            if (match.value == "%%") return@replace "%"
            val index = match.groups[1]?.let { it.value.toIntOrNull()?.minus(1) ?: -1 } ?: sequential++
            when (val argument = arguments.getOrNull(index)) {
                is CatalogArgument.Integer -> argument.value.toString()
                is CatalogArgument.Text -> argument.value
                null -> "?"
            }
        }
    }
}

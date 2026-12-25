package sk.simondev.tabula.logic

import sk.simondev.tabula.core.RepositoryFile
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.HourCycle
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.logic.formatting.*
import sk.simondev.tabula.logic.samples.SampleScenarios
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/** The English texts of the iOS catalog (the `other` form of plurals). */
object EnglishCatalog {
    private operator fun JSONValue?.get(key: String) = (this as? JSONValue.Object)?.members?.get(key)

    val values: Map<String, String> by lazy {
        val strings = TabulaJSON.parse(RepositoryFile.file("Resources/Localizable.xcstrings").readBytes())["strings"] as JSONValue.Object
        strings.members.mapNotNull { (key, entry) ->
            val english = entry["localizations"]["en"]
            val unit = english["stringUnit"] ?: english["variations"]["plural"]["other"]["stringUnit"]
            (unit["value"] as? JSONValue.Text)?.let { key to it.value }
        }.toMap()
    }

    val lookup = CatalogLookup { key, arguments -> values[key]?.let { CatalogFormat.substitute(it, arguments) } }

    fun missing(keys: List<String>): List<String> = keys.filter { it !in values }

    fun formatter(
        language: String = "en-GB", hourCycle: HourCycle = HourCycle.h24, zone: ZoneId = SampleScenarios.timeZone,
    ) = TimetableFormatter(Locale.forLanguageTag(language), hourCycle, zone, IcuTextFormats)

    fun renderer(language: String = "en-GB", hourCycle: HourCycle = HourCycle.h24) = LocalizedTextRenderer(formatter(language, hourCycle), lookup)
}

/** A random ID (Swift `Lesson.ID(UUID())`). */
fun <E> newID(): EntityID<E> = EntityID(UUID.randomUUID())

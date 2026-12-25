package sk.simondev.tabula.logic

import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.RepositoryFile
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.logic.formatting.*
import sk.simondev.tabula.logic.samples.*
import sk.simondev.tabula.logic.state.DatabaseMutation
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/** English values of the iOS catalog (plural variations: "other" only, like the Swift tests), so expected texts equal the Swift ones. */
object EnglishCatalog {
    private fun JSONValue?.field(name: String): JSONValue? = this?.get(name)
    private fun JSONValue?.text(): String? = field("stringUnit").field("value")?.stringValue

    val values: Map<String, String> by lazy {
        val strings = TabulaJSON.parse(RepositoryFile.file("Resources/Localizable.xcstrings").readBytes()).field("strings") as JSONValue.Object
        strings.members.mapNotNull { (key, value) ->
            val english = value.field("localizations").field("en")
            (english.text() ?: english.field("variations").field("plural").field("other").text())?.let { key to it }
        }.toMap()
    }

    /** Keys that exist only on Android (`android/l10n/overrides`). */
    val overrides: Set<String> by lazy {
        RepositoryFile.file("android/l10n/overrides").walk().filter { it.name == "en.json" }
            .flatMap { (TabulaJSON.parse(it.readBytes()) as JSONValue.Object).members.keys }.toSet()
    }

    val lookup = CatalogLookup { key, arguments -> values[key]?.let { CatalogFormat.substitute(it, arguments) } }
    fun missing(keys: Collection<String>): List<String> = keys.filter { it !in values && it !in overrides }
}

val enGB: Locale = Locale.forLanguageTag("en-GB")

fun renderer(
    locale: Locale = enGB, hourCycle: HourCycle = HourCycle.h24, zone: ZoneId = SampleScenarios.timeZone,
) = LocalizedTextRenderer(TimetableFormatter(locale, hourCycle, zone, IcuTextFormats), EnglishCatalog.lookup)

fun <T> newID(): EntityID<T> = EntityID(UUID.randomUUID())

/** The sample week's context: Bratislava, Monday first. */
val sampleContext = CalendarContext(SampleScenarios.timeZone, Weekday.monday)
fun instant(day: LocalDate, clock: String): Instant = sampleContext.date(day, time(clock))
fun resolver(database: TabulaDatabase, context: CalendarContext = sampleContext): ScheduleResolver =
    ScheduleResolver.of(database, database.timetables[0].id, context)!!

/** Applies mutations one after the other with one clock (Swift `mutation.apply(to:clock:now:)`). */
class Store(var database: TabulaDatabase, node: Long = 0xA11, var now: Instant = SampleScenarios.referenceNow) {
    var clock = HybridLogicalClock(node.toULong()).also { it.receive(database.latestTimestamp, now) }

    fun apply(mutation: DatabaseMutation): TabulaDatabase {
        val applied = mutation.apply(database, clock, now)
        clock = applied.clock
        database = applied.database
        return database
    }
}

/** Runs [body] with a new directory that is deleted afterwards. */
fun <T> withTempDirectory(body: (File) -> T): T {
    val directory = Files.createTempDirectory("tabula-logic").toFile()
    try {
        return body(directory)
    } finally {
        directory.deleteRecursively()
    }
}

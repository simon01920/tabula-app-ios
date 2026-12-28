package sk.simondev.tabula.environment

import android.annotation.SuppressLint
import android.app.LocaleManager
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import android.provider.Settings
import android.text.format.DateFormat
import android.util.Log
import androidx.core.content.edit
import sk.simondev.tabula.BuildConfig
import sk.simondev.tabula.core.entitlements.AllAccessEntitlements
import sk.simondev.tabula.core.entitlements.EntitlementsProvider
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.core.sync.FileRepository
import sk.simondev.tabula.core.sync.HybridLogicalClock
import sk.simondev.tabula.core.sync.InMemoryRepository
import sk.simondev.tabula.l10n.L10nTable
import sk.simondev.tabula.l10n.catalogText
import sk.simondev.tabula.logic.attachments.AttachmentStore
import sk.simondev.tabula.logic.attachments.FileAttachmentStore
import sk.simondev.tabula.logic.formatting.CatalogArgument
import sk.simondev.tabula.logic.formatting.CatalogLookup
import sk.simondev.tabula.logic.launch.ClockOverride
import sk.simondev.tabula.logic.launch.LaunchOptions
import sk.simondev.tabula.logic.launch.SeedKind
import sk.simondev.tabula.logic.samples.SampleScenarios
import sk.simondev.tabula.logic.samples.ScenarioLocalization
import sk.simondev.tabula.logic.state.ClockStore
import sk.simondev.tabula.logic.state.DeviceIdentity
import sk.simondev.tabula.logic.state.InMemoryClockStore
import sk.simondev.tabula.logic.state.PersistenceController
import sk.simondev.tabula.sync.CloudSyncController
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** The current instant. [isFixed]: the clock is frozen (screenshots), so views pause live countdowns at [now]. */
class NowProvider(val isFixed: Boolean, val now: () -> Instant) {
    companion object {
        val live = NowProvider(false) { Instant.now() }
        fun fixed(date: Instant) = NowProvider(true) { date }
    }
}

/** Everything the app depends on, injected once. */
class AppEnvironment(
    /** The application context in the app's language. */
    private val localizedContext: () -> Context,
    val persistence: PersistenceController,
    val clockStore: ClockStore,
    val nowProvider: NowProvider,
    /** Device time zone (read again whenever the calendar context is rebuilt). */
    val deviceTimeZone: () -> ZoneId,
    /** Language of the app, region and regional preferences of the device; the 24-hour switch is its `hc` keyword. */
    val locale: () -> Locale,
    val entitlements: EntitlementsProvider,
    /** The sample data shown, null for the real store. Seed runs must never reach the system (notifications, widgets) or the user's files. */
    val seed: SeedKind?,
    val launchOptions: LaunchOptions,
    /** The store's folder: `tabula.json`, attachments, backups. A throwaway folder for seed runs. */
    val storeDirectory: File,
    /** Device-local state next to the store (iOS: the App Group's UserDefaults). Emptied at the start of a seed run. */
    val preferences: SharedPreferences,
    /** Delay between the last change and the save (coalesces bursts of edits). */
    val saveDebounce: Duration,
) {
    /** Attachment files, next to the database. */
    val attachments: AttachmentStore = FileAttachmentStore(FileAttachmentStore.root(storeDirectory))

    /** Catalog texts for `LocalizedTextRenderer`. */
    val catalogLookup = CatalogLookup { key, arguments ->
        val values = arguments.map { if (it is CatalogArgument.Integer) it.value else (it as CatalogArgument.Text).value }
        // A plural text asked for without its number (an "is there a text?" check) still needs one.
        val counted = L10nTable.plurals[key]
        localizedContext().catalogText(key, *(if (counted != null && values.isEmpty()) List<Any>(counted + 1) { 0L } else values).toTypedArray<Any>())
    }

    companion object {
        fun live(context: Context, options: LaunchOptions = LaunchOptions()): AppEnvironment {
            val preferences = context.getSharedPreferences("tabula", Context.MODE_PRIVATE)
            val directory = File(context.filesDir, "Tabula")
            claimIdentity(context)
            return AppEnvironment(
                { context }, PersistenceController(FileRepository(directory)), PreferencesClockStore(context.devicePreferences), NowProvider.live,
                { ZoneId.systemDefault() }, { deviceLocale(context) }, AllAccessEntitlements, null, options, directory, preferences, 400.milliseconds,
            )
        }

        /** Before the clock and the ledger are read. `ANDROID_ID` (per device and signing key) stays in this phone's private storage. */
        @SuppressLint("HardwareIds")
        private fun claimIdentity(context: Context) {
            val device = context.devicePreferences
            DeviceIdentity.claim(
                Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID).orEmpty(), device.getString(ownerKey, null),
                forget = {
                    CloudSyncController.ledger(context).delete()
                    device.edit(commit = true) { remove(PreferencesClockStore.key) }
                },
                note = { device.edit(commit = true) { putString(ownerKey, it) } },
            )
        }

        private const val ownerKey = "tabula.identity.device"

        /** Sample data in memory (debug builds). [language]: null follows the app's language. */
        fun seed(context: Context, seed: SeedKind, options: LaunchOptions, language: String?): AppEnvironment {
            val scenario = SampleScenarios.make(seed)
            val zone = options.timeZone ?: scenario.timeZone
            val now = when (val clock = options.clock) {
                ClockOverride.Live -> NowProvider.live
                is ClockOverride.Fixed -> NowProvider.fixed(clock.date)
                null -> NowProvider.fixed(scenario.referenceNow)
            }
            val forced = language?.let { tag ->
                context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocales(LocaleList(Locale.forLanguageTag(tag))) })
            }
            val locale = { if (language != null) Locale.forLanguageTag(language) else deviceLocale(context) }
            // The English store preview seeds keep their own texts.
            val database = if (seed == SeedKind.preview || seed == SeedKind.previewBlank) scenario.database
                else scenario.database?.let { ScenarioLocalization.localized(it, locale().toLanguageTag()) }
            val directory = File(context.cacheDir, "TabulaSeed").apply { deleteRecursively(); mkdirs() }
            val preferences = context.getSharedPreferences("tabula-seed", Context.MODE_PRIVATE).also { it.edit(commit = true) { clear() } }
            return AppEnvironment(
                { forced ?: context }, PersistenceController(InMemoryRepository(database)), InMemoryClockStore(HybridLogicalClock(0x5EEDuL)), now,
                { zone }, locale, AllAccessEntitlements, seed, options, directory, preferences, 100.milliseconds,
            )
        }
    }
}

/**
 * The locale for dates and numbers: the language the texts are shown in, with the region and the regional preferences of the device
 * (first weekday, 24-hour format).
 */
fun deviceLocale(context: Context): Locale {
    val app = context.resources.configuration.locales
    val system = if (Build.VERSION.SDK_INT >= 33) context.getSystemService(LocaleManager::class.java).systemLocales else app
    val shown = app.getFirstMatch(supportedLanguages) ?: app[0]
    // The match keeps the user's own region ("en-GB"); a language chosen for this app alone has none.
    val language = if (supportedLanguages.any { Locale.forLanguageTag(it).language == shown.language }) shown else Locale.ENGLISH
    val region = system[0]
    return Locale.Builder().setLocale(if (language.country.isEmpty()) region else language)
        .setLanguage(language.language).setScript(language.script)
        .setUnicodeLocaleKeyword("fw", language.getUnicodeLocaleType("fw") ?: region.getUnicodeLocaleType("fw"))
        .setUnicodeLocaleKeyword("hc", if (DateFormat.is24HourFormat(context)) "h23" else "h12")
        .build()
}

/** The languages of the catalog (`locales_config`). */
private val supportedLanguages = arrayOf("en", "cs", "de", "fr", "hu", "ja", "pl", "ro", "sk", "sr", "sr-Latn", "uk", "zh-Hans")

/** The clock kept in the preferences of this device as JSON under one key. */
private class PreferencesClockStore(private val preferences: SharedPreferences) : ClockStore {
    override fun load(): HybridLogicalClock? = preferences.getString(key, null)?.let { text ->
        runCatching { TabulaJSON.decode(HybridLogicalClock, text.toByteArray()) }.onFailure { if (BuildConfig.DEBUG) Log.w("Tabula", "stored clock", it) }.getOrNull()
    }

    override fun save(clock: HybridLogicalClock) = preferences.edit { putString(key, TabulaJSON.encodeToString(clock)) }

    companion object { const val key = "tabula.hlc.v1" }
}

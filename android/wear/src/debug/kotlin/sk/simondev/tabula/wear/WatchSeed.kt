package sk.simondev.tabula.wear

import android.content.Context
import android.content.Intent
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.entitlements.Tier
import sk.simondev.tabula.logic.launch.ClockOverride
import sk.simondev.tabula.logic.LaunchArguments
import sk.simondev.tabula.logic.launch.LaunchOptions
import sk.simondev.tabula.logic.launch.SeedKind
import sk.simondev.tabula.logic.samples.SampleScenarios
import sk.simondev.tabula.logic.samples.ScenarioLocalization
import sk.simondev.tabula.logic.widgets.WidgetPreviewSample
import sk.simondev.tabula.logic.widgets.WidgetSnapshot
import sk.simondev.tabula.logic.widgets.WidgetSnapshotBuilder
import sk.simondev.tabula.logic.widgets.WidgetSnapshotStore
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * Debug screenshot seed, as the Apple Watch's: `--es TabulaSeed secondary` (with `TabulaNow`, `TabulaTimeZone`, `TabulaLanguage`) shows the
 * phone's snapshot of that scenario at its reference instant, with no phone. Never written to the cache; data layer deliveries are ignored while
 * it is shown. Extra: `TabulaShownAt` (look at it later: the outdated state), `TabulaTier free` (the Pro state).
 * `--es TabulaStore sample` instead writes a "lesson running now" snapshot through the real receive path (for the complications).
 */
object WatchSeed {
    class Frozen(val snapshot: WidgetSnapshot?, val now: Instant, val zone: ZoneId, val language: String?)

    fun make(context: Context, intent: Intent): Frozen? {
        val options = LaunchOptions.of(
            LaunchArguments(LaunchOptions.keys.flatMap { key -> intent.getStringExtra(key)?.let { listOf("-$key", it) }.orEmpty() }), true,
        )
        val kind = options.seed ?: return null
        val scenario = SampleScenarios.make(kind)
        val language = intent.getStringExtra("TabulaLanguage")
        val locale = language?.let(Locale::forLanguageTag) ?: context.resources.configuration.locales[0]
        val database = if (kind == SeedKind.preview || kind == SeedKind.previewBlank) scenario.database
        else scenario.database?.let { ScenarioLocalization.localized(it, locale.toLanguageTag()) }
        val now = (options.clock as? ClockOverride.Fixed)?.date ?: scenario.referenceNow
        val zone = options.timeZone ?: scenario.timeZone
        // Seed "empty" has no database: the "nothing received yet" state.
        val snapshot = database?.let {
            val tier = if (intent.getStringExtra("TabulaTier") == "free") Tier.free else Tier.pro
            WidgetSnapshotBuilder.make(it, now, CalendarContext(zone, scenario.localeFirstWeekday), tier, locale, locale.language)
        }
        val shownAt = intent.getStringExtra("TabulaShownAt")?.let(LaunchOptions::parseInstant)
        return Frozen(snapshot, shownAt ?: now, zone, language)
    }

    fun store(context: Context, intent: Intent) {
        if (intent.getStringExtra("TabulaStore") != "sample") return
        val language = intent.getStringExtra("TabulaLanguage")
        val locale = language?.let(Locale::forLanguageTag) ?: context.resources.configuration.locales[0]
        val strings = WatchCache.lookup(context, language)
        val sample = WidgetPreviewSample.snapshot(Instant.now(), ZoneId.systemDefault(), locale) { strings.text(it, emptyList()) ?: it }
        WatchModel.receive(context, WidgetSnapshotStore.encode(sample))
    }
}

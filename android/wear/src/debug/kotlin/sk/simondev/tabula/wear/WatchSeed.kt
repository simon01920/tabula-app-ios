package sk.simondev.tabula.wear

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.entitlements.Tier
import sk.simondev.tabula.logic.launch.ClockOverride
import sk.simondev.tabula.logic.LaunchArguments
import sk.simondev.tabula.logic.launch.LaunchOptions
import sk.simondev.tabula.logic.launch.SeedKind
import sk.simondev.tabula.logic.samples.SampleScenarios
import sk.simondev.tabula.logic.samples.ScenarioLocalization
import sk.simondev.tabula.logic.widgets.WatchSnapshotTransfer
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
 * `--es TabulaStore sample` instead puts a "lesson running now" snapshot into the data layer exactly as the phone does; the watch's own
 * listener gets it back, so the real receive path and the complications run without a phone.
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
        val request = PutDataMapRequest.create(WatchSnapshotTransfer.path)
        request.dataMap.putByteArray(WatchSnapshotTransfer.key, WidgetSnapshotStore.encode(sample))
        Wearable.getDataClient(context).putDataItem(request.asPutDataRequest().setUrgent())
            .addOnSuccessListener { Log.i("Tabula", "sample put into the data layer: ${it.uri}") }
            .addOnFailureListener { Log.w("Tabula", "sample not put into the data layer", it) }
    }
}

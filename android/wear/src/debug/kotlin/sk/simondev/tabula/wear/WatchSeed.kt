package sk.simondev.tabula.wear

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.entitlements.Tier
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.OverrideChange
import sk.simondev.tabula.logic.LaunchArguments
import sk.simondev.tabula.logic.launch.ClockOverride
import sk.simondev.tabula.logic.launch.LaunchOptions
import sk.simondev.tabula.logic.launch.SeedKind
import sk.simondev.tabula.logic.samples.SampleScenarios
import sk.simondev.tabula.logic.samples.ScenarioLocalization
import sk.simondev.tabula.logic.widgets.WatchSnapshotTransfer
import sk.simondev.tabula.logic.widgets.WidgetPreviewSample
import sk.simondev.tabula.logic.widgets.WidgetSnapshot
import sk.simondev.tabula.logic.widgets.WidgetSnapshotBuilder
import sk.simondev.tabula.logic.widgets.WidgetSnapshotStore
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/**
 * Debug screenshot seed, as the Apple Watch's: `--es TabulaSeed secondary` (with `TabulaNow`, `TabulaTimeZone`, `TabulaLanguage`) shows the
 * phone's snapshot of that scenario at its reference instant, with no phone. Never written to the cache; data layer deliveries are ignored while
 * it is shown. Extra: `TabulaShownAt` (look at it later: the outdated state), `TabulaTier free` (the Pro state), `TabulaCancelDay 1` (that day
 * is cancelled), `TabulaNoTimetable 1` (what the phone sends before onboarding).
 *
 * For the complications and the tile, `--es TabulaStore sample` puts a "lesson running now" snapshot into the data layer exactly as the phone
 * does (`before`: that lesson starts in 20 minutes; `ending`: it ends in 2; `long`: it lasts two more hours; `TabulaTier free` applies), so
 * the real receive path runs without a phone. `clear` removes
 * the data item and the cache.
 */
object WatchSeed {
    class Frozen(val snapshot: WidgetSnapshot?, val now: Instant, val zone: ZoneId, val language: String?)

    private fun tier(intent: Intent) = if (intent.getStringExtra("TabulaTier") == "free") Tier.free else Tier.pro

    fun make(context: Context, intent: Intent): Frozen? {
        val options = LaunchOptions.of(
            LaunchArguments(LaunchOptions.keys.flatMap { key -> intent.getStringExtra(key)?.let { listOf("-$key", it) }.orEmpty() }), true,
        )
        val kind = options.seed ?: return null
        val scenario = SampleScenarios.make(kind)
        val language = intent.getStringExtra("TabulaLanguage")
        val locale = language?.let(Locale::forLanguageTag) ?: context.resources.configuration.locales[0]
        var database = if (kind == SeedKind.preview || kind == SeedKind.previewBlank) scenario.database
        else scenario.database?.let { ScenarioLocalization.localized(it, locale.toLanguageTag()) }
        val now = (options.clock as? ClockOverride.Fixed)?.date ?: scenario.referenceNow
        val zone = options.timeZone ?: scenario.timeZone
        val calendar = CalendarContext(zone, scenario.localeFirstWeekday)
        if (intent.getStringExtra("TabulaCancelDay") != null) database = database?.let {
            val cancel = it.overrides.first().copy(id = EntityID(UUID.randomUUID()), date = calendar.localDate(now), change = OverrideChange.CancelDay())
            it.copy(overrides = it.overrides + cancel)
        }
        // Seed "empty" has no database: the "nothing received yet" state.
        val noTimetable = intent.getStringExtra("TabulaNoTimetable") != null
        val snapshot = if (noTimetable || database != null) {
            WidgetSnapshotBuilder.make(database.takeUnless { noTimetable }, now, calendar, tier(intent), locale, locale.language)
        } else null
        val shownAt = intent.getStringExtra("TabulaShownAt")?.let(LaunchOptions::parseInstant)
        return Frozen(snapshot, shownAt ?: now, zone, language)
    }

    fun store(context: Context, intent: Intent) {
        val mode = intent.getStringExtra("TabulaStore") ?: return
        val client = Wearable.getDataClient(context)
        if (mode == "clear") {
            client.deleteDataItems(Uri.Builder().scheme("wear").path(WatchSnapshotTransfer.path).build(), DataClient.FILTER_LITERAL)
                .addOnSuccessListener {
                    File(WidgetSnapshotStore.file(context.filesDir).path).delete()
                    NowNextComplication.refresh(context)
                    WatchModel.revision.value++
                    Log.i("Tabula", "data item and cache cleared")
                }
            return
        }
        val language = intent.getStringExtra("TabulaLanguage")
        val locale = language?.let(Locale::forLanguageTag) ?: context.resources.configuration.locales[0]
        val strings = WatchCache.lookup(context, language)
        var sample = WidgetPreviewSample.snapshot(Instant.now(), ZoneId.systemDefault(), locale) { strings.text(it, emptyList()) ?: it }
            .copy(tier = tier(intent))
        // The first lesson's start and end, in minutes from now, for the states the sample does not have by itself.
        val moved = when (mode) {
            "long" -> -15 to 120
            "before" -> 20 to 30
            "ending" -> -43 to 2
            else -> null
        }
        if (moved != null) {
            val day = sample.days.first()
            val minute = CalendarContext(ZoneId.systemDefault(), Weekday.monday).local(Instant.now()).time.minuteOfDay
            fun time(offset: Int) = LocalTime.of((minute + offset).coerceIn(0, 24 * 60 - 1))!!
            val first = day.lessons.first().copy(startTime = time(moved.first), endTime = time(moved.second))
            val rest = day.lessons.drop(1).takeIf { mode != "long" }.orEmpty()
            sample = sample.copy(days = listOf(day.copy(lessons = listOf(first) + rest)) + sample.days.drop(1))
        }
        val request = PutDataMapRequest.create(WatchSnapshotTransfer.path)
        request.dataMap.putByteArray(WatchSnapshotTransfer.key, WidgetSnapshotStore.encode(sample))
        client.putDataItem(request.asPutDataRequest().setUrgent())
            .addOnSuccessListener {
                Log.i("Tabula", "sample put into the data layer: ${it.uri}")
                // The listener does not fire for the watch's own items: store it here as the listener would.
                WatchModel.receive(context, WidgetSnapshotStore.encode(sample))
            }
            .addOnFailureListener { Log.w("Tabula", "sample not put into the data layer", it) }
    }
}

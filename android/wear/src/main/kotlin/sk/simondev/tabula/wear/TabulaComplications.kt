package sk.simondev.tabula.wear

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Log
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicInstant
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationText
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.CountDownTimeReference
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.data.TimeDifferenceComplicationText
import androidx.wear.watchface.complications.data.TimeDifferenceStyle
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import androidx.wear.watchface.complications.datasource.ComplicationDataTimeline
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingTimelineComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.TimeInterval
import androidx.wear.watchface.complications.datasource.TimelineEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sk.simondev.tabula.design.drawable
import sk.simondev.tabula.environment.IcuTextFormats
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.logic.widgets.NowNextPresenter
import sk.simondev.tabula.logic.widgets.WidgetPreviewSample
import sk.simondev.tabula.logic.widgets.WidgetSnapshot
import sk.simondev.tabula.logic.widgets.WidgetTimelinePlanner
import sk.simondev.tabula.logic.widgets.WidgetUnavailableText
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.entitlements.FeaturePolicy
import sk.simondev.tabula.core.entitlements.ProFeature
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * The Now & Next complication. It reads the watch app's cache ([WatchCache]), plans with the shared [WidgetTimelinePlanner] (entries at lesson
 * boundaries and midnights) and hands the watch face the whole timeline; the live time and the ring are computed by the watch face itself.
 */
class NowNextComplication : SuspendingTimelineComplicationDataSourceService() {
    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationDataTimeline? {
        Log.d("Tabula", "complication requested: ${request.complicationType}")
        // Nothing cached yet (the app never ran): ask the data layer for what the phone already sent.
        val snapshot = withContext(Dispatchers.IO) {
            WatchCache.read(filesDir) ?: run { WatchModel.fetch(this@NowNextComplication); WatchCache.read(filesDir) }
        }
        val planned = plannedContent(this, snapshot, Instant.now())
        val data = planned.map { (_, content) -> data(request.complicationType, content, live = true) ?: return null }
        return ComplicationDataTimeline(
            data.first(),
            validities(planned.map { it.first }).zip(data) { (start, end), entry -> TimelineEntry(TimeInterval(start, end), entry) },
        )
    }

    /** A "during a lesson" sample around now (the watch face's picker), in the watch's language, never counting. */
    override fun getPreviewData(type: ComplicationType): ComplicationData? {
        val strings = WatchCache.lookup(this, null)
        val sample = WidgetPreviewSample.snapshot(Instant.now(), ZoneId.systemDefault(), Locale.getDefault()) { strings.text(it, emptyList()) ?: it }
        return data(type, plannedContent(this, sample, Instant.now()).first().second, live = false)
    }

    private fun data(type: ComplicationType, content: ComplicationContent, live: Boolean): ComplicationData? {
        val description = plain(content.description)
        val tap = PendingIntent.getActivity(this, 0, Intent(this, WatchActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val image = (content.symbol ?: AppSymbol.date.rawValue.takeIf { content.title == null })?.let { AppSymbol.drawable(it) }
            // White: the drawings are black, and not every watch face tints what it gets.
            ?.let { MonochromaticImage.Builder(Icon.createWithResource(this, it).setTint(Color.WHITE)).build() }
        val lesson = content.lesson.takeIf { live }
        val style = if (content.countsMinutes) TimeDifferenceStyle.SHORT_DUAL_UNIT else TimeDifferenceStyle.STOPWATCH
        fun counting(template: String? = null) = lesson?.let {
            TimeDifferenceComplicationText.Builder(style, CountDownTimeReference(it.endInclusive)).apply { template?.let(::setText) }.build()
        }
        val text: ComplicationText = counting() ?: plain(content.text)
        val title = content.title?.let(::plain)
        return when (type) {
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(text, description).setTitle(title).setMonochromaticImage(image).setTapAction(tap).build()
            ComplicationType.LONG_TEXT -> LongTextComplicationData.Builder(plain(listOfNotNull(content.longText, content.after).joinToString(content.separator)), description)
                .setTitle(counting(content.countdownTemplate) ?: content.longTitle?.let(::plain)).setMonochromaticImage(image).setTapAction(tap).build()
            // The ring is the lesson's remaining time, as on the Apple Watch; empty outside a lesson.
            ComplicationType.RANGED_VALUE -> ring(content.lesson, live, description).setText(text).setTitle(title).setMonochromaticImage(image)
                .setTapAction(tap).build()
            else -> null
        }
    }

    private fun ring(lesson: ClosedRange<Instant>?, live: Boolean, description: ComplicationText): RangedValueComplicationData.Builder {
        if (lesson == null) return RangedValueComplicationData.Builder(0f, 0f, 1f, description)
        val total = maxOf(1f, Duration.between(lesson.start, lesson.endInclusive).seconds.toFloat())
        val now = if (live) Instant.now() else lesson.start.plusSeconds((total / 3).toLong())
        val remaining = Duration.between(maxOf(now, lesson.start), lesson.endInclusive).seconds.toFloat().coerceIn(0f, total)
        // shortcut: Wear OS 3 (API 30–32) has no dynamic values, its ring stands still between timeline entries.
        if (!live || Build.VERSION.SDK_INT < 33) return RangedValueComplicationData.Builder(remaining, 0f, total, description)
        val left = DynamicInstant.platformTimeWithSecondsPrecision().durationUntil(DynamicInstant.withSecondsPrecision(lesson.endInclusive))
        return RangedValueComplicationData.Builder(left.toIntSeconds().asFloat(), remaining, 0f, total, description)
    }

    private fun plain(text: String) = PlainComplicationText.Builder(text).build()

    companion object {
        /** New data, a new zone or clock: the watch face and the tile ask for their timeline again. */
        fun refresh(context: Context) {
            ComplicationDataSourceUpdateRequester.create(context, ComponentName(context, NowNextComplication::class.java)).requestUpdateAll()
            TileService.getUpdater(context).requestUpdate(NowNextTile::class.java)
        }
    }
}

/** The planned entries of [snapshot] from [now] for the complication and the tile: when each starts and what it shows. */
internal fun plannedContent(context: Context, snapshot: WidgetSnapshot?, now: Instant): List<Pair<Instant, ComplicationContent>> {
    val plan = WidgetTimelinePlanner.plan(snapshot, now, ZoneId.systemDefault())
    val calendar = plan.context ?: CalendarContext(ZoneId.systemDefault(), Weekday.monday)
    val renderer = NowNextPresenter.renderer(snapshot, calendar, WatchCache.lookup(context, WatchCache.language(snapshot)), IcuTextFormats)
    val presenter = NowNextPresenter(renderer, calendar)
    val pro = if (snapshot == null || FeaturePolicy.standard.isAllowed(ProFeature.watchApp, snapshot.tier)) null
    else WidgetUnavailableText.pro(renderer)
    return plan.entries.map { it.date to complicationContent(presenter.display(it), renderer, pro) }
}

class ComplicationRefresh : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.d("Tabula", "timelines refresh: ${intent.action}")
        NowNextComplication.refresh(context)
    }
}

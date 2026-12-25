package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.entitlements.FeaturePolicy
import sk.simondev.tabula.core.entitlements.ProFeature
import sk.simondev.tabula.logic.formatting.CatalogLookup
import sk.simondev.tabula.logic.formatting.TextFormats
import java.time.Instant
import java.time.ZoneId

/**
 * What the phone sends to the watch: the widget snapshot's encoded bytes as one data item (latest wins). The watch keeps the bytes only when they
 * decode as a snapshot this version reads, stores them as its offline cache and draws only from that cache.
 */
object WatchSnapshotTransfer {
    /** Path of the data item. The watch app's manifest names it too. */
    const val path = "/tabula/snapshot"
    /** Key of the encoded snapshot in the data item. */
    const val key = "snapshot"

    /** True when [data] may be sent (the snapshot cap; a data item holds at most 100 KB). */
    fun canSend(data: ByteArray): Boolean = data.size <= WidgetSnapshotBuilder.maxEncodedBytes

    /**
     * The received bytes, only when they decode as a snapshot this version can read. More than the send cap is accepted by design: the cap is the
     * sender's, and a later phone version may raise it.
     */
    fun accepted(data: ByteArray?): ByteArray? = data?.takeIf { WidgetSnapshotStore.decode(it) != null }
}

/** What the watch app shows at one instant. */
sealed interface WatchDisplay {
    /** No usable snapshot: open Tabula on the phone. */
    data class OpenPhone(val title: String, val detail: String) : WatchDisplay
    /** The snapshot's tier lacks the watch feature. */
    data class Pro(val title: String) : WatchDisplay
    /** Now & Next, the rest of today (lessons not over yet, the current one excluded) and tomorrow. */
    data class Content(val nowNext: NowNextDisplay, val today: TodayDisplay.Day?, val tomorrow: TodayDisplay.Day?) : WatchDisplay
}

object WatchPresenter {
    /** The display of [snapshot] at [now] on a watch in [deviceTimeZone]. */
    fun display(
        snapshot: WidgetSnapshot?, now: Instant, deviceTimeZone: ZoneId, lookup: CatalogLookup, formats: TextFormats,
        policy: FeaturePolicy = FeaturePolicy.standard,
    ): WatchDisplay {
        val context = snapshot?.let { WidgetTimelinePlanner.context(it, deviceTimeZone) } ?: CalendarContext(deviceTimeZone, Weekday.monday)
        val renderer = NowNextPresenter.renderer(snapshot, context, lookup, formats)
        fun openPhone(detailKey: String) = WatchDisplay.OpenPhone(renderer.string("watch.open.title"), renderer.string(detailKey))
        if (snapshot == null) return openPhone("watch.open.noSnapshot")
        if (!policy.isAllowed(ProFeature.watchApp, snapshot.tier)) return WatchDisplay.Pro(renderer.string("widget.pro.title"))
        val entry = WidgetTimelinePlanner.entry(snapshot, now, context)
        if (entry.state is NowNextState.NotAvailable) return openPhone("widget.open.${entry.state.reason}")
        val today = context.localDate(now)
        val presenter = TodayPresenter(renderer, context)
        val rest = presenter.day(snapshot, today, entry)?.let { day -> day.copy(rows = day.rows.filter { !it.isPast && !it.isCurrent }) }
        return WatchDisplay.Content(
            NowNextPresenter(renderer, context).display(entry), rest?.takeIf { it.rows.isNotEmpty() },
            presenter.day(snapshot, today.adding(days = 1), entry),
        )
    }
}

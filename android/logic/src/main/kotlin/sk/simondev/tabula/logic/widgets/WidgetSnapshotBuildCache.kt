package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDateTime
import sk.simondev.tabula.core.entitlements.Tier
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.schedule.ScheduleResolver
import java.time.Instant
import java.util.Locale

/**
 * One widget snapshot build per change. The live-update controller and the widget writer both react to every change of the model and ask this
 * cache, which builds again only when something [WidgetSnapshotBuilder] reads changed.
 *
 * The builder reads `now` only as the local date and minute and in "exam end > now", where the end is a whole minute; so every instant of one
 * minute gives the same content. The key holds the UTC minute AND the local date-time, so a local minute that repeats (DST fall-back) is a new
 * key. A reused build keeps the first caller's `generatedAt`.
 */
class WidgetSnapshotBuildCache {
    private data class Key(
        val database: TabulaDatabase?, val context: CalendarContext, val tier: Tier, val localeID: String, val languageCode: String?,
        val minute: Long, val local: LocalDateTime,
    )

    private var last: Pair<Key, WidgetSnapshot>? = null
    /** How many builds ran (tests and the developer screen). */
    var buildCount = 0
        private set

    /** The snapshot for these inputs: the cached one when nothing the builder reads changed, else a new one. */
    @Synchronized
    fun snapshot(
        database: TabulaDatabase?, now: Instant, context: CalendarContext, tier: Tier, locale: Locale, languageCode: String?,
        resolvers: List<ScheduleResolver> = emptyList(),
    ): WidgetSnapshot {
        val key = Key(database, context, tier, locale.toLanguageTag(), languageCode, Math.floorDiv(now.epochSecond, 60), context.local(now))
        last?.let { if (it.first == key) return it.second }
        return WidgetSnapshotBuilder.make(database, now, context, tier, locale, languageCode, resolvers).also {
            last = key to it
            buildCount += 1
        }
    }
}

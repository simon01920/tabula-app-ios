package sk.simondev.tabula.wear

import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.logic.widgets.NowNextDisplay
import sk.simondev.tabula.logic.widgets.WidgetCountdown
import java.time.Instant

/**
 * What the complication shows during one timeline entry, without Android classes. The families of the Apple Watch map to the types of Wear OS:
 * circular and corner → SHORT_TEXT and RANGED_VALUE (small [title] over [text]), rectangular and inline → LONG_TEXT ([longTitle] over [longText]).
 * The tile (the Smart Stack card) shows [longTitle], [longText] and [after].
 */
data class ComplicationContent(
    val text: String,
    val title: String? = null,
    /** SF Symbol name, shown where there is no [title]. */
    val symbol: String? = null,
    val longTitle: String? = null,
    val longText: String,
    /** The rectangle's third line during a lesson: "Next: BIO, 10:55". */
    val after: String? = null,
    /** Joins [longText] and [after] where there is room for one line only ("·", Japanese "・"). */
    val separator: String = " · ",
    /** The lesson in progress: the ring drains over it, and [text] and [longTitle] count down to its end. */
    val lesson: ClosedRange<Instant>? = null,
    /** Whole minutes ("1 h 5 min") instead of mm:ss, chosen at the entry's start as on iOS. */
    val countsMinutes: Boolean = false,
    /** [longTitle] while counting: "^1 left", where ^1 is the live time. */
    val countdownTemplate: String? = null,
    /** The tile's live whole minutes while [countsMinutes]: the catalog's "%d min" with 7771 where the number goes. */
    val minutesTemplate: String? = null,
    /** TalkBack. */
    val description: String,
)

/** [pro]: title and short title when the snapshot's tier lacks the watch feature. */
fun complicationContent(display: NowNextDisplay, renderer: LocalizedTextRenderer, pro: Pair<String, String>?): ComplicationContent {
    if (pro != null) return ComplicationContent(pro.second, symbol = AppSymbol.proLocked.rawValue, longText = pro.first, description = pro.first)
    val description = display.accessibilityLabel
    fun joined(vararg parts: String?) = parts.filterNotNull().joinToString(display.detailSeparator)
    return when (val kind = display.kind) {
        is NowNextDisplay.Kind.Current -> {
            val countdown = display.countdown!!
            ComplicationContent(
                countdown.durationText, title = kind.lesson.shortName, longTitle = countdown.phrase,
                longText = joined(kind.lesson.shortName, kind.lesson.room), lesson = display.timer,
                countsMinutes = countdown.mode == WidgetCountdown.Mode.minutes,
                countdownTemplate = renderer.format("widget.countdown.leftPhrase", "^1"),
                minutesTemplate = if (countdown.mode == WidgetCountdown.Mode.minutes) renderer.format("widget.duration.min", 7771) else null,
                after = display.nextCompact, separator = display.detailSeparator, description = description,
            )
        }
        is NowNextDisplay.Kind.Upcoming -> ComplicationContent(
            kind.lesson.startText, title = kind.lesson.shortName, longTitle = display.inlineText, longText = joined(kind.lesson.name, kind.lesson.room),
            description = description,
        )
        is NowNextDisplay.Kind.Status -> {
            val next = display.next
            ComplicationContent(
                next?.startText ?: "–", title = next?.shortName, symbol = if (next == null) kind.symbolName else null, longTitle = kind.title,
                longText = display.nextCompact ?: display.nothingAhead ?: kind.detail.orEmpty(), description = description,
            )
        }
        is NowNextDisplay.Kind.NotAvailable -> ComplicationContent(
            "Tabula", symbol = AppSymbol.date.rawValue, longTitle = kind.title, longText = kind.detail, description = description,
        )
    }
}

/** How long each planned entry holds: up to the next one; the last one stays (a late reload keeps the planner's last state). */
fun validities(dates: List<Instant>): List<Pair<Instant, Instant>> =
    dates.mapIndexed { index, date -> date to (dates.getOrNull(index + 1) ?: date.plusSeconds(365L * 24 * 3600)) }

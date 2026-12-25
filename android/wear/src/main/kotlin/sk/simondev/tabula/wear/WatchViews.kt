package sk.simondev.tabula.wear

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import sk.simondev.tabula.design.Font
import sk.simondev.tabula.design.Icon
import sk.simondev.tabula.design.NowMarker
import sk.simondev.tabula.design.SubjectBadge
import sk.simondev.tabula.design.Surface
import sk.simondev.tabula.design.Text
import sk.simondev.tabula.design.bold
import sk.simondev.tabula.design.ink
import sk.simondev.tabula.design.monospacedDigit
import sk.simondev.tabula.design.rounded
import sk.simondev.tabula.design.secondary
import sk.simondev.tabula.design.semibold
import sk.simondev.tabula.logic.formatting.CountdownFormat
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.logic.widgets.NowNextDisplay
import sk.simondev.tabula.logic.widgets.TodayDisplay
import sk.simondev.tabula.logic.widgets.WatchDisplay
import sk.simondev.tabula.logic.widgets.WidgetCountdown
import java.time.Duration
import java.time.Instant

// The watch app's one screen: a `WatchDisplay` laid out as on the Apple Watch (WatchViews.swift and the small widget's column): the current
// lesson and its remaining time first and largest, then the lessons still to come today and tomorrow. The watch is always dark. Meaning is
// carried by words and the NOW marker, never by the subject colour alone. In ambient mode nothing counts seconds and nothing is filled.

/** The watch app's screen: the time on top, the list scrolls by finger and crown. */
@Composable
fun WatchHomeView(display: WatchDisplay, now: Instant, ambient: Boolean) {
    MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(primary = Color.ink, background = Color.Black)) {
        AppScaffold(Modifier.background(Color.Black)) {
            val state = rememberTransformingLazyColumnState()
            val side = (LocalConfiguration.current.screenWidthDp * .052f).dp
            ScreenScaffold(scrollState = state) { padding ->
                TransformingLazyColumn(
                    state = state, contentPadding = padding, modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val item = Modifier.fillMaxWidth().padding(horizontal = side)
                    item {   // the app name is not translated
                        Text("Tabula", item.semantics { heading() }, Font.title2, Color.secondary, align = TextAlign.Center)
                    }
                    when (display) {
                        is WatchDisplay.OpenPhone -> item { Message(AppSymbol.date, display.title, display.detail, ambient, item) }
                        is WatchDisplay.Pro -> item { Message(AppSymbol.proLocked, display.title, null, ambient, item) }
                        is WatchDisplay.Content -> {
                            item { Card(ambient, item, display.nowNext.accessibilityLabel) { MainColumn(display.nowNext, now, ambient) } }
                            listOfNotNull(display.today, display.tomorrow?.takeIf { it.rows.isNotEmpty() }).forEach { day ->
                                item { DayHeader(day, item) }
                                day.rows.forEach { row ->
                                    item(key = "${day.isTomorrow}/${row.line.id}") { Card(ambient, item, row.spoken) { LessonRow(row, ambient) } }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A list row's card; TalkBack reads [spoken] as one item. */
@Composable
private fun Card(ambient: Boolean, modifier: Modifier, spoken: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(20.dp)).background(if (ambient) Color.Transparent else Surface.card)
            .then(
                if (spoken == null) Modifier.semantics(mergeDescendants = true) {}
                else Modifier.clearAndSetSemantics { contentDescription = spoken },
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
        content = content,
    )
}

@Composable
private fun Message(symbol: AppSymbol, title: String, detail: String?, ambient: Boolean, modifier: Modifier) {
    Card(ambient, modifier, null) {
        Icon(symbol, font = Font.title3, color = Color.ink)
        Text(title, font = Font.headline)
        if (detail != null) Text(detail, font = Font.footnote, color = Color.secondary)
    }
}

@Composable
private fun DayHeader(day: TodayDisplay.Day, modifier: Modifier) {
    // Two texts, not one concatenated string.
    Row(modifier.padding(horizontal = 8.dp).padding(top = 6.dp).semantics(mergeDescendants = true) { heading() }) {
        Text(day.header, Modifier.weight(1f), Font.footnote.semibold(), Color.secondary)
        Text(day.dateText, font = Font.footnote, color = Color.secondary, maxLines = 1)
    }
}

@Composable
private fun Badge(line: NowNextDisplay.LessonLine, size: androidx.compose.ui.unit.Dp) =
    SubjectBadge(line.subject.color, line.subject.symbol, line.subject.name, line.subject.shortName, size = size)

/** The small widget's column: the Now & Next of the screen's top card. */
@Composable
private fun MainColumn(display: NowNextDisplay, now: Instant, ambient: Boolean) {
    when (val kind = display.kind) {
        is NowNextDisplay.Kind.Current -> {
            val lesson = kind.lesson
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (ambient) Text(display.caption.orEmpty(), font = Font.subheadline.bold())
                else {
                    Badge(lesson, 24.dp)
                    NowMarker(label = display.caption.orEmpty())
                }
            }
            Text(lesson.name, font = Font.headline, maxLines = 2, minScale = .8f)
            Text(lesson.room ?: lesson.timeRange, font = Font.subheadline.monospacedDigit(), color = Color.secondary, maxLines = 1)
            Countdown(display, now, ambient)
            if (!ambient) ProgressBar(display.progress(now).toFloat())
            display.nextShort?.let { Text(it, font = Font.footnote, color = Color.secondary, maxLines = 1) }
        }
        is NowNextDisplay.Kind.Upcoming -> {
            val lesson = kind.lesson
            Text(display.caption.orEmpty(), font = Font.subheadline.semibold(), color = Color.secondary)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!ambient) Badge(lesson, 24.dp)
                Text(lesson.name, font = Font.headline, maxLines = 2, minScale = .8f)
            }
            Text(
                listOfNotNull(lesson.timeRange, lesson.room).joinToString(display.detailSeparator), font = Font.subheadline.monospacedDigit(),
                color = Color.secondary, maxLines = 2,
            )
            lesson.badgeText?.let {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppSymbol.changed, font = Font.footnote)
                    Text(it, font = Font.footnote.semibold(), maxLines = 1)
                }
            }
            Countdown(display, now, ambient)
        }
        is NowNextDisplay.Kind.Status -> {
            Icon(kind.symbolName, font = Font.title3, color = Color.ink)
            Text(kind.title, font = Font.headline, maxLines = 3, minScale = .8f)
            kind.detail?.let { Text(it, font = Font.subheadline, color = Color.secondary, maxLines = 2) }
            val next = display.next
            if (next != null) {
                Text(display.nextCaption.orEmpty(), Modifier.padding(top = 4.dp), Font.footnote.semibold(), Color.secondary)
                NextLesson(next, display.detailSeparator, ambient)
            } else display.nothingAhead?.let { Text(it, font = Font.footnote, color = Color.secondary, maxLines = 3) }
        }
        is NowNextDisplay.Kind.NotAvailable -> {
            Icon(AppSymbol.date, font = Font.title3, color = Color.ink)
            Text(kind.title, font = Font.headline, maxLines = 2)
            Text(kind.detail, font = Font.subheadline, color = Color.secondary, maxLines = 4, minScale = .8f)
        }
    }
}

/** The value with its unit word under it: "24:59 left" under an hour, "1 h 30 min until start" from an hour on; minutes only in ambient. */
@Composable
private fun Countdown(display: NowNextDisplay, now: Instant, ambient: Boolean) {
    val countdown = display.countdown ?: return
    val value = if (countdown.mode == WidgetCountdown.Mode.timer && !ambient) {
        CountdownFormat.string(Duration.between(maxOf(now, countdown.start), countdown.end).toMillis() / 1000.0)
    } else countdown.durationText
    Column(Modifier.padding(top = 6.dp)) {
        Text(value, font = Font.largeTitle.rounded().bold().monospacedDigit(), maxLines = 1, minScale = .5f)
        Text(countdown.unitLabel, font = Font.subheadline, color = Color.secondary, maxLines = 1)
    }
}

/** Ink, not the subject colour: a red subject must not read as an alarm. The words above carry the meaning. */
@Composable
private fun ProgressBar(fraction: Float) {
    val shape = androidx.compose.foundation.shape.CircleShape
    Box(Modifier.fillMaxWidth().padding(vertical = 2.dp).height(10.dp).clip(shape).background(Color.ink.copy(alpha = .35f))) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(Color.ink, shape))
    }
}

/** One compact lesson: badge, name, "when · room". */
@Composable
private fun NextLesson(line: NowNextDisplay.LessonLine, separator: String, ambient: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!ambient) Badge(line, 20.dp)
        Column {
            Text(line.name, font = Font.subheadline.semibold(), maxLines = 1)
            Text(
                listOfNotNull(line.whenText, line.room).joinToString(separator), font = Font.footnote.monospacedDigit(), color = Color.secondary,
                maxLines = 1,
            )
        }
    }
}

/** One lesson of a day. */
@Composable
private fun LessonRow(row: TodayDisplay.Row, ambient: Boolean) {
    val line = row.line
    val scale = LocalConfiguration.current.fontScale
    // Time column and badge scale with the text size instead of being fixed widths.
    val timeWidth = (42 * scale).dp
    val markSize = (18 * scale).dp
    Column(Modifier.alpha(if (row.isPast) .5f else 1f)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(line.startText, Modifier.width(timeWidth), Font.footnote.monospacedDigit(), maxLines = 1, minScale = .7f)
            if (!ambient) Badge(line, markSize)
            Text(
                line.name, Modifier.weight(1f), Font.subheadline.semibold(), maxLines = if (scale > 1.15f) 2 else 1,
                strikethrough = row.isCancelled,
            )
            row.badgeSymbolName?.let { Icon(it, font = Font.footnote.bold()) }
            line.room?.let { Text(it, font = Font.footnote.monospacedDigit(), color = Color.secondary, maxLines = 1) }
        }
        line.badgeText?.let {
            Row {
                Spacer(Modifier.width(timeWidth + 6.dp))
                Spacer(Modifier.size(if (ambient) 0.dp else markSize + 6.dp, 0.dp))
                Text(it, font = Font.footnote, color = Color.secondary, maxLines = 1)
            }
        }
    }
}

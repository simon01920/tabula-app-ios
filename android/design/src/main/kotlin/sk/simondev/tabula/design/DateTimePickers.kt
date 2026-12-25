package sk.simondev.tabula.design

import android.icu.text.DateFormat
import android.icu.text.DateFormatSymbols
import android.icu.util.Calendar
import android.icu.util.TimeZone
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt

private val utc = TimeZone.getTimeZone("UTC")
private fun LocalDate.icu() = Date(daysSinceEpoch * 86_400_000L)
private fun LocalTime.icu() = Date(minuteOfDay * 60_000L)
private fun skeleton(pattern: String, locale: java.util.Locale) = DateFormat.getInstanceForSkeleton(pattern, locale).apply { timeZone = utc }

/** The grey capsule of a compact date picker; opens [panel]. */
@Composable
private fun PickerCapsule(text: String, label: String, enabled: Boolean, panel: @Composable () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val anchor = remember { arrayOf(Rect.Zero) }
    Box(
        Modifier.onGloballyPositioned { anchor[0] = it.boundsInRoot() }.clickable(null, null, enabled, role = Role.Button) { open = true }
            .semantics { contentDescription = "$label, $text" }.background(Color.fill, CapsuleShape).heightIn(min = 36.dp).padding(horizontal = 12.dp, vertical = 5.dp),
        Alignment.Center,
    ) { Text(text, Modifier.clearAndSetSemantics {}, color = if (!enabled) Color.tertiary else if (open) Color.ink else Color.primary, maxLines = 1) }
    AnchoredPanel(open, { anchor[0] }, { open = false }, width = null) { panel() }
}

/** `DatePicker(displayedComponents: .date)`, compact: label left, date capsule right, a month calendar on tap. [shown]: the text in the capsule (`formatter.date(date)`). */
@Composable
fun DatePicker(label: String, date: LocalDate, onChange: (LocalDate) -> Unit, firstWeekday: Weekday, modifier: Modifier = Modifier, range: ClosedRange<LocalDate>? = null, enabled: Boolean = LocalEnabled.current, showsLabel: Boolean = true, shown: String? = null) {
    val locale = l10nContext.resources.configuration.locales[0]
    val text = shown ?: remember(date, locale) { DateFormat.getDateInstance(DateFormat.MEDIUM, locale).apply { timeZone = utc }.format(date.icu()) }
    val control: @Composable () -> Unit = { PickerCapsule(text, label, enabled) { CalendarPicker(date, onChange, firstWeekday, Modifier.padding(16.dp).width(320.dp), range) } }
    if (showsLabel) LabeledContent(label, modifier, content = control) else Box(modifier) { control() }
}

/** `DatePicker(displayedComponents: .hourAndMinute)`, compact: time capsule, wheels on tap. */
@Composable
fun TimePicker(label: String, time: LocalTime, onChange: (LocalTime) -> Unit, is24Hour: Boolean, modifier: Modifier = Modifier, enabled: Boolean = LocalEnabled.current, showsLabel: Boolean = true, minuteStep: Int = 1, shown: String? = null) {
    val locale = l10nContext.resources.configuration.locales[0]
    val text = shown ?: remember(time, locale, is24Hour) { skeleton(if (is24Hour) "Hm" else "hma", locale).format(time.icu()) }
    val control: @Composable () -> Unit = { PickerCapsule(text, label, enabled) { TimeWheels(time, onChange, is24Hour, Modifier.padding(horizontal = 12.dp).width(260.dp), minuteStep) } }
    if (showsLabel) LabeledContent(label, modifier, content = control) else Box(modifier) { control() }
}

/** `DatePicker(.graphical)`: one month with arrows; the title opens month and year wheels. */
@Composable
fun CalendarPicker(date: LocalDate, onChange: (LocalDate) -> Unit, firstWeekday: Weekday, modifier: Modifier = Modifier, range: ClosedRange<LocalDate>? = null) {
    val locale = l10nContext.resources.configuration.locales[0]
    var month by remember { mutableStateOf(java.time.YearMonth.of(date.year, date.month)) }
    var wheels by remember { mutableStateOf(false) }
    val today = remember { java.time.LocalDate.now() }
    val symbols = remember(locale) { DateFormatSymbols.getInstance(locale) }
    val title = remember(month, locale) { skeleton("yMMMM", locale).format(Date(month.atDay(1).toEpochDay() * 86_400_000L)) }
    val spoken = remember(locale) { DateFormat.getDateInstance(DateFormat.FULL, locale).apply { timeZone = utc } }
    val step = { n: Long -> month = month.plusMonths(n) }
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 44.dp).clickable(null, null, role = Role.Button) { wheels = !wheels }.semantics { heading() }, Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
                Text(title, font = Font.system(17.dp).semibold(), color = if (wheels) Color.ink else Color.primary)
                Icon(if (wheels) "chevron.down" else "chevron.forward", font = Font.system(12.dp), color = Color.ink)
            }
            if (!wheels) {
                IconButton("chevron.backward", l10n("system.previousMonth"), { step(-1) }, font = Font.system(16.dp))
                IconButton("chevron.forward", l10n("system.nextMonth"), { step(1) }, font = Font.system(16.dp))
            }
        }
        if (wheels) {
            val years = (range?.start?.year ?: (today.year - 100))..(range?.endInclusive?.year ?: (today.year + 100))
            fun select(m: java.time.YearMonth) { month = m; LocalDate.of(m.year, m.monthValue, minOf(date.day, m.lengthOfMonth()))?.takeIf { range == null || it in range }?.let(onChange) }
            WheelRow {
                Wheel(symbols.getMonths(DateFormatSymbols.STANDALONE, DateFormatSymbols.WIDE).take(12), month.monthValue - 1, { select(month.withMonth(it + 1)) }, title, Modifier.weight(1.4f), loops = true)
                Wheel(years.map { it.toString() }, (month.year - years.first).coerceIn(0, years.count() - 1), { select(month.withYear(years.first + it)) }, title, Modifier.weight(1f))
            }
            return@Column
        }
        val order = (0..6).map { (firstWeekday.rawValue - 1 + it) % 7 }   // 0 = Monday
        val names = symbols.getWeekdays(DateFormatSymbols.STANDALONE, DateFormatSymbols.ABBREVIATED)   // 1 = Sunday
        Row(Modifier.clearAndSetSemantics {}) {
            order.forEach { d -> Text(names[if (d == 6) Calendar.SUNDAY else d + Calendar.MONDAY].uppercase(locale), Modifier.weight(1f).padding(vertical = 4.dp), Font.system(12.dp).semibold(), Color.tertiary, TextAlign.Center, maxLines = 1, minScale = .7f) }
        }
        val blanks = order.indexOf(month.atDay(1).dayOfWeek.value - 1)
        for (week in 0 until 6) Row(Modifier.fillMaxWidth().height(44.dp)) {
            for (column in 0 until 7) {
                val n = week * 7 + column - blanks + 1
                Box(Modifier.weight(1f).height(44.dp), Alignment.Center) {
                    if (n in 1..month.lengthOfMonth()) {
                        val day = LocalDate.of(month.year, month.monthValue, n)!!
                        val chosen = day == date; val isToday = day.java == today; val allowed = range == null || day in range
                        Box(
                            Modifier.size(44.dp).background(if (!chosen) Color.Transparent else if (isToday) Color.ink else Color.ink.copy(alpha = .14f), CapsuleShape)
                                .clickable(null, null, allowed, role = Role.Button) { onChange(day) }
                                .semantics { selected = chosen; contentDescription = spoken.format(day.icu()) },
                            Alignment.Center,
                        ) {
                            Text(
                                n.toString(), Modifier.clearAndSetSemantics {}, Font.system(20.dp).let { if (chosen) it.semibold() else it },
                                if (chosen && isToday) Color.onInk else if (!allowed) Color.tertiary else if (chosen || isToday) Color.ink else Color.primary,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** `DatePicker(.wheel, displayedComponents: .hourAndMinute)`. */
@Composable
fun TimeWheels(time: LocalTime, onChange: (LocalTime) -> Unit, is24Hour: Boolean, modifier: Modifier = Modifier, minuteStep: Int = 1) {
    val locale = l10nContext.resources.configuration.locales[0]
    val halves = remember(locale) { DateFormatSymbols.getInstance(locale).amPmStrings.toList() }
    val now by rememberUpdatedState(time)
    fun set(hour: Int = now.hour, minute: Int = now.minute) { LocalTime.of(hour, minute)?.let(onChange) }
    val label = remember(time, locale, is24Hour) { skeleton(if (is24Hour) "Hm" else "hma", locale).format(time.icu()) }
    WheelRow(modifier) {
        if (is24Hour) Wheel((0..23).map { it.toString().padStart(2, '0') }, time.hour, { set(hour = it) }, label, Modifier.weight(1f), loops = true)
        else Wheel((0..11).map { (if (it == 0) 12 else it).toString() }, time.hour % 12, { set(hour = now.hour / 12 * 12 + it) }, label, Modifier.weight(1f), loops = true)
        Wheel((0 until 60 step minuteStep).map { it.toString().padStart(2, '0') }, time.minute / minuteStep, { set(minute = it * minuteStep) }, label, Modifier.weight(1f), loops = true)
        if (!is24Hour) Wheel(halves, time.hour / 12, { set(hour = now.hour % 12 + it * 12) }, label, Modifier.weight(1f))
    }
}

/** Several [Wheel]s over one shared selection band. */
@Composable
fun WheelRow(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) =
    Box(modifier.fillMaxWidth().height(216.dp), Alignment.Center) {
        Box(Modifier.fillMaxWidth().height(34.dp).background(Color.fill, CapsuleShape))
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), content = content)
    }

/** `Picker(.wheel)`: a drum with snapping rows. TalkBack: swipe up or down changes the value. */
@Composable
fun Wheel(items: List<String>, selection: Int, onSelect: (Int) -> Unit, label: String, modifier: Modifier = Modifier, loops: Boolean = false, rowHeight: Dp = 32.dp) {
    val rounds = if (loops) 400 else 1
    val start = if (loops) items.size * (rounds / 2) else 0
    val state = rememberLazyListState(start + selection)
    val select by rememberUpdatedState(onSelect)
    val current by rememberUpdatedState(selection)
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val center by remember { derivedStateOf {
        val info = state.layoutInfo; val middle = (info.viewportStartOffset + info.viewportEndOffset) / 2
        info.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2 - middle) }?.index ?: state.firstVisibleItemIndex
    } }
    LaunchedEffect(state) { var last = center; snapshotFlow { center }.collect { if (it != last) { last = it; haptics.selection() } } }
    LaunchedEffect(state) { snapshotFlow { state.isScrollInProgress }.collect { moving -> if (!moving && center % items.size != current) select(center % items.size) } }
    LaunchedEffect(selection) { if (!state.isScrollInProgress && center % items.size != selection) state.animateScrollToItem(center - center % items.size + selection) }
    LazyColumn(
        modifier.height(216.dp).clearAndSetSemantics {
            contentDescription = label; stateDescription = items[selection.coerceIn(items.indices)]
            progressBarRangeInfo = ProgressBarRangeInfo(selection.toFloat(), 0f..(items.size - 1).toFloat(), items.size - 2)
            setProgress { v -> val i = v.roundToInt().coerceIn(items.indices); if (i == current) false else { select(i); true } }
        },
        state, PaddingValues(vertical = (216.dp - rowHeight) / 2), flingBehavior = rememberSnapFlingBehavior(state), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        items(items.size * rounds) { i ->
            Box(
                Modifier.fillMaxWidth().height(rowHeight).graphicsLayer {
                    val info = state.layoutInfo; val own = info.visibleItemsInfo.firstOrNull { it.index == i } ?: return@graphicsLayer
                    val middle = (info.viewportStartOffset + info.viewportEndOffset) / 2f
                    val turn = ((own.offset + own.size / 2f - middle) / (info.viewportSize.height / 2f)).coerceIn(-1f, 1f)
                    rotationX = -turn * 62f; cameraDistance = 14f
                    translationY = -turn * abs(turn) * size.height * .55f
                    alpha = (1f - abs(turn) * .95f).coerceAtLeast(0f).let { if (abs(turn) < .12f) 1f else it * .6f }
                }.clickable(null, null) { scope.launch { state.animateScrollToItem(i) } },
                Alignment.Center,
            ) { Text(items[i % items.size], font = Font.system(21.dp).monospacedDigit(), maxLines = 1) }
        }
    }
}

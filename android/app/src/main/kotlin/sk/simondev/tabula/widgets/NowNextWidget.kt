package sk.simondev.tabula.widgets

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.logic.widgets.*
import java.time.Instant
import java.time.ZoneId

/** *Now & Next*: the current lesson with the time left, and what comes next. */
object NowNextWidget : TabulaWidget(NowNextWidgetReceiver::class.java) {
    private fun plan(snapshot: WidgetSnapshot?, now: Instant, zone: ZoneId) = WidgetTimelinePlanner.plan(snapshot, now, zone)

    override fun nextDate(snapshot: WidgetSnapshot?, now: Instant, zone: ZoneId): Instant = plan(snapshot, now, zone).let { plan ->
        val countdownTo = when (val state = plan.entries[0].state) {
            is NowNextState.Current -> state.lesson.end(plan.context!!)
            is NowNextState.Upcoming -> state.lesson.start(plan.context!!)
            else -> null
        }
        nextRedraw(now, plan.entries.map { it.date }, plan.reloadDate, countdownTo)
    }

    @Composable
    override fun Content(scene: WidgetScene, size: DpSize) {
        val plan = plan(scene.snapshot, scene.now, scene.zone)
        val context = scene.context(plan.context)
        val renderer = scene.renderer(context)
        val display = NowNextPresenter(renderer, context).display(plan.entries[0])
        val family = widgetFamily(size)
        Gated(scene, family, renderer, display.link, display.accessibilityLabel) { NowNextView(scene, display, family, size) }
    }
}

@Composable
internal fun NowNextView(scene: WidgetScene, display: NowNextDisplay, family: WidgetFamilyKind, size: DpSize) = when (family) {
    WidgetFamilyKind.systemSmall -> MainColumn(scene, display, isCompact = false, isLow = size.height < 150.dp, GlanceModifier.fillMaxSize())
    WidgetFamilyKind.accessoryRectangular -> RectangularView(scene, display)
    WidgetFamilyKind.accessoryCircular -> CircularView(scene, display)
    WidgetFamilyKind.accessoryInline -> WText(
        if (display.kind is NowNextDisplay.Kind.Current) listOfNotNull(display.countdown?.durationText, display.inlineText).joinToString(display.detailSeparator)
        else display.inlineText, 17,
    )
    else -> {
        val next = display.next
        val list = if (display.kind is NowNextDisplay.Kind.Current && next != null) (listOf(next) + display.later).take(WidgetTimelinePlanner.maxLaterLessons) else display.later
        Row(GlanceModifier.fillMaxSize()) {
            MainColumn(scene, display, isCompact = true, isLow = size.height < 150.dp, GlanceModifier.defaultWeight().fillMaxHeight())
            if (list.isNotEmpty()) Column(GlanceModifier.defaultWeight().fillMaxHeight().padding(start = 14.dp)) {
                WText(display.laterCaption, 12, weight = FontWeight.Bold, color = WidgetColor.secondary)
                val rows = ((size.height - 48.dp) / 38.dp / LocalContext.current.resources.configuration.fontScale).toInt().coerceAtLeast(1)
                for (line in list.take(rows)) LessonRow(line, display.detailSeparator, GlanceModifier.padding(top = 8.dp))
            }
        }
    }
}

/** The small size, and the left half of the medium one. */
@Composable
private fun MainColumn(scene: WidgetScene, display: NowNextDisplay, isCompact: Boolean, isLow: Boolean, modifier: GlanceModifier) = Column(modifier) {
    val digits = if (isLow) 20 else if (isCompact) 22 else 28
    when (val kind = display.kind) {
        is NowNextDisplay.Kind.Current -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Badge(kind.lesson.subject, 24)
                Spacer(GlanceModifier.width(6.dp))
                Marker(display.caption.orEmpty())
            }
            Gap(3.dp)
            // One line, as the iPhone shows it: the big digits, the bar and the next lesson need the room.
            WText(kind.lesson.name, 17, weight = FontWeight.Bold)
            WText(kind.lesson.room ?: kind.lesson.timeRange, 12, color = WidgetColor.secondary)
            Spacer(GlanceModifier.defaultWeight())
            display.countdown?.let { Countdown(scene, it, if (isLow) 18 else 22) }
            Gap(3.dp)
            Progress(display.progress(scene.now))
            display.nextShort?.let { if (!isLow) { Gap(3.dp); WText(it, 11, color = WidgetColor.secondary) } }
        }
        is NowNextDisplay.Kind.Upcoming -> {
            WText(display.caption.orEmpty(), 12, weight = FontWeight.Bold, color = WidgetColor.secondary)
            Row(GlanceModifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Badge(kind.lesson.subject, 24)
                WText(kind.lesson.name, 17, GlanceModifier.padding(start = 6.dp), FontWeight.Bold, maxLines = if (isLow) 1 else 2)
            }
            WText(listOfNotNull(kind.lesson.timeRange, kind.lesson.room).joinToString(display.detailSeparator), 12, color = WidgetColor.secondary, maxLines = if (isLow) 1 else 2)
            kind.lesson.badgeText?.let {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Symbol(AppSymbol.changed.rawValue, 12.dp)
                    WText(it, 11, GlanceModifier.padding(start = 4.dp), FontWeight.Bold)
                }
            }
            Spacer(GlanceModifier.defaultWeight())
            display.countdown?.let { Countdown(scene, it, digits) }
        }
        is NowNextDisplay.Kind.Status -> StatusColumn(kind, display.next, display.nextCaption, display.nothingAhead, display.detailSeparator)
        is NowNextDisplay.Kind.NotAvailable -> Message(AppSymbol.date.rawValue, kind.title, kind.detail, isWide = false)
    }
}

/** "Done for today", a holiday, a free day, with the next lesson at the bottom. */
@Composable
internal fun ColumnScope.StatusColumn(status: NowNextDisplay.Kind.Status, next: NowNextDisplay.LessonLine?, nextCaption: String?, nothingAhead: String?, separator: String) {
    Symbol(status.symbolName, 22.dp, WidgetColor.ink)
    Gap(3.dp)
    WText(status.title, 17, weight = FontWeight.Bold, maxLines = 2)
    status.detail?.let { WText(it, 12, color = WidgetColor.secondary, maxLines = 2) }
    Spacer(GlanceModifier.defaultWeight())
    if (next != null) {
        WText(nextCaption.orEmpty(), 11, weight = FontWeight.Bold, color = WidgetColor.secondary)
        Gap(3.dp)
        LessonRow(next, separator)
    } else if (nothingAhead != null) WText(nothingAhead, 11, color = WidgetColor.secondary, maxLines = 3)
}

/** One row of cells: the time first, then a short name. */
@Composable
private fun RectangularView(scene: WidgetScene, display: NowNextDisplay) = Column {
    when (val kind = display.kind) {
        is NowNextDisplay.Kind.Current -> {
            display.countdown?.let { Countdown(scene, it, 17, CountdownLayout.Inline) }
            WText(listOfNotNull(kind.lesson.shortName, kind.lesson.room).joinToString(display.detailSeparator), 17, weight = FontWeight.Bold)
            display.nextCompact?.let { WText(it, 12) }
        }
        is NowNextDisplay.Kind.Upcoming -> {
            WText(display.inlineText, 17, weight = FontWeight.Bold)
            WText(listOfNotNull(kind.lesson.name, kind.lesson.room).joinToString(display.detailSeparator), 12, maxLines = 2)
        }
        is NowNextDisplay.Kind.Status -> {
            WText(kind.title, 17, weight = FontWeight.Bold)
            WText(display.nextCompact ?: display.nothingAhead.orEmpty(), 12, maxLines = 2)
        }
        is NowNextDisplay.Kind.NotAvailable -> {
            WText(kind.title, 17, weight = FontWeight.Bold)
            WText(kind.detail, 12, maxLines = 2)
        }
    }
}

/** One cell: in a lesson a ring of the time left; else the next lesson's short name over its start time. */
@Composable
private fun CircularView(scene: WidgetScene, display: NowNextDisplay) {
    @Composable
    fun Name(text: String) = WText(text, 11, weight = FontWeight.Bold)
    val next = display.next
    val time = display.nextStartText
    when (val kind = display.kind) {
        is NowNextDisplay.Kind.Current -> Box(contentAlignment = Alignment.Center) {
            val ring = gaugeRing(LocalContext.current, (1 - display.progress(scene.now)).toFloat(), 64f)
            Image(ImageProvider(ring), null, modifier = GlanceModifier.size(64.dp), colorFilter = ColorFilter.tint(WidgetColor.ink))
            Column(GlanceModifier.width(52.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Name(kind.lesson.shortName)
                display.countdown?.let { Countdown(scene, it, 12, CountdownLayout.ValueOnly) }
            }
        }
        is NowNextDisplay.Kind.Upcoming -> LabelOverValue({ Name(kind.lesson.shortName) }, kind.lesson.startText)
        is NowNextDisplay.Kind.Status ->
            if (next != null && time != null) LabelOverValue({ Name(next.shortName) }, time) else Symbol(kind.symbolName, 26.dp)
        is NowNextDisplay.Kind.NotAvailable -> Symbol(AppSymbol.date.rawValue, 26.dp)
    }
}

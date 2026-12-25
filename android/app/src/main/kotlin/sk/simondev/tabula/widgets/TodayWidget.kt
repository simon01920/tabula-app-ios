package sk.simondev.tabula.widgets

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.background
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.logic.widgets.*
import java.time.Instant
import java.time.ZoneId

/** *Today*: today's lessons, or tomorrow's once school is out; the large size also lists what is due. */
object TodayWidget : TabulaWidget(TodayWidgetReceiver::class.java) {
    private fun plan(snapshot: WidgetSnapshot?, now: Instant, zone: ZoneId) =
        WidgetTimelinePlanner.plan(snapshot, now, zone, includeCancelledBoundaries = true, includeTaskDueBoundaries = true)

    override fun nextDate(snapshot: WidgetSnapshot?, now: Instant, zone: ZoneId): Instant =
        plan(snapshot, now, zone).let { plan -> nextRedraw(now, plan.entries.map { it.date }, plan.reloadDate, null) }

    @Composable
    override fun Content(scene: WidgetScene, size: DpSize) {
        val plan = plan(scene.snapshot, scene.now, scene.zone)
        val context = scene.context(plan.context)
        val renderer = scene.renderer(context)
        val presenter = TodayPresenter(renderer, context)
        val display = presenter.display(scene.snapshot, plan.entries[0])
        val family = if (size.height < 270.dp) WidgetFamilyKind.systemMedium else WidgetFamilyKind.systemLarge
        Gated(scene, family, renderer, display.link, display.accessibilityLabel(family)) { TodayView(display, family, size, presenter::moreText) }
    }
}

@Composable
internal fun TodayView(display: TodayDisplay, family: WidgetFamilyKind, size: DpSize, moreText: (Int) -> String) = when (val kind = display.kind) {
    is TodayDisplay.Kind.Lessons -> LessonsColumn(display, kind.day, family, size, moreText)
    is TodayDisplay.Kind.Status -> Column(GlanceModifier.fillMaxSize()) {
        StatusColumn(kind.status, kind.next, kind.nextCaption, kind.nothingAhead, NowNextPresenter.defaultDetailSeparator)
    }
    is TodayDisplay.Kind.NotAvailable -> Message(AppSymbol.date.rawValue, kind.title, kind.detail, isWide = false)
}

@Composable
private fun LessonsColumn(display: TodayDisplay, day: TodayDisplay.Day, family: WidgetFamilyKind, size: DpSize, moreText: (Int) -> String) {
    // At the iPhone's height this gives the iPhone's four rows; a higher cell shows more of the day.
    val (planned, hiddenByPlan) = if (family.isLarge) display.visibleRows(family) else day.rows.filter { !it.isPast }.take(10) to 0
    val scale = LocalContext.current.resources.configuration.fontScale
    val gap = if (family.isLarge) 4 else 3
    // A cell can be lower than the iPhone's widget and text larger: rows that would be cut off are counted as "more".
    val due = if (family.isLarge && day.dueTasks.isNotEmpty()) 24 + 30 * day.dueTasks.size else 0
    var room = (size.height.value - 32) / scale - 22 - 14 - due
    val rows = planned.takeWhile { row -> room -= (if (family.isLarge) 20 else 22) + if (row.line.badgeText != null) 14 else 0; room > 0 }.ifEmpty { planned.take(1) }
    val hidden = if (family.isLarge) hiddenByPlan + planned.size - rows.size else day.rows.count { !it.isPast } - rows.size
    Column(GlanceModifier.fillMaxSize()) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            WText(day.header, 17, GlanceModifier.defaultWeight(), FontWeight.Bold)
            WText(day.dateText, 12, color = WidgetColor.secondary)
        }
        // Glance allows ten children in a column.
        Column(GlanceModifier.fillMaxWidth()) { for (row in rows) LessonLine(row, display.nowText, gap) }
        if (hidden > 0) WText(moreText(hidden), 11, GlanceModifier.padding(top = 1.dp), color = WidgetColor.secondary)
        if (due > 0) {
            Gap(4.dp)
            Box(GlanceModifier.fillMaxWidth().height(1.dp).background(WidgetColor.track)) {}
            WText(day.dueTitle, 12, GlanceModifier.padding(top = 3.dp), FontWeight.Bold, WidgetColor.secondary)
            Column(GlanceModifier.fillMaxWidth()) { for (line in day.dueTasks) TaskRow(line) }
            if (day.hiddenDue > 0) WText(moreText(day.hiddenDue), 11, color = WidgetColor.secondary)
        }
    }
}

@Composable
private fun LessonLine(row: TodayDisplay.Row, nowText: String, gap: Int) {
    val line = row.line
    val isPast = row.isPast && !row.isCurrent
    val primary = if (isPast) WidgetColor.pastPrimary else WidgetColor.primary
    val secondary = if (isPast) WidgetColor.pastSecondary else WidgetColor.secondary
    val timeWidth = (if (line.startText.length > 5) 56 else 42) * LocalContext.current.resources.configuration.fontScale
    Column(GlanceModifier.fillMaxWidth().padding(top = gap.dp)) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            WText(line.startText, 12, GlanceModifier.width(timeWidth.dp), if (row.isCurrent) FontWeight.Bold else FontWeight.Normal, primary)
            Spacer(GlanceModifier.width(6.dp))
            Badge(line.subject, 16, isPast)
            WText(line.name, 12, GlanceModifier.defaultWeight().padding(start = 6.dp, end = 4.dp), FontWeight.Bold, primary, isCancelled = row.isCancelled)
            if (row.isCurrent) Marker(nowText)
            row.badgeSymbolName?.let { Symbol(it, 13.dp, if (isPast) WidgetColor.secondaryIcon else primary, GlanceModifier.padding(start = 2.dp)) }
            line.room?.let { WText(it, 12, GlanceModifier.padding(start = 6.dp), color = secondary) }
        }
        line.badgeText?.let { WText(it, 11, GlanceModifier.padding(start = (timeWidth + 28).dp), color = secondary) }
    }
}

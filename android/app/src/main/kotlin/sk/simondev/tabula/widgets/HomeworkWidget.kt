package sk.simondev.tabula.widgets

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.action.clickable
import androidx.glance.appwidget.action.actionSendBroadcast
import androidx.glance.layout.*
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import sk.simondev.tabula.core.model.uuidString
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.logic.widgets.*
import sk.simondev.tabula.reminders.ReminderReceiver
import java.time.Instant
import java.time.ZoneId

/** *Homework*: open tasks, overdue first, with a checkbox to mark them done. */
object HomeworkWidget : TabulaWidget(HomeworkWidgetReceiver::class.java) {
    override fun nextDate(snapshot: WidgetSnapshot?, now: Instant, zone: ZoneId): Instant =
        HomeworkPlanner.plan(snapshot, now, zone).let { plan -> nextRedraw(now, plan.entries.map { it.date }, plan.reloadDate, null) }

    @Composable
    override fun Content(scene: WidgetScene, size: DpSize) {
        val plan = HomeworkPlanner.plan(scene.snapshot, scene.now, scene.zone)
        val context = scene.context(plan.context)
        val renderer = scene.renderer(context)
        val presenter = HomeworkPresenter(renderer, context)
        val display = presenter.display(plan.entries[0])
        val family = if (size.width < 250.dp) WidgetFamilyKind.systemSmall else if (size.height < 270.dp) WidgetFamilyKind.systemMedium else WidgetFamilyKind.systemLarge
        val isList = family != WidgetFamilyKind.systemSmall && display.kind == HomeworkDisplay.Kind.Tasks
        Gated(scene, family, renderer, if (isList) sk.simondev.tabula.logic.reminders.ItemLink.Today else display.link, if (isList) null else display.accessibilityLabel) {
            HomeworkView(display, family, size, presenter::moreText)
        }
    }
}

@Composable
internal fun HomeworkView(display: HomeworkDisplay, family: WidgetFamilyKind, size: DpSize, moreText: (Int) -> String) {
    val isWide = family != WidgetFamilyKind.systemSmall
    when (val kind = display.kind) {
        HomeworkDisplay.Kind.Tasks -> if (isWide) TaskList(display, size, moreText) else SmallTasks(display, size)
        is HomeworkDisplay.Kind.AllDone -> Message(AppSymbol.completed.rawValue, kind.title, kind.detail, isWide)
        is HomeworkDisplay.Kind.NotAvailable -> Message(AppSymbol.date.rawValue, kind.title, kind.detail, isWide)
    }
}

@Composable
private fun SmallTasks(display: HomeworkDisplay, size: DpSize) = Column(GlanceModifier.fillMaxSize()) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Symbol(AppSymbol.task.rawValue, 16.dp, WidgetColor.secondaryIcon)
        WText(display.title, 12, GlanceModifier.padding(start = 8.dp), FontWeight.Bold, WidgetColor.secondary)
    }
    Gap(3.dp)
    WText(display.countText, 17, weight = FontWeight.Bold)
    Spacer(GlanceModifier.defaultWeight())
    val top = display.lines.take(if (size.height < 140.dp) 1 else HomeworkDisplay.smallTaskCount)
    top.forEachIndexed { index, line ->
        if (index > 0) Gap(6.dp)
        WText(line.title, if (top.size == 1) 15 else 12, weight = FontWeight.Bold, maxLines = if (size.height < 140.dp) 1 else 2)
        DueText(line)
    }
}

/** The circle stands in the middle of its 44dp target; the texts line up with the circle. */
internal val listInset = 11.dp

@Composable
private fun TaskList(display: HomeworkDisplay, size: DpSize, moreText: (Int) -> String) = Column(GlanceModifier.fillMaxSize()) {
    // The rows that fit under the header and over "+2 more"; at most as many as on iOS.
    val room = size.height.value - 32 - 34 * LocalContext.current.resources.configuration.fontScale
    val most = HomeworkDisplay.capacity(WidgetFamilyKind.systemLarge, withCheckbox = true)
    val rows = display.lines.take((room / HomeworkDisplay.checkboxRowHeight).toInt().coerceIn(1, most))
    val hidden = display.totalCount - rows.size
    Row(GlanceModifier.fillMaxWidth().padding(start = listInset).semantics { contentDescription = display.listHeaderLabel }, verticalAlignment = Alignment.CenterVertically) {
        WText(display.title, 12, GlanceModifier.defaultWeight(), FontWeight.Bold, WidgetColor.secondary)
        WText(display.countText, 11, weight = FontWeight.Bold)
    }
    Column(GlanceModifier.fillMaxWidth()) {
        for (line in rows) Row(GlanceModifier.fillMaxWidth().height(HomeworkDisplay.checkboxRowHeight.dp), verticalAlignment = Alignment.CenterVertically) {
            val context = LocalContext.current
            Box(
                GlanceModifier.size(44.dp).semantics { contentDescription = line.markDoneLabel }.clickable(actionSendBroadcast(
                    Intent(context, ReminderReceiver::class.java).setAction(ReminderReceiver.completeTask).setData(Uri.fromParts("tabula", line.id.uuidString, null))
                        .addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
                )),
                Alignment.Center,
            ) { Symbol(AppSymbol.notCompleted.rawValue, 22.dp, WidgetColor.secondaryIcon) }
            TaskRow(line, GlanceModifier.defaultWeight().fillMaxHeight().clickable(open(context, line.link)).semantics { contentDescription = line.accessibilityLabel })
        }
    }
    if (hidden > 0) WText(moreText(hidden), 11, GlanceModifier.padding(start = listInset), color = WidgetColor.secondary)
}

/** Badge, title, due text, priority. */
@Composable
internal fun TaskRow(line: HomeworkDisplay.TaskLine, modifier: GlanceModifier = GlanceModifier.fillMaxWidth().padding(top = 3.dp)) =
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        val subject = line.subject
        if (subject != null) Badge(subject, 20) else Symbol(AppSymbol.task.rawValue, 20.dp, WidgetColor.secondaryIcon)
        Column(GlanceModifier.defaultWeight().padding(start = 6.dp)) {
            WText(line.title, 12, weight = FontWeight.Bold)
            DueText(line)
        }
        if (line.isHighPriority) Symbol(AppSymbol.priorityHigh.rawValue, 13.dp)
    }

/** The word and the shape carry "overdue", not the red alone. */
@Composable
private fun DueText(line: HomeworkDisplay.TaskLine) =
    if (line.isOverdue) Row(verticalAlignment = Alignment.CenterVertically) {
        Symbol(AppSymbol.overdue.rawValue, 13.dp, WidgetColor.correction)
        WText(line.dueText, 11, GlanceModifier.padding(start = 5.dp), FontWeight.Bold)
    } else WText(line.dueText, 11, color = WidgetColor.secondary)

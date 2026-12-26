package sk.simondev.tabula.widgets

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceModifier
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.logic.widgets.*
import java.time.Instant
import java.time.ZoneId

/** *Next exam*, with a countdown that gets more precise as it nears. */
object NextExamWidget : TabulaWidget(NextExamWidgetReceiver::class.java) {
    override fun nextDate(snapshot: WidgetSnapshot?, now: Instant, zone: ZoneId): Instant = ExamPlanner.plan(snapshot, now, zone).let { plan ->
        val countdownTo = when (val phase = (plan.entries[0].state as? ExamState.Today)?.phase) {
            is ExamState.Phase.BeforeStart -> phase.start
            is ExamState.Phase.InProgress -> phase.end
            else -> null
        }
        nextRedraw(now, plan.entries.map { it.date }, plan.reloadDate, countdownTo)
    }

    @Composable
    override fun Content(scene: WidgetScene, size: DpSize) {
        val plan = ExamPlanner.plan(scene.snapshot, scene.now, scene.zone)
        val context = scene.context(plan.context)
        val renderer = scene.renderer(context)
        val display = ExamPresenter(renderer, context).display(plan.entries[0])
        val family = widgetFamily(size).let { if (it.isAccessory) it else WidgetFamilyKind.systemSmall }
        Gated(scene, family, renderer, display.link, display.accessibilityLabel) { ExamView(scene, display, family, size) }
    }
}

@Composable
internal fun ExamView(scene: WidgetScene, display: ExamDisplay, family: WidgetFamilyKind, size: DpSize) = when (family) {
    WidgetFamilyKind.accessoryCircular -> when (val kind = display.kind) {
        is ExamDisplay.Kind.Exam -> LabelOverValue({ Symbol(kind.info.escalation.symbolName, 14.dp) }, kind.info.circularValue)
        is ExamDisplay.Kind.Empty -> Symbol(AppSymbol.exam.rawValue, 26.dp)
        is ExamDisplay.Kind.NotAvailable -> Symbol(AppSymbol.date.rawValue, 26.dp)
    }
    WidgetFamilyKind.accessoryRectangular, WidgetFamilyKind.accessoryInline -> Column {
        when (val kind = display.kind) {
            is ExamDisplay.Kind.Exam -> {
                val info = kind.info
                WText(info.subject?.name ?: info.title, 17, weight = FontWeight.Bold)
                if (family == WidgetFamilyKind.accessoryRectangular) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Symbol(info.escalation.symbolName, 18.dp)
                        Spacer(GlanceModifier.width(5.dp))
                        val countdown = info.countdown
                        if (countdown != null) Countdown(scene, countdown, 16, CountdownLayout.Inline) else WText(info.whenText, 16, weight = FontWeight.Bold)
                    }
                    WText(info.rectangularLine, 12)
                }
            }
            is ExamDisplay.Kind.Empty -> { WText(kind.title, 17, weight = FontWeight.Bold); WText(kind.detail, 12, maxLines = 2) }
            is ExamDisplay.Kind.NotAvailable -> { WText(kind.title, 17, weight = FontWeight.Bold); WText(kind.detail, 12, maxLines = 2) }
        }
    }
    else -> when (val kind = display.kind) {
        is ExamDisplay.Kind.Exam -> SmallExam(scene, display, kind.info, isLow = size.height < 150.dp)
        is ExamDisplay.Kind.Empty -> Message(AppSymbol.exam.rawValue, kind.title, kind.detail, isWide = false)
        is ExamDisplay.Kind.NotAvailable -> Message(AppSymbol.date.rawValue, kind.title, kind.detail, isWide = false)
    }
}

@Composable
private fun SmallExam(scene: WidgetScene, display: ExamDisplay, info: ExamDisplay.Info, isLow: Boolean) = Column(GlanceModifier.fillMaxSize()) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val subject = info.subject
        if (subject != null) Badge(subject, 22) else Symbol(AppSymbol.exam.rawValue, 22.dp)
        WText(subject?.name ?: display.title, 12, GlanceModifier.padding(start = 6.dp), FontWeight.Bold, WidgetColor.secondary)
    }
    Gap(3.dp)
    WText(info.title, 15, weight = FontWeight.Bold, maxLines = if (isLow) 1 else 2)
    WText(info.smallLine, 12, color = WidgetColor.secondary, maxLines = if (isLow || info.countdown != null) 1 else 2)
    Spacer(GlanceModifier.defaultWeight())
    val countdown = info.countdown
    if (countdown != null) {
        if (!isLow) WText(info.whenText, 11, weight = FontWeight.Bold, color = WidgetColor.secondary)
        Countdown(scene, countdown, 20)
    } else Row(verticalAlignment = Alignment.CenterVertically) {
        Symbol(info.escalation.symbolName, 22.dp)
        Spacer(GlanceModifier.width(8.dp))
        WText(info.whenText, 20, weight = FontWeight.Bold)
    }
}

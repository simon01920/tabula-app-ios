package sk.simondev.tabula.debug

import android.app.Notification
import android.content.Context
import android.content.res.Configuration
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import sk.simondev.tabula.core.entitlements.Tier
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.IcuTextFormats
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.logic.widgets.*
import sk.simondev.tabula.widgets.*

// The widget gallery (`widgets.gallery…`, routes and pages as in WidgetGallery.swift): the real Glance widgets, drawn as RemoteViews like a launcher
// does, at the iPhone's sizes and with a fixed clock.

enum class GalleryPage { Daytime, Evening, Pro, Today, Homework, Exam }

@Composable
fun WidgetGallery(page: GalleryPage) {
    val model = appModel
    val samples = remember { WidgetGallerySamples(model.environment.locale()) }
    GalleryScroll {
        when (page) {
            GalleryPage.Daytime -> { NowNextScene(samples, samples.lesson); NowNextScene(samples, samples.inBreak) }
            GalleryPage.Evening -> { NowNextScene(samples, samples.after); NowNextScene(samples, samples.holiday) }
            GalleryPage.Pro -> ProPage(samples)
            GalleryPage.Today -> {
                val lesson = remember { samples.lesson }
                Caption("Medium · during a lesson"); Home(samples, TodayWidget, lesson, medium)
                Caption("Medium · after school (tomorrow)"); Home(samples, TodayWidget, samples.after, medium)
                Caption("Large · during a lesson"); Home(samples, TodayWidget, lesson, large)
            }
            GalleryPage.Homework -> {
                val lesson = remember { samples.lesson }
                Caption("Small · top task (overdue) · all done")
                Pair { Home(samples, HomeworkWidget, lesson, small); Home(samples, HomeworkWidget, samples.empty, small) }
                Caption("Medium"); Home(samples, HomeworkWidget, lesson, medium)
                Caption("Large"); Home(samples, HomeworkWidget, lesson, large)
            }
            GalleryPage.Exam -> {
                val soon = remember { samples.lesson }
                val day = remember { samples.examDay }
                Caption("Small · in 9 days · exam day (countdown)")
                Pair { Home(samples, NextExamWidget, soon, small); Home(samples, NextExamWidget, day, small) }
                Caption("One row · rectangular")
                Pair { Lock(samples, NextExamWidget, soon, rectangular); Lock(samples, NextExamWidget, day, rectangular) }
                Caption("One cell · circular · free-tier gate")
                Pair { Lock(samples, NextExamWidget, soon, circular); Lock(samples, NextExamWidget, day, circular); Lock(samples, NextExamWidget, samples.freeTier, rectangular) }
                Caption("Small · no exam · Open Tabula")
                Pair { Home(samples, NextExamWidget, samples.empty, small); Home(samples, NextExamWidget, null, small) }
            }
        }
    }
}

private val small = DpSize(170.dp, 170.dp)
private val medium = DpSize(364.dp, 170.dp)
private val large = DpSize(364.dp, 382.dp)
private val rectangular = DpSize(172.dp, 76.dp)
private val circular = DpSize(76.dp, 76.dp)
private val inline = DpSize(257.dp, 26.dp)

@Composable
private fun NowNextScene(samples: WidgetGallerySamples, scene: WidgetGalleryScene) {
    val formatter = TimetableFormatter(appModel.environment.locale(), scene.snapshot.hourCycle, samples.zone, IcuTextFormats)
    val local = samples.context.local(scene.date)
    Caption("${scene.title} · ${formatter.date(local.date, TimetableFormatter.DateStyle.dayMonth)} ${formatter.time(local.time)}")
    Pair {
        Home(samples, NowNextWidget, scene, small)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Lock(samples, NowNextWidget, scene, rectangular); Lock(samples, NowNextWidget, scene, circular) }
    }
    Home(samples, NowNextWidget, scene, medium)
    Lock(samples, NowNextWidget, scene, inline)
}

@Composable
private fun ProPage(samples: WidgetGallerySamples) {
    val free = remember { samples.freeTier }
    Caption("Free tier: small stays, one-row sizes gated")
    Pair {
        Home(samples, NowNextWidget, free, small)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Lock(samples, NowNextWidget, free, rectangular); Lock(samples, NowNextWidget, free, circular) }
    }
    Lock(samples, NowNextWidget, free, inline)
    Caption("Open Tabula: no snapshot · no timetable · outdated")
    val outdated = WidgetGalleryScene("", free.snapshot.copy(tier = Tier.pro), free.date.plusSeconds(60L * 86400))
    Pair {
        Home(samples, NowNextWidget, null, small)
        Home(samples, NowNextWidget, WidgetGalleryScene("", free.snapshot.copy(hasTimetable = false), free.date), small)
    }
    Lock(samples, NowNextWidget, outdated, rectangular)
}

@Composable
internal fun GalleryScroll(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxSize().background(if (LocalTraits.current.isDark) Color(0xFF1A1A1B) else Color(0xFFEAEAEA)).systemBarsPadding()
        .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
    Arrangement.spacedBy(6.dp), content = content,
)

@Composable
internal fun Caption(text: String) = Text(text, Modifier.padding(top = 2.dp), Font.caption.semibold(), Color.secondary)

@Composable
private fun Pair(content: @Composable () -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { content() }

@Composable
private fun Home(samples: WidgetGallerySamples, widget: TabulaWidget, scene: WidgetGalleryScene?, size: DpSize) {
    // Lists with checkboxes bring their own inset at the start, as on the Home Screen.
    val isList = widget == HomeworkWidget && size != small
    WidgetBox(samples, widget, scene, size, LocalTraits.current.isDark, Modifier.size(size.width, size.height).background(Color.systemBackground, ContinuousShape(22.dp))
        .padding(start = if (isList) 5.dp else 16.dp, top = 16.dp, end = 16.dp, bottom = 16.dp))
}

@Composable
private fun Lock(samples: WidgetGallerySamples, widget: TabulaWidget, scene: WidgetGalleryScene?, size: DpSize) =
    WidgetBox(samples, widget, scene, size, isDark = true, Modifier.size(size.width, size.height)
        .background(Color(0xFF1F1F1F), ContinuousShape(if (size == circular) 38.dp else 12.dp)).padding(if (size == inline) 2.dp else 4.dp))

@OptIn(ExperimentalGlanceRemoteViewsApi::class)
@Composable
private fun WidgetBox(samples: WidgetGallerySamples, widget: TabulaWidget, scene: WidgetGalleryScene?, size: DpSize, isDark: Boolean, modifier: Modifier) {
    val base = l10nContext
    val context = remember(isDark) {
        base.createConfigurationContext(Configuration(base.resources.configuration).apply {
            uiMode = uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or if (isDark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        })
    }
    var views by remember { mutableStateOf<RemoteViews?>(null) }
    LaunchedEffect(Unit) {
        val drawn = WidgetScene(scene?.snapshot, scene?.date ?: samples.lessonAt, samples.zone, widgetLookup(context), isGallery = true)
        views = GlanceRemoteViews().compose(context, size) { widget.Content(drawn, size) }.remoteViews
    }
    Box(modifier) { views?.let { RemoteViewsBox(it, context) } }
}

@Composable
private fun RemoteViewsBox(views: RemoteViews, context: Context) =
    AndroidView({ FrameLayout(context) }, Modifier.fillMaxSize()) { it.removeAllViews(); it.addView(views.apply(context, it)) }

/** The live updates as Android draws them: the expanded notification, and what the status-bar chip says. */
@Composable
fun LiveUpdateGallery(exams: Boolean) {
    val model = appModel
    val context = LocalContext.current
    val samples = remember { WidgetGallerySamples(model.environment.locale()) }
    val presenter = { state: LiveActivityStyle -> LiveActivityPresenter(state, model.environment.catalogLookup, IcuTextFormats) }
    fun sources(at: java.time.Instant) = LiveActivitySources.of(
        WidgetSnapshotBuilder.make(samples.database, at, samples.context, Tier.pro, model.environment.locale(), null), samples.database, at, samples.context,
    )
    fun lesson(at: java.time.Instant): LiveActivityDisplay = sources(at).let { source ->
        val day = source.lessonDays.first()
        val index = LiveActivityTimeline.currentIndex(day.lessons, at) ?: day.lessons.size
        presenter(source.style).lesson(LessonActivityAttributes.ContentState(day.lessons, index, at >= day.lastEnd, source.style), at)
    }
    fun exam(at: java.time.Instant): LiveActivityDisplay = sources(at).let { source ->
        val exam = source.exams.first { it.day == samples.examDate }
        presenter(source.style).exam(ExamActivityAttributes.ContentState(exam.title, exam.subject, exam.room, exam.start, exam.end, false, source.style), exam.id, at)
    }
    val scenes = if (exams) listOf(
        Triple("Exam day, before the exam", samples.at(samples.examDate, 8, 30), ::exam), Triple("Exam in progress", samples.at(samples.examDate, 10, 20), ::exam),
        Triple("After the last lesson", samples.afterAt, ::lesson),
    ) else listOf(Triple("Lesson in progress", samples.lessonAt, ::lesson), Triple("In a break", samples.breakAt, ::lesson))
    GalleryScroll {
        for ((title, date, make) in scenes) {
            val display = make(date)
            val notification = liveNotification(context, "gallery", display, date)
            Caption("$title · chip: ${notification.extras.getCharSequence("android.shortCriticalText") ?: "–"}")
            Box(Modifier.fillMaxWidth().background(Color.systemBackground, ContinuousShape(24.dp)).padding(12.dp)) {
                AndroidView({ FrameLayout(it) }, Modifier.fillMaxWidth()) { frame ->
                    frame.removeAllViews()
                    frame.addView(Notification.Builder.recoverBuilder(context, notification).createBigContentView().apply(context, frame))
                }
            }
        }
    }
}

/** Puts the real widgets on the Home Screen without dragging them out of the launcher's picker. */
@Composable
fun PinWidgets() {
    val context = LocalContext.current
    GalleryScroll {
        for (receiver in listOf(NowNextWidgetReceiver::class, TodayWidgetReceiver::class, HomeworkWidgetReceiver::class, NextExamWidgetReceiver::class)) {
            Button("Pin ${receiver.simpleName}", {
                android.appwidget.AppWidgetManager.getInstance(context).requestPinAppWidget(android.content.ComponentName(context, receiver.java), null, null)
            })
        }
    }
}

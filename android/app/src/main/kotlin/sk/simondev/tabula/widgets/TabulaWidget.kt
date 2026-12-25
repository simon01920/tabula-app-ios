package sk.simondev.tabula.widgets

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.core.content.edit
import androidx.glance.GlanceId
import androidx.glance.LocalSize
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import sk.simondev.tabula.BuildConfig
import sk.simondev.tabula.environment.deviceLocale
import sk.simondev.tabula.environment.devicePreferences
import sk.simondev.tabula.l10n.catalogText
import sk.simondev.tabula.l10n.l10n
import sk.simondev.tabula.logic.formatting.CatalogArgument
import sk.simondev.tabula.logic.formatting.CatalogLookup
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.reminders.ItemLink
import sk.simondev.tabula.logic.widgets.*
import java.time.Instant
import java.time.ZoneId

/** What the four widgets share: they read only the snapshot file, never the timetable, and draw what the planner says for this moment. */
abstract class TabulaWidget(private val receiver: Class<out GlanceAppWidgetReceiver>) : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    /** When this widget has to be drawn again. */
    abstract fun nextDate(snapshot: WidgetSnapshot?, now: Instant, zone: ZoneId): Instant

    @Composable
    abstract fun Content(scene: WidgetScene, size: DpSize)

    fun placedIds(context: Context): List<Int> = AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, receiver)).toList()

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        provideContent {
            val revision by WidgetRedraw.revision.collectAsState()
            val scene = remember(revision) {
                scene(context, WidgetSnapshotStore.read(context.filesDir)?.selecting(WidgetChoices.timetableID(context, appWidgetId)))
            }
            Content(scene, LocalSize.current)
        }
    }

    /** The widget picker (Android 15 and later): a lesson in progress now, in the user's language. */
    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        val now = Instant.now()
        val snapshot = WidgetPreviewSample.snapshot(now, ZoneId.systemDefault(), deviceLocale(context)) { context.l10n(it) }
        provideContent { Content(scene(context, snapshot), LocalSize.current) }
    }

    private fun scene(context: Context, snapshot: WidgetSnapshot?) = WidgetScene(snapshot, Instant.now(), ZoneId.systemDefault(), widgetLookup(context))

    companion object {
        val all: List<TabulaWidget> get() = listOf(NowNextWidget, TodayWidget, HomeworkWidget, NextExamWidget)

        /** Publishes the picker previews once per app version and language (Android limits how often). */
        suspend fun publishPreviews(context: Context) {
            if (Build.VERSION.SDK_INT < 35) return
            val key = "${BuildConfig.VERSION_CODE} ${deviceLocale(context).toLanguageTag()}"
            if (context.devicePreferences.getString("widget.previews", null) == key) return
            val manager = GlanceAppWidgetManager(context)
            val results = try {
                listOf(
                    manager.setWidgetPreviews(NowNextWidgetReceiver::class), manager.setWidgetPreviews(TodayWidgetReceiver::class),
                    manager.setWidgetPreviews(HomeworkWidgetReceiver::class), manager.setWidgetPreviews(NextExamWidgetReceiver::class),
                )
            } catch (error: Exception) {
                return Unit.also { Log.w("Tabula", "widget previews", error) }   // the picker then shows the picture from the APK
            }
            if (results.all { it == GlanceAppWidgetManager.SET_WIDGET_PREVIEWS_RESULT_SUCCESS }) context.devicePreferences.edit { putString("widget.previews", key) }
        }
    }
}

/** Catalog texts in the app's language. */
internal fun widgetLookup(context: Context) = CatalogLookup { key, arguments ->
    context.catalogText(key, *arguments.map { if (it is CatalogArgument.Integer) it.value else (it as CatalogArgument.Text).value }.toTypedArray<Any>())
}

/** The widget, or the Pro placeholder for a gated size. "Open Tabula" is never gated. */
@Composable
internal fun Gated(scene: WidgetScene, family: WidgetFamilyKind, renderer: LocalizedTextRenderer, link: ItemLink, label: String?, content: @Composable () -> Unit) {
    if (WidgetProGate.decision(family, scene.snapshot) == WidgetGateDecision.Allowed) return Card(scene, family, link, label, content)
    val (title, short) = WidgetUnavailableText.pro(renderer)
    Card(scene, family, ItemLink.Today, title) { ProPlaceholder(family, title, short) }
}

abstract class TabulaWidgetReceiver(final override val glanceAppWidget: TabulaWidget) : GlanceAppWidgetReceiver() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        WidgetRedraw.arm(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        WidgetChoices.remove(context, appWidgetIds)
    }
}

class NowNextWidgetReceiver : TabulaWidgetReceiver(NowNextWidget)
class TodayWidgetReceiver : TabulaWidgetReceiver(TodayWidget)
class HomeworkWidgetReceiver : TabulaWidgetReceiver(HomeworkWidget)
class NextExamWidgetReceiver : TabulaWidgetReceiver(NextExamWidget)

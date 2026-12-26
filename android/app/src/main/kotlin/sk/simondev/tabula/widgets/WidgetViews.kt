package sk.simondev.tabula.widgets

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.RemoteViews
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.action.clickable
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.*
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import sk.simondev.tabula.MainActivity
import sk.simondev.tabula.R
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.SubjectSummary
import sk.simondev.tabula.design.drawable
import sk.simondev.tabula.environment.IcuTextFormats
import sk.simondev.tabula.logic.formatting.CatalogLookup
import sk.simondev.tabula.logic.formatting.CountdownFormat
import sk.simondev.tabula.logic.reminders.ItemLink
import sk.simondev.tabula.logic.routing.ItemLinkURL
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.logic.theme.ColorToken
import sk.simondev.tabula.logic.theme.DesignTokens
import sk.simondev.tabula.logic.widgets.*
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** What a widget draws from. */
class WidgetScene(
    val snapshot: WidgetSnapshot?, val now: Instant, val zone: ZoneId, val lookup: CatalogLookup,
    /** Fixed clock and no frame of its own (debug gallery). */
    val isGallery: Boolean = false,
) {
    fun context(planned: CalendarContext?) = planned ?: CalendarContext(zone, Weekday.monday)
    fun renderer(context: CalendarContext) = NowNextPresenter.renderer(snapshot, context, lookup, IcuTextFormats)
}

/**
 * The iOS size a widget of this many dp shows. One row of cells takes the place of the Lock Screen sizes. A 2 x 2 is small, 4 x 2 medium, 4 x 4 large;
 * launchers differ, so the borders lie between them.
 */
fun widgetFamily(size: DpSize): WidgetFamilyKind = when {
    size.height < 48.dp -> WidgetFamilyKind.accessoryInline
    size.height < 110.dp -> if (size.width < 110.dp) WidgetFamilyKind.accessoryCircular else WidgetFamilyKind.accessoryRectangular
    size.width < 250.dp -> WidgetFamilyKind.systemSmall
    size.height < 270.dp -> WidgetFamilyKind.systemMedium
    else -> WidgetFamilyKind.systemLarge
}

internal val WidgetFamilyKind.isAccessory get() =
    this == WidgetFamilyKind.accessoryCircular || this == WidgetFamilyKind.accessoryRectangular || this == WidgetFamilyKind.accessoryInline

internal object WidgetColor {
    val surface = ColorProvider(Color.White, Color.Black)
    val primary = ColorProvider(Color.Black, Color.White)
    val secondary = ColorProvider(Color(0xFF3C3C43).copy(alpha = .6f), Color(0xFFEBEBF5).copy(alpha = .6f))
    /** [secondary] on the surface, for icons: a tint loses its alpha. */
    val secondaryIcon = ColorProvider(Color(0xFF8A8A8E), Color(0xFF8D8D93))
    /** Ended lessons: half as strong. */
    val pastPrimary = ColorProvider(Color.Black.copy(alpha = .5f), Color.White.copy(alpha = .5f))
    val pastSecondary = ColorProvider(Color(0xFF3C3C43).copy(alpha = .45f), Color(0xFFEBEBF5).copy(alpha = .4f))
    val track = ColorProvider(Color(0x1F767680), Color(0x3D767680))
    val ink = of(DesignTokens.ink)
    val correction = of(DesignTokens.correction)

    private fun of(token: ColorToken) = ColorProvider(Color(token.light.argb), Color(token.dark.argb))
}

// Pieces

@Composable
internal fun WText(
    text: String, size: Int, modifier: GlanceModifier = GlanceModifier, weight: FontWeight = FontWeight.Normal,
    color: ColorProvider = WidgetColor.primary, maxLines: Int = 1, isCancelled: Boolean = false,
) = Text(
    text, modifier, TextStyle(color, size.sp, weight, textDecoration = if (isCancelled) TextDecoration.LineThrough else null), maxLines,
)

@Composable
internal fun Symbol(name: String, size: Dp, color: ColorProvider = WidgetColor.primary, modifier: GlanceModifier = GlanceModifier) =
    Image(ImageProvider(symbolDrawable(name)), null, modifier = modifier.size(size), colorFilter = ColorFilter.tint(color))

@DrawableRes
private fun symbolDrawable(name: String) = AppSymbol.drawable(name) ?: AppSymbol.drawable("calendar")!!

@Composable
internal fun Badge(subject: SubjectSummary, size: Int, isPast: Boolean = false) =
    Image(ImageProvider(subjectBadge(LocalContext.current, subject, size.toFloat())), null, modifier = GlanceModifier.size(size.dp), alpha = if (isPast) .5f else 1f)

@Composable
internal fun Marker(label: String) = Image(ImageProvider(nowMarker(LocalContext.current, label)), null)

/** A widget's surface; one tap target and one TalkBack sentence, unless [label] is null (lists: every row has its own). */
@Composable
internal fun Card(scene: WidgetScene, family: WidgetFamilyKind, link: ItemLink, label: String?, content: @Composable () -> Unit) {
    var modifier = GlanceModifier.fillMaxSize()
    if (!scene.isGallery) {
        modifier = modifier.appWidgetBackground().background(WidgetColor.surface).clickable(open(LocalContext.current, link))
        modifier = if (family == WidgetFamilyKind.accessoryCircular) modifier.cornerRadius(100.dp).padding(6.dp)
        else modifier.cornerRadius(android.R.dimen.system_app_widget_background_radius)
            .padding(start = if (family.isAccessory) 14.dp else if (label == null) 16.dp - listInset else 16.dp, end = 14.dp, top = if (family.isAccessory) 6.dp else 14.dp, bottom = if (family.isAccessory) 6.dp else 14.dp)
    }
    if (label != null) modifier = modifier.semantics { contentDescription = label }
    Box(modifier, if (family == WidgetFamilyKind.accessoryCircular || family == WidgetFamilyKind.accessoryInline) Alignment.Center else Alignment.CenterStart) { content() }
}

internal fun open(context: Context, link: ItemLink) =
    actionStartActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ItemLinkURL.url(link)), context, MainActivity::class.java))

/** "24:59 left", counting by itself under an hour; from an hour on "1 h 30 min", drawn again every minute. */
@Composable
internal fun Countdown(scene: WidgetScene, countdown: WidgetCountdown, size: Int, layout: CountdownLayout = CountdownLayout.Stacked, seconds: Boolean = true) {
    val context = LocalContext.current
    val ticks = seconds && countdown.mode == WidgetCountdown.Mode.timer
    @Composable
    fun Value() {
        if (ticks && !scene.isGallery) {
            val base = SystemClock.elapsedRealtime() + Duration.between(Instant.now(), countdown.end).toMillis()
            // Glance has no ticking text.
            AndroidRemoteViews(RemoteViews(context.packageName, R.layout.widget_chronometer).apply {
                setTextViewTextSize(R.id.widget_digits, TypedValue.COMPLEX_UNIT_SP, size.toFloat())
                // In a column as wide as the column: Android 16 would cut it to the width of the text next to it.
                if (layout != CountdownLayout.Inline) setViewLayoutWidth(R.id.widget_digits, ViewGroup.LayoutParams.MATCH_PARENT.toFloat(), TypedValue.COMPLEX_UNIT_PX)
                if (layout == CountdownLayout.ValueOnly) setInt(R.id.widget_digits, "setGravity", Gravity.CENTER_HORIZONTAL)
                setChronometer(R.id.widget_digits, base, null, true)
                setChronometerCountDown(R.id.widget_digits, true)
            })
        } else {
            val from = maxOf(scene.now, countdown.start)
            WText(if (ticks) CountdownFormat.string(Duration.between(from, countdown.end).toMillis() / 1000.0) else countdown.durationText, size, weight = FontWeight.Bold)
        }
    }
    when (layout) {
        CountdownLayout.Stacked -> Column(GlanceModifier.fillMaxWidth()) { Value(); WText(countdown.unitLabel, 11, color = WidgetColor.secondary) }
        CountdownLayout.Inline -> Row(verticalAlignment = Alignment.Bottom) {
            Value()
            WText(countdown.unitLabel, 11, GlanceModifier.padding(start = 4.dp, bottom = 2.dp), color = WidgetColor.secondary)
        }
        CountdownLayout.ValueOnly -> Value()
    }
}

internal enum class CountdownLayout { Stacked, Inline, ValueOnly }

@Composable
internal fun Progress(value: Double) =
    LinearProgressIndicator(value.toFloat(), GlanceModifier.fillMaxWidth().height(4.dp), WidgetColor.ink, WidgetColor.track)

/** One compact lesson row: badge, name, "when · room". */
@Composable
internal fun LessonRow(line: NowNextDisplay.LessonLine, separator: String, modifier: GlanceModifier = GlanceModifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    Badge(line.subject, 18)
    Column(GlanceModifier.padding(start = 6.dp)) {
        WText(line.name, 12, weight = FontWeight.Bold)
        WText(listOfNotNull(line.whenText, line.room).joinToString(separator), 11, color = WidgetColor.secondary)
    }
}

/** Icon, title, detail: "Open Tabula", "All done", "No upcoming exams". */
@Composable
internal fun Message(symbol: String, title: String, detail: String, isWide: Boolean) {
    @Composable
    fun Texts() {
        WText(title, 17, weight = FontWeight.Bold, maxLines = 2)
        WText(detail, 12, color = WidgetColor.secondary, maxLines = if (isWide) 3 else 4)
    }
    if (isWide) Row(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        Symbol(symbol, 34.dp, WidgetColor.ink)
        Column(GlanceModifier.padding(start = 10.dp)) { Texts() }
    } else Column(GlanceModifier.fillMaxSize()) {
        Symbol(symbol, 24.dp, WidgetColor.ink, GlanceModifier.padding(bottom = 3.dp))
        Texts()
    }
}

/** "Available in Tabula Pro" in place of a gated size (never an empty or removed widget). */
@Composable
internal fun ProPlaceholder(family: WidgetFamilyKind, title: String, short: String) {
    val lock = AppSymbol.proLocked.rawValue
    if (family == WidgetFamilyKind.accessoryCircular) Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Symbol(lock, 16.dp)
        WText(short, 11, weight = FontWeight.Bold)
    } else Row(verticalAlignment = Alignment.CenterVertically) {
        Symbol(lock, if (family == WidgetFamilyKind.accessoryInline) 16.dp else 22.dp)
        WText(title, if (family == WidgetFamilyKind.accessoryInline) 15 else 17, GlanceModifier.padding(start = 8.dp), FontWeight.Bold, maxLines = if (family == WidgetFamilyKind.accessoryInline) 1 else 3)
    }
}

/** The small round size: a word over a value. */
@Composable
internal fun LabelOverValue(label: @Composable () -> Unit, value: String) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    label()
    WText(value, if (value.length > 5) 13 else 17, weight = FontWeight.Bold)
}

@Composable
internal fun Gap(height: Dp) = Spacer(GlanceModifier.height(height))

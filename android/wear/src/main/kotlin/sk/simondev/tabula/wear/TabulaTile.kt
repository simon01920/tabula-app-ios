package sk.simondev.tabula.wear

import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.TypeBuilders
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicDuration
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicInstant
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicInt32
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicString
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import android.util.Log
import androidx.concurrent.futures.CallbackToFutureAdapter
import com.google.common.util.concurrent.ListenableFuture
import sk.simondev.tabula.design.drawable
import sk.simondev.tabula.logic.theme.DesignTokens
import sk.simondev.tabula.logic.widgets.WidgetTimelinePlanner
import java.time.Instant

/**
 * The Apple Watch's Smart Stack card (the rectangular family) as a Wear OS tile: countdown, "SJL · 214", the next lesson. The timeline has the
 * planner's entries; the countdown is a dynamic expression the watch computes itself (static before Wear OS 4).
 */
class NowNextTile : TileService() {
    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        Log.d("Tabula", "tile requested")
        val planned = plannedContent(this, WatchCache.read(filesDir), Instant.now())
        val timeline = TimelineBuilders.Timeline.Builder()
        validities(planned.map { it.first }).zip(planned) { (start, end), (_, content) ->
            timeline.addTimelineEntry(
                TimelineBuilders.TimelineEntry.Builder()
                    .setValidity(TimelineBuilders.TimeInterval.Builder().setStartMillis(start.toEpochMilli()).setEndMillis(end.toEpochMilli()).build())
                    .setLayout(LayoutElementBuilders.Layout.Builder().setRoot(tileLayout(content, packageName)).build())
                    .build(),
            )
        }
        return done(
            TileBuilders.Tile.Builder().setResourcesVersion(RESOURCES)
                .setFreshnessIntervalMillis(WidgetTimelinePlanner.maxReloadInterval.toMillis())
                .setTileTimeline(timeline.build())
                .build(),
        )
    }

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        done(ResourceBuilders.Resources.Builder().setVersion(RESOURCES).build())

    private fun <T> done(value: T): ListenableFuture<T> = CallbackToFutureAdapter.getFuture { it.set(value); "tile" }

    private companion object {
        const val RESOURCES = "1"
    }
}

private const val WHITE = 0xFFFFFFFF.toInt()
private const val GREY = 0xFF8E8E93.toInt()

/** Three centred lines; a tap opens the watch app. */
internal fun tileLayout(content: ComplicationContent, packageName: String): LayoutElementBuilders.LayoutElement {
    val ink = DesignTokens.ink.dark.argb
    val column = LayoutElementBuilders.Column.Builder().setWidth(expand())
    content.lesson?.let { column.addContent(countdown(content, it.endInclusive, ink)) }
        ?: content.longTitle?.let { column.addContent(text(it, 18f, ink, bold = true, lines = 3)) }
    column.addContent(text(content.longText, 16f, WHITE, bold = content.lesson != null, lines = 3))
    content.after?.let { column.addContent(text(it, 14f, GREY, bold = false, lines = 2)) }
    val open = ActionBuilders.LaunchAction.Builder().setAndroidActivity(
        ActionBuilders.AndroidActivity.Builder().setPackageName(packageName).setClassName(WatchActivity::class.java.name).build(),
    ).build()
    return LayoutElementBuilders.Box.Builder().setWidth(expand()).setHeight(expand())
        .setModifiers(
            ModifiersBuilders.Modifiers.Builder()
                .setClickable(ModifiersBuilders.Clickable.Builder().setId("open").setOnClick(open).build())
                .setPadding(ModifiersBuilders.Padding.Builder().setStart(dp(20f)).setEnd(dp(20f)).build())
                .setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription(TypeBuilders.StringProp.Builder(content.description).build()).build())
                .build(),
        )
        .addContent(column.build())
        .build()
}

/** "24:59 left"; from an hour on whole minutes ("90 min left"), never seconds. */
private fun countdown(content: ComplicationContent, end: Instant, color: Int): LayoutElementBuilders.LayoutElement {
    val minutes = content.minutesTemplate
    // Rounded up like every countdown of the app: 20 s left still is "1 min".
    val target = DynamicInstant.withSecondsPrecision(if (minutes == null) end else end.plusSeconds(59))
    val left: DynamicDuration = DynamicInstant.platformTimeWithSecondsPrecision().durationUntil(target)
    val value = if (minutes == null) {
        val twoDigits = DynamicInt32.IntFormatter.Builder().setMinIntegerDigits(2).build()
        left.toIntMinutes().format().concat(DynamicString.constant(":")).concat(left.secondsPart.format(twoDigits))
    } else wrap(minutes, "7771", left.toIntMinutes().format())
    val template = content.countdownTemplate ?: "^1"
    val widest = template.replace("^1", if (minutes == null) "00:00" else minutes.replace("7771", "000"))
    return LayoutElementBuilders.Text.Builder()
        .setText(TypeBuilders.StringProp.Builder(content.longTitle.orEmpty()).setDynamicValue(wrap(template, "^1", value)).build())
        .setLayoutConstraintsForDynamicText(TypeBuilders.StringLayoutConstraint.Builder(widest).build())
        .setFontStyle(font(22f, color, bold = true))
        .build()
}

/** [template] with its [slot] replaced by the live [value]. */
private fun wrap(template: String, slot: String, value: DynamicString): DynamicString =
    DynamicString.constant(template.substringBefore(slot)).concat(value).concat(DynamicString.constant(template.substringAfter(slot, "")))

private fun text(value: String, size: Float, color: Int, bold: Boolean, lines: Int) = LayoutElementBuilders.Text.Builder()
    .setText(value).setMaxLines(lines).setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE)
    .setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_CENTER).setFontStyle(font(size, color, bold)).build()

private fun font(size: Float, color: Int, bold: Boolean) = LayoutElementBuilders.FontStyle.Builder().setSize(sp(size)).setColor(argb(color))
    .setWeight(if (bold) LayoutElementBuilders.FONT_WEIGHT_BOLD else LayoutElementBuilders.FONT_WEIGHT_NORMAL).build()

package sk.simondev.tabula.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.logic.theme.LessonTileStyle

private val rainbow = listOf(0xFFFF3B30, 0xFFFFCC00, 0xFF34C759, 0xFF00C7BE, 0xFF007AFF, 0xFFAF52DE, 0xFFFF2D55, 0xFFFF3B30).map { Color(it) }

/** `ColorPicker(selection:supportsOpacity: false)`: a row with a colour well; opens a sheet with grid, spectrum and sliders. */
@Composable
fun ColorPicker(label: String, color: ColorValue, onChange: (ColorValue) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    LabeledContent(label, modifier) {
        Box(Modifier.size(44.dp, 28.dp).clickable(null, null, role = Role.Button) { open = true }.semantics { contentDescription = "$label, ${color.hexString}" }, Alignment.CenterEnd) {
            Canvas(Modifier.size(28.dp)) {
                drawCircle(Brush.sweepGradient(rainbow), style = Stroke(3.dp.toPx()), radius = size.minDimension / 2 - 1.5.dp.toPx())
                drawCircle(Color(color), radius = size.minDimension / 2 - 5.dp.toPx())
            }
        }
    }
    Sheet(open, { open = false }, listOf(Detent.Medium, Detent.Large)) { ColorPanel(label, color, onChange) { open = false } }
}

@Composable
private fun ColorPanel(title: String, color: ColorValue, onChange: (ColorValue) -> Unit, onClose: () -> Unit) {
    var mode by remember { mutableIntStateOf(0) }
    val names = listOf(l10n("system.color.grid"), l10n("system.color.spectrum"), l10n("system.color.sliders"))
    NavigationPage(title, trailing = { SheetCloseButton(onClose) }) {
        ScrollView(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp, vertical = 12.dp), spacing = 20.dp) {
            SegmentedPicker(listOf(0, 1, 2), mode, { mode = it }) { names[it] }
            when (mode) { 0 -> ColorGrid(color, onChange); 1 -> Spectrum(color, onChange); else -> Sliders(color, onChange) }
            Box(Modifier.size(72.dp).background(Color(color), ContinuousShape(12.dp)).border(1.dp, Color.separator, ContinuousShape(12.dp)))
        }
    }
}

private fun hsv(h: Float, s: Float, v: Float): ColorValue = android.graphics.Color.HSVToColor(floatArrayOf(h, s, v)).let { ColorValue(it shr 16 and 255, it shr 8 and 255, it and 255) }

private val gridColors: List<ColorValue> by lazy {
    val greys = (0..11).map { val g = 255 - it * 255 / 11; ColorValue(g, g, g) }
    val hues = listOf(196f, 217f, 253f, 284f, 338f, 11f, 22f, 40f, 48f, 58f, 67f, 98f)
    greys + (0..8).flatMap { row -> hues.map { h -> if (row < 5) hsv(h, 1f, .3f + row * .175f) else hsv(h, 1f - (row - 4) * .2f, 1f) } }
}

@Composable
private fun ColorGrid(color: ColorValue, onChange: (ColorValue) -> Unit) = Column(Modifier.clip(ContinuousShape(10.dp))) {
    gridColors.chunked(12).forEach { row ->
        Row {
            row.forEach { c ->
                Box(Modifier.weight(1f).aspectRatio(1f).background(Color(c)).then(if (c == color) Modifier.border(3.dp, Color.White, ContinuousShape(3.dp)) else Modifier)
                    .clickable(null, null, role = Role.Button) { onChange(c) }.semantics { contentDescription = c.hexString; selected = c == color })
            }
        }
    }
}

/** Reports the finger's position (0…1) from the first touch on. */
private fun Modifier.tracks(onMove: (Offset) -> Unit) = pointerInput(Unit) {
    awaitEachGesture {
        fun at(o: Offset) = Offset((o.x / size.width).coerceIn(0f, 1f), (o.y / size.height).coerceIn(0f, 1f))
        val down = awaitFirstDown(); down.consume(); onMove(at(down.position))
        drag(down.id) { it.consume(); onMove(at(it.position)) }
    }
}

@Composable
private fun Spectrum(color: ColorValue, onChange: (ColorValue) -> Unit) {
    val change by rememberUpdatedState(onChange)
    val hues = remember { (0..6).map { Color(hsv(it * 60f % 360, 1f, 1f)) } }
    Canvas(Modifier.fillMaxWidth().aspectRatio(1.2f).clip(ContinuousShape(10.dp)).semantics { contentDescription = color.hexString }.tracks { p ->
        change(if (p.y < .5f) hsv(p.x * 359.9f, p.y * 2, 1f) else hsv(p.x * 359.9f, 1f, 2 - p.y * 2))
    }) {
        drawRect(Brush.horizontalGradient(hues))
        drawRect(Brush.verticalGradient(0f to Color.White, .5f to Color.White.copy(alpha = 0f), .5f to Color.Black.copy(alpha = 0f), 1f to Color.Black))
        val v = FloatArray(3); android.graphics.Color.colorToHSV(color.argb, v)
        val at = Offset(v[0] / 360 * size.width, (if (v[2] >= .999f) v[1] / 2 else 1 - v[2] / 2) * size.height)
        drawCircle(Color.White, 14.dp.toPx(), at); drawCircle(Color(color), 11.dp.toPx(), at)
    }
}

@Composable
private fun Sliders(color: ColorValue, onChange: (ColorValue) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
    ColorSlider(l10n("system.color.red"), color.red, color.copy(red = 0), color.copy(red = 255)) { onChange(color.copy(red = it)) }
    ColorSlider(l10n("system.color.green"), color.green, color.copy(green = 0), color.copy(green = 255)) { onChange(color.copy(green = it)) }
    ColorSlider(l10n("system.color.blue"), color.blue, color.copy(blue = 0), color.copy(blue = 255)) { onChange(color.copy(blue = it)) }
}

@Composable
private fun ColorSlider(name: String, value: Int, from: ColorValue, to: ColorValue, onChange: (Int) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    val change by rememberUpdatedState(onChange)
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Text(name, font = Font.footnote.semibold(), color = Color.secondary); Text(value.toString(), font = Font.body.monospacedDigit()) }
    Box(Modifier.fillMaxWidth().height(44.dp).tracks { change((it.x * 255).toInt()) }.semantics {
        contentDescription = name; progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), 0f..255f); setProgress { v -> change(v.toInt().coerceIn(0, 255)); true }
    }, Alignment.Center) {
        Canvas(Modifier.fillMaxWidth().height(34.dp).clip(CapsuleShape)) {
            drawRect(Brush.horizontalGradient(listOf(Color(from), Color(to))))
            val r = size.height / 2; val x = r + (size.width - 2 * r) * value / 255f
            drawCircle(Color.White, r - 2.dp.toPx(), Offset(x, r)); drawCircle(Color(color(from, to, value)), r - 5.dp.toPx(), Offset(x, r))
        }
    }
}
private fun color(a: ColorValue, b: ColorValue, v: Int) = LessonTileStyle.mix(a, b, v / 255.0)

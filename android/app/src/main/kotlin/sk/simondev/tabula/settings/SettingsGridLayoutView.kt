package sk.simondev.tabula.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import sk.simondev.tabula.core.model.GridLayoutStyle
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.state.DatabaseMutation

// Settings → General → Grid layout: days in rows (the default, the Slovak aSc timetable) or periods in rows. One row per
// option with a small decorative schematic, its name and one line on what it looks like.

@Composable
fun SettingsGridLayoutView() {
    val model = appModel
    NavigationPage(l10n("settings.gridLayout.title")) {
        Form {
            Section(footer = l10n("settings.gridLayout.footer")) {
                for (style in GridLayoutStyle.knownValues) {
                    CheckRow(style == model.settings.effectiveGridLayout, {
                        model.apply(DatabaseMutation.settings { it.copy(gridLayout = style) })
                    }, enabled = !model.isReadOnly) { GridLayoutOptionRow(style) }
                }
            }
        }
    }
}

/** The catalog keys of a layout's name and description. */
object GridLayoutStrings {
    fun nameKey(style: GridLayoutStyle): String =
        if (style.effective == GridLayoutStyle.periodsAsRows) "settings.gridLayout.periodsAsRows" else "settings.gridLayout.daysAsRows"

    fun detailKey(style: GridLayoutStyle): String = nameKey(style) + ".detail"
}

@Composable
private fun GridLayoutOptionRow(style: GridLayoutStyle) {
    val text = @Composable {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(l10n(GridLayoutStrings.nameKey(style)), font = Font.body.semibold())
            Text(l10n(GridLayoutStrings.detailKey(style)), font = Font.footnote, color = Color.secondary)
        }
    }
    val modifier = Modifier.heightIn(min = 44.dp).semantics(mergeDescendants = true) {}
    // At accessibility sizes the schematic sits above the text, so words never break.
    if (LocalTraits.current.typeSize.isAccessibilitySize) {
        Column(modifier, Arrangement.spacedBy(8.dp)) { GridLayoutSchematic(style); text() }
    } else {
        Row(modifier, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { GridLayoutSchematic(style); text() }
    }
}

/**
 * A thumbnail of the layout: a header band over the columns, a label gutter beside the rows, a few lesson cells (ink) among
 * quiet free cells, and one double lesson spanning two periods. Days in rows: 5 rows × 7 period columns; periods in rows:
 * 7 rows × 5 day columns.
 */
@Composable
private fun GridLayoutSchematic(style: GridLayoutStyle) {
    val width = min(scaledMetric(64.dp, FontRole.Body), 96.dp)
    val daysAsRows = style.effective == GridLayoutStyle.daysAsRows
    val secondary = Color.secondary
    val label = secondary.copy(alpha = secondary.alpha * .55f)
    val free = secondary.copy(alpha = secondary.alpha * .14f)
    val lesson = Color.ink.copy(alpha = .7f)
    Canvas(Modifier.size(width, width * .7f)) {
        val rows = if (daysAsRows) 5 else 7
        val columns = if (daysAsRows) 7 else 5
        val gutter = size.width * .14f
        val header = size.height * .14f
        val gap = 1.dp.toPx()
        val cellWidth = (size.width - gutter) / columns
        val cellHeight = (size.height - header) / rows
        fun fill(x: Float, y: Float, w: Float, h: Float, color: Color) = drawRoundRect(
            color, Offset(x + gap, y + gap), Size(maxOf(0f, w - 2 * gap), maxOf(0f, h - 2 * gap)), CornerRadius(1.5.dp.toPx()),
        )
        for (column in 0 until columns) fill(gutter + column * cellWidth, 0f, cellWidth, header, label)
        for (row in 0 until rows) {
            fill(0f, header + row * cellHeight, gutter, cellHeight, label)
            for (column in 0 until columns) {
                // The double lesson is drawn once below.
                val inDouble = if (daysAsRows) row == 1 && (column == 1 || column == 2) else column == 1 && (row == 1 || row == 2)
                if (inDouble) continue
                val isLesson = (row * 3 + column * 2) % 5 != 0
                fill(gutter + column * cellWidth, header + row * cellHeight, cellWidth, cellHeight, if (isLesson) lesson else free)
            }
        }
        if (daysAsRows) fill(gutter + cellWidth, header + cellHeight, 2 * cellWidth, cellHeight, lesson)
        else fill(gutter + cellWidth, header + cellHeight, cellWidth, 2 * cellHeight, lesson)
    }
}

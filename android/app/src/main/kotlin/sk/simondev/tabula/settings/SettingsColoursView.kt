package sk.simondev.tabula.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.Subject
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.core.theme.PaletteColor
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.settings.PalettePackChoice
import sk.simondev.tabula.logic.settings.PaletteRemap
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.logic.theme.LessonTileStyle
import sk.simondev.tabula.state.ApplyResult

// Settings → Colors. The app follows the system's light/dark mode (no in-app override). The palette is an inline picker whose rows
// show the name and a swatch strip; Pro palettes carry the Pro badge plus a lock while the plan does not include them (choosing a
// locked palette does nothing). A live preview tile. "Apply to All Subjects" maps every subject's colour onto the chosen palette by
// index, after a confirmation, and offers Undo. Colour is never the only carrier: every row has its name and a TalkBack text
// listing its colours.

@Composable
fun SettingsColoursView() {
    val model = appModel
    var confirming by remember { mutableStateOf(false) }
    // The subjects as they were before the last "Apply to All Subjects" (for Undo).
    var originals by remember { mutableStateOf<List<Subject>?>(null) }
    val enabled = !model.isReadOnly
    val current = PalettePackChoice.displayedPack(model.settings.palettePackID)
    val choices = PalettePackChoice.all(model.entitlements::isAllowed)
    val pending = remember(model.database, current) {
        model.database?.let { PaletteRemap.remapped(it, current, model.formatter.locale) }.orEmpty()
    }

    fun apply(changes: List<Subject>) {
        val database = model.database ?: return
        val before = changes.mapNotNull { change -> database.subjects.firstOrNull { it.id == change.id } }
        val mutation = PaletteRemap.mutation(changes) ?: return
        if (model.apply(mutation) is ApplyResult.Applied) originals = before
    }

    fun undo(before: List<Subject>) {
        val database = model.database ?: return
        val mutation = PaletteRemap.mutation(PaletteRemap.restored(before, database), label = "undo palette")
        if (mutation == null || model.apply(mutation) is ApplyResult.Applied) originals = null
    }

    NavigationPage(l10n("settings.colors.title")) {
        Form {
            Section(
                headerContent = { Text(l10n("settings.colors.palette.title")) },
                footerContent = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(l10n("settings.colors.palette.footer"))
                        if (choices.any { !it.isSelectable }) Text(l10n("settings.colors.pro.footer"))
                    }
                },
            ) {
                for (choice in choices) {
                    CheckRow(choice.pack.id == current.id, {
                        // Choosing a locked palette is ignored (the lock and the footer say why).
                        if (choice.isSelectable) {
                            originals = null
                            model.apply(DatabaseMutation.settings { it.copy(palettePackID = choice.pack.id) })
                        }
                    }, enabled = enabled) { PackRow(choice) }
                }
            }
            Section(header = l10n("settings.appearance.preview.title")) {
                PreviewTile(PalettePackChoice.previewColor(current), Modifier.listRowInsets(PaddingValues(horizontal = 16.dp, vertical = 8.dp)))
            }
            Section(footer = l10n("settings.colors.apply.footer")) {
                ButtonRow(l10n("settings.colors.apply"), { confirming = true }, enabled = pending.isNotEmpty() && enabled)
                originals?.let { before ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(l10n("settings.colors.applied", before.size), Modifier.weight(1f), font = Font.subheadline, color = Color.secondary)
                        Button(l10n("settings.colors.undo"), { undo(before) })
                    }
                }
            }
        }
    }
    ConfirmationDialog(
        l10n("settings.colors.apply.confirm.title", l10n(current.nameKey)), confirming, { confirming = false },
        l10n("settings.colors.apply.confirm.message", pending.size),
        listOf(
            AlertAction(l10n("settings.colors.apply")) { apply(pending) },
            AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
        ),
    )
}

/** A colour dot with an edge, so pale and dark navy swatches stay visible on the card. */
@Composable
private fun Swatch(color: ColorValue) =
    Box(Modifier.size(22.dp).background(Color(color), CircleShape).border(1.dp, Color.secondary, CircleShape))

/** `LazyVGrid(.adaptive(minimum: 22, maximum: 26), spacing: 6)`. */
@Composable
private fun SwatchGrid(colors: List<PaletteColor>) = Layout({ colors.forEach { Swatch(it.value) } }) { measurables, constraints ->
    val gap = 6.dp.roundToPx()
    val columns = maxOf(1, (constraints.maxWidth + gap) / (22.dp.roundToPx() + gap))
    val cell = minOf(26.dp.roundToPx(), (constraints.maxWidth - gap * (columns - 1)) / columns)
    val dots = measurables.map { it.measure(Constraints()) }
    val dot = 22.dp.roundToPx()
    val rows = (dots.size + columns - 1) / columns
    layout(constraints.maxWidth, rows * dot + maxOf(0, rows - 1) * gap) {
        dots.forEachIndexed { i, p -> p.place(i % columns * (cell + gap) + (cell - dot) / 2, i / columns * (dot + gap)) }
    }
}

/** One palette option: name, Pro marker, swatch strip. The check mark comes from the row around it. */
@Composable
private fun PackRow(choice: PalettePackChoice) {
    val model = appModel
    val lookup = { key: String -> model.renderer.string(key) }
    val spoken = buildList {
        add(lookup(choice.pack.nameKey))
        if (choice.pack.requiresPro) add(lookup("settings.appearance.palette.pro"))
        add(model.formatter.list(choice.pack.colors.map { lookup(it.nameKey) }))
    }.joinToString(lookup("a11y.separator"))
    Column(Modifier.fillMaxWidth().heightIn(min = 44.dp).clearAndSetSemantics { contentDescription = spoken }, Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(l10n(choice.pack.nameKey), font = Font.body.semibold())
            if (choice.pack.requiresPro) Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!choice.isSelectable) Icon(AppSymbol.proLocked, font = Font.caption, color = Color.secondary)
                ProBadge()
            }
        }
        // The iOS check mark column is wider: the strip wraps at the same swatch.
        Box(Modifier.padding(end = 9.dp)) { SwatchGrid(choice.pack.colors) }
    }
}

/** A lesson-tile preview in the first colour of the shown pack. */
@Composable
private fun PreviewTile(color: PaletteColor, modifier: Modifier) {
    val model = appModel
    val style = LessonTileStyle.of(color.value)
    val foreground = Color(style.foreground)
    val shape = ContinuousShape(12.dp)
    Column(
        modifier.fillMaxWidth()
            .background(Color(style.background), shape)
            .then(if (style.needsOutline(LocalTraits.current.isDark)) Modifier.border(1.dp, Color.secondary, shape) else Modifier)
            .padding(12.dp).heightIn(min = 44.dp).semantics(mergeDescendants = true) {},
        Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Text(l10n(color.nameKey), font = Font.headline, color = foreground)
        Text(model.formatter.timeRange(LocalTime.of(8, 0)!!, LocalTime.of(8, 45)!!), font = Font.subheadline, color = foreground)
    }
}

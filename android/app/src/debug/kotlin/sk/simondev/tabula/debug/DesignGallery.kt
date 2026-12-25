package sk.simondev.tabula.debug

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.SubjectSymbol
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.core.theme.contrastRatio
import sk.simondev.tabula.design.*
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.logic.theme.DesignTokens

/** The design system on one screen (`debug.design`, like DesignSystemDebugScreen.swift) with tabs for the other parts. */
@Composable
fun DesignGallery(start: Int) {
    var tab by remember { mutableIntStateOf(start) }
    TabView(
        listOf(
            TabItem("Tokens", "paintpalette.fill") { NavigationStack { TokensPage() } },
            TabItem("Controls", "slider.horizontal.3") { NavigationStack { ControlsPage() } },
            TabItem("Symbols", "star.fill") { NavigationStack { SymbolsPage() } },
            TabItem("Inputs", "square.and.pencil") { NavigationStack { InputsPage() } },
            TabItem("Settings", "gearshape.fill") { NavigationStack { SettingsPage() } },
        ), tab, { tab = it },
    )
}

@Composable
private fun TokensPage() = NavigationPage("Design system", TitleMode.Large) {
    val traits = LocalTraits.current
    Form {
        Section("Environment") {
            LabeledContent("Appearance", (if (traits.isDark) "dark" else "light") + if (traits.increasedContrast) " · Increase Contrast" else "")
            LabeledContent("Dynamic Type", "${traits.typeSize.scale}")
            LabeledContent("AdaptiveStack stacked", if (AdaptiveLayout.isStacked) "yes" else "no")
            LabeledContent("Missing symbols", "${AppSymbol.entries.count { !AppSymbol.exists(it.rawValue) }}")
        }
        Section("Tokens (contrast on white card / dark card)") {
            listOf("ink" to DesignTokens.ink, "onInk" to DesignTokens.onInk, "correction" to DesignTokens.correction, "highlighter" to DesignTokens.highlighter, "pencil" to DesignTokens.pencil).forEach { (name, token) ->
                val value = token.resolved(traits.isDark, traits.increasedContrast)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(36.dp).background(token.color, ContinuousShape(6.dp)).border(1.dp, Color.secondary, ContinuousShape(6.dp)))
                    Column {
                        Text(name, font = Font.headline)
                        Text("${value.hexString} · %.1f:1 / %.1f:1".format(value.contrastRatio(DesignTokens.Reference.lightCard), value.contrastRatio(DesignTokens.Reference.darkCard)), font = Font.caption.monospaced(), color = Color.secondary)
                    }
                }
            }
        }
        Section("Signature + controls") {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) { NowMarker(size = NowMarkerSize.Small); NowMarker(); ProBadge() }
            Button("Prominent with onInk", {}, style = ButtonStyle.BorderedProminent)
            Button("Bordered (tint)", {}, style = ButtonStyle.Bordered)
            Text("Correction text", color = Color.correction)
            Text("Pencil text (data on cards)", color = Color.pencil)
        }
        Section("Type scale") {
            Text("Current lesson · title2 semibold", font = TypeScale.currentLesson)
            Text("Row title · headline", font = TypeScale.rowTitle)
            Text("Room 214 · body", font = TypeScale.detail)
            Text("Metadata · footnote", font = TypeScale.metadata, color = Color.secondary)
            Text("08:55 – 09:40", font = Font.body.timeStyle())
            Text("25 min left", font = Font.title3.countdownStyle())
            Text("Ľúbozvučný šťastný žriebäť · Příliš žluťoučký kůň · Zażółć gęślą jaźń · Őrült fűző · Țânțar · Щастя їжак · Ђорђе љуљашка")
            Text("時間割 課程表 · 日本語 中文")
        }
        Section("AdaptiveStack + ScaledIcon on a card", background = Surface.page) {
            AdaptiveStack(Modifier.fillMaxWidth().cardSurface().padding(12.dp), spacing = 12.dp) {
                ScaledIcon(AppSymbol.room, color = Color.ink)
                Column { Text("Elementary school", font = TypeScale.rowTitle); Text("Big tiles, simple words", font = Font.subheadline, color = Color.pencil) }
            }
        }
        Section("System colours") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf(Color.red, Color.orange, Color.yellow, Color.green, Color.mint, Color.teal, Color.cyan, Color.blue, Color.indigo, Color.purple, Color.pink, Color.brown, Color.gray).forEach { Box(Modifier.size(20.dp).background(it, CapsuleShape)) } }
        }
    }
}

@Composable
private fun SymbolsPage() = NavigationPage("Symbols", TitleMode.Large) {
    GroupedList {
        rows(AppSymbol.entries, { it.name }, "AppSymbol (${AppSymbol.entries.size})") { symbol ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(28.dp), Alignment.Center) { Icon(symbol) }
                Text(symbol.name, Modifier.weight(1f).padding(start = 8.dp), Font.subheadline)
                Text(symbol.rawValue, font = Font.caption.monospaced(), color = Color.secondary)
            }
        }
    }
}

@Composable
private fun ControlsPage() {
    var on by remember { mutableStateOf(true) }
    var off by remember { mutableStateOf(false) }
    var count by remember { mutableIntStateOf(1) }
    var kind by remember { mutableStateOf("Homework") }
    var day by remember { mutableStateOf("Monday") }
    var open by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val items = remember { mutableStateListOf("Slovíčka 1–10", "Gramatika: Perfekt", "Cvičenie 4 v pracovnom zošite") }
    var alert by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf(false) }
    var tip by remember { mutableStateOf(false) }
    val days = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday")
    NavigationPage(
        "Controls", TitleMode.Large,
        leading = { ToolbarButton(null, if (editing) "Done" else "Edit", { editing = !editing }) },
        trailing = {
            ToolbarGroup { ToolbarItem("chevron.backward", "Previous", {}); ToolbarItem("chevron.forward", "Next", {}) }
            ToolbarMenu("slider.horizontal.3", "View Options") {
                MenuItem("Today", "calendar") {}
                MenuSection("View") { days.take(3).forEach { d -> MenuItem(d, checked = d == day) { day = d } } }
                MenuSection { Submenu("Density", "rectangle.compress.vertical", "Comfortable") { MenuItem("Compact") {} }; MenuItem("Delete", "trash", destructive = true) {} }
            }
        },
    ) {
        Form {
            Section("Toggle, stepper", "A footer explains the section in one or two short sentences.") {
                Toggle("Current lesson", on, { on = it }, icon = "book.closed")
                Toggle("Start automatically", off, { off = it }, icon = "clock.badge.checkmark")
                ValueStepper("Periods in a row", count, { count = it }, 1..4)
            }
            Section("Pickers") {
                SegmentedPicker(listOf("Homework", "To-do", "Assignment"), kind, { kind = it }) { it }
                MenuPicker("Day", days, day, { day = it }) { it }
                LinkPicker("Day (pushed list)", days, day, { day = it }) { it }
            }
            Section { InlinePicker(days.take(2), day, { day = it }) { it } }
            Section("Rows") {
                NavigationLink({ NavigationPage("Pushed", subtitle = "Second page") { Form { Section { Text("Back by arrow, edge or gesture") } } } }) { SettingsRowLabel("Push a page", "books.vertical.fill", Color.indigo) }
                SwipeActions(leading = listOf(SwipeAction("Done", "checkmark", Color.green) {}), trailing = listOf(SwipeAction("Delete", "trash", Color.red) {}, SwipeAction("Edit", "pencil", Color.orange) {}), padded = true) { Text("Swipe me left or right") }
                ContextMenu({ MenuItem("Rename", "pencil") {} }, Modifier.listRowInsets()) { menu -> TapRow({}, onLongClick = menu) { Text("Hold me for a menu") } }
                ButtonRow("Add Homework", {}, icon = "plus.circle.fill")
                ButtonRow("Delete Timetable", {}, destructive = true)
                DisclosureGroup(open, { open = it }, { Text("More details") }) { LabeledContent("Room", "214"); LabeledContent("Teacher", "Ms Carter") }
            }
            Section("Reorder") { ReorderableRows(items, { it }, editing, { from, to -> items.add(to, items.removeAt(from)) }, { items.removeAt(it) }) { Text(it) } }
            Section("Presentations") {
                ButtonRow("Alert", { alert = true })
                ButtonRow("Confirmation dialog", { dialog = true })
                ButtonRow("Sheet with detents", { sheet = true })
                Popover(tip, { tip = false }, { TipContent("Every change has its symbol", "A clock means another time, an arrow another room.", "star") { tip = false } }) { Button("Tip", { tip = true }) }
            }
            Section("Progress, buttons, chips") {
                ProgressBar(.44f)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { ProgressView(); Chip("1 task", icon = "checklist"); LessonStatusBadge("Time changed", "clock.badge.exclamationmark", Color.orange) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button("Borderless", {}); Button("Off", {}, style = ButtonStyle.BorderedProminent, enabled = false); Button("Off", {}, style = ButtonStyle.Bordered, enabled = false) }
                Button("Start Using Tabula", {}, Modifier.fillMaxWidth(), style = ButtonStyle.BorderedProminent, size = ControlSize.Large)
            }
            Section(background = Color.Transparent) { Banner("No reminders yet", "Allow notifications to be reminded in time.", icon = "bell.badge", onClose = {}) }
        }
    }
    Alert("Delete this lesson?", alert, { alert = false }, "It is removed from every week.", listOf(AlertAction("Cancel", AlertAction.Role.Cancel), AlertAction("Delete", AlertAction.Role.Destructive)))
    ConfirmationDialog("Discard your changes?", dialog, { dialog = false }, "Your edits will be lost.", listOf(AlertAction("Discard Changes", AlertAction.Role.Destructive), AlertAction("Keep Editing", AlertAction.Role.Cancel)))
    Sheet(sheet, { sheet = false }, listOf(Detent.Medium, Detent.Large)) { SampleSheet { sheet = false } }
}

@Composable
private fun SampleSheet(close: () -> Unit) = NavigationPage("Add Lesson", leading = { ToolbarButton(null, "Cancel", close) }) {
    GroupedList { rows((1..30).toList(), { it }) { Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { SubjectBadge(ColorValue(255, 211, 45), SubjectSymbol.Emoji("🗣️"), "Spanish", null, size = 35.dp); Text("Subject $it") } } }
}

@Composable
private fun InputsPage() {
    var title by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("Bežný deň") }
    var notes by remember { mutableStateOf("Každý utorok nová lekcia.") }
    var search by remember { mutableStateOf("") }
    var date by remember { mutableStateOf(LocalDate.of(2026, 10, 13)!!) }
    var time by remember { mutableStateOf(LocalTime.of(7, 0)!!) }
    var color by remember { mutableStateOf(ColorValue(37, 65, 178)) }
    NavigationPage("Inputs", TitleMode.Large) {
        Form {
            Section { EditorTitleField("What do you need to do?", title, { title = it }, missingHint = "Enter a title to save.") }
            Section { LabeledTextField("Name", name, { name = it }); DatePicker("Date", date, { date = it }, Weekday.monday); TimePicker("Next morning at", time, { time = it }, true); TimePicker("12-hour", time, { time = it }, false); ColorPicker("Custom colour", color, { color = it }) }
            Section("Notes") { TextField(notes, { notes = it }, "Notes", Modifier.fillMaxWidth(), wraps = true, keepsLineBreaks = true, minLines = 3) }
            Section(background = Color.Transparent) { SearchField(search, { search = it }, "Search") }
            Section("Wheel") { TimeWheels(time, { time = it }, true) }
        }
    }
}

/** The iOS Settings root with the same words, to lay over `settings_secondary`. */
@Composable
internal fun SettingsPage() = NavigationPage("Settings", TitleMode.Large) {
    Form {
        Section("Timetable") {
            NavigationRow({}) { Label({ Text("🏫", font = Font.body) }) { Text("Class 10B") } }
            NavigationRow({}) { LabeledContent({ SettingsRowLabel("Subjects", "books.vertical.fill", Color.indigo) }) { Text("12", color = Color.secondary) } }
            NavigationRow({}) { LabeledContent({ SettingsRowLabel("Bell schedule", "bell.fill", Color.pink) }) { Text("8 periods", color = Color.secondary) } }
            NavigationRow({}) { SettingsRowLabel("Terms & holidays", "calendar", Color.teal) }
            NavigationRow({}) { LabeledContent({ SettingsRowLabel("Absences", "person.fill.xmark", Color.orange) }) { Text("Off", color = Color.secondary) } }
            ButtonRow("Add Another Timetable…", {}, icon = "plus.circle.fill")
            ButtonRow("Import Timetable…", {}, icon = "square.and.arrow.down")
        }
        Section("Notifications") {
            NavigationRow({}) { LabeledContent({ SettingsRowLabel("Reminders", "bell.badge.fill", Color.red) }) { Text("3 on", color = Color.secondary) } }
            NavigationRow({}) { LabeledContent({ SettingsRowLabel("Live Activities", "timer", Color.purple) }) { Text("On", color = Color.secondary) } }
        }
        Section("General") {
            LabeledContent({ SettingsRowLabel("School type", "graduationcap.fill", Color.indigo) }) { PickerMenu(listOf("Secondary / high school", "University"), "Secondary / high school", {}) { it } }
            NavigationRow({}) { LabeledContent({ SettingsRowLabel("Date & time", "clock.fill", Color.blue) }) { Text("24-hour", color = Color.secondary) } }
            NavigationRow({}) { LabeledContent({ SettingsRowLabel("Colors", "paintpalette.fill", Color.pink) }) { Text("Classic", color = Color.secondary) } }
            NavigationRow({}) { LabeledContent({ SettingsRowLabel("Language", "globe", Color.blue) }) { Text("English", color = Color.secondary) } }
        }
    }
}

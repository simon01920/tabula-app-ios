package sk.simondev.tabula.debug

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import sk.simondev.tabula.design.*

// Copies of iOS screenshots built from the controls, only to measure the controls against the originals.

@Composable
private fun Tabs(selected: Int, content: @Composable () -> Unit) = TabView(
    listOf("Today" to "sun.max.fill", "Timetable" to "calendar", "Tasks" to "checklist", "Exams" to "graduationcap.fill", "Settings" to "gearshape.fill")
        .map { (title, icon) -> TabItem(title, icon) { NavigationStack { content() } } }, selected, {},
)

@Composable
fun SettingsReplica() = Tabs(4) { SettingsPage() }

@Composable
fun ExamsReplica() = Tabs(3) {
    NavigationPage("Exams", TitleMode.Large, trailing = { ToolbarButton("plus", "Add", {}) }) {
        Form {
            Section(background = Color.Transparent) { SegmentedPicker(listOf("Upcoming", "History"), "Upcoming", {}) { it } }
            Section("Next exam") {}
            Section("Week of Oct 25") {
                NavigationRow({}) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SubjectBadge(ColorValue(0, 172, 193), SubjectSymbol.Emoji("🧬"), "Biology", null, Modifier.padding(top = 2.dp), 36.dp)
                        Column {
                            Text("Test – cell structure", font = Font.headline)
                            Text("Biology · Test", font = Font.subheadline, color = Color.secondary)
                            Label("Tue, Oct 27 · in 14 days", "calendar", font = Font.footnote, color = Color.secondary)
                            Label("08:00", "clock", font = Font.footnote, color = Color.secondary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NewTaskReplica() {
    Box(Modifier.background(Surface.page))
    Sheet(true, {}, listOf(Detent.Large), showsGrabber = true) {
        NavigationPage("New Task", leading = { ToolbarButton(null, "Cancel", {}) }, trailing = { ToolbarButton(null, "Add", {}, enabled = false, bold = true) }) {
            Form {
                Section { EditorTitleField("What do you need to do?", "", {}, missingHint = "Enter a title to save.") }
                Section {
                    MenuPicker("Subject", listOf("English Language and Literature"), "English Language and Literature", {}) { it }
                    MenuPicker("Due", listOf("Next lesson (Wed, Oct 14)"), "Next lesson (Wed, Oct 14)", {}) { it }
                }
                Section("Type", "Work for a lesson") { SegmentedPicker(listOf("Homework", "To-do", "Assignment"), "Homework", {}) { it } }
                Section { ButtonRow("More Options", {}) }
            }
        }
    }
}

@Composable
fun EditLessonReplica() {
    Box(Modifier.background(Surface.page))
    Sheet(true, {}) {
        NavigationPage("Edit Lesson", leading = { ToolbarButton(null, "Cancel", {}) }, trailing = { ToolbarButton(null, "Save", {}, bold = true) }) {
            Form {
                Section { MenuPicker("Subject", listOf("📖 Slovenský jazyk a literatúra"), "📖 Slovenský jazyk a literatúra", {}) { it }; ButtonRow("New Subject", {}, icon = "plus.circle") }
                Section { MenuPicker("Day", listOf("Monday"), "Monday", {}) { it } }
                Section("Weeks") { SegmentedPicker(listOf("Every Week", "Week A", "Week B"), "Every Week", {}) { it } }
                Section("Time") {
                    SegmentedPicker(listOf("Period", "Times"), "Period", {}) { it }
                    MenuPicker("Period", listOf("Period 1 · 08:00–08:45"), "Period 1 · 08:00–08:45", {}) { it }
                    ValueStepper("Periods in a row", 1, {}, 1..4)
                }
                Section { PickerMenu(listOf("Always"), "Always", {}, Modifier.padding(start = 12.dp)) { it } }
                Section(footer = "Room, building, teacher, type, notes and what to bring.") { DisclosureGroup(false, {}, { Text("More details") }) {} }
            }
        }
    }
}

/** Opens one overlay at once, for a screenshot. */
@Composable
fun OverlaySample(kind: String) {
    var shown by remember { mutableStateOf(true) }
    val navigator = rememberNavigator()
    NavigationStack(navigator) {
        SettingsPage()
        when (kind) {
            "editor" -> Sheet(shown, { shown = false }) {
                EditorScaffold("Edit Subject", "Physics", { it.isNotBlank() }, { shown = false }) { draft, edit ->
                    Section { EditorTitleField("Subject name", draft, edit, missingHint = "Enter a name to save.") }
                }
            }
            "alert" -> Alert("Delete this lesson?", shown, { shown = false }, "It is removed from every week.", listOf(AlertAction("Cancel", AlertAction.Role.Cancel), AlertAction("Delete", AlertAction.Role.Destructive)))
            "dialog" -> ConfirmationDialog("Discard your changes?", shown, { shown = false }, "Your edits will be lost.", listOf(AlertAction("Discard Changes", AlertAction.Role.Destructive), AlertAction("Keep Editing", AlertAction.Role.Cancel)))
            "medium" -> Sheet(shown, { shown = false }, listOf(Detent.Medium, Detent.Large)) { NavigationPage("Add Lesson", leading = { ToolbarButton(null, "Cancel", { shown = false }) }) { Form { Section { repeat(12) { Text("Subject $it") } } } } }
            "push" -> LaunchedEffect(Unit) { navigator.push { NavigationPage("Pushed", subtitle = "Second page") { Form { Section { Text("Back by arrow, edge or gesture") } } } } }
            "date" -> Popover(shown, { shown = false }, { CalendarPicker(LocalDate.of(2026, 10, 13)!!, {}, Weekday.monday, Modifier.padding(16.dp).padding(horizontal = 30.dp)) }, Modifier.padding(top = 300.dp, start = 20.dp)) { Text("Anchor") }
            "time" -> Popover(shown, { shown = false }, { TimeWheels(LocalTime.of(8, 55)!!, {}, false, Modifier.padding(horizontal = 70.dp)) }, Modifier.padding(top = 300.dp, start = 20.dp)) { Text("Anchor") }
            "color" -> Sheet(shown, { shown = false }) { Form { Section { ColorPicker("Custom colour", ColorValue(37, 65, 178), {}) } } }
            "menu" -> Popover(shown, { shown = false }, { androidx.compose.foundation.layout.Box(Modifier) { MenuSample { shown = false } } }, Modifier.padding(top = 80.dp, start = 340.dp)) { Text("Anchor") }
        }
    }
}

@Composable
private fun MenuSample(close: () -> Unit) = MenuPanel(close) {
    MenuItem("Today", "calendar") {}
    MenuSection { listOf("Grid", "Week", "Day").forEach { MenuItem(it, checked = it == "Grid") {} } }
    MenuSection { MenuItem("Edit Timetable", "pencil") {}; MenuItem("Add Lesson", "plus") {}; MenuItem("Delete", "trash", destructive = true) {} }
}

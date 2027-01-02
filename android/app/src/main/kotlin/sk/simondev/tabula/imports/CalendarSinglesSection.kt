package sk.simondev.tabula.imports

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.imports.ICSSingleChoice
import sk.simondev.tabula.core.imports.ICSSingleEvent
import sk.simondev.tabula.core.model.UserProfile
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.formatting.TimetableFormatter.ContextualDateStyle
import sk.simondev.tabula.logic.imports.CalendarSingleChoices
import sk.simondev.tabula.sharing.CalendarPreviewState
import sk.simondev.tabula.sharing.ShareImportPreview

// One-time events of a calendar file (STUDENT_TOOLS.md §4.1, "Pick in the preview"): one row per event with Exam / Single Lesson / Leave
// Out, the suggestion preselected. Nothing becomes an exam the student has not seen here. Rules: `CalendarSingleChoices`.

/** [ShareImportPreview] for a calendar file: the preview follows the student's choices, worked out off the main thread. */
@Composable
fun CalendarImportPreview(
    calendar: CalendarImport, flow: PhotoImportModel, profile: UserProfile?, leading: @Composable () -> Unit, keepUpToDate: ((Boolean) -> Unit)?, onFinish: (Boolean) -> Unit,
) {
    val preview = flow.calendarPreview ?: calendar.suggested
    val choices = flow.calendarChoices.choices
    // A newer choice cancels the one being worked out: its result is not used.
    LaunchedEffect(choices) {
        if (flow.calendarPreview?.choices != choices) flow.calendarPreview = withContext(Dispatchers.Default) { calendar.preview(choices) }
    }
    ShareImportPreview(
        l10n("import.approve.title"), preview.resolved ?: calendar.resolved, profile, leading, calendar.notices, keepUpToDate,
        CalendarPreviewState(
            flow.calendarChoices, { flow.calendarChoices = it }, preview.lessonCount, preview.examCount, preview.problemKey, isUpdating = preview.choices != choices,
        ),
        onFinish,
    )
}

/** The section: a bulk choice, the rows (a limit, then "Show All"), a line that explains it. */
@Composable
fun CalendarSinglesSection(choices: CalendarSingleChoices, onChange: (CalendarSingleChoices) -> Unit) =
    Section(l10n("import.calendar.single.header"), l10n("import.calendar.single.footer")) {
        // One group per suggestion: a bulk choice never reaches the events suggested otherwise.
        if (choices.events.size > 1) Menu({
            choices.groups.forEachIndexed { index, group ->
                MenuSection(l10n(if (group == ICSSingleChoice.exam) "import.calendar.single.group.exam" else "import.calendar.single.group.lesson"), first = index == 0) {
                    val common = choices.commonChoice(group)
                    for (choice in ICSSingleChoice.entries) MenuItem(l10n(choice.l10nKey), checked = choice == common) { onChange(choices.choosingAll(choice, group)) }
                }
            }
        }) { Row(Modifier.fillMaxWidth()) { Label(l10n("import.calendar.single.chooseAll"), "checklist", color = Color.ink) } }
        for (index in choices.visibleIndices) key(index) { SingleEventRow(choices, index, onChange) }
        if (choices.hiddenCount > 0) ButtonRow(appModel.renderer.format("import.calendar.single.showAll", choices.events.size), { onChange(choices.showingAll()) })
    }

@Composable
private fun SingleEventRow(choices: CalendarSingleChoices, index: Int, onChange: (CalendarSingleChoices) -> Unit) {
    val event = choices.events[index]
    val choice = choices.choices[index]
    val isOpen = remember { mutableStateOf(false) }
    val time = whenText(event)
    val spoken = appModel.renderer.format("import.calendar.single.row", event.subject, time)
    val value = l10n(choice.l10nKey)
    val offered = event.choices.map { it to l10n(it.l10nKey) }
    val position = event.choices.indexOf(choice).toFloat()
    val name = @Composable { modifier: Modifier ->
        Column(modifier, Arrangement.spacedBy(2.dp)) {
            Text(event.subject)
            Text(time, font = Font.subheadline.monospacedDigit(), color = Color.secondary)
        }
    }
    val menu = @Composable {
        Menu({ for ((option, title) in offered) MenuItem(title, checked = option == choice) { onChange(choices.choosing(option, index)) } }, state = isOpen) { Text(value, color = Color.ink) }
    }
    // One TalkBack element: name and date, the choice as its value; a double tap opens the menu, the volume keys and the actions change it.
    val modifier = Modifier.fillMaxWidth().clearAndSetSemantics {
        contentDescription = spoken
        stateDescription = value
        onClick { isOpen.value = true; true }
        progressBarRangeInfo = ProgressBarRangeInfo(position, 0f..event.choices.lastIndex.toFloat(), event.choices.size - 2)
        setProgress { target -> onChange(choices.stepping(index, if (target > position) 1 else -1)); true }
        customActions = offered.map { (option, title) -> CustomAccessibilityAction(title) { onChange(choices.choosing(option, index)); true } }
    }
    if (AdaptiveLayout.isStacked) Column(modifier, Arrangement.spacedBy(8.dp)) { name(Modifier); menu() }
    else Row(modifier, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { name(Modifier.weight(1f)); menu() }
}

/** "Mon, Feb 1 · 09:00–11:00" (the year only when it is not this one), or "… · All Day" for an exam day without a time. */
@Composable
private fun whenText(event: ICSSingleEvent): String {
    val model = appModel
    val date = model.formatter.contextualDate(event.date, model.today, ContextualDateStyle.abbreviated)
    val start = event.start
    val end = event.end
    return if (start == null || end == null) model.renderer.format("import.calendar.single.whenAllDay", date)
    else model.renderer.format("import.calendar.single.when", date, model.formatter.timeRange(start, end))
}

package sk.simondev.tabula.imports

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.imports.*
import sk.simondev.tabula.design.*
import sk.simondev.tabula.editors.TimeRow
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.theme.AppSymbol

/** What the editor asks the review to do. */
sealed interface ImportLessonChange {
    data class Values(val values: List<Pair<ImportField, String?>>, val applyToIdentical: Boolean) : ImportLessonChange
    data class Slot(val day: Weekday, val period: Int, val span: Int) : ImportLessonChange
    data class Times(val day: Weekday, val start: LocalTime, val end: LocalTime) : ImportLessonChange
    data class Confirm(val applyToIdentical: Boolean) : ImportLessonChange
    data class Remove(val applyToIdentical: Boolean) : ImportLessonChange
}

private val editableFields = listOf(ImportField.subject, ImportField.room, ImportField.teacher, ImportField.building, ImportField.notes)

/**
 * Editing one imported lesson before approval: what was read (as it is), why it needs checking, the fields, day and periods, "Apply to all identical
 * cells" when the same text appears elsewhere, Looks Right (keeps the reading and clears the flag) and Remove Lesson. [periods]: the ones to choose
 * from; empty when lessons carry their own times. [identicalCount]: lessons read from cells with the same text, this one included.
 */
@Composable
fun ImportLessonEditor(lesson: ImportLesson, periods: List<ImportPeriod>, identicalCount: Int, onChange: (ImportLessonChange) -> Unit) {
    val model = appModel
    val formatter = model.formatter
    val dismiss = LocalDismiss.current
    val values = remember { mutableStateMapOf<ImportField, String>().apply { for (field in editableFields) put(field, lesson[field].orEmpty()) } }
    var applyToIdentical by remember { mutableStateOf(true) }
    var day by remember { mutableStateOf(lesson.day) }
    var first by remember { mutableIntStateOf(lesson.period) }
    var last by remember {
        val index = periods.indexOfFirst { it.number == lesson.period }.coerceAtLeast(0)
        mutableIntStateOf(if (periods.isEmpty()) lesson.period else periods[minOf(index + lesson.span, periods.size) - 1].number)
    }
    var start by remember { mutableStateOf(lesson.times?.start ?: LocalTime.midnight) }
    var end by remember { mutableStateOf(lesson.times?.end ?: LocalTime.midnight) }
    val toIdentical = identicalCount > 1 && applyToIdentical

    fun save() {
        val changed = editableFields.mapNotNull { field ->
            val value = values.getValue(field).trim()
            if (value == lesson[field].orEmpty()) null else field to value.ifEmpty { null }
        }
        if (periods.isEmpty()) {
            if (day != lesson.day || lesson.times != ImportTimes(start, end)) onChange(ImportLessonChange.Times(day, start, end))
        } else {
            val span = periods.count { it.number in first..maxOf(first, last) }.coerceAtLeast(1)
            if (day != lesson.day || first != lesson.period || span != lesson.span) onChange(ImportLessonChange.Slot(day, first, span))
        }
        if (changed.isNotEmpty()) onChange(ImportLessonChange.Values(changed, toIdentical))
        dismiss()
    }

    NavigationStack {
        NavigationPage(
            l10n("import.edit.title"), leading = { ToolbarButton(null, l10n("editor.common.cancel"), { dismiss() }) },
            trailing = {
                ToolbarButton(null, l10n("editor.common.done"), ::save, enabled = values.getValue(ImportField.subject).isNotBlank() && (periods.isNotEmpty() || end > start), bold = true)
            },
        ) {
            Form {
                if (lesson.sourceText.isNotEmpty()) Section(header = l10n("import.edit.readAs")) {
                    SelectionContainer { Text(lesson.sourceText, font = Font.body.monospaced()) }
                }
                if (lesson.needsReview && lesson.reasons.isNotEmpty()) Section(header = l10n("import.edit.why")) {
                    for (reason in lesson.reasons.sorted()) Label(l10n(reason.l10nKey), AppSymbol.warning, iconColor = Color.changed)
                }
                Section(header = l10n("import.edit.fields")) {
                    for (field in editableFields) {
                        val label = l10n(field.l10nKey)
                        val capitals = if (field == ImportField.room) KeyboardCapitalization.Characters else KeyboardCapitalization.Sentences
                        TextField(
                            values.getValue(field), { values[field] = it }, label, prompt = label,
                            keyboard = KeyboardOptions(capitalization = capitals, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                        )
                    }
                }
                Section(header = l10n("editor.slot.header")) {
                    MenuPicker(l10n("editor.lesson.day"), Weekday.week(startingAt = model.calendarContext.firstWeekday), day, { day = it }) { formatter.weekdayName(it) }
                    if (periods.isEmpty()) {
                        TimeRow(l10n("editor.slot.start"), start, { start = it })
                        TimeRow(l10n("editor.slot.end"), end, { end = it })
                    } else {
                        fun title(period: ImportPeriod, time: LocalTime) = model.renderer.format("editor.period.withTimes", formatter.number(period.number), formatter.time(time))
                        val chosen = { number: Int -> periods.firstOrNull { it.number == number } ?: periods[0] }
                        MenuPicker(l10n("editor.slot.start"), periods, chosen(first), { first = it.number; last = maxOf(last, first) }) { title(it, it.start) }
                        MenuPicker(l10n("editor.slot.end"), periods.filter { it.number >= first }, chosen(last), { last = it.number }) { title(it, it.end) }
                    }
                }
                if (identicalCount > 1) Section(footer = l10n("import.edit.applyToIdentical.footer")) {
                    Toggle(model.renderer.format("import.edit.applyToIdentical", identicalCount), applyToIdentical, { applyToIdentical = it })
                }
                Section {
                    if (lesson.needsReview) ButtonRow(l10n("import.edit.looksRight"), {
                        onChange(ImportLessonChange.Confirm(toIdentical))
                        dismiss()
                    }, icon = "checkmark.circle")
                    ButtonRow(l10n("import.edit.remove"), {
                        onChange(ImportLessonChange.Remove(toIdentical))
                        dismiss()
                    }, icon = AppSymbol.delete.rawValue, destructive = true)
                }
            }
        }
    }
}

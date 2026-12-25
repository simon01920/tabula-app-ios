package sk.simondev.tabula.editors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.appshell.ProtectsUnsavedWork
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.editors.*
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.state.ApplyResult

// Shared building blocks of the editors: the Cancel/Save scaffold with dirty-state confirmation, the inline result of
// `AppModel.apply`, date/time rows and the impact-confirmation sheet. Text fields are in :design.

/**
 * A page with Cancel / Save, a Form for [content] and a discard confirmation when there are unsaved edits. As a sheet
 * (default), or [embedded] in a parent navigation stack: there the back button leaves while nothing is edited, and is replaced
 * by Cancel (tab bar hidden) while there are edits, so leaving can never drop them silently.
 *
 * [save] applies the draft; null = nothing to apply. An applied change closes the editor, after an acknowledgement when it
 * introduced validation warnings. [isBusy]: work outside the draft still runs (an attachment copy). [startsDirty]: the
 * initial draft already holds typed input. [bottomBar]: as in `NavigationPage`. [presentations]: sheets of the form that read or write the draft.
 */
@Composable
fun <Draft : Any> EditorScaffold(
    title: String,
    initial: Draft,
    canSave: (Draft) -> Boolean,
    save: (Draft) -> ApplyResult?,
    embedded: Boolean = false,
    isBusy: Boolean = false,
    startsDirty: Boolean = false,
    confirmTitle: String = l10n("editor.common.save"),
    bottomBar: (@Composable () -> Unit)? = null,
    presentations: @Composable (draft: Draft, edit: ((Draft) -> Draft) -> Unit) -> Unit = { _, _ -> },
    content: @Composable (draft: Draft, edit: ((Draft) -> Draft) -> Unit) -> Unit,
) {
    // null = unchanged, so a new `initial` still shows.
    var edited by remember { mutableStateOf<Draft?>(null) }
    var result by remember { mutableStateOf<ApplyResult?>(null) }
    var confirmingDiscard by remember { mutableStateOf(false) }
    var warnings by remember { mutableStateOf(emptyList<ApplyWarningLine>()) }
    val renderer = appModel.renderer
    val dismiss = LocalDismiss.current
    val current = edited ?: initial
    val isDirty = startsDirty || (edited != null && edited != initial)
    val guarded = isDirty || isBusy
    val edit: ((Draft) -> Draft) -> Unit = { change -> edited = change(edited ?: initial) }

    fun commit() {
        val draft = edited ?: initial
        if (isBusy || !canSave(draft)) return
        when (val outcome = save(draft) ?: return) {
            // The change is stored; warnings never block, but the user sees them before the editor closes.
            is ApplyResult.Applied -> ApplyWarnings.lines(outcome.warnings).let { if (it.isEmpty()) dismiss() else warnings = it }
            else -> result = outcome
        }
    }

    if (embedded) {
        HidesTabBar(guarded)
        OnBack(guarded) { confirmingDiscard = true }
    } else InteractiveDismissDisabled(guarded) { confirmingDiscard = true }
    ProtectsUnsavedWork(guarded)
    val page: @Composable () -> Unit = {
        NavigationPage(
            title, hidesBack = embedded && guarded, bottomBar = bottomBar,
            leading = if (embedded && !guarded) null else ({
                ToolbarButton(null, l10n("editor.common.cancel"), { if (guarded) confirmingDiscard = true else dismiss() })
            }),
            trailing = { ToolbarButton(null, confirmTitle, ::commit, enabled = !isBusy && canSave(current) && (!embedded || isDirty), bold = true) },
        ) {
            Form {
                result?.let { ApplyResultSection(it) }
                content(current, edit)
            }
        }
    }
    // Around the stack: pushed pages of the editor show errors too.
    CompositionLocalProvider(LocalEditorErrorsVisible provides ValidationVisibility.errorsVisible(edited != null)) {
        if (embedded) page() else NavigationStack(root = page)
    }
    presentations(current, edit)
    ConfirmationDialog(
        l10n("editor.common.discard.title"), confirmingDiscard, { confirmingDiscard = false },
        l10n(if (isBusy) "editor.common.discard.busyMessage" else "editor.common.discard.message"),
        listOf(
            AlertAction(l10n("editor.common.discard"), AlertAction.Role.Destructive) { dismiss() },
            AlertAction(l10n("editor.common.keepEditing"), AlertAction.Role.Cancel),
        ),
    )
    Alert(
        l10n("editor.warnings.title"), warnings.isNotEmpty(), { warnings = emptyList() }, warnings.joinToString("\n") { it.text(renderer) },
        listOf(AlertAction(l10n("editor.warnings.ok")) { dismiss() }),
    )
}

private fun ApplyWarningLine.text(renderer: LocalizedTextRenderer): String {
    if (takesCount) return renderer.format(messageKey, count)
    val message = renderer.string(messageKey)
    val entity = entityKey ?: return message
    return renderer.format("editor.warnings.line", renderer.string(entity), message)
}

/** The inline error of a refused `apply` (errors block; the editor stays open so nothing is lost). */
@Composable
fun ApplyResultSection(result: ApplyResult) {
    val renderer = appModel.renderer
    when (result) {
        is ApplyResult.Applied -> {}
        is ApplyResult.Rejected -> Section(headerContent = { Label(l10n("editor.error.rejected.title"), "exclamationmark.octagon.fill", color = Color.red) }) {
            result.errors.forEach { issue ->
                Column(Modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(2.dp)) {
                    Text(renderer.string(issue.entityTypeName), font = Font.caption, color = Color.secondary)
                    Text(renderer.string(issue.message))
                }
            }
        }
        ApplyResult.ReadOnly -> Section { Label(l10n("editor.error.readOnly"), "lock.fill") }
        is ApplyResult.Failed -> Section { Label(l10n("editor.error.failed"), "exclamationmark.triangle.fill", color = Color.red) }
    }
}

/** An editor opened for something that does not exist (e.g. no timetable yet): a message, and Close unless [embedded]. */
@Composable
fun EditorUnavailableView(message: String, embedded: Boolean = false) {
    val dismiss = LocalDismiss.current
    NavigationPage("", leading = if (embedded) null else ({ SheetCloseButton(dismiss) })) {
        ContentUnavailableView(l10n("editor.unavailable.title"), "square.and.pencil", description = message)
    }
}

/** A time-of-day row with the app's 12/24-hour clock. */
@Composable
fun TimeRow(title: String, time: LocalTime, onChange: (LocalTime) -> Unit, modifier: Modifier = Modifier) =
    TimePicker(title, time, onChange, modifier = modifier, is24Hour = appModel.formatter.is24Hour, shown = appModel.formatter.time(time))

/** Whether the app shows a 24-hour clock (setting, else the device). */
val TimetableFormatter.is24Hour: Boolean get() = formats.pattern("jmm", locale).any { it == 'H' || it == 'k' }

/** A date row; the calendar starts with the app's first weekday. */
@Composable
fun DateRow(title: String, date: LocalDate, onChange: (LocalDate) -> Unit, range: ClosedRange<LocalDate>? = null, modifier: Modifier = Modifier) =
    DatePicker(title, date, onChange, modifier = modifier, firstWeekday = appModel.calendarContext.firstWeekday, range = range, shown = appModel.formatter.date(date))

/** The rows of a time slot (period picker + span, or start / end). [schedule]: the default bell schedule, null for free-form. */
@Composable
fun SlotEditorRows(slot: SlotDraft, schedule: BellSchedule?, onChange: (SlotDraft) -> Unit) {
    val labels = EditorLabels(appModel.renderer)
    if (schedule != null) {
        val names = mapOf(SlotDraft.Mode.period to l10n("editor.slot.mode.period"), SlotDraft.Mode.time to l10n("editor.slot.mode.time"))
        AdaptiveSegmentedPicker(l10n("editor.slot.mode"), names.keys.toList(), slot.mode, { onChange(slot.withMode(it, schedule)) }) { names.getValue(it) }
    }
    when (slot.mode) {
        SlotDraft.Mode.period -> {
            val periods = SlotDraft.lessonPeriods(schedule)
            val choose = l10n("editor.slot.period.choose")
            val options = (if (slot.periodID == null) listOf(null) else emptyList()) + periods.map { it.id }
            MenuPicker(l10n("editor.slot.period"), options, slot.periodID, { onChange(slot.copy(periodID = it)) }) { id ->
                val index = periods.indexOfFirst { it.id == id }
                if (index < 0) choose else labels.period(periods[index], index + 1)
            }
            val maxSpan = slot.maxSpan(schedule)
            if (maxSpan > 1) ValueStepper(l10n("editor.slot.span"), slot.span, { onChange(slot.copy(span = it)) }, 1..maxSpan, valueText = appModel.formatter.number(slot.span))
        }
        SlotDraft.Mode.time -> {
            TimeRow(l10n("editor.slot.start"), slot.start, { onChange(slot.copy(start = it)) })
            TimeRow(l10n("editor.slot.end"), slot.end, { onChange(slot.copy(end = it)) })
        }
    }
}

/** Display names of days and periods of one timetable. */
class EditorLabels(private val renderer: LocalizedTextRenderer) {
    fun day(key: DayKey, timetable: Timetable): String = when (key) {
        is DayKey.Weekday -> renderer.formatter.weekdayName(key.weekday)
        is DayKey.CycleDay -> (timetable.rotation as? RotationScheme.DayCycle)?.let { DayChoices.label(key.index, it.cycle.labels) }
            ?: renderer.format("editor.cycleDay.name", key.index)
    }

    /** "Period 3 · 9:55 – 10:40" (label instead of the number when the period has one). */
    fun period(period: Period, ordinal: Int?): String {
        val times = renderer.formatter.timeRange(period.start, period.end)
        val name = EditorText.trimmedOrNil(period.label) ?: ordinal?.let { renderer.format("editor.period.number", it) } ?: return times
        return renderer.format("editor.period.withTimes", name, times)
    }
}

/** What a destructive action removes: a catalog key with one number (plural variations). */
data class ImpactRow(val key: String, val count: Int)

/** A confirmation sheet that lists what will be removed (an alert cannot show a list). Show it in a [Sheet] with [ImpactDetents]. */
@Composable
fun ImpactConfirmation(title: String, subject: String, rows: List<ImpactRow>, note: String?, action: String, onConfirm: () -> Unit) {
    val renderer = appModel.renderer
    val dismiss = LocalDismiss.current
    NavigationPage(title, leading = { ToolbarButton(null, l10n("editor.common.cancel"), dismiss) }) {
        Form {
            Section { Text(subject, font = Font.headline) }
            val visible = rows.filter { it.count > 0 }
            if (visible.isNotEmpty()) Section(l10n("editor.impact.removes")) {
                visible.forEach { row -> key(row.key) { Text(renderer.format(row.key, row.count)) } }
            }
            if (note != null) Section { Text(note, font = Font.footnote, color = Color.secondary) }
            Section { DestructiveRow(action) { dismiss(); onConfirm() } }
        }
    }
}

val ImpactDetents = listOf(Detent.Medium, Detent.Large)

/** The centred red button row of the editors. */
@Composable
fun DestructiveRow(title: String, enabled: Boolean = LocalEnabled.current, onClick: () -> Unit) =
    ButtonRow(title, onClick, TallTapRow, enabled = enabled, destructive = true, centered = true)

/** Picks seed data for routes opened without ids (`editor.lesson`). */
object EditorSeedPicker {
    fun firstLesson(model: AppModel): Lesson? {
        val timetable = model.activeTimetable ?: return null
        return model.database?.lessons.orEmpty().filter { !it.isDeleted && it.timetableID == timetable.id }
            .minWithOrNull(compareBy({ it.occurrence.day }, { it.id }))
    }

    fun firstSubject(model: AppModel): Subject? {
        val timetable = model.activeTimetable ?: return null
        return model.database?.let { SubjectOrder.live(it, timetable.id, model.formatter.locale) }?.firstOrNull()
    }
}

/** The live default bell schedule of [timetable]; null for free-form timetables. */
fun TabulaDatabase.defaultSchedule(timetable: Timetable): BellSchedule? =
    (timetable.timeStructure as? TimeStructure.BellSchedule)?.let { structure -> bellSchedules.firstOrNull { it.id == structure.defaultID && !it.isDeleted } }

/** The timetable with [id], else the active one. */
fun AppModel.timetable(id: EntityID<Timetable>?): Timetable? = id?.let { wanted -> timetables.firstOrNull { it.id == wanted } } ?: activeTimetable

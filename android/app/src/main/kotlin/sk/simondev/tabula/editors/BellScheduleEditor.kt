package sk.simondev.tabula.editors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.SystemIDGenerator
import sk.simondev.tabula.core.support.next
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.editors.*
import sk.simondev.tabula.logic.formatting.DynamicL10nKeys
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.theme.AppSymbol

private typealias EditBells = ((BellSetDraft) -> BellSetDraft) -> Unit

/**
 * One schedule at a time (regular, weekday variants, schedules for single dates), one row per period with the break before the
 * next one, a period page, Regenerate, New and Delete Schedule. Periods used by lessons and schedules used by day changes
 * cannot be deleted; an end before the start blocks saving; overlaps only warn.
 * [opensFirstPeriod]: opens the first period's page at once (screenshot route).
 */
@Composable
fun BellScheduleEditorView(timetableID: EntityID<Timetable>? = null, embedded: Boolean = false, opensFirstPeriod: Boolean = false) {
    val model = appModel
    val fallbackID = remember { SystemIDGenerator().next<BellSchedule>() }
    val database = model.database
    val timetable = model.timetable(timetableID)
    if (database == null || timetable == null) return EditorUnavailableView(l10n("editor.bell.unavailable"), embedded)
    val initial = BellSetDraft.of(timetable, database.bellSchedules, l10n("editor.bell.defaultName")) { fallbackID }
    val periodUsage = BellSetDraft.periodUsage(database.lessons, database.overrides, timetable.id)
    val scheduleUsage = BellSetDraft.scheduleUsage(database.overrides, timetable.id)
    EditorScaffold(
        l10n("editor.bell.title"), initial, { !it.hasBlockingIssues && !it.defaultHasNoLessons },
        { model.apply(DatabaseMutation.batch(it.mutations(timetable), "bell schedule")) }, embedded,
    ) { draft, edit -> BellFormContent(draft, edit, timetable, periodUsage, scheduleUsage, opensFirstPeriod) }
}

@Composable
private fun BellFormContent(
    draft: BellSetDraft, edit: EditBells, timetable: Timetable,
    periodUsage: Map<EntityID<Period>, Int>, scheduleUsage: Map<EntityID<BellSchedule>, Int>, opensFirstPeriod: Boolean,
) {
    val model = appModel
    val renderer = model.renderer
    // Which schedule is shown is not part of the draft; null = the default one.
    var selected by remember { mutableStateOf<EntityID<BellSchedule>?>(null) }
    val entry = selected?.let(draft::entry) ?: draft.defaultEntry
    val isDefault = entry.id == draft.defaultEntry.id
    val untitled = l10n("editor.bell.untitled")
    fun name(of: BellSetDraft.Entry) = EditorText.trimmedOrNil(of.name) ?: untitled

    Section(footerContent = when {
        EditorText.trimmedOrNil(entry.name) == null -> ({ ValidationMessage(l10n("editor.bell.issue.noName"), ValidationSeverity.hint) })
        isDefault -> ({ Text(l10n("editor.bell.default.footer")) })
        entry.weekdays.isEmpty() -> ({ Text(l10n("editor.bell.occasional.footer")) })
        else -> null
    }) {
        if (draft.entries.size > 1) MenuPicker(l10n("editor.bell.schedule"), draft.entries.map { it.id }, entry.id, { selected = it }) { id -> draft.entry(id)?.let(::name).orEmpty() }
        // Keyed: another schedule is another field, not a changed text.
        key(entry.id) { LabeledTextField(l10n("editor.bell.name"), entry.name, { text -> edit { it.renaming(entry.id, text) } }) }
    }
    if (!isDefault) Section(l10n("editor.bell.usedOn")) {
        WeekdayChips(Weekday.week(model.calendarContext.firstWeekday).filter { it in timetable.enabledDays }, { it in entry.weekdays }) { day, on ->
            edit { it.assigning(if (on) entry.weekdays + day else entry.weekdays - day, entry.id) }
        }
    }
    PeriodsSection(draft, edit, entry, isDefault, periodUsage, opensFirstPeriod)

    val usedByChanges = scheduleUsage[entry.id] ?: 0
    Section(footer = when {
        isDefault -> l10n("editor.bell.newSchedule.footer")
        usedByChanges > 0 -> renderer.format("editor.bell.schedule.inUse", usedByChanges)
        else -> null
    }) {
        ButtonRow(l10n("editor.bell.newSchedule"), {
            val id = SystemIDGenerator().next<BellSchedule>()
            edit { it.addingSchedule(entry.id, renderer.format("editor.bell.newName", it.entries.size + 1), id) }
            selected = id
        }, TallTapRow, icon = "plus.square.on.square")
        if (!isDefault) ButtonRow(l10n("editor.bell.deleteSchedule"), { edit { it.removingVariant(entry.id) }; selected = null }, TallTapRow, icon = "trash", enabled = usedByChanges == 0, destructive = true)
    }
}

@Composable
private fun PeriodsSection(draft: BellSetDraft, edit: EditBells, entry: BellSetDraft.Entry, isDefault: Boolean, periodUsage: Map<EntityID<Period>, Int>, opensFirstPeriod: Boolean) {
    val renderer = appModel.renderer
    val issues = BellSetDraft.issues(entry)
    val rows = BellSetDraft.rows(entry)
    val noLessons = isDefault && draft.defaultHasNoLessons
    val endBeforeStart = BellSetDraft.PeriodIssue.endBeforeStart in issues.values
    val overlaps = BellSetDraft.PeriodIssue.overlaps in issues.values
    var showsFirst by remember { mutableStateOf<EntityID<Period>?>(null) }
    LaunchedEffect(Unit) { if (opensFirstPeriod) showsFirst = rows.firstOrNull()?.period?.id }

    Section(l10n("editor.bell.periods"), footerContent = if (!noLessons && !endBeforeStart && !overlaps) null else ({
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (noLessons) Text(l10n("editor.bell.issue.noLessons"))
            if (endBeforeStart) ValidationMessage(l10n("editor.bell.issue.endBeforeStart"))
            if (overlaps) Label(l10n("editor.bell.issue.overlap"), "exclamationmark.triangle.fill")
        }
    })) {
        rows.forEach { row ->
            key(row.period.id) {
                NavigationLink({ PeriodDetailView(draft, edit, entry.id, row.period.id, periodUsage[row.period.id] ?: 0) }, TallTapRow) { PeriodRowLabel(row, issues[row.period.id]) }
                row.gapAfterMinutes?.let { Text(renderer.format("editor.bell.breakLine", it), Modifier.padding(start = 40.dp), Font.footnote, Color.secondary) }
            }
        }
        ButtonRow(l10n("editor.bell.addPeriod"), { val id = SystemIDGenerator().next<Period>(); edit { it.addingPeriod(entry.id, id) } }, TallTapRow, icon = "plus.circle")
        NavigationLink({ RegenerateView(entry, edit, periodUsage.keys) }, TallTapRow) { Text(l10n("editor.bell.regenerate")) }
    }
    NavigationDestination(showsFirst, { showsFirst = null }) { PeriodDetailView(draft, edit, entry.id, it, periodUsage[it] ?: 0) }
}

/** "1   08:00–08:45" with the period's name (or "Lunch" / "Break") underneath. One TalkBack element. */
@Composable
private fun PeriodRowLabel(row: BellSetDraft.Row, issue: BellSetDraft.PeriodIssue?) {
    val formatter = appModel.formatter
    val subtitle = EditorText.trimmedOrNil(row.period.label) ?: if (row.period.kind != PeriodKind.lesson) l10n(DynamicL10nKeys.periodKind(row.period.kind)) else null
    Row(Modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp)) {
        Text(row.ordinal?.let(formatter::number).orEmpty(), Modifier.widthIn(min = 28.dp), Font.body.semibold().monospacedDigit())
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text(formatter.timeRange(row.period.start, row.period.end), font = Font.body.monospacedDigit())
            if (subtitle != null) Text(subtitle, font = Font.footnote, color = Color.secondary)
        }
        when (issue) {
            BellSetDraft.PeriodIssue.endBeforeStart -> Icon(AppSymbol.error, color = Color.correction, label = l10n("editor.bell.issue.endBeforeStart.row"))
            BellSetDraft.PeriodIssue.overlaps -> Icon("exclamationmark.triangle.fill", color = Color.orange, label = l10n("editor.bell.issue.overlap.row"))
            null -> {}
        }
    }
}

/** Name, kind, start and end of one period; Delete Period is off, with the reason, while lessons use it. */
@Composable
private fun PeriodDetailView(draft: BellSetDraft, edit: EditBells, entryID: EntityID<BellSchedule>, periodID: EntityID<Period>, usage: Int) {
    val renderer = appModel.renderer
    val dismiss = LocalDismiss.current
    val entry = draft.entry(entryID)
    val row = entry?.let(BellSetDraft::rows)?.firstOrNull { it.period.id == periodID }
    // Still shown while the page slides away after Delete.
    var last by remember { mutableStateOf(row) }
    if (row != null) last = row
    val shown = last ?: return
    val period = shown.period
    val issue = entry?.let(BellSetDraft::issues)?.get(periodID)
    fun change(next: Period) = edit { it.withPeriod(next, entryID) }
    val title = EditorText.trimmedOrNil(period.label) ?: shown.ordinal?.let { renderer.format("editor.period.number", it) } ?: l10n(DynamicL10nKeys.periodKind(period.kind))
    NavigationPage(title) {
        Form {
            Section(footer = l10n("editor.bell.name.footer")) {
                LabeledTextField(l10n("editor.bell.name"), period.label.orEmpty(), { text -> change(period.copy(label = text.takeIf { EditorText.trimmedOrNil(it) != null })) })
                val kinds = (PeriodKind.knownValues + period.kind).distinct()
                val names = kinds.associateWith { if (it.isKnown) l10n(DynamicL10nKeys.periodKind(it)) else it.rawValue }
                MenuPicker(l10n("editor.bell.kind"), kinds, period.kind, { change(period.copy(kind = it)) }) { names.getValue(it) }
            }
            Section(footerContent = when (issue) {
                BellSetDraft.PeriodIssue.endBeforeStart -> ({ ValidationMessage(l10n("editor.bell.issue.endBeforeStart")) })
                BellSetDraft.PeriodIssue.overlaps -> ({ Label(l10n("editor.bell.issue.overlap.row"), "exclamationmark.triangle.fill") })
                null -> null
            }) {
                TimeRow(l10n("editor.slot.start"), period.start, { change(period.copy(start = it)) })
                TimeRow(l10n("editor.slot.end"), period.end, { change(period.copy(end = it)) })
            }
            if (usage > 0) Section { Label(renderer.format("editor.bell.usedByLessons", usage), "info.circle") }
            Section(footer = if (usage > 0) l10n("editor.bell.deletePeriod.inUse") else null) {
                DestructiveRow(l10n("editor.bell.deletePeriod"), enabled = usage == 0) { edit { it.removingPeriod(periodID, entryID, emptySet()) }; dismiss() }
            }
        }
    }
}

/** First start, lesson length, breaks and count with a preview, then Replace Periods. Lessons keep their periods. */
@Composable
private fun RegenerateView(entry: BellSetDraft.Entry, edit: EditBells, inUse: Set<EntityID<Period>>) {
    val formatter = appModel.formatter
    val dismiss = LocalDismiss.current
    var edited by remember { mutableStateOf<BellRegeneration?>(null) }
    val values = edited ?: BellRegeneration.of(entry)
    val minimum = BellRegeneration.minimumCount(entry, inUse)
    val counts = BellRegeneration.lessonCountRange
    NavigationPage(l10n("editor.bell.regenerate.title")) {
        Form {
            Section(footer = if (minimum > counts.first) l10n("editor.bell.regenerate.minimum.footer") else null) {
                TimeRow(l10n("editor.bell.regenerate.firstStart"), values.firstStart, { edited = values.copy(firstStart = it) })
                ValueStepper(l10n("editor.bell.regenerate.lessonMinutes"), values.lessonMinutes, { edited = values.copy(lessonMinutes = it) }, BellRegeneration.lessonMinutesRange)
                ValueStepper(l10n("editor.bell.regenerate.shortBreak"), values.shortBreakMinutes, { edited = values.copy(shortBreakMinutes = it) }, BellRegeneration.breakMinutesRange)
                ValueStepper(l10n("editor.bell.regenerate.longBreak"), values.longBreakMinutes, { edited = values.copy(longBreakMinutes = it) }, BellRegeneration.breakMinutesRange)
                ValueStepper(l10n("editor.bell.regenerate.count"), values.lessonCount, { edited = values.copy(lessonCount = it) }, maxOf(minimum, counts.first)..counts.last)
            }
            Section(l10n("editor.bell.regenerate.preview")) {
                values.preview.forEachIndexed { index, time ->
                    Row(Modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        Text(formatter.number(index + 1), Modifier.widthIn(min = 28.dp), Font.body.semibold().monospacedDigit())
                        Text(formatter.timeRange(time.start, time.end), font = Font.body.monospacedDigit())
                    }
                }
            }
            Section(footer = l10n("editor.bell.regenerate.footer")) {
                ButtonRow(l10n("editor.bell.regenerate.apply"), {
                    val ids = SystemIDGenerator()
                    edit { it.regenerating(entry.id, values, inUse) { ids.next() } }
                    dismiss()
                }, TallTapRow, enabled = values.preview.isNotEmpty(), centered = true)
            }
        }
    }
}

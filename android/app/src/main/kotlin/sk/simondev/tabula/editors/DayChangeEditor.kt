package sk.simondev.tabula.editors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.SystemIDGenerator
import sk.simondev.tabula.core.support.next
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.editors.*
import sk.simondev.tabula.logic.editors.ValidationSeverity as LogicSeverity
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.state.AppModel

/**
 * "Change for this day": one change of one date (cancel or change a lesson, no school, another bell schedule, another day's
 * timetable, an extra lesson). Changes that already exist on the date are listed and can be undone.
 * [date] null = today; [lessonID] preselects a lesson.
 */
@Composable
fun DayChangeEditorView(date: LocalDate? = null, lessonID: EntityID<Lesson>? = null, timetableID: EntityID<Timetable>? = null) {
    val model = appModel
    val newID = remember { SystemIDGenerator().next<ScheduleOverride>() }
    var editingBell by remember { mutableStateOf(false) }
    val database = model.database
    val timetable = model.timetable(timetableID)
    if (database == null || timetable == null) return EditorUnavailableView(l10n("editor.dayChange.unavailable"))
    val day = date ?: model.today
    // A tapped lesson keeps "Change a lesson" even when it cannot be preselected (cancelled that day).
    val initial = DayChangeDraft.new(
        timetable, day, DayChangeDraft.preselectedLesson(lessonID, lessonEntries(model, timetable, day).map { it.lessonID }),
        if (lessonID == null) null else DayChangeDraft.Kind.changeLesson, database.defaultSchedule(timetable), newID,
    )
    EditorScaffold(
        l10n("editor.dayChange.title"), initial, { it.canSave }, { draft -> draft.makeOverride()?.let { model.apply(DatabaseMutation.upsert(it)) } },
        presentations = { _, _ -> Sheet(editingBell, { editingBell = false }) { NavigationStack { BellScheduleEditorView(timetable.id) } } },
    ) { draft, edit -> DayChangeFormContent(draft, edit, timetable) { editingBell = true } }
}

/** One lesson of the chosen date, for the lesson picker. */
data class DayLessonEntry(val lessonID: EntityID<Lesson>, val subjectName: String, val start: LocalTime, val end: LocalTime)

/** The recurring lessons that take place on [date] (candidates for cancel / change). */
private fun lessonEntries(model: AppModel, timetable: Timetable, date: LocalDate): List<DayLessonEntry> =
    model.resolver(timetable.id)?.resolution(date)?.schedule?.entries.orEmpty().mapNotNull { entry ->
        val source = entry.source as? ResolvedLesson.Source.Lesson
        if (entry.status == ResolvedLesson.Status.cancelled || source == null) null
        else DayLessonEntry(source.id, entry.subject.name, entry.startTime, entry.endTime)
    }

@Composable
private fun DayChangeFormContent(draft: DayChangeDraft, edit: ((DayChangeDraft) -> DayChangeDraft) -> Unit, timetable: Timetable, onEditBell: () -> Unit) {
    val model = appModel
    val renderer = model.renderer
    val labels = EditorLabels(renderer)
    val database = model.database
    val entries = lessonEntries(model, timetable, draft.date)
    val subjects = database?.let { SubjectOrder.live(it, timetable.id, model.formatter.locale) }.orEmpty()
    val schedules = database?.bellSchedules.orEmpty().filter { !it.isDeleted && it.timetableID == timetable.id }.sortedWith(compareBy({ it.name }, { it.id }))
    val defaultSchedule = database?.defaultSchedule(timetable)
    val issues = messages(draft.issues.map { l10n(it.l10nKey) to if (it.severity == LogicSeverity.hint) ValidationSeverity.Hint else ValidationSeverity.Error })
    val slotIssues = messages(draft.slotIssues.map { l10n(it.l10nKey) to ValidationSeverity.Error })
    fun explained(text: String): @Composable () -> Unit = { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { Text(text); issues?.invoke() } }

    // The date once: the picker row only.
    Section {
        DateRow(l10n("editor.dayChange.date"), draft.date, { date ->
            val there = lessonEntries(model, timetable, date)
            edit { it.copy(date = date).let { next -> if (next.lessonID != null && there.none { e -> e.lessonID == next.lessonID }) next.selectingLesson(there.firstOrNull()?.lessonID) else next } }
        })
    }
    val kinds = DayChangeDraft.Kind.entries.filter { kind ->
        (kind != DayChangeDraft.Kind.shortDay || DayChangeDraft.offersShortDay(timetable)) &&
            (kind !in DayChangeDraft.kindsNeedingLesson || entries.isNotEmpty() || draft.kind == kind)
    }
    val kindNames = kinds.associateWith { l10n(it.l10nKey) }
    Section(l10n("editor.dayChange.kind"), if (entries.isEmpty()) l10n("editor.dayChange.noLessons") else null) {
        InlinePicker(kinds, draft.kind, { kind -> edit { it.copy(kind = kind) } }, optionIcon = { it.symbolName }) { kindNames.getValue(it) }
    }

    val lessonPicker: @Composable () -> Unit = {
        val choose = l10n("editor.dayChange.lesson.choose")
        MenuPicker(l10n("editor.dayChange.lesson"), (if (draft.lessonID == null) listOf(null) else emptyList()) + entries.map { it.lessonID }, draft.lessonID, { id -> edit { it.selectingLesson(id) } }) { id ->
            entries.firstOrNull { it.lessonID == id }?.let { renderer.format("editor.dayChange.lessonRow", model.formatter.timeRange(it.start, it.end), it.subjectName) } ?: choose
        }
    }
    when (draft.kind) {
        DayChangeDraft.Kind.cancelLesson -> Section(footerContent = issues) { lessonPicker() }
        DayChangeDraft.Kind.changeLesson -> {
            Section(footerContent = issues) { lessonPicker() }
            Section(l10n("editor.dayChange.changes"), l10n("editor.dayChange.changes.footer")) {
                val same = l10n("editor.dayChange.subject.same")
                MenuPicker(l10n("editor.dayChange.subject"), listOf(null) + subjects.map { it.id }, draft.substituteSubjectID, { id -> edit { it.copy(substituteSubjectID = id) } }) { id -> subjects.firstOrNull { it.id == id }?.name ?: same }
                LabeledTextField(l10n("editor.field.room"), draft.room, { text -> edit { it.copy(room = text) } })
                LabeledTextField(l10n("editor.field.building"), draft.building, { text -> edit { it.copy(building = text) } })
                LabeledTextField(l10n("editor.field.teacher"), draft.teacher, { text -> edit { it.copy(teacher = text) } })
                LabeledTextField(l10n("editor.field.notes"), draft.lessonNote, { text -> edit { it.copy(lessonNote = text) } }, keepsLineBreaks = true)
            }
            Section(footerContent = slotIssues) {
                // A move starts at the regular slot of the chosen lesson.
                val regular = database?.lessons?.firstOrNull { it.id == draft.lessonID }?.slot
                Toggle(l10n("editor.dayChange.move"), draft.moves, { on -> edit { it.withMoves(on, regular) } })
                if (draft.moves) SlotEditorRows(draft.movedSlot, defaultSchedule) { slot -> edit { it.copy(movedSlot = slot) } }
            }
        }
        DayChangeDraft.Kind.cancelDay -> Section(footer = l10n("editor.dayChange.cancelDay.footer")) {
            LabeledTextField(l10n("editor.dayChange.note"), draft.note, { text -> edit { it.copy(note = text) } })
        }
        DayChangeDraft.Kind.shortDay -> Section(footerContent = explained(l10n("editor.dayChange.bell.footer"))) {
            val choose = l10n("editor.dayChange.bell.choose")
            MenuPicker(l10n("editor.dayChange.bell"), (if (draft.bellScheduleID == null) listOf(null) else emptyList()) + schedules.map { it.id }, draft.bellScheduleID, { id -> edit { it.copy(bellScheduleID = id) } }) { id -> schedules.firstOrNull { it.id == id }?.name ?: choose }
            ButtonRow(l10n("editor.dayChange.bell.edit"), onEditBell, TallTapRow, icon = "bell")
        }
        DayChangeDraft.Kind.followDay -> Section(footerContent = explained(l10n("editor.dayChange.follow.footer"))) {
            val choose = l10n("editor.dayChange.follow.choose")
            val days = DayChoices.keys(timetable, model.calendarContext.firstWeekday)
            MenuPicker(l10n("editor.dayChange.follow"), (if (draft.followDay == null) listOf(null) else emptyList()) + days, draft.followDay, { day -> edit { it.copy(followDay = day) } }) { it?.let { day -> labels.day(day, timetable) } ?: choose }
            (timetable.rotation as? RotationScheme.WeekCycle)?.let { rotation ->
                val natural = l10n("editor.dayChange.follow.week.natural")
                MenuPicker(l10n("editor.dayChange.follow.week"), listOf(null) + (1..maxOf(1, rotation.cycle.length)), draft.followCycleWeek, { week -> edit { it.copy(followCycleWeek = week) } }) { it?.let { week -> EditorWeekNames.name(week, timetable, renderer) } ?: natural }
            }
        }
        DayChangeDraft.Kind.extraLesson -> {
            Section(footerContent = issues) {
                val choose = l10n("editor.lesson.subject.choose")
                MenuPicker(l10n("editor.lesson.subject"), (if (draft.extraSubjectID == null) listOf(null) else emptyList()) + subjects.map { it.id }, draft.extraSubjectID, { id -> edit { it.copy(extraSubjectID = id) } }) { id -> subjects.firstOrNull { it.id == id }?.name ?: choose }
                LabeledTextField(l10n("editor.field.room"), draft.extraRoom, { text -> edit { it.copy(extraRoom = text) } })
                LabeledTextField(l10n("editor.field.building"), draft.extraBuilding, { text -> edit { it.copy(extraBuilding = text) } })
                LabeledTextField(l10n("editor.field.teacher"), draft.extraTeacher, { text -> edit { it.copy(extraTeacher = text) } })
                LabeledTextField(l10n("editor.field.notes"), draft.extraNotes, { text -> edit { it.copy(extraNotes = text) } }, keepsLineBreaks = true)
            }
            Section(l10n("editor.slot.header"), footerContent = slotIssues) {
                SlotEditorRows(draft.extraSlot, defaultSchedule) { slot -> edit { it.copy(extraSlot = slot) } }
            }
        }
    }
    ExistingChanges(draft.date, timetable, schedules)
}

/** The changes already stored for the date. "Undo" applies after a confirmation; the draft of this sheet is not affected. */
@Composable
private fun ExistingChanges(date: LocalDate, timetable: Timetable, schedules: List<BellSchedule>) {
    val model = appModel
    val renderer = model.renderer
    val database = model.database ?: return
    var undoing by remember { mutableStateOf<EntityID<ScheduleOverride>?>(null) }
    val existing = database.overrides.filter { !it.isDeleted && it.timetableID == timetable.id && it.date == date }
    val undo = l10n("editor.dayChange.existing.remove")

    fun subjectName(id: EntityID<Subject>) = database.subjects.firstOrNull { it.id == id }?.name.orEmpty()
    fun lessonName(id: EntityID<Lesson>) = database.lessons.firstOrNull { it.id == id }?.let { subjectName(it.subjectID) }.orEmpty()
    fun describe(change: OverrideChange): String = when (change) {
        is OverrideChange.CancelLesson -> renderer.format("editor.dayChange.existing.cancelLesson", lessonName(change.lessonID))
        is OverrideChange.ModifyLesson -> renderer.format("editor.dayChange.existing.changeLesson", lessonName(change.lessonID))
        is OverrideChange.AddLesson -> renderer.format("editor.dayChange.existing.extraLesson", subjectName(change.lesson.subjectID))
        is OverrideChange.CancelDay -> change.note?.takeIf { it.isNotEmpty() }?.let { renderer.format("editor.dayChange.existing.cancelDayNote", it) } ?: renderer.string("editor.dayChange.existing.cancelDay")
        is OverrideChange.UseBellSchedule -> renderer.format("editor.dayChange.existing.shortDay", schedules.firstOrNull { it.id == change.bellScheduleID }?.name.orEmpty())
        is OverrideChange.FollowDay -> renderer.format("editor.dayChange.existing.followDay", EditorLabels(renderer).day(change.day, timetable))
        is OverrideChange.Unknown -> renderer.string("editor.dayChange.existing.unknown")
    }
    if (existing.isNotEmpty()) Section(l10n("editor.dayChange.existing")) {
        existing.forEach { item ->
            key(item.id) {
                Row(TallRow, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Label(describe(item.change), symbol(item.change)) }
                    Button(undo, { undoing = item.id })
                }
            }
        }
    }
    ConfirmationDialog(
        l10n("editor.dayChange.existing.confirm.title"), undoing != null, { undoing = null }, l10n("editor.dayChange.existing.confirm.message"),
        listOf(AlertAction(undo, AlertAction.Role.Destructive, onClick = undoing.let { id -> { if (id != null) model.apply(DatabaseMutation.delete(id)) } }), AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel)),
    )
}

private fun symbol(of: OverrideChange): String = when (of) {
    is OverrideChange.CancelLesson -> DayChangeDraft.Kind.cancelLesson.symbolName
    is OverrideChange.ModifyLesson -> DayChangeDraft.Kind.changeLesson.symbolName
    is OverrideChange.AddLesson -> DayChangeDraft.Kind.extraLesson.symbolName
    is OverrideChange.CancelDay -> DayChangeDraft.Kind.cancelDay.symbolName
    is OverrideChange.UseBellSchedule -> DayChangeDraft.Kind.shortDay.symbolName
    is OverrideChange.FollowDay -> DayChangeDraft.Kind.followDay.symbolName
    is OverrideChange.Unknown -> "questionmark.circle"
}

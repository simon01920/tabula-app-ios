package sk.simondev.tabula.editors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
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
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.SystemIDGenerator
import sk.simondev.tabula.core.support.next
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.VisibleLessonFields
import sk.simondev.tabula.logic.editors.*
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.state.ApplyResult

/** What the lesson editor opens. */
sealed interface LessonEditorTarget {
    data class Existing(val id: EntityID<Lesson>) : LessonEditorTarget
    data class New(val context: NewLessonContext) : LessonEditorTarget
}

/**
 * Subject, day, period(s) or times, weeks, validity, every optional field under "More details", overlap warnings (warn, never
 * block) and delete. Content of a sheet: `.Existing(id)`, or `.New(NewLessonContext(day, slot))` for an empty cell.
 */
@Composable
fun LessonEditorView(target: LessonEditorTarget, timetableID: EntityID<Timetable>? = null) {
    val model = appModel
    val newID = remember { SystemIDGenerator().next<Lesson>() }
    val database = model.database
    val resolved: Pair<Timetable, LessonDraft>? = if (database == null) null else when (target) {
        is LessonEditorTarget.Existing -> database.lessons.firstOrNull { it.id == target.id && !it.isDeleted }?.let { lesson ->
            model.timetables.firstOrNull { it.id == lesson.timetableID }?.let { it to LessonDraft.of(lesson, it, model.today) }
        }
        is LessonEditorTarget.New -> model.timetable(timetableID)?.let { timetable ->
            val subject = target.context.subjectID?.let { id -> database.subjects.firstOrNull { it.id == id && !it.isDeleted } }
            timetable to LessonDraft.new(timetable, target.context, database.defaultSchedule(timetable), subject, model.calendarContext.firstWeekday, newID, model.today)
        }
    }
    if (resolved == null) return EditorUnavailableView(l10n("editor.lesson.unavailable"))
    val (timetable, initial) = resolved
    var creatingSubject by remember { mutableStateOf(false) }
    val dismiss = LocalDismiss.current
    EditorScaffold(
        l10n(if (initial.isNew) "editor.lesson.title.new" else "editor.lesson.title.edit"), initial,
        { it.canSave(timetable) }, { draft -> draft.makeLesson(timetable)?.let { model.apply(DatabaseMutation.upsert(it)) } },
        presentations = { _, edit ->
            Sheet(creatingSubject, { creatingSubject = false }) {
                NavigationStack {
                    SubjectEditorView(null, timetable.id) { id ->
                        // Already stored; the draft keeps everything typed so far and never loses the selection.
                        val subject = model.database?.subjects?.firstOrNull { it.id == id }
                        edit { if (subject != null) it.selecting(subject) else it.copy(subjectID = id) }
                    }
                }
            }
        },
    ) { draft, edit -> LessonFormContent(draft, edit, timetable, { creatingSubject = true }, dismiss) }
}

/** Emoji + name as one text, or the name alone (an SF Symbol is shown as the option's icon). */
internal fun subjectOption(subject: Subject, renderer: LocalizedTextRenderer): String =
    (subject.symbol as? SubjectSymbol.Emoji)?.let { renderer.format("editor.subject.emojiName", it.value, subject.name) } ?: subject.name

@Composable
private fun LessonFormContent(draft: LessonDraft, edit: ((LessonDraft) -> LessonDraft) -> Unit, timetable: Timetable, onNewSubject: () -> Unit, dismiss: () -> Unit) {
    val model = appModel
    val renderer = model.renderer
    val database = model.database
    val labels = EditorLabels(renderer)
    val subjects = database?.let { SubjectOrder.live(it, timetable.id, model.formatter.locale) }.orEmpty()
    val issues = draft.issues(timetable)

    val chooseSubject = l10n("editor.lesson.subject.choose")
    Section(footer = if (LessonDraft.Issue.noSubject in issues) l10n(LessonDraft.Issue.noSubject.l10nKey) else null) {
        LongValuePicker(
            l10n("editor.lesson.subject"), (if (draft.subjectID == null) listOf(null) else emptyList()) + subjects.map { it.id }, draft.subjectID,
            { id ->
                val subject = subjects.firstOrNull { it.id == id }
                edit { current -> current.copy(subjectID = id).let { if (it.isNew && subject != null) it.applyingSubjectDefaults(subject) else it } }
            },
        ) { id -> subjects.firstOrNull { it.id == id }?.let { subjectOption(it, renderer) } ?: chooseSubject }
        ButtonRow(l10n("editor.lesson.subject.new"), onNewSubject, TallTapRow, icon = "plus.circle")
    }
    Section {
        val days = DayChoices.keys(timetable, model.calendarContext.firstWeekday).let { if (draft.day in it) it else it + draft.day }
        MenuPicker(l10n("editor.lesson.day"), days, draft.day, { day -> edit { it.copy(day = day) } }) { labels.day(it, timetable) }
    }
    (timetable.rotation as? RotationScheme.WeekCycle)?.let { WeeksSection(draft, edit, timetable, it.cycle) }
    Section(l10n("editor.slot.header"), footerContent = messages(draft.slotIssues.map { l10n(it.l10nKey) to ValidationSeverity.Error })) {
        SlotEditorRows(draft.slot, database?.defaultSchedule(timetable)) { slot -> edit { it.copy(slot = slot) } }
    }
    ValiditySection(draft, edit, timetable, issues)
    MoreDetails(draft, edit)
    ConflictSection(draft, timetable)
    if (!draft.isNew) DeleteSection(draft, subjects.firstOrNull { it.id == draft.subjectID }?.name.orEmpty(), dismiss)
}

/** Validation messages as a section footer; null when there are none. */
internal fun messages(lines: List<Pair<String, ValidationSeverity>>): (@Composable () -> Unit)? = if (lines.isEmpty()) null else ({
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { lines.forEach { (text, severity) -> ValidationMessage(text, severity) } }
})

@Composable
private fun WeeksSection(draft: LessonDraft, edit: ((LessonDraft) -> LessonDraft) -> Unit, timetable: Timetable, cycle: WeekCycle) {
    val renderer = appModel.renderer
    val header = l10n("editor.lesson.weeks")
    when (CycleWeekSelection.style(cycle.length)) {
        // Two-week cycle: one segmented choice, an inline list at accessibility sizes.
        CycleWeekSelection.Style.segmented -> Section(header) {
            val every = l10n("editor.lesson.weeks.every.segment")
            val options = CycleWeekSelection.segments(cycle.length)
            val selection = CycleWeekSelection.segment(draft.cycleWeeks, cycle.length)
            val select = { segment: CycleWeekSelection.Segment -> edit { it.copy(cycleWeeks = CycleWeekSelection.weeks(segment)) } }
            val title = { segment: CycleWeekSelection.Segment -> if (segment is CycleWeekSelection.Segment.Week) EditorWeekNames.name(segment.week, timetable, renderer) else every }
            if (AdaptiveLayout.isStacked) InlinePicker(options, selection, select, title = title) else SegmentedPicker(options, selection, select, title = title)
        }
        CycleWeekSelection.Style.list -> Section(header) {
            CheckRow(CycleWeekSelection.isEveryWeek(draft.cycleWeeks, cycle.length), { edit { it.copy(cycleWeeks = CycleWeekSelection.selectingEveryWeek()) } }, TallTapRow) {
                Text(l10n("editor.lesson.weeks.every"))
            }
            for (week in 1..cycle.length) CheckRow(
                CycleWeekSelection.isChecked(week, draft.cycleWeeks, cycle.length),
                { edit { it.copy(cycleWeeks = CycleWeekSelection.toggling(week, it.cycleWeeks, cycle.length)) } }, TallTapRow,
            ) { Text(EditorWeekNames.name(week, timetable, renderer)) }
        }
        null -> {}
    }
}

@Composable
private fun ValiditySection(draft: LessonDraft, edit: ((LessonDraft) -> LessonDraft) -> Unit, timetable: Timetable, issues: List<LessonDraft.Issue>) {
    val model = appModel
    val terms = model.database?.terms.orEmpty().filter { !it.isDeleted && it.timetableID == timetable.id }.sortedWith(compareBy({ it.range.start }, { it.id }))
    Section(footerContent = messages((issues - LessonDraft.Issue.noSubject).map { l10n(it.l10nKey) to ValidationSeverity.Error })) {
        if (draft.validityMode == ValidityMode.unknown) Label(l10n("editor.validity.unknown"), "questionmark.circle")
        else {
            val names = mapOf(ValidityMode.always to l10n("editor.validity.always"), ValidityMode.terms to l10n("editor.validity.terms"), ValidityMode.range to l10n("editor.validity.range"))
            MenuPicker(l10n("editor.validity"), names.keys.toList(), draft.validityMode, { mode -> edit { it.copy(validityMode = mode) } }) { names.getValue(it) }
        }
        when (draft.validityMode) {
            ValidityMode.terms -> {
                if (terms.isEmpty()) Text(l10n("editor.validity.terms.none"), color = Color.secondary)
                terms.forEach { term ->
                    key(term.id) {
                        Toggle(term.id in draft.termIDs, { on -> edit { it.copy(termIDs = if (on) it.termIDs + term.id else it.termIDs - term.id) } }) {
                            Column {
                                Text(term.name)
                                Text(model.renderer.format("editor.range.dates", model.formatter.date(term.range.start), model.formatter.date(term.range.end)), font = Font.footnote, color = Color.secondary)
                            }
                        }
                    }
                }
            }
            ValidityMode.range -> {
                DateRow(l10n("editor.validity.from"), draft.rangeStart, { date -> edit { it.copy(rangeStart = date) } })
                DateRow(l10n("editor.validity.to"), draft.rangeEnd, { date -> edit { it.copy(rangeEnd = date) } })
            }
            ValidityMode.always, ValidityMode.unknown -> {}
        }
    }
}

/** Every optional field, whatever the display setting; open from the start when one holds a value. */
@Composable
private fun MoreDetails(draft: LessonDraft, edit: ((LessonDraft) -> LessonDraft) -> Unit) {
    val renderer = appModel.renderer
    var opened by remember { mutableStateOf<Boolean?>(null) }
    val expanded = opened ?: draft.hasOptionalDetails
    Section(footer = if (expanded) null else l10n("editor.lesson.moreDetails.footer")) {
        DisclosureGroup(expanded, { opened = it }, { Text(l10n("editor.lesson.moreDetails"), TallRow.padding(vertical = 11.dp)) }) {
            LabeledTextField(l10n("editor.field.room"), draft.room, { text -> edit { it.copy(room = text) } })
            LabeledTextField(l10n("editor.field.building"), draft.building, { text -> edit { it.copy(building = text) } })
            LabeledTextField(l10n("editor.field.teacher"), draft.teacher, { text -> edit { it.copy(teacher = text) } })
            // An unknown type (from a newer version) shows its raw text and stays selectable.
            val none = l10n("editor.lessonType.none")
            val types = listOf(null) + LessonType.knownValues + listOfNotNull(draft.lessonType?.takeIf { !it.isKnown })
            MenuPicker(l10n("editor.field.lessonType"), types, draft.lessonType, { type -> edit { it.copy(lessonType = type) } }) { type ->
                if (type == null) none else VisibleLessonFields.name(type, renderer)
            }
            LabeledTextField(l10n("editor.field.notes"), draft.notes, { text -> edit { it.copy(notes = text) } }, keepsLineBreaks = true)
        }
    }
    if (expanded) Section(l10n("editor.field.bringList")) {
        draft.bringList.forEachIndexed { index, item ->
            Row(TallRow, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    TextField(item, { text -> edit { it.copy(bringList = it.bringList.mapIndexed { i, old -> if (i == index) text else old }) } }, l10n("editor.field.bringItem"))
                }
                IconButton("minus.circle.fill", l10n("editor.field.bringItem.remove"), { edit { it.copy(bringList = it.bringList.filterIndexed { i, _ -> i != index }) } })
            }
        }
        ButtonRow(l10n("editor.field.bringItem.add"), { edit { it.copy(bringList = it.bringList + "") } }, TallTapRow, icon = "plus.circle")
    }
}

/** Overlaps with other lessons: they warn, never block. */
@Composable
private fun ConflictSection(draft: LessonDraft, timetable: Timetable) {
    val model = appModel
    val renderer = model.renderer
    val database = model.database ?: return
    val conflicts = remember(draft, database, timetable) { draft.makeLesson(timetable)?.let { LessonConflicts.conflicts(it, database, model.calendarContext) }.orEmpty() }
    if (conflicts.isEmpty()) return
    val labels = EditorLabels(renderer)
    Section(l10n("editor.lesson.conflicts"), l10n("editor.lesson.conflicts.footer")) {
        conflicts.forEach { conflict ->
            val day = labels.day(conflict.dayKey, timetable)
            val whenText = conflict.cycleWeek?.let { renderer.format("editor.lesson.conflict.dayWeek", day, EditorWeekNames.name(it, timetable, renderer)) } ?: day
            val others = model.formatter.list(conflict.otherSubjectNames.distinct().sorted())
            Label(
                if (others.isEmpty()) renderer.format("editor.lesson.conflict.generic", whenText) else renderer.format("editor.lesson.conflict.overlap", others, whenText),
                "exclamationmark.triangle.fill", Modifier.semantics(mergeDescendants = true) {}, iconColor = Color.orange,
            )
        }
    }
}

@Composable
private fun DeleteSection(draft: LessonDraft, subjectName: String, dismiss: () -> Unit) {
    val model = appModel
    var confirming by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    Section(footerContent = if (failed) ({ Text(l10n("editor.error.failed"), color = Color.red) }) else null) {
        DestructiveRow(l10n("editor.lesson.delete")) { confirming = true }
    }
    Sheet(confirming, { confirming = false }, ImpactDetents) {
        val changes = model.database?.let { TimetableManagement.lessonChangeCount(draft.lessonID, it) } ?: 0
        ImpactConfirmation(l10n("editor.lesson.delete.title"), subjectName, listOf(ImpactRow("editor.impact.dayChanges", changes)), l10n("editor.lesson.delete.note"), l10n("editor.lesson.delete")) {
            val database = model.database ?: return@ImpactConfirmation
            if (model.apply(TimetableManagement.deleteLessonMutation(draft.lessonID, database)) is ApplyResult.Applied) dismiss() else failed = true
        }
    }
}

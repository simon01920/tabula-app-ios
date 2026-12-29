package sk.simondev.tabula.editors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.SystemIDGenerator
import sk.simondev.tabula.core.support.next
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.editors.TermsDraft
import sk.simondev.tabula.logic.formatting.DynamicL10nKeys
import sk.simondev.tabula.logic.state.DatabaseMutation

/** Terms and holidays (`CalendarBreak`) of one timetable. Deleting is a swipe; a term that lessons are limited to says so and stays. */
@Composable
fun TermsEditorView(timetableID: EntityID<Timetable>? = null, embedded: Boolean = false) {
    val model = appModel
    val database = model.database
    val timetable = model.timetable(timetableID)
    if (database == null || timetable == null) return EditorUnavailableView(l10n("editor.terms.unavailable"), embedded)
    EditorScaffold(
        l10n("editor.terms.title"), TermsDraft.of(timetable.id, database), { it.canSave },
        { model.apply(DatabaseMutation.batch(it.mutations(), "terms and breaks")) }, embedded,
    ) { draft, edit -> TermsFormContent(draft, edit, TermsDraft.lockedTerms(database.lessons, timetable.id)) }
}

@Composable
private fun TermsFormContent(draft: TermsDraft, edit: ((TermsDraft) -> TermsDraft) -> Unit, locked: Set<EntityID<Term>>) {
    val today = appModel.today
    val delete = l10n("editor.common.delete")
    fun nextStart(ends: List<LocalDate>) = ends.maxOrNull()?.adding(days = 1) ?: today

    Section(l10n("editor.terms.header"), if (draft.terms.isEmpty()) l10n("editor.terms.empty.footer") else null) {
        draft.terms.forEach { term ->
            key(term.id) {
                fun change(next: Term) = edit { it.copy(terms = it.terms.map { old -> if (old.id == next.id) next else old }) }
                val isLocked = term.id in locked
                val removal = SwipeAction(delete, null, Color.red) { edit { it.copy(terms = it.terms.filter { old -> old.id != term.id }) } }
                SwipeActions(trailing = if (isLocked) emptyList() else listOf(removal), trailingFullSwipe = true, padded = true) {
                    EntityFields {
                        LabeledTextField(l10n("editor.terms.name"), term.name, { change(term.copy(name = it)) })
                        RangeRows(term.range) { change(term.copy(range = it)) }
                        // Why this row has no Delete.
                        if (isLocked) Label(l10n("editor.terms.inUse"), "info.circle", font = Font.footnote, color = Color.secondary)
                    }
                }
            }
        }
        val name = l10n("editor.terms.defaultName")
        ButtonRow(l10n("editor.terms.add"), { val id = SystemIDGenerator().next<Term>(); edit { it.addingTerm(name, nextStart(it.terms.map { t -> t.range.end }), id) } }, TallTapRow, icon = "plus.circle")
    }
    Section(l10n("editor.breaks.header"), l10n("editor.breaks.footer")) {
        draft.breaks.forEach { item ->
            key(item.id) {
                fun change(next: CalendarBreak) = edit { it.copy(breaks = it.breaks.map { old -> if (old.id == next.id) next else old }) }
                val removal = SwipeAction(delete, null, Color.red) { edit { it.copy(breaks = it.breaks.filter { old -> old.id != item.id }) } }
                SwipeActions(trailing = listOf(removal), trailingFullSwipe = true, padded = true) {
                    EntityFields {
                        LabeledTextField(l10n("editor.breaks.name"), item.name, { change(item.copy(name = it)) })
                        val kinds = (BreakKind.knownValues + item.kind).distinct()
                        val names = kinds.associateWith { if (it.isKnown) l10n(DynamicL10nKeys.breakKind(it)) else it.rawValue }
                        MenuPicker(l10n("editor.breaks.kind"), kinds, item.kind, { change(item.copy(kind = it)) }) { names.getValue(it) }
                        RangeRows(item.range) { change(item.copy(range = it)) }
                    }
                }
            }
        }
        val name = l10n("editor.breaks.defaultName")
        ButtonRow(l10n("editor.breaks.add"), { val id = SystemIDGenerator().next<CalendarBreak>(); edit { it.addingBreak(name, BreakKind.holiday, nextStart(it.breaks.map { b -> b.range.end }), id) } }, TallTapRow, icon = "plus.circle")
        val model = appModel
        NavigationLink({ HolidayLookupView({ holidayLookup(draft, model) }) { found -> edit { it.addingBreaks(found) } } }, TallTapRow) {
            Label(l10n("holidays.open"), "magnifyingglass")
        }
    }
}

@Composable
private fun EntityFields(content: @Composable () -> Unit) = Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), Arrangement.spacedBy(8.dp)) { content() }

@Composable
private fun RangeRows(range: LocalDateRange, onChange: (LocalDateRange) -> Unit) {
    DateRow(l10n("editor.terms.start"), range.start, { onChange(range.copy(start = it)) })
    DateRow(l10n("editor.terms.end"), range.end, { onChange(range.copy(end = it)) })
    if (range.isEmpty) ValidationMessage(l10n("editor.terms.issue.range"))
}

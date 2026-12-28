package sk.simondev.tabula.editors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.entitlements.Limit
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.TimeStructure
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.presets.BellScheduleTemplate
import sk.simondev.tabula.core.support.SystemIDGenerator
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.imports.PhotoImportView
import sk.simondev.tabula.logic.editors.*
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.state.ApplyResult

/**
 * Add, duplicate, reorder, set active, edit, reset and delete timetables; changes apply at once. Tapping a row opens its
 * settings; the other actions are swipes and in the context menu. The last timetable cannot be deleted (the app would fall
 * back to onboarding); Reset clears its lessons instead. [embedded] in Settings: no own stack, no Done; rows push the settings.
 */
@Composable
fun TimetablesManagerView(embedded: Boolean = false) {
    if (embedded) TimetablesManagerContent(true) else NavigationStack { TimetablesManagerContent(false) }
}

@Composable
private fun TimetablesManagerContent(embedded: Boolean) {
    val model = appModel
    val renderer = model.renderer
    val database = model.database
    val timetables = model.timetables
    val dismiss = LocalDismiss.current
    val limit = model.entitlements.limit(Limit.maxTimetables)
    val canAdd = database != null && TimetableManagement.canAdd(database, limit)
    var editing by remember { mutableStateOf<EntityID<Timetable>?>(null) }
    var deleting by remember { mutableStateOf<EntityID<Timetable>?>(null) }
    var resetting by remember { mutableStateOf<EntityID<Timetable>?>(null) }
    var adding by remember { mutableStateOf(false) }
    var importingPhoto by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<ApplyResult?>(null) }
    // The sheet's Done is hidden while reordering, so there is never a second Done.
    var reordering by remember { mutableStateOf(false) }
    LaunchedEffect(timetables.size) { if (timetables.size < 2) reordering = false }

    fun show(result: ApplyResult) { failure = result.takeIf { it !is ApplyResult.Applied } }
    fun run(mutation: DatabaseMutation) = show(model.apply(mutation))
    fun isLast(timetable: Timetable) = database == null || TimetableManagement.deletionGuard(timetable.id, database) != TimetableDeletionGuard.allowed
    fun duplicate(timetable: Timetable) {
        val current = model.database ?: return
        TimetableManagement.duplicateMutation(timetable.id, renderer.format("editor.timetables.copyName", timetable.name), current, SystemIDGenerator())?.let { run(it.mutation) }
    }

    val add: @Composable () -> Unit = { ToolbarItem("plus", l10n("editor.timetables.add"), { adding = true }, enabled = canAdd) }
    val reorderTitle = l10n(if (reordering) "editor.common.done" else "editor.common.edit")
    val reorderSpoken = l10n(if (reordering) "editor.timetables.reorder.done" else "editor.timetables.reorder")
    NavigationPage(
        l10n("editor.timetables.title"),
        leading = if (embedded) null else ({
            if (timetables.size > 1) ToolbarButton(null, reorderTitle, { reordering = !reordering }, bold = reordering, spoken = reorderSpoken)
        }),
        trailing = {
            ToolbarGroup {
                if (embedded && timetables.size > 1) ToolbarItem(null, reorderTitle, { reordering = !reordering }, bold = reordering, spoken = reorderSpoken)
                add()
                if (!embedded && !reordering) ToolbarItem(null, l10n("editor.common.done"), dismiss, bold = true)
            }
        },
    ) {
        if (timetables.isEmpty()) ContentUnavailableView(l10n("editor.timetables.empty.title"), "calendar", description = l10n("editor.timetables.empty.message"))
        else Form {
            failure?.let { ApplyResultSection(it) }
            val footer = listOfNotNull(
                if (timetables.size <= 1) l10n("editor.timetables.last.footer") else null,
                if (!canAdd && limit != null) renderer.format("editor.timetables.limit", limit) else null,
            )
            Section(footerContent = if (footer.isEmpty()) null else ({ Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { footer.forEach { Text(it) } } })) {
                val activeID = model.activeTimetable?.id
                fun lessons(timetable: Timetable) = database?.lessons.orEmpty().count { !it.isDeleted && it.timetableID == timetable.id }
                if (reordering) ReorderableRows(timetables, { it.id }, true, { from, to ->
                    val order = timetables.map { it.id }.toMutableList().apply { add(to, removeAt(from)) }
                    model.database?.let { if (!TimetableManagement.reorderIsNoOp(order, it)) run(TimetableManagement.reorderMutation(order, it)) }
                }) { TimetableRow(it, it.id == activeID, lessons(it)) }
                else {
                    val delete = l10n("editor.common.delete"); val copy = l10n("editor.timetables.duplicate"); val activate = l10n("editor.timetables.setActive")
                    val reset = l10n("editor.timetables.reset.action"); val deleteItem = l10n("editor.timetables.delete.action")
                    timetables.forEach { timetable ->
                        key(timetable.id) {
                            val isActive = timetable.id == activeID
                            val last = isLast(timetable)
                            val setActive = { run(TimetableManagement.setActiveMutation(timetable.id)) }
                            SwipeActions(
                                leading = if (isActive) emptyList() else listOf(SwipeAction(activate, "checkmark.circle", Color.ink, setActive)),
                                trailing = listOfNotNull(
                                    if (last) null else SwipeAction(delete, "trash", Color.red) { deleting = timetable.id },
                                    if (canAdd) SwipeAction(copy, "plus.square.on.square", Color.systemGray) { duplicate(timetable) } else null,
                                ),
                            ) {
                                ContextMenu({
                                    if (!isActive) MenuItem(activate, "checkmark.circle", onClick = setActive)
                                    MenuItem(copy, "plus.square.on.square", enabled = canAdd) { duplicate(timetable) }
                                    MenuItem(reset, "arrow.counterclockwise", destructive = true) { resetting = timetable.id }
                                    if (!last) MenuItem(deleteItem, "trash", destructive = true) { deleting = timetable.id }
                                }) { menu -> NavigationRow({ editing = timetable.id }, TallTapRow, onLongClick = menu) { TimetableRow(timetable, isActive, lessons(timetable)) } }
                            }
                        }
                    }
                }
            }
            Section { ButtonRow(l10n("import.entry.photoOrPDF"), { importingPhoto = true }, icon = "doc.viewfinder", enabled = !model.isReadOnly && database != null) }
        }
    }
    if (embedded) NavigationDestination(editing, { editing = null }) { TimetableEditorView(it, embedded = true) }
    else Sheet(editing, { editing = null }) { TimetableEditorView(it) }
    Sheet(adding, { adding = false }) { NewTimetableSheet() }
    Sheet(importingPhoto, { importingPhoto = false }) { PhotoImportView() }
    Sheet(deleting, { deleting = null }) { DeleteConfirmation(it, ::show) }
    Sheet(resetting, { resetting = null }) { id -> timetables.firstOrNull { it.id == id }?.let { ResetConfirmation(it, ::show) } }
}

/** Name, emoji, lesson count and "✓ Active" as secondary text. */
@Composable
private fun TimetableRow(timetable: Timetable, isActive: Boolean, lessons: Int) =
    AdaptiveStack(Modifier.fillMaxWidth().heightIn(min = 44.dp).semantics(mergeDescendants = true) {}, spacing = 12.dp) {
        timetable.emoji?.let { Text(it, Modifier.clearAndSetSemantics {}, Font.title2) }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(timetable.name)
            Text(appModel.renderer.format("editor.impact.lessons.count", lessons), font = Font.footnote, color = Color.secondary)
            if (isActive) Label(l10n("editor.timetables.active"), "checkmark", font = Font.footnote, color = Color.secondary)
        }
    }

@Composable
private fun DeleteConfirmation(id: EntityID<Timetable>, onResult: (ApplyResult) -> Unit) {
    val model = appModel
    val database = model.database
    val timetable = model.timetables.firstOrNull { it.id == id }
    // Still shown while the sheet slides away after the deletion.
    val allowed = remember(id) { database != null && TimetableManagement.deletionGuard(id, database) == TimetableDeletionGuard.allowed }
    val shown = remember(id) { timetable }
    val impact = remember(id) { database?.let { TimetableManagement.impact(id, it) } }
    // The last timetable, or it vanished: nothing destructive is offered.
    if (!allowed || shown == null || impact == null) return EditorUnavailableView(l10n("editor.timetables.last.footer"))
    ImpactConfirmation(
        l10n("editor.timetables.delete.title"), shown.name,
        listOf(
            ImpactRow("editor.impact.lessons", impact.lessons), ImpactRow("editor.impact.subjects", impact.subjects),
            ImpactRow("editor.impact.bellSchedules", impact.bellSchedules), ImpactRow("editor.impact.terms", impact.terms),
            ImpactRow("editor.impact.breaks", impact.breaks), ImpactRow("editor.impact.dayChanges", impact.overrides),
            ImpactRow("editor.impact.linkedTasks", impact.linkedTasks), ImpactRow("editor.impact.linkedExams", impact.linkedExams),
            ImpactRow("editor.impact.absences", impact.absences), ImpactRow("editor.impact.grades", impact.grades),
        ),
        l10n("editor.timetables.delete.note"), l10n("editor.timetables.delete"),
    ) { model.database?.let { TimetableManagement.deleteMutation(id, it) }?.let { onResult(model.apply(it)) } }
}

/** What a new timetable starts from. */
private enum class NewStructureChoice { template, copyActive, freeForm }

private data class NewTimetableDraft(val name: String = "", val emoji: String = "", val structure: NewStructureChoice = NewStructureChoice.template)

/** "New timetable": name, emoji and what its time structure starts from. The new timetable becomes the active one. */
@Composable
fun NewTimetableSheet() {
    val model = appModel
    EditorScaffold(
        l10n("editor.timetables.new.title"), NewTimetableDraft(), { EditorText.trimmedOrNil(it.name) != null },
        save@{ draft ->
            val database = model.database ?: return@save null
            val name = EditorText.trimmedOrNil(draft.name) ?: return@save null
            val scheduleName = model.renderer.string("editor.bell.defaultName")
            val active = model.activeTimetable
            val structure = when {
                draft.structure == NewStructureChoice.freeForm -> NewTimetableStructure.FreeForm(45)
                draft.structure == NewStructureChoice.copyActive && active != null -> NewTimetableStructure.CopyBellSchedule(active.id, scheduleName)
                else -> NewTimetableStructure.Template(BellScheduleTemplate.secondary, scheduleName)
            }
            val plan = TimetableManagement.addMutation(name, EditorText.firstCharacter(draft.emoji), structure, active, database, SystemIDGenerator())
            model.apply(DatabaseMutation.batch(listOf(plan.mutation, TimetableManagement.setActiveMutation(plan.timetableID)), "add timetable"))
        },
    ) { draft, edit ->
        Section {
            EditorTitleField(l10n("editor.timetable.name.prompt"), draft.name, { text -> edit { it.copy(name = text) } }, missingHint = l10n(TimetableDraft.Issue.noName.l10nKey))
            EditorHintField(l10n("editor.timetable.emoji.prompt"), l10n("editor.timetable.emoji"), draft.emoji, { text -> edit { it.copy(emoji = text) } })
        }
        val names = listOfNotNull(
            NewStructureChoice.template to l10n("editor.timetables.new.template"),
            if (model.activeTimetable?.timeStructure is TimeStructure.BellSchedule) NewStructureChoice.copyActive to l10n("editor.timetables.new.copy") else null,
            NewStructureChoice.freeForm to l10n("editor.timetables.new.free"),
        ).toMap()
        Section(l10n("editor.time.header"), l10n("editor.timetables.new.footer")) {
            InlinePicker(names.keys.toList(), draft.structure, { choice -> edit { it.copy(structure = choice) } }) { names.getValue(it) }
        }
    }
}

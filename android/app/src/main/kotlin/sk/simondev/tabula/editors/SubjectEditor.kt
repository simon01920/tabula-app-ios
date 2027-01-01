package sk.simondev.tabula.editors

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.entitlements.ProFeature
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.SystemIDGenerator
import sk.simondev.tabula.core.support.next
import sk.simondev.tabula.core.theme.PaletteColor
import sk.simondev.tabula.core.theme.PalettePack
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.editors.*
import sk.simondev.tabula.logic.formatting.DynamicL10nKeys
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.state.ApplyResult

/**
 * One subject: name, short name, colour, symbol, defaults, with a live tile preview. A sheet page, or [embedded] in a parent
 * navigation stack. [subjectID] null creates a subject in [timetableID] (default: the active one); [onSaved] gets its ID.
 */
@Composable
fun SubjectEditorView(subjectID: EntityID<Subject>?, timetableID: EntityID<Timetable>? = null, embedded: Boolean = false, onSaved: (EntityID<Subject>) -> Unit = {}) {
    val model = appModel
    val newID = remember { SystemIDGenerator().next<Subject>() }
    val database = model.database
    val draft = database?.let {
        if (subjectID != null) it.subjects.firstOrNull { s -> s.id == subjectID && !s.isDeleted }?.let { s -> SubjectDraft.of(s, model.formatter) }
        else model.timetable(timetableID)?.let { timetable ->
            val used = it.subjects.filter { s -> !s.isDeleted && s.timetableID == timetable.id }.map(Subject::color)
            SubjectDraft.new(newID, timetable, timetable.palettePackID ?: model.settings.palettePackID, used)
        }
    }
    // The first draft stays the "unchanged" one: once the new subject is stored, its colour counts as used.
    val initial = remember(subjectID, draft == null) { draft }
    val timetable = initial?.let { d -> model.timetables.firstOrNull { it.id == d.timetableID } }
    if (initial == null || timetable == null) return EditorUnavailableView(l10n("editor.subject.unavailable"), embedded)
    val dismiss = LocalDismiss.current
    EditorScaffold(
        l10n(if (initial.isNew) "editor.subject.title.new" else "editor.subject.title.edit"),
        if (initial.isNew) initial else draft ?: initial, { it.canSave },
        save@{ edited ->
            val subject = edited.makeSubject() ?: return@save null
            val current = model.database ?: return@save null
            model.apply(TimetableManagement.saveSubjectMutation(subject, current, model.formatter.locale)).also { if (it is ApplyResult.Applied) onSaved(subject.id) }
        },
        embedded,
    ) { shown, edit -> SubjectFormContent(shown, edit, timetable, dismiss) }
}

@Composable
private fun SubjectFormContent(draft: SubjectDraft, edit: ((SubjectDraft) -> SubjectDraft) -> Unit, timetable: Timetable, dismiss: () -> Unit) {
    val model = appModel
    var browsing by remember { mutableStateOf<PalettePackID?>(null) }
    var confirmingDelete by remember { mutableStateOf(false) }
    var deleteFailed by remember { mutableStateOf(false) }
    val pack = PalettePack.pack(
        browsing ?: (draft.colorChoice as? SubjectDraft.ColorChoice.Palette)?.pack ?: timetable.palettePackID ?: model.settings.palettePackID,
    ) ?: PalettePack.classic

    PreviewSection(draft)
    Section {
        EditorTitleField(l10n("editor.subject.name.prompt"), draft.name, { text -> edit { it.copy(name = text) } }, missingHint = l10n(SubjectDraft.Issue.noName.l10nKey))
        EditorHintField(l10n("editor.subject.shortName.prompt"), l10n("editor.subject.shortName"), draft.shortName, { text -> edit { it.copy(shortName = text) } })
    }
    Section(l10n("editor.subject.color")) {
        NavigationLink({ PalettePackList(pack.id) { browsing = it } }, TallTapRow) { LabeledContent(l10n("editor.subject.palette"), l10n(pack.nameKey)) }
        AdaptiveGrid(48.dp, Modifier.padding(vertical = 4.dp), 12.dp) {
            pack.colors.forEach { colour ->
                val choice = SubjectDraft.ColorChoice.Palette(pack.id, colour.id)
                Swatch(colour, draft.colorChoice == choice) { edit { it.copy(colorChoice = choice) } }
            }
        }
        ColorPicker(l10n("editor.subject.color.custom"), draft.color, { value -> edit { it.copy(colorChoice = SubjectDraft.ColorChoice.Custom(value)) } }, TallRow)
    }
    SymbolSection(draft, edit)
    // Offered whatever the display setting says: that only affects summaries.
    Section(l10n("editor.subject.defaults"), l10n("editor.subject.defaults.footer")) {
        LabeledTextField(l10n("editor.field.room"), draft.defaultRoom, { text -> edit { it.copy(defaultRoom = text) } })
        LabeledTextField(l10n("editor.field.building"), draft.defaultBuilding, { text -> edit { it.copy(defaultBuilding = text) } })
        LabeledTextField(l10n("editor.field.teacher"), draft.defaultTeacher, { text -> edit { it.copy(defaultTeacher = text) } })
        LabeledTextField(l10n("editor.field.notes"), draft.notes, { text -> edit { it.copy(notes = text) } }, keepsLineBreaks = true)
    }
    // STUDENT_TOOLS §7: university courses; empty for everyone else.
    Section(footer = l10n(if (SubjectDraft.Issue.badCredits in draft.issues) SubjectDraft.Issue.badCredits.l10nKey else "editor.subject.credits.footer")) {
        LabeledTextField(
            l10n("editor.subject.credits"), draft.creditsText, { text -> edit { it.copy(creditsText = text) } },
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        )
        if (draft.hasCredits) Toggle(l10n("editor.subject.credits.earned"), draft.creditsEarned, { on -> edit { it.copy(creditsEarned = on) } }, TallRow)
    }
    if (!draft.isNew) {
        Section(footerContent = if (deleteFailed) ({ Text(l10n("editor.error.failed"), color = Color.red) }) else null) {
            DestructiveRow(l10n("editor.subject.delete")) { confirmingDelete = true }
        }
        Sheet(confirmingDelete, { confirmingDelete = false }, ImpactDetents) {
            SubjectDeleteConfirmation(draft.subjectID, draft.name, dismiss) { deleteFailed = true }
        }
    }
}

@Composable
private fun PreviewSection(draft: SubjectDraft) {
    val isDark = LocalTraits.current.isDark
    val style = draft.tileStyle
    val name = EditorText.trimmedOrNil(draft.name).orEmpty()
    val short = EditorText.trimmedOrNil(draft.shortName)
    val label = l10n("editor.subject.preview")
    val value = appModel.renderer.joined(listOfNotNull(name.ifEmpty { null }, short))
    val lowContrast = draft.hasLowContrast
    val blends = draft.blendsIntoBackground(isDark)
    Section(
        label, background = Color.Transparent,
        footerContent = if (!lowContrast && !blends) null else ({
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (lowContrast) Label(l10n("editor.subject.contrast.low"), "exclamationmark.triangle.fill", color = Color.orange)
                if (blends) Label(l10n("editor.subject.contrast.blends"), "info.circle")
            }
        }),
    ) {
        val shape = ContinuousShape(14.dp)
        Row(
            Modifier.listRowInsets(PaddingValues(horizontal = 16.dp, vertical = 8.dp)).fillMaxWidth().clearAndSetSemantics { contentDescription = label; stateDescription = value }
                .background(Color(style.background), shape)
                .then(if (style.needsOutline(isDark)) Modifier.border(1.dp, Color.secondary.copy(alpha = .3f), shape) else Modifier)
                .heightIn(min = 64.dp).padding(12.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            SubjectBadge(draft.color, draft.symbol, name, short, size = 44.dp)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (name.isNotEmpty()) Text(name, font = Font.headline, color = Color(style.foreground))
                if (short != null) Text(short, font = Font.subheadline, color = Color(style.foreground))
            }
        }
    }
}

@Composable
private fun Swatch(colour: PaletteColor, selected: Boolean, onClick: () -> Unit) {
    val name = l10n(colour.nameKey)
    Box(Modifier.size(48.dp).selectable(selected, null, null, role = Role.Button, onClick = onClick).semantics { contentDescription = name }, Alignment.Center) {
        Box(Modifier.size(44.dp).background(Color(colour.value), CapsuleShape).border(1.dp, Color.secondary.copy(alpha = .3f), CapsuleShape), Alignment.Center) {
            if (selected) Icon("checkmark", color = Color(colour.textColor))
        }
    }
}

@Composable
private fun SymbolSection(draft: SubjectDraft, edit: ((SubjectDraft) -> SubjectDraft) -> Unit) = Section(l10n("editor.subject.icon")) {
    val kinds = mapOf(
        SubjectDraft.SymbolKind.none to l10n("editor.subject.symbol.none"),
        SubjectDraft.SymbolKind.emoji to l10n("editor.subject.symbol.emoji"),
        SubjectDraft.SymbolKind.systemImage to l10n("editor.subject.symbol.system"),
    )
    AdaptiveSegmentedPicker(l10n("editor.subject.symbol"), kinds.keys.toList(), draft.symbolKind, { kind -> edit { it.copy(symbolKind = kind) } }) { kinds.getValue(it) }
    when (draft.symbolKind) {
        SubjectDraft.SymbolKind.none -> {}
        SubjectDraft.SymbolKind.emoji ->
            LabeledTextField(l10n("editor.subject.symbol.emoji.field"), draft.emoji, { text -> edit { it.copy(emoji = EditorText.firstCharacter(text) ?: text) } })
        SubjectDraft.SymbolKind.systemImage -> {
            // The suggestions, plus a symbol from older data that is not among them (it stays selectable).
            val stored = draft.systemImage
            val names = SubjectDraft.symbolSuggestions + listOfNotNull(EditorText.trimmedOrNil(stored)?.let { stored }?.takeIf { it !in SubjectDraft.symbolSuggestions })
            val side = scaledMetric(48.dp, FontRole.Title3)
            AdaptiveGrid(side, Modifier.padding(vertical = 4.dp), 8.dp) {
                names.forEach { name ->
                    val selected = stored == name
                    val label = DynamicL10nKeys.subjectSymbol(name)?.let { l10n(it) } ?: name.replace('.', ' ')
                    val shape = ContinuousShape(10.dp)
                    Box(contentAlignment = Alignment.Center) {
                        Box(
                            Modifier.size(side).selectable(selected, null, null, role = Role.Button) { edit { it.copy(systemImage = name) } }.semantics { contentDescription = label }
                                .background(if (selected) Color.ink.copy(alpha = .2f) else Color.Transparent, shape)
                                .border(if (selected) 2.dp else 1.dp, if (selected) Color.ink else Color.secondary.copy(alpha = .18f), shape),
                            Alignment.Center,
                        ) { Icon(name, font = Font.title3) }
                    }
                }
            }
        }
    }
}

/** The palette packs as a pushed list. Pro packs show a lock and stay disabled, with the reason in the footer. */
@Composable
private fun PalettePackList(selection: PalettePackID, onSelect: (PalettePackID) -> Unit) {
    val model = appModel
    val dismiss = LocalDismiss.current
    fun isLocked(pack: PalettePack) = pack.requiresPro && !model.entitlements.isAllowed(ProFeature.themePacks)
    NavigationPage(l10n("editor.subject.palette")) {
        Form {
            Section(footer = if (PalettePack.all.any(::isLocked)) l10n("editor.subject.palette.locked.footer") else null) {
                PalettePack.all.forEach { pack ->
                    val selected = pack.id == selection
                    val locked = isLocked(pack)
                    TapRow({ onSelect(pack.id); dismiss() }, TallTapRow.semantics { this[androidx.compose.ui.semantics.SemanticsProperties.Selected] = selected }, enabled = !locked) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Row(horizontalArrangement = Arrangement.spacedBy((-4).dp)) {
                                pack.colors.take(5).forEach { Box(Modifier.size(18.dp).background(Color(it.value), CapsuleShape).border(1.dp, Color.secondary.copy(alpha = .3f), CapsuleShape)) }
                            }
                            Text(l10n(pack.nameKey), Modifier.weight(1f))
                            if (locked) Icon("lock.fill", color = Color.secondary, label = l10n("editor.subject.palette.locked"))
                            else if (selected) Icon("checkmark", color = Color.ink)
                        }
                    }
                }
            }
        }
    }
}

/** The confirmation with impact counts, shared by the subject editor and the subjects list. */
@Composable
fun SubjectDeleteConfirmation(subjectID: EntityID<Subject>, name: String, onDeleted: () -> Unit = {}, onFailure: () -> Unit = {}) {
    val model = appModel
    val impact = model.database?.let { TimetableManagement.subjectImpact(subjectID, it) }
    ImpactConfirmation(
        l10n("editor.subject.delete.title"), name,
        listOf(ImpactRow("editor.impact.lessons", impact?.lessons ?: 0), ImpactRow("editor.impact.dayChanges", impact?.changes ?: 0), ImpactRow("editor.impact.grades", impact?.grades ?: 0), ImpactRow("editor.impact.linkedItems", impact?.linkedItems ?: 0)),
        l10n("editor.subject.delete.note"), l10n("editor.subject.delete"),
    ) {
        val database = model.database ?: return@ImpactConfirmation
        if (model.apply(TimetableManagement.deleteSubjectMutation(subjectID, database)) is ApplyResult.Applied) onDeleted() else onFailure()
    }
}

/** What the subjects list edits: null creates a new subject. */
private class SubjectEditTarget(val subjectID: EntityID<Subject>?)

/**
 * All subjects of a timetable in display order: add, edit, delete, reorder (changes apply at once). [embedded] in a parent
 * navigation stack: no Done. The subject editor is pushed in both modes, never a stacked sheet.
 */
@Composable
fun SubjectsListView(timetableID: EntityID<Timetable>? = null, embedded: Boolean = false) {
    if (embedded) SubjectsListContent(timetableID, true) else {
        // Done closes the sheet; inside the stack LocalDismiss of the root page is still the sheet's.
        NavigationStack { SubjectsListContent(timetableID, false) }
    }
}

@Composable
private fun SubjectsListContent(timetableID: EntityID<Timetable>?, embedded: Boolean) {
    val model = appModel
    val locale = model.formatter.locale
    val dismiss = LocalDismiss.current
    val view = LocalView.current
    val timetable = model.timetable(timetableID)
    val subjects = model.database?.let { db -> timetable?.let { TimetableManagement.subjects(it.id, db, locale) } }.orEmpty()
    var editing by remember { mutableStateOf<SubjectEditTarget?>(null) }
    var deleting by remember { mutableStateOf<Subject?>(null) }
    var failure by remember { mutableStateOf<ApplyResult?>(null) }
    // Reorder mode has its own toggle; the sheet's Done is hidden meanwhile, so there is never a second Done.
    var reordering by remember { mutableStateOf(false) }
    LaunchedEffect(subjects.size) { if (subjects.size < 2) reordering = false }

    fun run(mutation: DatabaseMutation): Boolean {
        val result = model.apply(mutation)
        failure = result.takeIf { it !is ApplyResult.Applied }
        return result is ApplyResult.Applied
    }
    val movedText = { index: Int, count: Int -> model.renderer.format("editor.subjects.moved", index + 1, count) }
    /** TalkBack's "Move up" / "Move down": move, then announce the new position. */
    fun step(id: EntityID<Subject>, by: Int) {
        val database = model.database ?: return
        if (!run(TimetableManagement.moveSubjectMutation(id, by, database, locale) ?: return)) return
        val order = model.database?.let { db -> timetable?.let { TimetableManagement.subjects(it.id, db, locale) } }.orEmpty().map { it.id }
        val index = order.indexOf(id)
        @Suppress("DEPRECATION")
        if (index >= 0) view.announceForAccessibility(movedText(index, order.size))
    }
    val reorderButton: @Composable () -> Unit = {
        if (reordering) ToolbarButton(null, l10n("editor.common.done"), { reordering = false }, bold = true, spoken = l10n("editor.subjects.reorder.done"))
        else if (subjects.size > 1) ToolbarButton(null, l10n("editor.common.edit"), { reordering = true }, spoken = l10n("editor.subjects.reorder"))
    }
    NavigationPage(
        l10n("editor.subjects.title"),
        leading = if (embedded) null else reorderButton,
        trailing = {
            ToolbarGroup {
                if (embedded && (reordering || subjects.size > 1)) ToolbarItem(
                    null, l10n(if (reordering) "editor.common.done" else "editor.common.edit"), { reordering = !reordering }, bold = reordering,
                    spoken = l10n(if (reordering) "editor.subjects.reorder.done" else "editor.subjects.reorder"),
                )
                ToolbarItem("plus", l10n("editor.subjects.add"), { editing = SubjectEditTarget(null) }, enabled = timetable != null)
                if (!embedded && !reordering) ToolbarItem(null, l10n("editor.common.done"), dismiss, bold = true)
            }
        },
    ) {
        if (timetable == null) ContentUnavailableView(l10n("editor.unavailable.title"), "books.vertical", description = l10n("editor.subject.unavailable"))
        else if (subjects.isEmpty()) ContentUnavailableView(l10n("editor.subjects.empty.title"), "books.vertical", description = l10n("editor.subjects.empty.message")) {
            Button(l10n("editor.subjects.add"), { editing = SubjectEditTarget(null) }, style = ButtonStyle.BorderedProminent)
        } else Form {
            failure?.let { ApplyResultSection(it) }
            Section(footer = l10n("editor.subjects.footer.single")) {
                val delete = l10n("editor.common.delete"); val up = l10n("editor.subjects.moveUp"); val down = l10n("editor.subjects.moveDown")
                if (reordering) ReorderableRows(subjects, { it.id }, true, { from, to ->
                    val order = subjects.map { it.id }.toMutableList().apply { add(to, removeAt(from)) }
                    // Null when the row was dropped where it was: nothing to save.
                    model.database?.let { TimetableManagement.reorderSubjectsMutation(order, timetable.id, it, locale) }?.let(::run)
                }) { SubjectRow(it) }
                else subjects.forEachIndexed { position, subject ->
                    key(subject.id) {
                        val removal = SwipeAction(delete, null, Color.red) { deleting = subject }
                        SwipeActions(trailing = listOf(removal)) {
                            ContextMenu({ MenuItem(delete, "trash", destructive = true) { deleting = subject } }) { menu ->
                                NavigationRow(
                                    { editing = SubjectEditTarget(subject.id) },
                                    TallTapRow.semantics {
                                        customActions = listOfNotNull(
                                            if (position > 0) CustomAccessibilityAction(up) { step(subject.id, -1); true } else null,
                                            if (position < subjects.lastIndex) CustomAccessibilityAction(down) { step(subject.id, 1); true } else null,
                                        )
                                    },
                                    onLongClick = menu,
                                ) { SubjectRow(subject) }
                            }
                        }
                    }
                }
            }
        }
    }
    NavigationDestination(editing, { editing = null }) { SubjectEditorView(it.subjectID, timetable?.id, embedded = true) }
    Sheet(deleting, { deleting = null }, ImpactDetents) { SubjectDeleteConfirmation(it.id, it.name) }
}

@Composable
private fun SubjectRow(subject: Subject) = Row(Modifier.heightIn(min = 44.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    SubjectBadge(subject.color, subject.symbol, subject.name, subject.shortName, size = 36.dp)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(subject.name)
        subject.shortName?.takeIf { it.isNotEmpty() }?.let { Text(it, font = Font.footnote, color = Color.secondary) }
    }
}

package sk.simondev.tabula.editors

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.entitlements.ProFeature
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.RotationResolver
import sk.simondev.tabula.core.support.SystemIDGenerator
import sk.simondev.tabula.core.theme.PalettePack
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.editors.*
import sk.simondev.tabula.logic.formatting.DynamicL10nKeys
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.state.ApplyResult

private typealias EditTimetable = ((TimetableDraft) -> TimetableDraft) -> Unit

/**
 * Name, emoji, school days, rotation, time structure, lesson fields, default view, density, palette, Reset; pushes the bell
 * schedule and terms editors in both modes (never stacked sheets).
 */
@Composable
fun TimetableEditorView(timetableID: EntityID<Timetable>? = null, embedded: Boolean = false) {
    val model = appModel
    val timetable = model.timetable(timetableID) ?: return EditorUnavailableView(l10n("editor.timetable.unavailable"), embedded)
    val initial = TimetableDraft.of(timetable, model.today)
    val scheduleName = l10n("editor.bell.defaultName")
    val lessons = model.database?.lessons.orEmpty().filter { !it.isDeleted && it.timetableID == timetable.id }
    EditorScaffold(
        l10n("editor.timetable.title"), initial, { it.canSave },
        save@{ draft ->
            val database = model.database ?: return@save null
            // The pushed bell-schedule and terms editors save while this one is open: build on the timetable as stored now.
            val stored = database.timetables.firstOrNull { it.id == timetable.id && !it.isDeleted } ?: timetable
            val resolved = draft.resolveTimeStructure(database.bellSchedules, scheduleName, SystemIDGenerator(), stored)
            val edited = draft.makeTimetable(resolved.structure, stored) ?: return@save null
            model.apply(DatabaseMutation.batch(resolved.extra + DatabaseMutation.upsert(edited), "timetable settings"))
        },
        embedded,
    ) { draft, edit -> TimetableFormContent(draft, edit, timetable, initial.rotationKind, lessons) }
}

@Composable
private fun TimetableFormContent(draft: TimetableDraft, edit: EditTimetable, timetable: Timetable, originalKind: TimetableDraft.RotationKind, lessons: List<Lesson>) {
    val model = appModel
    val weekdays = Weekday.week(model.calendarContext.firstWeekday)
    Section {
        EditorTitleField(l10n("editor.timetable.name.prompt"), draft.name, { text -> edit { it.copy(name = text) } }, missingHint = l10n(TimetableDraft.Issue.noName.l10nKey))
        EditorHintField(l10n("editor.timetable.emoji.prompt"), l10n("editor.timetable.emoji"), draft.emoji, { text -> edit { it.copy(emoji = EditorText.firstCharacter(text) ?: text) } })
    }
    Section(l10n("editor.timetable.days"), footerContent = messages((draft.issues - TimetableDraft.Issue.noName).map { l10n(it.l10nKey) to ValidationSeverity.Error })) {
        WeekdayChips(weekdays, { it in draft.enabledDays }) { day, on -> edit { it.copy(enabledDays = if (on) it.enabledDays + day else it.enabledDays - day) } }
    }

    val canChangeFamily = TimetableDraft.canChangeRotationFamily(lessons.size)
    Section(footer = l10n(if (canChangeFamily) "editor.rotation.footer" else "editor.rotation.locked.footer")) {
        val kinds = TimetableDraft.RotationKind.entries.filter { canChangeFamily || !TimetableDraft.isFamilyChange(originalKind, it) }
        val names = kinds.associateWith { l10n(DynamicL10nKeys.rotationKind(it)) }
        MenuPicker(l10n("editor.rotation"), kinds, draft.rotationKind, { kind ->
            // A day cycle runs on the days the timetable shows; start from them.
            edit { if (kind == TimetableDraft.RotationKind.dayCycle && originalKind != kind) it.copy(rotationKind = kind, daySchoolDays = it.enabledDays) else it.copy(rotationKind = kind) }
        }) { names[it].orEmpty() }
    }
    when (draft.rotationKind) {
        TimetableDraft.RotationKind.none -> {}
        TimetableDraft.RotationKind.weekCycle -> WeekCycleSection(draft, edit, timetable, lessons, weekdays)
        TimetableDraft.RotationKind.dayCycle -> DayCycleSection(draft, edit, timetable, lessons)
    }
    TimeSection(draft, edit, timetable)
    Section(l10n("editor.fields.header"), l10n("editor.fields.footer")) {
        LessonField.knownValues.forEach { field ->
            Toggle(l10n(DynamicL10nKeys.lessonField(field)), field in draft.visibleFields, { on -> edit { it.copy(visibleFields = if (on) it.visibleFields + field else it.visibleFields - field) } })
        }
    }
    AppearanceSection(draft, edit)
    Section(footer = l10n("editor.terms.open.footer")) {
        NavigationLink({ TermsEditorView(timetable.id, embedded = true) }, TallTapRow) { Label(l10n("editor.terms.open"), "calendar.badge.clock") }
    }
    ResetSection(timetable, lessons.size)
}

/** The user's label of a cycle week or day, else its numbered name. */
@Composable
private fun cycleName(index: Int, labels: List<String>, key: String): String = DayChoices.label(index, labels) ?: appModel.renderer.format(key, index)

private fun List<String>.replacingLabel(index: Int, text: String): List<String> =
    (this + List((index - size).coerceAtLeast(0)) { "" }).toMutableList().also { it[index - 1] = text }

@Composable
private fun WeekCycleSection(draft: TimetableDraft, edit: EditTimetable, timetable: Timetable, lessons: List<Lesson>, weekdays: List<Weekday>) {
    val model = appModel
    val renderer = model.renderer
    Section(l10n("editor.rotation.week.header"), l10n("editor.rotation.week.footer")) {
        ValueStepper(l10n("editor.rotation.week.length"), draft.weekLength, { value -> edit { it.copy(weekLength = value) } }, TimetableDraft.minimumWeekCycleLength(lessons, timetable.id)..WeekCycle.validLengths.last)
        val anchors = mapOf(
            TimetableDraft.AnchorKind.strictParity to l10n("editor.rotation.anchor.strict"),
            TimetableDraft.AnchorKind.continuousParity to l10n("editor.rotation.anchor.continuous"),
            TimetableDraft.AnchorKind.referenceWeek to l10n("editor.rotation.anchor.reference"),
        )
        MenuPicker(l10n("editor.rotation.anchor"), anchors.keys.toList(), draft.anchorKind, { kind -> edit { it.copy(anchorKind = kind) } }) { anchors.getValue(it) }
        val weeks = (1..maxOf(1, draft.weekLength)).toList()
        if (draft.anchorKind == TimetableDraft.AnchorKind.referenceWeek) {
            DateRow(l10n("editor.rotation.referenceDate"), draft.referenceDate, { date -> edit { it.copy(referenceDate = date) } })
            val names = weeks.associateWith { cycleName(it, draft.weekLabels, "editor.cycleWeek.name") }
            MenuPicker(l10n("editor.rotation.referenceWeek"), weeks, draft.referenceWeek, { week -> edit { it.copy(referenceWeek = week) } }) { names[it].orEmpty() }
        } else ValueStepper(l10n("editor.rotation.offset"), draft.parityOffset, { value -> edit { it.copy(parityOffset = value) } }, 0..maxOf(0, draft.weekLength - 1))
        weeks.forEach { week ->
            key(week) { LabeledTextField(renderer.format("editor.rotation.week.label", week), draft.weekLabels.getOrElse(week - 1) { "" }, { text -> edit { it.copy(weekLabels = it.weekLabels.replacingLabel(week, text)) } }) }
        }
        MenuPicker(l10n("editor.rotation.weekStart"), weekdays, draft.rotationWeekStart, { day -> edit { it.copy(rotationWeekStart = day) } }) { model.formatter.weekdayName(it) }
        CurrentPosition(draft, timetable)
    }
}

@Composable
private fun DayCycleSection(draft: TimetableDraft, edit: EditTimetable, timetable: Timetable, lessons: List<Lesson>) {
    val renderer = appModel.renderer
    Section(l10n("editor.rotation.day.header"), l10n("editor.rotation.day.footer")) {
        ValueStepper(l10n("editor.rotation.day.length"), draft.dayLength, { value -> edit { it.copy(dayLength = value, dayAnchorIndex = minOf(it.dayAnchorIndex, value)) } }, TimetableDraft.minimumDayCycleLength(lessons, timetable.id)..DayCycle.validLengths.last)
        DateRow(l10n("editor.rotation.day.anchorDate"), draft.dayAnchorDate, { date -> edit { it.copy(dayAnchorDate = date) } })
        val days = (1..maxOf(1, draft.dayLength)).toList()
        val names = days.associateWith { cycleName(it, draft.dayLabels, "editor.cycleDay.name") }
        MenuPicker(l10n("editor.rotation.day.anchorIndex"), days, draft.dayAnchorIndex, { index -> edit { it.copy(dayAnchorIndex = index) } }) { names[it].orEmpty() }
        Toggle(l10n("editor.rotation.day.skipsBreaks"), draft.daySkipsBreaks, { on -> edit { it.copy(daySkipsBreaks = on) } })
        days.forEach { day ->
            key(day) { LabeledTextField(renderer.format("editor.rotation.day.label", day), draft.dayLabels.getOrElse(day - 1) { "" }, { text -> edit { it.copy(dayLabels = it.dayLabels.replacingLabel(day, text)) } }) }
        }
        CurrentPosition(draft, timetable)
    }
}

/** "Today is week B" / "Today is day 3", from the edited values. */
@Composable
private fun CurrentPosition(draft: TimetableDraft, timetable: Timetable) {
    val model = appModel
    val breaks = model.database?.breaks.orEmpty().filter { !it.isDeleted && (it.timetableID == null || it.timetableID == timetable.id) }.map { it.range }
    val resolver = RotationResolver(draft.rotation, draft.rotationWeekStart, breaks)
    val text = when (draft.rotationKind) {
        TimetableDraft.RotationKind.weekCycle -> resolver.cycleWeek(model.today)?.let { model.renderer.format("editor.rotation.today.week", cycleName(it, draft.weekLabels, "editor.cycleWeek.name")) }
        TimetableDraft.RotationKind.dayCycle -> resolver.cycleDay(model.today)?.let { model.renderer.format("editor.rotation.today.day", cycleName(it, draft.dayLabels, "editor.cycleDay.name")) }
        TimetableDraft.RotationKind.none -> null
    }
    if (text != null) Text(text, color = Color.secondary)
}

@Composable
private fun TimeSection(draft: TimetableDraft, edit: EditTimetable, timetable: Timetable) {
    val usesBells = draft.timeKind == TimetableDraft.TimeKind.bellSchedule
    Section(l10n("editor.time.header"), l10n(if (usesBells && timetable.timeStructure is TimeStructure.FreeForm) "editor.time.switchFooter" else "editor.time.footer")) {
        val names = mapOf(TimetableDraft.TimeKind.bellSchedule to l10n("editor.time.bell"), TimetableDraft.TimeKind.freeForm to l10n("editor.time.free"))
        MenuPicker(l10n("editor.time"), names.keys.toList(), draft.timeKind, { kind -> edit { it.copy(timeKind = kind) } }) { names.getValue(it) }
        if (!usesBells) ValueStepper(l10n("editor.time.freeMinutes"), draft.freeMinutes, { value -> edit { it.copy(freeMinutes = value) } }, 5..240)
        else if (timetable.timeStructure is TimeStructure.BellSchedule) NavigationLink({ BellScheduleEditorView(timetable.id, embedded = true) }, TallTapRow) { Label(l10n("editor.time.editBell"), "bell") }
    }
}

@Composable
private fun AppearanceSection(draft: TimetableDraft, edit: EditTimetable) = Section(l10n("editor.appearance.header")) {
    val entitlements = appModel.entitlements
    val kinds = (listOf(TimetableViewKind.grid, TimetableViewKind.timeBlocks, TimetableViewKind.day, TimetableViewKind.tiles) + draft.defaultView).distinct()
    val names = kinds.associateWith { l10n(DynamicL10nKeys.defaultView(it)) }
    MenuPicker(l10n("editor.view"), kinds, draft.defaultView, { kind -> edit { it.copy(defaultView = kind) } }) { names.getValue(it) }
    val densities = mapOf(Density.comfortable to l10n("editor.density.comfortable"), Density.compact to l10n("editor.density.compact"))
    AdaptiveSegmentedPicker(l10n("editor.density"), densities.keys.toList(), draft.density, { value -> edit { it.copy(density = value) } }) { densities.getValue(it) }
    val appDefault = l10n("editor.palette.appDefault")
    val packs = PalettePack.all.filter { !it.requiresPro || entitlements.isAllowed(ProFeature.themePacks) || it.id == draft.palettePackID }
    val packNames = packs.associate { it.id to l10n(it.nameKey) }
    MenuPicker(l10n("editor.palette"), listOf(null) + packs.map { it.id }, draft.palettePackID, { id -> edit { it.copy(palettePackID = id) } }) { packNames[it] ?: appDefault }
}

/** Applies at once, with an impact confirmation. Here too, so the last timetable (which cannot be deleted) can be cleared. */
@Composable
private fun ResetSection(timetable: Timetable, lessonCount: Int) {
    var confirming by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    Section(footerContent = if (failed) ({ Text(l10n("editor.error.failed"), color = Color.red) }) else if (lessonCount == 0) ({ Text(l10n("editor.timetable.reset.empty.footer")) }) else null) {
        DestructiveRow(l10n("editor.timetables.reset.action"), enabled = lessonCount > 0) { confirming = true }
    }
    Sheet(confirming, { confirming = false }, ImpactDetents) { ResetConfirmation(timetable) { failed = it !is ApplyResult.Applied } }
}

/** "Reset Timetable": what it removes, then [onResult] of applying it. */
@Composable
internal fun ResetConfirmation(timetable: Timetable, onResult: (ApplyResult) -> Unit) {
    val model = appModel
    val impact = model.database?.let { TimetableManagement.resetImpact(timetable.id, it) } ?: return
    ImpactConfirmation(
        l10n("editor.timetables.reset.title"), timetable.name,
        listOf(ImpactRow("editor.impact.lessons", impact.lessons), ImpactRow("editor.impact.dayChanges", impact.changes)),
        l10n("editor.timetables.reset.note"), l10n("editor.timetables.reset"),
    ) { model.database?.let { onResult(model.apply(TimetableManagement.resetMutation(timetable.id, it))) } }
}

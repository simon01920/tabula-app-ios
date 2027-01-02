package sk.simondev.tabula.sharing

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.entitlements.Limit
import sk.simondev.tabula.core.imports.ICSSingleChoice
import sk.simondev.tabula.core.imports.calendarExams
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.model.UserProfile
import sk.simondev.tabula.core.share.SharePayloadV1
import sk.simondev.tabula.core.support.LocalizedText
import sk.simondev.tabula.core.support.SequentialIDGenerator
import sk.simondev.tabula.core.sync.BackupArchive
import sk.simondev.tabula.core.sync.HybridLogicalClock
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.environment.appNavigation
import sk.simondev.tabula.imports.CalendarSinglesSection
import sk.simondev.tabula.logic.editors.TimetableManagement
import sk.simondev.tabula.logic.imports.CalendarImportDestination
import sk.simondev.tabula.logic.imports.CalendarSingleChoices
import sk.simondev.tabula.logic.sharing.ShareImportSummary
import sk.simondev.tabula.logic.sharing.addCalendarExams
import sk.simondev.tabula.logic.sharing.importShared
import sk.simondev.tabula.logic.state.BackupFolder
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.schoolsync.CalendarLinkKeepSection
import sk.simondev.tabula.state.ApplyResult

/** A decoded, validated payload and what the preview shows of it. */
class ResolvedShare(val payload: SharePayloadV1, val summary: ShareImportSummary)

/** A calendar's one-time events (STUDENT_TOOLS.md §4.1) and what the student's choices give. */
class CalendarPreviewState(
    /** Without events: no section. */
    val singles: CalendarSingleChoices,
    val onChange: (CalendarSingleChoices) -> Unit,
    /** Of the chosen result, also when it cannot be imported. */
    val lessonCount: Int,
    val examCount: Int,
    /** Catalog key of why the choices cannot be imported (the buttons are off); null = they can. */
    val blockedKey: String?,
    /** The preview of the latest choices is still being worked out: the buttons wait. */
    val isUpdating: Boolean,
)

/**
 * What arrives, then the choice: "Add as New Timetable" (the default) or "Replace “…”" (an alert names what goes and where the backup copy is
 * kept). Shared text is the sender's data and is shown as it is. Rows without content are absent. One import at a time; [onFinish] is called after
 * it succeeded (true): the caller closes the sheet. [notices]: what the reader of a calendar left out or changed.
 * [keepUpToDate]: a calendar link's switch, off here (CALENDAR_LINKS §2); null = not offered. [calendar]: only for a calendar's preview.
 */
@Composable
fun ShareImportPreview(
    title: String, resolved: ResolvedShare, profile: UserProfile?, leading: (@Composable () -> Unit)? = null, notices: List<LocalizedText> = emptyList(),
    keepUpToDate: ((Boolean) -> Unit)? = null, calendar: CalendarPreviewState? = null, onFinish: (Boolean) -> Unit,
) {
    val model = appModel
    val navigation = appNavigation
    val renderer = model.renderer
    val scope = rememberCoroutineScope()
    val summary = resolved.summary
    var confirmingReplace by remember { mutableStateOf(false) }
    var problemKey by remember { mutableStateOf<String?>(null) }
    var isImporting by remember { mutableStateOf(false) }
    /** The timetable "Replace" would remove; null when there is none (first launch, onboarding). */
    val target = model.activeTimetable
    val canAdd = model.database?.let { TimetableManagement.canAdd(it, model.entitlements.limit(Limit.maxTimetables)) } ?: true

    val lessonCount = calendar?.lessonCount ?: summary.lessonCount
    val examCount = calendar?.examCount ?: if (summary.includesTasks) summary.examCount else 0
    val blockedKey = calendar?.blockedKey
    val canImport = blockedKey == null && calendar?.isUpdating != true
    /** A calendar result with exams and no lessons goes into the active timetable, not into an empty new one (§4.1). */
    val examsTarget = target?.takeIf { calendar != null && CalendarImportDestination.of(lessonCount, examCount, it.id) is CalendarImportDestination.ExamsInto }
    /** Exams of the result that [examsTarget] already has: skipped. Follows the database (a sync may add exams while the sheet is open). */
    val examsAlreadyThere = remember(resolved, examsTarget?.id, model.database?.exams) {
        val database = model.database
        if (examsTarget == null || database == null) 0
        else calendarExams(resolved.payload.exams, examsTarget.id, database, SequentialIDGenerator(0xE5), HybridLogicalClock(0xE5u), model.now).skipped
    }

    /** Exams without lessons into the active timetable: one change, nothing else is touched. */
    fun addExams(to: EntityID<Timetable>) {
        if (isImporting || !canImport) return
        isImporting = true
        if (model.apply(DatabaseMutation.addCalendarExams(resolved.payload.exams, to)) is ApplyResult.Applied) {
            onFinish(true)
            navigation.selectedTab = AppTab.exams // where the added exams are (after `onFinish`, which selects Timetable)
        } else {
            problemKey = "share.preview.error.apply"
            isImporting = false
        }
    }

    fun importShared(replacing: EntityID<Timetable>?) {
        if (isImporting || !canImport || examsTarget != null) return // a second tap must not add a second copy
        isImporting = true
        scope.launch {
            if (replacing != null) {
                // The automatic copy comes first; no copy → nothing is replaced.
                val current = model.database
                val now = model.now
                val copied = current != null && withContext(Dispatchers.IO) {
                    runCatching { BackupFolder.write(BackupArchive.make(current, now), "pre-import", BackupFolder.file(model.environment.storeDirectory)) }.isSuccess
                }
                if (!copied) {
                    problemKey = "settings.backup.error.copyFailed"
                    isImporting = false
                    return@launch
                }
            }
            val mutation = DatabaseMutation.importShared(resolved.payload, replacing, profile, startsFromScratch = model.database == null)
            // After a success it stays importing: the sheet is closing.
            if (model.apply(mutation) is ApplyResult.Applied) onFinish(true) else {
                problemKey = "share.preview.error.apply"
                isImporting = false
            }
        }
    }

    val isReady = !model.isReadOnly && !isImporting && canImport
    val actions = @Composable {
        if (examsTarget == null) AddOrReplaceBar(target, canAdd, isReady, { importShared(null) }) { confirmingReplace = true }
        else Button(
            { addExams(examsTarget.id) }, Modifier.padding(horizontal = 16.dp, vertical = 12.dp).fillMaxWidth().heightIn(min = 50.dp), ButtonStyle.BorderedProminent,
            enabled = isReady && examsAlreadyThere < examCount,
        ) { Text(renderer.format("import.calendar.single.addExams", examsTarget.name), align = TextAlign.Center) }
    }
    // At accessibility sizes the pinned buttons would cover most of the screen: they scroll with the content.
    val scrollsActions = AdaptiveLayout.isStacked
    NavigationPage(title, leading = leading, bottomBar = actions.takeUnless { scrollsActions }) {
        Form {
            if (keepUpToDate != null) CalendarLinkKeepSection(false, keepUpToDate)
            Section {
                val emoji = summary.emoji
                Text(
                    if (emoji.isNullOrEmpty()) summary.name else renderer.format("timetable.title.withEmoji", emoji, summary.name),
                    Modifier.semantics { heading() }, Font.title2.semibold(),
                )
                Label(renderer.format("share.preview.lessons", lessonCount), AppSymbol.time)
                if (summary.includesTasks && summary.taskCount > 0) Label(renderer.format("share.preview.tasks", summary.taskCount), AppSymbol.task)
                // A calendar's exams are counted with the word of its menu ("4 skúšky", not "4 písomky").
                if (examCount > 0) Label(renderer.format(if (calendar == null) "share.preview.exams" else "import.calendar.single.examCount", examCount), AppSymbol.exam)
                val leftOut = calendar?.singles?.count(ICSSingleChoice.leaveOut) ?: 0
                if (leftOut > 0) Label(renderer.format("import.calendar.single.leftOut", leftOut), "minus.circle")
            }
            if (calendar != null && calendar.singles.events.isNotEmpty()) CalendarSinglesSection(calendar.singles, calendar.onChange)
            if (summary.conflictCount > 0 || summary.warnings.isNotEmpty() || notices.isNotEmpty() || blockedKey != null || examsTarget != null) Section(header = l10n("share.preview.attention")) {
                if (blockedKey != null) Label(l10n(blockedKey), AppSymbol.warning, iconColor = Color.correction)
                else if (examsTarget != null) {
                    Label(renderer.format("import.calendar.single.onlyExams", examsTarget.name), AppSymbol.info)
                    if (examsAlreadyThere > 0) Label(renderer.format("import.calendar.single.alreadyThere", examsAlreadyThere), AppSymbol.info)
                }
                if (summary.conflictCount > 0 && blockedKey == null) Label(renderer.format("share.preview.conflicts", summary.conflictCount), AppSymbol.warning, iconColor = Color.correction)
                // Exams into the active timetable: the warnings describe a new timetable, which is not made.
                for (message in notices + (if (examsTarget == null) summary.warnings.map { it.message } else emptyList())) Label(renderer.string(message), AppSymbol.info)
            }
            if (summary.subjectNames.isNotEmpty() && blockedKey == null) Section(header = renderer.format("share.preview.subjects", summary.subjectNames.size)) {
                for (name in summary.subjectNames) Text(name)
            }
            for (schedule in summary.bellSchedules) Section(header = renderer.format("share.preview.bellSchedule", schedule.name)) {
                for ((index, period) in schedule.periods.withIndex()) {
                    LabeledContent(model.formatter.number(index + 1), model.formatter.timeRange(period.start, period.end))
                }
            }
            if (scrollsActions) Section(background = Color.Transparent) { actions() }
        }
    }
    val impact = if (confirmingReplace && target != null) model.database?.let { TimetableManagement.impact(target.id, it) } else null
    ReplaceTimetableAlert(target?.name.orEmpty(), confirmingReplace, { confirmingReplace = false }, impact?.absences ?: 0, impact?.grades ?: 0) { importShared(target?.id) }
    Alert(
        l10n("share.import.error.title"), problemKey != null, { problemKey = null }, problemKey?.let { l10n(it) }, listOf(AlertAction(l10n("editor.warnings.ok"))),
    )
}

/** "Add as New Timetable", "Replace “…”" and why the free limit leaves only the second ([canAdd] false): the bottom bar of every import preview. */
@Composable
fun AddOrReplaceBar(target: Timetable?, canAdd: Boolean, isReady: Boolean, add: () -> Unit, replace: () -> Unit) =
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
        val renderer = appModel.renderer
        val wide = Modifier.fillMaxWidth().heightIn(min = 50.dp)
        Button(add, wide, ButtonStyle.BorderedProminent, enabled = isReady && canAdd) { Text(l10n("share.preview.add")) }
        if (target != null) Button(replace, wide, ButtonStyle.Bordered, enabled = isReady, destructive = true) {
            Text(renderer.format("share.preview.replace", target.name), align = TextAlign.Center)
        }
        if (!canAdd && target != null) Text(renderer.format("share.preview.freeLimit", target.name), font = Font.footnote, color = Color.secondary, align = TextAlign.Center)
    }

/** The question before "Replace “…”", plus a full sentence when recorded [absences] or [grades] go with the replaced timetable. */
@Composable
fun ReplaceTimetableAlert(name: String, isPresented: Boolean, onDismiss: () -> Unit, absences: Int, grades: Int, more: String? = null, replace: () -> Unit) {
    val renderer = appModel.renderer
    Alert(
        renderer.format("share.preview.replace.title", name), isPresented, onDismiss,
        listOfNotNull(
            renderer.format("share.preview.replace.message", name), if (absences > 0) renderer.format("share.preview.replace.absences", absences) else null,
            if (grades > 0) renderer.format("share.preview.replace.grades", grades) else null, more,
        ).joinToString("\n\n"),
        listOf(
            AlertAction(l10n("share.preview.replace.confirm"), AlertAction.Role.Destructive, onClick = replace),
            AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
        ),
    )
}

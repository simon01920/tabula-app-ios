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
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.model.UserProfile
import sk.simondev.tabula.core.share.SharePayloadV1
import sk.simondev.tabula.core.support.LocalizedText
import sk.simondev.tabula.core.sync.BackupArchive
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.editors.TimetableManagement
import sk.simondev.tabula.logic.sharing.ShareImportSummary
import sk.simondev.tabula.logic.sharing.importShared
import sk.simondev.tabula.logic.state.BackupFolder
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.schoolsync.CalendarLinkKeepSection
import sk.simondev.tabula.state.ApplyResult

/** A decoded, validated payload and what the preview shows of it. */
class ResolvedShare(val payload: SharePayloadV1, val summary: ShareImportSummary)

/**
 * What arrives, then the choice: "Add as New Timetable" (the default) or "Replace “…”" (an alert names what goes and where the backup copy is
 * kept). Shared text is the sender's data and is shown as it is. Rows without content are absent. One import at a time; [onFinish] is called after
 * it succeeded (true): the caller closes the sheet. [notices]: what the reader of a calendar left out or changed.
 * [keepUpToDate]: a calendar link's switch, off here (CALENDAR_LINKS §2); null = not offered.
 */
@Composable
fun ShareImportPreview(
    title: String, resolved: ResolvedShare, profile: UserProfile?, leading: (@Composable () -> Unit)? = null, notices: List<LocalizedText> = emptyList(),
    keepUpToDate: ((Boolean) -> Unit)? = null, onFinish: (Boolean) -> Unit,
) {
    val model = appModel
    val renderer = model.renderer
    val scope = rememberCoroutineScope()
    val summary = resolved.summary
    var confirmingReplace by remember { mutableStateOf(false) }
    var problemKey by remember { mutableStateOf<String?>(null) }
    var isImporting by remember { mutableStateOf(false) }
    /** The timetable "Replace" would remove; null when there is none (first launch, onboarding). */
    val target = model.activeTimetable
    val canAdd = model.database?.let { TimetableManagement.canAdd(it, model.entitlements.limit(Limit.maxTimetables)) } ?: true

    fun importShared(replacing: EntityID<Timetable>?) {
        if (isImporting) return // a second tap must not add a second copy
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

    NavigationPage(title, leading = leading, bottomBar = {
        AddOrReplaceBar(target, canAdd, isReady = !model.isReadOnly && !isImporting, { importShared(null) }) { confirmingReplace = true }
    }) {
        Form {
            if (keepUpToDate != null) CalendarLinkKeepSection(false, keepUpToDate)
            Section {
                val emoji = summary.emoji
                Text(
                    if (emoji.isNullOrEmpty()) summary.name else renderer.format("timetable.title.withEmoji", emoji, summary.name),
                    Modifier.semantics { heading() }, Font.title2.semibold(),
                )
                Label(renderer.format("share.preview.lessons", summary.lessonCount), AppSymbol.time)
                if (summary.includesTasks && summary.taskCount > 0) Label(renderer.format("share.preview.tasks", summary.taskCount), AppSymbol.task)
                if (summary.includesTasks && summary.examCount > 0) Label(renderer.format("share.preview.exams", summary.examCount), AppSymbol.exam)
            }
            if (summary.conflictCount > 0 || summary.warnings.isNotEmpty() || notices.isNotEmpty()) Section(header = l10n("share.preview.attention")) {
                if (summary.conflictCount > 0) Label(renderer.format("share.preview.conflicts", summary.conflictCount), AppSymbol.warning, iconColor = Color.correction)
                for (message in notices + summary.warnings.map { it.message }) Label(renderer.string(message), AppSymbol.info)
            }
            if (summary.subjectNames.isNotEmpty()) Section(header = renderer.format("share.preview.subjects", summary.subjectNames.size)) {
                for (name in summary.subjectNames) Text(name)
            }
            for (schedule in summary.bellSchedules) Section(header = renderer.format("share.preview.bellSchedule", schedule.name)) {
                for ((index, period) in schedule.periods.withIndex()) {
                    LabeledContent(model.formatter.number(index + 1), model.formatter.timeRange(period.start, period.end))
                }
            }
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

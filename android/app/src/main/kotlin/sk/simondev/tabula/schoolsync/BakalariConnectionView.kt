package sk.simondev.tabula.schoolsync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import sk.simondev.tabula.appshell.ClosesForDeepLink
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.imports.PhotoImportView
import sk.simondev.tabula.logic.schoolsync.BakalariConnection
import sk.simondev.tabula.logic.schoolsync.BakalariConnection.Problem

/**
 * Settings › School Connection › Bakaláři (SCHOOL_SYNC_BAKALARI §4a): school, class, groups, last update, a problem and what to do, Refresh Now (and pull),
 * Choose Groups, Change Class, Remove (Keep Lessons / Delete). No sign-in: the timetable is public. A row with nothing to show is absent.
 */
@Composable
fun BakalariConnectionView() {
    val model = appModel
    val sync = LocalServices.current.bakalari
    val scope = rememberCoroutineScope()
    val current by sync.connection.collectAsStateWithLifecycle()
    val isRefreshing by sync.isRefreshing.collectAsStateWithLifecycle()
    var sheet by remember { mutableStateOf<BakalariStart?>(null) }
    var importingPhoto by remember { mutableStateOf(false) }
    var confirmingRemove by remember { mutableStateOf(false) }
    var problemKey by remember { mutableStateOf<String?>(null) }
    fun run(operation: suspend () -> String?) { scope.launch { problemKey = operation() } }

    NavigationPage(l10n("bakalari.name")) {
        val connection = current
        if (connection == null) ContentUnavailableView(l10n("bakalari.name"), "graduationcap", description = l10n("bakalari.settings.empty.footer")) {
            Button(l10n("bakalari.settings.connect"), { sheet = BakalariStart.New }, style = ButtonStyle.Bordered, enabled = !model.isReadOnly && model.database != null)
        } else Refreshable({ problemKey = sync.refresh(manual = true) }) {
            Form {
                Section(footerContent = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(l10n("bakalari.settings.footer"))
                        Text(l10n("bakalari.notAffiliated"))
                    }
                }) {
                    LabeledContent(l10n("edupage.settings.school"), connection.schoolName)
                    LabeledContent(l10n("edupage.class.title"), connection.selection.className)
                    val groups = connection.selection.groups.values.sorted()
                    if (groups.isNotEmpty()) LabeledContent(l10n("edupage.groups.title"), model.formatter.list(groups))
                    ConnectionStateRows(connection.status.lastSuccess, connection.status.problem?.l10nKey, connection.status.failures, isRefreshing) { run { sync.refresh(manual = true) } }
                }
                val asksClass = connection.status.problem == Problem.classChanged
                if (asksClass) ClassQuestion(connection) { sheet = it }
                Section {
                    val canWrite = !model.isReadOnly
                    // While the class is in question, only its answer may choose one.
                    ButtonRow(l10n("edupage.settings.groups"), { sheet = BakalariStart.Groups(connection) }, icon = "person.3", enabled = canWrite && !asksClass)
                    ButtonRow(l10n("edupage.settings.changeClass"), { sheet = BakalariStart.ChangeClass(connection) }, icon = "arrow.left.arrow.right", enabled = canWrite)
                    ButtonRow(l10n("calendarLink.settings.remove"), { confirmingRemove = true }, icon = "minus.circle", destructive = true)
                }
            }
        }
    }
    Sheet(sheet, { sheet = null }) { start ->
        BakalariConnectView(start) { finish ->
            importingPhoto = finish == EduPageFinish.photoInstead
            sheet = null
        }
    }
    Sheet(importingPhoto, { importingPhoto = false }) { PhotoImportView() }
    ConfirmationDialog(
        l10n("bakalari.remove.title"), confirmingRemove, { confirmingRemove = false }, l10n("bakalari.remove.message"),
        listOf(
            AlertAction(l10n("calendarLink.remove.keep")) { run { sync.remove(deleteLessons = false) } },
            AlertAction(l10n("bakalari.remove.delete"), AlertAction.Role.Destructive) { run { sync.remove(deleteLessons = true) } },
            AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
        ),
    )
    ConnectionProblemAlert(problemKey, l10n("bakalari.name")) { problemKey = null }
    ClosesForDeepLink {
        sheet = null
        importingPhoto = false
    }
}

/** The class under the stored ID changed, or its ID is gone: the user says which class is theirs (nothing changed until then). */
@Composable
private fun ClassQuestion(connection: BakalariConnection, open: (BakalariStart) -> Unit) {
    val canWrite = !appModel.isReadOnly
    Section(l10n("bakalari.classQuestion.title"), l10n("bakalari.classQuestion.footer")) {
        for (schoolClass in connection.classSuggestions.orEmpty()) {
            ButtonRow(schoolClass.name, { open(BakalariStart.Answer(connection, schoolClass.id)) }, icon = "person.3", enabled = canWrite)
        }
        ButtonRow(l10n("bakalari.classQuestion.other"), { open(BakalariStart.ChangeClass(connection)) }, icon = "list.bullet", enabled = canWrite)
    }
}

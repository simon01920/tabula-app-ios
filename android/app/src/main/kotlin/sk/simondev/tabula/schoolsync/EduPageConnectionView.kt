package sk.simondev.tabula.schoolsync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import sk.simondev.tabula.appshell.ClosesForDeepLink
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.schoolsync.EduPageConnecting
import sk.simondev.tabula.logic.schoolsync.EduPageConnection
import java.io.IOException

/**
 * Settings › School Connection › EduPage (SCHOOL_SYNC §6.5): school, class, groups, account, last update, what is synced, Refresh Now (and pull), Sign In /
 * Sign Out, Choose Groups, Change Class, Remove. A row with nothing to show is absent. Sign Out and Remove ask Keep or Delete and work offline at once.
 */
@Composable
fun EduPageConnectionView() {
    val sync = LocalServices.current.edupage
    val dismiss = LocalDismiss.current
    val scope = rememberCoroutineScope()
    val current by sync.connection.collectAsStateWithLifecycle()
    val isRefreshing by sync.isRefreshing.collectAsStateWithLifecycle()
    var sheet by remember { mutableStateOf<EduPageStart?>(null) }
    var confirmingSignOut by remember { mutableStateOf(false) }
    var confirmingRemove by remember { mutableStateOf(false) }
    var problemKey by remember { mutableStateOf<String?>(null) }
    fun run(operation: suspend () -> String?) { scope.launch { problemKey = operation() } }
    /** A change that goes on with the stored session; the key store may have trouble right now. */
    fun openSignedIn(start: (EduPageSecret?) -> EduPageStart) = run {
        try {
            sheet = start(sync.session())
            null
        } catch (_: IOException) {
            "share.error.failed"
        }
    }

    NavigationPage(l10n("edupage.name")) {
        val connection = current
        if (connection == null) LaunchedEffect(Unit) { dismiss() }   // removed: back to School Connection
        else Refreshable({ problemKey = sync.refresh(manual = true) }) {
            Form {
                Section(footerContent = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(l10n("edupage.settings.footer"))
                        Text(l10n("edupage.notAffiliated"))
                    }
                }) {
                    LabeledContent(l10n("edupage.settings.school"), connection.school.host)
                    LabeledContent(l10n("edupage.class.title"), connection.selection.className)
                    val groups = connection.selection.groups.values.sorted()
                    if (groups.isNotEmpty()) LabeledContent(l10n("edupage.groups.title"), groups.joinToString(", "))
                    connection.account?.let { account ->
                        LabeledContent({ BetaLabel(l10n("edupage.settings.account")) }) { Text("${account.firstName} ${account.lastName}".trim(), color = Color.secondary) }
                    }
                    ConnectionStateRows(connection.lastSuccess, connection.problem?.l10nKey, connection.failures, isRefreshing) { run { sync.refresh(manual = true) } }
                }
                val account = connection.account
                Section(l10n("edupage.settings.synced"), l10n(if (account == null) "edupage.settings.synced.footer" else "edupage.settings.synced.footer.signedIn")) {
                    PartToggles(connection.parts, canSignedIn = account != null && !EduPageConnecting.isParent(account)) { part, isOn -> scope.launch { sync.setPart(part, isOn) } }
                }
                Section { Actions(connection, { sheet = it }, ::openSignedIn, { confirmingSignOut = true }) { confirmingRemove = true } }
            }
        }
    }
    Sheet(sheet, { sheet = null }) { start -> EduPageConnectView(start) { sheet = null } }
    ConfirmationDialog(
        l10n("edupage.signOut.title"), confirmingSignOut, { confirmingSignOut = false }, l10n("edupage.signOut.message"),
        listOf(
            AlertAction(l10n("edupage.signOut.keep")) { run { sync.signOut(deleteData = false) } },
            AlertAction(l10n("edupage.signOut.delete"), AlertAction.Role.Destructive) { run { sync.signOut(deleteData = true) } },
            AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
        ),
    )
    ConfirmationDialog(
        l10n("edupage.remove.title"), confirmingRemove, { confirmingRemove = false }, l10n("edupage.remove.message"),
        listOf(
            AlertAction(l10n("calendarLink.remove.keep")) { run { sync.remove(deleteLessons = false) } },
            AlertAction(l10n("edupage.remove.delete"), AlertAction.Role.Destructive) { run { sync.remove(deleteLessons = true) } },
            AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
        ),
    )
    ConnectionProblemAlert(problemKey, l10n("edupage.error.title")) { problemKey = null }
    ClosesForDeepLink { sheet = null }
}

@Composable
private fun Actions(
    connection: EduPageConnection, open: (EduPageStart) -> Unit, openSignedIn: ((EduPageSecret?) -> EduPageStart) -> Unit, onSignOut: () -> Unit, onRemove: () -> Unit,
) {
    val sync = LocalServices.current.edupage
    val scope = rememberCoroutineScope()
    val canWrite = !appModel.isReadOnly
    val isSignedIn = connection.account != null
    if (!isSignedIn || connection.problem?.asksForSignIn == true) TapRow({ open(EduPageStart.SignIn(connection)) }, enabled = canWrite) {
        Label({ Icon("person.badge.key", color = Color.ink) }) { BetaLabel(l10n("edupage.signIn.button"), Color.ink) }
    }
    if (isSignedIn) {
        // Turning it off deletes the saved name and password at once; turning it on needs the password: Sign In.
        Toggle(l10n("edupage.signIn.stay"), connection.staySignedIn, { if (it) open(EduPageStart.SignIn(connection)) else scope.launch { sync.stopStayingSignedIn() } })
        ButtonRow(l10n("edupage.signOut.button"), onSignOut, icon = "person.fill.xmark")
    }
    ButtonRow(l10n("edupage.settings.groups"), { openSignedIn { EduPageStart.Groups(connection, it) } }, icon = "person.3", enabled = canWrite)
    ButtonRow(l10n("edupage.settings.changeClass"), { openSignedIn { EduPageStart.ChangeClass(connection, it) } }, icon = "arrow.left.arrow.right", enabled = canWrite)
    ButtonRow(l10n("calendarLink.settings.remove"), onRemove, icon = "minus.circle", destructive = true)
}

package sk.simondev.tabula.schoolsync

import android.icu.text.Collator
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import sk.simondev.tabula.appshell.ClosesForDeepLink
import sk.simondev.tabula.core.ais.AISProduct
import sk.simondev.tabula.core.ais.AISUniversity
import sk.simondev.tabula.core.schoolsync.CalendarLinkPolicy
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.schoolsync.*
import sk.simondev.tabula.logic.theme.AppSymbol

// Settings › School Connection › AIS (SCHOOL_SYNC_AIS §6, Beta): the university (never the product), then one sign-in for the timetable and, at AiS2 universities,
// grades and exam dates. Problems come first with their way out (Sign In, Connect the New Study, the odd-week question, the Report, Keep Syncing There); details
// are behind "How It Works". A row with nothing to show is absent. Sign Out asks Keep or Delete (S22, S23) and works offline at once.

private sealed interface AISPageSheet {
    data object Connect : AISPageSheet
    data object SignInAgain : AISPageSheet
    data object Weeks : AISPageSheet
    data class Report(val text: String) : AISPageSheet
}

/** [chosen]: "Find your university" opens the page with that university picked. */
@Composable
fun AISConnectionView(chosen: AISUniversity? = null) {
    val model = appModel
    val sync = LocalServices.current.ais
    val scope = rememberCoroutineScope()
    val connection by sync.connection.collectAsStateWithLifecycle()
    val isRefreshing by sync.isRefreshing.collectAsStateWithLifecycle()
    var picked by remember { mutableStateOf(chosen) }
    var sheet by remember { mutableStateOf<AISPageSheet?>(null) }
    var confirmingSignOut by remember { mutableStateOf(false) }
    var problemKey by remember { mutableStateOf<String?>(null) }
    fun run(operation: suspend () -> String?) { scope.launch { problemKey = operation() } }

    val current = connection
    val connected = current?.let { sync.known(it.universityID) }
    val university = connected ?: picked
    LaunchedEffect(current?.status?.problem, model.database == null) { sync.locateElsewhere() }

    NavigationPage(l10n("ais.name")) {
        val form = @Composable {
            Form {
                if (current != null && connected != null) {
                    WaysOut(current, connected, { sheet = it }, ::run)
                    ConnectedSection(current, connected, ::run)
                    Section {
                        RefreshRow(isRefreshing) { run { sync.refresh(manual = true) } }
                        ButtonRow(l10n("edupage.signOut.button"), { confirmingSignOut = true }, icon = "person.fill.xmark", destructive = true)
                    }
                } else {
                    Section {
                        NavigationLink({ AISUniversityPage(university) { picked = it } }) {
                            if (university == null) LabeledContent(l10n("mais.university"), l10n("mais.university.choose"))
                            else UniversityRow(university.name, CalendarLinkGuide.offerKey(university), l10n("mais.university"))
                        }
                    }
                    if (university != null) Section(headerContent = { BetaLabel(l10n("ais.title")) }, footer = footer(university)) {
                        if (!university.isConfirmed) Label(l10n("ais.unconfirmed"), AppSymbol.warning, iconColor = Color.correction)
                        ButtonRow(l10n("ais.signIn.button"), { sheet = AISPageSheet.Connect }, icon = "person.badge.key", enabled = !model.isReadOnly && model.database != null)
                    }
                }
                HowItWorks("ais.how.signIn", "ais.how.readOnly", "ais.how.beta", "ais.how.kept", "ais.notAffiliated")
            }
        }
        if (current == null) form() else Refreshable({ problemKey = sync.refresh(manual = true) }, form)
    }
    Sheet(sheet, { sheet = null }) { shown ->
        val close = { sheet = null }
        when (shown) {
            AISPageSheet.Connect -> AISConnectSheet(university!!, again = false, onFinish = close)
            AISPageSheet.SignInAgain -> AISConnectSheet(university!!, again = true, onFinish = close)
            AISPageSheet.Weeks -> NavigationPage(l10n("ais.weeks.title"), leading = { ToolbarButton(null, l10n("editor.common.cancel"), close) }) {
                Form {
                    AISWeeksQuestion(model.today) { weeks ->
                        close()
                        run { sync.answerWeeks(weeks) }
                    }
                }
            }
            is AISPageSheet.Report -> AISReportSheet(shown.text, close)
        }
    }
    ConfirmationDialog(
        l10n("ais.signOut.title"), confirmingSignOut, { confirmingSignOut = false }, l10n("ais.signOut.message"),
        listOf(
            AlertAction(l10n("ais.signOut.keep")) { run { sync.signOut(deleteData = false) } },
            AlertAction(l10n("ais.signOut.delete"), AlertAction.Role.Destructive) { run { sync.signOut(deleteData = true) } },
            AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
        ),
    )
    ConnectionProblemAlert(problemKey, l10n("ais.name")) { problemKey = null }
    ClosesForDeepLink { sheet = null }
}

@Composable
private fun footer(university: AISUniversity) = l10n(if (university.product == AISProduct.uis) "ais.uis.later" else "mais.readOnly")

@Composable
private fun AISUniversityPage(chosen: AISUniversity?, choose: (AISUniversity) -> Unit) {
    val dismiss = LocalDismiss.current
    val locale = appModel.formatter.locale
    val all = remember(chosen, locale) {
        val names = Collator.getInstance(locale)
        // The made-up one of the debug routes is found too.
        (AISUniversity.all + listOfNotNull(chosen)).distinctBy { it.id }.sortedWith { a, b -> names.compare(a.name, b.name) }
    }
    NavigationPage(l10n("mais.university")) {
        GroupedList {
            rows(all, { it.id }) { university ->
                CheckRow(university.id == chosen?.id, { choose(university); dismiss() }) { UniversityRow(university.name, CalendarLinkGuide.offerKey(university)) }
            }
        }
    }
}

/** First what needs the student, and right under it the one action that fixes it. */
@Composable
private fun WaysOut(connection: AISConnection, university: AISUniversity, open: (AISPageSheet) -> Unit, run: (suspend () -> String?) -> Unit) {
    val model = appModel
    val sync = LocalServices.current.ais
    val hasSession by sync.hasSession.collectAsStateWithLifecycle()
    val elsewhere by sync.elsewhere.collectAsStateWithLifecycle()
    val problem = connection.status.problem
    val signIn = @Composable { ButtonRow(l10n("edupage.signIn.button"), { open(AISPageSheet.SignInAgain) }, icon = "person.badge.key", enabled = !model.isReadOnly) }
    if (problem != null) Section {
        Label(l10n(problem.l10nKey), AppSymbol.warning, iconColor = Color.correction)
        when (problem) {
            AISProblem.sessionExpired -> signIn()
            AISProblem.wrongPerson -> ButtonRow(l10n("ais.newStudy"), { open(AISPageSheet.Connect) }, icon = "plus.circle", enabled = !model.isReadOnly)
            AISProblem.weekParityNeeded -> ButtonRow(l10n("ais.weeks.answer"), { open(AISPageSheet.Weeks) }, icon = "calendar", enabled = !model.isReadOnly)
            AISProblem.unexpectedAnswer -> ButtonRow(l10n("ais.report.button"), { open(AISPageSheet.Report(aisReport(university, connection.reportFields))) }, icon = "square.and.arrow.up")
            AISProblem.connectedElsewhere, AISProblem.timetableDeleted -> {
                val there = model.database?.timetables?.firstOrNull { it.id == elsewhere && !it.isDeleted }
                if (there != null) ButtonRow(model.renderer.format("mais.keepSyncing", there.name), { run { sync.keepSyncing(there.id) } }, icon = "arrow.triangle.2.circlepath")
            }
            else -> {}
        }
    }
    // Also beside another problem: without a session nothing of it can be solved.
    if (!hasSession && problem != AISProblem.sessionExpired && problem != AISProblem.wrongPerson) Section(footer = l10n("ais.signIn.needed")) { signIn() }
    if (connection.status.failures >= CalendarLinkPolicy.maxFailures) Section { Label(l10n("calendarLink.settings.paused"), AppSymbol.info) }
}

@Composable
private fun ConnectedSection(connection: AISConnection, university: AISUniversity, run: (suspend () -> String?) -> Unit) {
    val model = appModel
    val sync = LocalServices.current.ais
    val scope = rememberCoroutineScope()
    Section(headerContent = { BetaLabel(l10n("ais.title")) }, footer = footer(university)) {
        LabeledContent(l10n("mais.university"), university.name)
        LabeledContent(l10n("edupage.settings.account"), listOfNotNull(connection.studyName, AISConnection.masked(connection.person)).joinToString(" · "))
        val into = connection.student?.into
        if (into != connection.timetableID) model.database?.timetables?.firstOrNull { it.id == into && !it.isDeleted }?.let { LabeledContent(l10n("mais.student.into"), it.name) }
        for (part in AISPart.offered(university.product)) if (if (part == AISPart.timetable) connection.timetable != null else connection.student != null)
            Toggle(l10n(part.l10nKey), part in connection.parts, { scope.launch { sync.setPart(part, it) } })
        Toggle(l10n("edupage.signIn.stay"), connection.staySignedIn, { run { sync.setStaySignedIn(it) } })
        if (!connection.student?.previous?.subjects.isNullOrEmpty()) NavigationLink({ AISSubjectsSettings() }) { Label(l10n("mais.subjects.title"), "list.bullet") }
        LastUpdated(connection.status.lastSuccess)
    }
}

/** Settings › AIS › Subjects: every school subject and where its grades go, changeable. */
@Composable
private fun AISSubjectsSettings() {
    val sync = LocalServices.current.ais
    // As it was when the page opened: a refresh meanwhile changes nothing under the student's finger.
    val part = remember { sync.connection.value?.student }
    val isRefreshing by sync.isRefreshing.collectAsStateWithLifecycle()
    SubjectsSettings(
        l10n("ais.name"), part?.into, part?.previous, part?.unmatched.orEmpty(), part?.matches.orEmpty(), part?.skipped.orEmpty(), isRefreshing, sync::setSubjects,
    )
}

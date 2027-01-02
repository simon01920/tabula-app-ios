package sk.simondev.tabula.schoolsync

import android.icu.text.Collator
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import sk.simondev.tabula.appshell.ClosesForDeepLink
import sk.simondev.tabula.core.mais.MAISUniversity
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Subject
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.schoolsync.CalendarLinkPolicy
import sk.simondev.tabula.core.schoolsync.SchoolSnapshot
import sk.simondev.tabula.core.schoolsync.SchoolSubject
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.schoolsync.CalendarLinkGuide
import sk.simondev.tabula.logic.schoolsync.MAISConnection
import sk.simondev.tabula.logic.schoolsync.MAISConnection.StudentPart
import sk.simondev.tabula.logic.schoolsync.MAISConnection.TimetablePart
import sk.simondev.tabula.logic.schoolsync.MAISProblem
import sk.simondev.tabula.logic.schoolsync.MAISStatus
import sk.simondev.tabula.logic.schoolsync.MAISSubjectChoice
import sk.simondev.tabula.logic.theme.AppSymbol

// Settings › School Connection › MAIS (SCHOOL_SYNC_MAIS §4): one page, two independent things. A: the timetable without sign-in, where the university publishes
// it. B (Beta): grades and exam dates after sign-in, at every MAIS university with a known sign-in page. The page says plainly which university offers what;
// details are behind "How It Works". A row with nothing to show is absent. Sign Out and Remove ask Keep or Delete (S22, S23) and work offline at once.

private enum class MAISSheet { timetable, signIn, signInAgain }

/** [chosen]: "Find your university" opens the page with that university picked. */
@Composable
fun MAISConnectionView(chosen: MAISUniversity? = null) {
    val sync = LocalServices.current.mais
    val scope = rememberCoroutineScope()
    val connection by sync.connection.collectAsStateWithLifecycle()
    val isRefreshing by sync.isRefreshing.collectAsStateWithLifecycle()
    var picked by remember { mutableStateOf(chosen) }
    var sheet by remember { mutableStateOf<MAISSheet?>(null) }
    var confirmingSignOut by remember { mutableStateOf(false) }
    var confirmingRemove by remember { mutableStateOf(false) }
    var problemKey by remember { mutableStateOf<String?>(null) }
    fun run(operation: suspend () -> String?) { scope.launch { problemKey = operation() } }

    LaunchedEffect(connection.student?.status?.problem, appModel.database == null) { sync.locateElsewhere() }
    val connected = listOfNotNull(connection.timetable?.university, connection.student?.university)
    val university = picked ?: connected.firstOrNull()
    // The university picker is shown while one part is free; then the name is not repeated in the sections.
    val showsPicker = connection.timetable == null || connection.student == null

    NavigationPage(l10n("mais.name")) {
        val form = @Composable {
            Form {
                if (showsPicker) Section {
                    NavigationLink({ UniversityPage(connected, university) { picked = it } }) {
                        if (university == null) LabeledContent(l10n("mais.university"), l10n("mais.university.choose")) else UniversityRow(university.name, CalendarLinkGuide.offerKey(university), l10n("mais.university"))
                    }
                }
                if (university != null) {
                    TimetableSection(connection.timetable, university, !showsPicker, { sheet = MAISSheet.timetable }) { confirmingRemove = true }
                    StudentSection(connection.student, university, !showsPicker && connection.student?.university != connection.timetable?.university, { sheet = it }, ::run) { confirmingSignOut = true }
                }
                if (!connection.isEmpty) Section { RefreshRow(isRefreshing) { run { sync.refresh(manual = true) } } }
                HowItWorks("mais.how.signIn", "mais.how.readOnly", "mais.how.kept", "mais.notAffiliated")
            }
        }
        if (connection.isEmpty) form() else Refreshable({ problemKey = sync.refresh(manual = true) }, form)
    }
    Sheet(sheet, { sheet = null }) { shown ->
        val close = { sheet = null }
        when (shown) {
            MAISSheet.timetable -> MAISTimetableSheet(university!!, onFinish = close)
            MAISSheet.signIn -> MAISStudentSheet(university!!, again = false, onFinish = close)
            MAISSheet.signInAgain -> MAISStudentSheet(connection.student?.university ?: university!!, again = true, onFinish = close)
        }
    }
    ConfirmationDialog(
        l10n("mais.signOut.title"), confirmingSignOut, { confirmingSignOut = false }, l10n("mais.signOut.message"),
        listOf(
            AlertAction(l10n("mais.signOut.keep")) { run { sync.signOut(deleteData = false) } },
            AlertAction(l10n("mais.signOut.delete"), AlertAction.Role.Destructive) { run { sync.signOut(deleteData = true) } },
            AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
        ),
    )
    ConfirmationDialog(
        l10n("mais.remove.title"), confirmingRemove, { confirmingRemove = false }, l10n("mais.remove.message"),
        listOf(
            AlertAction(l10n("calendarLink.remove.keep")) { run { sync.removeTimetable(deleteLessons = false) } },
            AlertAction(l10n("mais.remove.delete"), AlertAction.Role.Destructive) { run { sync.removeTimetable(deleteLessons = true) } },
            AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
        ),
    )
    ConnectionProblemAlert(problemKey, l10n("mais.name")) { problemKey = null }
    ClosesForDeepLink { sheet = null }
}

/** The name and, in one short line, what the university offers. */
@Composable
internal fun UniversityRow(name: String, offerKey: String, label: String? = null) = Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    if (label != null) Text(label, font = Font.footnote, color = Color.secondary)
    Text(name)
    Text(l10n(offerKey), font = Font.subheadline, color = Color.pencil)
}

@Composable
private fun UniversityPage(connected: List<MAISUniversity>, chosen: MAISUniversity?, choose: (MAISUniversity) -> Unit) {
    val dismiss = LocalDismiss.current
    val locale = appModel.formatter.locale
    val all = remember(connected, locale) {
        val names = Collator.getInstance(locale)
        // The made-up one of the debug routes is found too.
        (MAISUniversity.all.filter { it.hasPublicTimetable || it.student != null } + connected + listOfNotNull(chosen)).distinctBy { it.id }.sortedWith { a, b -> names.compare(a.name, b.name) }
    }
    NavigationPage(l10n("mais.university")) {
        GroupedList {
            rows(all, { it.id }) { university ->
                CheckRow(university.id == chosen?.id, { choose(university); dismiss() }) { UniversityRow(university.name, CalendarLinkGuide.offerKey(university)) }
            }
        }
    }
}

// A

@Composable
private fun TimetableSection(part: TimetablePart?, university: MAISUniversity, showsUniversity: Boolean, onConnect: () -> Unit, onRemove: () -> Unit) {
    val model = appModel
    Section(l10n("mais.timetable.title")) {
        if (part != null) {
            ProblemRows(part.status)
            if (showsUniversity) LabeledContent(l10n("mais.university"), part.university.name)
            if (part.labels.isNotEmpty()) LabeledContent(l10n("mais.timetable.choice"), part.labels.joinToString(", "))
            LastUpdated(part.status.lastSuccess)
            ButtonRow(l10n("calendarLink.settings.remove"), onRemove, icon = "minus.circle", destructive = true)
        } else if (university.hasPublicTimetable) ButtonRow(l10n("mais.timetable.connect"), onConnect, icon = "calendar", enabled = !model.isReadOnly && model.database != null)
        else Text(l10n("mais.error.noTimetable"), color = Color.secondary)
    }
}

// B

@Composable
private fun StudentSection(
    part: StudentPart?, university: MAISUniversity, showsUniversity: Boolean, open: (MAISSheet) -> Unit, run: (suspend () -> String?) -> Unit, onSignOut: () -> Unit,
) {
    val model = appModel
    val sync = LocalServices.current.mais
    val scope = rememberCoroutineScope()
    val hasSession by sync.hasSession.collectAsStateWithLifecycle()
    val elsewhere by sync.elsewhere.collectAsStateWithLifecycle()
    val notices by sync.studentNotices.collectAsStateWithLifecycle()
    fun timetable(id: Any?) = model.database?.timetables?.firstOrNull { it.id == id && !it.isDeleted }
    Section(headerContent = { BetaLabel(l10n("mais.student.title")) }, footer = l10n(if (part == null) "mais.readOnly" else "mais.student.into.footer")) {
        if (part != null) {
            // First what needs the student, with its way out: below the switches nobody would see it.
            val problem = part.status.problem
            ProblemRows(part.status)
            val there = timetable(elsewhere)
            if (there != null && (problem == MAISProblem.connectedElsewhere || problem == MAISProblem.timetableDeleted))
                ButtonRow(model.renderer.format("mais.keepSyncing", there.name), { run { sync.keepSyncing(there.id) } }, icon = "arrow.triangle.2.circlepath")
            if (problem == MAISProblem.sessionExpired || problem == MAISProblem.notYourData || !hasSession)
                ButtonRow(l10n("edupage.signIn.button"), { open(MAISSheet.signInAgain) }, icon = "person.badge.key", enabled = !model.isReadOnly)
            LabeledContent(l10n("edupage.settings.account"), part.owner)
            if (showsUniversity) LabeledContent(l10n("mais.university"), part.university.name)
            timetable(part.into)?.let { LabeledContent(l10n("mais.student.into"), it.name) }
            for (item in MAISConnection.Part.entries) Toggle(l10n(item.l10nKey), item in part.parts, { scope.launch { sync.setPart(item, it) } })
            Toggle(l10n("edupage.signIn.stay"), part.staySignedIn, { run { sync.setStaySignedIn(it) } })
            if (part.previous?.subjects.orEmpty().isNotEmpty()) NavigationLink({ MAISSubjectsSettings() }) { Label(l10n("mais.subjects.title"), "list.bullet") }
            LastUpdated(part.status.lastSuccess)
            for (notice in notices) Label(model.renderer.string(notice), AppSymbol.info)
            ButtonRow(l10n("edupage.signOut.button"), onSignOut, icon = "person.fill.xmark", destructive = true)
        } else if (university.student != null)
            ButtonRow(l10n("mais.signIn.button"), { open(MAISSheet.signIn) }, icon = "person.badge.key", enabled = !model.isReadOnly && model.database != null)
        else Text(l10n("mais.error.notSupportedYet"), color = Color.secondary)
    }
}

@Composable
private fun ProblemRows(status: MAISStatus) {
    status.problem?.let { Label(l10n(it.l10nKey), AppSymbol.warning, iconColor = Color.correction) }
    if (status.failures >= CalendarLinkPolicy.maxFailures) Label(l10n("calendarLink.settings.paused"), AppSymbol.info)
}

/** The details nobody has to read: where the sign-in happens, read only, what is kept, not affiliated. */
@Composable
internal fun HowItWorks(vararg keys: String) {
    var isOpen by remember { mutableStateOf(false) }
    Section {
        DisclosureGroup(isOpen, { isOpen = it }, { Label(l10n("edupage.school.howItWorks"), AppSymbol.info) }) {
            for (key in keys) Text(l10n(key), font = Font.footnote, color = Color.pencil)
        }
    }
}

// Subjects

/** Settings › MAIS › Subjects. */
@Composable
private fun MAISSubjectsSettings() {
    val sync = LocalServices.current.mais
    // As it was when the page opened: a refresh meanwhile changes nothing under the student's finger.
    val part = remember { sync.connection.value.student }
    val isRefreshing by sync.isRefreshing.collectAsStateWithLifecycle()
    SubjectsSettings(
        l10n("mais.name"), part?.into, part?.previous, part?.unmatched.orEmpty(), part?.matches.orEmpty(), part?.skipped.orEmpty(), isRefreshing, sync::setSubjects,
    )
}

/** Every school subject of [previous] (the last answer) and where its grades go, changeable: MAIS and AIS. The arguments stay as they were when the page opened. */
@Composable
internal fun SubjectsSettings(
    system: String, into: EntityID<Timetable>?, previous: SchoolSnapshot?, unmatched: List<SchoolSubject>, matches: Map<String, EntityID<Subject>>, skipped: Set<String>,
    isRefreshing: Boolean, save: suspend (matches: Map<String, EntityID<Subject>>, skipped: Set<String>) -> String?,
) {
    if (into == null || previous == null) return
    val model = appModel
    val dismiss = LocalDismiss.current
    val scope = rememberCoroutineScope()
    var problemKey by remember { mutableStateOf<String?>(null) }
    val school = remember { (previous.subjects + unmatched).distinctBy { it.externalID } }
    val own = MAISSubjectChoice.ownSubjects(model.database, into, school, previous.scope, previous.source)
    var choices by remember {
        mutableStateOf(MAISSubjectChoice.initial(matches, skipped, previous.scope, previous.source).mapValues { MAISSubjectChoice.shown(it.value, own) })
    }
    NavigationPage(l10n("mais.subjects.title"), bottomBar = {
        MainAction(l10n("editor.common.save"), isRefreshing, !model.isReadOnly) {
            scope.launch {
                problemKey = save(MAISSubjectChoice.matches(choices, previous.scope, previous.source), MAISSubjectChoice.skipped(choices))
                if (problemKey == null) dismiss()
            }
        }
    }) { Form { MAISSubjectRows(school, unmatched.mapTo(HashSet()) { it.externalID }, own, choices) { choices = it } } }
    ConnectionProblemAlert(problemKey, system) { problemKey = null }
}

/** Found in your timetable / not found: each school subject once, with a menu to pick one of the student's subjects, Add as New or Skip. */
@Composable
internal fun MAISSubjectRows(
    school: List<SchoolSubject>, unmatched: Set<String>, own: List<Subject>, choices: Map<String, MAISSubjectChoice>, onChange: (Map<String, MAISSubjectChoice>) -> Unit,
) {
    val (found, rest) = school.partition { it.externalID !in unmatched && it.externalID in choices }
    val new = l10n("mais.subjects.new")
    val skip = l10n("mais.subjects.skip")
    val options = own.map { MAISSubjectChoice.Mine(it.id) } + MAISSubjectChoice.New + MAISSubjectChoice.Skip
    fun title(choice: MAISSubjectChoice) = when (choice) {
        is MAISSubjectChoice.Mine -> own.first { it.id == choice.id }.name
        MAISSubjectChoice.New -> new
        MAISSubjectChoice.Skip -> skip
    }
    @Composable fun Row(subject: SchoolSubject) {
        val selection = MAISSubjectChoice.shown(choices[subject.externalID], own)
        val code = subject.shortName ?: subject.externalID.takeIf { it.startsWith("code:") }?.drop(5)
        LabeledContent({
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(subject.name)
                if (code != null) Text(code, font = Font.footnote, color = Color.secondary)
            }
        }) {
            PickerMenu(options, selection, { onChange(choices + (subject.externalID to it)) }, Modifier.semantics { contentDescription = "${subject.name}, ${title(selection)}" }) { title(it) }
        }
    }
    if (found.isNotEmpty()) Section(l10n("mais.subjects.found"), l10n("mais.subjects.found.footer")) { for (subject in found) Row(subject) }
    if (rest.isNotEmpty()) Section(l10n("mais.subjects.question")) { for (subject in rest) Row(subject) }
}

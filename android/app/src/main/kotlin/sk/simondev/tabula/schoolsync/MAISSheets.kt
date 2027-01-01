package sk.simondev.tabula.schoolsync

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import sk.simondev.tabula.BuildConfig
import sk.simondev.tabula.core.entitlements.Limit
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.mais.MAISStep
import sk.simondev.tabula.core.mais.MAISUniversity
import sk.simondev.tabula.core.schoolsync.SchoolSyncPlanner
import sk.simondev.tabula.core.support.LocalizedText
import sk.simondev.tabula.core.support.WebAddress
import sk.simondev.tabula.core.support.parts
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.editors.TimetableManagement
import sk.simondev.tabula.logic.schoolsync.EduPageWire
import sk.simondev.tabula.logic.schoolsync.MAISConnection
import sk.simondev.tabula.logic.schoolsync.MAISFixtureWire
import sk.simondev.tabula.logic.schoolsync.MAISSubjectChoice
import sk.simondev.tabula.logic.schoolsync.MAISTimetableConnecting
import sk.simondev.tabula.logic.schoolsync.schoolSyncReplaceImpact
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.schoolsync.MAISStudentModel.Page
import sk.simondev.tabula.sharing.AddOrReplaceBar
import sk.simondev.tabula.sharing.ReplaceTimetableAlert

// The two MAIS connect sheets (SCHOOL_SYNC_MAIS §4). A: the portal's pickers as the portal asks them (faculty, term, programme, year, groups) → groups in the
// file → preview → Add as New or Replace. B: the university's own sign-in page → "Is this you?" → where it goes and what → every subject and where its grades
// go → preview → Add. One page per step; Back goes to an earlier page and works from there.

/** First page: Cancel at the left; pushed pages: Back there, Cancel at the right. */
internal class SheetBar(isRoot: Boolean, isEnabled: Boolean, cancel: () -> Unit) {
    private val button: @Composable () -> Unit = { ToolbarButton(null, l10n("editor.common.cancel"), cancel, enabled = isEnabled) }
    val leading = button.takeIf { isRoot }
    val trailing = button.takeIf { !isRoot }
}

// A: timetable

/** [wire] and [script] (debug routes): another made-up answer, and the taps that bring the sheet to a screenshot's state. */
@Composable
fun MAISTimetableSheet(university: MAISUniversity, wire: EduPageWire? = null, script: suspend MAISTimetableModel.() -> Unit = {}, onFinish: () -> Unit) {
    val app = appModel
    val sync = LocalServices.current.mais
    val scope = rememberCoroutineScope()
    val model = remember { MAISTimetableModel(sync, university, wire ?: sync.wire, app.today, scope) }
    val start = { model.run(null) { start() } }
    LaunchedEffect(model) {
        start().join()
        model.script()
    }
    DisposableEffect(model) { onDispose(model::cancel) }
    val cancel = {
        model.cancel()
        onFinish()
    }
    InteractiveDismissDisabled(model.isWorking || model.isConnecting) { if (!model.isConnecting) cancel() }
    @Composable fun Shown(page: MAISTimetableConnecting.Page, isRoot: Boolean) {
        val bar = SheetBar(isRoot, isEnabled = !model.isConnecting, cancel)
        when (page) {
            MAISTimetableConnecting.Page.Step(MAISStep.groups) -> PortalGroupsPage(model, page, bar)
            is MAISTimetableConnecting.Page.Step -> OptionsPage(model, page, page.step, bar)
            MAISTimetableConnecting.Page.FileGroups -> FileGroupsPage(model, page, bar)
            MAISTimetableConnecting.Page.Preview -> TimetablePreviewPage(model, bar, onFinish)
        }
    }
    NavigationStack(model.path, model::wentBack, { Shown(it, isRoot = false) }) {
        val root = model.root
        if (root != null) Shown(root, isRoot = true)
        else NavigationPage(university.name, leading = SheetBar(isRoot = true, isEnabled = true, cancel).leading) { Waiting(model.isWorking) { start() } }
    }
    ConnectionProblemAlert(model.problemKey, l10n("mais.name")) { model.problemKey = null }
}

/** Before the first answer: a spinner, or Try Again after an error (the alert said why). */
@Composable
private fun Waiting(isWorking: Boolean, retry: () -> Unit) = Box(Modifier.fillMaxSize(), Alignment.Center) {
    if (isWorking) ProgressView(size = ControlSize.Large) else Button(l10n("share.sheet.retry"), retry, style = ButtonStyle.Bordered)
}

/** One picker of the portal as a list; a search field when the list is long. */
@Composable
private fun OptionsPage(model: MAISTimetableModel, page: MAISTimetableConnecting.Page, step: MAISStep, bar: SheetBar) {
    val all = model.steps.options[step].orEmpty()
    var query by remember(all) { mutableStateOf("") }
    val words = ImportText.fold(query).parts(' ')
    val options = all.filter { option -> ImportText.fold(option.label).let { label -> words.all { it in label } } }
    val choice = model.steps.choice
    val chosen = when (step) {
        MAISStep.faculty -> choice.faculty
        MAISStep.term -> choice.term ?: model.steps.selected[MAISStep.term]?.firstOrNull()
        MAISStep.programme -> choice.programme
        MAISStep.year -> choice.year
        MAISStep.groups -> null
    }
    val prompt = l10n("calendarLink.guide.search")
    NavigationPage(l10n(step.l10nKey), leading = bar.leading, trailing = bar.trailing) {
        GroupedList {
            if (all.size > 12) section(key = "search", background = Color.Transparent) { SearchField(query, { query = it }, prompt) }
            rows(options, { it.value }) { option ->
                CheckRow(option.value == chosen, { model.run(page) { choose(step, listOf(option.value)) } }, enabled = !model.isWorking) { Text(option.label) }
            }
            if (options.isEmpty()) item("none") { NoSearchResults(query) }
        }
        if (model.isWorking) Box(Modifier.fillMaxSize(), Alignment.Center) { ProgressView(size = ControlSize.Large) }
    }
}

/** The portal's groups: none, one or several (none = the recommended study plan). */
@Composable
private fun PortalGroupsPage(model: MAISTimetableModel, page: MAISTimetableConnecting.Page, bar: SheetBar) {
    val options = model.steps.options[MAISStep.groups].orEmpty()
    var picked by remember(options) { mutableStateOf((model.steps.choice.groups ?: model.steps.selected[MAISStep.groups].orEmpty()).toSet()) }
    NavigationPage(l10n("mais.step.groups"), leading = bar.leading, trailing = bar.trailing, bottomBar = {
        MainAction(l10n("edupage.continue"), model.isWorking) { model.run(page) { choose(MAISStep.groups, options.map { it.value }.filter { it in picked }) } }
    }) {
        Form {
            Section(footer = l10n("mais.groups.footer")) {
                for (option in options) Toggle(option.label, option.value in picked, { isOn -> picked = if (isOn) picked + option.value else picked - option.value })
            }
        }
    }
}

/** Groups inside the exported file, by level: one or more per level. */
@Composable
private fun FileGroupsPage(model: MAISTimetableModel, page: MAISTimetableConnecting.Page, bar: SheetBar) {
    val chosen = model.steps.fileGroups
    NavigationPage(l10n("mais.step.groups"), leading = bar.leading, trailing = bar.trailing, bottomBar = {
        MainAction(l10n("edupage.continue"), isWorking = false, model.steps.hasFileGroups) { model.change(page) { confirmFileGroups() } }
    }) {
        Form {
            val levels = model.steps.levels?.run { listOf(studyGroups, subgroups).filter { it.isNotEmpty() } }.orEmpty()
            for ((index, level) in levels.withIndex()) Section(footer = l10n("mais.fileGroups.footer").takeIf { index == levels.lastIndex }) {
                for (group in level) Toggle(group, group in chosen, { isOn -> model.choose(if (isOn) chosen + group else chosen - group) })
            }
        }
    }
}

@Composable
private fun TimetablePreviewPage(model: MAISTimetableModel, bar: SheetBar, onFinish: () -> Unit) {
    val app = appModel
    val renderer = app.renderer
    val database = app.database
    val result = model.preview
    val snapshot = result?.snapshot
    val own = snapshot?.let { SchoolSyncPlanner.timetableID(it.source, it.scope) }
    // Replacing the connection's own timetable is a plain refresh: Add does that.
    val target = app.activeTimetable?.takeIf { snapshot != null && it.id != own }
    val canAdd = database != null &&
        (database.timetables.any { !it.isDeleted && it.id == own } || TimetableManagement.canAdd(database, app.entitlements.limit(Limit.maxTimetables)))
    val student = LocalServices.current.mais.connection.collectAsStateWithLifecycle().value.student
    var isRead by remember { mutableStateOf(false) }
    var confirmingReplace by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        model.loadPreview(app.database)
        isRead = true
    }
    NavigationPage(l10n("edupage.preview.title"), leading = bar.leading, trailing = bar.trailing, bottomBar = {
        AddOrReplaceBar(target, canAdd || snapshot == null, isReady = snapshot != null && !app.isReadOnly && !model.isConnecting, { model.connect(null, onFinish) }) { confirmingReplace = true }
    }) {
        Form {
            if (snapshot != null) {
                Section {
                    Text(snapshot.name, Modifier.semantics { heading() }, Font.title2.semibold())
                    LabeledContent(l10n("calendarLink.connect.from"), model.steps.university.name)
                    CountRow("share.preview.lessons", snapshot.timetable?.lessons?.size, AppSymbol.time)
                    CountRow("share.preview.exams", snapshot.exams?.items?.size, AppSymbol.exam)
                }
                NoticeSection(result.texts)
                if (snapshot.subjects.isNotEmpty()) Section(header = renderer.format("share.preview.subjects", snapshot.subjects.size)) { for (subject in snapshot.subjects) Text(subject.name) }
            } else if (isRead) Section { Text(l10n("mais.error.emptyTimetable")) }   // the export could not be read with these groups
        }
    }
    val impact = if (confirmingReplace && target != null && snapshot != null && database != null) schoolSyncReplaceImpact(snapshot, target.id, database) else null
    ReplaceTimetableAlert(
        target?.name.orEmpty(), confirmingReplace, { confirmingReplace = false }, impact?.absences ?: 0, impact?.grades ?: 0,
        // The grades from MAIS go into that timetable.
        more = if (target != null && student?.into == target.id) l10n("mais.replace.grades") else null,
    ) { model.connect(target?.id, onFinish) }
}

@Composable
internal fun CountRow(key: String, count: Int?, symbol: AppSymbol) { if (count != null && count > 0) Label(appModel.renderer.format(key, count), symbol) }

@Composable
private fun NoticeSection(texts: List<LocalizedText>) {
    val renderer = appModel.renderer
    if (texts.isNotEmpty()) Section { for (text in texts) Label(renderer.string(text), AppSymbol.info) }
}

// B: grades and exam dates

@Composable
fun MAISStudentSheet(university: MAISUniversity, again: Boolean, wire: EduPageWire? = null, script: suspend MAISStudentModel.() -> Unit = {}, onFinish: () -> Unit) {
    val app = appModel
    val sync = LocalServices.current.mais
    val scope = rememberCoroutineScope()
    val model = remember {
        // The MAIS timetable when it is connected at the same university, else the active one.
        val school = sync.connection.value.timetable?.takeIf { part -> part.university == university && app.database?.timetables?.any { it.id == part.timetableID && !it.isDeleted } == true }
        MAISStudentModel(sync, university, wire ?: sync.wire, app.today, again, school?.timetableID ?: app.activeTimetable?.id, scope)
    }
    LaunchedEffect(model) { model.script() }
    DisposableEffect(model) { onDispose(model::cancel) }
    HiddenFromScreenshots()   // every page: the sign-in, the name, the grades
    val cancel = {
        model.cancel()
        onFinish()
    }
    InteractiveDismissDisabled(model.isWorking || model.isConnecting) { if (!model.isConnecting) cancel() }
    NavigationStack(model.path, model::wentBack, { page ->
        val bar = SheetBar(isRoot = false, isEnabled = !model.isConnecting, cancel)
        when (page) {
            Page.confirm -> ConfirmPage(model, bar)
            Page.target -> TargetPage(model, bar)
            Page.subjects -> SubjectsPage(model, bar)
            Page.preview -> StudentPreviewPage(model, bar, onFinish)
        }
    }) { SignInPage(model, SheetBar(isRoot = true, isEnabled = true, cancel), onFinish) }
    ConnectionProblemAlert(model.problemKey, l10n("mais.name")) {
        model.problemKey = null
        if (model.isDone) onFinish()
    }
}

/** The university's sign-in page with its address always visible. Seed runs show a made-up page instead (no network). */
@Composable
private fun SignInPage(model: MAISStudentModel, bar: SheetBar, onFinish: () -> Unit) = SignInFrame(bar, model.address ?: model.university.signInPage.orEmpty(), model.isWorking) {
    if (BuildConfig.DEBUG && appModel.environment.seed != null) MadeUpSignIn(model, onFinish)
    else if (model.hasFailed) Button(l10n("share.sheet.retry"), model::signInAgain, style = ButtonStyle.Bordered)
    // Gone once the session is proved, with everything it left (S7).
    else if (model.steps.owner == null) key(model.webView) {
        UniversitySignInPage(
            SignInSite.of(model.university), SignInPageEvents({ model.address = it }, model::refused, { model.offer(it, onFinish) }, model::pageFailed, model::signInAgain),
        )
    }
}

/** The frame of every sign-in page: our address line, what Tabula does not see, the page, a spinner over it while the session is checked. */
@Composable
internal fun SignInFrame(bar: SheetBar, address: String, isWorking: Boolean, page: @Composable () -> Unit) = NavigationPage(l10n("mais.signIn.title"), leading = bar.leading) {
    val safe = LocalSafeArea.current
    Column(Modifier.fillMaxSize().padding(start = safe.start, top = safe.top, end = safe.end, bottom = safe.bottom)) {
        Row(
            Modifier.fillMaxWidth().background(Color.bar).padding(horizontal = 16.dp, vertical = 8.dp).semantics(mergeDescendants = true) {},
            Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
        ) {
            Icon("lock.fill", font = Font.subheadline, color = Color.secondary)
            Text(WebAddress.host(address).orEmpty(), Modifier.weight(1f, fill = false), Font.subheadline)
        }
        Text(l10n("mais.signIn.footer"), Modifier.padding(horizontal = 16.dp, vertical = 6.dp), Font.footnote, Color.pencil)
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            CompositionLocalProvider(LocalSafeArea provides SafeArea(0.dp, 0.dp, 0.dp, 0.dp), content = page)
            if (isWorking) Box(Modifier.fillMaxSize().background(Surface.page.copy(alpha = .6f)), Alignment.Center) { ProgressView(size = ControlSize.Large) }
        }
    }
}

/** Debug builds' seed runs: the real frame around a made-up page, no web view, no network. */
@Composable
private fun MadeUpSignIn(model: MAISStudentModel, onFinish: () -> Unit) = Form {
    Section { LabeledContent(l10n("edupage.signIn.name"), MAISFixtureWire.owner) }
    Section { ButtonRow(l10n("edupage.signIn.button"), { model.offer(listOf(MAISFixtureWire.cookie), onFinish) }, enabled = !model.isWorking) }
}

/** "Is this you?": the name MAIS shows, before anything is read. */
@Composable
private fun ConfirmPage(model: MAISStudentModel, bar: SheetBar) =
    NavigationPage(l10n("mais.confirm.title"), trailing = bar.trailing, hidesBack = true, bottomBar = { MainAction(l10n("mais.confirm.yes"), isWorking = false) { model.open(Page.target) } }) {
        Form {
            Section(l10n("mais.confirm.question")) {
                Text(model.steps.owner.orEmpty(), Modifier.semantics { heading() }, Font.title2.semibold())
                ButtonRow(l10n("mais.confirm.no"), model::signInAgain)
            }
            Section(footer = l10n(if (model.staySignedIn) "mais.stay.footer" else "mais.stay.off.footer")) {
                Toggle(l10n("edupage.signIn.stay"), model.staySignedIn, { model.staySignedIn = it })
            }
        }
    }

/** Where the grades go (chosen once) and what is read. */
@Composable
private fun TargetPage(model: MAISStudentModel, bar: SheetBar) {
    val app = appModel
    val timetables = app.database?.timetables.orEmpty().filter { !it.isDeleted }.sortedBy { it.sortIndex }
    NavigationPage(l10n("mais.target.title"), trailing = bar.trailing, bottomBar = {
        MainAction(l10n("edupage.continue"), model.isWorking, model.into != null && model.parts.isNotEmpty()) { model.readAndPlan(app.database) }
    }) {
        Form {
            Section(footer = l10n("mais.target.footer")) {
                MenuPicker(l10n("mais.student.into"), timetables.map { it.id }, model.into, { model.into = it }) { id -> timetables.firstOrNull { it.id == id }?.name.orEmpty() }
            }
            Section(l10n("edupage.settings.synced"), l10n("mais.readOnly")) {
                for (part in MAISConnection.Part.entries) Toggle(l10n(part.l10nKey), part in model.parts, { model.parts = if (it) model.parts + part else model.parts - part })
            }
        }
    }
}

@Composable
private fun SubjectsPage(model: MAISStudentModel, bar: SheetBar) =
    NavigationPage(l10n("mais.subjects.title"), trailing = bar.trailing, bottomBar = { MainAction(l10n("edupage.continue"), isWorking = false) { model.open(Page.preview) } }) {
        val read = model.read?.snapshot
        val into = model.into
        if (read != null && into != null) {
            val own = MAISSubjectChoice.ownSubjects(appModel.database, into, read.subjects, read.scope)
            Form { MAISSubjectRows(read.subjects, model.unmatched, own, model.choices) { model.choices = it } }
        }
    }

@Composable
private fun StudentPreviewPage(model: MAISStudentModel, bar: SheetBar, onFinish: () -> Unit) {
    val app = appModel
    val snapshot = model.snapshot
    NavigationPage(l10n("edupage.preview.title"), trailing = bar.trailing, bottomBar = {
        MainAction(l10n("mais.preview.add"), model.isConnecting, snapshot != null && !app.isReadOnly) { model.connect(onFinish) }
    }) {
        if (snapshot != null) Form {
            Section(footer = l10n("mais.readOnly")) {
                Text(model.university.name, Modifier.semantics { heading() }, Font.title3.semibold())
                app.database?.timetables?.firstOrNull { it.id == model.into }?.let { LabeledContent(l10n("mais.student.into"), it.name) }
                CountRow("edupage.preview.grades", snapshot.grades?.items?.size, AppSymbol.grade)
                CountRow("mais.preview.exams", snapshot.exams?.items?.size, AppSymbol.exam)   // exam dates, as the switch says
                CountRow("mais.preview.newSubjects", snapshot.subjects.count { (model.choices[it.externalID] ?: MAISSubjectChoice.New) == MAISSubjectChoice.New }, AppSymbol.study)
            }
            NoticeSection(model.read?.texts.orEmpty())
        }
    }
}

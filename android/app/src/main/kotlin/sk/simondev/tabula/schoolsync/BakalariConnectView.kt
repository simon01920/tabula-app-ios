package sk.simondev.tabula.schoolsync

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.bakalari.BakalariError
import sk.simondev.tabula.core.entitlements.Limit
import sk.simondev.tabula.core.schoolsync.SchoolSyncPlanner
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.editors.TimetableManagement
import sk.simondev.tabula.logic.schoolsync.BakalariConnecting
import sk.simondev.tabula.logic.schoolsync.BakalariConnecting.Step
import sk.simondev.tabula.logic.schoolsync.BakalariWire
import sk.simondev.tabula.logic.schoolsync.schoolSyncReplaceImpact
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.sharing.AddOrReplaceBar
import sk.simondev.tabula.sharing.ReplaceTimetableAlert

// The Bakaláři connect sheet (SCHOOL_SYNC_BAKALARI §2–§4a): town → school (or its typed address) → class → groups → which week → preview → Add or Replace. A
// public timetable: no sign-in anywhere. A school that publishes nothing, needs sign-in, is empty or too large gets a page of its own that says so and offers
// the photo or calendar-file import. Shell and pieces are the EduPage sheet's.

/** [wire] and [script] (debug routes): another made-up answer, and the taps that bring the sheet to a screenshot's state. */
@Composable
fun BakalariConnectView(
    start: BakalariStart = BakalariStart.New, wire: BakalariWire? = null, script: suspend (BakalariConnectModel) -> Unit = {}, onFinish: (EduPageFinish) -> Unit,
) {
    val app = appModel
    val sync = LocalServices.current.bakalari
    val scope = rememberCoroutineScope()
    val model = remember { BakalariConnectModel(sync, wire ?: sync.wire, app.today, start, scope) }
    LaunchedEffect(model) {
        model.load().join()
        script(model)
    }
    DisposableEffect(model) { onDispose(model::cancel) }
    val cancel = {
        model.cancel()
        onFinish(EduPageFinish.cancelled)
    }
    // No swipe closes it while it works; Android's back is Cancel then.
    InteractiveDismissDisabled(model.isWorking || model.isConnecting, cancel)
    val focus = LocalFocusManager.current
    LaunchedEffect(model.top) { focus.clearFocus() }   // the keyboard belongs to the page before

    @Composable fun Page(step: Step, page: Step?) {
        val bar = SheetBar(isRoot = page == null, isEnabled = true, cancel)
        when (step) {
            Step.Town -> TownPage(model, page, bar)
            Step.School -> SchoolPage(model, page, bar)
            Step.Address -> AddressPage(model, page, bar)
            Step.ChooseClass -> ClassPage(model, page, bar)
            Step.ChooseGroups -> GroupsPage(model, page, bar)
            Step.ChooseWeek -> WeekPage(model, page, bar)
            Step.Preview -> PreviewPage(model, bar, onFinish)
            is Step.Problem -> ProblemPage(step.error, bar, onFinish)
        }
    }
    NavigationStack(model.path, model::wentBack, { Page(it, it) }) { Page(model.root, null) }
    ConnectionProblemAlert(model.problemKey, l10n("bakalari.name")) { model.problemKey = null }
}

// Town, school, address

/** A list with its search field on top; [found] rows by position, because a school's page may name two things alike. */
@Composable
private fun <T> SearchPage(
    title: String, bar: SheetBar, prompt: String, query: String, onQuery: (String) -> Unit, found: List<T>, header: String? = null, isWorking: Boolean, isLoaded: Boolean,
    retry: (() -> Unit)? = null, rest: ListScope.() -> Unit = {}, row: @Composable (T) -> Unit,
) = NavigationPage(title, leading = bar.leading, trailing = bar.trailing) {
    GroupedList {
        if (isLoaded) {
            section(key = "search", background = Color.Transparent) { SearchField(query, onQuery, prompt) }
            rows(found.withIndex().toList(), { it.index }, header = header) { row(it.value) }
            if (found.isEmpty() && query.isNotBlank()) item("none") { NoSearchResults(query) }
        } else item("state") {
            Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), Alignment.Center) {
                // The list did not arrive (the alert said why): Try Again.
                if (isWorking) ProgressView(size = ControlSize.Large) else if (retry != null) Button(l10n("share.sheet.retry"), retry, style = ButtonStyle.Bordered)
            }
        }
        rest()
    }
    if (isLoaded && isWorking) Box(Modifier.fillMaxSize(), Alignment.Center) { ProgressView(size = ControlSize.Large) }
}

@Composable
private fun TownPage(model: BakalariConnectModel, page: Step?, bar: SheetBar) {
    val renderer = appModel.renderer
    SearchPage(
        l10n("bakalari.name"), bar, l10n("bakalari.town.search"), model.steps.townSearch, { text -> model.edit { townSearch = text } }, remember(model.steps) { model.steps.shownTowns },
        l10n("bakalari.town.header"), model.isWorking, isLoaded = model.steps.towns.isNotEmpty(), retry = { model.load() },
        rest = {
            typeAddress(model, page)
            item("how") { HowItWorks("bakalari.howItWorks.where", "bakalari.howItWorks.privacy", "bakalari.notAffiliated") }
        },
    ) { town ->
        TapRow({ model.run(page) { chooseTown(town.name) } }, enabled = !model.isWorking) {
            LabeledContent({ Text(town.name) }) {
                Text(renderer.format("bakalari.town.schools", town.schoolCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()), color = Color.secondary)
            }
        }
    }
}

@Composable
private fun SchoolPage(model: BakalariConnectModel, page: Step?, bar: SheetBar) = SearchPage(
    model.steps.town.orEmpty(), bar, l10n("bakalari.school.search"), model.steps.schoolSearch, { text -> model.edit { schoolSearch = text } },
    remember(model.steps) { model.steps.shownSchools }, isWorking = model.isWorking, isLoaded = true, rest = { typeAddress(model, page) },
) { school -> TapRow({ model.run(page) { chooseSchool(school, model.today) } }, enabled = !model.isWorking) { Text(school.name) } }

private fun ListScope.typeAddress(model: BakalariConnectModel, page: Step?) = section(key = "address", footerContent = { Text(l10n("bakalari.school.typeAddress.footer")) }) {
    ButtonRow(l10n("bakalari.school.typeAddress"), { model.change(page) { startAddress() } }, icon = "link")
}

@Composable
private fun AddressPage(model: BakalariConnectModel, page: Step?, bar: SheetBar) {
    val focus = LocalFocusManager.current
    val field = remember { FocusRequester() }
    val address = model.steps.address
    fun next() {
        if (address.isBlank() || model.isWorking) return
        focus.clearFocus()
        model.run(page) { openAddress(model.today) }
    }
    LaunchedEffect(Unit) { if (address.isEmpty()) field.requestFocus() }
    NavigationPage(l10n("bakalari.school.typeAddress"), leading = bar.leading, trailing = bar.trailing, bottomBar = {
        MainAction(l10n("edupage.continue"), model.isWorking, address.isNotBlank(), ::next)
    }) {
        Form {
            Section(l10n("bakalari.address.field"), l10n("bakalari.address.footer")) {
                TextField(
                    address, { text -> model.edit { this.address = text } }, l10n("bakalari.address.field"), Modifier.fillMaxWidth(), l10n("bakalari.address.prompt"), focus = field,
                    keyboard = plainKeyboard(KeyboardType.Uri, ImeAction.Go), onSubmit = ::next,
                )
            }
        }
    }
}

// Class, groups, week

@Composable
private fun ClassPage(model: BakalariConnectModel, page: Step?, bar: SheetBar) = SearchPage(
    model.steps.schoolName.orEmpty(), bar, l10n("edupage.class.search"), model.steps.classSearch, { text -> model.edit { classSearch = text } },
    remember(model.steps) { model.steps.shownClasses }, isWorking = model.isWorking, isLoaded = model.steps.classes.isNotEmpty(), retry = { model.load() },
) { schoolClass -> TapRow({ model.run(page) { chooseClass(schoolClass.id, model.today) } }, enabled = !model.isWorking) { Text(schoolClass.name) } }

@Composable
private fun GroupsPage(model: BakalariConnectModel, page: Step?, bar: SheetBar) {
    val formatter = appModel.formatter
    val none = l10n("edupage.groups.none")
    NavigationPage(model.steps.selection?.className.orEmpty(), leading = bar.leading, trailing = bar.trailing, bottomBar = {
        MainAction(l10n("edupage.continue"), model.isWorking) { model.change(page) { confirmGroups() } }
    }) {
        Form {
            model.steps.timetable?.divisions.orEmpty().forEachIndexed { index, division ->
                // What the split is about: its subjects; a split without them gets its number.
                Section(if (division.subjects.isEmpty()) l10n("edupage.groups.division", index + 1) else formatter.list(division.subjects)) {
                    InlinePicker(listOf(null) + division.groups, model.steps.group(division), { name -> model.edit { setGroup(name, division) } }) { it ?: none }
                }
            }
            Section(footer = l10n("edupage.groups.footer")) {}
        }
    }
}

@Composable
private fun WeekPage(model: BakalariConnectModel, page: Step?, bar: SheetBar) {
    var week by remember { mutableIntStateOf(1) }
    val names = model.steps.weekNames
    NavigationPage(l10n("edupage.week.title"), leading = bar.leading, trailing = bar.trailing, bottomBar = {
        MainAction(l10n("edupage.continue"), isWorking = false) { model.change(page) { chooseWeek(week, model.today) } }
    }) {
        Form {
            Section(l10n("edupage.week.question"), l10n("edupage.week.footer")) { InlinePicker(names.indices.map { it + 1 }, week, { week = it }) { names[it - 1] } }
        }
    }
}

// Preview

@Composable
private fun PreviewPage(model: BakalariConnectModel, bar: SheetBar, onFinish: (EduPageFinish) -> Unit) {
    val app = appModel
    val database = app.database
    val preview = model.preview
    val snapshot = preview?.snapshot
    val own = snapshot?.let { SchoolSyncPlanner.timetableID(it.source, it.scope) }
    // Replacing the connection's own timetable is a plain refresh: Add does that.
    val target = app.activeTimetable?.takeIf { snapshot != null && it.id != own }
    val canAdd = database != null &&
        (database.timetables.any { !it.isDeleted && it.id == own } || TimetableManagement.canAdd(database, app.entitlements.limit(Limit.maxTimetables)))
    var confirmingReplace by remember { mutableStateOf(false) }
    val onConnected = { onFinish(EduPageFinish.connected) }
    LaunchedEffect(Unit) { if (model.preview == null) model.makePreview() }

    NavigationPage(l10n("edupage.preview.title"), leading = bar.leading, trailing = bar.trailing, bottomBar = {
        AddOrReplaceBar(target, canAdd || snapshot == null, isReady = snapshot != null && !app.isReadOnly && !model.isConnecting, { model.connect(null, onConnected) }) {
            confirmingReplace = true
        }
    }) {
        Form { if (preview != null) Summary(model, preview) }
        // The preview could not be made (the alert said why): Try Again here.
        if (preview == null) Box(Modifier.fillMaxSize(), Alignment.Center) { Button(l10n("share.sheet.retry"), model::makePreview, style = ButtonStyle.Bordered) }
    }
    val impact = if (confirmingReplace && target != null && snapshot != null && database != null) schoolSyncReplaceImpact(snapshot, target.id, database) else null
    ReplaceTimetableAlert(target?.name.orEmpty(), confirmingReplace, { confirmingReplace = false }, impact?.absences ?: 0, impact?.grades ?: 0) {
        model.connect(target?.id, onConnected)
    }
}

@Composable
private fun Summary(model: BakalariConnectModel, preview: BakalariConnecting.Preview) {
    val app = appModel
    val renderer = app.renderer
    val snapshot = preview.snapshot
    Section(footer = l10n("bakalari.preview.footer")) {
        Text(snapshot.name, Modifier.semantics { heading() }, Font.title2.semibold())
        model.steps.schoolName?.let { LabeledContent(l10n("calendarLink.connect.from"), it) }
        val groups = model.steps.selection?.groups.orEmpty().values.sorted()
        if (groups.isNotEmpty()) LabeledContent(l10n("edupage.groups.title"), app.formatter.list(groups))
        CountRow("share.preview.lessons", snapshot.timetable?.lessons?.size, AppSymbol.time)
        CountRow("edupage.preview.changes", snapshot.changes?.items?.size, AppSymbol.changed)
    }
    if (preview.lessonsPerDay.isNotEmpty()) Section(header = l10n("bakalari.preview.week")) {
        for ((day, count) in preview.lessonsPerDay) LabeledContent(app.formatter.weekdayName(day), renderer.format("share.preview.lessons", count))
    }
    if (preview.leftOut.total > 0) Section(header = l10n("share.preview.attention")) { Label(renderer.format("bakalari.preview.leftOut", preview.leftOut.total), AppSymbol.info) }
    if (snapshot.subjects.isNotEmpty()) Section(header = renderer.format("share.preview.subjects", snapshot.subjects.size), footer = l10n("bakalari.notAffiliated")) {
        for (subject in snapshot.subjects) Text(subject.name)
    }
}

// Not this way

/** Not published, sign-in needed, empty or too large: why, and what the user can do instead. */
@Composable
private fun ProblemPage(error: BakalariError, bar: SheetBar, onFinish: (EduPageFinish) -> Unit) = NavigationPage(l10n("bakalari.name"), leading = bar.leading, trailing = bar.trailing) {
    Form {
        Section {
            Column(Modifier.padding(vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
                Text(l10n(BakalariConnecting.problemTitleKey(error)), Modifier.semantics { heading() }, Font.title3.semibold())
                Text(l10n(error.l10nKey), color = Color.secondary)
            }
        }
        Section(footer = l10n("bakalari.notAffiliated")) {
            ButtonRow(l10n("bakalari.importInstead"), { onFinish(EduPageFinish.photoInstead) }, icon = "doc.viewfinder")
        }
    }
}

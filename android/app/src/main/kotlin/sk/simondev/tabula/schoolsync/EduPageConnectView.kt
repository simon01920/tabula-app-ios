package sk.simondev.tabula.schoolsync

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.edupage.EduPageSignIn
import sk.simondev.tabula.core.entitlements.Limit
import sk.simondev.tabula.core.schoolsync.SchoolSyncPlanner
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.editors.TimetableManagement
import sk.simondev.tabula.logic.schoolsync.EduPageConnecting
import sk.simondev.tabula.logic.schoolsync.EduPageConnection
import sk.simondev.tabula.logic.schoolsync.EduPageFlow
import sk.simondev.tabula.logic.schoolsync.EduPageFlow.Part
import sk.simondev.tabula.logic.schoolsync.EduPageFlow.Step
import sk.simondev.tabula.logic.schoolsync.EduPageWire
import sk.simondev.tabula.logic.schoolsync.schoolSyncReplaceImpact
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.sharing.AddOrReplaceBar
import sk.simondev.tabula.sharing.ReplaceTimetableAlert

// The EduPage connect sheet (SCHOOL_SYNC §3, §4, §6): school → published: class → groups → week → preview → Add or Replace; private / nothing published:
// why, Sign In or a photo instead; sign-in: name and password → second factor → account → what to get. One page per `EduPageFlow.Step`.
// Owner's rule: a published timetable needs no sign-in; grades and homework are an opt-in sign-in, marked Beta.

/** How the sheet ends. */
enum class EduPageFinish { connected, cancelled, photoInstead }

/** [wire] and [script] (debug routes): the made-up school, and the taps that bring the sheet to a screenshot's state. */
@Composable
fun EduPageConnectView(
    start: EduPageStart = EduPageStart.New, wire: EduPageWire? = null, script: suspend (EduPageConnectModel) -> Unit = {}, onFinish: (EduPageFinish) -> Unit,
) {
    val app = appModel
    val sync = LocalServices.current.edupage
    val scope = rememberCoroutineScope()
    val model = remember { EduPageConnectModel(sync, wire ?: sync.wire, app.today, start, scope) }
    LaunchedEffect(model) {
        if (start is EduPageStart.ChangeClass || start is EduPageStart.Groups) model.run(null) { readTimetable(model.today) }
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
    if (model.top.let { it == Step.SignIn || it is Step.SecondFactor }) HiddenFromScreenshots()

    val button: @Composable () -> Unit = { ToolbarButton(null, l10n("editor.common.cancel"), cancel) }
    @Composable fun Page(step: Step, page: Step?) {
        // First page: Cancel at the left; pushed pages: Back there, Cancel at the right.
        val bar = Bar(if (page == null) button else null, if (page == null) null else button)
        when (step) {
            Step.School -> SchoolPage(model, page, bar, onFinish)
            Step.SignInRequired -> ClosedPage(model, page, bar, isPrivate = true, onFinish)
            Step.NothingPublished -> ClosedPage(model, page, bar, isPrivate = false, onFinish)
            Step.ChooseClass -> ClassPage(model, page, bar)
            Step.ChooseGroups -> GroupsPage(model, page, bar)
            Step.ChooseWeek -> WeekPage(model, page, bar)
            Step.Preview -> PreviewPage(model, page, bar, onFinish)
            Step.SignIn -> SignInPage(model, page, bar)
            is Step.SecondFactor -> SecondFactorPage(model, page, bar, step.factor)
            Step.ChooseAccount -> AccountPage(model, page, bar)
            Step.ChooseParts -> PartsPage(model, page, bar)
        }
    }
    NavigationStack(model.path, model::wentBack, { Page(it, it) }) { Page(model.root, null) }
    ConnectionProblemAlert(model.problemKey, l10n("import.error.title")) { model.problemKey = null }
}

/** S21: no screenshot, no screen recording and an empty card in the list of recent apps. Seed runs are made for screenshots. */
@Composable
internal fun HiddenFromScreenshots() {
    if (appModel.environment.seed != null) return
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

private class Bar(val leading: (@Composable () -> Unit)?, val trailing: (@Composable () -> Unit)?)

// School

@Composable
private fun SchoolPage(model: EduPageConnectModel, page: Step?, bar: Bar, onFinish: (EduPageFinish) -> Unit) {
    val focus = LocalFocusManager.current
    val field = remember { FocusRequester() }
    var isExplained by remember { mutableStateOf(false) }
    // The result for the address as it is typed: Continue takes the one school, waits for a choice among several, and never repeats the same search.
    val found = model.steps.found
    fun next() {
        focus.clearFocus()
        if (found == null) model.openSchool(page) else found.schools.singleOrNull()?.let { model.choose(it, page) }
    }
    LaunchedEffect(found) { if (found != null) focus.clearFocus() }
    LaunchedEffect(Unit) { if (model.flow.schoolInput.isEmpty()) field.requestFocus() }

    // No country picker: every EduPage school, in Slovakia and in Czechia, is `<school>.edupage.org`. "How It Works" names the countries.
    NavigationPage(l10n("edupage.name"), leading = bar.leading, trailing = bar.trailing, bottomBar = {
        MainAction(l10n("edupage.continue"), model.isWorking, model.flow.schoolInput.isNotBlank() && (found == null || found.schools.size == 1), ::next)
    }) {
        Form {
            Section(l10n("edupage.school.field"), l10n("edupage.school.footer")) { SchoolField(model, field, ImeAction.Go, ::next) }
            FoundSchools(model, page, onFinish)   // right under the field
            Section(footer = l10n("edupage.school.signIn.footer")) {
                ButtonRow(l10n("edupage.school.signIn"), { model.change(page) { it.startSignIn() } }, icon = "person.badge.key")
            }
            Section {
                DisclosureGroup(isExplained, { isExplained = it }, { Label(l10n("edupage.school.howItWorks"), AppSymbol.info) }) {
                    for (key in listOf("edupage.school.where", "edupage.school.privacy", "edupage.school.otherCountries", "edupage.notAffiliated"))
                        Text(l10n(key), font = Font.footnote, color = Color.pencil)
                }
            }
        }
    }
}

@Composable
private fun SchoolField(model: EduPageConnectModel, focus: FocusRequester, action: ImeAction, onSubmit: (() -> Unit)?) = TextField(
    model.flow.schoolInput, model::typeSchool, l10n("edupage.school.field"), Modifier.fillMaxWidth(), l10n("edupage.school.prompt"), focus = focus,
    keyboard = plainKeyboard(KeyboardType.Uri, action), onSubmit = onSubmit,
)

/** No capitals, corrections or suggestions. */
internal fun plainKeyboard(type: KeyboardType, action: ImeAction) = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, type, action)

/**
 * What the lookup from a school's website found: one or several EduPage names to confirm with a tap, or none (ask the school, or a photo). Nothing goes to
 * a found school before the tap.
 */
@Composable
private fun FoundSchools(model: EduPageConnectModel, page: Step?, onFinish: ((EduPageFinish) -> Unit)?) {
    val found = model.steps.found ?: return
    /** TalkBack reads the whole result when it appears. */
    @Composable fun Header(title: String, rest: List<String>) = Text(title, Modifier.semantics {
        liveRegion = LiveRegionMode.Polite
        contentDescription = (listOf(title) + rest).joinToString(", ")
    })
    if (found.schools.isEmpty()) Section(headerContent = { Header(l10n("edupage.lookup.none.header"), listOf(l10n("edupage.lookup.none"))) }) {
        Text(l10n("edupage.lookup.none"))
        if (onFinish != null) PhotoInstead(onFinish)
    } else Section(headerContent = { Header(l10n("edupage.lookup.found.header"), found.schools.map { it.host }) }, footer = l10n("edupage.lookup.found.footer")) {
        for (school in found.schools) TapRow({ model.choose(school, page) }, enabled = !model.isWorking) {
            Label({ Icon("graduationcap", color = Color.ink) }) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(school.host, color = Color.ink)
                    if (!found.isConfirmed) Text(l10n("edupage.lookup.found.unconfirmed"), font = Font.footnote, color = Color.secondary)
                }
            }
        }
    }
}

@Composable
private fun PhotoInstead(onFinish: (EduPageFinish) -> Unit) =
    ButtonRow(l10n("edupage.photoInstead"), { onFinish(EduPageFinish.photoInstead) }, icon = "doc.viewfinder")

// Private or nothing published

@Composable
private fun ClosedPage(model: EduPageConnectModel, page: Step?, bar: Bar, isPrivate: Boolean, onFinish: (EduPageFinish) -> Unit) {
    val isSignedIn = model.steps.isSignedIn
    val offersSignIn = isPrivate && !isSignedIn
    val signIn = @Composable {
        TapRow({ model.change(page) { it.startSignIn() } }) { Label({ Icon("person.badge.key", color = Color.ink) }) { BetaLabel(l10n("edupage.signIn.button"), Color.ink) } }
    }
    NavigationPage(model.flow.school?.host ?: l10n("edupage.name"), leading = bar.leading, trailing = bar.trailing) {
        Form {
            Section {
                Column(Modifier.padding(vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
                    // Signed in and still private: this account does not get the timetable; no Sign In again (no loop).
                    val (title, message) = when {
                        isPrivate && isSignedIn -> "edupage.accountNoTimetable.title" to EduPageConnection.Problem.accountNoTimetable.l10nKey
                        isPrivate -> "edupage.private.title" to "edupage.private.message"
                        else -> "edupage.nothing.title" to "edupage.nothing.message"
                    }
                    Text(l10n(title), Modifier.semantics { heading() }, Font.title3.semibold())
                    Text(l10n(message), color = Color.secondary)
                }
            }
            Section(footer = if (offersSignIn) l10n("edupage.signIn.beta.footer") else null) {
                if (offersSignIn) signIn()
                PhotoInstead(onFinish)
                if (!isPrivate && !isSignedIn) signIn()
            }
        }
    }
}

// Class, groups, week

@Composable
private fun ClassPage(model: EduPageConnectModel, page: Step?, bar: Bar) {
    val prompt = l10n("edupage.class.search")
    val query = model.flow.classSearch
    val classes = model.flow.classes
    NavigationPage(l10n("edupage.class.title"), leading = bar.leading, trailing = bar.trailing) {
        GroupedList {
            section(key = "search", background = Color.Transparent) { SearchField(query, { text -> model.editFlow { it.withClassSearch(text) } }, prompt) }
            rows(classes, { it.id }) { schoolClass -> TapRow({ model.change(page) { it.chooseClass(schoolClass.id) } }) { Text(schoolClass.name) } }
            if (classes.isEmpty()) item("none") { NoSearchResults(query) }
        }
    }
}

@Composable
private fun GroupsPage(model: EduPageConnectModel, page: Step?, bar: Bar) {
    val formatter = appModel.formatter
    val flow = model.flow
    NavigationPage(flow.selection?.className.orEmpty(), leading = bar.leading, trailing = bar.trailing, bottomBar = {
        MainAction(l10n("edupage.continue"), model.isWorking) { model.run(page) { confirmGroups(model.today) } }
    }) {
        Form {
            val none = l10n("edupage.groups.none")
            flow.divisions.forEachIndexed { index, division ->
                // What the split is about: its subjects; a split without lessons yet gets its number.
                val subjects = flow.subjects(division)
                Section(if (subjects.isEmpty()) l10n("edupage.groups.division", index + 1) else formatter.list(subjects)) {
                    InlinePicker(listOf(null) + division.groups.map { it.id }, flow.group(division), { id -> model.editFlow { it.setGroup(id, division) } }) { id ->
                        division.groups.firstOrNull { it.id == id }?.name ?: none
                    }
                }
            }
            val terms = flow.base?.terms.orEmpty()
            if (terms.size > 1) Section {
                MenuPicker(
                    l10n("edupage.groups.term"), terms.indices.toList(), flow.selection?.term ?: flow.base?.defaultTerm(model.today) ?: 0,
                    { term -> model.editFlow { it.setTerm(term) } },
                ) { terms[it].name }
            }
            Section(footer = l10n("edupage.groups.footer")) {}
        }
    }
}

@Composable
private fun WeekPage(model: EduPageConnectModel, page: Step?, bar: Bar) {
    var week by remember { mutableIntStateOf(1) }
    val names = model.flow.weekNames
    NavigationPage(l10n("edupage.week.title"), leading = bar.leading, trailing = bar.trailing, bottomBar = {
        MainAction(l10n("edupage.continue"), isWorking = false) { model.change(page) { it.chooseWeek(week, model.today) } }
    }) {
        Form {
            Section(l10n("edupage.week.question"), l10n("edupage.week.footer")) { InlinePicker(names.indices.map { it + 1 }, week, { week = it }) { names[it - 1] } }
        }
    }
}

// Preview

@Composable
private fun PreviewPage(model: EduPageConnectModel, page: Step?, bar: Bar, onFinish: (EduPageFinish) -> Unit) {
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
    LaunchedEffect(Unit) { if (model.preview == null) model.loadPreview(page) }

    NavigationPage(l10n("edupage.preview.title"), leading = bar.leading, trailing = bar.trailing, bottomBar = {
        AddOrReplaceBar(target, canAdd || snapshot == null, isReady = snapshot != null && !app.isReadOnly && !model.isConnecting, { model.connect(null, onConnected) }) {
            confirmingReplace = true
        }
    }) {
        Form {
            if (preview != null) Summary(model, preview)
            if (!model.steps.isSignedIn) Section(footer = l10n("edupage.preview.signIn.footer")) {
                TapRow({ model.change(page) { it.startSignIn() } }) {
                    Label({ Icon("person.badge.key", color = Color.ink) }) { BetaLabel(l10n("edupage.preview.signIn"), Color.ink) }
                }
            }
        }
        if (preview == null) Box(Modifier.fillMaxSize(), Alignment.Center) {
            // The read failed (the alert said why): Try Again here.
            if (model.isWorking) ProgressView(size = ControlSize.Large) else Button(l10n("share.sheet.retry"), { model.loadPreview(page) }, style = ButtonStyle.Bordered)
        }
    }
    val impact = if (confirmingReplace && target != null && snapshot != null && database != null) schoolSyncReplaceImpact(snapshot, target.id, database) else null
    ReplaceTimetableAlert(target?.name.orEmpty(), confirmingReplace, { confirmingReplace = false }, impact?.absences ?: 0, impact?.grades ?: 0) {
        model.connect(target?.id, onConnected)
    }
}

@Composable
private fun Summary(model: EduPageConnectModel, preview: EduPageConnecting.Preview) {
    val renderer = appModel.renderer
    val snapshot = preview.snapshot
    Section(footer = l10n("edupage.preview.footer")) {
        Text(snapshot.name, Modifier.semantics { heading() }, Font.title2.semibold())
        model.flow.school?.let { LabeledContent(l10n("calendarLink.connect.from"), it.host) }
        val groups = model.flow.selection?.groups.orEmpty().values.sorted()
        if (groups.isNotEmpty()) LabeledContent(l10n("edupage.groups.title"), groups.joinToString(", "))
        for ((key, count, symbol) in listOf(
            Triple("share.preview.lessons", snapshot.timetable?.lessons?.size, AppSymbol.time), Triple("edupage.preview.changes", snapshot.changes?.items?.size, AppSymbol.changed),
            Triple("edupage.preview.grades", snapshot.grades?.items?.size, AppSymbol.grade), Triple("share.preview.tasks", snapshot.tasks?.items?.size, AppSymbol.task),
            Triple("share.preview.exams", snapshot.exams?.items?.size, AppSymbol.exam),
        )) if (count != null && count > 0) Label(renderer.format(key, count), symbol)
    }
    val leftOut = preview.leftOut.run { unplaced + unsupportedWeeks + unreadableChanges } + preview.leftOutSignedIn
    if (leftOut > 0) Section(header = l10n("share.preview.attention")) { Label(renderer.format("edupage.preview.leftOut", leftOut), AppSymbol.info) }
    if (snapshot.subjects.isNotEmpty()) Section(header = renderer.format("share.preview.subjects", snapshot.subjects.size)) {
        for (subject in snapshot.subjects) Text(subject.name)
    }
}

// Sign-in

@Composable
private fun SignInPage(model: EduPageConnectModel, page: Step?, bar: Bar) {
    val focus = LocalFocusManager.current
    val school = remember { FocusRequester() }
    val name = remember { FocusRequester() }
    val password = remember { FocusRequester() }
    val isSchoolKnown = model.flow.school != null
    fun signIn() {
        focus.clearFocus()
        model.signIn(page)
    }
    LaunchedEffect(Unit) { (if (isSchoolKnown) name else school).requestFocus() }
    DisposableEffect(Unit) { onDispose { model.password = "" } }   // Back or Cancel: a typed password never stays

    NavigationPage(l10n("edupage.signIn.title"), leading = bar.leading, trailing = bar.trailing, bottomBar = {
        MainAction(l10n("edupage.signIn.button"), model.isWorking, model.name.isNotBlank() && model.password.isNotEmpty(), ::signIn)
    }) {
        Form {
            if (!isSchoolKnown) {
                Section(l10n("edupage.school.field"), l10n("edupage.school.where")) { SchoolField(model, school, ImeAction.Next, null) }
                FoundSchools(model, page, null)
            }
            Section(
                headerContent = { BetaLabel(model.flow.school?.host ?: l10n("edupage.name")) },
                footer = l10n(if (model.staySignedIn) "edupage.signIn.stay.footer" else "edupage.signIn.footer"),
            ) {
                TextField(
                    model.name, { model.name = it }, l10n("edupage.signIn.name"), Modifier.fillMaxWidth(), l10n("edupage.signIn.name.prompt"), focus = name,
                    keyboard = plainKeyboard(KeyboardType.Email, ImeAction.Next), onSubmit = { password.requestFocus() }, autofill = ContentType.Username,
                )
                TextField(
                    model.password, { model.password = it }, l10n("edupage.signIn.password"), Modifier.fillMaxWidth(), l10n("edupage.signIn.password"), focus = password,
                    keyboard = plainKeyboard(KeyboardType.Password, ImeAction.Go), onSubmit = ::signIn, isSecure = true, autofill = ContentType.Password,
                )
                Toggle(l10n("edupage.signIn.stay"), model.staySignedIn, { model.staySignedIn = it })
            }
            Section(footerContent = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(l10n("edupage.signIn.beta.footer"))
                    Text(l10n("edupage.notAffiliated"))
                }
            }) {}
        }
    }
}

@Composable
private fun SecondFactorPage(model: EduPageConnectModel, page: Step?, bar: Bar, factor: EduPageSignIn.SecondFactor) {
    val app = appModel
    val hasDevices = factor.deviceNames.isNotEmpty()
    // Waits for the confirmation in the EduPage app while this page is open (every 3 s, at most 5 minutes); Back stops it.
    LaunchedEffect(factor) { if (hasDevices && !model.steps.emailCodeSent) model.waitForConfirmation(page) }
    NavigationPage(l10n("edupage.twoFactor.title"), leading = bar.leading, trailing = bar.trailing) {
        Form {
            if (hasDevices) Section(footer = l10n("edupage.twoFactor.app.footer")) {
                Label({ if (model.isWorking && !model.steps.emailCodeSent) ProgressView() else Icon("iphone", color = Color.ink) }) {
                    Text(l10n("edupage.twoFactor.app", app.formatter.list(factor.deviceNames)))
                }
            }
            Section(footer = factor.email?.let { l10n("edupage.twoFactor.email.footer", it) }) {
                if (model.steps.emailCodeSent) {
                    TextField(
                        model.code, { model.code = it }, l10n("edupage.twoFactor.code"), Modifier.fillMaxWidth(), l10n("edupage.twoFactor.code.prompt"),
                        keyboard = plainKeyboard(KeyboardType.Number, ImeAction.Done), autofill = ContentType.SmsOtpCode,
                    )
                    ButtonRow(l10n("edupage.twoFactor.confirm"), { model.confirmCode(page) }, enabled = model.code.isNotEmpty() && !model.isWorking)
                } else ButtonRow(l10n("edupage.twoFactor.email"), { model.sendEmailCode(page) })
            }
        }
    }
}

@Composable
private fun AccountPage(model: EduPageConnectModel, page: Step?, bar: Bar) = NavigationPage(l10n("edupage.account.title"), leading = bar.leading, trailing = bar.trailing) {
    Form {
        Section {
            for (account in model.flow.accounts) TapRow({ model.run(page) { chooseAccount(account) } }, enabled = !model.isWorking) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("${account.firstName} ${account.lastName}".trim())
                    Text(account.school.host, font = Font.subheadline, color = Color.secondary)
                }
            }
        }
    }
}

@Composable
private fun PartsPage(model: EduPageConnectModel, page: Step?, bar: Bar) {
    val isParent = model.steps.isParent
    NavigationPage(l10n("edupage.parts.title"), leading = bar.leading, trailing = bar.trailing, bottomBar = {
        MainAction(l10n("edupage.continue"), model.isWorking) { model.run(page) { confirmParts(model.today) } }
    }) {
        Form {
            Section(headerContent = { BetaLabel(l10n("edupage.parts.title")) }, footer = l10n(if (isParent) "edupage.parts.parent.footer" else "edupage.parts.footer")) {
                PartToggles(model.flow.parts, canSignedIn = !isParent) { part, isOn -> model.editFlow { it.withParts(if (isOn) it.parts + part else it.parts - part) } }
            }
        }
    }
}

// Shared pieces

/** The one main action of a page, in the bottom bar (above the keyboard when it is open); a spinner shows inside while the step runs. */
@Composable
internal fun MainAction(title: String, isWorking: Boolean, isEnabled: Boolean = true, action: () -> Unit) = Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
    Button(action, Modifier.fillMaxWidth().heightIn(min = 50.dp), ButtonStyle.BorderedProminent, enabled = isEnabled && !isWorking) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (isWorking) ProgressView()
            Text(title)
        }
    }
}

/** Timetable (always), Changes, Grades, Homework, Tests and exams; [canSignedIn]: with a pupil's account (parents: not yet). */
@Composable
internal fun PartToggles(parts: Set<Part>, canSignedIn: Boolean, onChange: (Part, Boolean) -> Unit) {
    for (part in Part.entries) Toggle(
        l10n(part.l10nKey), part == Part.timetable || part in parts, { onChange(part, it) },
        icon = when (part) {
            Part.timetable -> AppSymbol.time
            Part.changes -> AppSymbol.changed
            Part.grades -> AppSymbol.grade
            Part.homework -> AppSymbol.task
            Part.exams -> AppSymbol.exam
        }.rawValue,
        enabled = part != Part.timetable && (canSignedIn || part !in EduPageConnecting.signedInParts),
    )
}

/** A title with the small "Beta" mark: everything behind the sign-in has never met a real account (SCHOOL_SYNC SS-2). */
@Composable
internal fun BetaLabel(title: String, color: Color = Color.Unspecified) = Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(title, Modifier.weight(1f, fill = false), color = color)
    Text(
        l10n("edupage.beta"), Modifier.background(Color.secondary.copy(alpha = .18f), CapsuleShape).padding(horizontal = 6.dp, vertical = 2.dp),
        Font.caption2.semibold(), Color.secondary,
    )
}

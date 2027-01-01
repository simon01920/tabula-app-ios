package sk.simondev.tabula.schoolsync

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.BuildConfig
import sk.simondev.tabula.core.ais.AISProduct
import sk.simondev.tabula.core.ais.AISUniversity
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.entitlements.Limit
import sk.simondev.tabula.core.schoolsync.SchoolSyncKind
import sk.simondev.tabula.core.schoolsync.SchoolSyncPlanner
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.editors.TimetableManagement
import sk.simondev.tabula.logic.schoolsync.*
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.schoolsync.AISConnectModel.Page
import sk.simondev.tabula.sharing.AddOrReplaceBar
import sk.simondev.tabula.sharing.ReplaceTimetableAlert
import sk.simondev.tabula.sharing.shareText

// The AIS connect sheet (SCHOOL_SYNC_AIS §6): the university's own sign-in page → "Is this you?" (the masked student number; AiS2: the study, picked when there are
// several) → what is synced and where grades go → the odd-week question when lessons run in odd or even weeks → every subject once (grades into one of the
// student's timetables) → preview with counts and a plain warning for uncertain fields → Add as New / Replace (backup first) / Add. One page per step. An answer
// Tabula cannot read changes nothing and offers the Report (field names only, shown in full, shared by the student).

/** [client] and [script] (debug routes): a made-up answer, and the taps that bring the sheet to a screenshot's state. */
@Composable
fun AISConnectSheet(university: AISUniversity, again: Boolean, client: AISClient? = null, script: suspend AISConnectModel.() -> Unit = {}, onFinish: () -> Unit) {
    val app = appModel
    val sync = LocalServices.current.ais
    val scope = rememberCoroutineScope()
    val model = remember { AISConnectModel(sync, client ?: sync.client(university), app.today, again, scope) }
    LaunchedEffect(model) { model.script() }
    DisposableEffect(model) {
        onDispose {
            model.cancel()
            sync.sheetEnded()
        }
    }
    HiddenFromScreenshots()   // every page: the sign-in, the number, the grades
    val cancel = {
        model.cancel()
        onFinish()
    }
    InteractiveDismissDisabled(model.isWorking || model.isConnecting) { if (!model.isConnecting) cancel() }
    NavigationStack(model.path, model::wentBack, { page ->
        val bar = SheetBar(isRoot = false, isEnabled = !model.isConnecting, cancel)
        when (page) {
            Page.confirm -> ConfirmPage(model, bar)
            Page.parts -> PartsPage(model, bar)
            Page.weeks -> NavigationPage(l10n("ais.weeks.title"), trailing = bar.trailing) { Form { AISWeeksQuestion(model.today) { model.answer(it, app.database) } } }
            Page.subjects -> SubjectsPage(model, bar)
            Page.preview -> PreviewPage(model, bar, onFinish)
        }
    }) { SignInPage(model, SheetBar(isRoot = true, isEnabled = true, cancel), onFinish) }
    val key = model.problemKey
    Alert(
        l10n("ais.name"), key != null,
        {
            model.problemKey = null
            if (model.isDone) onFinish()
        },
        key?.let { l10n(it) },
        listOfNotNull(
            if (model.reportFields.isEmpty()) null else AlertAction(l10n("ais.report.button")) { model.report = aisReport(university, model.reportFields) },
            AlertAction(l10n("editor.warnings.ok")),
        ),
    )
    Sheet(model.report, { model.report = null }) { AISReportSheet(it) { model.report = null } }
}

/** The university's sign-in page with its address always visible. Seed runs show a made-up page instead (no network). */
@Composable
private fun SignInPage(model: AISConnectModel, bar: SheetBar, onFinish: () -> Unit) =
    SignInFrame(bar, model.address ?: model.university.signInURL, model.isWorking) {
        val stopped = model.stopped
        if (stopped != null) Form {
            Section {
                Label(l10n(stopped.problem.l10nKey), AppSymbol.warning, iconColor = Color.correction)
                if (stopped.fields.isNotEmpty()) ButtonRow(l10n("ais.report.button"), { model.report = aisReport(model.university, stopped.fields) })
                ButtonRow(l10n("ais.signIn.again"), model::signInAgain)
            }
        } else if (BuildConfig.DEBUG && appModel.environment.seed != null) Form {
            Section { LabeledContent(l10n("mais.university"), model.university.name) }
            Section { ButtonRow(l10n("edupage.signIn.button"), { model.offer(listOf(AISFixtureWire.cookie(model.university)), onFinish) }, enabled = !model.isWorking) }
        }
        // Gone once the session is proved, with everything it left (S7).
        else if (model.steps.studies.isEmpty()) key(model.webView) {
            UniversitySignInPage(
                SignInSite.of(model.university, model::pageFinished),
                SignInPageEvents({ model.address = it }, model::refused, { model.offer(it, onFinish) }, model::pageFailed, model::signInAgain),
            )
        }
    }

/** "Is this you?": the masked number (AiS2: each study of the newest year, one to pick), before anything else is read. */
@Composable
private fun ConfirmPage(model: AISConnectModel, bar: SheetBar) =
    NavigationPage(l10n("mais.confirm.title"), trailing = bar.trailing, hidesBack = true, bottomBar = {
        MainAction(l10n("mais.confirm.yes"), isWorking = false, model.chosen != null) { model.open(Page.parts) }
    }) {
        Form {
            Section(l10n(if (model.steps.studies.size > 1) "ais.confirm.studies" else "ais.confirm.question"), l10n("ais.confirm.footer")) {
                for (study in model.steps.studies) CheckRow(study.id == model.chosen, { model.choose(study.id) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        study.name?.let { Text(it) }
                        Text(AISConnection.masked(study.id), font = if (study.name == null) Font.body else Font.footnote, color = if (study.name == null) Color.primary else Color.secondary)
                    }
                }
                ButtonRow(l10n("mais.confirm.no"), model::signInAgain)
            }
            Section(footer = l10n(if (model.staySignedIn) "mais.stay.footer" else "mais.stay.off.footer")) {
                Toggle(l10n("edupage.signIn.stay"), model.staySignedIn, { model.staySignedIn = it })
            }
        }
    }

/** What is synced (read only, said on the page) and where grades and exam dates go. */
@Composable
private fun PartsPage(model: AISConnectModel, bar: SheetBar) {
    val app = appModel
    val timetables = app.database?.timetables.orEmpty().filter { !it.isDeleted }.sortedBy { it.sortIndex }
    val hasTimetable = AISPart.timetable in model.parts
    val wantsGrades = model.parts.any { it != AISPart.timetable }
    val new = l10n("ais.into.this")
    NavigationPage(l10n("ais.parts.title"), trailing = bar.trailing, bottomBar = {
        MainAction(l10n("edupage.continue"), model.isWorking, model.parts.isNotEmpty() && (!wantsGrades || hasTimetable || model.into != null)) { model.read(app.database) }
    }) {
        Form {
            Section(footer = l10n(if (model.university.product == AISProduct.uis) "ais.uis.later" else "mais.readOnly")) {
                for (part in AISPart.offered(model.university.product))
                    Toggle(l10n(part.l10nKey), part in model.parts, { model.setPart(part, it, app.activeTimetable?.id ?: timetables.firstOrNull()?.id) })
            }
            if (wantsGrades) Section(footer = l10n("mais.target.footer")) {
                val options = (if (hasTimetable) listOf(null) else emptyList()) + timetables.map { it.id }
                MenuPicker(l10n("mais.student.into"), options, model.into, { model.into = it }) { id -> if (id == null) new else timetables.firstOrNull { it.id == id }?.name.orEmpty() }
            }
        }
    }
}

/** The odd-week question, shared by the sheet and Settings. */
@Composable
fun AISWeeksQuestion(today: LocalDate, answer: (AISWeeks) -> Unit) = Section(l10n("ais.weeks.question"), l10n("ais.weeks.footer")) {
    ButtonRow(l10n("ais.weeks.this"), { answer(AISWeeks(today)) })
    ButtonRow(l10n("ais.weeks.next"), { answer(AISWeeks(today.adding(days = 7))) })
    ButtonRow(l10n("ais.weeks.calendar"), { answer(AISWeeks(null)) })
}

@Composable
private fun SubjectsPage(model: AISConnectModel, bar: SheetBar) =
    NavigationPage(l10n("mais.subjects.title"), trailing = bar.trailing, bottomBar = { MainAction(l10n("edupage.continue"), isWorking = false) { model.open(Page.preview) } }) {
        val read = model.result?.student
        val into = model.into
        if (read != null && into != null) {
            val own = MAISSubjectChoice.ownSubjects(appModel.database, into, read.subjects, read.scope, read.source)
            Form { MAISSubjectRows(read.subjects, model.unmatched, own, model.choices) { model.choices = it } }
        }
    }

@Composable
private fun PreviewPage(model: AISConnectModel, bar: SheetBar, onFinish: () -> Unit) {
    val app = appModel
    val renderer = app.renderer
    val database = app.database
    val result = model.result
    val lessons = model.lessons
    val student = model.student
    val own = lessons?.let { SchoolSyncPlanner.timetableID(it.source, it.scope) }
    // Replacing the connection's own timetable is a plain refresh (Add does that); the one the grades go into cannot go.
    val target = app.activeTimetable?.takeIf { lessons != null && it.id != own && it.id != model.into }
    val canAdd = database != null &&
        (lessons == null || database.timetables.any { !it.isDeleted && it.id == own } || TimetableManagement.canAdd(database, app.entitlements.limit(Limit.maxTimetables)))
    val isReady = result != null && !app.isReadOnly && !model.isConnecting
    var confirmingReplace by remember { mutableStateOf(false) }
    NavigationPage(l10n("edupage.preview.title"), trailing = bar.trailing, bottomBar = {
        if (lessons == null) MainAction(l10n("mais.preview.add"), model.isConnecting, isReady && canAdd) { model.connect(null, onFinish) }
        else AddOrReplaceBar(target, canAdd, isReady, { model.connect(null, onFinish) }) { confirmingReplace = true }
    }) {
        Form {
            // First what the student should know, with its way out (the Report).
            if (result != null && result.uncertainFields.isNotEmpty()) Section {
                Label(l10n("ais.preview.uncertain"), AppSymbol.warning, iconColor = Color.correction)
                ButtonRow(l10n("ais.report.button"), { model.report = aisReport(model.university, result.unknownFields, result.uncertainFields) })
            }
            Section(footer = l10n("mais.readOnly")) {
                Text(lessons?.name ?: model.university.name, Modifier.semantics { heading() }, Font.title2.semibold())
                if (lessons != null) LabeledContent(l10n("calendarLink.connect.from"), model.university.name)
                CountRow("share.preview.lessons", lessons?.timetable?.lessons?.size, AppSymbol.time)
                CountRow("edupage.preview.grades", student?.grades?.items?.size, AppSymbol.grade)
                CountRow("mais.preview.exams", student?.exams?.items?.size, AppSymbol.exam)
                CountRow("ais.preview.leftOut", result?.leftOut?.get(SchoolSyncKind.grades), AppSymbol.info)
            }
            if (!lessons?.subjects.isNullOrEmpty()) Section(renderer.format("share.preview.subjects", lessons.subjects.size)) { for (subject in lessons.subjects) Text(subject.name) }
        }
    }
    val impact = if (confirmingReplace && target != null && lessons != null && database != null) schoolSyncReplaceImpact(lessons, target.id, database) else null
    ReplaceTimetableAlert(target?.name.orEmpty(), confirmingReplace, { confirmingReplace = false }, impact?.absences ?: 0, impact?.grades ?: 0) { model.connect(target?.id, onFinish) }
}

// The Report

/** Built from field names only ([AISReportText]). */
fun aisReport(university: AISUniversity, fields: List<String>, uncertain: List<String> = emptyList()): String =
    AISReportText.make(university, fields, uncertain, "${BuildConfig.VERSION_NAME}-${BuildConfig.VERSION_CODE}")

/** The whole Report, before anything leaves: only the student shares it, with Android's share sheet. */
@Composable
fun AISReportSheet(text: String, onClose: () -> Unit) {
    val context: Context = LocalContext.current
    val title = l10n("ais.report.title")
    NavigationPage(
        title, leading = { ToolbarButton(null, l10n("editor.common.cancel"), onClose) }, trailing = { ToolbarButton(null, l10n("ais.report.share"), { context.shareText(text, title) }) },
    ) {
        Form { Section(footer = l10n("ais.report.message")) { SelectionContainer { Text(text, font = Font.footnote.monospaced()) } } }
    }
}

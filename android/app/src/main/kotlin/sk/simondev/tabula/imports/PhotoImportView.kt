package sk.simondev.tabula.imports

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.appshell.ProtectsUnsavedWork
import sk.simondev.tabula.core.model.UserProfile
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.environment.appNavigation
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.schoolsync.BakalariConnectView
import sk.simondev.tabula.schoolsync.CalendarLinkConnectView
import sk.simondev.tabula.schoolsync.EduPageConnectView
import sk.simondev.tabula.schoolsync.EduPageFinish
import sk.simondev.tabula.sharing.CameraDeniedAlert

/**
 * "Import Timetable" from a photo or PDF (onboarding, the timetables manager, the Timetable menu, Settings › Import):
 * capture → (PDF page) → processing → review → Approve → `ShareImportPreview`; capture → calendar file or link → `CalendarImportPreview`, or with Keep Up to
 * Date `CalendarLinkConnectView` (CALENDAR_LINKS §2). While the review holds edits, a swipe does not close it and a deep link waits. [profile]: the school type chosen in onboarding. [initial], [enteringLink]: a later stage (screenshot routes). [keepsUpToDate]: a link's
 * "Keep Up to Date" starts on (School Connection). [extra]: more capture sections.
 */
@Composable
fun PhotoImportView(
    profile: UserProfile? = null, initial: () -> PhotoImportModel = { PhotoImportModel() }, enteringLink: Boolean = false, keepsUpToDate: Boolean = false,
    extra: @Composable (start: (PhotoImportModel.Source) -> Unit) -> Unit = {},
) {
    val model = appModel
    val navigation = appNavigation
    val dismiss = LocalDismiss.current
    val context = LocalContext.current
    val flow = remember(calculation = initial)
    var isEnteringLink by remember { mutableStateOf(enteringLink) }
    /** "Keep Up to Date" of a calendar link (CALENDAR_LINKS §2). */
    var keepUpToDate by remember { mutableStateOf(keepsUpToDate) }
    val links = LocalServices.current.calendarLinks
    val edupage = LocalServices.current.edupage
    var connectingEduPage by remember { mutableStateOf(false) }
    /** One EduPage connection per phone: with one, EduPage here leads to Settings instead of replacing it. */
    var hasEduPage by remember { mutableStateOf(false) }
    /** One Bakaláři connection per phone, as EduPage. */
    val bakalari = LocalServices.current.bakalari
    var connectingBakalari by remember { mutableStateOf(false) }
    var hasBakalari by remember { mutableStateOf(false) }
    DisposableEffect(flow) { onDispose(flow::close) }

    val defaultName = l10n("import.review.defaultName")
    fun options() = PhotoImportModel.Options(
        model.database?.subjects.orEmpty().filter { !it.isDeleted }.map { it.name }, model.formatter.locale.language, defaultName,
    )
    fun start(source: PhotoImportModel.Source) = flow.start(context, source, options())

    var cameraDenied by remember { mutableStateOf(false) }
    val takePhoto = rememberCamera({ start(PhotoImportModel.Source.Camera(it)) }, { cameraDenied = true }) { flow.problemKey = "import.error.camera" }
    val choosePhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) start(PhotoImportModel.Source.Picked(uri))
    }
    val chooseFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) flow.open(context, uri, options())
    }

    val breakName = l10n("editor.breaks.kind.noSchool")
    fun openCalendar(source: CalendarImport.Source) = flow.open(
        context, source,
        CalendarImport.Options(model.calendarContext, model.today, model.formatter.locale.language, defaultName, breakName),
    )
    val chooseCalendar = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) openCalendar(CalendarImport.Source.File(uri))
    }

    val stage = flow.stage
    InteractiveDismissDisabled(stage == PhotoImportModel.Stage.Review || stage == PhotoImportModel.Stage.Processing)
    ProtectsUnsavedWork(stage == PhotoImportModel.Stage.Review)
    val cancel: @Composable () -> Unit = {
        ToolbarButton(null, l10n("editor.common.cancel"), { if (flow.stage == PhotoImportModel.Stage.Processing) flow.cancel() else dismiss() })
    }
    val finish = { imported: Boolean ->
        if (imported) navigation.selectedTab = AppTab.timetable
        dismiss()
    }
    NavigationStack {
        NavigationDestination(if (isEnteringLink && stage == PhotoImportModel.Stage.Capture) Unit else null, {
            isEnteringLink = false
            if (flow.isOpeningFile) flow.cancel()   // Back stops the download
        }) {
            CalendarLinkView(flow.isOpeningFile, { openCalendar(CalendarImport.Source.Link(it)) }) { flow.problemKey = it.l10nKey }
        }
        when (stage) {
            PhotoImportModel.Stage.Capture -> NavigationPage(l10n("import.capture.title"), leading = cancel) {
                Disabled(flow.isOpeningFile) {
                    ImportCaptureChoices(
                        takePhoto, { choosePhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        { chooseFile.launch(arrayOf("image/*", "application/pdf")) },
                        // Many apps and drives name no type for an .ics file, so every file can be chosen; the reader says when it is none.
                        { chooseCalendar.launch(arrayOf("text/calendar", "*/*")) }, { isEnteringLink = true },
                        // Only with a database (not in onboarding): the sync writes into one.
                        if (model.database == null) null else ({ if (edupage.connection.value == null) connectingEduPage = true else hasEduPage = true }),
                        if (model.database == null) null else ({ if (bakalari.connection.value == null) connectingBakalari = true else hasBakalari = true }),
                    ) { extra(::start) }
                }
                if (flow.isOpeningFile && !isEnteringLink) Box(Modifier.fillMaxSize(), Alignment.Center) { ProgressView(size = ControlSize.Large) }
            }
            is PhotoImportModel.Stage.ChoosingPage -> NavigationPage(l10n("import.pdf.pages.title"), leading = cancel, background = Color.systemBackground) {
                ImportPDFPagePicker(stage.pdf, stage.pageCount) { start(PhotoImportModel.Source.Pdf(stage.pdf, it)) }
            }
            PhotoImportModel.Stage.Processing -> NavigationPage(l10n("import.processing.title"), leading = cancel) { ImportProcessingView(flow.image, flow.step) }
            PhotoImportModel.Stage.Review -> ImportReviewScreen(flow, profile, cancel, finish)
            is PhotoImportModel.Stage.Calendar -> {
                val calendar = stage.calendar
                // Keeping a link needs a database (not in onboarding) and no other link connection; asked once, or the page would change while it closes.
                val link = remember(calendar) { calendar.link.takeIf { model.database != null && links.connection.value == null } }
                if (link != null && keepUpToDate) CalendarLinkConnectView(link, calendar.resolved.summary.name, cancel, { keepUpToDate = it }, finish)
                else CalendarImportPreview(calendar, flow, profile, cancel, if (link == null) null else ({ keepUpToDate = it }), finish)
            }
        }
    }
    val problem = flow.problemKey
    Alert(l10n("import.error.title"), problem != null, { flow.problemKey = null }, problem?.let { l10n(it) }, listOf(AlertAction(l10n("editor.warnings.ok"))))
    Sheet(connectingEduPage, { connectingEduPage = false }) {
        EduPageConnectView { result ->
            connectingEduPage = false
            if (result == EduPageFinish.connected) finish(true)   // "Photo instead" comes back to these choices
        }
    }
    Sheet(connectingBakalari, { connectingBakalari = false }) {
        BakalariConnectView { result ->
            connectingBakalari = false
            if (result == EduPageFinish.connected) finish(true)   // "Import instead" comes back to these choices
        }
    }
    @Composable fun ConnectedAlert(title: String, message: String, isPresented: Boolean, onDismiss: () -> Unit) = Alert(
        title, isPresented, onDismiss, message,
        listOf(
            AlertAction(l10n("edupage.import.connected.open")) {
                navigation.selectedTab = AppTab.settings
                dismiss()
            },
            AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
        ),
    )
    ConnectedAlert(l10n("edupage.import.connected.title"), l10n("edupage.import.connected.message"), hasEduPage) { hasEduPage = false }
    ConnectedAlert(l10n("bakalari.import.connected.title"), l10n("bakalari.import.connected.message"), hasBakalari) { hasBakalari = false }
    CameraDeniedAlert(cameraDenied, { cameraDenied = false }, l10n("import.camera.denied"))
}

/** The first screen: what the import does and the sources. */
@Composable
private fun ImportCaptureChoices(
    takePhoto: (() -> Unit)?, choosePhoto: () -> Unit, chooseFile: () -> Unit, chooseCalendar: () -> Unit, enterLink: () -> Unit,
    connectEduPage: (() -> Unit)?, connectBakalari: (() -> Unit)?, extra: @Composable () -> Unit,
) = Form {
    // At accessibility sizes the sources come first: the intro alone would fill the screen.
    if (!AdaptiveLayout.isStacked) Intro()
    Section(footerContent = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(l10n("import.capture.footer"))
            Text(l10n("import.capture.noCyrillic"))
        }
    }) {
        if (takePhoto != null) ButtonRow(l10n("import.capture.camera"), takePhoto, icon = "camera.fill")
        ButtonRow(l10n("import.capture.photo"), choosePhoto, icon = "photo.on.rectangle")
        ButtonRow(l10n("import.capture.file"), chooseFile, icon = "folder")
    }
    if (connectEduPage != null) Section(l10n("import.school.header"), l10n("import.school.footer")) {
        ButtonRow(l10n("edupage.name"), connectEduPage, icon = "graduationcap")
        if (connectBakalari != null) ButtonRow(l10n("bakalari.name"), connectBakalari, icon = "graduationcap")
    }
    Section(l10n("import.calendar.header"), l10n("import.calendar.footer")) {
        ButtonRow(l10n("import.calendar.file"), chooseCalendar, icon = "calendar")
        ButtonRow(l10n("import.calendar.link"), enterLink, icon = "link")
    }
    if (AdaptiveLayout.isStacked) Intro()
    extra()
}

@Composable
private fun Intro() = Section(background = Color.Transparent) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 19.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        Icon("tablecells", Modifier.clearAndSetSemantics {}, Font.system(44.dp), Color.ink)
        Text(l10n("import.capture.headline"), Modifier.semantics { heading() }, Font.title2.bold(), align = TextAlign.Center)
        Text(l10n("import.capture.message"), color = Color.secondary, align = TextAlign.Center)
    }
}

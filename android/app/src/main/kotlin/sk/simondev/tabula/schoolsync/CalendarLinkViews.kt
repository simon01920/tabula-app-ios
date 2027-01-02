package sk.simondev.tabula.schoolsync

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sk.simondev.tabula.appshell.ClosesForDeepLink
import sk.simondev.tabula.core.entitlements.Limit
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.schoolsync.CalendarLinkConnection
import sk.simondev.tabula.core.schoolsync.CalendarLinkFeed
import sk.simondev.tabula.core.schoolsync.CalendarLinkPolicy
import sk.simondev.tabula.core.schoolsync.ICSSchoolCalendarResult
import sk.simondev.tabula.core.schoolsync.SchoolSyncError
import sk.simondev.tabula.core.support.WebAddress
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.imports.CalendarImport
import sk.simondev.tabula.imports.CalendarLinkView
import sk.simondev.tabula.imports.PhotoImportView
import sk.simondev.tabula.logic.editors.TimetableManagement
import sk.simondev.tabula.logic.schoolsync.CalendarLinkGuide
import sk.simondev.tabula.logic.schoolsync.forReader
import sk.simondev.tabula.logic.schoolsync.schoolSyncReplaceImpact
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.settings.startSafely
import sk.simondev.tabula.sharing.AddOrReplaceBar
import sk.simondev.tabula.sharing.ReplaceTimetableAlert
import java.time.Instant
import java.util.Locale

// Screens of calendar links that refresh by themselves (docs/specs/CALENDAR_LINKS.md §2, §3, §5, §7): the Keep Up to Date switch, the connection preview,
// "Find your university", Settings › School Connection and the question about a much smaller answer. The link is never shown, only its host.

/** The switch next to the one-time import (off by default). */
@Composable
fun CalendarLinkKeepSection(isOn: Boolean, onChange: (Boolean) -> Unit) =
    Section(footer = l10n("calendarLink.keep.footer")) { Toggle(l10n("calendarLink.keep.toggle"), isOn, onChange) }

/** Why something could not be done; [key]: the catalog key, null = nothing to say. */
@Composable
internal fun ConnectionProblemAlert(key: String?, title: String = l10n("share.import.error.title"), onDismiss: () -> Unit) =
    Alert(title, key != null, onDismiss, key?.let { l10n(it) }, listOf(AlertAction(l10n("editor.warnings.ok"))))

// Connection preview

/** "Keep Up to Date" is on: group, what arrives, then Add as New or Replace with `applySchoolSync`. */
@Composable
fun CalendarLinkConnectView(link: CalendarImport.Link, name: String, leading: (@Composable () -> Unit)?, onKeepUpToDate: (Boolean) -> Unit, onFinish: (Boolean) -> Unit) {
    val model = appModel
    val renderer = model.renderer
    val sync = LocalServices.current.calendarLinks
    val hasCloud = LocalServices.current.cloudSync != null
    val scope = rememberCoroutineScope()
    var group by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<ICSSchoolCalendarResult?>(null) }
    var isRead by remember { mutableStateOf(false) }
    var confirmingReplace by remember { mutableStateOf(false) }
    var problemKey by remember { mutableStateOf<String?>(null) }
    var isConnecting by remember { mutableStateOf(false) }
    val target = model.activeTimetable
    val canAdd = model.database?.let { TimetableManagement.canAdd(it, model.entitlements.limit(Limit.maxTimetables)) } ?: false
    val snapshot = result?.takeIf { !it.isEmpty }?.snapshot

    LaunchedEffect(group) {
        isRead = false
        result = null
        val chosen = group; val zone = model.calendarContext.timeZone; val today = model.today
        // The link's hash: the same link on a reinstall or a second phone finds its timetable.
        val linkScope = CalendarLinkConnection.scope(link.url).orEmpty()
        // No saved snapshot yet: the database lets a reinstall recognise the lessons it already has.
        val database = model.database?.forReader(linkScope)
        result = withContext(Dispatchers.Default) {
            runCatching {
                CalendarLinkFeed.snapshot(link.calendar, linkScope, name, chosen, zone, today, database = database)
            }.getOrNull()
        }
        isRead = true
    }

    fun connect(replacing: EntityID<Timetable>?) {
        val read = result
        if (isConnecting || read == null || read.isEmpty) return
        isConnecting = true
        scope.launch {
            val key = sync.connect(link.url, read.snapshot, read.plannerPrevious, group, replacing)
            // After a success it stays connecting: the sheet is closing.
            if (key == null) onFinish(true) else {
                problemKey = key
                isConnecting = false
            }
        }
    }

    NavigationPage(l10n("import.approve.title"), leading = leading, bottomBar = {
        AddOrReplaceBar(target, canAdd, isReady = snapshot != null && !model.isReadOnly && !isConnecting, { connect(null) }) { confirmingReplace = true }
    }) {
        Form {
            CalendarLinkKeepSection(true, onKeepUpToDate)
            if (link.calendar.groups.isNotEmpty()) Section(footer = l10n("calendarLink.connect.group.footer")) {
                val all = l10n("calendarLink.connect.allGroups")
                MenuPicker(l10n("calendarLink.connect.group"), listOf<String?>(null) + link.calendar.groups, group, { group = it }, enabled = !isConnecting) { it ?: all }
            }
            Section(footerContent = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(l10n("calendarLink.connect.footer"))
                    if (hasCloud) Text(l10n("calendarLink.connect.footer.sync"))   // only where sync exists
                }
            }) {
                Text(name, Modifier.semantics { heading() }, Font.title2.semibold())
                WebAddress.host(link.url)?.let { LabeledContent(l10n("calendarLink.connect.from"), it) }
                if (snapshot != null) {
                    val lessons = snapshot.timetable?.lessons?.size ?: 0
                    val exams = snapshot.exams?.items?.size ?: 0
                    if (lessons > 0) Label(renderer.format("share.preview.lessons", lessons), AppSymbol.time)
                    if (exams > 0) Label(renderer.format("share.preview.exams", exams), AppSymbol.exam)
                } else if (isRead) Text(l10n("calendarLink.connect.empty"))
            }
            val texts = result?.texts.orEmpty()
            if (texts.isNotEmpty()) Section(header = l10n("share.preview.attention")) { for (message in texts) Label(renderer.string(message), AppSymbol.info) }
            val subjects = snapshot?.subjects.orEmpty()
            if (subjects.isNotEmpty()) Section(header = renderer.format("share.preview.subjects", subjects.size)) { for (subject in subjects) Text(subject.name) }
        }
        if (!isRead) Box(Modifier.fillMaxSize(), Alignment.Center) { ProgressView(size = ControlSize.Large) }
    }

    // What goes with the replaced timetable: grades and absences of subjects the calendar has no namesake for.
    val impact = if (confirmingReplace && target != null && snapshot != null) model.database?.let { schoolSyncReplaceImpact(snapshot, target.id, it) } else null
    ReplaceTimetableAlert(target?.name.orEmpty(), confirmingReplace, { confirmingReplace = false }, impact?.absences ?: 0, impact?.grades ?: 0) { connect(target?.id) }
    ConnectionProblemAlert(problemKey) { problemKey = null }
}

// Find your university

/** Country first, then its universities by name; a search looks in every country. */
@Composable
fun CalendarLinkGuideView() {
    val model = appModel
    val locale = model.formatter.locale
    var query by remember { mutableStateOf("") }
    var country by remember { mutableStateOf<CalendarLinkGuide.Country?>(null) }
    val isSearching = query.isNotBlank()
    // The user's choice, until then the suggestion.
    val chosen = country ?: CalendarLinkGuide.Country.suggested(model.environment.locale().country, locale.language)
    val found = remember(isSearching, chosen, query) {
        (if (isSearching) CalendarLinkGuide.Country.entries else listOf(chosen)).map { it to CalendarLinkGuide.universities(it, query) }.filter { it.second.isNotEmpty() }
    }
    // Universities Tabula connects to itself: the row opens that connection with the university chosen.
    val direct = remember(isSearching, chosen, query) { (if (isSearching) CalendarLinkGuide.Country.entries else listOf(chosen)).flatMap { CalendarLinkGuide.connectors(it, query) } }
    val directHeader = l10n("mais.guide.header")
    fun name(of: CalendarLinkGuide.Country) = Locale.Builder().setRegion(of.regionCode).build().getDisplayCountry(locale)
    val prompt = l10n("calendarLink.guide.search")
    val countryLabel = l10n("holidays.country")
    val others = l10n("calendarLink.guide.others")
    NavigationPage(l10n("calendarLink.guide.title")) {
        GroupedList {
            section(key = "search", background = Color.Transparent) { SearchField(query, { query = it }, prompt) }
            if (!isSearching) section(key = "country", footer = others) {
                LabeledContent({ Text(countryLabel, font = Font.title3.semibold()) }, Modifier.heightIn(min = 52.dp).wrapContentHeight()) {
                    PickerMenu(
                        CalendarLinkGuide.Country.entries, chosen, { country = it }, Modifier.semantics { contentDescription = "$countryLabel, ${name(chosen)}" },
                    ) { name(it) }
                }
            }
            rows(direct, { it.id }, header = directHeader) { connector ->
                NavigationLink({
                    when (connector) {
                        is CalendarLinkGuide.Connector.OfMAIS -> MAISConnectionView(connector.university)
                        is CalendarLinkGuide.Connector.OfAIS -> AISConnectionView(connector.university)
                        CalendarLinkGuide.Connector.Bakalari -> BakalariConnectionView()
                    }
                }) { UniversityRow(connector.name, connector.offerKey) }
            }
            for ((group, universities) in found) rows(universities, { it.id }, header = if (isSearching) name(group) else null) { university ->
                NavigationLink({ CalendarLinkGuideDetail(university.guide) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(university.name)
                        Text(university.detail, font = Font.subheadline, color = Color.secondary)
                    }
                }
            }
            if (found.isEmpty() && direct.isEmpty()) item("none") { NoSearchResults(query) }
        }
    }
}

@Composable
internal fun NoSearchResults(query: String) =
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        Icon("magnifyingglass", font = Font.largeTitle, scale = 1.4f, color = Color.secondary)
        Text(l10n("system.noResults", query.trim()), Modifier.semantics { heading() }, Font.title2.bold(), align = TextAlign.Center)
        Text(l10n("system.noResults.hint"), font = Font.subheadline, color = Color.secondary, align = TextAlign.Center)
    }

@Composable
private fun CalendarLinkGuideDetail(guide: CalendarLinkGuide) {
    val model = appModel
    val context = LocalContext.current
    NavigationPage(guide.system) {
        Form {
            Section(footer = l10n("calendarLink.guide.paste")) {
                guide.stepKeys.forEachIndexed { index, key ->
                    val step = l10n(key)
                    val spoken = model.renderer.format("calendarLink.guide.step.a11y", index + 1, step)
                    Label(
                        { Text(model.formatter.number(index + 1), font = Font.body.semibold().monospacedDigit(), color = Color.ink) },
                        Modifier.clearAndSetSemantics { contentDescription = spoken },
                    ) { Text(step) }
                }
                guide.noteKey?.let { Label(l10n(it), AppSymbol.info) }
                guide.help?.let { help -> ButtonRow(l10n("calendarLink.guide.help"), { context.startSafely(Intent(Intent.ACTION_VIEW, help.toUri())) }, icon = "safari") }
            }
            Section { for (university in guide.universities) Text(university) }
        }
    }
}

// Settings › School Connection

@Composable
fun SettingsSchoolConnectionView() {
    val model = appModel
    val sync = LocalServices.current.calendarLinks
    val scope = rememberCoroutineScope()
    val connection by sync.connection.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }
    var replacingLink by remember { mutableStateOf(false) }
    var confirmingRemove by remember { mutableStateOf(false) }
    var problemKey by remember { mutableStateOf<String?>(null) }
    val edupage by LocalServices.current.edupage.connection.collectAsStateWithLifecycle()
    val mais by LocalServices.current.mais.connection.collectAsStateWithLifecycle()
    val aisSync = LocalServices.current.ais
    val ais by aisSync.connection.collectAsStateWithLifecycle()
    val bakalari by LocalServices.current.bakalari.connection.collectAsStateWithLifecycle()
    var connectingEduPage by remember { mutableStateOf(false) }
    var connectingBakalari by remember { mutableStateOf(false) }
    var importingPhoto by remember { mutableStateOf(false) }
    fun remove(deleteLessons: Boolean) { scope.launch { problemKey = sync.remove(deleteLessons) } }
    suspend fun refresh() { problemKey = sync.refresh(manual = true) }

    NavigationPage(l10n("settings.schoolConnection.title"), TitleMode.Large) {
        val current = connection
        val form = @Composable {
            val canConnect = !model.isReadOnly && model.database != null
            Form {
                Section(l10n("edupage.name"), if (edupage == null) l10n("edupage.settings.empty.footer") else null) {
                    val school = edupage
                    if (school == null) ButtonRow(l10n("edupage.settings.connect"), { connectingEduPage = true }, icon = "graduationcap", enabled = canConnect)
                    else NavigationLink({ EduPageConnectionView() }) {
                        LabeledContent({ Label(school.school.host, "graduationcap") }) { Text(school.selection.className, color = Color.secondary) }
                    }
                }
                Section(l10n("bakalari.name"), if (bakalari == null) l10n("bakalari.settings.empty.footer") else null) {
                    val connected = bakalari
                    if (connected == null) ButtonRow(l10n("bakalari.settings.connect"), { connectingBakalari = true }, icon = "graduationcap", enabled = canConnect)
                    else NavigationLink({ BakalariConnectionView() }) {
                        LabeledContent({ Label(connected.schoolName, "graduationcap") }) { Text(connected.selection.className, color = Color.secondary) }
                    }
                }
                Section(l10n("mais.name"), if (mais.isEmpty) l10n("mais.settings.empty.footer") else null) {
                    NavigationLink({ MAISConnectionView() }) { Label(mais.university?.name ?: l10n("mais.settings.connect"), "building.columns") }
                }
                Section(l10n("ais.name"), if (ais == null) l10n("ais.settings.empty.footer") else null) {
                    NavigationLink({ AISConnectionView() }) { Label(ais?.let { aisSync.known(it.universityID) }?.name ?: l10n("ais.settings.connect"), "building.columns") }
                }
                Section(l10n("import.calendar.link"), l10n(if (current == null) "calendarLink.settings.empty.footer" else "calendarLink.settings.footer")) {
                    if (current != null) ConnectionRows(current, { scope.launch { refresh() } }, { replacingLink = true }) { confirmingRemove = true }
                    else ButtonRow(l10n("calendarLink.settings.add"), { adding = true }, icon = "link.badge.plus", enabled = canConnect)
                }
            }
        }
        if (current == null) form() else Refreshable(::refresh, form)
    }
    Sheet(connectingEduPage, { connectingEduPage = false }) {
        EduPageConnectView { finish ->
            importingPhoto = finish == EduPageFinish.photoInstead
            connectingEduPage = false
        }
    }
    Sheet(connectingBakalari, { connectingBakalari = false }) {
        BakalariConnectView { finish ->
            importingPhoto = finish == EduPageFinish.photoInstead
            connectingBakalari = false
        }
    }
    Sheet(importingPhoto, { importingPhoto = false }) { PhotoImportView() }
    Sheet(adding, { adding = false }) { PhotoImportView(enteringLink = true, keepsUpToDate = true) }
    Sheet(replacingLink, { replacingLink = false }) { CalendarLinkReplaceSheet() }
    ConfirmationDialog(
        l10n("calendarLink.remove.title"), confirmingRemove, { confirmingRemove = false }, l10n("calendarLink.remove.message"),
        listOf(
            AlertAction(l10n("calendarLink.remove.keep")) { remove(false) },
            AlertAction(l10n("calendarLink.remove.delete"), AlertAction.Role.Destructive) { remove(true) },
            AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
        ),
    )
    ConnectionProblemAlert(problemKey) { problemKey = null }
    ClosesForDeepLink {
        adding = false
        replacingLink = false
        connectingEduPage = false
        connectingBakalari = false
        importingPhoto = false
    }
}

@Composable
private fun ConnectionRows(connection: CalendarLinkConnection, onRefresh: () -> Unit, onReplaceLink: () -> Unit, onRemove: () -> Unit) {
    val isRefreshing by LocalServices.current.calendarLinks.isRefreshing.collectAsStateWithLifecycle()
    LabeledContent(l10n("calendarLink.connect.from"), connection.host)
    connection.group?.let { LabeledContent(l10n("calendarLink.connect.group"), it) }
    ConnectionStateRows(connection.lastSuccess, connection.problem?.l10nKey, connection.failures, isRefreshing, onRefresh)
    ButtonRow(l10n("calendarLink.settings.replaceLink"), onReplaceLink, icon = "link")
    ButtonRow(l10n("calendarLink.settings.remove"), onRemove, icon = "minus.circle", destructive = true)
}

/** Last Updated, what is wrong, paused, Refresh Now: the same for every connector. */
@Composable
internal fun ConnectionStateRows(lastSuccess: Instant?, problemKey: String?, failures: Int, isRefreshing: Boolean, onRefresh: () -> Unit) {
    LastUpdated(lastSuccess)
    if (problemKey != null) Label(l10n(problemKey), AppSymbol.warning, iconColor = Color.correction)
    if (failures >= CalendarLinkPolicy.maxFailures) Label(l10n("calendarLink.settings.paused"), AppSymbol.info)
    RefreshRow(isRefreshing, onRefresh)
}

@Composable
internal fun LastUpdated(at: Instant?) {
    val model = appModel
    if (at == null) return
    val day = model.formatter.contextualDate(model.calendarContext.localDate(of = at), model.today)
    LabeledContent(l10n("calendarLink.settings.updated"), model.renderer.format("calendarLink.settings.updatedAt", day, model.formatter.time(at)))
}

@Composable
internal fun RefreshRow(isRefreshing: Boolean, onRefresh: () -> Unit) {
    val canRefresh = !isRefreshing && !appModel.isReadOnly
    TapRow(onRefresh, enabled = canRefresh) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Label(l10n("calendarLink.settings.refresh"), "arrow.clockwise", Modifier.weight(1f), color = if (canRefresh) Color.ink else Color.tertiary)
            if (isRefreshing) ProgressView()
        }
    }
}

/** A new link for the connection: loaded and read first; closes only when it worked, errors show here. */
@Composable
private fun CalendarLinkReplaceSheet() {
    val sync = LocalServices.current.calendarLinks
    val dismiss = LocalDismiss.current
    val scope = rememberCoroutineScope()
    val isLoading by sync.isRefreshing.collectAsStateWithLifecycle()
    var problemKey by remember { mutableStateOf<String?>(null) }
    NavigationStack {
        CalendarLinkView(isLoading, { link ->
            scope.launch {
                problemKey = sync.replaceLink(link)
                if (problemKey == null) dismiss()
            }
        }, { ToolbarButton(null, l10n("editor.common.cancel"), dismiss) }) { problemKey = it.l10nKey }
    }
    ConnectionProblemAlert(problemKey) { problemKey = null }
}

// A much smaller answer

/**
 * Asks before a much smaller answer of a school replaces the lessons (SCHOOL_SYNC §2), above any screen and sheet. [apply] returns the catalog key of what went
 * wrong, which is never silent. For every connector.
 */
@Composable
fun MuchSmallerAnswerAlert(title: String, isAsking: Boolean, onDismiss: () -> Unit, apply: suspend () -> String?) {
    val scope = rememberCoroutineScope()
    var problemKey by remember { mutableStateOf<String?>(null) }
    var isApplying by remember { mutableStateOf(false) }
    Alert(
        title, isAsking && !isApplying, {}, l10n(SchoolSyncError.SuspiciousAnswer.l10nKey),
        listOf(
            AlertAction(l10n("calendarLink.suspicious.notNow"), AlertAction.Role.Cancel, onClick = onDismiss),
            AlertAction(l10n("calendarLink.suspicious.apply"), AlertAction.Role.Destructive) {
                isApplying = true
                scope.launch { problemKey = apply(); isApplying = false }
            },
        ),
    )
    ConnectionProblemAlert(problemKey) { problemKey = null }
}

package sk.simondev.tabula.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import sk.simondev.tabula.absences.AbsencesSettingsView
import sk.simondev.tabula.appshell.ClosesForDeepLink
import sk.simondev.tabula.debug.DeveloperSettingsLink
import sk.simondev.tabula.core.entitlements.Limit
import sk.simondev.tabula.core.entitlements.ProFeature
import sk.simondev.tabula.core.model.UserProfile
import sk.simondev.tabula.core.model.absenceSettings
import sk.simondev.tabula.design.*
import sk.simondev.tabula.editors.BellScheduleEditorView
import sk.simondev.tabula.editors.NewTimetableSheet
import sk.simondev.tabula.editors.SubjectsListView
import sk.simondev.tabula.editors.TermsEditorView
import sk.simondev.tabula.editors.TimetableEditorView
import sk.simondev.tabula.editors.TimetablesManagerView
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.settings.PalettePackChoice
import sk.simondev.tabula.logic.settings.ProfileChoices
import sk.simondev.tabula.logic.settings.SettingsSummaries
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.schoolsync.SettingsSchoolConnectionView
import sk.simondev.tabula.sharing.ShareImportView
import java.text.NumberFormat

// Settings root: one grouped Form in four groups (Timetable, Notifications, General, About & Feedback), plus Google Drive sync
// after General. Every row pushes inside the stack; the only sheets are the create and import flows. A row with nothing to show
// is absent (no active timetable → the timetable rows; no bell schedule → no period count).

@Composable
fun SettingsRootView() {
    var addingTimetable by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    NavigationStack {
        NavigationPage(l10n("shell.tab.settings"), TitleMode.Large) {
            Form {
                TimetableSection(onAdd = { addingTimetable = true }, onImport = { importing = true })
                NotificationsSection()
                GeneralSection()
                CloudSyncSettingsSection()
                ProSection()
                Section {
                    NavigationLink({ SettingsBackupView() }) { SettingsRowLabel(l10n("settings.backup.title"), "externaldrive.fill", Color.green) }
                }
                Section {
                    NavigationLink({ SettingsAboutView() }) { SettingsRowLabel(l10n("settings.aboutfeedback.title"), "info.circle.fill", Color.gray) }
                }
                DeveloperSettingsLink()
            }
        }
    }
    Sheet(addingTimetable, { addingTimetable = false }) { NewTimetableSheet() }
    Sheet(importing, { importing = false }) { ShareImportView() }
    ClosesForDeepLink {
        addingTimetable = false
        importing = false
    }
}

/** A row that pushes [destination], with a grey [value] at the end. */
@Composable
private fun SettingsLink(title: String, symbol: String, color: Color, value: String? = null, destination: @Composable () -> Unit) =
    NavigationLink(destination) {
        if (value == null) SettingsRowLabel(title, symbol, color)
        else LabeledContent({ SettingsRowLabel(title, symbol, color) }) { Text(value, color = Color.secondary) }
    }

@Composable
private fun TimetableSection(onAdd: () -> Unit, onImport: () -> Unit) {
    val model = appModel
    val timetable = model.activeTimetable
    val database = model.database
    val count = model.timetables.size
    val number = NumberFormat.getIntegerInstance(model.formatter.locale)
    Section(header = l10n("settings.section.timetable")) {
        if (timetable != null && database != null) {
            NavigationLink({ TimetableEditorView(embedded = true) }) {
                val emojiSide = scaledMetric(29.dp, FontRole.Body)
                LabeledContent({
                    Label(icon = {
                        val emoji = timetable.emoji
                        if (emoji != null) Box(Modifier.size(emojiSide).clearAndSetSemantics {}, Alignment.Center) { Text(emoji) }
                        else SettingsIconTile("rectangle.stack.fill", Color.blue)
                    }, style = LabelStyle.Adaptive) { Text(timetable.name) }
                }) { if (count >= 2) Text(l10n("editor.timetables.active"), color = Color.secondary) }
            }
            SettingsLink(
                l10n("editor.subjects.title"), "books.vertical.fill", Color.indigo,
                number.format(SettingsSummaries.subjectCount(timetable.id, database)),
            ) { SubjectsListView(embedded = true) }
            SettingsLink(
                l10n("settings.bell.row"), "bell.fill", Color.pink,
                SettingsSummaries.periodCount(timetable, database)?.let { l10n("settings.bell.periods", it) },
            ) { BellScheduleEditorView(embedded = true) }
            SettingsLink(l10n("settings.terms.row"), "calendar", Color.teal) { TermsEditorView(embedded = true) }
            SettingsLink(
                l10n("settings.absences.title"), AppSymbol.absent.rawValue, Color.orange,
                l10n(if (model.settings.absenceSettings.isEnabled) "settings.absences.on" else "settings.absences.off"),
            ) { AbsencesSettingsView() }
        }
        if (count >= 2) {
            SettingsLink(l10n("settings.timetables.manage"), "square.stack.3d.up.fill", Color.gray, number.format(count)) { TimetablesManagerView(embedded = true) }
        }
        val limit = model.entitlements.limit(Limit.maxTimetables)
        ButtonRow(
            l10n("settings.timetables.add"), onAdd, icon = "plus.circle.fill",
            enabled = database != null && (limit == null || count < limit),
        )
        ButtonRow(l10n("share.import.menu"), onImport, icon = "square.and.arrow.down", enabled = !model.isReadOnly && database != null)
    }
}

@Composable
private fun NotificationsSection() {
    val model = appModel
    val reminders = SettingsSummaries.enabledReminderKinds(model.database?.reminderRules.orEmpty())
    val live = LiveActivityPreferences.load(model)
    val liveOn = model.entitlements.isAllowed(ProFeature.liveActivity) && (live.lessonEnabled || live.examEnabled)
    Section(header = l10n("settings.section.notifications")) {
        SettingsLink(
            l10n("settings.reminders.title"), "bell.badge.fill", Color.red,
            if (reminders == 0) l10n("settings.value.off") else l10n("settings.reminders.summary.on", reminders),
        ) { SettingsRemindersView() }
        SettingsLink(
            l10n("settings.liveActivities.title"), "timer", Color.purple, l10n(if (liveOn) "settings.value.on" else "settings.value.off"),
        ) { SettingsLiveActivitiesView() }
    }
}

@Composable
private fun GeneralSection() {
    val model = appModel
    val context = LocalContext.current
    val current = PalettePackChoice.displayedPack(model.settings.palettePackID)
    Section(header = l10n("settings.section.general"), footer = l10n("settings.profile.footer")) {
        val profiles = ProfileChoices.offered.associateWith { l10n("settings.profile." + it.rawValue) }
        LabeledContent({ SettingsRowLabel(l10n("settings.schooltype.title"), "graduationcap.fill", Color.indigo) }) {
            PickerMenu(
                ProfileChoices.offered, ProfileChoices.selection(model.settings.profile),
                { value: UserProfile -> model.apply(DatabaseMutation.settings { it.copy(profile = value) }) },
                enabled = !model.isReadOnly,
            ) { profiles.getValue(it) }
        }
        SettingsLink(
            l10n("settings.datetime.row"), "clock.fill", Color.blue, l10n(SettingsSummaries.hourCycleKey(model.settings.hourCycle)),
        ) { SettingsCalendarView() }
        SettingsLink(l10n("settings.colors.title"), "paintpalette.fill", Color.pink, l10n(current.nameKey)) { SettingsColoursView() }
        SettingsLink(
            l10n("settings.gridLayout.title"), "square.grid.3x3.fill", Color.orange,
            l10n(GridLayoutStrings.nameKey(model.settings.effectiveGridLayout)),
        ) { SettingsGridLayoutView() }
        SettingsLink(l10n("settings.import.title"), "doc.viewfinder.fill", Color.cyan) { SettingsImportView() }
        val link by LocalServices.current.calendarLinks.connection.collectAsStateWithLifecycle()
        val edupage by LocalServices.current.edupage.connection.collectAsStateWithLifecycle()
        val mais by LocalServices.current.mais.connection.collectAsStateWithLifecycle()
        val aisSync = LocalServices.current.ais
        val ais by aisSync.connection.collectAsStateWithLifecycle()
        val bakalari by LocalServices.current.bakalari.connection.collectAsStateWithLifecycle()
        SettingsLink(l10n("settings.schoolConnection.title"), "link", Color.blue, edupage?.school?.host ?: link?.host ?: mais.university?.name ?: ais?.let { aisSync.known(it.universityID) }?.name ?: bakalari?.schoolName) { SettingsSchoolConnectionView() }
        // Per-app language exists from Android 13.
        if (Build.VERSION.SDK_INT >= 33) {
            val hint = l10n("settings.language.footer")
            val locale = model.formatter.locale
            // The language the app runs in, written in that language ("Slovenčina").
            val name = locale.getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }
            TapRow({
                context.startSafely(Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            }, Modifier.semantics { stateDescription = hint }) {
                LabeledContent({ SettingsRowLabel(l10n("settings.language.title"), "globe", Color.teal) }) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(name, color = Color.secondary)
                        Icon("arrow.up.forward", font = Font.footnote.semibold(), color = Color.secondary)
                    }
                }
            }
        }
    }
}

/** One quiet status row: "Tabula Pro", the Pro badge, "Active" while the entitlements allow everything; otherwise "Free". */
@Composable
private fun ProSection() {
    val unlocked = ProFeature.entries.all(appModel.entitlements::isAllowed)
    Section {
        LabeledContent({
            Label(icon = { SettingsIconTile("star.fill", Color.purple) }, style = LabelStyle.Adaptive) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(l10n("settings.pro.title"))
                        if (unlocked) ProBadge(Modifier.clearAndSetSemantics {})
                    }
                    if (unlocked) Text(l10n("settings.pro.active.detail"), font = Font.footnote, color = Color.secondary)
                }
            }
        }) { Text(l10n(if (unlocked) "settings.pro.active" else "settings.pro.tier.free"), color = Color.secondary) }
    }
}

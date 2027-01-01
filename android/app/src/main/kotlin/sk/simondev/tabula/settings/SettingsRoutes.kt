package sk.simondev.tabula.settings

import androidx.compose.runtime.Composable
import sk.simondev.tabula.absences.AbsencesSettingsView
import sk.simondev.tabula.core.model.ReminderTarget
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.design.ReadableWidth
import sk.simondev.tabula.editors.NewTimetableSheet
import sk.simondev.tabula.reminders.ReminderPermissionSheet
import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.routing.RoutePlacement
import sk.simondev.tabula.routing.RouteProvider
import sk.simondev.tabula.schoolsync.CalendarLinkGuideView
import sk.simondev.tabula.schoolsync.SettingsSchoolConnectionView

/** Launch routes of Settings: ids and placements as in `SettingsRoutes.swift` (`settings.appearance` is an alias of Colors). */
object SettingsRoutes : RouteProvider {
    /** A sub-page in its own stack, so it can be opened directly. */
    private fun page(id: String, view: @Composable () -> Unit) =
        AppRoute(id, RoutePlacement.TabRoot(AppTab.settings)) { ReadableWidth { NavigationStack { view() } } }

    override val routes = listOf(
        AppRoute("settings", RoutePlacement.TabRoot(AppTab.settings)) { ReadableWidth { SettingsRootView() } },
        page("settings.calendar") { SettingsCalendarView() },
        page("settings.colours") { SettingsColoursView() },
        page("settings.appearance") { SettingsColoursView() },
        page("settings.reminders") { SettingsRemindersView() },
        page("settings.reminder-rule") { RemindersRuleEditorView(ReminderTarget.homework) },
        page("settings.quiet") { SettingsQuietView() },
        page("settings.reminder-health") { RemindersHealthView() },
        AppRoute("reminders.permission", RoutePlacement.Sheet(AppTab.settings)) { ReminderPermissionSheet() },
        page("settings.about") { SettingsAboutView() },
        page("settings.live-activities") { SettingsLiveActivitiesView() },
        page("settings.backup") { SettingsBackupView() },
        page("settings.grid-layout") { SettingsGridLayoutView() },
        AppRoute("settings.timetable-new", RoutePlacement.Sheet(AppTab.settings)) { NewTimetableSheet() },
        page("settings.import-model") { SettingsImportView() },
        page("settings.school-connection") { SettingsSchoolConnectionView() },
        page("calendar-link.guide") { CalendarLinkGuideView() },
        page("settings.absences") { AbsencesSettingsView() },
    )
}

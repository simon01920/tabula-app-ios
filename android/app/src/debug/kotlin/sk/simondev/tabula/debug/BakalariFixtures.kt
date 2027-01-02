package sk.simondev.tabula.debug

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import sk.simondev.tabula.core.bakalari.BakalariPage.SchoolClass
import sk.simondev.tabula.design.LocalDismiss
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.design.ReadableWidth
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.schoolsync.BakalariConnecting
import sk.simondev.tabula.logic.schoolsync.BakalariConnecting.Step
import sk.simondev.tabula.logic.schoolsync.BakalariConnection
import sk.simondev.tabula.logic.schoolsync.BakalariConnection.Problem
import sk.simondev.tabula.logic.schoolsync.BakalariFixtureWire
import sk.simondev.tabula.logic.schoolsync.BakalariFixtureWire.Mode
import sk.simondev.tabula.logic.schoolsync.BakalariRefresh
import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.routing.RoutePlacement
import sk.simondev.tabula.schoolsync.BakalariConnectModel
import sk.simondev.tabula.schoolsync.BakalariConnectView
import sk.simondev.tabula.schoolsync.BakalariConnectionView
import sk.simondev.tabula.schoolsync.SettingsSchoolConnectionView
import java.time.Instant
import kotlin.time.Duration

// The screenshot routes of the Bakaláři connection (SCHOOL_SYNC_BAKALARI §4a), ids as on iOS: the made-up finder and school of `BakalariFixtureWire` drive the
// real steps to the state each screenshot shows. They write into a seed run's throwaway store only, and need no network.

private fun sheet(id: String, mode: Mode = Mode.published, script: suspend BakalariConnectModel.() -> Unit = {}) =
    AppRoute("bakalari.$id", RoutePlacement.Sheet(AppTab.settings)) {
        val dismiss = LocalDismiss.current
        BakalariConnectView(wire = BakalariFixtureWire(appModel.today, mode), script = script) { dismiss() }
    }

private suspend fun BakalariConnectModel.openTown() = run(null) { chooseTown(BakalariFixtureWire.town) }.join()
private suspend fun BakalariConnectModel.openSchool() {
    openTown()
    run(Step.School) { chooseSchool(schools.first { it.name == BakalariFixtureWire.schoolName }, today) }.join()
}
private suspend fun BakalariConnectModel.openClass() {
    openSchool()
    run(Step.ChooseClass) { chooseClass("ZB", today) }.join()
    edit { for (division in timetable?.divisions.orEmpty()) setGroup(division.groups[0], division) }
}
private suspend fun BakalariConnectModel.confirm() {
    openClass()
    change(Step.ChooseGroups) { confirmGroups() }
}

private fun connected(
    id: String, view: @Composable () -> Unit = { BakalariConnectionView() }, asks: Boolean = false, change: (BakalariConnection, Instant) -> BakalariConnection = { it, _ -> it },
) = AppRoute("bakalari.$id", RoutePlacement.TabRoot(AppTab.settings)) {
    val app = appModel
    val sync = LocalServices.current.bakalari
    LaunchedEffect(Unit) {
        // Writes the made-up school into the database: only in a seed run.
        if (app.environment.seed == null) return@LaunchedEffect
        val steps = BakalariConnecting(BakalariFixtureWire(app.today, delay = Duration.ZERO))
        steps.chooseTown(BakalariFixtureWire.town)
        steps.chooseSchool(steps.schools.first { it.name == BakalariFixtureWire.schoolName }, app.today)
        steps.chooseClass("ZB", app.today)
        for (division in steps.timetable!!.divisions) steps.setGroup(division.groups[0], division)
        steps.confirmGroups()
        val snapshot = steps.preview(app.today).snapshot
        sync.connect(steps.connected(snapshot)!!, replacing = null)
        val connection = sync.connection.value!!
        sync.show(change(connection, app.now), if (asks) BakalariRefresh.Result(snapshot, connection.selection) else null)
    }
    val connection by sync.connection.collectAsStateWithLifecycle()
    ReadableWidth { NavigationStack { if (connection != null) view() } }
}

val bakalariRoutes: List<AppRoute> = listOf(
    sheet("town"),
    sheet("offline", Mode.offline),
    sheet("school") { openTown() },
    sheet("address") { change(null) { startAddress(); address = "bakalari.gymnazium-vzorove.example" } },
    sheet("class") { openSchool() },
    sheet("groups") { openClass() },
    sheet("week", Mode.noDatedWeeks) { confirm() },
    sheet("preview") { confirm() },
    sheet("not-published", Mode.notPublished) { openSchool() },
    sheet("sign-in-needed", Mode.signIn) { openSchool() },
    sheet("empty", Mode.empty) { openSchool(); run(Step.ChooseClass) { chooseClass("ZB", today) }.join() },
    connected("connected"),
    connected("settings", view = { SettingsSchoolConnectionView() }),
    connected("question", asks = true),
    connected("problem") { connection, now -> connection.recordFailure(Problem.groupsChanged, isAppActive = true, now)!! },
    connected("class-changed") { connection, now -> connection.askClass(listOf(SchoolClass("ZB", "3.A"), SchoolClass("ZC", "2.A")), now) },
)

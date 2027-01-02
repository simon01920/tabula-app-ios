package sk.simondev.tabula.debug

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.toJavaDuration
import sk.simondev.tabula.core.ais.AISUniversity
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.design.LocalDismiss
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.design.ReadableWidth
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.schoolsync.*
import sk.simondev.tabula.logic.schoolsync.AISFixtureWire.Mode
import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.routing.RoutePlacement
import sk.simondev.tabula.schoolsync.AISConnectModel
import sk.simondev.tabula.schoolsync.AISConnectModel.Page
import sk.simondev.tabula.schoolsync.AISConnectSheet
import sk.simondev.tabula.schoolsync.AISConnectionView
import sk.simondev.tabula.schoolsync.SettingsSchoolConnectionView
import sk.simondev.tabula.schoolsync.aisReport

// The screenshot routes of the AIS connection (SCHOOL_SYNC_AIS §6), ids as on iOS: the made-up universities and students of `AISFixtureWire` drive the real steps
// to the state each screenshot shows. They write into a seed run's throwaway store only, and need no network.

/** Its clock moves only with its own pauses, so the pacing takes no time. */
private fun client(university: AISUniversity, today: LocalDate, mode: Mode = Mode.normal): AISClient {
    var now = Instant.EPOCH
    return AISClient(university, AISFixtureWire(today, mode, Duration.ZERO), now = { now }, sleep = { now += it.toJavaDuration() })
}

private fun sheet(id: String, mode: Mode = Mode.normal, university: AISUniversity = AISFixtureWire.ais2, script: suspend AISConnectModel.() -> Unit = {}) =
    AppRoute("ais.$id", RoutePlacement.Sheet(AppTab.settings)) {
        val dismiss = LocalDismiss.current
        AISConnectSheet(university, again = false, client(university, appModel.today, mode), script) { dismiss() }
    }
private suspend fun AISConnectModel.toConfirm() { offer(listOf(AISFixtureWire.cookie(university))) {}?.join() }

/** Sign in, "Is this you?", what to sync, then the page after it. */
private fun read(id: String, mode: Mode = Mode.normal, intoOwn: Boolean = false, then: AISConnectModel.() -> Unit = {}) = AppRoute("ais.$id", RoutePlacement.Sheet(AppTab.settings)) {
    val dismiss = LocalDismiss.current
    val app = appModel
    AISConnectSheet(AISFixtureWire.ais2, again = false, client(AISFixtureWire.ais2, app.today, mode), {
        toConfirm()
        open(Page.parts)
        if (intoOwn) into = app.activeTimetable?.id
        read(app.database).join()
        then()
    }) { dismiss() }
}

private fun page(id: String, view: @Composable () -> Unit) = AppRoute("ais.$id", RoutePlacement.TabRoot(AppTab.settings)) { ReadableWidth { NavigationStack { view() } } }

/** Connected through the real steps, then [change]. */
private fun connected(
    id: String, university: AISUniversity = AISFixtureWire.ais2, hasSession: Boolean = true, view: @Composable () -> Unit = { AISConnectionView() },
    change: (AISConnection) -> AISConnection = { it },
) = page(id) {
    val app = appModel
    val sync = LocalServices.current.ais
    LaunchedEffect(Unit) {
        val parts = AISPart.offered(university.product).toSet()
        val steps = AISConnecting(client(university, app.today))
        steps.signedIn(listOf(AISFixtureWire.cookie(university)))
        steps.read(parts, app.today)
        val result = steps.result(parts, null, app.today)
        sync.connect(
            AISSync.Connected(
                university, steps.study!!, steps.name, false, parts, null, result.timetable, null, result.student?.let { AISConnection.filtered(it, parts, emptySet()) }, null,
                emptyMap(), emptySet(), emptySet(), steps.session!!,
            ),
        )
        sync.show(change(sync.connection.value!!), hasSession)
    }
    view()
}

private fun AISConnection.failed(problem: AISProblem, fields: List<String> = emptyList()) = copy(status = status.failed(problem, status.lastSuccess!!)!!, reportFields = fields)

val aisRoutes: List<AppRoute> = listOf(
    page("page") { AISConnectionView(AISFixtureWire.ais2) },
    page("page-uis") { AISConnectionView(AISFixtureWire.uis) },
    page("page-unconfirmed") { AISConnectionView(AISUniversity.named("ku")) },
    sheet("sign-in"),
    sheet("sign-in-stopped", Mode.unavailable) { toConfirm() },
    sheet("confirm") { toConfirm() },
    sheet("confirm-studies", Mode.twoStudies) { toConfirm() },
    sheet("parts") { toConfirm(); open(Page.parts) },
    read("weeks", Mode.oddWeeks),
    read("subjects", intoOwn = true),
    read("preview"),
    read("preview-uncertain", Mode.uncertain),
    read("unreadable", Mode.unknownField),
    read("report", Mode.unknownField) { report = aisReport(university, reportFields); problemKey = null },
    connected("connected"),
    connected("connected-uis", AISFixtureWire.uis),
    connected("settings", view = { SettingsSchoolConnectionView() }),
    connected("problem-session", hasSession = false) { it.failed(AISProblem.sessionExpired) },
    connected("problem-new-study", hasSession = false) { it.failed(AISProblem.wrongPerson) },
    connected("problem-weeks") { it.failed(AISProblem.weekParityNeeded) },
    connected("problem-unreadable") { it.failed(AISProblem.unexpectedAnswer, listOf("(root).novyZoznam", "data[].pravidelnost")) },
    connected("signed-out", hasSession = false),
)

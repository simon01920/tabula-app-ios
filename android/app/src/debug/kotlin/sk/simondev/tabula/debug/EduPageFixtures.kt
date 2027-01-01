package sk.simondev.tabula.debug

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.design.LocalDismiss
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.design.ReadableWidth
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.schoolsync.EduPageConnecting
import sk.simondev.tabula.logic.schoolsync.EduPageConnection
import sk.simondev.tabula.logic.schoolsync.EduPageConnection.Problem
import sk.simondev.tabula.logic.schoolsync.EduPageFixtureWire
import sk.simondev.tabula.logic.schoolsync.EduPageFixtureWire.Mode
import sk.simondev.tabula.logic.schoolsync.EduPageFlow
import sk.simondev.tabula.logic.schoolsync.EduPageFlow.Step
import sk.simondev.tabula.logic.schoolsync.EduPageRefresh
import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.routing.RoutePlacement
import sk.simondev.tabula.schoolsync.EduPageConnectModel
import sk.simondev.tabula.schoolsync.EduPageConnectView
import sk.simondev.tabula.schoolsync.EduPageConnectionView
import sk.simondev.tabula.schoolsync.EduPageStart
import sk.simondev.tabula.schoolsync.SettingsSchoolConnectionView
import kotlin.time.Duration

// The screenshot routes of the EduPage connection (SCHOOL_SYNC §6), ids as on iOS: the made-up school of `EduPageFixtureWire` drives the real steps to the
// state each screenshot shows. They write into a seed run's throwaway store only, and need no network.

private fun sheet(id: String, mode: Mode = Mode.published, start: EduPageStart = EduPageStart.New, script: suspend EduPageConnectModel.() -> Unit = {}) =
    AppRoute("edupage.$id", RoutePlacement.Sheet(AppTab.settings)) {
        val dismiss = LocalDismiss.current
        EduPageConnectView(start, EduPageFixtureWire(mode), script) { dismiss() }
    }

private suspend fun EduPageConnectModel.open(school: String = EduPageFixtureWire.school) {
    typeSchool(school)
    openSchool(null).join()
}
private suspend fun EduPageConnectModel.signInAfter(from: Step) {
    change(from) { it.startSignIn() }
    fillSignIn()
    signIn(Step.SignIn)?.join()
}
private fun EduPageConnectModel.fillSignIn() {
    name = "alex"
    password = "fixture"
}
private suspend fun EduPageConnectModel.chooseGroups() {
    open()
    change(Step.ChooseClass) { it.chooseClass("c1") }
    for (division in flow.divisions) editFlow { it.setGroup(division.groups[0].id, division) }
}
private suspend fun EduPageConnectModel.confirmGroups() {
    chooseGroups()
    run(Step.ChooseGroups) { confirmGroups(today) }.join()
}

private fun connected(id: String, signsIn: Boolean = true, view: @Composable () -> Unit = { EduPageConnectionView() }, asks: Boolean = false, change: (EduPageConnection) -> EduPageConnection = { it }) =
    AppRoute("edupage.$id", RoutePlacement.TabRoot(AppTab.settings)) {
        val app = appModel
        val sync = LocalServices.current.edupage
        LaunchedEffect(Unit) {
            val steps = EduPageConnecting(EduPageFixtureWire(delay = Duration.ZERO), EduPageFlow().withSchoolInput(EduPageFixtureWire.school), pause = Duration.ZERO)
            if (signsIn) {
                steps.signIn("alex", EduPageSecret("fixture"))
                steps.confirmParts(app.today)
            } else steps.openSchool(app.today)
            steps.flow = steps.flow.chooseClass("c1")
            for (division in steps.flow.divisions) steps.flow = steps.flow.setGroup(division.groups[0].id, division)
            steps.confirmGroups(app.today)
            val snapshot = steps.preview(app.today)!!.snapshot
            sync.connect(steps.connected(snapshot)!!, replacing = null)
            val connection = sync.connection.value!!
            sync.show(change(connection), if (asks) EduPageRefresh.Result(snapshot, connection.selection) else null)
        }
        // The page closes itself without a connection, so it waits for the one above.
        ReadableWidth { NavigationStack { ConnectedOnly(view) } }
    }

@Composable
private fun ConnectedOnly(view: @Composable () -> Unit) {
    val connection by LocalServices.current.edupage.connection.collectAsStateWithLifecycle()
    if (connection != null) view()
}

private fun problem(id: String, problem: Problem) = connected("problem-$id") { it.failed(problem, it.lastSuccess!!) }

val eduPageRoutes: List<AppRoute> = listOf(
    sheet("school"),
    sheet("not-found", Mode.notFound) { open() },
    sheet("offline", Mode.offline) { open() },
    sheet("private", Mode.privateSchool) { open() },
    sheet("nothing", Mode.nothingPublished) { open() },
    // A school's own website typed: one, two or no EduPage names found, and one EduPage did not confirm.
    sheet("lookup-found", Mode.ownSite) { open(EduPageFixtureWire.ownSite) },
    sheet("lookup-choose", Mode.ownSiteTwo) { open(EduPageFixtureWire.groupSite) },
    sheet("lookup-none", Mode.ownSiteNone) { open(EduPageFixtureWire.plainSite) },
    sheet("lookup-unconfirmed") { open(EduPageFixtureWire.unconfirmedSite) },
    sheet("classes") { open() },
    sheet("groups") { chooseGroups() },
    sheet("week", Mode.noDatedWeeks) { confirmGroups() },
    sheet("preview") { confirmGroups() },
    sheet("sign-in", start = EduPageStart.SignInFirst) { typeSchool(EduPageFixtureWire.school) },
    sheet("sign-in-stay") { open(); change(Step.ChooseClass) { it.startSignIn() }; fillSignIn(); staySignedIn = true },
    sheet("wrong-password", Mode.wrongPassword, EduPageStart.SignInFirst) { typeSchool(EduPageFixtureWire.school); fillSignIn(); signIn(null)?.join() },
    sheet("captcha", Mode.captcha, EduPageStart.SignInFirst) { typeSchool(EduPageFixtureWire.school); fillSignIn(); signIn(null)?.join() },
    sheet("second-factor", Mode.secondFactor) { open(); signInAfter(Step.ChooseClass) },
    sheet("second-factor-code", Mode.secondFactor) { open(); signInAfter(Step.ChooseClass); delay(500); sendEmailCode(top) },
    sheet("accounts", Mode.twoAccounts) { open(); signInAfter(Step.ChooseClass) },
    sheet("parts") { open(); signInAfter(Step.ChooseClass) },
    sheet("preview-signed-in") {
        open()
        signInAfter(Step.ChooseClass)
        run(Step.ChooseParts) { confirmParts(today) }.join()
        change(Step.ChooseClass) { it.chooseClass("c2") }
    },
    sheet("signed-in-private", Mode.privateSchool) { open(); signInAfter(Step.SignInRequired); run(Step.ChooseParts) { confirmParts(today) }.join() },
    connected("connected"),
    connected("connected-public", signsIn = false),
    connected("settings", view = { SettingsSchoolConnectionView() }),
    connected("question", asks = true),
    problem("session", Problem.sessionExpired),
    problem("groups", Problem.groupsChanged),
    problem("private", Problem.schoolPrivate),
    problem("parts", Problem.signInForParts),
    connected("problem-paused") { start -> (1..3).fold(start) { now, _ -> now.failed(Problem.unreachable, now.lastSuccess!!) } },
)

package sk.simondev.tabula.debug

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlin.time.Duration
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.mais.MAISStep
import sk.simondev.tabula.design.LocalDismiss
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.design.ReadableWidth
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.schoolsync.MAISConnection
import sk.simondev.tabula.logic.schoolsync.MAISFixtureWire
import sk.simondev.tabula.logic.schoolsync.MAISFixtureWire.Mode
import sk.simondev.tabula.logic.schoolsync.MAISProblem
import sk.simondev.tabula.logic.schoolsync.MAISRefresh
import sk.simondev.tabula.logic.schoolsync.MAISSync
import sk.simondev.tabula.logic.schoolsync.MAISTimetableConnecting
import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.routing.RoutePlacement
import sk.simondev.tabula.schoolsync.MAISConnectionView
import sk.simondev.tabula.schoolsync.MAISStudentModel
import sk.simondev.tabula.schoolsync.MAISStudentSheet
import sk.simondev.tabula.schoolsync.MAISTimetableModel
import sk.simondev.tabula.schoolsync.MAISTimetableSheet
import sk.simondev.tabula.schoolsync.SettingsSchoolConnectionView

// The screenshot routes of the MAIS connection (SCHOOL_SYNC_MAIS §4), ids as on iOS: the made-up university and student of `MAISFixtureWire` drive the real
// steps to the state each screenshot shows. They write into a seed run's throwaway store only, and need no network.

private val university = MAISFixtureWire.university
/** The taps through the portal. */
private val choices = listOf(MAISStep.faculty to listOf("1"), MAISStep.term to listOf("105"), MAISStep.programme to listOf("777"), MAISStep.year to listOf("PRVY"))

private fun timetable(id: String, mode: Mode = Mode.normal, script: suspend MAISTimetableModel.() -> Unit = {}) = AppRoute("mais.$id", RoutePlacement.Sheet(AppTab.settings)) {
    val dismiss = LocalDismiss.current
    MAISTimetableSheet(university, MAISFixtureWire(appModel.today, mode, Duration.ZERO), script) { dismiss() }
}
private suspend fun MAISTimetableModel.toGroups() { for ((step, values) in choices) run(steps.page) { choose(step, values) }.join() }
private suspend fun MAISTimetableModel.toFileGroups() {
    toGroups()
    run(steps.page) { choose(MAISStep.groups, emptyList()) }.join()
}

private fun student(id: String, mode: Mode = Mode.normal, script: suspend MAISStudentModel.() -> Unit = {}) = AppRoute("mais.$id", RoutePlacement.Sheet(AppTab.settings)) {
    val dismiss = LocalDismiss.current
    val app = appModel
    MAISStudentSheet(university, again = false, MAISFixtureWire(app.today, mode, Duration.ZERO), script) { dismiss() }
}
private suspend fun MAISStudentModel.toConfirm() { offer(listOf(MAISFixtureWire.cookie)) {}?.join() }

@Composable
private fun studentSubjects(then: MAISStudentModel.() -> Unit): suspend MAISStudentModel.() -> Unit {
    val app = appModel
    return {
        toConfirm()
        open(MAISStudentModel.Page.target)
        readAndPlan(app.database)?.join()
        then()
    }
}
private fun subjects(id: String, then: MAISStudentModel.() -> Unit = {}) = AppRoute("mais.$id", RoutePlacement.Sheet(AppTab.settings)) {
    val dismiss = LocalDismiss.current
    MAISStudentSheet(university, again = false, MAISFixtureWire(appModel.today, delay = Duration.ZERO), studentSubjects(then)) { dismiss() }
}

private fun page(id: String, view: @Composable () -> Unit) = AppRoute("mais.$id", RoutePlacement.TabRoot(AppTab.settings)) { ReadableWidth { NavigationStack { view() } } }

/** Both parts (or one) connected through the real steps, then [change]. */
private fun connected(
    id: String, hasTimetable: Boolean = true, hasStudent: Boolean = true, hasSession: Boolean = true, asks: Boolean = false, view: @Composable () -> Unit = { MAISConnectionView() },
    change: (MAISConnection) -> MAISConnection = { it },
) = page(id) {
    val app = appModel
    val sync = LocalServices.current.mais
    LaunchedEffect(Unit) {
        val wire = MAISFixtureWire(app.today, delay = Duration.ZERO)
        if (hasTimetable) {
            val steps = MAISTimetableConnecting(university, wire = wire, pause = Duration.ZERO)
            steps.start()
            for ((step, values) in choices + (MAISStep.groups to emptyList())) steps.choose(step, values)
            steps.fileGroups = setOf("1. skupina")
            val preview = steps.preview(steps.name, app.today, database = app.database)
            sync.connectTimetable(MAISSync.TimetableConnected(university, steps.choice, steps.labels.values.toList(), steps.name, preview.snapshot, preview.plannerPrevious), null)
        }
        if (hasStudent) {
            val session = EduPageSecret(MAISFixtureWire.session)
            val read = MAISRefresh.student(university, "Bc. " + MAISFixtureWire.owner, null, wire, session, app.today, Duration.ZERO)
            sync.connectStudent(
                MAISSync.StudentConnected(
                    university, "Bc. " + MAISFixtureWire.owner, MAISConnection.Part.entries.toSet(), false, sync.connection.value.timetable?.timetableID ?: app.activeTimetable!!.id,
                    emptyMap(), emptySet(), emptySet(), read.snapshot, session,
                ),
            )
        }
        val connection = sync.connection.value
        sync.show(change(connection), if (asks) MAISSync.Pending.OfStudent(connection.student!!.previous!!) else null, hasSession)
    }
    view()
}

private fun MAISConnection.studentFailed(problem: MAISProblem) = copy(student = student!!.run { copy(status = status.failed(problem, status.lastSuccess!!)!!) })

val maisRoutes: List<AppRoute> = listOf(
    page("page") { MAISConnectionView(university) },
    page("page-empty") { MAISConnectionView() },
    page("page-sign-in-only") { MAISConnectionView(MAISFixtureWire.signInOnly) },
    timetable("faculty"),
    timetable("groups") { toGroups() },
    timetable("file-groups") { toFileGroups() },
    timetable("preview") {
        toFileGroups()
        change(steps.page) { fileGroups = setOf("1. skupina"); confirmFileGroups() }
    },
    timetable("offline", Mode.offline),
    timetable("no-timetable", Mode.noTimetable),
    student("sign-in"),
    student("sign-in-changed", Mode.noName) { toConfirm() },
    student("confirm") { toConfirm() },
    student("target") { toConfirm(); open(MAISStudentModel.Page.target) },
    subjects("subjects"),
    subjects("student-preview") { open(MAISStudentModel.Page.preview) },
    connected("connected"),
    connected("connected-student", hasTimetable = false),
    connected("connected-timetable", hasStudent = false),
    connected("settings", view = { SettingsSchoolConnectionView() }),
    connected("question", asks = true),
    connected("problem-session", hasSession = false) { it.studentFailed(MAISProblem.sessionExpired) },
    connected("problem-person", hasSession = false) { it.studentFailed(MAISProblem.notYourData) },
    connected("problem-paused") { start ->
        start.copy(timetable = start.timetable!!.run { copy(status = (1..3).fold(status) { now, _ -> now.failed(MAISProblem.pageChanged, now.lastSuccess!!)!! }) })
    },
)

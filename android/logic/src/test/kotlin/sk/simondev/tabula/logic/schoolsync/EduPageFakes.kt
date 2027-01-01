package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Golden
import sk.simondev.tabula.core.edupage.EduPageAccount
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.edupage.EduPageSignIn
import sk.simondev.tabula.logic.network.HttpsFetch
import java.io.File
import kotlin.time.Duration

// Fake answers for the EduPage tests. Only invented names (the repository is public); "CANARY" marks what must never leak.

internal val monday = date("2026-12-14")
internal fun fixture(name: String) = File(Golden.fixtures, "edupage/$name.json").readBytes()
internal fun answer(body: String, vararg cookies: Pair<String, String>) =
    EduPageAnswer(200, cookies = cookies.associate { it.first to EduPageSecret(it.second) }, body = body.toByteArray())
internal fun status(code: Int, location: String? = null) = EduPageAnswer(code, location)

internal val EduPageWireRequest.host: String get() = url.removePrefix("https://").substringBefore('/')
/** Path and query. */
internal val EduPageWireRequest.route: String get() = "/" + url.removePrefix("https://").substringAfter('/', "")
internal val EduPageWireRequest.cookie: String? get() = headers["Cookie"]
/** The request carries a signed-in session (not the cookie a visitor gets). */
internal val EduPageWireRequest.hasSession: Boolean get() = cookie != null && cookie != "PHPSESSID=CANARY-visitor"

/** A login answer with one account. */
internal fun users(session: String, id: String = "Student1", school: String = "school-a", role: String = "Student", factor: Boolean = false) =
    """{"users":[{"userid":"$id","edupage":"$school","esid":"$session","typ":"$role","firstname":"CANARY-first","lastname":"CANARY-last","need2fa":"${if (factor) 1 else 0}"}]}"""
internal val account: EduPageAccount = EduPageSignIn.accounts(users("x").toByteArray())[0].account

/** Answers with [respond] and records every request. */
internal open class FakeWire(private val respond: suspend (EduPageWireRequest) -> EduPageAnswer) : EduPageWire {
    val requests = ArrayList<EduPageWireRequest>()
    val routes: List<String> get() = requests.map { it.route }
    val logins: Int get() = routes.count { it == "/login/mauth" }

    override suspend fun send(request: EduPageWireRequest, maxBytes: Int): EduPageAnswer {
        requests += request
        currentCoroutineContext().ensureActive()
        return respond(request).also { if (it.body.size > maxBytes) throw HttpsFetch.TooLarge() }
    }

    companion object {
        /** A school that publishes its timetable (school-a's fixtures); [special] answers first. A request that brings a cookie gets no new one. */
        fun published(list: String = "school-a-list", special: suspend (EduPageWireRequest) -> EduPageAnswer? = { null }): FakeWire {
            val lists = fixture(list); val timetable = fixture("school-a-tt"); val dated = fixture("school-a-cur")
            return FakeWire { request ->
                special(request) ?: when {
                    request.route == "/timetable/" -> if (request.cookie == null) answer("<html>", "PHPSESSID" to "CANARY-visitor") else answer("<html>")
                    "getTTViewerData" in request.route -> EduPageAnswer(200, body = lists)
                    "regularttGetData" in request.route -> EduPageAnswer(200, body = timetable)
                    "curentttGetData" in request.route -> EduPageAnswer(200, body = dated)
                    else -> status(404)
                }
            }
        }
    }
}

internal fun connecting(wire: EduPageWire, school: String = "school-a") =
    EduPageConnecting(wire, pause = Duration.ZERO).also { it.flow = it.flow.withSchoolInput(school) }

internal fun EduPageConnecting.chooseFirstGroups(classID: String = "c1") {
    flow = flow.chooseClass(classID)
    for (division in flow.divisions) flow = flow.setGroup(division.groups[0].id, division)
}

/** The published connect flow up to the preview: class 1.A, the first group in every division. */
internal suspend fun previewed(wire: EduPageWire = FakeWire.published()): Pair<EduPageConnecting, EduPageConnecting.Preview> {
    val steps = connecting(wire)
    steps.openSchool(monday)
    steps.chooseFirstGroups()
    steps.confirmGroups(monday)
    return steps to steps.preview(monday)!!
}

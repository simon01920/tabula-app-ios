package sk.simondev.tabula.schoolsync

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import sk.simondev.tabula.core.ais.AISUniversity
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.schoolsync.SchoolSnapshot
import sk.simondev.tabula.core.schoolsync.SchoolSyncError
import sk.simondev.tabula.core.schoolsync.SchoolSyncPlanner
import sk.simondev.tabula.logic.schoolsync.*

/**
 * The state of the AIS connect sheet (SCHOOL_SYNC_AIS §6): the university's sign-in page → "Is this you?" → what is synced and where grades go → the odd-week
 * question → subjects → preview. One operation at a time; Back and Cancel stop it. It lives as long as the sheet and nothing of it is saved, so a killed process
 * forgets the session too. [again]: Sign In on the connection.
 */
class AISConnectModel(private val sync: AISSync, client: AISClient, val today: LocalDate, val again: Boolean, private val scope: CoroutineScope) {
    enum class Page { confirm, parts, weeks, subjects, preview }

    val university: AISUniversity = client.university
    var steps by mutableStateOf(AISConnecting(client))
        private set
    /** The study picked on "Is this you?". */
    var chosen by mutableStateOf<String?>(null)
        private set
    var path by mutableStateOf(emptyList<Page>())
        private set
    var isWorking by mutableStateOf(false)
        private set
    var isConnecting by mutableStateOf(false)
        private set
    var problemKey by mutableStateOf<String?>(null)
    /** Field names of an answer Tabula could not read (the Report of the alert). */
    var reportFields by mutableStateOf(emptyList<String>())
        private set
    /** The Report shown in full. */
    var report by mutableStateOf<String?>(null)
    /** The address of the page shown. */
    var address by mutableStateOf<String?>(null)
    /** Another number is another web view, with everything of the one before deleted (signed out). */
    var webView by mutableIntStateOf(0)
        private set
    /** A check of the page's session failed, or the page did not load: its problem stays there until Sign In Again; nothing more is asked. */
    var stopped by mutableStateOf<AISFailure?>(null)
        private set
    private var gate = AISSignInGate()
    var staySignedIn by mutableStateOf(false)
    var parts by mutableStateOf(AISPart.offered(university.product).toSet())
        private set
    /** Where grades and exam dates go: one of the student's timetables, or null for the timetable connected now. */
    var into by mutableStateOf<EntityID<Timetable>?>(null)
    private var weeks: AISWeeks? = null
    var result by mutableStateOf<AISResult?>(null)
        private set
    var unmatched by mutableStateOf(emptySet<String>())
        private set
    var choices by mutableStateOf(emptyMap<String, MAISSubjectChoice>())
    /** The choices as planned, before the student changed any. */
    private var planned = emptyMap<String, MAISSubjectChoice>()
    /** The connection is made, only a part of it or the session could not be kept: after the message the sheet closes. */
    var isDone = false
        private set
    private var task: Job? = null
    private var connecting: Job? = null
    /** Cookies of a page that finished while a check ran: checked when it ends, so a finished sign-in is never lost. */
    private var newerCookies: List<MAISSignInPolicy.Cookie>? = null

    /** A finished page of the web view: prove it now? ([AISSignInGate]: never the opening page, never after a failure.) */
    fun pageFinished(url: String?): Boolean = gate.pageFinished(url, university)

    /** What a strange answer may trip is an answer Tabula cannot read, never a crash. */
    private suspend fun <T : Any> attempt(body: suspend () -> T): T? = try {
        sync.steps(body)
    } catch (error: RuntimeException) {
        if (error is CancellationException) throw error
        throw AISFailure(AISProblem.unexpectedAnswer)
    }

    private fun show(failure: AISFailure) {
        problemKey = failure.problem.l10nKey
        reportFields = if (failure.problem == AISProblem.unexpectedAnswer) failure.fields else emptyList()
    }

    /**
     * The web view finished a page that may be signed in: prove the session (the newest cookies win), then "Is this you?", or for Sign In on the connection a
     * refresh. Any problem stays on the sign-in page until Sign In Again.
     */
    fun offer(cookies: List<MAISSignInPolicy.Cookie>, onFinish: () -> Unit): Job? {
        if (steps.studies.isNotEmpty() || stopped != null) return null
        if (isWorking) {
            newerCookies = cookies
            return null
        }
        isWorking = true
        return scope.launch {
            val found = try { proved(cookies) } catch (failure: AISFailure) { return@launch stop(failure) }
            newerCookies = null
            if (found == null) {   // not signed in yet: the page stays
                isWorking = false
                return@launch
            }
            steps = found
            chosen = found.chosen
            if (!again) {
                isWorking = false
                path = listOf(Page.confirm)
                return@launch
            }
            val key = sync.signedInAgain(found.session!!)
            isWorking = false
            // Signed in as the right student: what else is wrong is on the connection's page, with its way out.
            if (key == null || sync.hasSession.value) onFinish()
            else stop(AISFailure(AISProblem.entries.firstOrNull { it.l10nKey == key } ?: AISProblem.refused))
        }.also { task = it }
    }

    private suspend fun proved(first: List<MAISSignInPolicy.Cookie>): AISConnecting? {
        var cookies: List<MAISSignInPolicy.Cookie>? = first
        while (cookies != null) {
            val steps = steps.copy()
            val offered = cookies
            newerCookies = null
            if (attempt { steps.signedIn(offered) } ?: return null) return steps
            cookies = newerCookies
        }
        return null
    }

    private fun stop(failure: AISFailure) {
        gate.failed()
        isWorking = false
        newerCookies = null
        stopped = failure
    }

    fun pageFailed() { if (steps.studies.isEmpty()) stop(AISFailure(AISProblem.unreachable)) }

    /** "No, sign in again", and after a problem: an empty sign-in page, signed out. */
    fun signInAgain() {
        task?.cancel()
        isWorking = false
        gate = AISSignInGate()
        stopped = null
        steps.client.use(null)
        steps = AISConnecting(steps.client)
        chosen = null
        result = null
        weeks = null
        path = emptyList()
        newerCookies = null
        address = null
        webView += 1
    }

    /** The sign-in page went to another site. [isGone]: and is lost; a new one opens only when the student asks for it, so nothing can go round in circles. */
    fun refused(decision: MAISSignInPolicy.Navigation, isGone: Boolean) {
        if (isGone) return stop(AISFailure(AISProblem.otherSignInSite))
        reportFields = emptyList()
        problemKey = if (decision == MAISSignInPolicy.Navigation.signInElsewhere) AISProblem.otherSignInSite.l10nKey else "mais.signIn.elsewhere"
    }

    fun choose(study: String) {
        steps.chosen = study
        chosen = study
    }

    /** Without the timetable there is no "this timetable" for the grades: [fallback]. */
    fun setPart(part: AISPart, isOn: Boolean, fallback: EntityID<Timetable>?) {
        parts = if (isOn) parts + part else parts - part
        if (AISPart.timetable !in parts && into == null) into = fallback
    }

    /** Reads what is switched on (once), then decodes it. */
    fun read(database: TabulaDatabase?): Job {
        task?.cancel()
        isWorking = true
        val steps = steps.copy()
        return scope.launch {
            val isRead = try {
                attempt { steps.read(parts, today); true }
            } catch (failure: AISFailure) {
                show(failure)
                null
            }
            isWorking = false
            if (isRead == null) return@launch   // failed, or cut by Sign Out
            this@AISConnectModel.steps = steps
            decode(database, Page.parts)
        }.also { task = it }
    }

    /** The odd-week answer: decoded again without a request. */
    fun answer(weeks: AISWeeks, database: TabulaDatabase?) {
        this.weeks = weeks
        decode(database, Page.weeks)
    }

    /**
     * The snapshots of the answers, then the next page: the odd-week question, the subjects (grades into one of the student's timetables) or the preview.
     * [from]: the page that asked; when the student went back past it, nothing opens.
     */
    private fun decode(database: TabulaDatabase?, from: Page) {
        fun open(next: Page) { if (from in path) path = path.take(path.indexOf(from) + 1) + next }
        val decoded = try {
            steps.result(parts, weeks?.anchor, today)
        } catch (failure: AISFailure) {
            if (failure.problem != AISProblem.weekParityNeeded || from == Page.weeks) return show(failure)
            weeks = null
            return open(Page.weeks)
        } catch (_: RuntimeException) {
            return show(AISFailure(AISProblem.unexpectedAnswer))
        }
        weeks = weeks?.kept(decoded.weekTerm)
        result = decoded
        choices = emptyMap()
        planned = emptyMap()
        val into = into
        val snapshot = student
        if (snapshot == null || into == null || database == null) return open(Page.preview)
        val plan = try {
            SchoolSyncPlanner.planInto(into, null, snapshot, database.forConnecting(snapshot), confirmed = true, today = today)
        } catch (_: SchoolSyncError) {
            null   // it is said when Add is tapped
        }
        val own = MAISSubjectChoice.ownSubjects(database, into, snapshot.subjects, snapshot.scope, snapshot.source)
        unmatched = plan?.unmatchedSubjects.orEmpty().mapTo(HashSet()) { it.externalID }
        choices = MAISSubjectChoice.initial(plan?.subjectMatches.orEmpty(), emptySet(), snapshot.scope, snapshot.source).mapValues { MAISSubjectChoice.shown(it.value, own) }
        planned = choices
        open(Page.subjects)
    }

    fun open(page: Page) { path = path + page }

    fun wentBack(to: List<Page>) {
        path = to
        task?.cancel()
        isWorking = false
    }

    val lessons: SchoolSnapshot? get() = result?.timetable
    /** Grades and exam dates as they go in: switches and skipped subjects applied. */
    val student: SchoolSnapshot? get() = result?.student?.let { AISConnection.filtered(it, parts, MAISSubjectChoice.skipped(choices)) }

    /** Add as New, Replace or Add. [onConnected] only after it worked; the sheet closes then. */
    fun connect(replacing: EntityID<Timetable>?, onConnected: () -> Unit) {
        val study = steps.study
        val session = steps.session
        if (isConnecting || result == null || study == null || session == null) return
        isConnecting = true
        val student = student
        val connected = AISSync.Connected(
            university, study, steps.name, staySignedIn, parts, weeks, lessons, replacing, student, into,
            if (student == null) emptyMap() else MAISSubjectChoice.matches(choices, student.scope, student.source), MAISSubjectChoice.skipped(choices),
            choices.keys.filterTo(HashSet()) { choices[it] != planned[it] }, session,
        )
        connecting = scope.launch {
            val before = sync.connection.value
            val key = sync.connect(connected)
            if (key == null) onConnected() else {
                isDone = sync.connection.value !== before && key != "mais.error.save"
                reportFields = emptyList()
                problemKey = key
                isConnecting = false
            }
        }
    }

    fun cancel() {
        task?.cancel()
        connecting?.cancel()
        newerCookies = null
        isWorking = false
    }
}

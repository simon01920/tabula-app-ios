package sk.simondev.tabula.schoolsync

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.mais.MAISUniversity
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.schoolsync.ICSSchoolCalendarResult
import sk.simondev.tabula.core.schoolsync.SchoolSnapshot
import sk.simondev.tabula.core.schoolsync.SchoolSyncError
import sk.simondev.tabula.core.schoolsync.SchoolSyncPlanner
import sk.simondev.tabula.logic.schoolsync.EduPageWire
import sk.simondev.tabula.logic.schoolsync.MAISConnection.Part
import sk.simondev.tabula.logic.schoolsync.MAISConnection.StudentPart
import sk.simondev.tabula.logic.schoolsync.MAISProblem
import sk.simondev.tabula.logic.schoolsync.MAISRefresh
import sk.simondev.tabula.logic.schoolsync.MAISSignInPolicy
import sk.simondev.tabula.logic.schoolsync.MAISStudentConnecting
import sk.simondev.tabula.logic.schoolsync.MAISSubjectChoice
import sk.simondev.tabula.logic.schoolsync.MAISSync
import sk.simondev.tabula.logic.schoolsync.MAISTimetableConnecting
import sk.simondev.tabula.logic.schoolsync.forConnecting

// The state of the two MAIS connect sheets (SCHOOL_SYNC_MAIS §4): the pure steps plus what the pages choose. One operation at a time; Back and Cancel stop it.
// They live as long as the sheet and nothing of them is saved, so a killed process forgets the session too.

/** A: the portal's pickers → groups in the file → preview. */
class MAISTimetableModel(private val sync: MAISSync, university: MAISUniversity, wire: EduPageWire, val today: LocalDate, private val scope: CoroutineScope) {
    var steps by mutableStateOf(MAISTimetableConnecting(university, wire = wire, pause = sync.pause))
        private set
    /** The first page reached (unknown until the portal answered). */
    var root by mutableStateOf<MAISTimetableConnecting.Page?>(null)
        private set
    var path by mutableStateOf(emptyList<MAISTimetableConnecting.Page>())
        private set
    var isWorking by mutableStateOf(false)
        private set
    /** Add or Replace is being applied; Cancel stops it before the change is applied. */
    var isConnecting by mutableStateOf(false)
        private set
    var problemKey by mutableStateOf<String?>(null)
    /** The preview of the chosen groups, read once when the preview page opens. */
    var preview by mutableStateOf<ICSSchoolCalendarResult?>(null)
        private set
    private var task: Job? = null
    private var connecting: Job? = null

    /** Runs one step from [page] (null = before the first page) and shows the page it reaches; after an error the page stays. */
    fun run(page: MAISTimetableConnecting.Page?, operation: suspend MAISTimetableConnecting.() -> Unit): Job {
        task?.cancel()
        isWorking = true
        problemKey = null
        val copy = steps.copy()
        return scope.launch {
            val isDone = try {
                sync.steps { copy.operation(); true }
            } catch (error: MAISProblem.Failed) {
                problemKey = error.problem.l10nKey
                null
            }
            isWorking = false
            if (isDone == null) return@launch   // failed, or cut by Remove
            steps = copy
            advance(page)
        }.also { task = it }
    }

    /** A step without a request. */
    fun change(page: MAISTimetableConnecting.Page?, change: MAISTimetableConnecting.() -> Unit) {
        steps = steps.copy().apply(change)
        advance(page)
    }

    private fun advance(page: MAISTimetableConnecting.Page?) {
        val reached = steps.page ?: return
        if (root == null) {
            root = reached
            return
        }
        val kept = path.take(path.indexOf(page) + 1)
        path = if (reached == (page ?: root)) kept else kept + reached
    }

    /** The user went back to an earlier page: what still runs belongs to the page that is gone. */
    fun wentBack(to: List<MAISTimetableConnecting.Page>) {
        path = to
        task?.cancel()
        isWorking = false
    }

    /** The groups inside the file. */
    fun choose(groups: Set<String>) { steps = steps.copy().apply { fileGroups = groups } }

    fun loadPreview(database: TabulaDatabase?) {
        preview = try { steps.preview(steps.name, today, database = database) } catch (_: MAISProblem.Failed) { null }
    }

    /** Add as New, or Replace. [onConnected] only after it worked; the sheet closes then. */
    fun connect(replacing: EntityID<Timetable>?, onConnected: () -> Unit) {
        val preview = preview
        if (isConnecting || preview == null) return
        isConnecting = true
        val result = MAISSync.TimetableConnected(steps.university, steps.choice, steps.labels.values.toList(), steps.name, preview.snapshot, preview.plannerPrevious)
        connecting = scope.launch {
            val key = sync.connectTimetable(result, replacing)
            if (key == null) onConnected() else {
                problemKey = key
                isConnecting = false
            }
        }
    }

    fun cancel() {
        task?.cancel()
        connecting?.cancel()
        isWorking = false
    }
}

/** B: the university's sign-in page → "Is this you?" → where it goes and what → subjects → preview. [again]: Sign In on the connection. */
class MAISStudentModel(
    private val sync: MAISSync, val university: MAISUniversity, private val wire: EduPageWire, val today: LocalDate, val again: Boolean, into: EntityID<Timetable>?,
    private val scope: CoroutineScope,
) {
    enum class Page { confirm, target, subjects, preview }

    private fun steps() = MAISStudentConnecting(university, wire, sync.pause)

    var steps by mutableStateOf(steps())
        private set
    var path by mutableStateOf(emptyList<Page>())
        private set
    var isWorking by mutableStateOf(false)
        private set
    var isConnecting by mutableStateOf(false)
        private set
    var problemKey by mutableStateOf<String?>(null)
    /** The address of the page shown. */
    var address by mutableStateOf<String?>(null)
    /** Another number is another web view, with everything of the one before deleted (signed out). */
    var webView by mutableIntStateOf(0)
        private set
    /** The sign-in page could not be loaded, or went to another site: Try Again takes its place. */
    var hasFailed by mutableStateOf(false)
        private set
    var staySignedIn by mutableStateOf(false)
    var parts by mutableStateOf(Part.entries.toSet())
    var into by mutableStateOf(into)
    var read by mutableStateOf<MAISRefresh.StudentResult?>(null)
        private set
    var unmatched by mutableStateOf(emptySet<String>())
        private set
    var choices by mutableStateOf(emptyMap<String, MAISSubjectChoice>())
    /** The choices as planned, before the student changed any. */
    private var planned = emptyMap<String, MAISSubjectChoice>()
    private var task: Job? = null
    private var connecting: Job? = null
    /** Everything is in, only the session could not be kept: after the message the sheet closes. */
    var isDone = false
        private set
    /** Cookies of a page that finished while a check ran: checked when it ends, so a finished sign-in is never lost. */
    private var newerCookies: List<MAISSignInPolicy.Cookie>? = null

    /**
     * The web view finished a student page: prove the session (the newest cookies win), then "Is this you?", or for Sign In on the connection a refresh of the
     * grades only. Any problem shows its message and a fresh, empty sign-in page.
     */
    fun offer(cookies: List<MAISSignInPolicy.Cookie>, onFinish: () -> Unit): Job? {
        if (steps.owner != null) return null
        if (isWorking) {
            newerCookies = cookies
            return null
        }
        isWorking = true
        problemKey = null
        return scope.launch {
            val found = try { proved(cookies) } catch (error: MAISProblem.Failed) { return@launch startAgain(error.problem.l10nKey) }
            newerCookies = null
            if (found == null) {   // not signed in yet: the page stays
                isWorking = false
                return@launch
            }
            steps = found
            val key = if (again) sync.signedInAgain(found.session!!) else null
            if (key != null) return@launch startAgain(key)
            isWorking = false
            if (again) onFinish() else path = listOf(Page.confirm)
        }.also { task = it }
    }

    private suspend fun proved(first: List<MAISSignInPolicy.Cookie>): MAISStudentConnecting? {
        var cookies: List<MAISSignInPolicy.Cookie>? = first
        while (cookies != null) {
            val steps = steps()
            val offered = cookies
            newerCookies = null
            if (sync.steps { steps.signedIn(offered) } ?: return null) return steps
            cookies = newerCookies
        }
        return null
    }

    private fun startAgain(problem: String) {
        signInAgain()
        problemKey = problem
    }

    /** "No, sign in again", and after a problem: an empty sign-in page, signed out. */
    fun signInAgain() {
        task?.cancel()
        isWorking = false
        steps = steps()
        read = null
        path = emptyList()
        newerCookies = null
        address = null
        hasFailed = false
        webView += 1
    }

    /** The sign-in page went to another site ([isGone]: and is lost). */
    fun refused(decision: MAISSignInPolicy.Navigation, isGone: Boolean) {
        val key = if (decision == MAISSignInPolicy.Navigation.signInElsewhere) MAISProblem.otherSignInSite.l10nKey else "mais.signIn.elsewhere"
        problemKey = key
        if (isGone) hasFailed = true   // a new page opens only when the student asks for it, so nothing can go round in circles
    }

    fun pageFailed() {
        if (steps.owner != null) return
        hasFailed = true
        problemKey = MAISProblem.unreachable.l10nKey
    }

    /** Reads grades and exam dates once, then plans where each subject goes (nothing is written yet). */
    fun readAndPlan(database: TabulaDatabase?): Job? {
        val owner = steps.owner
        val session = steps.session
        val into = into
        if (owner == null || into == null || database == null) return null
        task?.cancel()
        isWorking = true
        problemKey = null
        return scope.launch {
            val answer = try {
                sync.steps { MAISRefresh.student(university, owner, null, wire, session, today, sync.pause) }
            } catch (error: MAISProblem.Failed) {
                problemKey = error.problem.l10nKey
                null
            }
            isWorking = false
            if (answer == null) return@launch
            val plan = try {
                SchoolSyncPlanner.planInto(into, null, answer.snapshot, database.forConnecting(answer.snapshot), confirmed = true, today = today)
            } catch (_: SchoolSyncError) {
                null   // it is said when Add is tapped
            }
            val own = MAISSubjectChoice.ownSubjects(database, into, answer.snapshot.subjects, answer.snapshot.scope)
            read = answer
            unmatched = plan?.unmatchedSubjects.orEmpty().mapTo(HashSet()) { it.externalID }
            choices = MAISSubjectChoice.initial(plan?.subjectMatches.orEmpty(), emptySet(), answer.snapshot.scope).mapValues { MAISSubjectChoice.shown(it.value, own) }
            planned = choices
            if (path.lastOrNull() == Page.target) path = path + Page.subjects   // still on the page that asked
        }.also { task = it }
    }

    fun open(page: Page) { path = path + page }

    fun wentBack(to: List<Page>) {
        path = to
        task?.cancel()
        isWorking = false
    }

    /** What goes in: switches and skipped subjects applied. */
    val snapshot: SchoolSnapshot? get() = read?.let { StudentPart.filtered(it.snapshot, parts, MAISSubjectChoice.skipped(choices)) }

    fun connect(onConnected: () -> Unit) {
        val snapshot = snapshot
        val owner = steps.owner
        val session = steps.session
        val into = into
        if (isConnecting || snapshot == null || owner == null || session == null || into == null) return
        isConnecting = true
        val result = MAISSync.StudentConnected(
            university, owner, parts, staySignedIn, into, MAISSubjectChoice.matches(choices, snapshot.scope), MAISSubjectChoice.skipped(choices),
            choices.keys.filterTo(HashSet()) { choices[it] != planned[it] }, snapshot, session,
        )
        connecting = scope.launch {
            val key = sync.connectStudent(result)
            if (key == null) onConnected() else {
                isDone = key == "mais.error.keychain"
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

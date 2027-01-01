package sk.simondev.tabula.schoolsync

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.edupage.EduPageError
import sk.simondev.tabula.core.edupage.EduPageSchool
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.logic.schoolsync.EduPageConnecting
import sk.simondev.tabula.logic.schoolsync.EduPageConnection
import sk.simondev.tabula.logic.schoolsync.EduPageFlow
import sk.simondev.tabula.logic.schoolsync.EduPageFlow.Step
import sk.simondev.tabula.logic.schoolsync.EduPageSync
import sk.simondev.tabula.logic.schoolsync.EduPageWire

/** Where the connect sheet starts. */
sealed interface EduPageStart {
    data object New : EduPageStart
    /** "My school needs sign-in" straight away (the school field sits on the sign-in page). */
    data object SignInFirst : EduPageStart
    /** Sign In on a connection (grades, a private school, a dead session): the class and groups stay chosen. */
    class SignIn(val connection: EduPageConnection) : EduPageStart
    /** Change Class: the class list again. */
    class ChangeClass(val connection: EduPageConnection, val session: EduPageSecret?) : EduPageStart
    /** Groups gone, or Choose Groups: the class stays, the groups are asked again. */
    class Groups(val connection: EduPageConnection, val session: EduPageSecret?) : EduPageStart
}

/**
 * The state of the EduPage connect sheet: the pure steps plus what the pages type. One operation at a time; Back, Cancel and typing another school stop
 * it. Lives as long as the sheet ([scope]); nothing of it is saved, so a killed process forgets the password too.
 */
class EduPageConnectModel(private val sync: EduPageSync, wire: EduPageWire, val today: LocalDate, start: EduPageStart, private val scope: CoroutineScope) {
    var steps by mutableStateOf(
        when (start) {
            EduPageStart.New -> EduPageConnecting(wire)
            EduPageStart.SignInFirst -> EduPageConnecting(wire, EduPageFlow().startSignIn())
            is EduPageStart.SignIn -> EduPageConnecting(wire, start.connection.run { EduPageFlow(school, selection, parts) }.startSignIn())
            is EduPageStart.ChangeClass -> start.connection.run { EduPageConnecting(wire, EduPageFlow(school, null, parts), start.session, account) }
            // The current groups stay chosen; groups that are gone are asked again by the flow itself.
            is EduPageStart.Groups -> start.connection.run { EduPageConnecting(wire, EduPageFlow(school, selection, parts), start.session, account) }
        },
    )
        private set
    val root: Step = if (start is EduPageStart.SignInFirst || start is EduPageStart.SignIn) Step.SignIn else Step.School
    var path by mutableStateOf(emptyList<Step>())
        private set
    var isWorking by mutableStateOf(false)
        private set
    /** Add or Replace is being applied; Cancel stops it before the change is applied. */
    var isConnecting by mutableStateOf(false)
        private set
    var problemKey by mutableStateOf<String?>(null)
    var preview by mutableStateOf<EduPageConnecting.Preview?>(null)
        private set
    var name by mutableStateOf("")
    var password by mutableStateOf("")
    var staySignedIn by mutableStateOf(false)
    var code by mutableStateOf("")
    var emailCodeSent by mutableStateOf(false)
        private set
    private var task: Job? = null
    private var connecting: Job? = null

    val flow: EduPageFlow get() = steps.flow
    val top: Step get() = path.lastOrNull() ?: root

    /** The steps without a request. */
    private fun edit(change: EduPageConnecting.() -> Unit) { steps = steps.copy().apply(change) }
    fun editFlow(change: (EduPageFlow) -> EduPageFlow) = edit { flow = change(flow) }

    /** Runs one step from page [from] (null = the first page) and shows the page the flow reaches; [then] only when it was not stopped. */
    fun run(from: Step?, then: () -> Unit = {}, operation: suspend EduPageConnecting.() -> Unit): Job {
        task?.cancel()
        isWorking = true
        problemKey = null
        val copy = steps.copy()
        return scope.launch {
            val isDone = sync.steps { copy.operation(); true }
            isWorking = false
            if (isDone == null) return@launch   // cut by Remove
            steps = copy
            problemKey = copy.error?.l10nKey
            then()
            // Gone groups are asked again; after any other error the page stays.
            if (copy.error == null || copy.error == EduPageError.GroupsChanged) advance(from)
        }.also { task = it }
    }

    /** A step without a request (choosing a class). */
    fun change(from: Step?, change: (EduPageFlow) -> EduPageFlow) {
        editFlow(change)
        problemKey = flow.error?.l10nKey
        advance(from)
    }

    private fun advance(from: Step?) {
        val reached = flow.step
        if (reached == Step.Preview && from != Step.Preview) preview = null   // groups or sign-in changed: read the preview again
        val kept = path.take(path.indexOf(from) + 1)
        path = if (reached == (from ?: root)) kept else kept + reached
    }

    /** The user went back to an earlier page: what still runs belongs to the page that is gone. */
    fun wentBack(to: List<Step>) {
        path = to
        stop()
    }

    private fun stop() {
        task?.cancel()
        isWorking = false
    }

    fun cancel() {
        stop()
        connecting?.cancel()
        password = ""
    }

    // School

    /** Another address: a search still running, or its result, belongs to the one before. */
    fun typeSchool(text: String) {
        stop()
        edit {
            flow = flow.withSchoolInput(text)
            clearFound()
        }
    }

    fun openSchool(from: Step?) = run(from) { openSchool(today) }

    /** A tap on a found school. On the sign-in page only the field changes: then Sign In goes to that school. */
    fun choose(school: EduPageSchool, from: Step?) {
        if (flow.step == Step.SignIn) typeSchool(school.subdomain) else run(from) { choose(school, today) }
    }

    // Sign-in

    fun signIn(from: Step?): Job? {
        if (isWorking || name.isBlank() || password.isEmpty()) return null
        val name = name.trim()
        val secret = EduPageSecret(password)
        password = ""   // the field never keeps it
        emailCodeSent = false
        edit { keepsLogin = staySignedIn }   // without "Stay signed in" the password goes right after the sign-in
        return run(from) { signIn(name, secret) }
    }

    fun waitForConfirmation(from: Step?) = run(from) { waitForConfirmation() }

    fun sendEmailCode(from: Step?) {
        var wait: Int? = null
        run(from, then = {
            if (wait == null) emailCodeSent = steps.error == null
            else {
                problemKey = "edupage.twoFactor.wait"   // the user taps again later; until then the app may still confirm
                waitForConfirmation(from)
                problemKey = "edupage.twoFactor.wait"
            }
        }) { wait = sendEmailCode() }
    }

    fun confirmCode(from: Step?) {
        val typed = code
        code = ""
        run(from) { confirm(typed) }
    }

    // Preview

    fun loadPreview(from: Step?) {
        var read: EduPageConnecting.Preview? = null
        run(from, then = { preview = read }) { read = preview(today) }
    }

    /** Add as New, or Replace. [onConnected] only after it worked; the sheet closes then. */
    fun connect(replacing: EntityID<Timetable>?, onConnected: () -> Unit) {
        val result = preview?.let { steps.connected(it.snapshot) }
        if (isConnecting || result == null) return
        isConnecting = true
        connecting = scope.launch {
            val key = sync.connect(result, replacing)
            if (key == null) onConnected() else {
                problemKey = key
                isConnecting = false
            }
        }
    }
}

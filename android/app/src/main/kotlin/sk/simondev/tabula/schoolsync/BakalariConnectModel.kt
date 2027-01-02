package sk.simondev.tabula.schoolsync

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import sk.simondev.tabula.core.bakalari.BakalariError
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.logic.schoolsync.BakalariConnecting
import sk.simondev.tabula.logic.schoolsync.BakalariConnecting.Step
import sk.simondev.tabula.logic.schoolsync.BakalariConnection
import sk.simondev.tabula.logic.schoolsync.BakalariSync
import sk.simondev.tabula.logic.schoolsync.BakalariWire

/** Where the connect sheet starts. */
sealed interface BakalariStart {
    data object New : BakalariStart
    /** Change Class: the class list of the connection's school. */
    class ChangeClass(val connection: BakalariConnection) : BakalariStart
    /** Groups gone, or Choose Groups: the class stays, the groups are asked again. */
    class Groups(val connection: BakalariConnection) : BakalariStart
    /** "Which class are you in now?" answered with [classID]: that class, then the ordinary groups, preview and Add. */
    class Answer(val connection: BakalariConnection, val classID: String) : BakalariStart
}

/** The state of the Bakaláři connect sheet: the pure steps plus what the pages show. One operation at a time; Back and Cancel stop it. Lives as long as the sheet ([scope]). */
class BakalariConnectModel(private val sync: BakalariSync, wire: BakalariWire, val today: LocalDate, private val start: BakalariStart, private val scope: CoroutineScope) {
    var steps by mutableStateOf(
        when (start) {
            BakalariStart.New -> BakalariConnecting(wire)
            is BakalariStart.ChangeClass -> steps(wire, start.connection, keepsClass = false)
            is BakalariStart.Groups -> steps(wire, start.connection, keepsClass = true)
            is BakalariStart.Answer -> steps(wire, start.connection, keepsClass = true)
        },
    )
        private set
    val root: Step = if (start == BakalariStart.New) Step.Town else Step.ChooseClass
    var path by mutableStateOf(emptyList<Step>())
        private set
    var isWorking by mutableStateOf(false)
        private set
    /** Add or Replace is being applied; Cancel stops it before the change is applied. */
    var isConnecting by mutableStateOf(false)
        private set
    var problemKey by mutableStateOf<String?>(null)
    var preview by mutableStateOf<BakalariConnecting.Preview?>(null)
        private set
    private var task: Job? = null
    private var connecting: Job? = null

    val top: Step get() = path.lastOrNull() ?: root

    /** The first page's request; also its Try Again. */
    fun load(): Job = run(null) {
        when (start) {
            BakalariStart.New -> loadTowns()
            is BakalariStart.Answer -> resume(today, start.classID)
            else -> resume(today)
        }
    }

    /** Runs one step from page [from] (null = the first page) and shows the page the steps reach. */
    fun run(from: Step?, operation: suspend BakalariConnecting.() -> Unit): Job {
        task?.cancel()
        isWorking = true
        problemKey = null
        val copy = steps.copy()
        return scope.launch {
            val isDone = sync.steps { copy.operation(); true }
            isWorking = false
            if (isDone == null) return@launch   // cut by Remove
            copy.townSearch = steps.townSearch   // typed while the towns were loading
            steps = copy
            advance(from)
        }.also { task = it }
    }

    /** A step without a request (groups, week, the address page). */
    fun change(from: Step?, change: BakalariConnecting.() -> Unit) {
        problemKey = null
        edit(change)
        advance(from)
    }

    /** What is typed or picked on a page. */
    fun edit(change: BakalariConnecting.() -> Unit) { steps = steps.copy().apply(change) }

    private fun advance(from: Step?) {
        val error = steps.error
        if (error != null && error !in BakalariConnecting.closing) {
            problemKey = error.l10nKey
            return   // the page stays
        }
        val reached = steps.step
        if (reached == Step.Preview && from != Step.Preview) preview = null   // groups or week changed: the preview is made again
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
    }

    fun makePreview() {
        problemKey = null
        try { preview = steps.preview(today) } catch (error: BakalariError) { problemKey = error.l10nKey }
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

    private companion object {
        /** [BakalariConnection.Problem.classChanged]: picking the class of the same ID is the answer that it is still the user's. */
        fun steps(wire: BakalariWire, connection: BakalariConnection, keepsClass: Boolean) = BakalariConnecting(
            wire, connection.school, connection.schoolName, connection.selection.takeIf { keepsClass }, connection.selection,
            asksClass = connection.status.problem == BakalariConnection.Problem.classChanged,
        )
    }
}

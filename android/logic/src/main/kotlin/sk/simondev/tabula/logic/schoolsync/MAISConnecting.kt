package sk.simondev.tabula.logic.schoolsync

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.mais.*
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.schoolsync.ICSSchoolCalendar
import sk.simondev.tabula.core.schoolsync.ICSSchoolCalendarResult
import sk.simondev.tabula.core.schoolsync.SchoolSnapshot
import sk.simondev.tabula.core.support.sortedCanonically
import sk.simondev.tabula.core.support.trimBlank

// Which MAIS request follows which answer, for the connect sheets and the refresh (docs/specs/SCHOOL_SYNC_MAIS.md §1, §2), on top of the core's flows. The
// functions change these objects and throw `MAISProblem.Failed`; a caller that may be cancelled works on a `copy` and keeps it only when the step ended.

/** A: the public timetable. Faculty → term → programme → year → portal groups (as the portal asks) → groups in the file → preview. */
class MAISTimetableConnecting(
    val university: MAISUniversity, choice: MAISChoice = MAISChoice(), private val wire: EduPageWire, private val pause: Duration = 250.milliseconds,
) {
    sealed interface Page {
        data class Step(val step: MAISStep) : Page
        data object FileGroups : Page
        data object Preview : Page
    }

    private var flow = MAISTimetableFlow(university, choice)
    private var client: MAISClient? = null
    /** The page reached last; null before the first answer. */
    var page: Page? = null
        private set
    var options: Map<MAISStep, List<MAISOption>> = emptyMap()
        private set
    /** What the portal had selected on the page that asked (the groups page starts with it). */
    var selected: Map<MAISStep, List<String>> = emptyMap()
        private set
    /** The labels of the values chosen on a page (for the name and Settings; steps chosen without asking have none), in step order. */
    var labels: Map<MAISStep, String> = emptyMap()
        private set
    var calendar: ICSSchoolCalendar? = null
        private set
    var levels: MAISGroupLevels? = null
        private set
    /** Groups chosen in the file, one or more per level of [levels]. */
    var fileGroups: Set<String> = choice.fileGroups.orEmpty().toSet()

    fun copy() = MAISTimetableConnecting(university, wire = wire, pause = pause).also {
        it.flow = flow.copy()
        it.client = client
        it.page = page
        it.options = options
        it.selected = selected
        it.labels = labels
        it.calendar = calendar
        it.levels = levels
        it.fileGroups = fileGroups
    }

    /** The choice to keep with the connection (file groups included). */
    val choice: MAISChoice get() = flow.choice.copy(fileGroups = if (fileGroups.isEmpty()) null else fileGroups.sortedCanonically())

    /** Every level with groups has one chosen. */
    val hasFileGroups: Boolean
        get() = levels?.let { levels -> listOf(levels.studyGroups, levels.subgroups).all { level -> level.isEmpty() || level.any { it in fileGroups } } } ?: true

    /** The timetable's name: programme and term as the portal names them, else the university. */
    val name: String get() = listOfNotNull(labels[MAISStep.programme], labels[MAISStep.term]).joinToString(" · ").ifEmpty { university.name }

    /** The first page (a new session). */
    suspend fun start() {
        client = MAISClient(university.portal ?: "https://invalid.invalid/", wire, pause = pause)
        run(MAISProblem.mapping { flow.start() })
    }

    /**
     * A value picked on the page of [step]. On the page the portal is at, the form is posted on; on an earlier page (after Back) the flow starts again with the
     * values before it, so the server's page state always matches what is shown.
     */
    suspend fun choose(step: MAISStep, values: List<String>) {
        val chosen = options[step].orEmpty().filter { it.value in values }.joinToString(", ") { it.label }
        labels = (labels.filterKeys { it < step } + (step to chosen)).filterValues { it.isNotEmpty() }
        calendar = null
        levels = null
        if (page == Page.Step(step) && flow.step == step) return run(MAISProblem.mapping { flow.choose(values) })
        val before = flow.choice
        fun kept(earlier: MAISStep, value: String?) = if (earlier < step) value else if (earlier == step) values.firstOrNull() else null
        fileGroups = emptySet()
        flow = MAISTimetableFlow(
            university,
            MAISChoice(
                kept(MAISStep.faculty, before.faculty), kept(MAISStep.term, before.term), kept(MAISStep.programme, before.programme), kept(MAISStep.year, before.year),
                groups = values.takeIf { step == MAISStep.groups },
            ),
        )
        start()
    }

    private suspend fun run(first: MAISRequest) {
        val client = client ?: throw MAISProblem.Failed(MAISProblem.pageChanged)
        var request = first
        while (true) {
            val response = client.send(request)
            when (val state = MAISProblem.mapping { flow.read(response) }) {
                is MAISFlowState.Send -> request = state.request
                is MAISFlowState.Ask -> {
                    options = options + (state.step to state.options)
                    selected = selected + (state.step to state.selected)
                    page = Page.Step(state.step)
                    return
                }
                is MAISFlowState.Calendar -> {
                    val read = MAISProblem.mapping { MAISCalendar.read(state.data.bytes) }
                    val found = MAISCalendar.groups(read, flow.choice)
                    calendar = read
                    levels = found
                    fileGroups = fileGroups intersect (found.studyGroups + found.subgroups).toSet()
                    page = if (found.isEmpty) Page.Preview else Page.FileGroups
                    return
                }
            }
        }
    }

    /** The file groups are chosen: on to the preview. */
    fun confirmFileGroups() { if (hasFileGroups) page = Page.Preview }

    /**
     * The snapshot of the export with the chosen groups. [previous]: the connection's last one; [database] only when there is none (a second phone or a
     * reinstall recognises the stored lessons). Give the planner the result's `plannerPrevious`.
     */
    fun preview(name: String, today: LocalDate, previous: SchoolSnapshot? = null, database: TabulaDatabase? = null): ICSSchoolCalendarResult {
        val calendar = calendar ?: throw MAISProblem.Failed(MAISProblem.pageChanged)
        // Lessons the student deleted count as there, so they are recognised and stay deleted.
        val known = database?.forReader(choice.scope(university, MAISConnection.timetableKey), MAISConnection.source)
        return MAISProblem.mapping { MAISCalendar.snapshot(calendar, university, choice, MAISConnection.timetableKey, name, today, previous, known) }
    }

    override fun toString(): String = "MAISTimetableConnecting(${university.id}, $page)"
}

/**
 * B: grades and exam dates after sign-in. The web view hands over its cookies; a read of the home page proves the session and brings the name MAIS shows,
 * which the student confirms ("Is this you?") before anything is read.
 */
class MAISStudentConnecting(val university: MAISUniversity, private val wire: EduPageWire, private val pause: Duration = 250.milliseconds) {
    var session: EduPageSecret? = null
        private set
    /** The name in the signed-in bar, to confirm. */
    var owner: String? = null
        private set

    /**
     * The web view finished a student page. True when the session works and the page names someone; false = not signed in yet (keep the web view). A
     * signed-in page without a name is `pageChanged`, never silence. One request, the listed home page (S4).
     */
    suspend fun signedIn(cookies: List<MAISSignInPolicy.Cookie>): Boolean {
        val student = university.student ?: return false
        val cookie = MAISSignInPolicy.session(cookies, university) ?: return false
        val request = MAISRequest(
            "GET", MAISUniversity.page(student, "home.mais?site_preference=normal&lang=sk"), mapOf("Accept" to "text/html", "Accept-Language" to "sk,en;q=0.8"),
        )
        val access = MAISStudentAccess(university)
        MAISProblem.mapping { access.check(request) }
        val client = MAISClient(student, wire, cookie, pause)
        val response = client.send(request)
        if (MAISStudentAccess.isSignedOut(response)) return false
        MAISProblem.mapping { access.check(response) }
        owner = MAISStudentReader.owner(response.body.bytes)?.trimBlank()?.ifEmpty { null } ?: throw MAISProblem.Failed(MAISProblem.pageChanged)
        session = client.session
        return true
    }

    /** "No, sign in again": the session and the name go. */
    fun forget() {
        session = null
        owner = null
    }

    override fun toString(): String = "MAISStudentConnecting(${university.id})"
}

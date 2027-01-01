package sk.simondev.tabula.core.mais

import java.net.URI
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.*

// After sign-in (SCHOOL_SYNC_MAIS §2), on the pages seen at one university on 2027-01-01 (normal layout, Slovak): the home page, "Moje
// predmety" (subjects and grades, one page per term), the grade detail of a subject, "Moje termíny" and its iCal export (the exam dates the
// student is signed up for). Read only: every request is checked against a fixed list. "Prihlás" / "Odhlás" change real exam registrations;
// nothing that could do that is ever requested.

/** A student page Tabula may request, under the university's `student` address. */
enum class MAISStudentPage(val path: String) {
    /** Start page; the first GET switches the session to the normal layout in Slovak. */
    home("home.mais"),
    /** Menu entry "Moje štúdium" (`smi` from the menu); redirects to [grades]. */
    studies("mojeStudium.mais"),
    /** Subjects and grades of one term; POST with `oarksId` switches the term. */
    grades("mojePredmetyStudia.mais"),
    /** Grade detail of one subject: POST `id` from the grades page. A view, changes nothing. */
    gradeDetail("hodnoteniePredmetuStudia.mais"),
    /** "Moje termíny" (`smi` from the menu). Has sign-off buttons: only read. */
    exams("termin/mojeTerminy.mais"),
    /** "Export do iCal" of the exam page: POST with an empty body. */
    examCalendar("tlacKalendar.mais"),
}

/**
 * The fixed list of requests (S4). The values a request may carry (`smi`, term and detail IDs) must come from pages read in the same run; the flow
 * records them as it reads. The functions throw [MAISError].
 */
class MAISStudentAccess(val university: MAISUniversity) {
    internal val menu = HashMap<MAISStudentPage, String>()
    internal var detailIDs: Set<String> = emptySet()
    internal var terms: Set<String> = emptySet()
    /** Names of the other controls of the term form (sent as the page's own form sends them). */
    internal var termFields: Set<String> = emptySet()

    /** The menu values and page IDs it learned stay out of logs. */
    override fun toString(): String = "MAISStudentAccess(${university.id})"

    internal fun url(page: MAISStudentPage, query: String? = null): String =
        MAISUniversity.page(university.student ?: throw MAISError.NotSupportedYet, page.path) + if (query == null) "" else "?$query"

    /** The page an address names (exact path, no `;`, `%`, fragment, user or port), else null. */
    internal fun page(url: URI?): MAISStudentPage? {
        val student = university.student ?: return null
        if (url == null || !MAISUniversity.isOnHost(url, of = student) || url.rawFragment != null) return null
        val path = url.rawPath.orEmpty()
        val base = MAISUniversity.parse(student)!!.rawPath.removeSuffix("/") + "/"
        if (!path.startsWith(base) || ';' in path || '%' in path) return null
        return MAISStudentPage.entries.firstOrNull { it.path == path.substring(base.length) }
    }

    /** Refuses everything but the listed requests; the flow calls it before every request it returns. */
    fun check(request: MAISRequest) {
        val url = MAISUniversity.parse(request.url)
        val page = page(url) ?: throw MAISError.NotAllowed
        val query = url!!.rawQuery
        val text = ImportText.fold((listOf(request.url) + request.form.flatMap { listOf(it.name, it.value) }).joinToString(" "))
        if (forbidden.any { it in text }) throw MAISError.NotAllowed
        val form = request.form
        val isAllowed = when (request.method to page) {
            "GET" to MAISStudentPage.home -> form.isEmpty() && (query == null || query == layoutQuery)
            "GET" to MAISStudentPage.studies, "GET" to MAISStudentPage.exams -> form.isEmpty() && isID(menu[page]) && query == "smi=" + menu[page]
            "GET" to MAISStudentPage.grades -> form.isEmpty() && query == null
            "POST" to MAISStudentPage.grades ->
                query == null && form.filter { it.name == "oarksId" }.singleOrNull()?.value in terms && form.all { it.name == "oarksId" || it.name in termFields }
            "POST" to MAISStudentPage.gradeDetail ->
                query == null && form.singleOrNull()?.let { it.name == "id" && isID(it.value) && it.value in detailIDs } == true
            "POST" to MAISStudentPage.examCalendar -> query == null && form.isEmpty()
            else -> false
        }
        if (!isAllowed) throw MAISError.NotAllowed
    }

    /** Reads a page answer: `NotAllowed` from elsewhere, `SessionExpired` when the sign-in has ended, `Maintenance` for 503. */
    fun check(response: MAISResponse) {
        if (!MAISUniversity.isOnHost(MAISUniversity.parse(response.url), of = university.student)) throw MAISError.NotAllowed
        if (isSignedOut(response)) throw MAISError.SessionExpired
        if (response.status == 503) throw MAISError.Maintenance
        if (response.status !in 200..399) throw MAISError.Unavailable
        if (response.body.count > HTML.maxBytes) throw MAISError.TooLarge
    }

    companion object {
        /**
         * The first request asks for the normal layout in Slovak; both stay in the session. Slovak keeps the readers independent of the student's
         * language (the headers are checked too).
         */
        internal const val layoutQuery = "site_preference=normal&lang=sk"
        /** Words that name registering, signing off or enrolling (folded): refused anywhere in a request, whatever the list says. */
        private val forbidden = listOf("prihlas", "odhlas", "terminid", "predmetid", "zapis", "uloz", "logout")
        private val markers = listOf("j_password", "login/authenticate.mais")

        /** A number the pages use as an ID: 1–12 ASCII digits. */
        internal fun isID(text: String?): Boolean = text != null && text.length in 1..12 && text.all { it in '0'..'9' }

        /** The sign-in page instead of the asked one (a redirect to it, its form), or 401/403. */
        fun isSignedOut(response: MAISResponse): Boolean {
            val path = MAISUniversity.parse(response.url)?.path.orEmpty().lowercase()
            if (response.status == 401 || response.status == 403 || path.endsWith("/login.mais") || "/login/" in path) return true
            if (response.status in 300..399 && response.location?.lowercase()?.contains("login") == true) return true
            val page = String(response.body.bytes, Charsets.ISO_8859_1)
            return markers.any { it in page }
        }
    }
}

/** What the flow wants next. */
sealed interface MAISStudentState {
    /** Send this (one at a time) and give the answer to `read`. The transport does not follow redirects. */
    data class Send(val request: MAISRequest) : MAISStudentState
    data class Done(val result: MAISStudentResult) : MAISStudentState
}

/**
 * One refresh of grades and exam dates as pure state (stateful, like [MAISTimetableFlow]: one run, one thread; the functions throw [MAISError]):
 * 1. GET `home.mais?site_preference=normal&lang=sk`: owner check, menu (`smi` of "Moje štúdium" and "Moje termíny").
 * 2. GET `mojeStudium.mais?smi=` → 302 → GET `mojePredmetyStudia.mais`: the current term's subjects and grades.
 * 3. POST `mojePredmetyStudia.mais` with each other `oarksId` of the page's term picker (at most [maxTerms] terms in all).
 * 4. POST `hodnoteniePredmetuStudia.mais` `id=` for each subject whose final grade is new or changed against `previous` (at most [maxDetails]):
 *    the date and the partial grades.
 * 5. GET `termin/mojeTerminy.mais?smi=` (owner check), then POST `tlacKalendar.mais` (empty): the signed-up exam dates.
 *
 * [owner]: the student's name as the pages show it, confirmed when connecting (`MAISStudentReader.owner`). `previous`: the last stored snapshot of
 * this connection; a final grade it has with the same value is not asked for again.
 */
class MAISStudentFlow(university: MAISUniversity, private val owner: String, previous: SchoolSnapshot?, private val today: LocalDate) {
    internal val access = MAISStudentAccess(university)
    private val previous: List<SchoolGrade> = previous?.grades?.items.orEmpty()
    private val previousSubjects: List<SchoolSubject> = previous?.subjects.orEmpty()
    private val termsRead = HashSet<String>()
    private var phase = Phase.home
    private var sent = 0
    private var redirects = 0
    private var termForm: HTML.Form? = null
    private val termQueue = ArrayDeque<String>()
    private var expectedTerm: String? = null
    private val rows = ArrayList<MAISGradeRow>()
    private val detailQueue = ArrayDeque<Int>()
    /** Rows whose new grade waits for the next run (over [maxDetails], or a broken detail page). */
    private val deferred = HashSet<Int>()
    private var detailRow = 0
    private val details = HashMap<Int, MAISGradeDetail>()
    private var leftOut = 0

    private enum class Phase { home, studies, grades, detail, exams, calendar, done }

    /** Names, IDs and pages stay out of logs. */
    override fun toString(): String = "MAISStudentFlow(${access.university.id}, $phase)"

    fun start(): MAISRequest {
        if (access.university.student == null) throw MAISError.NotSupportedYet
        if (MAISStudentReader.nameWords(owner).size < 2) throw MAISError.NotYourData
        phase = Phase.home
        return checked(MAISRequest.get(access.url(MAISStudentPage.home, MAISStudentAccess.layoutQuery)))
    }

    private fun checked(request: MAISRequest): MAISRequest {
        access.check(request)
        sent += 1
        if (sent > maxRequests) throw MAISError.PageChanged
        return request
    }

    private fun send(request: MAISRequest) = MAISStudentState.Send(checked(request))

    /** A redirect to exactly [page] (no query) is followed; anything else is refused. */
    private fun follow(response: MAISResponse, page: MAISStudentPage): MAISStudentState {
        val next = resolve(response, response.location)
        if (next == null || access.page(next) != page || next.rawQuery != null) throw MAISError.NotAllowed
        redirects += 1
        if (redirects > maxRedirects) throw MAISError.PageChanged
        return send(MAISRequest.get(next.toString()))
    }

    private fun resolve(response: MAISResponse, address: String?): URI? =
        address?.ifEmpty { null }?.let(MAISUniversity::parse)?.let { MAISUniversity.parse(response.url)?.resolve(it) }

    /** Reads the answer to the last request. */
    fun read(response: MAISResponse): MAISStudentState {
        try {
            access.check(response)
        } catch (error: MAISError.Unavailable) {
            if (phase != Phase.detail) throw error
            // One broken detail page (404, 500) only delays its grade; a dead session or maintenance still ends the run.
            deferred += detailRow
            return nextDetail()
        }
        val isRedirect = response.status in 300..399
        val page = response.body.bytes
        return when (phase) {
            Phase.home -> {
                if (isRedirect) return follow(response, MAISStudentPage.home)
                val tokens = MAISStudentReader.ownersPage(page, owner)
                for (entry in listOf(MAISStudentPage.studies, MAISStudentPage.exams)) {
                    access.menu[entry] = MAISStudentReader.menuValue(tokens, entry) ?: throw MAISError.PageChanged
                }
                phase = Phase.studies
                send(MAISRequest.get(access.url(MAISStudentPage.studies, "smi=" + access.menu[MAISStudentPage.studies])))
            }
            Phase.studies, Phase.grades -> {
                if (isRedirect) {
                    phase = Phase.grades
                    return follow(response, MAISStudentPage.grades)
                }
                readGrades(response)
                val form = termForm
                if (termQueue.isNotEmpty() && form != null) {
                    val term = termQueue.removeFirst()
                    phase = Phase.grades
                    expectedTerm = term
                    return send(MAISRequest.post(access.url(MAISStudentPage.grades), form.submission(mapOf("oarksId" to listOf(term))), referer = null))
                }
                planDetails()
                nextDetail()
            }
            Phase.detail -> {
                if (isRedirect) throw MAISError.PageChanged
                MAISStudentReader.detail(page, owner)?.let {
                    details[detailRow] = it
                    leftOut += it.leftOut
                }
                nextDetail()
            }
            Phase.exams -> {
                if (isRedirect) throw MAISError.PageChanged
                MAISStudentReader.ownersPage(page, owner, needs = MAISStudentPage.examCalendar.path)
                phase = Phase.calendar
                send(MAISRequest.post(access.url(MAISStudentPage.examCalendar), emptyList(), referer = null))
            }
            Phase.calendar -> {
                if (isRedirect) throw MAISError.PageChanged
                val calendar = MAISStudentReader.examCalendar(page, today)
                phase = Phase.done
                val result = MAISStudentReader.result(rows, details, deferred, previous, today)
                // Terms not read this run (a picker of more than `maxTerms`) keep their grades, with their subjects.
                val carried = previous.filter { grade -> MAISStudentReader.term(grade.externalID)?.let { it !in termsRead } == true }
                val used = carried.mapTo(HashSet()) { it.subjectID }
                // Credits of a term not read stay too (RISKS #157): while not every term of the picker was read, a subject of the last answer
                // with credits that no row of this run names is carried; with all read, a missing one was really dropped and goes.
                val named = rows.mapTo(HashSet()) { it.subject.externalID }
                val credited = if (termsRead.containsAll(access.terms)) emptyList() else previousSubjects.filter { it.credits != null && it.externalID !in named }
                MAISStudentState.Done(
                    result.copy(
                        subjects = (result.subjects + previousSubjects.filter { it.externalID in used } + credited + calendar.subjects).distinctBy { it.externalID },
                        grades = result.grades + carried, exams = calendar.exams, examsRange = calendar.range, examsComplete = calendar.isComplete,
                        leftOut = result.leftOut + leftOut + calendar.leftOut,
                    ),
                )
            }
            Phase.done -> throw MAISError.PageChanged
        }
    }

    private fun readGrades(response: MAISResponse) {
        val page = MAISStudentReader.gradesPage(response.body.bytes, owner)
        if (expectedTerm != null && page.term != expectedTerm) throw MAISError.PageChanged
        if (!termsRead.add(page.term)) throw MAISError.PageChanged
        val form = page.termForm
        if (expectedTerm == null && form != null && (form.action.isEmpty() || access.page(resolve(response, form.action)) == MAISStudentPage.grades)) {
            // The most recent other terms (`otherTerms` is ordered so); the ones not read keep their grades (see `calendar`).
            termForm = form
            access.terms = page.otherTerms.toSet()
            access.termFields = form.controls.mapTo(HashSet()) { it.name } - "oarksId"
            termQueue.clear()
            termQueue += page.otherTerms.take(maxTerms - 1)
        }
        rows += page.rows
    }

    /** Details only for final grades that are new or changed against `previous`. */
    private fun planDetails() {
        val known = HashMap<String, Int>()
        for (grade in previous) known.putIfAbsent(grade.externalID, grade.valueHundredths)
        val wanted = rows.indices.filter { rows[it].value != null && rows[it].detailID != null && known[rows[it].finalID] != rows[it].value }
        detailQueue += wanted.take(maxDetails)
        deferred += wanted.drop(maxDetails)
        access.detailIDs = detailQueue.mapNotNullTo(HashSet()) { rows[it].detailID }
    }

    private fun nextDetail(): MAISStudentState {
        if (detailQueue.isEmpty()) {
            phase = Phase.exams
            return send(MAISRequest.get(access.url(MAISStudentPage.exams, "smi=" + access.menu[MAISStudentPage.exams].orEmpty())))
        }
        detailRow = detailQueue.removeFirst()
        phase = Phase.detail
        return send(MAISRequest.post(access.url(MAISStudentPage.gradeDetail), listOf(MAISFormField("id", rows[detailRow].detailID!!)), referer = null))
    }

    internal companion object {
        /** Requests of a run: 6 pages, 2 more terms, the details, redirects. */
        const val maxRequests = 40
        /**
         * Detail requests per run. Further new or changed grades wait for the next run: the known grade stays until then (a new one is not added
         * yet), so `previous` itself remembers that their detail is still wanted, and a notice says so.
         */
        const val maxDetails = 24
        const val maxTerms = 3
        const val maxRedirects = 3
    }
}

/** Grades, exams and subjects read after sign-in. It prints counts only. */
data class MAISStudentResult(
    val subjects: List<SchoolSubject> = emptyList(),
    val grades: List<SchoolGrade> = emptyList(),
    val exams: List<SchoolExam> = emptyList(),
    /** The dates the exam calendar covers (today and on): exams before today are never removed. */
    val examsRange: LocalDateRange = LocalDateRange(LocalDate.earliest, LocalDate.earliest),
    /** False when an event could not be read: then the exams read are added and updated, but none is removed. */
    val examsComplete: Boolean = true,
    /** Rows that had a value but could not be read (a partial grade in points, an unreadable event). */
    val leftOut: Int = 0,
    /** Subjects with a result but no letter (passed without a grade, "Z"): not grades, counted. */
    val withoutLetter: Int = 0,
    /** New or changed grades over the detail cap: read at the next refresh. */
    val waiting: Int = 0,
) {
    override fun toString(): String = "MAISStudentResult(${subjects.size} subjects, ${grades.size} grades, ${exams.size} exams)"

    /**
     * For `SchoolSnapshot.grades`: null when no grade was read (nothing changes), else the grades with the dates they span, so grades of terms not
     * read this time (outside the span) are kept.
     */
    val gradesPart: SchoolPart<SchoolGrade>?
        get() = if (grades.isEmpty()) null else SchoolPart(grades, LocalDateRange(grades.minOf { it.date }, grades.maxOf { it.date }))

    /**
     * For `SchoolSnapshot.exams`: from today on (an empty list = signed up for no exam). With an unreadable event no day counts as read
     * (`dates` empty), so an exam that may be that event is never removed.
     */
    val examsPart: SchoolPart<SchoolExam> get() = SchoolPart(exams, examsRange, if (examsComplete) null else emptySet())

    /** The answer for the planner (source "mais"). Store `snapshot.keepingUnread(previous)` as the next `previous`. */
    fun snapshot(scope: String, name: String) = SchoolSnapshot("mais", scope, name, subjects, grades = gradesPart, exams = examsPart)

    val texts: List<LocalizedText>
        get() = listOf(MAISStudentReader.leftOutKey to leftOut, MAISStudentReader.withoutLetterKey to withoutLetter, MAISStudentReader.waitingKey to waiting)
            .filter { it.second > 0 }.map { (key, count) -> LocalizedText(key, listOf(LocalizedArgument.Integer(count))) }
}

package sk.simondev.tabula.logic.schoolsync

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.edupage.*
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.model.RotationScheme
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.schedule.RotationResolver
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.trimSpaces

/**
 * The EduPage connection flow (docs/specs/SCHOOL_SYNC.md §3, §4, §6) as pure state. The screens show [step], the app's transport sends the
 * requests and hands the answers back. Nothing is sent or stored here. Every change returns a new flow (Swift: `mutating` functions).
 *
 * Without sign-in: school → published / private / nothing → class → groups → week → preview.
 * With sign-in: sign in → second factor → school/child → what to get → (the steps above, with the session cookie).
 *
 * Holds the session of the chosen account as an [EduPageSecret] (never encoded or printed); the password only passes through [signIn] into
 * the request.
 */
@ConsistentCopyVisibility
data class EduPageFlow private constructor(
    val step: Step,
    /** The field before ".edupage.org". */
    val schoolInput: String,
    val school: EduPageSchool?,
    val list: EduPageTimetableList?,
    val timetable: EduPageTimetableList.Entry?,
    val base: EduPageBase?,
    val classSearch: String,
    val selection: EduPageBase.Selection?,
    private val signedIn: List<EduPageSignedIn>,
    private val chosen: EduPageSignedIn?,
    /** What to get; without sign-in only the timetable and its changes can be read. */
    val parts: Set<Part>,
    /** The last error, for an alert or an inline message (`l10nKey`). */
    val error: EduPageError?,
) {
    constructor() : this(Step.School, "", null, null, null, null, "", null, emptyList(), null, setOf(Part.timetable, Part.changes), null)

    /**
     * A connection read again (refresh, Change Class, groups gone): school, the saved choice (null = choose the class again) and parts.
     * After [receivedTimetable] the step is `ChooseGroups` or `Preview`; gone groups set `GroupsChanged`.
     */
    constructor(school: EduPageSchool, selection: EduPageBase.Selection?, parts: Set<Part>) :
        this(Step.School, school.subdomain, school, null, null, null, "", selection, emptyList(), null, parts, null)

    sealed interface Step {
        data object School : Step
        /** "Your school shows its timetable only to signed-in users." Sign In / Import a Photo Instead. */
        data object SignInRequired : Step
        /** Nothing published: Import a Photo Instead (Sign In as a second choice). */
        data object NothingPublished : Step
        data object ChooseClass : Step
        /** One picker per division ("None" allowed). */
        data object ChooseGroups : Step
        /** Which week of the cycle this week is: the dated view did not say clearly. */
        data object ChooseWeek : Step
        data object Preview : Step
        data object SignIn : Step
        data class SecondFactor(val factor: EduPageSignIn.SecondFactor) : Step
        /** Several schools or children. */
        data object ChooseAccount : Step
        /** Timetable, Changes, Grades, Homework, Tests and exams. */
        data object ChooseParts : Step
    }

    enum class Part {
        timetable, changes, grades, homework, exams;
        val l10nKey: String get() = "edupage.part.$name"
    }

    /** The new state and the [requests] to send, in order; none = show the step. */
    data class Next(val flow: EduPageFlow, val requests: List<EduPageRequest> = emptyList())

    /** The accounts of the login, for the school/child picker. */
    val accounts: List<EduPageAccount> get() = signedIn.map { it.account }
    val account: EduPageAccount? get() = chosen?.account
    /** For the secret store and the transport's cookie only. */
    val session: EduPageSecret? get() = chosen?.session

    override fun toString(): String = "EduPageFlow($step, ${school?.subdomain})"

    /** Another school than the one opened: that one no longer counts (a sign-in must not go there). */
    fun withSchoolInput(text: String): EduPageFlow = copy(schoolInput = text, school = school?.takeIf { it == EduPageSchool.ofOrNull(text) })
    fun withClassSearch(text: String): EduPageFlow = copy(classSearch = text)
    fun withParts(parts: Set<Part>): EduPageFlow = copy(parts = parts)

    // School

    /** Checks the field; the request to send first (it also gets the session cookie), or none with [error] set. */
    fun submitSchool(): Next = try {
        Next(copy(school = EduPageSchool.of(schoolInput), error = null), listOf(EduPageRequest.timetablePage))
    } catch (error: EduPageError) {
        Next(copy(error = error))
    }

    /** After the timetable page: the list of the school year containing [today]. */
    fun listRequest(today: LocalDate): EduPageRequest = EduPageRequest.timetableList(EduPageTimetableList.schoolYear(of = today))

    /** The list answer: the timetable request when one is published, else the private or nothing-published step. */
    fun receivedList(answer: ByteArray, today: LocalDate): Next = reading({ EduPageTimetableList.read(answer) }, ::Next) { list ->
        val flow = copy(list = list)
        when (val availability = list.availability(today)) {
            is EduPageTimetableList.Availability.Published ->
                Next(flow.copy(timetable = availability.entry), listOf(EduPageRequest.timetable(availability.entry.number)))
            EduPageTimetableList.Availability.SignInRequired -> Next(flow.copy(step = Step.SignInRequired))
            EduPageTimetableList.Availability.NothingPublished -> Next(flow.copy(step = Step.NothingPublished))
        }
    }

    fun receivedTimetable(answer: ByteArray): EduPageFlow = reading({ EduPageBase.read(answer) }, { it }) { base ->
        // The class chosen in the version read before, found again by its name.
        val id = base.classes.firstOrNull { it.name == selection?.className }?.id
        if (id == null || selection == null) return@reading copy(base = base, selection = null, step = Step.ChooseClass)
        try {
            base.check(selection)
            copy(base = base, step = base.stepAfterClass(id))
        } catch (_: EduPageError) {
            // A refresh whose groups are gone asks again instead of reading fewer lessons.
            copy(base = base, error = EduPageError.GroupsChanged, selection = selection.copy(groups = emptyMap()), step = Step.ChooseGroups)
        }
    }

    private fun EduPageBase.stepAfterClass(id: String): Step = if (divisions(ofClass = id).isEmpty()) Step.Preview else Step.ChooseGroups

    // Class and groups

    /** Classes matching the search (name contains it, ignoring case and accents). */
    val classes: List<EduPageBase.Named>
        get() {
            val search = ImportText.folding(classSearch.trimSpaces())
            return base?.classes.orEmpty().filter { search in ImportText.folding(it.name) }
        }

    /** The chosen class's ID in the timetable read last (the selection keeps names: EduPage renumbers between versions). */
    internal val classID: String? get() = selection?.let { selection -> base?.classes?.firstOrNull { it.name == selection.className }?.id }

    val divisions: List<EduPageBase.Division> get() = classID?.let { base?.divisions(ofClass = it) }.orEmpty()

    fun chooseClass(id: String): EduPageFlow {
        val chosen = base?.classes?.firstOrNull { it.id == id } ?: return copy(error = EduPageError.ClassNotFound)
        return copy(selection = EduPageBase.Selection(chosen.name), step = base.stepAfterClass(id))
    }

    /** The subjects a division's groups are taught, for the groups page's section titles. */
    fun subjects(of: EduPageBase.Division): List<String> = base?.subjectNames(of).orEmpty()

    internal fun key(of: EduPageBase.Division): String? = classID?.let { id -> base?.divisionKeys(ofClass = id)?.firstOrNull { it.division == of }?.key }

    /** The group chosen in a division; null = "None". */
    fun group(division: EduPageBase.Division): String? {
        val name = selection?.groups?.get(key(division) ?: return null) ?: return null
        return division.groups.firstOrNull { it.name == name }?.id
    }

    fun setGroup(groupID: String?, division: EduPageBase.Division): EduPageFlow {
        val key = key(division) ?: return this
        val name = division.groups.firstOrNull { it.id == groupID }?.name
        return copy(selection = selection?.let { it.copy(groups = if (name == null) it.groups - key else it.groups + (key to name)) })
    }

    /** Picks the term when the timetable has several (index into `base.terms`); without a pick it follows the date. */
    fun setTerm(term: Int): EduPageFlow = if (term in base?.terms.orEmpty().indices) copy(selection = selection?.copy(term = term)) else this

    /**
     * After the groups: preview, unless the week cycle is unknown. Then the dated weeks are asked (when the school allows it), else the user is.
     */
    fun confirmGroups(today: LocalDate): Next {
        if (base == null || selection == null) return Next(this)
        if (!base.needsWeekCycle(selection, today) || selection.weekAnchor != null) return Next(copy(step = Step.Preview))
        if (list?.datedAllowed != true) return Next(copy(step = Step.ChooseWeek))
        return Next(this, datedRequests(today))
    }

    /** One request per week of [changeRange] (EduPage answers one week per call). */
    fun datedRequests(today: LocalDate): List<EduPageRequest> {
        val classID = classID
        if (classID == null || list?.datedAllowed != true) return emptyList()
        val range = changeRange(today)
        val monday = RotationResolver(RotationScheme.None, Weekday.monday).startOfWeek(containing = range.start)
        return generateSequence(monday) { it.adding(days = 7) }.takeWhile { it <= range.end }.map {
            val from = maxOf(it, range.start)
            EduPageRequest.dated(EduPageTimetableList.schoolYear(of = from), from, minOf(it.adding(days = 6), range.end), classID)
        }.toList()
    }

    /** The dated answers asked by [confirmGroups]: week A found → preview, unclear → ask. */
    fun receivedDated(answers: List<ByteArray>, today: LocalDate): EduPageFlow {
        if (base == null || selection == null) return this
        return when (val detection = base.detectWeek(answers.mapNotNull(::datedOrNull), selection, today)) {
            is WeekDetection.Found -> copy(selection = selection.copy(weekAnchor = detection.anchor), step = Step.Preview)
            WeekDetection.NotNeeded -> copy(step = Step.Preview)
            WeekDetection.Unclear -> copy(step = Step.ChooseWeek)
        }
    }

    /** Every refresh with the dated view: the week of the cycle checked again (`EduPageBase.refreshed`, SCHOOL_SYNC §2). */
    fun refreshWeek(answers: List<ByteArray>, today: LocalDate): EduPageFlow =
        if (base == null || selection == null) this else copy(selection = base.refreshed(selection, answers.mapNotNull(::datedOrNull), today))

    private fun datedOrNull(answer: ByteArray): EduPageDated? = try { EduPageDated.read(answer) } catch (_: EduPageError) { null }

    /** The user's answer: the week containing [containing] is cycle week [week] (1 = A). */
    fun chooseWeek(week: Int, containing: LocalDate): EduPageFlow =
        copy(selection = selection?.copy(weekAnchor = EduPageBase.WeekAnchor(containing, week)), step = Step.Preview)

    /** Names of the cycle weeks for the question ("A", "B" or the school's names). */
    val weekNames: List<String> get() = base?.weeks.orEmpty().map { it.short ?: it.name }

    // Preview

    /**
     * The snapshot to preview and apply, with what was left out; [dated] (from [datedRequests]) adds the changes when they are asked for. When one
     * week could not be read, no changes are applied this time (`changes == null` changes nothing). Throws [EduPageError].
     */
    fun snapshot(today: LocalDate, dated: List<ByteArray> = emptyList()): EduPageBase.SnapshotResult {
        if (base == null || school == null || selection == null) throw EduPageError.Unreadable
        val result = base.snapshot(school, selection, today)
        if (Part.changes !in parts || dated.isEmpty()) return result
        val decoded = dated.mapNotNull(::datedOrNull)
        if (decoded.size != dated.size) return result.copy(leftOut = result.leftOut.copy(unreadableChanges = dated.size - decoded.size))
        val added = base.addingChanges(decoded, to = result.snapshot, selection, changeRange(today))
        return EduPageBase.SnapshotResult(added.snapshot, result.leftOut.copy(unreadableChanges = added.unreadable))
    }

    // Sign-in

    /** "Sign In" from the private step, the preview's "Also get grades and homework?", or the start. */
    fun startSignIn(): EduPageFlow = copy(error = null, step = Step.SignIn)

    /** The login request; none (with [error]) when the school field is not valid yet. */
    fun signIn(name: String, password: EduPageSecret): Next {
        val flow = if (school == null) submitSchool().flow else this
        return Next(flow, listOfNotNull(flow.school?.let { EduPageRequest.mobileLogin(it, name, password) }))
    }

    /** The login answer: one account → its second factor or the parts; several → the user picks. */
    fun receivedLogin(answer: ByteArray): EduPageFlow = reading({ EduPageSignIn.accounts(answer) }, { it }) { accounts ->
        val flow = copy(signedIn = accounts)
        // One account at the school typed goes on by itself; another school is only used after the user picked it, so a second-factor
        // sign-in never sends the password to a school the user did not choose.
        if (accounts.size == 1 && accounts[0].account.school == school) flow.chooseAccount(accounts[0].account) else flow.copy(step = Step.ChooseAccount)
    }

    fun chooseAccount(account: EduPageAccount): EduPageFlow {
        val flow = copy(chosen = signedIn.firstOrNull { it.account == account } ?: return this, school = account.school)
        return if (account.needsSecondFactor) flow.copy(step = Step.SecondFactor(EduPageSignIn.SecondFactor(emptyList(), null))) else flow.showingParts()
    }

    /** The second-factor page (devices, masked e-mail). */
    fun receivedSecondFactorPage(page: ByteArray): EduPageFlow =
        reading({ EduPageSignIn.secondFactor(page) }, { it }) { copy(step = Step.SecondFactor(it)) }

    /** A poll answer: the request that finishes the login once confirmed; `Expired` sets the error. */
    fun receivedPoll(answer: ByteArray): Next = when (val confirmation = EduPageSignIn.confirmation(answer)) {
        EduPageSignIn.Confirmation.Waiting -> Next(this)
        EduPageSignIn.Confirmation.Expired -> Next(copy(error = EduPageError.SecondFactorExpired))
        is EduPageSignIn.Confirmation.Confirmed -> Next(this, listOf(EduPageRequest.twoFactorComplete(confirmation.secret)))
    }

    /** The answer of finishing the login (after the app's confirmation or the typed e-mail code). */
    fun receivedSecondFactorDone(answer: ByteArray): EduPageFlow = reading({ EduPageSignIn.webLogin(answer) }, { it }) { result ->
        if (result !is EduPageSignIn.WebLogin.SignedIn) return@reading this
        copy(chosen = chosen?.let { EduPageSignedIn(it.account.copy(needsSecondFactor = false), result.session ?: it.session) }).showingParts()
    }

    private fun showingParts() = copy(parts = Part.entries.toSet(), step = Step.ChooseParts)

    /**
     * After "what to get": the requests that read the chosen parts, in order (timetable first, through the public calls with the session cookie).
     */
    fun confirmParts(today: LocalDate): List<EduPageRequest> {
        val requests = ArrayList<EduPageRequest>()
        if (Part.timetable in parts || Part.changes in parts) requests += listOf(EduPageRequest.timetablePage, listRequest(today))
        if (Part.grades in parts) requests += listOf(EduPageRequest.grades(halfYear = "P1"), EduPageRequest.grades(halfYear = "P2"))
        if (Part.homework in parts || Part.exams in parts) homeworkRange(today).let { requests += EduPageRequest.homework(it.start, it.end) }
        return requests
    }

    data class WithResults(val snapshot: SchoolSnapshot, val leftOut: Int)

    /**
     * [to] with the signed-in parts: the grade pages (P1, P2) and the homework page, as far as [parts] asks for them. [studentID]: the child a parent
     * account switched to; a page of another pupil is refused (`WrongChild`). Also the number of grades and items left out. Throws [EduPageError].
     */
    fun adding(gradePages: List<ByteArray>, homeworkPage: ByteArray?, to: SchoolSnapshot, today: LocalDate, studentID: String? = null): WithResults {
        var result = to
        var leftOut = 0
        if (Part.grades in parts && gradePages.isNotEmpty()) {
            val pages = gradePages.map { EduPageGrades.result(it, studentID) }
            for (page in pages) result = result.addingSubjects(page.subjects)
            leftOut += pages.sumOf { it.leftOut }
            result = result.copy(grades = SchoolPart(pages.flatMap { it.grades }))
        }
        if (homeworkPage != null && (Part.homework in parts || Part.exams in parts)) {
            val read = EduPageHomework.result(homeworkPage, studentID)
            val range = homeworkRange(today)
            leftOut += read.leftOut
            result = result.addingSubjects(read.subjects)
            if (Part.homework in parts) result = result.copy(tasks = SchoolPart(read.tasks, range))
            if (Part.exams in parts) result = result.copy(exams = SchoolPart(read.exams, range))
        }
        return WithResults(result, leftOut)
    }

    // Errors

    /** [use] with what [decode] read (and no error), or [failed] with the error. */
    private inline fun <T, R> reading(decode: () -> T, failed: (EduPageFlow) -> R, use: EduPageFlow.(T) -> R): R {
        val value = try {
            decode()
        } catch (error: EduPageError) {
            return failed(copy(error = error))
        }
        return copy(error = null).use(value)
    }

    companion object {
        /** The days whose changes are read: today and the next 13. */
        fun changeRange(today: LocalDate) = LocalDateRange(today, today.adding(days = 13))

        /** The dates homework and tests are read for. */
        fun homeworkRange(today: LocalDate) = LocalDateRange(today.adding(days = -30), today.adding(days = 120))

        /**
         * The counts the preview shows: what applying would add, change and remove in [database]. [today]: the same day the apply passes
         * (`applySchoolSync(…, today)`), so the frozen past is left out here as there. Throws [SchoolSyncError].
         */
        fun preview(snapshot: SchoolSnapshot, previous: SchoolSnapshot? = null, database: TabulaDatabase, today: LocalDate): Map<SchoolSyncKind, SchoolSyncCount> =
            SchoolSyncPlanner.plan(previous, snapshot, database, SchoolSyncPlanner.timetableID(snapshot.source, snapshot.scope), confirmed = true, today).counts
    }
}

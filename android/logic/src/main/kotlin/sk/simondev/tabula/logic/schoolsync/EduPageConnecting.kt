package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.edupage.EduPageAccount
import sk.simondev.tabula.core.edupage.EduPageBase
import sk.simondev.tabula.core.edupage.EduPageError
import sk.simondev.tabula.core.edupage.EduPageRequest
import sk.simondev.tabula.core.edupage.EduPageSchool
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.edupage.EduPageSignIn
import sk.simondev.tabula.core.schoolsync.SchoolSnapshot
import sk.simondev.tabula.core.support.trimBlank
import sk.simondev.tabula.logic.schoolsync.EduPageFlow.Part
import sk.simondev.tabula.logic.schoolsync.EduPageFlow.Step
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** A name and password as typed. Prints nothing of them. */
class EduPageLogin(val name: String, val password: EduPageSecret)

/**
 * Which EduPage request follows which answer (docs/specs/SCHOOL_SYNC.md §3, §4): the connect flow and the refresh, on top of [EduPageFlow] (the
 * decisions) and [EduPageClient] (the transport rules). The functions change this object; a caller that may be cancelled works on a [copy] and
 * keeps it only when the step ended. The password lives here only while a sign-in runs (second factor included), or with [keepsLogin] (S10).
 *
 * [session] and [account]: a refresh, or a change on an existing connection. [pause]: between requests.
 */
class EduPageConnecting(
    private val wire: EduPageWire, var flow: EduPageFlow = EduPageFlow(), session: EduPageSecret? = null, account: EduPageAccount? = null,
    private val pause: Duration = 250.milliseconds,
) {
    private var client: EduPageClient? = flow.school?.let { EduPageClient(it, wire, session, pause) }
    /** A transport or sign-in error of the last step (the flow's own decoding errors are in `flow.error`). */
    private var thrown: EduPageError? = null
    /** The signed-in account (the flow's after a sign-in, the connection's on a refresh with a session). */
    var account: EduPageAccount? = if (session == null) null else account
        private set
    /** The name and password of the sign-in, for the secret store; after the sign-in only with [keepsLogin]. */
    var login: EduPageLogin? = null
        private set
    /**
     * The school's own website was typed: the EduPage names found from it (empty = none). The page shows them; the user picks one ([choose]), so nothing
     * is sent to a school the user did not confirm.
     */
    var found: EduPageSiteLookup.Found? = null
        private set
    /**
     * "Stay signed in": the name and password stay after the sign-in; otherwise they go as soon as the sign-in no longer needs them (after the login,
     * or after the second factor's web login).
     */
    var keepsLogin = false

    fun copy(): EduPageConnecting = EduPageConnecting(wire, flow, pause = pause).also {
        it.client = client
        it.thrown = thrown
        it.account = account
        it.login = login
        it.found = found
        it.keepsLogin = keepsLogin
        it.emailCodeSent = emailCodeSent
    }

    /** What to show: the last error of either kind. */
    val error: EduPageError? get() = thrown ?: flow.error
    val isSignedIn: Boolean get() = account != null
    /**
     * A parent account: which child's grades a page holds cannot be checked yet (the child list is not known), so only the timetable is read
     * (S15: another child's data is never stored).
     */
    val isParent: Boolean get() = isParent(account)
    /** The session to keep (the client's cookie: after a web login it is newer than the mobile login's). */
    val session: EduPageSecret? get() = client?.session

    // Published timetable

    /**
     * The school page's Continue: the list, then the timetable. Afterwards the step is ChooseClass, ChooseGroups, Preview, SignInRequired or
     * NothingPublished, or [error] is set.
     */
    suspend fun openSchool(today: LocalDate) {
        thrown = null
        if (lookUpWebsite()) return
        forgetAnotherSchool()
        val next = flow.submitSchool()
        flow = next.flow
        val school = flow.school
        if (next.requests.isEmpty() || school == null) return
        if (client?.school != school) client = EduPageClient(school, wire, pause = pause)
        readTimetable(today)
    }

    /** Another school than before (Back, a new name): nothing of the old one stays (class, groups, account, session). */
    private fun forgetAnotherSchool() {
        val typed = EduPageSchool.ofOrNull(flow.schoolInput) ?: return
        if (client == null || client?.school == typed) return
        flow = EduPageFlow().withSchoolInput(flow.schoolInput)
        account = null
        login = null
        client = null
    }

    /** The address changed, or the user picked a found name on the sign-in page. */
    fun clearFound() { found = null }

    /** A found (or typed) EduPage name confirmed by the user: on to its timetable. */
    suspend fun choose(school: EduPageSchool, today: LocalDate) {
        flow = flow.withSchoolInput(school.subdomain)
        openSchool(today)
    }

    /** The field holds a school's own website, not an EduPage name: look the name up ([found]) instead of connecting. True when it did. */
    private suspend fun lookUpWebsite(): Boolean {
        found = null
        if (EduPageSchool.ofOrNull(flow.schoolInput) != null) return false
        val site = EduPageSiteLookup.site(flow.schoolInput) ?: return false
        attempt { found = EduPageSiteLookup.find(site, wire) }
        return true
    }

    /** Reads the school's list and timetable with the client as it is (signed in or not). */
    suspend fun readTimetable(today: LocalDate) {
        thrown = null
        val client = client ?: return
        attempt {
            client.send(EduPageRequest.timetablePage)   // the answer's cookie is what counts
            val next = flow.receivedList(client.send(flow.listRequest(today)), today)
            flow = next.flow
            next.requests.firstOrNull()?.let { flow = flow.receivedTimetable(client.send(it)) }
        }
    }

    /** The groups' Continue: the dated weeks when the cycle week must be found. */
    suspend fun confirmGroups(today: LocalDate) {
        thrown = null
        val next = flow.confirmGroups(today)
        flow = next.flow
        val client = client ?: return
        if (next.requests.isNotEmpty()) attempt { flow = flow.receivedDated(client.send(next.requests), today) }
    }

    class Preview(
        val snapshot: SchoolSnapshot, val leftOut: EduPageBase.LeftOut,
        /** Grades, homework and tests not imported (words, unknown types, …). */
        val leftOutSignedIn: Int,
    )

    /**
     * Everything the connection brings now: the weekly timetable, the changes of today + 13 days when asked for, and the signed-in parts. A week of
     * changes that cannot be read leaves the changes out this time; anything else is an [error] and null.
     */
    suspend fun preview(today: LocalDate): Preview? {
        thrown = null
        val client = client ?: return null
        var result: Preview? = null
        attempt {
            var dated = emptyList<ByteArray>()
            if (Part.changes in flow.parts) try {
                dated = client.send(flow.datedRequests(today))
            } catch (error: EduPageError) {
                if (error == EduPageError.SessionExpired) throw error
            }
            if (dated.isNotEmpty()) flow = flow.refreshWeek(dated, today)
            val read = flow.snapshot(today, dated)
            val wantsGrades = Part.grades in flow.parts
            val wantsHomework = Part.homework in flow.parts || Part.exams in flow.parts
            if (!isSignedIn || isParent || !wantsGrades && !wantsHomework) {
                result = Preview(read.snapshot, read.leftOut, 0)
                return@attempt
            }
            val grades = if (wantsGrades) client.send(listOf(EduPageRequest.grades("P1"), EduPageRequest.grades("P2"))) else emptyList()
            val range = EduPageFlow.homeworkRange(today)
            val homework = if (wantsHomework) client.send(EduPageRequest.homework(range.start, range.end)) else null
            val added = flow.adding(grades, homework, read.snapshot, today)
            result = Preview(added.snapshot, read.leftOut, added.leftOut)
        }
        return result
    }

    // Sign-in

    /** Sign In: exactly one login request. A wrong name or password forgets the password at once. */
    suspend fun signIn(name: String, password: EduPageSecret) {
        thrown = null
        // A website in the school field: first the user confirms the EduPage name; the password goes nowhere before that.
        if (flow.school == null && lookUpWebsite()) return
        forgetAnotherSchool()
        val next = flow.startSignIn().signIn(name, password)
        flow = next.flow
        val request = next.requests.firstOrNull() ?: return
        val client = EduPageClient(flow.school ?: return, wire, pause = pause)
        this.client = client
        attempt { flow = flow.receivedLogin(client.send(request)) }
        if (error != null) return
        login = EduPageLogin(name, password)
        afterAccount()
    }

    /** The school/child picker. */
    suspend fun chooseAccount(account: EduPageAccount) {
        thrown = null
        flow = flow.chooseAccount(account)
        afterAccount()
    }

    /** The chosen account: its session; with a second factor the web login and the second-factor page. */
    private suspend fun afterAccount() {
        emailCodeSent = false   // a new sign-in: a new second-factor page, no code asked yet
        val account = flow.account ?: return
        this.account = account
        val login = login
        if (flow.step !is Step.SecondFactor || login == null) {
            client = EduPageClient(account.school, wire, flow.session, pause)
            if (!keepsLogin) this.login = null
            return
        }
        // The web login starts without the mobile login's session; its own cookie becomes the session.
        val client = EduPageClient(account.school, wire, pause = pause)
        this.client = client
        attempt {
            val token = EduPageSignIn.token(client.send(EduPageRequest.webLoginToken(account.school, login.name)))
            val answer = client.send(EduPageRequest.webLogin(account.school, login.name, login.password, token))
            when (val result = EduPageSignIn.webLogin(answer)) {
                is EduPageSignIn.WebLogin.SignedIn -> {
                    client.signedIn(result.session)
                    flow = flow.receivedSecondFactorDone(answer)
                }
                is EduPageSignIn.WebLogin.NeedsSecondFactor -> {
                    client.signedIn(result.session)
                    flow = flow.receivedSecondFactorPage(client.send(EduPageRequest.twoFactorPage))
                }
            }
        }
        if (!keepsLogin) this.login = null   // the web login was the last use
    }

    /** Waits while the user confirms in the EduPage app: one poll every 3 s, at most 5 minutes (`SecondFactorExpired`). Back and Cancel stop it. */
    suspend fun waitForConfirmation() {
        thrown = null
        val client = client ?: return
        repeat(100) {
            delay(3.seconds)
            var finish: EduPageRequest? = null
            attempt {
                val next = flow.receivedPoll(client.send(EduPageRequest.twoFactorPoll))
                flow = next.flow
                finish = next.requests.firstOrNull()
            }
            finish?.let { return complete(it) }
            if (error != null) return
        }
        thrown = EduPageError.SecondFactorExpired
    }

    /** The second factor can be confirmed in the EduPage app: the page waits for it, also after EduPage asked to wait before it sends an e-mail code. */
    val waitsForApp: Boolean get() = (flow.step as? Step.SecondFactor)?.factor?.deviceNames?.isNotEmpty() == true

    /** The e-mail code was really sent: only then the page shows the code field. */
    var emailCodeSent = false
        private set

    /** "Send a Code by E-mail": a number = EduPage wants this many seconds of waiting first; null = sent ([emailCodeSent]) or failed ([error]). */
    suspend fun sendEmailCode(): Int? {
        thrown = null
        val client = client ?: return null
        var wait: Int? = null
        attempt { wait = EduPageSignIn.emailCode(client.send(EduPageRequest.twoFactorSendEmail)) }
        if (thrown == null && wait == null) emailCodeSent = true
        return wait
    }

    /** The typed e-mail code (never stored). */
    suspend fun confirm(code: String) {
        thrown = null
        complete(EduPageRequest.twoFactorComplete(EduPageSecret(code.trimBlank())))
    }

    private suspend fun complete(request: EduPageRequest) {
        val client = client ?: return
        attempt {
            val answer = client.send(request)
            flow = flow.receivedSecondFactorDone(answer)
            // An answer without a session: the cookie it came with is the session.
            if (flow.error == null) client.signedIn((EduPageSignIn.webLogin(answer) as? EduPageSignIn.WebLogin.SignedIn)?.session)
        }
    }

    /** "What to get": the school's timetable through the signed-in session. */
    suspend fun confirmParts(today: LocalDate) {
        if (isParent) flow = flow.withParts(flow.parts - signedInParts)
        readTimetable(today)
    }

    /** What [EduPageSync.connect] gets of a preview. Null before a class is chosen. */
    fun connected(snapshot: SchoolSnapshot): EduPageSync.Connected? {
        val school = flow.school ?: return null
        return EduPageSync.Connected(
            school, flow.selection ?: return null, account, flow.parts, snapshot, session.takeIf { isSignedIn }, hasSignedIn = flow.account != null, login,
        )
    }

    /** Transport and sign-in errors become [thrown]; cancellation goes on. What a strange answer may trip besides is "cannot read" (no crash at every start). */
    private inline fun attempt(step: () -> Unit) {
        try {
            step()
        } catch (error: EduPageError) {
            thrown = error
            if (error == EduPageError.WrongName || error == EduPageError.WrongPassword || error == EduPageError.Captcha) login = null
        } catch (error: RuntimeException) {
            if (error is CancellationException) throw error
            thrown = EduPageError.Unreadable
        }
    }

    companion object {
        /** What only a signed-in pupil can get. */
        val signedInParts = setOf(Part.grades, Part.homework, Part.exams)

        /** EduPage names a parent account "Rodic…" (SCHOOL_SYNC §4). */
        fun isParent(account: EduPageAccount?): Boolean = account?.role?.lowercase().orEmpty().let { "rodic" in it || "parent" in it }
    }
}

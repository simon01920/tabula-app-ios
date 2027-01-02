package sk.simondev.tabula.logic.schoolsync

import java.io.IOException
import java.net.URI
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import sk.simondev.tabula.core.ais.*
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.mais.MAISUniversity
import sk.simondev.tabula.core.schoolsync.SchoolSyncError
import sk.simondev.tabula.core.support.Data
import sk.simondev.tabula.logic.network.HttpsFetch

// The AIS transport, pacing and sign-in rules (docs/specs/SCHOOL_SYNC_AIS.md, SECURITY_REQUIREMENTS S2–S7). The bytes go through the same `EduPageWire` as
// EduPage and MAIS. Every request is built by the core (`AiS2`, `UIS`) and checked again here against `AISAllowList`; `AISPacing` spaces them (one at a time,
// 40 a minute, the timetable at most every 15 minutes). The session cookie and AiS2's `AISAuth` token live in memory here; the app keeps the cookie in the
// secret store only with Stay Signed In. Nothing here logs.

/** Why an AIS step or refresh did not arrive: the core's `AISError`s, plus what only the app sees. */
enum class AISProblem : SchoolRefreshProblem {
    notAllowed, sessionExpired, unavailable, unexpectedAnswer, weekParityNeeded, wrongPerson,
    /** Offline, a timeout, a dead connection. */
    unreachable,
    tooLarge,
    /** The timetable was read less than 15 minutes ago (the core's pacing). */
    tooSoon,
    /** The data was read but the database refused the change. */
    refused,
    timetableDeleted,
    /** Grades of this connection are in another live timetable: keep syncing there. */
    connectedElsewhere,
    /** The sign-in went to a site the core does not list for this university. */
    otherSignInSite;

    val l10nKey: String
        get() = when (this) {
            notAllowed, sessionExpired, unavailable, unexpectedAnswer, weekParityNeeded, wrongPerson -> "ais.error.$name"
            unreachable -> "edupage.error.unreachable"
            refused -> MAISProblem.refused.l10nKey
            timetableDeleted -> SchoolSyncError.TimetableDeleted.l10nKey
            connectedElsewhere -> SchoolSyncError.ConnectedElsewhere.l10nKey
            tooLarge, tooSoon, otherSignInSite -> "ais.problem.$name"
        }

    /** Automatic refresh stops: only the user can fix these (S5: an ended session is never tried again by itself). */
    override val pausesRefresh: Boolean
        get() = this in setOf(notAllowed, sessionExpired, weekParityNeeded, wrongPerson, timetableDeleted, connectedElsewhere, otherSignInSite)
}

/** A problem, with the names of the fields behind an `unexpectedAnswer` (names, never values) for the Report. */
data class AISFailure(val problem: AISProblem, val fields: List<String> = emptyList()) : Exception(problem.name, null, false, false) {
    companion object {
        fun of(error: AISError): AISFailure =
            AISFailure(AISProblem.entries.firstOrNull { it.name == error.rawValue } ?: AISProblem.unexpectedAnswer, (error as? AISError.UnexpectedAnswer)?.fields.orEmpty())

        /** Runs [body], turning the core's errors into failures. */
        inline fun <T> mapping(body: () -> T): T = try { body() } catch (error: AISError) { throw of(error) }
    }
}

/** What a connection can read. UIS grades and exam dates are HTML pages the core does not read yet. */
enum class AISPart {
    timetable, grades, exams;

    val l10nKey: String get() = if (this == timetable) "ais.part.timetable" else "mais.part.$name"

    companion object {
        /** The parts [product] offers today. */
        fun offered(product: AISProduct): List<AISPart> = if (product == AISProduct.ais2) entries else listOf(timetable)
    }
}

/** One study of the signed-in student (AiS2: one per study of the newest year; UIS: the one student). Only from [AISClient.prove]. */
class AISStudy internal constructor(
    val person: AISPerson,
    /** The study's name as AiS2 writes it ("Aplikovaná informatika"); UIS has none. */
    val name: String?,
    /** AiS2: the enrolment sheet whose grades and exams are read. */
    val sheet: AiS2Sheet?,
) {
    val id: String get() = person.id
    override fun toString(): String = "AISStudy(…)"
}

/** The answers of one read, kept in memory only (the odd-week question decodes them again instead of asking the university). */
class AISAnswers(
    val study: AISStudy,
    val timetable: AISAnswer? = null,
    /** UIS dated lessons and days off, for [datedRange]. */
    val dated: AISAnswer? = null, val datedRange: LocalDateRange? = null,
    val grades: AISAnswer? = null, val exams: AISAnswer? = null,
) {
    /** These with the answers [newer] has. */
    internal fun merging(newer: AISAnswers): AISAnswers = AISAnswers(
        study, newer.timetable ?: timetable, newer.dated ?: dated, if (newer.dated != null) newer.datedRange else datedRange, newer.grades ?: grades, newer.exams ?: exams,
    )

    /** Only the answers of [parts]. */
    internal fun only(parts: Set<AISPart>): AISAnswers = AISAnswers(
        study, timetable.takeIf { AISPart.timetable in parts }, dated.takeIf { AISPart.timetable in parts }, datedRange, grades.takeIf { AISPart.grades in parts },
        exams.takeIf { AISPart.exams in parts },
    )

    override fun toString(): String = "AISAnswers(…)"
}

/** One university's pacing, shared by everyone who asks it: the connection and the connect sheet. */
class AISPacer { @Volatile internal var pacing = AISPacing() }

/**
 * One university's conversation: its session and pacing (in memory, S6), the core's requests and nothing else. One caller at a time sends ([AISSync] runs one
 * operation at a time); [use] may come from another thread.
 */
class AISClient(
    val university: AISUniversity, private val wire: EduPageWire, private val pacer: AISPacer = AISPacer(), private val now: () -> Instant = Instant::now,
    private val sleep: suspend (Duration) -> Unit = { delay(it) },
) {
    private var pacing by pacer::pacing
    /** The session cookie (`JSESSIONID` or `UISAuth`). */
    @Volatile var cookie: EduPageSecret? = null
        private set
    /** AiS2's `AISAuth`: memory only, never stored anywhere. */
    @Volatile private var token: String? = null

    /** Another session (a sign-in, the store's) or none: the token of the old one goes. */
    fun use(cookie: EduPageSecret?) {
        if (cookie != null && cookie.value == this.cookie?.value) return
        this.cookie = cookie
        token = null
    }

    /** [kind] can go out within a minute (not while the timetable's 15 minutes run). */
    private fun isReady(kind: AISRequest.Kind): Boolean = now().let { now -> (pacing.nextAllowed(kind, now) ?: now) <= now.plusSeconds(60) }

    /**
     * Sends one request of the fixed list and hands back the answer as it came (a 3xx with its `Location`, never followed: S3). Throws [AISFailure].
     */
    internal suspend fun send(request: AISRequest): AISAnswer {
        // S2, S4: built by the core for this university, and still exactly on the list.
        if (AISFailure.mapping { AISAllowList.check(request.method, request.url, university) } != request.kind) throw AISFailure(AISProblem.notAllowed)
        while (true) {
            val current = now()
            val next = pacing.nextAllowed(request.kind, current)
            if (next == null) {   // a request that was cut is just ending
                sleep(50.milliseconds)
                continue
            }
            if (next <= current) break
            if (next > current.plusSeconds(60)) throw AISFailure(AISProblem.tooSoon)
            sleep((java.time.Duration.between(current, next).toMillis() + 1).milliseconds)
        }
        pacing = pacing.didStart(request.kind, now())
        val answer = try {
            wire.send(EduPageWireRequest(request.url, request.method.name, request.headers, if (request.method == AISRequest.Method.POST) ByteArray(0) else null), maxBytes)
        } catch (_: HttpsFetch.TooLarge) {
            throw AISFailure(AISProblem.tooLarge)
        } catch (_: IOException) {
            throw AISFailure(AISProblem.unreachable)
        } finally {
            pacing = pacing.didFinish()
        }
        if (answer.body.size > maxBytes) throw AISFailure(AISProblem.tooLarge)
        val result = AISAnswer(answer.status, answer.headers + listOfNotNull(answer.location?.let { "Location" to it }), Data(answer.body))
        if (answer.status in 200..299) {
            // A renewed session stays with the connection; an anonymous one on a dead-session answer does not.
            answer.cookies[university.product.sessionCookie]?.takeIf { it.value.isNotEmpty() }?.let { cookie = it }
            if (university.product == AISProduct.ais2) AiS2Session("", token.orEmpty()).updated(by = result).aisAuth.takeIf { it.isNotEmpty() }?.let { token = it }
        }
        return result
    }

    /** AiS2's session values; the token hand-over first when none is in memory (main.js → get-access-token). */
    private suspend fun ais2Session(): AiS2Session {
        val cookie = cookie ?: throw AISFailure(AISProblem.sessionExpired)
        token?.let { return AiS2Session(cookie.value, it) }
        val script = send(AISFailure.mapping { AiS2.mainScriptRequest(university) })
        if (script.status !in 200..299) throw if (script.status == 429 || script.status >= 500) AISFailure(AISProblem.unavailable) else AISFailure(AISProblem.unexpectedAnswer, listOf("main.js"))
        val header = AISFailure.mapping { AiS2.tokenHeader(String(script.body.bytes)) }
        val answer = send(AISFailure.mapping { AiS2.accessTokenRequest(university, header, cookie.value) })
        val session = AISFailure.mapping { AiS2.session(answer, cookie.value) }
        token = session.aisAuth
        return AiS2Session((this.cookie ?: cookie).value, session.aisAuth)
    }

    /**
     * Proves the session with the core's own read and says whose it is: AiS2 the studies of the newest year (the student picks when there are several), UIS the
     * one student. [stored]: the connection's person; another one is `wrongPerson` (a new study after Bc., or another account). A dead session is
     * `sessionExpired`: the sign-in sheet keeps its web view.
     */
    suspend fun prove(stored: String?): List<AISStudy> {
        if (university.product == AISProduct.uis) {
            val cookie = cookie ?: throw AISFailure(AISProblem.sessionExpired)
            val answer = send(AISFailure.mapping { UIS.homeRequest(university, cookie.value) })
            return AISFailure.mapping {
                UIS.checkSignedIn(answer)
                listOf(AISStudy(UIS.person(String(answer.body.bytes), university, stored), null, null))
            }
        }
        var isFresh = token == null
        while (true) {
            val session = ais2Session()
            val answer = send(AISFailure.mapping { AiS2.studiesRequest(university, session) })
            val studies = try {
                AISFailure.mapping { AiS2.decodeStudies(answer) }.part
            } catch (failure: AISFailure) {
                if (failure.problem != AISProblem.sessionExpired || isFresh) throw failure
                token = null   // a token from earlier in this run may have ended while the session lives: one new hand-over
                isFresh = true
                continue
            }
            val sheets = AiS2.latestSheets(studies).distinctBy { it.studyID }
            if (sheets.isEmpty()) throw AISFailure(AISProblem.unexpectedAnswer, listOf("data[].zapisneListy"))
            val wanted = if (stored == null) sheets else listOf(sheets.firstOrNull { it.studyID == stored } ?: sheets[0])
            return AISFailure.mapping { wanted.map { sheet -> AISStudy(AiS2.person(sheet, university, stored), studies.firstOrNull { it.id == sheet.studyID }?.name, sheet) } }
        }
    }

    /**
     * Reads [parts] of [study]: the timetable (UIS also its dated lessons of the coming eight weeks) and AiS2's grades and exam dates of the study's sheet.
     * [skipsEarlyTimetable]: a refresh leaves the timetable out (unchanged) while its 15 minutes run; the connect sheet gets `tooSoon`.
     */
    suspend fun fetch(study: AISStudy, parts: Set<AISPart>, today: LocalDate, skipsEarlyTimetable: Boolean): AISAnswers {
        var timetable: AISAnswer? = null
        var dated: AISAnswer? = null
        var range: LocalDateRange? = null
        val isReady = isReady(AISRequest.Kind.timetable)
        if (AISPart.timetable in parts && !isReady && !skipsEarlyTimetable) throw AISFailure(AISProblem.tooSoon)
        if (AISPart.timetable in parts && isReady) {
            if (university.product == AISProduct.ais2) {
                val session = ais2Session()
                timetable = send(AISFailure.mapping { AiS2.timetableRequest(university, session) })
            } else {
                fun session() = cookie?.value ?: throw AISFailure(AISProblem.sessionExpired)
                timetable = send(AISFailure.mapping { UIS.timetableRequest(university, study.id, session()) })
                if (isReady(AISRequest.Kind.datedTimetable)) {
                    range = LocalDateRange(today, today.adding(days = datedDays - 1))
                    dated = send(AISFailure.mapping { UIS.datedTimetableRequest(university, study.id, range, session()) })
                }
            }
        }
        suspend fun read(part: AISPart, request: (sheet: String, session: AiS2Session) -> AISRequest): AISAnswer? {
            if (part !in parts || university.product != AISProduct.ais2 || study.sheet == null) return null
            val session = ais2Session()
            return send(AISFailure.mapping { request(study.sheet.id, session) })
        }
        return AISAnswers(
            study, timetable, dated, range, read(AISPart.grades) { sheet, session -> AiS2.gradesRequest(university, sheet, session) },
            read(AISPart.exams) { sheet, session -> AiS2.examsRequest(university, sheet, session) },
        )
    }

    override fun toString(): String = "AISClient(${university.id})"

    companion object {
        const val maxBytes = 8 * 1024 * 1024
        /** UIS dated lessons: the coming eight weeks. */
        private const val datedDays = 56
    }
}

/** What the sign-in page may do (S7), pure. The web view itself (`:app`) has no script of ours and never reads the form; it only asks these questions. */
object AISSignInPolicy {
    /** Without "#…" and "?…", which may hold characters `URI` refuses and never change the host or the path. */
    private fun address(url: String?): URI? = url?.substringBefore('#')?.substringBefore('?')?.let(MAISUniversity::parse)

    private fun isOn(url: String?, host: String) = MAISUniversity.isOnHost(address(url), of = "https://$host/")

    /**
     * Only https pages on the university's host or on a sign-in host the core lists for it (single sign-on, e.g. a SAML identity provider); a university
     * without one signs in on its own host only.
     */
    fun allows(url: String?, university: AISUniversity): Boolean = isOn(url, university.host) || university.signInHosts.any { isOn(url, it) }

    fun navigation(to: String?, isMainFrame: Boolean, isLinkTap: Boolean, university: AISUniversity): MAISSignInPolicy.Navigation =
        MAISSignInPolicy.navigation(to, allows(to, university), isMainFrame, isLinkTap)

    /**
     * A page after which the session is worth proving: on the university's own host (never the sign-in host), not the form's own address. AiS2's start page
     * may be the signed-in portal too, so it is tried (one failed proof costs three reads).
     */
    fun mayBeSignedIn(url: String?, university: AISUniversity): Boolean {
        if (!isOn(url, university.host)) return false
        val path = address(url)!!.path.orEmpty().lowercase()
        return when (university.product) {
            AISProduct.ais2 -> path.startsWith("/ais/") && path != "/ais/login.do" && !path.startsWith("/ais/sso/")
            AISProduct.uis -> path.startsWith("/auth")
        }
    }

    /**
     * The product's session cookie of exactly the university's host (host-only, or with a `Domain` of that host itself); null when there is none or two
     * different ones. A cookie of the sign-in host or of a parent domain is never taken.
     */
    fun session(cookies: List<MAISSignInPolicy.Cookie>, university: AISUniversity): EduPageSecret? = cookies.filter {
        it.name == university.product.sessionCookie && it.domain.lowercase().removePrefix(".") == university.host && it.value.isNotEmpty()
    }.map { it.value }.distinct().singleOrNull()?.let(::EduPageSecret)

    /**
     * The session cookies of Android's store for the addresses the reads use. The store only answers "name=value; …" for an address ([store]; it sends
     * nothing), so the `Domain` is found out: a cookie that a made-up neighbour of the host would get too belongs to a parent domain.
     */
    fun cookies(university: AISUniversity, store: (address: String) -> String?): List<MAISSignInPolicy.Cookie> {
        val path = if (university.product == AISProduct.ais2) "/ais/rest/" else "/auth/"
        val name = university.product.sessionCookie
        fun values(address: String) = MAISSignInPolicy.values(name, store(address))
        val parent = university.host.substringAfter('.')
        val shared = values("https://tabula-check.$parent$path")
        val plain = values("http://${university.host}$path")
        return values("https://${university.host}$path").map { MAISSignInPolicy.Cookie(name, it, if (it in shared) ".$parent" else university.host, path, isSecure = it !in plain) }
    }
}

/**
 * When a finished page in the sign-in web view may be checked (S5: no request the student did not cause). The first page, the university's sign-in page as it
 * opens, is never checked; a page that is not signed in yet (`sessionExpired`) keeps the checks going; any other failure stops them until the student taps
 * Sign In Again (a new gate and web view).
 */
class AISSignInGate {
    var isStopped = false
        private set
    private var pages = 0

    /** A page finished loading: true when its cookies should be proved now. */
    fun pageFinished(url: String?, university: AISUniversity): Boolean {
        pages += 1
        if (isStopped || !AISSignInPolicy.mayBeSignedIn(url, university)) return false
        fun path(address: String?) = address?.substringBefore('#')?.substringBefore('?')?.lowercase()
        return pages > 1 || path(url) != path(university.signInURL)
    }

    /** A check failed for another reason than "not signed in yet": nothing more is asked in this web view. */
    fun failed() { isStopped = true }
}

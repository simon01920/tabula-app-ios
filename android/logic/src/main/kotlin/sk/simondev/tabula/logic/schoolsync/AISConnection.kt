package sk.simondev.tabula.logic.schoolsync

import java.time.Instant
import sk.simondev.tabula.core.ais.*
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Subject
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.*

/** How odd and even weeks are counted, as the student answered. */
data class AISWeeks(
    /** A day of a week the student called odd; null = odd calendar week numbers. */
    val oddWeek: LocalDate?,
    /** The term the answer belongs to (`AISRead.weekTerm`); null until the first timetable read with it. */
    val term: String? = null,
) : JSONEncodable {
    val anchor: AISWeekAnchor get() = oddWeek?.let { AISWeekAnchor.OddWeek(it, term) } ?: AISWeekAnchor.CalendarWeeks

    /** With the term of the first timetable read with this answer. */
    fun kept(weekTerm: String?): AISWeeks = if (oddWeek != null && term == null) copy(term = weekTerm) else this

    override fun toJSON() = jsonObject("oddWeek" to oddWeek, "term" to term)

    companion object : JSONDecodable<AISWeeks> {
        override fun fromJSON(json: JSONValue) = AISWeeks(json.opt("oddWeek", LocalDate), json.opt("term", Decode.string))
    }
}

/**
 * The AIS connection as the phone keeps it (SCHOOL_SYNC_AIS, SECURITY_REQUIREMENTS S13). One sign-in, one person, up to two parts: the timetable (a timetable of
 * its own) and AiS2's grades with exam dates (into that timetable or one of the student's). The session is never part of it. Scopes hold a hash of the person
 * (`AISUniversity.scope`), never the study ID or student number.
 */
data class AISConnection(
    /** `AISUniversity.id`: the host always comes from the app's list (S2), never from this file. */
    val universityID: String,
    /** AiS2 study ID or UIS student number: every refresh's proof read must name it. Shown masked, never logged, not in scopes. */
    val person: String,
    val studyName: String?,
    /** The timetable's name. */
    val name: String,
    /** "Stay signed in" was on: the secret store holds the session (S9, S10); else only memory does. */
    val staySignedIn: Boolean,
    val parts: Set<AISPart>,
    val weeks: AISWeeks?,
    /** The timetable snapshot applied last; null when the timetable was not connected. */
    val timetable: SchoolSnapshot?,
    /** Grades and exam dates; null when they were not connected. */
    val student: StudentPart?,
    val status: Status,
    /** Names of the fields of the last answer Tabula could not read (the Report; never values). */
    val reportFields: List<String> = emptyList(),
) : JSONEncodable {
    /** When it refreshes by itself: the rules and keys of `MAISConnection.Status`. */
    data class Status(val lastSuccess: Instant?, val lastAttempt: Instant? = lastSuccess, val failures: Int = 0, val problem: AISProblem? = null) : JSONEncodable {
        val isPaused: Boolean get() = problem?.pausesRefresh == true || failures >= CalendarLinkPolicy.maxFailures

        fun isDue(now: Instant): Boolean = !isPaused && CalendarLinkPolicy.isDue(lastSuccess, lastAttempt, failures, now)

        /** Null = nothing to record: "unreachable" while the app was not in front is Android cutting the network, not a failure. */
        fun failed(problem: AISProblem, at: Instant, isAppActive: Boolean = true): Status? =
            if (problem == AISProblem.unreachable && !isAppActive) null
            else copy(lastAttempt = at, problem = problem, failures = if (problem.pausesRefresh) failures else failures + 1)

        /** The school answered, so the session works, but the answer is much smaller and the user is asked: no success, but an old problem and its failures go. */
        fun asked(at: Instant): Status = copy(lastAttempt = at, failures = 0, problem = null)

        override fun toJSON() = jsonObject("lastSuccess" to lastSuccess, "lastAttempt" to lastAttempt, "failures" to failures, "problem" to problem)

        companion object : JSONDecodable<Status> {
            override fun fromJSON(json: JSONValue) = Status(
                json.opt("lastSuccess", Decode.instant), json.opt("lastAttempt", Decode.instant), json.need("failures", Decode.int),
                json.opt("problem", Decode.enumeration<AISProblem>()),
            )
        }
    }

    /** Grades and exam dates into a timetable: the student's choices, as `MAISConnection.StudentPart` keeps them. */
    data class StudentPart(
        val into: EntityID<Timetable>, val matches: Map<String, EntityID<Subject>>, val skipped: Set<String>, val previous: SchoolSnapshot?,
        val unmatched: List<SchoolSubject> = emptyList(),
        /** Picks whose run was not applied yet (the planner's `corrected`), kept until one was. */
        val corrected: Set<String> = emptySet(),
    ) : JSONEncodable {
        fun picked(matches: Map<String, EntityID<Subject>>, skipped: Set<String>): StudentPart =
            copy(matches = matches, skipped = skipped, corrected = corrected + (matches.keys + this.matches.keys).filter { this.matches[it] != matches[it] })

        fun applied(plan: SchoolSyncPlan): StudentPart = copy(matches = plan.subjectMatches, unmatched = plan.unmatchedSubjects, corrected = emptySet())

        override fun toString(): String = "StudentPart(…)"

        override fun toJSON() = jsonObject(
            "into" to into, "matches" to matches, "skipped" to skipped, "unmatched" to unmatched, "corrected" to corrected, "previous" to previous,
        )

        companion object : JSONDecodable<StudentPart> {
            override fun fromJSON(json: JSONValue) = StudentPart(
                json.need("into", EntityID.json()), json.need("matches", Decode.map(EntityID.json())), json.need("skipped", Decode.set(Decode.string)),
                json.opt("previous", SchoolSnapshot), json.need("unmatched", Decode.list(SchoolSubject)), json.need("corrected", Decode.set(Decode.string)),
            )
        }
    }

    val timetableID: EntityID<Timetable>? get() = timetable?.let { SchoolSyncPlanner.timetableID(it.source, it.scope) }

    /** What a refresh reads: the parts switched on that were connected. */
    val readParts: Set<AISPart> get() = parts.filterTo(HashSet()) { if (it == AISPart.timetable) timetable != null else student != null }

    /** Without the person, the names and results. */
    override fun toString(): String = "AISConnection($universityID, ${status.failures}, ${status.problem})"

    override fun toJSON() = jsonObject(
        "universityID" to universityID, "person" to person, "studyName" to studyName, "name" to name, "staySignedIn" to staySignedIn, "parts" to parts, "weeks" to weeks,
        "timetable" to timetable, "student" to student, "status" to status, "reportFields" to reportFields,
    )

    companion object : JSONDecodable<AISConnection> {
        override fun fromJSON(json: JSONValue) = AISConnection(
            json.need("universityID", Decode.string), json.need("person", Decode.string), json.opt("studyName", Decode.string), json.need("name", Decode.string),
            json.need("staySignedIn", Decode.bool), json.need("parts", Decode.set(Decode.enumeration<AISPart>())), json.opt("weeks", AISWeeks),
            json.opt("timetable", SchoolSnapshot), json.opt("student", StudentPart), json.need("status", Status), json.need("reportFields", Decode.list(Decode.string)),
        )

        /** Grades and exam dates are their own scope: they may go into another timetable than the lessons. */
        fun studentScope(university: AISUniversity, person: String): String = university.scope(person) + "|grades"

        /** "•••711": enough for the student to recognise, not the number. */
        fun masked(person: String): String = if (person.length > 4) "•••" + person.takeLast(3) else "•••"

        /** What the planner gets for grades and exams: parts switched off are not read (null), skipped subjects left out. */
        fun filtered(snapshot: SchoolSnapshot, parts: Set<AISPart>, skipped: Set<String>): SchoolSnapshot =
            MAISConnection.StudentPart.filtered(snapshot, MAISConnection.Part.entries.filterTo(HashSet()) { part -> parts.any { it.name == part.name } }, skipped)
    }
}

/** One read decoded: the two snapshots and what the preview shows besides them. */
class AISResult(
    /** The lessons (and UIS's dated changes); null when not read. */
    val timetable: SchoolSnapshot?,
    /** Grades and exam dates, not filtered yet; null when neither was read. */
    val student: SchoolSnapshot?,
    val leftOut: Map<SchoolSyncKind, Int>, val unknownFields: List<String>, val uncertainFields: List<String>,
    /** Keep with the odd-week answer. */
    val weekTerm: String?,
) {
    companion object {
        /**
         * Decodes [answers] with the core's readers. Anything it does not understand throws (`unexpectedAnswer` with the field names), so nothing is changed;
         * odd/even lessons without an answer throw `weekParityNeeded`.
         */
        fun decode(answers: AISAnswers, university: AISUniversity, weeks: AISWeekAnchor?, name: String, today: LocalDate): AISResult = AISFailure.mapping {
            val person = answers.study.person
            val timetable = answers.timetable?.let { if (university.product == AISProduct.ais2) AiS2.decodeTimetable(it, weeks) else UIS.decodeTimetable(it, weeks) }
            val changes = if (timetable == null || answers.dated == null) null else UIS.decodeDated(answers.dated, answers.datedRange!!, timetable.part)
            val grades = answers.grades?.let { AiS2.decodeGrades(it, answers.study.sheet!!) }
            val exams = answers.exams?.let { AiS2.decodeExams(it, today) }
            val lessons = timetable?.let { AISSnapshot.make(person, name, timetable = it, changes = changes) }
            val student = if (grades == null && exams == null) null else AISSnapshot.make(person, name, grades = grades, exams = exams)
            val both = listOfNotNull(lessons, student)
            val leftOut = HashMap<SchoolSyncKind, Int>()
            for (one in both) for ((kind, count) in one.leftOut) leftOut.merge(kind, count, Int::plus)
            AISResult(
                lessons?.snapshot, student?.snapshot?.copy(scope = AISConnection.studentScope(university, person.id)), leftOut,
                both.flatMap { it.unknownFields }.distinct().sorted(), both.flatMap { it.uncertainFields }.distinct().sorted(), timetable?.weekTerm,
            )
        }
    }
}

/**
 * The connect sheet's state: the web view hands over its cookies, the core's proof read names the studies, the student picks one and the parts, then the answers
 * are read once and decoded (again, after the odd-week question, without a request). Prints without the studies, the chosen person or the answers.
 */
class AISConnecting(val client: AISClient) {
    var studies: List<AISStudy> = emptyList()
        private set
    var chosen: String? = null
    private var answers: AISAnswers? = null
    private var fetched: Set<AISPart> = emptySet()

    val university: AISUniversity get() = client.university
    val study: AISStudy? get() = studies.firstOrNull { it.id == chosen }
    val session: EduPageSecret? get() = client.cookie
    /** The timetable's name: the study as AiS2 names it, else the university. */
    val name: String get() = study?.name ?: university.name

    /** For a step whose screen may be gone when it ends (Back, Cancel): it works on the copy. The client, its session and pacing stay the same one. */
    fun copy() = AISConnecting(client).also { it.studies = studies; it.chosen = chosen; it.answers = answers; it.fetched = fetched }

    /**
     * A page on the university's host finished. True when the session works and the studies are known; false = not signed in yet (keep the web view). AiS2:
     * main.js, the token and the studies; UIS: the start page.
     */
    suspend fun signedIn(cookies: List<MAISSignInPolicy.Cookie>): Boolean {
        client.use(AISSignInPolicy.session(cookies, university) ?: return false)
        studies = try {
            client.prove(stored = null)
        } catch (failure: AISFailure) {
            if (failure.problem == AISProblem.sessionExpired) return false else throw failure
        }
        chosen = studies.singleOrNull()?.id
        answers = null
        fetched = emptySet()
        return true
    }

    /** Reads what is switched on and was not read yet (a part switched on after Back is read then; nothing twice). */
    suspend fun read(parts: Set<AISPart>, today: LocalDate) {
        val study = study ?: throw AISFailure(AISProblem.sessionExpired)
        if (answers?.study?.id != study.id) {
            answers = null
            fetched = emptySet()
        }
        val missing = parts intersect AISPart.offered(university.product).toSet() subtract fetched
        if (missing.isEmpty()) return
        val more = client.fetch(study, missing, today, skipsEarlyTimetable = false)
        answers = answers?.merging(more) ?: more
        fetched = fetched + missing
    }

    /** The snapshots of the parts switched on. */
    fun result(parts: Set<AISPart>, weeks: AISWeekAnchor?, today: LocalDate): AISResult =
        AISResult.decode((answers ?: throw AISFailure(AISProblem.sessionExpired)).only(parts), university, weeks, name, today)

    override fun toString(): String = "AISConnecting(${university.id})"
}

object AISRefresh {
    /**
     * One refresh's reads: the proof read must name the connection's person (else `wrongPerson`), then the parts switched on; the timetable waits while its
     * 15 minutes run. Throws [AISFailure].
     */
    suspend fun read(connection: AISConnection, client: AISClient, today: LocalDate): AISAnswers =
        client.fetch(client.prove(stored = connection.person).first(), connection.readParts, today, skipsEarlyTimetable = true)

    fun decode(answers: AISAnswers, connection: AISConnection, university: AISUniversity, today: LocalDate): AISResult =
        AISResult.decode(answers, university, connection.weeks?.anchor, connection.name, today)
}

/**
 * The text a student may share when Tabula could not read an answer: the university, the system, the app version and the names of the fields (never a value, a
 * name, a number, a cookie or an address). Shown in full before the share sheet; nothing is sent by itself. The same text as on iOS.
 */
object AISReportText {
    fun make(university: AISUniversity, fields: List<String>, uncertain: List<String> = emptyList(), version: String): String = listOfNotNull(
        "Tabula AIS report", "University: " + university.name, "System: " + if (university.product == AISProduct.ais2) "AiS2" else "UIS", "App: $version",
        line("Not understood: ", fields), line("Maybe not the student's: ", uncertain),
    ).joinToString("\n")

    private fun line(title: String, fields: List<String>): String? = if (fields.isEmpty()) null else title + fields.take(40).joinToString(", ", transform = ::clean)

    private val path = Regex("[A-Za-z0-9_.\\[\\]()-]{1,80}")

    /**
     * A field path as the core writes it ("data[].pravidelnost", "(root).x", "main.js"); anything else becomes "?", and so does a path with a part made only of
     * digits (a key that is a number could be a student or study number).
     */
    internal fun clean(field: String): String {
        val hasNumber = field.split('.').any { part -> part.filter { it in '0'..'9' || it in 'A'..'Z' || it in 'a'..'z' }.let { core -> core.isNotEmpty() && core.all { it in '0'..'9' } } }
        return if (path.matches(field) && !hasNumber) field else "?"
    }
}

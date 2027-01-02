package sk.simondev.tabula.logic.schoolsync

import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.mais.*
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Subject
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.TabulaSHA256

/**
 * The MAIS connection as the phone keeps it (SCHOOL_SYNC_MAIS, SECURITY_REQUIREMENTS S13): two independent parts, the public timetable (A) and grades with
 * exam dates after sign-in (B), each with its own university, snapshot and refresh state. The session is never part of it: the secret store (with "Stay
 * signed in") or memory hold it, and only the refresh gets it.
 */
data class MAISConnection(val timetable: TimetablePart? = null, val student: StudentPart? = null) : JSONEncodable {
    val isEmpty: Boolean get() = timetable == null && student == null
    /** The one to name in Settings. */
    val university: MAISUniversity? get() = timetable?.university ?: student?.university

    /** When a part refreshes by itself: as calendar links and EduPage (CALENDAR_LINKS §3, SCHOOL_SYNC §5). */
    data class Status(val lastSuccess: Instant?, val lastAttempt: Instant? = lastSuccess, val failures: Int = 0, val problem: MAISProblem? = null) : JSONEncodable {
        /** Automatic refresh has stopped; a manual refresh still runs. */
        val isPaused: Boolean get() = problem?.pausesRefresh == true || failures >= CalendarLinkPolicy.maxFailures

        /** After 6 hours, 1 h / 3 h after failures, never after three failures in a row or a problem only the user can fix. */
        fun isDue(now: Instant): Boolean = !isPaused && CalendarLinkPolicy.isDue(lastSuccess, lastAttempt, failures, now)

        /** Null = nothing to record: "unreachable" while the app was not in front is Android cutting the network, not a failure. */
        fun failed(problem: MAISProblem, at: Instant, isAppActive: Boolean = true): Status? =
            if (problem == MAISProblem.unreachable && !isAppActive) null
            else copy(lastAttempt = at, problem = problem, failures = if (problem.pausesRefresh) failures else failures + 1)

        /** The school answered, so the session works, but the answer is much smaller and the user is asked: no success, but an old problem and its failures go. */
        fun asked(at: Instant): Status = copy(lastAttempt = at, failures = 0, problem = null)

        override fun toJSON() = jsonObject("lastSuccess" to lastSuccess, "lastAttempt" to lastAttempt, "failures" to failures, "problem" to problem)

        companion object : JSONDecodable<Status> {
            override fun fromJSON(json: JSONValue) = Status(
                json.opt("lastSuccess", Decode.instant), json.opt("lastAttempt", Decode.instant), json.need("failures", Decode.int),
                json.opt("problem", Decode.enumeration<MAISProblem>()),
            )
        }
    }

    /** A: the public timetable of one choice (faculty, term, programme, year, groups). */
    data class TimetablePart(
        val university: MAISUniversity, val choice: MAISChoice,
        /** The labels of the chosen values, in step order (only for showing). */
        val labels: List<String>,
        val name: String,
        /** The snapshot applied last, as `keepingUnread` made it. */
        val previous: SchoolSnapshot?,
        val status: Status,
    ) : JSONEncodable {
        val scope: String get() = choice.scope(university, timetableKey)
        val timetableID: EntityID<Timetable> get() = SchoolSyncPlanner.timetableID(source, scope)

        override fun toString(): String = "TimetablePart(${status.failures}, ${status.problem})"

        override fun toJSON() = jsonObject("university" to university, "choice" to choice, "labels" to labels, "name" to name, "previous" to previous, "status" to status)

        companion object : JSONDecodable<TimetablePart> {
            override fun fromJSON(json: JSONValue) = TimetablePart(
                json.need("university", MAISUniversity), json.need("choice", MAISChoice), json.need("labels", Decode.list(Decode.string)), json.need("name", Decode.string),
                json.opt("previous", SchoolSnapshot), json.need("status", Status),
            )
        }
    }

    enum class Part {
        grades, exams;

        val l10nKey: String get() = "mais.part.$name"
    }

    /** B: grades and exam dates of the signed-in student, into one of the student's timetables ([into]). */
    data class StudentPart(
        val university: MAISUniversity,
        /** The name MAIS shows, confirmed by the student (every page is checked against it). */
        val owner: String,
        val parts: Set<Part>,
        /** "Stay signed in" was on: the secret store holds the session (S9, S10); else only memory does. */
        val staySignedIn: Boolean,
        val into: EntityID<Timetable>,
        /** School subject (external ID) → the student's subject (the planner's `subjectMatches` plus the student's choices). */
        val matches: Map<String, EntityID<Subject>>,
        /** School subjects the student skipped: their grades and exams are left out. */
        val skipped: Set<String>,
        val previous: SchoolSnapshot?,
        val status: Status,
        /** School subjects that got a subject of their own at the last refresh ("Which of your subjects is this?"). */
        val unmatched: List<SchoolSubject> = emptyList(),
        /**
         * Subjects the student picked by hand whose pick no applied run has carried yet (the planner's `corrected`). Kept in the file until a plan with them
         * was applied: a failed run right after the pick must not undo it silently.
         */
        val corrected: Set<String> = emptySet(),
    ) : JSONEncodable {
        val scope: String get() = scope(university, owner)

        /** The student's choices from the subjects page: changed matches join [corrected] until a run with them is applied. */
        fun picked(matches: Map<String, EntityID<Subject>>, skipped: Set<String>): StudentPart =
            copy(matches = matches, skipped = skipped, corrected = corrected + (matches.keys + this.matches.keys).filter { this.matches[it] != matches[it] })

        /** A run with [corrected] was applied: keep the planner's matches, the picks are done. */
        fun applied(plan: SchoolSyncPlan): StudentPart = copy(matches = plan.subjectMatches, unmatched = plan.unmatchedSubjects, corrected = emptySet())

        /** What the planner gets: parts switched off are not read (null: nothing changes), skipped subjects are left out. */
        fun filtered(snapshot: SchoolSnapshot): SchoolSnapshot = filtered(snapshot, parts, skipped)

        /** Without the name, the matches and results. */
        override fun toString(): String = "StudentPart(${status.failures}, ${status.problem})"

        override fun toJSON() = jsonObject(
            "university" to university, "owner" to owner, "parts" to parts, "staySignedIn" to staySignedIn, "into" to into, "matches" to matches, "skipped" to skipped,
            "unmatched" to unmatched, "corrected" to corrected, "previous" to previous, "status" to status,
        )

        companion object : JSONDecodable<StudentPart> {
            override fun fromJSON(json: JSONValue) = StudentPart(
                json.need("university", MAISUniversity), json.need("owner", Decode.string), json.need("parts", Decode.set(Decode.enumeration<Part>())),
                json.need("staySignedIn", Decode.bool), json.need("into", EntityID.json()), json.need("matches", Decode.map(EntityID.json())),
                json.need("skipped", Decode.set(Decode.string)), json.opt("previous", SchoolSnapshot), json.need("status", Status),
                json.need("unmatched", Decode.list(SchoolSubject)), json.need("corrected", Decode.set(Decode.string)),
            )

            /**
             * `<university>|student|<person>`: the person is a hash of the university and the folded name (never the name), so two students of one university on one
             * phone never share a derived ID, and a second phone of the same student, an iPhone too, derives the same ones. Titles ("Bc.", "PhD.") and the order of
             * the names do not count: they change at graduation.
             */
            fun scope(university: MAISUniversity, owner: String): String {
                val words = owner.partsWhere { isWhitespace(it) || it == ','.code }.filter { '.' !in it }
                    .map { word -> ImportText.folding(word).characters().filter { c -> c.codePointAt(0).let { isLetter(it) || isNumber(it) } }.joinToString("") }
                    .filter { it.isNotEmpty() }.sortedCanonically()
                return university.id + "|student|" + TabulaSHA256.hexDigest("tabula.mais.student.v1|${university.id}|${words.joinToString(" ")}".toByteArray()).take(16)
            }

            fun filtered(snapshot: SchoolSnapshot, parts: Set<Part>, skipped: Set<String>): SchoolSnapshot = snapshot.copy(
                subjects = snapshot.subjects.filter { it.externalID !in skipped },
                grades = snapshot.grades.takeIf { Part.grades in parts }?.let { part -> part.copy(items = part.items.filter { it.subjectID !in skipped }) },
                exams = snapshot.exams.takeIf { Part.exams in parts }?.let { part -> part.copy(items = part.items.filter { it.subjectID == null || it.subjectID !in skipped }) },
            )

            /**
             * What Sign Out with Delete applies to [previous]: no subjects, grades or exams, so everything that came from MAIS goes, the past too; the student's
             * own subjects are never changed or deleted (the planner's rule for the own timetable).
             */
            fun emptied(previous: SchoolSnapshot): SchoolSnapshot = EduPageConnection.withoutSignedInParts(previous).copy(subjects = emptyList())
        }
    }

    override fun toJSON() = jsonObject("timetable" to timetable, "student" to student)

    companion object : JSONDecodable<MAISConnection> {
        const val source = "mais"
        /**
         * The `connection` of `MAISChoice.scope`: fixed, so a second phone or a reinstall derives the same IDs (a random key kept in this phone's file would
         * double every lesson through the sync).
         */
        const val timetableKey = "main"

        override fun fromJSON(json: JSONValue) = MAISConnection(json.opt("timetable", TimetablePart), json.opt("student", StudentPart))
    }
}

/** Where one school subject's grades go, as the student chose on the subjects page. */
sealed interface MAISSubjectChoice {
    data class Mine(val id: EntityID<Subject>) : MAISSubjectChoice
    /** "Add as New": the school subject keeps a subject of its own (its derived ID in `matches`, the planner's "none of mine"). */
    data object New : MAISSubjectChoice
    /** Its grades and exams are left out (`StudentPart.skipped`). */
    data object Skip : MAISSubjectChoice

    companion object {
        private fun made(external: String, scope: String, source: String): EntityID<Subject> = SchoolSyncPlanner.id("subject", external, source, scope)

        /** The page's start: the matches kept (or planned), the skipped subjects. */
        fun initial(matches: Map<String, EntityID<Subject>>, skipped: Set<String>, scope: String, source: String = MAISConnection.source): Map<String, MAISSubjectChoice> =
            matches.mapValues { (external, subject) -> if (subject == made(external, scope, source)) New else Mine(subject) } + skipped.associateWith { Skip }

        /**
         * For the planner's `matches`: a subject of the student's, or the derived ID for "Add as New", so the planner never matches that one automatically
         * again.
         */
        fun matches(choices: Map<String, MAISSubjectChoice>, scope: String, source: String = MAISConnection.source): Map<String, EntityID<Subject>> = buildMap {
            for ((external, choice) in choices) when (choice) {
                is Mine -> put(external, choice.id)
                New -> put(external, made(external, scope, source))
                Skip -> {}
            }
        }

        /** A choice of a subject that is no longer there (deleted) is "Add as New", as the page shows it; otherwise its grades would go nowhere. */
        fun shown(choice: MAISSubjectChoice?, own: List<Subject>): MAISSubjectChoice =
            if (choice == null || choice is Mine && own.none { it.id == choice.id }) New else choice

        fun skipped(choices: Map<String, MAISSubjectChoice>): Set<String> = choices.filterValues { it == Skip }.keys

        /** The student's live subjects of [timetable] to choose from, without the ones this sync made itself (derived IDs of [school]). */
        fun ownSubjects(
            database: TabulaDatabase?, timetable: EntityID<Timetable>, school: List<SchoolSubject>, scope: String, source: String = MAISConnection.source,
        ): List<Subject> {
            val made = school.mapTo(HashSet()) { made(it.externalID, scope, source) }
            return database?.subjects.orEmpty().filter { it.timetableID == timetable && !it.isDeleted && it.id !in made }
                .sortedWith { a, b -> compareNumeric(a.name, b.name, ignoreCase = true) }
        }
    }
}

/** One refresh of a part: the university's answers → the snapshot to apply. Throws [MAISProblem.Failed]. */
object MAISRefresh {
    /** A: the saved choice walks the portal without asking; a value no longer offered is `choiceGone`. */
    suspend fun timetable(
        part: MAISConnection.TimetablePart, wire: EduPageWire, today: LocalDate, database: TabulaDatabase?, pause: Duration = 250.milliseconds,
    ): ICSSchoolCalendarResult {
        val steps = MAISTimetableConnecting(part.university, part.choice, wire, pause)
        steps.start()
        when (steps.page) {
            MAISTimetableConnecting.Page.Preview -> {}
            MAISTimetableConnecting.Page.FileGroups -> if (!steps.hasFileGroups) throw MAISProblem.Failed(MAISProblem.groupNeeded)
            else -> throw MAISProblem.Failed(MAISProblem.choiceGone)
        }
        return steps.preview(part.name, today, part.previous, database.takeIf { part.previous == null })
    }

    class StudentResult(
        /** Filtered by the part's switches and skipped subjects. */
        val snapshot: SchoolSnapshot,
        val texts: List<LocalizedText>,
        /** The session after the run (the server may renew it). */
        val session: EduPageSecret?,
    )

    /**
     * B: one run of `MAISStudentFlow` with the session (null = ended: `sessionExpired` without a request). Both switches off: null, nothing is asked and no
     * session goes anywhere.
     */
    suspend fun student(
        part: MAISConnection.StudentPart, wire: EduPageWire, session: EduPageSecret?, today: LocalDate, pause: Duration = 250.milliseconds,
    ): StudentResult? {
        if (part.parts.isEmpty()) return null
        val read = student(part.university, part.owner, part.previous, wire, session, today, pause)
        return StudentResult(part.filtered(read.snapshot), read.texts, read.session)
    }

    /** The same for the connect sheet (no part yet): the whole answer, not filtered. */
    suspend fun student(
        university: MAISUniversity, owner: String, previous: SchoolSnapshot?, wire: EduPageWire, session: EduPageSecret?, today: LocalDate,
        pause: Duration = 250.milliseconds,
    ): StudentResult {
        val base = university.student
        if (session == null || base == null) throw MAISProblem.Failed(MAISProblem.sessionExpired)
        val client = MAISClient(base, wire, session, pause)
        val flow = MAISStudentFlow(university, owner, previous, today)
        var request = MAISProblem.mapping { flow.start() }
        while (true) {
            val response = client.send(request)
            when (val state = MAISProblem.mapping { flow.read(response) }) {
                is MAISStudentState.Send -> request = state.request
                is MAISStudentState.Done -> return StudentResult(
                    state.result.snapshot(MAISConnection.StudentPart.scope(university, owner), university.name), state.result.texts, client.session,
                )
            }
        }
    }
}

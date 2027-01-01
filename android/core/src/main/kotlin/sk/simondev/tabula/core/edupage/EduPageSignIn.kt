package sk.simondev.tabula.core.edupage

import sk.simondev.tabula.core.model.ExamKind
import sk.simondev.tabula.core.model.Grade
import sk.simondev.tabula.core.model.TaskKind
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.*

/**
 * A password, session cookie, login token or second-factor secret. It has no JSON form and no value equality, and it prints as "•••",
 * so it cannot land in a file, a log or a crash text by accident (SECURITY_REQUIREMENTS S12). Only [value] gives it out: to the secret
 * store and to a request body.
 */
class EduPageSecret(val value: String) {
    override fun toString(): String = "•••"
}

/** One school and pupil an EduPage account reaches (`/login/mauth`), without its session (that is `EduPageSignedIn.session`). */
data class EduPageAccount(
    val userID: String,
    val school: EduPageSchool,
    /** "Student", "Rodic" (parent), … as EduPage names it. */
    val role: String,
    val firstName: String,
    val lastName: String,
    val needsSecondFactor: Boolean,
) : JSONEncodable {
    override fun toString(): String = "EduPageAccount(${school.subdomain})"

    override fun toJSON() = jsonObject(
        "userID" to userID, "school" to school, "role" to role, "firstName" to firstName, "lastName" to lastName,
        "needsSecondFactor" to needsSecondFactor,
    )

    companion object : JSONDecodable<EduPageAccount> {
        override fun fromJSON(json: JSONValue) = EduPageAccount(
            json.need("userID", Decode.string), json.need("school", EduPageSchool), json.need("role", Decode.string),
            json.need("firstName", Decode.string), json.need("lastName", Decode.string), json.need("needsSecondFactor", Decode.bool),
        )
    }
}

/** An account with its session (`PHPSESSID` for that school): the session goes to the secret store only. */
data class EduPageSignedIn(val account: EduPageAccount, val session: EduPageSecret)

/** Answers of the sign-in steps (docs/specs/SCHOOL_SYNC.md §4). Only reading: the app sends [EduPageRequest]s. The readers throw [EduPageError]. */
object EduPageSignIn {
    /**
     * The accounts of a mobile login. No account: `WrongName` when EduPage says the name is unknown (`needEdupage`), else
     * `WrongPassword`; a picture check: `Captcha`.
     */
    fun accounts(answer: ByteArray): List<EduPageSignedIn> {
        val root = EduPageJSON.parse(answer)
        if (listOf("captcha", "needCaptcha", "cap").any { EduPageJSON.bool(root[it]) }) throw EduPageError.Captcha
        fun JSONValue.Object.first(a: String, b: String): JSONValue? = if (a in members) members[a] else members[b]
        val accounts = EduPageJSON.objects(root["users"]).mapNotNull { row ->
            val user = EduPageJSON.text(row["userid"])
            val session = EduPageJSON.text(row["esid"])
            val school = EduPageJSON.text(row["edupage"])?.let { try { EduPageSchool.of(it) } catch (_: EduPageError) { null } }
            if (user == null || session == null || school == null) null else EduPageSignedIn(
                EduPageAccount(
                    user, school, EduPageJSON.text(row["typ"]).orEmpty(), EduPageJSON.name(row.first("firstname", "first_name")).orEmpty(),
                    EduPageJSON.name(row.first("lastname", "last_name")).orEmpty(), EduPageJSON.bool(row["need2fa"]),
                ),
                EduPageSecret(session),
            )
        }
        if (accounts.isEmpty()) throw if (EduPageJSON.bool(root["needEdupage"])) EduPageError.WrongName else EduPageError.WrongPassword
        return accounts
    }

    /** The token of web login step 1. */
    fun token(answer: ByteArray): EduPageSecret =
        EduPageSecret(EduPageJSON.text(EduPageJSON.parse(answer)["token"]) ?: throw EduPageError.Unreadable)

    sealed interface WebLogin {
        data class SignedIn(val session: EduPageSecret?) : WebLogin
        /** Go on with `secondFactorPage`. */
        data class NeedsSecondFactor(val session: EduPageSecret?) : WebLogin
    }

    private fun isOK(root: JSONValue.Object) = EduPageJSON.string(root["status"])?.lowercase() == "ok"

    /** The answer of web login step 2 or of finishing the second factor (both may come as `eqz:` + base64). */
    fun webLogin(answer: ByteArray): WebLogin {
        val root = EduPageJSON.parse(answer)
        if (!isOK(root)) {
            val error = listOfNotNull(EduPageJSON.string(EduPageJSON.obj(root["err"])?.get("error_id")), EduPageJSON.string(root["error"]))
                .joinToString(" ") { it.lowercase() }
            throw when {
                "captcha" in error -> EduPageError.Captcha
                "password" in error || "heslo" in error -> EduPageError.WrongPassword
                listOf("user", "meno", "name", "login").any { it in error } -> EduPageError.WrongName
                else -> EduPageError.Unreadable
            }
        }
        val session = EduPageJSON.text(root["session"])?.let(::EduPageSecret)
        return if (EduPageJSON.bool(root["need2fa"])) WebLogin.NeedsSecondFactor(session) else WebLogin.SignedIn(session)
    }

    data class SecondFactor(
        /** Devices with the EduPage app that can confirm; empty = only the e-mail code. */
        val deviceNames: List<String>,
        /** The masked address the code goes to. */
        val email: String?,
    )

    /** The `var props = {…};` of the second-factor page. */
    fun secondFactor(page: ByteArray): SecondFactor {
        val props = try {
            EduPageJSON.embeddedObject(page, call = "var props =")
        } catch (_: EduPageError) {
            throw EduPageError.Unreadable
        }
        val devices = EduPageJSON.strings(props["deviceNames"]).mapNotNull { EduPageJSON.name(JSONValue.Text(it)) }
        return SecondFactor(devices, EduPageJSON.name(props["email"]))
    }

    sealed interface Confirmation {
        data object Waiting : Confirmation
        data object Expired : Confirmation
        /** Finish with `EduPageRequest.twoFactorComplete(secret)`; never stored. */
        data class Confirmed(val secret: EduPageSecret) : Confirmation
    }

    /** One poll answer (every 3 s, at most 5 minutes; the caller counts the time). */
    fun confirmation(answer: ByteArray): Confirmation {
        val root = try { EduPageJSON.parse(answer) } catch (_: EduPageError) { return Confirmation.Waiting }
        if (isOK(root)) EduPageJSON.text(root["data"])?.let { return Confirmation.Confirmed(EduPageSecret(it)) }
        return if (EduPageJSON.bool(EduPageJSON.obj(root["data"])?.get("requestexpired"))) Confirmation.Expired else Confirmation.Waiting
    }

    /** The e-mail code was sent (null), or EduPage wants the user to wait this many seconds first. */
    fun emailCode(answer: ByteArray): Int? {
        val root = EduPageJSON.parse(answer)
        if (isOK(root)) return null
        val seconds = EduPageJSON.int(EduPageJSON.obj(root["data"])?.get("retryInSeconds")) ?: throw EduPageError.Unreadable
        return seconds.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
    }

    /** True when a parent account switched to the child (the answer starts with "OK"). */
    fun switchedChild(answer: ByteArray): Boolean = String(answer, 0, minOf(answer.size, 16)).trimBlank().startsWith("OK")

    /** A dead session: a redirect to the login page, or the body `notlogged`. */
    fun isSignedOut(status: Int, location: String?, body: ByteArray): Boolean =
        status in 300..399 && location?.contains("/login") == true || body.size < 64 && String(body).trimBlank() == "notlogged"

    /** Throws `WrongChild` when a page of pupil data names another pupil than [studentID], or none at all. */
    internal fun check(data: JSONValue.Object, studentID: String?) {
        if (studentID != null && EduPageJSON.text(data["studentid"]) != studentID) throw EduPageError.WrongChild
    }
}

/** Grades (`/znamky/`, the JSON argument of `znamkyStudentViewer(`). */
object EduPageGrades {
    data class Result(
        val grades: List<SchoolGrade>,
        val subjects: List<SchoolSubject>,
        /** Grades not imported: words, symbols, "2-", points in a subject that also has marks, damaged values. */
        val leftOut: Int,
    )

    /**
     * Marks (type 1) as they are ("1", "1,5", also with a comment after a space or in brackets); points and percent (types 2, 3) as
     * percent, from the value and the maximum (`p_vaha_body`), and only in subjects without marks, because one average cannot mix scales.
     * Weight = `p_vaha` / 20. [studentID] (parent accounts): another pupil's page is refused. Throws [EduPageError].
     */
    fun result(page: ByteArray, studentID: String? = null): Result {
        val data = EduPageJSON.embeddedObject(page, call = "znamkyStudentViewer")
        EduPageSignIn.check(data, studentID)
        val events = HashMap<String, Map<String, JSONValue.Object>>()
        for ((provider, value) in EduPageJSON.obj(data["vsetkyUdalosti"])?.members.orEmpty()) {
            val rows = HashMap<String, JSONValue.Object>()
            if (value is JSONValue.Object) {
                for ((id, row) in value.members) if (row is JSONValue.Object) rows[EduPageJSON.text(row["UdalostID"]) ?: id] = row
            } else {
                for (row in EduPageJSON.objects(value)) EduPageJSON.text(row["UdalostID"])?.let { rows[it] = row }
            }
            events[provider] = rows
        }
        val names = HashMap<String, SchoolSubject>()
        val predmety = data["predmety"]
        val subjectRows = EduPageJSON.obj(predmety)?.members.orEmpty().toList() + EduPageJSON.objects(predmety).map { EduPageJSON.text(it["PredmetID"]).orEmpty() to it }
        for ((key, row) in subjectRows) {
            if (row !is JSONValue.Object) continue
            val short = EduPageJSON.name(row["p_skratka"])
            val id = EduPageJSON.text(row["PredmetID"]) ?: key
            names[id] = SchoolSubject(id, EduPageJSON.name(row["p_meno"]) ?: short ?: continue, short)
        }
        val marks = ArrayList<SchoolGrade>()
        val points = ArrayList<SchoolGrade>()
        var leftOut = 0
        val seen = HashSet<String>()
        for (row in EduPageJSON.objects(data["vsetkyZnamky"])) {
            val id = EduPageJSON.text(row["znamkaid"]) ?: continue
            if (!seen.add(id)) continue
            val event = EduPageJSON.text(row["udalostid"])?.let { events[EduPageJSON.text(row["provider"]) ?: "edupage"]?.get(it) }
            val subjectID = listOfNotNull(EduPageJSON.text(row["predmetid"]), EduPageJSON.text(event?.get("PredmetID"))).firstOrNull { it != "vsetky" }
            val subject = names[subjectID]?.name
            val date = EduPageJSON.date(row["datum"])
            val raw = EduPageJSON.text(row["data"])
            // Without its event the grade's type is unknown: a 3 could be a mark or points.
            val type = EduPageJSON.string(event?.get("p_typ_udalosti"))
            val value = if (raw == null) null else if (type == "1") mark(raw) else percent(raw, EduPageJSON.double(event?.get("p_vaha_body")))
            val weightText = EduPageJSON.double(event?.get("p_vaha"))
            val weight = if (weightText == null) 100 else roundedInt(weightText * 5)
            if (subject == null || date == null || type == null || value == null || weight == null || value !in Grade.valueRange || weight !in Grade.weightRange) {
                leftOut += 1
                continue
            }
            (if (type == "1") marks else points) += SchoolGrade(id, subject, EduPageJSON.name(event?.get("p_meno")).orEmpty(), value, weight, date)
        }
        val markSubjects = marks.mapTo(HashSet()) { it.subjectID }
        val kept = points.filter { it.subjectID !in markSubjects }
        val grades = marks + kept
        val usedNames = grades.mapTo(HashSet()) { it.subjectID }
        // A subject's external ID is its name, as in the timetable (EduPage's numbers change between versions).
        val subjects = names.entries.sortedWith { a, b -> compareCanonical(a.key, b.key) }.map { it.value }.filter { it.name in usedNames }
            .distinctBy { it.name }.map { it.copy(externalID = it.name) }
        return Result(grades, subjects, leftOut + points.size - kept.size)
    }

    /** Points as percent of [maximum], or a percent when there is none; in hundredths. */
    private fun percent(raw: String, maximum: Double?): Int? {
        val number = (mark(raw) ?: return null) / 100.0
        return if (maximum != null && maximum > 0) {
            if (number <= maximum) roundedInt(number / maximum * 10_000) else null
        } else {
            if (number <= 100) roundedInt(number * 100) else null
        }
    }

    /** A plain number in hundredths ("1", "1,5", "1.5", "2 (better)"); null for "2-", words and symbols. */
    internal fun mark(raw: String): Int? {
        val head = raw.replace('\u00A0', ' ').trimSpaces().takeWhile { it != ' ' && it != '(' }.replace(',', '.')
        val isNumber = head.length in 1..9 && head.all { it in '0'..'9' || it == '.' } && head.count { it == '.' } <= 1 && head.first() != '.' && head.last() != '.'
        return if (isNumber) head.swiftDouble()?.let { roundedInt(it * 100) } else null
    }
}

/** Homework, tests and projects (`/exam/`, the JSON argument of `homeworklist(`). */
object EduPageHomework {
    data class Result(
        val tasks: List<SchoolTask>,
        val exams: List<SchoolExam>,
        val subjects: List<SchoolSubject>,
        /** Lessons, unknown types, and exams without a date. */
        val leftOut: Int,
    )

    /**
     * `hw`, `etesthw` → homework; `pexam`, `projekt` → assignment; `exam`, `bexam`, `sexam`, `oexam`, `rexam`, `testing`, `test`, `etest`,
     * `etestprint` → exam. In "a|b" the part after "|" decides first. Deleted ones (`stav` "d") are left out, so a refresh deletes them;
     * a task without a due date stays undated. Throws [EduPageError].
     */
    fun result(page: ByteArray, studentID: String? = null): Result {
        val data = EduPageJSON.embeddedObject(page, call = "homeworklist")
        EduPageSignIn.check(data, studentID)
        val tasks = ArrayList<SchoolTask>()
        val exams = ArrayList<SchoolExam>()
        var leftOut = 0
        val seen = HashSet<String>()
        for (row in EduPageJSON.objects(data["homeworks"])) {
            val id = EduPageJSON.text(row["homeworkid"]) ?: continue
            if (!seen.add(id) || EduPageJSON.string(row["stav"]) == "d") continue
            val kind = EduPageJSON.string(row["typ"]).orEmpty().lowercase().parts('|').asReversed().firstNotNullOfOrNull(::kind)
            val title = EduPageJSON.name(row["name"])
            val due = EduPageJSON.date(row["dateto"])
            val examDate = due ?: EduPageJSON.date(row["datefrom"])
            // By name, as in the timetable; an item without a subject name has no subject.
            val subject = EduPageJSON.name(row["predmet_meno"])
            val notes = EduPageJSON.notes(row["details"])
            if (kind == null || title == null || kind is Kind.Exam && examDate == null) {
                leftOut += 1
                continue
            }
            when (kind) {
                is Kind.Task -> tasks += SchoolTask(id, subject, title, kind.kind, due, notes)
                is Kind.Exam -> exams += SchoolExam(id, subject, title, kind.kind, examDate!!, notes)
            }
        }
        val used = (tasks.mapNotNull { it.subjectID } + exams.mapNotNull { it.subjectID }).toSet()
        return Result(tasks, exams, used.sortedCanonically().map { SchoolSubject(it, it) }, leftOut)
    }

    internal sealed interface Kind {
        data class Task(val kind: TaskKind) : Kind
        data class Exam(val kind: ExamKind) : Kind
    }

    internal fun kind(type: String): Kind? = when (type) {
        "hw", "etesthw" -> Kind.Task(TaskKind.homework)
        "pexam", "projekt" -> Kind.Task(TaskKind.assignment)
        "oexam" -> Kind.Exam(ExamKind.oral)
        "exam", "bexam", "sexam", "rexam" -> Kind.Exam(ExamKind.written)
        "testing", "test", "etest", "etestprint" -> Kind.Exam(ExamKind.test)
        else -> null
    }
}

package sk.simondev.tabula.core.ais

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.imports.ImportVocabulary
import sk.simondev.tabula.core.imports.swiftInt
import sk.simondev.tabula.core.model.ExamKind
import sk.simondev.tabula.core.model.LessonType
import sk.simondev.tabula.core.schedule.SubjectCredits
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.*

// AiS2 (UPJŠ Košice): the Angular student app's JSON under /ais/rest/ (SCHOOL_SYNC_AIS.md §2–3). Facts, by client:
// - C1 CyberScoper/ais-euba (MIT, 2026-09, server/aisClient.js): token hand-over, the read paths, `?lng=SK`, field names of studies,
//   timetable, grades and exams. Its author mapped the field names without a live answer, so every one is unconfirmed.
// - C2 dsenchyshyn/ais2-exam-watcher (no licence, read for facts, Comenius, 2026-12): `skusky/{zl}/v2` is an array of terms with `id`,
//   `predmetSkratka`, `datumEn`, `datumSk`, `cas`, `datumPrihlasenia` (set = registered), `terminNaplneny`, `mozeSaPrihlasit`.
// - C3 fmfi-svt/votr (Apache-2.0, 2026-11, aisikl/app.py): the fixed header is read from the public main.js; 401 = logged out; a new
//   AISAuth may arrive with any answer. The main.js scan below follows votr's `_access_token_re`.

/** The fixed header the student app sends to get a token, as found in main.js. */
data class AiS2TokenHeader(val name: String, val value: String)

/** A signed-in AiS2 session: the `JSESSIONID` cookie value and the current `AISAuth` token. Keep it in the secret store only; it prints empty. */
data class AiS2Session(val cookie: String, val aisAuth: String) {
    /** The session with the `AISAuth` this answer carries, if any (C1, C3: replaced whenever an answer has a new one). */
    fun updated(by: AISAnswer): AiS2Session = by.header("AISAuth")?.takeIf(AISRequest::isSafeHeaderValue)?.let { copy(aisAuth = it) } ?: this

    override fun toString(): String = "AiS2Session(…)"
}

/** A study, only from `decodeStudies` (no public constructor), so the person taken from it was read in this refresh. */
@ConsistentCopyVisibility
data class AiS2Study internal constructor(val id: String, val name: String?, val sheets: List<AiS2Sheet>) {
    override fun toString(): String = "AiS2Study(${sheets.size} sheets)"
}

/** An enrolment sheet (zápisný list): one per study and academic year; grades and exams are read per sheet. */
@ConsistentCopyVisibility
data class AiS2Sheet internal constructor(
    val id: String,
    val studyID: String,
    /** Academic year as AiS2 writes it ("2026/2027"), compared as text like C1. */
    val year: String?,
    val name: String?,
) {
    override fun toString(): String = "AiS2Sheet($year)"

    /** 1 September of the first year to 31 August of the next ("2026/2027", also "2026/27"); null when [year] is not in that form. */
    val academicYear: LocalDateRange?
        get() {
            val first = year?.takeIf { it.length >= 4 }?.take(4)?.swiftInt()?.toInt() ?: return null
            val start = LocalDate.of(first, 9, 1) ?: return null
            val end = LocalDate.of(first + 1, 8, 31) ?: return null
            val rest = year.drop(4)
            return if (rest.isEmpty() || rest == "/${first + 1}" || rest == "/" + "${first + 1}".takeLast(2)) LocalDateRange(start, end) else null
        }
}

/** The functions throw [AISError]. */
object AiS2 {
    // Requests

    /** The public student app script that holds the token header. */
    fun mainScriptRequest(university: AISUniversity): AISRequest =
        AISRequest(AISRequest.Kind.mainScript, AISRequest.Method.GET, ais2(university), "/ais/apps/student/sk/main.js", emptyMap())

    private val blank = " \t\n\r"
    private val reserved = setOf("cookie", "host", "authorization", "aisauth", "content-length", "content-type", "transfer-encoding")

    /**
     * Finds the fixed header in main.js: `retrieveAccessToken(){…setRequestHeader("<name>","<value>")` with no brace in between (C3). The
     * value changes on some AiS2 updates, so it is read every sign-in, never built in.
     */
    fun tokenHeader(inMainScript: String): AiS2TokenHeader {
        val text = inMainScript
        val marker = "retrieveAccessToken()"
        val call = "setRequestHeader(\""
        var from = 0
        while (true) {
            val found = text.indexOf(marker, from)
            if (found < 0) throw AISError.UnexpectedAnswer(listOf("main.js"))
            from = found + marker.length
            var index = from
            while (index < text.length && text[index] in blank) index += 1
            if (index >= text.length || text[index] != '{') continue
            val body = text.substring(index + 1, (index + 1 until text.length).firstOrNull { text[it] in "{}" } ?: text.length)
            val callStart = body.indexOf(call)
            if (callStart < 0) continue
            var cursor = callStart + call.length
            /** The text up to the closing quote; null when it is empty, escaped or not closed. */
            fun literal(): String? {
                val start = cursor
                while (cursor < body.length && body[cursor] != '"' && body[cursor] != '\\') cursor += 1
                if (cursor >= body.length || body[cursor] != '"' || cursor == start) return null
                return body.substring(start, cursor++)
            }
            val name = literal()
            if (name == null || body.getOrNull(cursor) != ',') continue
            cursor += 1
            while (cursor < body.length && body[cursor] in blank) cursor += 1
            if (body.getOrNull(cursor) != '"') continue
            cursor += 1
            val value = literal()
            if (value == null || body.getOrNull(cursor) != ')') continue
            if (name.length > 64 || !name.all(::isTokenCharacter) || name.lowercase() in reserved || !AISRequest.isSafeHeaderValue(value)) {
                throw AISError.UnexpectedAnswer(listOf("main.js"))
            }
            return AiS2TokenHeader(name, value)
        }
    }

    /** `POST /ais/rest/apps/get-access-token` with the fixed header and the session cookie (C1, C2 send POST; C3 sends GET). */
    fun accessTokenRequest(university: AISUniversity, header: AiS2TokenHeader, cookie: String): AISRequest {
        if (!header.name.all(::isTokenCharacter) || !AISRequest.isSafeHeaderValue(header.value)) throw AISError.NotAllowed
        val headers = AISRequest.cookieHeader(AISProduct.ais2.sessionCookie, cookie) + (header.name to header.value)
        return AISRequest(AISRequest.Kind.accessToken, AISRequest.Method.POST, ais2(university), "/ais/rest/apps/get-access-token", headers)
    }

    /** The session from the token answer: 200 with an `AISAuth` header; 401 = not signed in (C3). */
    fun session(fromTokenAnswer: AISAnswer, cookie: String): AiS2Session {
        fromTokenAnswer.checkStatus()
        val token = fromTokenAnswer.header("AISAuth")?.takeIf(AISRequest::isSafeHeaderValue) ?: throw AISError.UnexpectedAnswer(listOf("AISAuth"))
        return AiS2Session(cookie, token)
    }

    /** Studies and enrolment sheets. Also the sign-in proof: a session whose studies read is not a dead session is signed in. */
    fun studiesRequest(university: AISUniversity, session: AiS2Session): AISRequest =
        read(AISRequest.Kind.studies, university, "portal/student-predmety/studia", session)

    fun timetableRequest(university: AISUniversity, session: AiS2Session): AISRequest =
        read(AISRequest.Kind.timetable, university, "apps/rozvrh/data", session)

    fun gradesRequest(university: AISUniversity, sheet: String, session: AiS2Session): AISRequest =
        read(AISRequest.Kind.grades, university, "portal/student-predmety/znamky/$sheet", session)

    fun examsRequest(university: AISUniversity, sheet: String, session: AiS2Session): AISRequest =
        read(AISRequest.Kind.exams, university, "portal/student-predmety/skusky/$sheet/v2", session)

    fun termDatesRequest(university: AISUniversity, sheet: String, session: AiS2Session): AISRequest =
        read(AISRequest.Kind.termDates, university, "portal/student-predmety/upozornenia/$sheet", session)

    private fun read(kind: AISRequest.Kind, university: AISUniversity, path: String, session: AiS2Session): AISRequest {
        if (!AISRequest.isSafeHeaderValue(session.aisAuth)) throw AISError.NotAllowed
        val headers = AISRequest.cookieHeader(AISProduct.ais2.sessionCookie, session.cookie) + mapOf("AISAuth" to session.aisAuth, "Accept" to "application/json")
        return AISRequest(kind, AISRequest.Method.GET, ais2(university), AISAllowList.ais2Rest + path + "?lng=SK", headers)
    }

    private fun ais2(university: AISUniversity): AISUniversity {
        if (university.product != AISProduct.ais2) throw AISError.NotAllowed
        return university
    }

    // Studies

    private val studyKeys = setOf("id", "name", "program", "zapisneListy")
    private val sheetKeys = setOf("id", "akRok", "name")

    /** C1 `normalizeStudies`: `{data:[…]}` or a list; a study has `id`, `name`/`program`, `zapisneListy[]` with `id`, `akRok`, `name`. */
    fun decodeStudies(answer: AISAnswer): AISRead<List<AiS2Study>> {
        val report = AISReport()
        fun id(item: AISObject): String? = item.text("id")?.takeIf(AISAllowList::isSheetID).also { if (it == null) report.add(item.path + ".id") }
        val studies = list(answer.json(AISProduct.ais2), "data", report).mapNotNull { value ->
            val study = AISObject.of(value, "data[]", studyKeys, report) ?: return@mapNotNull null
            val studyID = id(study) ?: return@mapNotNull null
            val sheets = study.list("zapisneListy").orEmpty().mapNotNull { item ->
                val sheet = AISObject.of(item, "data[].zapisneListy[]", sheetKeys, report)
                // The sheet ID becomes a path part: anything but letters, digits, "_" and "-" is refused (ais-euba's "znamky/../../" bug).
                sheet?.let(::id)?.let { AiS2Sheet(it, studyID, sheet.text("akRok"), sheet.text("name")) }
            }
            AiS2Study(studyID, study.text("name", "program"), sheets)
        }
        report.finish()
        return AISRead(emptyList(), studies, unknownFields = report.unknownFields)
    }

    /**
     * The person of a sheet from this refresh's studies read, refused when it is not the connection's [stored] study (null when
     * connecting): another account signed in, or a new study (Bc. → Mgr.), which the app connects as a new timetable.
     */
    fun person(of: AiS2Sheet, at: AISUniversity, stored: String?): AISPerson = AISPerson.of(ais2(at), of.studyID, stored)

    /** The sheets of the newest academic year (C1 takes the newest). More than one (two studies at once): the user picks. */
    fun latestSheets(studies: List<AiS2Study>): List<AiS2Sheet> {
        val sheets = studies.flatMap { it.sheets }
        val newest = sheets.map { it.year.orEmpty() }.maxWithOrNull(::compareCanonical) ?: return emptyList()
        return sheets.filter { it.year.orEmpty() == newest }
            .sortedWith(Comparator<AiS2Sheet> { a, b -> compareScalars(a.studyID, b.studyID) }.thenByCanonical { it.id })
    }

    // Timetable

    private val lessonKeys = setOf(
        "den", "dayOfWeek", "casOd", "od", "casDo", "do", "predmetNazov", "popis", "nazov", "predmetSkratka", "skratka", "typ", "typRozsahu",
        "miestnostNazov", "miestnosti", "budovaKod", "vyucujuci", "ucitel", "pravidelnost", "datumOd", "datumDo",
    )

    /**
     * `apps/rozvrh/data` (C1 `normalizeSchedule`): `{data:[…]}` or a list of lessons with day, times, subject, type, room, building, teacher,
     * regularity and dates. [weeks] is needed only when lessons run in odd or even weeks; `weekTerm` is the first date of those lessons (a new
     * semester asks again).
     */
    fun decodeTimetable(answer: AISAnswer, weeks: AISWeekAnchor? = null): AISRead<SchoolTimetable> {
        val report = AISReport()
        val subjects = HashMap<String, SchoolSubject>()
        val lessons = list(answer.json(AISProduct.ais2), "data", report).mapNotNull { value ->
            val item = AISObject.of(value, "data[]", lessonKeys, report) ?: return@mapNotNull null
            fun refused(key: String): SchoolLesson? { report.add("${item.path}.$key"); return null }
            val subject = AISText.subject(code = item.text("predmetSkratka", "skratka"), name = item.text("predmetNazov", "popis", "nazov"))
                ?: return@mapNotNull refused("predmetNazov")
            val weekday = day(item, report)
            val start = item.text("casOd", "od")?.let(AISDates::time) ?: return@mapNotNull refused("casOd")
            val end = item.text("casDo", "do")?.let(AISDates::time)?.takeIf { start < it } ?: return@mapNotNull refused("casDo")
            // C1: "TYZ" = every week. Other codes are unknown: refused until a real answer shows them; words are read.
            val regularity = item.text("pravidelnost")?.takeIf { it.uppercase() != "TYZ" }
            val parity = regularity?.let { AISWeekParity.of(it) ?: return@mapNotNull refused("pravidelnost") }
            val from = item.text("datumOd")
            val to = item.text("datumDo")
            val validity = if (from == null && to == null) null else {
                val first = from?.let(AISDates::date)
                val last = to?.let(AISDates::date)
                if (first == null || last == null || first > last) return@mapNotNull refused("datumOd")
                LocalDateRange(first, last)
            }
            if (weekday == null) return@mapNotNull refused("den")
            // Block teaching: one date, which must be on the lesson's day.
            if (validity != null && validity.dayCount < 7 && validity.days.none { it.weekday == weekday }) return@mapNotNull refused("den")
            subjects.putIfAbsent(subject.externalID, subject)
            SchoolLesson(
                "", subject.externalID, weekday, parity?.cycleWeeks, start = start, end = end, validity = validity, room = room(item, report),
                building = item.text("budovaKod"), teacher = teacher(item, report), lessonType = type(item, report),
            )
        }
        report.finish()
        val term = lessons.filter { it.cycleWeeks != null }.mapNotNull { it.validity?.start }.minOrNull()?.isoString
        return AISLessons.timetable(subjects, lessons, weeks, term, report)
    }

    private val dayNames = mapOf("pondelok" to 1, "utorok" to 2, "streda" to 3, "stvrtok" to 4, "piatok" to 5, "sobota" to 6, "nedela" to 7)

    /** C1 `dayToIndex`: 1 = Monday … (a number, digits, or a Slovak day name). */
    private fun day(item: AISObject, report: AISReport): Weekday? {
        val (key, value) = item.first(listOf("den", "dayOfWeek")) ?: return null
        val number = when (value) {
            is JSONValue.Integer -> value.value
            is JSONValue.Text -> AISText.clean(value.value).swiftInt() ?: dayNames[ImportText.fold(value.value)]?.toLong()
            else -> null
        }
        return number?.takeIf { it in 1..7 }?.let { Weekday.of(it.toInt()) }.also { if (it == null) report.add(item.path + "." + key) }
    }

    private fun room(item: AISObject, report: AISReport): String? = item.text("miestnostNazov") ?: AISText.join(strings(item, "miestnosti", report))

    private fun teacher(item: AISObject, report: AISReport): String? = AISText.join(strings(item, "vyucujuci", report)) ?: item.text("ucitel")

    /** C1 shows lists of plain names; objects are not known yet. */
    private fun strings(item: AISObject, key: String, report: AISReport): List<String> = item.list(key).orEmpty().mapNotNull { value ->
        when (value) {
            is JSONValue.Text -> AISText.clean(value.value)
            JSONValue.Null -> null
            else -> { report.add("${item.path}.$key[]"); null }
        }
    }

    private val types = mapOf("RSP" to LessonType.lecture, "RSC" to LessonType.tutorial, "RSS" to LessonType.seminar)

    /** C1 `TYP_LABEL`: RSP lecture, RSC exercise (cvičenie), RSS seminar; else `typRozsahu` as a word or a letter of "2P+2C". */
    private fun type(item: AISObject, report: AISReport): LessonType? {
        val code = item.text("typ")
        val text = if (code == null) item.text("typRozsahu") ?: return null else code
        val type = if (code != null) types[code.uppercase()] else ImportVocabulary.lessonType(text, bracketed = true, listOf("sk"))
        if (type == null) report.add(item.path + if (code != null) ".typ" else ".typRozsahu")
        return type
    }

    // Grades

    private val gradeKeys = setOf(
        "predmetSkratka", "skratka", "kod", "predmetNazov", "nazov", "name", "kredit", "kredity", "credits", "kodSemesterSK", "kodSemester",
        "semester", "hodnotenieKod", "znamka", "grade", "hodnoteniePopis", "hodnotenieDatum", "popisSposobUkoncenia", "ukoncenie", "rozsah",
    )

    private val completions = setOf("z", "zapocitane", "absolvoval")

    /**
     * `znamky/{sheet}` (C1 `normalizeSubjects`): `{znamky:[…]}` or a list of subjects with code, name, credits, semester and a letter (null
     * until graded). A letter becomes one grade ([AISLetterGrade]); a subject without credits cannot weigh it and is counted. The part covers
     * the academic year of [sheet], 1 October to 30 September (September resits of the old sheet stay out of the new one), so a new, still
     * empty year never deletes last year's grades. The year is in each grade's ID: a repeated subject keeps last year's grade (FX) next to
     * this year's.
     */
    fun decodeGrades(answer: AISAnswer, sheet: AiS2Sheet): AISRead<SchoolPart<SchoolGrade>> {
        val firstYear = sheet.academicYear?.start?.year
        val start = firstYear?.let { LocalDate.of(it, 10, 1) }
        val end = firstYear?.let { LocalDate.of(it + 1, 9, 30) }
        if (start == null || end == null) throw AISError.UnexpectedAnswer(listOf("data[].zapisneListy[].akRok"))
        val report = AISReport()
        val subjects = HashMap<String, SchoolSubject>()
        var leftOut = 0
        val grades = list(answer.json(AISProduct.ais2), "znamky", report).mapNotNull { value ->
            val item = AISObject.of(value, "znamky[]", gradeKeys, report) ?: return@mapNotNull null
            fun refused(key: String): SchoolGrade? { report.add("${item.path}.$key"); return null }
            val subject = AISText.subject(code = item.text("predmetSkratka", "skratka", "kod"), name = item.text("predmetNazov", "nazov", "name"))
                ?: return@mapNotNull refused("predmetNazov")
            subjects.putIfAbsent(subject.externalID, subject)
            val semester = item.text("kodSemesterSK", "kodSemester", "semester")
            val credits = item.number("kredit", "kredity", "credits")?.takeIf { it in 0.0..60.0 }
            val key = item.first(listOf("hodnotenieKod", "znamka", "grade"))?.first
            val text = key?.let { item.text(it) }
            val letter = text?.let(AISLetterGrade::of)
            val isCompleted = letter == null && text != null && ImportText.fold(text) in completions
            // Credits of every subject, also without a grade (STUDENT_TOOLS §7): earned by A…E or a completion, not by FX or nothing yet; a
            // subject repeated in the same sheet is earned once a row earned it.
            if (credits != null) {
                val isEarned = isCompleted || (letter != null && letter != AISLetterGrade.fx)
                subjects.computeIfPresent(subject.externalID) { _, known ->
                    if (known.credits == null || (isEarned && !known.credits.earned)) known.copy(credits = SubjectCredits(roundedInt(credits * 100)!!, isEarned)) else known
                }
            }
            if (key == null || isCompleted) return@mapNotNull null
            if (letter == null) return@mapNotNull refused(key)
            if (credits == null) return@mapNotNull refused("kredit")
            val date = item.text("hodnotenieDatum")?.let(AISDates::date) ?: return@mapNotNull refused("hodnotenieDatum")
            val weight = roundedInt(credits * 100)!!
            if (weight < 1) {
                leftOut += 1
                return@mapNotNull null
            }
            SchoolGrade("${subject.externalID}|${semester.orEmpty()}|$firstYear", subject.externalID, letter.rawValue, letter.valueHundredths, weight, date)
        }
        report.finish()
        return AISRead(
            subjects.values.sortedWith(AISText.subjectOrder), SchoolPart(grades.sortedWith { a, b -> compareCanonical(a.externalID, b.externalID) }, LocalDateRange(start, end)),
            leftOut, report.unknownFields, report.uncertainFields,
        )
    }

    // Exams

    private val examKeys = setOf(
        "id", "terminId", "idPredmetZl", "predmetSkratka", "skratka", "predmetNazov", "nazovPredmetu", "predmet", "datumEn", "datumSk", "datum",
        "terminDatum", "datumKonania", "cas", "casOd", "miestnost", "miestnostNazov", "hodnotiaci", "ucitel", "vyucujuci", "terminPopis", "typ",
        "prihlaseny", "jePrihlaseny", "datumPrihlasenia", "datumPrihlasDoSk", "terminNaplneny", "mozeSaPrihlasit", "kapacita", "maxPocet",
        "pocetPrihlasenych", "obsadene",
    )

    /**
     * `skusky/{sheet}/v2`: a list of exam terms (C2; C1 names other spellings). Only terms the student is registered for become exams:
     * `datumPrihlasenia` set (C2) or `prihlaseny`/`jePrihlaseny` true (C1). Open terms are offers, not the student's exams. The part covers
     * tomorrow on: past exams, those of earlier sheets and one AiS2 drops on its own day are never deleted by a list that no longer shows them.
     */
    fun decodeExams(answer: AISAnswer, today: LocalDate): AISRead<SchoolPart<SchoolExam>> {
        val report = AISReport()
        val subjects = HashMap<String, SchoolSubject>()
        val exams = list(answer.json(AISProduct.ais2), null, report).mapNotNull { value ->
            val item = AISObject.of(value, "[]", examKeys, report) ?: return@mapNotNull null
            fun refused(key: String): SchoolExam? { report.add("${item.path}.$key"); return null }
            val isRegistered = if (item.has("datumPrihlasenia")) item.text("datumPrihlasenia") != null
            else item.flag("prihlaseny", "jePrihlaseny") ?: return@mapNotNull refused("datumPrihlasenia")
            val id = item.text("id", "terminId") ?: return@mapNotNull refused("id")
            val date = item.text("datumEn", "datumSk", "datum", "terminDatum", "datumKonania")?.let(AISDates::date) ?: return@mapNotNull refused("datumEn")
            val subject = AISText.subject(code = item.text("predmetSkratka", "skratka"), name = item.text("predmetNazov", "nazovPredmetu", "predmet"))
                ?: return@mapNotNull refused("predmetSkratka")
            val time = item.text("cas", "casOd")?.let(AISDates::time)
            val room = item.text("miestnost", "miestnostNazov")
            if (!isRegistered) return@mapNotNull null
            subjects.putIfAbsent(subject.externalID, subject)
            SchoolExam(
                id, subject.externalID, subject.name, ExamKind.final, date, listOfNotNull(time?.isoString, room).joinToString(" · ").ifEmpty { null },
            )
        }
        report.finish()
        val tomorrow = today.adding(days = 1)
        val ahead = LocalDateRange(tomorrow, LocalDate.of(today.year + 20, 12, 31) ?: tomorrow)
        return AISRead(
            subjects.values.sortedWith(AISText.subjectOrder), SchoolPart(exams.sortedWith { a, b -> compareCanonical(a.externalID, b.externalID) }, ahead),
            unknownFields = report.unknownFields, uncertainFields = report.uncertainFields,
        )
    }

    // Helpers

    /** The items of a list answer, or of `{<wrapper>: […]}` (that key only). */
    private fun list(root: JSONValue, wrapper: String?, report: AISReport): List<JSONValue> {
        if (root is JSONValue.Array) return root.items
        if (wrapper != null) AISObject.of(root, "(root)", setOf(wrapper), report)?.list(wrapper)?.let { return it }
        report.add("(root)")
        return emptyList()
    }

    /** RFC 9110 token characters. */
    private fun isTokenCharacter(c: Char): Boolean = c in '0'..'9' || c in 'A'..'Z' || c in 'a'..'z' || c in "!#$%&'*+-.^_`|~"
}

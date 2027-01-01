package sk.simondev.tabula.core.ais

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.imports.ImportVocabulary
import sk.simondev.tabula.core.imports.swiftInt
import sk.simondev.tabula.core.model.LessonType
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.*

// UIS (IS4U, Brno; STU students call it AIS): the personal timetable page answers JSON with `format=json` (SCHOOL_SYNC_AIS.md §3). Facts, by
// client:
// - U1 LukasAnda/ais-mobile (Apache-2.0, 2020, STU, data/Schedule.kt): `periodicLessons[]` with `courseId`, `courseCode`, `courseName`,
//   `dayOfWeek`, `startTime`, `endTime`, `room`, `roomStructured{name,id}`, `teachers[]{fullName,shortName,id}`, `typeName`, `isSeminar`,
//   `week`, `periodicity`, `note`, `campus`, `isDefaultCampus`, `facultyCode`; top-level `modificationDate`.
// - U2 bohous04/mendelu-is-extension (MIT, 2026-12, MENDELU, live): `typ_vypisu=konani` gives `blockLessons[]` with `id`, `date` (YYYYMMDD), the
//   same fields plus `isConsultation`, `studyId`, `periodId`; booleans are text; `daysOff[]` (always empty there); an empty range answers an HTML
//   page "nevyhovuje žádná rozvrhová akce" / "No class match"; a dead session answers 403 with the form.
// - U3 rusa95/calendar-from-ais-json (STU, 2025): `dayOfWeek` 1 = Monday … 7 = Sunday.
// - U4 EpicLordSandwich/AISplus (MIT): odd/even weeks are written in words in the note ("párny týždeň").
// - Kpyruy/Takt (read for facts only): a dead session redirects to /system/login.pl or /auth/system/login.pl.

/** The functions throw [AISError]. */
object UIS {
    // Requests

    /** `/auth/`: the sign-in proof (signed in = [checkSignedIn] passes) and a page that may carry the student number link. */
    fun homeRequest(university: AISUniversity, cookie: String): AISRequest =
        request(AISRequest.Kind.home, university, "/auth/?lang=${university.language}", cookie)

    /** The weekly timetable of [student] (U1, U2 address form). */
    fun timetableRequest(university: AISUniversity, student: String, cookie: String): AISRequest {
        if (!AISAllowList.isStudentNumber(student)) throw AISError.NotAllowed
        return request(
            AISRequest.Kind.timetable, university, "/auth/katalog/rozvrhy_view.pl?rozvrh_student=$student;zobraz=1;format=json;lang=${university.language}", cookie,
        )
    }

    /** Dated lessons and days off from `range.start` to `range.end`, at most 366 days (U2). */
    fun datedTimetableRequest(university: AISUniversity, student: String, range: LocalDateRange, cookie: String): AISRequest {
        if (!AISAllowList.isStudentNumber(student) || range.dayCount !in 1..366) throw AISError.NotAllowed
        val query = "rozvrh_student=$student;zobraz=1;format=json;typ_vypisu=konani;konani_od=${UISDate.format(range.start)};" +
            "konani_do=${UISDate.format(range.end)};lang=${university.language}"
        return request(AISRequest.Kind.datedTimetable, university, "/auth/katalog/rozvrhy_view.pl?$query", cookie)
    }

    private fun request(kind: AISRequest.Kind, university: AISUniversity, pathAndQuery: String, cookie: String): AISRequest =
        AISRequest(kind, AISRequest.Method.GET, uis(university), pathAndQuery, AISRequest.cookieHeader(AISProduct.uis.sessionCookie, cookie))

    /** Throws `SessionExpired` when the answer is a dead session (403, a redirect or the sign-in form), else returns. */
    fun checkSignedIn(answer: AISAnswer) { answer.content(AISProduct.uis) }

    private val studentLink = Regex("rozvrh_student=([0-9]*)")

    /**
     * The student number of the signed-in student from a UIS page's links to the personal timetable (`rozvrh_student=<digits>`). Several
     * different numbers or none: `UnexpectedAnswer`.
     */
    fun studentID(inPage: String): String = studentLink.findAll(inPage).map { it.groupValues[1] }.filter(AISAllowList::isStudentNumber).toSet().singleOrNull()
        ?: throw AISError.UnexpectedAnswer(listOf("rozvrh_student"))

    private fun uis(university: AISUniversity): AISUniversity {
        if (university.product != AISProduct.uis) throw AISError.NotAllowed
        return university
    }

    // Decoding

    private val rootKeys = setOf("modificationDate", "periodicLessons", "blockLessons", "daysOff")
    private val lessonKeys = setOf(
        "id", "date", "note", "week", "periodicity", "campus", "isDefaultCampus", "facultyCode", "courseId", "courseCode", "courseName", "typeName",
        "isSeminar", "isConsultation", "room", "roomStructured", "dayOfWeek", "startTime", "endTime", "teachers", "studyId", "periodId",
    )

    /**
     * The weekly timetable: `periodicLessons` (required) every week or in odd/even weeks, `blockLessons` (block teaching) on their one date.
     * [weeks] is needed only when lessons run in odd or even weeks; `weekTerm` is the lessons' `periodId` (a new term asks again).
     */
    fun decodeTimetable(answer: AISAnswer, weeks: AISWeekAnchor? = null): AISRead<SchoolTimetable> {
        val report = AISReport()
        val subjects = HashMap<String, SchoolSubject>()
        val lessons = ArrayList<SchoolLesson>()
        val terms = HashSet<String>()
        val root = body(answer) ?: return AISLessons.timetable(subjects, lessons, weeks, null, report)
        AISObject.of(root, "(root)", rootKeys, report)?.let { found ->
            val periodic = found.requiredList("periodicLessons").orEmpty()
            found.list("daysOff")
            for ((value, isDated) in periodic.map { it to false } + found.list("blockLessons").orEmpty().map { it to true }) {
                val read = lesson(value, if (isDated) "blockLessons[]" else "periodicLessons[]", isDated, report) ?: continue
                subjects.putIfAbsent(read.subject.externalID, read.subject)
                lessons += read.lesson
                if (!isDated && read.term != null) terms += read.term
            }
        }
        report.finish()
        return AISLessons.timetable(subjects, lessons, weeks, terms.singleOrNull(), report)
    }

    /** The person of this refresh's UIS page ([studentID]), refused when it is not the connection's [stored] student number (null when connecting). */
    fun person(inPage: String, at: AISUniversity, stored: String?): AISPerson = uis(at).let { AISPerson.of(it, studentID(inPage), stored) }

    /**
     * The dated answer for [range] against the weekly [base]: a dated lesson that is one of the base's own lessons on that date changes nothing
     * (or its room, building or teacher); any other is an extra lesson; a day off cancels the day. A base lesson missing from the dated answer is
     * not cancelled: whether UIS lists every lesson there is not known yet (U2 suggests it does). `blockLessons` must be there: a root without it is
     * not "no changes", it could delete earlier ones.
     */
    fun decodeDated(answer: AISAnswer, range: LocalDateRange, base: SchoolTimetable): AISRead<SchoolPart<SchoolChange>> {
        val root = body(answer) ?: return AISRead(emptyList(), SchoolPart(emptyList(), range))
        val report = AISReport()
        val subjects = HashMap<String, SchoolSubject>()
        // By external ID: each once.
        val changes = LinkedHashMap<String, SchoolChange>()
        fun add(change: SchoolChange) { changes.putIfAbsent(change.externalID, change) }
        val used = HashSet<String>()
        val extra = HashMap<String, Int>()
        // Weekly lessons by slot, so a hostile answer with many dated lessons costs one lookup each.
        val weekly = base.lessons.groupBy(::slotKey)
        AISObject.of(root, "(root)", rootKeys, report)?.let { found ->
            found.list("periodicLessons")
            val dated = found.requiredList("blockLessons").orEmpty().mapNotNull { lesson(it, "blockLessons[]", isDated = true, report) }
            for ((_, item) in dated.map { order(it.lesson) to it }.sortedWith { a, b -> compareCanonical(a.first, b.first) }) {
                val lesson = item.lesson
                val date = lesson.validity!!.start
                if (date !in range) {
                    report.add("blockLessons[].date")
                    continue
                }
                val candidates = weekly[slotKey(lesson)].orEmpty()
                val match = candidates.firstOrNull { "${it.externalID}|$date" !in used && it.validity != lesson.validity && AISLessons.occurs(it, date, base.weekCycle) }
                if (match != null) {
                    used += "${match.externalID}|$date"
                    val room = if (lesson.room != match.room) lesson.room.orEmpty() else null
                    val building = if (lesson.building != match.building) lesson.building.orEmpty() else null
                    val teacher = if (lesson.teacher != match.teacher) lesson.teacher.orEmpty() else null
                    if (room == null && building == null && teacher == null) continue
                    add(
                        SchoolChange(
                            "modify|$date|${match.externalID}", date, SchoolChange.Kind.modify, match.externalID, room = room, building = building, teacher = teacher,
                        ),
                    )
                } else if (candidates.none { it.validity == lesson.validity }) {
                    // Block teaching already in the base on its own date is not added again.
                    val key = "add|$date|${slotKey(lesson)}"
                    subjects.putIfAbsent(item.subject.externalID, item.subject)
                    add(
                        SchoolChange(
                            key + "#" + extra.merge(key, 1, Int::plus), date, SchoolChange.Kind.add, subjectID = lesson.subjectID, start = lesson.start,
                            end = lesson.end, room = lesson.room, building = lesson.building, teacher = lesson.teacher,
                        ),
                    )
                }
            }
            for ((date, note) in daysOff(found, range, report)) add(SchoolChange("dayOff|$date", date, SchoolChange.Kind.cancelDay, note = note))
        }
        report.finish()
        return AISRead(
            subjects.values.sortedWith(AISText.subjectOrder),
            SchoolPart(changes.values.sortedWith(compareBy<SchoolChange> { it.date }.thenByCanonical { it.externalID }), range),
            unknownFields = report.unknownFields, uncertainFields = report.uncertainFields,
        )
    }

    // Helpers

    private val emptyPages = listOf("nevyhovuje žádná rozvrhová akce", "nevyhovuje žiadna rozvrhová akcia", "No class match")

    /** The JSON root, or null for UIS's "no lessons" page (U2; the Slovak wording is not seen yet). */
    private fun body(answer: AISAnswer): JSONValue? = when (val content = answer.content(AISProduct.uis)) {
        is AISAnswer.Content.JSON -> content.value
        is AISAnswer.Content.Page ->
            if (emptyPages.any { content.text.contains(it, ignoreCase = true) }) null else throw AISError.UnexpectedAnswer(listOf("(page)"))
    }

    private class Read(val lesson: SchoolLesson, val subject: SchoolSubject, val term: String?)

    private fun lesson(value: JSONValue, path: String, isDated: Boolean, report: AISReport): Read? {
        val item = AISObject.of(value, path, lessonKeys, report) ?: return null
        fun refused(key: String): Read? { report.add("$path.$key"); return null }
        val code = item.text("courseCode")
        val courseID = item.text("courseId")
        val name = item.text("courseName") ?: code ?: return refused("courseId")
        val id = courseID ?: code ?: name
        val start = item.text("startTime")?.let(AISDates::time) ?: return refused("startTime")
        val end = item.text("endTime")?.let(AISDates::time)?.takeIf { start < it } ?: return refused("endTime")
        var weekday = item.text("dayOfWeek")?.let { day -> day.swiftInt()?.takeIf { it in 1..7 }?.let { Weekday.of(it.toInt()) } ?: return refused("dayOfWeek") }
        var validity: LocalDateRange? = null
        if (isDated) {
            val date = item.text("date")?.let(AISDates::date) ?: return refused("date")
            if (weekday != null && weekday != date.weekday) return refused("dayOfWeek")
            weekday = date.weekday
            validity = LocalDateRange(date)
        }
        if (weekday == null) return refused("dayOfWeek")
        val week = item.text("week")
        val parity = if (week != null) AISWeekParity.of(week) ?: return refused("week") else item.text("note")?.let { AISWeekParity.of(it, needsWeekWord = true) }
        // U1 shows `periodicity` without saying what it means: 0 or 1 is read as plain, 2 only with odd/even words.
        val periodicity = item.number("periodicity")
        if (periodicity != null && periodicity != 0.0 && periodicity != 1.0 && !(periodicity == 2.0 && parity != null)) return refused("periodicity")
        val room = structuredRoom(item, report) ?: item.text("room")
        // U2: the campus is shown only when it is not the default one.
        val building = if (item.flag("isDefaultCampus") == false) item.text("campus") else null
        val lesson = SchoolLesson(
            "", id, weekday, if (isDated) null else parity?.cycleWeeks, start = start, end = end, validity = validity, room = room, building = building,
            teacher = teachers(item, report), lessonType = type(item),
        )
        return Read(lesson, SchoolSubject(id, name, code.takeIf { it != name }), item.text("periodId"))
    }

    private val roomKeys = setOf("name", "id")
    private val teacherKeys = setOf("fullName", "shortName", "id")

    private fun structuredRoom(item: AISObject, report: AISReport): String? {
        val value = item.members["roomStructured"]
        return if (value == null || value == JSONValue.Null) null else AISObject.of(value, item.path + ".roomStructured", roomKeys, report)?.text("name")
    }

    private fun teachers(item: AISObject, report: AISReport): String? = AISText.join(
        item.list("teachers").orEmpty().mapNotNull { AISObject.of(it, item.path + ".teachers[]", teacherKeys, report)?.text("fullName", "shortName") },
    )

    private val languages = listOf("sk", "cs")

    /** `typeName` as a word ("Prednáška", "Cvičenie", "Laboratórne cvičenie"), else U2's flags: consultation none, seminar, lecture. */
    private fun type(item: AISObject): LessonType? {
        item.text("typeName")?.let { name ->
            (listOf(name) + name.parts(' ')).firstNotNullOfOrNull { ImportVocabulary.lessonType(it, bracketed = false, languages) }?.let { return it }
        }
        if (item.flag("isConsultation") == true) return null
        return item.flag("isSeminar")?.let { if (it) LessonType.seminar else LessonType.lecture }
    }

    internal const val maxDaysOff = 1000
    private val dayOffKeys = setOf("date", "from", "to", "dateFrom", "dateTo", "name", "note")

    /**
     * `daysOff[]`: a date as text, or `{date}` / `{from,to}` / `{dateFrom,dateTo}` with an optional `name`/`note`. Never seen filled (U2), so any
     * other form is refused. Each entry is clamped to [range] before it is spread over days; each day once (the first note wins). More than
     * [maxDaysOff] entries is refused: no real term has that many, and a hostile answer must stay cheap.
     */
    private fun daysOff(root: AISObject, range: LocalDateRange, report: AISReport): List<Pair<LocalDate, String?>> {
        val days = HashMap<LocalDate, String?>()
        val entries = root.list("daysOff").orEmpty()
        if (entries.size > maxDaysOff) {
            report.add("(root).daysOff")
            return emptyList()
        }
        for (value in entries) {
            if (value is JSONValue.Text) {
                val date = AISDates.date(AISText.clean(value.value))
                if (date == null) report.add("daysOff[]") else if (date in range && date !in days) days[date] = null
                continue
            }
            val item = AISObject.of(value, "daysOff[]", dayOffKeys, report) ?: continue
            val note = item.text("name", "note")
            val start = item.text("date", "from", "dateFrom")?.let(AISDates::date)
            val end = if (item.has("date")) start else item.text("to", "dateTo")?.let(AISDates::date)
            if (start == null || end == null || start > end) {
                report.add("daysOff[].date")
                continue
            }
            for (day in LocalDateRange(maxOf(start, range.start), minOf(end, range.end)).days) if (day !in days) days[day] = note
        }
        return days.toList().sortedBy { it.first }
    }

    private fun slotKey(l: SchoolLesson) = "${l.subjectID}|${l.start?.isoString.orEmpty()}|${l.end?.isoString.orEmpty()}"

    private fun order(l: SchoolLesson) = listOf(
        l.validity?.start?.isoString.orEmpty(), l.start?.isoString.orEmpty(), l.subjectID, l.end?.isoString.orEmpty(), l.room.orEmpty(),
        l.building.orEmpty(), l.teacher.orEmpty(),
    ).joinToString("|")
}

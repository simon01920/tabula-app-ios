package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.delay
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.core.support.jsonObject
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Answers like a school on EduPage, without a network: for the screenshot routes and seed runs of debug builds (release builds do not contain it) and for
 * tests. Every answer is made up here in EduPage's shapes (SCHOOL_SYNC §3, §4): no real school, person or address. [mode]: the case a screen shows.
 */
class EduPageFixtureWire(private val mode: Mode = Mode.published, private val delay: Duration = 150.milliseconds) : EduPageWire {
    enum class Mode {
        published,
        /** The dated view says nothing: the week question. */
        noDatedWeeks,
        privateSchool, nothingPublished, notFound, offline, wrongPassword, captcha, secondFactor, twoAccounts,
        /** The school has its own website ([ownSite]); EduPage's home page redirects there, the timetable is on demo-school.edupage.org as usual. */
        ownSite,
        /** A website ([groupSite]) that links two EduPage schools which both redirect to it: the user chooses. */
        ownSiteTwo,
        /** A website without any EduPage link. */
        ownSiteNone,
    }

    override suspend fun send(request: EduPageWireRequest, maxBytes: Int): EduPageAnswer {
        if (delay > Duration.ZERO) delay(delay)   // a visible spinner, as on a real connection
        if (mode == Mode.offline) throw IOException("offline")
        val address = request.url.removePrefix("https://")
        val host = address.substringBefore('/')
        val path = "/" + address.substringAfter('/', "")
        if (!host.endsWith(".edupage.org")) return page(   // a school's own website: its home page, with or without links to EduPage
            when (mode) {
                Mode.ownSiteTwo -> """<a href="https://demo-school.edupage.org/timetable/">A</a> <a href="//demo-college.edupage.org">B</a> """ +
                    """<img src="https://cloud-1.edupage.org/x.png"> <a href="https://www.edupage.org">EduPage</a>"""
                Mode.ownSiteNone -> "<p>Welcome</p>"
                else -> """<a href="https://demo-school.edupage.org/">EduPage</a>"""
            },
        )
        val name = host.removeSuffix(".edupage.org")
        return when {
            // EduPage's home page: a school with its own website redirects there; nothing of ours depends on it.
            path == "/" -> when {
                mode == Mode.ownSite && name == school -> EduPageAnswer(302, "https://$ownSite/")
                mode == Mode.ownSiteTwo && name in setOf(school, "demo-college") -> EduPageAnswer(302, "https://$groupSite/")
                else -> EduPageAnswer(404)
            }
            path == "/timetable/" -> if (mode == Mode.notFound) EduPageAnswer(404)   // EduPage has wildcard DNS: an unknown name answers 404
            else if ("Cookie" in request.headers) page("<html></html>")   // a session stays as it is
            else EduPageAnswer(200, cookies = mapOf(EduPageClient.sessionCookie to EduPageSecret("fixture")), body = "<html></html>".toByteArray())
            "getTTViewerData" in path -> r(
                when (mode) {
                    Mode.privateSchool -> arrayOf("current" to mapOf("allow" to false), "regular" to mapOf("timetables" to emptyList<Any>()), "asklogin" to true)
                    Mode.nothingPublished -> arrayOf("regular" to mapOf("timetables" to emptyList<Any>()))
                    else -> arrayOf(
                        "current" to mapOf("allow" to true),
                        "regular" to mapOf(
                            "default_num" to "1",
                            "timetables" to listOf(mapOf("tt_num" to "1", "year" to 2026, "text" to "2026/2027", "datefrom" to "2026-09-01", "hidden" to false)),
                        ),
                    )
                },
            )
            "regularttGetData" in path -> r(arrayOf("dbiAccessorRes" to mapOf("tables" to tables)))
            "curentttGetData" in path -> r(arrayOf("ttitems" to if (mode == Mode.noDatedWeeks) emptyList() else dated(request.body!!)))
            path == "/login/mauth" -> when (mode) {
                Mode.wrongPassword -> ok("users" to emptyList<Any>())
                Mode.captcha -> ok("captcha" to true)
                Mode.twoAccounts -> ok("users" to listOf(user("Student1", school), user("Student2", "demo-college")))
                else -> ok("users" to listOf(user("Student1", school, needsSecondFactor = mode == Mode.secondFactor)))
            }
            "akcia=getToken" in path -> ok("token" to "fixture")
            "akcia=login" in path -> ok("status" to "OK", "need2fa" to if (mode == Mode.secondFactor) "1" else "0")
            path == "/login/twofactor" -> page("""<script>var props = {"deviceNames":["Pixel"],"email":"a***@example.org"};</script>""")
            "checkIfConfirmed" in path -> ok("status" to "wait")
            "sendEmail" in path -> ok("status" to "OK")
            // The first half-year has the grade, the second none yet.
            path.startsWith("/znamky/") -> page(
                if (!path.endsWith("P1")) """znamkyStudentViewer({"vsetkyZnamky":[]})"""
                else """znamkyStudentViewer({"predmety":{"s1":{"p_meno":"Mathematics"}},"vsetkyUdalosti":{"edupage":{"e1":{"p_typ_udalosti":"1",""" +
                    """"p_meno":"Test","p_vaha":"20"}}},"vsetkyZnamky":[{"znamkaid":"g1","data":"1","datum":"2026-12-02","predmetid":"s1","udalostid":"e1"}]})""",
            )
            path.startsWith("/exam/") -> page(
                """homeworklist({"homeworks":[{"homeworkid":"h1","typ":"hw","name":"Exercise 4","predmet_meno":"Mathematics","dateto":"2027-01-08"},""" +
                    """{"homeworkid":"t1","typ":"test","name":"Chapter 3","predmet_meno":"Physics","dateto":"2027-01-12"}]})""",
            )
            else -> EduPageAnswer(404)
        }
    }

    private fun page(html: String) = EduPageAnswer(200, body = html.toByteArray())
    private fun ok(vararg members: Pair<String, Any>) = EduPageAnswer(200, body = TabulaJSON.encode(jsonObject(*members)))
    private fun r(members: Array<Pair<String, Any>>) = ok("r" to jsonObject(*members))
    private fun user(id: String, school: String, needsSecondFactor: Boolean = false) = mapOf(
        "userid" to id, "edupage" to school, "esid" to "fixture-$id", "typ" to "Student", "firstname" to "Alex", "lastname" to "Example",
        "need2fa" to if (needsSecondFactor) "1" else "0",
    )

    private class Card(val id: String, val subject: Int, val groups: List<String>, val day: Int, val period: Int, val weeks: String)

    /** Class "1.A" has two divisions (Group 1/2, English/German) and one lesson that alternates between week A and B. */
    private val cards: List<Card> = (0..4).flatMap { day ->
        (1..if (day == 4) 4 else 6).flatMap { period ->
            val slot = "$day$period"
            when {
                period == 5 && day < 2 -> listOf(Card("${slot}a", 1, listOf("g3"), day, period, ""), Card("${slot}b", 1, listOf("g4"), day, period, ""))
                period == 6 && day == 2 -> listOf(Card("${slot}a", 6, listOf("g1"), day, period, ""), Card("${slot}b", 6, listOf("g2"), day, period, ""))
                period == 6 && day == 3 -> listOf(Card("${slot}a", 2, emptyList(), day, period, "10"), Card("${slot}b", 3, emptyList(), day, period, "01"))
                else -> listOf(Card(slot, (day * 6 + period) % subjects.size, emptyList(), day, period, ""))
            }
        }
    }

    private val tables: List<Any>
        get() {
            fun table(id: String, rows: List<Map<String, Any>>) = mapOf("id" to id, "data_rows" to rows)
            fun group(id: String, name: String, isWhole: Boolean = false) = mapOf("id" to id, "name" to name, "classid" to "c1", "entireclass" to isWhole)
            val times = listOf("08:00" to "08:45", "08:55" to "09:40", "09:55" to "10:40", "10:50" to "11:35", "11:45" to "12:30", "12:40" to "13:25")
            return listOf(
                table("periods", times.mapIndexed { i, (start, end) -> mapOf("period" to "${i + 1}", "name" to "${i + 1}", "starttime" to start, "endtime" to end) }),
                table("days", Weekday.workweek.sorted().mapIndexed { i, day -> mapOf("id" to "$i", "name" to day.name) }),
                table("weeks", listOf(mapOf("id" to "0", "name" to "Week A", "short" to "A"), mapOf("id" to "1", "name" to "Week B", "short" to "B"))),
                table("classes", listOf("1.A", "1.B", "2.A", "2.B", "3.A", "4.A").mapIndexed { i, name -> mapOf("id" to "c${i + 1}", "name" to name) }),
                table("subjects", subjects.mapIndexed { i, name -> mapOf("id" to "s$i", "name" to name) }),
                table("teachers", listOf("AB", "CD", "EF", "GH").mapIndexed { i, name -> mapOf("id" to "t$i", "short" to name) }),
                table("classrooms", (1..6).map { mapOf("id" to "r$it", "name" to "Room $it") }),
                table("groups", listOf(group("g0", "Whole class", isWhole = true)) + groupNames.map { (id, name) -> group(id, name) }),
                table(
                    "divisions",
                    listOf("d0" to listOf("g0"), "d1" to listOf("g1", "g2"), "d2" to listOf("g3", "g4")).map { (id, groups) -> mapOf("id" to id, "classid" to "c1", "groupids" to groups) },
                ),
                table("lessons", cards.map {
                    mapOf(
                        "id" to "L${it.id}", "subjectid" to "s${it.subject}", "classids" to listOf("c1"), "groupids" to it.groups.ifEmpty { listOf("g0") },
                        "teacherids" to listOf("t${it.subject % 4}"),
                    )
                }),
                table("cards", cards.map { card ->
                    mapOf(
                        "id" to "k${card.id}", "lessonid" to "L${card.id}", "period" to "${card.period}", "classroomids" to listOf("r${card.period}"),
                        "weeks" to card.weeks, "days" to (0..4).joinToString("") { if (it == card.day) "1" else "0" },
                    )
                }),
            )
        }

    /** The dated week the request asks for: every lesson of 1.A, week A in even weeks from 4 January 2027, and one room change on Tuesdays. */
    private fun dated(body: ByteArray): List<Map<String, Any>> {
        val query = (TabulaJSON.parse(body)["__args"] as JSONValue.Array).items[1]
        fun day(key: String) = LocalDate.parse(query[key]!!.stringValue!!)!!
        val anchor = LocalDate.parse("2027-01-04")!!
        return generateSequence(day("datefrom")) { it.adding(days = 1) }.takeWhile { it <= day("dateto") }.toList().flatMap { date ->
            val day = date.weekday.rawValue - 1
            val week = Math.floorMod(Math.floorDiv(anchor.days(to = date), 7), 2)
            cards.filter { it.day == day && (it.weeks.isEmpty() || it.weeks[week] == '1') }.map { card ->
                val isChanged = day == 1 && card.period == 2
                mapOf(
                    "type" to "card", "date" to date.isoString, "uniperiod" to "${card.period}", "subjectid" to "s${card.subject}", "classids" to listOf("c1"),
                    "groupnames" to card.groups.map(groupNames::getValue), "classroomids" to listOf(if (isChanged) "r6" else "r${card.period}"),
                    "teacherids" to listOf("t${card.subject % 4}"), "changed" to isChanged,
                )
            }
        }
    }

    companion object {
        const val school = "demo-school"
        /** The made-up websites. [unconfirmedSite] (any mode): its page links the school, whose EduPage home page does not redirect back. */
        const val ownSite = "www.demo-school.example"
        const val groupSite = "www.demo-group.example"
        const val plainSite = "www.demo-none.example"
        const val unconfirmedSite = "www.demo-site.example"
        private val subjects = listOf("Mathematics", "English", "Physics", "Biology", "History", "Physical Education", "Chemistry", "Geography", "Art")
        private val groupNames = linkedMapOf("g1" to "Group 1", "g2" to "Group 2", "g3" to "English", "g4" to "German")
    }
}

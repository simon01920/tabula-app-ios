package sk.simondev.tabula.logic.schoolsync

import java.io.IOException
import java.net.URLDecoder
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.mais.MAISUniversity

/**
 * A made-up MAIS university without a network: for the screenshot routes and seed runs of debug builds (release builds do not contain it) and for tests.
 * Every answer is built here in the shapes of SCHOOL_SYNC_MAIS §1 and §2 (the portal's pickers, the iCal export, the signed-in pages). No real university,
 * person or address (the repository is public): the host ends in `.example`, the student is invented.
 */
class MAISFixtureWire(private val today: LocalDate, private val mode: Mode = Mode.normal, private val delay: Duration = 120.milliseconds) : EduPageWire {
    enum class Mode {
        normal,
        /** Every student page answers with the sign-in page. */
        sessionEnded,
        offline,
        /** The portal answers the timetable address with 404. */
        noTimetable,
        /** The signed-in home page shows no name (a changed page). */
        noName,
    }

    override suspend fun send(request: EduPageWireRequest, maxBytes: Int): EduPageAnswer {
        if (delay > Duration.ZERO) delay(delay)
        if (mode == Mode.offline) throw IOException("offline")
        val path = "/" + request.url.removePrefix(host).substringBefore('?')
        val query = request.url.substringAfter('?', "").ifEmpty { null }
        val form = String(request.body ?: ByteArray(0)).split('&').filter { it.isNotEmpty() }
            .map { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }.groupBy({ it.first }, { it.second })
        fun ok(text: String, cookies: Map<String, EduPageSecret> = emptyMap()) = EduPageAnswer(200, cookies = cookies, body = text.toByteArray())
        if (path.startsWith("/maisportal/")) {
            if (mode == Mode.noTimetable) return EduPageAnswer(404)
            return when (request.method + " " + path) {
                "GET /maisportal/rozvrhy.mais" -> ok(portalPage(emptyMap()), mapOf(MAISClient.sessionCookie to EduPageSecret("fixture-portal")))
                "POST /maisportal/rozvrhy.mais" -> if (form["akcia"] == listOf("vytlac_kalendar")) EduPageAnswer(302, "report.htm") else ok(portalPage(form))
                "GET /maisportal/report.htm" -> ok(timetableCalendar())
                else -> EduPageAnswer(404)
            }
        }
        if (!path.startsWith("/student/") || "JSESSIONID=$session" !in request.headers["Cookie"].orEmpty() || mode == Mode.sessionEnded) return EduPageAnswer(302, "/student/login.mais")
        val page = request.method + " " + path.removePrefix("/student/")
        return when {
            page == "GET home.mais" -> ok(if (mode == Mode.noName) "<html><body><h1>Vitajte v MAIS</h1></body></html>" else layout("<h1>Vitajte v MAIS</h1>"))
            page == "GET mojeStudium.mais" && query == "smi=101" -> EduPageAnswer(302, "/student/mojePredmetyStudia.mais")
            query == null && page == "GET mojePredmetyStudia.mais" -> ok(winter)
            query == null && page == "POST mojePredmetyStudia.mais" && form["oarksId"] == listOf("5002") -> ok(grades("5002", emptyList()))
            query == null && page == "POST hodnoteniePredmetuStudia.mais" -> ok(detail(form["id"]?.first().orEmpty()))
            page == "GET termin/mojeTerminy.mais" && query == "smi=202" -> ok(examsPage)
            query == null && page == "POST tlacKalendar.mais" -> ok(examCalendar())
            else -> EduPageAnswer(404)
        }
    }

    // Portal

    private fun select(field: String, options: List<Pair<String, String>>, selected: String?, isMultiple: Boolean = false): String {
        val list = options.joinToString("") { (value, label) -> "<option value=\"$value\"${if (value == selected) " selected" else ""}>$label</option>" }
        return "<tr><td><select id=\"$field\" name=\"$field\"${if (isMultiple) " multiple=\"multiple\"" else ""}>${if (isMultiple) "" else "<option value=\"\">&nbsp;</option>"}$list</select></td></tr>"
    }

    /** The timetable page for the values the form posted: each picker's options appear once the one before it has a value. */
    private fun portalPage(form: Map<String, List<String>>): String {
        fun value(field: String) = form[field]?.first()?.ifEmpty { null }
        fun offered(before: String?, vararg options: Pair<String, String>) = if (before == null) emptyList() else options.asList()
        val faculty = value("zvolenaFakultaId")
        val term = value("zvoleneObdobieId") ?: if (faculty == null) null else "105"
        val programme = if (faculty == null) null else value("zvolenyStudijnyProgramStudiaId")
        val year = if (programme == null) null else value("zvolenyRokStudiaPoradie")
        return """
            <html><head><title>MAIS</title></head><body><h1>Rozvrhy</h1>
            <form id="mainForm" name="mainForm" action="rozvrhy.mais" method="post"><input id="akcia" name="akcia" type="hidden" value=""/>
            <table><tr><td><input name="searchRadio" type="radio" value="S" checked="checked"/><input name="typRadio" type="radio" value="typ_tyzdenny" checked="checked"/></td></tr>
            ${select("zvolenaFakultaId", listOf("1" to "Fakulta prírodných vied (FPV)", "2" to "Filozofická fakulta (FF)"), faculty)}
            ${select("zvoleneObdobieId", offered(faculty, "105" to "ZS 2026/2027", "106" to "LS 2026/2027"), term)}
            ${select("zvolenyStudijnyProgramStudiaId", offered(faculty, "777" to "Aplikovaná informatika (Bc.)", "778" to "Matematika (Bc.)"), programme)}
            ${select("zvolenyRokStudiaPoradie", offered(programme, "PRVY" to "Prvý", "DRUHY" to "Druhý"), year)}
            ${select("zvoleneSkupinyRozvrhovychJednotiekIds", offered(year, "9001" to "1AI1 (1AI1)", "9002" to "1AI2 (1AI2)"), null, isMultiple = true)}
            </table></form></body></html>
            """
    }

    private fun stamp(date: LocalDate, time: String) = date.isoString.replace("-", "") + "T" + time

    private class Lesson(val title: String, val day: Int, val start: String, val end: String, val note: String, val place: String)

    /** Weekly lessons from three weeks ago to ten weeks ahead; the exercise in two groups ("1. skupina", "2. skupina"). */
    private fun timetableCalendar(): String {
        val monday = today.adding(days = 1 - today.weekday.rawValue - 21)
        val until = monday.adding(days = 13 * 7)
        val days = listOf("MO", "TU", "WE", "TH", "FR")
        val events = listOf(
            Lesson("Programovanie 1 (KI/PRG1/24) - Prednáška", 0, "080000", "093000", "Mgr. Peter Príklad", "Hlavná 1\\, Aula (A1)"),
            Lesson("Programovanie 1 (KI/PRG1/24) - Cvičenie", 1, "100000", "113000", "1. skupina", "Hlavná 1\\, Učebňa (B12)"),
            Lesson("Programovanie 1 (KI/PRG1/24) - Cvičenie", 1, "120000", "133000", "2. skupina", "Hlavná 1\\, Učebňa (B12)"),
            Lesson("Algebra 1 (KM/ALG1/24) - Prednáška", 2, "090000", "103000", "doc. Eva Vzorná", "Hlavná 1\\, Aula (A1)"),
            Lesson("Algebra 1 (KM/ALG1/24) - Seminár", 3, "130000", "143000", "", "Hlavná 1\\, Seminárna (C3)"),
            Lesson("Dejiny vedy (KF/DEJ/24) - Seminár", 4, "100000", "113000", "", "Nová 5\\, Miestnosť (N105)"),
        ).mapIndexed { index, lesson ->
            val day = monday.adding(days = lesson.day)
            "BEGIN:VEVENT\r\nUID:demo-$index\r\nSUMMARY:${lesson.title}\r\nDESCRIPTION:${lesson.note}\r\nCATEGORIES:Rozvrh\r\nLOCATION:${lesson.place}\r\n" +
                "DTSTART:${stamp(day, lesson.start)}\r\nDTEND:${stamp(day, lesson.end)}\r\n" +
                "RRULE:FREQ=WEEKLY;WKST=MO;UNTIL=${stamp(until.adding(days = lesson.day), lesson.end)};BYDAY=${days[lesson.day]}\r\nEND:VEVENT\r\n"
        }
        return "BEGIN:VCALENDAR\r\nPRODID://Demo//sk\r\nVERSION:2.0\r\nX-WR-TIMEZONE:Europe/Bratislava\r\n" + events.joinToString("") + "END:VCALENDAR\r\n"
    }

    // Signed in

    private fun layout(body: String) = """
        <html><head><title>MAIS</title></head><body>
        <div id="top"><span id="loggedIn">Prihlásený: <strong>Bc. $owner</strong> (Študent)</span></div>
        <ul id="menu"><li><a href="/student/mojeStudium.mais?smi=101">Moje štúdium</a></li>
        <li><a href="/student/termin/mojeTerminy.mais?smi=202">Moje termíny</a></li></ul>
        <div id="content">$body</div></body></html>
        """

    private fun row(subject: String, credits: String, grade: String, id: Int, icon: String = "zap") = """
        <tr><td><table><tr><td><img src="/student/img/icon-pr_stud_$icon.gif"></td><td>$subject</td></tr></table></td>
        <td>P</td><td></td><td>A</td><td>$credits</td><td>skúška</td><td></td><td></td><td>$grade</td>
        <td><input type="button" value="Hodnotenie" onclick="ukazHodnotenie($id); return false;"></td></tr>
        """

    private fun grades(term: String, rows: List<String>): String {
        val options = listOf("5001" to "ZS", "5002" to "LS").joinToString("") { (id, label) -> "<option value=\"$id\"${if (id == term) " selected" else ""}>$label</option>" }
        return layout(
            """
            <h2>Obdobie: 1. rok 2026/2027 ${if (term == "5001") "ZS" else "LS"}</h2>
            <form id="obdobieForm" name="obdobieForm" action="/student/mojePredmetyStudia.mais" method="post"><select id="volbaObdobia" name="oarksId">$options</select></form>
            <table class="basic_grid"><tr><th>Predmet</th><th>Typ</th><th>Profilový predmet</th><th>Záv.</th><th>Kr.</th><th>Ukončenie</th>
            <th>PH</th><th>ZH</th><th>CH</th><th></th></tr>${rows.joinToString("")}</table>
            """,
        )
    }

    private val winter = grades(
        "5001",
        listOf(
            row("(KI) Programovanie 1 (KI/PRG1/24)", "6", "A (1.0)", 801, icon = "abs"), row("(KM) Algebra 1 (KM/ALG1/24)", "5", "B (1.5)", 802, icon = "abs"),
            row("(KF) Dejiny vedy (KF/DEJ/24)", "3", "", 803), row("(KT) Telesná výchova 1 (KT/TV1/24)", "1", "", 804, icon = "abs"),
        ),
    )

    private fun printed(date: LocalDate) = "${date.day.toString().padStart(2, '0')}. ${date.month.toString().padStart(2, '0')}. ${date.year}"

    private fun detail(id: String): String {
        val partials = if (id == "801") "<tr><td>1</td><td>Priebežný test</td><td>A</td><td>${printed(today.adding(days = -40))}</td><td></td><td></td></tr>" else ""
        return layout(
            """
            <h3>Priebežné hodnotenie</h3>
            <table class="basic_grid"><tr><th>P.č.</th><th>Názov</th><th>Hodn.</th><th>Dátum</th><th>Udelil</th><th>Poznámka</th></tr>$partials</table>
            <h3>Záverečné hodnotenie</h3>
            <table class="basic_grid"><tr><th>P.č.</th><th>Názov</th><th>Hodn.</th><th>Typ termínu</th><th>Dátum</th><th>Udelil</th><th>Poznámka</th></tr>
            <tr><td>1</td><td>Skúška</td><td>${if (id == "801") "A" else "B"}</td><td>Riadny</td><td>${printed(today.adding(days = -5))}</td><td></td><td></td></tr></table>
            """,
        )
    }

    private val examsPage = layout(
        """
        <table class="basic_grid"><tr><th colspan="2">Typ termínu</th><th>Dátum a čas</th><th>Miestnosť</th><th>Por. prihl.</th><th>Hodnotenie</th><th>Pozn.</th></tr></table>
        <form id="tlacForm" action="/student/tlacKalendar.mais" method="post"><input type="button" value="Export do iCal"></form>
        """,
    )

    private fun examCalendar(): String {
        fun event(uid: Int, summary: String, day: Int, time: String, category: String) =
            "BEGIN:VEVENT\r\nDTSTAMP:20270101T090000Z\r\nDTSTART:${stamp(today.adding(days = day), time)}\r\nDURATION:PT90M\r\nSUMMARY:$summary\r\n" +
                "UID:$uid\r\nCATEGORIES:$category\r\nLOCATION:Hlavná 1\\, Aula (A1)\r\nEND:VEVENT\r\n"
        return "BEGIN:VCALENDAR\r\nPRODID://Demo//MAIS//SK\r\nVERSION:2.0\r\nX-WR-TIMEZONE:Europe/Bratislava\r\n" +
            event(1, "Dejiny vedy (KF/DEJ/24)", 10, "083000", "Termín hodnotenia") + event(2, "Algebra 2 (KM/ALG2/24)", 17, "100000", "Písomka") + "END:VCALENDAR\r\n"
    }

    companion object {
        private const val host = "https://mais.demo-univerzita.example/"
        /** Timetable without sign-in and grades with sign-in. */
        val university = MAISUniversity("demo", "Univerzita Vzorová v Demove", host + "maisportal/", hasPublicTimetable = true, host + "student/")
        /** Grades with sign-in only (a university without a public timetable). */
        val signInOnly = MAISUniversity("demo-b", "Vysoká škola Príkladová", null, hasPublicTimetable = false, host + "student/")
        const val owner = "Alex Vzorový"
        const val session = "fixture-session"
        /** The cookie the made-up sign-in page leaves. */
        val cookie = MAISSignInPolicy.Cookie(MAISClient.sessionCookie, session, "mais.demo-univerzita.example", "/student", isSecure = true)
    }
}

package sk.simondev.tabula.core.mais

import java.time.Duration
import org.junit.jupiter.api.Assertions.assertTimeout
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.Executable
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.model.ExamKind
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.Data

/** SCHOOL_SYNC_MAIS §2: the signed-in refresh on pages shaped like the ones seen on 2027-01-01. Every name, code, ID and number here is invented. */
class MAISStudentTests {
    private val university = MAISUniversity.all.first { it.id == "truni" }
    private val base = "https://student.truni.sk/student/"
    internal val owner = "Jana Vzorová"
    internal val today = date("2027-01-10")

    // Pages

    private fun layout(body: String, name: String = "Bc. Jana Vzorová") = """
        <!DOCTYPE html><html><head><title>MAIS - Vzorová</title></head><body>
        <div id="top"><span id="loggedIn">Prihlásený: <strong>$name</strong> (Študent)</span> <span id="obdobie_aktual">2026/2027 ZS</span></div>
        <ul id="menu"><li><a href="/student/mojeStudium.mais?smi=101">Moje štúdium</a></li>
        <li><a href="/student/termin/mojeTerminy.mais?smi=202&amp;x=1">Moje termíny</a></li>
        <li><a href="/student/termin/prihlasenie.mais?smi=203">Prihlásenie na termíny</a></li>
        <li><a href="/student/logout.mais">Odhlásiť</a></li></ul>
        <div id="content">$body</div><a href="?site_preference=mobile">Mobilná verzia</a></body></html>
        """

    private val home = layout("<h1>Vitajte v MAIS</h1>")

    internal fun row(subject: String, credits: String, ch: String, id: Int?, icon: String = "zap"): String {
        val button = if (id == null) "" else """<input type="button" class="button" value="Hodnotenie" onclick="ukazHodnotenie($id); return false;">"""
        return """
            <tr><td><table><tr><td><img src="/student/img/icon-pr_stud_$icon.gif" title="x"></td><td>$subject</td></tr></table></td>
            <td>P</td><td></td><td>A</td><td>$credits</td><td>skúška</td><td></td><td title="Neprospel"></td><td title="Neprospel">$ch</td>
            <td>$button</td></tr>
            """
    }

    private val twoTerms = listOf("5001" to "ZS", "5002" to "LS")

    internal fun grades(term: String, rows: List<String>, options: List<Pair<String, String>> = twoTerms): String {
        val list = options.joinToString("") { (value, label) -> "<option value=\"$value\"${if (value == term) " selected=\"selected\"" else ""}>$label</option>" }
        return layout(
            """
            <h2>Obdobie: 1. rok 2026/2027 ${if (term == "5001") "ZS" else "LS"}</h2>
            <p>Vážený študijný priemer: 1,50 · Kredity (zapísané / získané): 30 / 12</p>
            <form id="obdobieForm" name="obdobieForm" action="/student/mojePredmetyStudia.mais;jsessionid=CANARY-session-1" method="post">
            <select id="volbaObdobia" name="oarksId" onchange="this.form.submit()">
            $list
            </select></form>
            <table class="basic_grid"><thead><tr><th>Predmet</th><th>Typ</th><th>Profilový predmet</th><th title="Záväznosť">Záv.</th>
            <th title="Kredity">Kr.</th><th>Ukončenie</th><th title="Priebežné">PH</th><th title="Záverečné">ZH</th><th title="Celkové hodnotenie">CH</th><th></th></tr></thead>
            <tr><td colspan="10">Povinné predmety</td></tr>
            ${rows.joinToString("\n")}
            </table>
            """,
        )
    }

    internal val winter = grades(
        "5001",
        listOf(
            row("(KX) Algebra 1 (KX/ALG1/21)", "6", "B (1.5)", 9001, icon = "abs"), row("(KX) Fyzika 1 (KX/FYZ1/21)", "5", "FX (4)", 9002),
            row("(KY) Dejiny vedy (KY/DEJ/22)", "3", "", 9003), row("(KZ) Telesná výchova 1 (KZ/TV1/21)", "1", "", 9004, icon = "abs"),
            row("(KZ) Seminár (KZ/SEM/21)", "2", "Z", 9005, icon = "abs"),
        ),
    )
    private val summer = grades("5002", listOf(row("(KX) Algebra 2 (KX/ALG2/21)", "6", "A (1.0)", 9101, icon = "abs")))

    private fun detail(finals: List<String>, partials: List<String> = emptyList()) = layout(
        """
        <table class="basic_grid info"><tr><td>Predmet</td><td>Algebra 1</td></tr></table>
        <h3>Priebežné hodnotenie</h3>
        <table class="basic_grid"><tr><th>P.č.</th><th>Názov</th><th>Hodn.</th><th>Dátum</th><th>Udelil</th><th>Poznámka</th></tr>${partials.joinToString("")}</table>
        <h3>Záverečné hodnotenie</h3>
        <table class="basic_grid"><tr><th>P.č.</th><th>Názov</th><th>Hodn.</th><th>Typ termínu</th><th>Dátum</th><th>Udelil</th><th>Poznámka</th></tr>${finals.joinToString("")}</table>
        <h3>Maximálne možné hodnotenie</h3><table class="legend_grid"><tr><td>A</td><td>1</td></tr></table>
        """,
    )

    private val details = mapOf(
        "9001" to detail(
            partials = listOf(
                "<tr><td>1</td><td>Priebežný test</td><td>A</td><td>12. 11. 2026</td><td>Učiteľ Prvý</td><td></td></tr>",
                "<tr><td>2</td><td>Projekt</td><td>18 b</td><td>03. 12. 2026</td><td>Učiteľ Prvý</td><td></td></tr>",
            ),
            finals = listOf(
                "<tr><td>1</td><td>Skúška</td><td>FX</td><td>Riadny</td><td>15. 12. 2026</td><td>Učiteľ Prvý</td><td></td></tr>",
                "<tr><td>2</td><td>Skúška</td><td>B</td><td>1. opravný</td><td>08. 01. 2027</td><td>Učiteľ Prvý</td><td></td></tr>",
            ),
        ),
        "9002" to detail(listOf("<tr><td>1</td><td>Skúška</td><td>FX</td><td>Riadny</td><td>00. 00. 0000</td><td></td><td></td></tr>")),
        "9101" to "<div>A</div>",
    )

    private val examsPage = layout(
        """
        <form action="/student/termin/mojeTerminy.mais"><input type="radio" name="filter" value="AKTUALNE" checked> <input type="radio" name="filter" value="VSETKY"></form>
        <table class="basic_grid"><tr><th colspan="2">Typ termínu</th><th>Dátum a čas</th><th>Miestnosť</th><th>Por. prihl.</th><th>Hodnotenie</th><th>Pozn.</th></tr>
        <tr><td colspan="10">Algebra 1</td></tr><tr><td><img src="icon-pr_stud_term_prihl_stud.gif"></td><td>Skúška</td><td>20.01.2027 08:30</td><td>A-101</td><td>3</td><td></td><td>
        <input type="button" value="Odhlásiť" onclick="odhlas(777001)"></td></tr></table>
        <form id="tlacForm" action="/student/tlacKalendar.mais" method="post"><input type="button" value="Export do iCal"></form>
        """,
    )

    private fun calendar(events: List<String>) =
        "BEGIN:VCALENDAR\r\nPRODID://ITernal s.r.o.//MAIS//SK\r\nVERSION:2.0\r\nX-WR-TIMEZONE:Europe/Bratislava\r\n" + events.joinToString("") + "END:VCALENDAR\r\n"

    private fun event(uid: Int, summary: String, start: String, category: String, location: String = "Hlavná 1, Budova A (A-101)") =
        "BEGIN:VEVENT\r\nDTSTAMP:20270101T090000Z\r\nDTSTART:$start\r\nDURATION:PT90M\r\nSUMMARY:$summary\r\nUID:$uid\r\nCATEGORIES:$category\r\nLOCATION:$location\r\nEND:VEVENT\r\n"

    private val exams = calendar(
        listOf(
            event(778001, "Algebra 1 (KX/ALG1/21)", "20270120T083000", "Termín hodnotenia"), event(778002, "Fyzika 1 (KX/FYZ1/21)", "20270127T100000", "Písomka"),
        ),
    )

    private val homeKey = "GET home.mais?site_preference=normal&lang=sk"
    internal val gradesKey = "GET mojePredmetyStudia.mais"
    private val detailKey = "POST hodnoteniePredmetuStudia.mais id="
    private val calendarKey = "POST tlacKalendar.mais "

    private fun answer(status: Int, url: String, body: String = "", location: String? = null) = MAISResponse(status, url, location, Data(body.toByteArray()))
    internal fun ok(path: String, body: String) = answer(200, base + path, body)

    /** A server that answers like MAIS, and the requests it got ("GET path?query" / "POST path a=1"). */
    internal inner class Server(vararg changes: Pair<String, MAISResponse>) {
        val pages = mapOf(
            homeKey to ok("home.mais", home), "GET mojeStudium.mais?smi=101" to answer(302, base + "mojeStudium.mais?smi=101", location = "/student/mojePredmetyStudia.mais"),
            gradesKey to ok("mojePredmetyStudia.mais", winter), "POST mojePredmetyStudia.mais oarksId=5002" to ok("mojePredmetyStudia.mais", summer),
            "GET termin/mojeTerminy.mais?smi=202" to ok("termin/mojeTerminy.mais", examsPage), calendarKey to ok("tlacKalendar.mais", exams),
        ) + details.map { (id, page) -> detailKey + id to ok("hodnoteniePredmetuStudia.mais", page) } + changes
        val log = ArrayList<String>()

        fun answer(request: MAISRequest): MAISResponse {
            val key = request.method + " " + request.url.removePrefix(base) + if (request.method == "POST") " " + request.form.joinToString("&") { "${it.name}=${it.value}" } else ""
            log += key
            return pages[key] ?: answer(404, request.url)
        }
    }

    private fun flow(previous: SchoolSnapshot? = null, owner: String = this.owner) = MAISStudentFlow(university, owner, previous, today)

    internal fun run(server: Server, previous: SchoolSnapshot? = null, owner: String = this.owner): MAISStudentResult {
        val flow = flow(previous, owner)
        var request = flow.start()
        repeat(60) {
            when (val state = flow.read(server.answer(request))) {
                is MAISStudentState.Send -> request = state.request
                is MAISStudentState.Done -> return state.result
            }
        }
        error("the flow does not end")
    }

    // Refresh

    @Test fun aRefreshReadsGradesOfBothTermsAndTheSignedUpExams() {
        val server = Server()
        val result = run(server)
        server.log shouldBe listOf(
            "GET home.mais?site_preference=normal&lang=sk", "GET mojeStudium.mais?smi=101", "GET mojePredmetyStudia.mais", "POST mojePredmetyStudia.mais oarksId=5002",
            "POST hodnoteniePredmetuStudia.mais id=9001", "POST hodnoteniePredmetuStudia.mais id=9002", "POST hodnoteniePredmetuStudia.mais id=9101",
            "GET termin/mojeTerminy.mais?smi=202", "POST tlacKalendar.mais ",
        )
        result.grades.map { "${it.externalID} ${it.title} ${it.valueHundredths} ${it.weightHundredths} ${it.date}" } shouldBe listOf(
            // The retake that gave the B dates the final grade; the partial in points is left out.
            "code:KX/ALG1/21|term:5001|final B 150 600 2027-01-08",
            "code:KX/ALG1/21|term:5001|partial|1 A · Priebežný test 100 1 2026-11-12",
            // "00. 00. 0000" is no date: the day it was first seen.
            "code:KX/FYZ1/21|term:5001|final FX 400 500 2027-01-10",
            // A detail without grade tables: the grade still counts, first seen today.
            "code:KX/ALG2/21|term:5002|final A 100 600 2027-01-10",
        )
        // Dejiny: not graded (the empty cell's title "Neprospel" is no result). Telesná výchova (passed, no letter), Seminár ("Z").
        listOf(result.withoutLetter, result.leftOut) shouldBe listOf(2, 1)
        result.texts.map { it.key } shouldBe listOf("mais.notice.leftOut", "mais.notice.withoutLetter")
        result.subjects.map { it.externalID } shouldBe
            listOf("code:KX/ALG1/21", "code:KX/FYZ1/21", "code:KY/DEJ/22", "code:KZ/TV1/21", "code:KZ/SEM/21", "code:KX/ALG2/21")
        result.subjects.first().name shouldBe "Algebra 1"
        // Exams: every event is a signed-up date, kind from CATEGORIES, 90 minutes from DURATION, place from LOCATION.
        result.exams.map { "${it.subjectID} ${it.date} ${it.kind.rawValue} ${it.title} ${it.notes}" } shouldBe listOf(
            "code:KX/ALG1/21 2027-01-20 final Algebra 1 08:30–10:00 · A-101 · Hlavná 1", "code:KX/FYZ1/21 2027-01-27 test Fyzika 1 10:00–11:30 · A-101 · Hlavná 1",
        )
        val snapshot = result.snapshot("truni|connection-1|student", "MAIS")
        snapshot.timetable shouldBe null
        snapshot.exams?.range shouldBe LocalDateRange(today, date("2029-01-09"))
        snapshot.grades?.range shouldBe LocalDateRange(date("2026-11-12"), date("2027-01-10"))
    }

    @Test fun anUnchangedGradeIsNotAskedForAgain() {
        val previous = run(Server()).snapshot("s", "MAIS")
        val second = Server()
        val again = run(second, previous)
        second.log.filter { "hodnotenie" in it } shouldBe emptyList()
        again.grades shouldBe previous.grades?.items

        // Fyzika's FX became a C: only its detail is asked for.
        val changed = Server(
            gradesKey to ok("mojePredmetyStudia.mais", winter.replace("FX (4)", "C (2.0)")),
            detailKey + 9002 to ok("x", detail(listOf("<tr><td>2</td><td>Skúška</td><td>C</td><td>1. opravný</td><td>09. 01. 2027</td><td></td><td></td></tr>"))),
        )
        val later = run(changed, previous)
        changed.log.filter { "hodnotenie" in it } shouldBe listOf("POST hodnoteniePredmetuStudia.mais id=9002")
        expect("code:KX/FYZ1/21|term:5001|final C 2027-01-09" in later.grades.map { "${it.externalID} ${it.title} ${it.date}" })
        // Algebra 1 kept its date and its partial grade from `previous`.
        later.grades.filter { it.subjectID == "code:KX/ALG1/21" } shouldBe previous.grades?.items?.filter { it.subjectID == "code:KX/ALG1/21" }
    }

    @Test fun otherTermsAndYearsAreNeverDeleted() {
        val current = run(Server()).snapshot("s", "MAIS")
        val lastYear = SchoolGrade("code:KX/UVOD/20|term:4001|final", "code:KX/UVOD/20", "A", 100, 300, date("2026-06-20"))
        val previous = SchoolSnapshot(
            "mais", "s", "MAIS", listOf(SchoolSubject("code:KX/UVOD/20", "Úvod")), grades = SchoolPart(listOf(lastYear), LocalDateRange(lastYear.date, lastYear.date)),
            exams = SchoolPart(listOf(SchoolExam("old", "code:KX/UVOD/20", "Úvod", ExamKind.final, date("2026-06-15")))),
        )
        val stored = current.keepingUnread(previous)
        expect(lastYear in stored.grades!!.items && stored.exams!!.items.any { it.externalID == "old" })
        expect(stored.subjects.any { it.externalID == "code:KX/UVOD/20" })
    }

    @Test fun gradesAndExamsShareTheSubjectInTheDatabase() {
        val snapshot = run(Server()).snapshot("truni|c1|student", "MAIS")
        val database = T.apply(T.plan(null, snapshot, T.empty, today = today), T.empty, TestClock())
        T.errors(database) shouldBe emptyList()
        val algebra = database.subjects.first { it.name == "Algebra 1" }
        database.grades.count { it.subjectID == algebra.id } shouldBe 2
        database.exams.count { it.subjectID == algebra.id } shouldBe 1
        database.lessons shouldBe emptyList()
    }

    @Test fun anEmptyCalendarIsNoExamsOnlyOnTheOwnersPage() {
        val result = run(Server(calendarKey to ok("tlacKalendar.mais", calendar(emptyList()))))
        result.exams shouldBe emptyList()
        result.snapshot("s", "M").exams?.items shouldBe emptyList()

        val other = Server("GET termin/mojeTerminy.mais?smi=202" to ok("termin/mojeTerminy.mais", layout("", name = "Peter Iný")))
        failsWith(MAISError.NotYourData) { run(other) }
        other.log.filter { "tlacKalendar" in it } shouldBe emptyList()
    }

    /**
     * More new grades than details per run: the rest wait (no grade with a wrong date), a notice says so, and the next run asks for them because
     * `previous` does not have them yet.
     */
    @Test fun gradesOverTheDetailCapWaitForTheNextRun() {
        val count = MAISStudentFlow.maxDetails + 2
        fun server() = Server(
            gradesKey to ok("mojePredmetyStudia.mais", grades("5001", (1..count).map { row("(K) Predmet $it (K/P$it)", "3", "C (2.0)", 8000 + it) })),
            "POST mojePredmetyStudia.mais oarksId=5002" to ok("mojePredmetyStudia.mais", grades("5002", emptyList())),
            *(1..count).map {
                detailKey + (8000 + it) to ok("x", detail(listOf("<tr><td>1</td><td>Skúška</td><td>C</td><td>Riadny</td><td>05. 01. 2027</td><td></td><td></td></tr>")))
            }.toTypedArray(),
        )
        val one = server()
        val first = run(one)
        one.log.count { "hodnotenie" in it } shouldBe MAISStudentFlow.maxDetails
        first.waiting shouldBe 2
        expect("mais.notice.waiting" in first.texts.map { it.key })
        first.grades.map { it.date } shouldBe List(MAISStudentFlow.maxDetails) { date("2027-01-05") }
        val two = server()
        val second = run(two, first.snapshot("s", "M"))
        two.log.filter { "hodnotenie" in it } shouldBe listOf(detailKey + (8000 + count - 1), detailKey + (8000 + count))
        second.waiting shouldBe 0
        second.grades.size shouldBe count
    }

    // Failures

    @Test fun everyFailureIsAClearError() {
        fun failing(key: String, response: (String) -> MAISResponse): MAISError? = try {
            run(Server(key to response(Server().pages.getValue(key).url)))
            null
        } catch (error: MAISError) {
            error
        }
        fun page(key: String, body: String) = failing(key) { answer(200, it, body) }
        val login = "<form action=\"/student/login/authenticate.mais\" method=\"post\"><input name=\"j_password\" type=\"password\"></form>"
        for (key in Server().pages.keys) {
            expect(page(key, login) == MAISError.SessionExpired, key)
            expect(failing(key) { answer(302, it, location = "/student/login.mais") } == MAISError.SessionExpired, key)
            expect(failing(key) { answer(503, it) } == MAISError.Maintenance, key)
            // A 500 on a grade detail page only delays that grade (aBrokenDetailPageOnlyDelaysItsGrade).
            expect(failing(key) { answer(500, it) } == if ("hodnotenie" in key) null else MAISError.Unavailable, key)
            expect(failing(key) { answer(200, "https://evil.example/student/home.mais", home) } == MAISError.NotAllowed, key)
        }
        val studies = "GET mojeStudium.mais?smi=101"
        page(homeKey, "<html><body><h1>Prebieha údržba systému MAIS</h1></body></html>") shouldBe MAISError.Maintenance
        page(homeKey, "<p>Iné</p>") shouldBe MAISError.PageChanged
        page(homeKey, layout("", name = "Peter Iný")) shouldBe MAISError.NotYourData
        page(gradesKey, layout("", name = "Jana Vzorová")) shouldBe MAISError.PageChanged
        page(gradesKey, layout("", name = "Janka Vzorová")) shouldBe MAISError.NotYourData
        failing(studies) { answer(302, it, location = "https://evil.example/") } shouldBe MAISError.NotAllowed
        failing(studies) { answer(302, it, location = "termin/prihlasenie.mais") } shouldBe MAISError.NotAllowed
        // The server ignoring the term switch (the same term again) stops instead of reading it twice.
        page("POST mojePredmetyStudia.mais oarksId=5002", winter) shouldBe MAISError.PageChanged
        page(detailKey + 9001, layout("", name = "Peter Iný")) shouldBe MAISError.NotYourData
        page("GET termin/mojeTerminy.mais?smi=202", layout("<p>Moje termíny</p>")) shouldBe MAISError.PageChanged
        page(calendarKey, home) shouldBe MAISError.NotACalendar
        page(calendarKey, "") shouldBe MAISError.EmptyAnswer
        failsWith(MAISError.NotYourData) { run(Server(), owner = "Jana") }
        failsWith(MAISError.NotSupportedYet) { MAISStudentFlow(MAISUniversity.all.first { it.id == "aos" }, owner, null, today).start() }
        // A menu without the pages is a changed page, never an empty answer.
        page(homeKey, home.replace("smi=101", "x=1")) shouldBe MAISError.PageChanged
    }

    /** Links with an empty address are on many real pages. */
    @Test fun emptyLinksAreNoMenu() {
        val links = "<a href=\"\">x</a><a href=\"?\">y</a><a href=\"?smi=5\">z</a><a>w</a>"
        run(Server(homeKey to ok("home.mais", home.replace("<ul id=\"menu\">", "$links<ul id=\"menu\">")))) shouldBe run(Server())
    }

    // Allow list

    /** The state after a whole run: everything the pages offered is known, and still only the listed requests pass. */
    @Test fun onlyTheListedRequestsPass() {
        val flow = flow()
        val server = Server()
        val sent = arrayListOf(flow.start())
        while (true) sent += (flow.read(server.answer(sent.last())) as? MAISStudentState.Send ?: break).request
        val access = flow.access
        sent.forEach(access::check)
        fun get(path: String) = MAISRequest("GET", if (path.startsWith("http")) path else base + path)
        fun post(path: String, vararg fields: Pair<String, String>) = MAISRequest("POST", base + path, form = fields.map { MAISFormField(it.first, it.second) })
        val refused = listOf(
            // Signing up or off an exam, whatever the address looks like.
            get("termin/prihlasenie.mais?smi=203"), post("termin/mojeTerminy.mais", "akcia" to "prihlas", "terminId" to "777001"),
            post("termin/mojeTerminy.mais", "akcia" to "odhlas", "terminId" to "777001"), get("termin/odhlasenie.mais"),
            post("termin/prihlasNaTermin.mais", "terminId" to "777001", "predmetId" to "1"),
            post("hodnoteniePredmetuStudia.mais", "id" to "9001", "terminId" to "777001"),
            post("tlacKalendar.mais", "akcia" to "prihlas"), post("tlacKalendar.mais", "predmetId" to "1"),
            get("termin/mojeTerminy.mais?smi=202&akcia=odhlas"), get("termin/mojeTerminy.mais?smi=202&terminId=1"),
            // Values that did not come from the pages.
            post("hodnoteniePredmetuStudia.mais", "id" to "9003"), post("hodnoteniePredmetuStudia.mais", "id" to "12345"),
            post("hodnoteniePredmetuStudia.mais", "id" to "9001", "id" to "9002"), post("hodnoteniePredmetuStudia.mais", "id" to "9001x"),
            post("mojePredmetyStudia.mais", "oarksId" to "4999"), post("mojePredmetyStudia.mais", "oarksId" to "5002", "akcia" to "zmaz"),
            get("mojeStudium.mais?smi=102"), get("termin/mojeTerminy.mais?smi=203"), get("termin/mojeTerminy.mais"),
            get("home.mais?site_preference=normal&lang=en"), get("mojePredmetyStudia.mais?smi=101"),
            // Other methods, pages, hosts and shapes.
            get("hodnoteniePredmetuStudia.mais"), get("tlacKalendar.mais"), MAISRequest("DELETE", base + "home.mais"), get("logout.mais"),
            get("zapis/zapisPredmetov.mais"), get("http://student.truni.sk/student/home.mais"), get("https://evil.example/student/home.mais"),
            get("https://student.truni.sk.evil.example/student/home.mais"), get("https://student.truni.sk:8443/student/home.mais"),
            get("https://user@student.truni.sk/student/home.mais"), get("https://evil.example\\@student.truni.sk/student/home.mais"),
            get("home.mais;jsessionid=1"), get("termin/../home.mais"), get("%68ome.mais"), get("home.mais#x"), get("https://student.truni.sk/pedagog/home.mais"),
            post("tlacKalendar.mais", "x" to ""), post("tlacKalendar.mais?akcia=1"),
        )
        for (request in refused) failsWith(MAISError.NotAllowed) { access.check(request) }
        // Before the pages were read nothing but the first page passes.
        val fresh = MAISStudentAccess(university)
        failsWith(MAISError.NotAllowed) { fresh.check(get("mojeStudium.mais?smi=101")) }
        failsWith(MAISError.NotAllowed) { fresh.check(post("hodnoteniePredmetuStudia.mais", "id" to "9001")) }
        fresh.check(get("home.mais?site_preference=normal&lang=sk"))
    }

    // Readers

    @Test fun theOwnerIsTheNameInTheSignedInBar() {
        fun isOwners(page: String, owner: String) = try {
            MAISStudentReader.ownersPage(page.toByteArray(), owner)
            true
        } catch (_: MAISError.NotYourData) {
            false
        }
        MAISStudentReader.owner(home.toByteArray()) shouldBe "Bc. Jana Vzorová"
        MAISStudentReader.owner("<p><strong>Jana Vzorová</strong></p>".toByteArray()) shouldBe null
        for ((shown, owner, expected) in listOf(
            Triple("Bc. Jana Vzorová", "Jana Vzorová", true), Triple("Vzorová Jana", "jana vzorova", true),
            Triple("J&aacute;na Vzorov&aacute;", "Jána Vzorová", true), Triple("Jana Vzorová", "Jana", false),
            Triple("Jana Vzorovánová", "Jana Vzorová", false), Triple("Peter Iný", "Jana Vzorová", false),
            Triple("Jana Mária Vzorová", "Jana Vzorová", false), Triple("Mgr. Jana Vzorová", "Bc. Jana Vzorová", true), Triple("Bc. Jana", "Bc. Jana", false),
        )) expect(isOwners(layout("", name = shown), owner) == expected, "$shown / $owner")
        // The name elsewhere on the page (title, content, attributes) does not count.
        val elsewhere = "<title>Jana Vzorová</title><span id=\"loggedIn\"><strong>Peter Iný</strong></span><p>Jana Vzorová</p>"
        failsWith(MAISError.NotYourData) { MAISStudentReader.ownersPage(elsewhere.toByteArray(), owner) }
    }

    @Test fun subjectCellsAndValues() {
        MAISStudentReader.subject("(KX) Algebra 1 (KX/ALG1/21)") shouldBe SchoolSubject("code:KX/ALG1/21", "Algebra 1")
        MAISStudentReader.subject("Matematika (pre informatikov) (KX/M/21)")?.name shouldBe "Matematika (pre informatikov)"
        MAISStudentReader.subject("(KX) Bez kódu")?.externalID shouldBe "name:bez kodu"
        listOf("  ", "(KX)").map(MAISStudentReader::subject) shouldBe listOf(null, null)
        listOf("ukazHodnotenie(9001); return false;", "ukazHodnotenie(90x)", "odhlas(9001)").map(MAISStudentReader::detailID) shouldBe listOf("9001", null, null)
        listOf("B (1.5)", "Fx", "F", "1", "").map(MAISStudentReader::gradeValue) shouldBe listOf(150, 400, null, null, null)
        listOf("00. 00. 0000", "08. 01. 2027").map(MAISStudentReader::date) shouldBe listOf(null, date("2027-01-08"))
        // Credits beyond any count are cut (weight at its maximum); "nan" and empty credits weigh 1.
        val page = grades("5001", listOf("1e300", "nan", "", "0").mapIndexed { index, credits -> row("(K) P$index (K/P$index)", credits, "A (1.0)", null) })
        val rows = MAISStudentReader.gradesPage(page.toByteArray(), owner).rows
        MAISStudentReader.result(rows, emptyMap(), emptySet(), emptyList(), today).grades.map { it.weightHundredths } shouldBe listOf(10_000, 100, 100, 1)
        // A table without the known headers (another language, a changed page) is not read.
        failsWith(MAISError.PageChanged) { MAISStudentReader.gradesPage(winter.replace(">Predmet<", ">Subject<").toByteArray(), owner) }
        // More cells than any real table has: not read in part.
        val huge = layout("<table class=\"basic_grid\"><tr><th>Predmet</th><th>Kr.</th><th>CH</th></tr><tr>" + "<td>x".repeat(HTML.maxCells + 10))
        failsWith(MAISError.TooLarge) { MAISStudentReader.gradesPage(huge.toByteArray(), owner) }
    }

    // Review 2027-01-02

    /**
     * Terms the run did not read keep their grades: the picker lists four terms, oldest or newest first; the current one and the two most recent
     * others are read, and a grade of the fourth term (inside the span of dates read) stays.
     */
    @Test fun termsNotReadKeepTheirGrades() {
        for (newestFirst in listOf(false, true)) {
            val options = listOf("4001" to "2025/2026 ZS", "4002" to "2025/2026 LS", "5001" to "2026/2027 ZS", "5002" to "2026/2027 LS").let { if (newestFirst) it.reversed() else it }
            val server = Server(
                gradesKey to ok("mojePredmetyStudia.mais", grades("5001", listOf(row("(KX) Algebra 1 (KX/ALG1/21)", "6", "B (1.5)", 9001)), options)),
                "POST mojePredmetyStudia.mais oarksId=5002" to ok("mojePredmetyStudia.mais", grades("5002", emptyList(), options)),
                "POST mojePredmetyStudia.mais oarksId=4002" to ok("mojePredmetyStudia.mais", grades("4002", listOf(row("(KX) Úvod 2 (KX/UV2/20)", "3", "A (1.0)", 9201)), options)),
                detailKey + 9201 to ok("x", detail(listOf("<tr><td>1</td><td>Skúška</td><td>A</td><td>Riadny</td><td>10. 06. 2026</td><td></td><td></td></tr>"))),
            )
            val old = SchoolGrade("code:KX/UV1/20|term:4001|final", "code:KX/UV1/20", "C", 200, 300, date("2026-09-01"))
            val previous = SchoolSnapshot(
                "mais", "s", "M", listOf(SchoolSubject("code:KX/UV1/20", "Úvod 1")), grades = SchoolPart(listOf(old), LocalDateRange(old.date, old.date)),
            )
            val snapshot = run(server, previous).snapshot("s", "M")
            server.log.filter { it.startsWith("POST mojePredmetyStudia") } shouldBe
                listOf("POST mojePredmetyStudia.mais oarksId=5002", "POST mojePredmetyStudia.mais oarksId=4002")
            expect(old.date in snapshot.grades!!.range!!)
            expect(old in snapshot.grades.items && snapshot.subjects.any { it.externalID == "code:KX/UV1/20" })
        }
    }

    /** The order of the other terms, with and without years in their labels. */
    @Test fun theOtherTermsAreOrderedMostRecentFirst() {
        fun recent(besides: String, vararg labels: String) = MAISStudentReader.recent(labels.map { it to it }, besides)
        recent("2026/2027 ZS", "2025/2026 ZS", "2026/2027 ZS", "2026/2027 LS", "2025/2026 letný") shouldBe listOf("2026/2027 LS", "2025/2026 letný", "2025/2026 ZS")
        recent("c", "a", "b", "c", "d") shouldBe listOf("b", "d", "a")
        recent("c", "a 2026", "b", "c", "d") shouldBe listOf("b", "d", "a 2026")
        recent("?") shouldBe emptyList()
    }

    /** An export with an event that cannot be read adds and updates what it could read but removes nothing. */
    @Test fun anExportWithUnreadableEventsRemovesNothing() {
        val readable = event(778001, "Algebra 1 (KX/ALG1/21)", "20270120T083000", "Termín hodnotenia")
        val nameless = event(778003, "", "20270125T083000", "Termín hodnotenia")
        fun result(vararg events: String) = run(Server(calendarKey to ok("tlacKalendar.mais", calendar(events.asList()))))
        val mixed = result(readable, nameless)
        mixed.exams.map { it.subjectID } shouldBe listOf("code:KX/ALG1/21")
        expect(mixed.leftOut >= 1)
        mixed.examsPart.dates shouldBe emptySet()
        val none = result(nameless)
        none.exams shouldBe emptyList()
        none.examsPart.dates shouldBe emptySet()
        // All day, over midnight.
        for (times in listOf("DTSTART;VALUE=DATE:20270125\r\nDTEND;VALUE=DATE:20270126", "DTSTART:20270125T230000\r\nDURATION:PT90M")) {
            result(readable, nameless.replace("DTSTART:20270125T083000\r\nDURATION:PT90M", times).replace("SUMMARY:", "SUMMARY:Fyzika (KX/F)")).examsPart.dates shouldBe emptySet()
        }
        // A clean export is complete.
        run(Server()).examsPart.dates shouldBe null
    }

    /** One broken detail page does not stop the refresh: that grade waits; a dead session still ends the run. */
    @Test fun aBrokenDetailPageOnlyDelaysItsGrade() {
        val result = run(Server(detailKey + 9002 to answer(500, base + "hodnoteniePredmetuStudia.mais")))
        result.waiting shouldBe 1
        expect(result.grades.none { it.subjectID == "code:KX/FYZ1/21" } && result.grades.any { it.subjectID == "code:KX/ALG1/21" })
        failsWith(MAISError.SessionExpired) { run(Server(detailKey + 9002 to answer(403, base + "hodnoteniePredmetuStudia.mais"))) }
    }

    /** 30,000 rows with as many known grades are read in linear time. The limit only catches a hang, with room for a busy machine. */
    @Test fun manyRowsAreReadInLinearTime() {
        val rows = List(30_000) { MAISGradeRow("5001", SchoolSubject("code:K/$it", "P$it"), 300, "B", 150, isWithoutLetter = false, isCompleted = false, detailID = null) }
        val previous = rows.map { SchoolGrade(it.finalID, it.subject.externalID, "B", 150, date = today) }
        assertTimeout(Duration.ofSeconds(150), Executable {
            val result = MAISStudentReader.result(rows, emptyMap(), emptySet(), previous, today)
            listOf(result.grades.size, result.subjects.size) shouldBe listOf(30_000, 30_000)
        })
    }

    /** Canary: the owner's name, page IDs and the session ID never show when the flow, its access, its states or its result are printed. */
    @Test fun secretsStayOutOfTheFlow() {
        val flow = flow()
        val server = Server()
        val printed = ArrayList<String>()
        var request = flow.start()
        while (true) {
            val answer = server.answer(request)
            val state = flow.read(answer)
            printed += listOf(flow, flow.access, request, answer, state).map { it.toString() }
            if (state is MAISStudentState.Done) printed += state.result.toString()
            request = (state as? MAISStudentState.Send ?: break).request
        }
        printed += MAISStudentReader.gradesPage(winter.toByteArray(), owner).let { page -> listOf(page.toString(), page.rows.toString()) }
        for (canary in listOf("Vzorov", "CANARY", "9001", "5002", "smi", "101", "Algebra")) printed.filter { canary in it } shouldBe emptyList()
    }
}

package sk.simondev.tabula.core.mais

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.model.ExamKind
import sk.simondev.tabula.core.model.LessonType
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.Data
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.support.TabulaJSON

/**
 * SCHOOL_SYNC_MAIS: the public timetable flow, the export reader, the signed-in readers. Pages are cut down from the public portals of 2026-12-31
 * and anonymised (IDs, groups and names changed); signed-in pages are written by hand.
 */
class MAISTests {
    private fun university(id: String) = MAISUniversity.all.first { it.id == id }
    private val unipo = university("unipo")
    private val aos = university("aos")
    private val portal = "https://student.unipo.sk/maisportal/rozvrhy.mais"
    private val today = date("2026-12-31")

    // Pages

    private fun select(step: MAISStep, options: List<Pair<String, String>>, selected: String? = null, isMultiple: Boolean = false, hasBlank: Boolean = true): String {
        val id = if (step == MAISStep.term) "zvoleneObdobie" else step.field
        val list = options.joinToString("\n") { (value, label) -> "<option value=\"$value\" ${if (value == selected) "selected" else ""}>$label</option>" }
        return """
            <tr><td><label for="$id">x</label></td>
            <td><select id="$id" name="${step.field}" onchange="this.form.akcia.value=&#39;${step.action.orEmpty()}&#39;; this.form.submit();"${if (isMultiple) " multiple=\"multiple\"" else ""}>
            ${if (hasBlank) "<option value=\"\">&nbsp;</option>" else ""}$list</select>${if (isMultiple) "<input type=\"hidden\" name=\"_${step.field}\" value=\"1\"/>" else ""}</td></tr>
            """
    }

    /** The timetable page; options per picker as the server fills them after each step. */
    private fun page(
        faculties: List<Pair<String, String>> = listOf("3" to "Fakulta A (FA)", "1" to "Filozofická fakulta (FF)"), faculty: String? = null,
        terms: List<Pair<String, String>> = emptyList(), term: String? = null, programmes: List<Pair<String, String>> = emptyList(), programme: String? = null,
        year: String? = null, groups: List<Pair<String, String>> = emptyList(),
    ): String = """
            <!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.0 Strict//EN"><html><head><title>MAIS - Modulárny Akademický Informačný Systém</title>
            <script type="text/javascript"><!-- var root = '/maisportal/'; if (a < b) { document.write("<form>"); } //--></script></head>
            <body><div id="content"><h1>Rozvrhy</h1>
            <form id="mainForm" name="mainForm" action="rozvrhy.mais;jsessionid=0000AAAA" method="post">
             <input id="akcia" name="akcia" type="hidden" value=""/>
             <input id="reportFormat" name="reportFormat" type="hidden" value=""/>
             <table class="filterTable">
              <tr><td colspan="2"><input id="search_student" name="searchRadio" type="radio" value="S" checked="checked"/>
               <input id="search_miestnost" name="searchRadio" type="radio" value="M"/></td></tr>
              <tr><td></td><td><input name="typRadio" type="radio" value="typ_tyzdenny" checked="checked"/>
               <input name="typRadio" type="radio" value="typ_kalendarny"/></td></tr>
            ${select(MAISStep.faculty, faculties, faculty)}
            ${select(MAISStep.term, terms, term, hasBlank = false)}
            ${select(MAISStep.programme, programmes, programme)}
            ${select(MAISStep.year, listOf("PRVY" to "Prvý", "DRUHY" to "Druhý"), year)}
            ${select(MAISStep.groups, groups, isMultiple = true, hasBlank = false)}
              <tr><td><select id="zvoleneDetasovanePracovisko" name="zvoleneDetasovanePracoviskoId"><option value="">&nbsp;</option></select></td></tr>
              <tr><td><input id="odosli" name="odosli" type="button" class="button next" value="Odošli">
               <input id="buttonPrintCalendar" name="buttonPrintKalendar" type="button" value="Export do iCal" /></td></tr>
             </table>
            </form></div><div id="footer"><p>Verzia: 26.1215.1 &copy; ITernal, s.r.o.</p></div></body></html>
            """

    private fun answer(status: Int, url: String = portal, location: String? = null, body: String = "") = MAISResponse(status, url, location, Data(body.toByteArray()))
    private fun ok(body: String, url: String = portal) = answer(200, url, body = body)
    private fun fields(request: MAISRequest): Map<String, List<String>> = request.form.groupBy({ it.name }, { it.value })
    private fun MAISFlowState.ask() = this as MAISFlowState.Ask
    private fun MAISFlowState.request() = (this as MAISFlowState.Send).request

    // Flow

    @Test fun theFlowWalksTheServersPickersAndExports() {
        val flow = MAISTimetableFlow(unipo)
        flow.start().let { it.method to it.url } shouldBe ("GET" to portal)

        val faculties = flow.read(ok(page())).ask()
        faculties shouldBe MAISFlowState.Ask(MAISStep.faculty, listOf(MAISOption("3", "Fakulta A (FA)"), MAISOption("1", "Filozofická fakulta (FF)")), emptyList())
        val facultyPost = flow.choose(listOf("1"))
        facultyPost.let { it.method to it.url } shouldBe ("POST" to portal)
        fields(facultyPost).let { listOf(it["akcia"], it["zvolenaFakultaId"], it["searchRadio"], it["odosli"]) } shouldBe listOf(listOf("zmen_fakultu"), listOf("1"), listOf("S"), null)
        expect(facultyPost.headers["Content-Type"]!!.startsWith("application/x-www-form-urlencoded"))
        expect("akcia=zmen_fakultu" in String(facultyPost.body!!))

        val terms = listOf("105" to "ZS 2026/2027", "106" to "LS 2026/2027")
        flow.read(ok(page(faculty = "1", terms = terms, term = "105"))).ask().let { Triple(it.step, it.options.size, it.selected) } shouldBe Triple(MAISStep.term, 2, listOf("105"))
        // The page has the term selected and the programmes listed: choosing it posts once more, then programmes are asked.
        fields(flow.choose(listOf("105")))["akcia"] shouldBe listOf("zmen_obdobie")
        val programmes = listOf("777" to "Program X (Bc.)", "778" to "Program Y (Mgr.)")
        flow.read(ok(page(faculty = "1", terms = terms, term = "105", programmes = programmes))).ask().step shouldBe MAISStep.programme
        flow.choose(listOf("777"))
        flow.read(ok(page(faculty = "1", terms = terms, term = "105", programmes = programmes, programme = "777"))).ask().step shouldBe MAISStep.year
        flow.choose(listOf("PRVY"))
        val groups = listOf("9001" to "1 AAA (1 AAA)", "9002" to "1 BBB (1 BBB)")
        flow.read(ok(page(faculty = "1", terms = terms, term = "105", programmes = programmes, programme = "777", year = "PRVY", groups = groups))).ask()
            .let { it.step to it.options.size } shouldBe (MAISStep.groups to 2)
        val values = fields(flow.choose(listOf("9001", "9002")))
        mapOf(
            "akcia" to "vytlac_kalendar", "typRadio" to "typ_tyzdenny", "searchRadio" to "S", "zvolenaFakultaId" to "1", "zvoleneObdobieId" to "105",
            "zvolenyStudijnyProgramStudiaId" to "777", "zvolenyRokStudiaPoradie" to "PRVY", "_zvoleneSkupinyRozvrhovychJednotiekIds" to "1",
        ).forEach { (name, value) -> expect(values[name] == listOf(value), name) }
        values["zvoleneSkupinyRozvrhovychJednotiekIds"] shouldBe listOf("9001", "9002")

        // 302 to report.htm, then the calendar with the same session.
        val report = flow.read(answer(302, location = "report.htm")).request()
        report.let { it.method to it.url } shouldBe ("GET" to "https://student.unipo.sk/maisportal/report.htm")
        flow.read(ok(unipoExport, report.url)) shouldBe MAISFlowState.Calendar(Data(unipoExport.toByteArray()))
        val choice = MAISChoice("1", "105", "777", "PRVY", listOf("9001", "9002"))
        flow.choice shouldBe choice
        Fixture.roundTrip(MAISChoice, choice) shouldBe choice
    }

    @Test fun aSavedChoiceRefreshesWithoutAskingAndStopsWhenAValueIsGone() {
        val flow = MAISTimetableFlow(unipo, MAISChoice("1", "105", "777", "PRVY", emptyList()))
        fields(flow.read(ok(page())).request())["zvolenaFakultaId"] shouldBe listOf("1")
        // A new term: the saved term ID is no longer offered.
        failsWith(MAISError.ChoiceGone) { flow.read(ok(page(faculty = "1", terms = listOf("200" to "ZS 2027/2028"), term = "200"))) }
        flow.step shouldBe MAISStep.term

        // One faculty only (AOS): chosen without asking.
        val single = MAISTimetableFlow(unipo)
        val onlyOne = ok(page(faculties = listOf("1" to "Akadémia (A)")))
        fields(single.read(onlyOne).request())["zvolenaFakultaId"] shouldBe listOf("1")
        // The server ignores the post and shows the same page again: stop, do not post forever.
        failsWith(MAISError.PageChanged) { single.read(onlyOne) }
    }

    @Test fun pagesWithoutTheTimetableAndChangedPagesAreTold() {
        val flow = MAISTimetableFlow(unipo)
        fun refused(error: MAISError, response: MAISResponse) = failsWith(error) { flow.read(response) }
        refused(MAISError.NoTimetable, answer(404, body = "Not Found"))
        // Trnava and DTI: the timetable address answers with the home page.
        refused(MAISError.NoTimetable, ok("<html><p>Vitajte v MAIS</p></html>", "https://student.unipo.sk/maisportal/home.mais;jsessionid=X"))
        refused(MAISError.EmptyAnswer, ok(""))
        // A home page at the timetable address (no redirect) is no timetable either.
        refused(MAISError.NoTimetable, ok("<html><form id=\"loginForm\"><input name=j_username></form></html>"))
        refused(MAISError.Unavailable, answer(503, body = "x"))
        refused(MAISError.PageChanged, ok(page().replace("zvolenyRokStudiaPoradie", "rocnik")))
        refused(MAISError.NotAllowed, ok(page(), "https://evil.example/rozvrhy.mais"))
        refused(MAISError.NotAllowed, ok(page(), "http://student.unipo.sk/maisportal/rozvrhy.mais"))
        failsWith(MAISError.NoTimetable) { MAISTimetableFlow(university("truni")).start() }
        // Choosing something that was not offered.
        flow.read(ok(page()))
        failsWith(MAISError.NotAllowed) { flow.choose(listOf("99")) }
        failsWith(MAISError.NotAllowed) { flow.choose(listOf("1", "3")) }
    }

    private val savedChoice = MAISChoice("1", "105", "777", "PRVY", emptyList())
    private val readyPage = page(faculty = "1", terms = listOf("105" to "ZS"), term = "105", programmes = listOf("777" to "P"), programme = "777", year = "PRVY")

    @Test fun theExportAnswerMustBeACalendarFromThePortal() {
        val flow = MAISTimetableFlow(unipo, savedChoice)
        flow.read(ok(readyPage)).request()
        failsWith(MAISError.NotAllowed) { flow.read(answer(302, location = "https://evil.example/x.ics")) }
        failsWith(MAISError.NotACalendar) { flow.read(ok(page())) }
        failsWith(MAISError.EmptyAnswer) { flow.read(ok("")) }
    }

    @Test fun requestBodiesAreFormEncoded() {
        String(MAISRequest("POST", portal, form = listOf(MAISFormField("a b", "Š&=+/x"))).body!!) shouldBe "a+b=%C5%A0%26%3D%2B%2Fx"
        MAISRequest("GET", portal).body shouldBe null
    }

    // HTML reader

    @Test fun theHTMLReaderIsLenientAndBounded() {
        val html = """
            <FORM action=x method=POST><!-- <select name=hidden> --><INPUT name=a value='1'><input name="b" type=checkbox checked>
            <input name=c type=checkbox><input type=submit name=s value=go><form name=inner><select name=s1 multiple>
            <option value=1 selected>One &amp; &#x161;&Scaron;&bogus; &#0;<option>Two</option><optgroup label=g><option value="3" selected>Three
            </select><select name=s2><option value="">&nbsp;<option value=z>Z</select><textarea name=t><input name=fake></textarea>
            <table><tr><th colspan=2>Head<td>X<tr><td>1<br>2<td><table><tr><td>inner</table><td>after
            """
        val tokens = HTML.tokens(html.toByteArray())!!
        val form = HTML.forms(tokens).first()
        form.method shouldBe "post"
        expect(form.select("hidden") == null && form.controls.none { it.name == "fake" })
        val s1 = form.select("s1")!!
        expect(s1.isMultiple)
        s1.options.map { it.value } shouldBe listOf("1", "Two", "3")
        s1.options[0].label shouldBe "One & šŠ&bogus; \uFFFD"
        form.submission().map { "${it.name}=${it.value}" } shouldBe listOf("a=1", "b=on", "s1=1", "s1=3", "s2=")
        form.submission(mapOf("s2" to listOf("z"), "new" to listOf("n"))).map { it.name } shouldBe listOf("a", "b", "s1", "s1", "s2", "new")
        val tables = HTML.tables(tokens)!!
        expect(listOf(listOf("inner")) in tables)
        expect(listOf(listOf("Head", "", "X"), listOf("1 2", "", "after")) in tables)

        // Hostile: unclosed comment, script, quotes and tags; deep nesting; a huge attribute.
        for (hostile in listOf(
            "<!-- never closed <form>", "<script>while(1){} <form>", "<input value=\"never closed", "<<<<>>>></></ >", "<table><tr><td>".repeat(20_000),
            "<a " + "x=1 ".repeat(100_000) + ">", "&amp;".repeat(100_000), "<!-", "<", "</", "<a", "<a b", "<a b=", "<a b='",
        )) expect(HTML.tokens(hostile.toByteArray()) != null)
        HTML.tokens(ByteArray(HTML.maxBytes + 1)) shouldBe null
    }

    // Exports

    /** UNIPO shape, anonymised: groups in DESCRIPTION, a teacher, a holiday cut out by EXDATE. */
    private val unipoExport = """
        BEGIN:VCALENDAR
        PRODID://Univerzita//sk
        VERSION:2.0
        X-WR-TIMEZONE:Europe/Bratislava
        X-WR-CALNAME:Kalendár študijných udalostí ZS 2026/2027
        BEGIN:VEVENT
        UID:1798723141730-1
        SUMMARY:Jazykové kompetencie 1 (1XX/KJK1/22) - Seminár
        DESCRIPTION:2. skupina
        CATEGORIES:Rozvrh
        LOCATION:Ulica 1\, 101 Xx (101 Xx)
        DTSTART:20260921T080000
        DTEND:20260921T094000
        RRULE:FREQ=WEEKLY;WKST=MO;UNTIL=20261214T094000;BYDAY=MO
        END:VEVENT
        BEGIN:VEVENT
        UID:1798723141762-1
        SUMMARY:Úvod do štúdií (1XX/KUS/22) - Seminár
        DESCRIPTION:1. skupina
        LOCATION:Ulica 1\, 102 Xx (102 Xx)
        DTSTART:20260922T104000
        DTEND:20260922T112500
        RRULE:FREQ=WEEKLY;WKST=TU;UNTIL=20261215T112500;BYDAY=TU
        END:VEVENT
        BEGIN:VEVENT
        UID:1798723141778-1
        SUMMARY:Informačné technológie 1 (9XX/IT1/22) - Cvičenie laboratórne
        DESCRIPTION:Ing. Jana Vzorová\, PhD.
        LOCATION:Ulica 15\, E1 PC (E1 PC)
        DTSTART:20260922T155500
        DTEND:20260922T173000
        RRULE:FREQ=WEEKLY;WKST=TU;UNTIL=20270511T173000;BYDAY=TU
        EXDATE:20261222T155500,20261229T155500,20270105T155500
        END:VEVENT
        BEGIN:VEVENT
        UID:1798723141790-1
        SUMMARY:Psychológia (BXX D 11 PP 4)\, Psychológia (BYY D 11 PP 4) - Prednáška
        LOCATION:Neuvedená 0\, Centrum: Polygón (MVC-1)
        DTSTART:20260917T110000
        DTEND:20260917T123500
        RRULE:FREQ=WEEKLY;WKST=TH;UNTIL=20261126T123500;BYDAY=TH
        EXDATE:20260924T110000,20261008T110000,20261022T110000,20261105T110000,20261119T110000
        END:VEVENT
        END:VCALENDAR

    """.trimIndent().replace("\n", "\r\n")

    private fun calendar(events: List<String>) =
        ("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nX-WR-TIMEZONE:Europe/Bratislava\r\n" + events.joinToString("") + "END:VCALENDAR\r\n").toByteArray()

    /** AOS shape, anonymised: single dates, groups and topic in SUMMARY, letter types, a test. */
    private fun aosEvents(uid: String): List<String> {
        fun event(n: Int, summary: String, day: String, from: String, to: String, room: String) =
            "BEGIN:VEVENT\r\nDTSTART:${day}T${from}00\r\nDTEND:${day}T${to}00\r\nUID:$uid-$n\r\nSUMMARY:$summary\r\nCATEGORIES:Rozvrh\r\n" +
                "LOCATION:$room\r\nRRULE:FREQ=WEEKLY;WKST=TH;UNTIL=${day}T${to}00;BYDAY=TH\r\nEND:VEVENT\r\n"
        return listOf(
            event(1, "Taktika\\, 6/1\\,2 G11cX\\, G11aX\\, G11bX - C", "20270107", "0800", "1115", "R101"),
            event(2, "Taktika\\, 6/3 G11cX\\, G11aX\\, G11bX - C", "20270114", "0800", "1115", "R101"),
            event(3, "Taktika\\, 6/4 G11aX - C", "20270121", "0800", "1115", "R101"),
            event(4, "Telesná výchova I\\, 1/14 G14aY - C", "20270114", "1130", "1300", "Telocvičňa X"),
            event(5, "Anglický jazyk I\\, Priebežný test 2 G11cX\\, G11aX - P", "20270115", "0945", "1115", "R102"),
            // The chosen group after character 100 of the title.
            event(6, "Taktika\\, 6/5 " + (20 until 50).joinToString("\\, ") { "G${it}aX" } + "\\, G11aX - C", "20270128", "0800", "1115", "R101"),
            event(7, "Riadna dovolenka G11aX\\, G14aY - PZ", "20270129", "0800", "1500", "R101"),
            event(8, "Matematika I\\, Príprava na test G11aX - C", "20270113", "0800", "0930", "R103"),
            // No " - type" (MAIS always sends one): the groups still decide.
            event(9, "Strelba G11bX\\, G11cX", "20270112", "0800", "0930", "R104"),
        )
    }

    private val aosChoice = MAISChoice("1", "2086016", "2142913", "PRVY", emptyList(), listOf("G11aX"))

    @Test fun mAISTitlesPlacesAndGroupsAreRead() {
        val calendar = MAISCalendar.read(unipoExport.toByteArray())
        calendar.groups shouldBe listOf("1. skupina", "2. skupina")
        val choice = savedChoice.copy(fileGroups = listOf("2. skupina"))
        MAISCalendar.groups(calendar, choice) shouldBe MAISGroupLevels(emptyList(), listOf("1. skupina", "2. skupina"))
        val result = MAISCalendar.snapshot(calendar, unipo, choice, "C-1", "Program X, 1.", today)
        val snapshot = result.snapshot
        snapshot.source to snapshot.scope shouldBe ("mais" to "unipo|C-1|term:105")
        snapshot.subjects.map { "${it.externalID} ${it.name}" } shouldBe
            listOf("code:9XX/IT1/22 Informačné technológie 1", "code:1XX/KJK1/22 Jazykové kompetencie 1", "code:BXX D 11 PP 4 Psychológia")
        val lessons = snapshot.timetable!!.lessons
        val it1 = lessons.filter { it.subjectID == "code:9XX/IT1/22" }
        expect(it1.size == 2 && it1.all { it.lessonType == LessonType.lab && it.room == "E1 PC" && it.building == "Ulica 15" })
        it1.first().teacher shouldBe "Ing. Jana Vzorová, PhD."
        val psychology = lessons.first { it.subjectID == "code:BXX D 11 PP 4" }
        expect(psychology.lessonType == LessonType.lecture && psychology.room == "MVC-1" && psychology.building == null)
        expect(psychology.cycleWeeks != null && snapshot.timetable.weekCycle != null)
        result.otherGroups shouldBe 1
    }

    @Test fun aOSGroupsTopicsAndTestsAreRead() {
        val calendar = MAISCalendar.read(calendar(aosEvents("1798723144509")))
        val levels = MAISCalendar.groups(calendar, aosChoice)
        expect(levels.subgroups.isEmpty() && levels.studyGroups.size == 34 && "G49aX" in levels.studyGroups && "G11bX" in levels.studyGroups)
        val result = MAISCalendar.snapshot(calendar, aos, aosChoice, "C-2", "A", today)
        // Topics differ every week, the lesson is the same: one weekly run; the leave is no lesson; another group's "Strelba" is out.
        result.snapshot.timetable!!.lessons.map { "${it.subjectID} ${it.lessonType} ${it.validity}" }.toSet() shouldBe
            setOf("name:taktika tutorial 2027-01-07…2027-01-28", "name:matematika i tutorial 2027-01-13…2027-01-13")
        result.otherGroups shouldBe 2
        result.snapshot.exams!!.items.map { "${it.date} ${it.kind} ${it.title} ${it.subjectID}" } shouldBe listOf("2027-01-15 test Priebežný test 2 name:anglicky jazyk i")
        fun read(summary: String) = MAISCalendar.describe(ICSEventText(summary))?.let { "${it.subject} | ${it.lessonType ?: "-"} | ${it.groups.joinToString(",")} | ${it.exam ?: "-"}" }
        read("Dejiny, poznámka bez skupiny - P") shouldBe "Dejiny | lecture |  | -"
        read("Konzultácie a samoštúdium G11aX - C") shouldBe "Konzultácie a samoštúdium | tutorial | G11aX | -"
        read("Riadna dovolenka G11cX, G14aY - PZ") shouldBe "Riadna dovolenka | - | G11cX,G14aY | -"
        read("Telesná výchova I-IX (opakovaný predmet) G14bY, G23Z - C") shouldBe "Telesná výchova I-IX (opakovaný predmet) | tutorial | G14bY,G23Z | -"
        read("Zamestnanie, Týždeň vedy G14bY, G23Z - Proj") shouldBe "Zamestnanie | - | G14bY,G23Z | -"
        read("Anglický jazyk I, Vstupný test G11cX - C") shouldBe "Anglický jazyk I | tutorial | G11cX | test"
        read("Diskrétna matematika (2619611) - Cvičenie numerické") shouldBe "Diskrétna matematika | tutorial |  | -"
        read("Fyzika - Úvod") shouldBe "Fyzika - Úvod | - |  | -"
        read("Základy služby PZ (Z6 ) - Odborná prax") shouldBe "Základy služby PZ | - |  | -"
        read("Ruský jazyk 1 (AJXb) (9XX/RJ1/22) - Seminár") shouldBe "Ruský jazyk 1 | seminar |  | -"
        read("Matematika (pre informatikov) (123) - Prednáška") shouldBe "Matematika (pre informatikov) | lecture |  | -"
        read("Matematika I (123) - Príprava na test") shouldBe "Matematika I | - |  | -"
        read("Strelba G11bX, G11cX") shouldBe "Strelba | - | G11bX,G11cX | -"
        // shortcut: in the AOS shape a subject name with a comma keeps only its first part ("Matematika, štatistika" → "Matematika"); upgrade
        // when a real export shows such a name.
        read("Matematika, štatistika G - P") shouldBe "Matematika | lecture |  | -"
        expect(MAISCalendar.isLeave(ICSEventInfo("Riadna dovolenka")) && !MAISCalendar.isLeave(ICSEventInfo("Dovolenka a regenerácia")))
        read("  ") shouldBe null
    }

    /**
     * Property: the same export twice, with new UIDs (MAIS makes them from the time) and the events in another order, is the same snapshot, and
     * applying it again changes nothing.
     */
    @Test fun theSameExportTwiceChangesNothing() {
        val random = TestRNG(0xA05)
        fun snapshot(events: List<String>) = MAISCalendar.snapshot(MAISCalendar.read(calendar(events)), aos, aosChoice, "C-3", "A", today).snapshot
        repeat(10) { round ->
            val one = snapshot(aosEvents("1798$round"))
            val two = snapshot(aosEvents("2798$round").shuffled(random))
            one shouldBe two
            expect(T.plan(one, two, T.sync(null, one, T.empty, TestClock()), confirmed = true).isEmpty)
        }
    }

    @Test fun emptyDamagedAndWrongExportsAreTold() {
        fun read(text: String) { MAISCalendar.read(text.toByteArray()) }
        failsWith(MAISError.EmptyTimetable) { read("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nX-WR-CALNAME:Kalendár\r\nEND:VCALENDAR\r\n") }
        failsWith(MAISError.NotACalendar) { read(page()) }
        failsWith(MAISError.EmptyAnswer) { read("") }
        failsWith(MAISError.Damaged) { read("\uFEFF  BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\n") }
        expect(MAISCalendar.isCalendar("\uFEFF\r\n begin:vcalendar".toByteArray()))
    }

    // Signed in

    private val trnava = university("truni")
    private val home = "https://student.truni.sk/student/home.mais"

    @Test fun onlyListedPagesAreRequested() {
        val access = MAISStudentAccess(trnava)
        access.request(MAISStudentPage.home).let { it.method to it.url } shouldBe ("GET" to home)
        failsWith(MAISError.NotSupportedYet) { access.request(MAISStudentData.grades) }
        trnava.signInPage shouldBe "https://student.truni.sk/student/login.mais"
        listOf(
            "https://student.truni.sk/student/terminy.mais?akcia=prihlas&id=1", "https://student.truni.sk/student/odhlas.mais", "$home?smi=0",
            "http://student.truni.sk/student/home.mais", "https://evil.example/student/home.mais", "https://student.truni.sk/student/../pedagog/home.mais",
            "$home;jsessionid=1", "https://student.truni.sk:8443/student/home.mais", "https://user@student.truni.sk/student/home.mais",
            "https://student.truni.sk/student/logout", "https://evil.example\\@student.truni.sk/student/home.mais", "https://student.truni.sk/student/x/../home.mais",
            "$home#x", "https://student.truni.sk/student/%68ome.mais",
        ).filter(access::allows) shouldBe emptyList()
        failsWith(MAISError.NotAllowed) { access.check(MAISRequest("POST", home, form = listOf(MAISFormField("akcia", "prihlas")))) }
        failsWith(MAISError.NotSupportedYet) { MAISStudentAccess(aos).request(MAISStudentPage.home) }
    }

    @Test fun aDeadSessionIsSeen() {
        val access = MAISStudentAccess(trnava)
        val login = "<form id=\"loginForm\" action=\"/student/login/authenticate.mais\" method=\"post\"><input name=\"j_password\" type=\"password\"></form>"
        for (response in listOf(
            ok(login, home), ok("", "https://student.truni.sk/student/login.mais"), answer(302, home, "/student/login.mais"), answer(403, home),
        )) failsWith(MAISError.SessionExpired) { access.check(response) }
        failsWith(MAISError.NotAllowed) { access.check(ok("", "https://evil.example/")) }
        access.check(ok("<h1>Vitajte</h1>", home))
    }

    private fun grades(page: String, owner: String = "Jana Vzorová") = MAISStudentReader.grades(page.toByteArray(), owner)

    @Test fun gradesAreReadByHeaderNamesWithTheLetterRule() {
        val result = grades(
            """
            <div class="user">Prihlásený: <b>Jana Vzorová</b> (Študent)</div><table class="grid"><tr><td>Menu</td></tr></table>
            <table class="grid"><thead><tr><th>Kód predmetu</th><th>Názov predmetu</th><th>Kredity</th><th>Hodnotenie</th><th>Dátum hodnotenia</th></tr></thead>
            <tr><td>KX/ALG1</td><td>Algebra 1</td><td>6</td><td>B (veľmi dobre)</td><td>20.01.2027</td></tr>
            <tr><td>KX/FYZ</td><td>Fyzika</td><td>5,5</td><td>FX</td><td>21. 1. 2027 10:00</td></tr>
            <tr><td>KX/TV</td><td>Telesná výchova</td><td>1</td><td>absolvoval</td><td>22.01.2027</td></tr>
            <tr><td>KX/DEJ</td><td>Dejiny</td><td>3</td><td></td><td></td></tr>
            <tr><th>Kód predmetu</th><th>Názov predmetu</th><th>Kredity</th><th>Hodnotenie</th><th>Dátum hodnotenia</th></tr>
            <tr><td>KX/CHE</td><td>Chémia</td><td>0</td><td>a</td><td>2027-01-25</td></tr>
            </table>
            """,
        )
        result.grades.map { "${it.subjectID} ${it.title} ${it.valueHundredths} ${it.weightHundredths} ${it.date}" } shouldBe
            listOf("code:KX/ALG1 B 150 600 2027-01-20", "code:KX/FYZ FX 400 550 2027-01-21", "code:KX/CHE A 100 1 2027-01-25")
        result.leftOut shouldBe 1
        result.texts.map { it.key } shouldBe listOf("mais.notice.leftOut")
        result.subjects.map { it.name } shouldBe listOf("Algebra 1", "Chémia", "Fyzika")

        val english = "<p>Student: Jana Vzorova</p><table><tr><td>Course</td><td>Grade</td><td>Date</td><td>Credits</td></tr><tr><td>Algebra</td><td>E</td><td>1.2.2027</td><td></td></tr></table>"
        grades(english, "jana vzorová").grades.map { "${it.subjectID} ${it.valueHundredths} ${it.weightHundredths}" } shouldBe listOf("name:algebra 300 100")
        failsWith(MAISError.NotSupportedYet) { grades("<p>Jana Vzorová</p><table><tr><td>Predmet</td></tr></table>") }
        // Nobody named, or somebody else: refused before any row is read.
        for (owner in listOf("Peter Iný", "Jana", " ")) failsWith(MAISError.NotYourData) { grades(english, owner) }
        failsWith(MAISError.NotYourData) { grades("<table title=\"Jana Vzorová\"><tr><td>Course</td><td>Grade</td></tr></table>") }
        result.gradesPart?.range shouldBe LocalDateRange(date("2027-01-20"), date("2027-01-25"))
        MAISStudentResult(emptyList(), emptyList(), emptyList(), 0).gradesPart shouldBe null
        listOf("Fx", "F", "1").map(MAISStudentReader::gradeValue) shouldBe listOf(400, null, null)
    }

    /**
     * Credits beyond any count ("1e300") are cut to 1000 (the weight to its maximum), never a crash; "nan", "inf" and "-inf" are no numbers,
     * so the weight is the default one, as for empty credits (iOS reads them the same way).
     */
    @Test fun hugeAndNonNumberCreditsNeverCrash() {
        fun weight(credits: String) = grades("<p>Jana Vzorová</p><table><tr><td>Predmet</td><td>Známka</td><td>Dátum</td><td>Kredity</td></tr><tr><td>A</td><td>A</td><td>1.2.2027</td><td>$credits</td></tr></table>")
            .grades.single().weightHundredths
        listOf("1e300", "nan", "inf", "-inf", "", "-1e300", "1000").map(::weight) shouldBe listOf(10_000, 100, 100, 100, 100, 1, 10_000)
    }

    @Test fun examDatesAreReadByHeaderNames() {
        val page = """
            <h2>Termíny: Jana Vzorová</h2><table><tr><th>Predmet</th><th>Typ termínu</th><th>Dátum a čas</th><th>Miestnosť</th><th>Akcia</th></tr>
            <tr><td>Algebra 1</td><td>Riadny termín skúšky</td><td>27.01.2027 08:30</td><td>A-101</td><td><a href="terminy.mais?akcia=prihlas">Prihlás</a></td></tr>
            <tr><td>Fyzika</td><td>Písomka</td><td>neurčený</td><td></td><td></td></tr>
            <tr><td>Algebra 1</td><td>Riadny termín skúšky</td><td>27.01.2027 08:30</td><td>A-101</td><td></td></tr>
            </table>
            """
        val result = MAISStudentReader.exams(page.toByteArray(), "Jana Vzorová")
        result.exams.map { "${it.date} ${it.kind} ${it.title} ${it.notes}" } shouldBe listOf("2027-01-27 ${ExamKind.final} Riadny termín skúšky 08:30 · A-101")
        result.leftOut shouldBe 1
    }

    /** Canary: session IDs, cookies and student numbers are never printed. */
    @Test fun secretsStayOutOfDescriptionsAndDumps() {
        val canary = "CANARY0123456789"
        val url = "https://student.unipo.sk/maisportal/rozvrhy.mais;jsessionid=$canary?x=$canary"
        val request = MAISRequest("POST", url, mapOf("Cookie" to "JSESSIONID=$canary"), listOf(MAISFormField("a", canary)))
        val response = MAISResponse(200, url, "report.htm;jsessionid=$canary", Data("Študent $canary".toByteArray()))
        val flow = MAISTimetableFlow(unipo)
        val state = flow.read(
            ok(page().replace("<input id=\"akcia\"", "<input name=\"token\" type=\"hidden\" value=\"$canary\"/><input id=\"akcia\"").replace("0000AAAA", canary), url),
        )
        val post = flow.choose(listOf("1"))
        expect(post.form.any { it.value == canary })
        val grades = grades(
            "<p>Jana Vzorová, študentské číslo $canary</p><table><tr><td>Predmet</td><td>Známka</td><td>Dátum</td></tr><tr><td>Algebra</td><td>A</td><td>1.2.2027</td></tr></table>",
        )
        listOf(request, response, flow, state, post, MAISFlowState.Send(post), MAISFlowState.Calendar(response.body), grades).map { it.toString() }
            .filter { canary in it } shouldBe emptyList()
        request.toString() shouldBe "MAISRequest(POST student.unipo.sk/maisportal/rozvrhy.mais, 1 fields)"
    }

    // Review fixes

    @Test fun twoGroupLevelsAreChosenSeparately() {
        fun event(n: Int, summary: String, day: String, sub: String? = null) =
            "BEGIN:VEVENT\r\nDTSTART:${day}T080000\r\nDTEND:${day}T090000\r\nUID:u$n\r\nSUMMARY:$summary\r\n" + (sub?.let { "DESCRIPTION:$it\r\n" } ?: "") + "END:VEVENT\r\n"
        val calendar = MAISCalendar.read(
            calendar(
                listOf(
                    event(1, "Jazyk\\, 1/1 G11aX\\, G11bX - C", "20270111", "1. skupina"), event(2, "Jazyk\\, 1/1 G11aX\\, G11bX - C", "20270112", "2. skupina"),
                    event(3, "Taktika\\, 1/1 G11bX - C", "20270113"), event(4, "Prednáška pre všetkých - P", "20270114"),
                ),
            ),
        )
        fun run(groups: List<String>?, portal: List<String> = emptyList()) =
            MAISCalendar.snapshot(calendar, aos, MAISChoice(term = "T", groups = portal, fileGroups = groups), "C", "n", today)
                .snapshot.timetable!!.lessons.map { it.validity!!.start.isoString }.sorted()
        MAISCalendar.groups(calendar, MAISChoice()) shouldBe MAISGroupLevels(listOf("G11aX", "G11bX"), listOf("1. skupina", "2. skupina"))
        run(listOf("G11aX", "2. skupina")) shouldBe listOf("2027-01-12", "2027-01-14")
        run(listOf("G11bX", "1. skupina")) shouldBe listOf("2027-01-11", "2027-01-13", "2027-01-14")
        failsWith(MAISError.GroupNeeded) { run(listOf("G11aX")) }
        failsWith(MAISError.GroupNeeded) { run(null) }
        failsWith(MAISError.ChoiceGone) { run(listOf("G11aX", "3. skupina")) }
        // The portal exported only the chosen groups: the titles are not filtered again.
        MAISCalendar.groups(calendar, MAISChoice(groups = listOf("9001"))).studyGroups shouldBe emptyList()
        run(listOf("1. skupina"), portal = listOf("9001")) shouldBe listOf("2027-01-11", "2027-01-13", "2027-01-14")
    }

    @Test fun redirectsAndRequestsAreBounded() {
        fun ready() = MAISTimetableFlow(unipo, savedChoice).also {
            it.start()
            it.read(ok(readyPage)).request()
        }
        for (location in listOf(
            "/student/terminy.mais?akcia=prihlas", "/maisportal/../student/x", "report.htm;jsessionid=1", "report.htm#x",
            "https://student.unipo.sk:8443/maisportal/report.htm", "/maisportalX/report.htm", "report.htm?x=1", "%2e%2e/student/home.mais", "rep%6Frt.htm",
            "a/report.htm", "", "report.htm?", "//evil.example/maisportal/report.htm", "https:report.htm", "\\report.htm",
        )) failsWith(MAISError.NotAllowed) { ready().read(answer(302, location = location)) }
        val flow = ready()
        repeat(3) { flow.read(answer(302, location = "report.htm")).request() }
        failsWith(MAISError.PageChanged) { flow.read(answer(302, location = "report.htm")) }

        // At most `maxRequests` requests per run, whatever the pages do.
        val busy = MAISTimetableFlow(unipo)
        repeat(MAISTimetableFlow.maxRequests) { busy.start() }
        failsWith(MAISError.PageChanged) { busy.start() }
    }

    @Test fun readerDetailsFromTheReview() {
        // Disabled fields are not sent; the page title is no page text.
        val tokens = HTML.tokens("<title>Jana Vzorová</title><form><input name=a value=1><select name=x disabled><option value=b selected>b</select></form>".toByteArray())!!
        HTML.forms(tokens).first().submission().map { it.name } shouldBe listOf("a")
        expect(HTML.Token.Text("Jana Vzorová") !in tokens)
        // A page cut by the token limit is not read at all.
        HTML.tokens("<b>".repeat(HTML.maxTokens + 1).toByteArray()) shouldBe null
        val huge = "<p>Jana Vzorová</p><table><tr><th>Predmet</th><th>Hodnotenie</th><th>Dátum</th></tr><tr>" + "<td>x".repeat(HTML.maxCells + 10)
        HTML.tables(HTML.tokens(huge.toByteArray())!!) shouldBe null
        failsWith(MAISError.TooLarge) { grades(huge) }

        fun isRead(head: String) = runCatching {
            grades("$head<table><tr><th>Predmet</th><th>Hodnotenie</th><th>Dátum</th></tr><tr><td>Mat</td><td>A</td><td>15.01.2027</td></tr></table>", "Ján Novák")
        }.isSuccess
        expect(isRead("<div>Prihlásený: Novák Ján</div>") && isRead("<div>J&aacute;n Nov&aacute;k</div>"))
        listOf("<title>Ján Novák</title>", "<div>Ján Nováková</div>", "<input value='Ján Novák'>").filter(::isRead) shouldBe emptyList()
        listOf("15.01.27", "15.01.2101", "15.01.2027 08:00").map(MAISStudentReader::date) shouldBe listOf(null, null, date("2027-01-15"))
        MAISCalendar.describe(ICSEventText("Algebra, Príprava na test G11aX - C"))?.exam shouldBe null
        MAISCalendar.describe(ICSEventText("Algebra, Konzultácia ku kolokviu G11aX - C"))?.exam shouldBe null
    }

    @Test fun everyKeyIsInTheCatalog() {
        val strings = TabulaJSON.parse(RepositoryFile.file("Resources/Localizable.xcstrings").readBytes())["strings"] as JSONValue.Object
        MAISL10n.allKeys.filter { it !in strings.members } shouldBe emptyList()
        MAISL10n.allKeys.toSet().size shouldBe MAISL10n.allKeys.size
    }
}

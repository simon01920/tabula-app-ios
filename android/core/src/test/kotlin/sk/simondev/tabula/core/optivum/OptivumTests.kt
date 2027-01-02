package sk.simondev.tabula.core.optivum

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.optivum.OptivumClassPage.Lesson
import sk.simondev.tabula.core.optivum.OptivumTimetable.Selection
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.*

/**
 * SCHOOL_SYNC_OPTIVUM §1–§4: the plan's address and requests, the class list in three layouts, a class page, groups, the snapshot, class
 * numbers that move between plan versions, and the planner round trip. Fixtures: an invented class 2A of an invented "Liceum Przykładowe"
 * (Tests/Fixtures/optivum); Monday 11 January 2027 is today.
 */
class OptivumTests {
    companion object {
        val today = date("2027-01-11")
        val school = OptivumSchool.of("https://plan.example/plan/")
        val pupil = Selection(
            "2A", mapOf("j.angielski" to "1/2", "informatyka" to "1/2", "wf" to "1/2", "religia" to "r", "etyka" to "", "j.niemiecki" to "", "wf dz." to ""),
        )

        fun text(name: String) = RepositoryFile.text("Packages/TimetableCore/Tests/Fixtures/optivum/$name")
        fun data(name: String) = text(name).toByteArray()
        fun page(text: String = text("o3.html")) = OptivumClassPage.read(text.toByteArray())
        fun timetable(text: String = text("o3.html")) = OptivumTimetable(page(text))
    }

    private val context = CalendarContext(Fixture.zone("Europe/Warsaw"), Weekday.monday)
    /** Every divided subject answered with "none". */
    private val noGroups = Selection("2A", pupil.groups.mapValues { "" })

    private fun OptivumTimetable.lessons(selection: Selection = pupil) = snapshot(school, selection).snapshot.timetable!!.lessons
    private fun list(text: String) = OptivumClassList.read(text.toByteArray())
    /** [replaced] must be in the text: a changed fixture would make the test say nothing. */
    private fun String.changing(replaced: String, with: String): String = also { expect(replaced in it, "fixture changed: $replaced") }.replace(replaced, with)

    // Address and requests

    @Test fun addressFolderAndOwns() {
        val cases = listOf(
            "https://plan.example/plan/" to "plan.example/plan/", "plan.example/plan" to "plan.example/plan/",
            "https://Plan.Example/plan/index.html" to "plan.example/plan/", "https://plan.example/plan/lista.html" to "plan.example/plan/",
            "https://plan.example/plan/plany/o6.html" to "plan.example/plan/", "https://plan.example:8443/" to "plan.example:8443/",
            "https://plan.example:443/eplan/INDEX.HTM" to "plan.example/eplan/", "  plan.example  " to "plan.example/",
            "https://plan.example/plan/plany/o6.html/" to "plan.example/plan/", "https://plan.example" to "plan.example/",
            // A folder called `plany` is the school's own unless a class, teacher or room page sits in it.
            "https://plan.example/plany/" to "plan.example/plany/", "https://plan.example/plany/index.html" to "plan.example/plany/",
            "https://plan.example/plany/plany/o1.html" to "plan.example/plany/", "https://plan.example/plany/plany/" to "plan.example/plany/plany/",
        )
        for ((input, key) in cases) {
            val school = OptivumSchool.of(input)
            expect(school.key == key && Fixture.roundTrip(OptivumSchool, school) == school, input)
        }
        failsWith(OptivumError.NotSecure) { OptivumSchool.of("http://plan.example/plan/") }
        for (bad in listOf(
            "", "plan", "ftp://plan.example/", "https://u:p@plan.example/", "https://localhost/", "https://192.168.0.2/plan/",
            "https://10.1.1.1/", "https://[::1]/", "https://plan.local/", "https://plan.example/../x/", "https://plan.example/a%2fb/",
            "https://plan.example/a b/", "https://pląn.example/", "javascript:alert(1)", "https://plan.example:0/",
            "https://xn--pln-5na.example/", "https://plan.example:99999999999999999999/", "https://home.arpa/", "https://plan.localdomain/",
        )) expectThrows<OptivumError>(bad) { OptivumSchool.of(bad) }
        for (good in listOf("https://plan.example/plan/lista.html", "https://PLAN.example/plan/plany/o1.html", "https://plan.example:443/plan/x?y")) {
            expect(school.owns(good), good)
        }
        for (bad in listOf(
            "http://plan.example/plan/lista.html", "https://plan.example/other/", "https://plan.example.evil.example/plan/",
            "https://plan.example:8443/plan/", "https://u@plan.example/plan/", "https://plan.example/plan/#x",
            "https://plan.example/plan/../admin", "https://plan.example/plan/%2e%2e/admin", "https://plan.example/plan/a%2Fb",
            "https://plan.example/plan/a%5Cb", "https://plan.example/plan/./x", "https://plan.example/",
        )) expect(!school.owns(bad), bad)
        // A stored plan address is checked again when read.
        Fixture.roundTrip(OptivumSchool, school) shouldBe school
        for (stored in listOf(
            """{"host":"localhost","path":"/"}""", """{"host":"plan.example","path":"/../"}""", """{"host":"plan.example","port":70000,"path":"/"}""",
            """{"host":"Plan.example","path":"/"}""", """{"host":"xn--pln-5na.example","path":"/"}""", """{"host":"plan.example","path":"/plan"}""",
            """{"host":"plan.example","path":"/plan/index.html"}""",
        )) expectThrows<DecodingError>(stored) { Fixture.decode(OptivumSchool, stored) }
    }

    @Test fun requestsAreGETsInsideThePlanFolder() {
        OptivumRequest.index(school).url shouldBe "https://plan.example/plan/index.html"
        OptivumRequest.list(school).url shouldBe "https://plan.example/plan/lista.html"
        val page = OptivumRequest.classPage(school, OptivumClassList.Entry("2A", 3))
        expect(page.url == "https://plan.example/plan/plany/o3.html" && "$page" == "GET plan.example/plan/plany/o3.html")
        page.headers shouldBe mapOf("Accept" to "text/html")
        for (request in listOf(OptivumRequest.index(school), OptivumRequest.list(school), page)) expect(school.owns(request.url))
        for (number in listOf(0, -1, 100_000, Int.MAX_VALUE)) {
            failsWith(OptivumError.ClassNotFound) { OptivumRequest.classPage(school, OptivumClassList.Entry("2A", number)) }
        }
        // A stored entry is range-checked when read.
        Fixture.roundTrip(OptivumClassList.Entry, OptivumClassList.Entry("2A", 3)).number shouldBe 3
        for (stored in listOf("""{"name":"2A","number":0}""", """{"name":"","number":3}""", """{"name":"2A","number":123456}""")) {
            expectThrows<DecodingError>(stored) { Fixture.decode(OptivumClassList.Entry, stored) }
        }
    }

    @Test fun statusAndRedirects() {
        fun failure(error: OptivumError) = OptivumRequest.Outcome.Failure(error)
        fun redirect(url: String) = OptivumRequest.Outcome.Redirect(url)
        val list = OptivumRequest.list(school)
        list.outcome(200, null) shouldBe OptivumRequest.Outcome.Answer
        list.outcome(301, "/plan/lista.html?v=2") shouldBe redirect("https://plan.example/plan/lista.html?v=2")
        list.outcome(302, "plany/o1.html") shouldBe redirect("https://plan.example/plan/plany/o1.html")
        for (moved in listOf("/", "https://other.example/plan/lista.html", "http://plan.example/plan/lista.html", "/plan/../admin/")) {
            list.outcome(302, moved) shouldBe failure(OptivumError.Moved)
        }
        list.outcome(302, null) shouldBe failure(OptivumError.Unreadable)
        list.outcome(403, null) shouldBe failure(OptivumError.Refused)
        list.outcome(404, null) shouldBe failure(OptivumError.NotPublished)
        list.outcome(429, null) shouldBe failure(OptivumError.Unreachable)
        list.outcome(503, null) shouldBe failure(OptivumError.Unreachable)
        list.outcome(418, null) shouldBe failure(OptivumError.Unreadable)
        // The transport's limit, and the only way to a second request.
        list.maxBytes shouldBe OptivumHTML.maxBytes
        list.following(redirect("https://plan.example/plan/plany/o1.html"))?.url shouldBe "https://plan.example/plan/plany/o1.html"
        list.following(redirect("https://plan.example/admin/")) shouldBe null
        // A plan at the host root: only its own pages, not anywhere on the school's website.
        val root = OptivumRequest.list(OptivumSchool.of("plan.example"))
        for (page in listOf("lista.html?v=2", "index.html", "plany/o3.html", "plany/n2.html")) {
            val target = redirect("https://plan.example/$page")
            expect(root.outcome(302, "/$page") == target && root.outcome(302, page) == target && root.following(target) != null, page)
        }
        for (page in listOf("/", "/admin/", "/login.php", "/plany/", "/plany/x1.html", "/plan/lista.html")) {
            expect(root.outcome(302, page) == failure(OptivumError.Moved) && root.following(redirect("https://plan.example$page")) == null, page)
        }
    }

    // Class list

    @Test fun classListInThreeLayouts() {
        val expected = listOf("1A", "1B", "2A", "2B", "3A/B 3TA/TB").mapIndexed { index, name -> OptivumClassList.Entry(name, index + 1) }
        for (name in listOf("lista.html", "lista-expandable.html", "lista-form.html")) {
            val list = list(text(name))
            list.classes shouldBe expected
            list.entry(named = "2A").number shouldBe 3
        }
        // A frameset start page names the list but lists no class; a school homepage is not Optivum.
        failsWith(OptivumError.NotPublished) { list(text("index.html")) }
        failsWith(OptivumError.NotOptivum) { list(text("not-optivum.html")) }
        failsWith(OptivumError.NotOptivum) { page(text("not-optivum.html")) }
        failsWith(OptivumError.NotOptivum) { list("<html><body>Not Found</body></html>") }
    }

    /** Only `plany/[ons][0-9]{1,5}.html` is a page: no link of a list can send a request anywhere else. */
    @Test fun pathSteeringIsRefused() {
        val hrefs = listOf(
            "../plany/o1.html", "plany/../o1.html", "plany/..%2fo1.html", "plany%2Fo1.html", "plany/o1.html?x=1", "plany/o1.html#a",
            "/plany/o1.html", "./plany/o1.html", "https://evil.example/plany/o1.html", "//evil.example/plany/o1.html",
            "plany/o123456.html", "plany/o01.html", "plany/o0.html", "plany/o.html", "plany/x1.html", "plany/o1.htm", "PLANY/O1.HTML",
            "plany/o1.html/..", "plany/o-1.html", "plany/o1a.html", "plany/o１.html", "javascript:go('plany/o1.html')", " plany/o1.html",
            "plany\\o1.html", "plany/o1.html\u0000",
        )
        val page = "<html><head><meta name=\"description\" content=\"Lista … Plan lekcji Optivum firmy VULCAN\"></head><body><ul>" +
            hrefs.withIndex().joinToString("") { "<li><a href=\"${it.value}\">K${it.index}</a></li>" } +
            "<li><a href=\"plany/o7.html\">OK</a></li><li><a href=\"plany/n2.html\">Teacher</a></li><li><a href=\"plany/s3.html\">Room</a></li></ul></body></html>"
        list(page).classes shouldBe listOf(OptivumClassList.Entry("OK", 7))
        OptivumClassList.page("plany/n12.html") shouldBe OptivumClassList.Companion.Page('n', 12)
        OptivumClassList.page("plany/s99999.html") shouldBe OptivumClassList.Companion.Page('s', 99_999)
        // A character reference is read like a browser would, and the path is built from the number alone.
        list(page.replace("plany/o7.html", "plany&#47;o8.html")).classes shouldBe listOf(OptivumClassList.Entry("OK", 8))
    }

    // Class page

    @Test fun classPageCellsAndDates() {
        val page = page()
        expect(page.className == "2A" && page.days == Weekday.workweek.sorted() && page.unreadable == 0)
        page.rows.map { it.label } shouldBe listOf("0", "1", "2", "3", "4", "5", "6", "7")
        expect(page.rows[0].start == time("07:10") && page.rows[7].end == time("14:25"))
        expect(page.validFrom == date("2027-01-11") && page.validityText == "11 stycznia 2027 r." && page.generated == date("2027-01-08"))
        fun cell(day: Weekday, row: Int) = page.cells.firstOrNull { it.weekday == day && it.row == row }
        cell(Weekday.monday, 1)?.lessons shouldBe listOf(Lesson("matematyka", teacher = "Qa", room = "101"))
        cell(Weekday.monday, 0) shouldBe null
        // Two groups in one cell, with the groups written after the subject inside its span.
        cell(Weekday.wednesday, 2)?.lessons shouldBe listOf(
            Lesson("j.angielski", "1/2", teacher = "Zu", room = "201"), Lesson("j.niemiecki", "2/2", teacher = "Wq", room = "202"),
        )
        // A group across classes without a teacher or room; a group mark outside the span with a "#" code; a plain-text cell.
        cell(Weekday.thursday, 2)?.lessons shouldBe listOf(Lesson("wf dz.", "#w07", "#w07"))
        cell(Weekday.wednesday, 5)?.lessons shouldBe listOf(Lesson("etyka", "2/4", "#e01", room = "B12"))
        cell(Weekday.tuesday, 7)?.lessons shouldBe listOf(Lesson("religia", "r", "#religia-2", room = "11"))
        cell(Weekday.wednesday, 4)?.lessons shouldBe listOf(Lesson("koło matematyczne"))
        // Teacher and room as <span>; a character reference; a cell without "</td>" ends at the next one.
        cell(Weekday.thursday, 5)?.lessons shouldBe listOf(Lesson("edukacja dla bezpieczeństwa", teacher = "Jk", room = "111"))
        cell(Weekday.tuesday, 3)?.lessons?.map { it.subject } shouldBe listOf("chemia")
        cell(Weekday.wednesday, 3)?.lessons?.map { it.subject } shouldBe listOf("geografia")
        // A merged cell over two periods; the row below has one cell less and the days stay right.
        expect(cell(Weekday.friday, 1)?.span == 2 && cell(Weekday.friday, 2) == null && cell(Weekday.thursday, 2) != null)
        OptivumClassPage.splitGroup("tech.sieci-2/2") shouldBe ("tech.sieci" to "2/2")
        OptivumClassPage.splitGroup("e-learning") shouldBe ("e-learning" to null)
        OptivumClassPage.splitGroup("-1/2") shouldBe ("-1/2" to null)
        for ((text, day) in listOf(
            "1.02.2027 r." to "2027-02-01", "5.01.2004" to "2004-01-05", "21 grudnia 2026 r." to "2026-12-21",
            "1 września 2026 zaktualizowany" to "2026-09-01", "3 PAŹDZIERNIKA 2026" to "2026-10-03",
        )) OptivumClassPage.date(text) shouldBe date(day)
        for (text in listOf("", "31.02.2027", "wkrótce", "14.12.26", "14 grudzień 2026")) OptivumClassPage.date(text) shouldBe null
    }

    @Test fun groupsAndWeeklyLessons() {
        val timetable = timetable()
        timetable.divisions.map { it.key } shouldBe listOf("etyka", "informatyka", "j.angielski", "j.niemiecki", "religia", "wf", "wf dz.")
        timetable.divisions.first { it.key == "wf" }.groups shouldBe listOf("1/2", "2/2")
        timetable.divisions.first { it.key == "wf dz." }.groups shouldBe listOf("#w07")
        val (snapshot, leftOut) = timetable.snapshot(school, pupil)
        expect(snapshot.source == "optivum" && snapshot.scope == "plan.example/plan/|class:2A" && snapshot.name == "2A")
        val table = snapshot.timetable!!
        expect(table.periods.map { it.externalID } == listOf("0", "1", "2", "3", "4", "5", "6", "7") && table.days.size == 5 && table.weekCycle == null)
        val ids = table.lessons.map { it.externalID }.toSet()
        // Unmarked lessons always; a marked one only in the chosen group; subjects without a choice are out.
        expect(ids.containsAll(listOf("matematyka||1|1", "j.angielski|1/2|3|2", "religia|r|2|7")))
        expect(ids.none { id -> listOf("j.niemiecki", "etyka", "wf dz.", "wf|2/2").any(id::startsWith) })
        expect(table.lessons.count { it.subjectID == "j.angielski" } == 2 && table.lessons.size == 22)
        val physics = table.lessons.first { it.externalID == "fizyka||5|1" }
        expect(physics.periodID == "1" && physics.span == 2 && physics.teacher == "Qa" && physics.room == "104" && physics.groups == null)
        table.lessons.first { it.subjectID == "religia" }.groups shouldBe "r"
        expect(table.lessons.all { it.periodID != null && it.start == null && it.validity == null })
        // Two whole-class lessons in one period (possibly alternating weeks): both kept, counted for the preview.
        expect(leftOut.sharedPeriod == 2 && leftOut.unplaced == 0 && "plastyka||5|3" in ids && "muzyka||5|3" in ids)
        expect(snapshot.subjects.all { it.externalID == it.name } && snapshot.subjects.size == table.lessons.map { it.subjectID }.toSet().size)
        // Nothing chosen: only whole-class lessons. A group or subject that is gone: ask again. Another class's page: look it up again.
        expect(timetable.lessons(noGroups).all { it.groups == null })
        for (groups in listOf("j.angielski" to "3/2", "łacina" to "1/2", "matematyka" to "1/2")) {
            failsWith(OptivumError.GroupsChanged) { timetable.lessons(noGroups.copy(groups = noGroups.groups + groups)) }
        }
        // A divided subject without an answer is a question, even when nothing is chosen at all.
        for (selection in listOf(pupil.copy(groups = pupil.groups - "etyka"), Selection("2A"))) {
            failsWith(OptivumError.GroupsChanged) { timetable.lessons(selection) }
        }
        failsWith(OptivumError.ClassNotFound) { timetable.lessons(Selection("2B")) }
        // A stored selection is range-checked when read.
        Fixture.roundTrip(Selection, pupil) shouldBe pupil
        expectThrows<DecodingError> { Fixture.decode(Selection, """{"className":""}""") }
    }

    @Test fun rowsWithoutBellTimesKeepTheirOwnTimes() {
        // Period 3 has no number and overlaps period 2: its lessons keep their times; a row without times is left out, counted.
        val text = text("o3.html")
            .changing("<td class=\"nr\">3</td>\n<td class=\"g\"> 9:50-10:35</td>", "<td class=\"nr\"></td>\n<td class=\"g\"> 9:30-10:35</td>")
            .changing("<td class=\"g\">11:40-12:25</td>", "<td class=\"g\">wkrótce</td>")
        val (snapshot, leftOut) = timetable(text).snapshot(school, pupil)
        val table = snapshot.timetable!!
        table.periods.map { it.externalID } shouldBe listOf("0", "1", "2", "4", "6", "7")
        val geography = table.lessons.first { it.subjectID == "geografia" }
        expect(geography.periodID == null && geography.start == time("09:30") && geography.end == time("10:35"))
        expect(leftOut.unplaced == 3 && table.lessons.none { it.subjectID == "historia" })
    }

    // Class numbers move

    /**
     * A new plan version puts a new class before 2A: 2A moves from o3 to o4. The class is found by name, its page gives the same IDs, and the
     * note the student wrote stays. A name that is gone or listed twice asks, and nothing is written.
     */
    @Test fun movedClassNumbersKeepIDsAndNotes() {
        val before = list(text("lista.html")).entry(named = "2A")
        val after = list(text("lista-moved.html")).entry(named = "2A")
        expect(before.number == 3 && after.number == 4)
        OptivumRequest.classPage(school, after).url shouldBe "https://plan.example/plan/plany/o4.html"
        val first = timetable().snapshot(school, pupil).snapshot
        var db = T.apply(T.plan(null, first, T.empty, today = today), T.empty, TestClock())
        val mathID = T.lesson(db, first, "matematyka||1|1")!!.id
        db = db.copy(lessons = db.lessons.withFirst({ it.id == mathID }) { copy(notes = "zeszyt w kratkę") })
        // The same page, now served as o4.
        val second = timetable().snapshot(school, pupil).snapshot
        second shouldBe first
        expect(T.plan(first.keepingUnread(null), second, db, today = today.adding(days = 7)).isEmpty)
        T.lesson(db, first, "matematyka||1|1")!!.notes shouldBe "zeszyt w kratkę"
        // 2A gone from the list, or two classes called 2A: a question for the user, never another class.
        val list = text("lista.html")
        val gone = list.changing("<li><a href=\"plany/o3.html\" target=\"plan\">2A</a></li>", "")
        for (text in listOf(gone, list.changing(">2B<", ">2A<"))) failsWith(OptivumError.ClassNotFound) { list(text).entry(named = "2A") }
        failsWith(OptivumError.ClassNotFound) { list(list).entry(named = "2a") }
        // Names compare with whitespace collapsed, on the list and on the page.
        list(list).entry(named = " 3A/B  3TA/TB ").number shouldBe 5
        timetable().snapshot(school, pupil.copy(className = " 2A ")).snapshot.scope shouldBe "plan.example/plan/|class:2A"
        // The same entry twice (a list and a form on one page) is one class.
        list(list.changing("</ul>", "<li><a href=\"plany/o3.html\">2A</a></li></ul>")).entry(named = "2A").number shouldBe 3
    }

    /**
     * A `#` code is a group the pupil chooses; it is not in the ID, so a new plan version with another code asks once and keeps the lesson (and
     * its note).
     */
    @Test fun codeGroupsAreChosenButNotInIDs() {
        val old = pupil.copy(groups = pupil.groups + ("wf dz." to "#w07"))
        val first = timetable().lessons(old)
        val lesson = first.first { it.subjectID == "wf dz." }
        expect(lesson.externalID == "wf dz.|#|4|2" && lesson.groups == "#w07")
        val next = timetable(text("o3.html").changing("#w07", "#w09"))
        failsWith(OptivumError.GroupsChanged) { next.lessons(old) }
        val second = next.lessons(pupil.copy(groups = pupil.groups + ("wf dz." to "#w09")))
        second.map { it.externalID } shouldBe first.map { it.externalID }
        second.first { it.subjectID == "wf dz." }.groups shouldBe "#w09"
    }

    /** A subject that was whole-class and is split in a new plan version asks: its lessons are never silently dropped. */
    @Test fun aSubjectSplitLaterAsks() {
        val split = timetable(text("o3.html").changing("<span class=\"p\">historia</span>", "<span class=\"p\">historia-1/2</span>"))
        failsWith(OptivumError.GroupsChanged) { split.lessons() }
        expect(split.lessons(pupil.copy(groups = pupil.groups + ("historia" to "1/2"))).any { it.externalID == "historia|1/2|1|5" })
    }

    /**
     * Same-slot twins are counted in page order: a new room does not swap their IDs. A two-period lesson that meets another in its second
     * period is a shared period too.
     */
    @Test fun twinsKeepIDsAndSecondPeriodsAreShared() {
        val math = "<span class=\"p\">matematyka</span> <a href=\"n2.html\" class=\"n\">Qa</a> <a href=\"s1.html\" class=\"s\">"
        val next = "</a></td>\n<td class=\"l\"><span class=\"p\">fizyka</span>"
        val twins = text("o3.html").changing("<td class=\"l\">${math}101$next", "<td class=\"l\">${math}101</a><br>${math}204$next")
        fun rooms(text: String) = timetable(text).lessons().filter { it.externalID.startsWith("matematyka||1|1") }.associate { it.externalID to it.room }
        rooms(twins) shouldBe mapOf("matematyka||1|1" to "101", "matematyka||1|1|1" to "204")
        rooms(twins.changing("101</a><br>", "305</a><br>")) shouldBe mapOf("matematyka||1|1" to "305", "matematyka||1|1|1" to "204")
        val page = page().let { it.copy(cells = it.cells + OptivumClassPage.Cell(Weekday.friday, 2, 1, listOf(Lesson("muzyka")))) }
        OptivumTimetable(page).snapshot(school, pupil).leftOut.sharedPeriod shouldBe 4
    }

    // Planner

    @Test fun plannerRoundTripAcrossSummerTime() {
        val first = timetable().snapshot(school, pupil).snapshot
        val id = T.timetableID(first)
        val clock = TestClock()
        var db = T.apply(T.plan(null, first, T.empty, today = today), T.empty, clock)
        T.errors(db) shouldBe emptyList()
        var resolver = ScheduleResolver.of(db, id, context)!!
        fun entries(day: String) = resolver.day(date(day)).entries
        fun names(day: String) = entries(day).map { "${it.startTime} ${it.subject.name}" }
        names("2027-01-11") shouldBe listOf("08:00 matematyka", "08:55 matematyka", "09:50 j.polski", "10:45 j.angielski", "11:40 historia", "12:45 wf")
        names("2027-01-15").sorted() shouldBe listOf("08:00 fizyka", "09:50 muzyka", "09:50 plastyka", "11:40 chemia")
        entries("2027-01-15").first().let { it.startTime to it.endTime } shouldBe (time("08:00") to time("09:40"))
        // Summer time starts on Sunday 28 March 2027 in Poland: 8:00 stays 8:00 local (7:00 UTC before, 6:00 UTC after).
        entries("2027-03-22").first().start shouldBe Fixture.utc("2027-03-22", "07:00")
        entries("2027-03-29").first().start shouldBe Fixture.utc("2027-03-29", "06:00")
        val mathID = T.lesson(db, first, "matematyka||1|1")!!.id
        db = db.copy(lessons = db.lessons.withFirst({ it.id == mathID }) { copy(notes = "zeszyt w kratkę") })
        // A week later the school moves Monday's first lesson to room 204.
        val later = today.adding(days = 7)
        val moved = text("o3.html").changing("101</a></td>\n<td class=\"l\"><span class=\"p\">fizyka</span>", "204</a></td>\n<td class=\"l\"><span class=\"p\">fizyka</span>")
        val second = timetable(moved).snapshot(school, pupil).snapshot
        val previous = first.keepingUnread(null)
        db = T.apply(T.plan(previous, second, db, today = later), db, clock)
        T.errors(db) shouldBe emptyList()
        val math = db.lessons.first { it.id == mathID }
        expect(math.room == "204" && math.notes == "zeszyt w kratkę" && !math.isDeleted)
        resolver = ScheduleResolver.of(db, id, context)!!
        entries("2027-01-25").first().room shouldBe "204"
        // The same answer again changes nothing.
        val stored = second.keepingUnread(previous)
        expect(T.plan(stored, second, db, today = later).isEmpty)
        // A page with only Monday left is refused until the user confirms; nothing is deleted.
        val thin = OptivumTimetable(page(moved).let { page -> page.copy(cells = page.cells.filter { it.weekday == Weekday.monday }) })
        // (Groups of the lost days are gone too: with the pupil's choice the core already asks again.)
        failsWith(OptivumError.GroupsChanged) { thin.snapshot(school, pupil) }
        val mondayOnly = thin.snapshot(school, Selection("2A", mapOf("j.angielski" to "1/2", "wf" to "1/2", "j.niemiecki" to ""))).snapshot
        failsWith(SchoolSyncError.SuspiciousAnswer) { T.plan(stored, mondayOnly, db, today = later) }
    }

    /**
     * Every message the core can give has an English value and all 12 translations in the catalog (needs_review until a native speaker checks
     * them).
     */
    @Test fun messagesAreInTheCatalog() {
        val strings = TabulaJSON.parse(RepositoryFile.file("Resources/Localizable.xcstrings").readBytes(), strict = false)["strings"]!!
        val keys = OptivumError.allCases.map { it.l10nKey } + OptivumNotice.entries.map { it.l10nKey }
        keys.toSet().size shouldBe keys.size
        for (key in keys) {
            val languages = (strings[key]?.get("localizations") as? JSONValue.Object)?.members.orEmpty().keys.sorted()
            languages shouldBe listOf("cs", "de", "en", "fr", "hu", "ja", "pl", "ro", "sk", "sr", "sr-Latn", "uk", "zh-Hans")
        }
    }
}

package sk.simondev.tabula.core.edupage

import java.net.URLDecoder
import java.time.Duration
import java.util.Base64
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTimeout
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.Executable
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.edupage.EduPageBase.Selection
import sk.simondev.tabula.core.edupage.EduPageBase.WeekAnchor
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.support.TabulaJSON

/**
 * SCHOOL_SYNC §3: school input, requests, the published/private decision, the base timetable, dated changes and week A. Fixtures in
 * Tests/Fixtures/edupage are cut down from public answers and anonymised (invented school, class, teacher, room and subject names and IDs).
 */
class EduPageTimetableTests {
    private val school = EduPageSchool.of("school-a")
    private val today = date("2026-12-14")

    private fun fixture(name: String) = java.io.File(Golden.fixtures, "edupage/$name.json").readBytes()
    private fun json(value: Any) = Fixture.json(value).toByteArray()
    private fun row(vararg fields: Pair<String, Any>) = mapOf(*fields)

    /** A base answer from tables. */
    private fun base(vararg tables: Pair<String, List<Map<String, Any>>>): ByteArray =
        json(row("r" to row("dbiAccessorRes" to row("tables" to tables.map { row("id" to it.first, "data_rows" to it.second) }))))

    private val periods = listOf(
        row("id" to "1", "period" to "1", "name" to "1.", "starttime" to "8:00", "endtime" to "8:45"),
        row("id" to "2", "period" to "2", "name" to "2.", "starttime" to "08:55", "endtime" to "09:40"),
        row("id" to "3", "period" to "3", "name" to "3.", "starttime" to "09:50", "endtime" to "10:35"),
    )

    /** The [pick]-th group of every division of a class, as a selection stores it. */
    private fun groups(base: EduPageBase, classID: String, pick: Int): Map<String, String> =
        base.divisionKeys(classID).mapNotNull { (division, key) -> division.groups.getOrNull(pick)?.let { key to it.name } }.toMap()

    private fun EduPageBase.read(selection: Selection, on: LocalDate = today) = snapshot(school, selection, on).snapshot
    private val SchoolSnapshot.lessons get() = timetable!!.lessons

    /** Point 4: groups are stored per division; equal names in two divisions do not mix; a group that is gone is asked again. */
    @Test fun groupsArePerDivisionAndAGoneGroupAsksAgain() {
        fun version(groupName: String) = EduPageBase.read(
            base(
                "periods" to periods, "classes" to listOf(row("id" to "7", "name" to "2.B")),
                "groups" to listOf(
                    row("id" to "a1", "name" to "Group 1", "classid" to "7"), row("id" to "a2", "name" to "Group 2", "classid" to "7"),
                    row("id" to "b1", "name" to groupName, "classid" to "7"), row("id" to "b2", "name" to "Group 2", "classid" to "7"),
                ),
                "divisions" to listOf(row("id" to "A", "classid" to "7", "groupids" to listOf("a1", "a2")), row("id" to "B", "classid" to "7", "groupids" to listOf("b1", "b2"))),
                "subjects" to listOf(row("id" to "m", "name" to "Maths"), row("id" to "e", "name" to "English")),
                "lessons" to listOf(
                    row("id" to "L1", "subjectid" to "m", "classids" to listOf("7"), "groupids" to listOf("a1")),
                    row("id" to "L2", "subjectid" to "e", "classids" to listOf("7"), "groupids" to listOf("b2")),
                ),
                "cards" to listOf(row("id" to "x", "lessonid" to "L1", "period" to "1", "days" to "1"), row("id" to "y", "lessonid" to "L2", "period" to "2", "days" to "1")),
            ),
        )
        val base = version("Group 1")
        base.divisionKeys("7").map { it.key } shouldBe listOf("Group 1|Group 2#Maths", "Group 1|Group 2#English")
        // Group 1 in the first division, Group 2 in the second: Maths (a1) and English (b2), not a2 or b1.
        val selection = Selection("2.B", mapOf("Group 1|Group 2#Maths" to "Group 1", "Group 1|Group 2#English" to "Group 2"))
        base.read(selection).lessons.map { it.subjectID }.sorted() shouldBe listOf("English", "Maths")
        val renamed = version("Group 3")
        failsWith(EduPageError.GroupsChanged) { renamed.read(selection) }
        failsWith(EduPageError.GroupsChanged) { renamed.check(selection) }
    }

    /**
     * Two divisions with the same group names, swapped in the next answer: the user keeps their own groups (the key names the division's subjects,
     * not its place). Twins with the same subjects too cannot be told apart: they are taken by order (a swap would mix them, documented), never
     * asked again for good; the same choice in both is safe from a swap.
     */
    @Test fun swappedDivisionsWithTheSameNamesKeepTheGroups() {
        fun version(isSwapped: Boolean, secondSubject: String = "e"): EduPageBase {
            val divisions = listOf(row("id" to "A", "classid" to "7", "groupids" to listOf("a1", "a2")), row("id" to "B", "classid" to "7", "groupids" to listOf("b1", "b2")))
            return EduPageBase.read(
                base(
                    "periods" to periods, "classes" to listOf(row("id" to "7", "name" to "2.B")),
                    "groups" to listOf("a1" to 1, "a2" to 2, "b1" to 1, "b2" to 2).map { (id, number) -> row("id" to id, "name" to "Group $number", "classid" to "7") },
                    "divisions" to if (isSwapped) divisions.reversed() else divisions,
                    "subjects" to listOf(row("id" to "m", "name" to "Maths"), row("id" to "e", "name" to "English")),
                    "lessons" to listOf(
                        row("id" to "L1", "subjectid" to "m", "classids" to listOf("7"), "groupids" to listOf("a1")),
                        row("id" to "L2", "subjectid" to secondSubject, "classids" to listOf("7"), "groupids" to listOf("b2")),
                    ),
                    "cards" to listOf(row("id" to "x", "lessonid" to "L1", "period" to "1", "days" to "1"), row("id" to "y", "lessonid" to "L2", "period" to "2", "days" to "1")),
                ),
            )
        }
        fun select(base: EduPageBase, first: String, second: String): Selection {
            val keys = base.divisionKeys("7").map { it.key }
            keys.toSet().size shouldBe 2
            return Selection("2.B", mapOf(keys[0] to first, keys[1] to second))
        }
        // Group 1 in the Maths division (a1), Group 2 in the English one (b2).
        val selection = select(version(false), "Group 1", "Group 2")
        for (isSwapped in listOf(false, true)) version(isSwapped).read(selection).lessons.map { it.subjectID }.sorted() shouldBe listOf("English", "Maths")
        // Never asked again for good: twins are taken by order ("#2"), a choice that differs between them included.
        val twins = version(false, "m")
        twins.read(select(twins, "Group 1", "Group 2")).lessons.size shouldBe 2
        val same = select(twins, "Group 1", "Group 1")
        twins.read(same) shouldBe version(true, "m").read(same)
    }

    // School input

    @Test fun schoolInput() {
        for (input in listOf(
            "school-a", " School-A ", "school-a.edupage.org", "https://school-a.edupage.org/timetable/?x=1", "SCHOOL-A.EDUPAGE.ORG.",
            "school-a.edupage.org:443/login", "http://user@school-a.edupage.org",
        )) EduPageSchool.of(input).subdomain shouldBe "school-a"
        for (input in listOf(
            "", "www", "portal.edupage.org", "login", "help", "school a", "school.example.com", "a.b.edupage.org", "school_a", "škola", "a".repeat(64),
            "static", "cloud-3", "login7.edupage.org", "STATIC2", "demo", "edupage", // EduPage's own services
            "https://evil.org/school-a.edupage.org", "school-a.edupage.org.evil.org", "ѕchool-a", // Cyrillic look-alike
        )) failsWith(EduPageError.InvalidSchool) { EduPageSchool.of(input) }
        school.host shouldBe "school-a.edupage.org"
        // Before every request and for redirects: https, exactly this host, no user, port or fragment.
        listOf("https://school-a.edupage.org/timetable/", "https://SCHOOL-A.edupage.org/x?y=1").filterNot(school::owns) shouldBe emptyList()
        listOf(
            "http://school-a.edupage.org/", "https://school-a.edupage.org.evil.example/", "https://evil.example/#.edupage.org", "https://user@school-a.edupage.org/",
            "https://school-a.edupage.org:8443/", "https://school-a.edupage.org/#x", "https://school-b.edupage.org/", "https://xn--school-a-9ta.edupage.org/",
            "https://evil.example\\@school-a.edupage.org/", "https://school-a.edupage.org\\.evil.example/", "", "/login/",
        ).filter(school::owns) shouldBe emptyList()
    }

    // Requests

    @Test fun requestsCarryNoNetworkingAndEscapeEverything() {
        fun EduPageRequest.text() = String(body!!.bytes)
        EduPageRequest.timetablePage.let { it.method to it.path } shouldBe (EduPageRequest.Method.GET to "/timetable/")
        val list = EduPageRequest.timetableList(2026)
        list.let { it.method to it.path } shouldBe (EduPageRequest.Method.POST to "/timetable/server/ttviewer.js?__func=getTTViewerData")
        list.text() shouldBe """{"__args":[null,2026],"__gsh":"00000000"}"""
        EduPageRequest.timetable("28\"0").text() shouldBe """{"__args":[null,"28\"0"],"__gsh":"00000000"}"""
        val args = (TabulaJSON.parse(EduPageRequest.dated(2026, date("2026-12-14"), date("2026-12-20"), "-25").body!!.bytes)["__args"] as JSONValue.Array).items
        args[0] shouldBe JSONValue.Null
        listOf("datefrom", "id", "table").map { args[1][it]?.stringValue } shouldBe listOf("2026-12-14", "-25", "classes")
        val login = EduPageRequest.mobileLogin(school, "pupil@x.sk", EduPageSecret("p&ss=wörd+"))
        login.path shouldBe "/login/mauth"
        expect(login.text().startsWith("m=pupil%40x.sk&h=p%26ss%3Dw%C3%B6rd%2B&edupage=school-a&fromEdupage=school-a&"))
        expect("mobileLogin=1" in login.text() && "version=2020.0.18" in login.text())
        expect(login.headers["Content-Type"]!!.startsWith("application/x-www-form-urlencoded"))
        val web = EduPageRequest.webLogin(school, "a\nb", EduPageSecret("x\"y"), EduPageSecret("t"))
        web.path shouldBe "/login/?cmd=MainLogin&akcia=login"
        expect("""rpcparams={"username":"a\nb","password":"x\"y","userToken":"t"""" in URLDecoder.decode(web.text(), "UTF-8"))
        EduPageRequest.switchChild("12&3").path shouldBe "/login/switchchild?studentid=12%263"
        EduPageRequest.grades("P2").path shouldBe "/znamky/?barNoSkin=1&nadobdobie=P2"
        EduPageRequest.homework(today, today.adding(days = 13)).path shouldBe "/exam/?datefrom=2026-12-14&dateto=2026-12-27"
        expect(EduPageRequest.twoFactorComplete(EduPageSecret("s")).path.endsWith("akcia=login"))
        // A request prints without body or query (the password, IDs and dates stay out of logs).
        login.toString() shouldBe "POST /login/mauth"
        list.url(school) shouldBe "https://school-a.edupage.org/timetable/server/ttviewer.js?__func=getTTViewerData"
        EduPageTimetableList.schoolYear(date("2027-01-10")) shouldBe 2026
        EduPageTimetableList.schoolYear(date("2026-08-20")) shouldBe 2026
    }

    // Published, private, nothing

    @Test fun publishedPrivateOrNothing() {
        fun EduPageTimetableList.number(today: LocalDate) = (availability(today) as? EduPageTimetableList.Availability.Published)?.entry?.number
        val published = EduPageTimetableList.read(fixture("school-a-list"))
        published.number(today) shouldBe "280"
        expect(published.datedAllowed)
        EduPageTimetableList.read(fixture("private-list")).availability(today) shouldBe EduPageTimetableList.Availability.SignInRequired
        EduPageTimetableList.read(fixture("hidden-list")).availability(today) shouldBe EduPageTimetableList.Availability.NothingPublished
        val university = EduPageTimetableList.read(fixture("university-list"))
        expect(!university.datedAllowed)
        university.number(today) shouldBe "25"
        // Without a visible default: the latest started, else the next one.
        fun list(rows: List<Map<String, Any>>, defaultNumber: String = "") =
            EduPageTimetableList.read(json(row("r" to row("regular" to row("default_num" to defaultNumber, "timetables" to rows)))))
        val rows = listOf(
            row("tt_num" to 1, "datefrom" to "2026-09-01", "hidden" to false), row("tt_num" to "2", "datefrom" to "2026-12-01", "hidden" to "0"),
            row("tt_num" to "3", "datefrom" to "2027-02-01", "hidden" to false), row("tt_num" to "4", "datefrom" to "2026-12-10", "hidden" to true),
        )
        list(rows, "4").number(today) shouldBe "2"
        list(rows).number(date("2026-01-01")) shouldBe "1"
        list(rows.takeLast(2)).number(today) shouldBe "3"
        failsWith(EduPageError.Unreadable) { EduPageTimetableList.read("<html>login</html>".toByteArray()) }
    }

    // Base timetable (fixture)

    @Test fun schoolFixtureClassGroupsAndPeriods() {
        val base = EduPageBase.read(fixture("school-a-tt"))
        base.classes.map { it.name } shouldBe listOf("1.A", "1.B")
        // Period key "0" is named "1" at this school: key and label differ.
        base.periods.first().let { it.key to it.label } shouldBe ("0" to "1")
        base.periods.size shouldBe 10
        base.divisions("c1").map { division -> division.groups.map { it.name } } shouldBe listOf(
            listOf("1.skupina", "2.skupina"), listOf("1.sk-etv", "2.sk-etv"), listOf("etv", "nbv1", "nbv2"), listOf("ch 1", "ch 2", "d"), listOf("etv1", "etv2"),
        )
        val (a, leftOut) = base.snapshot(school, Selection("1.A", groups(base, "c1", 0)), today)
        val b = base.read(Selection("1.A", groups(base, "c1", 1)))
        leftOut shouldBe EduPageBase.LeftOut()
        a.lessons.size shouldBe 31
        base.read(Selection("1.A")).lessons.size shouldBe 18
        assertNotEquals(a.lessons, b.lessons) // groups of the same division
        a.timetable!!.let { it.weekCycle to it.days } shouldBe (null to Weekday.workweek)
        expect(a.lessons.any { it.span == 3 } && a.lessons.any { it.span == 2 })
        listOf(a.scope, a.source, a.name) shouldBe listOf("school-a|class:1.A", "edupage", "1.A")
        // Keys come from content (subject name, groups, day, period, weeks), never from EduPage's numbers.
        expect(a.lessons.all { it.externalID.startsWith(it.subjectID + "|") })
        a.lessons.map { it.externalID }.toSet().size shouldBe a.lessons.size
        a.subjects.map { it.externalID } shouldBe a.subjects.map { it.name }
        // A lesson for both classes is in both.
        val other = base.read(Selection("1.B", groups(base, "c2", 0)))
        expect(a.lessons.map { it.externalID }.intersect(other.lessons.map { it.externalID }.toSet()).isNotEmpty())
        failsWith(EduPageError.ClassNotFound) { base.read(Selection("zz")) }
        expect(a.subjects.all { it.name.startsWith("Subject ") })
    }

    @Test fun universityStudyGroup() {
        val base = EduPageBase.read(fixture("university-tt"))
        val group = base.classes.first()
        base.weeks.size shouldBe 5 // five named weeks, every card in all of them: no cycle
        expect(base.divisions(group.id).isNotEmpty())
        val (snapshot, leftOut) = base.snapshot(school, Selection(group.name, groups(base, group.id, 0)), today)
        expect(snapshot.timetable!!.weekCycle == null && leftOut.unsupportedWeeks == 0)
        snapshot.lessons.size shouldBe 11
        snapshot.timetable.periods.first().label shouldBe "8:25"
        expect(!base.needsWeekCycle(Selection(group.name), today))
    }

    /** Fixture → snapshot → plan → database: the timetable shows the base week and the dated changes. */
    @Test fun endToEndIntoTheDatabase() {
        val base = EduPageBase.read(fixture("school-a-tt"))
        val dated = EduPageDated.read(fixture("school-a-cur"))
        val selection = Selection("1.A", groups(base, "c1", 0))
        base.detectWeek(listOf(dated), selection, today) shouldBe WeekDetection.NotNeeded
        val (current, unreadable) = base.addingChanges(listOf(dated), base.read(selection), selection, LocalDateRange(today, today.adding(days = 13)))
        val changes = current.changes!!.items
        unreadable shouldBe 0
        changes.count { it.kind == SchoolChange.Kind.modify } shouldBe 7
        // Tuesday: the school ends early, so the last three lessons are cancelled.
        changes.filter { it.kind == SchoolChange.Kind.cancel }.map { it.date } shouldBe List(3) { date("2026-12-15") }
        // The next week has no items at all (not published): no change there.
        expect(changes.all { it.date <= date("2026-12-18") })
        val db = T.sync(null, current, T.empty, TestClock())
        val resolver = T.resolver(db, current)
        resolver.day(date("2026-12-15")).entries.count { it.status == ResolvedLesson.Status.cancelled } shouldBe 3
        // The resolved Monday equals the dated Monday of the user's groups.
        val names = base.groupNames(base.resolve(selection))
        val mondayItems = dated.items.filter { item -> item.date == today && item.kind == EduPageDated.Kind.lesson && item.groupNames.any { it in names } }
        val resolved = resolver.day(today).entries.filter { it.status != ResolvedLesson.Status.cancelled }
        resolved.size shouldBe mondayItems.size
        resolved.map { it.startTime }.toSet() shouldBe mondayItems.mapNotNull { it.start }.toSet()
        // Applying the same answer again changes nothing.
        expect(T.plan(current, current, db).isEmpty)
    }

    // Masks, cycles, terms (hand-written)

    private fun smallBase(weeks: List<String>, cards: List<Map<String, Any>>, terms: Int = 1) = EduPageBase.read(
        base(
            "periods" to periods, "days" to List(5) { row("id" to "$it", "name" to "D$it") },
            "weeks" to weeks.mapIndexed { index, name -> row("id" to "$index", "name" to "Week $name", "short" to name) },
            "terms" to List(terms) { row("id" to "$it", "name" to "Term ${it + 1}") }, "classes" to listOf(row("id" to 7, "name" to "2.B")),
            "groups" to listOf(row("id" to "*1", "name" to "Whole", "classid" to 7, "entireclass" to true)),
            "subjects" to listOf(row("id" to "m", "name" to "Maths", "short" to "M"), row("id" to "p", "name" to "Physics")),
            "teachers" to listOf(row("id" to "t", "short" to "TT")), "classrooms" to listOf(row("id" to "r", "name" to "Lab", "short" to "L")),
            "lessons" to listOf(
                row("id" to "L1", "subjectid" to "m", "classids" to listOf(7), "teacherids" to listOf("t"), "durationperiods" to 1, "terms" to "1"),
                row("id" to "L2", "subjectid" to "p", "classids" to listOf("7"), "durationperiods" to "9", "terms" to "01"),
            ),
            "cards" to cards,
        ),
    )

    private fun card(id: String, lesson: String, period: String, days: String, weeks: String? = null, vararg more: Pair<String, Any>) =
        row("id" to id, "lessonid" to lesson, "period" to period, "days" to days, *more) + if (weeks == null) emptyMap() else mapOf("weeks" to weeks)

    @Test fun masksOfOtherLengthsAndWeekCycles() {
        val base = smallBase(
            listOf("A", "B"),
            listOf(
                card("a", "L1", "1", "0100000", "10", "classroomids" to listOf("r")), // 7-day mask, week A
                card("b", "L1", "2", "01", "011"), // longer mask than weeks: B only
                card("c", "L1", "1", "1", ""), // empty: every week
                card("d", "L1", "3", "00100", "11"), // all weeks
                card("e", "L1", "1", "00000", "1"), // no day: unplaced
                card("f", "L1", "9", "00010", "1"), // unknown period: unplaced
                card("g", "L1", "1", "00010", "00"), // no week: unplaced
                card("h", "L2", "2", "10100", "11"), // two days, span 9 cut to 2
                card("j", "L2", "3", "00001", "1"), // shorter mask: missing weeks are off (A only)
                card("i", "missing", "1", "1"),
            ),
        )
        base.periods.map { it.start.isoString } shouldBe listOf("08:00", "08:55", "09:50")
        expect(base.needsWeekCycle(Selection("2.B"), today))
        val (snapshot, leftOut) = base.snapshot(school, Selection("2.B", weekAnchor = WeekAnchor(date("2027-01-13"), 2)), today)
        val lessons = snapshot.lessons
        leftOut.unplaced shouldBe 3
        // Subject, groups, day, period, weeks: the same lessons get the same keys in every timetable version.
        lessons.map { it.externalID } shouldBe
            listOf("Maths||1|1|*", "Maths||2|1|1", "Maths||2|2|2", "Maths||3|3|*", "Physics||1|2|*", "Physics||3|2|*", "Physics||5|3|1")
        lessons.map { it.cycleWeeks } shouldBe listOf(null, setOf(1), setOf(2), null, null, null, setOf(1))
        lessons[1].let { listOf(it.weekday, it.room, it.teacher) } shouldBe listOf(Weekday.tuesday, "Lab", "TT")
        expect(lessons[4].span == 2 && lessons[4].weekday == Weekday.monday && lessons[5].weekday == Weekday.wednesday)
        snapshot.timetable!!.weekCycle shouldBe SchoolWeekCycle(2, listOf("A", "B"), date("2027-01-11"), 2)
        // Seven weeks cannot be a cycle: lessons in only some weeks are left out, every-week ones stay.
        val long = smallBase(listOf("1", "2", "3", "4", "5", "6", "7"), listOf(card("a", "L1", "1", "1", "1000000"), card("b", "L1", "2", "1", "1111111")))
        val (longSnapshot, longLeft) = long.snapshot(school, Selection("2.B"), today)
        longLeft.unsupportedWeeks shouldBe 1
        longSnapshot.lessons.map { it.externalID } shouldBe listOf("Maths||1|2|*")
        longSnapshot.timetable!!.weekCycle shouldBe null
    }

    @Test fun termsFilterLessons() {
        val base = smallBase(listOf("A"), listOf(card("a", "L1", "1", "1"), card("b", "L2", "2", "1")), terms = 2)
        fun ids(term: Int?, on: LocalDate = today) = base.read(Selection("2.B", term = term), on).lessons.map { it.externalID }
        ids(0) shouldBe listOf("Maths||1|1|*")
        ids(1) shouldBe listOf("Physics||1|2|*")
        // Without a pick the half-year follows the date.
        ids(null) shouldBe listOf("Maths||1|1|*")
        ids(null, date("2027-03-01")) shouldBe listOf("Physics||1|2|*")
    }

    /**
     * B1: EduPage numbers classes, groups, lessons and cards anew in a new timetable version. The same timetable with every number changed gives the
     * same snapshot, so a refresh changes nothing and the user's notes stay on their lessons.
     */
    @Test fun renumberedVersionGivesTheSameSnapshot() {
        fun version(p: String) = EduPageBase.read(
            base(
                "periods" to periods, "classes" to listOf(row("id" to "${p}7", "name" to "2.B"), row("id" to "${p}8", "name" to "2.C")),
                "groups" to listOf(
                    row("id" to "${p}g0", "name" to "Whole", "classid" to "${p}7", "entireclass" to true),
                    row("id" to "${p}g1", "name" to "Group 1", "classid" to "${p}7"), row("id" to "${p}g2", "name" to "Group 2", "classid" to "${p}7"),
                ),
                "divisions" to listOf(row("id" to "${p}d", "classid" to "${p}7", "groupids" to listOf("${p}g1", "${p}g2"))),
                "subjects" to listOf(row("id" to "${p}m", "name" to "Maths"), row("id" to "${p}p", "name" to "Physics")),
                "lessons" to listOf(
                    row("id" to "${p}L1", "subjectid" to "${p}m", "classids" to listOf("${p}7"), "groupids" to listOf("${p}g1")),
                    row("id" to "${p}L2", "subjectid" to "${p}p", "classids" to listOf("${p}7", "${p}8")),
                ),
                "cards" to listOf(card("${p}a", "${p}L1", "1", "1"), card("${p}b", "${p}L2", "2", "1"), card("${p}c", "${p}L2", "2", "01")),
            ),
        )
        val selection = Selection("2.B", mapOf("Group 1|Group 2" to "Group 1"))
        val old = version("*").read(selection)
        val new = version("-9").read(selection)
        old shouldBe new
        old.lessons.size shouldBe 3
        val db = T.sync(null, old, T.empty, TestClock())
        expect(T.plan(old, new, db.copy(lessons = db.lessons.with(0) { copy(notes = "bring compass") })).isEmpty)
    }

    /** H2: a large school (8000 cards) is read in reasonable time (divisions are found once per read, not per card). */
    @Test fun largeTimetableIsFast() {
        val answer = base(
            "periods" to periods, "classes" to List(20) { row("id" to "c$it", "name" to "Class $it") },
            "groups" to List(40) { row("id" to "g$it", "name" to "Group ${it % 2}", "classid" to "c${it / 2}") },
            "divisions" to List(20) { row("id" to "d$it", "classid" to "c$it", "groupids" to listOf("g${it * 2}", "g${it * 2 + 1}")) },
            "subjects" to List(30) { row("id" to "s$it", "name" to "Subject $it") },
            "lessons" to List(4000) { row("id" to "l$it", "subjectid" to "s${it % 30}", "classids" to listOf("c${it % 20}"), "groupids" to listOf("g${it % 40}")) },
            "cards" to List(8000) { card("k$it", "l${it % 4000}", "${it % 3 + 1}", "1") },
        )
        assertTimeout(Duration.ofSeconds(10), Executable {
            expect(EduPageBase.read(answer).read(Selection("Class 0", mapOf("Group 0|Group 1" to "Group 0"))).lessons.isNotEmpty())
        })
    }

    /**
     * A hostile answer: 20 000 cards of one lesson with 20 000 group IDs and a 20 000-position term mask, 20 000 weeks, 5 000 divisions with the
     * same names. Work is linear in the answer, not in cards × lesson size.
     */
    @Test fun hostileAnswerIsLinear() {
        val count = 20_000
        val answer = base(
            "periods" to periods, "weeks" to List(count) { row("id" to "w$it", "name" to "W$it") }, "terms" to listOf(row("id" to "0", "name" to "T1"), row("id" to "1", "name" to "T2")),
            "classes" to listOf(row("id" to "7", "name" to "2.B")),
            "groups" to listOf(row("id" to "a", "name" to "A", "classid" to "7"), row("id" to "b", "name" to "B", "classid" to "7")),
            "divisions" to List(5_000) { row("id" to "d$it", "classid" to "7", "groupids" to listOf("a", "b")) },
            "subjects" to listOf(row("id" to "m", "name" to "Maths")), "teachers" to listOf(row("id" to "t", "short" to "TT")),
            "lessons" to listOf(
                row("id" to "L", "subjectid" to "m", "classids" to listOf("7"), "groupids" to List(count) { "x$it" }, "teacherids" to List(count) { "t" }, "terms" to "1".repeat(count)),
            ),
            "cards" to List(count) { row("id" to "k$it", "lessonid" to "L", "period" to "1", "days" to "1", "weeks" to "1") },
        )
        assertTimeout(Duration.ofSeconds(10), Executable { EduPageBase.read(answer).read(Selection("2.B", term = 0)) })
    }

    /** One lesson of the class with very many teachers and very many cards: the names are joined once, not per card. */
    @Test fun aHostileLessonCostsLinearTime() {
        val ids = List(100_000) { "t" }
        val answer = base(
            "periods" to periods, "classes" to listOf(row("id" to "7", "name" to "2.B")), "subjects" to listOf(row("id" to "m", "name" to "Maths")),
            "teachers" to listOf(row("id" to "t", "short" to "T")),
            "lessons" to listOf(row("id" to "L", "subjectid" to "m", "classids" to listOf("7"), "teacherids" to ids)), "cards" to List(20_000) { card("k$it", "L", "1", "1") },
        )
        assertTimeout(Duration.ofSeconds(10), Executable { EduPageBase.read(answer).read(Selection("2.B")).lessons.size shouldBe 2000 })
    }

    // Week A

    private fun dated(vararg items: Map<String, Any>) = listOf(EduPageDated.read(json(row("r" to row("ttitems" to items.asList())))))

    private fun item(date: String, period: String, subject: String, vararg extra: Pair<String, Any>) =
        row("type" to "card", "date" to date, "uniperiod" to period, "subjectid" to subject, "classids" to listOf("7"), "groupnames" to listOf(""), "teacherids" to listOf("t")) + extra

    private val alternating = smallBase(listOf("A", "B"), listOf(card("a", "L1", "1", "1", "10"), card("b", "L2", "1", "1", "01")))

    @Test fun weekADetection() {
        val selection = Selection("2.B")
        // Monday 2027-01-11 has Physics (week B), the next Monday Maths (week A): consistent.
        val both = dated(item("2027-01-11", "1", "p"), item("2027-01-18", "1", "m"))
        alternating.detectWeek(both, selection, today) shouldBe WeekDetection.Found(WeekAnchor(date("2027-01-11"), 2))
        // The same subject both weeks contradicts the cycle; nothing dated says nothing.
        alternating.detectWeek(dated(item("2027-01-11", "1", "p"), item("2027-01-18", "1", "p")), selection, today) shouldBe WeekDetection.Unclear
        alternating.detectWeek(dated(), selection, today) shouldBe WeekDetection.Unclear
        smallBase(listOf("A"), listOf(card("a", "L1", "1", "1"))).detectWeek(both, selection, today) shouldBe WeekDetection.NotNeeded
    }

    /** "date subjects" of each of [dates]. */
    private fun shown(db: TabulaDatabase, snapshot: SchoolSnapshot, vararg dates: String): List<String> =
        T.resolver(db, snapshot).let { resolver -> dates.map { "$it " + T.names(resolver, date(it)).joinToString(",") } }

    /**
     * 2026 has 53 ISO weeks: a school that goes by the printed week number has week A in W53 and again in W01. Counting on contradicts that, the week
     * number explains it, so the cycle switches to odd/even calendar weeks.
     */
    @Test fun weekCycleAcrossTheISOWeek53() {
        // Connecting across the year boundary: the weeks fit the printed week number only, so the cycle goes by it.
        val dated = dated(item("2026-12-21", "1", "p"), item("2026-12-28", "1", "m"), item("2027-01-04", "1", "m"))
        alternating.detectWeek(dated, Selection("2.B"), today) shouldBe WeekDetection.Found(WeekAnchor(date("2026-12-21"), 2, isoWeekParityOffset = 0))
        val selection = alternating.refreshed(Selection("2.B"), dated, today)
        Fixture.roundTrip(Selection, selection) shouldBe selection
        val snapshot = alternating.read(selection)
        snapshot.timetable!!.weekCycle?.anchor shouldBe WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.strict, 0)
        val db = T.sync(null, snapshot, T.empty, TestClock())
        shown(db, snapshot, "2026-12-21", "2026-12-28", "2027-01-04", "2027-01-11") shouldBe
            listOf("2026-12-21 Physics", "2026-12-28 Maths", "2027-01-04 Maths", "2027-01-11 Physics")
        // Weeks that fit neither: the selection is kept as it was.
        alternating.refreshed(selection, dated(item("2027-01-11", "1", "p"), item("2027-01-18", "1", "p")), today) shouldBe selection
    }

    private val lastYear = arrayOf("2026-12-07", "2026-12-14", "2026-12-21", "2026-12-28")
    private val connected = Selection("2.B", weekAnchor = WeekAnchor(date("2026-12-07"), 1))

    /**
     * Point 6: a school counting weeks on (reference week) restarts its A/B after W53. The refresh finds the school one week off: the cycle stays, the
     * lessons move from today on (`weekShift`), and no past week changes.
     */
    @Test fun aCorrectedWeekMovesOnlyTheFuture() {
        val clock = TestClock()
        val first = alternating.read(connected, date("2026-12-07"))
        var db = T.sync(null, first, T.empty, clock)
        val before = shown(db, first, *lastYear)
        before shouldBe listOf("2026-12-07 Maths", "2026-12-14 Physics", "2026-12-21 Maths", "2026-12-28 Physics")
        // After New Year the school says 4 and 11 January are weeks B and A: counting on would make them A and B.
        val today = date("2027-01-04")
        val corrected = alternating.refreshed(connected, dated(item("2027-01-04", "1", "p"), item("2027-01-11", "1", "m")), today)
        corrected shouldBe connected.copy(weekShift = 1)
        val second = alternating.read(corrected, today)
        second.timetable!!.weekCycle shouldBe first.timetable!!.weekCycle?.copy(labels = listOf("B", "A"))
        db = T.apply(T.plan(first, second, db, confirmed = true, today = today), db, clock)
        shown(db, first, *lastYear) shouldBe before
        shown(db, first, "2027-01-04", "2027-01-11", "2027-01-18") shouldBe listOf("2027-01-04 Physics", "2027-01-11 Maths", "2027-01-18 Physics")
    }

    /**
     * The sign of `weekShift` over the real calendar, in a three-week cycle (with two weeks +1 and −1 are the same): counting on from 7 December 2026
     * (A) makes 4 January B, the school restarts with A in W01 after the 53-week 2026. The shift (2) puts A on 4 January, B on 11 and C on 18
     * January, labels follow, and the past stays.
     */
    @Test fun weekShiftSignInAThreeWeekCycleAcrossNewYear() {
        val base = smallBase(listOf("A", "B", "C"), listOf(card("a", "L1", "1", "1", "100"), card("b", "L2", "1", "1", "010")))
        val clock = TestClock()
        val first = base.read(connected, date("2026-12-07"))
        var db = T.sync(null, first, T.empty, clock)
        val before = shown(db, first, *lastYear)
        before shouldBe listOf("2026-12-07 Maths", "2026-12-14 Physics", "2026-12-21 ", "2026-12-28 Maths")
        val today = date("2027-01-04")
        val corrected = base.refreshed(connected, dated(item("2027-01-04", "1", "m"), item("2027-01-11", "1", "p")), today)
        corrected.weekShift shouldBe 2
        val second = base.read(corrected, today)
        second.timetable!!.weekCycle?.labels shouldBe listOf("C", "A", "B")
        db = T.apply(T.plan(first, second, db, confirmed = true, today = today), db, clock)
        shown(db, first, *lastYear) shouldBe before
        shown(db, first, "2027-01-04", "2027-01-11", "2027-01-18", "2027-01-25") shouldBe
            listOf("2027-01-04 Maths", "2027-01-11 Physics", "2027-01-18 ", "2027-01-25 Maths")
    }

    /** A stored selection with any number (a damaged file): shift and offset are taken modulo the cycle, nothing overflows. */
    @Test fun storedShiftAndOffsetNeverTrap() {
        val base = smallBase(listOf("A", "B", "C"), listOf(card("a", "L1", "1", "1", "100"), card("b", "L2", "1", "1", "010")))
        val today = date("2027-01-04")
        fun snapshot(shift: Int, offset: Int) = base.read(Selection("2.B", weekAnchor = WeekAnchor(today, Int.MIN_VALUE, isoWeekParityOffset = offset), weekShift = shift), today)
        // MAX_VALUE and MIN_VALUE are both 1 modulo 3.
        val plain = snapshot(1, 1)
        expect(snapshot(Int.MAX_VALUE, Int.MAX_VALUE) == plain && snapshot(Int.MIN_VALUE, Int.MIN_VALUE) == plain)
        plain.timetable?.weekCycle?.isoWeekParityOffset shouldBe 1
    }

    // Changes (hand-written)

    @Test fun changesCancelledVersusNotPublishedAndEvents() {
        val base = smallBase(listOf("A"), listOf(card("a", "L1", "1", "11000"), card("b", "L2", "2", "11000")))
        val selection = Selection("2.B")
        val range = LocalDateRange(date("2027-01-11"), date("2027-01-24"))
        val dated = dated(
            // Monday 11th: Maths normal; Physics missing → cancelled; an extra lesson in period 3.
            item("2027-01-11", "1", "m"), item("2027-01-11", "3", "p"),
            // Tuesday 12th: a substitute teacher (unknown ID: not touched), room changed; Maths in period 2 instead of Physics.
            item("2027-01-12", "1", "m", "teacherids" to listOf("-43"), "classroomids" to listOf("r"), "changed" to true),
            item("2027-01-12", "2", "m", "teacherids" to emptyList<String>()),
            // Monday 18th: only a whole-day event → the day is cancelled.
            row("type" to "event", "date" to "2027-01-18", "uniperiod" to "ad", "allday" to 1, "name" to "Ski trip", "classids" to emptyList<String>()),
            // Tuesday 19th: an event over period 2 only, and no lessons → that lesson is cancelled.
            row(
                "type" to "event", "date" to "2027-01-19", "starttime" to "08:50", "endtime" to "09:45", "name" to "Talk", "classids" to listOf("7"),
                "groupnames" to listOf(""),
            ),
            // Another class, another group: ignored. Wednesday has no lessons at all.
            item("2027-01-13", "1", "m", "classids" to listOf("8")), item("2027-01-11", "2", "p", "groupnames" to listOf("Group X")),
            // Not placeable: unknown period and subject.
            item("2027-01-11", "x", "m"), item("2027-01-11", "1", "zz"),
        )
        val (current, unreadable) = base.addingChanges(dated, base.read(selection), selection, range)
        val changes = current.changes!!
        unreadable shouldBe 2
        changes.items.map { "${it.date} ${it.kind} ${it.lessonID ?: "-"} ${it.subjectID.orEmpty()} ${it.teacher.orEmpty()} ${it.note.orEmpty()}" } shouldBe listOf(
            "2027-01-11 cancel Physics||1|2|*   ", "2027-01-11 add - Physics TT ", "2027-01-12 modify Maths||2|1|*   ", "2027-01-12 modify Physics||2|2|* Maths  ",
            "2027-01-18 cancelDay -   Ski trip", "2027-01-19 cancel Physics||2|2|*   ",
        )
        // The substitute's name is unknown: no teacher change is made up; the room change is kept.
        changes.items[2].let { it.teacher to it.room } shouldBe (null to "Lab")
        changes.range shouldBe range
        // Only the days with items count as read: Wednesday 13th (nothing for this class) keeps whatever it had.
        changes.dates shouldBe setOf("2027-01-11", "2027-01-12", "2027-01-18", "2027-01-19").map(Fixture::date).toSet()
    }

    /** S15: pupils, names and other fields EduPage sends are never kept; only what `SchoolSnapshot` names is. */
    @Test fun onlyWhatTheSnapshotNamesIsKept() {
        val base = EduPageBase.read(
            base(
                "periods" to periods,
                "classes" to listOf(row("id" to "7", "name" to "2.B", "teacherid" to "CANARY-teacher-id", "customfields" to listOf(row("field" to "x", "value" to "CANARY-field")))),
                "students" to listOf(row("id" to "CANARY-student-id", "firstname" to "CANARY-first", "lastname" to "CANARY-last", "classid" to "7")),
                "subjects" to listOf(row("id" to "m", "name" to "Maths")), "teachers" to listOf(row("id" to "t", "short" to "TT", "firstname" to "CANARY-teacher-name")),
                "lessons" to listOf(row("id" to "L1", "subjectid" to "m", "classids" to listOf("7"), "teacherids" to listOf("t"), "studentids" to listOf("CANARY-student-id"))),
                "cards" to listOf(card("a", "L1", "1", "1")),
            ),
        )
        val encoded = Fixture.json(base.read(Selection("2.B")))
        expect("CANARY" !in encoded && "TT" in encoded && "CANARY" !in base.toString())
    }

    // Hostile data

    @Test fun damagedAndHostileAnswers() {
        for (bad in listOf("", "null", "[]", "{\"r\":5}", "<html>", "eqz:!!!", "[".repeat(200) + "]".repeat(200))) {
            failsWith(EduPageError.Unreadable) { EduPageBase.read(bad.toByteArray()) }
            failsWith(EduPageError.Unreadable) { EduPageDated.read(bad.toByteArray()) }
        }
        failsWith(EduPageError.TooLarge) { EduPageBase.read(ByteArray(EduPageJSON.maxBytes + 1)) }
        // Wrong types everywhere: numbers for IDs, text for numbers, objects where lists belong. Nothing traps.
        val base = EduPageBase.read(
            base(
                "periods" to listOf(
                    row("period" to 1, "starttime" to 800, "endtime" to "x"), row("period" to "2", "starttime" to "09:00", "endtime" to "08:00"),
                    row("period" to "3", "starttime" to "10:00", "endtime" to "10:45"), row("period" to "4", "starttime" to "10:30", "endtime" to "11:15"),
                ),
                "classes" to listOf(row("id" to 1, "name" to listOf("x"), "short" to "1.A"), row("name" to "no id")),
                "lessons" to listOf(row("id" to "L", "subjectid" to "s", "classids" to 1, "groupids" to "x", "durationperiods" to -5, "terms" to 1)),
                "cards" to listOf(row("id" to "k", "lessonid" to "L", "period" to 3, "days" to 10000, "weeks" to listOf("1"))),
                "subjects" to listOf(row("id" to "s", "name" to "S\u202Eevil\u0000")),
            ),
        )
        base.periods.map { it.key } shouldBe listOf("3") // bad times dropped, overlapping period 4 dropped
        base.classes.map { it.name } shouldBe listOf("1.A")
        val snapshot = base.read(Selection("1.A"))
        snapshot.lessons.map { it.span } shouldBe listOf(1)
        snapshot.subjects.first().name shouldBe "Sevil"
        // eqz: answers decode.
        val list = "eqz:" + Base64.getEncoder().encodeToString("""{"r":{"regular":{"timetables":[]},"asklogin":true}}""".toByteArray())
        EduPageTimetableList.read(list.toByteArray()).availability(today) shouldBe EduPageTimetableList.Availability.SignInRequired
    }
}

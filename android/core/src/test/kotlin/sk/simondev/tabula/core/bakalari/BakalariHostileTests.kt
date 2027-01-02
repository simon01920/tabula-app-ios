package sk.simondev.tabula.core.bakalari

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.bakalari.BakalariTimetable.Selection
import sk.simondev.tabula.core.calendar.Weekday

/**
 * SCHOOL_SYNC_BAKALARI §5: damaged, changed and hostile pages. A changed structure is a clear error, never a guessed timetable; caps on
 * size, rows and nesting; work stays linear in the answer.
 */
class BakalariHostileTests {
    private val today = BakalariTimetableTests.today

    /** The permanent fixture with its `timetableData` replaced. */
    private fun page(data: String): ByteArray {
        val text = BakalariTimetableTests.text("permanent.html")
        val marker = "const timetableData = "
        val end = text.indexOf(";\n        self.SetStackLevels")
        check(marker in text && end > 0) { "fixture changed" }
        return (text.substringBefore(marker) + marker + data + text.substring(end)).toByteArray()
    }

    private fun atom(begin: String = "08:00:00", end: String = "08:45:00", subject: String = "Matematika", type: String = "atom", groups: String = ""): String =
        """{"Type":"$type","SubjectText":"$subject","SubjectAbbrev":"M","Teacher":"VZ","TeacherFullname":"Mgr. Jana Vzorová",""" +
            """"Room":"U12","RoomFullName":"Učebna 12","GroupsNames":"$groups","CycleAbbreviations":[],"Begin":"$begin",""" +
            """"End":"$end","HasChanged":false,"InfoChangeCode":2}"""

    private fun data(days: List<String>): String =
        """{"Hours":[{"Caption":"1","BeginTime":"8:00","EndTime":"8:45"}],"Days":[${days.joinToString(",")}]}"""

    private fun day(abbrev: String, atoms: List<String>, date: String = ""): String =
        """{"DayAbbrev":"$abbrev","Date":"$date","DayOff":false,"DayOffName":"","Hours":[{"Atoms":[${atoms.joinToString(",")}]}]}"""

    private fun decode(data: String, kind: BakalariWeekKind = BakalariWeekKind.permanent) = BakalariPage.read(page(data), kind, today)
    private fun list(page: String) = BakalariPage.read(page.toByteArray(), today = today)
    private val selection = Selection("ZB", "2.A")

    @Test fun changedStructureIsAnErrorNeverAGuess() {
        val ok = data(listOf(day("po", listOf(atom()))))
        decode(ok).week!!.days.first().atoms.size shouldBe 1
        val unreadable = listOf(
            "{}", "[]", "{\"Days\":\"x\"}", "{\"Days\":[]}", "{\"Days\":null}",
            data(List(8) { day("po", emptyList()) }), // more than a week
            data(listOf(day("po", emptyList()), day("po", emptyList()))), // a day twice
            data(listOf(day("xx", emptyList()))), // an unknown day name
            "{\"Hours\":[{\"Caption\":1}],\"Days\":[]}", // a number where text belongs
            data(listOf(day("po", listOf(atom().replace("\"InfoChangeCode\":2", "\"InfoChangeCode\":\"x\""))))), // text for a number
            data(listOf(day("po", listOf(atom().replace("\"CycleAbbreviations\":[]", "\"CycleAbbreviations\":\"L\""))))),
            "{\"Days\":[" + "[".repeat(100) + "]".repeat(100) + "]}", // nests too deep
            "{\"Days\":[{\"DayAbbrev\":\"po\"", // never closes
            "null",
        )
        for (bad in unreadable) failsWith(BakalariError.Unreadable) { decode(bad) }
        // A raw control character is no JSON, also in a field nobody reads (Foundation does not notice it there; refusing writes nothing).
        failsWith(BakalariError.Unreadable) { decode(ok.replace("\"Days\"", "\"Notice\":\"a\u0007b\",\"Days\"")) }
        // A dated week needs its dates.
        failsWith(BakalariError.Unreadable) { decode(ok, BakalariWeekKind.actual) }
        // No marker at all, or a page that is not Bakaláři's.
        fun permanent(page: String) = BakalariPage.read(page.toByteArray(), BakalariWeekKind.permanent, today)
        val text = BakalariTimetableTests.text("permanent.html")
        failsWith(BakalariError.Unreadable) { permanent(text.replace("const timetableData", "const other")) }
        for (page in listOf("", "<html><body>Not Found</body></html>", "{\"Days\":[]}", "\uFEFF<html>")) failsWith(BakalariError.Unreadable) { permanent(page) }
        // A timetable page without a class list: the school publishes none for classes.
        failsWith(BakalariError.NotPublished) { permanent(text.replace("id=\"selectedClass\"", "id=\"other\"")) }
        failsWith(BakalariError.NotPublished) { list("<select id=\"selectedClass\"><option></option></select><script>const timetableData = {\"Days\":[]};</script>") }
    }

    @Test fun oddAtomsAreCountedNotGuessed() {
        val page = decode(data(listOf(
            day("po", listOf(
                atom(), atom(type = "event"), atom("9:00", "8:00"), atom("x", "8:45"), atom(subject = ""),
                atom("13:10:00", "13:55:00", subject = "Tělesná výchova"), atom(groups = "A1<br>B2, A1"),
            )),
            day("ÚT", emptyList()),
        )))
        val week = page.week!!
        week.unreadable shouldBe 3
        week.days.map { it.weekday } shouldBe listOf(Weekday.monday, Weekday.tuesday)
        week.days[0].atoms.map { it.groups } shouldBe listOf(emptyList(), emptyList(), emptyList(), listOf("A1", "B2"))
        // A subject given only by its abbreviation keeps it; times outside every bell period stay as times.
        val (snapshot, leftOut) = BakalariTimetable(page).snapshot(BakalariTimetableTests.school, selection, today = today)
        val lessons = snapshot.timetable!!.lessons
        expect(leftOut.unplaced == 3 && leftOut.total == 3 && lessons.size == 4)
        expect(lessons.any { it.subjectID == "M" })
        expect(lessons.any { it.start == Fixture.time("13:10") && it.periodID == null })
    }

    @Test fun cyclesTabulaCannotHoldAreCounted() {
        fun cycles(vararg labels: List<String>): BakalariTimetable.LeftOut {
            val atoms = labels.map { names -> atom().replace("\"CycleAbbreviations\":[]", "\"CycleAbbreviations\":" + names.joinToString(",", "[", "]") { "\"$it\"" }) }
            return BakalariTimetable(decode(data(listOf(day("po", atoms))))).snapshot(BakalariTimetableTests.school, selection, today = today).leftOut
        }
        fun each(count: Int) = Array(count) { listOf("${it + 1}") }
        // One cycle seen: its length is unknown. Seven cycles: more than a week cycle holds. Every cycle named = every week.
        cycles(listOf("L")).unsupportedWeeks shouldBe 1
        cycles(*each(7)).unsupportedWeeks shouldBe 7
        cycles(each(7).flatMap { it }, *each(7)).unsupportedWeeks shouldBe 7
        cycles(*each(6)).total shouldBe 0
    }

    @Test fun capsOnSizeRowsAndText() {
        failsWith(BakalariError.TooLarge) { BakalariPage.read(ByteArray(BakalariPage.maxBytes + 1), today = today) }
        failsWith(BakalariError.TooLarge) { decode(data(listOf(day("po", List(BakalariWeek.maxAtoms + 1) { atom() })))) }
        failsWith(BakalariError.TooLarge) { list("<select id=\"selectedClass\">" + "<option value=\"Z\">1.A</option>".repeat(BakalariPage.maxClasses + 1) + "</select>") }
        // Names lose control and direction characters, character references are read, tags are dropped.
        val page = list(
            "<select id=\"selectedClass\"><option value=\"Z&#49;\" selected=\"selected\">2.&#65;\u202E<b>x</b>\u0000</option>" +
                "<option value=\"\">no id</option><option value=\"Z2\"></option><option value=\"${"Z".repeat(65)}\">long</option></select>",
        )
        page.classes shouldBe listOf(BakalariPage.SchoolClass("Z1", "2.A x"))
        page.selectedClassName shouldBe "2.A x"
        BakalariPage.htmlText("a &amp; b &#x10FFFF; &#xD800; &bogus; &#99999999999; <") shouldBe "a & b \uDBFF\uDFFF &#xD800; &bogus; &#99999999999; "
    }

    /** Characters that take the next one to themselves, or that join the one before, move the edge of a tag or a group as in Swift (also in the golden file). */
    @Test fun edgesAreWhereSwiftSeesThem() {
        fun text(name: String) = BakalariPage.htmlText(name)
        text("1<b>2") shouldBe "1 2"
        for (joined in listOf("\u0600", "\u06DD", "\uD804\uDCBD")) text("1$joined<b>2") shouldBe "1$joined<b>2"
        // Joins the "<" before it, so there is no tag.
        for (joined in listOf("\u0301", "\u0E33", "\u0EB3")) text("1<${joined}b>2") shouldBe "1<${joined}b>2"
        for (alone in listOf("\u102B", "\u1038", "\uD805\uDF20")) text("1<${alone}b>2") shouldBe "1 2"
        fun groups(text: String) = decode(data(listOf(day("po", listOf(atom(groups = text)))))).week!!.days[0].atoms[0].groups
        groups("A1\\u0600,B2").size shouldBe 1
        groups("A1,\\u0E33B2").size shouldBe 1
        groups("A1,\\u102BB2").size shouldBe 2
    }

    /**
     * Work is linear in the answer: the most options allowed followed by thousands of unclosed tags, a page of quotes and brackets, and the
     * largest week allowed in one period, changed in both dated weeks. (No wall-clock assertion, house rule.)
     */
    @Test fun hostilePagesStayLinear() {
        val options = "<option value=\"Z\">1.A</option>".repeat(BakalariPage.maxClasses - 1)
        list("<select id=\"selectedClass\">$options" + "<b><".repeat(100_000)).classes.size shouldBe BakalariPage.maxClasses - 1
        failsWith(BakalariError.Unreadable) { list("<select id=\"selectedClass\">" + "<option value=\"a\"".repeat(100_000)) }
        val one = "<select id=\"selectedClass\"><option value=\"Z\">1</option></select>"
        list(one + "name=\"options\" value=\"Actual\" ".repeat(100_000)).offeredWeeks shouldBe setOf(BakalariWeekKind.actual)
        failsWith(BakalariError.Unreadable) {
            BakalariPage.read((one + "const timetableData = {\"" + "{[\\\"".repeat(500_000)).toByteArray(), BakalariWeekKind.permanent, today)
        }
        val count = BakalariWeek.maxAtoms / 2
        val groups = List(count) { atom(groups = "G$it") }
        val timetable = BakalariTimetable(decode(data(listOf(day("po", groups + List(count) { atom() })))))
        timetable.divisions.first().groups.size shouldBe count
        val changed = List(count) { atom(subject = "S$it") }
        val dated = listOf("11.1." to BakalariWeekKind.actual, "18.1." to BakalariWeekKind.next).map { (date, kind) ->
            decode(data(listOf(day("po", changed + groups, date))), kind)
        }
        val chosen = selection.copy(groups = mapOf(timetable.divisions[0].key to "G0"))
        val snapshot = timetable.snapshot(BakalariTimetableTests.school, chosen, dated, today).snapshot
        expect(snapshot.changes!!.items.isNotEmpty())
    }
}

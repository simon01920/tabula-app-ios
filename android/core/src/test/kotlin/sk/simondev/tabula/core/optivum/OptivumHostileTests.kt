package sk.simondev.tabula.core.optivum

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.optivum.OptivumTimetable.Selection

/**
 * SCHOOL_SYNC_OPTIVUM §5a: damaged, changed and hostile pages. A changed layout is a clear error, never a guessed timetable; caps on size,
 * rows, cells and lessons; work stays linear in the page (no wall-clock assertion, house rule).
 */
class OptivumHostileTests {
    private val meta = "<meta name=\"description\" content=\"Plan lekcji oddziału 2A utworzony za pomocą programu Plan lekcji Optivum firmy VULCAN\">"
    private val header = "<tr><th>Nr</th><th>Godz</th><th>Poniedziałek</th><th>Wtorek</th></tr>"
    private val lesson = "<span class=\"p\">matematyka</span> <a href=\"n1.html\" class=\"n\">Qa</a> <a href=\"s1.html\" class=\"s\">101</a>"

    /** A class page of class 2A with these table rows. */
    private fun page(rows: String, header: String = this.header, head: String = meta): String =
        "<html><head>$head<title>Plan lekcji oddziału - 2A</title></head><body><span class=\"tytulnapis\">2A</span>" +
            "<table class=\"tabela\">$header$rows</table><p>Obowiązuje od: 11.01.2027</p></body></html>"

    private fun row(vararg cells: String, label: String = "1", times: String = "8:00- 8:45"): String =
        "<tr><td class=\"nr\">$label</td><td class=\"g\">$times</td>" + cells.joinToString("") { "<td class=\"l\">$it</td>" } + "</tr>"

    private fun read(page: String) = OptivumClassPage.read(page.toByteArray())
    private fun list(page: String) = OptivumClassList.read(page.toByteArray())

    @Test fun changedLayoutIsAnErrorNeverAGuess() {
        val ok = read(page(row(lesson, "&nbsp;")))
        expect(ok.cells.size == 1 && ok.days == listOf(Weekday.monday, Weekday.tuesday) && ok.validFrom == Fixture.date("2027-01-11"))
        val unreadable = listOf(
            page(row(lesson), header = "<tr><th>Nr</th><th>Godz</th><th>Monday</th></tr>"), // an unknown day name
            page(row(lesson), header = "<tr><th>Nr</th><th>Poniedziałek</th><th>poniedziałek</th></tr>"), // a day twice
            page(row(lesson), header = "<tr><th>Nr</th><th>Godz</th></tr>"), // no day at all
            page(row(lesson), header = ""), // no header
            page(row(lesson, lesson, lesson)), // more lesson cells than days
            "<html><head>$meta</head><body><span class=\"tytulnapis\">2A</span><p>brak planu</p></body></html>", // no table
            "<html><head>$meta</head><body><table class=\"tabela\">$header</table></body></html>", // no class name
        )
        for (bad in unreadable) failsWith(OptivumError.Unreadable) { read(bad) }
        // Not Optivum at all: no meta naming it, or one that only mentions it in the text.
        for (bad in listOf("", "\uFEFF<html>", "<html><body>Optivum</body></html>", "<meta name=\"keywords\" content=\"Optivum\">", "{\"Days\":[]}")) {
            failsWith(OptivumError.NotOptivum) { read(bad) }
            failsWith(OptivumError.NotOptivum) { list(bad) }
        }
        // The meta in another case, quoting or order, and a generator meta, are Optivum's.
        for (head in listOf("<META NAME=description CONTENT='Plan lekcji OPTIVUM'>", "<meta content=\"x Optivum\" name=\"Generator\">")) {
            read(page(row(lesson, ""), head = head)).cells.size shouldBe 1
        }
    }

    /** An empty plan, or one whose cells cannot be read, is never "no lessons". */
    @Test fun emptyOrUnreadablePlanIsNeverNoLessons() {
        val empty = read(page(row("&nbsp;", " ") + row("", "&nbsp;", label = "2", times = "8:55- 9:40")))
        failsWith(OptivumError.Empty) { OptivumTimetable(empty) }
        // Teacher or room without a subject, a code alone: counted, the rest read.
        val odd = read(page(row("<span class=\"n\">Qa</span> <span class=\"s\">101</span>", "<span class=\"p\">#w07</span><br>$lesson")))
        expect(odd.unreadable == 2 && odd.cells.map { it.weekday } == listOf(Weekday.tuesday))
        val (snapshot, leftOut) = OptivumTimetable(odd).snapshot(OptivumTests.school, Selection("2A"))
        expect(leftOut.unplaced == 2 && leftOut.total == 2 && snapshot.timetable?.lessons?.size == 1)
        // A class list without classes is not "no classes".
        failsWith(OptivumError.NotPublished) { list("<html><head>$meta</head><body><ul><li><a href=\"plany/n1.html\">Qa</a></li></ul></body></html>") }
    }

    @Test fun oldEncodingsAreReadOrRefused() {
        fun old(charset: String, day: String, subject: String) =
            "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=$charset\">$meta</head><body><span class=\"tytulnapis\">2A</span>" +
                "<table class=\"tabela\"><tr><th>Nr</th><th>Godz</th><th>$day</th></tr>" +
                "<tr><td class=\"nr\">1</td><td class=\"g\">8:00-8:45</td><td class=\"l\"><span class=\"p\">$subject</span></td></tr></table></body></html>"
        // An older export in ISO-8859-2 that says so: "Środa", "ś" and "ł" are read right.
        val latin2 = old("iso-8859-2", "\u00A6roda", "wiedza o spo\u00B3ecze\u00F1stwie").replace("oddziału", "oddzia\u00B3u").replace("pomocą", "pomoc\u00B1")
        val page = OptivumClassPage.read(latin2.toByteArray(Charsets.ISO_8859_1))
        expect(page.days == listOf(Weekday.wednesday) && page.cells.first().lessons.first().subject == "wiedza o społeczeństwie")
        // Windows-1250, whose "ą ś ź Ś" bytes differ from ISO-8859-2.
        val text = old("windows-1250", "Środa", "przyroda: źródła, ścieżka, łąka")
        val cp1250 = text.toByteArray(charset("windows-1250"))
        expect(!cp1250.contentEquals(text.toByteArray(charset("ISO-8859-2"))) && '\uFFFD' in cp1250.decodeToString())
        val cp1250Page = OptivumClassPage.read(cp1250)
        expect(cp1250Page.days == listOf(Weekday.wednesday) && cp1250Page.cells.first().lessons.first().subject == "przyroda: źródła, ścieżka, łąka")
        // Not UTF-8 and not saying which encoding: refused, never read into wrong letters.
        failsWith(OptivumError.Unreadable) { OptivumClassPage.read(page(row(lesson, "")).toByteArray() + byteArrayOf(-1, -2)) }
    }

    @Test fun capsOnSizeRowsCellsAndLessons() {
        failsWith(OptivumError.TooLarge) { OptivumClassPage.read(ByteArray(OptivumHTML.maxBytes + 1)) }
        failsWith(OptivumError.TooLarge) { OptivumClassList.read(ByteArray(OptivumHTML.maxBytes + 1)) }
        // 10 000 cells.
        failsWith(OptivumError.TooLarge) { read(page(row("&nbsp;", "&nbsp;").repeat(2_500))) }
        failsWith(OptivumError.TooLarge) { read(page("<tr>" + "<td class=\"l\"></td>".repeat(10_000) + "</tr>")) }
        // More rows than a day has periods.
        failsWith(OptivumError.TooLarge) { read(page("<tr></tr>".repeat(OptivumClassPage.maxRows + 1))) }
        // More lessons in one cell than a period holds.
        failsWith(OptivumError.TooLarge) { read(page(row(List(OptivumClassPage.maxLessonsPerCell + 1) { lesson }.joinToString("<br>"), ""))) }
        failsWith(OptivumError.TooLarge) { read(page(row("<span class=\"p\">a</span>".repeat(OptivumClassPage.maxLessonsPerCell + 1), ""))) }
        // More classes than a school has.
        val links = (1..OptivumClassList.maxClasses + 1).joinToString("") { "<a href=\"plany/o$it.html\">K$it</a>" }
        failsWith(OptivumError.TooLarge) { list("<head>$meta</head>$links") }
        // A merged cell cannot claim more than the week or the rows allowed; names lose control and direction characters.
        val merged = read(
            page(row("<span class=\"p\">mate\u202Ematyka\u0000</span>").replace("<td class=\"l\">", "<td class=\"l\" colspan=\"99999\" rowspan=\"-5\">")),
        )
        expect(merged.cells.map { it.weekday } == listOf(Weekday.monday, Weekday.tuesday) && merged.cells.all { it.span == 1 && it.lessons.first().subject == "matematyka" })
    }

    /**
     * Work is linear in the page: thousands of unclosed or nested tags, a comment or tag that never closes, huge attributes, nested tables
     * and a cell nested 100 000 spans deep all end, within the caps.
     */
    @Test fun hostilePagesEndAndStayWithinCaps() {
        val unclosed = page(row("<span class=\"p\"><b><".repeat(100_000), ""))
        val read = try { read(unclosed) } catch (_: OptivumError) { null }
        expect(read == null || read.cells.size <= 2)
        val deep = "<span>".repeat(100_000) + lesson + "</span>".repeat(100_000)
        read(page(row(deep, ""))).cells.first().lessons.size shouldBe 1
        // A subject span around 70 nested spans: every close still matches its open, so the subject is whole.
        val wrapped = "<span class=\"p\">" + "<span>".repeat(70) + "mate" + "</span>".repeat(70) + "matyka</span>"
        read(page(row(wrapped, ""))).cells.first().lessons.map { it.subject } shouldBe listOf("matematyka")
        failsWith(OptivumError.TooLarge) { read(page(row("", "<span class=\"p\">x".repeat(50_000)))) }
        failsWith(OptivumError.Empty) { OptivumTimetable(read(page("<table class=\"tabela\">".repeat(50_000) + row(lesson, "")))) }
        read(page(row(lesson, "") + "<!-- " + "<td class=\"l\">x".repeat(20_000))).cells.size shouldBe 1
        read(page(row(lesson, "")) + "<td class=\"l\" " + "a".repeat(500_000)).cells.size shouldBe 1
        val attribute = "<td class=\"l\" title=\"" + "\\\"'=".repeat(150_000) + "\">x</td>"
        failsWith(OptivumError.Unreadable) { read(page("<tr>$attribute$attribute$attribute</tr>")) }
        failsWith(OptivumError.NotPublished) { list("<html><head>$meta</head>" + "<<a href=<".repeat(200_000)) }
        failsWith(OptivumError.NotPublished) { list("<html><head>$meta</head><select name=\"oddzialy\">" + "<option value=\"1\"".repeat(100_000)) }
        val entities = "&#x10FFFF;&bogus;&#99999999999;&".repeat(20_000)
        read(page(row("<span class=\"p\">$entities</span>", ""))).cells.size shouldBe 1
    }

    /** Only `SchoolSnapshot` fields leave the decoder: no teacher page, room page or address from the page is kept. */
    @Test fun onlyWhatTheSnapshotNamesIsKept() {
        val json = Fixture.json(OptivumTests.timetable().snapshot(OptivumTests.school, OptivumTests.pupil).snapshot)
        for (leaked in listOf("n2.html", "s1.html", "plany", "vulcan", "Liceum", "#w07", "#e01")) expect(leaked !in json, leaked)
    }
}

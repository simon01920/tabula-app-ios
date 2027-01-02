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

    /**
     * Names equal as numbers ("wf 1"/"wf 01", "1/2"/"01/2") keep one order however the cells come: the group questions, the snapshot's subjects and
     * the planner's comparison stay the same between app starts.
     */
    @Test fun namesEqualAsNumbersKeepOneOrder() {
        val cells = listOf("wf 1-1/2", "wf 01-01/2", "wf 1-01/2", "wf 01-1/2", "wf 10", "wf 2")
        val base = read(page(cells.mapIndexed { index, subject -> row("<span class=\"p\">$subject</span>", "", label = "${index + 1}", times = "${index + 8}:00- ${index + 8}:45") }.joinToString("")))
        val rng = TestRNG(1)
        repeat(200) {
            val timetable = OptivumTimetable(base.copy(cells = base.cells.shuffled(rng)))
            timetable.divisions.map { it.key to it.groups } shouldBe listOf("wf 01" to listOf("01/2", "1/2"), "wf 1" to listOf("01/2", "1/2"))
            val groups = mapOf("wf 01" to "1/2", "wf 1" to "01/2")
            timetable.snapshot(OptivumTests.school, Selection("2A", groups)).snapshot.subjects.map { it.name } shouldBe listOf("wf 01", "wf 1", "wf 2", "wf 10")
        }
    }

    /**
     * A row with a `th` in it (a period label written as `th`) is read like any row: its lessons never vanish uncounted. A lesson cell inside the header
     * row makes the page `Unreadable`.
     */
    @Test fun lessonsInARowWithAHeadingCellAreRead() {
        fun labelled(times: String) = "<tr><th class=\"nr\">2</th>$times<td class=\"l\">$lesson</td><td class=\"l\"></td></tr>"
        val page = read(page(row("", lesson) + labelled("<td class=\"g\">8:55- 9:40</td>")))
        page.rows.map { it.label } shouldBe listOf("1", "2")
        page.cells.map { it.weekday to it.row } shouldBe listOf(Weekday.tuesday to 0, Weekday.monday to 1)
        page.unreadable shouldBe 0
        val (snapshot, leftOut) = OptivumTimetable(page).snapshot(OptivumTests.school, Selection("2A"))
        snapshot.timetable?.lessons?.map { it.externalID } shouldBe listOf("matematyka||2|1", "matematyka||1|2")
        leftOut.total shouldBe 0
        val inHeader = header.replace("</tr>", "<td class=\"l\">$lesson</td></tr>")
        failsWith(OptivumError.Unreadable) { read(page(row(lesson, ""), header = inHeader)) }
        // A later `th` row whose period cannot be known (no times, or times that cannot be read) with a lesson: `Unreadable`, never a plan with lessons
        // missing. The same row without a lesson (a repeated heading) changes nothing.
        for (times in listOf("", "<td class=\"g\">8:55</td>", "<td class=\"g\">9:40- 8:55</td>")) {
            failsWith(OptivumError.Unreadable) { read(page(row(lesson, "") + labelled(times))) }
        }
        val repeated = read(page(row(lesson, "") + header))
        expect(repeated.cells.size == 1 && repeated.unreadable == 0)
    }

    /**
     * A merged lesson that reaches into a repeated header row: that row is no period and has no times. Ending there, the lesson has no end time and is
     * counted (`unplaced`); reaching on into the next period, it keeps the rows' own times (8:00–9:40).
     */
    @Test fun aMergedLessonOverARepeatedHeaderRow() {
        fun merged(span: Int) = "<tr><td class=\"nr\">1</td><td class=\"g\">8:00- 8:45</td><td class=\"l\" rowspan=\"$span\">$lesson</td><td class=\"l\"></td></tr>"
        val next = "<tr><td class=\"nr\">2</td><td class=\"g\">8:55- 9:40</td><td class=\"l\"></td></tr>"
        val (lost, leftOut) = OptivumTimetable(read(page(merged(2) + header))).snapshot(OptivumTests.school, Selection("2A"))
        expect(lost.timetable?.lessons?.isEmpty() == true && leftOut.unplaced == 1)
        val (kept, none) = OptivumTimetable(read(page(merged(3) + header + next))).snapshot(OptivumTests.school, Selection("2A"))
        val lesson = kept.timetable!!.lessons.first()
        expect(none.total == 0 && lesson.periodID == null && lesson.start == Fixture.time("08:00") && lesson.end == Fixture.time("09:40"))
    }

    /** The time cell is split at "-" as Swift's `Character`: a "-" that carries a combining mark, or follows a prepend sign, is not a split point. */
    @Test fun aDashJoinedToAMarkDoesNotSplitTheTimes() {
        for (times in listOf("8:00\u0600-8:45", "8:00-\u03018:45")) {
            val first = read(page(row(lesson, "", times = times))).rows.first()
            expect(first.start == null && first.end == null, times)
        }
        read(page(row(lesson, "", times = "8:00 -8:45"))).rows.first().end shouldBe Fixture.time("08:45")
    }

    /**
     * The two older encodings are decoded by the core's own tables: all 128 upper bytes against the standard codecs (Python's `iso8859_2` and `cp1250`,
     * the five bytes cp1250 leaves undefined as U+0081…), equal to iOS's. No upper byte can become markup or an ASCII letter.
     */
    @Test fun ownEncodingTablesMatchTheStandards() {
        val latin2 = codes(
            """
            0080 0081 0082 0083 0084 0085 0086 0087 0088 0089 008A 008B 008C 008D 008E 008F
            0090 0091 0092 0093 0094 0095 0096 0097 0098 0099 009A 009B 009C 009D 009E 009F
            00A0 0104 02D8 0141 00A4 013D 015A 00A7 00A8 0160 015E 0164 0179 00AD 017D 017B
            00B0 0105 02DB 0142 00B4 013E 015B 02C7 00B8 0161 015F 0165 017A 02DD 017E 017C
            0154 00C1 00C2 0102 00C4 0139 0106 00C7 010C 00C9 0118 00CB 011A 00CD 00CE 010E
            0110 0143 0147 00D3 00D4 0150 00D6 00D7 0158 016E 00DA 0170 00DC 00DD 0162 00DF
            0155 00E1 00E2 0103 00E4 013A 0107 00E7 010D 00E9 0119 00EB 011B 00ED 00EE 010F
            0111 0144 0148 00F3 00F4 0151 00F6 00F7 0159 016F 00FA 0171 00FC 00FD 0163 02D9
            """,
        )
        val windows1250 = codes(
            """
            20AC 0081 201A 0083 201E 2026 2020 2021 0088 2030 0160 2039 015A 0164 017D 0179
            0090 2018 2019 201C 201D 2022 2013 2014 0098 2122 0161 203A 015B 0165 017E 017A
            00A0 02C7 02D8 0141 00A4 0104 00A6 00A7 00A8 00A9 015E 00AB 00AC 00AD 00AE 017B
            00B0 00B1 02DB 0142 00B4 00B5 00B6 00B7 00B8 0105 015F 00BB 013D 02DD 013E 017C
            0154 00C1 00C2 0102 00C4 0139 0106 00C7 010C 00C9 0118 00CB 011A 00CD 00CE 010E
            0110 0143 0147 00D3 00D4 0150 00D6 00D7 0158 016E 00DA 0170 00DC 00DD 0162 00DF
            0155 00E1 00E2 0103 00E4 013A 0107 00E7 010D 00E9 0119 00EB 011B 00ED 00EE 010F
            0111 0144 0148 00F3 00F4 0151 00F6 00F7 0159 016F 00FA 0171 00FC 00FD 0163 02D9
            """,
        )
        expect(OptivumHTML.latin2 == latin2 && OptivumHTML.windows1250 == windows1250)
        // All 256 bytes through the page decoder: a body of every byte after a head naming the charset.
        for ((charset, upper) in listOf("iso-8859-2" to latin2, "windows-1250" to windows1250)) {
            val head = "<head><meta charset=\"$charset\"></head>".toByteArray()
            val decoded = OptivumHTML(head + ByteArray(256) { it.toByte() }).bytes.decodeToString().takeLast(256)
            expect(decoded == String(CharArray(128) { it.toChar() }) + upper, charset)
            expect(upper.none { it < '\u0080' }, charset)
        }
    }

    private fun codes(hex: String) = hex.trim().split(Regex("\\s+")).map { it.toInt(16).toChar() }.joinToString("")

    /** Only `SchoolSnapshot` fields leave the decoder: no teacher page, room page or address from the page is kept. */
    @Test fun onlyWhatTheSnapshotNamesIsKept() {
        val json = Fixture.json(OptivumTests.timetable().snapshot(OptivumTests.school, OptivumTests.pupil).snapshot)
        for (leaked in listOf("n2.html", "s1.html", "plany", "vulcan", "Liceum", "#w07", "#e01")) expect(leaked !in json, leaked)
    }
}

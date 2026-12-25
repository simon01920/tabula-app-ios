package sk.simondev.tabula.core.export

import java.time.Instant
import java.time.ZoneId
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*

/** ICS line folding, VTIMEZONE from offset changes, XLSX styles part. */
class ExportPhase10Tests {
    private val labels = ExportWorld.labels
    private val rows = ExportWorld().rows

    /** Folding is greedy: every physical line but the last is full, and unfolding gives the line back. */
    @Test fun foldEqualsReferenceByteForByte() {
        // Scalars of every UTF-8 width, and a combining mark.
        val alphabet = listOf("a", ";", "\u00E9", "\u010D", "\u0301", "\u20AC", "\u6642", "\uD83C\uDF92")
        val rng = TestRNG(0xC7)
        val lines = (0..200).map { "x".repeat(it) } + List(2_000) { List(rng.nextInt(91)) { alphabet.random(rng) }.joinToString("") }
        for (line in lines) {
            val folded = ICSExport.fold(line)
            folded.removeSuffix("\r\n").replace("\r\n ", "") shouldBe line
            val parts = folded.removeSuffix("\r\n").split("\r\n")
            parts.forEachIndexed { index, part ->
                val octets = part.toByteArray().size
                expect(octets <= 75)
                val next = parts.getOrNull(index + 1)?.let { String(Character.toChars(it.codePointAt(1))).toByteArray().size } ?: return@forEachIndexed
                expect(octets + next > 75, "$octets + $next octets")
            }
        }
    }

    // VTIMEZONE

    /** Finds changes by looking at every hour; the DST changes of these zones happen on full hours. */
    private fun hourlyVTimezone(zone: ZoneId, first: LocalDate, last: LocalDate): List<String> {
        val context = CalendarContext(zone, Weekday.monday)
        val start = context.startOfDay(first)
        val end = context.startOfDay(last.adding(days = 1))
        fun offset(at: Instant) = zone.rules.getOffset(at).totalSeconds
        fun observance(at: Instant, from: Int, onset: String): List<String> {
            val kind = if (zone.rules.isDaylightSavings(at)) "DAYLIGHT" else "STANDARD"
            return listOf("BEGIN:$kind", "DTSTART:$onset", "TZOFFSETFROM:" + ICSExport.offset(from), "TZOFFSETTO:" + ICSExport.offset(offset(at)), "END:$kind")
        }
        val changes = generateSequence(start.plusSeconds(3600)) { it.plusSeconds(3600) }.takeWhile { it < end }
            .filter { offset(it) != offset(it.minusSeconds(3600)) }
            .flatMap { at -> offset(at.minusSeconds(3600)).let { observance(at, it, ICSExport.format(at.epochSecond + it)) } }
        return listOf("BEGIN:VTIMEZONE", "TZID:" + zone.id) + observance(start, offset(start), ICSExport.format(first, LocalTime.midnight)) +
            changes + "END:VTIMEZONE"
    }

    @Test fun vtimezoneUnchangedForDSTOnlyZones() {
        for (zoneID in listOf("Europe/Bratislava", "America/New_York", "Australia/Sydney")) {
            val zone = Fixture.zone(zoneID)
            for (year in 2020..2030) for ((first, last) in listOf("01-01" to "12-31", "03-20" to "04-10", "09-25" to "11-05")) {
                val from = Fixture.date("$year-$first")
                val through = Fixture.date("$year-$last")
                ICSExport.vtimezone(zone, from, through) shouldBe hourlyVTimezone(zone, from, through)
            }
        }
    }

    @Test fun vtimezoneHasStandardOffsetChangeCaracas2016() {
        // Venezuela moved from −04:30 to −04:00 at 02:30 local on 1 May 2016: no DST involved.
        ICSExport.vtimezone(Fixture.zone("America/Caracas"), Fixture.date("2016-04-25"), Fixture.date("2016-05-05")) shouldBe listOf(
            "BEGIN:VTIMEZONE", "TZID:America/Caracas",
            "BEGIN:STANDARD", "DTSTART:20160425T000000", "TZOFFSETFROM:-0430", "TZOFFSETTO:-0430", "END:STANDARD",
            "BEGIN:STANDARD", "DTSTART:20160501T023000", "TZOFFSETFROM:-0430", "TZOFFSETTO:-0400", "END:STANDARD",
            "END:VTIMEZONE",
        )
    }

    @Test fun vtimezoneHasStandardOffsetChangeVolgograd2020() {
        // Volgograd returned from +04 to +03 (MSK) at 02:00 local on 27 Dec 2020.
        ICSExport.vtimezone(Fixture.zone("Europe/Volgograd"), Fixture.date("2020-12-20"), Fixture.date("2021-01-05")) shouldBe listOf(
            "BEGIN:VTIMEZONE", "TZID:Europe/Volgograd",
            "BEGIN:STANDARD", "DTSTART:20201220T000000", "TZOFFSETFROM:+0400", "TZOFFSETTO:+0400", "END:STANDARD",
            "BEGIN:STANDARD", "DTSTART:20201227T020000", "TZOFFSETFROM:+0400", "TZOFFSETTO:+0300", "END:STANDARD",
            "END:VTIMEZONE",
        )
    }

    @Test fun vtimezoneHasSamoaSkippedDay() {
        // Samoa skipped 30 Dec 2011: 29 Dec 24:00 at −10:00 became 31 Dec 00:00 at +14:00.
        val lines = ICSExport.vtimezone(Fixture.zone("Pacific/Apia"), Fixture.date("2011-12-26"), Fixture.date("2012-01-02"))
        lines.count { it.startsWith("BEGIN:") } shouldBe 3 // VTIMEZONE, initial, the change
        lines.dropWhile { it != "DTSTART:20111230T000000" }.take(3) shouldBe
            listOf("DTSTART:20111230T000000", "TZOFFSETFROM:-1000", "TZOFFSETTO:+1400")
    }

    @Test fun offsetChangesAreExactAndComplete() {
        val zones = listOf(
            "Australia/Lord_Howe", "America/Santiago", "Asia/Gaza", "Pacific/Apia", "Europe/Volgograd", "America/Caracas", "Asia/Tokyo",
        )
        for (zoneID in zones) {
            val zone = Fixture.zone(zoneID)
            fun offset(seconds: Long) = zone.rules.getOffset(Instant.ofEpochSecond(seconds)).totalSeconds
            val lower = Fixture.date("2011-01-01").daysSinceEpoch * 86_400L
            val upper = Fixture.date("2031-01-01").daysSinceEpoch * 86_400L
            val changes = ICSExport.offsetChanges(zone, lower, upper)
            for (change in changes) {
                expect(change.from == offset(change.utcSeconds - 1) && change.to == offset(change.utcSeconds) && change.from != change.to, "$zoneID $change")
            }
            changes.map { it.utcSeconds } shouldBe changes.map { it.utcSeconds }.sorted()
            // As many changes as days on which the offset at UTC midnight differs from the next day's.
            val dailyChanges = (lower + 86_400..upper step 86_400).count { offset(it) != offset(it - 86_400) }
            expect(changes.size == dailyChanges, zoneID)
            ICSExport.offsetChanges(zone, lower, lower + 1) shouldBe emptyList()
        }
    }

    // XLSX styles part

    @Test fun serialDaysFollowTheExcel1900System() {
        val days = mapOf(
            "1899-12-31" to null, "1900-01-01" to 1, "1900-02-28" to 59,
            // Serial 60 is Excel's nonexistent 1900-02-29 (Lotus 1-2-3 bug), so 1 March is 61.
            "1900-03-01" to 61, "1970-01-01" to 25_569, "2000-01-01" to 36_526, "2026-10-19" to 46_314, "9999-12-31" to 2_958_465,
        )
        for ((date, serial) in days) expect(XLSXExport.serialDay(Fixture.date(date)) == serial, date)
    }

    @Test fun timesAreExactDayFractions() {
        XLSXExport.dayFraction(Fixture.time("00:00")) shouldBe "0.0"
        XLSXExport.dayFraction(Fixture.time("06:00")) shouldBe "0.25"
        XLSXExport.dayFraction(Fixture.time("12:00")) shouldBe "0.5"
        XLSXExport.dayFraction(Fixture.time("08:00")) shouldBe "0.3333333333333333"
        for (minute in 0 until LocalTime.minutesPerDay) {
            val text = XLSXExport.dayFraction(LocalTime.of(minute)!!)
            expect(Math.round(text.toDouble() * 1440).toInt() == minute, "$minute → $text")
        }
    }

    @Test fun workbookDeclaresAWellFormedStylesPart() {
        val parts = ZipReader.entries(XLSXExport.data(rows, labels)).associate { it.name to it.text }
        val styles = parts.getValue("xl/styles.xml")
        expect(ZipReader.isWellFormed(styles.toByteArray()))
        expect("""<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""" in
            parts.getValue("[Content_Types].xml"))
        expect("""<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""" in
            parts.getValue("xl/_rels/workbook.xml.rels"))
        expect("""<numFmt numFmtId="164" formatCode="yyyy-mm-dd"/>""" in styles)
        expect("""<numFmt numFmtId="165" formatCode="hh:mm"/>""" in styles)
        // One cellXfs entry per CellStyle, in order.
        val cellXfs = styles.substringAfter("<cellXfs").substringBefore("</cellXfs>")
        expect(cellXfs.startsWith(""" count="${XLSXExport.CellStyle.entries.size}">"""))
        val xfs = cellXfs.split("<xf ").drop(1)
        xfs.size shouldBe XLSXExport.CellStyle.entries.size
        expect(xfs[XLSXExport.CellStyle.date.ordinal].startsWith("numFmtId=\"164\""))
        expect(xfs[XLSXExport.CellStyle.time.ordinal].startsWith("numFmtId=\"165\""))
        expect("quotePrefix=\"1\"" in xfs[XLSXExport.CellStyle.formulaLikeText.ordinal])
        // Section order of CT_Stylesheet.
        val positions = listOf("<numFmts", "<fonts", "<fills", "<borders", "<cellStyleXfs", "<cellXfs", "<cellStyles").map(styles::indexOf)
        expect(positions.none { it < 0 })
        positions shouldBe positions.sorted()
    }

    @Test fun datesAndTimesAreNumbersTextStaysInline() {
        val rows = rows.with(1) { copy(subject = "=HYPERLINK(\"x\")") }.with(2) { copy(subject = "\uFF0B1") }
        val sheet = ZipReader.entries(XLSXExport.data(rows, labels)).first { it.name == "xl/worksheets/sheet1.xml" }
        expect(ZipReader.isWellFormed(sheet.bytes))
        val xml = sheet.text
        for (part in listOf(
            """<cols><col min="1" max="1" width="12" customWidth="1"/></cols>""",
            // Header stays text; row 2 is Monday 19 Oct 2026, 08:00–08:45.
            """<c r="A1" t="inlineStr"><is><t xml:space="preserve">Date</t></is></c>""",
            """<c r="A2" s="1"><v>46314</v></c><c r="B2" s="2"><v>0.3333333333333333</v></c>""",
            """<c r="C2" s="2"><v>0.3645833333333333</v></c><c r="D2" t="inlineStr">""",
            // Formula-like text: still an inline string (never a formula), with the quotePrefix style.
            """<c r="D3" s="3" t="inlineStr"><is><t xml:space="preserve">=HYPERLINK(&quot;x&quot;)</t>""",
            """<c r="D4" s="3" t="inlineStr"><is><t xml:space="preserve">""" + "\uFF0B1</t>",
        )) expect(part in xml, part)
        xml.split(""" s="1"><v>""").size - 1 shouldBe rows.size
        xml.split(""" s="2"><v>""").size - 1 shouldBe 2 * rows.size
        expect("<f>" !in xml && "<f " !in xml)
    }

    @Test fun dateBefore1900StaysText() {
        val data = XLSXExport.data(rows.take(1).with(0) { copy(date = Fixture.date("1899-12-31")) }, labels)
        expect("""<c r="A2" t="inlineStr"><is><t xml:space="preserve">1899-12-31</t></is></c>""" in
            ZipReader.entries(data).first { it.name == "xl/worksheets/sheet1.xml" }.text)
    }

    @Test fun csvFormulaRuleIsShared() {
        for (value in listOf("=1", "+1", "-1", "@x", "\t1", "\r1", " 1", "\uFF1D1", "\uFF0B1", "\uFF0D1", "\uFF201")) {
            expect(CSVExport.startsLikeFormula(value), value)
            expect(CSVExport.field(value).removePrefix("\"").startsWith("'"), value)
        }
        for (value in listOf("", "Math", "1-2", "'quoted")) expect(!CSVExport.startsLikeFormula(value), value)
    }
}

package sk.simondev.tabula.core.export

import java.io.ByteArrayInputStream
import java.util.UUID
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.schedule.ScheduleWorld

/**
 * A/B weeks (ISO week 43 = A, 44 = B) around the 25 Oct 2026 DST change in Bratislava, with a holiday on 29–30 Oct, a room
 * change and an added lesson on 20 Oct, and a cancellation on 27 Oct.
 */
class ExportWorld {
    val world = ScheduleWorld(RotationScheme.WeekCycle(WeekCycle(2, WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.strict, 0))))
    val mathA = world.lesson(world.math, Weekday.monday, period = 1, weeks = setOf(1))
    val physicsB = world.lesson(world.physics, Weekday.monday, period = 1, weeks = setOf(2))
    private val englishTue = world.lesson(world.english, Weekday.tuesday, period = 2)
    val added: EntityID<ScheduleOverride>

    init {
        world.lesson(world.english, Weekday.thursday, period = 1)
        world.holiday("2026-10-29", "2026-10-30")
        world.override("2026-10-20", OverrideChange.ModifyLesson(englishTue, LessonPatch(room = "B12")))
        added = world.override("2026-10-20", OverrideChange.AddLesson(OneOffLesson(world.physics, LessonSlot.Period(world.p[2], 1))))
        world.override("2026-10-27", OverrideChange.CancelLesson(englishTue))
    }

    val database = database(world)
    val rows = ExportRows.build(
        database, world.timetable.id, LocalDateRange(Fixture.date("2026-10-19"), Fixture.date("2026-10-30")), world.context,
    )

    companion object {
        val labels = ExportLabels("Date", "Start", "End", "Subject", "Room", "Teacher", "Change") { row ->
            if (row.status == ResolvedLesson.Status.cancelled) "Cancelled" else row.reasons.joinToString(" ")
        }

        fun database(world: ScheduleWorld) = TabulaDatabase(
            settings = AppSettings(meta = Fixture.meta()), timetables = listOf(world.timetable), subjects = world.subjects,
            bellSchedules = world.bellSchedules, lessons = world.lessons, terms = world.terms, breaks = world.breaks, overrides = world.overrides,
        )
    }
}

/** Reads with the JDK, which checks headers and CRCs itself. */
object ZipReader {
    class Entry(val name: String, val method: Int, val bytes: ByteArray) {
        val text get() = String(bytes)
    }

    fun entries(zip: ByteArray): List<Entry> {
        val fromStream = ZipInputStream(ByteArrayInputStream(zip)).use { stream ->
            generateSequence(stream::getNextEntry).map { entry -> stream.readBytes().let { Entry(entry.name, entry.method, it) } }.toList()
        }
        // The central directory lists the same entries.
        val file = java.io.File.createTempFile("tabula", ".zip")
        try {
            file.writeBytes(zip)
            java.util.zip.ZipFile(file).use { archive -> archive.entries().toList().map { it.name } shouldBe fromStream.map { it.name } }
        } finally {
            file.delete()
        }
        return fromStream
    }

    fun isWellFormed(xml: ByteArray): Boolean =
        runCatching { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(ByteArrayInputStream(xml)) }.isSuccess
}

class ExportTests {
    private val labels = ExportWorld.labels
    private val w = ExportWorld()

    private fun range(start: String, end: String) = LocalDateRange(Fixture.date(start), Fixture.date(end))
    private fun unfolded(data: ByteArray) = String(data).replace("\r\n ", "").split("\r\n").filter { it.isNotEmpty() }

    // Rows

    @Test fun rowsFollowRotationHolidayAndOverrides() {
        w.rows.map { "${it.date} ${it.start}-${it.end} ${it.subject} ${it.room ?: "-"} ${it.status}" } shouldBe listOf(
            "2026-10-19 08:00-08:45 Math 101 scheduled",
            "2026-10-20 08:55-09:40 English B12 modified",
            "2026-10-20 10:00-10:45 Physics - added",
            "2026-10-22 08:00-08:45 English 201 scheduled",
            "2026-10-26 08:00-08:45 Physics - scheduled",
            "2026-10-27 08:55-09:40 English 201 cancelled",
        )
        w.rows[0].teacher shouldBe "Novák"
        w.rows[0].sourceID shouldBe w.mathA.uuid
        w.rows[1].reasons shouldBe listOf(ModificationReason.roomChanged)
        w.rows[2].sourceID shouldBe w.added.uuid
        w.rows[4].sourceID shouldBe w.physicsB.uuid
    }

    @Test fun rowsEmptyForUnknownTimetableOrEmptyRange() {
        ExportRows.build(w.database, EntityID(UUID.randomUUID()), range("2026-10-19", "2026-10-19"), w.world.context) shouldBe emptyList()
        ExportRows.build(w.database, w.world.timetable.id, range("2026-10-20", "2026-10-19"), w.world.context) shouldBe emptyList()
    }

    /** The resolver entry point gives exactly the rows of the database entry point. */
    @Test fun resolverEntryPointMatchesDatabaseEntryPoint() {
        val range = range("2026-10-12", "2026-11-08")
        val resolver = ScheduleResolver.of(w.database, w.world.timetable.id, w.world.context)!!
        val reference = range.days.flatMap { date ->
            val resolution = resolver.resolution(date)
            resolution.schedule.entries.map { entry ->
                val sourceID = when (val source = entry.source) {
                    is ResolvedLesson.Source.Lesson -> source.id.uuid
                    is ResolvedLesson.Source.OneOff -> source.id.uuid
                }
                ExportRow(
                    entry.id, sourceID, entry.date, entry.startTime, entry.endTime, entry.subject.name, entry.room, entry.teacher, entry.status,
                    resolution.reasons(entry.id),
                )
            }
        }.toList()
        expect(reference.isNotEmpty())
        ExportRows.build(w.database, w.world.timetable.id, range, w.world.context) shouldBe reference
        ExportRows.build(resolver, range) shouldBe reference
        ExportRows.build(resolver, range("2026-10-20", "2026-10-19")) shouldBe emptyList()
    }

    // CSV

    @Test fun csvQuotesPerRFC4180AndNeutralisesFormulas() {
        CSVExport.field("plain") shouldBe "plain"
        CSVExport.field("a,b") shouldBe "\"a,b\""
        CSVExport.field("say \"hi\"") shouldBe "\"say \"\"hi\"\"\""
        CSVExport.field("two\nlines") shouldBe "\"two\nlines\""
        CSVExport.field("cr\r\nlf") shouldBe "\"cr\r\nlf\""
        CSVExport.field("=1+1") shouldBe "'=1+1"
        CSVExport.field(" =1") shouldBe "' =1"
        CSVExport.field("\uFF1D1") shouldBe "'\uFF1D1"
        CSVExport.field("\uFF20SUM") shouldBe "'\uFF20SUM"
        CSVExport.field("@x,y") shouldBe "\"'@x,y\""
        CSVExport.field("Fyzika č. 2") shouldBe "Fyzika č. 2"
    }

    @Test fun csvFileHasBOMHeaderAndCRLFRecords() {
        val data = CSVExport.data(w.rows, labels)
        data.take(3).map { it.toInt() and 255 } shouldBe listOf(0xEF, 0xBB, 0xBF)
        val records = String(data, 3, data.size - 3).split("\r\n")
        records.size shouldBe w.rows.size + 2
        records.last() shouldBe ""
        records[0] shouldBe "Date,Start,End,Subject,Room,Teacher,Change"
        records[1] shouldBe "2026-10-19,08:00,08:45,Math,101,Novák,"
        records[2] shouldBe "2026-10-20,08:55,09:40,English,B12,,roomChanged"
        records[6] shouldBe "2026-10-27,08:55,09:40,English,201,,Cancelled"
    }

    // ICS

    @Test fun icsEscapesText() {
        ICSExport.escape("""a,b;c\d""") shouldBe """a\,b\;c\\d"""
        ICSExport.escape("x\ny\r\nz") shouldBe """x\ny\nz"""
    }

    @Test fun icsFoldsAt75OctetsWithoutSplittingUTF8() {
        for (line in listOf("x".repeat(200), "SUMMARY:" + "čšž🎒".repeat(40), "SHORT:ok")) {
            val folded = ICSExport.fold(line)
            expect(folded.endsWith("\r\n"))
            folded.dropLast(2).split("\r\n").forEachIndexed { index, part ->
                expect(part.toByteArray().size <= 75)
                expect(index == 0 || part.startsWith(" "))
            }
            // Unfolding (remove CRLF + one space) restores the line, so no UTF-8 sequence was cut.
            folded.dropLast(2).replace("\r\n ", "") shouldBe line
        }
        ICSExport.fold("y".repeat(75)) shouldBe "y".repeat(75) + "\r\n"
    }

    @Test fun icsFixedZoneHasVTimezoneAcrossDSTChange() {
        val stamp = Fixture.utc("2026-10-31", "12:34", seconds = 56)
        val data = ICSExport.data(w.rows, labels, Fixture.zone("Europe/Bratislava"), stamp, calendarName = "School, 2026")
        expect('\n' !in String(data).replace("\r\n", ""))
        val lines = unfolded(data)
        lines.first() shouldBe "BEGIN:VCALENDAR"
        lines.last() shouldBe "END:VCALENDAR"
        expect("""X-WR-CALNAME:School\, 2026""" in lines)
        lines.dropWhile { it != "BEGIN:VTIMEZONE" }.takeWhile { it != "END:VTIMEZONE" } shouldBe listOf(
            "BEGIN:VTIMEZONE", "TZID:Europe/Bratislava",
            "BEGIN:DAYLIGHT", "DTSTART:20261019T000000", "TZOFFSETFROM:+0200", "TZOFFSETTO:+0200", "END:DAYLIGHT",
            "BEGIN:STANDARD", "DTSTART:20261025T030000", "TZOFFSETFROM:+0200", "TZOFFSETTO:+0100", "END:STANDARD",
        )
        lines.count { it == "BEGIN:VEVENT" } shouldBe 6
        lines.count { it == "DTSTAMP:20261031T123456Z" } shouldBe 6
        for (line in listOf(
            "UID:${w.mathA.uuidString}-20261019@tabula", "UID:${w.added.uuidString}-20261020@tabula",
            "DTSTART;TZID=Europe/Bratislava:20261019T080000", "DTSTART;TZID=Europe/Bratislava:20261026T080000",
            "DTEND;TZID=Europe/Bratislava:20261026T084500", "LOCATION:B12", "DESCRIPTION:Teacher: Novák", "DESCRIPTION:roomChanged",
        )) expect(line in lines, line)
        lines.count { it == "STATUS:CANCELLED" } shouldBe 1
        lines.filter { it.startsWith("UID:") }.toSet().size shouldBe 6
    }

    @Test fun icsVTimezoneWithoutTransitionAndSouthernZone() {
        ICSExport.vtimezone(Fixture.zone("Europe/Bratislava"), Fixture.date("2026-06-01"), Fixture.date("2026-06-30")) shouldBe listOf(
            "BEGIN:VTIMEZONE", "TZID:Europe/Bratislava", "BEGIN:DAYLIGHT", "DTSTART:20260601T000000", "TZOFFSETFROM:+0200",
            "TZOFFSETTO:+0200", "END:DAYLIGHT", "END:VTIMEZONE",
        )
        // Sydney starts DST on 4 Oct 2026 at 02:00 AEST (+1000 → +1100).
        val sydney = ICSExport.vtimezone(Fixture.zone("Australia/Sydney"), Fixture.date("2026-09-28"), Fixture.date("2026-10-09"))
        expect("DTSTART:20261004T020000" in sydney && "TZOFFSETTO:+1100" in sydney)
        ICSExport.offset(-12_600) shouldBe "-0330"
        ICSExport.offset(3_661) shouldBe "+010101"
    }

    @Test fun icsFollowDeviceUsesFloatingTimes() {
        val lines = unfolded(ICSExport.data(w.rows, labels, timeZone = null, stamp = Fixture.now))
        expect(lines.none { "TZID" in it || it == "BEGIN:VTIMEZONE" })
        expect("DTSTART:20261026T080000" in lines && "DTEND:20261026T084500" in lines)
        expect(lines.none { it.startsWith("DTSTART") && it.endsWith("Z") })
    }

    @Test fun icsEmptyHasNoTimezone() {
        String(ICSExport.data(emptyList(), labels, Fixture.zone("Europe/Bratislava"), Fixture.now)) shouldBe
            "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//Tabula//Timetable Export//EN\r\nCALSCALE:GREGORIAN\r\nEND:VCALENDAR\r\n"
    }

    // XLSX

    @Test fun xlsxIsAValidZipOfWellFormedParts() {
        val rows = w.rows.with(0) { copy(subject = "A&B <\"x\"> 'y' \u000B") }
        val entries = ZipReader.entries(XLSXExport.data(rows, labels, sheetName = "Rozvrh: 2026/27 [A]"))
        entries.map { it.name } shouldBe listOf(
            "[Content_Types].xml", "_rels/.rels", "xl/workbook.xml", "xl/_rels/workbook.xml.rels", "xl/worksheets/sheet1.xml", "xl/styles.xml",
        )
        for (entry in entries) {
            expect(entry.text.startsWith("<?xml"))
            expect(ZipReader.isWellFormed(entry.bytes), "${entry.name} is not well-formed XML")
        }
        expect("""<sheet name="Rozvrh 202627 A" sheetId="1" r:id="rId1"/>""" in entries[2].text)
        val sheet = entries[4].text
        expect("""<c r="A1" t="inlineStr"><is><t xml:space="preserve">Date</t></is></c>""" in sheet)
        expect("A&amp;B &lt;&quot;x&quot;&gt; &apos;y&apos; </t>" in sheet)
        expect("""<c r="G7" t="inlineStr"><is><t xml:space="preserve">Cancelled</t>""" in sheet)
        sheet.split("<row ").size - 1 shouldBe rows.size + 1
        entries[4].method shouldBe 8
    }

    @Test fun zipStoresWhenDeflateDoesNotHelpAndMatchesKnownCRC() {
        Zip.crc32("123456789".toByteArray()) shouldBe 0xCBF4_3926
        val entries = ZipReader.entries(Zip.archive(listOf("a.txt" to "x".toByteArray(), "b.txt" to "z".repeat(4096).toByteArray())))
        entries.map { it.method } shouldBe listOf(0, 8)
        entries[1].bytes.size shouldBe 4096
        entries[0].text shouldBe "x"
        XLSXExport.sanitizedSheetName("[]:*?/\\") shouldBe "Sheet1"
        XLSXExport.sanitizedSheetName("n".repeat(40)).length shouldBe 31
        XLSXExport.sanitizedSheetName("'Math'") shouldBe "Math"
        XLSXExport.sanitizedSheetName("''") shouldBe "Sheet1"
        XLSXExport.sanitizedSheetName("history") shouldBe "history_"
        XLSXExport.sanitizedSheetName("History 2") shouldBe "History 2"
    }

    // Size

    @Test fun fullTermStaysSmall() {
        val world = ScheduleWorld()
        val subjects = listOf(world.math, world.physics, world.english)
        for (weekday in Weekday.workweek) for (period in 1..6) world.lesson(subjects[period % 3], weekday, period)
        world.holiday("2026-12-23", "2027-01-06")
        val rows = ExportRows.build(ExportWorld.database(world), world.timetable.id, range("2026-09-01", "2027-01-31"), world.context)
        rows.size shouldBe 98 * 6 // 109 weekdays, 11 of them in the 23 Dec–6 Jan break
        val xlsx = XLSXExport.data(rows, labels)
        expect(CSVExport.data(rows, labels).size < 60_000)
        expect(ICSExport.data(rows, labels, world.context.timeZone, Fixture.now).size < 300_000)
        expect(xlsx.size < 40_000)
        ZipReader.entries(xlsx).size shouldBe 6
    }
}

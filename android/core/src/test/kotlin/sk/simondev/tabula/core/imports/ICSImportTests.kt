package sk.simondev.tabula.core.imports

import java.time.Duration
import kotlin.random.Random
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertTimeout
import org.junit.jupiter.api.function.Executable
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.export.ExportWorld
import sk.simondev.tabula.core.export.ICSExport
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.share.*
import sk.simondev.tabula.core.support.SequentialIDGenerator

internal val bratislava = CalendarContext(Fixture.zone("Europe/Bratislava"), Weekday.monday)
private val today = date("2026-12-28")

internal fun calendar(lines: String): ByteArray = "BEGIN:VCALENDAR\nVERSION:2.0\n$lines\nEND:VCALENDAR\n".replace("\n", "\r\n").toByteArray()
internal fun event(lines: String, summary: String = "Math") = "BEGIN:VEVENT\nSUMMARY:$summary\n$lines\nEND:VEVENT"

internal fun run(data: ByteArray, context: CalendarContext = bratislava, languages: List<String> = listOf("en")) =
    ICSImport.result(data, context.timeZone, today, languages, "Timetable", "No school")

/** What the timetable shows after the real share import: every resolved lesson of the period and a bit around it. */
internal fun resolved(payload: SharePayloadV1, context: CalendarContext = bratislava, padding: Int = 21): List<ICSOccurrence> {
    val imported = ShareImport.materialize(payload, SequentialIDGenerator(0x1C5), TestClock(), Fixture.now)
    val database = imported.inserted(TabulaDatabase(settings = AppSettings(meta = Fixture.meta())))
    database.validate().filter { it.severity == ValidationIssue.Severity.error } shouldBe emptyList()
    val period = ICSImport.period(today)
    return ScheduleResolver.of(database, imported.timetable.id, context)!!
        .days(LocalDateRange(period.start.adding(days = -padding), period.end.adding(days = padding))).flatMap { it.entries }
        .map { ICSOccurrence(it.date, it.startTime, it.endTime, it.subject.name, it.lessonType, it.room) }
}

internal fun lines(occurrences: Collection<ICSOccurrence>): List<String> = occurrences.map {
    "${it.date} ${it.start}-${it.end} ${it.subject} ${it.lessonType?.rawValue ?: "-"} ${it.room ?: "-"}"
}.sorted()

/** Imports, checks the invariant and returns the result. */
internal fun checked(data: ByteArray, context: CalendarContext = bratislava, languages: List<String> = listOf("en")): ICSImportResult {
    val result = run(data, context, languages)
    lines(resolved(result.payload, context)) shouldBe lines(result.occurrences)
    return result
}

private fun dates(data: ByteArray) = checked(data).occurrences.map { "${it.date} ${it.start}" }
private fun range(start: String, end: String = start) = LocalDateRange(date(start), date(end))

/** Calendar import: reader, pattern finding, and the invariant "resolves to exactly the file's occurrences". */
class ICSImportTests {
    // Reader

    @Test fun foldsEscapesAndParameters() {
        val result = checked(calendar("""
            X-WR-CALNAME:Zimný semester
            BEGIN:VEVENT
            summary;LANGUAGE="x;y:z":Lineárna algebra\, geo
             metria \; úvod\nII \\ x
            LOCATION;ALTREP="http://a:b/;c":Miestnosť 12
            DTSTART;TZID="Europe/Bratislava";X-A=1:20270104T080000
            DTEND;TZID="Europe/Bratislava":20270104T093000
            BEGIN:VALARM
            SUMMARY:not this
            TRIGGER:-PT15M
            END:VALARM
            END:VEVENT
        """.trimIndent()))
        lines(result.occurrences) shouldBe listOf("2027-01-04 08:00-09:30 Lineárna algebra, geometria ; úvod II \\ x - Miestnosť 12")
        result.payload.timetable.name shouldBe "Zimný semester"
        result.notices shouldBe emptyList()
    }

    @Test fun foldInsideACharacterAndBareLineFeeds() {
        val data = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:F".toByteArray() +
            0xC3.toByte() + "\n ".toByteArray() + 0xA9.toByte() + // é cut in two
            "\nDTSTART:20270104T080000\nDURATION:PT1H30M\nEND:VEVENT\nEND:VCALENDAR".toByteArray()
        lines(checked(data).occurrences) shouldBe listOf("2027-01-04 08:00-09:30 Fé - -")
    }

    // Rules

    @Test fun rules() {
        fun rule(rule: String, more: String = "") = dates(calendar(event(
            "DTSTART;TZID=Europe/Bratislava:20270105T080000\nDTEND;TZID=Europe/Bratislava:20270105T090000\nRRULE:$rule$more",
        ))).map { it.substring(5, 10) }
        rule("FREQ=WEEKLY;COUNT=3") shouldBe listOf("01-05", "01-12", "01-19")
        rule("FREQ=DAILY;INTERVAL=2;UNTIL=20270109T070000Z") shouldBe listOf("01-05", "01-07", "01-09")
        // UNTIL is one hour behind the wall clock.
        rule("FREQ=DAILY;INTERVAL=2;UNTIL=20270109T065959Z") shouldBe listOf("01-05", "01-07")
        rule("FREQ=WEEKLY;BYDAY=TU,TH;UNTIL=20270114") shouldBe listOf("01-05", "01-07", "01-12", "01-14")
        rule("FREQ=DAILY;BYDAY=MO,TU;COUNT=3") shouldBe listOf("01-05", "01-11", "01-12")
        // RFC 5545 §3.8.5.3: the same rule with another week start.
        rule("FREQ=WEEKLY;INTERVAL=2;COUNT=4;BYDAY=TU,SU;WKST=MO") shouldBe listOf("01-05", "01-10", "01-19", "01-24")
        rule("FREQ=WEEKLY;INTERVAL=2;COUNT=4;BYDAY=TU,SU;WKST=SU") shouldBe listOf("01-05", "01-17", "01-19", "01-31")
        // DTSTART counts even when the rule does not name its day.
        rule("FREQ=WEEKLY;BYDAY=WE;COUNT=3") shouldBe listOf("01-05", "01-06", "01-13")
        // EXDATE: with zone, UTC, without zone, whole day; excluded dates still count.
        rule(
            "FREQ=WEEKLY;COUNT=5",
            "\nEXDATE;TZID=Europe/Bratislava:20270105T080000\nEXDATE:20270112T070000Z,20270119T080000\nEXDATE;VALUE=DATE:20270126",
        ) shouldBe listOf("02-02")
        rule(
            "FREQ=WEEKLY;COUNT=1",
            "\nRDATE;TZID=Europe/Bratislava:20270108T080000,20270105T080000\nRDATE;VALUE=PERIOD:20270111T070000Z/PT45M",
        ) shouldBe listOf("01-05", "01-08", "01-11")
        for (unsupported in listOf(
            "FREQ=MONTHLY", "FREQ=WEEKLY;BYDAY=1MO", "FREQ=WEEKLY;INTERVAL=0", "FREQ=WEEKLY;BYSETPOS=1", "COUNT=3", "x",
            "FREQ=WEEKLY;COUNT=3\nEXRULE:FREQ=WEEKLY", "FREQ=WEEKLY;INTERVAL=99999999999999999999",
        )) rule(unsupported) shouldBe listOf("01-05")
    }

    @Test fun replacementsAndCancellations() {
        val zone = "TZID=Europe/Bratislava"
        val master = event("UID:a\nDTSTART;$zone:20270105T080000\nDTEND;$zone:20270105T090000\nRRULE:FREQ=WEEKLY;COUNT=5")
        val moved = event("UID:a\nSEQUENCE:2\nRECURRENCE-ID;$zone:20270112T080000\nDTSTART;$zone:20270113T100000\nDTEND;$zone:20270113T110000")
        val older = event("UID:a\nSEQUENCE:1\nRECURRENCE-ID;$zone:20270112T080000\nDTSTART:20270114T100000\nDTEND:20270114T110000")
        val cancelled = event("UID:a\nRECURRENCE-ID:20270119T070000Z\nSTATUS:CANCELLED\nDTSTART:20270119T070000Z\nDTEND:20270119T080000Z")
        val whole = event("UID:b\nSTATUS:cancelled\nDTSTART:20270106T080000\nDTEND:20270106T090000")
        val other = event("UID:c\nRECURRENCE-ID:20270202T070000Z\nDTSTART:20270203T080000\nDTEND:20270203T090000")
        // The replacements may come before their series.
        dates(calendar(listOf(moved, older, master, cancelled, whole, other).joinToString("\n"))) shouldBe
            listOf("2027-01-05 08:00", "2027-01-13 10:00", "2027-01-26 08:00", "2027-02-02 08:00", "2027-02-03 08:00")
    }

    // Time zones

    @Test fun zones() {
        fun times(zone: String, extra: String = ""): Pair<String, List<ICSImportNotice>> {
            val result = checked(calendar(extra + event("DTSTART;TZID=$zone:20270601T080000\nDTEND;TZID=$zone:20270601T090000")))
            return result.occurrences[0].start.isoString to result.notices
        }
        for (same in listOf(
            "Central Europe Standard Time", "W. Europe Standard Time", "Europe/Prague", "/freeassociation.sourceforge.net/Europe/Prague",
            "/mozilla.org/20050126_1/Europe/Bratislava",
        )) times(same) shouldBe ("08:00" to emptyList())
        times("GMT Standard Time") shouldBe ("09:00" to listOf(ICSImportNotice.ConvertedTimeZone("Europe/London")))
        times("/x.org/1/America/Argentina/Ushuaia").first shouldBe "13:00"
        times("Moon Time") shouldBe ("08:00" to listOf(ICSImportNotice.UnknownTimeZone))
        times("My Zone", "BEGIN:VTIMEZONE\nTZID:My Zone\nX-LIC-LOCATION:Europe/London\nEND:VTIMEZONE\n").first shouldBe "09:00"
        WindowsTimeZones.identifiers.filterValues { timeZone(it) == null } shouldBe emptyMap()
        WindowsTimeZones.identifiers.size shouldBe 142
    }

    /**
     * A UTC series keeps its instant, so its wall-clock time changes with daylight saving; a zoned one does not. The two zones below
     * change on different days (14 and 28 March 2027).
     */
    @Test fun daylightSaving() {
        fun series(start: String) = checked(calendar(event("$start\nDURATION:PT1H\nRRULE:FREQ=WEEKLY;COUNT=5")))
        fun starts(start: String) = series(start).occurrences.map { it.start.isoString }
        starts("DTSTART:20270308T070000Z") shouldBe listOf("08:00", "08:00", "08:00", "09:00", "09:00")
        series("DTSTART;TZID=Europe/Bratislava:20270308T080000").payload.lessons.size shouldBe 1
        starts("DTSTART;TZID=America/New_York:20270308T080000") shouldBe listOf("14:00", "13:00", "13:00", "14:00", "14:00")
    }

    // Pattern

    @Test fun holidaysAndHoles() {
        // Lessons on Monday, Tuesday and Wednesday; two weeks off at Christmas, one single Tuesday lesson cancelled.
        val events = listOf("20261116", "20261117", "20261118").mapIndexed { index, day ->
            val skipped = (0 until 14).map { date("2026-11-16").adding(days = index + 7 * it).isoString }
                .filter { it in "2026-12-21".."2027-01-01" || it == "2027-01-12" }.joinToString("") { "\nEXDATE:${it.replace("-", "")}T080000" }
            event("DTSTART:${day}T080000\nDTEND:${day}T090000\nRRULE:FREQ=WEEKLY;COUNT=14$skipped", "S$index")
        }
        val extra = event("DTSTART:20270112T120000\nDTEND:20270112T130000", "Visit")
        val payload = checked(calendar((events + extra).joinToString("\n"))).payload
        payload.breaks shouldBe listOf(ShareBreak("No school", range("2026-12-21", "2026-12-30"), BreakKind.noSchool))
        // Tuesday is split around 12 January, where another lesson takes place.
        payload.lessons.size shouldBe 5
        payload.timetable.rotation shouldBe RotationScheme.None
        payload.timetable.enabledDays shouldBe Weekday.workweek
    }

    /** 2026 has 53 ISO weeks: "odd weeks" and "every second week" part in January 2027. */
    @Test fun alternatingWeeksOverALongYear() {
        fun series(vararg dates: String) =
            checked(calendar(dates.joinToString("\n") { event("DTSTART:${it}T080000\nDTEND:${it}T090000") })).payload
        fun weekCycle(anchor: WeekCycleAnchor) = RotationScheme.WeekCycle(WeekCycle(2, anchor))
        val odd = series("20261116", "20261130", "20261214", "20261228", "20270104", "20270118", "20270201")
        odd.lessons.map { it.cycleWeeks } shouldBe listOf(setOf(1))
        odd.timetable.rotation shouldBe weekCycle(WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.strict, 0))
        val second = series("20261116", "20261130", "20261214", "20261228", "20270111", "20270125", "20270208")
        second.lessons.size shouldBe 1
        second.timetable.rotation shouldBe weekCycle(WeekCycleAnchor.ReferenceWeek(date("2026-11-16"), 1))
        // Two dates are no rotation.
        series("20270104", "20270118").timetable.rotation shouldBe RotationScheme.None
    }

    // Titles

    @Test fun lessonTypesLeaveTheTitle() {
        fun split(title: String, language: String = "en") =
            ICSExpansion.splitTitle(title, listOf(language)).let { (subject, type) -> "$subject|${type?.rawValue ?: "-"}" }
        split("Physics (Lecture)") shouldBe "Physics|lecture"
        split("Lecture: Physics 1") shouldBe "Physics 1|lecture"
        split("Fyzika 2 - cvičenie", "sk") shouldBe "Fyzika 2|tutorial"
        split("Databázy (P)", "sk") shouldBe "Databázy|lecture"
        split("Databázy (P) skupina 3", "ja") shouldBe "Databázy (P) skupina 3|-"
        split("VL Analysis I", "de") shouldBe "Analysis I|lecture"
        split("Analysis I UE", "de") shouldBe "Analysis I|tutorial"
        split("INF-101, Seminar, Group B") shouldBe "INF-101, Group B|seminar"
        split("PHYS_LEC_01") shouldBe "PHYS_01|lecture"
        split("E-Lab") shouldBe "E-Lab|-"
        split("Chemistry Lab") shouldBe "Chemistry|lab"
        split("Labor Economics") shouldBe "Labor Economics|-"
        split("Seminar") shouldBe "Seminar|seminar"
        split("Art ea") shouldBe "Art ea|-"
        split("(((") shouldBe "(((|-"
        split("") shouldBe "|-"
    }

    // Notices and errors

    @Test fun whatIsLeftOutIsCounted() {
        val result = checked(calendar(listOf(
            event("DTSTART:20270104T080000\nDTEND:20270104T090000"),
            event("DTSTART;VALUE=DATE:20270104\nRRULE:FREQ=YEARLY"), event("DTSTART:20270105"),
            event("DTSTART:20270104T220000\nDTEND:20270105T000000\nRRULE:FREQ=WEEKLY;COUNT=9"),
            event("DTSTART:20270104T080000"), event("DTSTART:20270104T080000\nDTEND:20270104T080000"),
            event("DTSTART:20270104T080000\nDURATION:-PT1H"), event("DTSTART:tomorrow"),
            event("DTSTART:20270104T080000\nDTEND:20270104T090000", " "),
            event("DTSTART:20270106T080000\nDTEND:20270106T090000\nRRULE:FREQ=MONTHLY"),
        ).joinToString("\n")))
        result.occurrences.size shouldBe 2
        result.notices shouldBe listOf(
            ICSImportNotice.UnsupportedRepeat(1), ICSImportNotice.AllDay(2), ICSImportNotice.OverMidnight(1), ICSImportNotice.Unreadable(5),
        )
    }

    @Test fun endlessAndOldRepetitionsAreCut() {
        val old = "DTSTART:20100104T080000\nDTEND:20100104T090000\nRRULE:FREQ=WEEKLY"
        val result = checked(calendar(event(old)))
        result.notices shouldBe listOf(ICSImportNotice.OnlyPeriod(range("2025-12-28", "2028-12-27")))
        result.occurrences.size shouldBe 157
        result.payload.lessons.size shouldBe 1
        failsWith(ICSImportError.NoLessons) { run(calendar(event("$old;COUNT=20"))) }
    }

    @Test fun typedErrors() {
        val good = event("DTSTART:20270104T080000\nDTEND:20270104T090000")
        // 201 subjects do not fit a timetable.
        val many = (0 until 201).joinToString("\n") { event("DTSTART:20270104T080000\nDTEND:20270104T090000", "S$it") }
        for ((data, error) in listOf(
            ByteArray(0) to ICSImportError.NotACalendar,
            "<!DOCTYPE html><html><body>Sign in: now</body></html>".toByteArray() to ICSImportError.NotACalendar,
            "END:VCALENDAR".toByteArray() to ICSImportError.NotACalendar,
            calendar("") to ICSImportError.NoLessons,
            "BEGIN:VCALENDAR\n$good\n".toByteArray() to ICSImportError.Damaged,
            "BEGIN:VCALENDAR\nBEGIN:VEVENT\nDTSTART:2027".toByteArray() to ICSImportError.Damaged,
            calendar("BEGIN:VEVENT\nSUMMARY:a\n$good") to ICSImportError.Damaged,
            calendar("$good\nEND:VEVENT") to ICSImportError.Damaged,
            calendar("BEGIN:X\n".repeat(100_000)) to ICSImportError.Damaged,
            ByteArray(ICSImport.maxBytes + 1) to ICSImportError.TooLarge,
            "\n".repeat(200_001).toByteArray() to ICSImportError.TooLarge,
            calendar(many) to ICSImportError.TooLarge,
        )) failsWith(error) { run(data) }
    }

    /** The slowest inputs found: each must end quickly, with a result or a typed error (generous limit). */
    @Test fun theWorkOfReplacementsIsLimited() {
        fun many(count: Int, series: Int) = calendar(
            ((0 until count).map {
                val stamp = "202701%02dT%02d%02d00".format(1 + it / 1_440, it / 60 % 24, it % 60)
                event("UID:a\nRECURRENCE-ID:$stamp\nDTSTART:20270201T080000\nDURATION:PT1H")
            } + List(series) { event("UID:a\nDTSTART:20270104T080000\nDURATION:PT1H") }).joinToString("\n"),
        )
        expectThrows<ICSImportError.TooLarge> { run(many(2_000, series = 600)) } // 1.2 million exclusions
        run(many(500, series = 1))
    }

    @Test fun hostileInputIsFast() {
        val body = "DTSTART:19700101T080000\nDTEND:19700101T090000\nRRULE:FREQ=DAILY"
        val filler = "x".repeat(5_000_000)
        val hour = "DTSTART:20270104T080000\nDURATION:PT1H"
        for ((name, data) in listOf(
            "many endless rules" to calendar(List(20_000) { event(body) }.joinToString("\n")),
            "huge count" to calendar(event("DTSTART:00010101T080000\nDURATION:PT1H\nRRULE:FREQ=DAILY;COUNT=9223372036854775807")),
            "one long line" to calendar(event(hour, filler)),
            "many commas" to calendar(event("$hour\nRDATE:" + "20270104T080000,".repeat(300_000))),
            "quoted parameter" to calendar("BEGIN:VEVENT\nSUMMARY;X=\"$filler\nEND:VEVENT"),
            "brackets" to calendar(event(hour, "(".repeat(4_000_000))),
            "no colons" to filler.toByteArray(), "folds" to "\n ".repeat(199_000).toByteArray(), "zeros" to ByteArray(ICSImport.maxBytes),
            // Every series with this UID has to leave out every replaced instance.
            "many replacements" to calendar((0 until 4_000).joinToString("\n") { index ->
                val stamp = "2027010%dT%02d%02d00".format(1 + index / 1_440, index / 60 % 24, index % 60)
                event("UID:a\nRECURRENCE-ID:$stamp\nDTSTART:$stamp\nDURATION:PT1M") + "\n" + event("UID:a\nDTSTART:$stamp\nDURATION:PT1M")
            }),
            // Beyond 32 bits and beyond `Instant`.
            "endless length" to calendar(event("DTSTART:20270104T080000\nDURATION:P" + "999999W".repeat(700_000))),
        )) assertTimeout(Duration.ofSeconds(10), Executable { try { run(data) } catch (_: ICSImportError) {} }, name)
    }

    /** Random damage never crashes. */
    @Test fun mutatedFilesNeverCrash() {
        val rng = TestRNG(0x1C5)
        val base = ICSGenerator.make(rng).data.toList()
        repeat(300) {
            val bytes = ArrayList(base)
            repeat(rng.nextInt(1, 7)) {
                val index = rng.nextInt(bytes.size)
                when (rng.nextInt(3)) {
                    0 -> bytes[index] = rng.nextInt(256).toByte()
                    1 -> bytes.removeAt(index)
                    else -> bytes.addAll(index, bytes.subList(maxOf(0, index - 30), index).toList())
                }
            }
            try {
                run(bytes.toByteArray())
            } catch (_: ICSImportError) {
            }
        }
    }

    // The invariant

    /**
     * Generated calendars (see [ICSGenerator]): the file's occurrences, worked out day by day without the reader, are what the import
     * finds and what the imported timetable shows.
     */
    @Test fun importedTimetableShowsExactlyTheFile() {
        val rng = TestRNG(20261228)
        val budget = FailureBudget(3)
        repeat(120) { round ->
            val sample = ICSGenerator.make(rng)
            val expected = lines(sample.expected)
            if (expected.isEmpty()) return@repeat
            val result = run(sample.data, sample.context)
            for ((name, found) in listOf("reader" to lines(result.occurrences), "timetable" to lines(resolved(result.payload, sample.context)))) {
                if (found != expected) budget.record(
                    "round $round $name: ${found.size} of ${expected.size}; extra ${(found - expected.toSet()).take(3)} missing ${(expected - found.toSet()).take(3)}",
                )
            }
        }
        budget.verify()
    }

    /** The pattern finder alone, on sets no calendar would have: any set of dates comes back exactly. */
    @Test fun anySetOfDatesComesBack() {
        val rng = TestRNG(53)
        val budget = FailureBudget(3)
        repeat(150) { round ->
            val occurrences = HashSet<ICSOccurrence>()
            val start = date("2026-09-01").adding(days = rng.nextInt(201))
            val density = rng.nextInt(1, 11)
            val step = listOf(1, 1, 2, 3).random(rng)
            for (lesson in 0 until rng.nextInt(1, 5)) {
                val first = start.adding(days = rng.nextInt(7))
                val hour = rng.nextInt(8, 10)
                for (week in 0 until rng.nextInt(1, 41) step step) if (rng.nextInt(1, 11) <= density) {
                    occurrences += ICSOccurrence(first.adding(days = 7 * week), LocalTime.of(hour, 0)!!, LocalTime.of(hour, 45)!!, "S${lesson % 2}")
                }
            }
            if (occurrences.isEmpty()) return@repeat
            val sorted = occurrences.sortedWith(compareBy({ it.date }, { it.start }, { it.subject }))
            val payload = ICSTimetable.payload(sorted, "T", "No school")
            if (lines(resolved(payload)) != lines(occurrences)) budget.record("round $round: ${sorted.map { "${it.date} ${it.start}" }}")
        }
        budget.verify()
    }

    // Real exports

    @Test fun ownExportComesBack() {
        val world = ExportWorld()
        val context = world.world.context
        val expected = world.rows.filter { it.status != ResolvedLesson.Status.cancelled }
            .map { ICSOccurrence(it.date, it.start, it.end, it.subject, room = it.room) }
        for (zone in listOf(null, context.timeZone)) {
            val result = checked(ICSExport.data(world.rows, ExportWorld.labels, zone, Fixture.now, "Škola"), context)
            lines(result.occurrences) shouldBe lines(expected)
            result.payload.timetable.name shouldBe "Škola"
            result.notices shouldBe emptyList()
        }
    }

    /** Google Calendar: IANA zones, a moved and a deleted instance, an endless rule, a birthday. */
    @Test fun googleCalendar() {
        val result = checked(calendar("""
            PRODID:-//Google Inc//Google Calendar 70.9054//EN
            CALSCALE:GREGORIAN
            METHOD:PUBLISH
            X-WR-CALNAME:Uni
            X-WR-TIMEZONE:Europe/Bratislava
            BEGIN:VTIMEZONE
            TZID:Europe/Bratislava
            X-LIC-LOCATION:Europe/Bratislava
            BEGIN:DAYLIGHT
            TZOFFSETFROM:+0100
            TZOFFSETTO:+0200
            TZNAME:CEST
            DTSTART:19700329T020000
            RRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=-1SU
            END:DAYLIGHT
            END:VTIMEZONE
            BEGIN:VEVENT
            DTSTART;TZID=Europe/Bratislava:20260921T100000
            DTEND;TZID=Europe/Bratislava:20260921T113000
            RRULE:FREQ=WEEKLY;WKST=MO;UNTIL=20261213T225959Z;BYDAY=MO,WE
            EXDATE;TZID=Europe/Bratislava:20261026T100000
            DTSTAMP:20261228T100000Z
            UID:7kukuqrfedlm2f9t0vp8@google.com
            SEQUENCE:0
            STATUS:CONFIRMED
            SUMMARY:Algorithms (Lecture)
            LOCATION:FIIT\, Aula Magna
            TRANSP:OPAQUE
            END:VEVENT
            BEGIN:VEVENT
            DTSTART;TZID=Europe/Bratislava:20261008T140000
            DTEND;TZID=Europe/Bratislava:20261008T153000
            UID:7kukuqrfedlm2f9t0vp8@google.com
            RECURRENCE-ID;TZID=Europe/Bratislava:20261007T100000
            SEQUENCE:1
            SUMMARY:Algorithms (Lecture)
            LOCATION:FIIT\, Aula Magna
            END:VEVENT
            BEGIN:VEVENT
            DTSTART;TZID=Europe/Bratislava:20260922T180000
            DTEND;TZID=Europe/Bratislava:20260922T190000
            RRULE:FREQ=WEEKLY;BYDAY=TU
            UID:2@google.com
            SUMMARY:Choir
            END:VEVENT
            BEGIN:VEVENT
            DTSTART;VALUE=DATE:20270214
            DTEND;VALUE=DATE:20270215
            RRULE:FREQ=YEARLY
            UID:3@google.com
            SUMMARY:Birthday
            END:VEVENT
        """.trimIndent()))
        val lectures = result.occurrences.filter { it.subject == "Algorithms" }
        lectures.size shouldBe 23
        expect(lectures.all { it.lessonType == LessonType.lecture && it.room == "FIIT, Aula Magna" })
        expect(lectures.any { it.date == date("2026-10-08") } && lectures.none { it.date == date("2026-10-07") })
        result.payload.subjects.map { it.name } shouldBe listOf("Algorithms", "Choir")
        result.notices shouldBe listOf(ICSImportNotice.OnlyPeriod(ICSImport.period(today)), ICSImportNotice.AllDay(1))
        // Days whose only lesson was moved or cancelled.
        result.payload.breaks.map { it.range } shouldBe listOf(range("2026-10-07"), range("2026-10-26"))
    }

    /** Outlook: Windows zone names, a VTIMEZONE of the same name, every second week. */
    @Test fun outlook() {
        val result = checked(calendar("""
            PRODID:-//Microsoft Corporation//Outlook 16.0 MIMEDIR//EN
            METHOD:PUBLISH
            BEGIN:VTIMEZONE
            TZID:Central Europe Standard Time
            BEGIN:STANDARD
            DTSTART:16011028T030000
            RRULE:FREQ=YEARLY;BYDAY=-1SU;BYMONTH=10
            TZOFFSETFROM:+0200
            TZOFFSETTO:+0100
            END:STANDARD
            END:VTIMEZONE
            BEGIN:VEVENT
            CLASS:PUBLIC
            DTEND;TZID="Central Europe Standard Time":20270216T094500
            DTSTART;TZID="Central Europe Standard Time":20270216T080000
            LOCATION:B-204
            RRULE:FREQ=WEEKLY;COUNT=6;INTERVAL=2;BYDAY=TU
            SUMMARY;LANGUAGE=sk:Štatistika - cvičenie
            UID:040000008200E00074C5B7101A82E008
            X-MICROSOFT-CDO-BUSYSTATUS:BUSY
            END:VEVENT
        """.trimIndent()))
        // ISO weeks 7, 9 … 17.
        val lesson = result.payload.lessons.single()
        lesson.cycleWeeks shouldBe setOf(1)
        lesson.lessonType shouldBe LessonType.tutorial
        lesson.slot shouldBe ShareLessonSlot.Time(time("08:00"), time("09:45"))
        result.payload.subjects[0].name shouldBe "Štatistika"
        result.notices shouldBe emptyList()
    }

    /** TimeEdit, Untis, AIS2: one event a week in UTC or local time, without any rule; free weeks are simply absent. */
    @Test fun singleEventsPerWeek() {
        val events = (0 until 13).filter { it != 6 }.flatMap { week ->
            listOf(
                Quad(0, 8, "Databázové systémy - Prednáška", "AB300"), Quad(0, 10, "Databázové systémy - Cvičenie", "C104"), Quad(3, 13, "Angličtina 2", "D1"),
            ).map { (offset, hour, title, room) ->
                val start = bratislava.date(date("2027-02-15").adding(days = 7 * week + offset), LocalTime.of(hour, 0)!!).epochSecond
                fun stamp(seconds: Long) = ICSExport.format(localSeconds = seconds) + "Z"
                event("UID:$week-$offset-$hour\nDTSTART:${stamp(start)}\nDTEND:${stamp(start + 100 * 60)}\nLOCATION:$room", title)
            }
        }
        val result = checked(calendar(events.joinToString("\n")), languages = listOf("sk"))
        result.payload.subjects.map { it.name } shouldBe listOf("Databázové systémy", "Angličtina 2")
        result.payload.lessons.map { it.lessonType } shouldBe listOf(LessonType.lecture, LessonType.tutorial, null)
        result.payload.breaks.map { it.range } shouldBe listOf(range("2027-03-29", "2027-04-01"))
        result.payload.timetable.timeStructure shouldBe ShareTimeStructure.FreeForm(100)
        result.notices shouldBe emptyList()
    }

    // Links

    @Test fun links() {
        ICSLink.url(" webcal://cloud.timeedit.net/x/ri1.ics?a=1&b=%20 \n") shouldBe "https://cloud.timeedit.net/x/ri1.ics?a=1&b=%20"
        ICSLink.url("HTTP://ais2.example.sk:80/cal.ics") shouldBe "https://ais2.example.sk/cal.ics"
        ICSLink.url("https://a.example:8443/cal") shouldBe "https://a.example:8443/cal"
        ICSLink.url("<webcals://a.example/c>") shouldBe "https://a.example/c"
        ICSLink.url("a.example/c.ics") shouldBe "https://a.example/c.ics"
        for (bad in listOf(
            "", "hello", "ftp://a.example/c", "file:///etc/passwd", "https://", "https:///x", "javascript:alert(1)", "https://a b.example",
            "https://localhost/x", "https://a.example/" + "x".repeat(5000),
        )) failsWith(ICSLinkProblem.NotALink) { ICSLink.url(bad) }
        failsWith(ICSLinkProblem.HasLogin) { ICSLink.url("https://me:secret@a.example/c.ics") }
    }
}

/**
 * Builds random calendars together with their occurrences. The expected set is counted day by day from the plan of each series and
 * shares only `CalendarContext` (instant ↔ wall clock) with the code under test.
 */
object ICSGenerator {
    class Sample(val data: ByteArray, val expected: Set<ICSOccurrence>, val context: CalendarContext)

    fun make(rng: Random): Sample {
        fun context(zone: String) = CalendarContext(Fixture.zone(zone), Weekday.monday)
        val target = context(listOf("Europe/Bratislava", "America/New_York", "Asia/Tokyo").random(rng))
        val period = ICSImport.period(today)
        val lines = ArrayList<String>()
        val expected = HashSet<ICSOccurrence>()
        // Days without school, left out of most series.
        val holiday = date("2026-12-20").adding(days = rng.nextInt(-30, 31))
        val holidays = LocalDateRange(holiday, holiday.adding(days = rng.nextInt(17)))

        for (number in 0 until rng.nextInt(1, 7)) {
            // Zone of the series: floating, the target's, another one, or UTC.
            val zoneKind = rng.nextInt(6)
            val zone = if (zoneKind == 4) context("Europe/London") else if (zoneKind == 5) context("UTC") else target
            val prefix = if (zoneKind == 0 || zoneKind == 5) "" else ";TZID=${zone.timeZone.id}"
            val suffix = if (zoneKind == 5) "Z" else ""
            val start = date("2026-08-20").adding(days = rng.nextInt(221))
            val time = LocalTime.of(rng.nextInt(7 * 12, 15 * 12 + 1) * 5)!!
            val minutes = listOf(45, 50, 90, 120).random(rng)
            val subject = "Subject ${number % 3}"
            val type = listOf(null, LessonType.lecture, LessonType.lab).random(rng)
            val room = if (rng.nextBoolean()) "R${number % 2}" else null
            val summary = subject + if (type == LessonType.lecture) " (Lecture)" else if (type == LessonType.lab) " - Lab" else ""

            fun text(date: LocalDate, time: LocalTime) = "$prefix:${ICSExport.format(date, time)}$suffix"
            fun add(date: LocalDate, time: LocalTime) {
                val from = target.local(zone.date(date, time))
                val to = target.local(zone.date(date, time).plusSeconds(minutes * 60L))
                if (from.date == to.date && from.date in period) expected += ICSOccurrence(from.date, from.time, to.time, subject, type, room)
            }
            fun open(date: LocalDate, time: LocalTime) = listOf("BEGIN:VEVENT", "UID:u$number", "SUMMARY:$summary", "DTSTART" + text(date, time)) +
                (if (rng.nextBoolean()) "DTEND" + text(date, time.adding(minutes)!!) else "DURATION:PT${minutes}M") + listOfNotNull(room?.let { "LOCATION:$it" })

            // The plan: which days from the start on.
            val isWeekly = rng.nextInt(4) > 0
            val interval = listOf(1, 1, 1, 2, 2, 3).random(rng)
            val days = setOf(start.weekday) + if (rng.nextBoolean()) setOf(Weekday.entries.random(rng)) else emptySet()
            val sundayWeeks = rng.nextBoolean()
            val weekStart = start.adding(days = -if (sundayWeeks) start.weekday.rawValue % 7 else start.weekday.rawValue - 1)
            fun isPlanned(date: LocalDate) =
                if (isWeekly) date.weekday in days && weekStart.days(to = date) / 7 % interval == 0 else start.days(to = date) % interval == 0
            val count = rng.nextInt(1, 41)
            val last = start.adding(days = rng.nextInt(251))
            val limit = rng.nextInt(5) // 0, 1: COUNT · 2, 3: UNTIL · 4: endless
            val hasUntil = limit == 2 || limit == 3
            val planned = LocalDateRange(start, if (hasUntil) last else period.end.adding(days = 1)).days.filter(::isPlanned)
                .take(if (limit < 2) count else Int.MAX_VALUE).toList()

            var rule = if (isWeekly) "FREQ=WEEKLY;BYDAY=" + days.sorted().joinToString(",") { listOf("MO", "TU", "WE", "TH", "FR", "SA", "SU")[it.rawValue - 1] } +
                (if (sundayWeeks) ";WKST=SU" else "") else "FREQ=DAILY"
            if (interval > 1) rule += ";INTERVAL=$interval"
            if (limit < 2) rule += ";COUNT=$count"
            if (hasUntil) rule += ";UNTIL=" + ICSExport.format(localSeconds = zone.date(last, time).epochSecond) + "Z"
            // The same plan as a rule or as one event per date.
            val isSingle = planned.size < 60 && rng.nextInt(3) == 0
            val removed = ArrayList<LocalDate>()
            for (date in planned) {
                if (date in holidays || rng.nextInt(25) == 0) {
                    removed += date
                } else if (!isSingle && rng.nextInt(30) == 0) {
                    // Moved to another day, or cancelled by a replacement.
                    val other = if (rng.nextBoolean()) date.adding(days = 1) to LocalTime.of(17, 5)!! else null
                    lines += open(other?.first ?: date, other?.second ?: time) + ("RECURRENCE-ID" + text(date, time)) +
                        (if (other == null) listOf("STATUS:CANCELLED") else emptyList()) + "END:VEVENT"
                    if (other != null) add(other.first, other.second)
                } else {
                    add(date, time)
                    if (isSingle) lines += open(date, time) + "END:VEVENT"
                }
            }
            if (!isSingle) lines += open(start, time) + "RRULE:$rule" + removed.map { "EXDATE" + text(it, time) } + "END:VEVENT"
        }
        // Moved lessons were written before their series, which is allowed.
        val body = (listOf("BEGIN:VCALENDAR", "VERSION:2.0") + lines + "END:VCALENDAR").joinToString("", transform = ICSExport::fold)
        return Sample(body.toByteArray(), expected, target)
    }
}

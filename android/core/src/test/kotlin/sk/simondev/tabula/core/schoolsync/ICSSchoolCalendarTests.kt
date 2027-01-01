package sk.simondev.tabula.core.schoolsync

import java.util.UUID
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.imports.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.support.TabulaJSON

/** Calendar files for the school sync suites (`ICSSchoolCalendarTests` statics). */
internal object C {
    val zone = Fixture.zone("Europe/Bratislava")
    val context = CalendarContext(zone, Weekday.monday)

    fun calendar(events: List<String>, header: String = "X-WR-TIMEZONE:Europe/Bratislava"): ByteArray =
        (listOf("BEGIN:VCALENDAR", "VERSION:2.0", header) + events + listOf("END:VCALENDAR", "")).joinToString("\r\n").toByteArray()

    fun calendar(vararg events: String): ByteArray = calendar(events.asList())

    fun event(
        summary: String, start: String, end: String, rule: String? = null, uid: String = UUID.randomUUID().toString(), extra: List<String> = emptyList(),
    ): String = (listOf("BEGIN:VEVENT", "UID:$uid", "SUMMARY:$summary", "DTSTART:$start", "DTEND:$end") + listOfNotNull(rule?.let { "RRULE:$it" }) + extra + "END:VEVENT")
        .joinToString("\r\n")

    fun read(data: ByteArray): ICSSchoolCalendar = ICSSchoolCalendar.read(data) { ICSEventInfo.standard(it, listOf("sk")) }
}

/**
 * SCHOOL_SYNC_MAIS §1: a calendar file as a `SchoolSnapshot` (MAIS exports, refreshing calendar links). Samples are cut down and anonymised
 * (the repository is public): no real teacher or student names.
 */
class ICSSchoolCalendarTests {
    private val today = date("2026-12-31")

    private fun result(data: ByteArray, group: String? = null, window: LocalDateRange? = null, previous: SchoolSnapshot? = null) =
        C.read(data).snapshot("calendar", "feed-1", "Feed", group, C.zone, today, window, previous)

    private fun snapshot(data: ByteArray, window: LocalDateRange? = null, previous: SchoolSnapshot? = null) = result(data, null, window, previous).snapshot

    private fun apply(snapshot: SchoolSnapshot, previous: SchoolSnapshot?, db: TabulaDatabase): Pair<TabulaDatabase, SchoolSyncPlan> {
        val plan = T.plan(previous, snapshot, db, confirmed = true)
        return T.apply(plan, db, TestClock()) to plan
    }

    /** What the timetable shows after the real planner and resolver: "date start-end subject room". */
    private fun shown(db: TabulaDatabase): List<String> =
        ScheduleResolver.of(db, SchoolSyncPlanner.timetableID("calendar", "feed-1"), C.context)!!.days(ICSImport.period(today)).flatMap { it.entries }
            .map { "${it.date} ${it.startTime}-${it.endTime} ${it.subject.name} ${it.room ?: "-"}" }.sorted()

    /** The same lines from the calendar import, which is property-tested against the file's occurrences. */
    private fun expected(data: ByteArray): List<String> = ICSImport.result(data, C.zone, today, listOf("sk"), "x", "No school").occurrences
        .map { "${it.date} ${it.start}-${it.end} ${it.subject} ${it.room ?: "-"}" }.sorted()

    private fun SchoolLesson.dates() = "${validity!!.start}…${validity.end}"

    // An export shaped like a MAIS one (UNIPO style: group in DESCRIPTION, floating times, a holiday cut out by EXDATE).
    private val groupsSample = C.calendar(
        C.event(
            "Jazyk 1 (1XX/KJ1/22) - Seminár", "20260921T080000", "20260921T094000", rule = "FREQ=WEEKLY;WKST=MO;UNTIL=20261214T094000;BYDAY=MO",
            extra = listOf("DESCRIPTION:2. skupina", "CATEGORIES:Rozvrh", "LOCATION:Ulica 1\\, 101 Xx (101 Xx)"),
        ),
        C.event(
            "Jazyk 1 (1XX/KJ1/22) - Seminár", "20260922T080000", "20260922T094000", rule = "FREQ=WEEKLY;WKST=TU;UNTIL=20261215T094000;BYDAY=TU",
            extra = listOf("DESCRIPTION:1. skupina", "LOCATION:Ulica 1\\, 101 Xx (101 Xx)"),
        ),
        C.event(
            "Informatika 1 (9XX/IT1/22) - Cvičenie", "20260922T155500", "20260922T173000", rule = "FREQ=WEEKLY;WKST=TU;UNTIL=20270511T173000;BYDAY=TU",
            extra = listOf("EXDATE:20261222T155500,20261229T155500,20270105T155500", "DESCRIPTION:Bc. Jana Vzorová"),
        ),
    )

    // Groups, holes, teacher

    @Test fun groupsComeFromDescriptionAndTheChoiceFilters() {
        val calendar = C.read(groupsSample)
        calendar.groups shouldBe listOf("1. skupina", "2. skupina")
        calendar.eventCount shouldBe 3
        result(groupsSample).otherGroups shouldBe 0
        val second = result(groupsSample, group = "2. skupina")
        second.otherGroups shouldBe 1
        val lessons = second.snapshot.timetable!!.lessons
        lessons.map { it.weekday }.toSet() shouldBe setOf(Weekday.monday, Weekday.tuesday)
        lessons.filter { "kj1" in it.subjectID }.map { it.weekday } shouldBe listOf(Weekday.monday)
        second.texts.map { it.key } shouldBe listOf(ICSSchoolCalendar.otherGroupsKey)
    }

    @Test fun holesSplitTheRunAndTheTeacherIsReadWhenClearlyGiven() {
        val lessons = snapshot(groupsSample).timetable!!.lessons.filter { it.subjectID.startsWith("name:informatika") }
        // Dec 22 … Jan 5 are left out: two runs, no lesson in the holes.
        lessons.map { it.dates() } shouldBe listOf("2026-09-22…2026-12-15", "2027-01-12…2027-05-11")
        expect(lessons.all { it.teacher == "Bc. Jana Vzorová" && it.lessonType == LessonType.tutorial })
        ICSSchoolText.teacher("Alfa - uč. 101, Beta - uč. 102") shouldBe null
        ICSSchoolText.teacher("07:15 - 07:50 hod.") shouldBe null
        ICSSchoolText.group("2. skupina") shouldBe "2. skupina"
        ICSSchoolText.group("skupina B") shouldBe "skupina B"
        ICSSchoolText.group("cvičenie s KB") shouldBe null
    }

    @Test fun theSnapshotResolvesToExactlyTheFilesOccurrences() {
        shown(apply(snapshot(groupsSample), null, T.empty).first) shouldBe expected(groupsSample)
    }

    // Times

    @Test fun utcZonedAndFloatingTimesLandOnTheWallClock() {
        val data = C.calendar(
            C.event("Floating", "20270111T080000", "20270111T093000"),
            C.event("Utc", "20270111T070000Z", "20270111T083000Z"),
            "BEGIN:VEVENT\r\nUID:p\r\nSUMMARY:Zoned\r\nDTSTART;TZID=Europe/London:20270111T070000\r\nDTEND;TZID=Europe/London:20270111T080000\r\nEND:VEVENT",
            // Across the March change: the same wall-clock time every week.
            C.event("Weekly", "20270322T080000", "20270322T090000", rule = "FREQ=WEEKLY;COUNT=3"),
        )
        val lessons = snapshot(data).timetable!!.lessons
        fun times(name: String) = lessons.filter { it.subjectID == "name:$name" }.joinToString(",") { "${it.start}-${it.end}" }
        listOf("floating", "utc", "zoned", "weekly").map(::times) shouldBe listOf("08:00-09:30", "08:00-09:30", "08:00-09:00", "08:00-09:00")
        lessons.first { it.subjectID == "name:weekly" }.dates() shouldBe "2027-03-22…2027-04-05"
    }

    // A/B weeks

    @Test fun everySecondWeekIsACycleWeekAcrossAFiftyThreeWeekYear() {
        // 2026 has ISO week 53: parity by week number breaks here, a strict alternation does not.
        val data = C.calendar(
            C.event("Alt", "20261207T080000", "20261207T090000", rule = "FREQ=WEEKLY;INTERVAL=2;COUNT=5"),
            C.event("Every", "20261208T080000", "20261208T090000", rule = "FREQ=WEEKLY;COUNT=6"),
        )
        val timetable = snapshot(data).timetable!!
        timetable.weekCycle shouldBe SchoolWeekCycle(2, null, date("2026-12-07"), 1)
        timetable.lessons.map { it.cycleWeeks } shouldBe listOf(setOf(1), null)
        shown(apply(snapshot(data), null, T.empty).first) shouldBe expected(data)
    }

    // Exams and single events

    @Test fun singleEventsAreDatedAndExamsOnlyWhenTheTextSaysSo() {
        val snapshot = snapshot(
            C.calendar(
                C.event("Matematika - skúška", "20270120T090000", "20270120T110000", extra = listOf("LOCATION:A1")),
                C.event("Fyzika", "20270121T090000", "20270121T110000", extra = listOf("CATEGORIES:Exam")),
                C.event("Testovanie softvéru", "20270122T090000", "20270122T100000"),
                C.event("Konzultácia", "20270123T090000", "20270123T100000"),
            ),
        )
        snapshot.exams!!.items.map { "${it.date} ${it.kind.rawValue} ${it.title}" } shouldBe listOf("2027-01-20 final Matematika - skúška", "2027-01-21 final Fyzika")
        snapshot.exams.items.first().notes shouldBe "09:00–11:00 · A1"
        snapshot.timetable!!.lessons.map { it.dates() } shouldBe listOf("2027-01-22…2027-01-22", "2027-01-23…2027-01-23")
        listOf("Priebežný test 2", "Zkouška", "egzamin", "Vizsga", "Testovanie").map(ICSSchoolText::examKind) shouldBe
            listOf(ExamKind.test, ExamKind.final, ExamKind.final, ExamKind.final, null)
    }

    /** Two exams of one subject at the same time that differ only in kind share an ID: the first in the file wins, every run. */
    @Test fun sameTimeExamsOfTwoKindsResolveInFileOrder() {
        fun event(category: String) = C.event("Fyzika", "20270121T090000", "20270121T110000", extra = listOf("CATEGORIES:$category"))
        val lessons = (1..6).map { C.event("Predmet $it", "2027011${it}T080000", "2027011${it}T090000") }
        fun kinds(events: List<String>) = snapshot(C.calendar(*events.toTypedArray())).exams?.items?.map { it.kind }
        kinds(lessons + event("Exam") + event("Test")) shouldBe listOf(ExamKind.final)
        kinds(listOf(event("Test")) + lessons + event("Exam")) shouldBe listOf(ExamKind.test)
    }

    @Test fun aFileWithOnlyExamsLeavesTheLessonsAlone() {
        val lessons = snapshot(C.calendar(C.event("Algebra", "20270111T080000", "20270111T090000", rule = "FREQ=WEEKLY;COUNT=4")))
        val database = apply(lessons, null, T.empty).first
        val examsOnly = snapshot(
            C.calendar(C.event("Algebra - skúška", "20270201T080000", "20270201T100000")), window = LocalDateRange(date("2027-02-01"), date("2027-02-14")),
        )
        examsOnly.timetable shouldBe null
        examsOnly.exams?.items?.size shouldBe 1
        val (after, plan) = apply(examsOnly, lessons, database)
        plan.deletedLessons shouldBe emptyList()
        plan.exams.size shouldBe 1
        shown(after) shouldBe shown(database)
    }

    @Test fun categoriesGiveTheTypeWhenTheTitleHasNone() {
        val data = C.calendar(C.event("Algebra", "20270111T080000", "20270111T090000", extra = listOf("CATEGORIES:Prednáška")))
        snapshot(data).timetable!!.lessons.first().lessonType shouldBe LessonType.lecture
    }

    // Refresh

    /** Property: the same export twice, with new UIDs and the events in another order, is the same snapshot, and applying it again changes nothing. */
    @Test fun theSameExportTwiceChangesNothing() {
        val random = TestRNG(0x1C5_5CA1)
        repeat(25) {
            val events = randomEvents(random)
            val first = C.calendar(events.map { it("a${random.next()}") })
            val one = snapshot(first)
            val two = snapshot(C.calendar(events.shuffled(random).map { it("b${random.next()}") }))
            one shouldBe two
            val database = apply(one, null, T.empty).first
            expect(apply(two, one, database).second.isEmpty)
            shown(database) shouldBe expected(first).filter { "Skúška" !in it }
        }
    }

    /** Weekly and every-second-week series with exceptions, single lessons, one exam; UID given later. */
    private fun randomEvents(random: TestRNG): List<(String) -> String> {
        val subjects = listOf("Algebra", "Fyzika (2619611) - Prednáška", "Chémia - cvičenie", "Dejepis")
        fun stamp(day: LocalDate) = day.isoString.replace("-", "")
        return List(random.nextInt(2, 8)) {
            val day = date("2026-09-21").adding(days = random.nextInt(5) + 7 * random.nextInt(3))
            val hour = random.nextInt(8, 17).toString().padStart(2, '0')
            val summary = subjects.random(random)
            val room = "LOCATION:" + listOf("A1", "B2", "").random(random)
            val kind = random.nextInt(4)
            val excluded = stamp(day.adding(days = 7 * random.nextInt(1, 5)))
            val begin = "${stamp(day)}T${hour}0000"
            val end = "${stamp(day)}T${hour}3000"
            val event = { uid: String ->
                when (kind) {
                    0 -> C.event(summary, begin, end, "FREQ=WEEKLY;COUNT=12", uid, listOf(room, "EXDATE:${excluded}T${hour}0000"))
                    1 -> C.event(summary, begin, end, "FREQ=WEEKLY;INTERVAL=2;COUNT=6", uid, listOf(room))
                    2 -> C.event("Skúška", begin, end, uid = uid)
                    else -> C.event(summary, begin, end, uid = uid, extra = listOf(room))
                }
            }
            event
        }
    }

    @Test fun aMovedEventLeavesNoDuplicateWhetherTheUIDStaysOrNot() {
        for (uid in listOf("stable", null)) {
            val before = C.calendar(C.event("Algebra", "20260921T080000", "20260921T090000", "FREQ=WEEKLY;COUNT=10", uid ?: "x1"))
            val after = C.calendar(C.event("Algebra", "20260923T100000", "20260923T110000", "FREQ=WEEKLY;COUNT=10", uid ?: "x2"))
            val old = snapshot(before)
            val (second, plan) = apply(snapshot(after), old, apply(old, null, T.empty).first)
            plan.deletedLessons.size shouldBe 1
            plan.counts[SchoolSyncKind.lessons]?.added shouldBe 1
            shown(second) shouldBe expected(after)
        }
    }

    /** A feed of a moving window (EduPage, USOS "near future"): weeks before the window stay, nothing doubles, and a lesson that runs on keeps its ID. */
    @Test fun aWindowFeedKeepsThePastAndMovesWithoutDuplicates() {
        fun weekly(name: String, day: String, from: String, to: String) = C.event(name, "${day}T$from", "${day}T$to", "FREQ=WEEKLY;COUNT=2")
        fun algebra(snapshot: SchoolSnapshot) = snapshot.timetable!!.lessons.first { it.subjectID == "name:algebra" }.externalID
        val window2 = LocalDateRange(date("2027-01-11"), date("2027-01-24"))
        val one = snapshot(
            C.calendar(weekly("Algebra", "20270104", "080000", "090000"), weekly("Fyzika", "20270104", "100000", "110000")),
            LocalDateRange(date("2027-01-04"), date("2027-01-17")),
        )
        // A week later: Algebra runs on, Fyzika moved from Monday to Tuesday.
        val two = snapshot(C.calendar(weekly("Algebra", "20270111", "080000", "090000"), weekly("Fyzika", "20270112", "100000", "110000")), window2, one)
        algebra(one) shouldBe algebra(two)
        val (second, plan) = apply(two, one, apply(one, null, T.empty).first)
        plan.deletedLessons shouldBe emptyList()
        shown(second) shouldBe listOf(
            "2027-01-04 08:00-09:00 Algebra -", "2027-01-04 10:00-11:00 Fyzika -", "2027-01-11 08:00-09:00 Algebra -",
            "2027-01-12 10:00-11:00 Fyzika -", "2027-01-18 08:00-09:00 Algebra -", "2027-01-19 10:00-11:00 Fyzika -",
        )
        // Fyzika ended: its lessons lie before the third window and stay.
        val three = snapshot(C.calendar(weekly("Algebra", "20270125", "080000", "090000")), LocalDateRange(date("2027-01-25"), date("2027-02-07")), two)
        val (third, plan3) = apply(three, two, second)
        plan3.deletedLessons shouldBe emptyList()
        plan3.counts[SchoolSyncKind.lessons]?.removed shouldBe 0
        shown(third).size shouldBe 8
        // The next window with nothing in it (holidays) is no deletion.
        val empty = result(C.calendar(), window = window2)
        expect(empty.isEmpty && empty.snapshot.timetable == null && empty.snapshot.exams == null)
    }

    // Damaged and hostile files

    @Test fun damagedAndHostileFilesAreRefused() {
        failsWith(ICSImportError.NotACalendar) { C.read("<html><body>Prihlásenie</body></html>".toByteArray()) }
        failsWith(ICSImportError.Damaged) { C.read("BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nSUMMARY:x\r\n".toByteArray()) }
        failsWith(ICSImportError.TooLarge) { C.read(ByteArray(ICSImport.maxBytes + 1)) }
        // Escapes only, a broken date, control characters and a huge description: read, cleaned, nothing invented.
        val odd = C.calendar(
            "BEGIN:VEVENT\r\nSUMMARY:\\,\\;\\n\r\nDTSTART:20270111T080000\r\nDTEND:20270111T090000\r\nEND:VEVENT",
            "BEGIN:VEVENT\r\nSUMMARY:Ok\r\nDTSTART:2027XX11T080000\r\nEND:VEVENT",
            "BEGIN:VEVENT\r\nSUMMARY:\u202EOk\u0000\r\nDTSTART:20270111T100000\r\nDURATION:PT1H\r\nDESCRIPTION:${"x".repeat(10_000)}\r\nEND:VEVENT",
        )
        val result = result(odd)
        result.snapshot.timetable?.lessons?.map { it.subjectID } shouldBe listOf("name:,;", "name:ok")
        result.notices shouldBe listOf(ICSImportNotice.Unreadable(1))
    }

    /** Android's own: to Swift the two spellings of an accent are one text, so a lesson (and the user's notes on it) stays. */
    @Test fun anotherSpellingOfAnAccentKeepsTheLesson() {
        fun file(room: String) = C.calendar(C.event("Algebra", "20270104T080000", "20270104T093000", "FREQ=WEEKLY;COUNT=5", extra = listOf("LOCATION:$room")))
        val first = snapshot(file("Kaviare\u0148"))
        val (db, _) = apply(first, null, T.empty)
        val other = file("Kaviaren\u030C")
        val second = result(other, previous = first).snapshot
        second.timetable!!.lessons.map { it.externalID } shouldBe first.timetable!!.lessons.map { it.externalID }
        apply(second, first, db).second.deletedLessons shouldBe emptyList()
        // A second phone finds the lesson in the database too.
        C.read(other).snapshot("calendar", "feed-1", "Feed", null, C.zone, today, null, null, db).snapshot.timetable!!.lessons
            .map { it.externalID } shouldBe first.timetable.lessons.map { it.externalID }
    }

    @Test fun everyKeyIsInTheCatalog() {
        val strings = TabulaJSON.parse(RepositoryFile.file("Resources/Localizable.xcstrings").readBytes())["strings"] as JSONValue.Object
        ICSSchoolCalendar.allL10nKeys.filter { it !in strings.members } shouldBe emptyList()
    }
}

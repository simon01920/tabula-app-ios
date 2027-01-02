package sk.simondev.tabula.core.bakalari

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.bakalari.BakalariTimetable.Selection
import sk.simondev.tabula.core.bakalari.BakalariTimetable.WeekAnchor
import sk.simondev.tabula.core.bakalari.BakalariTimetable.WeekDetection
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.RotationResolver
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.schoolsync.*

/**
 * SCHOOL_SYNC_BAKALARI §3–§4: the public page, the permanent week → weekly lessons, groups, week cycles, this and next week → changes, dates
 * without a year, the Czech school year, and the planner round trip. Fixtures: an invented class 2.A of an invented "Gymnázium Vzorové"
 * (Tests/Fixtures/bakalari); this week is 11.–15. 1. 2027 (calendar week 2, "S"), next week 18.–22. 1. ("L").
 */
class BakalariTimetableTests {
    companion object {
        val today = date("2027-01-11")
        val school = BakalariSchool.of("https://bakalari.gymnazium-vzorove.example/")
        fun text(name: String) = RepositoryFile.text("Packages/TimetableCore/Tests/Fixtures/bakalari/$name")
    }

    private val context = CalendarContext(Fixture.zone("Europe/Prague"), Weekday.monday)
    private val a1 = Selection("ZB", "2.A", mapOf("A1|A2" to "A1"))
    private val anchored = a1.copy(weekAnchor = WeekAnchor(today, 2))

    private fun page(name: String, kind: BakalariWeekKind?, on: LocalDate = today) = BakalariPage.read(text(name).toByteArray(), kind, on)
    private fun permanentPage() = page("permanent.html", BakalariWeekKind.permanent)
    private fun permanent() = BakalariTimetable(permanentPage())
    private fun dated(on: LocalDate = today) = listOf(page("actual.html", BakalariWeekKind.actual, on), page("next.html", BakalariWeekKind.next, on))

    private fun BakalariPage.days(change: (List<BakalariWeek.Day>) -> List<BakalariWeek.Day>) = copy(week = week!!.copy(days = change(week.days)))
    private fun BakalariTimetable.lessons(selection: Selection) = snapshot(school, selection, today = today).snapshot.timetable!!.lessons

    /** A page with the days of [source] moved to the week starting [monday]. */
    private fun moved(source: BakalariPage, monday: LocalDate) = source.days { days -> days.map { it.copy(date = monday.adding(days = it.weekday.rawValue - 1)) } }

    private fun describe(change: SchoolChange) =
        "${change.date} ${change.kind} ${change.lessonID ?: "-"} s:${change.subjectID ?: "-"} t:${change.teacher ?: "-"} " +
            "r:${change.room ?: "-"} p:${change.periodID ?: "-"} n:${change.note ?: "-"}"

    /** The same class ID under another name: timetable and lesson IDs stay, only the shown name is new. Another ID is another scope, whatever its name. */
    @Test fun aRenamedClassKeepsItsScope() {
        val page = BakalariPage.read(text("permanent.html").replace("2.A", "3.A").toByteArray(), BakalariWeekKind.permanent, today)
        val renamed = a1.copy(className = "3.A")
        val before = permanent().snapshot(school, a1, today = today).snapshot
        val after = BakalariTimetable(page).snapshot(school, renamed, today = today).snapshot
        expect(after.scope == before.scope && after.name == "3.A" && after.timetable == before.timetable)
        Fixture.roundTrip(Selection, renamed) shouldBe renamed
        // A file written with the key of an earlier build still loads.
        Fixture.decode(Selection, Fixture.json(a1).dropLast(1) + ",\"scopeName\":\"1.A\"}") shouldBe a1
        expect(BakalariTimetable.scope(school, "ZC") != before.scope && permanent().snapshot(school, a1.copy(classID = "ZC"), today = today).snapshot.scope != before.scope)
    }

    // Page

    @Test fun classListViewsAndSignIn() {
        val list = page("class-list.html", null)
        list.classes.map { it.name } shouldBe listOf("1.A", "2.A", "2.B", "10.A")
        list.classes.map { it.id } shouldBe listOf("ZA", "ZB", "ZC", "ZD")
        expect(list.selectedClassID == null && list.week == null)
        list.offeredWeeks shouldBe BakalariWeekKind.entries.toSet()
        val permanent = permanentPage()
        expect(permanent.selectedClassName == "2.A" && permanent.classID(named = "2.B") == "ZC")
        // A school that hides its timetable answers with its sign-in page.
        failsWith(BakalariError.SignInRequired) { page("sign-in.html", null) }
        failsWith(BakalariError.SignInRequired) { page("sign-in.html", BakalariWeekKind.permanent) }
        for (field in listOf("<input TYPE='password'>", "<input type = password name=p>", "<input\ntype=\"PASSWORD\">")) {
            failsWith(BakalariError.SignInRequired) { BakalariPage.read(field.toByteArray(), today = today) }
        }
        expect(!BakalariPage.hasPasswordField("type=\"text\" password type= passwor"))
        // A class page that marks no class cannot be tied to the asked one; option values that could steer a path are dropped.
        failsWith(BakalariError.Unreadable) { page("class-list.html", BakalariWeekKind.permanent) }
        val values = text("class-list.html").replace("value=\"ZA\"", "value=\"..\"").replace("value=\"ZC\"", "value=\"&#47;x\"").replace("value=\"ZD\"", "value=\"%2e%2e\"")
        BakalariPage.read(values.toByteArray(), today = today).classes.map { it.id } shouldBe listOf("ZB")
    }

    @Test fun permanentWeekPeriodsDaysAndLessons() {
        val week = permanentPage().week!!
        // Period 7 (13:10) overlaps period 6 (12:45–13:30): not a bell period; its lessons keep their own times.
        week.periods.map { it.caption } shouldBe listOf("0", "1", "2", "3", "4", "5", "6", "8")
        expect(week.periods.first().start == time("07:10") && week.periods.last().end == time("14:50"))
        week.days.map { it.weekday } shouldBe Weekday.workweek.sorted()
        expect(week.days.all { it.date == null && it.offName == null } && week.unreadable == 0)
        val monday = week.days[0].atoms
        monday.size shouldBe 6
        val czech = monday.first()
        expect(czech.subject == "Český jazyk a literatura" && czech.subjectShort == "Čj" && czech.teacher == "Mgr. Jana Vzorová")
        expect(czech.room == "U12" && czech.groups.isEmpty() && czech.cycles.isEmpty() && !czech.cancelled)
        monday.filter { it.subject == "Anglický jazyk" }.map { it.groups } shouldBe listOf(listOf("A1"), listOf("A2"))
        monday.filter { it.cycles.isNotEmpty() }.map { it.cycles } shouldBe listOf(listOf("L"), listOf("S"))
    }

    @Test fun groupsAndWeeklyLessons() {
        val timetable = permanent()
        timetable.divisions shouldBe listOf(BakalariTimetable.Division("A1|A2", listOf("A1", "A2"), listOf("Anglický jazyk")))
        timetable.cycleLabels shouldBe listOf("L", "S")
        val (snapshot, leftOut) = timetable.snapshot(school, a1, today = today)
        leftOut.total shouldBe 0
        expect(snapshot.source == "bakalari" && snapshot.scope == "bakalari.gymnazium-vzorove.example/|classID:ZB" && snapshot.name == "2.A")
        snapshot.changes shouldBe null
        val tt = snapshot.timetable!!
        expect(tt.days == Weekday.workweek && tt.periods.map { it.externalID } == listOf("0", "1", "2", "3", "4", "5", "6", "8"))
        tt.lessons.size shouldBe 15
        val lessons = tt.lessons.associateBy { it.externalID }
        // Group A1 only; a lesson in both cycles is every week; a double lesson spans two periods; a lesson in an overlapping period keeps its
        // times.
        expect(lessons["Anglický jazyk|A1|1|3|*"]?.teacher == "Mgr. Petr Ukázka" && lessons.keys.none { "A2" in it })
        expect(lessons["Fyzika||1|4|1"]?.cycleWeeks == setOf(1) && lessons["Chemie||1|4|2"]?.cycleWeeks == setOf(2))
        expect(lessons.getValue("Seminář||3|8|*").cycleWeeks == null && "Fyzika||5|1|*" in lessons)
        expect(lessons["Dějepis||2|2|*"]?.span == 2 && lessons["Dějepis||2|2|*"]?.periodID == "2")
        val pe = lessons.getValue("Tělesná výchova||2|t790-835|*")
        expect(pe.periodID == null && pe.start == time("13:10") && pe.end == time("13:55"))
        expect(tt.weekCycle?.length == 2 && tt.weekCycle?.labels == listOf("L", "S"))
        snapshot.subjects.map { it.externalID }.toSet() shouldBe tt.lessons.map { it.subjectID }.toSet()
        snapshot.subjects.first { it.name == "Matematika" }.shortName shouldBe "M"
        // Group A2; a split not named is none of its groups; a group that is gone is asked again.
        timetable.lessons(Selection("ZB", "2.A", mapOf("A1|A2" to "A2"))).first { it.externalID == "Anglický jazyk|A2|1|3|*" }.room shouldBe "U14"
        timetable.lessons(Selection("ZB", "2.A")).size shouldBe 12
        failsWith(BakalariError.GroupsChanged) { timetable.check(Selection("ZB", "2.A", mapOf("A1|A2" to "A3"))) }
        failsWith(BakalariError.GroupsChanged) { timetable.check(Selection("ZB", "2.A", mapOf("A1|A2|A3" to "A1"))) }
        // The page shows another class: look it up again by name.
        failsWith(BakalariError.ClassNotFound) { timetable.lessons(Selection("ZC", "2.B")) }
    }

    // Week cycle

    @Test fun weekCycleFoundInThisAndNextWeek() {
        val timetable = permanent()
        expect(timetable.needsWeekCycle(a1))
        timetable.detectWeek(dated(), a1) shouldBe WeekDetection.Found(WeekAnchor(today, 2))
        // Without cycle lessons there is nothing to find; without dated weeks it is unclear.
        timetable.detectWeek(emptyList(), a1) shouldBe WeekDetection.Unclear
        val weekly = BakalariTimetable(permanentPage().days { days -> days.map { day -> day.copy(atoms = day.atoms.filter { it.cycles.size !in 1..1 }) } })
        expect(!weekly.needsWeekCycle(a1) && weekly.detectWeek(dated(), a1) == WeekDetection.NotNeeded)
        weekly.snapshot(school, a1, today = today).snapshot.timetable!!.weekCycle shouldBe null
    }

    /** A school going by odd/even calendar weeks: ISO week 53 of 2026 and week 1 of 2027 are both odd ("L"). */
    @Test fun oddEvenCalendarWeeksAcrossWeek53() {
        val timetable = permanent()
        val lWeek = page("next.html", BakalariWeekKind.next)
        val anchor = (timetable.detectWeek(listOf(moved(lWeek, date("2026-12-28")), moved(lWeek, date("2027-01-04"))), a1) as WeekDetection.Found).anchor
        anchor.isoWeekParityOffset shouldBe 0L
        val cycle = timetable.snapshot(school, a1.copy(weekAnchor = anchor), today = today).snapshot.timetable!!.weekCycle!!
        val resolver = RotationResolver(RotationScheme.WeekCycle(WeekCycle(2, cycle.anchor)), Weekday.monday)
        listOf("2026-12-28", "2027-01-04", "2027-01-18").map { resolver.cycleWeek(on = date(it)) } shouldBe listOf(1, 1, 1)
        resolver.cycleWeek(on = today) shouldBe 2
    }

    /** The school restarts its count: the found week moves the lessons from today on (new IDs), never the cycle. */
    @Test fun aRestartedCountBecomesAShift() {
        val timetable = permanent()
        val swapped = listOf(moved(page("next.html", BakalariWeekKind.next), today), moved(page("actual.html", BakalariWeekKind.actual), date("2027-01-18")))
        val refreshed = timetable.refreshed(anchored, swapped)
        expect(refreshed.weekAnchor == anchored.weekAnchor && refreshed.weekShift == 1)
        timetable.refreshed(anchored, dated()) shouldBe anchored
        val tt = timetable.snapshot(school, refreshed, today = today).snapshot.timetable!!
        tt.lessons.first { it.subjectID == "Fyzika" && it.weekday == Weekday.monday }.externalID shouldBe "Fyzika||1|4|2"
        expect(tt.weekCycle?.labels == listOf("S", "L") && tt.weekCycle?.anchorWeek == 2)
        timetable.refreshed(a1, dated()) shouldBe anchored
    }

    // Changes

    @Test fun changesOfThisAndNextWeek() {
        val timetable = permanent()
        val (snapshot, leftOut) = timetable.snapshot(school, anchored, dated(), today)
        leftOut.total shouldBe 0
        val changes = snapshot.changes!!
        changes.items.map(::describe) shouldBe listOf(
            "2027-01-11 modify Matematika||1|2|* s:- t:Mgr. Jana Vzorová r:- p:- n:-", // substitution
            "2027-01-12 modify Matematika||2|1|* s:- t:- r:U14 p:- n:-", // another room
            "2027-01-12 cancel Dějepis||2|2|* s:- t:- r:- p:- n:-", // cancelled
            "2027-01-13 cancel Český jazyk a literatura||3|1|* s:- t:- r:- p:- n:-", // moved: from period 1 …
            "2027-01-13 add - s:Český jazyk a literatura t:Mgr. Jana Vzorová r:U12 p:5 n:-", // … to period 5
            "2027-01-15 cancelDay - s:- t:- r:- p:- n:ředitelské volno", // a day off the school names
            "2027-01-20 add - s:Exkurze t:PaedDr. Karel Testovací r:- p:6 n:-", // an extra lesson next week
        )
        changes.range shouldBe LocalDateRange(today, date("2027-01-22"))
        changes.dates shouldBe (0 until 12).map { today.adding(days = it) }.filter { it.weekday.rawValue <= 5 }.toSet()
        expect(snapshot.subjects.any { it.externalID == "Exkurze" && it.shortName == "Exk" })
        // The weekly lessons do not depend on the dated weeks: IDs are stable across weeks.
        snapshot.timetable shouldBe timetable.snapshot(school, anchored, today = today).snapshot.timetable
        // Days before today are not read.
        val wednesday = date("2027-01-13")
        val later = timetable.snapshot(school, anchored, dated(), wednesday).snapshot.changes!!
        expect(later.items.all { it.date >= wednesday } && later.range?.start == wednesday)
        // Pages of another class are refused.
        val other = page("actual.html", BakalariWeekKind.actual).copy(selectedClassID = "ZC")
        failsWith(BakalariError.ClassNotFound) { timetable.snapshot(school, anchored, listOf(other), today) }
        failsWith(BakalariError.Unreadable) { timetable.snapshot(school, anchored, listOf(permanentPage()), today) }
    }

    // Dates, holidays, school year

    @Test fun datesWithoutAYearAndWeekBoundaries() {
        val cases = listOf(
            Triple("28.12.", "2026-12-31", "2026-12-28"), Triple("1.1.", "2026-12-31", "2027-01-01"), Triple("4.1.", "2027-01-07", "2027-01-04"),
            Triple("31.12.", "2027-01-03", "2026-12-31"), Triple("11.1.", "2027-01-17", "2027-01-11"), Triple("18.1.", "2027-01-24", "2027-01-18"),
            Triple("29.2.", "2028-02-27", "2028-02-29"), Triple("29.2.", "2027-02-27", null), Triple("15.3.", "2027-01-05", null), Triple("1.13.", "2027-01-05", null),
            Triple("x.1.", "2027-01-05", null), Triple("", "2027-01-05", null), Triple("4.1.2027", "2027-01-05", "2027-01-04"), Triple("4.1.2031", "2027-01-05", null),
        )
        for ((text, near, expected) in cases) BakalariWeek.date(text, near = date(near)) shouldBe expected?.let(::date)
        expect(BakalariWeek.time("8:00") == time("08:00") && BakalariWeek.time("08:05:00") == time("08:05"))
        for (bad in listOf("", "8", "24:00", "8:60", "08:00:00:00", "٨:٠٠", "+8:00", "008:00")) expect(BakalariWeek.time(bad) == null, bad)
        // Actual and Next asked on a Sunday still land on their weeks.
        dated(on = date("2027-01-17")).map { it.week!!.days[0].date } shouldBe listOf(today, date("2027-01-18"))
        // A day name that does not match its date is not the asked week.
        val wrong = text("actual.html").replace("\"DayAbbrev\":\"po\",\"Date\":\"11.1.\"", "\"DayAbbrev\":\"po\",\"Date\":\"12.1.\"")
        failsWith(BakalariError.Unreadable) { BakalariPage.read(wrong.toByteArray(), BakalariWeekKind.actual, today) }
        // Asked a month later, the page's dates are not this week.
        failsWith(BakalariError.Unreadable) { page("actual.html", BakalariWeekKind.actual, on = date("2027-02-15")) }
    }

    /**
     * The Christmas holidays (23 Dec – 2 Jan in 2026/27): the permanent page may be empty, which must never delete lessons; a dated week across
     * New Year cancels its days with the school's name for them.
     */
    @Test fun christmasHolidaysAcrossNewYear() {
        failsWith(BakalariError.Empty) { BakalariTimetable(page("holiday-permanent.html", BakalariWeekKind.permanent)) }
        var holiday = text("holiday-permanent.html")
        for ((abbrev, day) in listOf("po" to "28.12.", "út" to "29.12.", "st" to "30.12.", "čt" to "31.12.", "pá" to "1.1.")) {
            holiday = holiday.replace("\"DayAbbrev\":\"$abbrev\",\"Date\":\"\"", "\"DayAbbrev\":\"$abbrev\",\"Date\":\"$day\"")
        }
        val monday = date("2026-12-28")
        val page = BakalariPage.read(holiday.toByteArray(), BakalariWeekKind.actual, monday)
        page.week!!.days.mapNotNull { it.date } shouldBe List(5) { monday.adding(days = it) }
        val snapshot = permanent().snapshot(school, a1, listOf(page), monday).snapshot
        snapshot.timetable!!.lessons.size shouldBe 15
        snapshot.changes!!.items.map { "${it.date} ${it.kind} ${it.note}" } shouldBe List(5) { "${monday.adding(days = it)} cancelDay vánoční prázdniny" }
    }

    // Into the database

    /**
     * Connect, a refresh with a changed room and a removed lesson, the student's note kept, and a second identical refresh that changes nothing.
     * Also: lessons keep local time across the switch to summer time (28 March 2027) and the cycle goes on.
     */
    @Test fun plannerRoundTrip() {
        val timetable = permanent()
        val first = timetable.snapshot(school, anchored, dated(), today).snapshot
        val id = T.timetableID(first)
        val clock = TestClock()
        var db = T.apply(T.plan(null, first, T.empty, today = today), T.empty, clock)
        T.errors(db) shouldBe emptyList()
        var resolver = ScheduleResolver.of(db, id, context)!!
        fun entries(day: String) = resolver.day(date(day)).entries
        fun names(day: String, cancelled: Boolean = false) =
            entries(day).filter { (it.status == ResolvedLesson.Status.cancelled) == cancelled }.map { "${it.startTime} ${it.subject.name}" }
        names("2027-01-11") shouldBe listOf("08:00 Český jazyk a literatura", "08:55 Matematika", "10:00 Anglický jazyk", "10:55 Chemie")
        names("2027-01-12", cancelled = true) shouldBe listOf("08:55 Dějepis")
        entries("2027-01-12").first { it.subject.name == "Matematika" }.room shouldBe "U14"
        names("2027-01-13") shouldBe listOf("08:55 Anglický jazyk", "11:50 Český jazyk a literatura", "14:05 Seminář")
        names("2027-01-15") shouldBe emptyList()
        expect("10:55 Fyzika" in names("2027-01-18") && "10:55 Chemie" !in names("2027-01-18"))
        // Summer time starts on Sunday 28 March: 10:55 stays 10:55 local, and the cycle goes on (22nd: S, 29th: L).
        val before = entries("2027-03-22").first { it.startTime == time("10:55") }
        val after = entries("2027-03-29").first { it.startTime == time("10:55") }
        expect(before.subject.name == "Chemie" && before.start == Fixture.utc("2027-03-22", "09:55"))
        expect(after.subject.name == "Fyzika" && after.start == Fixture.utc("2027-03-29", "08:55"))
        // The student writes a note on Monday's Czech lesson.
        val czechKey = "Český jazyk a literatura||1|1|*"
        val czechID = T.lesson(db, first, czechKey)!!.id
        db = db.copy(lessons = db.lessons.withFirst({ it.id == czechID }) { copy(notes = "přinést sešit") })
        // A day later the school moves Monday's Czech lesson to another room and drops Thursday's Czech lesson (every view shows it).
        val tuesday = date("2027-01-12")
        fun changed(page: BakalariPage) = page.days { days ->
            days.with(0) { copy(atoms = atoms.with(0) { copy(room = "U15") }) }.with(3) { copy(atoms = atoms.filter { it.subject != "Český jazyk a literatura" }) }
        }
        val second = BakalariTimetable(changed(permanentPage())).snapshot(school, anchored, dated(on = tuesday).map(::changed), tuesday).snapshot
        val previous = first.keepingUnread(null)
        db = T.apply(T.plan(previous, second, db, today = tuesday), db, clock)
        T.errors(db) shouldBe emptyList()
        val czech = T.lesson(db, first, czechKey)!!
        expect(czech.room == "U15" && czech.notes == "přinést sešit" && !czech.isDeleted)
        resolver = ScheduleResolver.of(db, id, context)!!
        expect(names("2027-01-14") == listOf("08:00 Matematika") && names("2027-01-21") == listOf("08:00 Matematika"))
        entries("2027-01-18").first { it.subject.name == "Český jazyk a literatura" }.room shouldBe "U15"
        // The same answer again changes nothing.
        val stored = second.keepingUnread(previous)
        expect(T.plan(stored, second, db, today = tuesday).isEmpty)
        // A permanent page with only Monday left: the planner refuses it (the user confirms first); nothing is deleted.
        val partial = permanentPage().days { days -> days.mapIndexed { index, day -> if (index == 0) day else day.copy(atoms = emptyList()) } }
        val thin = BakalariTimetable(partial).snapshot(school, anchored, today = tuesday).snapshot
        failsWith(SchoolSyncError.SuspiciousAnswer) { T.plan(stored, thin, db, today = tuesday) }
    }

    /**
     * A refresh in which a day of this week comes back without lessons and without a name: that day was not read, so its earlier changes stay in
     * the stored snapshot.
     */
    @Test fun anUnreadDayKeepsItsChanges() {
        val timetable = permanent()
        val first = timetable.snapshot(school, anchored, dated(), today).snapshot
        val dated = dated().with(0) { days { it.with(1) { copy(atoms = emptyList()) } } }
        val second = timetable.snapshot(school, anchored, dated, today).snapshot
        val tuesday = date("2027-01-12")
        fun SchoolSnapshot.onTuesday() = changes!!.items.filter { it.date == tuesday }
        expect(tuesday !in second.changes!!.dates!! && second.onTuesday().isEmpty())
        val stored = second.keepingUnread(first)
        stored.onTuesday() shouldBe first.onTuesday()
        stored.onTuesday().size shouldBe 2
    }

    /** Stored numbers are checked on load and taken modulo the cycle: no value traps or moves the cycle wrongly. */
    @Test fun storedSelectionNumbersAreSafe() {
        val timetable = permanent()
        val loaded = Fixture.decode(
            Selection,
            """{"classID":"ZB","className":"2.A","groups":{"A1|A2":"A1"},"weekShift":9223372036854775807,""" +
                """"weekAnchor":{"date":"2027-01-11","week":-9223372036854775808,"isoWeekParityOffset":9223372036854775807}}""",
        )
        loaded.weekShift shouldBe null
        val huge = loaded.copy(weekShift = Int.MIN_VALUE)
        val plain = loaded.copy(weekShift = 0, weekAnchor = loaded.weekAnchor!!.copy(isoWeekParityOffset = 1))
        timetable.snapshot(school, huge, dated(), today).snapshot shouldBe timetable.snapshot(school, plain, dated(), today).snapshot
        expect(timetable.refreshed(huge, dated()).weekShift.let { it == null || it in -6..6 })
    }

    /** S15: only what `SchoolSnapshot` names is kept (no notices, themes, homework or absence fields of the page). */
    @Test fun onlyWhatTheSnapshotNamesIsKept() {
        var text = text("permanent.html")
        for (field in listOf("Notice", "Theme", "AtomAbsenceText", "IdentCode", "SubjectColor")) text = text.replace("\"$field\":\"", "\"$field\":\"CANARY-")
        text = text.replace("\"Homeworks\":null", "\"Homeworks\":[\"CANARY-homework\"]")
        val timetable = BakalariTimetable(BakalariPage.read(text.toByteArray(), BakalariWeekKind.permanent, today))
        val encoded = Fixture.json(timetable.snapshot(school, a1, dated(), today).snapshot)
        expect("CANARY" in text && "CANARY" !in encoded && "Mgr. Jana Vzorov" in encoded)
        expect("CANARY" !in "$timetable ${timetable.week}")
    }
}

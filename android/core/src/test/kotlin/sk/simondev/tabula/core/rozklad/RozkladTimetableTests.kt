package sk.simondev.tabula.core.rozklad

import java.time.Instant
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.Fixture.utc
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.rozklad.RozkladDecodeTests.Companion.lessons
import sk.simondev.tabula.core.rozklad.RozkladRequestTests.Companion.university
import sk.simondev.tabula.core.rozklad.RozkladTimetable.LeftOut
import sk.simondev.tabula.core.rozklad.RozkladTimetable.Selection
import sk.simondev.tabula.core.rozklad.RozkladTimetable.Sync
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.MutationStamper

/**
 * SCHOOL_SYNC_ROZKLAD §3, §4: dated lessons as a snapshot and the one entry point `RozkladTimetable.plan`: round trips across the March clock
 * change, the year end and midnight in Kyiv, cancelled and moved lessons, borrowed times, weeks not asked for, empty answers and holidays, a
 * renamed group. Group КН-21 of the invented "Прикладний університет"; today is Wednesday 24 March 2027 (summer time starts on Sunday 28 March at
 * 03:00 in Kyiv).
 */
class RozkladTimetableTests {
    private val today = date("2027-03-24")
    private val now = utc("2027-03-24", "10:00")
    private val selection = Selection("-1021", "КН-21")
    private val range = RozkladRequest.defaultRange(today)
    private val timetableID = SchoolSyncPlanner.timetableID("psrozklad", "dekanat.example|group:-1021")

    private fun snapshot(answer: RozkladLessons, selection: Selection = this.selection, range: LocalDateRange = this.range, previous: SchoolSnapshot? = null) =
        RozkladTimetable.snapshot(university, selection, answer, range, today, previous)

    /** The app's refresh: the default range of the day at [now], through the one entry point. */
    private fun sync(
        answer: RozkladLessons, stored: SchoolSnapshot?, db: TabulaDatabase, now: Instant = this.now,
        range: LocalDateRange = RozkladRequest.defaultRange(RozkladRequest.today(now)), confirmed: Boolean = false,
    ): Sync = RozkladTimetable.plan(stored, answer, RozkladRequest.lessons(university, selection.groupID, range), selection, now, db, timetableID, confirmed)

    /** A phone connected on 24 March with [answer]. */
    private inner class Phone(answer: RozkladLessons = lessons(), now: Instant = this@RozkladTimetableTests.now) {
        val clock = TestClock()
        var db = T.empty
        lateinit var stored: SchoolSnapshot

        init { apply(sync(answer, null, db, now)) }

        fun refresh(answer: RozkladLessons, now: Instant = this@RozkladTimetableTests.now, confirmed: Boolean = false) = sync(answer, stored, db, now, confirmed = confirmed)

        fun apply(sync: Sync) {
            db = T.apply(sync.plan, db, clock)
            T.errors(db) shouldBe emptyList()
            stored = sync.snapshot
        }

        fun note(text: String, on: EntityID<Lesson>) { db = db.copy(lessons = db.lessons.withFirst({ it.id == on }) { copy(notes = text) }) }
        fun lesson(id: EntityID<Lesson>) = db.lessons.first { it.id == id }
        fun id(date: String, subject: String) = lessonID(stored, date, subject)
        fun resolver() = ScheduleResolver.of(db, timetableID, CalendarContext(RozkladRequest.timeZone, Weekday.monday))!!
        fun day(date: String, cancelled: Boolean = false) = resolver().day(date(date)).entries.filter { (it.status == ResolvedLesson.Status.cancelled) == cancelled }
            .map { "${it.startTime} ${it.subject.name}" }
    }

    private fun lessonID(snapshot: SchoolSnapshot, date: String, subject: String): EntityID<Lesson> {
        val lesson = snapshot.timetable!!.lessons.first { it.validity?.start == date(date) && it.subjectID == "name:" + ImportText.fold(subject) }
        return SchoolSyncPlanner.id("lesson", lesson.externalID, snapshot.source, snapshot.scope)
    }

    private fun RozkladLessons.lessons(change: (List<RozkladLesson>) -> List<RozkladLesson>) = copy(lessons = change(lessons))
    private fun notice(key: String, count: Int) = LocalizedText(key, listOf(LocalizedArgument.Integer(count)))

    @Test fun datedLessonsBecomeOneDayLessons() {
        val (snapshot, leftOut) = snapshot(lessons())
        expect(snapshot.source == "psrozklad" && snapshot.scope == "dekanat.example|group:-1021" && snapshot.name == "КН-21")
        val timetable = snapshot.timetable!!
        expect(timetable.periods.isEmpty() && timetable.weekCycle == null && timetable.range == range)
        expect(timetable.lessons.all { it.validity?.start == it.validity?.end && it.validity?.start?.weekday == it.weekday && it.periodID == null })
        timetable.lessons.map { it.externalID }.toSet().size shouldBe timetable.lessons.size
        timetable.lessons.map { lesson ->
            val subject = snapshot.subjects.first { it.externalID == lesson.subjectID }.name
            "${lesson.validity!!.start} ${lesson.start}-${lesson.end} $subject ${lesson.lessonType?.rawValue ?: "-"} ${lesson.room ?: "-"} ${lesson.groups.orEmpty()}"
        } shouldBe listOf(
            "2027-03-17 08:30-09:50 Вища математика lecture ауд. 101 ",
            "2027-03-26 08:30-09:50 Вища математика lecture ауд. 101 ",
            "2027-03-26 10:00-11:20 Програмування lab лаб. 7 підгр. 1",
            "2027-03-26 10:00-11:20 Програмування lab лаб. 8 підгр. 2",
            "2027-03-26 11:40-13:00 Дискретна математика tutorial ауд. 101 ", // cancelled: kept, with a change
            "2027-03-29 08:30-09:50 Вища математика lecture ауд. 101 ",
            // 00:00-00:00: pair 2 on 29 March has one time (the other subgroup's 10:00-11:20), so the lesson takes it.
            "2027-03-29 10:00-11:20 Англійська мова tutorial корп. 2 / 204 підгр. 1",
            "2027-03-29 10:00-11:20 Англійська мова tutorial ауд. 205 підгр. 2",
            "2027-03-29 11:40-13:00 Філософія seminar - Збірна група КН-21, КН-22",
            "2027-03-29 13:30-14:50 Практика - - ",
            "2027-03-30 15:00-15:40 Фізичне виховання tutorial ауд. 12 ",
        )
        val cancelled = timetable.lessons.first { it.subjectID == "name:" + ImportText.fold("Дискретна математика") }
        snapshot.changes shouldBe SchoolPart(
            listOf(SchoolChange("2027-03-26|" + cancelled.externalID, date("2027-03-26"), SchoolChange.Kind.cancel, lessonID = cancelled.externalID)), range = range,
        )
        timetable.lessons.first { it.validity?.start == date("2027-03-29") }.teacher shouldBe "Тестовий В.М."
        // Pair 7 has no time anywhere, the second half-pair never takes a whole pair's time.
        leftOut shouldBe LeftOut(noTime = 2, borrowedTimes = 1, unreadable = 1, cancelled = 1)
        leftOut.texts shouldBe listOf(
            notice("rozklad.notice.noTime", 2), notice("rozklad.notice.borrowedTimes", 1), notice("rozklad.notice.leftOut", 1),
        )
        RozkladTimetable.groupTexts(lessons()) shouldBe listOf("Збірна група КН-21, КН-22", "підгр. 1", "підгр. 2")
        // The user hides the other subgroup.
        val own = snapshot(lessons(), selection.copy(hiddenGroups = setOf("підгр. 2")))
        expect(own.second.hidden == 2 && own.first.timetable!!.lessons.none { it.groups == "підгр. 2" })
        // The server's order changes nothing (IDs come from content, a counter only for identical rows).
        val generator = TestRNG(seed = 7)
        repeat(20) { snapshot(lessons().lessons { it.shuffled(generator) }).first shouldBe snapshot }
    }

    /** Texts that compare as equal (numbers, case) keep one order, whatever the answer's. */
    @Test fun groupTextsHaveOneOrder() {
        val texts = listOf("Підгр. 1", "підгр. 1", "підгр. 01", "підгр. 2", "підгр. 10")
        fun sorted(texts: List<String>) = RozkladTimetable.groupTexts(RozkladLessons(null, texts.map { RozkladLesson(today, group = it) }))
        sorted(texts).first() shouldBe "Підгр. 1"
        sorted(texts).takeLast(2) shouldBe listOf("підгр. 2", "підгр. 10")
        sorted(texts.reversed() + texts) shouldBe sorted(texts)
    }

    /** A time is borrowed only from the same pair on the same date, and only when that date gives the pair one time. */
    @Test fun timesAreBorrowedOnlyFromTheSameDate() {
        fun row(date: String, time: String, half: String = "", group: String = "") =
            """{"object":"КН-21","date":"$date","lesson_number":"2","lesson_time":"$time","half":"$half","group":"$group","title":"Мова","type":"Пр"}"""
        fun check(noTime: Int, borrowed: Int, vararg rows: String): List<String> {
            val (snapshot, leftOut) = snapshot(RozkladDecodeTests.read("""{"psrozklad_export":{"roz_items":[${rows.joinToString(",")}],"code":"0"}}"""))
            leftOut shouldBe LeftOut(noTime = noTime, borrowedTimes = borrowed)
            return snapshot.timetable!!.lessons.map { "${it.validity!!.start} ${it.start}" }
        }
        // Only another date has pair 2 timed: not borrowed.
        check(1, 0, row("25.03.2027", "10:00-11:20"), row("26.03.2027", "00:00-00:00")) shouldBe listOf("2027-03-25 10:00")
        // The same date gives two different times for pair 2: not borrowed.
        check(1, 0, row("26.03.2027", "10:00-11:20", group = "а"), row("26.03.2027", "10:10-11:30", group = "б"), row("26.03.2027", "00:00-00:00"))
        // A half pair neither gives nor takes a whole pair's time.
        check(1, 0, row("26.03.2027", "10:00-10:40", half = "1 півпара"), row("26.03.2027", "00:00-00:00"))
        check(1, 0, row("26.03.2027", "10:00-11:20", group = "а"), row("26.03.2027", "00:00-00:00", half = "2 півпара"))
        // A row whose own time crosses midnight never takes another's: left out and counted.
        check(1, 0, row("26.03.2027", "10:00-11:20", group = "а"), row("26.03.2027", "23:00-01:00", group = "б")) shouldBe listOf("2027-03-26 10:00")
        for (bad in listOf("23:00-01:00", "10:00-09:00")) expect(RozkladLessons.isBadTime(bad), bad)
        for (other in listOf("00:00-00:00", "", "08:30-09:50")) expect(!RozkladLessons.isBadTime(other), other)
        // The same date, one time: borrowed and counted.
        check(0, 1, row("26.03.2027", "10:00-11:20", group = "а"), row("26.03.2027", "00:00-00:00", group = "б")) shouldBe listOf("2027-03-26 10:00", "2027-03-26 10:00")
    }

    /** Identical rows get "#2" by their place in the answer; a substitution on one of them never swaps the two. */
    @Test fun identicalRowsKeepTheirCounterThroughASubstitution() {
        val row = lessons().lessons[0]
        fun teachers(first: String) = snapshot(lessons().copy(lessons = listOf(row.copy(teacher = first), row.copy(teacher = "Друга Особа")))).first.timetable!!.lessons
            .associate { it.externalID to it.teacher }
        val before = teachers("Перша Особа")
        val base = before.keys.min()
        before shouldBe mapOf(base to "Перша Особа", "$base#2" to "Друга Особа")
        // The first one gets a substitute whose name sorts after the second teacher's.
        teachers("Яковенко Я.Я.") shouldBe mapOf(base to "Яковенко Я.Я.", "$base#2" to "Друга Особа")
        // Spellings that fold alike are one subject, named the same whatever the order.
        val spelled = lessons().lessons { it.take(2).with(1) { copy(subject = "вища математика") } }
        for (answer in listOf(spelled, spelled.lessons { it.reversed() })) snapshot(answer).first.subjects.map { it.name } shouldBe listOf("Вища математика")
    }

    /**
     * Connect on Wednesday 24 March, refresh on Monday 29 March (after the clock change): times stay local, the user's note and deletion stay, the
     * school's room change and removal arrive, the same answer again changes nothing, and neither does the next day.
     */
    @Test fun roundTripAcrossTheClockChange() = with(Phone()) {
        day("2027-03-26") shouldBe listOf("08:30 Вища математика", "10:00 Програмування", "10:00 Програмування")
        day("2027-03-26", cancelled = true) shouldBe listOf("11:40 Дискретна математика")
        day("2027-03-29") shouldBe listOf("08:30 Вища математика", "10:00 Англійська мова", "10:00 Англійська мова", "11:40 Філософія", "13:30 Практика")
        for (empty in listOf("2027-03-27", "2027-04-02", "2027-03-19")) day(empty) shouldBe emptyList() // dated, not weekly
        // 08:30 in Kyiv is 06:30 UTC before the change and 05:30 UTC after it.
        resolver().day(date("2027-03-26")).entries.first().start shouldBe utc("2027-03-26", "06:30")
        resolver().day(date("2027-03-29")).entries.first().start shouldBe utc("2027-03-29", "05:30")

        // The student writes a note on Monday's maths and deletes the practice slot.
        val maths = id("2027-03-29", "Вища математика")
        val practice = id("2027-03-29", "Практика")
        note("взяти зошит", on = maths)
        db = db.copy(lessons = db.lessons.withFirst({ it.id == practice }) { MutationStamper.delete(this, clock, Fixture.now) })

        // Monday: maths moves to another room, philosophy is dropped, a new lesson appears on Thursday 1 April.
        val monday = utc("2027-03-29", "07:00")
        val answer = lessons().lessons { rows ->
            rows.with(5) { copy(room = "ауд. 305") }.filterIndexed { index, _ -> index != 7 } + rows[0].copy(date = date("2027-04-01"))
        }
        val refresh = refresh(answer, monday)
        expect(refresh.today == date("2027-03-29") && !refresh.noLessonsInPeriod)
        refresh.plan.counts[SchoolSyncKind.lessons] shouldBe SchoolSyncCount(added = 1, changed = 1, removed = 1) // 1 April; the room; philosophy
        apply(refresh)
        lesson(maths).let { expect(it.room == "ауд. 305" && it.notes == "взяти зошит" && !it.isDeleted) }
        expect(lesson(practice).isDeleted)
        day("2027-03-29") shouldBe listOf("08:30 Вища математика", "10:00 Англійська мова", "10:00 Англійська мова")
        day("2027-04-01") shouldBe listOf("08:30 Вища математика")
        // Last week stays as it was (the past is frozen), although the new window starts on 22 March.
        day("2027-03-17") shouldBe listOf("08:30 Вища математика")
        expect(refresh(answer, monday).plan.isEmpty)
        // A day later nothing changed at the university: yesterday's lessons are not "removed", their notes stay where they are.
        expect(refresh(answer, utc("2027-03-30", "07:00")).plan.isEmpty)
    }

    /**
     * Today is Kyiv's day, whatever the phone's zone: at 23:59 in Kyiv (20:59 UTC in summer; already the next morning in Tokyo) a change to today's
     * lesson is still written; at 00:01 (21:01 UTC; still the afternoon before in New York) that lesson is past and frozen.
     */
    @Test fun todayIsCountedInKyivAtMidnight() = with(Phone()) {
        val answer = lessons().lessons { it.with(5) { copy(room = "ауд. 305") } } // 29 March, maths
        val late = refresh(answer, utc("2027-03-29", "20:59"))
        expect(late.today == date("2027-03-29") && late.plan.counts[SchoolSyncKind.lessons]?.changed == 1)
        val after = refresh(answer, utc("2027-03-29", "21:01"))
        expect(after.today == date("2027-03-30") && after.plan.isEmpty)
    }

    /**
     * A future lesson the university cancels keeps the user's note and shows as cancelled; lessons it moves to another pair or another date keep
     * theirs.
     */
    @Test fun cancelledAndMovedLessonsKeepTheUsersNotes() = with(Phone()) {
        val maths = id("2027-03-29", "Вища математика")
        note("взяти зошит", on = maths)
        note("есе", on = id("2027-03-29", "Філософія"))
        note("форма", on = id("2027-03-29", "Практика"))
        val answer = lessons().lessons { rows ->
            rows.with(5) { copy(cancelled = true) } // maths on 29 March
                .with(7) { copy(date = date("2027-03-31")) } // philosophy: another date
                .with(8) { copy(number = 6, start = time("16:30"), end = time("17:50")) } // practice: another pair the same day
        }
        apply(refresh(answer, utc("2027-03-25", "07:00")))
        expect(!lesson(maths).isDeleted && lesson(maths).notes == "взяти зошит")
        day("2027-03-29", cancelled = true) shouldBe listOf("08:30 Вища математика")
        resolver().day(date("2027-03-31")).entries.first { it.subject.name == "Філософія" }.notes shouldBe "есе"
        resolver().day(date("2027-03-29")).entries.first { it.subject.name == "Практика" }.let { it.startTime to it.notes } shouldBe (time("16:30") to "форма")
        // The university takes the cancellation back: the lesson is held again, with its note.
        apply(refresh(lessons(), utc("2027-03-26", "07:00"), confirmed = true))
        expect(day("2027-03-29", cancelled = true).isEmpty() && lesson(maths).notes == "взяти зошит")
    }

    /**
     * Last week's cancellation is still in every answer (the range starts a week back). Once past it is frozen: it stays when nothing changes, and
     * when the user removed it, it stays removed through the next refreshes.
     */
    @Test fun aPastCancellationTheUserRemovedStaysRemoved() = with(Phone()) {
        day("2027-03-26", cancelled = true) shouldBe listOf("11:40 Дискретна математика")
        // Untouched: refreshes after the day change nothing and keep it cancelled.
        for (day in listOf("2027-03-29", "2027-03-30")) expect(refresh(lessons(), utc(day, "07:00")).plan.isEmpty, day)
        // The user removes the school's cancellation of Friday 26 March.
        val overrideID = SchoolSyncPlanner.id<ScheduleOverride>("change", stored.changes!!.items.first().externalID, stored.source, stored.scope)
        db = db.copy(overrides = db.overrides.withFirst({ it.id == overrideID }) { MutationStamper.delete(this, clock, Fixture.now) })
        day("2027-03-26", cancelled = true) shouldBe emptyList()
        for (day in listOf("2027-03-29", "2027-03-30", "2027-04-01")) {
            val sync = refresh(lessons(), utc(day, "07:00"))
            expect(sync.plan.overrides.isEmpty(), day)
            apply(sync)
            expect(day("2027-03-26", cancelled = true).isEmpty(), day)
        }
    }

    /** The year end: 30 December 2027 (Thursday) and 3 January 2028 (Monday) in one request. */
    @Test fun aRequestAcrossTheYearEnd() {
        fun row(date: String) = """{"object":"КН-21","date":"$date","lesson_number":"1","lesson_time":"08:30-09:50","title":"Вища математика","type":"Л"}"""
        val answer = RozkladDecodeTests.read("""{"psrozklad_export":{"roz_items":[${row("30.12.2027")},${row("03.01.2028")}],"code":"0"}}""")
        val phone = Phone(answer, utc("2027-12-29", "08:00"))
        phone.stored.timetable?.lessons?.map { it.weekday } shouldBe listOf(Weekday.thursday, Weekday.monday)
        for ((day, count) in listOf("2027-12-30" to 1, "2027-12-31" to 0, "2028-01-03" to 1, "2028-01-10" to 0, "2026-12-31" to 0)) {
            expect(phone.resolver().day(date(day)).entries.size == count, day)
        }
        phone.resolver().day(date("2028-01-03")).entries.first().start shouldBe utc("2028-01-03", "06:30")
    }

    /**
     * 03:30 on Sunday 28 March 2027 does not exist in Kyiv (03:00 → 04:00): the lesson starts at 04:30 summer time (01:30 UTC), the calendar's rule for
     * a skipped time; its end, 05:00, is 02:00 UTC.
     */
    @Test fun aLessonInTheSkippedHour() {
        val answer = RozkladDecodeTests.read(
            """{"psrozklad_export":{"roz_items":[{"object":"КН-21","date":"28.03.2027","lesson_number":"1","lesson_time":"03:30-05:00","title":"Нічна зміна","type":"Пр"}],"code":"0"}}""",
        )
        val entry = Phone(answer).resolver().day(date("2027-03-28")).entries.first()
        expect(entry.startTime == time("03:30") && entry.start == utc("2027-03-28", "01:30") && entry.end == utc("2027-03-28", "02:00"))
    }

    /** A request for fewer weeks keeps what the last answer had in the weeks it did not ask for; the planner deletes nothing there. */
    @Test fun weeksNotAskedForKeepTheirLessons() {
        val phone = Phone(lessons().lessons { it + it[0].copy(date = date("2027-04-20")) })
        // Only this week is asked; its answer lacks 20 April, which lies outside.
        val week = LocalDateRange(date("2027-03-22"), date("2027-03-28"))
        val answer = lessons().lessons { rows -> rows.filter { it.date in week } }
        phone.apply(sync(answer, phone.stored, phone.db, range = week))
        expect(!phone.lesson(phone.id("2027-04-20", "Вища математика")).isDeleted)
        phone.day("2027-03-29").size shouldBe 5 // 29 March: from the last answer
        // Another group's stored snapshot never leaks in.
        val other = snapshot(answer, Selection("-1022", "КН-21"), week, phone.stored).first
        expect(other.timetable!!.lessons.all { it.validity!!.start in week })
    }

    /** A server that ignores the dates and sends a whole semester: what lies outside the asked dates is counted, not read, and shown to nobody. */
    @Test fun aWholeSemesterAnswerReadsOnlyTheAskedDates() {
        val answer = lessons().lessons { rows -> rows + listOf("2027-02-01", "2027-05-10", "2027-06-30").map { rows[0].copy(date = date(it)) } }
        val sync = sync(answer, null, T.empty)
        expect(sync.leftOut.outsideRange == 3 && sync.leftOut.unreadable == 1 && sync.leftOut.texts.none { it.args == listOf(LocalizedArgument.Integer(4)) })
        expect(sync.snapshot.timetable!!.lessons.all { it.validity!!.start in range })
        sync.plan.lessons.size shouldBe 11
    }

    /**
     * An empty answer ("nothing found") is a question while stored lessons from today on are gone (term time, or a holiday that starts within the asked
     * weeks) and on a first connect; once nothing is stored from today on (the holidays), it writes nothing, says so, and refreshing goes on.
     */
    @Test fun emptyAnswersAndHolidays() = with(Phone()) {
        val nothing = lessons("nothing-found.json")
        val thursday = utc("2027-03-25", "07:00")
        failsWith(SchoolSyncError.SuspiciousAnswer) { refresh(nothing, thursday) }
        // Half of the weeks gone (the rest still there) is asked too.
        failsWith(SchoolSyncError.SuspiciousAnswer) { refresh(lessons().lessons { rows -> rows.filter { it.date < date("2027-03-29") } }, thursday) }
        // The user applies anyway: the future lessons go, the past stays.
        val applied = refresh(nothing, thursday, confirmed = true)
        expect(applied.plan.counts[SchoolSyncKind.lessons]?.removed == 10 && !applied.noLessonsInPeriod)
        // First connect without lessons: nothing to add, say so.
        failsWith(SchoolSyncError.NoLessons) { sync(nothing, null, T.empty) }
        // The holidays: every stored lesson lies before today. Nothing is written, every day, until lessons come again.
        for (day in listOf("2027-04-05", "2027-04-06", "2027-04-20")) {
            val holiday = refresh(nothing, utc(day, "07:00"))
            expect(holiday.noLessonsInPeriod && holiday.plan.isEmpty && holiday.snapshot == stored, day)
        }
        // An answer with only last week's lessons is the same.
        expect(refresh(lessons().lessons { rows -> rows.filter { it.date <= date("2027-03-30") } }, utc("2027-04-05", "07:00")).noLessonsInPeriod)
        // Lessons come again after the holidays: written as usual.
        val back = refresh(lessons().lessons { listOf(it[0].copy(date = date("2027-04-21"))) }, utc("2027-04-20", "07:00"))
        expect(!back.noLessonsInPeriod && back.plan.counts[SchoolSyncKind.lessons]?.added == 1)
        expect(LeftOut().texts.isEmpty() && RozkladTimetable.noLessonsInPeriodKey == "rozklad.status.noLessons")
    }

    /** A group the server names differently, or no longer has: nothing is written, the user is asked. A group-list request is no lessons request. */
    @Test fun aRenamedOrMissingGroupIsAQuestion() {
        failsWith(RozkladError.GroupRenamed) { sync(lessons().copy(`object` = "КН-31"), null, T.empty) }
        val renamed = lessons().copy(`object` = "кн-21") // case only: the same group
        expect(snapshot(renamed).first.timetable!!.lessons.isNotEmpty())
        failsWith(RozkladError.GroupNotFound) {
            RozkladDecodeTests.read(""" {"psrozklad_export": { "error": { "error_message": "Об`єкт не знайдено", "errorcode": "-90"} ,  "code" : "-90"}}""")
        }
        Selection(RozkladGroup("-1021", "КН-21", "Ф")) shouldBe selection
        failsWith(RozkladError.Unreadable) { RozkladTimetable.plan(null, renamed, RozkladRequest.groupList(university), selection, now, T.empty, timetableID) }
    }

    /** A request built for another group or another university than the selection and the stored snapshot is refused before anything is planned. */
    @Test fun aRequestForAnotherGroupOrUniversityIsRefused() = with(Phone()) {
        val other = RozkladUniversity.of("rozklad.example")
        val wrongGroup = RozkladRequest.lessons(university, "-1022", range)
        // Without a stored snapshot the group is still checked.
        for ((stored, request) in listOf(stored to wrongGroup, stored to RozkladRequest.lessons(other, "-1021", range), null to wrongGroup)) {
            failsWith(RozkladTimetable.Misuse.RequestDoesNotMatch) { RozkladTimetable.plan(stored, lessons(), request, selection, now, db, timetableID) }
        }
        expect(RozkladRequest.lessons(university, "-1021", range).groupID == "-1021" && RozkladRequest.groupList(other).groupID == null)
    }

    /** Only what `SchoolSnapshot` names leaves the decoder: the https link (since 2027-01-02), but no meeting code, no comment. */
    @Test fun onlyWhatTheSnapshotNamesIsKept() {
        val text = Fixture.json(snapshot(lessons()).first)
        expect("meet.example/j/123" in text && "meet.example/plain" !in text) // http is dropped
        for (secret in listOf("Ідентифікатор", "Код", "замість", "Увага")) expect(secret !in text, secret)
    }

    /** End to end: the fixture's online seminar carries its https link onto the stored lesson; the http one is dropped, and no other lesson gets a link. */
    @Test fun theOnlineLinkReachesItsLesson() = with(Phone()) {
        db.lessons.filter { it.link != null }.map { it.id to it.link } shouldBe listOf(id("2027-03-29", "Філософія") to "https://meet.example/j/123?pwd=invented")
        lesson(id("2027-03-29", "Практика")).link shouldBe null
    }

    @Test fun lessonKinds() {
        val kinds = mapOf(
            "Л" to "lecture", "Лк" to "lecture", "лаб." to "lab", "Лб" to "lab", "Пр" to "tutorial", "Пз" to "tutorial", "ПрС" to "tutorial", "Сем" to "seminar",
            "лекція" to "lecture", "Екз" to "Екз", "ІЗн" to "ІЗн",
        )
        for ((text, raw) in kinds) expect(RozkladTimetable.lessonType(text).rawValue == raw, text)
    }

    /** Every message the core can give has an English value and all 12 translations in the catalog (needs_review until a native speaker checks them). */
    @Test fun messagesAreInTheCatalog() {
        val strings = TabulaJSON.parse(RepositoryFile.file("Resources/Localizable.xcstrings").readBytes(), strict = false)["strings"]!!
        val keys = RozkladTimetable.allL10nKeys
        expect(keys.toSet().size == keys.size && keys.size == 17)
        for (key in keys) {
            val languages = (strings[key]?.get("localizations") as? JSONValue.Object)?.members.orEmpty().keys.sorted()
            expect(languages == listOf("cs", "de", "en", "fr", "hu", "ja", "pl", "ro", "sk", "sr", "sr-Latn", "uk", "zh-Hans"), key)
        }
    }
}

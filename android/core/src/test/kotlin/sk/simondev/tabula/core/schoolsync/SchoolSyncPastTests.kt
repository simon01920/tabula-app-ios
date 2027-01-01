package sk.simondev.tabula.core.schoolsync

import java.time.Duration
import org.junit.jupiter.api.Assertions.assertTimeout
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.Executable
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.sync.SyncMerge
import sk.simondev.tabula.core.sync.latestTimestamp

/**
 * The rule for every connector (SCHOOL_SYNC §2): a refresh never removes or shortens anything before today, and notes, attendance and edits
 * survive. Calendar feeds (whole term or a moving window) are the hardest case, so they are tested here.
 */
class SchoolSyncPastTests {
    private val id = SchoolSyncPlanner.timetableID("calendar", "feed-1")
    private class Slot(val subject: String, val dates: List<LocalDate>, val start: String, val end: String)

    private fun stamp(date: LocalDate, time: String) = date.isoString.replace("-", "") + "T" + time

    /** One event per date (no RRULE), as many exports write them. */
    private fun feed(vararg slots: Slot) =
        C.calendar(slots.flatMap { slot -> slot.dates.map { C.event(slot.subject, stamp(it, slot.start), stamp(it, slot.end)) } })

    private fun result(data: ByteArray, today: LocalDate, window: LocalDateRange? = null, previous: SchoolSnapshot? = null, database: TabulaDatabase? = null) =
        C.read(data).snapshot("calendar", "feed-1", "Feed", null, C.zone, today, window, previous, database)

    private fun snapshot(data: ByteArray, today: LocalDate, window: LocalDateRange?, previous: SchoolSnapshot?) = result(data, today, window, previous).snapshot

    private fun sync(previous: SchoolSnapshot?, current: SchoolSnapshot, db: TabulaDatabase, today: LocalDate, clock: TestClock) =
        T.apply(T.plan(previous, current, db, confirmed = true, today = today), db, clock)

    /** "date time subject note" of every lesson shown before [before]. */
    private fun past(db: TabulaDatabase, from: LocalDate, before: LocalDate): List<String> =
        ScheduleResolver.of(db, id, C.context)?.days(LocalDateRange(from, before.adding(days = -1))).orEmpty().flatMap { it.entries }
            .map { "${it.date} ${it.startTime} ${it.subject.name} ${it.notes ?: "-"}" }.sorted()

    /** The lines without the note. */
    private fun plain(lines: List<String>) = lines.map { it.split(" ").take(3).joinToString(" ") }
    private fun twice(lines: List<String>) = plain(lines).groupBy { it }.filter { it.value.size > 1 }.keys.sorted()
    private fun weeks(first: String, count: Int) = List(count) { date(first).adding(days = 7 * it) }
    private fun fortnight(today: LocalDate) = LocalDateRange(today, today.adding(days = 13))
    private fun SchoolSnapshot?.ids() = this?.timetable?.lessons?.map { it.externalID }
    private fun noted(db: TabulaDatabase) =
        db.copy(lessons = db.lessons.mapIndexed { index, lesson -> if (!lesson.isDeleted && lesson.notes == null) lesson.copy(notes = "note $index") else lesson })

    private val newYear = date("2027-01-01")

    /** The calendar-link case: a whole-term feed from 4 January, today 1 February; the file later drops 11 January. */
    @Test fun aWholeTermFeedThatDropsAPastWeekKeepsIt() {
        val clock = TestClock()
        val today = date("2027-02-01")
        val term = LocalDateRange(today, date("2027-02-28"))
        val dates = weeks("2027-01-04", 8)
        val first = snapshot(feed(Slot("Algebra", dates, "080000", "093000")), today, term, null)
        var db = sync(null, first, T.empty, today, clock)
        val before = past(db, newYear, today)
        before.size shouldBe 4
        val second = snapshot(feed(Slot("Algebra", dates - date("2027-01-11"), "080000", "093000")), today, term, first)
        db = sync(first, second, db, today, clock)
        past(db, newYear, today) shouldBe before
    }

    /** A block that has not started when a moving window first shows it keeps its ID (and the user's note) once the window passes its start. */
    @Test fun aBlockKeepsItsIDWhenAMovingWindowPassesItsStart() {
        val clock = TestClock()
        val block = weeks("2027-01-18", 4)
        val day1 = date("2027-01-11")
        val day2 = date("2027-01-25")
        fun read(today: LocalDate, previous: SchoolSnapshot?) =
            snapshot(feed(Slot("Seminar", block.filter { it in fortnight(today) }, "100000", "113000")), today, fortnight(today), previous)
        val first = read(day1, null)
        var db = sync(null, first, T.empty, day1, clock)
        db = db.copy(lessons = db.lessons.with(0) { copy(notes = "read chapter 2") })
        val second = read(day2, first)
        second.ids() shouldBe first.ids()
        db = sync(first, second, db, day2, clock)
        db.lessons.filter { !it.isDeleted }.map { it.notes } shouldBe listOf("read chapter 2")
        expect(past(db, day1, day2.adding(days = 21)).all { it.endsWith("read chapter 2") })
    }

    /**
     * A lesson of 4–25 January that the school brings back from 15 February (same ID, today 10 February): a new generation starts, the old one
     * keeps its days, and 1 and 8 February stay empty.
     */
    @Test fun aLessonBackAfterAGapIsNotJoinedAcrossIt() {
        val clock = TestClock()
        fun snapshot(start: String, end: String): SchoolSnapshot {
            val lesson = SchoolLesson(
                "L", "s0", Weekday.monday, start = time("08:00"), end = time("09:00"), validity = LocalDateRange(date(start), date(end)),
            )
            return SchoolSnapshot("calendar", "feed-1", "Feed", T.subjects.take(1), SchoolTimetable(emptyList(), Weekday.workweek, lessons = listOf(lesson)))
        }
        val first = snapshot("2027-01-04", "2027-01-25")
        var db = sync(null, first, T.empty, date("2027-01-04"), clock)
        val today = date("2027-02-10")
        val before = past(db, newYear, today)
        val second = snapshot("2027-02-15", "2027-03-08")
        db = sync(first, second, db, today, clock)
        past(db, newYear, today) shouldBe before
        past(db, newYear, date("2027-03-09")).size shouldBe 4 + 4
        // The next refresh with the same answer changes nothing; the new generation is the one that follows the school.
        expect(T.plan(second, second, db, today = today).isEmpty)
    }

    /**
     * Random refresh sequences, whole-term and moving-window feeds, weeks dropped and added, notes on every lesson: after each refresh the days
     * before today show exactly what they showed before (nothing lost, nothing added, notes kept), and no past lesson is shown twice.
     */
    @Test fun propertyNothingBeforeTodayIsLost() {
        val rng = TestRNG(0x9A57)
        val budget = FailureBudget()
        val start = date("2027-01-04")
        val end = start.adding(days = 80)
        val slots = listOf(Triple("Algebra", "080000", "093000"), Triple("Physics", "100000", "113000"), Triple("History", "120000", "133000"))
        for (round in 0 until 60) {
            val clock = TestClock()
            // A moving window, a whole-term feed, or a file without a window (the planner's `today` alone protects the past).
            val mode = rng.nextInt(3)
            var db = T.empty
            var previous: SchoolSnapshot? = null
            val firstDay = start.adding(days = rng.nextInt(7))
            for (step in 0 until 7) {
                val today = firstDay.adding(days = 7 * step)
                val window = if (mode == 0) fortnight(today) else if (mode == 1) LocalDateRange(today, start.adding(days = 70)) else null
                val data = feed(*slots.mapIndexed { index, (name, from, to) ->
                    val dates = (0 until 10).map { start.adding(days = 7 * it + index) }.filter { (mode != 0 || it in window!!) && rng.nextInt(10) > 1 }
                    Slot(name, dates, from, to)
                }.toTypedArray())
                val current = snapshot(data, today, window, previous)
                if (current.timetable == null) continue
                fun record(what: String) = budget.record("round $round step $step mode $mode today $today: $what")
                val before = past(db, start, today)
                db = sync(previous, current, db, today, clock)
                if (T.errors(db).isNotEmpty()) record("invalid")
                val after = past(db, start, today)
                // Connecting fills the past; every refresh after it leaves the past exactly as it was.
                if (previous != null && before != after) record("lost ${before - after.toSet()} added ${after - before.toSet()}")
                if (twice(after).isNotEmpty()) record("a past lesson twice ${twice(after)}")
                // A second phone (no snapshot, this database) passes the result's `plannerPrevious`: it shows exactly what this one shows, keeps
                // the past with its notes, and nothing twice, right after the connect too.
                val result = result(data, today, window, database = db)
                val clockOther = TestClock(3u).also { it.receive(db.latestTimestamp) }
                val other = sync(result.plannerPrevious, result.snapshot, db, today, clockOther)
                if (past(other, start, today) != after || plain(past(other, start, end)) != plain(past(db, start, end))) record("a second phone shows something else")
                // The user writes a note on every lesson.
                db = noted(db)
                previous = current
            }
        }
        budget.verify()
    }

    /**
     * The same rule for connectors with stable IDs and date ranges (MAIS, AIS): random ranges per lesson, lessons leaving and coming back, today
     * moving on. The past never changes after the connect, and no past day shows a lesson twice.
     */
    @Test fun propertyStableIDsKeepThePast() {
        val rng = TestRNG(0x51AB)
        val budget = FailureBudget()
        val start = date("2027-01-04")
        for (round in 0 until 60) {
            val clock = TestClock()
            var db = T.empty
            var previous: SchoolSnapshot? = null
            val firstDay = start.adding(days = rng.nextInt(7))
            for (step in 0 until 7) {
                val today = firstDay.adding(days = 7 * step)
                val lessons = (0 until 3).mapNotNull { index ->
                    if (rng.nextInt(5) == 0) return@mapNotNull null
                    val first = start.adding(days = 7 * rng.nextInt(8) + index)
                    SchoolLesson(
                        "L$index", "s$index", first.weekday, start = time("08:00"), end = time("09:00"),
                        validity = LocalDateRange(first, first.adding(days = 7 * rng.nextInt(6))),
                    )
                }
                if (lessons.isEmpty()) continue
                val current = SchoolSnapshot("calendar", "feed-1", "Feed", T.subjects.take(3), SchoolTimetable(emptyList(), Weekday.workweek, lessons = lessons))
                val before = past(db, start, today)
                db = sync(previous, current, db, today, clock)
                val after = past(db, start, today)
                if (previous != null && before != after) budget.record("round $round step $step: lost ${before - after.toSet()} added ${after - before.toSet()}")
                if (twice(after).isNotEmpty()) budget.record("round $round step $step: a past lesson twice")
                db = noted(db)
                previous = current
            }
        }
        budget.verify()
    }

    /**
     * A future lesson whose first week the file drops keeps its ID (first date 11 January) while it now starts 18 January; an every-second-week
     * one likewise (12 → 26 January). A second phone without a snapshot still recognises both, and only when it passes `database`; stored
     * lessons of other slots are not even hashed (2000 of them stay fast).
     */
    @Test fun aSecondPhoneRecognisesLessonsWhoseStartMovedLater() {
        val today = date("2027-01-04")
        fun file(dropped: Int) = feed(
            Slot("Algebra", weeks("2027-01-11", 6).drop(dropped), "080000", "093000"),
            Slot("Physics", List(4) { date("2027-01-12").adding(days = 14 * it) }.drop(dropped), "100000", "113000"),
        )
        val clock = TestClock(1u)
        val first = snapshot(file(0), today, null, null)
        var a = sync(null, first, T.empty, today, clock)
        val second = snapshot(file(1), today, null, first)
        second.ids() shouldBe first.ids()
        a = sync(first, second, a, today, clock)
        fun phoneB(database: TabulaDatabase?) = result(file(1), today, database = database)
        val b = phoneB(a)
        b.snapshot.ids() shouldBe second.ids()
        T.plan(null, b.snapshot, a, confirmed = true, today = today).lessons shouldBe emptyList()
        b.plannerPrevious.ids()?.sorted() shouldBe second.ids()?.sorted()
        expect(T.plan(b.plannerPrevious, b.snapshot, a, today = today).isEmpty)
        // Forgetting `database` makes new lessons beside the stored ones (shown twice).
        T.plan(null, phoneB(null).snapshot, a, confirmed = true, today = today).lessons.size shouldBe 2
        // 2000 stored lessons in slots the file does not have.
        val big = a.copy(lessons = a.lessons + List(2000) { a.lessons.first().copy(id = T.newID(), room = "Room $it") })
        assertTimeout(Duration.ofMillis(1500), Executable { phoneB(big).snapshot.ids() shouldBe second.ids() })
    }

    /**
     * A connects on 11 January with a 14-day window, B (a second phone, no saved snapshot) on 25 January; both refresh every week and merge
     * through `SyncMerge`: no day shows a lesson twice, and B's first answer recognises A's lessons.
     */
    @Test fun aSecondPhoneWithoutASnapshotShowsNothingTwice() {
        val term = weeks("2027-01-04", 12)
        fun snapshot(today: LocalDate, previous: SchoolSnapshot?, database: TabulaDatabase? = null): SchoolSnapshot {
            val dates = term.filter { it in fortnight(today) }
            val data = feed(Slot("Algebra", dates, "080000", "093000"), Slot("Physics", dates.map { it.adding(days = 1) }, "100000", "113000"))
            return result(data, today, fortnight(today), previous, database).snapshot
        }
        fun doubled(db: TabulaDatabase) = twice(past(db, newYear, date("2027-04-01")))
        val clockA = TestClock(1u)
        val clockB = TestClock(2u)
        var today = date("2027-01-11")
        var previousA = snapshot(today, null)
        var a = sync(null, previousA, T.empty, today, clockA)
        fun refreshA() {
            val next = snapshot(today, previousA)
            a = sync(previousA, next, a, today, clockA)
            previousA = next
        }
        today = date("2027-01-18")
        refreshA()
        today = date("2027-01-25")
        var previousB = snapshot(today, null, a)
        expect(previousA.ids()!!.containsAll(previousB.ids()!!))
        var b = sync(null, previousB, a, today, clockB)
        doubled(b) shouldBe emptyList()
        repeat(6) {
            refreshA()
            b = SyncMerge.merge(b, a)
            val next = snapshot(today, previousB)
            b = sync(previousB, next, b, today, clockB)
            previousB = next
            a = SyncMerge.merge(a, b)
            b = SyncMerge.merge(b, a)
            expect(doubled(a).isEmpty(), today)
            today = today.adding(days = 7)
        }
        // Every week from A's first window on, Monday and Tuesday, once.
        past(a, newYear, today).size shouldBe 2 * term.count { it >= date("2027-01-11") && it < today }
    }
}

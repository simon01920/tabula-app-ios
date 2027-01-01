package sk.simondev.tabula.core.schoolsync

import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.schoolsync.CalendarLinkPolicy.TransportError

/** CALENDAR_LINKS §3, §4, §7: the window of a refreshing feed, the refresh policy and the connection's state. Feeds are invented. */
class CalendarLinkTests {
    private val testScope = "test-scope"

    private fun result(data: ByteArray, today: String, group: String? = null, scope: String = testScope, previous: SchoolSnapshot? = null, database: TabulaDatabase? = null) =
        CalendarLinkFeed.snapshot(CalendarLinkFeed.read(data, listOf("sk")), scope, "Feed", group, C.zone, date(today), previous, database)

    private fun snapshot(data: ByteArray, today: String, previous: SchoolSnapshot? = null) = result(data, today, previous = previous).snapshot

    /** The planner as `applySchoolSync` runs it, with `today` (the past is frozen). */
    private fun sync(previous: SchoolSnapshot?, current: SchoolSnapshot, db: TabulaDatabase, today: String, confirmed: Boolean = false): TabulaDatabase {
        val result = T.apply(T.plan(previous, current, db, confirmed, date(today)), db, TestClock())
        T.errors(result) shouldBe emptyList()
        return result
    }

    /** "date start subject" of every lesson the timetable shows from Jan to Mar 2027. */
    private fun shown(db: TabulaDatabase, scope: String = testScope): List<String> =
        ScheduleResolver.of(db, SchoolSyncPlanner.timetableID(CalendarLinkConnection.source, scope), C.context)!!
            .days(LocalDateRange(date("2027-01-01"), date("2027-03-31"))).flatMap { it.entries }.map { "${it.date} ${it.startTime} ${it.subject.name}" }.sorted()

    private fun weekly(name: String, day: String, count: Int) = C.event(name, "${day}T080000", "${day}T093000", "FREQ=WEEKLY;COUNT=$count")
    private val feed = snapshot(C.calendar(weekly("Algebra", "20270111", 3)), "2027-01-11")

    // Window

    @Test fun aMovingWindowFeedNeverDeletesThePast() {
        // USOS style: only the coming weeks. Monday Jan 11: Algebra Mondays, Physics Wednesdays, three weeks each.
        val first = snapshot(C.calendar(weekly("Algebra", "20270111", 3), weekly("Fyzika", "20270113", 3)), "2027-01-11")
        first.timetable?.range shouldBe LocalDateRange(date("2027-01-11"), date("2027-01-27"))
        var db = sync(null, first, T.empty, "2027-01-11")
        // A week later the feed starts at Jan 18 and Physics is gone: its Jan 13 lesson happened and stays, the later ones go.
        val second = snapshot(C.calendar(weekly("Algebra", "20270118", 3)), "2027-01-18", first)
        db = sync(first, second, db, "2027-01-18", confirmed = true)
        shown(db) shouldBe listOf(
            "2027-01-11 08:00 Algebra", "2027-01-13 08:00 Fyzika", "2027-01-18 08:00 Algebra", "2027-01-25 08:00 Algebra", "2027-02-01 08:00 Algebra",
        )
    }

    @Test fun aWholeTermFeedThatDropsAPastWeekKeepsIt() {
        // STAG style: the whole term. Today is Feb 1; the university later removes the Jan 11 lesson from the file.
        val term = snapshot(C.calendar(weekly("Algebra", "20270104", 8)), "2027-02-01")
        term.timetable?.range?.start shouldBe date("2027-02-01")
        var db = sync(null, term, T.empty, "2027-02-01")
        val before = shown(db)
        val edited = C.calendar(C.event("Algebra", "20270104T080000", "20270104T093000"), weekly("Algebra", "20270118", 6))
        db = sync(term, snapshot(edited, "2027-02-01", term), db, "2027-02-01", confirmed = true)
        shown(db) shouldBe before
    }

    @Test fun aReinstallWithTheSameLinkDoublesNothingAndKeepsNotes() {
        val scope = CalendarLinkConnection.scope("https://feeds.example.edu/cal/student-1.ics?key=k1")!!
        // The same address written differently gives the same scope; another link another one.
        CalendarLinkConnection.scope("https://FEEDS.example.edu:443/cal/student-1.ics?key=k1#top") shouldBe scope
        assertNotEquals(scope, CalendarLinkConnection.scope("https://feeds.example.edu/cal/student-1.ics?key=k2"))
        CalendarLinkConnection.scope("http://feeds.example.edu/cal/student-1.ics?key=k1") shouldBe null
        expect(scope.length == 64 && "k1" !in scope && "feeds" !in scope)

        val data = C.calendar(weekly("Algebra", "20270111", 6), weekly("Fyzika", "20270112", 6))
        var db = sync(null, result(data, "2027-01-11", scope = scope).snapshot, T.empty, "2027-01-11")
        val before = shown(db, scope)
        db = db.copy(lessons = db.lessons.with(0) { copy(notes = "Bring a calculator") })

        // Reinstalled a week later (or a second phone): no saved snapshot, the same link, the timetable is already there.
        db = sync(null, result(data, "2027-01-18", scope = scope, database = db).snapshot, db, "2027-01-18")
        db.lessons.count { !it.isDeleted } shouldBe 2
        expect(db.lessons[0].notes == "Bring a calculator" && !db.lessons[0].isDeleted)
        shown(db, scope) shouldBe before
        // The database (and so backups and cloud records, made from it) holds neither the link nor its hash.
        val stored = String(db.encoded())
        expect(listOf(scope, "student-1", "feeds.example.edu").none { it in stored })
    }

    @Test fun theWindowStartsAtTheFirstDateWhenTheFeedStartsLaterAndEndsAtItsLastDate() {
        snapshot(C.calendar(weekly("Algebra", "20270301", 2)), "2027-01-11").timetable?.range shouldBe LocalDateRange(date("2027-03-01"), date("2027-03-08"))

        val examsOnly = snapshot(C.calendar(C.event("Skúška Algebra", "20270120T090000", "20270120T110000")), "2027-01-11")
        examsOnly.timetable shouldBe null
        examsOnly.exams?.range shouldBe LocalDateRange(date("2027-01-20"))

        // Only the past: the window is today alone, so nothing that happened can go.
        snapshot(C.calendar(weekly("Algebra", "20261102", 2)), "2027-01-11").timetable?.range shouldBe LocalDateRange(date("2027-01-11"))

        expect(result(C.calendar(), "2027-01-11").isEmpty)
        CalendarLinkFeed.window(SchoolSnapshot("ics", "s", "n"), date("2027-01-11")) shouldBe null
    }

    @Test fun muchSmallerAnswersAskAndDeleteLessonsRemovesOnlyWhatCameFromTheLink() {
        val full = snapshot(C.calendar(weekly("Algebra", "20270111", 3), weekly("Fyzika", "20270112", 3), weekly("Chémia", "20270113", 3)), "2027-01-11")
        var db = sync(null, full, T.empty, "2027-01-11")
        failsWith(SchoolSyncError.SuspiciousAnswer) { T.plan(full, feed, db) }

        // The user's own lesson in a subject of the link, and their own subject.
        val algebra = db.subjects.first { it.name == "Algebra" }
        val own = db.lessons.first { it.subjectID == algebra.id }
            .copy(id = T.newID(), occurrence = LessonOccurrenceRule.every(Weekday.friday), validity = LessonValidity.Always)
        db = db.copy(lessons = db.lessons + own)
        db = sync(full, CalendarLinkFeed.emptied(full), db, "2027-01-11", confirmed = true)
        db.lessons.filter { !it.isDeleted }.map { it.id } shouldBe listOf(own.id)
        db.subjects.filter { !it.isDeleted }.map { it.name } shouldBe listOf("Algebra") // still used by the user's lesson
    }

    @Test fun aChosenGroupFiltersTheFeed() {
        val data = C.calendar(
            C.event("Jazyk", "20270111T080000", "20270111T093000", "FREQ=WEEKLY;COUNT=3", extra = listOf("DESCRIPTION:1. skupina")),
            C.event("Jazyk", "20270112T080000", "20270112T093000", "FREQ=WEEKLY;COUNT=3", extra = listOf("DESCRIPTION:2. skupina")),
        )
        CalendarLinkFeed.read(data, listOf("sk")).groups shouldBe listOf("1. skupina", "2. skupina")
        val second = result(data, "2027-01-11", group = "2. skupina").snapshot
        second.timetable?.lessons?.map { it.weekday } shouldBe listOf(Weekday.tuesday)
        second.exams shouldBe null // no exams in the feed: the part was not read
    }

    // Policy and state

    private val t0 = Instant.ofEpochSecond(1_800_000_000)

    /** An invented private feed address; it must never appear in anything the connection writes or prints. */
    private val canaryLink = "https://feeds.example.edu/cal/CANARY-link-token-1.ics?key=CANARY-link-key-1"

    private fun connection(group: String? = null, previous: SchoolSnapshot? = null) = CalendarLinkConnection.of(canaryLink, group, "n", C.zone, previous, t0)!!
    private fun Instant.hours(hours: Double): Instant = plusSeconds((hours * 3600).toLong())

    @Test fun refreshIsDueAfterSixHoursAndBacksOffAfterFailures() {
        var connection = connection()
        fun isDue(at: Instant) = CalendarLinkPolicy.isDue(connection, at)
        expect(!isDue(t0.hours(5.0)) && isDue(t0.hours(6.1)))
        // A clock that moved back does not block refreshing.
        expect(isDue(t0.plusSeconds(-60)))

        val later = t0.hours(7.0)
        connection = connection.failed(CalendarLinkProblem.download, later)
        expect(!isDue(later.hours(0.98)) && isDue(later.hours(1.02)))
        connection = connection.failed(CalendarLinkProblem.download, later)
        expect(!isDue(later.hours(2.0)) && isDue(later.hours(3.1)))
        connection = connection.failed(CalendarLinkProblem.unreadable, later)
        expect(connection.isPaused && !isDue(later.hours(720.0)))

        connection = connection.succeeded(later, "\"v2\"", null, null)
        expect(!connection.isPaused && connection.failures == 0 && connection.problem == null && connection.etag == "\"v2\"")
        // A 304 carries no validators: the old ones stay.
        connection.succeeded(later, null, null, null).etag shouldBe "\"v2\""
    }

    /** An exams-only file (or a lessons-only one) does not make the connection forget the other part. */
    @Test fun aPartialFileKeepsTheOtherPartInPrevious() {
        val exams = SchoolPart(listOf(SchoolExam("e", feed.subjects.first().externalID, "Test", ExamKind.test, date("2027-01-20"))))
        val kept = connection(previous = feed).succeeded(t0, null, null, feed.copy(timetable = null, exams = exams)).previous!!
        kept.timetable shouldBe feed.timetable
        kept.exams shouldBe exams
    }

    @Test fun notNowIsAskedAgainOnlyAfterSixHours() {
        val asked = t0.hours(7.0)
        val (connection, asksUser) = connection(previous = feed).record(CalendarLinkApply.suspicious, feed, "e", null, asked)
        expect(asksUser)
        expect(connection.lastSuccess == t0 && connection.etag == null && connection.failures == 0)
        expect(!CalendarLinkPolicy.isDue(connection, asked.hours(5.0)) && CalendarLinkPolicy.isDue(connection, asked.hours(6.1)))
    }

    @Test fun eachApplyOutcomeLeavesTheRightState() {
        val (applied, asksUser) = connection().record(CalendarLinkApply.applied, feed, "e1", "m1", t0)
        expect(!asksUser && applied.previous == feed && applied.etag == "e1" && applied.problem == null)
        val deleted = connection().record(CalendarLinkApply.timetableDeleted, feed, null, null, t0).connection
        expect(deleted.problem == CalendarLinkProblem.timetableDeleted && deleted.isPaused && deleted.previous == null)
        val refused = connection().record(CalendarLinkApply.refused, feed, null, null, t0).connection
        expect(refused.problem == CalendarLinkProblem.refused && refused.failures == 1 && refused.previous == null)

        // Cancelled background time is not a failure; Remove forgets the link only after Delete Lessons worked.
        CalendarLinkPolicy.problem(TransportError.cancelled, appActive = true) shouldBe null
        CalendarLinkPolicy.problem(TransportError.tooLarge, appActive = true) shouldBe CalendarLinkProblem.tooLarge
        // Cut in the background mid-request: "connection lost" is not counted.
        CalendarLinkPolicy.problem(TransportError.other, appActive = false) shouldBe null
        CalendarLinkPolicy.problem(TransportError.other, appActive = true) shouldBe CalendarLinkProblem.download
        CalendarLinkApply.entries.filter(CalendarLinkPolicy::mayForget) shouldBe listOf(CalendarLinkApply.applied, CalendarLinkApply.timetableDeleted)
    }

    @Test fun aDeadLinkStopsAutomaticRefreshWithoutCountingAsAFailure() {
        fun answers(vararg status: Int) = status.map(CalendarLinkPolicy::answer).toSet()
        answers(401, 403, 404, 410) shouldBe setOf(CalendarLinkPolicy.Answer.linkGone)
        answers(200) shouldBe setOf(CalendarLinkPolicy.Answer.content)
        answers(304) shouldBe setOf(CalendarLinkPolicy.Answer.notModified)
        answers(301, 429, 500, 503) shouldBe setOf(CalendarLinkPolicy.Answer.failed)
        val dead = connection().failed(CalendarLinkProblem.linkGone, t0)
        expect(dead.isPaused && dead.failures == 0)
        val replaced = dead.copy(etag = "x").linkReplaced("new.example.edu")
        expect(!replaced.isPaused && replaced.etag == null && replaced.host == "new.example.edu")
    }

    @Test fun theConnectionFileHoldsOnlyItsFixedFieldsAndNeverTheLink() {
        val connection = connection(group = "2. skupina", previous = feed).failed(CalendarLinkProblem.download, t0)
            .copy(etag = "\"v1\"", lastModified = "Mon, 11 Jan 2027 08:00:00 GMT")
        connection.toJSON().members.keys shouldBe setOf(
            "scope", "host", "group", "name", "timeZoneID", "lastSuccess", "lastAttempt", "failures", "problem", "etag", "lastModified", "previous",
        )
        Fixture.roundTrip(CalendarLinkConnection, connection) shouldBe connection
        expect(connection.host == "feeds.example.edu" && connection.timeZoneID == "Europe/Bratislava")
        connection.timeZone(fallback = ZoneOffset.UTC) shouldBe C.zone

        // Canary: the link's path and query are in no encoded form, description or problem text key; the scope is not printed either.
        val outputs = listOf(Fixture.json(connection), connection.toString()) + CalendarLinkProblem.entries.map { "$it ${it.l10nKey}" }
        expect(outputs.none { "CANARY" in it } && connection.scope !in connection.toString())
        CalendarLinkConnection.of("file:///tmp/x.ics", null, "n", C.zone, null, t0) shouldBe null
    }
}

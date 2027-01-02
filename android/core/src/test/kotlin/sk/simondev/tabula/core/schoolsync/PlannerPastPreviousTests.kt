package sk.simondev.tabula.core.schoolsync

import java.util.UUID
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schoolsync.T.lessons
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.core.sync.MutationStamper

/**
 * SCHOOL_SYNC §2, the frozen past on a refresh: a lesson or change that lies wholly before today takes no part, on either side of the merge
 * (`previous` and `current`): not removed, not added, not rewritten, not counted, and its notes stay where they are. A subject missing from the
 * last answer is not new when it is stored: the user's name stays.
 */
class PlannerPastPreviousTests {
    private val feed = SchoolSyncPlanner.timetableID("calendar", "feed-1")
    private val school = T.timetableID(T.snapshot(T.base))

    private fun range(start: String, end: String) = LocalDateRange(date(start), date(end))
    private fun SchoolSyncPlan.count(kind: SchoolSyncKind) = counts[kind]
    private val SchoolSnapshot?.departedLessons get() = this?.departed?.lessons?.map { it.externalID }

    private fun file(vararg dates: String): ByteArray = C.calendar(
        listOf(C.event("Matematika - Prednáška", "20270104T080000", "20270104T094000", rule = "FREQ=WEEKLY;UNTIL=20270329T094000;BYDAY=MO", uid = "w")) +
            dates.map { C.event("Konzultácia", "${it}T100000", "${it}T110000", uid = "c$it") },
    )

    private fun snapshot(data: ByteArray, today: LocalDate, previous: SchoolSnapshot?): SchoolSnapshot =
        C.read(data).snapshot("calendar", "feed-1", "Feed", null, C.zone, today, previous = previous).snapshot

    /** Calendar feeds build runs from today on: a one-time event of last week is in `previous` only. */
    @Test fun aPastOneTimeEventIsNotRemovedAndKeepsItsNotes() {
        val clock = TestClock()
        // Connect on Monday 4 January with a consultation on Tuesday 5 January.
        val monday = date("2027-01-04")
        val first = snapshot(file("20270105"), monday, null)
        var db = T.apply(T.plan(null, first, T.empty, today = monday), T.empty, clock)
        val consultation = db.lessons.first { it.validity == LessonValidity.Range(range("2027-01-05", "2027-01-05")) }
        db = db.copy(lessons = db.lessons.withFirst({ it.id == consultation.id }) { copy(notes = "otázky k úlohe 3") })
        // Wednesday 6 January: the same file plus a consultation on 19 January.
        val wednesday = date("2027-01-06")
        val previous = first.keepingUnread(null)
        val second = snapshot(file("20270105", "20270119"), wednesday, previous)
        val plan = T.plan(previous, second, db, today = wednesday)
        // Only the new consultation is added; the past one is neither removed nor rewritten, and its note stays with it alone.
        plan.count(SchoolSyncKind.lessons) shouldBe SchoolSyncCount(added = 1, changed = 0, removed = 0)
        db = T.apply(plan, db, clock)
        db.lessons.first { it.id == consultation.id }.notes shouldBe "otázky k úlohe 3"
        db.lessons.count { it.notes == "otázky k úlohe 3" } shouldBe 1
    }

    /**
     * EduPage-style: a weekly lesson whose version ended on 25 January, still in every answer; on 10 February the school adds a lesson of the same
     * subject. The ended one stays with its note (nothing "moved"), the new one has none.
     */
    @Test fun aWeeklyLessonThatEndedInThePastStaysWithItsNotes() {
        val clock = TestClock()
        val ended = T.lesson("c1", 0, Weekday.monday, 0).copy(validity = range("2027-01-04", "2027-01-25"))
        val first = T.snapshot(listOf(ended, T.lesson("c3", 2, Weekday.tuesday, 0)), T.subjects.take(3))
        var db = T.apply(T.plan(null, first, T.empty, today = date("2027-01-04")), T.empty, clock)
        val lesson = T.lesson(db, first, "c1")!!
        db = db.copy(lessons = db.lessons.withFirst({ it.id == lesson.id }) { copy(notes = "test on fractions") })
        val added = T.lesson("c9", 0, Weekday.wednesday, 1).copy(validity = range("2027-02-15", "2027-06-30"))
        val second = first.lessons { it + added }
        val today = date("2027-02-10")
        val plan = T.plan(first, second, db, today = today)
        plan.count(SchoolSyncKind.lessons) shouldBe SchoolSyncCount(added = 1)
        expect(plan.deletedLessons.isEmpty() && plan.lessons.none { it.id == lesson.id })
        db = T.apply(plan, db, clock)
        T.lesson(db, second, "c1")?.notes shouldBe "test on fractions"
        T.lesson(db, second, "c1")?.validity shouldBe lesson.validity
        T.lesson(db, second, "c9")!!.notes shouldBe null
        expect(T.plan(second, second, db, today = today.adding(days = 7)).isEmpty)
    }

    /**
     * MAIS/AIS: one course in two runs with stable IDs around the exam break; the first run is over. The same answer changes nothing, and a make-up
     * run of the course does not take the first run's note.
     */
    @Test fun aSplitRunThatEndedIsNotRemovedOrRewritten() {
        fun run(external: String, from: String, to: String) =
            SchoolLesson(external, "s0", Weekday.monday, start = time("08:00"), end = time("09:30"), validity = range(from, to))
        val answer = SchoolSnapshot(
            "mais", "uni|group:1", "Group", listOf(T.subjects[0]),
            SchoolTimetable(emptyList(), Weekday.workweek, lessons = listOf(run("L#1", "2027-01-04", "2027-01-18"), run("L#2", "2027-02-08", "2027-03-29"))),
        )
        val clock = TestClock()
        var db = T.apply(T.plan(null, answer, T.empty, today = date("2027-01-04")), T.empty, clock)
        val first = T.lesson(db, answer, "L#1")!!
        db = db.copy(lessons = db.lessons.withFirst({ it.id == first.id }) { copy(notes = "seminar paper") })
        val today = date("2027-02-10")
        expect(T.plan(answer, answer, db, today = today).isEmpty)
        val makeUp = answer.lessons { it + run("L#3", "2027-04-05", "2027-04-26") }
        val plan = T.plan(answer, makeUp, db, today = today)
        plan.count(SchoolSyncKind.lessons) shouldBe SchoolSyncCount(added = 1)
        db = T.apply(plan, db, clock)
        T.lesson(db, makeUp, "L#1")?.notes shouldBe "seminar paper"
        T.lesson(db, makeUp, "L#1")?.validity shouldBe first.validity
        T.lesson(db, makeUp, "L#3")!!.notes shouldBe null
    }

    /** An edit the app makes: stamped, so the field's clock tells it was written after the sync created the entity. */
    private fun <E : SyncEntity> List<E>.edited(id: EntityID<E>?, clock: TestClock, change: E.() -> E): List<E> =
        withFirst({ it.id == id }) { MutationStamper.stamp(this, change(), clock, Fixture.now) }

    private fun EntityMeta.deleted() = copy(isDeleted = true)

    private fun dated(external: String, subject: Int, on: String, room: String? = null, teacher: String? = null): SchoolLesson {
        val day = date(on)
        return SchoolLesson(external, "s$subject", day.weekday, start = time("08:00"), end = time("09:00"), validity = LocalDateRange(day, day), room = room, teacher = teacher)
    }

    private fun windowed(lessons: List<SchoolLesson>, subjects: List<SchoolSubject>, from: String, to: String) = SchoolSnapshot(
        "calendar", "feed-1", "Feed", subjects, SchoolTimetable(emptyList(), Weekday.workweek, lessons = lessons, range = range(from, to)),
    )

    /**
     * A feed of a window: Physics and Chemistry have lessons only in March, so January's answer does not list them. Back in the window, Physics keeps
     * the name the student gave it; Chemistry, which the school renamed meanwhile and nobody touched, takes the school's new name.
     */
    @Test fun aRenamedSubjectMissingFromTheLastAnswerKeepsTheUsersName() {
        val algebra = dated("a", 0, "2027-01-11")
        val physics = dated("p", 1, "2027-03-01")
        val chemistry = dated("c", 2, "2027-03-02")
        val clock = TestClock()
        val first = windowed(listOf(algebra, physics, chemistry), T.subjects.take(3), "2027-01-04", "2027-03-31")
        var db = T.apply(T.plan(null, first, T.empty, today = date("2027-01-04")), T.empty, clock)
        db = db.copy(subjects = db.subjects.edited(T.subject(db, first, "s1")?.id, clock) { copy(name = "Fyzika (moja)", shortName = "FYZ") })
        val second = windowed(listOf(algebra), listOf(T.subjects[0]), "2027-01-11", "2027-01-24")
        db = T.apply(T.plan(first, second, db, today = date("2027-01-11")), db, clock)
        expect(T.subject(db, second, "s1")?.isDeleted == false && T.subject(db, second, "s2")?.isDeleted == false)
        val renamed = SchoolSubject("s2", "Chemistry 2", "CH2")
        val third = windowed(listOf(physics, chemistry), listOf(T.subjects[1], renamed), "2027-02-22", "2027-03-07")
        val plan = T.plan(second.keepingUnread(first), third, db, today = date("2027-02-22"))
        plan.count(SchoolSyncKind.subjects) shouldBe SchoolSyncCount(changed = 1) // both remembered when they left: nothing guessed
        db = T.apply(plan, db, clock)
        T.subject(db, third, "s1")!!.let { it.name to it.shortName } shouldBe ("Fyzika (moja)" to "FYZ")
        T.subject(db, third, "s2")!!.let { it.name to it.shortName } shouldBe ("Chemistry 2" to "CH2")
    }

    /**
     * The fallback: a snapshot saved before 2027-01-02 has no remembered records (it loads with `departed == null`). A lesson back in the window after
     * that snapshot missed it keeps the room the student changed; the teacher the school changed (and nobody wrote since the sync made the lesson)
     * follows the school.
     */
    @Test fun anOldSnapshotWithoutRecordsFallsBackPerField() {
        val algebra = dated("a", 0, "2027-01-11")
        val physics = dated("p", 1, "2027-03-01", room = "R1", teacher = "T1")
        val clock = TestClock()
        val first = windowed(listOf(algebra, physics), T.subjects.take(2), "2027-01-04", "2027-03-31")
        var db = T.apply(T.plan(null, first, T.empty, today = date("2027-01-04")), T.empty, clock)
        db = db.copy(lessons = db.lessons.edited(T.lesson(db, first, "p")?.id, clock) { copy(room = "Lab 2") })
        val second = windowed(listOf(algebra), listOf(T.subjects[0]), "2027-01-11", "2027-01-24")
        db = T.apply(T.plan(first, second, db, today = date("2027-01-11")), db, clock)
        val third = windowed(listOf(dated("p", 1, "2027-03-01", room = "R1", teacher = "T9")), listOf(T.subjects[1]), "2027-02-22", "2027-03-07")
        // As the previous app version saved it: the bare answer, no remembered records.
        val data = TabulaJSON.encodeToString(second)
        expect("departed" !in data)
        val old = Fixture.decode(SchoolSnapshot, data)
        expect(old.departed == null && old == second)
        val plan = T.plan(old, third, db, today = date("2027-02-22"))
        plan.count(SchoolSyncKind.lessons) shouldBe SchoolSyncCount(changed = 1, kept = 1)
        db = T.apply(plan, db, clock)
        T.lesson(db, third, "p")!!.let { it.room to it.teacher } shouldBe ("Lab 2" to "T9")
    }

    /**
     * Device A brought a homework and a test; the student wrote their own notes on both. Device B, whose last answer knew neither, refreshes after the
     * school moved both dates: the notes stay the student's, the dates follow the school.
     */
    @Test fun aTaskAndAnExamMissingFromPreviousKeepTheStudentsNotes() {
        val range = range("2027-01-04", "2027-03-31")
        val bare = T.snapshot(T.base, T.subjects.take(4))
        fun answer(due: String, on: String) = bare.copy(
            tasks = SchoolPart(listOf(SchoolTask("t1", "s0", "Exercises", TaskKind.homework, date(due), "p. 12")), range),
            exams = SchoolPart(listOf(SchoolExam("e1", "s1", "Test 1", ExamKind.test, date(on), "chapter 1")), range),
        )
        val none = bare.copy(tasks = SchoolPart(emptyList(), range), exams = SchoolPart(emptyList(), range))
        val clock = TestClock()
        val today = date("2027-01-11")
        var db = T.apply(T.plan(null, none, T.empty, today = today), T.empty, clock)
        db = T.apply(T.plan(none, answer("2027-01-20", "2027-01-25"), db, today = today), db, clock)
        val task: EntityID<TaskItem> = SchoolSyncPlanner.id("task", "t1", "test", "school-a|class:1")
        val exam: EntityID<Exam> = SchoolSyncPlanner.id("exam", "e1", "test", "school-a|class:1")
        db = db.copy(
            tasks = db.tasks.edited(task, clock) { copy(notes = "mine: ask about 4b") }, exams = db.exams.edited(exam, clock) { copy(notes = "mine: revise 1.3") },
        )
        val plan = T.plan(none, answer("2027-01-21", "2027-01-26"), db, today = today)
        plan.count(SchoolSyncKind.tasks) shouldBe SchoolSyncCount(changed = 1, kept = 1)
        plan.count(SchoolSyncKind.exams) shouldBe SchoolSyncCount(changed = 1, kept = 1)
        db = T.apply(plan, db, clock)
        db.tasks.first { it.id == task }.let { it.notes to it.due } shouldBe ("mine: ask about 4b" to TaskDue.Date(date("2027-01-21")))
        db.exams.first { it.id == exam }.let { it.notes to it.date } shouldBe ("mine: revise 1.3" to date("2027-01-26"))
    }

    /**
     * A lesson that ended on Monday 25 January, extended by the school on Wednesday 27 January without a gap (its next turn, 1 February, is still to
     * come): the same lesson goes on, with its note; no new generation.
     */
    @Test fun aLessonExtendedWithoutAGapStaysOneLesson() {
        val clock = TestClock()
        val ended = T.lesson("c1", 0, Weekday.monday, 0).copy(validity = range("2027-01-04", "2027-01-25"))
        val first = T.snapshot(listOf(ended, T.lesson("c3", 2, Weekday.tuesday, 0)), T.subjects.take(3))
        var db = T.apply(T.plan(null, first, T.empty, today = date("2027-01-04")), T.empty, clock)
        db = db.copy(lessons = db.lessons.edited(T.lesson(db, first, "c1")?.id, clock) { copy(notes = "compass") })
        val longer = range("2027-01-04", "2027-03-29")
        val second = first.lessons { it.with(0) { copy(validity = longer) } }
        val plan = T.plan(first, second, db, today = date("2027-01-27"))
        plan.count(SchoolSyncKind.lessons) shouldBe SchoolSyncCount(changed = 1)
        db = T.apply(plan, db, clock)
        T.lesson(db, second, "c1")?.validity shouldBe LessonValidity.Range(longer)
        db.lessons.count { !it.isDeleted } shouldBe 2
        ScheduleResolver.of(db, T.timetableID(first), T.context)!!.day(date("2027-02-01")).entries.first().notes shouldBe "compass"
    }

    /**
     * A file without a window: three consultations of last week are in `previous` only. They are not read, so they do not make the answer "much
     * smaller" either, and the refresh changes nothing.
     */
    @Test fun pastLessonsInPreviousDoNotMakeAnAnswerSuspicious() {
        fun lesson(external: String, on: String?): SchoolLesson {
            val day = on?.let(::date)
            return SchoolLesson(external, "s0", day?.weekday ?: Weekday.monday, start = time("10:00"), end = time("11:00"), validity = day?.let { LocalDateRange(it, it) })
        }
        fun answer(vararg lessons: SchoolLesson) =
            SchoolSnapshot("calendar", "feed-1", "Feed", listOf(T.subjects[0]), SchoolTimetable(emptyList(), Weekday.workweek, lessons = lessons.asList()))
        val weekly = lesson("w", null)
        val first = answer(weekly, lesson("a", "2027-01-05"), lesson("b", "2027-01-06"), lesson("c", "2027-01-07"))
        val db = T.apply(T.plan(null, first, T.empty, today = date("2027-01-04")), T.empty, TestClock())
        expect(T.plan(first, answer(weekly), db, today = date("2027-01-11")).isEmpty)
        // Without `today` (and no window) nothing is past: three of four gone is suspicious.
        failsWith(SchoolSyncError.SuspiciousAnswer) { T.plan(first, answer(weekly), db) }
    }

    private val week = range("2027-01-11", "2027-01-17")

    private fun withChanges(items: List<SchoolChange>, range: LocalDateRange = week) = T.snapshot(T.base, T.subjects.take(4), SchoolPart(items, range))
    private fun withChanges(vararg items: SchoolChange) = withChanges(items.asList())
    private fun cancel(external: String, on: String, lesson: String) = SchoolChange(external, date(on), SchoolChange.Kind.cancel, lesson)
    private fun overrideID(external: String): EntityID<ScheduleOverride> = SchoolSyncPlanner.id("change", external, "test", "school-a|class:1")
    private fun TabulaDatabase.change(external: String) = overrides.firstOrNull { it.id == overrideID(external) }
    private val c1: EntityID<Lesson> = SchoolSyncPlanner.id("lesson", "c1", "test", "school-a|class:1")

    private fun apply(previous: SchoolSnapshot?, current: SchoolSnapshot, db: TabulaDatabase, today: String, clock: TestClock): TabulaDatabase =
        T.apply(T.plan(previous, current, db, today = date(today)), db, clock)

    /**
     * Monday's cancellation came on Friday 8 January and the user removed it on Tuesday. On this device (its last answer has it) and on device B (its
     * last answer knew no changes) a refresh on Wednesday leaves it removed: a past change already in the database is never brought back. Wednesday's
     * (today) is written.
     */
    @Test fun aPastCancellationTheUserRemovedDoesNotComeBackOnAnotherDevice() {
        val clock = TestClock()
        val none = withChanges()
        var db = apply(null, none, T.empty, "2027-01-04", clock)
        val answer = withChanges(cancel("x1", "2027-01-11", "c1"))
        db = apply(none, answer, db, "2027-01-08", clock)
        db = db.copy(overrides = db.overrides.edited(overrideID("x1"), clock) { copy(meta = meta.deleted()) })
        val later = withChanges(cancel("x1", "2027-01-11", "c1"), cancel("x4", "2027-01-13", "c4"))
        for (previous in listOf(answer, none)) {
            val plan = T.plan(previous, later, db, today = date("2027-01-13"))
            plan.overrides.map { it.id } shouldBe listOf(overrideID("x4"))
            plan.count(SchoolSyncKind.changes) shouldBe SchoolSyncCount(added = 1)
            T.apply(plan, db, clock).change("x1")?.isDeleted shouldBe true
        }
    }

    /**
     * A refresh on Wednesday: a past change is never removed or rewritten (Monday's, no longer listed, stays; Tuesday's room change keeps its first
     * room), but one never seen is added late (Monday's cancellation of c2), and today's is read.
     */
    @Test fun pastChangesAreNeverRemovedOrRewrittenButLateOnesAreAdded() {
        val clock = TestClock()
        fun room(room: String) = SchoolChange("x2", date("2027-01-12"), SchoolChange.Kind.modify, "c3", room = room)
        val first = withChanges(cancel("x1", "2027-01-11", "c1"), room("R5"))
        var db = apply(null, first, T.empty, "2027-01-04", clock)
        val second = withChanges(room("R9"), cancel("x3", "2027-01-11", "c2"), cancel("x4", "2027-01-13", "c4"))
        val plan = T.plan(first, second, db, today = date("2027-01-13"))
        expect(plan.deletedOverrides.isEmpty())
        plan.overrides.mapTo(HashSet()) { it.id } shouldBe setOf(overrideID("x3"), overrideID("x4"))
        plan.count(SchoolSyncKind.changes) shouldBe SchoolSyncCount(added = 2)
        db = T.apply(plan, db, clock)
        db.change("x1")?.isDeleted shouldBe false
        (db.change("x2")!!.change as OverrideChange.ModifyLesson).patch.room shouldBe "R5"
    }

    /**
     * An own change and a school change on the same past lesson: a refresh removes neither (the past is frozen); the resolver replays both. On a future
     * day the own one wins (the school's is removed), and once the user removes the own one the school's comes back, also when the refresh runs only
     * after that day.
     */
    @Test fun ownAndSchoolChangesOnAPastDayAndTheFreedReturn() {
        val clock = TestClock()
        val answer = withChanges(cancel("x1", "2027-01-11", "c1"))
        val mine: EntityID<ScheduleOverride> = T.newID()
        fun own(db: TabulaDatabase): TabulaDatabase {
            val made = ScheduleOverride(mine, EntityMeta.created(at = HLCTimestamp.zero), school, date("2027-01-11"), OverrideChange.ModifyLesson(c1, LessonPatch(room = "Gym")))
            return db.copy(overrides = db.overrides + MutationStamper.stamp(null, made, clock, Fixture.now))
        }
        var db = apply(null, answer, T.empty, "2027-01-04", clock)
        // After the day: the user adds an own change on Monday's lesson; Wednesday's refresh keeps both.
        expect(T.plan(answer, answer, own(db), today = date("2027-01-13")).isEmpty)
        // Before the day: the own change wins on Friday's refresh, the user removes it on Saturday, the next refresh is Wednesday.
        db = apply(answer, answer, own(db), "2027-01-08", clock)
        db.change("x1")?.isDeleted shouldBe true
        db = db.copy(overrides = db.overrides.edited(mine, clock) { copy(meta = meta.deleted()) })
        db = apply(answer, answer, db, "2027-01-13", clock)
        db.change("x1")?.isDeleted shouldBe false
    }

    /**
     * The school moves Tuesday's cancellation (past) to next Tuesday under the same ID: the past day keeps its own, the new date is a new change; when
     * the school drops it later, only the new one goes.
     */
    @Test fun aChangeMovedFromAPastDayIsANewOne() {
        val clock = TestClock()
        val week = range("2027-01-11", "2027-01-24")
        val first = withChanges(listOf(cancel("x5", "2027-01-12", "c3")), week)
        var db = apply(null, first, T.empty, "2027-01-04", clock)
        val moved = withChanges(listOf(cancel("x5", "2027-01-19", "c3")), week)
        val plan = T.plan(first, moved, db, today = date("2027-01-13"))
        val again = overrideID("x5|again")
        plan.overrides.map { it.id } shouldBe listOf(again)
        expect(plan.deletedOverrides.isEmpty())
        plan.count(SchoolSyncKind.changes) shouldBe SchoolSyncCount(added = 1)
        db = T.apply(plan, db, clock)
        db.change("x5")?.date shouldBe date("2027-01-12")
        db.change("x5|again")?.date shouldBe date("2027-01-19")
        expect(T.plan(moved, moved, db, today = date("2027-01-14")).isEmpty)
        val dropped = T.plan(moved, withChanges(emptyList(), week), db, confirmed = true, today = date("2027-01-14"))
        dropped.deletedOverrides shouldBe listOf(again)
    }

    /**
     * The reverse: on Wednesday the school moves next Tuesday's cancellation to yesterday under the same ID. It is not lost: the one change moves to
     * the past day (a late one there), and the coming Tuesday is held again.
     */
    @Test fun aChangeMovedIntoThePastMovesThere() {
        val clock = TestClock()
        fun answer(on: String) = withChanges(listOf(cancel("x6", on, "c3")), range("2027-01-11", "2027-01-24"))
        val first = answer("2027-01-19")
        var db = apply(null, first, T.empty, "2027-01-04", clock)
        val plan = T.plan(first, answer("2027-01-12"), db, today = date("2027-01-13"))
        plan.overrides.map { it.id } shouldBe listOf(overrideID("x6"))
        expect(plan.deletedOverrides.isEmpty())
        db = T.apply(plan, db, clock)
        db.overrides.filter { !it.isDeleted }.map { it.date } shouldBe listOf(date("2027-01-12"))
    }

    // Remembered records (items that left the answer)

    /**
     * RISKS #189's old case: the school changed a room, a teacher, a grade and a due date in ordinary refreshes, then the items left the answer and
     * came back changed again. Merged against the remembered version, each field the school changed follows it; what the student did meanwhile (a note,
     * a room, a weight, task notes) stays. Nothing is guessed.
     */
    @Test fun aReturningItemFollowsTheSchoolWhereTheSchoolChangedIt() {
        val range = range("2027-01-04", "2027-03-31")
        fun answer(lessons: List<SchoolLesson>, subjects: List<Int>, window: Pair<String, String>, grade: Int?, due: String?) =
            windowed(lessons, subjects.map { T.subjects[it] }, window.first, window.second).copy(
                grades = SchoolPart(listOfNotNull(grade?.let { SchoolGrade("g1", "s0", "Quiz", it, date = date("2027-01-05")) }), range),
                tasks = SchoolPart(listOfNotNull(due?.let { SchoolTask("t1", "s0", "Exercises", TaskKind.homework, date(it), "p. 12") }), range),
            )
        val a = dated("a", 0, "2027-01-11")
        fun p(room: String, teacher: String) = dated("p", 1, "2027-03-01", room, teacher)
        fun q(room: String, teacher: String) = dated("q", 1, "2027-03-02", room, teacher)
        val clock = TestClock()
        var db = T.empty
        var stored: SchoolSnapshot? = null
        fun refresh(current: SchoolSnapshot, today: String): SchoolSyncPlan {
            val plan = T.plan(stored, current, db, today = date(today))
            db = T.apply(plan, db, clock)
            stored = current.keepingUnread(stored)
            return plan
        }
        val whole = "2027-01-04" to "2027-03-31"
        refresh(answer(listOf(a, p("R1", "T1"), q("R1", "T1")), listOf(0, 1), whole, 200, "2027-01-20"), "2027-01-04")
        refresh(answer(listOf(a, p("R2", "T1"), q("R1", "T2")), listOf(0, 1), whole, 300, "2027-01-21"), "2027-01-05")
        val grade: EntityID<Grade> = SchoolSyncPlanner.id("grade", "g1", "calendar", "feed-1")
        val task: EntityID<TaskItem> = SchoolSyncPlanner.id("task", "t1", "calendar", "feed-1")
        db = db.copy(
            lessons = db.lessons.edited(T.lesson(db, stored!!, "p")?.id, clock) { copy(notes = "bring laptop") }
                .edited(T.lesson(db, stored!!, "q")?.id, clock) { copy(room = "Lab 2") },
            grades = db.grades.edited(grade, clock) { copy(weightHundredths = 50) },
            tasks = db.tasks.edited(task, clock) { copy(notes = "mine") },
        )
        // Two weeks: the window holds neither lesson, the school lists neither the quiz nor the homework (touched: they stay).
        refresh(answer(listOf(a), listOf(0), "2027-01-11" to "2027-01-24", null, null), "2027-01-11")
        stored.departedLessons?.sorted() shouldBe listOf("p", "q")
        stored?.departed?.grades?.map { it.valueHundredths } shouldBe listOf(300)
        stored?.departed?.tasks?.map { it.due } shouldBe listOf(date("2027-01-21"))
        val plan = refresh(answer(listOf(p("R3", "T9"), q("R1", "T8")), listOf(1, 0), "2027-02-22" to "2027-03-07", 400, "2027-01-22"), "2027-02-22")
        plan.count(SchoolSyncKind.lessons) shouldBe SchoolSyncCount(changed = 2)
        plan.count(SchoolSyncKind.grades) shouldBe SchoolSyncCount(changed = 1)
        plan.count(SchoolSyncKind.tasks) shouldBe SchoolSyncCount(changed = 1)
        T.lesson(db, stored!!, "p")!!.let { listOf(it.room, it.teacher, it.notes) } shouldBe listOf("R3", "T9", "bring laptop")
        T.lesson(db, stored!!, "q")!!.let { listOf(it.room, it.teacher) } shouldBe listOf("Lab 2", "T8")
        db.grades.first { it.id == grade }.let { it.valueHundredths to it.weightHundredths } shouldBe (400 to 50)
        db.tasks.first { it.id == task }.let { it.due to it.notes } shouldBe (TaskDue.Date(date("2027-01-22")) to "mine")
        // Back in the answer: no longer remembered.
        stored.departedLessons shouldBe listOf("a") // p and q are back; a left now
    }

    /**
     * A weekly lesson of March the student ended on 15 March: it leaves the window and comes back with the school's dates unchanged, so the student's
     * end stays (with a record the dates do not follow blindly).
     */
    @Test fun aLessonTheStudentShortenedKeepsItsEndWhenItReturns() {
        val p = SchoolLesson("p", "s1", Weekday.monday, start = time("10:00"), end = time("11:00"), validity = range("2027-03-01", "2027-03-29"))
        val a = dated("a", 0, "2027-01-11")
        val clock = TestClock()
        val first = windowed(listOf(a, p), T.subjects.take(2), "2027-01-04", "2027-04-30")
        var db = T.apply(T.plan(null, first, T.empty, today = date("2027-01-04")), T.empty, clock)
        val shortened = LessonValidity.Range(range("2027-03-01", "2027-03-15"))
        db = db.copy(lessons = db.lessons.edited(T.lesson(db, first, "p")?.id, clock) { copy(validity = shortened) })
        val second = windowed(listOf(a), listOf(T.subjects[0]), "2027-01-11", "2027-01-24")
        db = T.apply(T.plan(first, second, db, today = date("2027-01-11")), db, clock)
        val third = windowed(listOf(p), listOf(T.subjects[1]), "2027-02-22", "2027-04-04")
        db = T.apply(T.plan(second.keepingUnread(first), third, db, today = date("2027-02-22")), db, clock)
        T.lesson(db, third, "p")?.validity shouldBe shortened
    }

    /**
     * Moved away from a past day twice: one generation per move (`x5`, `x5|again`, `x5|again|again`), each past day keeps its own, and the same answer
     * again changes nothing.
     */
    @Test fun aChangeMovedTwiceMakesOneGenerationPerMove() {
        val clock = TestClock()
        fun answer(on: String) = withChanges(listOf(cancel("x5", on, "c3")), range("2027-01-11", "2027-02-07"))
        var db = apply(null, answer("2027-01-12"), T.empty, "2027-01-04", clock)
        db = apply(answer("2027-01-12"), answer("2027-01-19"), db, "2027-01-13", clock)
        db = apply(answer("2027-01-19"), answer("2027-01-26"), db, "2027-01-20", clock)
        listOf("x5", "x5|again", "x5|again|again").map { db.change(it)?.date } shouldBe listOf("2027-01-12", "2027-01-19", "2027-01-26").map(::date)
        db.overrides.size shouldBe 3
        expect(db.overrides.none { it.isDeleted })
        expect(T.plan(answer("2027-01-26"), answer("2027-01-26"), db, today = date("2027-01-21")).isEmpty)
    }

    /**
     * The user's own change on Monday's lesson came first, so the school's cancellation of that day was never stored (blocked). The user removes the
     * own change on Sunday; the next refresh is on Wednesday: the school's cancellation is added late.
     */
    @Test fun aLateChangeBlockedOnceIsAddedOnceTheOwnChangeIsGone() {
        val clock = TestClock()
        val none = withChanges()
        val answer = withChanges(cancel("x1", "2027-01-11", "c1"))
        var db = apply(null, none, T.empty, "2027-01-04", clock)
        val mine = ScheduleOverride(EntityID(UUID.randomUUID()), EntityMeta.created(at = HLCTimestamp.zero), school, date("2027-01-11"), OverrideChange.CancelLesson(c1))
        db = db.copy(overrides = db.overrides + MutationStamper.stamp(null, mine, clock, Fixture.now))
        db = apply(none, answer, db, "2027-01-08", clock)
        db.change("x1") shouldBe null
        db = db.copy(overrides = db.overrides.edited(mine.id, clock) { copy(meta = meta.deleted()) })
        db = apply(answer, answer, db, "2027-01-13", clock)
        db.change("x1")?.isDeleted shouldBe false
    }

    /**
     * Lesson c1 ran 4–25 January and comes back from 15 February (a new generation, `c1|again`). A late cancellation of 18 January belongs to the
     * January lesson (the one that ran that day); one of 22 February to the new one.
     */
    @Test fun aLateChangeGoesToTheLessonGenerationOfItsDay() {
        val clock = TestClock()
        fun lesson(from: String, to: String) = T.lesson("c1", 0, Weekday.monday, 0).copy(validity = range(from, to))
        val all = range("2027-01-04", "2027-03-31")
        val first = T.snapshot(listOf(lesson("2027-01-04", "2027-01-25")), listOf(T.subjects[0]), SchoolPart(emptyList(), all))
        var db = apply(null, first, T.empty, "2027-01-04", clock)
        val second = T.snapshot(
            listOf(lesson("2027-02-15", "2027-03-29")), listOf(T.subjects[0]),
            SchoolPart(listOf(cancel("x7", "2027-01-18", "c1"), cancel("x8", "2027-02-22", "c1")), all),
        )
        db = T.apply(T.plan(first, second, db, confirmed = true, today = date("2027-02-10")), db, clock)
        val again: EntityID<Lesson> = SchoolSyncPlanner.id("lesson", "c1|again", "test", "school-a|class:1")
        expect(db.lessons.any { it.id == again })
        db.change("x7")?.change shouldBe OverrideChange.CancelLesson(c1)
        db.change("x8")?.change shouldBe OverrideChange.CancelLesson(again)
    }

    /**
     * The bounds of the remembered records, and that they are only a baseline: a remembered item the answer does not have is neither applied nor counted
     * nor brought back, and it makes no answer "much smaller".
     */
    @Test fun rememberedRecordsAreBoundedAndNeverApplied() {
        fun lesson(n: Int, end: String? = null) =
            SchoolLesson("L$n", "s0", Weekday.monday, start = time("08:00"), end = time("09:00"), validity = end?.let { range(it, it) })
        fun answer(lessons: List<SchoolLesson>) =
            SchoolSnapshot("calendar", "feed-1", "Feed", listOf(T.subjects[0]), SchoolTimetable(emptyList(), Weekday.workweek, lessons = lessons))
        // At most 2000 per part; the earliest departures go first.
        val many = answer(List(2005) { lesson(it) }).keepingUnread(null)
        val left = answer(listOf(lesson(9000))).keepingUnread(many)
        left.departedLessons?.size shouldBe SchoolDeparted.maxPerPart
        left.departedLessons?.first() shouldBe "L5"
        // One back in the answer is no longer remembered.
        expect("L10" !in answer(listOf(lesson(9000), lesson(10))).keepingUnread(left).departedLessons!!)
        // A record whose own date lies more than 400 days before the lower median of the dates the part knows goes.
        val last = answer(listOf(lesson(3, "2027-01-11")))
        val dated = answer(listOf(lesson(1, "2024-06-01"), lesson(2, "2026-12-01"), lesson(3, "2027-01-11"))).keepingUnread(null)
        last.keepingUnread(dated).departedLessons shouldBe listOf("L2")
        // Nothing left: no records, the snapshot stays as before.
        last.keepingUnread(last).departed shouldBe null
        // Only a baseline: L1 and L2 are remembered, L2's lesson was deleted by the user; the same answer changes nothing.
        val clock = TestClock()
        val full = answer(listOf(lesson(1, "2027-03-01"), lesson(2, "2027-03-08"), lesson(3, "2027-03-15")))
        var db = T.apply(T.plan(null, full, T.empty, today = date("2027-01-04")), T.empty, clock)
        db = db.copy(lessons = db.lessons.edited(T.lesson(db, full, "L2")?.id, clock) { copy(meta = meta.deleted()) })
        val current = answer(listOf(lesson(3, "2027-03-15")))
        val stored = current.copy(departed = SchoolDeparted(lessons = listOf(lesson(1, "2027-03-01"), lesson(2, "2027-03-08"))))
        Fixture.roundTrip(SchoolSnapshot, stored) shouldBe stored
        expect(T.plan(stored, current, db, today = date("2027-01-11")).isEmpty)
    }

    /**
     * Into the student's own timetable (MAIS, AIS): a subject the sync made for an unmatched school subject, missing from the last answer's subjects,
     * returns renamed at the school. With the remembered version, and without any record while nobody wrote its name, it takes the school's new name; a
     * name the student gave it stays. The student's own subjects are never written (the matching rules).
     */
    @Test fun aSubjectTheSyncMadeInTheOwnTimetableFollowsTheRulesOfReturningItems() {
        val o = OwnTimetableSyncTests()
        val (db, _) = o.sync(null, o.first, o.database)
        val made: EntityID<Subject> = o.id("subject", "code:KX/NEW")
        fun name(db: TabulaDatabase, id: EntityID<Subject>) = db.subjects.firstOrNull { it.id == id }?.name
        name(db, made) shouldBe "Nový predmet"
        val (new, others) = o.first.subjects.partition { it.externalID == "code:KX/NEW" }
        val renamed = o.first.copy(subjects = o.first.subjects.map { if (it in new) it.copy(name = "Nový predmet 2") else it })
        val missing = o.first.copy(subjects = others)
        val remembered = missing.copy(departed = SchoolDeparted(subjects = new))
        for (previous in listOf(remembered, missing)) {
            val (after, plan) = o.sync(previous, renamed, db)
            name(after, made) shouldBe "Nový predmet 2"
            plan.count(SchoolSyncKind.subjects)?.kept shouldBe 0
            name(after, o.algebra.id) shouldBe "Algebra 1"
        }
        val edited = db.copy(subjects = db.subjects.edited(made, TestClock()) { copy(name = "Môj nový") })
        val (after, plan) = o.sync(missing, renamed, edited)
        name(after, made) shouldBe "Môj nový"
        plan.count(SchoolSyncKind.subjects)?.kept shouldBe 1
    }

    /**
     * One hostile date cannot steer the age limit: an item dated 2100 does not make the other records go, an item dated 1970 does not keep itself (the
     * reference is the lower median of the part's dates, not the newest).
     */
    @Test fun theAgeLimitIgnoresOneFarFutureOrFarPastDate() {
        fun answer(vararg grades: Pair<String, String>) =
            SchoolSnapshot("test", "s", "N", listOf(T.subjects[0]), grades = SchoolPart(grades.map { (id, on) -> SchoolGrade(id, "s0", "B", 200, date = date(on)) }))
        val before = answer("old" to "1970-01-01", "autumn" to "2026-10-05", "now" to "2027-01-11")
        val current = answer("now" to "2027-01-11", "hostile" to "2100-01-01")
        val after = current.keepingUnread(before)
        after.departed?.grades?.map { it.externalID } shouldBe listOf("autumn")
        // Saved again with the same answer: the record stays (it does not go at every save).
        current.keepingUnread(after).departed?.grades?.map { it.externalID } shouldBe listOf("autumn")
    }

    /** A part that was not read (null) keeps all its items, and none of them counts as left. */
    @Test fun aPartNotReadMovesNothingIntoTheRecords() {
        val bare = T.snapshot(T.base, T.subjects.take(4))
        val first = bare.copy(
            grades = SchoolPart(listOf(SchoolGrade("g1", "s0", "B", 200, date = date("2027-01-05")))),
            tasks = SchoolPart(listOf(SchoolTask("t1", "s1", "Read", TaskKind.homework, date("2027-01-20")))),
        )
        val stored = bare.copy(timetable = null).keepingUnread(first) // the timetable was not read either
        expect(stored.grades == first.grades && stored.tasks == first.tasks && stored.timetable == first.timetable)
        stored.departed shouldBe null
    }

    /**
     * On Monday 4 January a feed's window starts a week later (11–24 January): the planner cuts a lesson of 4 January – 29 March that left it to end on
     * 10 January. When the lesson comes back with the school's dates unchanged, that cut was the sync's, not the student's: the lesson runs to 29 March
     * again.
     */
    @Test fun aLessonTheSyncCutAtAWindowStartGetsItsDatesBack() {
        val term = range("2027-01-04", "2027-03-29")
        val p = SchoolLesson("p", "s1", Weekday.monday, start = time("10:00"), end = time("11:00"), validity = term)
        val a = dated("a", 0, "2027-01-12")
        val clock = TestClock()
        val today = date("2027-01-04")
        val first = windowed(listOf(a, p), T.subjects.take(2), "2027-01-04", "2027-03-31")
        var db = T.apply(T.plan(null, first, T.empty, today = today), T.empty, clock)
        var stored = first.keepingUnread(null)
        val second = windowed(listOf(a), T.subjects.take(2), "2027-01-11", "2027-01-24")
        db = T.apply(T.plan(stored, second, db, confirmed = true, today = today), db, clock)
        T.lesson(db, first, "p")?.validity shouldBe LessonValidity.Range(range("2027-01-04", "2027-01-10"))
        stored = second.keepingUnread(stored)
        db = T.apply(T.plan(stored, first, db, today = today), db, clock)
        T.lesson(db, first, "p")?.validity shouldBe LessonValidity.Range(term)
    }

    private val fortnight = range("2027-01-11", "2027-01-24")
    private val threeWeeks = range("2027-01-11", "2027-01-31")
    private fun cancelling(on: String, lesson: String, range: LocalDateRange) = withChanges(listOf(cancel("x1", on, lesson)), range)
    private fun TabulaDatabase.state(external: String) = change(external)?.let { it.date to it.isDeleted }

    /**
     * Cancellation x1 of Monday 11 January, seen on the 4th; on Wednesday 13th the school has it on Monday 18th (11th keeps its own, 18th gets
     * `x1|again`); on Thursday 14th it is back on the 11th. The past day is never touched, and the 18th's goes because the school no longer lists it
     * there.
     */
    @Test fun aChangeMovedOffAPastDayAndBackKeepsThePastDayAndRemovesTheComingOne() {
        val clock = TestClock()
        val on11 = cancelling("2027-01-11", "c1", fortnight)
        val on18 = cancelling("2027-01-18", "c1", fortnight)
        var db = apply(null, on11, T.empty, "2027-01-04", clock)
        db = apply(on11, on18, db, "2027-01-13", clock)
        val plan = T.plan(on18, on11, db, today = date("2027-01-14"))
        plan.deletedOverrides shouldBe listOf(overrideID("x1|again"))
        expect(plan.overrides.isEmpty())
        db = T.apply(plan, db, clock)
        db.state("x1") shouldBe (date("2027-01-11") to false)
        db.change("x1|again")?.isDeleted shouldBe true
    }

    /**
     * This phone's last answer never had x1; another device stored it on Monday 18th. The school now lists it on Monday 11th (past), where the student
     * has an own change: the 18th's goes (the school no longer lists it there), the student's own change stays, and the school's late change is not
     * added while the own one sits there.
     */
    @Test fun aChangeMovedOntoAnOwnChangeOfAPastDayRemovesTheComingOneWithoutALastAnswer() {
        val clock = TestClock()
        val none = withChanges(emptyList(), fortnight)
        var db = apply(null, none, T.empty, "2027-01-04", clock)
        db = apply(none, cancelling("2027-01-18", "c1", fortnight), db, "2027-01-08", clock) // device A
        val mine = ScheduleOverride(T.newID(), EntityMeta.created(at = HLCTimestamp.zero), school, date("2027-01-11"), OverrideChange.ModifyLesson(c1, LessonPatch(room = "Gym")))
        db = db.copy(overrides = db.overrides + MutationStamper.stamp(null, mine, clock, Fixture.now))
        val plan = T.plan(none, cancelling("2027-01-11", "c1", fortnight), db, today = date("2027-01-14"))
        plan.deletedOverrides shouldBe listOf(overrideID("x1"))
        expect(plan.overrides.isEmpty())
        db = T.apply(plan, db, clock)
        db.overrides.filter { !it.isDeleted }.map { it.id } shouldBe listOf(mine.id)
    }

    /**
     * The school reuses x1 for another lesson: on a past day the stored change stays as it was (frozen); on a coming day the same change follows the
     * school onto the other lesson.
     */
    @Test fun anExternalIDReusedForAnotherLessonRewritesOnlyAComingDay() {
        val clock = TestClock()
        val c3: EntityID<Lesson> = SchoolSyncPlanner.id("lesson", "c3", "test", "school-a|class:1")
        fun answer(lesson: String) = withChanges(listOf(cancel("x1", "2027-01-11", lesson), cancel("x2", "2027-01-18", lesson)), fortnight)
        var db = apply(null, answer("c1"), T.empty, "2027-01-04", clock)
        db = apply(answer("c1"), answer("c3"), db, "2027-01-13", clock)
        db.change("x1")?.change shouldBe OverrideChange.CancelLesson(c1)
        db.change("x2")?.change shouldBe OverrideChange.CancelLesson(c3)
    }

    /**
     * Tuesday 12 January's cancellation (past on the 13th) moves to Tuesday 19th, back to the 12th, and to the 19th again: the 19th gets it each time
     * (the sync removed `x1|again` when it moved back; that is no deletion by the user).
     */
    @Test fun aChangeMovedBackAndForthAThirdTimeArrives() {
        val clock = TestClock()
        val on12 = cancelling("2027-01-12", "c3", threeWeeks)
        val on19 = cancelling("2027-01-19", "c3", threeWeeks)
        var db = apply(null, on12, T.empty, "2027-01-04", clock)
        db = apply(on12, on19, db, "2027-01-13", clock)
        db = apply(on19, on12, db, "2027-01-13", clock)
        db.change("x1|again")?.isDeleted shouldBe true
        db = apply(on12, on19, db, "2027-01-13", clock)
        db.state("x1|again") shouldBe (date("2027-01-19") to false)
        db.state("x1") shouldBe (date("2027-01-12") to false)
    }

    /** The user deletes the 19th's cancellation by hand while the school keeps listing it: it stays deleted. */
    @Test fun aMovedChangeTheUserDeletedStaysDeletedWhileTheSchoolListsIt() {
        val clock = TestClock()
        val on12 = cancelling("2027-01-12", "c3", threeWeeks)
        val on19 = cancelling("2027-01-19", "c3", threeWeeks)
        var db = apply(null, on12, T.empty, "2027-01-04", clock)
        db = apply(on12, on19, db, "2027-01-13", clock)
        db = db.copy(overrides = db.overrides.edited(overrideID("x1|again"), clock) { copy(meta = meta.deleted()) })
        db = apply(on19, on19, db, "2027-01-14", clock)
        db.change("x1|again")?.isDeleted shouldBe true
    }

    /** The school removes the 19th's cancellation and lists it again later: it comes back (the sync removed it, not the user). */
    @Test fun aMovedChangeTheSchoolRemovedComesBackWhenListedAgain() {
        val clock = TestClock()
        val on12 = cancelling("2027-01-12", "c3", threeWeeks)
        val on19 = cancelling("2027-01-19", "c3", threeWeeks)
        val none = withChanges(emptyList(), threeWeeks)
        var db = apply(null, on12, T.empty, "2027-01-04", clock)
        db = apply(on12, on19, db, "2027-01-13", clock)
        db = T.apply(T.plan(on19, none, db, confirmed = true, today = date("2027-01-13")), db, clock)
        db.change("x1|again")?.isDeleted shouldBe true
        db = apply(none, on19, db, "2027-01-14", clock)
        db.change("x1|again")?.isDeleted shouldBe false
    }

    /**
     * Android's own (Swift: `try?`): a stored task that cannot be read back, here a due date without its date, does not stop the plan. Nothing is taken
     * from the school for it, and the rest of the answer is planned.
     */
    @Test fun aStoredItemThatCannotBeReadBackDoesNotStopThePlan() {
        val clock = TestClock()
        val bare = withChanges()
        fun answer(vararg titles: Pair<String, String>) =
            bare.copy(tasks = SchoolPart(titles.map { (id, title) -> SchoolTask(id, "s0", title, TaskKind.homework, date("2027-01-20")) }))
        var db = apply(null, answer("t1" to "Essay"), T.empty, "2027-01-04", clock)
        val broken = TaskDue.Unknown(TabulaJSON.parse("""{"kind":"date"}""".toByteArray()))
        db = db.copy(tasks = db.tasks.with(0) { copy(due = broken, meta = meta.copy(fieldClocks = mapOf("due" to clock.tick(Fixture.now)))) })
        val plan = T.plan(answer(), answer("t1" to "Essay 2", "t2" to "Poster"), db, today = date("2027-01-05"))
        plan.tasks.map { it.title } shouldBe listOf("Poster")
        plan.count(SchoolSyncKind.tasks) shouldBe SchoolSyncCount(added = 1)
    }
}

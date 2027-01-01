package sk.simondev.tabula.core.schoolsync

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.sync.MutationStamper

/**
 * A refresh that reads only some parts (null = not read, or a narrower `range`): the next `previous` keeps what was not read
 * (`SchoolSnapshot.keepingUnread`), so a user's deletion stays and a school's withdrawal is carried out at the next full read.
 */
class SchoolSyncPartialTests {
    private val week = LocalDateRange(T.monday, T.monday.adding(days = 6))
    private val scope = "school-a|class:1"

    /** Grade "gN" is dated monday + N. */
    private fun grade(id: String) = SchoolGrade(id, "s0", id, 100, date = T.monday.adding(days = id.drop(1).toInt()))

    private fun full(lessons: List<SchoolLesson> = T.base, grades: List<String> = listOf("g0", "g1", "g2")) =
        T.snapshot(lessons).copy(grades = SchoolPart(grades.map(::grade), week))

    private fun <E : SyncEntity> List<E>.isLive(kind: String, external: String) =
        any { it.id == SchoolSyncPlanner.id<E>(kind, external, "test", scope) && !it.isDeleted }

    /** One phone: [previous] is kept as a connector stores it. */
    private inner class Phone {
        val clock = TestClock()
        var db = T.empty
        var previous: SchoolSnapshot? = null

        fun sync(current: SchoolSnapshot) {
            db = T.apply(T.plan(previous, current, db, confirmed = true), db, clock)
            previous = current.keepingUnread(previous)
        }

        fun deleteGrade(id: EntityID<Grade>) { db = db.copy(grades = db.grades.withFirst({ it.id == id }) { MutationStamper.delete(this, clock, Fixture.now) }) }
        fun deleteLesson(id: EntityID<Lesson>) { db = db.copy(lessons = db.lessons.withFirst({ it.id == id }) { MutationStamper.delete(this, clock, Fixture.now) }) }
        fun isLiveGrade(external: String) = db.grades.isLive("grade", external)
        fun isLiveLesson(external: String) = db.lessons.isLive("lesson", external)
    }

    // full → lessons only → full: the grade the user deleted stays deleted, the one the school withdrew goes; and the other way round for
    // lessons (grades only in between).
    @Test fun fullPartialFull() {
        val phone = Phone()
        phone.sync(full())
        phone.deleteGrade(SchoolSyncPlanner.id("grade", "g0", "test", scope))
        phone.deleteLesson(SchoolSyncPlanner.id("lesson", "c3", "test", scope))
        phone.sync(full().copy(grades = null))
        phone.previous!!.grades!!.items.map { it.externalID } shouldBe listOf("g0", "g1", "g2")
        phone.sync(full().copy(timetable = null))
        phone.previous!!.timetable!!.lessons.map { it.externalID } shouldBe T.base.map { it.externalID }
        // The school withdraws g1 and c2; g0 and c3 are still in its answer.
        phone.sync(full(T.base.filter { it.externalID != "c2" }, listOf("g0", "g2")))
        listOf("g0", "g1", "g2").map(phone::isLiveGrade) shouldBe listOf(false, false, true)
        listOf("c3", "c2", "c1").map(phone::isLiveLesson) shouldBe listOf(false, false, true)
    }

    // A narrower range read keeps the items of the days it did not read: g2 (not read on Monday–Tuesday) goes at the next full read when the
    // school withdrew it.
    @Test fun itemsOutsideANarrowerRangeStayKnown() {
        val phone = Phone()
        phone.sync(full())
        phone.sync(full().copy(grades = SchoolPart(listOf(grade("g0"), grade("g1")), LocalDateRange(T.monday, T.monday.adding(days = 1)))))
        phone.isLiveGrade("g2") shouldBe true
        phone.previous!!.grades!!.items.map { it.externalID }.sorted() shouldBe listOf("g0", "g1", "g2")
        phone.sync(full(grades = listOf("g0", "g1")))
        phone.isLiveGrade("g2") shouldBe false
    }

    // Subjects of the parts taken from `previous` come along; another source or scope takes nothing.
    @Test fun subjectsComeAlongAndOtherFeedsAreIgnored() {
        val previous = full().copy(subjects = listOf(SchoolSubject("s0", "Maths"), SchoolSubject("s1", "Physics"), SchoolSubject("s9", "Unused")))
        val partial = SchoolSnapshot("test", scope, "1.A", grades = SchoolPart(listOf(grade("g1")), week))
        val kept = partial.keepingUnread(previous)
        kept.timetable shouldBe previous.timetable
        kept.grades shouldBe partial.grades
        kept.subjects.map { it.externalID }.toSet() shouldBe setOf("s0", "s1")
        partial.keepingUnread(previous.copy(scope = "school-b|class:1")) shouldBe partial
        partial.keepingUnread(null) shouldBe partial
    }

    // A refresh without a timetable part (exams only, grades only) touches neither the timetable nor its bells: a free-form timetable keeps its
    // 90-minute default, a bell-schedule one stays one.
    @Test fun aRefreshWithoutATimetableLeavesTheTimetableAlone() {
        val free = T.snapshot(listOf(SchoolLesson("f", "s0", Weekday.monday, start = time("08:00"), end = time("09:30"))), periods = emptyList())
        for (first in listOf(free, full())) {
            val phone = Phone()
            phone.sync(first)
            val partial = first.copy(timetable = null, exams = SchoolPart(listOf(SchoolExam("e", "s0", "Test", ExamKind.test, T.monday))))
            val plan = T.plan(phone.previous, partial, phone.db, confirmed = true)
            expect(plan.timetables.isEmpty() && plan.bellSchedules.isEmpty() && plan.lessons.isEmpty() && plan.deletedLessons.isEmpty())
            plan.exams.size shouldBe 1
        }
    }

    /**
     * Random refreshes that read random parts (and narrower ranges), with user deletions: after every step the parts read show exactly the
     * school's items minus those the user deleted, and the parts not read are untouched.
     */
    @Test fun propertyPartialRefreshes() {
        val rng = TestRNG(0x9A27)
        val budget = FailureBudget()
        val lessonPool = T.base + List(3) { T.lesson("x$it", 4, Weekday.friday, it) }
        val gradePool = List(6) { "g$it" }
        for (round in 0 until 40) {
            val phone = Phone()
            val deletedLessons = HashSet<String>()
            val deletedGrades = HashSet<String>()
            for (step in 0 until 8) {
                val lessons = lessonPool.filter { rng.nextInt(4) > 0 }
                val readsLessons = step == 0 || rng.nextBoolean()
                val readsGrades = step == 0 || !readsLessons || rng.nextBoolean()
                val range = if (step > 0 && rng.nextInt(3) == 0) LocalDateRange(T.monday, T.monday.adding(days = 2)) else week
                val grades = gradePool.filter { grade(it).date in range && rng.nextInt(4) > 0 }
                val current = T.snapshot(lessons).copy(grades = SchoolPart(grades.map(::grade), range))
                val before = phone.db
                phone.sync(current.copy(timetable = current.timetable.takeIf { readsLessons }, grades = current.grades.takeIf { readsGrades }))
                val db = phone.db
                fun fail(text: String) = budget.record("round $round step $step: $text")
                if (readsLessons) {
                    deletedLessons.retainAll(lessons.map { it.externalID }.toSet())
                    for (lesson in lessonPool) {
                        if (phone.isLiveLesson(lesson.externalID) != (lesson in lessons && lesson.externalID !in deletedLessons)) fail("lesson ${lesson.externalID}")
                    }
                } else if (db.lessons != before.lessons || db.timetables != before.timetables || db.bellSchedules != before.bellSchedules) {
                    fail("timetable, bells or lessons changed without a timetable read")
                }
                if (!readsGrades && db.grades != before.grades) fail("grades changed without a read")
                if (readsGrades) deletedGrades.removeAll { grade(it).date in range && it !in grades }
                for (id in gradePool) {
                    val isLive = phone.isLiveGrade(id)
                    if (readsGrades && grade(id).date in range) {
                        if (isLive != (id in grades && id !in deletedGrades)) fail("grade $id live $isLive")
                    } else if (isLive != before.grades.isLive("grade", id)) fail("grade $id not read but changed")
                }
                // The user deletes a live lesson and a live grade.
                lessonPool.map { it.externalID }.filter(phone::isLiveLesson).randomOrNull(rng)?.takeIf { rng.nextBoolean() }?.let {
                    phone.deleteLesson(SchoolSyncPlanner.id("lesson", it, "test", scope))
                    deletedLessons += it
                }
                gradePool.filter(phone::isLiveGrade).randomOrNull(rng)?.takeIf { rng.nextBoolean() }?.let {
                    phone.deleteGrade(SchoolSyncPlanner.id("grade", it, "test", scope))
                    deletedGrades += it
                }
            }
        }
        budget.verify()
    }
}

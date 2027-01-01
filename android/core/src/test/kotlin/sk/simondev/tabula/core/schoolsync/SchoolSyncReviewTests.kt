package sk.simondev.tabula.core.schoolsync

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.sync.*

/**
 * The review of the sync base (2026-12-31): suspicious parts, removed lessons that already took place, moved lessons, items the user touched,
 * days not read, subjects still used, own changes, and two devices merged through `SyncMerge`.
 */
class SchoolSyncReviewTests {
    private val tt = T.timetableID(T.snapshot(T.base))
    private val month = LocalDateRange(T.monday, T.monday.adding(days = 30))

    private fun withParts(snapshot: SchoolSnapshot, grades: Int, tasks: Int, exams: Int) = snapshot.copy(
        grades = SchoolPart(List(grades) { SchoolGrade("g$it", "s0", "G$it", 100, date = T.monday) }),
        tasks = SchoolPart(List(tasks) { SchoolTask("t$it", "s1", "T$it", TaskKind.homework, T.monday) }, month),
        exams = SchoolPart(List(exams) { SchoolExam("e$it", "s2", "E$it", ExamKind.test, T.monday) }, month),
    )

    // B1, B3: much smaller or renumbered parts need confirmation.
    @Test fun everyPartIsCheckedForSuspiciousAnswers() {
        val first = withParts(T.snapshot(T.base), 4, 6, 6)
        val db = T.sync(null, first, T.empty, TestClock())
        // Every lesson renumbered: as many lessons, but all of them "new".
        val renumbered = T.snapshot(T.base.map { it.copy(externalID = it.externalID + "x") })
        failsWith(SchoolSyncError.SuspiciousAnswer) { T.plan(first, withParts(renumbered, 4, 6, 6), db) }
        for ((grades, tasks, exams) in listOf(Triple(0, 6, 6), Triple(4, 2, 6), Triple(4, 6, 0))) {
            failsWith(SchoolSyncError.SuspiciousAnswer) { T.plan(first, withParts(T.snapshot(T.base), grades, tasks, exams), db) }
        }
        T.plan(first, withParts(T.snapshot(T.base), 2, 4, 6), db)
        // Small lists change a lot by themselves: fewer than 5 tasks or exams, fewer than 3 grades, are never asked about.
        val small = withParts(T.snapshot(T.base), 2, 4, 4)
        T.plan(small, withParts(T.snapshot(T.base), 0, 0, 0), T.sync(null, small, T.empty, TestClock()))
        // Items outside the range read now do not count as gone.
        val later = withParts(T.snapshot(T.base), 4, 0, 6)
        T.plan(first, later.copy(tasks = later.tasks!!.copy(range = LocalDateRange(T.monday.adding(days = 60), T.monday.adding(days = 90)))), db)
        // A first connect without lessons says so in its own words.
        failsWith(SchoolSyncError.NoLessons) { T.plan(null, T.snapshot(emptyList()), T.empty) }
    }

    // B1: a removed lesson that already took place ends yesterday; one that merely moved takes the user's notes along.
    @Test fun removedLessonsEndYesterdayAndMovedOnesKeepNotes() = with(T) {
        val clock = TestClock()
        val lessons = base.map { it.copy(groups = "") }
        val first = snapshot(lessons)
        var db = sync(null, first, empty, clock)
        db = db.edit(lesson(db, first, "c1")!!) { copy(notes = "bring compass", bringList = listOf("compass")) }
        // c1 (subject 0, Monday 1st period) moves to Friday; c4 is dropped.
        val second = snapshot(listOf(lesson("c1-new", 0, Weekday.friday, 3).copy(groups = "")) + lessons.subList(1, 3))
        val today = monday.adding(days = 2)
        val yesterday = LessonValidity.Range(LocalDateRange(LocalDate.earliest, today.adding(days = -1)))
        val plan = plan(first, second, db, today = today)
        plan.deletedLessons shouldBe emptyList()
        db = apply(plan, db, clock)
        val ended = lesson(db, first, "c1")!!
        expect(!ended.isDeleted)
        ended.validity shouldBe yesterday
        ended.notes shouldBe "bring compass" // the past keeps its notes
        lesson(db, second, "c1-new")!!.let { it.notes to it.bringList } shouldBe ("bring compass" to listOf("compass"))
        // c4 (no namesake) ends too, and nothing is carried to an unrelated lesson.
        lesson(db, first, "c4")?.validity shouldBe yesterday
        val resolver = resolver(db, first)
        expect("Subject 0" in names(resolver, monday)) // past Monday as it was
        expect("Subject 0" !in names(resolver, monday.adding(days = 7)))
        expect("Subject 0" in names(resolver, monday.adding(days = 4)))
        // The same answer again changes nothing.
        expect(plan(second, second, db, today = today).isEmpty)
    }

    // B4: a homework, test or grade the user touched stays when the school removes it.
    @Test fun touchedItemsStayWhenTheSchoolRemovesThem() = with(T) {
        val first = withParts(snapshot(base), 4, 4, 4)
        var db = sync(null, first, empty, TestClock())
        val step = Subtask(newID(), Fixture.meta(), "step", null, 0)
        db = db.copy(
            tasks = db.tasks.withFirst({ it.title == "T0" }) { copy(notes = "my notes") }.withFirst({ it.title == "T1" }) { copy(subtasks = listOf(step)) }
                .withFirst({ it.title == "T2" }) { copy(reminderOverride = ReminderOverride(isEnabled = false)) },
            exams = db.exams.withFirst({ it.title == "E0" }) { copy(topics = listOf("algebra")) },
            grades = db.grades.withFirst({ it.title == "G0" }) { copy(weightHundredths = 300) },
        )
        fun tasks(plan: SchoolSyncPlan) = db.tasks.filter { it.id in plan.deletedTasks }.map { it.title }
        fun exams(plan: SchoolSyncPlan) = db.exams.filter { it.id in plan.deletedExams }.map { it.title }
        val plan = plan(first, withParts(snapshot(base), 2, 2, 2), db, confirmed = true)
        tasks(plan) shouldBe listOf("T3") // T2 has a reminder choice, T0 and T1 are still in the answer anyway
        exams(plan) shouldBe listOf("E2", "E3")
        val all = plan(first, withParts(snapshot(base), 0, 0, 0), db, confirmed = true)
        tasks(all) shouldBe listOf("T3")
        exams(all) shouldBe listOf("E1", "E2", "E3")
        db.grades.filter { it.id in all.deletedGrades }.map { it.title } shouldBe listOf("G1", "G2", "G3")
    }

    // M2: a day the school did not publish keeps its earlier change.
    @Test fun daysNotReadKeepTheirChanges() {
        val holiday = SchoolChange("day", T.monday.adding(days = 1), SchoolChange.Kind.cancelDay, note = "Holiday")
        val first = T.snapshot(T.base, changes = SchoolPart(listOf(holiday), T.twoWeeks))
        val db = T.sync(null, first, T.empty, TestClock())
        fun read(day: LocalDate) = T.plan(first, T.snapshot(T.base, changes = SchoolPart(emptyList(), T.twoWeeks, setOf(day))), db).deletedOverrides.size
        read(T.monday) shouldBe 0
        read(T.monday.adding(days = 1)) shouldBe 1
    }

    // M1: a subject still used after the plan (a lesson moved to it, an absence) is not deleted.
    @Test fun subjectsInUseAfterThePlanStay() = with(T) {
        val first = snapshot(base)
        var db = sync(null, first, empty, TestClock())
        val absence = Absence(
            meta = Fixture.meta(), timetableID = tt, lessonID = lesson(db, first, "c1")!!.id, date = monday, subjectID = subject(db, first, "s7")!!.id,
        )
        db = db.copy(absences = listOf(absence))
        // s3 leaves; c4 (subject 3) moves to subject 2, so s3 is unused; s7 leaves but an absence counts under it.
        val second = snapshot(base.with(3) { copy(subjectID = "s2") }, subjects.filter { it.externalID != "s3" && it.externalID != "s7" })
        plan(first, second, db).deletedSubjects shouldBe listOf(subject(db, first, "s3")!!.id)
    }

    // A change the user made wins while it exists; once the user removes it, the school's change comes in.
    @Test fun aRemovedOwnChangeNoLongerBlocks() = with(T) {
        val none = snapshot(base, changes = SchoolPart(emptyList(), twoWeeks))
        val cancels = snapshot(base, changes = SchoolPart(listOf(SchoolChange("x", monday, SchoolChange.Kind.cancel, lessonID = "c1")), twoWeeks))
        val db = sync(null, none, empty, TestClock())
        val own = ScheduleOverride(
            newID(), Fixture.meta().copy(isDeleted = true), tt, monday, OverrideChange.ModifyLesson(lesson(db, none, "c1")!!.id, LessonPatch(room = "Lab")),
        )
        plan(none, cancels, db.copy(overrides = listOf(own))).overrides.size shouldBe 1
        plan(none, cancels, db.copy(overrides = listOf(own.copy(meta = Fixture.meta())))).overrides shouldBe emptyList()
    }

    // The school cancels a lesson, the user's own change on that lesson and day removes the school's, the user removes theirs: the next refresh
    // brings the school's back. One the user deleted before making their own stays deleted.
    @Test fun aRemovedOwnChangeBringsTheSchoolsBack() = with(T) {
        val answer = snapshot(base, changes = SchoolPart(listOf(SchoolChange("x", monday, SchoolChange.Kind.cancel, lessonID = "c1")), twoWeeks))
        val schoolID = SchoolSyncPlanner.id<ScheduleOverride>("change", "x", answer.source, answer.scope)
        fun isShown(db: TabulaDatabase) = db.overrides.firstOrNull { it.id == schoolID }?.let { !it.isDeleted }
        fun TabulaDatabase.deleting(id: EntityID<ScheduleOverride>, clock: TestClock, seconds: Long = 0) =
            copy(overrides = overrides.withFirst({ it.id == id }) { MutationStamper.delete(this, clock, Fixture.now.plusSeconds(seconds)) })
        fun run(userDeletesTheSchoolsFirst: Boolean): TabulaDatabase {
            val clock = TestClock()
            var db = sync(null, answer, empty, clock)
            isShown(db) shouldBe true
            if (userDeletesTheSchoolsFirst) db = db.deleting(schoolID, clock)
            val change = OverrideChange.ModifyLesson(lesson(db, answer, "c1")!!.id, LessonPatch(room = "Lab"))
            val own = ScheduleOverride(newID(), EntityMeta.created(HLCTimestamp.zero), tt, monday, change)
            db = db.copy(overrides = db.overrides + MutationStamper.stamp(null, own, clock, Fixture.now))
            db = sync(answer, answer, db, clock)
            isShown(db) shouldBe false
            db = sync(answer, answer, db.deleting(own.id, clock), clock)
            expect(plan(answer, answer, db).isEmpty)
            return db
        }
        val back = run(userDeletesTheSchoolsFirst = false)
        isShown(back) shouldBe true
        isShown(run(userDeletesTheSchoolsFirst = true)) shouldBe false
        // Deleted by the user after it came back: stays deleted.
        expect(plan(answer, answer, back.deleting(schoolID, TestClock(9u), seconds = 60)).isEmpty)
    }

    // ISO week parity: a cycle by the printed week number goes through the planner and repeats week A after W53 of 2026.
    @Test fun isoWeekParityCycle() {
        val cycle = SchoolWeekCycle(2, listOf("A", "B"), isoWeekParityOffset = 0)
        val current = T.snapshot(
            listOf(T.lesson("a", 0, Weekday.monday, 0, weeks = setOf(1)), T.lesson("b", 1, Weekday.monday, 0, weeks = setOf(2))), cycle = cycle,
        )
        val db = T.sync(null, current, T.empty, TestClock())
        db.timetables[0].rotation shouldBe
            RotationScheme.WeekCycle(WeekCycle(2, WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.strict, 0), listOf("A", "B")))
        val resolver = T.resolver(db, current)
        T.names(resolver, date("2026-12-28")) shouldBe listOf("Subject 0") // W53, odd
        T.names(resolver, date("2027-01-04")) shouldBe listOf("Subject 0") // W01, odd again
        T.names(resolver, date("2027-01-11")) shouldBe listOf("Subject 1")
        // Older snapshots without the field decode as a reference week.
        Fixture.decode(SchoolWeekCycle, """{"length":2,"anchorDate":"2027-01-11","anchorWeek":1}""").anchor shouldBe
            WeekCycleAnchor.ReferenceWeek(date("2027-01-11"), 1)
    }

    /**
     * Two devices sync the same answers with every part, edit, and merge through `SyncMerge` after each step: they end equal, valid, and a re-plan
     * on the merged data changes nothing. B refreshes less often (an older `previous`); the user on A makes and removes own changes and deletes
     * lessons: a lesson the user deleted stays deleted while every answer since has it.
     */
    @Test fun propertyTwoDevicesMergedThroughSyncMerge() = with(T) {
        val rng = TestRNG(0x7E57)
        val budget = FailureBudget()
        for (round in 0 until 24) {
            val clockA = TestClock(1u)
            val clockB = TestClock(2u)
            var a = empty
            var b = empty
            var previousA: SchoolSnapshot? = null
            var previousB: SchoolSnapshot? = null
            var userDeleted = emptySet<String>()
            for (step in 0 until 6) {
                val lessons = base.filter { rng.nextInt(4) > 0 } + lesson("x${rng.nextInt(3)}", 4, Weekday.friday, rng.nextInt(6))
                // A lesson the school removed may come back when it returns (new at the school).
                userDeleted = userDeleted.filterTo(HashSet()) { external -> lessons.any { it.externalID == external } }
                val first = lessons.first()
                val current = withParts(snapshot(lessons), rng.nextInt(3, 5), rng.nextInt(3, 5), 4)
                    .copy(changes = SchoolPart(listOf(SchoolChange("c|${first.externalID}", monday, SchoolChange.Kind.cancel, lessonID = first.externalID)), twoWeeks))
                // Device A syncs, the user ticks a task there; device B syncs after the merge (not every time).
                a = sync(previousA, current, a, clockA, confirmed = true)
                if (a.tasks.any { !it.isDeleted && !it.isCompleted }) {
                    a = a.copy(tasks = a.tasks.withFirst({ !it.isDeleted && !it.isCompleted }) { MutationStamper.stamp(this, copy(completedAt = Fixture.now), clockA, Fixture.now) })
                }
                // The user on A makes an own change on the lesson the school cancels, or removes theirs again.
                val schoolID = SchoolSyncPlanner.id<ScheduleOverride>("change", "c|${first.externalID}", current.source, current.scope)
                // (From the second step on: B's first sync attaches and removes nothing, so it cannot block yet.)
                if (step > 0 && rng.nextBoolean()) {
                    val lesson = lesson(a, current, first.externalID)
                    if (a.overrides.any { it.id != schoolID && !it.isDeleted }) {
                        a = a.copy(overrides = a.overrides.withFirst({ it.id != schoolID && !it.isDeleted }) { MutationStamper.delete(this, clockA, Fixture.now) })
                    } else if (lesson != null) {
                        val own = ScheduleOverride(
                            EntityID(DerivedUUID.make("own|$round|$step")), EntityMeta.created(HLCTimestamp.zero), tt, monday,
                            OverrideChange.ModifyLesson(lesson.id, LessonPatch(room = "Own")),
                        )
                        a = a.copy(overrides = a.overrides + MutationStamper.stamp(null, own, clockA, Fixture.now))
                    }
                }
                // The user on A deletes a lesson both devices' last answers have.
                if (step > 0 && rng.nextBoolean()) {
                    val known = previousB?.timetable?.lessons.orEmpty().map { it.externalID }
                    val victim = lessons.filter { it.externalID in known }.randomOrNull(rng)?.externalID
                    val lesson = victim?.let { lesson(a, current, it) }
                    if (lesson != null && !lesson.isDeleted) {
                        a = a.edit(lesson) { MutationStamper.delete(this, clockA, Fixture.now) }
                        // As the app does: the changes of the lesson go with it (without this the school's own one is left for the next refresh).
                        a = a.copy(overrides = a.overrides.map { change ->
                            val isItsChange = (change.change as? OverrideChange.CancelLesson)?.lessonID == lesson.id || (change.change as? OverrideChange.ModifyLesson)?.lessonID == lesson.id
                            if (isItsChange && !change.isDeleted) MutationStamper.delete(change, clockA, Fixture.now) else change
                        })
                        userDeleted = userDeleted + victim
                    }
                }
                b = SyncMerge.merge(b, a)
                clockB.receive(a.latestTimestamp)
                val isRefreshingB = step == 0 || rng.nextInt(3) > 0
                if (isRefreshingB) {
                    b = sync(previousB, current, b, clockB, confirmed = true)
                    previousB = current
                }
                a = SyncMerge.merge(a, b)
                clockA.receive(b.latestTimestamp)
                b = SyncMerge.merge(b, a)
                previousA = current
                for (external in userDeleted) {
                    if (lesson(a, current, external)?.isDeleted != true) budget.record("round $round step $step: the user's deleted lesson $external is back")
                }
                // The school's change shows exactly while no own change is on its lesson and day (once B synced after the edit).
                val lesson = lesson(a, current, first.externalID)
                if (step > 0 && isRefreshingB && lesson != null && !lesson.isDeleted) {
                    val isOwn = a.overrides.any { it.id != schoolID && !it.isDeleted && it.change == OverrideChange.ModifyLesson(lesson.id, LessonPatch(room = "Own")) }
                    val isShown = a.overrides.any { it.id == schoolID && !it.isDeleted }
                    if (isShown == isOwn) budget.record("round $round step $step: own change $isOwn, school's change shown $isShown")
                }
                if (a.canonicalized() != b.canonicalized()) budget.record("round $round step $step: devices differ")
                if (errors(a).isNotEmpty()) budget.record("round $round step $step: invalid")
                if (isRefreshingB && !plan(current, current, a).isEmpty) budget.record("round $round step $step: re-plan not empty")
            }
        }
        budget.verify()
    }
}

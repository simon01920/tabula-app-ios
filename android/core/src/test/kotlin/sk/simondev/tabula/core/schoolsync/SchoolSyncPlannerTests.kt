package sk.simondev.tabula.core.schoolsync

import java.util.UUID
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.core.theme.ColorValue

/** What the Swift suites share (`SchoolSyncPlannerTests` statics). */
internal object T {
    val context = CalendarContext(Fixture.zone("Europe/Bratislava"), Weekday.monday)
    val empty = TabulaDatabase(settings = AppSettings(meta = Fixture.meta()))
    val monday = date("2027-01-11")
    val twoWeeks = LocalDateRange(monday, monday.adding(days = 13))
    val periods = (0 until 6).map { SchoolPeriod("$it", "${it + 1}", LocalTime.of(480 + it * 55)!!, LocalTime.of(525 + it * 55)!!) }
    val subjects = (0 until 8).map { SchoolSubject("s$it", "Subject $it", "S$it") }

    fun snapshot(
        lessons: List<SchoolLesson>, subjects: List<SchoolSubject> = this.subjects, changes: SchoolPart<SchoolChange>? = null,
        scope: String = "school-a|class:1", cycle: SchoolWeekCycle? = null, periods: List<SchoolPeriod> = this.periods,
    ) = SchoolSnapshot("test", scope, "1.A", subjects, SchoolTimetable(periods, Weekday.workweek, cycle, lessons), changes)

    fun lesson(
        id: String, subject: Int, day: Weekday, period: Int, span: Int = 1, room: String? = "R1", teacher: String? = "T1", weeks: Set<Int>? = null,
    ) = SchoolLesson(id, "s$subject", day, weeks, "$period", span, room = room, teacher = teacher)

    val base = listOf(
        lesson("c1", 0, Weekday.monday, 0), lesson("c2", 1, Weekday.monday, 1, span = 2), lesson("c3", 2, Weekday.tuesday, 0),
        lesson("c4", 3, Weekday.wednesday, 2, teacher = null),
    )

    fun timetableID(snapshot: SchoolSnapshot) = SchoolSyncPlanner.timetableID(snapshot.source, snapshot.scope)
    fun errors(db: TabulaDatabase) = db.validate().filter { it.severity == ValidationIssue.Severity.error }

    /** Applies a plan the way `DatabaseMutation.applySchoolSync` does (stamped upserts, tombstones), without the UI layer. */
    fun apply(plan: SchoolSyncPlan, database: TabulaDatabase, clock: TestClock): TabulaDatabase {
        fun <E : SyncEntity> List<E>.upserting(items: List<E>): List<E> = items.fold(this) { all, item ->
            val index = all.indexOfFirst { it.id == item.id }
            val stamped = MutationStamper.stamp(all.getOrNull(index), item, clock, Fixture.now)
            if (index < 0) all + stamped else all.with(index) { stamped }
        }
        fun <E : SyncEntity> List<E>.deleting(ids: List<EntityID<E>>): List<E> =
            ids.fold(this) { all, id -> all.withFirst({ it.id == id }) { MutationStamper.delete(this, clock, Fixture.now) } }
        val db = database.copy(
            timetables = database.timetables.upserting(plan.timetables), bellSchedules = database.bellSchedules.upserting(plan.bellSchedules),
            subjects = database.subjects.upserting(plan.subjects), lessons = database.lessons.upserting(plan.lessons),
            overrides = database.overrides.upserting(plan.overrides), grades = database.grades.upserting(plan.grades),
            tasks = database.tasks.upserting(plan.tasks), exams = database.exams.upserting(plan.exams),
        )
        return db.copy(
            overrides = db.overrides.deleting(plan.deletedOverrides), lessons = db.lessons.deleting(plan.deletedLessons),
            grades = db.grades.deleting(plan.deletedGrades), tasks = db.tasks.deleting(plan.deletedTasks),
            exams = db.exams.deleting(plan.deletedExams), subjects = db.subjects.deleting(plan.deletedSubjects),
        )
    }

    fun plan(previous: SchoolSnapshot?, current: SchoolSnapshot, db: TabulaDatabase, confirmed: Boolean = false, today: LocalDate? = null) =
        SchoolSyncPlanner.plan(previous, current, db, timetableID(current), confirmed, today)

    fun sync(previous: SchoolSnapshot?, current: SchoolSnapshot, db: TabulaDatabase, clock: TestClock, confirmed: Boolean = false): TabulaDatabase {
        val result = apply(plan(previous, current, db, confirmed), db, clock)
        errors(result) shouldBe emptyList()
        return result
    }

    fun lesson(db: TabulaDatabase, snapshot: SchoolSnapshot, external: String): Lesson? =
        db.lessons.firstOrNull { it.id == SchoolSyncPlanner.id<Lesson>("lesson", external, snapshot.source, snapshot.scope) }

    fun subject(db: TabulaDatabase, snapshot: SchoolSnapshot, external: String): Subject? =
        db.subjects.firstOrNull { it.id == SchoolSyncPlanner.id<Subject>("subject", external, snapshot.source, snapshot.scope) }

    fun resolver(db: TabulaDatabase, snapshot: SchoolSnapshot) = ScheduleResolver.of(db, timetableID(snapshot), context)!!

    /** The names of the lessons of [day]. */
    fun names(resolver: ScheduleResolver, day: LocalDate) = resolver.day(day).entries.map { it.subject.name }

    fun TabulaDatabase.edit(lesson: Lesson, change: Lesson.() -> Lesson) = copy(lessons = lessons.withFirst({ it.id == lesson.id }, change))
    fun TabulaDatabase.edit(subject: Subject, change: Subject.() -> Subject) = copy(subjects = subjects.withFirst({ it.id == subject.id }, change))
    fun SchoolSnapshot.lessons(change: (List<SchoolLesson>) -> List<SchoolLesson>) = copy(timetable = timetable!!.copy(lessons = change(timetable.lessons)))
    fun <E> newID() = EntityID<E>(UUID.randomUUID())
}

/** SCHOOL_SYNC §2: derived IDs, three-way merge, suspicious answers, and the properties of §7. */
class SchoolSyncPlannerTests {
    private fun T.deleting(db: TabulaDatabase, lesson: Lesson, clock: TestClock) = db.edit(lesson) { MutationStamper.delete(this, clock, Fixture.now) }

    // Connect

    @Test fun connectCreatesATimetableThatResolvesToTheLessons() {
        val current = T.snapshot(T.base, T.subjects.take(4))
        val plan = T.plan(null, current, T.empty)
        plan.counts[SchoolSyncKind.lessons] shouldBe SchoolSyncCount(added = 4)
        plan.counts[SchoolSyncKind.subjects] shouldBe SchoolSyncCount(added = 4)
        val db = T.apply(plan, T.empty, TestClock())
        T.errors(db) shouldBe emptyList()
        val resolver = T.resolver(db, current)
        val monday = resolver.day(T.monday).entries
        monday.map { it.subject.name } shouldBe listOf("Subject 0", "Subject 1")
        monday.map { it.startTime.isoString } shouldBe listOf("08:00", "08:55")
        monday.last().endTime.isoString shouldBe "10:35" // the double lesson
        resolver.day(T.monday.adding(days = 2)).entries.first().teacher shouldBe null
        db.timetables.first().name shouldBe "1.A"
        db.timetables.first().rotation shouldBe RotationScheme.None
        db.bellSchedules.first().periods.map { it.label } shouldBe listOf("1", "2", "3", "4", "5", "6")
    }

    @Test fun idsAreTheSameOnEveryDeviceAndDependOnScope() {
        fun id(source: String, scope: String) = SchoolSyncPlanner.id<Lesson>("lesson", "c1", source, scope)
        val a = id("edupage", "school-a|class:1")
        a shouldBe id("edupage", "school-a|class:1")
        assertNotEquals(a, id("edupage", "school-a|class:2"))
        assertNotEquals(a, id("mais", "school-a|class:1"))
        a.uuid shouldBe DerivedUUID.make("tabula.school.v1|edupage|school-a|class:1|lesson|c1")
    }

    @Test fun sameAnswerTwiceChangesNothing() {
        val current = T.snapshot(T.base)
        val db = T.sync(null, current, T.empty, TestClock())
        expect(T.plan(current, current, db).isEmpty)
    }

    // Three-way merge

    @Test fun userEditsSurviveARefreshAndSchoolChangesArrive() = with(T) {
        val clock = TestClock()
        val mine = ColorValue.of("#123456")!!
        val first = snapshot(base)
        var db = sync(null, first, empty, clock)
        // The user renames a subject, recolours it, and changes a room and a note.
        db = db.edit(subject(db, first, "s0")!!) { copy(name = "Maths (mine)", color = mine) }
            .edit(lesson(db, first, "c1")!!) { copy(room = "My room", notes = "bring compass") }
        // The school changes the teacher of c1 and the name of another subject.
        val second = first.lessons { it.with(0) { copy(teacher = "T9") } }.let { it.copy(subjects = it.subjects.with(1) { copy(name = "Physics") }) }
        db = sync(first, second, db, clock)
        val after = lesson(db, second, "c1")!!
        listOf(after.teacher, after.room, after.notes) shouldBe listOf("T9", "My room", "bring compass")
        subject(db, second, "s0")!!.let { it.name to it.color } shouldBe ("Maths (mine)" to mine)
        subject(db, second, "s1")?.name shouldBe "Physics"
        // When the school renames the user's subject too, the school's name wins (it changed there).
        val third = second.copy(subjects = second.subjects.with(0) { copy(name = "Mathematics") })
        db = sync(second, third, db, clock)
        subject(db, third, "s0")!!.let { it.name to it.color } shouldBe ("Mathematics" to mine)
    }

    /**
     * The user's deletion stays, also when the school changes the lesson; only a lesson the school removed and brings back (new at the school for
     * this device) comes back.
     */
    @Test fun aLessonTheUserDeletedStaysDeletedUntilTheSchoolRemovesAndReturnsIt() = with(T) {
        val clock = TestClock()
        val first = snapshot(base)
        var db = sync(null, first, empty, clock)
        db = deleting(db, lesson(db, first, "c3")!!, clock)
        db = sync(first, first, db, clock)
        lesson(db, first, "c3")?.isDeleted shouldBe true
        val second = first.lessons { it.with(2) { copy(room = "R7") } }
        db = sync(first, second, db, clock)
        lesson(db, second, "c3")?.isDeleted shouldBe true
        // The school removes it, then brings it back: this device saw both answers, so it is new at the school.
        val removed = snapshot(base.filter { it.externalID != "c3" })
        db = sync(second, removed, db, clock)
        db = sync(removed, second, db, clock)
        lesson(db, second, "c3")?.isDeleted shouldBe false
        lesson(db, second, "c3")?.room shouldBe "R7"
    }

    /**
     * The school removes a lesson and returns it; device A sees both answers, B (refreshing less often) only the return. After merging through
     * `SyncMerge` the lesson is back on both.
     */
    @Test fun aRemovedAndReturnedLessonComesBackWithTwoDevices() = with(T) {
        val clockA = TestClock(1u)
        val clockB = TestClock(2u)
        val first = snapshot(base)
        val removed = snapshot(base.filter { it.externalID != "c3" })
        var a = sync(null, first, empty, clockA)
        var b = SyncMerge.merge(empty, a)
        b = sync(null, first, b, clockB)
        a = sync(first, removed, a, clockA)
        b = SyncMerge.merge(b, a)
        clockB.receive(a.latestTimestamp)
        // In both orders: B refreshes (old `previous`, the lesson tombstoned by A) before or after A sees the return.
        for (isBFirst in listOf(true, false)) {
            var b2 = b
            val clockB2 = clockB.copy()
            if (isBFirst) b2 = sync(first, first, b2, clockB2)
            var a2 = sync(removed, first, a, clockA.copy())
            b2 = SyncMerge.merge(b2, a2)
            clockB2.receive(a2.latestTimestamp)
            if (!isBFirst) b2 = sync(first, first, b2, clockB2)
            a2 = SyncMerge.merge(a2, b2)
            expect(lesson(a2, first, "c3")?.isDeleted == false, "B first $isBFirst")
            expect(lesson(b2, first, "c3")?.isDeleted == false, "B first $isBFirst")
        }
    }

    @Test fun removedLessonsGoButWhatTheUserMadeStays() = with(T) {
        val clock = TestClock()
        val first = snapshot(base)
        var db = sync(null, first, empty, clock)
        val tt = timetableID(first)
        val slot = LessonSlot.Time(time("15:00"), time("16:00"))
        val ownSubject = Subject(newID(), Fixture.meta(), tt, "Choir", color = ColorValue.of("#FF0000")!!)
        val own = Lesson(newID(), Fixture.meta(), tt, ownSubject.id, LessonOccurrenceRule.every(Weekday.friday), slot)
        // The user also puts their own lesson into a school subject that the school then drops.
        val ownInSchoolSubject = Lesson(newID(), Fixture.meta(), tt, subject(db, first, "s3")!!.id, LessonOccurrenceRule.every(Weekday.thursday), slot)
        db = db.copy(subjects = db.subjects + ownSubject, lessons = db.lessons + own + ownInSchoolSubject)
        val second = snapshot(base.take(3), subjects.filter { it.externalID != "s3" && it.externalID != "s7" })
        val plan = plan(first, second, db)
        plan.deletedLessons shouldBe listOf(lesson(db, first, "c4")!!.id)
        plan.deletedSubjects shouldBe listOf(subject(db, first, "s7")!!.id) // s3 is still used by the user's lesson
        plan.counts[SchoolSyncKind.subjects]?.removed shouldBe 1
        db = apply(plan, db, clock)
        db.lessons.first { it.id == own.id } shouldBe own
        db.lessons.first { it.id == ownInSchoolSubject.id } shouldBe ownInSchoolSubject
        db.subjects.first { it.id == ownSubject.id } shouldBe ownSubject
    }

    @Test fun suspiciousAnswersNeedConfirmation() = with(T) {
        val first = snapshot(base)
        val db = sync(null, first, empty, TestClock())
        val small = snapshot(base.take(1))
        failsWith(SchoolSyncError.SuspiciousAnswer) { plan(first, small, db) }
        failsWith(SchoolSyncError.SuspiciousAnswer) { plan(first, snapshot(emptyList()), db) }
        plan(first, snapshot(base.take(2)), db)
        plan(first, small, db, confirmed = true).deletedLessons.size shouldBe 3
        // Grades only (no timetable asked): no lesson check.
        plan(first, first.copy(timetable = null), db)
        Unit
    }

    @Test fun aDeletedTimetableIsNotBroughtBackByARefreshButByAConnect() = with(T) {
        val clock = TestClock()
        val first = snapshot(base)
        var db = sync(null, first, empty, clock)
        db = db.copy(
            timetables = db.timetables.map { MutationStamper.delete(it, clock, Fixture.now) },
            lessons = db.lessons.map { MutationStamper.delete(it, clock, Fixture.now) },
        )
        failsWith(SchoolSyncError.TimetableDeleted) { plan(first, first, db) }
        db = sync(null, first, db, clock)
        db.timetables[0].isDeleted shouldBe false
        db.lessons.count { !it.isDeleted } shouldBe 4
    }

    @Test fun anotherDeviceThatAlreadySyncedOnlyGetsWhatIsMissing() = with(T) {
        val first = snapshot(base)
        // This device edited a lesson; the second device connects the same class with no previous answer.
        val db = sync(null, first, empty, TestClock()).let { it.copy(lessons = it.lessons.with(0) { copy(room = "Edited") }) }
        expect(plan(null, first, db).isEmpty)
        val second = first.lessons { it + lesson("c5", 4, Weekday.friday, 3) }
        val more = plan(null, second, db)
        more.lessons.map { it.id } shouldBe listOf(SchoolSyncPlanner.id<Lesson>("lesson", "c5", "test", second.scope))
        expect(more.timetables.isEmpty() && more.subjects.isEmpty())
    }

    @Test fun anotherScopeIsNotAPreviousAnswer() {
        val first = T.snapshot(T.base)
        val db = T.sync(null, first, T.empty, TestClock())
        val plan = T.plan(first, T.snapshot(T.base.take(1), scope = "school-a|class:2"), db, confirmed = true)
        expect(plan.deletedLessons.isEmpty() && plan.lessons.size == 1)
    }

    // Week cycle, free-form, validity

    @Test fun weekCycleBecomesAReferenceWeekRotation() {
        val cycle = SchoolWeekCycle(2, listOf("A", "B"), T.monday, 2)
        val current = T.snapshot(
            listOf(T.lesson("a", 0, Weekday.monday, 0, weeks = setOf(1)), T.lesson("b", 1, Weekday.monday, 0, weeks = setOf(2))), cycle = cycle,
        )
        val db = T.sync(null, current, T.empty, TestClock())
        val resolver = T.resolver(db, current)
        T.names(resolver, T.monday) shouldBe listOf("Subject 1")
        T.names(resolver, T.monday.adding(days = 7)) shouldBe listOf("Subject 0")
        // The user swaps A and B; a refresh with the same cycle keeps that.
        val swapped = RotationScheme.WeekCycle(WeekCycle(2, WeekCycleAnchor.ReferenceWeek(T.monday, 1), listOf("A", "B")))
        T.plan(current, current, db.copy(timetables = db.timetables.map { it.copy(rotation = swapped) })).timetables shouldBe emptyList()
    }

    @Test fun lessonsWithOwnTimesMakeAFreeFormTimetable() = with(T) {
        val clock = TestClock()
        val lessons = listOf(
            SchoolLesson(
                "u1", "s0", Weekday.monday, start = time("09:00"), end = time("10:30"), room = "A1", building = "Main", teacher = "Prof",
                lessonType = LessonType.lecture,
            ),
            SchoolLesson("u2", "s1", Weekday.tuesday, start = time("11:00"), end = time("12:30"), validity = twoWeeks, lessonType = LessonType.seminar),
            // Both forms, and neither: left out.
            SchoolLesson("bad1", "s1", Weekday.tuesday, periodID = "0", start = time("11:00"), end = time("12:30")),
            SchoolLesson("bad2", "s1", Weekday.tuesday),
        )
        val current = snapshot(lessons, periods = emptyList())
        val db = sync(null, current, empty, clock)
        db.bellSchedules shouldBe emptyList()
        db.timetables[0].timeStructure shouldBe TimeStructure.FreeForm(90)
        expect(db.timetables[0].fieldVisibility.isVisible(LessonField.building) && db.timetables[0].fieldVisibility.isVisible(LessonField.lessonType))
        db.lessons.size shouldBe 2
        val resolver = resolver(db, current)
        resolver.day(monday).entries.first().building shouldBe "Main"
        resolver.day(monday.adding(days = 1)).entries.first().lessonType shouldBe LessonType.seminar
        resolver.day(monday.adding(days = 15)).entries shouldBe emptyList()
        // Three-way on the new fields: the user's building stays, the school's new validity arrives.
        val edited = db.edit(lesson(db, current, "u1")!!) { copy(building = "Annex") }
        val next = current.lessons { it.with(1) { copy(validity = null, end = time("13:00")) } }
        val after = sync(current, next, edited, clock)
        lesson(after, next, "u1")?.building shouldBe "Annex"
        lesson(after, next, "u2")?.validity shouldBe LessonValidity.Always
        lesson(after, next, "u2")?.slot shouldBe LessonSlot.Time(time("11:00"), time("13:00"))
    }

    // Changes

    @Test fun changesAreOverridesAndHandMadeOnesWin() = with(T) {
        val tuesday = monday.adding(days = 1)
        val changes = listOf(
            SchoolChange("$monday|c1", monday, SchoolChange.Kind.cancel, lessonID = "c1"),
            SchoolChange("$monday|c2", monday, SchoolChange.Kind.modify, lessonID = "c2", subjectID = "s5", teacher = ""),
            SchoolChange("$monday|add", monday, SchoolChange.Kind.add, subjectID = "s6", periodID = "4", room = "Gym"),
            SchoolChange("$tuesday|day", tuesday, SchoolChange.Kind.cancelDay, note = "Trip"),
            SchoolChange("bad", monday, SchoolChange.Kind.cancel, lessonID = "unknown"),
        )
        val first = snapshot(base, changes = SchoolPart(changes, twoWeeks))
        var db = sync(null, first, empty, TestClock())
        db.overrides.size shouldBe 4
        val resolver = resolver(db, first)
        resolver.day(monday).entries.filter { it.status != ResolvedLesson.Status.cancelled }.map { it.subject.name } shouldBe listOf("Subject 5", "Subject 6")
        expect(resolver.day(tuesday).entries.all { it.status == ResolvedLesson.Status.cancelled })
        // Next week: c1 is back on, and an old change before the range stays.
        val later = LocalDateRange(monday.adding(days = 7), monday.adding(days = 20))
        plan(first, snapshot(base, changes = SchoolPart(emptyList(), later)), db).deletedOverrides shouldBe emptyList()
        // A hand-made change on c1 on the same day wins: the school's cancel of c1 is dropped.
        val hand = ScheduleOverride(
            newID(), Fixture.meta(), timetableID(first), monday, OverrideChange.ModifyLesson(lesson(db, first, "c1")!!.id, LessonPatch(room = "Lab")),
        )
        db = db.copy(overrides = db.overrides + hand)
        val plan = plan(first, first, db)
        plan.deletedOverrides shouldBe listOf(SchoolSyncPlanner.id<ScheduleOverride>("change", "$monday|c1", "test", first.scope))
        plan.overrides shouldBe emptyList()
    }

    // Grades, tasks, exams

    @Test fun gradesTasksAndExamsKeepWhatTheUserDid() = with(T) {
        val clock = TestClock()
        val project = SchoolTask("h2", null, "Project", TaskKind.assignment, null)
        val first = snapshot(base).copy(
            grades = SchoolPart(listOf(SchoolGrade("g1", "s0", "Test", 200, date = monday))),
            tasks = SchoolPart(listOf(SchoolTask("h1", "s1", "Read", TaskKind.homework, monday), project), LocalDateRange(monday, monday.adding(days = 30))),
            exams = SchoolPart(listOf(SchoolExam("e1", "s2", "Quiz", ExamKind.test, monday))),
        )
        var db = sync(null, first, empty, clock)
        listOf(db.grades.size, db.tasks.size, db.exams.size) shouldBe listOf(1, 2, 1)
        // The user ticks h1; the school then drops it and changes h2's title.
        db = db.copy(tasks = db.tasks.withFirst({ it.title == "Read" }) { copy(completedAt = Fixture.now) })
        val second = first.copy(
            tasks = first.tasks!!.copy(items = listOf(project.copy(title = "Project 2"))),
            grades = first.grades!!.copy(items = first.grades.items.map { it.copy(valueHundredths = 150) }),
        )
        db = sync(first, second, db, clock)
        db.tasks.first { it.title == "Read" }.let { expect(it.isCompleted && !it.isDeleted) }
        expect(db.tasks.any { it.title == "Project 2" })
        db.grades[0].valueHundredths shouldBe 150
        // A grade of a subject the user deleted is not created.
        db = db.copy(subjects = db.subjects.withFirst({ it.name == "Subject 3" }) { MutationStamper.delete(this, clock, Fixture.now) })
        val third = second.copy(grades = second.grades!!.copy(items = second.grades.items + SchoolGrade("g2", "s3", "", 100, date = monday)))
        plan(second, third, db).grades shouldBe emptyList()
    }

    // Properties

    /**
     * Random answers and random user edits in between: applying twice changes nothing, the user's own entities and the fields they edited are
     * never changed by a sync, and the database stays valid.
     */
    @Test fun propertyRandomRefreshes() = with(T) {
        val rng = TestRNG(0x5C001)
        val budget = FailureBudget()
        for (round in 0 until 40) {
            val clock = TestClock()
            var db = empty
            var previous: SchoolSnapshot? = null
            val ownSubject = Subject(newID(), Fixture.meta(), timetableID(snapshot(base)), "Own", color = ColorValue.of("#00FF00")!!)
            val noted = HashSet<EntityID<Lesson>>()
            for (step in 0 until 6) {
                val lessons = List(rng.nextInt(3, 13)) { index ->
                    lesson(
                        "c${rng.nextInt(15)}-${index % 3}", rng.nextInt(8), Weekday.of(rng.nextInt(1, 6))!!, rng.nextInt(5), span = rng.nextInt(1, 3),
                        room = if (rng.nextBoolean()) "R${rng.nextInt(1, 4)}" else null,
                    )
                }
                val current = snapshot(lessons, subjects.filter { subject -> lessons.any { it.subjectID == subject.externalID } || rng.nextBoolean() })
                val before = db
                db = apply(plan(previous, current, db, confirmed = true), db, clock)
                if (errors(db).isNotEmpty()) budget.record("round $round step $step: invalid")
                if (!plan(current, current, db, confirmed = true).isEmpty) budget.record("round $round step $step: second apply not empty")
                if (before.subjects.any { own -> own.id == ownSubject.id && db.subjects.first { it.id == own.id } != own }) {
                    budget.record("round $round step $step: user subject changed")
                }
                if (db.lessons.any { it.id in noted && it.notes != "mine" && !it.isDeleted }) budget.record("round $round step $step: user note lost")
                // User edits for the next step: a note on a random live lesson, an own subject.
                if (db.subjects.none { it.id == ownSubject.id }) db = db.copy(subjects = db.subjects + ownSubject)
                db.lessons.filter { !it.isDeleted }.randomOrNull(rng)?.let {
                    db = db.edit(it) { copy(notes = "mine") }
                    noted += it.id
                }
                previous = current
            }
        }
        budget.verify()
    }

    /** Two devices that sync the same answers (each with its own previous) end with the same entities. */
    @Test fun propertyTwoDevicesAgree() = with(T) {
        val rng = TestRNG(0x2DE7)
        fun content(db: TabulaDatabase) = db.lessons.filter { !it.isDeleted }.map { "${it.id} ${it.subjectID} ${it.slot} ${it.room}" }.sorted() +
            db.subjects.filter { !it.isDeleted }.map { "${it.id} ${it.name} ${it.color}" }.sorted()
        repeat(20) {
            val clockA = TestClock(1u)
            val clockB = TestClock(2u)
            var a = empty
            var b = empty
            var previous: SchoolSnapshot? = null
            repeat(4) {
                val current = snapshot(base.filter { rng.nextBoolean() } + lesson("x${rng.nextInt(4)}", 4, Weekday.friday, rng.nextInt(6)))
                a = sync(previous, current, a, clockA, confirmed = true)
                b = sync(previous, current, b, clockB, confirmed = true)
                previous = current
            }
            content(a) shouldBe content(b)
        }
    }
}

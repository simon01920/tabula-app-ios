package sk.simondev.tabula.logic.schoolsync

import java.util.UUID
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.edupage.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.sync.HybridLogicalClock
import sk.simondev.tabula.core.sync.latestTimestamp
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.logic.editors.EditorEntities
import sk.simondev.tabula.logic.newID
import sk.simondev.tabula.logic.samples.*
import sk.simondev.tabula.logic.schoolsync.EduPageFlow.Step
import sk.simondev.tabula.logic.state.*

// SCHOOL_SYNC §2–§4 above core: `DatabaseMutation.applySchoolSync` (validated, one mutation) and the EduPage flow state.

private val today = date("2026-12-14")

/** What the app does with a mutation; an unaccepted change fails the test. */
internal fun apply(mutation: DatabaseMutation, to: TabulaDatabase): TabulaDatabase {
    val clock = HybridLogicalClock(0x5Cu).also { it.receive(to.latestTimestamp, SampleScenarios.referenceNow) }
    val result = mutation.apply(to, clock, SampleScenarios.referenceNow).database
    val verdict = MutationValidation.verdict(mutation, to.validate(), result.validate())
    expect(verdict is MutationVerdict.Accepted, verdict)
    return result
}

class SchoolSyncMutationTests {
    private val database = SampleScenarios.secondary().database
    private fun lesson(id: String, subject: String, day: Weekday, period: String) = SchoolLesson(id, subject, day, periodID = period, room = "R1")

    private fun snapshot(lessons: List<SchoolLesson>, changes: List<SchoolChange> = emptyList()) = SchoolSnapshot(
        "edupage", "school-a|class:c1", "1.A", listOf(SchoolSubject("m", "Maths"), SchoolSubject("p", "Physics")),
        SchoolTimetable(
            listOf(SchoolPeriod("1", "1", time("08:00"), time("08:45")), SchoolPeriod("2", "2", time("08:55"), time("09:40"))), Weekday.workweek, lessons = lessons,
        ),
        SchoolPart(changes, LocalDateRange(today, today.adding(days = 13))),
    )

    private val a = lesson("a", "m", Weekday.monday, "1")
    private val c = lesson("c", "m", Weekday.tuesday, "1")
    private val first = snapshot(listOf(a, lesson("b", "p", Weekday.monday, "2"), c), listOf(SchoolChange("x", today, SchoolChange.Kind.cancel, lessonID = "b")))
    private val id = SchoolSyncPlanner.timetableID("edupage", "school-a|class:c1")
    private fun sync(previous: SchoolSnapshot?, current: SchoolSnapshot, to: TabulaDatabase, replacing: EntityID<Timetable>? = null, confirmed: Boolean = false) =
        apply(DatabaseMutation.applySchoolSync(previous, current, replacing, confirmed), to)

    /**
     * The preview counts what the apply does, with the same `today`: a lesson that ended last week and is gone from the answer, and one the school
     * lists only for last week, take part in neither (without `today` the preview counted one removed and one added that the apply then left alone).
     */
    @Test fun thePreviewCountsWhatTheApplyDoesWithPastOnlyLessons() {
        fun lastWeek(id: String, subject: String) =
            lesson(id, subject, Weekday.monday, "2").copy(validity = LocalDateRange(today.adding(days = -14), today.adding(days = -7)))
        val first = snapshot(listOf(a, lastWeek("old", "p")))
        val second = snapshot(listOf(a, lastWeek("late", "m")))
        val connected = apply(DatabaseMutation.applySchoolSync(null, first, today = today.adding(days = -14)), database)
        val counts = EduPageFlow.preview(second, first, connected, today)
        counts shouldBe SchoolSyncPlanner.plan(first, second, connected, id, confirmed = true, today).counts
        expect(counts[SchoolSyncKind.lessons]?.isEmpty != false)
        val applied = apply(DatabaseMutation.applySchoolSync(first, second, confirmed = true, today = today), connected)
        applied.lessons.count { !it.isDeleted } shouldBe connected.lessons.count { !it.isDeleted }
    }

    @Test fun addsAsANewActiveTimetableAndRefreshes() {
        val added = sync(null, first, database)
        added.settings.activeTimetableID shouldBe id
        added.timetables.first { it.id == id }.sortIndex shouldBe database.timetables.filter { !it.isDeleted }.maxOf { it.sortIndex } + 1
        added.lessons.count { it.timetableID == id && !it.isDeleted } shouldBe 3
        added.overrides.count { it.timetableID == id && !it.isDeleted } shouldBe 1
        // The user links a task to lesson b; the school then drops b: the lesson, its change and the link go.
        val lessonB = SchoolSyncPlanner.id<Lesson>("lesson", "b", "edupage", "school-a|class:c1")
        val task = TaskItem(newID(), EditorEntities.placeholderMeta, "Bring ruler", timetableID = id, linkedLesson = LessonLink(lessonB, today))
        val linked = apply(DatabaseMutation.upsert(task), added)
        val second = snapshot(listOf(a, c))
        val refreshed = sync(first, second, linked)
        refreshed.lessons.first { it.id == lessonB }.isDeleted shouldBe true
        refreshed.overrides.count { it.timetableID == id && !it.isDeleted } shouldBe 0
        refreshed.tasks.first { it.id == task.id }.linkedLesson shouldBe null
        refreshed.settings.activeTimetableID shouldBe id
        // Nothing changed: the same answer again is a no-op.
        sync(second, second, refreshed) shouldBe refreshed
    }

    @Test fun replacesTheCurrentTimetable() {
        val old = database.timetables.first { !it.isDeleted }
        val replaced = sync(null, first, database, replacing = old.id)
        replaced.timetables.first { it.id == old.id }.isDeleted shouldBe true
        replaced.timetables.first { it.id == id }.sortIndex shouldBe old.sortIndex
        replaced.settings.activeTimetableID shouldBe id
        val unknown = UUID.fromString("00000000-0000-4000-8000-000000000001")
        failsWith(MutationError.NotFound(EntityType.timetable, unknown)) { sync(null, first, database, replacing = EntityID(unknown)) }
    }

    @Test fun removedGradesAndHomeworkKeepNoText() {
        val full = first.copy(
            grades = SchoolPart(listOf(SchoolGrade("g", "m", "CANARY-grade", 100, date = today))),
            tasks = SchoolPart(listOf(SchoolTask("h", "m", "CANARY-task", TaskKind.homework, today, "CANARY-notes"))),
            exams = SchoolPart(listOf(SchoolExam("e", "m", "CANARY-exam", ExamKind.test, today))),
        )
        val added = sync(null, full, database)
        expect("CANARY" in String(added.encoded()))
        val removed = sync(
            full, full.copy(grades = SchoolPart(emptyList()), tasks = SchoolPart(emptyList()), exams = SchoolPart(emptyList())), added, confirmed = true,
        )
        expect("CANARY" !in String(removed.encoded()))
        expect(removed.grades.any { it.isDeleted } && removed.tasks.any { it.isDeleted && it.title.isEmpty() })
    }

    @Test fun replacingTheSyncedTimetableIsARefresh() {
        val added = sync(null, first, database)
        sync(first, first, added, replacing = id) shouldBe added
    }

    @Test fun replacingMovesGradesAbsencesAndHomeworkBySubjectName() {
        // The old timetable has "Maths" (moves) and "History" (no namesake: its grade and absence would go).
        val old = database.timetables.first { !it.isDeleted }.id
        val meta = EditorEntities.placeholderMeta
        val maths = Subject(newID(), meta, old, " maths ", color = ColorValue.of("#112233")!!)
        val history = Subject(newID(), meta, old, "History", color = ColorValue.of("#445566")!!)
        val typed = Grade(newID(), meta, old, maths.id, "Typed", 100, date = today)
        val gone = Grade(newID(), meta, old, history.id, "Gone", 200, date = today)
        val lesson = database.lessons.first { !it.isDeleted && it.timetableID == old }
        val absence = Absence(meta = meta, timetableID = old, lessonID = lesson.id, date = today, subjectID = maths.id)
        val task = TaskItem(newID(), meta, "Revise", subjectID = maths.id, timetableID = old)
        val db = apply(DatabaseMutation.batch(listOf(maths, history, typed, gone, absence, task).map { DatabaseMutation.upsert(it) }), database)
        schoolSyncReplaceImpact(first, old, db).grades shouldBe db.grades.count { !it.isDeleted && it.timetableID == old && it.subjectID != maths.id }
        val replaced = sync(null, first, db, replacing = old)
        val newMaths = replaced.subjects.first { it.timetableID == id && it.name == "Maths" }.id
        replaced.grades.first { it.id == typed.id }.let { Triple(it.timetableID, it.subjectID, it.isDeleted) } shouldBe Triple(id, newMaths, false)
        replaced.grades.first { it.id == gone.id }.isDeleted shouldBe true
        replaced.absences.first { it.id == absence.id }.let { Triple(it.timetableID, it.subjectID, it.isDeleted) } shouldBe Triple(id, newMaths, false)
        replaced.tasks.first { it.id == task.id }.let { it.timetableID to it.subjectID } shouldBe (id to newMaths)
    }

    @Test fun suspiciousAnswersAreRefusedUntilConfirmed() {
        val added = sync(null, first, database)
        val empty = snapshot(emptyList())
        failsWith(MutationError.SchoolSync(SchoolSyncError.SuspiciousAnswer)) { sync(first, empty, added) }
        sync(first, empty, added, confirmed = true).lessons.count { it.timetableID == id && !it.isDeleted } shouldBe 0
        failsWith(MutationError.SchoolSync(SchoolSyncError.NoLessons)) { sync(null, empty, database) }
    }
}

class SchoolSyncOwnTimetableMutationTests {
    /**
     * Grades and exams go into the student's own timetable, onto the subject of the same name; the timetable, its lessons and the student's subjects
     * stay as they are; an answer with a timetable is refused.
     */
    @Test fun gradesGoIntoTheOwnTimetable() {
        val database = SampleScenarios.secondary().database
        val own = database.settings.activeTimetableID!!
        val mine = database.subjects.first { it.timetableID == own && !it.isDeleted }
        val current = SchoolSnapshot(
            "mais", "truni|c1|student", "MAIS", listOf(SchoolSubject("code:X/1", mine.name.uppercase()), SchoolSubject("code:X/2", "Úplne nový predmet")),
            grades = SchoolPart(listOf(SchoolGrade("g1", "code:X/1", "B", 150, 500, today), SchoolGrade("g2", "code:X/2", "A", 100, 300, today)), LocalDateRange(today, today)),
        )
        fun sync(snapshot: SchoolSnapshot) = apply(DatabaseMutation.applySchoolSyncInto(own, null, snapshot), database)
        val after = sync(current)
        val grade = after.grades.single { it.id == SchoolSyncPlanner.id<Grade>("grade", "g1", "mais", "truni|c1|student") }
        (grade.subjectID to grade.timetableID) shouldBe (mine.id to own)
        after.subjects.first { it.id == mine.id } shouldBe mine
        after.timetables shouldBe database.timetables
        after.lessons shouldBe database.lessons
        after.subjects.count { !it.isDeleted } shouldBe database.subjects.count { !it.isDeleted } + 1
        failsWith(MutationError.SchoolSync(SchoolSyncError.OwnTimetable)) {
            sync(current.copy(timetable = SchoolTimetable(emptyList(), Weekday.workweek, lessons = emptyList())))
        }
    }
}

class EduPageFlowTests {
    private fun connected(school: String) = EduPageFlow().withSchoolInput(school).submitSchool().flow

    @Test fun publishedSchoolToPreview() {
        val refused = EduPageFlow().withSchoolInput("not a school!").submitSchool()
        refused.requests to refused.flow.error shouldBe (emptyList<EduPageRequest>() to EduPageError.InvalidSchool)
        val page = refused.flow.withSchoolInput("school-a.edupage.org").submitSchool()
        page.requests to page.flow.error shouldBe (listOf(EduPageRequest.timetablePage) to null)
        page.flow.listRequest(today) shouldBe EduPageRequest.timetableList(2026)
        val list = page.flow.receivedList(fixture("school-a-list"), today)
        list.requests shouldBe listOf(EduPageRequest.timetable("280"))
        var flow = list.flow.receivedTimetable(fixture("school-a-tt"))
        flow.step shouldBe Step.ChooseClass
        flow.classes.map { it.name } shouldBe listOf("1.A", "1.B")
        flow.withClassSearch("b").classes.map { it.name } shouldBe listOf("1.B")
        flow = flow.chooseClass("c1")
        flow.step shouldBe Step.ChooseGroups
        flow.divisions.size shouldBe 5
        flow = flow.divisions.fold(flow) { current, division -> current.setGroup(division.groups[0].id, division) }
        flow = flow.setGroup(null, flow.divisions[2]) // "None" in one division
        flow.group(flow.divisions[2]) shouldBe null
        flow.group(flow.divisions[0]) shouldBe flow.divisions[0].groups[0].id
        val confirmed = flow.confirmGroups(today)
        confirmed.requests to confirmed.flow.step shouldBe (emptyList<EduPageRequest>() to Step.Preview)
        flow = confirmed.flow
        flow.datedRequests(today).size shouldBe 2 // 14–20 and 21–27 December
        val (snapshot, leftOut) = flow.snapshot(today, listOf(fixture("school-a-cur")))
        expect(leftOut.unplaced == 0 && snapshot.changes!!.items.isNotEmpty())
        flow.selection!!.let { it.className to it.groups["1.skupina|2.skupina"] } shouldBe ("1.A" to "1.skupina")
        // A week that could not be read: no changes this time (nothing is deleted for days that were not read).
        val (partial, partialLeft) = flow.snapshot(today, listOf(fixture("school-a-cur"), "<html>".toByteArray()))
        partial.changes shouldBe null
        partialLeft.unreadableChanges shouldBe 1
        EduPageFlow.preview(snapshot, database = SampleScenarios.secondary().database, today = today)[SchoolSyncKind.lessons]?.added shouldBe snapshot.timetable?.lessons?.size
    }

    /**
     * A later read whose chosen group is gone asks for the groups again (never silently fewer lessons); equal group names in two divisions are kept
     * apart by the division key.
     */
    @Test fun goneGroupsAreAskedAgain() {
        val answer = fixture("school-a-tt")
        var flow = connected("school-a").receivedList(fixture("school-a-list"), today).flow.receivedTimetable(answer).chooseClass("c1")
        val first = flow.divisions[0]
        flow = flow.setGroup(first.groups[0].id, first)
        flow.group(first) shouldBe first.groups[0].id
        flow.group(flow.divisions[1]) shouldBe null
        flow.receivedTimetable(answer).selection shouldBe flow.selection
        flow = flow.receivedTimetable(String(answer).replace("\"1.skupina\"", "\"Group I\"").toByteArray())
        Triple(flow.step, flow.error, flow.selection?.groups) shouldBe Triple(Step.ChooseGroups, EduPageError.GroupsChanged, emptyMap())
    }

    @Test fun privateAndNothingPublished() {
        connected("school-b").receivedList(fixture("private-list"), today).let { it.requests to it.flow.step } shouldBe (emptyList<EduPageRequest>() to Step.SignInRequired)
        val hidden = connected("school-c").receivedList(fixture("hidden-list"), today)
        hidden.requests to hidden.flow.step shouldBe (emptyList<EduPageRequest>() to Step.NothingPublished)
        hidden.flow.receivedList("<html>".toByteArray(), today).let { it.requests to it.flow.error } shouldBe (emptyList<EduPageRequest>() to EduPageError.Unreadable)
    }

    @Test fun weekCycleIsDetectedOrAsked() {
        val base = """{"r":{"dbiAccessorRes":{"tables":[
            {"id":"periods","data_rows":[{"period":"1","starttime":"08:00","endtime":"08:45"}]},
            {"id":"weeks","data_rows":[{"id":"0","name":"Week A","short":"A"},{"id":"1","name":"Week B","short":"B"}]},
            {"id":"classes","data_rows":[{"id":"7","name":"2.B"}]},
            {"id":"subjects","data_rows":[{"id":"m","name":"Maths"},{"id":"p","name":"Physics"}]},
            {"id":"lessons","data_rows":[{"id":"L1","subjectid":"m","classids":["7"]},{"id":"L2","subjectid":"p","classids":["7"]}]},
            {"id":"cards","data_rows":[{"id":"a","lessonid":"L1","period":"1","days":"1","weeks":"10"},{"id":"b","lessonid":"L2","period":"1","days":"1","weeks":"01"}]}
        ]}}}"""
        val list = """{"r":{"current":{"allow":true},"regular":{"default_num":"1","timetables":[{"tt_num":"1","hidden":false}]}}}"""
        val flow = connected("school-d").receivedList(list.toByteArray(), today).flow.receivedTimetable(base.toByteArray()).chooseClass("7")
        flow.step shouldBe Step.Preview
        flow.confirmGroups(today).requests.size shouldBe 2
        val monday = """{"r":{"ttitems":[{"type":"card","date":"2026-12-14","uniperiod":"1","subjectid":"p","classids":["7"]}]}}"""
        val found = flow.receivedDated(listOf(monday.toByteArray()), today)
        found.step to found.selection?.weekAnchor shouldBe (Step.Preview to EduPageBase.WeekAnchor(today, 2))
        // Nothing dated: the user is asked, and answers.
        val asked = flow.receivedDated(emptyList(), today)
        asked.step to asked.weekNames shouldBe (Step.ChooseWeek to listOf("A", "B"))
        val answered = asked.chooseWeek(1, containing = today)
        answered.step shouldBe Step.Preview
        answered.snapshot(today).snapshot.timetable?.weekCycle?.anchorWeek shouldBe 1
    }

    @Test fun signInWithSecondFactorAndParts() {
        val login = EduPageFlow().withSchoolInput("school-a").startSignIn().signIn("pupil", EduPageSecret("CANARY-password-1"))
        login.requests.map { it.path } to login.flow.step shouldBe (listOf("/login/mauth") to Step.SignIn)
        var flow = login.flow.receivedLogin(
            """{"users":[{"userid":"Student1","edupage":"school-a","esid":"s1","typ":"Student","need2fa":"1"},{"userid":"Student2","edupage":"school-b","esid":"s2","typ":"Student"}]}"""
                .toByteArray(),
        )
        flow.step to flow.accounts.size shouldBe (Step.ChooseAccount to 2)
        flow = flow.chooseAccount(flow.accounts[0])
        expect(flow.step is Step.SecondFactor)
        flow = flow.receivedSecondFactorPage("""<script>var props = {"deviceNames":["Phone"],"email":"p***@x.sk"};</script>""".toByteArray())
        flow.step shouldBe Step.SecondFactor(EduPageSignIn.SecondFactor(listOf("Phone"), "p***@x.sk"))
        flow.receivedPoll("""{"status":"wait"}""".toByteArray()).requests shouldBe emptyList()
        flow.receivedPoll("""{"status":"ok","data":"sec"}""".toByteArray()).requests shouldBe listOf(EduPageRequest.twoFactorComplete(EduPageSecret("sec")))
        flow = flow.receivedSecondFactorDone("""{"status":"ok","session":"CANARY-session-9"}""".toByteArray())
        Triple(flow.step, flow.session?.value, flow.parts) shouldBe Triple(Step.ChooseParts, "CANARY-session-9", EduPageFlow.Part.entries.toSet())
        // S12: neither the session nor the password shows when the flow or the account is printed or encoded.
        listOf(flow, login, EduPageFlow.Next(flow, login.requests), flow.account, Fixture.json(flow.account!!)).filter { "CANARY" in "$it" } shouldBe emptyList()
        flow = flow.withParts(setOf(EduPageFlow.Part.grades, EduPageFlow.Part.homework))
        flow.confirmParts(today).map { it.path } shouldBe
            listOf("/znamky/?barNoSkin=1&nadobdobie=P1", "/znamky/?barNoSkin=1&nadobdobie=P2", "/exam/?datefrom=2026-11-14&dateto=2027-04-13")
        val grades = """znamkyStudentViewer({"predmety":{"m":{"p_meno":"Maths"}},"vsetkyUdalosti":{"edupage":{"e":{"p_typ_udalosti":"1"}}},"vsetkyZnamky":[{"znamkaid":"1","data":"2","datum":"2026-12-01","predmetid":"m","udalostid":"e"}]})"""
        val homework = """homeworklist({"homeworks":[{"homeworkid":"h","typ":"hw","name":"Read","predmetid":"m","predmet_meno":"Maths","dateto":"2026-12-20"},{"homeworkid":"t","typ":"test","name":"Test","dateto":"2026-12-21"}]})"""
        val (snapshot, leftOut) = flow.adding(listOf(grades.toByteArray()), homework.toByteArray(), SchoolSnapshot("edupage", "school-a|class:c1", "1.A"), today)
        Triple(leftOut, snapshot.grades?.items?.size, snapshot.tasks?.items?.size) shouldBe Triple(0, 1, 1)
        snapshot.exams shouldBe null // not asked for
        snapshot.subjects.map { it.name } shouldBe listOf("Maths")
        flow.receivedLogin("""{"users":[],"needEdupage":true}""".toByteArray()).error shouldBe EduPageError.WrongName
    }
}

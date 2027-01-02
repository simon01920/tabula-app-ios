package sk.simondev.tabula.logic.schoolsync

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.logic.newID
import sk.simondev.tabula.logic.editors.EditorEntities
import sk.simondev.tabula.logic.editors.TimetableManagement
import sk.simondev.tabula.logic.samples.SampleScenarios
import sk.simondev.tabula.logic.samples.secondary
import sk.simondev.tabula.logic.state.DatabaseMutation

/**
 * Delete Lessons / Delete Data of a school connection, and connecting again: what the user put on a lesson stays in the past, the rest of the school goes
 * completely, and only a timetable deleted as a whole comes back. For EduPage ("edupage", lessons without dates) and calendar links ("ics", dated runs).
 */
class SchoolDeleteTests {
    private val start = date("2027-01-04")
    private val today = date("2027-01-27")
    private val nextWeek = date("2027-02-01")

    private inner class School(val source: String) {
        val scope = "scope"
        private val isDated = source == "ics"
        fun lesson(name: String, day: Weekday = Weekday.monday, period: Int = 0, from: LocalDate = start) = SchoolLesson(
            "$name|$day", name, day, start = time("08:00").adding(period * 60), end = time("08:45").adding(period * 60),
            validity = if (isDated) LocalDateRange(from, date("2027-06-30")) else null,
        )
        fun snapshot(vararg lessons: SchoolLesson, changes: List<SchoolChange> = emptyList()) = SchoolSnapshot(
            source, scope, "1.A", lessons.map { it.subjectID }.distinct().map { SchoolSubject(it, it) },
            SchoolTimetable(emptyList(), Weekday.workweek, lessons = lessons.toList()), SchoolPart(changes),
        )
        val maths = lesson("Maths"); val physics = lesson("Physics", period = 1); val art = lesson("Art", Weekday.tuesday)
        val all = snapshot(maths, physics, art)
        val timetable = SchoolSyncPlanner.timetableID(source, scope)
        fun connected() = apply(DatabaseMutation.applySchoolSync(null, all, confirmed = true, today = start), SampleScenarios.secondary().database)
        fun id(lesson: SchoolLesson): EntityID<Lesson> = SchoolSyncPlanner.id("lesson", lesson.externalID, source, scope)
        fun TabulaDatabase.stored(lesson: SchoolLesson) = lessons.first { it.id == id(lesson) }
        fun TabulaDatabase.note(lesson: SchoolLesson) = apply(DatabaseMutation.upsert(stored(lesson).copy(notes = "mine")), this)
        fun TabulaDatabase.change(change: OverrideChange, on: LocalDate) =
            apply(DatabaseMutation.upsert(ScheduleOverride(newID(), EditorEntities.placeholderMeta, timetable, on, change)), this)
        fun TabulaDatabase.deleted(previous: SchoolSnapshot = all) = apply(DatabaseMutation.deleteSchoolData(previous, today), this)
        /** Connected with what the app passes: [known] is what the calendar reader recognised. */
        fun TabulaDatabase.connectedAgain(known: SchoolSnapshot? = null, current: SchoolSnapshot = all) =
            apply(DatabaseMutation.applySchoolSync(previousForConnecting(known, current, this, today), current, confirmed = true, today = today), this)
        /** Names of the live lessons that take place on a day of the week of [on], sorted. */
        fun TabulaDatabase.week(on: LocalDate) = live().filter { lesson ->
            val range = (lesson.validity as? LessonValidity.Range)?.range
            val day = on.adding(days = (lesson.occurrence.day as DayKey.Weekday).weekday.rawValue - on.weekday.rawValue)
            range == null || day in range
        }.map { lesson -> subjects.first { it.id == lesson.subjectID }.name }.sorted()
        fun TabulaDatabase.live() = lessons.filter { !it.isDeleted && it.timetableID == timetable }
        fun TabulaDatabase.changes() = overrides.filter { !it.isDeleted && it.timetableID == timetable }
    }

    private fun everySchool(test: School.() -> Unit) { for (source in listOf("edupage", "ics")) School(source).test() }

    @Test fun untouchedLessonsGoCompletely() = everySchool {
        // An answer in between dropped Physics: it only ended, and the last answer does not know it.
        val fewer = snapshot(maths, art, changes = listOf(SchoolChange("x", date("2027-01-11"), SchoolChange.Kind.cancel, lessonID = maths.externalID)))
        val older = apply(DatabaseMutation.applySchoolSync(all, fewer, confirmed = true, today = date("2027-01-20")), connected())
        older.week(start) shouldBe listOf("Art", "Maths", "Physics")
        val own = apply(DatabaseMutation.upsert(older.stored(maths).copy(id = newID())), older)
        own.deleted(fewer).let { db -> expect(db.live().size == 1 && db.live()[0].id.uuid.version() == 4 && db.changes().isEmpty()) }
    }

    /** A note on a lesson of the past: the past with the note stays, nothing in the coming weeks. */
    @Test fun aLessonWithANoteEndsYesterday() = everySchool {
        val db = connected().note(maths).deleted()
        expect(db.week(start) == listOf("Maths") && db.week(nextWeek).isEmpty())
        db.stored(maths).let { expect(it.notes == "mine" && (it.validity as LessonValidity.Range).range.end == today.adding(days = -1)) }
        expect(db.subjects.any { !it.isDeleted && it.timetableID == timetable && it.name == "Maths" })
        db.subjects.count { !it.isDeleted && it.timetableID == timetable } shouldBe 1
        // A bring list counts the same; empty ones do not.
        connected().let { apply(DatabaseMutation.upsert(it.stored(art).copy(bringList = listOf("brush"))), it) }.deleted().week(start) shouldBe listOf("Art")
        connected().let { apply(DatabaseMutation.upsert(it.stored(art).copy(notes = "")), it) }.deleted().live() shouldBe emptyList()
    }

    /** An own change next week: the lesson's past stays, the change goes with the coming weeks. One in the past stays. */
    @Test fun anOwnDayChangeKeepsOnlyThePast() = everySchool {
        for (change in listOf(OverrideChange.CancelLesson(id(maths)), OverrideChange.ModifyLesson(id(maths), LessonPatch(room = "9")))) {
            val next = connected().change(change, nextWeek).deleted()
            expect(next.week(start) == listOf("Maths") && next.week(nextWeek).isEmpty() && next.changes().isEmpty())
            val past = connected().change(change, date("2027-01-11")).deleted()
            expect(past.week(start) == listOf("Maths") && past.changes().map { it.date } == listOf(date("2027-01-11")))
        }
        // A whole day the user cancelled, and a lesson they added for one day, are their own.
        val own = connected().change(OverrideChange.CancelDay("trip"), nextWeek).deleted()
        expect(own.live().isEmpty() && own.changes().size == 1)
    }

    /** The school's own changes in the past of a lesson that stays are part of that past. */
    @Test fun aKeptPastKeepsTheSchoolsChanges() = everySchool {
        val days = listOf("2027-01-11", "2027-02-01").map(::date)
        val changed = snapshot(maths, physics, art, changes = days.flatMap { day ->
            listOf(SchoolChange("m$day", day, SchoolChange.Kind.cancel, lessonID = maths.externalID), SchoolChange("p$day", day, SchoolChange.Kind.cancel, lessonID = physics.externalID))
        })
        val db = apply(DatabaseMutation.applySchoolSync(all, changed, confirmed = true, today = start), connected().note(maths))
        db.changes().size shouldBe 4
        db.deleted(changed).changes().map { it.date } shouldBe listOf(days[0])
    }

    @Test fun aTouchedLessonThatHasNotStartedGoes() {
        School("ics").run {
            val later = lesson("Later", from = nextWeek)
            val current = snapshot(maths, later)
            val db = apply(DatabaseMutation.applySchoolSync(all, current, confirmed = true, today = start), connected())
            db.note(later).deleted(current).live() shouldBe emptyList()
        }
    }

    /** Connected again after Delete: everything is back from today on, also beside a lesson that stayed for its note. */
    @Test fun connectingAgainAfterDeleteBringsEverythingBack() = everySchool {
        for (known in listOf(null, all.copy(timetable = all.timetable!!.copy(lessons = listOf(maths))))) {   // the reader may recognise the one that stayed
            val db = connected().note(maths).deleted().connectedAgain(known)
            expect(db.week(nextWeek) == listOf("Art", "Maths", "Physics") && db.week(start) == listOf("Maths"), "$source ${db.week(nextWeek)} ${db.week(start)}")
            expect(db.live().size == 4 && db.stored(maths).notes == "mine")
            // And once more: nothing is doubled.
            db.deleted().connectedAgain().week(nextWeek) shouldBe listOf("Art", "Maths", "Physics")
        }
    }

    /** A lesson deleted by hand while connected stays deleted on a refresh; after Delete, connecting again brings it back with the rest. */
    @Test fun connectingAgainAfterDeleteBringsTheLessonsBack() = everySchool {
        val byHand = connected().let { apply(TimetableManagement.deleteLessonMutation(id(physics), it), it) }
        val refreshed = apply(DatabaseMutation.applySchoolSync(all, all, today = today), byHand)
        refreshed.week(nextWeek) shouldBe listOf("Art", "Maths")
        val deleted = refreshed.deleted()
        deleted.live() shouldBe emptyList()
        val back = deleted.connectedAgain()
        back.week(nextWeek) shouldBe listOf("Art", "Maths", "Physics")
        previousForConnecting(all, all, back, today) shouldBe all   // known to this phone (the usual refresh): nothing changes
    }

    /** What stayed because the user changed it is not written over when the class is connected again. */
    @Test fun connectingAgainKeepsTheUsersGrades() = School("edupage").run {
        val graded = all.copy(grades = SchoolPart(listOf("a", "b").map { SchoolGrade(it, "Maths", "Test $it", 100, date = start) }))
        val db = apply(DatabaseMutation.applySchoolSync(all, graded, today = start), connected())
        val touched = apply(DatabaseMutation.upsert(db.grades.first { it.title == "Test a" }.copy(weightHundredths = 300)), db)
        fun TabulaDatabase.tests() = grades.filter { !it.isDeleted && it.title.startsWith("Test") }.map { "${it.title} ${it.weightHundredths}" }.sorted()
        val deleted = touched.deleted(graded)
        deleted.tests() shouldBe listOf("Test a 300")
        deleted.connectedAgain(current = graded).tests() shouldBe listOf("Test a 300", "Test b 100")
    }

    /** A second phone attaches to a timetable that is connected elsewhere, or Keep and connect again: the one lesson the user deleted stays deleted. */
    @Test fun oneLessonDeletedByHandStaysDeleted() = everySchool {
        val db = connected().let { apply(TimetableManagement.deleteLessonMutation(id(physics), it), it) }
        for (known in listOf(null, all)) for (start in listOf(db, db.note(maths), db.note(maths).note(art))) {
            val again = start.connectedAgain(known)
            expect(again.week(nextWeek) == listOf("Art", "Maths") && again.stored(physics).isDeleted, "$source ${again.week(nextWeek)}")
            // And the refreshes after it.
            apply(DatabaseMutation.applySchoolSync(all, all, today = today), again).week(nextWeek) shouldBe listOf("Art", "Maths")
        }
    }
}

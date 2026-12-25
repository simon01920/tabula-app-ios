package sk.simondev.tabula.logic.onboarding

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.*
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.core.theme.*
import sk.simondev.tabula.logic.*
import sk.simondev.tabula.logic.attachments.*
import sk.simondev.tabula.logic.components.*
import sk.simondev.tabula.logic.editors.*
import sk.simondev.tabula.logic.exams.*
import sk.simondev.tabula.logic.formatting.*
import sk.simondev.tabula.logic.launch.*
import sk.simondev.tabula.logic.onboarding.*
import sk.simondev.tabula.logic.reminders.*
import sk.simondev.tabula.logic.routing.*
import sk.simondev.tabula.logic.samples.*
import sk.simondev.tabula.logic.settings.*
import sk.simondev.tabula.logic.state.*
import sk.simondev.tabula.logic.tasks.*
import sk.simondev.tabula.logic.theme.*
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

private val today = SampleScenarios.today // Tuesday, ISO week 42 (even)
private val names = OnboardingNames("School", "Bells", "Semester")
private val reference = SampleScenarios.referenceNow
private fun draft(profile: UserProfile = UserProfile.secondary, on: LocalDate = today) = OnboardingDraft.new(on, profile)
private val secondary = draft()
private fun build(draft: OnboardingDraft, firstWeekday: Weekday = Weekday.monday) =
    draft.makeDatabase(names, firstWeekday, { it.key }, SequentialIDGenerator(0xB1), HybridLogicalClock(0xB1uL), reference)
private fun errors(database: TabulaDatabase) = database.validate().filter { it.severity == ValidationIssue.Severity.error }
private fun OnboardingDraft.scheme() = rotationScheme(Weekday.monday)

class OnboardingDraftTests {
    @Test fun fourStepsInOrder() {
        OnboardingStep.entries.toList() shouldBe listOf(OnboardingStep.schoolType, OnboardingStep.start, OnboardingStep.week, OnboardingStep.times)
        expect(OnboardingStep.count == 4 && OnboardingStep.schoolType.previous == null && OnboardingStep.times.next == null)
        OnboardingStep.start.next shouldBe OnboardingStep.week
        OnboardingStep.schoolType.path shouldBe emptyList()
        OnboardingStep.times.path shouldBe OnboardingStep.entries.drop(1)
        StartChoice.entries.toList() shouldBe listOf(StartChoice.blank, StartChoice.sample)
        OnboardingDraft.new(today).start shouldBe StartChoice.blank // never the sample by default
    }

    @Test fun profileDefaults() {
        expect(secondary.timeKind == TimeStructureKind.bellSchedule && secondary.lessonMinutes == 45 && secondary.lessonCount == 8)
        expect(secondary.firstStartMinutes == 480 && secondary.enabledDays == Weekday.workweek && !secondary.termEnabled)
        secondary.availableRotations shouldBe RotationChoice.entries.toList()
        val elementary = draft(UserProfile.elementary)
        elementary.availableRotations shouldBe listOf(RotationChoice.none, RotationChoice.alternatingWeeks, RotationChoice.alternatingDays)
        elementary.lessonCount shouldBe 6
        val university = draft(UserProfile.university)
        expect(university.timeStructure == TimeStructureChoice.FreeForm(90) && university.termEnabled)
        university.preset.terminology shouldBe ProfilePreset.Terminology.classLecture
        val other = draft(UserProfile.other)
        expect(other.timeKind == TimeStructureKind.bellSchedule && other.bellTemplate.count == BellScheduleTemplate.secondary.count)
    }

    @Test fun visibleFieldsAndReminderRulesAreDerivedFromTheProfile() {
        for (profile in UserProfile.knownValues) {
            val draft = draft(profile)
            val preset = ProfilePreset.of(profile)
            expect(draft.visibleFields == preset.visibleFields && draft.visibleFields.containsAll(listOf(LessonField.room, LessonField.teacher)), profile)
            draft.answers(names, Weekday.monday).enabledReminderTargets shouldBe null
            val rules = build(draft).reminderRules
            rules.map { it.target to it.isEnabled } shouldBe preset.reminderRules.map { it.target to it.isEnabled }
            for (target in listOf(ReminderTarget.homework, ReminderTarget.exam)) expect(rules.first { it.target == target }.isEnabled, profile)
            expect(rules.none { it.tier == DeliveryTier.alarm }, profile)
        }
        expect(draft(UserProfile.university).visibleFields.containsAll(listOf(LessonField.building, LessonField.lessonType)))
        expect(LessonField.building !in secondary.visibleFields)
        build(draft(UserProfile.other)).timetables[0].fieldVisibility.visibleFields shouldBe setOf(LessonField.room, LessonField.teacher)
    }

    @Test fun reselectingKeepsEditsButChangingProfileResets() {
        val edited = secondary.copy(lessonCount = 4).with(Weekday.saturday, true)
        edited.selecting(UserProfile.secondary) shouldBe edited
        val changed = edited.selecting(UserProfile.university)
        expect(changed.timeKind == TimeStructureKind.freeForm && changed.enabledDays == Weekday.workweek)
    }

    @Test fun schoolTypeIsRequiredFirst() {
        val empty = OnboardingDraft.new(today)
        expect(empty.profile == null && !empty.canAdvance(OnboardingStep.schoolType) && !empty.canFinish(OnboardingStep.start))
        expect(secondary.canAdvance(OnboardingStep.schoolType) && secondary.canFinish(OnboardingStep.start))
    }

    @Test fun schoolDays() {
        OnboardingDraft.orderedWeekdays(Weekday.sunday) shouldBe listOf(Weekday.sunday) + Weekday.entries.filter { it != Weekday.sunday }
        build(secondary.with(Weekday.friday, false).with(Weekday.saturday, true)).timetables[0].enabledDays shouldBe
            setOf(Weekday.monday, Weekday.tuesday, Weekday.wednesday, Weekday.thursday, Weekday.saturday)
        expect(!Weekday.entries.fold(secondary) { draft, day -> draft.with(day, false) }.canAdvance(OnboardingStep.week)) // at least one
    }

    @Test fun alternatingWeeksAnchorOnThisWeek() {
        secondary.scheme() shouldBe RotationScheme.None
        val weeks = secondary.copy(rotation = RotationChoice.alternatingWeeks)
        for (chosen in 1..2) {
            val scheme = weeks.copy(currentCycleWeek = chosen).scheme()
            scheme shouldBe RotationScheme.WeekCycle(WeekCycle(2, WeekCycleAnchor.ReferenceWeek(today, chosen)))
            // Calendar odd / even weeks are an explicit option; this week keeps the chosen letter.
            val calendar = weeks.copy(currentCycleWeek = chosen, followsCalendarParity = true)
            for (rotation in listOf(scheme, calendar.scheme())) {
                val resolver = RotationResolver(rotation, Weekday.monday)
                listOf(0, 7).map { resolver.cycleWeek(today.adding(days = it)) } shouldBe listOf(chosen, 3 - chosen)
            }
            calendar.weekAIsOdd(Weekday.monday) shouldBe (chosen == 2) // week 42 is even
            (calendar.scheme() as RotationScheme.WeekCycle).cycle.anchor shouldBe WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.strict, 2 - chosen)
        }
        weeks.currentISOWeek(Weekday.monday).week shouldBe 42
        build(weeks, Weekday.sunday).timetables[0].rotationWeekStart shouldBe Weekday.sunday
    }

    @Test fun customCycleUsesTheChosenLengthAndWeek() {
        val custom = secondary.copy(rotation = RotationChoice.customCycle)
        custom.cycleWeekCount shouldBe 3
        custom.copy(customCycleLength = 4, currentCycleWeek = 3).scheme() shouldBe RotationScheme.WeekCycle(WeekCycle(4, WeekCycleAnchor.ReferenceWeek(today, 3)))
        (custom.copy(customCycleLength = 99).scheme() as RotationScheme.WeekCycle).cycle.length shouldBe 6
        val outOfRange = custom.copy(currentCycleWeek = 5)
        outOfRange.effectiveCycleWeek shouldBe 3
        outOfRange.copy(rotation = RotationChoice.alternatingWeeks).effectiveCycleWeek shouldBe 2
    }

    @Test fun alternatingDaysAnchorOnTheNextSchoolDayWithTheChosenDay() {
        val days = secondary.copy(rotation = RotationChoice.alternatingDays, currentCycleDay = 2)
        days.scheme() shouldBe RotationScheme.DayCycle(DayCycle(2, today, 2, Weekday.workweek, true))
        val weekend = draft(on = date("2026-10-17")).copy(rotation = RotationChoice.alternatingDays).with(Weekday.monday, false)
        val cycle = (weekend.scheme() as RotationScheme.DayCycle).cycle
        expect(cycle.anchorDate.weekday == Weekday.tuesday && Weekday.monday !in cycle.schoolDays)
    }

    @Test fun termDates() {
        val term = LocalDateRange(date("2026-09-21"), date("2027-01-31"))
        val database = build(draft(UserProfile.university).copy(rotation = RotationChoice.alternatingWeeks, termStart = term.start, termEnd = term.end))
        database.terms.map { it.name to it.range } shouldBe listOf("Semester" to term)
        expect(database.timetables[0].rotation is RotationScheme.WeekCycle)
        fun issue(days: Int, enabled: Boolean = true) = secondary.copy(termEnabled = enabled, termStart = today, termEnd = today.adding(days = days))
        listOf(issue(120), issue(-1), issue(0), issue(OnboardingDraft.maxTermDays), issue(-1, enabled = false)).map { it.termIssue } shouldBe
            listOf(null, TermIssue.endBeforeStart, null, TermIssue.tooLong, null)
        expect(!issue(-1).canAdvance(OnboardingStep.week) && issue(-1, enabled = false).canAdvance(OnboardingStep.week))
        issue(-5).answers(names, Weekday.monday).term shouldBe null
    }

    @Test fun lessonTimes() {
        secondary.bellPreview.take(3).map { it.start } shouldBe listOf("08:00", "08:55", "10:00").map(::time)
        val edited = secondary.copy(firstStartMinutes = 7 * 60 + 30, lessonMinutes = 50, lessonCount = 5, shortBreakMinutes = 5)
        edited.bellPreview.map { it.start }.take(2) shouldBe listOf("07:30", "08:25").map(::time)
        build(edited).bellSchedules.first().lessonPeriods.size shouldBe 5
        val late = secondary.copy(firstStartMinutes = 22 * 60, lessonCount = 14)
        expect(late.bellPreview.size < 14 && late.canAdvance(OnboardingStep.times))
        val tooLate = secondary.copy(firstStartMinutes = 23 * 60 + 59) // not even one lesson fits
        expect(!tooLate.canAdvance(OnboardingStep.times) && !tooLate.canFinish(OnboardingStep.times))
        val invalid = tooLate.copy(timeKind = TimeStructureKind.freeForm, freeFormMinutes = 0)
        expect(!invalid.canAdvance(OnboardingStep.times))
        invalid.withPresetTimes() shouldBe secondary // "I'll do this later"
    }

    @Test fun everyProfileAndPatternBuildsAValidDatabase() {
        for (profile in UserProfile.knownValues) for (rotation in RotationChoice.entries) for (start in StartChoice.entries) {
            val draft = draft(profile).copy(rotation = rotation, followsCalendarParity = rotation == RotationChoice.alternatingWeeks, start = start)
            val database = build(draft)
            errors(database) shouldBe emptyList()
            expect(database.settings.onboardingCompletedAt != null && database.timetables.size == 1, "$profile $rotation $start")
            expect(database.lessons.isEmpty() == (start == StartChoice.blank))
            build(draft) shouldBe database // deterministic
        }
    }
}

class OnboardingFinishTests {
    private fun finish(draft: OnboardingDraft, existing: TabulaDatabase?) =
        Store(existing ?: DatabaseMutation.emptyBase, 0xC0DE, reference).apply(draft.finishMutation(existing, names, Weekday.monday, { it.key }, reference))
    private val existing = SampleScenarios.secondary().database

    @Test fun emptyDatabaseIsReplaced() {
        expect(DatabaseMutation.emptyBase.hasNoEntities)
        for (stored in listOf(null, DatabaseMutation.emptyBase)) finish(secondary, stored).let { expect(it.timetables.size == 1 && it.settings.onboardingCompletedAt != null) }
    }

    @Test fun absenceAnswerIsStoredAsUserSet() {
        val university = draft(UserProfile.university)
        expect(finish(university, null).settings.absenceSettingsCustomized != true)
        val choice = university.shownAbsences.withTracked(false, LessonType.lecture).copy(defaultAllowance = 3)
        val chosen = university.copy(absences = choice)
        finish(chosen, null).settings.let { expect(it.absenceSettingsCustomized == true && it.absenceSettings == choice) }
        finish(chosen, existing).settings.absenceSettings shouldBe choice
        chosen.selecting(UserProfile.secondary).let { expect(it.absences == null && !it.shownAbsences.isEnabled) }
    }

    /** The user deleted the last timetable; tasks and exams remain and must survive. */
    @Test fun existingTasksExamsAndTimetablesSurvive() {
        val left = Store(existing).apply(DatabaseMutation.delete(existing.timetables[0].id))
        val result = finish(draft(UserProfile.university).copy(start = StartChoice.sample), left)
        expect(result.tasks.containsAll(left.tasks) && result.exams.containsAll(left.exams) && result.timetables.containsAll(left.timetables))
        result.tasks.size shouldBe left.tasks.size + 1
        val live = result.timetables.single { !it.isDeleted }
        listOf(result.settings.activeTimetableID, result.settings.onboardingCompletedAt, result.settings.profile) shouldBe listOf(live.id, reference, UserProfile.university)
        errors(result) shouldBe emptyList()
    }

    @Test fun secondTimetableIsAppendedAndSampleIdsAreFresh() {
        val result = finish(secondary.copy(start = StartChoice.sample), existing)
        val added = result.timetables.single { new -> existing.timetables.none { it.id == new.id } }
        expect(added.sortIndex > existing.timetables.maxOf { it.sortIndex })
        expect(result.lessons.size > existing.lessons.size && result.lessons.containsAll(existing.lessons))
        result.reminderRules shouldBe existing.reminderRules // not duplicated
    }
}

/** "Just look around" → "Remove" deletes only the sample timetable with its children and the sample task / exam. */
class SampleContentTests {
    private class World(val store: Store) {
        val id = store.database.settings.activeTimetableID!!
        val record = SampleContent.record(id, store.database)
        val database get() = store.database
        fun impact() = SampleContent.impact(record, database)
    }
    private fun lookAround(existing: TabulaDatabase? = null, profile: UserProfile = UserProfile.secondary): World {
        val draft = draft(profile).copy(start = StartChoice.sample, termEnabled = true)
        val store = Store(existing ?: DatabaseMutation.emptyBase, 0x5A, reference)
        store.apply(draft.finishMutation(existing, names, Weekday.monday, { it.key }, reference))
        return World(store)
    }

    @Test fun recordCoversTheSampleTimetableAndItsContent() {
        val world = lookAround()
        val database = world.database
        val children: List<SyncEntity> = database.lessons + database.subjects + database.bellSchedules + database.terms
        world.record.childIDs shouldBe children.map { it.id.uuid }.toSet()
        world.record.taskIDs shouldBe setOf(database.tasks.single().id.uuid)
        world.record.examIDs shouldBe setOf(database.exams.single().id.uuid)
        expect(SampleContent.isActive(world.record, database) && world.impact() == SampleContent.RemovalImpact())
    }

    @Test fun editsToSampleItemsAreCountedAndTheRecordRoundTrips() {
        val world = lookAround()
        expect(world.impact().keepsAllUserWork)
        world.store.apply(DatabaseMutation.upsert(world.database.subjects.first().copy(name = "My Maths")))
        world.store.apply(DatabaseMutation.upsert(world.database.tasks.first().copy(title = "Bring the compass")))
        world.impact() shouldBe SampleContent.RemovalImpact(changedByUser = 2)
        expect(!world.impact().keepsAllUserWork)
        TabulaJSON.decode(SampleContentRecord, TabulaJSON.encode(world.record)) shouldBe world.record
        val store = InMemoryOnboardingLocalStore()
        store.saveSample(world.record)
        store.savePendingProfile(UserProfile.university)
        expect(store.loadSample() == world.record && store.loadPendingProfile() == UserProfile.university)
    }

    @Test fun removalOnAFreshInstallKeepsSettingsAndRules() {
        val world = lookAround()
        val rules = world.database.reminderRules
        val after = world.store.apply(SampleContent.removalMutation(world.record, world.database)!!)
        val content: List<SyncEntity> = after.timetables + after.subjects + after.lessons + after.bellSchedules + after.terms + after.tasks + after.exams
        expect(content.all { it.isDeleted } && after.reminderRules == rules && errors(after).isEmpty())
        ShellPhase.derive(false, null, after) shouldBe ShellPhase.Onboarding // its finish then ADDS a timetable
        SampleContent.removalMutation(world.record, after) shouldBe null
    }

    @Test fun removalNeverTouchesUserCreatedEntities() {
        val existing = SampleScenarios.secondary().database
        val world = lookAround(existing, UserProfile.university)
        val subject = world.database.subjects.first { it.timetableID == world.id }
        val lesson = world.database.lessons.first { it.timetableID == world.id }
        val meta = EditorEntities.placeholderMeta
        val linkedTask = TaskItem(
            newID(), meta, "Mine, linked", subjectID = subject.id, timetableID = world.id, due = TaskDue.Date(today), linkedLesson = LessonLink(lesson.id, today),
        )
        val linkedExam = Exam(newID(), meta, world.id, subject.id, "My exam", ExamKind.test, today.adding(days = 3))
        val freeTask = TaskItem(newID(), meta, "Mine, free", TaskKind.todo)
        for (mutation in listOf(
            DatabaseMutation.upsert(linkedTask), DatabaseMutation.upsert(linkedExam), DatabaseMutation.upsert(freeTask), DatabaseMutation.upsert(lesson.copy(id = newID())),
        )) world.store.apply(mutation)
        val before = world.database
        world.impact() shouldBe SampleContent.RemovalImpact(addedByUser = 1, unlinkedItems = 2)
        val after = world.store.apply(SampleContent.removalMutation(world.record, before)!!)

        // Everything that existed before onboarding is unchanged.
        fun all(database: TabulaDatabase): List<SyncEntity> = database.run {
            timetables + subjects + lessons + tasks + exams + bellSchedules + terms + breaks + overrides
        }
        expect(all(after).containsAll(all(existing)) && after.reminderRules == before.reminderRules)
        val task = after.tasks.first { it.id == linkedTask.id }
        expect(!task.isDeleted && task.title == "Mine, linked" && task.subjectID == null && task.timetableID == null && task.linkedLesson == null)
        after.exams.first { it.id == linkedExam.id }.let { expect(!it.isDeleted && it.subjectID == null && it.timetableID == null) }
        after.tasks.first { it.id == freeTask.id } shouldBe before.tasks.first { it.id == freeTask.id }
        // The sample itself is gone, and the user's timetable is active again.
        expect(after.timetables.first { it.id == world.id }.isDeleted && after.subjects.filter { it.timetableID == world.id }.all { it.isDeleted })
        expect(after.lessons.filter { it.timetableID == world.id }.all { it.isDeleted })
        expect(after.tasks.single { it.id.uuid in world.record.taskIDs }.isDeleted && after.exams.single { it.id.uuid in world.record.examIDs }.isDeleted)
        after.settings.activeTimetableID shouldBe existing.timetables[0].id
        errors(after) shouldBe emptyList()
    }
}

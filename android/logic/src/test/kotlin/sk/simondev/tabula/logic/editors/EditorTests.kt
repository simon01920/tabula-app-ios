package sk.simondev.tabula.logic.editors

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

private val scenario = SampleScenarios.secondary()
private val database = scenario.database
private val timetable = scenario.timetable
private val later = date("2027-02-10")
private val anyLesson = database.lessons.first { !it.isDeleted }

private fun apply(mutation: DatabaseMutation, to: TabulaDatabase = database) = Store(to, 0xB3).apply(mutation)
private fun applyAll(mutations: List<DatabaseMutation>, to: TabulaDatabase = database) = mutations.fold(to) { current, mutation -> apply(mutation, current) }
private fun expectValid(database: TabulaDatabase) = database.validate().filter { it.severity == ValidationIssue.Severity.error } shouldBe emptyList()
private fun TabulaDatabase.noDanglingLinks() = expect(validate().none { it.code == ValidationIssue.Code.referencesDeletedEntity })
private fun visible(vararg names: String) = FieldVisibility(names.map(::LessonField).toSet())

class EditorBasicsTests {
    @Test fun everyFieldIsOfferedInEditors() {
        EditorFieldPolicy.editorFields shouldBe LessonField.knownValues
        fun expanded(texts: List<String>, type: LessonType? = null, bring: List<String> = emptyList()) = EditorFieldPolicy.moreDetailsStartsExpanded(texts, type, bring)
        listOf(expanded(listOf("", "  "), bring = listOf(" ")), expanded(listOf("", "301")), expanded(emptyList(), LessonType.lecture), expanded(emptyList(), bring = listOf("kit"))) shouldBe
            listOf(false, true, true, true)
    }

    @Test fun blankTextBecomesAbsent() {
        EditorText.trimmedOrNil("  \n") shouldBe null
        EditorText.trimmedOrNil(" 214 ") shouldBe "214"
        EditorText.cleanedList(listOf("a", " ", " b ")) shouldBe listOf("a", "b")
        EditorText.firstCharacter("🧪x") shouldBe "🧪"
        EditorText.firstCharacter("") shouldBe null
    }

    @Test fun dayChoicesFollowTheRotation() {
        DayChoices.keys(timetable, Weekday.monday) shouldBe Weekday.workweek.sorted().map(DayKey::Weekday)
        val cycle = timetable.copy(rotation = RotationScheme.DayCycle(DayCycle(3, LocalDate.earliest)))
        DayChoices.keys(cycle, Weekday.monday) shouldBe (1..3).map(DayKey::CycleDay)
        DayChoices.label(2, listOf("A", " ", "C")) shouldBe null
        DayChoices.label(3, listOf("A", " ", "C")) shouldBe "C"
    }

    @Test fun hintsShowFromTheStartErrorsAfterTheFirstEdit() {
        fun shown(severity: ValidationSeverity, edited: Boolean) = ValidationVisibility.isShown(severity, edited)
        expect(shown(ValidationSeverity.hint, false) && shown(ValidationSeverity.hint, true) && shown(ValidationSeverity.error, true))
        expect(!shown(ValidationSeverity.error, false))
        DayChangeDraft.Issue.entries.filter { it.severity == ValidationSeverity.error } shouldBe listOf(DayChangeDraft.Issue.noBellSchedule)
    }
}

class ApplyWarningsTests {
    private fun issue(severity: ValidationIssue.Severity, code: ValidationIssue.Code, type: EntityType = EntityType.lesson, value: String? = null) =
        ValidationIssue(severity, code, type, UUID.randomUUID(), value = value)
    private val warning = ValidationIssue.Severity.warning

    @Test fun periodLessonsInFreeFormFoldIntoOneCountedLine() {
        val period = issue(warning, ValidationIssue.Code.invalidValue, value = "freeForm")
        ApplyWarnings.lines(listOf(period, period, issue(ValidationIssue.Severity.info, ValidationIssue.Code.emptyScheduleDay, EntityType.timetable))) shouldBe
            listOf(ApplyWarningLine(ApplyWarnings.periodInFreeFormKey, null, 2, takesCount = true))
    }

    @Test fun otherWarningsUseTheValidationMessageAndEntityName() {
        val lines = ApplyWarnings.lines(
            listOf(issue(warning, ValidationIssue.Code.overlappingPeriods, EntityType.bellSchedule), issue(warning, ValidationIssue.Code.invalidValue, value = "7")),
        )
        lines.map { it.messageKey } shouldBe listOf("validation.overlappingPeriods", "validation.invalidValue")
        expect(lines.all { it.entityKey != null && !it.takesCount } && ApplyWarnings.lines(emptyList()).isEmpty())
    }

    @Test fun switchingPeriodLessonsToFreeFormWarnsInTheRealValidator() {
        val edited = apply(DatabaseMutation.upsert(timetable.copy(timeStructure = TimeStructure.FreeForm(50))))
        val line = ApplyWarnings.lines(edited.validate()).first { it.messageKey == ApplyWarnings.periodInFreeFormKey }
        expect(line.count >= TimetableDraft.periodLessonCount(edited.lessons, timetable.id))
    }
}

class LessonDraftTests {
    private fun new(context: NewLessonContext, subject: Subject? = null, id: EntityID<Lesson> = newID()) =
        LessonDraft.new(id, timetable, context, scenario.regularBell, subject, firstWeekday = Weekday.monday, today = later)
    private fun open(lesson: Lesson = anyLesson) = LessonDraft.of(lesson, later)

    @Test fun roundTripOfUnchangedDraftEqualsTheLesson() =
        open().makeLesson(timetable) shouldBe anyLesson.copy(bringList = EditorText.cleanedList(anyLesson.bringList))

    /** The school's online link has no row in the editor; saving keeps it. */
    @Test fun savingKeepsTheSchoolsLink() {
        val link = "https://meet.example/j/123"
        open(anyLesson.copy(link = link)).copy(room = "301").makeLesson(timetable)!!.link shouldBe link
    }

    /** The display setting shapes summaries only: a hidden field is still edited, and an untouched one keeps its value. */
    @Test fun fieldsHiddenInSummariesAreStillEdited() {
        val hidden = timetable.copy(fieldVisibility = visible("room"))
        val made = open(anyLesson.copy(teacher = "Mgr. X", notes = "keep me")).copy(teacher = "changed while hidden", room = "  301 ").makeLesson(hidden)!!
        listOf(made.teacher, made.notes, made.room) shouldBe listOf("changed while hidden", "keep me", "301")
        open().makeLesson(timetable.copy(fieldVisibility = visible())) shouldBe open().makeLesson(timetable.copy(fieldVisibility = FieldVisibility.all))
        expectValid(apply(DatabaseMutation.upsert(made)))
    }

    @Test fun blankFieldIsStoredAsAbsent() {
        val made = open().copy(room = "   ", bringList = listOf("", "  ")).makeLesson(timetable)!!
        expect(made.room == null && made.bringList.isEmpty())
    }

    @Test fun blockingIssues() {
        val draft = open()
        draft.copy(subjectID = null).let { it.issues shouldBe listOf(LessonDraft.Issue.noSubject); it.makeLesson(timetable) shouldBe null }
        draft.copy(validityMode = ValidityMode.terms, termIDs = emptySet()).issues shouldBe listOf(LessonDraft.Issue.noTerms)
        draft.copy(validityMode = ValidityMode.range, rangeEnd = draft.rangeStart.adding(days = -1)).issues shouldBe listOf(LessonDraft.Issue.emptyRange)
        val slot = draft.slot.withMode(SlotDraft.Mode.time, null)
        val inverted = draft.copy(slot = slot.copy(end = slot.start))
        inverted.slotIssues shouldBe listOf(SlotDraft.Issue.endBeforeStart)
        expect(!inverted.canSave)
    }

    /** Without a week cycle the stored A/B restriction is kept; with one the editor's choice wins. */
    @Test fun cycleWeeks() {
        fun weeks(choice: Set<Int>, rotation: RotationScheme = timetable.rotation, lesson: Lesson = anyLesson) =
            open(lesson).copy(cycleWeeks = choice).makeLesson(timetable.copy(rotation = rotation))!!.occurrence.cycleWeeks
        weeks(setOf(1)) shouldBe setOf(1)
        weeks(setOf(1, 2)) shouldBe null
        weeks(setOf(1), RotationScheme.None, anyLesson.copy(occurrence = anyLesson.occurrence.copy(cycleWeeks = null))) shouldBe null
        val weekB = anyLesson.copy(occurrence = anyLesson.occurrence.copy(cycleWeeks = setOf(2)))
        weeks(setOf(2), RotationScheme.None, weekB) shouldBe setOf(2)
        weeks(setOf(1, 2), RotationScheme.WeekCycle(WeekCycle(2, WeekCycleAnchor.ReferenceWeek(later, 1))), weekB) shouldBe null
    }

    @Test fun slotModeSwitchCarriesTimes() {
        val bell = scenario.regularBell
        val periods = SlotDraft.lessonPeriods(bell)
        val timed = SlotDraft.of(LessonSlot.Period(periods[1].id, 2)).withMode(SlotDraft.Mode.time, bell)
        (timed.start to timed.end) shouldBe (periods[1].start to periods[2].end)
        val back = timed.withMode(SlotDraft.Mode.period, bell)
        expect(back.periodID == periods[1].id && back.span == 1 && back.maxSpan(bell) == periods.size - 1)
    }

    @Test fun newLessonUsesContextAndSubjectDefaults() {
        val subject = database.subjects.first { it.defaultRoom != null }
        val period = SlotDraft.lessonPeriods(scenario.regularBell)[2]
        val wednesday = DayKey.Weekday(Weekday.wednesday)
        val id: EntityID<Lesson> = newID()
        val draft = new(NewLessonContext(day = wednesday, slot = LessonSlot.Period(period.id, 1)), subject, id)
        listOf(draft.day, draft.slot.periodID, draft.room, draft.building) shouldBe
            listOf(wednesday, period.id, subject.defaultRoom, subject.defaultBuilding.orEmpty())
        val made = draft.makeLesson(timetable)!!
        made.id shouldBe id
        val stored = apply(DatabaseMutation.upsert(made))
        expectValid(stored)
        expect(stored.lessons.any { it.id == id })
    }

    /** "New subject" from the lesson editor keeps the draft and fills only empty fields; an existing lesson gets no defaults at all. */
    @Test fun subjectCreatedFromTheLessonEditorKeepsTheDraft() {
        val subject = database.subjects.first().copy(id = newID(), defaultRoom = "B12", defaultTeacher = "Ing. Y")
        val draft = new(NewLessonContext(day = DayKey.Weekday(Weekday.thursday))).copy(room = "Lab 2", notes = "Bring goggles")
        val chosen = draft.selecting(subject)
        listOf(chosen.subjectID, chosen.room, chosen.teacher, chosen.notes, chosen.day, chosen.slot) shouldBe
            listOf(subject.id, "Lab 2", "Ing. Y", "Bring goggles", draft.day, draft.slot)
        expect(chosen.hasOptionalDetails)
        val existing = open().copy(teacher = "").selecting(subject)
        expect(existing.subjectID == subject.id && existing.teacher.isEmpty())
    }

    @Test fun conflictsAreReportedWithOtherSubjects() {
        val other = database.lessons.first { !it.isDeleted && it.occurrence.cycleWeeks == null }
        val clash = other.copy(id = newID(), subjectID = database.subjects.first { it.id != other.subjectID }.id)
        val name = database.subjects.first { it.id == other.subjectID }.name
        expect(LessonConflicts.conflicts(clash, database, scenario.context).any { name in it.otherSubjectNames })
        expect(LessonConflicts.conflicts(other, database, scenario.context).all { it.otherSubjectNames.isNotEmpty() }) // never lists itself
    }
}

class CycleWeekSelectionTests {
    private val logic = CycleWeekSelection
    private val every = CycleWeekSelection.Segment.EveryWeek
    private fun week(number: Int) = CycleWeekSelection.Segment.Week(number)

    @Test fun styleAndSegments() {
        listOf(1, 2, 4).map(logic::style) shouldBe listOf(null, CycleWeekSelection.Style.segmented, CycleWeekSelection.Style.list)
        logic.segments(2) shouldBe listOf(every, week(1), week(2))
        // Older builds could store "both weeks"; a week outside the cycle also means every week.
        listOf(setOf(), setOf(1), setOf(2), setOf(1, 2), setOf(3)).map { logic.segment(it, 2) } shouldBe listOf(every, week(1), week(2), every, every)
    }

    @Test fun segmentsRoundTripThroughTheModel() {
        for (segment in logic.segments(2)) {
            val made = LessonDraft.of(anyLesson, later).copy(cycleWeeks = logic.weeks(segment)).makeLesson(timetable)!!
            made.occurrence.cycleWeeks shouldBe (segment as? CycleWeekSelection.Segment.Week)?.let { setOf(it.week) }
            logic.segment(LessonDraft.of(made, later).cycleWeeks, 2) shouldBe segment
        }
    }

    @Test fun listStartsOnEveryWeekAndNeverHasTwoMeanings() {
        fun toggled(vararg weeks: Int) = weeks.fold(logic.selectingEveryWeek()) { current, week -> logic.toggling(week, current, 4) }
        expect(logic.isEveryWeek(emptySet(), 4) && !logic.isChecked(1, emptySet(), 4))
        toggled(2) shouldBe setOf(2)
        toggled(2, 4) shouldBe setOf(2, 4)
        expect(logic.isChecked(4, toggled(2, 4), 4))
        toggled(2, 4, 2, 4) shouldBe emptySet() // unchecking everything returns to "Every week"
        toggled(1, 2, 4) shouldBe setOf(1, 2, 4)
        toggled(1, 2, 4, 3) shouldBe emptySet() // all weeks = every week
        logic.toggling(9, setOf(1), 4) shouldBe setOf(1)
    }

    @Test fun listSelectionRoundTripsThroughTheModel() {
        val three = timetable.copy(rotation = RotationScheme.WeekCycle(WeekCycle(3, WeekCycleAnchor.ReferenceWeek(later, 1))))
        val draft = LessonDraft.of(anyLesson.copy(occurrence = anyLesson.occurrence.copy(cycleWeeks = null)), later)
        val made = draft.copy(cycleWeeks = logic.toggling(1, logic.toggling(3, draft.cycleWeeks, 3), 3)).makeLesson(three)!!
        made.occurrence.cycleWeeks shouldBe setOf(1, 3)
        val reopened = LessonDraft.of(made, later).cycleWeeks
        (1..3).map { logic.isChecked(it, reopened, 3) } shouldBe listOf(true, false, true)
    }

    @Test fun weekNamesAreFullPhrasesNotConcatenations() {
        logic.name(1, listOf("A", "B")) shouldBe CycleWeekSelection.WeekName.Named("A")
        logic.name(2, listOf("Nepárny", "Párny")) shouldBe CycleWeekSelection.WeekName.Verbatim("Párny")
        logic.name(2, null) shouldBe CycleWeekSelection.WeekName.Numbered(2)
        logic.name(2, listOf("A", " ")) shouldBe CycleWeekSelection.WeekName.Numbered(2)
    }
}

class SubjectDraftTests {
    private val colors = PalettePack.classic.colors
    private fun new(used: List<ColorValue> = emptyList()) = SubjectDraft.new(newID(), timetable, PalettePackID.classic, used)
    private fun custom(red: Int, green: Int, blue: Int) = new().copy(colorChoice = SubjectDraft.ColorChoice.Custom(ColorValue(red, green, blue)))

    @Test fun newSubjectPicksAFreePaletteColour() {
        val draft = new(listOf(colors[0].value, colors[1].value))
        draft.color shouldBe colors[2].value
        draft.issues shouldBe listOf(SubjectDraft.Issue.noName)
        expect(!draft.canSave)
        val subject = new().copy(name = "  Fyzika ", shortName = " ").makeSubject()!!
        listOf(subject.name, subject.shortName, subject.colorName) shouldBe listOf("Fyzika", null, TextValue.Key(colors[0].nameKey))
    }

    @Test fun customColourDropsThePaletteNameAndPaletteColoursAreRecognised() {
        val named = database.subjects[0].copy(colorName = TextValue.Key("palette.classic.color.red"))
        val made = SubjectDraft.of(named).copy(colorChoice = SubjectDraft.ColorChoice.Custom(ColorValue.of("#123456")!!)).makeSubject()!!
        made.colorName shouldBe null
        made.color shouldBe ColorValue.of("#123456")
        val ocean = PalettePack.ocean.colors[3]
        SubjectDraft.choice(ocean.value) shouldBe SubjectDraft.ColorChoice.Palette(PalettePackID.ocean, ocean.id)
        SubjectDraft.choice(ColorValue(1, 2, 3)) shouldBe SubjectDraft.ColorChoice.Custom(ColorValue(1, 2, 3))
    }

    @Test fun contrastWarningThresholdAndTileColours() {
        val grey = custom(119, 119, 119) // the worst case for black / white text
        expect(grey.contrastRatio >= 4.5 && !grey.hasLowContrast && SubjectDraft.isLowContrast(4.4) && !SubjectDraft.isLowContrast(4.5))
        fun blends(draft: SubjectDraft) = listOf(false, true).map(draft::blendsIntoBackground)
        blends(grey) shouldBe listOf(false, false)
        custom(0, 0, 0).let { expect(it.tileTextColor == ColorValue.white); blends(it) shouldBe listOf(false, true) }
        custom(255, 250, 250).let { expect(it.tileTextColor == ColorValue.black); blends(it) shouldBe listOf(true, false) }
        expect(PalettePack.all.flatMap { it.colors }.all { Contrast.ratio(it.textColor, it.value) >= 3.0 })
    }

    @Test fun symbolKinds() {
        val draft = new()
        draft.symbol shouldBe null
        draft.copy(symbolKind = SubjectDraft.SymbolKind.emoji, emoji = "🧪 lab").symbol shouldBe SubjectSymbol.Emoji("🧪")
        draft.copy(symbolKind = SubjectDraft.SymbolKind.systemImage, systemImage = " atom ").symbol shouldBe SubjectSymbol.SystemImage("atom")
        SubjectDraft.symbolSuggestions.toSet().size shouldBe SubjectDraft.symbolSuggestions.size
    }
}

class BellSetDraftTests {
    private val regular = scenario.regularBell
    private fun draft(of: Timetable = timetable, schedules: List<BellSchedule> = database.bellSchedules) = BellSetDraft.of(of, schedules, "Regular") { newID() }
    private fun lessons(draft: BellSetDraft) = BellSetDraft.rows(draft.defaultEntry).filter { it.ordinal != null }.map { it.period }
    private fun TabulaDatabase.table() = timetables.first { it.id == timetable.id }

    @Test fun loadsDefaultAndOccasionalSchedules() {
        val draft = draft()
        expect(draft.defaultEntry.id == regular.id && draft.defaultEntry.periods == regular.periods && !draft.hasBlockingIssues)
        val short = draft.entry(scenario.shortBell.id)!! // used by a day change, no weekday
        expect(short.weekdays.isEmpty() && !short.isNew)
        val stored = applyAll(draft.mutations(timetable))
        expectValid(stored)
        expect(stored.bellSchedules.none { it.isDeleted } && stored.table().timeStructure == timetable.timeStructure)
    }

    @Test fun addPeriodAppendsAfterTheLastOne() {
        val id: EntityID<Period> = newID()
        val added = draft().addingPeriod(regular.id, id).defaultEntry.periods.first { it.id == id }
        added.start shouldBe regular.periods.maxOf { it.end }.adding(5)
        added.end shouldBe added.start.adding(45)
    }

    @Test fun overlapIsAWarningAndInvertedTimesOrABlankNameBlock() {
        val (first, second) = regular.periods
        val overlapping = second.copy(start = first.start)
        val overlaps = draft().withPeriod(overlapping, regular.id)
        BellSetDraft.issues(overlaps.defaultEntry)[second.id] shouldBe BellSetDraft.PeriodIssue.overlaps
        expect(overlaps.hasOverlaps && !overlaps.hasBlockingIssues)
        val inverted = draft().withPeriod(overlapping.copy(end = overlapping.start), regular.id)
        expect(inverted.hasBlockingIssues && BellSetDraft.issues(inverted.defaultEntry)[second.id] == BellSetDraft.PeriodIssue.endBeforeStart)
        draft().renaming(regular.id, "  ").let { expect(it.hasBlankName && it.hasBlockingIssues) }
    }

    @Test fun periodsUsedByLessonsCannotBeRemoved() {
        val locked = BellSetDraft.lockedPeriods(database.lessons, timetable.id)
        val draft = draft()
        draft.removingPeriod(locked.first(), regular.id, locked) shouldBe draft
        val free: EntityID<Period> = newID()
        draft.addingPeriod(regular.id, free).removingPeriod(free, regular.id, locked) shouldBe draft
        val usage = BellSetDraft.periodUsage(database.lessons, database.overrides, timetable.id)
        expect(usage.keys.containsAll(locked) && usage.values.sum() >= locked.size)
        BellSetDraft.scheduleUsage(database.overrides, timetable.id) shouldBe mapOf(scenario.shortBell.id to 1)
    }

    @Test fun variantCopiesKeepPeriodIDsAndStoreValidly() {
        val variant: EntityID<BellSchedule> = newID()
        val draft = draft().addingVariant(regular.id, setOf(Weekday.wednesday), "Wednesday", variant)
        draft.entry(variant)!!.periods.map { it.id } shouldBe regular.periods.map { it.id }
        val both = draft.assigning(setOf(Weekday.thursday, Weekday.wednesday), variant)
        both.freeWeekdays(Weekday.workweek).size shouldBe 3
        val stored = applyAll(both.mutations(timetable))
        expectValid(stored)
        stored.table().timeStructure.bellScheduleID(Weekday.wednesday) shouldBe variant
        stored.table().timeStructure.bellScheduleID(Weekday.monday) shouldBe regular.id
        // Without its weekdays the schedule stays; removed, it is tombstoned and every day uses the default.
        val unassigned = applyAll(draft(stored.table(), stored.bellSchedules).assigning(emptySet(), variant).mutations(stored.table()), stored)
        expect(!unassigned.bellSchedules.first { it.id == variant }.isDeleted && unassigned.table().timeStructure == timetable.timeStructure)
        val cleared = applyAll(draft(stored.table(), stored.bellSchedules).removingVariant(variant).mutations(stored.table()), stored)
        expectValid(cleared)
        expect(cleared.bellSchedules.first { it.id == variant }.isDeleted)
    }

    @Test fun weekdaysBelongToOneVariant() {
        val (a, b) = List(2) { newID<BellSchedule>() }
        val draft = draft().addingVariant(regular.id, setOf(Weekday.monday, Weekday.tuesday), "A", a).addingVariant(regular.id, setOf(Weekday.tuesday), "B", b)
        listOf(a, b).map { draft.entry(it)!!.weekdays } shouldBe listOf(setOf(Weekday.monday), setOf(Weekday.tuesday))
        draft.addingSchedule(regular.id, "Exam day", newID()).variants.last().weekdays shouldBe emptySet()
    }

    @Test fun rowsNumberLessonsAndComputeBreaks() {
        fun period(start: String, end: String, kind: PeriodKind = PeriodKind.lesson) = Period(newID(), null, time(start), time(end), kind)
        val periods = listOf(period("08:00", "08:45"), period("08:55", "09:40"), period("09:40", "10:10", PeriodKind.lunch), period("10:30", "11:15"))
        BellSetDraft.rows(BellSetDraft.Entry(newID(), "x", periods.reversed(), emptySet(), true)) shouldBe
            periods.zip(listOf(1 to 10, 2 to null, null to 20, 3 to null)) { period, (ordinal, gap) -> BellSetDraft.Row(period, ordinal, gap) }
    }

    @Test fun regenerationReadsTheScheduleAndKeepsPeriodIDs() {
        val before = lessons(draft())
        val read = BellRegeneration.of(draft().defaultEntry)
        read.preview.map { it.start } shouldBe before.map { it.start } // the sample was generated the same way
        read.lessonCount shouldBe before.size
        var fresh = 0
        val next = draft().regenerating(regular.id, read.copy(lessonMinutes = 40, lessonCount = before.size + 1), emptySet()) { fresh++; newID() }
        val after = lessons(next)
        expect(after.size == before.size + 1 && fresh == 1 && after.all { it.end.minuteOfDay - it.start.minuteOfDay == 40 })
        after.take(before.size).map { it.id } shouldBe before.map { it.id }
        expectValid(applyAll(next.mutations(timetable)))
        // A period in use is kept even below the minimum count.
        val used = setOf(before[4].id)
        BellRegeneration.minimumCount(draft().defaultEntry, used) shouldBe 5
        val short = draft().regenerating(regular.id, read.copy(lessonCount = 3), used) { newID() }.defaultEntry.periods.map { it.id }
        expect(before[4].id in short && before[5].id !in short)
    }
}

class TimetableDraftTests {
    private val today = SampleScenarios.today
    private val ids = SequentialIDGenerator(0xB3)
    private val draft = TimetableDraft.of(timetable, today)
    private fun structure(draft: TimetableDraft, schedules: List<BellSchedule> = emptyList(), current: Timetable? = null) =
        draft.resolveTimeStructure(schedules, "Regular", ids, current)

    @Test fun unchangedDraftReproducesTheTimetable() = draft.makeTimetable(timetable.timeStructure) shouldBe timetable

    @Test fun rotationRoundTripsForAllKinds() {
        val weeks = draft.copy(
            rotationKind = TimetableDraft.RotationKind.weekCycle, weekLength = 3, anchorKind = TimetableDraft.AnchorKind.referenceWeek, referenceDate = today,
            referenceWeek = 2, weekLabels = listOf("A", "B", "C"),
        )
        weeks.rotation shouldBe RotationScheme.WeekCycle(WeekCycle(3, WeekCycleAnchor.ReferenceWeek(today, 2), listOf("A", "B", "C")))
        (weeks.copy(anchorKind = TimetableDraft.AnchorKind.continuousParity, parityOffset = 1).rotation as RotationScheme.WeekCycle).cycle.anchor shouldBe
            WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.continuous, 1)
        val days = (draft.copy(rotationKind = TimetableDraft.RotationKind.dayCycle, dayLength = 6, dayLabels = List(6) { "" }).rotation as RotationScheme.DayCycle).cycle
        expect(days.length == 6 && days.labels == null && days.schoolDays == Weekday.workweek)
        draft.copy(rotationKind = TimetableDraft.RotationKind.none).rotation shouldBe RotationScheme.None
    }

    @Test fun blockingIssues() {
        val bad = draft.copy(name = "  ", enabledDays = emptySet(), rotationKind = TimetableDraft.RotationKind.dayCycle, daySchoolDays = emptySet())
        bad.issues shouldBe TimetableDraft.Issue.entries.toList()
        bad.makeTimetable(timetable.timeStructure) shouldBe null
    }

    @Test fun rotationFamilyAndMinimumLengthGuards() {
        val (none, day, week) = TimetableDraft.RotationKind.entries
        listOf(none to day, none to week, day to day).map { TimetableDraft.isFamilyChange(it.first, it.second) } shouldBe listOf(true, false, false)
        expect(TimetableDraft.canChangeRotationFamily(0) && !TimetableDraft.canChangeRotationFamily(1))
        fun lesson(rule: LessonOccurrenceRule) = listOf(database.lessons[0].copy(occurrence = rule))
        TimetableDraft.minimumWeekCycleLength(lesson(LessonOccurrenceRule(DayKey.Weekday(Weekday.monday), setOf(3))), timetable.id) shouldBe 3
        TimetableDraft.minimumDayCycleLength(lesson(LessonOccurrenceRule(DayKey.CycleDay(5))), timetable.id) shouldBe 5
        TimetableDraft.periodLessonCount(database.lessons, timetable.id) shouldBe database.lessons.count { it.slot is LessonSlot.Period && !it.isDeleted }
        TimetableDraft.periodLessonCount(database.lessons, newID()) shouldBe 0
    }

    /** The nested bell schedule sheet saved a Friday variant while the editor was open: the stale copy must not win. */
    @Test fun staleDraftDoesNotOverwriteABellScheduleEditedFromInsideTheEditor() {
        val variant: EntityID<BellSchedule> = newID()
        val stored = timetable.copy(timeStructure = TimeStructure.BellSchedule(scenario.regularBell.id, mapOf(Weekday.friday to variant)))
        val renamed = draft.copy(name = "Renamed")
        val resolved = structure(renamed, current = stored)
        resolved shouldBe TimetableDraft.ResolvedStructure(stored.timeStructure)
        renamed.makeTimetable(resolved.structure, onto = stored) shouldBe stored.copy(name = "Renamed")
        val opened = TimetableDraft.of(timetable.copy(timeStructure = TimeStructure.FreeForm(50)), today)
        structure(opened, current = timetable.copy(timeStructure = TimeStructure.FreeForm(70))).structure shouldBe TimeStructure.FreeForm(70)
    }

    @Test fun switchingToBellScheduleCreatesADefaultOneOrReusesOne() {
        val free = TimetableDraft.of(timetable.copy(timeStructure = TimeStructure.FreeForm(50)), today)
        free.timeKind shouldBe TimetableDraft.TimeKind.freeForm
        val bells = free.copy(timeKind = TimetableDraft.TimeKind.bellSchedule)
        structure(bells).let { expect(it.extra.size == 1 && it.structure is TimeStructure.BellSchedule) }
        structure(bells, listOf(scenario.regularBell)) shouldBe TimetableDraft.ResolvedStructure(TimeStructure.BellSchedule(scenario.regularBell.id))
        structure(free.copy(freeMinutes = 9999)).structure shouldBe TimeStructure.FreeForm(1439)
    }
}

class DayChangeDraftTests {
    private fun new(lessonID: EntityID<Lesson>? = null) = DayChangeDraft.new(newID(), timetable, scenario.overrideDate, lessonID, schedule = scenario.regularBell)
    private val draft = new(anyLesson.id)

    @Test fun startsWithTheRightKindAndLesson() {
        new().kind shouldBe DayChangeDraft.Kind.cancelDay
        draft.kind shouldBe DayChangeDraft.Kind.changeLesson
        val (tapped, other) = List(2) { newID<Lesson>() }
        // A lesson cancelled that day is not preselected: saving a change would undo the cancellation.
        DayChangeDraft.preselectedLesson(tapped, listOf(other, tapped)) shouldBe tapped
        DayChangeDraft.preselectedLesson(tapped, listOf(other)) shouldBe null
        DayChangeDraft.preselectedLesson(null, listOf(other, tapped)) shouldBe other
        DayChangeDraft.preselectedLesson(null, emptyList()) shouldBe null
        expect(DayChangeDraft.offersShortDay(timetable) && !DayChangeDraft.offersShortDay(timetable.copy(timeStructure = TimeStructure.FreeForm(90))))
    }

    @Test fun eachKindBuildsItsOverrideAndValidates() {
        fun check(kind: DayChangeDraft.Kind, issue: DayChangeDraft.Issue?, change: OverrideChange, fill: DayChangeDraft.() -> DayChangeDraft) {
            val empty = draft.copy(kind = kind)
            empty.issues shouldBe listOfNotNull(issue)
            empty.fill().makeOverride()?.change shouldBe change
        }
        check(DayChangeDraft.Kind.cancelLesson, null, OverrideChange.CancelLesson(anyLesson.id)) { this }
        check(
            DayChangeDraft.Kind.changeLesson, DayChangeDraft.Issue.nothingChanged,
            OverrideChange.ModifyLesson(anyLesson.id, LessonPatch(room = "301", teacher = "substitute")),
        ) { copy(room = " 301 ", teacher = "substitute") }
        check(DayChangeDraft.Kind.cancelDay, null, OverrideChange.CancelDay("Trip")) { copy(note = " Trip ") }
        check(DayChangeDraft.Kind.shortDay, DayChangeDraft.Issue.noBellSchedule, OverrideChange.UseBellSchedule(scenario.shortBell.id)) {
            copy(bellScheduleID = scenario.shortBell.id)
        }
        val monday = DayKey.Weekday(Weekday.monday)
        check(DayChangeDraft.Kind.followDay, DayChangeDraft.Issue.noFollowDay, OverrideChange.FollowDay(monday, null)) { copy(followDay = monday) }
        val extra = draft.copy(kind = DayChangeDraft.Kind.extraLesson)
        extra.issues shouldBe listOf(DayChangeDraft.Issue.noSubject)
        val override = extra.copy(extraSubjectID = database.subjects[1].id, extraRoom = "A1", extraBuilding = " B ", extraNotes = "Project").makeOverride()!!
        val lesson = (override.change as OverrideChange.AddLesson).lesson
        listOf(lesson.subjectID, lesson.room, lesson.building, lesson.notes, lesson.teacher) shouldBe listOf(database.subjects[1].id, "A1", "B", "Project", null)
        expectValid(apply(DatabaseMutation.upsert(override)))
    }

    @Test fun moveSubstituteAndNoteBuildOnePatch() {
        val moving = draft.withMoves(true, anyLesson.slot)
        moving.movedSlot shouldBe SlotDraft.of(anyLesson.slot)
        val target = SlotDraft.lessonPeriods(scenario.regularBell)[6]
        val override = moving.copy(movedSlot = moving.movedSlot.copy(periodID = target.id), teacher = " Mgr. Novák ", lessonNote = "Gym").makeOverride()!!
        override.change shouldBe
            OverrideChange.ModifyLesson(anyLesson.id, LessonPatch(slot = LessonSlot.Period(target.id, 1), teacher = "Mgr. Novák", notes = "Gym"))
        expectValid(apply(DatabaseMutation.upsert(override)))
    }

    @Test fun invalidMovedTimesBlockAndOtherLessonResetsTheMove() {
        val timed = draft.withMoves(true, LessonSlot.Time(time("09:00"), time("09:45")))
        val bad = timed.copy(movedSlot = timed.movedSlot.copy(end = timed.movedSlot.start))
        expect(bad.slotIssues == listOf(SlotDraft.Issue.endBeforeStart) && !bad.canSave)
        bad.withLesson(newID()).let { expect(!it.moves && it.slotIssues.isEmpty()) }
    }
}

class TermsDraftTests {
    private val start = date("2027-02-01")

    @Test fun addEditDeleteRoundTrip() {
        val id: EntityID<Term> = newID()
        val draft = TermsDraft.of(timetable.id, database).addingTerm("Summer", start, id).addingBreak("Spring", BreakKind.vacation, start, newID())
        expect(draft.canSave)
        val stored = applyAll(draft.mutations())
        expectValid(stored)
        expect(!stored.terms.first { it.id == id }.isDeleted)
        val next = TermsDraft.of(timetable.id, stored).let { draft -> draft.copy(terms = draft.terms.filter { it.id != id }) }
        expect(applyAll(next.mutations(), stored).terms.first { it.id == id }.isDeleted)
    }

    @Test fun invalidRangesBlockAndUsedTermsAreLocked() {
        val id: EntityID<Term> = newID()
        val draft = TermsDraft.of(timetable.id, database).addingTerm("", start, id)
        val bad = draft.copy(terms = draft.terms.withFirst({ it.id == id }) { copy(range = LocalDateRange(start, start.adding(days = -2))) })
        bad.issues.toSet() shouldBe setOf(TermsDraft.Issue.EmptyName(id), TermsDraft.Issue.InvalidTermRange(id))
        expect(!bad.canSave)
        TermsDraft.lockedTerms(listOf(anyLesson.copy(validity = LessonValidity.Terms(setOf(id)))), timetable.id) shouldBe setOf(id)
    }
}

class TimetableManagementTests {
    private val logic = TimetableManagement
    private val ids = SequentialIDGenerator(0xB3B3)
    private val copy = logic.duplicateMutation(timetable.id, "Copy", database, ids)!!
    private val two = apply(copy.mutation)
    private val second = two.timetables.first { it.id == copy.timetableID }

    @Test fun lastRemainingTimetableCannotBeDeleted() {
        logic.deletionGuard(timetable.id, database) shouldBe TimetableDeletionGuard.lastRemaining
        logic.deleteMutation(timetable.id, database) shouldBe null
        logic.deletionGuard(newID(), database) shouldBe TimetableDeletionGuard.notFound
        logic.deletionGuard(timetable.id, two) shouldBe TimetableDeletionGuard.allowed
        val afterFirst = apply(logic.deleteMutation(timetable.id, two)!!, two)
        logic.deletionGuard(second.id, afterFirst) shouldBe TimetableDeletionGuard.lastRemaining
        logic.deleteMutation(second.id, afterFirst) shouldBe null
    }

    @Test fun duplicateIsAnIndependentValidCopy() {
        expectValid(two)
        expect(second.name == "Copy" && second.sortIndex > timetable.sortIndex)
        fun counts(id: EntityID<Timetable>) =
            listOf(two.lessons.count { it.timetableID == id }, two.subjects.count { it.timetableID == id }, two.overrides.count { it.timetableID == id })
        counts(second.id) shouldBe counts(timetable.id)
        val subjects = two.subjects.filter { it.timetableID == second.id }.map { it.id }
        expect(two.lessons.filter { it.timetableID == second.id }.all { it.subjectID in subjects })
        // The copy resolves the same lessons as the original.
        val (a, b) = listOf(timetable.id, second.id).map { id ->
            ScheduleResolver.of(two, id, scenario.context)!!.day(scenario.overrideDate).entries.map { it.subject.name to it.startTime }
        }
        a shouldBe b
    }

    @Test fun deleteRemovesEverythingOfOneTimetableAndKeepsTheOther() {
        val task = TaskItem(
            newID(), EditorEntities.placeholderMeta, "Homework", subjectID = two.subjects.first { it.timetableID == second.id }.id, timetableID = second.id,
            linkedLesson = LessonLink(two.lessons.first { it.timetableID == second.id }.id, scenario.overrideDate),
        )
        val before = applyAll(listOf(DatabaseMutation.upsert(task), logic.setActiveMutation(second.id)), two)
        val impact = logic.impact(second.id, before)
        expect(impact.lessons > 0 && impact.subjects > 0 && impact.bellSchedules > 0 && impact.linkedTasks == 1)
        val after = apply(logic.deleteMutation(second.id, before)!!, before)
        expectValid(after)
        after.noDanglingLinks()
        expect(after.timetables.first { it.id == second.id }.isDeleted && after.lessons.filter { it.timetableID == second.id }.all { it.isDeleted })
        after.lessons.count { it.timetableID == timetable.id && !it.isDeleted } shouldBe impact.lessons
        after.settings.activeTimetableID shouldBe timetable.id // moved in the same batch
        val kept = after.tasks.first { it.id == task.id }
        expect(!kept.isDeleted && kept.timetableID == null && kept.subjectID == null && kept.linkedLesson == null)
    }

    @Test fun resetClearsLessonsAndTheirChangesButKeepsStructure() {
        expect(logic.resetImpact(timetable.id, database).lessons > 0)
        val after = apply(logic.resetMutation(timetable.id, database))
        expect(after.lessons.all { it.isDeleted } && after.subjects.none { it.isDeleted })
        expectValid(after)
        after.noDanglingLinks()
        ShellPhase.derive(false, null, after) shouldBe ShellPhase.Main // still a live timetable
    }

    @Test fun reorderAndSetActive() {
        val after = applyAll(listOf(logic.reorderMutation(listOf(second.id, timetable.id), two), logic.setActiveMutation(second.id)), two)
        logic.live(after).map { it.id } shouldBe listOf(second.id, timetable.id)
        ActiveTimetable.resolve(after)?.id shouldBe second.id
        expect(logic.reorderIsNoOp(listOf(timetable.id), database) && logic.reorderIsNoOp(emptyList(), database))
    }

    @Test fun addCreatesAValidTimetable() {
        for (structure in listOf(
            NewTimetableStructure.FreeForm(45), NewTimetableStructure.Template(BellScheduleTemplate.secondary, "Regular"),
            NewTimetableStructure.CopyBellSchedule(timetable.id, "Copy"),
        )) {
            val new = logic.addMutation("Sport", "⚽", structure, timetable, database, ids)
            val after = apply(new.mutation)
            expectValid(after)
            val added = logic.live(after).last()
            expect(added.id == new.timetableID && added.name == "Sport" && added.fieldVisibility == timetable.fieldVisibility)
        }
        listOf(null, 2, 1).map { logic.canAdd(database, it) } shouldBe listOf(true, true, false)
    }

    @Test fun deletingASubjectRemovesItsLessonsAndChanges() {
        val id = anyLesson.subjectID
        expect(logic.subjectImpact(id, database).lessons > 0)
        val after = apply(logic.deleteSubjectMutation(id, database))
        expect(after.subjects.first { it.id == id }.isDeleted && after.lessons.filter { it.subjectID == id }.all { it.isDeleted })
        expectValid(after)
        after.noDanglingLinks()
    }
}

class SubjectOrderMutationTests {
    private val logic = TimetableManagement
    private val id = timetable.id
    private fun order(database: TabulaDatabase) = logic.subjects(id, database, Locale.US).map { it.id }
    private val before = order(database)
    private fun reorder(order: List<EntityID<Subject>>, database: TabulaDatabase) = logic.reorderSubjectsMutation(order, id, database, Locale.US)
    private fun subject(name: String) = SubjectDraft.new(newID(), timetable, PalettePackID.classic, emptyList()).copy(name = name).makeSubject()!!

    @Test fun legacySubjectsAreAlphabeticalUntilReordered() {
        expect(database.subjects.all { it.sortIndex == null })
        val names = logic.subjects(id, database, Locale.US).map { it.name }
        names shouldBe names.sortedWith(java.text.Collator.getInstance(Locale.US).apply { strength = java.text.Collator.SECONDARY })
    }

    @Test fun reorderWritesDenseIndicesThroughTheStamper() {
        val reversed = before.reversed()
        val after = apply(reorder(reversed, database)!!)
        order(after) shouldBe reversed
        after.subjects.map { it.sortIndex!! }.sorted() shouldBe before.indices.toList()
        expect(after.subjects.all { it.meta.fieldClocks["sortIndex"] == it.meta.updatedAt })
        expectValid(after)
        reorder(reversed, after) shouldBe null // dropped where it was: nothing to apply
        reorder(emptyList(), after) shouldBe null
        QuickAddSubjects.list(after, id, Locale.US).map { it.id } shouldBe reversed
        val used = after.tasks.mapNotNull { it.subjectID }
        TaskListModel.filterSubjects(after.tasks, after.subjects, listOf(id), Locale.US).map { it.id } shouldBe reversed.filter { it in used }
    }

    /** A stored maximum (a crafted backup) must not overflow when something is appended. */
    @Test fun appendingAfterTheMaximumIndexRenumbers() {
        val full = database.copy(subjects = database.subjects.map { it.copy(sortIndex = before.indexOf(it.id).let { i -> if (i == 0) Int.MAX_VALUE else i }) })
        val last = subject("After max")
        val saved = logic.subjects(id, apply(logic.saveSubjectMutation(last, full, Locale.US), full), Locale.US)
        saved.last().id shouldBe last.id
        saved.map { it.sortIndex } shouldBe saved.indices.toList()
        val tables = database.copy(timetables = database.timetables.with(0) { copy(sortIndex = Int.MAX_VALUE) })
        val ids = SequentialIDGenerator(0xC1C1)
        for (new in listOf(
            logic.addMutation("New", null, NewTimetableStructure.FreeForm(45), null, tables, ids), logic.duplicateMutation(timetable.id, "Copy", tables, ids)!!,
        )) {
            val live = logic.live(apply(new.mutation, tables))
            live.last().id shouldBe new.timetableID
            live.map { it.sortIndex } shouldBe listOf(0, 1)
        }
        logic.appendIndex(database).steps shouldBe emptyList()
    }

    @Test fun moveUpAndDownForTalkBack() {
        val store = Store(database)
        fun move(id: EntityID<Subject>, by: Int) = logic.moveSubjectMutation(id, by, store.database, Locale.US)
        val moved = store.apply(move(before[1], -1)!!)
        order(moved) shouldBe listOf(before[1], before[0]) + before.drop(2)
        val back = store.apply(move(before[1], 1)!!)
        order(back) shouldBe before
        back.subjects.filter { it !in moved.subjects }.map { it.id }.toSet() shouldBe setOf(before[0], before[1]) // only the two were rewritten
        for ((subject, by) in listOf(before.first() to -1, before.last() to 1, newID<Subject>() to 1)) move(subject, by) shouldBe null
    }

    @Test fun newSubjectsGoToTheEndAndEditingKeepsTheStoredOrder() {
        val store = Store(database)
        val (astronomy, botany) = listOf(subject("Astronomy"), subject("Botany"))
        val first = store.apply(logic.saveSubjectMutation(astronomy, store.database, Locale.US))
        val second = store.apply(logic.saveSubjectMutation(botany, store.database, Locale.US))
        order(second) shouldBe before + astronomy.id + botany.id
        second.subjects.filter { it.id != botany.id } shouldBe first.subjects // max + 1: nothing else rewritten
        // The editor opened on a subject that was moved to the top meanwhile: its stale index must not win.
        val opened = SubjectDraft.of(database.subjects.first { it.id == before.last() })
        val top = apply(reorder(listOf(before.last()), database)!!)
        val saved = apply(logic.saveSubjectMutation(opened.copy(name = "Renamed").makeSubject()!!, top, Locale.US), top).subjects.first { it.id == before.last() }
        expect(saved.name == "Renamed" && saved.sortIndex == 0)
    }
}

/** A save merges with what is stored now: a notification may have completed or a sync deleted the item while the editor was open. */
class EditorSaveMergeTests {
    private val now = ReminderFixture.now
    private val doneAt = now.minusSeconds(60)
    private val today = ReminderFixture.today
    private val weekly = ReminderFixture.weekly
    private val store = Store(ReminderFixture.database(tasks = listOf(weekly, ReminderFixture.homework)), now = now)
    private fun task(id: EntityID<TaskItem> = weekly.id) = store.database.tasks.firstOrNull { it.id == id }
    private fun exam() = store.database.exams.first()

    @Test fun markDoneWhileEditingIsKeptAndTheSuccessorIsNotDuplicated() {
        val draft = TaskDraft.of(task()!!, today).copy(title = "Vocabulary, unit 4")
        store.apply(DatabaseMutation.completeTask(weekly.id, doneAt))
        store.database.tasks.size shouldBe 3 // the task and its successor, and the homework
        val merged = (draft.taskForSave(now, task()) as EditorSaveMerge.Save).entity
        expect(merged.completedAt == doneAt && merged.title == "Vocabulary, unit 4")
        store.apply(DatabaseMutation.upsert(merged))
        store.database.tasks.count { !it.isDeleted && !it.isCompleted } shouldBe 2
    }

    @Test fun completeReopenCompleteAgainKeepsOneSuccessor() {
        store.apply(DatabaseMutation.completeTask(weekly.id, doneAt))
        store.apply(DatabaseMutation.upsert(TaskEdits.reopened(task()!!)))
        expect(!task()!!.isCompleted)
        store.apply(DatabaseMutation.completeTask(weekly.id, doneAt))
        store.database.tasks.count { !it.isDeleted } shouldBe 3
    }

    @Test fun deletedWhileEditingIsNeverResurrected() {
        val taskDraft = TaskDraft.of(task()!!, today).copy(title = "Edited")
        val examDraft = ExamDraft.of(exam()).copy(title = "Edited")
        store.apply(DatabaseMutation.delete(weekly.id))
        store.apply(DatabaseMutation.delete(exam().id))
        for (stored in listOf(task(), null)) taskDraft.taskForSave(now, stored) shouldBe EditorSaveMerge.DeletedMeanwhile
        for (stored in listOf(exam(), null)) examDraft.examForSave(stored) shouldBe EditorSaveMerge.DeletedMeanwhile
    }

    @Test fun newItemsSaveAsEdited() {
        val draft = TaskDraft.new(newID(), today, null)
        draft.taskForSave(now, null) shouldBe null // invalid: Save stays disabled
        val saved = (draft.copy(title = "New").taskForSave(now, null) as EditorSaveMerge.Save).entity
        expect(saved.id == draft.taskID && saved.completedAt == null)
        expect(ExamDraft.new(newID(), today, null).copy(title = "New exam").examForSave(null) is EditorSaveMerge.Save)
    }

    @Test fun examDoneWhileEditingIsKept() {
        val draft = ExamDraft.of(exam()).copy(room = "101")
        store.apply(DatabaseMutation.completeExam(exam().id, doneAt))
        val merged = (draft.examForSave(exam()) as EditorSaveMerge.Save).entity
        expect(merged.completedAt == doneAt && merged.room == "101")
    }

    @Test fun completionChangedInTheEditorWins() {
        EditorStoreMerge.completion(null, null, doneAt) shouldBe doneAt // untouched
        EditorStoreMerge.completion(now, null, doneAt) shouldBe now // completed in the editor
        EditorStoreMerge.completion(doneAt, doneAt, null) shouldBe null // reopened elsewhere
        EditorStoreMerge.completion(null, now, doneAt) shouldBe null // reopened in the editor
    }
}

class EditorLaunchTargetTests {
    private val tt: EntityID<Timetable> = newID()
    private fun target(target: EditorContext.Target) = EditorLaunchTarget.of(EditorContext(tt, target))

    @Test fun contextsMapToEditors() {
        EditorLaunchTarget.of(null) shouldBe null
        val lesson: EntityID<Lesson> = newID()
        val day = date("2026-10-14")
        target(EditorContext.Target.Lesson(lesson)) shouldBe EditorLaunchTarget.EditLesson(lesson, tt)
        target(EditorContext.Target.NewSubject) shouldBe EditorLaunchTarget.NewSubject(tt)
        target(EditorContext.Target.DayChange(day, null, lesson)) shouldBe EditorLaunchTarget.DayChange(day, lesson, tt)
        target(EditorContext.Target.NewTask(TaskPrefill(newID(), day, null, null))) shouldBe null // not a timetable editor
        val period: EntityID<Period> = newID()
        val slot = QuickAddTarget(tt, day, DayKey.Weekday(Weekday.wednesday), 2, period, 3, time("09:00"), time("09:45"))
        target(EditorContext.Target.NewLesson(slot)) shouldBe
            EditorLaunchTarget.NewLesson(NewLessonContext(slot.dayKey, LessonSlot.Period(period, 1), cycleWeek = 2), tt)
        target(EditorContext.Target.NewLesson(slot.copy(periodID = null, cycleWeek = null))) shouldBe
            EditorLaunchTarget.NewLesson(NewLessonContext(slot.dayKey, LessonSlot.Time(slot.start, slot.end)), tt)
        EditorContext.RouteID.newTask shouldBe "tasks.editor-new"
        EditorContext.RouteID.dayChange shouldBe "editor.day-change"
    }
}

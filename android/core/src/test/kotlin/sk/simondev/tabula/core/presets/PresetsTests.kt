package sk.simondev.tabula.core.presets

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.json
import sk.simondev.tabula.core.Fixture.roundTrip
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.core.presets.ProfilePreset.ExamProminence
import sk.simondev.tabula.core.presets.ProfilePreset.RotationPrompt
import sk.simondev.tabula.core.presets.ProfilePreset.Terminology

class ProfilePresetTests {
    private val profiles = UserProfile.knownValues

    /** Checks every cell of the PRODUCT.md "Profile presets" table against the preset data. */
    @Test fun matchesProductMdTableCellByCell() {
        val rows = RepositoryFile.text("docs/specs/PRODUCT.md").lines().dropWhile { !it.startsWith("### Profile presets") }.drop(1)
            .dropWhile { !it.startsWith("|") }.takeWhile { it.startsWith("|") }.map { it.split("|").drop(1).dropLast(1).map(String::trim) }
        rows[0].drop(1).take(3) shouldBe listOf("Elementary", "Secondary", "University")
        val table = rows.drop(1).filter { it.size == 5 && !it[0].startsWith("-") }.associate { it[0] to it.drop(1) }
        table.keys shouldBe setOf("Time structure", "Fields on", "Rotation prompt", "Default view", "Exams", "Terminology")
        val fields = mapOf(
            "Room" to LessonField.room, "Teacher" to LessonField.teacher, "Bring" to LessonField.bringList, "Notes" to LessonField.notes,
            "Building/Faculty" to LessonField.building, "Type" to LessonField.lessonType,
        )
        val rotation = mapOf(
            "Light" to RotationPrompt.light, "Yes" to RotationPrompt.standard, "Yes + semester range + odd/even" to RotationPrompt.extended,
            "Ask" to RotationPrompt.ask,
        )
        val views = mapOf("Big vertical tiles" to TimetableViewKind.tiles, "Grid" to TimetableViewKind.grid, "Week time-blocks" to TimetableViewKind.timeBlocks)
        val exams = mapOf(
            "Simple" to ExamProminence.simple, "Prominent" to ExamProminence.prominent, "Prominent + exam period" to ExamProminence.prominentWithExamPeriod,
        )
        val terms = mapOf("Lesson" to Terminology.lesson, "Class/Lecture" to Terminology.classLecture)
        for ((index, profile) in profiles.withIndex()) {
            val preset = ProfilePreset.of(profile)
            fun cell(row: String) = table.getValue(row)[index]
            when (cell("Time structure")) {
                "Bell schedule, 45-min periods" -> (preset.timeStructure as TimeStructureChoice.BellSchedule).template.lessonMinutes shouldBe 45
                "Free-form, 90-min default blocks" -> preset.timeStructure shouldBe TimeStructureChoice.FreeForm(90)
                else -> {
                    cell("Time structure") shouldBe "Ask"
                    preset.timeStructure shouldBe null
                }
            }
            preset.visibleFields shouldBe cell("Fields on").split(", ").filter { it != "All off" }.map(fields::getValue).toSet()
            preset.rotationPrompt shouldBe rotation.getValue(cell("Rotation prompt"))
            preset.defaultView shouldBe views.getValue(cell("Default view"))
            preset.examProminence shouldBe exams.getValue(cell("Exams"))
            preset.terminology shouldBe terms.getValue(cell("Terminology"))
        }
    }

    @Test fun timeStructureRow() {
        for (preset in listOf(ProfilePreset.elementary, ProfilePreset.secondary)) {
            (preset.timeStructure as TimeStructureChoice.BellSchedule).template.lessonMinutes shouldBe 45
        }
        ProfilePreset.of(UserProfile.university).timeStructure shouldBe TimeStructureChoice.FreeForm(90)
        ProfilePreset.of(UserProfile.other).timeStructure shouldBe null
    }

    @Test fun fieldsRow() = with(LessonField.Companion) {
        ProfilePreset.of(UserProfile.elementary).visibleFields shouldBe setOf(room, teacher, bringList)
        ProfilePreset.of(UserProfile.secondary).visibleFields shouldBe setOf(room, teacher, notes)
        ProfilePreset.of(UserProfile.university).visibleFields shouldBe setOf(building, room, teacher, lessonType, notes)
        ProfilePreset.of(UserProfile.other).visibleFields shouldBe setOf(room, teacher)
    }

    @Test fun rotationViewExamsTerminologyRows() {
        profiles.map { ProfilePreset.of(it) }.map { listOf(it.profile, it.rotationPrompt, it.defaultView, it.examProminence, it.terminologyKey) } shouldBe listOf(
            listOf(UserProfile.elementary, RotationPrompt.light, TimetableViewKind.tiles, ExamProminence.simple, "terminology.lesson"),
            listOf(UserProfile.secondary, RotationPrompt.standard, TimetableViewKind.grid, ExamProminence.prominent, "terminology.lesson"),
            listOf(
                UserProfile.university, RotationPrompt.extended, TimetableViewKind.timeBlocks, ExamProminence.prominentWithExamPeriod,
                "terminology.classLecture",
            ),
            listOf(UserProfile.other, RotationPrompt.ask, TimetableViewKind.grid, ExamProminence.simple, "terminology.lesson"),
        )
        expect(profiles.all { ProfilePreset.of(it).enabledDays == Weekday.workweek })
    }

    @Test fun noPresetRuleEverUsesTheAlarmTier() {
        for (profile in profiles) {
            val rules = ProfilePreset.of(profile).reminderRules
            expect(rules.isNotEmpty() && rules.all { it.tier != DeliveryTier.alarm && it.offsets.isNotEmpty() }, profile)
            rules.map { it.target }.toSet().size shouldBe rules.size // one rule per target
        }
        expectThrows<IllegalArgumentException> { ReminderRulePreset(ReminderTarget.exam, emptyList(), tier = DeliveryTier.alarm) }
    }

    @Test fun timeSensitivePresetsHaveShortLeadTimes() {
        for (rule in profiles.flatMap { ProfilePreset.of(it).reminderRules }.filter { it.tier == DeliveryTier.timeSensitive }) {
            expect(rule.offsets.all { it is ReminderOffset.MinutesBefore && it.minutes <= 60 }, rule)
        }
    }

    @Test fun materialisedRulesArePresetOrigin() {
        val preset = ProfilePreset.of(UserProfile.secondary).reminderRules[0]
        val id = SyncFixture.id<ReminderRule>(1)
        val rule = preset.makeRule(id, Fixture.meta())
        expect(rule.origin == RuleOrigin.preset && rule.isEnabled == preset.isEnabled && rule.tier == preset.tier)
        expect(!preset.makeRule(id, Fixture.meta(), isEnabled = false).isEnabled)
    }

    @Test fun universityLessonRemindersAreOffByDefault() {
        ProfilePreset.university.reminderRules.associate { it.target to it.isEnabled } shouldBe mapOf(
            ReminderTarget.assignment to true, ReminderTarget.homework to true, ReminderTarget.exam to true, ReminderTarget.lesson to false,
        )
    }
}

class BellScheduleTemplateTests {
    private fun template(start: String, minutes: Int, breaks: List<Int>, count: Int) = BellScheduleTemplate(time(start), minutes, breaks, count)
    private fun rendered(template: BellScheduleTemplate) = template.lessonTimes().map { "${it.start}-${it.end}" }

    @Test fun secondaryTemplateTimes() {
        rendered(BellScheduleTemplate.secondary) shouldBe listOf(
            "08:00-08:45", "08:55-09:40", "10:00-10:45", "10:55-11:40", "11:50-12:35", "12:45-13:30", "13:40-14:25", "14:35-15:20",
        )
        BellScheduleTemplate.elementary.lessonTimes().size shouldBe 6
    }

    @Test fun breakArrayRepeatsLastValueAndHandlesEmpty() {
        val template = template("07:00", 50, listOf(5, 15), 4)
        listOf(0, 1, 5).map(template::breakAfter) shouldBe listOf(5, 15, 15)
        rendered(template) shouldBe listOf("07:00-07:50", "07:55-08:45", "09:00-09:50", "10:05-10:55")
        rendered(template("08:00", 60, emptyList(), 3)) shouldBe listOf("08:00-09:00", "09:00-10:00", "10:00-11:00")
    }

    @Test fun truncatesBeforeMidnightAndRejectsNonsense() {
        rendered(template("21:00", 90, listOf(15), 5)) shouldBe listOf("21:00-22:30")
        for (bad in listOf(
            template("00:00", 0, emptyList(), 3), template("00:00", 45, listOf(-5), 3), template("00:00", 45, emptyList(), 0),
            template("08:00", Int.MAX_VALUE, emptyList(), 3),
        )) bad.lessonTimes() shouldBe emptyList()
    }

    @Test fun makesLessonPeriodsWithFreshIDs() {
        val periods = BellScheduleTemplate.elementary.makePeriods(SequentialIDGenerator())
        expect(periods.size == 6 && periods.map { it.id }.toSet().size == 6)
        expect(periods.all { it.kind == PeriodKind.lesson && it.label == null && it.durationMinutes == 45 })
    }
}

class OnboardingBuilderTests {
    private fun answers(profile: UserProfile) = OnboardingAnswers(profile, "School", bellScheduleName = "Normal day")
    private fun build(answers: OnboardingAnswers, namespace: Long = 1) =
        OnboardingBuilder.makeInitialDatabase(answers, SequentialIDGenerator(namespace), TestClock(), Fixture.now)

    @Test fun producesValidDatabaseForEveryProfile() {
        for (profile in UserProfile.knownValues) {
            val db = build(answers(profile))
            expect(db.validate().all { it.severity == ValidationIssue.Severity.info && it.code == ValidationIssue.Code.emptyScheduleDay }) // no lessons yet
            val timetable = db.timetables.single()
            db.settings.activeTimetableID shouldBe timetable.id
            db.settings.profile shouldBe profile
            db.settings.onboardingCompletedAt shouldBe Fixture.now
            db.settings.id shouldBe AppSettings.singletonID
            val preset = ProfilePreset.of(profile)
            db.reminderRules.size shouldBe preset.reminderRules.size
            expect(db.reminderRules.all { it.origin == RuleOrigin.preset && it.tier != DeliveryTier.alarm })
            timetable.fieldVisibility.visibleFields shouldBe preset.visibleFields
            timetable.defaultView shouldBe preset.defaultView
        }
    }

    @Test fun timeStructureFollowsPresetOrFallback() {
        val university = build(answers(UserProfile.university))
        expect(university.bellSchedules.isEmpty() && university.timetables[0].timeStructure == TimeStructure.FreeForm(90))
        // Other: "Ask" without an answer → secondary template.
        for (profile in listOf(UserProfile.secondary, UserProfile.other)) {
            val db = build(answers(profile))
            val bell = db.bellSchedules.single()
            expect(bell.periods.size == 8 && bell.name == "Normal day")
            db.timetables[0].timeStructure shouldBe TimeStructure.BellSchedule(bell.id)
        }
    }

    @Test fun answersOverridePresets() {
        val custom = answers(UserProfile.university).copy(
            timeStructure = TimeStructureChoice.BellSchedule(BellScheduleTemplate(time("07:30"), 90, listOf(15), 5)),
            visibleFields = setOf(LessonField.room), enabledDays = Weekday.workweek + Weekday.saturday, defaultView = TimetableViewKind.agenda,
            rotation = RotationScheme.WeekCycle(WeekCycle(2, WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.strict, 0))),
            term = OnboardingAnswers.TermAnswer("Winter semester", LocalDateRange(date("2026-09-21"), date("2027-02-14"))),
            enabledReminderTargets = setOf(ReminderTarget.exam), weekStartOverride = Weekday.sunday, hourCycle = HourCycle.h12,
            timeZoneMode = TimeZoneMode.Fixed("Europe/Bratislava"), palettePackID = PalettePackID.pastel, timetableEmoji = "🎓",
        )
        val db = build(custom)
        val timetable = db.timetables[0]
        db.bellSchedules[0].periods.size shouldBe 5
        timetable.fieldVisibility.visibleFields shouldBe setOf(LessonField.room)
        expect(timetable.enabledDays.size == 6 && timetable.defaultView == TimetableViewKind.agenda && timetable.emoji == "🎓")
        expect(timetable.rotation == custom.rotation && timetable.rotationWeekStart == Weekday.sunday)
        val term = db.terms.single()
        expect(term.name == "Winter semester" && term.timetableID == timetable.id)
        db.reminderRules.filter { it.isEnabled }.map { it.target } shouldBe listOf(ReminderTarget.exam)
        with(db.settings) {
            expect(weekStartOverride == Weekday.sunday && hourCycle == HourCycle.h12 && palettePackID == PalettePackID.pastel)
            timeZoneMode shouldBe custom.timeZoneMode
        }
        expect(db.validate().all { it.severity == ValidationIssue.Severity.info })
    }

    @Test fun isDeterministic() {
        val a = String(build(answers(UserProfile.secondary)).encoded())
        a shouldBe String(build(answers(UserProfile.secondary)).encoded())
        expect(a != String(build(answers(UserProfile.secondary), namespace = 2).encoded()))
    }

    @Test fun timestampsAreStrictlyIncreasing() {
        val db = build(answers(UserProfile.elementary))
        val stamps = listOf(db.settings.meta.updatedAt) + (db.timetables + db.bellSchedules + db.reminderRules).map { it.meta.createdAt }
        stamps.zipWithNext().forEach { (a, b) -> expect(a < b) }
    }

    /** Only answers that differ from a default get a field clock, exactly what `MutationStamper` writes for the same edit. */
    @Test fun settingsCarryClocksOnlyForNonDefaultAnswers() {
        for (customised in listOf(false, true)) {
            val plain = answers(UserProfile.other)
            val settings = build(
                if (customised) plain.copy(hourCycle = HourCycle.h12, palettePackID = PalettePackID.ocean, weekStartOverride = Weekday.monday) else plain,
            ).settings
            settings.meta.createdAt shouldBe HLCTimestamp.zero
            settings.meta.fieldClocks.keys shouldBe setOf("onboardingCompletedAt", "activeTimetableID") +
                if (customised) setOf("hourCycle", "palettePackID", "weekStartOverride") else emptySet()
            expect(settings.meta.fieldClocks.values.all { it == settings.meta.updatedAt })
            MutationStamper.stamp(null, settings.copy(meta = Fixture.meta()), TestClock(), Fixture.now) shouldBe settings
        }
    }
}

class SampleDataTests {
    private fun sample(
        profile: UserProfile, rotation: RotationScheme = RotationScheme.None, localize: (LocalizedText) -> String = { "⟨${it.key}⟩" },
    ): TabulaDatabase {
        val ids = SequentialIDGenerator(7)
        val clock = TestClock()
        val db = OnboardingBuilder.makeInitialDatabase(OnboardingAnswers(profile, "School", bellScheduleName = "Normal", rotation = rotation), ids, clock, Fixture.now)
        return SampleData.make(
            profile, db.timetables[0], db.bellSchedules.firstOrNull(), today = date("2026-10-06"), localize = localize, ids = ids, clock = clock,
            now = Fixture.now,
        ).merged(into = db)
    }

    @Test fun sampleDatabaseIsCleanForEveryProfile() {
        for (profile in UserProfile.knownValues) {
            val db = sample(profile)
            db.validate() shouldBe emptyList()
            expect(db.subjects.isNotEmpty() && db.lessons.isNotEmpty() && db.tasks.size == 1 && db.exams.size == 1)
            expect(db.subjects.all { it.name.startsWith("⟨sample.subject.") && (it.colorName as TextValue.Key).value.startsWith("palette.classic.color.") })
        }
    }

    @Test fun dayCycleTimetablesGetCycleDayLessons() {
        val db = sample(UserProfile.secondary, RotationScheme.DayCycle(DayCycle(6, date("2026-09-01"))))
        db.validate() shouldBe emptyList()
        db.lessons.map { it.occurrence.day }.toSet() shouldBe (1..6).map(DayKey::CycleDay).toSet()
    }

    @Test fun universitySampleUsesTimesAndTypes() {
        val db = sample(UserProfile.university)
        expect(db.lessons.all { it.slot is LessonSlot.Time && it.lessonType != null })
        expect(db.lessons.any { it.slot == LessonSlot.Time(time("08:00"), time("09:30")) })
        db.tasks[0].kind shouldBe TaskKind.assignment
    }

    @Test fun datesAndBringListFollowTheCalendar() {
        val db = sample(UserProfile.elementary)
        // 2026-10-06 is a Tuesday: homework due the next school day (Wednesday), exam one week later (Tuesday).
        db.tasks[0].due shouldBe TaskDue.Date(date("2026-10-07"))
        db.exams[0].date shouldBe date("2026-10-13")
        expect(db.lessons.any { it.bringList == listOf("⟨sample.bring.sportsKit⟩") })
        SampleData.nextSchoolDay(date("2026-10-09"), Weekday.workweek) shouldBe date("2026-10-12")
        SampleData.nextSchoolDay(date("2026-10-09"), emptySet()) shouldBe date("2026-10-10")
    }

    @Test fun localizerReceivesOnlyDeclaredKeys() {
        val requested = HashSet<String>()
        for (profile in UserProfile.knownValues) sample(profile) { it.key.also(requested::add) }
        requested shouldBe SampleData.allKeys.toSet()
    }

    @Test fun isDeterministic() {
        String(sample(UserProfile.secondary).encoded()) shouldBe String(sample(UserProfile.secondary).encoded())
    }
}

package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.logic.reminders.ReminderFixture
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.Fixture.zone
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.TimeZoneMode
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.entitlements.*
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.core.support.characterCount
import sk.simondev.tabula.logic.*
import sk.simondev.tabula.logic.components.VisibleLessonFields
import sk.simondev.tabula.logic.exams.ExamListModel
import sk.simondev.tabula.logic.launch.SeedKind
import sk.simondev.tabula.logic.samples.*
import sk.simondev.tabula.logic.tasks.TaskListModel
import sk.simondev.tabula.logic.tasks.TaskSegment
import java.time.Duration

class WidgetSnapshotBuilderTests {
    private val today = W.today
    private val wednesday = date("2026-10-14")

    @Test fun secondaryOnATuesdayCoversTodayTomorrowAndTheNextSchoolDay() {
        val snapshot = W.build(W.secondary, language = "sk")
        expect(snapshot.hasTimetable && snapshot.tier == Tier.pro && snapshot.version == WidgetSnapshot.currentVersion)
        expect(snapshot.localeID == "sk-SK" && snapshot.languageCode == "sk")
        expect(snapshot.timeZoneID == "Europe/Bratislava" && snapshot.followsDeviceTimeZone)
        snapshot.days.map { it.date } shouldBe listOf(today, wednesday, date("2026-10-15"))
        expect(snapshot.days.all { it.kind == WidgetSnapshot.Day.Kind.school && it.lessons.isNotEmpty() })
        // Same lessons, times, statuses, rooms and reasons as the engine.
        val database = W.secondary
        val resolver = resolver(database)
        for (day in snapshot.days) {
            val resolution = resolver.resolution(day.date)
            val entries = resolution.schedule.entries
            day.lessons.map { it.id } shouldBe entries.map { it.id.rawValue }
            for ((lesson, entry) in day.lessons.zip(entries)) {
                expect(lesson.start(sampleContext) == entry.start && lesson.end(sampleContext) == entry.end)
                expect(lesson.subject == entry.subject && lesson.status == entry.status)
                lesson.room shouldBe VisibleLessonFields.of(entry, database.timetables[0].fieldVisibility).room
                lesson.reasons.orEmpty() shouldBe resolution.reasons(entry.id)
                expect(lesson.reasons?.isEmpty() != true)
            }
        }
        val friday = date("2026-10-16")
        snapshot.followingLesson?.id shouldBe resolver.day(friday).entries.first { it.status != ResolvedLesson.Status.cancelled }.id.rawValue
    }

    @Test fun roomsFollowTheFieldRule() {
        val database = W.secondary
        val hidden = database.copy(timetables = database.timetables.map { it.copy(fieldVisibility = FieldVisibility(emptySet())) })
        expect(W.build(hidden).days.flatMap { it.lessons }.all { it.room == null })
        expect(W.build(database).days.flatMap { it.lessons }.any { it.room != null })
    }

    @Test fun fridayCoversTheWeekendUntilMonday() {
        val snapshot = W.build(W.secondary, instant(date("2026-10-16"), "12:00"))
        snapshot.days.map { it.date.isoString } shouldBe listOf("2026-10-16", "2026-10-17", "2026-10-18", "2026-10-19")
        snapshot.days.map { it.kind.name } shouldBe listOf("school", "free", "free", "school")
        expect(snapshot.days[1].lessons.isEmpty() && snapshot.days[2].lessons.isEmpty())
    }

    @Test fun holidaysAreNamedAndTheNextLessonFollowsTheBreak() {
        val snapshot = W.build(W.secondary, instant(date("2026-10-29"), "09:00"))
        snapshot.days.first() shouldBe W.day(date("2026-10-29"), WidgetSnapshot.Day.Kind.holiday, "Jesenné prázdniny")
        expect(snapshot.lastDay == date("2026-11-02") && snapshot.days.last().kind == WidgetSnapshot.Day.Kind.school)
    }

    @Test fun cancelledDayCarriesItsNote() {
        val base = SampleScenarios.elementary()
        val override = ScheduleOverride(newID(), ReminderFixture.meta, base.timetables[0].id, wednesday, OverrideChange.CancelDay("  Výlet  "))
        val day = W.build(base.copy(overrides = base.overrides + override)).day(wednesday)!!
        expect(day.kind == WidgetSnapshot.Day.Kind.cancelled && day.note == "Výlet")
        expect(day.lessons.none { it.takesPlace })
    }

    @Test fun tasksAndExamMatchTheTasksAndExamsTabs() {
        val database = W.secondary
        val snapshot = W.build(database)
        val local = sampleContext.local(W.now)
        val live = database.tasks.filter { !it.isDeleted }
        snapshot.overdueTaskCount shouldBe TaskListModel.counts(live, local).overdue
        val horizon = today.adding(days = WidgetSnapshotBuilder.taskHorizonDays)
        val expected = (TaskListModel.tasks(TaskSegment.today, live, local) + TaskListModel.tasks(TaskSegment.upcoming, live, local))
            .filter { task -> task.due?.date?.let { it <= horizon } == true }
        snapshot.tasks.map { it.id } shouldBe expected.take(WidgetSnapshotBuilder.maxTasks).map { it.id.uuid }
        expect(snapshot.tasks.isNotEmpty() && snapshot.tasks.all { it.dueDate in today..horizon })
        val next = ExamListModel.make(database, today, sampleContext).next!!.exam
        expect(snapshot.nextExam?.id == next.id.uuid && snapshot.nextExam?.date == next.date)
    }

    @Test fun noDatabaseMeansNoTimetable() {
        val none = W.build(null)
        expect(!none.hasTimetable && none.days.isEmpty() && none.tasks.isEmpty() && none.nextExam == null)
        val blank = W.build(SampleScenarios.blank()) // onboarding finished, nothing entered: a timetable without lessons
        expect(blank.hasTimetable && blank.days.all { it.lessons.isEmpty() } && blank.followingLesson == null)
        blank.days.map { it.date } shouldBe listOf(today, wednesday, date("2026-10-15"))
    }

    @Test fun fixedZoneTimetablesAreMarked() {
        val newYork = zone("America/New_York")
        val base = W.secondary
        val fixed = W.build(base.copy(settings = base.settings.copy(timeZoneMode = TimeZoneMode.Fixed("Europe/Bratislava"))))
        expect(!fixed.followsDeviceTimeZone && fixed.effectiveTimeZone(newYork) == zone("Europe/Bratislava"))
        W.build(base).effectiveTimeZone(newYork) shouldBe newYork
    }

    @Test fun longUserTextIsShortened() {
        val base = W.secondary
        val names = W.build(base.copy(subjects = base.subjects.mapIndexed { index, subject -> if (index == 0) subject.copy(name = "Ř".repeat(300)) else subject }))
            .days.flatMap { it.lessons }.map { it.subject.name }
        expect(names.all { it.characterCount <= WidgetSnapshotBuilder.maxTextLength } && "Ř".repeat(WidgetSnapshotBuilder.maxTextLength) in names)
    }

    @Test fun prebuiltResolversGiveTheSameSnapshot() {
        for (database in listOf(W.secondary, W.withCopies(2).first)) {
            val plain = W.build(database)
            // Resolvers built in another zone are not used (the snapshot stays the Bratislava one).
            for (context in listOf(sampleContext, CalendarContext(zone("Europe/London"), Weekday.monday))) {
                WidgetSnapshotBuilder.make(database, W.now, sampleContext, Tier.pro, W.enGB, "en", ScheduleResolver.all(database, context)) shouldBe plain
            }
        }
    }
}

class WidgetSnapshotStoreTests {
    @Test fun encodedSnapshotStaysSmall() {
        for (seed in listOf(SeedKind.secondary, SeedKind.university, SeedKind.elementary)) {
            for (day in listOf("2026-10-13", "2026-10-16", "2026-10-29")) {
                val size = WidgetSnapshotStore.encode(W.build(SampleScenarios.make(seed).database, instant(date(day), "10:20"))).size
                expect(size <= WidgetSnapshotBuilder.maxEncodedBytes, "$seed on $day: $size bytes")
            }
        }
    }

    @Test fun roundTripsAndIsDeterministic() {
        val database = SampleScenarios.university()
        val snapshot = W.build(database)
        val data = WidgetSnapshotStore.encode(snapshot)
        WidgetSnapshotStore.decode(data) shouldBe snapshot
        expect(WidgetSnapshotStore.encode(snapshot).contentEquals(data))
        snapshot.contentOnly shouldBe W.build(database, W.now.plusSeconds(1)).contentOnly
    }

    @Test fun rejectsNewerVersionsGarbageAndOversizedFiles() {
        val snapshot = W.build(W.secondary)
        for (version in listOf(WidgetSnapshot.currentVersion + 1, 0)) {
            WidgetSnapshotStore.decode(WidgetSnapshotStore.encode(snapshot.copy(version = version))) shouldBe null
        }
        for (bad in listOf("{\"v\":1}", "not json", "", "[]")) WidgetSnapshotStore.decode(bad.toByteArray()) shouldBe null
        WidgetSnapshotStore.decode(ByteArray(WidgetSnapshotStore.maxFileBytes + 1)) shouldBe null
    }

    @Test fun writesAtomicallyIntoTheContainerAndReadsBack() = withTempDirectory { container ->
        WidgetSnapshotStore.read(container) shouldBe null // nothing written yet
        val snapshot = W.build(W.secondary)
        WidgetSnapshotStore.write(WidgetSnapshotStore.encode(snapshot), container)
        val file = WidgetSnapshotStore.file(container)
        file.relativeTo(container).invariantSeparatorsPath shouldBe "Widgets/widget-snapshot.json"
        file.parentFile.list()!!.toList() shouldBe listOf("widget-snapshot.json")
        WidgetSnapshotStore.read(container) shouldBe snapshot
        file.writeText("garbage")
        WidgetSnapshotStore.read(container) shouldBe null
    }

    @Test fun oldFilesWithoutTheOverdueKeyStillDecode() {
        val plain = WidgetSnapshotStore.encode(W.snapshot())
        expect("\"od\"" !in String(plain)) // null is omitted
        WidgetSnapshotStore.decode(plain)?.overdueTasks shouldBe emptyList()
        val withList = W.snapshot().copy(overdueItems = listOf(W.task("Late", date("2026-10-01"))), overdueTaskCount = 1)
        val encoded = WidgetSnapshotStore.encode(withList)
        expect("\"od\"" in String(encoded))
        WidgetSnapshotStore.decode(encoded) shouldBe withList
    }
}

class WidgetOverdueSnapshotTests {
    private val base = W.secondary

    private fun withTasks(tasks: List<TaskItem>) = W.build(base.copy(tasks = base.tasks + tasks))

    @Test fun builderListsTheOverdueTasksOldestFirst() {
        val snapshot = W.build(base)
        snapshot.overdueTaskCount shouldBe 1
        val listed = snapshot.overdueTasks.single()
        expect(listed.dueDate == date("2026-10-12") && listed.title.startsWith("Laboratórny protokol"))
    }

    @Test fun listIsCappedWhileTheCountIsComplete() {
        val late = base.tasks.first { it.title.startsWith("Laboratórny") }
        val snapshot = withTasks(List(12) { late.copy(id = newID(), title = "Overdue $it", due = TaskDue.Date(date("2026-10-01").adding(days = it % 10))) })
        expect(snapshot.overdueTaskCount == 13 && snapshot.overdueTasks.size == WidgetSnapshotBuilder.maxOverdueTasks)
        snapshot.overdueTasks.map { it.dueDate } shouldBe snapshot.overdueTasks.map { it.dueDate }.sorted()
    }

    @Test fun overdueDueTodayIsAlwaysListed() {
        val template = base.tasks[0].copy(completedAt = null)
        val old = List(10) { template.copy(id = newID(), title = "Old $it", due = TaskDue.Date(date("2026-09-01").adding(days = it))) }
        val morning = template.copy(id = newID(), title = "Due this morning", due = TaskDue.DateTime(W.today, time("08:00")))
        val listed = withTasks(old + morning).overdueTasks
        expect(listed.size == WidgetSnapshotBuilder.maxOverdueTasks && listed.any { it.title == "Due this morning" })
        listed.map { it.dueDate } shouldBe listed.map { it.dueDate }.sorted()
    }

    @Test fun openCountEqualsTheTasksTab() {
        val counts = TaskListModel.counts(base.tasks.filter { !it.isDeleted }, sampleContext.local(W.now))
        W.build(base).openTaskCount shouldBe counts.today + counts.upcoming + counts.overdue
    }

    @Test fun builderSkipsEndedExamsAndListsTheNextFew() {
        fun extra(day: Int, start: String, end: String?) =
            Exam(newID(), ReminderFixture.meta, title = "Extra $start", date = W.today.adding(days = day), start = start.let(::time), end = end?.let(::time))
        val database = base.copy(exams = base.exams + listOf(extra(0, "09:00", "09:45"), extra(0, "11:00", null)))
        val early = W.build(database, instant(W.today, "08:00"))
        expect(early.nextExam == early.exams?.first() && early.nextExam?.title == "Extra 09:00")
        val later = W.build(database, instant(W.today, "10:00")) // the 09:00 exam has ended
        expect(later.exams!!.first().title == "Extra 11:00" && later.nextExam == later.exams!!.first())
        expect(later.exams!!.size in 2..WidgetSnapshotBuilder.maxExams)
        val tomorrow = W.today.adding(days = 1)
        expect(W.build(database, instant(tomorrow, "08:00")).exams!!.all { it.date >= tomorrow })
    }
}

class SnapshotBudgetTests {
    private fun size(snapshot: WidgetSnapshot) = WidgetSnapshotStore.encode(snapshot).size

    @Test fun trueWorstCaseFits() {
        val database = W.worstCase()
        val built = W.build(database)
        expect(size(built) <= WidgetSnapshotBuilder.maxEncodedBytes, size(built))
        // Today is never dropped and keeps all its lessons; the next exam survives; the count stays true.
        built.days.first().lessons.size shouldBe resolver(database).resolution(W.today).schedule.entries.size
        expect(built.days.first().date == W.today && built.days.first().lessons.size >= 12)
        expect(built.exams?.first()?.date == W.today.adding(days = 1) && built.openTaskCount!! >= 40)
        expect(built.followingLesson == null || built.followingLesson!!.date > built.lastDay!!)
        println("widget snapshot worst case: ${size(built)} B, ${built.days.size} day(s), ${built.timetables?.size ?: 0} sections")
    }

    @Test fun droppingDaysMovesTheFollowingLessonAndKeepsToday() {
        val full = W.build(W.secondary)
        val limit = size(full.copy(days = full.days.take(1))) + 200
        val trimmed = WidgetSnapshotBuilder.enforcingBudget(full, limit)
        expect(size(trimmed) <= limit)
        trimmed.days shouldBe full.days.take(1)
        // "Next lesson" after today is tomorrow's first lesson, not the one after the original range.
        trimmed.followingLesson shouldBe full.days[1].lessons.first { it.takesPlace }
        val tiny = WidgetSnapshotBuilder.enforcingBudget(full, 1_000)
        expect(size(tiny) <= 1_000 && tiny.days.first().date == W.today)
    }
}

class TimetableChoiceTests {
    @Test fun oneTimetableAddsNoSections() {
        val single = W.build(W.secondary)
        expect(single.timetables == null && single.timetableChoices.isEmpty())
        single.selecting(newID<Timetable>().uuidString) shouldBe single
    }

    @Test fun sectionsListEveryTimetableAndSelectTheChosenDays() {
        val (database, copies) = W.withCopies(1)
        val active = database.timetables[0].id
        val built = W.build(database)
        val sections = built.timetables!!
        expect(sections.map { it.id }.toSet() == setOf(active.uuid, copies[0].uuid) && sections.all { it.hasData })
        sections.single { it.isActive } shouldBe sections.first { it.id == active.uuid && it.days == null }
        // Nothing chosen / the active one / a deleted one → unchanged.
        for (id in listOf(null, active.uuidString, newID<Timetable>().uuidString, "garbage")) built.selecting(id) shouldBe built
        // The copy: its own occurrences, same dates; tasks, exams and settings are shared.
        val chosen = built.selecting(copies[0].uuidString.lowercase())!!
        chosen.days.map { it.date } shouldBe built.days.map { it.date }
        val resolver = ScheduleResolver.of(database, copies[0], sampleContext)!!
        for (day in chosen.days) day.lessons.map { it.id } shouldBe resolver.resolution(day.date).schedule.entries.map { it.id.rawValue }
        expect(chosen.days.flatMap { it.lessons }.none { lesson -> built.days.any { day -> day.lessons.any { it.id == lesson.id } } })
        expect(chosen.followingLesson != null && chosen.tasks == built.tasks && chosen.exams == built.exams && chosen.tier == built.tier)
    }

    @Test fun sectionsNeverBreakTheSizeBudgetOrTheActiveData() {
        val (database, copies) = W.withCopies(4)
        val built = W.build(database)
        val size = WidgetSnapshotStore.encode(built).size
        expect(size <= WidgetSnapshotBuilder.maxEncodedBytes, size)
        // The active timetable's data is what a one-timetable user gets.
        val reference = W.build(database.copy(timetables = database.timetables.filter { it.id !in copies }))
        expect(built.days == reference.days && built.tasks == reference.tasks)
        built.timetables!!.size shouldBe 5
        // Whatever did not fit selects to "Open Tabula" (null), never another timetable's lessons.
        for (section in built.timetables!!.filter { !it.hasData }) built.selecting(section.id.toString()) shouldBe null
        println("widget snapshot, 5 timetables: $size B, ${built.timetables!!.count { it.days != null }}/4 copies with days")
    }

    @Test fun olderSnapshotsWithoutSectionsStillDecode() {
        val (database, copies) = W.withCopies(1)
        val decoded = WidgetSnapshotStore.decode(WidgetSnapshotStore.encode(W.build(database).copy(timetables = null)))!!
        expect(decoded.timetables == null && decoded.selecting(copies[0].uuidString) == decoded)
    }

    @Test fun choicesReadTheSnapshot() {
        val (database, _) = W.withCopies(2)
        val choices = W.build(database).timetableChoices
        expect(choices.size == 3 && choices.map { it.name }.containsAll(listOf("Copy 1", "Copy 2")))
        choices.single { it.isActive }.id shouldBe database.timetables[0].id.uuidString
    }
}

class WidgetProGateTests {
    private fun decision(family: WidgetFamilyKind, tier: Tier) = WidgetProGate.decision(family, tier)

    @Test fun smallAndMediumAreFreeLargeAndLockScreenArePro() {
        for (family in WidgetFamilyKind.entries) {
            val expected = when {
                family.isLarge -> WidgetGateDecision.RequiresPro(ProFeature.largeWidgets)
                family.name.startsWith("accessory") -> WidgetGateDecision.RequiresPro(ProFeature.lockScreenWidgets)
                else -> WidgetGateDecision.Allowed
            }
            decision(family, Tier.free) shouldBe expected
            decision(family, Tier.pro) shouldBe WidgetGateDecision.Allowed
        }
    }

    @Test fun followsThePolicyTableAndTheSnapshotTier() {
        val everythingFree = FeaturePolicy(emptySet(), emptyMap())
        expect(WidgetFamilyKind.entries.all { WidgetProGate.decision(it, Tier.free, everythingFree) == WidgetGateDecision.Allowed })
        val inline = WidgetFamilyKind.accessoryInline
        WidgetProGate.decision(inline, W.build(W.secondary, tier = Tier.free)) shouldBe WidgetGateDecision.RequiresPro(ProFeature.lockScreenWidgets)
        WidgetProGate.decision(inline, W.build(W.secondary)) shouldBe WidgetGateDecision.Allowed
        // No snapshot: the "Open Tabula" view, never gated.
        WidgetProGate.decision(inline, null) shouldBe WidgetGateDecision.Allowed
        AllAccessEntitlements.tier shouldBe Tier.pro // what the app ships today
    }
}

class WidgetSnapshotBuildCacheTests {
    private val probes = listOf("2026-10-13T07:20", "2026-10-13T10:20", "2026-10-13T16:00", "2026-10-17T12:00", "2026-10-23T15:00", "2026-10-29T09:00")
        .map { instant(date(it.take(10)), it.drop(11)) }

    @Test fun reusesTheBuildWithinTheMinuteAndRebuildsOnEveryInputChange() {
        var database = W.secondary
        val cache = WidgetSnapshotBuildCache()
        val london = CalendarContext(zone("Europe/London"), Weekday.monday)
        val next = W.now.plusSeconds(60)
        fun build(at: java.time.Instant = next, tier: Tier = Tier.free, language: String = "sk", context: CalendarContext = sampleContext) =
            cache.snapshot(database, at, context, tier, W.enGB, language)
        val first = build(W.now, Tier.pro, "en")
        build(W.now + Duration.ofMillis(59_900), Tier.pro, "en") shouldBe first
        cache.buildCount shouldBe 1
        build(next, Tier.pro, "en")
        build(next, Tier.free, "en")
        build()
        cache.buildCount shouldBe 4
        database = database.copy(tasks = database.tasks.mapIndexed { index, task -> if (index == 0) task.copy(title = "Changed") else task })
        val changed = build()
        cache.buildCount shouldBe 5
        changed.contentOnly shouldBe WidgetSnapshotBuilder.make(database, next, sampleContext, Tier.free, W.enGB, "sk").contentOnly
        build(context = london)
        cache.buildCount shouldBe 6
    }

    /** The claim behind the minute key: within one minute every instant gives the same content. */
    @Test fun contentIsConstantWithinAMinute() {
        for (seed in SeedKind.entries) {
            val database = SampleScenarios.make(seed).database
            for (probe in probes) W.build(database, probe).contentOnly shouldBe W.build(database, probe + Duration.ofMillis(59_999)).contentOnly
        }
    }

    /** The builder's only comparison within a day: an exam ending at 10:45 is listed for the whole 10:44 minute and gone for the whole 10:45 one. */
    @Test fun examEndAndTaskDueFlipOnlyAtMinuteBoundaries() {
        val base = W.secondary
        val exam = base.exams[0].copy(id = newID(), date = W.today, start = time("10:00"), end = time("10:45"), completedAt = null)
        val task = base.tasks[0].copy(id = newID(), due = TaskDue.DateTime(W.today, time("10:44")), completedAt = null)
        val database = base.copy(exams = base.exams + exam, tasks = base.tasks + task)
        fun build(millis: Long) = W.build(database, instant(W.today, "10:44").plusMillis(millis))
        fun listed(millis: Long) = build(millis).upcomingExams.any { it.id == exam.id.uuid }
        listOf(0L, 59_999, 60_000, 119_999).map(::listed) shouldBe listOf(true, true, false, false)
        build(0).contentOnly shouldBe build(59_999).contentOnly
        build(60_000).contentOnly shouldBe build(119_999).contentOnly
        expect(build(60_000).overdueTaskCount == build(0).overdueTaskCount + 1)
    }

    /** The repeated hour of the DST end is a new key although its local minute is the same. */
    @Test fun aRepeatedLocalMinuteIsANewBuild() {
        val cache = WidgetSnapshotBuildCache()
        val repeated = sampleContext.resolve(date("2026-10-25"), time("02:30")) as CalendarContext.Resolution.Repeated
        for (at in listOf(repeated.earlier, repeated.later)) cache.snapshot(W.secondary, at, sampleContext, Tier.pro, W.enGB, "en")
        cache.buildCount shouldBe 2
    }
}

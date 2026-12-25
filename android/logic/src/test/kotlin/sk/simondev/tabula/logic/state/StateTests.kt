package sk.simondev.tabula.logic.state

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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking

private fun error(code: ValidationIssue.Code, id: UUID = UUID.randomUUID(), severity: ValidationIssue.Severity = ValidationIssue.Severity.error) =
    ValidationIssue(severity, code, EntityType.lesson, id)

class DatabaseMutationTests {
    private val database = SampleScenarios.secondary().database

    @Test fun upsertEditsAreStampedFieldByField() {
        val store = Store(database)
        val subject = database.subjects[0].copy(defaultRoom = "301")
        val stored = store.apply(DatabaseMutation.upsert(subject)).subjects.first { it.id == subject.id }
        stored.defaultRoom shouldBe "301"
        stored.meta.updatedAt shouldBe store.clock.last
        stored.meta.fieldClocks.keys.toList() shouldBe listOf("defaultRoom")
        expect(stored.meta.updatedAt > database.latestTimestamp)
        store.database.subjects.size shouldBe database.subjects.size
    }

    @Test fun upsertCreatesNewEntities() {
        val store = Store(SampleScenarios.blank())
        val subject = Subject(newID(), EditorEntities.placeholderMeta, store.database.timetables[0].id, "Fyzika", color = PalettePack.classic.colors[0].value)
        val created = store.apply(DatabaseMutation.upsert(subject)).subjects.single()
        created.meta.createdAt shouldBe created.meta.updatedAt
        created.meta.createdAt shouldBe store.clock.last
    }

    @Test fun deleteTombstonesAndUnknownIDFailsWithoutSideEffects() {
        val store = Store(database)
        val lesson = database.lessons[0]
        val edited = store.apply(DatabaseMutation.delete(lesson.id))
        expect(edited.lessons.first { it.id == lesson.id }.isDeleted)
        edited.lessons.size shouldBe database.lessons.size // tombstone kept for sync
        val before = store.clock.last
        val missing: EntityID<Lesson> = newID()
        expectThrows<MutationError.NotFound> { store.apply(DatabaseMutation.delete(missing)) } shouldBe MutationError.NotFound(EntityType.lesson, missing.uuid)
        store.clock.last shouldBe before
    }

    @Test fun settingsAndBatch() {
        val subject = database.subjects[1].copy(name = "Matematika (rozšírená)")
        val mutation = DatabaseMutation.batch(
            listOf(DatabaseMutation.settings { it.copy(appearance = Appearance.dark) }, DatabaseMutation.upsert(subject)), label = "test",
        )
        val edited = Store(database).apply(mutation)
        edited.settings.appearance shouldBe Appearance.dark
        expect("appearance" in edited.settings.meta.fieldClocks)
        edited.subjects.first { it.id == subject.id }.name shouldBe "Matematika (rozšírená)"
        expect(mutation.label == "test" && !mutation.replacesDatabase)
    }

    @Test fun failingBatchIsAllOrNothing() {
        val store = Store(database)
        val before = store.clock.last
        val mutation = DatabaseMutation.batch(
            listOf(DatabaseMutation.settings { it.copy(appearance = Appearance.dark) }, DatabaseMutation.delete(newID<Lesson>())),
        )
        expectThrows<MutationError> { store.apply(mutation) }
        store.clock.last shouldBe before
        store.database shouldBe database
    }

    @Test fun replaceDatabaseKeepsTheClockAheadOfTheNewData() {
        val mutation = DatabaseMutation.replaceDatabase("sample") { _, _, _ -> database }
        val replaced = mutation.apply(DatabaseMutation.emptyBase, HybridLogicalClock(7uL), Instant.EPOCH)
        replaced.database shouldBe database
        expect(replaced.clock.last > database.latestTimestamp && mutation.replacesDatabase)
    }

    @Test fun mergingIntoAnEmptyStoreAndReapplyingChangesNothing() {
        val remote = CloudRecordBatch(database.cloudRecords()).database
        val store = Store(DatabaseMutation.emptyBase, 0xC1, Instant.ofEpochSecond(1_800_000_000))
        store.apply(DatabaseMutation.mergeRemote(remote)) shouldBe database.canonicalized()
        expect(store.clock.last > database.latestTimestamp) // later local edits sort after the received data
        store.apply(DatabaseMutation.mergeRemote(remote)) shouldBe database.canonicalized()
        ShellPhase.derive(isLoading = false, problem = null, database = store.database) shouldBe ShellPhase.Main
    }
}

class MutationValidationTests {
    @Test fun newErrorsBlockExistingOnesDoNot() {
        val old = error(ValidationIssue.Code.danglingReference)
        val new = error(ValidationIssue.Code.invalidTimeRange)
        MutationValidation.verdict(listOf(old), listOf(old)) shouldBe MutationVerdict.Accepted(emptyList())
        MutationValidation.verdict(listOf(old), listOf(old, new)) shouldBe MutationVerdict.Rejected(listOf(new))
    }

    @Test fun newWarningsAreSurfacedInfosIgnored() {
        val warning = error(ValidationIssue.Code.overlappingPeriods, severity = ValidationIssue.Severity.warning)
        val info = error(ValidationIssue.Code.emptyScheduleDay, severity = ValidationIssue.Severity.info)
        MutationValidation.verdict(emptyList(), listOf(info, warning)) shouldBe MutationVerdict.Accepted(listOf(warning))
    }

    @Test fun realInvalidEditIsRejected() {
        val database = SampleScenarios.secondary().database
        val edited = Store(database).apply(DatabaseMutation.upsert(database.lessons[0].copy(subjectID = newID())))
        val verdict = MutationValidation.verdict(database.validate(), edited.validate()) as MutationVerdict.Rejected
        expect(verdict.newErrors.any { it.code == ValidationIssue.Code.danglingReference })
    }

    /** A backup that contains a validation error can be restored (replace and merge); a new error still blocks. */
    @Test fun restoreAcceptsTheBackupsOwnErrors() {
        val current = SampleScenarios.secondary().database
        val backup = current.copy(lessons = current.lessons.with(0) { copy(subjectID = newID()) })
        for (mode in BackupRestore.Mode.entries) {
            val mutation = DatabaseMutation.restore(backup, mode)
            val after = Store(current).apply(mutation).validate()
            if (mode == BackupRestore.Mode.replace) expect(MutationValidation.verdict(current.validate(), after) is MutationVerdict.Rejected)
            expect(MutationValidation.verdict(mutation, current.validate(), after) is MutationVerdict.Accepted, mode)
        }
        val fresh = error(ValidationIssue.Code.invalidTimeRange)
        MutationValidation.verdict(DatabaseMutation.restore(backup, BackupRestore.Mode.merge), emptyList(), backup.validate() + fresh) shouldBe
            MutationVerdict.Rejected(listOf(fresh))
    }
}

/** A repository whose next [remainingFailures] saves fail. */
private class FlakyRepository(var remainingFailures: Int) : TabulaRepository {
    private var stored: TabulaDatabase? = null
    var saveAttempts = 0

    override fun load(): TabulaDatabase = stored ?: throw RepositoryError.NotFound()
    override fun save(database: TabulaDatabase) {
        saveAttempts += 1
        if (remainingFailures-- > 0) throw RepositoryError.WriteFailed("disk full (test)")
        stored = database
    }
}

class PersistenceControllerTests {
    private val blank = SampleScenarios.blank()

    @Test fun loadEmptyAndLoaded(): Unit = runBlocking {
        PersistenceController(InMemoryRepository()).load() shouldBe StoreLoadOutcome.Empty
        PersistenceController(InMemoryRepository(blank)).load() shouldBe StoreLoadOutcome.Loaded(blank.canonicalized(), emptyList(), false)
    }

    @Test fun savesInOrderAndSkipsStaleGenerations(): Unit = runBlocking {
        val repository = InMemoryRepository()
        val controller = PersistenceController(repository)
        val second = SampleScenarios.secondary().database
        controller.save(second, 2) shouldBe SaveOutcome.Saved(2)
        controller.save(blank, 1) shouldBe SaveOutcome.SkippedStale(1, 2)
        repository.load() shouldBe second.canonicalized()
        controller.writeCount shouldBe 1
    }

    /** Whatever the arrival order, the stored data is the highest generation. */
    @Test fun concurrentSavesNeverRegress(): Unit = runBlocking {
        val repository = InMemoryRepository()
        val controller = PersistenceController(repository)
        List(20) { index ->
            async(kotlinx.coroutines.Dispatchers.Default) {
                controller.save(blank.copy(timetables = blank.timetables.with(0) { copy(name = "T$index") }), index)
            }
        }.awaitAll()
        controller.lastSavedGeneration shouldBe 19
        repository.load().timetables[0].name shouldBe "T19"
    }

    @Test fun failedWriteStaysPendingAndFlushRetries(): Unit = runBlocking {
        val repository = FlakyRepository(1)
        val controller = PersistenceController(repository)
        expect(controller.save(blank, 1) is SaveOutcome.Failed && controller.hasPendingChanges)
        // The flush when the app goes to the background asks for the same generation again: retried, not skipped.
        controller.save(blank, 1) shouldBe SaveOutcome.Saved(1)
        expect(!controller.hasPendingChanges)
        repository.saveAttempts shouldBe 2
    }

    @Test fun flushAfterSuccessIsANoOp(): Unit = runBlocking {
        val repository = FlakyRepository(0)
        val controller = PersistenceController(repository)
        controller.save(blank, 3) shouldBe SaveOutcome.Saved(3)
        controller.save(blank, 3) shouldBe SaveOutcome.SkippedStale(3, 3)
        repository.saveAttempts shouldBe 1
        // An older generation after a failed newer one is still refused.
        repository.remainingFailures = 1
        expect(controller.save(blank, 4) is SaveOutcome.Failed)
        controller.save(blank, 3) shouldBe SaveOutcome.SkippedStale(3, 3)
    }

    @Test fun newerFileIsReadOnly(): Unit = withTempDirectory { directory ->
        runBlocking {
            File(directory, "tabula.json").writeBytes(blank.copy(schemaVersion = 99).encoded())
            val controller = PersistenceController(FileRepository(directory))
            val loaded = controller.load() as StoreLoadOutcome.Loaded
            expect(loaded.isReadOnly)
            loaded.banners shouldBe listOf(StoreBanner.ReadOnly(99))
            controller.save(blank, 1) shouldBe SaveOutcome.ReadOnly
        }
    }

    // A launch without edits must not rewrite the store.

    @Test fun cleanLoadThenFlushWritesNothing(): Unit = withTempDirectory { directory ->
        runBlocking {
            FileRepository(directory).save(blank)
            val file = File(directory, "tabula.json")
            val before = file.readText()
            val controller = PersistenceController(FileRepository(directory))
            val loaded = (controller.load() as StoreLoadOutcome.Loaded).database
            controller.lastSavedGeneration shouldBe PersistenceController.loadedGeneration
            expect(!controller.hasPendingChanges)
            controller.save(loaded, PersistenceController.loadedGeneration) shouldBe SaveOutcome.SkippedStale(0, 0)
            controller.writeCount shouldBe 0
            file.readText() shouldBe before
            directory.list()!!.toList() shouldBe listOf("tabula.json") // no backup rotation either
            // The first edit is written as usual.
            controller.save(loaded.copy(timetables = loaded.timetables.with(0) { copy(name = "Edited") }), 1) shouldBe SaveOutcome.Saved(1)
            FileRepository(directory).load().timetables[0].name shouldBe "Edited"
        }
    }

    @Test fun recoveredLoadIsWrittenOnTheFirstFlush(): Unit = withTempDirectory { directory ->
        runBlocking {
            repeat(2) { FileRepository(directory).save(blank) } // the second save rotates the first file into the backup
            File(directory, "tabula.json").writeText("not json")
            val controller = PersistenceController(FileRepository(directory))
            val loaded = (controller.load() as StoreLoadOutcome.Loaded).database
            controller.lastSavedGeneration shouldBe -1
            controller.save(loaded, PersistenceController.loadedGeneration) shouldBe SaveOutcome.Saved(0)
            FileRepository(directory).load() shouldBe blank.canonicalized()
        }
    }

    @Test fun reportPolicy() {
        val clean = LoadReport(LoadReport.Source.primary, 1)
        expect(PersistenceController.isUnchangedOnDisk(clean))
        for (changed in listOf(
            clean.copy(source = LoadReport.Source.backup), clean.copy(migrated = true), clean.copy(isReadOnly = true),
            clean.copy(events = listOf(RecoveryEvent.DiscardedIncompleteWrite("x"))),
        )) expect(!PersistenceController.isUnchangedOnDisk(changed), changed)
    }

    @Test fun inMemoryLoadCountsAsNotWritten(): Unit = runBlocking {
        val controller = PersistenceController(InMemoryRepository(blank))
        controller.load()
        controller.lastSavedGeneration shouldBe -1
    }
}

class StoreStatusTests {
    private val database = SampleScenarios.blank()

    @Test fun reportEventsBecomeBanners() {
        val interrupted = LoadReport(LoadReport.Source.primary, 1, events = listOf(RecoveryEvent.DiscardedIncompleteWrite(".tabula.json.tmp")))
        val restored = LoadReport(
            LoadReport.Source.backup, 1,
            events = listOf(RecoveryEvent.RestoredFromBackup(CorruptionReason.Empty), RecoveryEvent.QuarantinedCorruptFile("tabula.corrupt.json")) + interrupted.events,
        )
        StoreLoadOutcome.loaded(database, restored) shouldBe StoreLoadOutcome.Loaded(database, listOf(StoreBanner.RestoredFromBackup), false)
        StoreLoadOutcome.loaded(database, interrupted) shouldBe StoreLoadOutcome.Loaded(database, listOf(StoreBanner.DiscardedIncompleteWrite), false)
    }

    @Test fun errorsMapToProblemsNeverToOnboardingExceptNotFound() {
        StoreLoadOutcome.failed(RepositoryError.NotFound()) shouldBe StoreLoadOutcome.Empty
        StoreLoadOutcome.failed(RepositoryError.Unrecoverable(CorruptionReason.Empty, CorruptionReason.Missing)) shouldBe
            StoreLoadOutcome.Failed(StoreProblem.Unrecoverable)
        StoreLoadOutcome.failed(RepositoryError.NewerSchemaUnreadable(3, "")) shouldBe StoreLoadOutcome.Failed(StoreProblem.NewerVersion(3))
        expect((StoreLoadOutcome.failed(java.io.IOException("no permission")) as StoreLoadOutcome.Failed).problem is StoreProblem.Other)
    }

    @Test fun bannerKeysAndDismissal() {
        expect(!StoreBanner.ReadOnly(2).isDismissible && StoreBanner.SaveFailed.isDismissible)
        StoreBanner.RestoredFromBackup.titleKey shouldBe "store.banner.restored.title"
    }
}

class ShellStateTests {
    private val blank = SampleScenarios.blank()

    @Test fun phases() {
        ShellPhase.derive(true, null, null) shouldBe ShellPhase.Loading
        ShellPhase.derive(false, null, null) shouldBe ShellPhase.Onboarding
        ShellPhase.derive(false, null, blank) shouldBe ShellPhase.Main
        ShellPhase.derive(false, null, blank.copy(settings = blank.settings.copy(onboardingCompletedAt = null))) shouldBe ShellPhase.Onboarding
        ShellPhase.derive(false, StoreProblem.Unrecoverable, null) shouldBe ShellPhase.Blocked(StoreProblem.Unrecoverable)
    }

    @Test fun activeTimetableFallsBackToFirstLive() {
        val first = blank.timetables[0]
        ActiveTimetable.resolve(blank)?.id shouldBe first.id
        val unknown = blank.copy(settings = blank.settings.copy(activeTimetableID = newID()))
        ActiveTimetable.resolve(unknown)?.id shouldBe first.id
        ActiveTimetable.resolve(unknown.copy(timetables = listOf(first.copy(meta = first.meta.copy(isDeleted = true))))) shouldBe null
    }

    @Test fun calendarEnvironment() {
        CalendarEnvironment.firstWeekday(Locale.US) shouldBe Weekday.sunday
        CalendarEnvironment.firstWeekday(Locale.forLanguageTag("sk-SK")) shouldBe Weekday.monday
        val settings = AppSettings.untouchedDefaults
        CalendarEnvironment.context(settings, SampleScenarios.timeZone, Locale.US) shouldBe CalendarContext(SampleScenarios.timeZone, Weekday.sunday)
        CalendarEnvironment.context(settings.copy(weekStartOverride = Weekday.saturday), SampleScenarios.timeZone, Locale.US).firstWeekday shouldBe Weekday.saturday
    }

    @Test fun clockResumesPastStoredAndDatabase() {
        val database = SampleScenarios.secondary().database
        val resumed = ClockBootstrap.resume(null, database, Instant.EPOCH)
        expect(resumed.node != 0uL && resumed.last > database.latestTimestamp)
        val stored = HybridLogicalClock(42uL, HLCTimestamp(9_999_999_999_999, 0u, 42uL))
        val kept = ClockBootstrap.resume(stored, database, SampleScenarios.referenceNow)
        (kept.node to kept.last) shouldBe (stored.node to stored.last) // already ahead: unchanged
        InMemoryClockStore().apply { save(kept) }.load()!!.last shouldBe kept.last
    }
}

class DerivedStateTests {
    private val database = SampleScenarios.secondary().database.let { it.copy(settings = it.settings.copy(timeZoneMode = TimeZoneMode.FollowDevice)) }
    private val london = ZoneId.of("Europe/London")
    private val germany = Locale.forLanguageTag("de-DE")
    private val everything = DerivedStateRebuild(context = true, formatter = true, resolvers = true)
    private val nothing = DerivedStateRebuild(context = false, formatter = false, resolvers = false)

    private fun inputs(
        database: TabulaDatabase?, zone: ZoneId = SampleScenarios.timeZone, locale: Locale = enGB, settings: AppSettings = database!!.settings,
    ) = DerivedStateInputs.of(settings, database, zone, locale)
    private fun needed(from: DerivedStateInputs?, to: DerivedStateInputs, force: Boolean = false) = DerivedStateRebuild.needed(from, to, force)

    @Test fun rebuildsOnlyWhatChanged() {
        val same = inputs(database)
        needed(null, same) shouldBe everything
        needed(same, inputs(database)) shouldBe nothing
        val otherData = database.copy(
            tasks = database.tasks + TaskItem(newID(), ReminderFixture.meta, "New"), exams = emptyList(),
            settings = database.settings.copy(globalQuietHours = QuietHours(time("21:00"), time("07:00"))),
        )
        needed(same, inputs(otherData)) shouldBe nothing
        needed(same, inputs(database.copy(lessons = database.lessons.dropLast(1)))) shouldBe nothing.copy(resolvers = true)
        expect(needed(same, inputs(database.copy(timetables = database.timetables.with(0) { copy(name = "$name (copy)") }))).resolvers)
        val clock = if (database.settings.hourCycle == HourCycle.h24) HourCycle.h12 else HourCycle.h24
        needed(same, inputs(database.copy(settings = database.settings.copy(hourCycle = clock)))) shouldBe nothing.copy(formatter = true)
        needed(same, inputs(database, zone = london)) shouldBe everything
        val language = needed(same, inputs(database, locale = germany))
        expect(language.formatter && (!language.context || language.resolvers)) // a context change always takes the resolvers with it
        val empty = inputs(null, settings = database.settings)
        expect(needed(empty, same).resolvers && needed(same, empty).resolvers)
    }

    /** A locale change and a return from the background force the context and formatter even when the inputs compare equal. */
    @Test fun forcedEnvironmentRebuildIgnoresTheEqualityShortcut() {
        val same = inputs(database)
        needed(same, same, force = true) shouldBe DerivedStateRebuild(context = true, formatter = true, resolvers = false)
        needed(null, same, force = true) shouldBe everything
        needed(same, inputs(database.copy(lessons = emptyList())), force = true) shouldBe everything
        needed(same, inputs(database, zone = london), force = true) shouldBe everything
    }

    @Test fun keptResolversResolveTheNewDataIdentically() {
        val after = database.copy(tasks = database.tasks + TaskItem(newID(), ReminderFixture.meta, "Essay"))
        expect(!needed(inputs(database), inputs(after)).resolvers)
        val (old, new) = listOf(database, after).map { ScheduleResolver.all(it, inputs(after).context) }
        old.map { it.timetable.id } shouldBe new.map { it.timetable.id }
        val dates = (-7 until 21).map { SampleScenarios.today.adding(days = it) }
        for ((a, b) in old.zip(new)) dates.map(a::resolution) shouldBe dates.map(b::resolution)
    }
}

class ForegroundRefreshPolicyTests {
    private val now = SampleScenarios.referenceNow
    private val settings = AppSettings.untouchedDefaults

    private fun fingerprint(zone: ZoneId = SampleScenarios.timeZone, locale: Locale = enGB, at: Instant = now) =
        EnvironmentFingerprint.of(settings, zone, locale, at)
    private fun decide(last: EnvironmentFingerprint?, current: EnvironmentFingerprint, at: Instant, lastAt: Instant? = now, background: Boolean = false) =
        ForegroundRefreshPolicy.shouldRefresh(background, last, lastAt, current, at)

    @Test fun refreshesWhenSomethingCouldHaveChanged() {
        val same = fingerprint()
        val soon = now.plusSeconds(10)
        expect(decide(same, same, now.plusSeconds(5), background = true))
        expect(!decide(same, same, now.plusSeconds(20)) && !decide(same, fingerprint(at = now.plusSeconds(299)), now.plusSeconds(299)))
        val later = now + ForegroundRefreshPolicy.blipRefreshAge
        expect(decide(same, fingerprint(at = later), later))
        expect(decide(same, fingerprint(zone = ZoneId.of("Europe/London"), at = soon), soon))
        expect(decide(same, fingerprint(locale = Locale.forLanguageTag("de-DE"), at = soon), soon))
        // 23:59:50 → 00:00:10 local: a new day, 20 s later.
        val beforeMidnight = instant(SampleScenarios.today, "23:59").plusSeconds(50)
        val afterMidnight = beforeMidnight.plusSeconds(20)
        expect(decide(fingerprint(at = beforeMidnight), fingerprint(at = afterMidnight), afterMidnight, lastAt = beforeMidnight))
        expect(decide(null, same, now, lastAt = null) && decide(same, same, now, lastAt = null) && decide(same, same, now.minusSeconds(60)))
    }
}

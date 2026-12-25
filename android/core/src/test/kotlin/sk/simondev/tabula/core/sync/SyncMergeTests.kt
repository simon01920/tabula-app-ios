package sk.simondev.tabula.core.sync

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.json
import sk.simondev.tabula.core.Fixture.roundTrip
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.presets.OnboardingAnswers
import sk.simondev.tabula.core.presets.OnboardingBuilder
import sk.simondev.tabula.core.sync.SyncFixture.at
import sk.simondev.tabula.core.sync.SyncFixture.hlc
import sk.simondev.tabula.core.sync.SyncFixture.subtask

/** Two devices editing one task. */
private class SyncPair(subtasks: List<Subtask> = emptyList()) {
    val a = HybridLogicalClock(0xAu)
    val b = HybridLogicalClock(0xBu)
    val base = SyncFixture.task(SyncFixture.taskID(1), "Base", a, subtasks = subtasks)

    init {
        b.receive(base.meta.updatedAt, at(0))
    }

    fun onA(task: TaskItem, millis: Long, edit: TaskItem.() -> TaskItem) = MutationStamper.stamp(task, task.edit(), a, at(millis))
    fun onB(task: TaskItem, millis: Long, edit: TaskItem.() -> TaskItem) = MutationStamper.stamp(task, task.edit(), b, at(millis))
}

class SyncMergeTests {
    private fun both(x: TaskItem, y: TaskItem): TaskItem = SyncMerge.merge(x, y).also { json(it) shouldBe json(SyncMerge.merge(y, x)) }
    private fun TaskItem.deleted(isDeleted: Boolean = true) = copy(meta = meta.copy(isDeleted = isDeleted))

    @Test fun concurrentEditsOfDifferentFieldsAreBothKept() {
        val pair = SyncPair()
        val a = pair.onA(pair.base, 100) { copy(title = "A title") }
        val merged = both(a, pair.onB(pair.base, 50) { copy(notes = "B notes", priority = TaskPriority.high) })
        expect(merged.title == "A title" && merged.notes == "B notes" && merged.priority == TaskPriority.high)
        merged.meta.updatedAt shouldBe a.meta.updatedAt
    }

    @Test fun sameFieldLaterWriteWins() {
        val pair = SyncPair()
        both(pair.onA(pair.base, 100) { copy(title = "A") }, pair.onB(pair.base, 200) { copy(title = "B") }).title shouldBe "B"
        // Clearing a field is a write like any other.
        val a1 = pair.onA(pair.base, 100) { copy(notes = "n") }
        pair.b.receive(a1.meta.updatedAt, at(150))
        val b1 = pair.onB(a1, 400) { copy(notes = null) }
        val merged = both(pair.onA(a1, 300) { copy(title = "A2") }, b1)
        expect(merged.notes == null && merged.title == "A2")
    }

    @Test fun tieOnPhysicalTimeIsBrokenByNode() {
        val pair = SyncPair()
        val a = pair.onA(pair.base, 100) { copy(title = "A") }
        val b = pair.onB(pair.base, 100) { copy(title = "B") }
        expect(a.meta.updatedAt.physicalMillis == b.meta.updatedAt.physicalMillis && a.meta.updatedAt.logical == b.meta.updatedAt.logical)
        both(a, b).title shouldBe "B" // node 0xB > 0xA
    }

    /** Identical clocks with different values only arise from hand-made data; the result is still deterministic. */
    @Test fun exactClockTieIsDeterministic() {
        val meta = EntityMeta.created(at = hlc(5))
        val merged = both(TaskItem(SyncFixture.taskID(1), meta, "apple"), TaskItem(SyncFixture.taskID(1), meta, "banana", notes = "x"))
        expect(merged.title == "banana" && merged.notes == "x")
    }

    @Test fun deleteAfterConcurrentEditWins() {
        val pair = SyncPair()
        val merged = both(pair.onA(pair.base, 500) { deleted() }, pair.onB(pair.base, 300) { copy(title = "edited earlier") })
        expect(merged.isDeleted && merged.title == "edited earlier", "fields still merge while deleted")
    }

    @Test fun editAfterDeleteResurrects() {
        val pair = SyncPair()
        val merged = both(pair.onA(pair.base, 300) { deleted() }, pair.onB(pair.base, 500) { copy(notes = "still needed") })
        expect(!merged.isDeleted && merged.notes == "still needed")
    }

    @Test fun restoreBeatsOlderTombstoneAndLaterDeleteBeatsRestore() {
        val pair = SyncPair()
        val deleted = pair.onA(pair.base, 100) { deleted() }
        val restored = MutationStamper.restore(deleted, pair.a, at(200))
        both(restored, deleted).isDeleted shouldBe false // B still has only the tombstone
        pair.b.receive(restored.meta.updatedAt, at(250))
        val deletedAgain = MutationStamper.delete(restored, pair.b, at(300))
        expect(both(restored, deletedAgain).isDeleted && both(deletedAgain, deleted).isDeleted)
    }

    @Test fun deleteAndEditInTheSameStampStaysDeleted() {
        val pair = SyncPair()
        val merged = SyncMerge.merge(pair.onA(pair.base, 100) { copy(title = "last words").deleted() }, pair.base)
        expect(merged.isDeleted && merged.title == "last words")
    }

    @Test fun childrenAreSetMergedByID() {
        val pair = SyncPair(listOf(subtask(1, "shared")))
        val a = pair.onA(pair.base, 100) { copy(subtasks = subtasks.with(0) { copy(completedAt = at(100)) } + subtask(2, "from A", 1)) }
        val b = pair.onB(pair.base, 200) { copy(subtasks = subtasks.with(0) { copy(title = "shared, renamed") } + subtask(3, "from B", 2)) }
        val merged = both(a, b)
        merged.subtasks.map { it.title } shouldBe listOf("shared, renamed", "from A", "from B")
        merged.subtasks[0].completedAt shouldBe at(100)
    }

    @Test fun childTombstoneVersusChildEdit() {
        val pair = SyncPair(listOf(subtask(1, "one"), subtask(2, "two", 1)))
        val removedOnA = pair.onA(pair.base, 300) { copy(subtasks = emptyList()) }
        expect(removedOnA.subtasks.size == 2 && removedOnA.subtasks.all { it.meta.isDeleted })
        val earlier = pair.onB(pair.base, 200) { copy(subtasks = subtasks.with(0) { copy(title = "one (earlier edit)") }) }
        val later = pair.onB(pair.base, 400) { copy(subtasks = subtasks.with(1) { copy(title = "two (later edit)") }) }
        expect(both(removedOnA, earlier).subtasks.all { it.meta.isDeleted })
        both(removedOnA, later).subtasks.associate { it.title to it.meta.isDeleted } shouldBe mapOf("one" to true, "two (later edit)" to false)
    }

    @Test fun childMergeAPI() {
        val id = SyncFixture.id<Subtask>(9, 0x5B)
        fun child(title: String, older: String) =
            Subtask(id, EntityMeta(hlc(1), hlc(2), fieldClocks = mapOf(older to hlc(1), "sortIndex" to hlc(1))), title)
        // Clocks below `createdAt` never appear; both sides are at createdAt, so the canonical bytes decide and a value beats none.
        val merged = SyncMerge.merge(child("a", "title").copy(completedAt = at(2)), child("b", "completedAt"))
        expect(merged.title == "b" && merged.completedAt == at(2))
    }

    @Test fun mismatchedIDsThrow() {
        val clock = HybridLogicalClock(1u)
        expectThrows<SyncError.IdMismatch> {
            SyncMerge.merge(SyncFixture.task(SyncFixture.taskID(1), clock = clock), SyncFixture.task(SyncFixture.taskID(2), clock = clock))
        }
    }

    @Test fun settingsCreatedOnTwoDevicesMergeFieldByField() {
        val a = HybridLogicalClock(1u)
        val b = HybridLogicalClock(2u)
        val draft = AppSettings(meta = Fixture.meta())
        val onA = MutationStamper.stamp(null, draft, a, at(0))
        val onB = MutationStamper.stamp(null, draft, b, at(10))
        val editedA = MutationStamper.stamp(onA, onA.copy(hourCycle = HourCycle.h24), a, at(20))
        val editedB = MutationStamper.stamp(onB, onB.copy(appearance = Appearance.dark), b, at(30))
        val merged = SyncMerge.merge(TabulaDatabase(settings = editedA), TabulaDatabase(settings = editedB)).settings
        expect(merged.hourCycle == HourCycle.h24 && merged.appearance == Appearance.dark && merged.meta.createdAt == onA.meta.createdAt)
    }

    /** Untouched defaults created later on another device never beat an earlier real edit. */
    @Test fun untouchedSettingsDefaultsNeverBeatAnEarlierRealEdit() {
        val a = HybridLogicalClock(0xAu)
        val onboardedA = OnboardingBuilder.makeInitialDatabase(
            OnboardingAnswers(UserProfile.secondary, "School", bellScheduleName = "Normal"), SequentialIDGenerator(0x51), a, at(0),
        )
        val dbA = onboardedA.copy(
            settings = MutationStamper.stamp(
                onboardedA.settings, onboardedA.settings.copy(hourCycle = HourCycle.h24, appearance = Appearance.dark), a, at(100),
            ),
        )
        // Device B never synced; it onboards much later, keeping every default except the profile.
        val dbB = OnboardingBuilder.makeInitialDatabase(
            OnboardingAnswers(UserProfile.university, "Uni", bellScheduleName = "Normal"), SequentialIDGenerator(0x52), HybridLogicalClock(0xBu),
            at(50_000),
        )
        dbB.settings.meta.createdAt shouldBe HLCTimestamp.zero
        dbB.settings.meta.fieldClocks.keys shouldBe setOf("profile", "onboardingCompletedAt", "activeTimetableID")
        val merged = SyncMerge.merge(dbA, dbB)
        String(merged.encoded()) shouldBe String(SyncMerge.merge(dbB, dbA).encoded())
        expect(merged.settings.hourCycle == HourCycle.h24 && merged.settings.appearance == Appearance.dark, "A's real edits survive")
        merged.settings.profile shouldBe UserProfile.university // B's later real choice wins
        merged.settings.activeTimetableID shouldBe dbB.settings.activeTimetableID
        merged.settings.meta.createdAt shouldBe HLCTimestamp.zero
        // Device C: a fresh install that has not onboarded yet.
        val freshC = MutationStamper.stamp(null, AppSettings(meta = Fixture.meta()), HybridLogicalClock(0xCu), at(90_000))
        freshC shouldBe AppSettings.untouchedDefaults
        SyncMerge.merge(merged, TabulaDatabase(settings = freshC)).settings shouldBe merged.settings
    }

    @Test fun databaseMergeUnionsEntitiesAndIsCanonical() {
        val base = Fixture.fullDatabase()
        val clockB = HybridLogicalClock(2u)
        val extra = SyncFixture.task(SyncFixture.taskID(77), "Only on A", HybridLogicalClock(1u), 5)
        val a = base.copy(tasks = base.tasks + extra)
        val b = base.copy(
            lessons = base.lessons.with(0) { MutationStamper.stamp(this, copy(room = "Moved"), clockB, at(9)) },
            exams = base.exams.with(0) { MutationStamper.delete(this, clockB, at(10)) }, reminderRules = base.reminderRules.shuffled(TestRNG(5)),
        )
        val ab = SyncMerge.merge(a, b)
        String(ab.encoded()) shouldBe String(SyncMerge.merge(b, a).encoded())
        ab shouldBe ab.canonicalized()
        expect(ab.tasks.any { it.id == extra.id } && ab.lessons.first { it.id == base.lessons[0].id }.room == "Moved")
        expect(ab.exams.first { it.id == base.exams[0].id }.isDeleted && ab.isValid)
        SyncMerge.merge(ab, ab) shouldBe ab
        TabulaDatabase.decode(ab.encoded()) shouldBe ab
    }

    /** Unknown keys from a newer version merge with the field clocks that version wrote. */
    @Test fun unknownFieldsMergeByTheirClocks() {
        val base = Fixture.fullDatabase()
        val task = base.tasks[0]
        fun withFuture(value: String, clock: HLCTimestamp, vararg notes: JSONValue) = base.copy(
            tasks = base.tasks.with(0) { copy(meta = meta.copy(updatedAt = maxOf(meta.updatedAt, clock), fieldClocks = mapOf("futureField" to clock))) },
            unknownFields = UnknownFields(root = mapOf("notes" to jsonOf(notes.toList())))
                .withFields(EntityUnknownFields(mapOf("futureField" to jsonOf(value))), EntityType.task, task.id.uuid),
        )
        fun note(id: String, body: String, clock: HLCTimestamp) = jsonObject("id" to id, "body" to body, "meta" to EntityMeta.created(at = clock))
        val older = withFuture("old", hlc(1), note("N1", "first", hlc(1)), note("N2", "only older", hlc(1)))
        val newer = withFuture("new", hlc(2), note("N1", "first, edited", hlc(3)))
        val merged = SyncMerge.merge(older, newer)
        String(merged.encoded()) shouldBe String(SyncMerge.merge(newer, older).encoded())
        merged.unknownFields.fields(of = task)?.fields?.get("futureField") shouldBe jsonOf("new")
        (merged.unknownFields.root["notes"] as JSONValue.Array).items.map { it["body"]?.stringValue } shouldBe listOf("first, edited", "only older")
    }
}

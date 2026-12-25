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
import sk.simondev.tabula.core.sync.SyncFixture.at
import sk.simondev.tabula.core.sync.SyncFixture.hlc
import sk.simondev.tabula.core.sync.SyncFixture.subtask

class MutationStamperTests {
    private val id = SyncFixture.taskID(1)

    @Test fun creationStampsEntityAndChildren() {
        val clock = HybridLogicalClock(1u)
        val task = SyncFixture.task(id, clock = clock, at = 10, subtasks = listOf(subtask(1, "a")))
        task.meta shouldBe EntityMeta.created(at = hlc(10))
        task.subtasks[0].meta shouldBe EntityMeta.created(at = hlc(10))
        clock.last shouldBe hlc(10)
    }

    @Test fun onlyChangedKeysAreBumped() {
        val clock = HybridLogicalClock(1u)
        val created = SyncFixture.task(id, clock = clock)
        val first = MutationStamper.stamp(created, created.copy(title = "New title"), clock, at(100))
        expect(first.meta.updatedAt == hlc(100) && first.meta.createdAt == hlc(0))
        for (key in EntityFieldCatalog.fieldKeys(EntityType.task)) first.meta.clock(key) shouldBe if (key == "title") hlc(100) else hlc(0)
        first.meta.fieldClocks shouldBe mapOf("title" to hlc(100)) // canonical: only the written key
        val second = MutationStamper.stamp(first, first.copy(notes = "p. 12", priority = TaskPriority.urgent), clock, at(200))
        second.meta.clock("due") shouldBe hlc(0)
        second.meta.fieldClocks shouldBe mapOf("title" to hlc(100), "notes" to hlc(200), "priority" to hlc(200))
    }

    @Test fun noChangeReturnsOldWithoutTicking() {
        val clock = HybridLogicalClock(1u)
        val created = SyncFixture.task(id, clock = clock)
        val before = clock.copy()
        MutationStamper.stamp(created, created.copy(meta = Fixture.meta()), clock, at(50)) shouldBe created // metadata in `new` is ignored
        clock shouldBe before
    }

    @Test fun metadataOfNewIsIgnoredExceptTombstone() {
        val clock = HybridLogicalClock(1u)
        val created = SyncFixture.task(id, clock = clock)
        val bogus = EntityMeta(HLCTimestamp.zero, HLCTimestamp.zero, fieldClocks = mapOf("bogus" to HLCTimestamp.zero))
        val stamped = MutationStamper.stamp(created, created.copy(title = "x", meta = bogus), clock, at(5))
        stamped.meta.createdAt shouldBe created.meta.createdAt
        stamped.meta.fieldClocks["bogus"] shouldBe null
    }

    @Test fun idMismatchThrows() {
        val clock = HybridLogicalClock(1u)
        val a = SyncFixture.task(id, clock = clock)
        val b = SyncFixture.task(SyncFixture.taskID(2), clock = clock)
        expectThrows<MutationStamper.IdMismatch> { MutationStamper.stamp(a, b, clock, at(1)) }
    }

    @Test fun childrenAreCreatedEditedAndTombstoned() {
        val clock = HybridLogicalClock(1u)
        val created = SyncFixture.task(id, clock = clock, subtasks = listOf(subtask(1, "a"), subtask(2, "b", 1)))
        // Add one, edit one, remove one.
        val edited = created.copy(subtasks = listOf(created.subtasks[0].copy(completedAt = at(1)), subtask(3, "c", 2)))
        val stamped = MutationStamper.stamp(created, edited, clock, at(100))
        val (t0, t1) = hlc(0) to hlc(100)
        expect(stamped.meta.updatedAt == t1 && stamped.meta.clock("subtasks") == t1 && stamped.meta.clock("attachments") == t0)
        val byTitle = stamped.subtasks.associateBy { it.title }
        expect(byTitle.getValue("a").meta.clock("completedAt") == t1 && byTitle.getValue("a").meta.clock("title") == t0)
        expect(byTitle.getValue("b").meta.isDeleted && byTitle.getValue("b").meta.updatedAt == t1)
        byTitle.getValue("c").meta shouldBe EntityMeta.created(at = t1)

        // A UI that hides tombstones passes the list without "b": the tombstone is carried over, no change.
        val before = clock.copy()
        MutationStamper.stamp(stamped, stamped.copy(subtasks = stamped.subtasks.filter { !it.meta.isDeleted }), clock, at(200)) shouldBe stamped
        clock shouldBe before

        // Restoring a child.
        val restored = stamped.copy(subtasks = stamped.subtasks.withFirst({ it.title == "b" }) { copy(meta = meta.copy(isDeleted = false)) })
        val back = MutationStamper.stamp(stamped, restored, clock, at(300)).subtasks.first { it.title == "b" }
        expect(!back.meta.isDeleted && back.meta.updatedAt == hlc(300))
    }

    @Test fun deleteAndRestore() {
        val clock = HybridLogicalClock(1u)
        val created = SyncFixture.task(id, clock = clock)
        val deleted = MutationStamper.delete(created, clock, at(10))
        expect(deleted.isDeleted && deleted.meta.updatedAt == hlc(10) && deleted.meta.clock("title") == hlc(0))
        val restored = MutationStamper.restore(deleted, clock, at(20))
        expect(!restored.isDeleted && restored.meta.updatedAt == hlc(20) && restored.meta.clock("title") == hlc(0))
    }

    /** The issued timestamp is after everything in `old`, even if the clock lags (another device wrote it). */
    @Test fun timestampIsAlwaysAfterOld() {
        val created = SyncFixture.task(id, clock = HybridLogicalClock(9u), at = 60_000)
        val hlc = HybridLogicalClock(1u) // knows nothing of the remote write
        val viaHLC = MutationStamper.stamp(created, created.copy(title = "late"), hlc, at(0))
        expect(viaHLC.meta.updatedAt > created.meta.updatedAt && hlc.last == viaHLC.meta.updatedAt)
        val viaSimple = MutationStamper.stamp(created, created.copy(title = "late"), TestClock(2u), at(0))
        expect(viaSimple.meta.updatedAt > created.meta.updatedAt && viaSimple.meta.updatedAt.node == 2uL)
    }

    /** Device B sets `notes` (absent on A) while A edits `title`: A's absent `notes` must stay at its old clock. */
    @Test fun absentFieldDoesNotOverwriteConcurrentRemoteSet() {
        val a = HybridLogicalClock(1u)
        val b = HybridLogicalClock(2u)
        val base = SyncFixture.task(id, clock = a)
        b.receive(base.meta.updatedAt, at(0))
        val onB = MutationStamper.stamp(base, base.copy(notes = "from B"), b, at(100))
        val onA = MutationStamper.stamp(base, base.copy(title = "from A"), a, at(200))
        val merged = SyncMerge.merge(onA, onB)
        expect(merged.notes == "from B" && merged.title == "from A")
    }

    @Test fun unknownFieldClocksNeverMove() {
        val clock = HybridLogicalClock(1u)
        val created = SyncFixture.task(id, clock = clock).let { it.copy(meta = it.meta.copy(updatedAt = hlc(5), fieldClocks = mapOf("laterField" to hlc(5)))) }
        val stamped = MutationStamper.stamp(created, created.copy(title = "t"), clock, at(9))
        stamped.meta.clock("futureField") shouldBe hlc(0)
        stamped.meta.fieldClocks shouldBe mapOf("laterField" to hlc(5), "title" to hlc(9))
    }

    @Test fun settingsAreCreatedOnTopOfUntouchedDefaults() {
        val clock = HybridLogicalClock(7u)
        MutationStamper.stamp(null, AppSettings(meta = Fixture.meta()), clock, at(50)) shouldBe AppSettings.untouchedDefaults
        clock.last shouldBe HLCTimestamp.zero // no change from the defaults, no tick
        val stamped = MutationStamper.stamp(null, AppSettings(meta = Fixture.meta(), hourCycle = HourCycle.h24), clock, at(60))
        val t = hlc(60, node = 7u)
        stamped.meta shouldBe EntityMeta(HLCTimestamp.zero, t, fieldClocks = mapOf("hourCycle" to t))
    }

    @Test fun worksForEveryEntityType() {
        val clock = HybridLogicalClock(3u)
        val db = Fixture.fullDatabase()
        val settings = MutationStamper.stamp(db.settings, db.settings.copy(appearance = Appearance.light), clock, at(1))
        settings.meta.fieldClocks shouldBe db.settings.meta.fieldClocks + ("appearance" to settings.meta.updatedAt)
        settings.meta.clock("profile") shouldBe db.settings.meta.clock("profile")
        val bell = MutationStamper.stamp(db.bellSchedules[0], db.bellSchedules[0].let { it.copy(periods = it.periods.dropLast(1)) }, clock, at(2))
        bell.meta.fieldClocks.keys shouldBe setOf("periods")
        for (entity in db.allEntities) {
            val deleted = MutationStamper.delete(entity, clock, at(3))
            expect(deleted.isDeleted && deleted.withMeta(entity.meta).toJSON() == entity.toJSON(), entity.entityType)
        }
    }
}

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
import sk.simondev.tabula.core.sync.SyncFixture.subtask
import java.time.Instant

/** One simulated device: its state, its HLC and its (possibly misbehaving) wall clock. */
private class SimDevice<State>(var state: State, val clock: HybridLogicalClock, var wall: Long, val ids: IDGenerator) {
    val now: Instant get() = at(wall)

    /** Mostly small steps forward; sometimes the same millisecond, sometimes a jump backwards. */
    fun advance(rng: TestRNG) {
        when (rng.nextInt(10)) {
            0 -> wall -= rng.nextLong(1, 5_001)
            1, 2 -> {}
            else -> wall += rng.nextLong(1, 401)
        }
    }
}

private fun SimDevice<TaskItem>.receive(other: TaskItem) {
    state = SyncMerge.merge(state, other)
    clock.receive((listOf(other.meta) + other.subtasks.map { it.meta } + other.attachments.map { it.meta }).maxOf(SyncJSON::latest), now)
}

private fun SimDevice<TaskItem>.edit(rng: TestRNG) {
    state = MutationStamper.stamp(state, randomEdit(state, ids, now, rng), clock, now)
}

/** A random local edit of a task, as a UI would produce it (UIs may or may not pass tombstoned children). */
private fun randomEdit(task: TaskItem, ids: IDGenerator, now: Instant, rng: TestRNG): TaskItem {
    val live = task.subtasks.indices.filter { !task.subtasks[it].meta.isDeleted }
    return when (rng.nextInt(10)) {
        in 0..3 -> (0..rng.nextInt(3)).fold(task) { copy, _ ->
            when (rng.nextInt(6)) {
                0 -> copy.copy(title = listOf("a", "b", "c", "d").random(rng))
                1 -> copy.copy(notes = listOf(null, "x", "y").random(rng))
                2 -> copy.copy(priority = TaskPriority.entries.random(rng))
                3 -> copy.copy(completedAt = if (rng.nextBoolean()) now else null)
                4 -> copy.copy(kind = TaskKind.knownValues.random(rng))
                else -> copy.copy(due = if (rng.nextBoolean()) TaskDue.Date(date("2026-10-0${rng.nextInt(1, 10)}")) else null)
            }
        }
        4 -> task.copy(subtasks = task.subtasks + Subtask(ids.next(), Fixture.meta(), "new", sortIndex = rng.nextInt(4)))
        5 -> live.randomOrNull(rng)?.let { index ->
            task.copy(
                subtasks = task.subtasks.with(index) {
                    when (rng.nextInt(3)) {
                        0 -> copy(title = "$title+")
                        1 -> copy(completedAt = if (completedAt == null) now else null)
                        else -> copy(sortIndex = rng.nextInt(4))
                    }
                },
            )
        } ?: task
        6 -> {
            val removed = live.randomOrNull(rng)?.let { task.subtasks - task.subtasks[it] } ?: task.subtasks
            task.copy(subtasks = if (rng.nextBoolean()) removed.filter { !it.meta.isDeleted } else removed)
        }
        7 -> if (rng.nextBoolean()) {
            task.copy(attachments = task.attachments + AttachmentRef(ids.next(), Fixture.meta(), AttachmentKind.link, url = "https://example.com/${rng.nextInt(10)}"))
        } else {
            task.copy(attachments = task.attachments - listOfNotNull(task.attachments.randomOrNull(rng)).toSet())
        }
        else -> task.copy(meta = task.meta.copy(isDeleted = !task.isDeleted)) // delete or restore
    }
}

class SyncMergePropertyTests {
    private fun merge(a: TaskItem, b: TaskItem) = SyncMerge.merge(a, b)

    /** Three devices editing one task with random interleaved merges; returns their final states. */
    private fun taskHistory(seed: Long): List<TaskItem> {
        val rng = TestRNG(seed)
        val base = SyncFixture.task(SyncFixture.taskID(1), "base", HybridLogicalClock(1u), subtasks = listOf(subtask(1, "s1"), subtask(2, "s2", 1)))
        val devices = List(3) {
            SimDevice(base, HybridLogicalClock.withRandomNode(rng, base.meta.updatedAt), rng.nextLong(-1_000, 1_001), SequentialIDGenerator(0xD0L + it))
        }
        repeat(rng.nextInt(4, 19)) {
            val index = rng.nextInt(3)
            val device = devices[index]
            device.advance(rng)
            if (rng.nextInt(4) == 0) device.receive(devices[(index + rng.nextInt(1, 3)) % 3].state) else device.edit(rng)
        }
        return devices.map { it.state }
    }

    /** 600 seeded random histories: the merge is commutative, associative, idempotent and absorbing. */
    @Test fun taskMergeIsASemilattice() {
        val budget = FailureBudget()
        var deletedOutcomes = 0
        var childTombstones = 0
        for (seed in 1L..600L) {
            val (a, b, c) = taskHistory(seed)
            val ab = merge(a, b)
            if (json(ab) != json(merge(b, a))) budget.record("seed $seed: not commutative")
            val left = merge(ab, c)
            if (json(left) != json(merge(a, merge(b, c)))) budget.record("seed $seed: not associative")
            if (json(merge(a, a)) != json(a)) budget.record("seed $seed: not idempotent")
            if (json(merge(a, ab)) != json(ab)) budget.record("seed $seed: not absorbing")
            if (left.isDeleted) deletedOutcomes += 1
            childTombstones += left.subtasks.count { it.meta.isDeleted }
        }
        budget.verify()
        // The generator really exercised tombstones.
        expect(deletedOutcomes > 20 && childTombstones > 50, "deleted $deletedOutcomes, child tombstones $childTombstones")
    }

    /**
     * Two devices edit independently and exchange snapshots in random order (stale, duplicated, out of order). After a final exchange both are
     * identical, and equal to the merge of every snapshot ever taken in any order.
     */
    @Test fun twoReplicasConverge() {
        val budget = FailureBudget()
        for (seed in 1_000L until 1_150L) {
            val rng = TestRNG(seed)
            val base = SyncFixture.task(SyncFixture.taskID(1), clock = HybridLogicalClock(1u), subtasks = listOf(subtask(1, "s")))
            val devices = List(2) { SimDevice(base, HybridLogicalClock(10uL + it.toULong(), base.meta.updatedAt), 0, SequentialIDGenerator(0xE0L + it)) }
            val snapshots = List(2) { mutableListOf(base) }
            repeat(rng.nextInt(5, 26)) {
                val index = rng.nextInt(2)
                val device = devices[index]
                device.advance(rng)
                if (rng.nextBoolean()) device.receive(snapshots[1 - index].random(rng)) else device.edit(rng)
                snapshots[index] += device.state
            }
            val final = merge(devices[0].state, devices[1].state)
            if (json(final) != json(merge(devices[1].state, devices[0].state))) budget.record("seed $seed: replicas diverge")
            if (json(snapshots.flatten().shuffled(rng).reduce(::merge)) != json(final)) budget.record("seed $seed: fold of all snapshots differs")
        }
        budget.verify()
    }

    /** Whole databases: commutative, associative, idempotent, and convergent under random exchange among three devices. */
    @Test fun databaseMergeIsASemilatticeAndConverges() {
        fun merge(a: TabulaDatabase, b: TabulaDatabase) = SyncMerge.merge(a, b)
        fun bytes(db: TabulaDatabase) = String(db.encoded())
        val budget = FailureBudget()
        for (seed in 5_000L until 5_040L) {
            val rng = TestRNG(seed)
            val base = Fixture.fullDatabase()
            val devices = List(3) { SimDevice(base, HybridLogicalClock(20uL + it.toULong(), base.latestTimestamp), it * 7L, SequentialIDGenerator(0xF0L + it)) }
            repeat(rng.nextInt(6, 21)) {
                val index = rng.nextInt(3)
                val device = devices[index]
                device.advance(rng)
                if (rng.nextInt(4) == 0) {
                    val other = devices[(index + rng.nextInt(1, 3)) % 3].state
                    device.state = merge(device.state, other)
                    device.clock.receive(other.latestTimestamp, device.now)
                } else {
                    randomDatabaseEdit(device, rng)
                }
            }
            val (a, b, c) = devices.map { it.state }
            val ab = merge(a, b)
            if (bytes(ab) != bytes(merge(b, a))) budget.record("seed $seed: not commutative")
            val left = merge(ab, c)
            if (bytes(left) != bytes(merge(a, merge(b, c)))) budget.record("seed $seed: not associative")
            if (bytes(merge(a, a)) != bytes(a.canonicalized())) budget.record("seed $seed: not idempotent")
            // Gossip until everyone has everything: all three end identical.
            val states = mutableListOf(a, b, c)
            for ((i, j) in listOf(0 to 1, 1 to 2, 2 to 0, 0 to 1)) {
                states[i] = merge(states[i], states[j])
                states[j] = merge(states[j], states[i])
            }
            if (states.map(::bytes).toSet() != setOf(bytes(left))) budget.record("seed $seed: gossip did not converge")
        }
        budget.verify()
    }

    private fun randomDatabaseEdit(device: SimDevice<TabulaDatabase>, rng: TestRNG) {
        val db = device.state
        fun <E : SyncEntity> stamp(old: E?, new: E): E = MutationStamper.stamp(old, new, device.clock, device.now)
        device.state = when (rng.nextInt(6)) {
            0 -> db.copy(
                settings = stamp(
                    db.settings,
                    db.settings.copy(
                        hourCycle = HourCycle.knownValues.random(rng),
                        appearance = if (rng.nextBoolean()) Appearance.knownValues.random(rng) else db.settings.appearance,
                    ),
                ),
            )
            1, 2 -> db.copy(
                lessons = db.lessons.with(rng.nextInt(db.lessons.size)) {
                    stamp(
                        this,
                        when (rng.nextInt(4)) {
                            0 -> copy(room = listOf("101", "Lab", null).random(rng))
                            1 -> copy(bringList = if (rng.nextBoolean()) listOf("Book") else emptyList())
                            2 -> copy(teacher = listOf("T1", "T2").random(rng))
                            else -> copy(meta = meta.copy(isDeleted = !isDeleted))
                        },
                    )
                },
            )
            3 -> db.copy(tasks = db.tasks.with(rng.nextInt(db.tasks.size)) { stamp(this, randomEdit(this, device.ids, device.now, rng)) })
            4 -> db.copy(tasks = db.tasks + stamp(null, TaskItem(device.ids.next(), Fixture.meta(), "new task")))
            else -> db.copy(exams = db.exams.with(rng.nextInt(db.exams.size)) { stamp(this, copy(topics = topics + "topic")) })
        }
    }
}

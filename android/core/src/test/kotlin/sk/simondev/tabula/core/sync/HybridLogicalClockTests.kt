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
import java.time.Instant
import kotlin.random.Random

class HybridLogicalClockTests {
    private val base = Fixture.now.toEpochMilli()
    private fun ts(offset: Long, logical: UInt, node: ULong = 7u) = HLCTimestamp(base + offset, logical, node)

    @Test fun tickFollowsWallClockAndCountsWithinAMillisecond() {
        val clock = HybridLogicalClock(7u)
        clock.tick(at(0)) shouldBe ts(0, 0u)
        clock.tick(at(0)) shouldBe ts(0, 1u)
        clock.tick(at(0)) shouldBe ts(0, 2u)
        clock.tick(at(5)) shouldBe ts(5, 0u)
        clock.last shouldBe ts(5, 0u)
    }

    @Test fun monotonicWhenWallClockJumpsBackwards() {
        val clock = HybridLogicalClock(7u)
        clock.tick(at(10_000)) shouldBe ts(10_000, 0u)
        clock.tick(at(-3_590_000)) shouldBe ts(10_000, 1u) // The user sets the device clock back one hour.
        clock.tick(at(-3_589_000)) shouldBe ts(10_000, 2u)
        clock.tick(at(10_001)) shouldBe ts(10_001, 0u)
    }

    @Test fun strictlyIncreasingUnderRandomWallClock() {
        val rng = TestRNG(0x41C)
        val clock = HybridLogicalClock(3u)
        var wall = 0L
        var previous = HLCTimestamp.zero
        val budget = FailureBudget()
        repeat(20_000) {
            when (rng.nextInt(10)) {
                0 -> wall -= rng.nextLong(1, 86_400_001) // backwards jump
                1 -> wall += rng.nextLong(1, 86_400_001) // forwards jump
                2, 3 -> {} // same millisecond
                else -> wall += rng.nextInt(6)
            }
            val next = if (rng.nextInt(5) == 0) {
                val remote = HLCTimestamp(base + wall + rng.nextLong(-5_000, 5_001), rng.nextInt(4).toUInt(), rng.nextInt(11).toULong())
                clock.receive(remote, at(wall)).also { if (it <= remote) budget.record("receive $it not after remote $remote") }
            } else {
                clock.tick(at(wall))
            }
            if (next <= previous) budget.record("$next not after $previous")
            if (next.node != 3uL) budget.record("foreign node in $next")
            previous = next
        }
        budget.verify()
    }

    @Test fun receiveTakesTheMaximumAndIncrements() {
        val clock = HybridLogicalClock(7u, ts(100, 4u))
        clock.receive(ts(500, 9u, 2u), at(200)) shouldBe ts(500, 10u) // remote ahead of both clocks
        clock.receive(ts(50, 99u, 2u), at(200)) shouldBe ts(500, 11u) // remote behind: like a local tick
        clock.receive(ts(500, 30u, 2u), at(0)) shouldBe ts(500, 31u) // same physical: max logical + 1
        clock.receive(ts(600, 3u, 2u), at(700)) shouldBe ts(700, 0u) // wall clock ahead of everything
    }

    @Test fun logicalOverflowCarriesIntoPhysical() {
        val max = UInt.MAX_VALUE
        val clock = HybridLogicalClock(7u, ts(100, max))
        clock.tick(at(100)) shouldBe ts(101, 0u)
        clock.tick(at(50)) shouldBe ts(101, 1u)
        val remote = ts(100, max, 9u)
        val received = HybridLogicalClock(7u, ts(100, 5u)).receive(remote, at(0))
        expect(received == ts(101, 0u) && received > remote)
        HybridLogicalClock(7u, ts(100, max)).receive(ts(100, max, 1u), at(100)) shouldBe ts(101, 0u)
    }

    @Test fun nodeComesFromInjectedRandomnessAndIsNeverZero() {
        val values = mutableListOf(0L, 0L, 5L)
        val zeroThenFive = object : Random() {
            override fun nextBits(bitCount: Int) = 0
            override fun nextLong() = values.removeAt(0)
        }
        HybridLogicalClock.withRandomNode(zeroThenFive).node shouldBe 5uL
        HybridLogicalClock.withRandomNode(TestRNG(11)).node shouldBe HybridLogicalClock.withRandomNode(TestRNG(11)).node
    }

    @Test fun wallClockIsClampedToTheEncodableRange() {
        val clock = HybridLogicalClock(1u)
        clock.tick(Instant.ofEpochSecond(-1_000)) shouldBe HLCTimestamp(0, 1u, 1u) // strictly after the fresh clock's zero
        clock.tick(Instant.ofEpochSecond(1_000_000_000_000_000)).physicalMillis shouldBe HLCTimestamp.maxPhysicalMillis
        HybridLogicalClock.driftMillis(of = ts(1_500, 0u), now = at(1_000)) shouldBe 500
    }

    @Test fun codableAndUsableAsTimestampClock() {
        val clock = HybridLogicalClock(ULong.MAX_VALUE - 1u, ts(1, 2u))
        Fixture.roundTrip(HybridLogicalClock, clock) shouldBe clock
        val asInterface: TimestampClock = clock
        asInterface.tick(at(0)) shouldBe ts(1, 3u, ULong.MAX_VALUE - 1u)
    }

    @Test fun resumesAfterDatabaseLatestTimestamp() {
        val base = Fixture.fullDatabase()
        val db = base.copy(
            tasks = base.tasks.with(0) {
                copy(
                    meta = meta.copy(updatedAt = ts(9_000, 5u, 99u), fieldClocks = mapOf("notes" to ts(9_000, 4u, 99u))),
                    subtasks = subtasks.with(0) { copy(meta = meta.copy(updatedAt = ts(9_500, 0u, 98u))) },
                )
            },
        )
        db.latestTimestamp shouldBe ts(9_500, 0u, 98u)
        expect(HybridLogicalClock(7u, db.latestTimestamp).tick(at(0)) > db.latestTimestamp)
    }

    @Test fun hybridLogicalClockSaturatesAtTheEndOfTime() {
        val clock = HybridLogicalClock(1u)
        val received = clock.receive(HLCTimestamp(HLCTimestamp.maxPhysicalMillis, UInt.MAX_VALUE, 99u), Fixture.now)
        expect(received.physicalMillis == HLCTimestamp.maxPhysicalMillis && received.logical == UInt.MAX_VALUE)
        clock.tick(Fixture.now) shouldBe received
    }
}

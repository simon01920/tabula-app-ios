package sk.simondev.tabula.logic.state

import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.sync.HybridLogicalClock
import sk.simondev.tabula.core.sync.latestTimestamp
import java.time.Instant
import kotlin.random.Random

/** Where this install's clock (node + last timestamp) is kept between launches. */
interface ClockStore {
    fun load(): HybridLogicalClock?
    fun save(clock: HybridLogicalClock)
}

/** A clock store in memory (tests, `-TabulaSeed`). */
class InMemoryClockStore(clock: HybridLogicalClock? = null) : ClockStore {
    private var stored = clock?.copy()

    @Synchronized override fun load(): HybridLogicalClock? = stored?.copy()
    @Synchronized override fun save(clock: HybridLogicalClock) { stored = clock.copy() }
}

/** Resuming the clock at launch. */
object ClockBootstrap {
    /**
     * The clock to use after loading [database]: the stored node (or a new random one), advanced past everything in the stored clock and
     * the database, so no timestamp is ever issued twice, also after a restore from backup or when the preferences were lost.
     */
    fun resume(stored: HybridLogicalClock?, database: TabulaDatabase?, now: Instant, random: Random = Random.Default): HybridLogicalClock {
        val clock = stored?.copy() ?: HybridLogicalClock.withRandomNode(random)
        val latest = database?.latestTimestamp
        if (latest != null && latest > clock.last) clock.receive(latest, now)
        return clock
    }
}

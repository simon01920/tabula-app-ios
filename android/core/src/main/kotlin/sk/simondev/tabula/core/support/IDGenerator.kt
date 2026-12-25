package sk.simondev.tabula.core.support

import sk.simondev.tabula.core.model.EntityID
import java.util.UUID

/** Source of new identifiers, injected into every API that creates entities. Stateful: pass the same instance along. */
interface IDGenerator {
    /** A new UUID; never repeats within the generator's lifetime. */
    fun nextUUID(): UUID
}

/** A new typed identifier (the type comes from the context: `val id: EntityID<Lesson> = ids.next()`). */
fun <Entity> IDGenerator.next(): EntityID<Entity> = EntityID(nextUUID())

/** Production generator: random (version 4) UUIDs. */
class SystemIDGenerator : IDGenerator {
    override fun nextUUID(): UUID = UUID.randomUUID()
}

/**
 * Deterministic generator for tests, previews and golden files: `NNNNNNNN-0000-4000-8000-CCCCCCCCCCCC`, where `N` is the
 * 32-bit [namespace] and `C` a 48-bit counter.
 */
class SequentialIDGenerator(val namespace: Long = 0, start: Long = 1) : IDGenerator {
    /** The counter value of the next UUID. */
    var counter: Long = start
        private set

    init {
        require(namespace in 0..0xFFFF_FFFFL && start in 0..maxCounter) { "SequentialIDGenerator arguments out of range" }
    }

    override fun nextUUID(): UUID {
        check(counter <= maxCounter) { "SequentialIDGenerator exhausted" }
        return UUID((namespace shl 32) or 0x4000, (0x8000L shl 48) or counter++)
    }

    companion object {
        const val maxCounter = (1L shl 48) - 1
    }
}

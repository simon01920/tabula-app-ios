package sk.simondev.tabula.core.sync

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import java.time.Instant

/**
 * Stamps sync metadata onto a locally changed entity. **Every local mutation must go through it** (or [delete]/[restore]); the
 * merge relies on the metadata it writes.
 *
 * [stamp] compares `old` and `new` field by field through their JSON form and issues **one** timestamp `t` for the mutation:
 * - every changed top-level key gets field clock `t`; every other field keeps its clock;
 * - `updatedAt = t`, `createdAt` is kept, `isDeleted` is taken from `new.meta`; clocks are written canonically;
 * - creating (`old == null`) stamps `createdAt = updatedAt = t` without field clocks, except the `AppSettings` singleton, which is
 *   stamped on top of `AppSettings.untouchedDefaults` so that only fields that differ from the defaults get clocks;
 * - child records are stamped the same way per child; children missing from `new` become **tombstones** so that a merge cannot
 *   resurrect them. UIs may pass lists without tombstoned children; existing tombstones are carried over;
 * - all of `new.meta` except `isDeleted` is ignored;
 * - no change at all returns `old` and does not tick the clock.
 *
 * The issued timestamp is always greater than every clock in `old`.
 */
object MutationStamper {
    /** `old` and `new` have different IDs. */
    class IdMismatch : Exception("old and new have different IDs")

    /** Stamps [new] (the edited version) against [old] (the stored version, null when creating). */
    fun <E : SyncEntity> stamp(old: E?, new: E, clock: TimestampClock, now: Instant): E {
        if (old == null) return create(new, clock, now)
        if (old.id != new.id) throw IdMismatch()

        val collections = EntityFieldCatalog.childCollections(new.entityType).keys
        val oldRecord = SyncJSON.record(old)
        val newRecord = SyncJSON.record(new).toMutableMap()
        val changed = changedKeys(oldRecord, newRecord, collections).toMutableSet()
        val plans = collections.associateWith { planChildren(oldRecord[it], newRecord[it]) }
        for ((collection, plan) in plans) if (plan.any { it.isChange }) changed += collection
        if (changed.isEmpty() && old.meta.isDeleted == new.meta.isDeleted) return old

        val floor = plans.values.flatten().fold(SyncJSON.latest(old.meta)) { latest, child -> maxOf(latest, child.floor) }
        val t = issue(clock, now, floor)
        for ((collection, plan) in plans) newRecord[collection] = JSONValue.Array(plan.map { JSONValue.Object(it.stamped(t)) })
        newRecord["meta"] = stampedMeta(old.meta, changed, new.meta.isDeleted, t).toJSON()
        return SyncJSON.decode(newRecord, new.entityType)
    }

    /** Marks [entity] deleted (a tombstone stamped now). */
    fun <E : SyncEntity> delete(entity: E, clock: TimestampClock, now: Instant): E =
        stamp(entity, entity.withDeleted(true), clock, now)

    /** Restores a tombstoned [entity] (a liveness assertion stamped now, which wins over the delete). */
    fun <E : SyncEntity> restore(entity: E, clock: TimestampClock, now: Instant): E =
        stamp(entity, entity.withDeleted(false), clock, now)

    @Suppress("UNCHECKED_CAST") // `withMeta` returns the receiver's own type.
    private fun <E : SyncEntity> E.withDeleted(isDeleted: Boolean): E = withMeta(meta.copy(isDeleted = isDeleted)) as E

    @Suppress("UNCHECKED_CAST")
    private fun <E : SyncEntity> create(new: E, clock: TimestampClock, now: Instant): E {
        if (new is AppSettings) return stamp(AppSettings.untouchedDefaults.copy(id = new.id), new as AppSettings, clock, now) as E
        val t = issue(clock, now, null)
        val record = SyncJSON.record(new).toMutableMap()
        record["meta"] = EntityMeta(t, t, new.meta.isDeleted).toJSON()
        for (collection in EntityFieldCatalog.childCollections(new.entityType).keys) {
            record[collection] = JSONValue.Array(children(record[collection]).map { JSONValue.Object(ChildPlan.Created(it).stamped(t)) })
        }
        return SyncJSON.decode(record, new.entityType)
    }

    /** Issues the mutation timestamp, strictly after [after] when given. */
    internal fun issue(clock: TimestampClock, now: Instant, after: HLCTimestamp?): HLCTimestamp {
        if (after == null) return clock.tick(now)
        if (clock is HybridLogicalClock) return clock.receive(after, now)
        val t = clock.tick(now)
        return when {
            t > after -> t
            after.logical < UInt.MAX_VALUE -> HLCTimestamp(after.physicalMillis, after.logical + 1u, t.node)
            else -> HLCTimestamp(minOf(after.physicalMillis + 1, HLCTimestamp.maxPhysicalMillis), 0u, t.node)
        }
    }

    private fun stampedMeta(old: EntityMeta, changed: Set<String>, isDeleted: Boolean, t: HLCTimestamp): EntityMeta =
        EntityMeta(old.createdAt, t, isDeleted, old.fieldClocks + changed.associateWith { t }).canonicalized()

    private fun changedKeys(old: Record, new: Record, except: Set<String> = emptySet()): Set<String> =
        (old.keys + new.keys - EntityFieldCatalog.identityKeys - except).filterTo(HashSet()) { old[it] != new[it] }

    private fun children(value: JSONValue?): List<Record> = (value as? JSONValue.Array)?.items.orEmpty().map {
        (it as? JSONValue.Object)?.members ?: throw SyncError.MalformedRecord("child is not an object")
    }

    /** What happens to one child record in a mutation. */
    private sealed interface ChildPlan {
        val isChange: Boolean get() = true
        val floor: HLCTimestamp
        fun stamped(t: HLCTimestamp): Record

        class Unchanged(val record: Record) : ChildPlan {
            override val isChange get() = false
            override val floor get() = SyncJSON.latest(SyncJSON.meta(record))
            override fun stamped(t: HLCTimestamp) = record
        }

        class Created(val record: Record) : ChildPlan {
            override val floor get() = HLCTimestamp.zero
            override fun stamped(t: HLCTimestamp) =
                record + ("meta" to EntityMeta(t, t, SyncJSON.meta(record).isDeleted).toJSON())
        }

        class Changed(val oldMeta: EntityMeta, val new: Record, val keys: Set<String>, val isDeleted: Boolean) : ChildPlan {
            override val floor get() = SyncJSON.latest(oldMeta)
            override fun stamped(t: HLCTimestamp) = new + ("meta" to stampedMeta(oldMeta, keys, isDeleted, t).toJSON())
        }
    }

    /** Diffs two child arrays by child `id`. Order of the result: `new`'s order, then tombstones. */
    private fun planChildren(old: JSONValue?, new: JSONValue?): List<ChildPlan> {
        val oldByID = children(old).associateBy { SyncJSON.id(it) }
        val newByID = children(new).asReversed().associateBy { SyncJSON.id(it) }
        val kept = children(new).map { SyncJSON.id(it) }.distinct().map { id ->
            val child = newByID.getValue(id)
            val previous = oldByID[id] ?: return@map ChildPlan.Created(child)
            val oldMeta = SyncJSON.meta(previous)
            val isDeleted = SyncJSON.meta(child).isDeleted
            val changed = changedKeys(previous, child)
            if (changed.isEmpty() && isDeleted == oldMeta.isDeleted) ChildPlan.Unchanged(previous)
            else ChildPlan.Changed(oldMeta, child, changed, isDeleted)
        }
        val missing = oldByID.filterKeys { it !in newByID }.values.map { previous ->
            val oldMeta = SyncJSON.meta(previous)
            if (oldMeta.isDeleted) ChildPlan.Unchanged(previous) else ChildPlan.Changed(oldMeta, previous, emptySet(), isDeleted = true)
        }
        return kept + missing
    }
}

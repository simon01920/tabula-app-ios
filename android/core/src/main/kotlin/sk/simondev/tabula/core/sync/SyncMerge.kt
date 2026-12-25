package sk.simondev.tabula.core.sync

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*

/**
 * State-based merge of two replicas (devices, a backup, a cloud record): commutative, associative and idempotent, so replicas that
 * exchange state in any order converge.
 *
 * **Conflict rules** (also DOMAIN_MODEL §2.2 / B4; identical on iOS):
 * 1. **Fields: last writer wins per field.** Every top-level JSON key of an entity (except `id`/`meta`) is a field with clock
 *    `meta.clock(key)`. An absent (null) field is a value like any other. `periods`, `bringList`, `topics` etc. are single fields.
 * 2. **Child collections** (`subtasks`, `attachments`) are set-merged by child `id`; child tombstones stay in the list.
 * 3. **Tombstones: the newer of (delete, latest write) wins.** An edit made after the delete resurrects the entity with all merged
 *    fields; one made before it stays deleted; an exact tie keeps the delete. Field values are merged even while deleted.
 * 4. **Metadata:** `updatedAt`, `fieldClocks`, `createdAt` = later, written canonically. Merge never issues new timestamps.
 * 5. **Unknown keys** are merged with the same field rules. Unknown root arrays of records are set-merged like child collections;
 *    other unknown root values: different values keep the one with the greater canonical bytes.
 * 6. **Duplicate IDs** within one replica (invalid data) are folded together first, so array order never decides.
 *
 * After merging remote data call `clock.receive(remote.latestTimestamp, now)` so later local edits sort after what was received.
 */
object SyncMerge {
    /** Merges two versions of the same entity. Throws [SyncError.IdMismatch] for different IDs. */
    fun <E : SyncEntity> merge(local: E, remote: E): E = SyncJSON.decode(
        SyncRecordMerger.merge(SyncJSON.record(local), SyncJSON.record(remote), childCollections(local.entityType)), local.entityType,
    )

    /** Merges two versions of the same subtask. */
    fun merge(local: Subtask, remote: Subtask): Subtask = mergeChild(local, remote, Subtask)

    /** Merges two versions of the same attachment. */
    fun merge(local: AttachmentRef, remote: AttachmentRef): AttachmentRef = mergeChild(local, remote, AttachmentRef)

    private fun <C : ChildEntity> mergeChild(local: C, remote: C, type: JSONDecodable<C>): C =
        type.fromJSON(JSONValue.Object(SyncRecordMerger.merge(SyncJSON.record(local), SyncJSON.record(remote), emptySet())))

    /**
     * Merges two databases. Entities present on one side are kept as they are. The result is canonical and has the greater
     * `schemaVersion` (callers merge only databases of the current version; the repository migrates first).
     */
    fun merge(local: TabulaDatabase, remote: TabulaDatabase): TabulaDatabase {
        val unknown = UnknownFieldsBuilder()
        val empty = TabulaDatabase(maxOf(local.schemaVersion, remote.schemaVersion), mergeSettings(local, remote, unknown))
        val merged = EntityCollection.all.fold(empty) { result, collection -> mergeCollection(collection, local, remote, result, unknown) }
        val root = mergeRoot(local.unknownFields.root, remote.unknownFields.root)
        return merged.copy(unknownFields = unknown.build(root)).canonicalized()
    }

    private fun childCollections(type: EntityType): Set<String> = EntityFieldCatalog.childCollections(type).keys

    /** Merges one entity pair including unknown keys. */
    private fun <E : SyncEntity> mergeEntity(
        a: E, unknownA: EntityUnknownFields?, b: E, unknownB: EntityUnknownFields?,
    ): Pair<E, EntityUnknownFields?> {
        if (a == b && unknownA == unknownB) return a to unknownA
        val type = a.entityType
        val merged = SyncRecordMerger.merge(
            (unknownA ?: EntityUnknownFields()).applied(SyncJSON.record(a), type),
            (unknownB ?: EntityUnknownFields()).applied(SyncJSON.record(b), type), childCollections(type),
        )
        return SyncJSON.decode<E>(merged, type) to EntityUnknownFields.extracted(merged, type)
    }

    private fun <E : SyncEntity> mergeCollection(
        collection: EntityCollection<E>, a: TabulaDatabase, b: TabulaDatabase, result: TabulaDatabase, unknown: UnknownFieldsBuilder,
    ): TabulaDatabase {
        val byIDA = collapsed(collection.get(a), a)
        val byIDB = collapsed(collection.get(b), b)
        val merged = (byIDA.keys + byIDB.keys).map { id ->
            val x = byIDA[id]
            val y = byIDB[id]
            val unknownA = x?.let(a.unknownFields::fields)
            val unknownB = y?.let(b.unknownFields::fields)
            val (entity, extra) = when {
                x != null && y != null -> mergeEntity(x, unknownA, y, unknownB)
                x != null -> x to unknownA
                else -> y!! to unknownB
            }
            unknown.set(extra, entity.entityType, id.uuid)
            entity
        }
        return collection.set(result, merged)
    }

    /** One entity per ID; duplicates are folded with the same join as across replicas. */
    private fun <E : SyncEntity> collapsed(items: List<E>, database: TabulaDatabase): Map<EntityID<*>, E> {
        val result = LinkedHashMap<EntityID<*>, E>()
        for (item in items) {
            val existing = result[item.id]
            val unknown = database.unknownFields.fields(of = item)
            result[item.id] = if (existing == null) item else mergeEntity(existing, unknown, item, unknown).first
        }
        return result
    }

    /** Both sides are always merged. If the IDs differ (invalid data): the singleton ID when either side has it, else the smaller. */
    private fun mergeSettings(a: TabulaDatabase, b: TabulaDatabase, unknown: UnknownFieldsBuilder): AppSettings {
        val ids = listOf(a.settings.id, b.settings.id)
        val id = if (AppSettings.singletonID in ids) AppSettings.singletonID else ids.min()
        val (merged, extra) = mergeEntity(
            a.settings.copy(id = id), a.unknownFields.fields(of = a.settings),
            b.settings.copy(id = id), b.unknownFields.fields(of = b.settings),
        )
        unknown.set(extra, EntityType.settings, merged.id.uuid)
        return merged
    }

    private fun mergeRoot(a: Record, b: Record): Record = (a.keys + b.keys - TabulaDatabase.rootKeys).associateWith { key ->
        val x = a[key]
        val y = b[key]
        when {
            x == null -> y!!
            y == null || x == y -> x
            SyncRecordMerger.isRecordArray(x) && SyncRecordMerger.isRecordArray(y) -> SyncRecordMerger.mergeRecordArrays(x, y)
            else -> if (SyncJSON.canonicalOrder(x, y) < 0) y else x
        }
    }
}

/**
 * The greatest HLC timestamp anywhere in the database (entity and child metadata, field clocks). Resume the device's
 * `HybridLogicalClock` after it at launch, and `receive` it after merging remote data.
 */
val TabulaDatabase.latestTimestamp: HLCTimestamp
    get() = allEntities.flatMap { entity ->
        val children = if (entity is TaskItem) entity.subtasks + entity.attachments else emptyList()
        sequenceOf(entity.meta) + children.map { it.meta }
    }.maxOf(SyncJSON::latest)

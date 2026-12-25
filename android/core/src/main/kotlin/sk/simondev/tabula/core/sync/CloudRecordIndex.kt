package sk.simondev.tabula.core.sync

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import java.util.UUID

/** Builds single records by name without encoding the others (for the send batch). */
class CloudRecordSource(private val database: TabulaDatabase) {
    // The first entity per ID wins, like the first record per name in `cloudRecords()`.
    private val entities: Map<UUID, SyncEntity> = HashMap<UUID, SyncEntity>().apply {
        for (entity in database.allEntities) putIfAbsent(entity.id.uuid, entity)
    }

    /** The record named [name], or null when no entity has that name. Only canonical uppercase UUID strings name records. */
    fun record(name: String): CloudRecord? =
        parseUUID(name)?.takeIf { it.uuidString == name }?.let(entities::get)?.let(database::cloudRecord)
}

/** A record with its payload hash, computed once. */
data class HashedCloudRecord(val record: CloudRecord, val hash: String)

/**
 * `cloudRecords()` built incrementally: the records of the previous call are kept with the entity value and unknown keys they were built
 * from; only entities that differ are encoded and hashed again. It is only a cache: any index is valid for any database.
 */
class CloudRecordIndex {
    private data class Key(val type: EntityType, val id: UUID)
    private class Entry(val entity: SyncEntity, val unknown: EntityUnknownFields?, val record: HashedCloudRecord)

    private var entries: Map<Key, Entry> = emptyMap()
    private var schemaVersion: Int? = null

    /** How many records the last [records] call encoded (the others were kept). Diagnostics and tests. */
    var lastEncodedCount = 0
        private set

    /** Every record of [database] with its hash, in `cloudRecords()` order. When an entity cannot be encoded the index is unchanged. */
    @Synchronized fun records(database: TabulaDatabase): List<HashedCloudRecord> {
        val previous = if (schemaVersion == database.schemaVersion) entries else emptyMap()
        val next = HashMap<Key, Entry>()
        var encoded = 0
        val output = database.allEntities.map { entity ->
            val key = Key(entity.entityType, entity.id.uuid)
            val unknown = database.unknownFields.fields(of = entity)
            val entry = (next[key] ?: previous[key])?.takeIf { it.entity == entity && it.unknown == unknown } ?: run {
                encoded += 1
                val record = database.cloudRecord(entity)
                Entry(entity, unknown, HashedCloudRecord(record, record.payloadHash))
            }
            next[key] = entry
            entry.record
        }.toList()
        entries = next
        schemaVersion = database.schemaVersion
        lastEncodedCount = encoded
        return output
    }
}

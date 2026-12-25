package sk.simondev.tabula.core.sync

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import java.io.File
import java.time.Instant

// Cloud sync, pure part; nothing here knows the service (iCloud on iOS, a private Google Drive folder on Android).
//
// Layout: one record per entity, record type = `EntityType` name, record name = the entity's JSON `id`, payload = the entity's canonical
// JSON incl. `meta` and unknown keys, plus the schema version. Tombstones are ordinary records whose payload has
// `meta.isDeleted = true`. Tabula never deletes a record on the server: a delete must reach devices that are offline, and the merge needs
// the tombstone's clock. A record that vanished from the server is therefore not a delete; it is simply sent again.
// Pending changes: `CloudSyncLedger.serverHashes` keeps the SHA-256 of the payload last known to be on the server. A record is pending
// iff its current payload hash differs, which is correct across restarts and crashes without an outbox.

/** Names and limits of the cloud layout. */
object CloudSyncSchema {
    const val zoneName = "Tabula"
    const val payloadField = "payload"
    const val schemaVersionField = "schemaVersion"
    /** Kept from CloudKit's 1 MB record limit so both platforms accept the same data. */
    const val maxPayloadBytes = 900_000
}

/** One entity as a cloud record. */
data class CloudRecord(val type: EntityType, val name: String, val payload: Data, val schemaVersion: Int) {
    /** SHA-256 (hex) of the payload: the version the ledger compares. */
    val payloadHash: String get() = TabulaSHA256.hexDigest(payload.bytes)
    /** True when the record cannot be saved. */
    val isTooLarge: Boolean get() = payload.count > CloudSyncSchema.maxPayloadBytes
}

/** Why a fetched record was not applied. */
sealed class CloudRecordError(message: String) : Exception(message) {
    /** Written by a newer app version (a record type or schema version this build does not know). */
    data object NewerVersion : CloudRecordError("newer version") {
        private fun readResolve(): Any = NewerVersion
    }
    /** Not a valid Tabula record (bad JSON, `id` ≠ record name, undecodable entity, over the size limit). */
    data class Malformed(val reason: String) : CloudRecordError(reason)
}

/** Every entity (tombstones included) and the settings singleton as records. */
fun TabulaDatabase.cloudRecords(): List<CloudRecord> = allEntities.map(::cloudRecord).toList()

/** The record of [entity], with the unknown keys this database keeps for it. */
internal fun TabulaDatabase.cloudRecord(entity: SyncEntity): CloudRecord =
    CloudRecord(entity.entityType, entity.id.uuidString, Data(TabulaJSON.encode(json(entity))), schemaVersion)

/** The records named [named], keyed by name; names of no entity are left out. */
fun TabulaDatabase.cloudRecords(named: Iterable<String>): Map<String, CloudRecord> {
    val source = CloudRecordSource(this)
    return named.distinct().mapNotNull(source::record).associateBy { it.name }
}

/** True when any entity (other than the settings singleton) is not deleted. */
val TabulaDatabase.hasLiveContent: Boolean get() = allEntities.drop(1).any { !it.isDeleted }

/**
 * Fetched records, decoded into a database that `SyncMerge.merge(local, remote)` can take. Every record is untrusted input: size, schema
 * version, JSON shape, `id` = record name and the entity decoding are checked; a bad record is skipped, never fatal for the batch.
 * `unknownTypeNames` are records whose type this build does not know (a newer app version).
 */
class CloudRecordBatch(records: List<CloudRecord>, unknownTypeNames: List<String> = emptyList()) {
    /** The accepted records. Settings stay `AppSettings.untouchedDefaults` (neutral in the merge) unless a settings record arrived. */
    val database: TabulaDatabase
    /** Record name → payload hash of every accepted record, re-encoded by this build, so an applied record is not pending. */
    val hashes: Map<String, String>
    /** Record name → why it was skipped. Skipped records are never applied and never acknowledged. */
    val rejected: Map<String, CloudRecordError>

    /** True when records of a newer app version were skipped: the sync position must not be saved past them. */
    val holdsBackState: Boolean get() = rejected.values.any { it == CloudRecordError.NewerVersion }

    init {
        val rejected = HashMap<String, CloudRecordError>()
        unknownTypeNames.associateWithTo(rejected) { CloudRecordError.NewerVersion }
        val accepted = HashMap<String, EntityType>()
        val entities = ArrayList<SyncEntity>()
        val unknown = UnknownFieldsBuilder()
        for (record in records) {
            try {
                entities += decode(record, unknown)
                accepted[record.name] = record.type
            } catch (error: CloudRecordError) {
                rejected[record.name] = error
            } catch (error: Exception) {
                rejected[record.name] = CloudRecordError.Malformed(error.toString())
            }
        }
        val settings = entities.lastOrNull { it is AppSettings } as AppSettings? ?: AppSettings.untouchedDefaults
        val byType = entities.groupBy { it.entityType }
        database = EntityCollection.all.fold(TabulaDatabase(settings = settings)) { result, collection -> filled(collection, result, byType) }
            .copy(unknownFields = unknown.build(emptyMap()))
        hashes = database.cloudRecords().filter { accepted[it.name] == it.type }.associate { it.name to it.payloadHash }
        this.rejected = rejected
    }

    @Suppress("UNCHECKED_CAST") // Each group holds entities of the collection's type only.
    private fun <E : SyncEntity> filled(
        collection: EntityCollection<E>, database: TabulaDatabase, byType: Map<EntityType, List<SyncEntity>>,
    ): TabulaDatabase = collection.set(database, byType[collection.type.entityType].orEmpty() as List<E>)

    private fun decode(record: CloudRecord, unknown: UnknownFieldsBuilder): SyncEntity {
        if (record.schemaVersion > TabulaDatabase.currentSchemaVersion) throw CloudRecordError.NewerVersion
        if (record.isTooLarge) throw CloudRecordError.Malformed("payload over ${CloudSyncSchema.maxPayloadBytes} bytes")
        val members = (SyncJSONParser.parse(record.payload.bytes) as? JSONValue.Object)?.members
            ?: throw CloudRecordError.Malformed("payload is not a JSON object")
        if (members["id"]?.stringValue != record.name) throw CloudRecordError.Malformed("id differs from the record name")
        SyncJSON.meta(members)
        val entity = SyncJSON.decode<SyncEntity>(members, record.type)
        unknown.set(EntityUnknownFields.extracted(members, record.type), record.type, entity.id.uuid)
        return entity
    }
}

/**
 * What the device keeps about the server, in its own file next to the store. Losing or corrupting it is safe: a fresh ledger means "first
 * sync" again, which merges by default and never drops data.
 */
data class CloudSyncLedger(
    /** Record name → payload hash last known to be on the server (sent or fetched). */
    val serverHashes: Map<String, String> = emptyMap(),
    /** Record name → what the service needs to address the record (change tag, file ID), opaque here. */
    val systemFields: Map<String, Data> = emptyMap(),
    /** The service's change position, opaque here. */
    val engineState: Data? = null,
    /** True once the first fetch for this account was applied (with the user's first-sync choice). */
    val initialSyncDone: Boolean = false,
    /** The end of the last successful fetch or send. */
    val lastSyncedAt: Instant? = null,
) : JSONEncodable {
    /**
     * The records whose current payload is not the one on the server. [skipping]: records whose server copy this build cannot merge;
     * sending ours again would conflict forever. Acknowledge a send only once the sent data is saved locally: otherwise a kill before
     * the save leaves older data on disk that the ledger then sends over the newer server copy.
     */
    fun pending(records: List<CloudRecord>, skipping: Set<String> = emptySet()): List<CloudRecord> =
        records.filter { it.name !in skipping && serverHashes[it.name] != it.payloadHash }

    /** [pending] for records whose hashes are already known ([CloudRecordIndex]): nothing is hashed here. */
    fun pendingHashed(records: List<HashedCloudRecord>, skipping: Set<String> = emptySet()): List<CloudRecord> =
        records.filter { it.record.name !in skipping && serverHashes[it.record.name] != it.hash }.map { it.record }

    /** Writes the ledger atomically. */
    fun save(to: File, fileSystem: RepositoryFileSystem = DiskFileSystem()) {
        val temporary = File(to.parentFile, ".${to.name}.tmp")
        fileSystem.createDirectory(to.parentFile)
        fileSystem.write(TabulaJSON.encode(this), temporary)
        fileSystem.replaceItem(to, temporary)
    }

    override fun toJSON() = jsonObject(
        "serverHashes" to serverHashes, "systemFields" to systemFields, "engineState" to engineState,
        "initialSyncDone" to initialSyncDone, "lastSyncedAt" to lastSyncedAt,
    )

    companion object : JSONDecodable<CloudSyncLedger> {
        /** The ledger stored in [from]; a fresh one when the file is missing or unreadable. */
        fun load(from: File): CloudSyncLedger = try {
            TabulaJSON.decode(this, from.readBytes())
        } catch (_: Exception) {
            CloudSyncLedger()
        }

        override fun fromJSON(json: JSONValue) = CloudSyncLedger(
            json.need("serverHashes", Decode.map(Decode.string)), json.need("systemFields", Decode.map(Decode.data)),
            json.opt("engineState", Decode.data), json.need("initialSyncDone", Decode.bool), json.opt("lastSyncedAt", Decode.instant),
        )
    }
}

/** What the sync status line says (Settings › sync). */
sealed interface CloudSyncStatus {
    data object Off : CloudSyncStatus
    data object NotSyncedYet : CloudSyncStatus
    data object Syncing : CloudSyncStatus
    data class Synced(val at: Instant) : CloudSyncStatus
    data object NoAccount : CloudSyncStatus
    data object QuotaExceeded : CloudSyncStatus
    data object ItemsTooLarge : CloudSyncStatus
    data object NewerAppVersion : CloudSyncStatus
    /** Swift `iCloudDataDeleted`. */
    data object CloudDataDeleted : CloudSyncStatus
}

/** The user's answer when this device and the cloud both hold data on the first sync. */
enum class FirstSyncChoice {
    /** Keep everything from both sides (field-level merge). The default. */
    merge,
    /** This device's data wins: cloud-only entities are deleted, shared ones take this device's values. */
    keepThisDevice,
    /** The cloud's data wins (Swift `useICloud`): device-only entities are deleted (as tombstones), shared ones take the cloud's values. */
    useCloud,
}

/** First-sync decision logic. */
object CloudFirstSync {
    /** Ask only when both sides hold live user data (the settings singleton alone does not count). */
    fun needsChoice(local: TabulaDatabase?, remote: TabulaDatabase): Boolean = local?.hasLiveContent == true && remote.hasLiveContent

    /**
     * The database after applying [choice]. The two non-merge choices re-stamp the losing side toward the winner, so the winner's values
     * carry the newest clocks, and merge that with the winner: every device that merges the uploaded result converges on the winner's
     * data, and nothing is dropped without a tombstone.
     */
    fun resolve(
        choice: FirstSyncChoice, local: TabulaDatabase, remote: TabulaDatabase, clock: HybridLogicalClock, now: Instant,
    ): TabulaDatabase = when (choice) {
        FirstSyncChoice.merge -> SyncMerge.merge(local, remote)
        FirstSyncChoice.keepThisDevice -> SyncMerge.merge(local, restamped(remote, local, clock, now))
        FirstSyncChoice.useCloud -> SyncMerge.merge(restamped(local, remote, clock, now), remote)
    }

    private fun restamped(loser: TabulaDatabase, winner: TabulaDatabase, clock: HybridLogicalClock, now: Instant): TabulaDatabase {
        // Untouched settings on the winning side (e.g. no settings record in the cloud) have nothing to impose.
        val settings = if (winner.settings.meta.updatedAt == HLCTimestamp.zero) loser.settings
        else MutationStamper.stamp(loser.settings, winner.settings.copy(id = loser.settings.id), clock, now)
        return EntityCollection.all.fold(loser.copy(settings = settings)) { result, collection ->
            restamped(collection, result, winner, clock, now)
        }
    }

    private fun <E : SyncEntity> restamped(
        collection: EntityCollection<E>, loser: TabulaDatabase, winner: TabulaDatabase, clock: HybridLogicalClock, now: Instant,
    ): TabulaDatabase {
        val winners = collection.get(winner).asReversed().associateBy { it.id }
        return collection.set(
            loser,
            collection.get(loser).map { entity ->
                val target = winners[entity.id]
                when {
                    target != null -> MutationStamper.stamp(entity, target, clock, now)
                    entity.isDeleted -> entity
                    else -> MutationStamper.delete(entity, clock, now)
                }
            },
        )
    }
}

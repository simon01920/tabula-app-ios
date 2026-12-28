package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.support.Decode
import sk.simondev.tabula.core.support.JSONDecodable
import sk.simondev.tabula.core.support.JSONEncodable
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.support.jsonObject
import sk.simondev.tabula.core.support.need
import java.time.Instant

/**
 * Sync metadata carried by every persisted entity and child.
 *
 * - [createdAt]: HLC timestamp of creation, and the **default field clock**: a field without an entry in [fieldClocks] was
 *   last written at `createdAt`. The `AppSettings` singleton starts at zero ([untouchedSingleton]), so any real edit on any
 *   device beats the untouched defaults another device created independently.
 * - [updatedAt]: the latest mutation of the entity (a field write, a delete or a restore); ≥ every field clock. It is the
 *   delete clock of a tombstone and the liveness clock of a live entity.
 * - [isDeleted]: tombstone flag. Deleted entities stay in the database; every consumer must skip them.
 * - [fieldClocks]: per-field HLC for field-level last-writer-wins, keyed by the field's JSON key. **A missing key means the
 *   field is at `createdAt`**; the canonical form omits entries equal to `createdAt`.
 */
data class EntityMeta(
    val createdAt: HLCTimestamp,
    val updatedAt: HLCTimestamp,
    val isDeleted: Boolean = false,
    val fieldClocks: Map<String, HLCTimestamp> = emptyMap(),
) : JSONEncodable {
    /** The effective clock of [field]. */
    fun clock(field: String): HLCTimestamp = fieldClocks[field] ?: createdAt

    /** The same metadata in canonical form. */
    fun canonicalized(): EntityMeta = copy(fieldClocks = fieldClocks.filterValues { it != createdAt })

    override fun toJSON() = jsonObject(
        "createdAt" to createdAt, "updatedAt" to updatedAt, "isDeleted" to isDeleted, "fieldClocks" to fieldClocks,
    )

    companion object : JSONDecodable<EntityMeta> {
        /** Metadata for a newly created, live entity (Swift `EntityMeta.created(at:)`). */
        fun created(at: HLCTimestamp) = EntityMeta(createdAt = at, updatedAt = at)

        /** Metadata of a fixed-ID singleton that still holds only defaults: every clock is zero. */
        val untouchedSingleton = EntityMeta(createdAt = HLCTimestamp.zero, updatedAt = HLCTimestamp.zero)

        override fun fromJSON(json: JSONValue) = EntityMeta(
            json.need("createdAt", HLCTimestamp), json.need("updatedAt", HLCTimestamp),
            json.need("isDeleted", Decode.bool), json.need("fieldClocks", Decode.map(HLCTimestamp)),
        )
    }
}

/** The persisted top-level entity kinds. The names are stable record-type names for sync and backups. */
enum class EntityType {
    timetable, subject, bellSchedule, lesson, term, calendarBreak, scheduleOverride, task, exam, reminderRule, settings, absence, grade;

    val rawValue: String get() = name

    /** Catalog key of the human-readable type name. */
    val l10nKey: String get() = "entityType.$name"
}

/** A top-level persisted entity with a stable typed ID and sync metadata. */
interface SyncEntity : JSONEncodable {
    val id: EntityID<*>
    val meta: EntityMeta
    val entityType: EntityType

    /** `copy(meta = meta)` for generic code. */
    fun withMeta(meta: EntityMeta): SyncEntity

    /** True when the entity is a tombstone. */
    val isDeleted: Boolean get() = meta.isDeleted
}

/** Companion of a [SyncEntity] type: the static side of the Swift protocol. */
interface SyncEntityType<E : SyncEntity> : JSONDecodable<E> {
    val entityType: EntityType
}

/** A child record embedded in an entity (`Subtask`, `AttachmentRef`) that is set-merged by [id]. */
interface ChildEntity : JSONEncodable {
    val id: EntityID<*>
    val meta: EntityMeta
}

/** Source of strictly increasing HLC timestamps. Stateful: pass the same instance along (`HybridLogicalClock`). */
interface TimestampClock {
    /** A timestamp strictly greater than every timestamp this clock returned before. */
    fun tick(now: Instant): HLCTimestamp
}

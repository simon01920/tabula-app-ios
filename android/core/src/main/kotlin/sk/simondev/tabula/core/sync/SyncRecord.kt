package sk.simondev.tabula.core.sync

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*

/** Errors of the sync primitives. */
sealed class SyncError(message: String) : Exception(message) {
    /** Two records with different IDs were passed where the same record was expected. */
    data class IdMismatch(val local: String, val remote: String) : SyncError("IDs differ: $local, $remote")
    /** A record's JSON is not an object, lacks `id`, or has a malformed `meta`. */
    data class MalformedRecord(val reason: String) : SyncError(reason)
}

/** The members of a record's JSON object. */
internal typealias Record = Map<String, JSONValue>

/**
 * JSON-level helpers. The sync layer works on the JSON form of entities because field clocks are keyed by JSON key, and because
 * the same code then also handles keys this version does not know.
 */
internal object SyncJSON {
    fun record(value: JSONEncodable): Record =
        (value.toJSON() as? JSONValue.Object)?.members ?: throw SyncError.MalformedRecord("value does not encode as a JSON object")

    /** Parses the `meta` member of a record. */
    fun meta(of: Record): EntityMeta {
        val meta = of["meta"] as? JSONValue.Object
        val createdAt = meta?.get("createdAt")?.stringValue?.let(HLCTimestamp::parse)
        val updatedAt = meta?.get("updatedAt")?.stringValue?.let(HLCTimestamp::parse)
        if (createdAt == null || updatedAt == null) throw SyncError.MalformedRecord("missing or malformed meta")
        val isDeleted = when (val flag = meta["isDeleted"]) {
            null -> false
            is JSONValue.Bool -> flag.value
            else -> throw SyncError.MalformedRecord("meta.isDeleted is not a Bool")
        }
        val clocks = (meta["fieldClocks"] as? JSONValue.Object)?.members.orEmpty().mapValues { (key, value) ->
            value.stringValue?.let(HLCTimestamp::parse) ?: throw SyncError.MalformedRecord("malformed field clock '$key'")
        }
        return EntityMeta(createdAt, updatedAt, isDeleted, clocks)
    }

    /** The `id` member as a string. */
    fun id(of: Record): String = of["id"]?.stringValue ?: throw SyncError.MalformedRecord("missing id")

    /** Orders values by their canonical bytes, only to break exact clock ties deterministically. */
    fun canonicalOrder(a: JSONValue, b: JSONValue): Int =
        compareScalars(TabulaJSON.encodeToString(a), TabulaJSON.encodeToString(b))

    /** The latest timestamp in [meta]. */
    fun latest(meta: EntityMeta): HLCTimestamp = maxOf(meta.createdAt, meta.updatedAt, *meta.fieldClocks.values.toTypedArray())

    /** Decodes a record as an entity of [type]. The caller vouches that [E] is that type. */
    @Suppress("UNCHECKED_CAST")
    fun <E : SyncEntity> decode(record: Record, type: EntityType): E = type.type.fromJSON(JSONValue.Object(record)) as E
}

/**
 * Field-level last-writer-wins merge of two versions of one record (an entity or a child record) in JSON form.
 *
 * - Every top-level key except `id`/`meta` is a field with clock `meta.clock(key)`. The value with the greater clock wins; an
 *   absent key is a value ("unset"). Equal clocks with different values (only possible for hand-made data) are decided by the
 *   canonical bytes (an absent value loses), so the merge stays commutative.
 * - Keys in `childCollections` are set-merged by child `id` with the same rules per child.
 * - Tombstones: a deleted version's delete clock is its `updatedAt`; a live version asserts liveness at its `updatedAt`. The merged
 *   record is deleted iff the greatest delete clock is ≥ the greatest liveness clock.
 * - Merged meta: `updatedAt` = max, `fieldClocks` = per-key max of the effective clocks, `createdAt` = **max** (replicas share it in
 *   practice; for differing values max is the only choice that keeps the merge a join), written canonically.
 */
internal object SyncRecordMerger {
    fun merge(a: Record, b: Record, childCollections: Set<String>): Record {
        val id = SyncJSON.id(a)
        if (id != SyncJSON.id(b)) throw SyncError.IdMismatch(id, SyncJSON.id(b))
        val metaA = SyncJSON.meta(a)
        val metaB = SyncJSON.meta(b)
        val keys = a.keys + b.keys + metaA.fieldClocks.keys + metaB.fieldClocks.keys - EntityFieldCatalog.identityKeys

        val merged = HashMap<String, JSONValue>()
        merged["id"] = JSONValue.Text(id)
        val clocks = HashMap<String, HLCTimestamp>()
        for (key in keys) {
            val clockA = metaA.clock(key)
            val clockB = metaB.clock(key)
            clocks[key] = maxOf(clockA, clockB)
            if (key in childCollections) {
                merged[key] = mergeRecordArrays(a[key], b[key])
            } else {
                pick(a[key], clockA, b[key], clockB)?.let { merged[key] = it }
            }
        }
        val isDeleted = when {
            metaA.isDeleted == metaB.isDeleted -> metaA.isDeleted
            metaA.isDeleted -> metaA.updatedAt >= metaB.updatedAt
            else -> metaB.updatedAt >= metaA.updatedAt
        }
        merged["meta"] = EntityMeta(
            maxOf(metaA.createdAt, metaB.createdAt), maxOf(metaA.updatedAt, metaB.updatedAt), isDeleted, clocks,
        ).canonicalized().toJSON()
        return merged
    }

    /**
     * Set-merge of two arrays of records by `id` (missing or non-array values count as empty). Records on one side are kept
     * verbatim. Output in canonical child order: by integer `sortIndex` when present, then by `id`.
     */
    fun mergeRecordArrays(a: JSONValue?, b: JSONValue?): JSONValue {
        val left = recordsByID(a)
        val right = recordsByID(b)
        val merged = (left.keys + right.keys).map { id ->
            val x = left[id]
            val y = right[id]
            id to if (x != null && y != null) merge(x, y, emptySet()) else x ?: y!!
        }
        val order = compareBy<Pair<String, Record>> { (it.second["sortIndex"] as? JSONValue.Integer)?.value ?: Long.MIN_VALUE }
            .thenComparing { x, y -> compareScalars(x.first, y.first) }
        return JSONValue.Array(merged.sortedWith(order).map { JSONValue.Object(it.second) })
    }

    /** True when [value] is an array whose elements all look like records (`id` string + valid `meta`). */
    fun isRecordArray(value: JSONValue): Boolean = value is JSONValue.Array && value.items.all { item ->
        item is JSONValue.Object && item["id"]?.stringValue != null && try {
            SyncJSON.meta(item.members)
            true
        } catch (_: SyncError) {
            false
        }
    }

    private fun recordsByID(value: JSONValue?): Map<String, Record> {
        val byID = LinkedHashMap<String, Record>()
        for (item in (value as? JSONValue.Array)?.items.orEmpty()) {
            val record = (item as? JSONValue.Object)?.members ?: throw SyncError.MalformedRecord("child is not an object")
            val id = SyncJSON.id(record)
            // Duplicate IDs (a validation error) are folded together.
            byID[id] = byID[id]?.let { merge(it, record, emptySet()) } ?: record
        }
        return byID
    }

    private fun pick(a: JSONValue?, clockA: HLCTimestamp, b: JSONValue?, clockB: HLCTimestamp): JSONValue? = when {
        clockA != clockB -> if (clockA > clockB) a else b
        a == null -> b
        b == null -> a
        else -> if (SyncJSON.canonicalOrder(a, b) < 0) b else a
    }
}

package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.support.*
import java.util.UUID

// Forward compatibility for object keys (DOMAIN_MODEL Appendix B4). A newer app version may add fields to an entity or child, or
// whole new entity arrays to the database root. An older version must keep those keys when it re-saves the database, otherwise
// every save by an older device would erase a newer device's data. `TabulaDatabase` records every key it does not know in a side
// table while decoding and merges the keys back while encoding (known keys win).
//
// Scope: the database root, every entity (including settings) and every child record. Keys *inside* embedded value objects are
// not preserved: a schema change there needs a version bump.

/** The JSON keys this app version knows, per entity type. A test checks the lists against the types' `toJSON`. */
object EntityFieldCatalog {
    /** Keys every entity and child record carries besides its fields. */
    val identityKeys: Set<String> = setOf("id", "meta")

    /** The field keys (excluding `id` and `meta`) of a top-level entity of [type]. */
    fun fieldKeys(type: EntityType): Set<String> = fields.getValue(type)

    private val fields: Map<EntityType, Set<String>> = EntityType.entries.associateWith { type ->
        when (type) {
            EntityType.settings -> setOf(
                "profile", "onboardingCompletedAt", "activeTimetableID", "weekStartOverride", "hourCycle", "timeZoneMode",
                "appearance", "palettePackID", "globalQuietHours", "timeSensitivePolicy", "alarmPolicy", "syncEnabled",
                "gridLayout", "absenceTrackingEnabled", "absenceMode", "absenceDefaultAllowance", "absencePeriod",
                "absenceTypeAllowances", "absenceUntrackedTypes", "absenceSettingsCustomized", "quietDuringLessons",
            )
            EntityType.timetable -> setOf(
                "name", "emoji", "enabledDays", "rotation", "rotationWeekStart", "timeStructure", "fieldVisibility",
                "defaultView", "density", "palettePackID", "sortIndex",
            )
            EntityType.subject -> setOf(
                "timetableID", "name", "shortName", "color", "colorName", "symbol", "defaultRoom", "defaultBuilding",
                "defaultTeacher", "notes", "sortIndex", "absenceAllowances", "creditsHundredths", "creditsEarned",
            )
            EntityType.bellSchedule -> setOf("timetableID", "name", "periods")
            EntityType.lesson -> setOf(
                "timetableID", "subjectID", "occurrence", "slot", "validity", "room", "building", "teacher", "lessonType",
                "notes", "bringList", "link",
            )
            EntityType.term -> setOf("timetableID", "name", "range")
            EntityType.calendarBreak -> setOf("timetableID", "name", "range", "kind")
            EntityType.scheduleOverride -> setOf("timetableID", "date", "change")
            EntityType.task -> setOf(
                "title", "kind", "subjectID", "timetableID", "due", "linkedLesson", "priority", "notes", "repeatRule",
                "completedAt", "subtasks", "attachments", "reminderOverride", "examID", "durationMinutes",
            )
            EntityType.exam -> setOf(
                "timetableID", "subjectID", "title", "kind", "date", "start", "end", "room", "building", "topics", "notes",
                "reminderOverride", "completedAt",
            )
            EntityType.reminderRule -> setOf("target", "offsets", "followUp", "tier", "quietHours", "isEnabled", "origin")
            EntityType.absence -> setOf("timetableID", "lessonID", "date", "subjectID", "lessonType")
            EntityType.grade -> setOf("timetableID", "subjectID", "title", "valueHundredths", "weightHundredths", "date", "examID")
        }
    }

    private val taskChildren = mapOf(
        "subtasks" to setOf("title", "completedAt", "sortIndex"),
        "attachments" to setOf("kind", "title", "fileName", "url", "contentType", "byteCount", "sortIndex"),
    )

    /** Collection JSON key → field keys of its child records (excluding `id` and `meta`). Set-merged by child `id` during sync. */
    fun childCollections(type: EntityType): Map<String, Set<String>> = if (type == EntityType.task) taskChildren else emptyMap()

    /** [fieldKeys] plus [identityKeys]. */
    internal fun knownKeys(type: EntityType): Set<String> = known.getValue(type)

    private val known: Map<EntityType, Set<String>> = fields.mapValues { it.value + identityKeys }
}

/** Unknown keys of one entity (and of its child records), preserved for re-encoding. */
data class EntityUnknownFields(
    /** Unknown top-level keys of the entity object. */
    val fields: Map<String, JSONValue> = emptyMap(),
    /** Unknown keys of child records: collection key (`"subtasks"`) → child ID → unknown keys. */
    val children: Map<String, Map<UUID, Map<String, JSONValue>>> = emptyMap(),
) {
    val isEmpty: Boolean get() = fields.isEmpty() && children.values.all { byID -> byID.values.all { it.isEmpty() } }

    /** [target] (the members of an entity of [type]) with the unknown keys added. Keys it has or this version knows win. */
    fun applied(target: Map<String, JSONValue>, type: EntityType): Map<String, JSONValue> {
        if (isEmpty) return target
        val result = target.toMutableMap()
        addUnknown(fields, result, EntityFieldCatalog.knownKeys(type))
        for ((collection, childFields) in EntityFieldCatalog.childCollections(type)) {
            val byID = children[collection] ?: continue
            val items = (result[collection] as? JSONValue.Array)?.items ?: continue
            result[collection] = JSONValue.Array(
                items.map { item ->
                    val extra = item["id"]?.stringValue?.let(::parseUUID)?.let(byID::get)
                    if (extra == null) return@map item
                    val child = (item as JSONValue.Object).members.toMutableMap()
                    addUnknown(extra, child, childFields + EntityFieldCatalog.identityKeys)
                    JSONValue.Object(child)
                },
            )
        }
        return result
    }

    private fun addUnknown(extra: Map<String, JSONValue>, target: MutableMap<String, JSONValue>, known: Set<String>) {
        for ((key, value) in extra) if (key !in known) target.putIfAbsent(key, value)
    }

    /**
     * A copy without keys that this version knows, without empty child entries and without entries for child IDs that are not in
     * [childIDs] (collection → existing child IDs).
     */
    internal fun pruned(type: EntityType, childIDs: Map<String, Set<UUID>>): EntityUnknownFields {
        val kept = EntityFieldCatalog.childCollections(type).mapNotNull { (collection, childFields) ->
            val known = childFields + EntityFieldCatalog.identityKeys
            val byID = children[collection].orEmpty().filterKeys { it in childIDs[collection].orEmpty() }
                .mapValues { (_, extra) -> extra - known }.filterValues { it.isNotEmpty() }
            if (byID.isEmpty()) null else collection to byID
        }
        return EntityUnknownFields(fields - EntityFieldCatalog.knownKeys(type), kept.toMap())
    }

    companion object {
        /** The unknown keys of [from] (the full members of an entity of [type]). */
        fun extracted(from: Map<String, JSONValue>, type: EntityType): EntityUnknownFields {
            val children = EntityFieldCatalog.childCollections(type).mapNotNull { (collection, childFields) ->
                val known = childFields + EntityFieldCatalog.identityKeys
                val byID = LinkedHashMap<UUID, Map<String, JSONValue>>()
                for (item in (from[collection] as? JSONValue.Array)?.items.orEmpty()) {
                    val id = item["id"]?.stringValue?.let(::parseUUID) ?: continue
                    val extra = (item as JSONValue.Object).members - known
                    if (extra.isNotEmpty()) byID[id] = extra
                }
                if (byID.isEmpty()) null else collection to byID
            }
            return EntityUnknownFields(from - EntityFieldCatalog.knownKeys(type), children.toMap())
        }
    }
}

/** Every JSON key of a database this app version does not understand, kept so that re-encoding writes it back unchanged. */
data class UnknownFields(
    /** Unknown keys of the database root object, e.g. an entity array added by a newer version. */
    val root: Map<String, JSONValue> = emptyMap(),
    /** Unknown keys per entity: entity type → entity ID → keys. */
    val entities: Map<EntityType, Map<UUID, EntityUnknownFields>> = emptyMap(),
) {
    val isEmpty: Boolean get() = root.isEmpty() && entities.values.all { byID -> byID.values.all { it.isEmpty } }

    /** The unknown keys recorded for the entity of [type] with [id], if any. */
    fun fields(type: EntityType, id: UUID): EntityUnknownFields? = entities[type]?.get(id)

    /** The unknown keys recorded for [of], if any. */
    fun fields(of: SyncEntity): EntityUnknownFields? = fields(of.entityType, of.id.uuid)

    /** Records [value] for the entity of [type] with [id]; null or an empty value removes the entry (Swift `setFields`). */
    fun withFields(value: EntityUnknownFields?, type: EntityType, id: UUID): UnknownFields {
        val byID = entities[type].orEmpty()
        val changed = if (value == null || value.isEmpty) byID - id else byID + (id to value)
        return copy(entities = if (changed.isEmpty()) entities - type else entities + (type to changed))
    }
}

/** Collects unknown keys of many entities without copying the table for each one. */
internal class UnknownFieldsBuilder {
    private val entities = HashMap<EntityType, HashMap<UUID, EntityUnknownFields>>()

    fun set(value: EntityUnknownFields?, type: EntityType, id: UUID) {
        if (value == null || value.isEmpty) entities[type]?.remove(id) else entities.getOrPut(type) { HashMap() }[id] = value
    }

    fun build(root: Map<String, JSONValue>) = UnknownFields(root, entities.filterValues { it.isNotEmpty() })
}

package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.TimetableCoreInfo
import java.util.UUID
import kotlin.reflect.KClass

/**
 * The persisted schema root: every entity of the app plus the settings singleton.
 *
 * - Decoding does **not** reject other schema versions; the repository decides (migration / read-only mode).
 * - **Deterministic encoding:** every entity array is written sorted by `id`, every set sorted, every object's keys sorted. The
 *   same logical database always yields the same bytes, on iOS and Android.
 * - Missing arrays decode as empty. Tombstoned entities are part of the database.
 * - **Unknown keys survive**: keys that this version does not know are kept in [unknownFields] and written back.
 */
data class TabulaDatabase(
    val schemaVersion: Int = currentSchemaVersion,
    val settings: AppSettings,
    val timetables: List<Timetable> = emptyList(),
    val subjects: List<Subject> = emptyList(),
    val bellSchedules: List<BellSchedule> = emptyList(),
    val lessons: List<Lesson> = emptyList(),
    val terms: List<Term> = emptyList(),
    val breaks: List<CalendarBreak> = emptyList(),
    val overrides: List<ScheduleOverride> = emptyList(),
    val tasks: List<TaskItem> = emptyList(),
    val exams: List<Exam> = emptyList(),
    val reminderRules: List<ReminderRule> = emptyList(),
    /** Missed lessons. Synced and backed up; never shared or exported. */
    val absences: List<Absence> = emptyList(),
    /** Grades. Synced and backed up; never shared or exported. */
    val grades: List<Grade> = emptyList(),
    /** Keys written by a newer app version. Entries of entities that are no longer in the database are ignored on encode. */
    val unknownFields: UnknownFields = UnknownFields(),
) : JSONEncodable {
    /**
     * A copy with every array sorted by `id`, task children in canonical order and [unknownFields] restricted to what encoding
     * writes: `canonicalized() == decode(encoded())`.
     */
    fun canonicalized(): TabulaDatabase = EntityCollection.all
        .fold(this) { database, collection -> collection.sorted(database) }
        .let { it.copy(tasks = it.tasks.map(TaskItem::canonicalized), unknownFields = prunedUnknownFields()) }

    /** Canonical JSON bytes. */
    fun encoded(pretty: Boolean = false): ByteArray = TabulaJSON.encode(this, pretty)

    override fun toJSON(): JSONValue.Object {
        val members = LinkedHashMap<String, JSONValue>()
        members += unknownFields.root.filterKeys { it !in rootKeys }
        members["schemaVersion"] = JSONValue.Integer(schemaVersion.toLong())
        members["settings"] = json(settings)
        for (collection in EntityCollection.all) {
            val entities = collection.get(this)
            // Absent while empty, so stores without them stay byte-identical to those of older builds.
            if (collection.key in omittedWhenEmpty && entities.isEmpty()) continue
            members[collection.key] = JSONValue.Array(entities.sortedBy { it.id }.map(::json))
        }
        return JSONValue.Object(members)
    }

    /** The JSON of [entity] with the unknown keys this database keeps for it. */
    internal fun json(entity: SyncEntity): JSONValue {
        val json = entity.toJSON() as JSONValue.Object
        val unknown = unknownFields.fields(of = entity) ?: return json
        return JSONValue.Object(unknown.applied(json.members, entity.entityType))
    }

    /** The settings singleton and every entity, in the order of the collections. */
    internal val allEntities: Sequence<SyncEntity>
        get() = sequenceOf(settings) + EntityCollection.all.asSequence().flatMap { it.get(this) }

    /** The side table restricted to what encoding would write. */
    private fun prunedUnknownFields(): UnknownFields {
        val result = UnknownFieldsBuilder()
        if (unknownFields.entities.isNotEmpty()) {
            for (entity in allEntities) {
                val fields = unknownFields.fields(of = entity) ?: continue
                val childIDs = if (entity !is TaskItem) emptyMap() else mapOf<String, Set<UUID>>(
                    "subtasks" to entity.subtasks.mapTo(HashSet()) { it.id.uuid },
                    "attachments" to entity.attachments.mapTo(HashSet()) { it.id.uuid },
                )
                result.set(fields.pruned(entity.entityType, childIDs), entity.entityType, entity.id.uuid)
            }
        }
        return result.build(unknownFields.root.filterKeys { it !in rootKeys })
    }

    companion object : JSONDecodable<TabulaDatabase> {
        /** The schema version written by this app version. */
        const val currentSchemaVersion = TimetableCoreInfo.schemaVersion

        private val omittedWhenEmpty = setOf("absences", "grades")

        /** The root keys this version knows. */
        internal val rootKeys: Set<String> = setOf("schemaVersion", "settings") + EntityCollection.all.map { it.key }

        /** Decodes untrusted bytes. Input nesting deeper than `TabulaJSON.maxNestingDepth` is refused before decoding. */
        fun decode(from: ByteArray): TabulaDatabase = TabulaJSON.decode(this, from)

        /** Absent arrays become empty; unknown keys go to `unknownFields`. */
        override fun fromJSON(json: JSONValue): TabulaDatabase {
            val unknown = UnknownFieldsBuilder()
            fun <E : SyncEntity> entity(type: SyncEntityType<E>) = JSONDecodable { item ->
                type.fromJSON(item).also {
                    unknown.set(EntityUnknownFields.extracted((item as JSONValue.Object).members, it.entityType), it.entityType, it.id.uuid)
                }
            }
            fun <E : SyncEntity> decoded(database: TabulaDatabase, collection: EntityCollection<E>): TabulaDatabase =
                json.opt(collection.key, Decode.list(entity(collection.type)))?.let { collection.set(database, it) } ?: database

            val empty = TabulaDatabase(json.need("schemaVersion", Decode.int), json.need("settings", entity(AppSettings)))
            val database = EntityCollection.all.fold(empty) { database, collection -> decoded(database, collection) }
            return database.copy(unknownFields = unknown.build((json as JSONValue.Object).members - rootKeys))
        }
    }
}

/** One entity array of the database, for code that treats all of them alike (coding, sync, backup). */
class EntityCollection<E : SyncEntity> internal constructor(
    private val entity: KClass<E>,
    /** Root JSON key. */
    val key: String,
    val type: SyncEntityType<E>,
    val get: (TabulaDatabase) -> List<E>,
    val set: (TabulaDatabase, List<E>) -> TabulaDatabase,
) {
    fun sorted(database: TabulaDatabase): TabulaDatabase = set(database, get(database).sortedBy { it.id })

    companion object {
        /** The list that stores entities of [entity] (the settings are not in a list). */
        @Suppress("UNCHECKED_CAST")
        fun <E : SyncEntity> of(entity: KClass<E>): EntityCollection<E> = all.first { it.entity == entity } as EntityCollection<E>

        val all: List<EntityCollection<*>> = listOf(
            EntityCollection(Timetable::class, "timetables", Timetable, { it.timetables }, { db, items -> db.copy(timetables = items) }),
            EntityCollection(Subject::class, "subjects", Subject, { it.subjects }, { db, items -> db.copy(subjects = items) }),
            EntityCollection(BellSchedule::class, "bellSchedules", BellSchedule, { it.bellSchedules }, { db, items -> db.copy(bellSchedules = items) }),
            EntityCollection(Lesson::class, "lessons", Lesson, { it.lessons }, { db, items -> db.copy(lessons = items) }),
            EntityCollection(Term::class, "terms", Term, { it.terms }, { db, items -> db.copy(terms = items) }),
            EntityCollection(CalendarBreak::class, "breaks", CalendarBreak, { it.breaks }, { db, items -> db.copy(breaks = items) }),
            EntityCollection(ScheduleOverride::class, "overrides", ScheduleOverride, { it.overrides }, { db, items -> db.copy(overrides = items) }),
            EntityCollection(TaskItem::class, "tasks", TaskItem, { it.tasks }, { db, items -> db.copy(tasks = items) }),
            EntityCollection(Exam::class, "exams", Exam, { it.exams }, { db, items -> db.copy(exams = items) }),
            EntityCollection(ReminderRule::class, "reminderRules", ReminderRule, { it.reminderRules }, { db, items -> db.copy(reminderRules = items) }),
            EntityCollection(Absence::class, "absences", Absence, { it.absences }, { db, items -> db.copy(absences = items) }),
            EntityCollection(Grade::class, "grades", Grade, { it.grades }, { db, items -> db.copy(grades = items) }),
        )
    }
}

/** The coder of the entities of this type. */
internal val EntityType.type: SyncEntityType<*>
    get() = if (this == EntityType.settings) AppSettings else EntityCollection.all.first { it.type.entityType == this }.type
